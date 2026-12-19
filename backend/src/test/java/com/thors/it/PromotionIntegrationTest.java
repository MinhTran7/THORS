package com.thors.it;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.thors.module.account.entity.Account;
import com.thors.module.promotion.service.ShopTime;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.http.MediaType;
import org.springframework.jdbc.datasource.DelegatingDataSource;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;

/**
 * Integration test Khuyến mãi (Report-5.2, tab Promotionv2): gọi API /api/promotions qua MockMvc với phiên đăng nhập
 * thật → PromotionController → PromotionService / PromotionReportService / PricingService → PromotionRepository /
 * PromotionReportRepository → DB (H2 chế độ MySQL); PromotionNotifier → NotificationPublisher gửi thông báo cho khách.
 * Kiểm tra thêm chỗ module khác dùng khuyến mãi: giá tại quầy, giỏ hàng, trang shop, báo cáo có đơn bán tại quầy thật.
 * Mỗi test là một test case của sheet (cùng ID). Ngày khuyến mãi theo giờ Việt Nam (ShopTime), ngày đơn theo UTC.
 */
@DisplayName("Integration test - Khuyến mãi")
class PromotionIntegrationTest extends IntegrationTestBase {
    static final String API = "/api/promotions";
    static final String FORBIDDEN = "Yêu cầu không hợp lệ hoặc không có quyền truy cập.";
    static final DateTimeFormatter SHOWN = DateTimeFormatter.ofPattern("HH:mm dd/MM/yyyy");

    /**
     * H2 không hiểu khóa đọc "FOR SHARE" của MySQL 8 (PromotionRepository.countUsage / countUsageBy) và không cho
     * FOR UPDATE với COUNT: chỉ trong test này bỏ khóa đọc (kết quả đếm như nhau). Toán tử "<=>" của MySQL cũng được
     * đổi sang "IS NOT DISTINCT FROM" (cùng nghĩa). Không sửa src/main và nền chung.
     */
    @TestConfiguration
    static class ForShareOnH2 {
        @Bean
        static BeanPostProcessor forShareOnH2() {
            return new BeanPostProcessor() {
                @Override
                public Object postProcessAfterInitialization(Object bean, String name) {
                    if (!(bean instanceof DataSource ds) || bean instanceof ForShareDataSource) return bean;
                    return new ForShareDataSource(ds);
                }
            };
        }
    }

    static class ForShareDataSource extends DelegatingDataSource {
        ForShareDataSource(DataSource target) {
            super(target);
        }

        @Override
        public Connection getConnection() throws SQLException {
            return wrap(super.getConnection());
        }

        @Override
        public Connection getConnection(String username, String password) throws SQLException {
            return wrap(super.getConnection(username, password));
        }

        // Bỏ "FOR SHARE" và đổi so sánh null-safe "<=>" của MySQL (H2 không hiểu) sang "IS NOT DISTINCT FROM" cùng nghĩa
        // (PromotionReportRepository.findOrderLines) trong mọi câu prepareStatement
        static Connection wrap(Connection target) {
            return (Connection) Proxy.newProxyInstance(ForShareDataSource.class.getClassLoader(),
                    new Class<?>[] {Connection.class}, (p, m, args) -> {
                        if (m.getName().equals("prepareStatement") && args[0] instanceof String sql) {
                            args[0] = sql.replace(" FOR SHARE", "").replace(" <=> ", " IS NOT DISTINCT FROM ");
                        }
                        try {
                            return m.invoke(target, args);
                        } catch (InvocationTargetException e) {
                            throw e.getCause();
                        }
                    });
        }
    }

    Account owner;
    Account customer;
    MockHttpSession ownerSession;
    MockHttpSession customerSession;
    LocalDateTime now;
    int productA;
    int productB;
    int variantA;
    int variantB;
    int orderSeq;

    // Chủ cửa hàng, 1 khách hàng, 2 sản phẩm đang bán (A Đen/M 200.000đ tồn 10, B Trắng/L 150.000đ tồn 10)
    @BeforeEach
    void setUp() throws Exception {
        owner = account("OWNER", "Chu Cua Hang", "owner@thors.test");
        customer = account("CUSTOMER", "Nguyen Van An", "an@thors.test");
        ownerSession = login(owner);
        customerSession = login(customer);
        now = ShopTime.now().truncatedTo(ChronoUnit.SECONDS);
        int category = category("Áo", null);
        productA = product(category, "Áo thun basic");
        productB = product(category, "Áo sơ mi");
        variantA = variant(productA, "M", "Đen", 200_000, 10);
        variantB = variant(productB, "L", "Trắng", 150_000, 10);
    }

    // ------------------------------------------------------------------ dữ liệu

    // Yêu cầu tạo giảm giá sản phẩm 20% (PRODUCT_DISCOUNT)
    Map<String, Object> productDiscount(String name, LocalDateTime start, LocalDateTime end, Integer... productIds) {
        Map<String, Object> body = new HashMap<>();
        body.put("type", "PRODUCT_DISCOUNT");
        body.put("name", name);
        body.put("discountType", "PERCENT");
        body.put("discountValue", 20);
        body.put("startDate", start.toString());
        body.put("endDate", end.toString());
        body.put("productIds", List.of(productIds));
        return body;
    }

    // Yêu cầu tạo mã giảm giá đơn hàng 30.000đ cho đơn từ 300.000đ, 100 lượt (ORDER_VOUCHER)
    Map<String, Object> voucher(String name, LocalDateTime start, LocalDateTime end) {
        Map<String, Object> body = new HashMap<>();
        body.put("type", "ORDER_VOUCHER");
        body.put("name", name);
        body.put("discountType", "FIXED");
        body.put("discountValue", 30_000);
        body.put("minOrderValue", 300_000);
        body.put("usageLimit", 100);
        body.put("startDate", start.toString());
        body.put("endDate", end.toString());
        return body;
    }

