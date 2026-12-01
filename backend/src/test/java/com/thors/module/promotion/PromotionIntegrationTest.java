package com.thors.module.promotion;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.thors.common.ApiErrors;
import com.thors.common.ApiException;
import com.thors.module.account.entity.Account;
import com.thors.module.notification.repository.NotificationMuteSchema;
import com.thors.module.notification.repository.NotificationRepository;
import com.thors.module.notification.service.NotificationPublisher;
import com.thors.module.promotion.controller.PromotionController;
import com.thors.module.promotion.dto.SalePrice;
import com.thors.module.promotion.repository.PromotionRepository;
import com.thors.module.promotion.service.PricingService;
import com.thors.module.promotion.service.PromotionNotifier;
import com.thors.module.promotion.service.PromotionReportService;
import com.thors.module.promotion.service.PromotionService;
import com.thors.module.promotion.service.PromotionValidator;
import com.thors.security.SessionAccess;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.*;
import javax.sql.DataSource;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.SimpleDriverDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.junit.jupiter.web.SpringJUnitWebConfig;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;

/**
 * Integration test cho sheet "Promotion" của Report-5.2 Integration Test. Mỗi test đi theo một nhánh: request HTTP →
 * PromotionController → PromotionService/PromotionValidator (@Transactional thật) → PromotionRepository → H2 (bảng theo
 * database/SQL_v3.sql, file promotion-it-schema.sql), sau đó đọc thẳng DB bằng JdbcTemplate. Thông báo cho khách đi qua
 * PromotionNotifier → NotificationPublisher → NotificationRepository thật. Chỉ SessionAccess (ai đang đăng nhập) bị giả lập.
 */
@SpringJUnitWebConfig(PromotionIntegrationTest.Config.class)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
@DisplayName("Promotion Integration Test")
class PromotionIntegrationTest {

    static final Account OWNER = account(1, "OWNER");
    static final Account CUSTOMER = account(5, "CUSTOMER");
    /** Người đang đăng nhập trong request kế tiếp; null = chưa đăng nhập. */
    static Account who = OWNER;

    static Account account(int id, String role) {
        return new Account(id, role, "U" + id, "", "u" + id + "@thors.vn", null, null, null, "ACTIVE", null, null, null, 0, null);
    }

    @TestConfiguration
    @EnableWebMvc
    @EnableTransactionManagement
    static class Config {
        @Bean
        DataSource dataSource() {
            var db = new SimpleDriverDataSource(new org.h2.Driver(), "jdbc:h2:mem:promo" + UUID.randomUUID().toString().replace("-", "")
                    + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;NON_KEYWORDS=USER;DB_CLOSE_DELAY=-1", "sa", "");
            new ResourceDatabasePopulator(new ClassPathResource("promotion-it-schema.sql")).execute(db);
            return db;
        }

        @Bean JdbcTemplate jdbc(DataSource ds) { return new JdbcTemplate(ds); }
        @Bean PlatformTransactionManager transactionManager(DataSource ds) { return new DataSourceTransactionManager(ds); }
        @Bean PromotionRepository promotionRepository(JdbcTemplate db) { return new PromotionRepository(db); }
        @Bean PromotionValidator validator(PromotionRepository r) { return new PromotionValidator(r); }

        @Bean NotificationPublisher publisher(JdbcTemplate db) {
            return new NotificationPublisher(new NotificationRepository(db), new NotificationMuteSchema(db));
        }

        @Bean PromotionNotifier notifier(NotificationPublisher p) { return new PromotionNotifier(p); }
        @Bean PromotionService service(PromotionRepository r, PromotionValidator v, PromotionNotifier n) { return new PromotionService(r, v, n); }
        @Bean PromotionReportService reports(PromotionService s, PromotionRepository r) { return new PromotionReportService(s, r); }
        @Bean PricingService pricing(PromotionRepository r) { return new PricingService(r); }

        @Bean SessionAccess sessions() {
            var sessions = mock(SessionAccess.class);
            when(sessions.current()).thenAnswer(i -> {
                if (who == null) throw new ApiException(401, "UNAUTHENTICATED", "Vui lòng đăng nhập.");
                return who;
            });
            return sessions;
        }

        @Bean PromotionController controller(PromotionService s, PromotionReportService r, SessionAccess sa) {
            return new PromotionController(s, r, sa);
        }

        @Bean ApiErrors apiErrors() { return new ApiErrors(); }
    }