    // Thêm thẳng khuyến mãi vào DB (scope PRODUCT / ORDER); trả promotion_id
    int promotion(String scope, String name, String discountType, long value, LocalDateTime start, LocalDateTime end,
                  String status, Integer usageLimit, Integer... productIds) {
        int id = insert("INSERT INTO promotion (name, discount_type, discount_value, min_order_value, usage_limit,"
                        + " apply_scope, start_date, end_date, status, created_by) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                name, discountType, value, "ORDER".equals(scope) ? 300_000 : 0, usageLimit, scope, start, end, status,
                owner.id());
        for (int p : productIds) db.update("INSERT INTO promotion_product (promotion_id, product_id) VALUES (?, ?)", id, p);
        return id;
    }

    // Mã giảm giá 10.000đ đang chạy (từ hôm qua tới 3 ngày nữa)
    int runningVoucher(String name, int usageLimit) {
        return promotion("ORDER", name, "FIXED", 10_000, now.minusDays(1), now.plusDays(3), "ACTIVE", usageLimit);
    }

    // Thêm thẳng một đơn hàng vào DB; trả order_id
    int order(int userId, String type, String status, Integer promotionId, long items, long discount) {
        orderSeq++;
        return insert("INSERT INTO orders (order_number, order_type, user_id, promotion_id, delivery_name, order_date,"
                        + " order_status, payment_method, payment_status, items_amount, discount_amount, total_amount)"
                        + " VALUES (?, ?, ?, ?, 'Khach', ?, ?, 'CASH', 'PAID', ?, ?, ?)",
                "IT-" + orderSeq, type, userId, promotionId, ShopTime.nowUtc().minusMinutes(orderSeq), status, items,
                discount, items - discount);
    }

    // Thêm một dòng hàng có gắn khuyến mãi sản phẩm
    void orderItem(int orderId, int detailId, int quantity, long unitPrice, long originalPrice, Integer promotionId) {
        insert("INSERT INTO order_item (order_id, detail_id, quantity, unit_price, original_price, promotion_id,"
                        + " product_name_snapshot, size_snapshot, color_snapshot) VALUES (?, ?, ?, ?, ?, ?, 'Áo', 'M', 'Đen')",
                orderId, detailId, quantity, unitPrice, originalPrice, promotionId);
    }

    // Thêm một phiếu nhập kho (RECEIPT) 1 dòng hàng
    void receipt(String status, LocalDateTime confirmedAt, int detailId, long unitPrice) {
        int receipt = insert("INSERT INTO stock_receipt (receipt_type, status, created_by, confirmed_at)"
                + " VALUES ('RECEIPT', ?, ?, ?)", status, owner.id(), confirmedAt);
        insert("INSERT INTO stock_receipt_item (receipt_id, detail_id, quantity, unit_price) VALUES (?, ?, 5, ?)",
                receipt, detailId, unitPrice);
    }

    // Yêu cầu bán tại quầy 1 cái A đang giảm 20% (giao diện thấy 160.000đ)
    Map<String, Object> posSale(String method) {
        orderSeq++;
        return Map.of("requestId", "req-prm-" + orderSeq, "items", List.of(Map.of("detailId", variantA, "quantity", 1)),
                "discountAmount", 0, "paymentMethod", method, "expectedSubtotal", 160_000);
    }

    // Khuyến mãi 20% cho A đang chạy, có 2 đơn online (giao xong 2 cái, đã hủy 1 cái) và 2 đơn bán tại quầy thật qua API
    // (tiền mặt: hoàn tất; chuyển khoản: còn chờ thanh toán); trả promotion_id
    int discountWithSales() throws Exception {
        var seller = login(account("FAMILY_MEMBER", "Nguoi Ban", "seller@thors.test"));
        int id = promotion("PRODUCT", "Giảm 20%", "PERCENT", 20, now.minusDays(2), now.plusDays(3), "ACTIVE", null,
                productA);
        orderItem(order(customer.id(), "Online", "DELIVERED", null, 320_000, 0), variantA, 2, 160_000, 200_000, id);
        orderItem(order(customer.id(), "Online", "CANCELLED", null, 160_000, 0), variantA, 1, 160_000, 200_000, id);
        assertEquals(201, post("/api/sales/in-store", posSale("CASH"), seller).getStatus());
        assertEquals(201, post("/api/sales/in-store", posSale("TRANSFER"), seller).getStatus());
        return id;
    }

    MockHttpServletResponse delete(String path, MockHttpSession session) throws Exception {
        return send(MockMvcRequestBuilders.delete(path), session);
    }

    int promotionCount() {
        return count("SELECT COUNT(*) FROM promotion");
    }

    String statusOf(int promotionId) {
        return string("SELECT status FROM promotion WHERE promotion_id = ?", promotionId);
    }

    List<Integer> productsOf(int promotionId) {
        return db.queryForList("SELECT product_id FROM promotion_product WHERE promotion_id = ? ORDER BY product_id",
                Integer.class, promotionId);
    }

    // id các khuyến mãi trong một danh sách JSON, theo đúng thứ tự trả về
    static List<Integer> ids(JsonNode list) {
        List<Integer> ids = new ArrayList<>();
        list.forEach(p -> ids.add(p.path("promotionId").asInt()));
        return ids;
    }

    // Đọc cột ngày giờ của khuyến mãi đúng như đang lưu trong DB (giờ Việt Nam)
    LocalDateTime time(String column, int promotionId) {
        return db.queryForObject("SELECT " + column + " FROM promotion WHERE promotion_id = ?", LocalDateTime.class,
                promotionId);
    }

    // Giá tại quầy hiện tại của biến thể A
    BigDecimal posPriceA() throws Exception {
        return money(body(get("/api/sales/in-store/prices/" + productA, ownerSession))
                .path(String.valueOf(variantA)).path("price"));
    }

    static BigDecimal money(JsonNode n) {
        return n.decimalValue().stripTrailingZeros();
    }

    static BigDecimal money(long v) {
        return BigDecimal.valueOf(v).stripTrailingZeros();
    }

    // Cột đọc bằng JdbcTemplate: H2 trả tên viết thường (detailid), MySQL giữ nguyên (detailId); đọc được cả hai
    static JsonNode column(JsonNode row, String name) {
        return row.has(name) ? row.path(name) : row.path(name.toLowerCase());
    }

    // ------------------------------------------------------------------ Function: Create promotion

    @Test
    @DisplayName("IT-PRM-01: Tạo giảm giá sản phẩm bắt đầu ngày mai: lưu DB, khách nhận \"Sắp có giảm giá sản phẩm\"")
    void itPrm01() throws Exception {
        var r = post(API, productDiscount("Sale cuối tuần", now.plusDays(1), now.plusDays(3), productA, productB),
                ownerSession);

        assertEquals(201, r.getStatus(), r.getContentAsString());
        var row = db.queryForMap("SELECT * FROM promotion");
        int id = ((Number) row.get("promotion_id")).intValue();
        assertEquals("PRODUCT", row.get("apply_scope"));
        assertEquals("ACTIVE", row.get("status"));
        assertEquals(owner.id(), ((Number) row.get("created_by")).intValue());
        assertEquals(List.of(productA, productB), productsOf(id));
        assertEquals(List.of("Sắp có giảm giá sản phẩm"), notificationTitles(customer.id()));
        assertEquals(List.of("\"Sale cuối tuần\": giảm 20% cho 2 sản phẩm, từ " + now.plusDays(1).format(SHOWN)
                + " đến " + now.plusDays(3).format(SHOWN) + "."), notificationMessages(customer.id()));
        assertEquals(0, count("SELECT COUNT(*) FROM notification WHERE related_entity_type IS NOT NULL"));
        assertTrue(notificationTitles(owner.id()).isEmpty());
    }

    @Test
    @DisplayName("IT-PRM-02: Tạo giảm giá sản phẩm bắt đầu ngay: khách nhận \"Sản phẩm đang giảm giá\" gắn với khuyến mãi")
    void itPrm02() throws Exception {
        var r = post(API, productDiscount("Giảm hè", now.minusMinutes(1), now.plusDays(2), productA), ownerSession);

        assertEquals(201, r.getStatus(), r.getContentAsString());
        int id = count("SELECT promotion_id FROM promotion");
        var n = db.queryForMap("SELECT * FROM notification WHERE user_id = ?", customer.id());
        assertEquals("Sản phẩm đang giảm giá", n.get("title"));
        assertEquals("\"Giảm hè\": giảm 20% cho 1 sản phẩm, áp dụng đến " + now.plusDays(2).format(SHOWN) + ".",
                n.get("message"));
        assertEquals("PROMOTION", n.get("type"));
        assertEquals("PRODUCT_SALE", n.get("related_entity_type"));
        assertEquals(id, ((Number) n.get("related_entity_id")).intValue());
        assertEquals(money(160_000), posPriceA());
    }

    @Test
    @DisplayName("IT-PRM-03: Tạo mã giảm giá bắt đầu ngay: lưu DB, khách nhận \"Mã giảm giá mới\" gắn với khuyến mãi")
    void itPrm03() throws Exception {
        var r = post(API, voucher("Giảm 30K", now.minusMinutes(1), now.plusDays(7)), ownerSession);

        assertEquals(201, r.getStatus(), r.getContentAsString());
        var row = db.queryForMap("SELECT * FROM promotion");
        int id = ((Number) row.get("promotion_id")).intValue();
        assertEquals("ORDER", row.get("apply_scope"));
        assertEquals(100, ((Number) row.get("usage_limit")).intValue());
        assertEquals(0, new BigDecimal("300000").compareTo((BigDecimal) row.get("min_order_value")));
        assertEquals(0, productsOf(id).size());
        var n = db.queryForMap("SELECT * FROM notification WHERE user_id = ?", customer.id());
        assertEquals("Mã giảm giá mới", n.get("title"));
        assertEquals("\"Giảm 30K\": giảm 30.000đ cho đơn từ 300.000đ, áp dụng đến " + now.plusDays(7).format(SHOWN)
                + ".", n.get("message"));
        assertEquals("PROMOTION", n.get("related_entity_type"));
        assertEquals(id, ((Number) n.get("related_entity_id")).intValue());
    }

    @Test
    @DisplayName("IT-PRM-04: Khách đã tắt thông báo khuyến mãi thì không nhận, khách khác vẫn nhận")
    void itPrm04() throws Exception {
        var muted = account("CUSTOMER", "Tran Thi Binh", "binh@thors.test");
        var off = put("/api/notifications/preferences", Map.of("promotion", false), login(muted));
        assertEquals(200, off.getStatus(), off.getContentAsString());

        var r = post(API, voucher("Giảm 30K", now.minusMinutes(1), now.plusDays(7)), ownerSession);

        assertEquals(201, r.getStatus(), r.getContentAsString());
        assertEquals(List.of("Mã giảm giá mới"), notificationTitles(customer.id()));
        assertTrue(notificationTitles(muted.id()).isEmpty());
    }

    @Test
    @DisplayName("IT-PRM-05: Sản phẩm đã thuộc khuyến mãi khác cùng thời gian: 400, không lưu, không thông báo")
    void itPrm05() throws Exception {
        promotion("PRODUCT", "Sale hè", "PERCENT", 10, now.minusDays(1), now.plusDays(5), "ACTIVE", null, productA);

        var r = post(API, productDiscount("Sale trùng", now.plusDays(1), now.plusDays(3), productA, productB),
                ownerSession);

        error(r, 400, "PROMOTION_PRODUCT_OVERLAP", "Có sản phẩm đang thuộc khuyến mãi “Sale hè” trong cùng thời gian.");
        assertEquals(1, promotionCount());
        assertTrue(notificationTitles(customer.id()).isEmpty());
    }