    @Autowired WebApplicationContext context;
    @Autowired JdbcTemplate db;
    @Autowired PricingService pricing;
    final ObjectMapper json = new ObjectMapper();
    MockMvc mvc;
    LocalDateTime now;

    @BeforeEach
    void setup() {
        who = OWNER;
        now = LocalDateTime.now().truncatedTo(ChronoUnit.SECONDS);
        mvc = MockMvcBuilders.webAppContextSetup(context).build();
    }

    // ---------------------------------------------------------------- helpers

    MockHttpServletResponse call(MockHttpServletRequestBuilder request, Object body) throws Exception {
        if (body != null) {
            request.contentType(MediaType.APPLICATION_JSON).content(body instanceof String s ? s : json.writeValueAsString(body));
        }
        return mvc.perform(request).andReturn().getResponse();
    }

    void status(int expected, MockHttpServletRequestBuilder request, Object body) throws Exception {
        var r = call(request, body);
        assertEquals(expected, r.getStatus(), r.getContentAsString());
    }

    JsonNode ok(MockHttpServletRequestBuilder request) throws Exception {
        var r = call(request, null);
        assertEquals(200, r.getStatus(), r.getContentAsString());
        return json.readTree(r.getContentAsString());
    }

    void fails(int status, String code, String message, MockHttpServletRequestBuilder request, Object body) throws Exception {
        var r = call(request, body);
        assertEquals(status, r.getStatus(), r.getContentAsString());
        JsonNode error = json.readTree(r.getContentAsString());
        assertEquals(code, error.get("code").asText());
        assertEquals(message, error.get("message").asText());
    }

    int number(String sql, Object... args) {
        Number n = db.queryForObject(sql, Number.class, args);
        return n == null ? 0 : n.intValue();
    }

    int promotions() {
        return number("SELECT COUNT(*) FROM promotion");
    }

    int notifications() {
        return number("SELECT COUNT(*) FROM notification");
    }

    Map<String, Object> row(int id) {
        return db.queryForMap("SELECT * FROM promotion WHERE promotion_id = ?", id);
    }

    List<Integer> productsOf(int id) {
        return db.queryForList("SELECT product_id FROM promotion_product WHERE promotion_id = ? ORDER BY product_id", Integer.class, id);
    }

    static String iso(LocalDateTime t) {
        return t.truncatedTo(ChronoUnit.SECONDS).toString();
    }

    Map<String, Object> productBody(String name, String value, String scope, List<Integer> ids, LocalDateTime start, LocalDateTime end) {
        var m = new HashMap<String, Object>();
        m.put("type", "PRODUCT_DISCOUNT");
        m.put("name", name);
        m.put("description", "Giảm giá mùa hè");
        m.put("discountType", "PERCENT");
        m.put("discountValue", new BigDecimal(value));
        m.put("minOrderValue", 0);
        m.put("applyScope", scope);
        m.put("productIds", ids);
        m.put("startDate", iso(start));
        m.put("endDate", iso(end));
        m.put("openedAt", iso(now.minusMinutes(1)));
        return m;
    }

    Map<String, Object> voucherBody(String name, LocalDateTime start, LocalDateTime end) {
        var m = new HashMap<String, Object>();
        m.put("type", "ORDER_VOUCHER");
        m.put("name", name);
        m.put("discountType", "PERCENT");
        m.put("discountValue", 10);
        m.put("minOrderValue", 300000);
        m.put("maxDiscountAmount", 50000);
        m.put("usageLimit", 100);
        m.put("startDate", iso(start));
        m.put("endDate", iso(end));
        m.put("openedAt", iso(now.minusMinutes(1)));
        return m;
    }

    /** Ghi thẳng một khuyến mãi vào DB (dữ liệu có sẵn), trả về id. */
    int seed(String type, String name, String discountType, String value, Integer usageLimit, String scope, List<Integer> products,
             LocalDateTime start, LocalDateTime end, String status) {
        db.update("""
                INSERT INTO promotion (promotion_type, name, discount_type, discount_value, min_order_value, usage_limit, apply_scope,
                                       start_date, end_date, status, created_by)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 1)""", type, name, discountType, new BigDecimal(value),
                "ORDER_VOUCHER".equals(type) ? 300000 : 0, usageLimit, scope, Timestamp.valueOf(start), Timestamp.valueOf(end), status);
        int id = number("SELECT MAX(promotion_id) FROM promotion");
        for (int p : products) db.update("INSERT INTO promotion_product (promotion_id, product_id) VALUES (?, ?)", id, p);
        return id;
    }

    int seedProduct(String name, List<Integer> products, LocalDateTime start, LocalDateTime end) {
        return seed("PRODUCT_DISCOUNT", name, "PERCENT", "20", null, "SELECTED", products, start, end, "ACTIVE");
    }

    int seedVoucher(String name, int usageLimit, LocalDateTime start, LocalDateTime end) {
        return seed("ORDER_VOUCHER", name, "FIXED", "50000", usageLimit, "ALL", List.of(), start, end, "ACTIVE");
    }

    void seedOrder(String number, int userId, Integer promotionId, String status) {
        db.update("INSERT INTO orders (order_number, order_type, user_id, promotion_id, order_date, order_status) VALUES (?, 'Online', ?, ?, ?, ?)",
                number, userId, promotionId, Timestamp.valueOf(now), status);
    }

    // ---------------------------------------------------------------- create

    @Test
    @DisplayName("IT-PROMO-01 Tạo khuyến mãi sản phẩm sắp diễn ra: lưu promotion + promotion_product + thông báo cho khách")
    void it01_createProductDiscount() throws Exception {
        LocalDateTime start = now.plusDays(1);
        status(201, post("/api/promotions"), productBody("Sale hè", "20", "SELECTED", List.of(1, 2), start, start.plusDays(3)));

        int id = number("SELECT MAX(promotion_id) FROM promotion");
        Map<String, Object> p = row(id);
        assertEquals("PRODUCT_DISCOUNT", p.get("promotion_type"));
        assertEquals("Sale hè", p.get("name"));
        assertEquals("ACTIVE", p.get("status"));
        assertEquals("SELECTED", p.get("apply_scope"));
        assertEquals(1, ((Number) p.get("created_by")).intValue());
        assertEquals(0, new BigDecimal("20").compareTo((BigDecimal) p.get("discount_value")));
        assertNull(p.get("usage_limit"));
        assertEquals(Timestamp.valueOf(start), p.get("start_date"));
        assertEquals(List.of(1, 2), productsOf(id));

        Map<String, Object> n = db.queryForMap("SELECT * FROM notification");
        assertEquals("PROMOTION", n.get("type"));
        assertEquals("Sắp có giảm giá sản phẩm", n.get("title"));
        assertTrue(n.get("message").toString().startsWith("\"Sale hè\": giảm 20% cho 2 sản phẩm, từ "), n.get("message").toString());
        assertNull(n.get("related_entity_type"));
        // Chỉ khách hàng đang hoạt động (5, 8) nhận thông báo; khách bị khóa, Owner, người nhà thì không
        assertEquals(List.of(5, 8), db.queryForList("SELECT user_id FROM user_notification ORDER BY user_id", Integer.class));
    }

    @Test
    @DisplayName("IT-PROMO-02 Tạo mã giảm giá online bắt đầu ngay: lưu đơn tối thiểu/lượt dùng, thông báo có liên kết")
    void it02_createVoucher() throws Exception {
        status(201, post("/api/promotions"), voucherBody("Voucher 10%", now, now.plusDays(7)));

        int id = number("SELECT MAX(promotion_id) FROM promotion");
        Map<String, Object> p = row(id);
        assertEquals("ORDER_VOUCHER", p.get("promotion_type"));
        assertEquals("ALL", p.get("apply_scope"));
        assertEquals(0, new BigDecimal("300000").compareTo((BigDecimal) p.get("min_order_value")));
        assertEquals(0, new BigDecimal("50000").compareTo((BigDecimal) p.get("max_discount_amount")));
        assertEquals(100, ((Number) p.get("usage_limit")).intValue());
        assertEquals(List.of(), productsOf(id));

        Map<String, Object> n = db.queryForMap("SELECT * FROM notification");
        assertEquals("Mã giảm giá mới", n.get("title"));
        assertEquals("PROMOTION", n.get("related_entity_type"));
        assertEquals(id, ((Number) n.get("related_entity_id")).intValue());
        assertTrue(n.get("message").toString().contains("giảm 10% (tối đa 50.000đ) cho đơn từ 300.000đ"), n.get("message").toString());
    }