    @Test
    @DisplayName("IT-PRM-06: Sản phẩm đã ngừng bán (đối chiếu DB): 400, không lưu")
    void itPrm06() throws Exception {
        db.update("UPDATE product SET status = 'INACTIVE' WHERE product_id = ?", productB);

        var r = post(API, productDiscount("Sale sai", now.plusDays(1), now.plusDays(3), productA, productB),
                ownerSession);

        error(r, 400, "PROMOTION_PRODUCTS_INVALID",
                "Danh sách sản phẩm không hợp lệ hoặc có sản phẩm không còn hoạt động.");
        assertEquals(0, promotionCount());
        assertEquals(0, count("SELECT COUNT(*) FROM promotion_product"));
        assertTrue(notificationTitles(customer.id()).isEmpty());
    }

    @Test
    @DisplayName("IT-PRM-07: Ngày gửi lên sai định dạng: bị chặn khi đọc JSON, 400 INVALID_REQUEST")
    void itPrm07() throws Exception {
        var body = voucher("Giảm 30K", now.plusDays(1), now.plusDays(3));
        body.put("startDate", "15/12/2026 10:00");

        error(post(API, body, ownerSession), 400, "INVALID_REQUEST", "Thông tin gửi lên không đúng định dạng.");
        assertEquals(0, promotionCount());
    }

    @Test
    @DisplayName("IT-PRM-08: Mã giảm số tiền không nhỏ hơn giá trị đơn tối thiểu: 400, không lưu")
    void itPrm08() throws Exception {
        var body = voucher("Giảm 300K", now.plusDays(1), now.plusDays(3));
        body.put("discountValue", 300_000);

        error(post(API, body, ownerSession), 400, "PROMOTION_VALUE_INVALID",
                "Số tiền giảm phải nhỏ hơn giá trị đơn tối thiểu.");
        assertEquals(0, promotionCount());
    }

    @Test
    @DisplayName("IT-PRM-09: Thời gian bắt đầu trước lúc mở form tạo: 400, không lưu")
    void itPrm09() throws Exception {
        var body = voucher("Giảm 30K", now.minusHours(1), now.plusDays(3));

        error(post(API, body, ownerSession), 400, "PROMOTION_START_BEFORE_OPEN",
                "Bạn không thể đặt thời gian bắt đầu trước thời gian tạo mã.");
        assertEquals(0, promotionCount());
        assertTrue(notificationTitles(customer.id()).isEmpty());
    }

    // ------------------------------------------------------------------ Function: View promotions

    @Test
    @DisplayName("IT-PRM-10: Chủ cửa hàng xem mọi khuyến mãi, mới nhất trước, kèm lịch và các nút được phép")
    void itPrm10() throws Exception {
        int ended = promotion("ORDER", "Đã hết", "FIXED", 10_000, now.minusDays(5), now.minusDays(1), "ACTIVE", 10);
        int ongoing = promotion("PRODUCT", "Đang chạy", "PERCENT", 10, now.minusDays(1), now.plusDays(1), "ACTIVE", null,
                productA);
        int upcoming = promotion("ORDER", "Sắp tới", "FIXED", 20_000, now.plusDays(1), now.plusDays(2), "ACTIVE", 10);

        JsonNode list = body(get(API, ownerSession));

        assertEquals(List.of(upcoming, ongoing, ended), ids(list));
        assertEquals("UPCOMING", list.get(0).path("schedule").asText());
        assertTrue(list.get(0).path("canEdit").asBoolean());
        assertTrue(list.get(0).path("canDelete").asBoolean());
        assertEquals("ONGOING", list.get(1).path("schedule").asText());
        assertEquals("PRODUCT_DISCOUNT", list.get(1).path("type").asText());
        assertEquals(productA, list.get(1).path("productIds").get(0).asInt());
        assertTrue(list.get(1).path("canEndEarly").asBoolean());
        assertFalse(list.get(1).path("canEdit").asBoolean());
        assertEquals("ENDED", list.get(2).path("schedule").asText());
        assertFalse(list.get(2).path("canAdjust").asBoolean());
    }

    @Test
    @DisplayName("IT-PRM-11: Khách chỉ thấy mã giảm giá còn lượt và mình chưa dùng (đơn đã hủy không tính là đã dùng)")
    void itPrm11() throws Exception {
        var other = account("CUSTOMER", "Tran Thi Binh", "binh@thors.test");
        int open = runningVoucher("Còn dùng được", 5);
        int usedByMe = runningVoucher("Đã dùng", 5);
        int exhausted = runningVoucher("Hết lượt", 1);
        int cancelledUse = runningVoucher("Đơn đã hủy", 5);
        promotion("ORDER", "Đang tắt", "FIXED", 10_000, now.minusDays(1), now.plusDays(3), "INACTIVE", 5);
        promotion("PRODUCT", "Giảm sản phẩm", "PERCENT", 10, now.minusDays(1), now.plusDays(3), "ACTIVE", null, productA);
        order(customer.id(), "Online", "DELIVERED", usedByMe, 400_000, 10_000);
        order(other.id(), "Online", "PENDING_CONFIRMATION", exhausted, 400_000, 10_000);
        order(customer.id(), "Online", "CANCELLED", cancelledUse, 400_000, 10_000);

        JsonNode list = body(get(API, customerSession));

        assertEquals(List.of(cancelledUse, open), ids(list).stream().sorted((a, b) -> b - a).toList());
        list.forEach(p -> assertEquals("ORDER_VOUCHER", p.path("type").asText()));
    }

    @Test
    @DisplayName("IT-PRM-12: Trang shop chưa đăng nhập thấy mọi mã còn lượt (không lọc theo khách)")
    void itPrm12() throws Exception {
        int open = runningVoucher("Còn dùng được", 5);
        int usedByCustomer = runningVoucher("Khách An đã dùng", 5);
        int exhausted = runningVoucher("Hết lượt", 1);
        order(customer.id(), "Online", "DELIVERED", usedByCustomer, 400_000, 10_000);
        order(customer.id(), "Online", "DELIVERED", exhausted, 400_000, 10_000);

        var r = get("/api/shop/vouchers", null);

        assertEquals(200, r.getStatus(), r.getContentAsString());
        assertEquals(List.of(usedByCustomer, open), ids(body(r)).stream().sorted((a, b) -> b - a).toList());
    }