    @Test
    @DisplayName("IT-PROMO-03 Sản phẩm đã thuộc khuyến mãi khác trùng thời gian: 400, không lưu gì, không gửi thông báo")
    void it03_overlapRejected() throws Exception {
        seedProduct("Flash sale", List.of(1), now.plusDays(1), now.plusDays(5));
        int before = promotions();

        fails(400, "PROMOTION_PRODUCT_OVERLAP", "Có sản phẩm đang thuộc khuyến mãi “Flash sale” trong cùng thời gian.",
                post("/api/promotions"), productBody("Sale hè", "20", "SELECTED", List.of(1, 3), now.plusDays(2), now.plusDays(3)));

        assertEquals(before, promotions());
        assertEquals(1, number("SELECT COUNT(*) FROM promotion_product"));
        assertEquals(0, notifications());
        // Sản phẩm khác (3) không trùng thì tạo được
        status(201, post("/api/promotions"), productBody("Sale áo khoác", "20", "SELECTED", List.of(3), now.plusDays(2), now.plusDays(3)));
        assertEquals(before + 1, promotions());
    }

    @Test
    @DisplayName("IT-PROMO-04 Dữ liệu không hợp lệ (giảm 150%, sản phẩm ngừng bán, thiếu lượt dùng): 400 kèm mã lỗi, DB không đổi")
    void it04_validationRejected() throws Exception {
        fails(400, "PROMOTION_PERCENT_INVALID", "Phần trăm giảm tối đa 100% và tối đa 2 chữ số thập phân.",
                post("/api/promotions"), productBody("Sale", "150", "ALL", List.of(), now.plusDays(1), now.plusDays(2)));
        fails(400, "PROMOTION_PRODUCTS_INVALID", "Danh sách sản phẩm không hợp lệ hoặc có sản phẩm không còn hoạt động.",
                post("/api/promotions"), productBody("Sale", "20", "SELECTED", List.of(1, 4), now.plusDays(1), now.plusDays(2)));
        var noUsage = voucherBody("Voucher", now.plusDays(1), now.plusDays(2));
        noUsage.remove("usageLimit");
        fails(400, "PROMOTION_USAGE_LIMIT_INVALID", "Vui lòng nhập giới hạn lượt dùng từ 1 trở lên.", post("/api/promotions"), noUsage);
        var early = productBody("Sale", "20", "ALL", List.of(), now.minusMinutes(10), now.plusDays(2));
        early.put("openedAt", iso(now.minusMinutes(5)));
        fails(400, "PROMOTION_START_BEFORE_OPEN", "Bạn không thể đặt thời gian bắt đầu trước thời gian tạo mã.", post("/api/promotions"), early);

        assertEquals(0, promotions());
        assertEquals(0, notifications());
    }

    @Test
    @DisplayName("IT-PROMO-05 Ngày giờ sai định dạng: 400 INVALID_REQUEST, không lưu")
    void it05_malformedBody() throws Exception {
        var body = productBody("Sale", "20", "ALL", List.of(), now.plusDays(1), now.plusDays(2));
        body.put("startDate", "31/12/2026 10:00");
        fails(400, "INVALID_REQUEST", "Thông tin gửi lên không đúng định dạng.", post("/api/promotions"), body);
        assertEquals(0, promotions());
    }

    // ---------------------------------------------------------------- list / session