    @Test
    @DisplayName("IT-PRM-13: Xem chi tiết có số lượt đã dùng, không tính đơn hủy")
    void itPrm13() throws Exception {
        int id = runningVoucher("Giảm 10K", 5);
        order(customer.id(), "Online", "DELIVERED", id, 400_000, 10_000);
        order(customer.id(), "Online", "SHIPPING", id, 400_000, 10_000);
        order(customer.id(), "Online", "CANCELLED", id, 400_000, 10_000);

        JsonNode detail = body(get(API + "/" + id, ownerSession));

        assertEquals("Giảm 10K", detail.path("name").asText());
        assertEquals(2, detail.path("usedCount").asInt());
        assertEquals(5, detail.path("usageLimit").asInt());
        assertEquals("ONGOING", detail.path("schedule").asText());
    }

    @Test
    @DisplayName("IT-PRM-14: Xem chi tiết khuyến mãi không tồn tại: 404")
    void itPrm14() throws Exception {
        error(get(API + "/999999", ownerSession), 404, "PROMOTION_NOT_FOUND", "Không tìm thấy khuyến mãi.");
    }

    // ------------------------------------------------------------------ Function: Edit promotion

    @Test
    @DisplayName("IT-PRM-15: Sửa khuyến mãi sắp diễn ra: DB cập nhật, danh sách sản phẩm được thay mới")
    void itPrm15() throws Exception {
        int id = promotion("PRODUCT", "Sale cũ", "PERCENT", 10, now.plusDays(1), now.plusDays(3), "ACTIVE", null,
                productA);

        var r = put(API + "/" + id, productDiscount("Sale mới", now.plusDays(2), now.plusDays(4), productB), ownerSession);

        assertEquals(204, r.getStatus(), r.getContentAsString());
        var row = db.queryForMap("SELECT * FROM promotion WHERE promotion_id = ?", id);
        assertEquals("Sale mới", row.get("name"));
        assertEquals(0, new BigDecimal("20").compareTo((BigDecimal) row.get("discount_value")));
        assertEquals(now.plusDays(2), time("start_date", id));
        assertEquals(now.plusDays(4), time("end_date", id));
        assertEquals(List.of(productB), productsOf(id));
    }

    @Test
    @DisplayName("IT-PRM-16: Không sửa được khuyến mãi đã bắt đầu")
    void itPrm16() throws Exception {
        int id = promotion("PRODUCT", "Đang chạy", "PERCENT", 10, now.minusDays(1), now.plusDays(3), "ACTIVE", null,
                productA);

        var r = put(API + "/" + id, productDiscount("Đổi tên", now.plusDays(1), now.plusDays(3), productB), ownerSession);

        error(r, 400, "PROMOTION_STARTED", "Khuyến mãi đã bắt đầu nên không thể chỉnh sửa.");
        assertEquals("Đang chạy", string("SELECT name FROM promotion WHERE promotion_id = ?", id));
        assertEquals(List.of(productA), productsOf(id));
    }

    @Test
    @DisplayName("IT-PRM-17: Không đổi được loại khuyến mãi khi sửa")
    void itPrm17() throws Exception {
        int id = promotion("PRODUCT", "Sale cũ", "PERCENT", 10, now.plusDays(1), now.plusDays(3), "ACTIVE", null,
                productA);

        var r = put(API + "/" + id, voucher("Thành mã", now.plusDays(1), now.plusDays(3)), ownerSession);

        error(r, 400, "PROMOTION_TYPE_LOCKED", "Không thể đổi loại khuyến mãi.");
        assertEquals("PRODUCT", string("SELECT apply_scope FROM promotion WHERE promotion_id = ?", id));
        assertEquals(List.of(productA), productsOf(id));
    }

    // ------------------------------------------------------------------ Function: Extend a running promotion

    @Test
    @DisplayName("IT-PRM-18: Gia hạn và tăng lượt mã đang chạy: DB cập nhật")
    void itPrm18() throws Exception {
        int id = runningVoucher("Giảm 10K", 5);
        order(customer.id(), "Online", "DELIVERED", id, 400_000, 10_000);
        order(customer.id(), "Online", "SHIPPING", id, 400_000, 10_000);

        var r = patch(API + "/" + id + "/adjust", Map.of("endDate", now.plusDays(10).toString(), "usageLimit", 20),
                ownerSession);

        assertEquals(204, r.getStatus(), r.getContentAsString());
        assertEquals(20, count("SELECT usage_limit FROM promotion WHERE promotion_id = ?", id));
        assertEquals(now.plusDays(10), time("end_date", id));
        assertEquals(18, body(get(API + "/" + id + "/orders", ownerSession)).path("remaining").asInt());
    }

    @Test
    @DisplayName("IT-PRM-19: Giảm lượt dùng xuống dưới số lượt đã dùng: 400, DB giữ nguyên")
    void itPrm19() throws Exception {
        int id = runningVoucher("Giảm 10K", 5);
        order(customer.id(), "Online", "DELIVERED", id, 400_000, 10_000);
        order(customer.id(), "Online", "SHIPPING", id, 400_000, 10_000);

        var r = patch(API + "/" + id + "/adjust", Map.of("usageLimit", 1), ownerSession);

        error(r, 400, "PROMOTION_USAGE_LIMIT_INVALID",
                "Giới hạn lượt dùng phải từ 1 trở lên và không nhỏ hơn số lượt đã dùng (2).");
        assertEquals(5, count("SELECT usage_limit FROM promotion WHERE promotion_id = ?", id));
    }

    @Test
    @DisplayName("IT-PRM-20: Rút ngắn thời gian kết thúc khi đang chạy: 400, DB giữ nguyên")
    void itPrm20() throws Exception {
        int id = runningVoucher("Giảm 10K", 5);

        var r = patch(API + "/" + id + "/adjust", Map.of("endDate", now.plusDays(1).toString()), ownerSession);

        error(r, 400, "PROMOTION_END_INVALID", "Chỉ được gia hạn, thời gian kết thúc mới phải sau thời gian cũ.");
        assertEquals(now.plusDays(3), time("end_date", id));
    }

    // ------------------------------------------------------------------ Function: Turn a promotion on / off

    @Test
    @DisplayName("IT-PRM-21: Tắt mã giảm giá sắp diễn ra: lưu INACTIVE, khách không còn thấy mã")
    void itPrm21() throws Exception {
        int id = promotion("ORDER", "Sắp tới", "FIXED", 10_000, now.plusDays(1), now.plusDays(3), "ACTIVE", 5);
        assertEquals(List.of(id), ids(body(get(API, customerSession))));

        var r = patch(API + "/" + id + "/status", Map.of("status", "INACTIVE"), ownerSession);

        assertEquals(204, r.getStatus(), r.getContentAsString());
        assertEquals("INACTIVE", statusOf(id));
        assertEquals(0, body(get(API, customerSession)).size());
    }

    @Test
    @DisplayName("IT-PRM-22: Không tắt được khuyến mãi đang chạy (phải dùng Kết thúc sớm)")
    void itPrm22() throws Exception {
        int id = runningVoucher("Đang chạy", 5);

        var r = patch(API + "/" + id + "/status", Map.of("status", "INACTIVE"), ownerSession);

        error(r, 400, "PROMOTION_RUNNING", "Khuyến mãi đang diễn ra nên không thể tắt. Hãy dùng Kết thúc sớm.");
        assertEquals("ACTIVE", statusOf(id));
    }

    @Test
    @DisplayName("IT-PRM-23: Bật lại giảm giá sản phẩm bị trùng với khuyến mãi khác đang bật: 400, vẫn tắt")
    void itPrm23() throws Exception {
        promotion("PRODUCT", "Sale hè", "PERCENT", 10, now.minusDays(1), now.plusDays(5), "ACTIVE", null, productA);
        int off = promotion("PRODUCT", "Sale tắt", "PERCENT", 15, now.plusDays(1), now.plusDays(3), "INACTIVE", null,
                productA);

        var r = patch(API + "/" + off + "/status", Map.of("status", "ACTIVE"), ownerSession);

        error(r, 400, "PROMOTION_PRODUCT_OVERLAP", "Có sản phẩm đang thuộc khuyến mãi “Sale hè” trong cùng thời gian.");
        assertEquals("INACTIVE", statusOf(off));
    }

    // ------------------------------------------------------------------ Function: End a promotion early

    @Test
    @DisplayName("IT-PRM-24: Kết thúc sớm giảm giá đang chạy: ngày kết thúc là lúc bấm, giá tại quầy trở về giá gốc")
    void itPrm24() throws Exception {
        int id = promotion("PRODUCT", "Đang chạy", "PERCENT", 10, now.minusDays(1), now.plusDays(3), "ACTIVE", null,
                productA);
        assertEquals(money(180_000), posPriceA());

        var r = post(API + "/" + id + "/end", null, ownerSession);

        assertEquals(204, r.getStatus(), r.getContentAsString());
        LocalDateTime end = time("end_date", id);
        assertFalse(end.isBefore(now));
        assertFalse(end.isAfter(ShopTime.now()));
        assertEquals("ENDED", body(get(API + "/" + id, ownerSession)).path("schedule").asText());
        assertEquals(money(200_000), posPriceA());
    }

    @Test
    @DisplayName("IT-PRM-25: Kết thúc sớm khuyến mãi chưa bắt đầu: 400")
    void itPrm25() throws Exception {
        int id = promotion("ORDER", "Sắp tới", "FIXED", 10_000, now.plusDays(1), now.plusDays(3), "ACTIVE", 5);

        error(post(API + "/" + id + "/end", null, ownerSession), 400, "PROMOTION_NOT_RUNNING",
                "Chỉ kết thúc sớm được khuyến mãi đang diễn ra.");
        assertEquals(now.plusDays(3), time("end_date", id));
    }

    // ------------------------------------------------------------------ Function: Delete a promotion

    @Test
    @DisplayName("IT-PRM-26: Xóa khuyến mãi sắp diễn ra chưa có đơn: xóa khỏi DB cùng danh sách sản phẩm")
    void itPrm26() throws Exception {
        int id = promotion("PRODUCT", "Chưa dùng", "PERCENT", 10, now.plusDays(1), now.plusDays(3), "ACTIVE", null,
                productA);

        var r = delete(API + "/" + id, ownerSession);

        assertEquals(204, r.getStatus(), r.getContentAsString());
        assertEquals(0, promotionCount());
        assertEquals(0, productsOf(id).size());
    }

    @Test
    @DisplayName("IT-PRM-27: Không xóa được khuyến mãi đã có dòng đơn hàng gắn với nó")
    void itPrm27() throws Exception {
        int id = promotion("PRODUCT", "Có đơn", "PERCENT", 10, now.plusDays(5), now.plusDays(7), "ACTIVE", null,
                productB);
        orderItem(order(customer.id(), "Online", "DELIVERED", null, 135_000, 0), variantB, 1, 135_000, 150_000, id);

        var r = delete(API + "/" + id, ownerSession);

        error(r, 400, "PROMOTION_NOT_DELETABLE", "Chỉ xóa được khuyến mãi sắp diễn ra và chưa có đơn nào sử dụng.");
        assertEquals(1, promotionCount());
        assertEquals(List.of(productB), productsOf(id));
    }

    // ------------------------------------------------------------------ Function: Promotion price in other modules