    @Test
    @DisplayName("IT-PROMO-06 GET /api/promotions: Owner thấy tất cả kèm lịch; khách chỉ thấy mã còn dùng được")
    void it06_listByRole() throws Exception {
        int product = seedProduct("Sale hè", List.of(1), now.minusDays(1), now.plusDays(1));
        int usable = seedVoucher("Voucher dùng được", 10, now.minusDays(1), now.plusDays(2));
        int used = seedVoucher("Voucher đã dùng", 10, now.minusDays(1), now.plusDays(2));
        int exhausted = seedVoucher("Voucher hết lượt", 1, now.minusDays(1), now.plusDays(2));
        int ended = seedVoucher("Voucher hết hạn", 10, now.minusDays(3), now.minusDays(1));
        seedOrder("ORD-1", 5, used, "COMPLETED");
        seedOrder("ORD-2", 8, exhausted, "PENDING");
        seedOrder("ORD-3", 5, usable, "CANCELLED"); // đơn hủy không tính là đã dùng

        JsonNode all = ok(get("/api/promotions"));
        assertEquals(5, all.size());
        assertEquals(ended, all.get(0).get("promotionId").asInt()); // mới nhất trước
        assertEquals("ENDED", all.get(0).get("schedule").asText());
        JsonNode running = all.get(4);
        assertEquals(product, running.get("promotionId").asInt());
        assertEquals("ONGOING", running.get("schedule").asText());
        assertEquals(List.of(1), json.convertValue(running.get("productIds"), List.class));
        assertTrue(running.get("canEndEarly").asBoolean() && running.get("canAdjust").asBoolean());
        assertFalse(running.get("canDelete").asBoolean() || running.get("canEdit").asBoolean());

        who = CUSTOMER;
        JsonNode mine = ok(get("/api/promotions"));
        assertEquals(1, mine.size());
        assertEquals(usable, mine.get(0).get("promotionId").asInt());
    }

    @Test
    @DisplayName("IT-PROMO-07 Chưa đăng nhập: SessionAccess báo 401, không tạo khuyến mãi")
    void it07_unauthenticated() throws Exception {
        who = null;
        fails(401, "UNAUTHENTICATED", "Vui lòng đăng nhập.", post("/api/promotions"),
                productBody("Sale", "20", "ALL", List.of(), now.plusDays(1), now.plusDays(2)));
        fails(401, "UNAUTHENTICATED", "Vui lòng đăng nhập.", get("/api/promotions"), null);
        assertEquals(0, promotions());
    }

    @Test
    @DisplayName("IT-PROMO-08 GET /api/promotions/{id}: chi tiết có danh sách sản phẩm; id không tồn tại trả 404")
    void it08_detail() throws Exception {
        int id = seedProduct("Sale hè", List.of(2, 1), now.plusDays(1), now.plusDays(2));
        JsonNode p = ok(get("/api/promotions/" + id));
        assertEquals("Sale hè", p.get("name").asText());
        assertEquals("UPCOMING", p.get("schedule").asText());
        assertEquals(List.of(1, 2), json.convertValue(p.get("productIds"), List.class));
        assertTrue(p.get("canEdit").asBoolean() && p.get("canDelete").asBoolean());
        fails(404, "PROMOTION_NOT_FOUND", "Không tìm thấy khuyến mãi.", get("/api/promotions/999"), null);
    }

    // ---------------------------------------------------------------- edit / adjust

    @Test
    @DisplayName("IT-PROMO-09 PUT sửa khuyến mãi sắp diễn ra: cập nhật dòng promotion và thay danh sách sản phẩm")
    void it09_updateUpcoming() throws Exception {
        int id = seedProduct("Sale hè", List.of(1, 2), now.plusDays(1), now.plusDays(2));
        var body = productBody("Sale hè (sửa)", "35", "SELECTED", List.of(3), now.plusDays(2), now.plusDays(4));
        status(204, put("/api/promotions/" + id), body);

        Map<String, Object> p = row(id);
        assertEquals("Sale hè (sửa)", p.get("name"));
        assertEquals(0, new BigDecimal("35").compareTo((BigDecimal) p.get("discount_value")));
        assertEquals(Timestamp.valueOf(now.plusDays(4)), p.get("end_date"));
        assertEquals(List.of(3), productsOf(id));
        assertEquals(0, notifications()); // sửa không gửi thông báo
    }