    @Test
    @DisplayName("IT-PRM-28: Giá bán tại quầy áp giảm giá đang chạy; giảm giá đang tắt không áp")
    void itPrm28() throws Exception {
        int running = promotion("PRODUCT", "Giảm 20%", "PERCENT", 20, now.minusDays(1), now.plusDays(3), "ACTIVE", null,
                productA);
        promotion("PRODUCT", "Đang tắt", "FIXED", 50_000, now.minusDays(1), now.plusDays(3), "INACTIVE", null, productB);

        JsonNode variants = body(get("/api/sales/in-store/prices/" + productA, ownerSession));
        JsonNode prices = body(get("/api/sales/in-store/prices", ownerSession));

        assertEquals(money(160_000), money(variants.path(String.valueOf(variantA)).path("price")));
        assertEquals(10, variants.path(String.valueOf(variantA)).path("available").asInt());
        JsonNode a = prices.path(String.valueOf(variantA));
        assertEquals(money(200_000), money(a.path("originalPrice")));
        assertEquals(money(160_000), money(a.path("price")));
        assertEquals(running, a.path("promotionId").asInt());
        JsonNode b = prices.path(String.valueOf(variantB));
        assertEquals(money(150_000), money(b.path("price")));
        assertTrue(b.path("promotionId").isNull());
    }

    @Test
    @DisplayName("IT-PRM-29: Giỏ hàng của khách hiện giá sau giảm; giảm giá đang tắt không áp")
    void itPrm29() throws Exception {
        promotion("PRODUCT", "Giảm 20%", "PERCENT", 20, now.minusDays(1), now.plusDays(3), "ACTIVE", null, productA);
        promotion("PRODUCT", "Đang tắt", "FIXED", 50_000, now.minusDays(1), now.plusDays(3), "INACTIVE", null, productB);
        assertEquals(201, post("/api/cart/items", Map.of("detailId", variantA, "quantity", 1), customerSession).getStatus());
        assertEquals(201, post("/api/cart/items", Map.of("detailId", variantB, "quantity", 1), customerSession).getStatus());

        JsonNode cart = body(get("/api/cart", customerSession)).path("items");

        assertEquals(2, cart.size());
        for (JsonNode item : cart) {
            long expected = column(item, "detailId").asInt() == variantA ? 160_000 : 150_000;
            assertEquals(money(expected), money(item.path("salePrice")), item.toString());
        }
    }

    @Test
    @DisplayName("IT-PRM-30: Trang khuyến mãi của shop (chưa đăng nhập) chỉ liệt kê sản phẩm đang giảm, kèm giá sau giảm")
    void itPrm30() throws Exception {
        promotion("PRODUCT", "Giảm 20%", "PERCENT", 20, now.minusDays(1), now.plusDays(3), "ACTIVE", null, productA);
        promotion("PRODUCT", "Đang tắt", "FIXED", 50_000, now.minusDays(1), now.plusDays(3), "INACTIVE", null, productB);

        JsonNode shop = body(get("/api/shop/promotions", null)).path("items");

        assertEquals(1, shop.size());
        assertEquals(productA, column(shop.get(0), "productId").asInt());
        assertEquals("Giảm 20%", column(shop.get(0), "promotionName").asText());
        assertEquals(money(160_000), money(shop.get(0).path("salePrice")));
        assertEquals("-20%", shop.get(0).path("discountLabel").asText());
    }

    // ------------------------------------------------------------------ Function: Promotion reports

    @Test
    @DisplayName("IT-PRM-31: Báo cáo mã giảm giá: liệt kê mọi đơn, tổng tiền giảm và doanh thu không tính đơn hủy")
    void itPrm31() throws Exception {
        int id = promotion("ORDER", "Giảm 30K", "FIXED", 30_000, now.minusDays(2), now.plusDays(3), "ACTIVE", 10);
        order(customer.id(), "Online", "DELIVERED", id, 400_000, 30_000);
        order(customer.id(), "Online", "SHIPPING", id, 500_000, 30_000);
        order(customer.id(), "Online", "CANCELLED", id, 600_000, 30_000);

        JsonNode report = body(get(API + "/" + id + "/orders", ownerSession));

        assertEquals(2, report.path("orderCount").asInt());
        assertEquals(money(60_000), money(report.path("discountTotal")));
        assertEquals(money(840_000), money(report.path("revenue")));
        assertEquals(8, report.path("remaining").asInt());
        assertEquals(3, report.path("orders").size());
        assertEquals("Nguyen Van An", report.path("orders").get(0).path("customerName").asText());
    }

    @Test
    @DisplayName("IT-PRM-32: Báo cáo giảm giá sản phẩm tính cả đơn bán tại quầy thật, chỉ đơn đã thanh toán")
    void itPrm32() throws Exception {
        int id = discountWithSales();
        assertEquals(2, count("SELECT COUNT(*) FROM order_item oi JOIN orders o ON o.order_id = oi.order_id"
                + " WHERE o.order_type = 'In-Store' AND oi.promotion_id = ?", id));

        JsonNode all = body(get(API + "/" + id + "/sales", ownerSession));

        assertEquals(2, all.path("orderCount").asInt());
        assertEquals(3, all.path("quantity").asInt());
        assertEquals(money(120_000), money(all.path("discountTotal")));
        assertEquals(money(480_000), money(all.path("revenue")));
    }

    @Test
    @DisplayName("IT-PRM-33: Báo cáo giảm giá sản phẩm lọc theo kênh In-Store")
    void itPrm33() throws Exception {
        int id = discountWithSales();

        JsonNode inStore = body(get(API + "/" + id + "/sales?channel=In-Store", ownerSession));

        assertEquals(1, inStore.path("orderCount").asInt());
        assertEquals(1, inStore.path("quantity").asInt());
        assertEquals("In-Store", inStore.path("orders").get(0).path("orderType").asText());
        assertEquals(money(40_000), money(inStore.path("discountTotal")));
        assertEquals(money(160_000), money(inStore.path("revenue")));
    }

    @Test
    @DisplayName("IT-PRM-34: Báo cáo giảm giá sản phẩm với kênh không hỗ trợ: 400")
    void itPrm34() throws Exception {
        int id = promotion("PRODUCT", "Giảm 20%", "PERCENT", 20, now.minusDays(2), now.plusDays(3), "ACTIVE", null,
                productA);

        error(get(API + "/" + id + "/sales?channel=Shopee", ownerSession), 400, "PROMOTION_CHANNEL_INVALID",
                "Kênh bán chỉ được là Online, In-Store hoặc Facebook.");
    }

    @Test
    @DisplayName("IT-PRM-35: Xem một đơn trong báo cáo mã giảm giá: tiền hàng, tiền giảm, các dòng hàng")
    void itPrm35() throws Exception {
        int id = promotion("ORDER", "Giảm 30K", "FIXED", 30_000, now.minusDays(2), now.plusDays(3), "ACTIVE", 10);
        int used = order(customer.id(), "Online", "DELIVERED", id, 400_000, 30_000);
        orderItem(used, variantA, 2, 200_000, 200_000, null);

        JsonNode detail = body(get(API + "/" + id + "/orders/" + used, ownerSession));

        assertEquals(used, detail.path("orderId").asInt());
        assertEquals("Online", detail.path("orderType").asText());
        assertEquals("Nguyen Van An", detail.path("customerName").asText());
        assertEquals("DELIVERED", detail.path("orderStatus").asText());
        assertEquals(money(400_000), money(detail.path("itemsAmount")));
        assertEquals(money(30_000), money(detail.path("voucherDiscount")));
        assertEquals(money(0), money(detail.path("otherDiscount")));
        assertEquals(money(370_000), money(detail.path("totalAmount")));
        assertEquals(1, detail.path("items").size());
        JsonNode line = detail.path("items").get(0);
        assertEquals(2, line.path("quantity").asInt());
        assertEquals(money(200_000), money(line.path("unitPrice")));
        assertFalse(line.path("promoted").asBoolean());
    }

    @Test
    @DisplayName("IT-PRM-36: Xem đơn không dùng mã trong báo cáo mã giảm giá: 404")
    void itPrm36() throws Exception {
        int id = promotion("ORDER", "Giảm 30K", "FIXED", 30_000, now.minusDays(2), now.plusDays(3), "ACTIVE", 10);
        int other = order(customer.id(), "Online", "DELIVERED", null, 150_000, 0);

        error(get(API + "/" + id + "/orders/" + other, ownerSession), 404, "PROMOTION_ORDER_NOT_FOUND",
                "Không tìm thấy đơn dùng khuyến mãi này.");
    }

    @Test
    @DisplayName("IT-PRM-37: Giá nhập lấy theo lần nhập kho đã xác nhận gần nhất của từng biến thể đang bán")
    void itPrm37() throws Exception {
        int variantA2 = variant(productA, "L", "Đen", 220_000, 5);
        db.update("UPDATE product_detail SET status = 'INACTIVE' WHERE detail_id = ?", variantA2);
        LocalDateTime utc = ShopTime.nowUtc().truncatedTo(ChronoUnit.SECONDS);
        receipt("CONFIRMED", utc.minusDays(2), variantA, 90_000);
        receipt("CONFIRMED", utc.minusDays(1), variantA, 100_000);
        receipt("CONFIRMED", utc.minusDays(1), variantA2, 120_000);
        receipt("CONFIRMED", utc.minusDays(1), variantB, 80_000);
        receipt("DRAFT", null, variantB, 1_000);

        JsonNode costs = body(get(API + "/product-costs", ownerSession));

        assertEquals(2, costs.size());
        JsonNode a = costs.get(0);
        assertEquals(productA, a.path("productId").asInt());
        assertEquals(money(100_000), money(a.path("minCost")));
        assertEquals(money(120_000), money(a.path("maxCost")));
        assertEquals(1, a.path("variants").size());
        assertEquals(money(200_000), money(a.path("variants").get(0).path("price")));
        assertEquals(money(100_000), money(a.path("variants").get(0).path("cost")));
        JsonNode b = costs.get(1);
        assertEquals(productB, b.path("productId").asInt());
        assertEquals(money(80_000), money(b.path("minCost")));
        assertEquals(money(80_000), money(b.path("maxCost")));
    }

    // ------------------------------------------------------------------ Function: Access control

    @Test
    @DisplayName("IT-PRM-38: Thành viên gia đình không xem, không tạo được khuyến mãi: 403")
    void itPrm38() throws Exception {
        var family = login(account("FAMILY_MEMBER", "Thanh Vien", "family@thors.test"));

        error(get(API, family), 403, "FORBIDDEN", FORBIDDEN);
        error(post(API, voucher("Giảm 30K", now.plusDays(1), now.plusDays(3)), family), 403, "FORBIDDEN", FORBIDDEN);
        assertEquals(0, promotionCount());
    }

    @Test
    @DisplayName("IT-PRM-39: Khách hàng không tạo được khuyến mãi: 403")
    void itPrm39() throws Exception {
        error(post(API, voucher("Giảm 30K", now.plusDays(1), now.plusDays(3)), customerSession), 403, "FORBIDDEN",
                FORBIDDEN);
        assertEquals(0, promotionCount());
    }

    @Test
    @DisplayName("IT-PRM-40: Chưa đăng nhập gọi API khuyến mãi: 401")
    void itPrm40() throws Exception {
        error(get(API, null), 401, "UNAUTHENTICATED", "Vui lòng đăng nhập.");
        error(send(MockMvcRequestBuilders.post(API).contentType(MediaType.APPLICATION_JSON).content("{}"), null),
                401, "UNAUTHENTICATED", "Vui lòng đăng nhập.");
        assertEquals(0, promotionCount());
        assertNull(db.queryForObject("SELECT MAX(promotion_id) FROM promotion", Integer.class));
    }
}