    @Test
    @DisplayName("IT-PROMO-10 PUT sửa khuyến mãi đang diễn ra hoặc đổi loại: 400, DB không đổi")
    void it10_updateRejected() throws Exception {
        int running = seedProduct("Đang chạy", List.of(1), now.minusDays(1), now.plusDays(1));
        fails(400, "PROMOTION_STARTED", "Khuyến mãi đã bắt đầu nên không thể chỉnh sửa.", put("/api/promotions/" + running),
                productBody("Đổi tên", "30", "SELECTED", List.of(1), now.plusDays(1), now.plusDays(2)));
        assertEquals("Đang chạy", row(running).get("name"));

        int upcoming = seedProduct("Sắp chạy", List.of(2), now.plusDays(1), now.plusDays(2));
        fails(400, "PROMOTION_TYPE_LOCKED", "Không thể đổi loại khuyến mãi.", put("/api/promotions/" + upcoming),
                voucherBody("Thành voucher", now.plusDays(1), now.plusDays(2)));
        assertEquals("PRODUCT_DISCOUNT", row(upcoming).get("promotion_type"));
    }

    @Test
    @DisplayName("IT-PROMO-11 PATCH /adjust mã đang chạy: gia hạn và đổi lượt dùng; lượt nhỏ hơn số đã dùng bị từ chối")
    void it11_adjustVoucher() throws Exception {
        int id = seedVoucher("Voucher 50K", 5, now.minusDays(1), now.plusDays(1));
        seedOrder("ORD-1", 5, id, "COMPLETED");
        seedOrder("ORD-2", 8, id, "PENDING");

        fails(400, "PROMOTION_USAGE_LIMIT_INVALID", "Giới hạn lượt dùng phải từ 1 trở lên và không nhỏ hơn số lượt đã dùng (2).",
                patch("/api/promotions/" + id + "/adjust"), Map.of("usageLimit", 1));
        fails(400, "PROMOTION_END_INVALID", "Chỉ được gia hạn, thời gian kết thúc mới phải sau thời gian cũ.",
                patch("/api/promotions/" + id + "/adjust"), Map.of("endDate", iso(now)));
        assertEquals(5, ((Number) row(id).get("usage_limit")).intValue());

        status(204, patch("/api/promotions/" + id + "/adjust"), Map.of("endDate", iso(now.plusDays(5)), "usageLimit", 20));
        assertEquals(Timestamp.valueOf(now.plusDays(5)), row(id).get("end_date"));
        assertEquals(20, ((Number) row(id).get("usage_limit")).intValue());
    }

    // ---------------------------------------------------------------- lifecycle

    @Test
    @DisplayName("IT-PROMO-12 PATCH /status: tắt khuyến mãi sắp diễn ra; tắt khuyến mãi đang chạy bị chặn; bật lại trùng sản phẩm bị chặn")
    void it12_changeStatus() throws Exception {
        int upcoming = seedProduct("Sắp chạy", List.of(1), now.plusDays(1), now.plusDays(3));
        status(204, patch("/api/promotions/" + upcoming + "/status"), Map.of("status", "INACTIVE"));
        assertEquals("INACTIVE", row(upcoming).get("status"));

        int running = seedProduct("Đang chạy", List.of(2), now.minusDays(1), now.plusDays(1));
        fails(400, "PROMOTION_RUNNING", "Khuyến mãi đang diễn ra nên không thể tắt. Hãy dùng Kết thúc sớm.",
                patch("/api/promotions/" + running + "/status"), Map.of("status", "INACTIVE"));
        assertEquals("ACTIVE", row(running).get("status"));

        // Khi "Sắp chạy" đang tắt, một khuyến mãi khác chiếm sản phẩm 1 cùng thời gian -> không bật lại được
        seedProduct("Chiếm chỗ", List.of(1), now.plusDays(2), now.plusDays(4));
        fails(400, "PROMOTION_PRODUCT_OVERLAP", "Có sản phẩm đang thuộc khuyến mãi “Chiếm chỗ” trong cùng thời gian.",
                patch("/api/promotions/" + upcoming + "/status"), Map.of("status", "ACTIVE"));
        assertEquals("INACTIVE", row(upcoming).get("status"));
        fails(400, "PROMOTION_STATUS_INVALID", "Trạng thái chỉ được là ACTIVE hoặc INACTIVE.",
                patch("/api/promotions/" + upcoming + "/status"), Map.of("status", "PAUSED"));
    }

    @Test
    @DisplayName("IT-PROMO-13 POST /end: kết thúc sớm đặt end_date = bây giờ, lịch thành ENDED; gọi lại bị từ chối")
    void it13_endEarly() throws Exception {
        int id = seedVoucher("Voucher 50K", 10, now.minusDays(1), now.plusDays(3));
        LocalDateTime before = LocalDateTime.now().truncatedTo(ChronoUnit.SECONDS);
        status(204, post("/api/promotions/" + id + "/end"), null);

        LocalDateTime end = ((Timestamp) row(id).get("end_date")).toLocalDateTime();
        assertFalse(end.isBefore(before));
        assertFalse(end.isAfter(LocalDateTime.now()));
        assertEquals("ENDED", ok(get("/api/promotions/" + id)).get("schedule").asText());
        fails(400, "PROMOTION_NOT_RUNNING", "Chỉ kết thúc sớm được khuyến mãi đang diễn ra.", post("/api/promotions/" + id + "/end"), null);
    }

    @Test
    @DisplayName("IT-PROMO-14 DELETE: xóa khuyến mãi sắp diễn ra (kèm promotion_product); khuyến mãi đã gắn đơn không xóa được")
    void it14_delete() throws Exception {
        int id = seedProduct("Sắp chạy", List.of(1, 2), now.plusDays(1), now.plusDays(2));
        status(204, delete("/api/promotions/" + id), null);
        assertEquals(0, number("SELECT COUNT(*) FROM promotion WHERE promotion_id = ?", id));
        assertEquals(0, number("SELECT COUNT(*) FROM promotion_product WHERE promotion_id = ?", id));

        int withOrder = seedVoucher("Voucher có đơn", 10, now.plusDays(1), now.plusDays(2));
        seedOrder("ORD-9", 5, withOrder, "CANCELLED");
        fails(400, "PROMOTION_NOT_DELETABLE", "Chỉ xóa được khuyến mãi sắp diễn ra và chưa có đơn nào sử dụng.",
                delete("/api/promotions/" + withOrder), null);
        int running = seedProduct("Đang chạy", List.of(3), now.minusDays(1), now.plusDays(1));
        fails(400, "PROMOTION_NOT_DELETABLE", "Chỉ xóa được khuyến mãi sắp diễn ra và chưa có đơn nào sử dụng.",
                delete("/api/promotions/" + running), null);
        assertEquals(2, promotions());
    }

    // ---------------------------------------------------------------- pricing

    @Test
    @DisplayName("IT-PROMO-15 PricingService trên DB: khuyến mãi tạo qua API áp giá ngay, kết thúc sớm thì về giá gốc")
    void it15_pricingApplied() throws Exception {
        status(201, post("/api/promotions"), productBody("Giảm 25% áo thun", "25", "SELECTED", List.of(1), now, now.plusDays(2)));
        int id = number("SELECT MAX(promotion_id) FROM promotion");

        SalePrice shirt = pricing.quote(1, new BigDecimal("199000"));
        assertEquals(0, new BigDecimal("149250").compareTo(shirt.price()));
        assertEquals(id, shirt.promotionId());
        var quoter = pricing.quoter();
        assertEquals(0, new BigDecimal("149250").compareTo(quoter.apply(1, new BigDecimal("199000")).price()));
        SalePrice jeans = quoter.apply(2, new BigDecimal("350000"));
        assertEquals(0, new BigDecimal("350000").compareTo(jeans.price()));
        assertNull(jeans.promotionId());
        assertEquals("Sản phẩm đang giảm giá", db.queryForObject("SELECT title FROM notification", String.class));

        // Khuyến mãi phải chạy ít nhất 1 giây trước khi kết thúc sớm (end_date > start_date)
        Thread.sleep(1100);
        status(204, post("/api/promotions/" + id + "/end"), null);
        Thread.sleep(1100);
        SalePrice after = pricing.quote(1, new BigDecimal("199000"));
        assertEquals(0, new BigDecimal("199000").compareTo(after.price()));
        assertNull(after.promotionId());
    }
}
