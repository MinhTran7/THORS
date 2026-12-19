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
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;

/**
 * Integration test Khuyến mãi (Report-5.2, tab Promotion): gọi API /api/promotions qua MockMvc với phiên đăng nhập
 * thật → PromotionService / PromotionReportService / PromotionNotifier → MySQL (H2). Ngày khuyến mãi theo giờ Việt
 * Nam (ShopTime), ngày đơn hàng theo UTC.
 */
@DisplayName("Integration test - Khuyến mãi")
class PromotionIntegrationTest extends IntegrationTestBase {
    static final String API = "/api/promotions";

    /**
     * H2 không hiểu khóa đọc "FOR SHARE" của MySQL 8 (PromotionRepository.countUsage / countUsageBy) và không cho
     * FOR UPDATE với COUNT: chỉ trong test này bỏ khóa đọc (kết quả đếm như nhau). Không sửa src/main và nền chung.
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

        // Bỏ "FOR SHARE" trong mọi câu prepareStatement
        static Connection wrap(Connection target) {
            return (Connection) Proxy.newProxyInstance(ForShareDataSource.class.getClassLoader(),
                    new Class<?>[] {Connection.class}, (p, m, args) -> {
                        if (m.getName().equals("prepareStatement") && args[0] instanceof String sql) {
                            args[0] = sql.replace(" FOR SHARE", "");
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

    // Chủ cửa hàng, 1 khách hàng, 2 sản phẩm đang bán (A giá 200.000đ, B giá 150.000đ)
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

    int promotionCount() {
        return count("SELECT COUNT(*) FROM promotion");
    }

    List<Integer> productsOf(int promotionId) {
        return db.queryForList("SELECT product_id FROM promotion_product WHERE promotion_id = ? ORDER BY product_id",
                Integer.class, promotionId);
    }

    // Đọc cột ngày giờ của khuyến mãi đúng như đang lưu trong DB (giờ Việt Nam)
    LocalDateTime time(String column, int promotionId) {
        return db.queryForObject("SELECT " + column + " FROM promotion WHERE promotion_id = ?", LocalDateTime.class,
                promotionId);
    }

    static BigDecimal money(JsonNode n) {
        return n.decimalValue().stripTrailingZeros();
    }

    static BigDecimal money(long v) {
        return BigDecimal.valueOf(v).stripTrailingZeros();
    }

    // ------------------------------------------------------------------ Tạo khuyến mãi

    @Test
    @DisplayName("IT-PRM-01: Tạo giảm giá sản phẩm bắt đầu ngày mai: lưu DB, khách nhận thông báo \"Sắp có giảm giá sản phẩm\"")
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
        assertTrue(notificationMessages(customer.id()).get(0).startsWith("\"Sale cuối tuần\": giảm 20% cho 2 sản phẩm, từ "));
        assertEquals(0, count("SELECT COUNT(*) FROM notification WHERE related_entity_type IS NOT NULL"));
        assertTrue(notificationTitles(owner.id()).isEmpty());
    }

    @Test
    @DisplayName("IT-PRM-02: Tạo mã giảm giá bắt đầu ngay: khách nhận \"Mã giảm giá mới\" gắn với khuyến mãi")
    void itPrm02() throws Exception {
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
        assertEquals("PROMOTION", n.get("type"));
        assertEquals("PROMOTION", n.get("related_entity_type"));
        assertEquals(id, ((Number) n.get("related_entity_id")).intValue());
    }

    @Test
    @DisplayName("IT-PRM-03: Sản phẩm đã thuộc khuyến mãi khác cùng thời gian: báo lỗi, không lưu, không gửi thông báo")
    void itPrm03() throws Exception {
        promotion("PRODUCT", "Sale hè", "PERCENT", 10, now.minusDays(1), now.plusDays(5), "ACTIVE", null, productA);

        var r = post(API, productDiscount("Sale trùng", now.plusDays(1), now.plusDays(3), productA, productB),
                ownerSession);

        error(r, 400, "PROMOTION_PRODUCT_OVERLAP", "Có sản phẩm đang thuộc khuyến mãi “Sale hè” trong cùng thời gian.");
        assertEquals(1, promotionCount());
        assertTrue(notificationTitles(customer.id()).isEmpty());
    }

    @Test
    @DisplayName("IT-PRM-04: Dữ liệu sai (giảm 150%, sản phẩm ngừng bán) bị từ chối, DB không đổi")
    void itPrm04() throws Exception {
        var percent = productDiscount("Sale sai", now.plusDays(1), now.plusDays(3), productA);
        percent.put("discountValue", 150);
        db.update("UPDATE product SET status = 'INACTIVE' WHERE product_id = ?", productB);
        var inactive = productDiscount("Sale sai", now.plusDays(1), now.plusDays(3), productB);

        error(post(API, percent, ownerSession), 400, "PROMOTION_PERCENT_INVALID",
                "Phần trăm giảm tối đa 100% và tối đa 2 chữ số thập phân.");
        error(post(API, inactive, ownerSession), 400, "PROMOTION_PRODUCTS_INVALID",
                "Danh sách sản phẩm không hợp lệ hoặc có sản phẩm không còn hoạt động.");
        assertEquals(0, promotionCount());
        assertEquals(0, count("SELECT COUNT(*) FROM promotion_product"));
    }

    @Test
    @DisplayName("IT-PRM-05: Ngày sai định dạng bị trả 400 INVALID_REQUEST")
    void itPrm05() throws Exception {
        var body = voucher("Giảm 30K", now.plusDays(1), now.plusDays(3));
        body.put("startDate", "15/12/2026 10:00");

        error(post(API, body, ownerSession), 400, "INVALID_REQUEST", "Thông tin gửi lên không đúng định dạng.");
        assertEquals(0, promotionCount());
    }

    // ------------------------------------------------------------------ Xem khuyến mãi

    @Test
    @DisplayName("IT-PRM-06: Chủ cửa hàng xem mọi khuyến mãi, mới nhất trước, kèm lịch và các nút được phép")
    void itPrm06() throws Exception {
        int ended = promotion("ORDER", "Đã hết", "FIXED", 10_000, now.minusDays(5), now.minusDays(1), "ACTIVE", 10);
        int ongoing = promotion("PRODUCT", "Đang chạy", "PERCENT", 10, now.minusDays(1), now.plusDays(1), "ACTIVE", null,
                productA);
        int upcoming = promotion("ORDER", "Sắp tới", "FIXED", 20_000, now.plusDays(1), now.plusDays(2), "ACTIVE", 10);

        JsonNode list = body(get(API, ownerSession));

        assertEquals(3, list.size());
        assertEquals(List.of(upcoming, ongoing, ended),
                List.of(list.get(0).path("promotionId").asInt(), list.get(1).path("promotionId").asInt(),
                        list.get(2).path("promotionId").asInt()));
        assertEquals("UPCOMING", list.get(0).path("schedule").asText());
        assertTrue(list.get(0).path("canEdit").asBoolean());
        assertTrue(list.get(0).path("canDelete").asBoolean());
        assertEquals("ONGOING", list.get(1).path("schedule").asText());
        assertTrue(list.get(1).path("canEndEarly").asBoolean());
        assertFalse(list.get(1).path("canEdit").asBoolean());
        assertEquals("PRODUCT_DISCOUNT", list.get(1).path("type").asText());
        assertEquals(productA, list.get(1).path("productIds").get(0).asInt());
        assertEquals("ENDED", list.get(2).path("schedule").asText());
        assertFalse(list.get(2).path("canAdjust").asBoolean());
    }

    @Test
    @DisplayName("IT-PRM-07: Khách chỉ thấy mã giảm giá còn lượt và mình chưa dùng")
    void itPrm07() throws Exception {
        var other = account("CUSTOMER", "Tran Thi Binh", "binh@thors.test");
        int open = promotion("ORDER", "Còn dùng được", "FIXED", 10_000, now.minusDays(1), now.plusDays(3), "ACTIVE", 5);
        int usedByMe = promotion("ORDER", "Đã dùng", "FIXED", 10_000, now.minusDays(1), now.plusDays(3), "ACTIVE", 5);
        int exhausted = promotion("ORDER", "Hết lượt", "FIXED", 10_000, now.minusDays(1), now.plusDays(3), "ACTIVE", 1);
        int cancelledUse = promotion("ORDER", "Đơn đã hủy", "FIXED", 10_000, now.minusDays(1), now.plusDays(3), "ACTIVE",
                5);
        promotion("ORDER", "Đang tắt", "FIXED", 10_000, now.minusDays(1), now.plusDays(3), "INACTIVE", 5);
        promotion("PRODUCT", "Giảm sản phẩm", "PERCENT", 10, now.minusDays(1), now.plusDays(3), "ACTIVE", null, productA);
        order(customer.id(), "Online", "DELIVERED", usedByMe, 400_000, 10_000);
        order(other.id(), "Online", "PENDING_CONFIRMATION", exhausted, 400_000, 10_000);
        order(customer.id(), "Online", "CANCELLED", cancelledUse, 400_000, 10_000);

        JsonNode list = body(get(API, customerSession));

        List<Integer> ids = new ArrayList<>();
        list.forEach(p -> ids.add(p.path("promotionId").asInt()));
        assertEquals(List.of(cancelledUse, open), ids.stream().sorted((a, b) -> b - a).toList());
        list.forEach(p -> assertEquals("ORDER_VOUCHER", p.path("type").asText()));
    }

    @Test
    @DisplayName("IT-PRM-08: Xem chi tiết có số lượt đã dùng (không tính đơn hủy); id không có thì 404")
    void itPrm08() throws Exception {
        int id = promotion("ORDER", "Giảm 10K", "FIXED", 10_000, now.minusDays(1), now.plusDays(3), "ACTIVE", 5);
        order(customer.id(), "Online", "DELIVERED", id, 400_000, 10_000);
        order(customer.id(), "Online", "SHIPPING", id, 400_000, 10_000);
        order(customer.id(), "Online", "CANCELLED", id, 400_000, 10_000);

        JsonNode detail = body(get(API + "/" + id, ownerSession));

        assertEquals("Giảm 10K", detail.path("name").asText());
        assertEquals(2, detail.path("usedCount").asInt());
        assertEquals(5, detail.path("usageLimit").asInt());
        assertEquals("ONGOING", detail.path("schedule").asText());
        error(get(API + "/999999", ownerSession), 404, "PROMOTION_NOT_FOUND", "Không tìm thấy khuyến mãi.");
    }

    // ------------------------------------------------------------------ Sửa, gia hạn, bật/tắt, kết thúc, xóa

    @Test
    @DisplayName("IT-PRM-09: Sửa khuyến mãi sắp diễn ra: DB cập nhật, danh sách sản phẩm được thay mới")
    void itPrm09() throws Exception {
        int id = promotion("PRODUCT", "Sale cũ", "PERCENT", 10, now.plusDays(1), now.plusDays(3), "ACTIVE", null,
                productA);
        var body = productDiscount("Sale mới", now.plusDays(2), now.plusDays(4), productB);

        var r = put(API + "/" + id, body, ownerSession);

        assertEquals(204, r.getStatus(), r.getContentAsString());
        var row = db.queryForMap("SELECT * FROM promotion WHERE promotion_id = ?", id);
        assertEquals("Sale mới", row.get("name"));
        assertEquals(0, new BigDecimal("20").compareTo((BigDecimal) row.get("discount_value")));
        assertEquals(now.plusDays(2), time("start_date", id));
        assertEquals(List.of(productB), productsOf(id));
    }

    @Test
    @DisplayName("IT-PRM-10: Không sửa được khuyến mãi đã bắt đầu")
    void itPrm10() throws Exception {
        int id = promotion("PRODUCT", "Đang chạy", "PERCENT", 10, now.minusDays(1), now.plusDays(3), "ACTIVE", null,
                productA);

        var r = put(API + "/" + id, productDiscount("Đổi tên", now.plusDays(1), now.plusDays(3), productB), ownerSession);

        error(r, 400, "PROMOTION_STARTED", "Khuyến mãi đã bắt đầu nên không thể chỉnh sửa.");
        assertEquals("Đang chạy", string("SELECT name FROM promotion WHERE promotion_id = ?", id));
        assertEquals(List.of(productA), productsOf(id));
    }

    @Test
    @DisplayName("IT-PRM-11: Gia hạn và tăng lượt mã đang chạy; giảm lượt dưới số đã dùng bị từ chối")
    void itPrm11() throws Exception {
        int id = promotion("ORDER", "Giảm 10K", "FIXED", 10_000, now.minusDays(1), now.plusDays(3), "ACTIVE", 5);
        order(customer.id(), "Online", "DELIVERED", id, 400_000, 10_000);
        order(customer.id(), "Online", "SHIPPING", id, 400_000, 10_000);
        LocalDateTime newEnd = now.plusDays(10);

        var ok = patch(API + "/" + id + "/adjust", Map.of("endDate", newEnd.toString(), "usageLimit", 20), ownerSession);
        var low = patch(API + "/" + id + "/adjust", Map.of("usageLimit", 1), ownerSession);

        assertEquals(204, ok.getStatus(), ok.getContentAsString());
        error(low, 400, "PROMOTION_USAGE_LIMIT_INVALID",
                "Giới hạn lượt dùng phải từ 1 trở lên và không nhỏ hơn số lượt đã dùng (2).");
        var row = db.queryForMap("SELECT * FROM promotion WHERE promotion_id = ?", id);
        assertEquals(20, ((Number) row.get("usage_limit")).intValue());
        assertEquals(newEnd, time("end_date", id));
    }

    @Test
    @DisplayName("IT-PRM-12: Tắt khuyến mãi sắp diễn ra được; khuyến mãi đang chạy thì không tắt được")
    void itPrm12() throws Exception {
        int upcoming = promotion("ORDER", "Sắp tới", "FIXED", 10_000, now.plusDays(1), now.plusDays(3), "ACTIVE", 5);
        int running = promotion("ORDER", "Đang chạy", "FIXED", 10_000, now.minusDays(1), now.plusDays(3), "ACTIVE", 5);

        var off = patch(API + "/" + upcoming + "/status", Map.of("status", "INACTIVE"), ownerSession);
        var blocked = patch(API + "/" + running + "/status", Map.of("status", "INACTIVE"), ownerSession);

        assertEquals(204, off.getStatus(), off.getContentAsString());
        assertEquals("INACTIVE", string("SELECT status FROM promotion WHERE promotion_id = ?", upcoming));
        error(blocked, 400, "PROMOTION_RUNNING",
                "Khuyến mãi đang diễn ra nên không thể tắt. Hãy dùng Kết thúc sớm.");
        assertEquals("ACTIVE", string("SELECT status FROM promotion WHERE promotion_id = ?", running));
    }

    @Test
    @DisplayName("IT-PRM-13: Kết thúc sớm khuyến mãi đang chạy; khuyến mãi chưa chạy thì báo lỗi")
    void itPrm13() throws Exception {
        int running = promotion("PRODUCT", "Đang chạy", "PERCENT", 10, now.minusDays(1), now.plusDays(3), "ACTIVE", null,
                productA);
        int upcoming = promotion("ORDER", "Sắp tới", "FIXED", 10_000, now.plusDays(1), now.plusDays(3), "ACTIVE", 5);

        var r = post(API + "/" + running + "/end", null, ownerSession);

        assertEquals(204, r.getStatus(), r.getContentAsString());
        LocalDateTime end = time("end_date", running);
        assertFalse(end.isBefore(now));
        assertFalse(end.isAfter(ShopTime.now()));
        assertEquals("ENDED", body(get(API + "/" + running, ownerSession)).path("schedule").asText());
        error(post(API + "/" + upcoming + "/end", null, ownerSession), 400, "PROMOTION_NOT_RUNNING",
                "Chỉ kết thúc sớm được khuyến mãi đang diễn ra.");
    }

    @Test
    @DisplayName("IT-PRM-14: Xóa khuyến mãi sắp diễn ra chưa có đơn; đã có đơn gắn khuyến mãi thì không xóa được")
    void itPrm14() throws Exception {
        int free = promotion("PRODUCT", "Chưa dùng", "PERCENT", 10, now.plusDays(1), now.plusDays(3), "ACTIVE", null,
                productA);
        int linked = promotion("PRODUCT", "Có đơn", "PERCENT", 10, now.plusDays(5), now.plusDays(7), "ACTIVE", null,
                productB);
        orderItem(order(customer.id(), "Online", "DELIVERED", null, 135_000, 0), variantB, 1, 135_000, 150_000, linked);

        var r = send(MockMvcRequestBuilders.delete(API + "/" + free), ownerSession);
        var blocked = send(MockMvcRequestBuilders.delete(API + "/" + linked), ownerSession);

        assertEquals(204, r.getStatus(), r.getContentAsString());
        assertEquals(0, count("SELECT COUNT(*) FROM promotion WHERE promotion_id = ?", free));
        assertEquals(0, productsOf(free).size());
        error(blocked, 400, "PROMOTION_NOT_DELETABLE",
                "Chỉ xóa được khuyến mãi sắp diễn ra và chưa có đơn nào sử dụng.");
        assertEquals(1, count("SELECT COUNT(*) FROM promotion WHERE promotion_id = ?", linked));
    }

    // ------------------------------------------------------------------ Giá bán và báo cáo

    @Test
    @DisplayName("IT-PRM-15: Giá bán tại quầy áp khuyến mãi sản phẩm đang chạy; khuyến mãi đang tắt không áp")
    void itPrm15() throws Exception {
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
    @DisplayName("IT-PRM-16: Báo cáo mã giảm giá: liệt kê mọi đơn, tổng tiền giảm và doanh thu không tính đơn hủy")
    void itPrm16() throws Exception {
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
    @DisplayName("IT-PRM-17: Báo cáo giảm giá sản phẩm theo kênh: chỉ tính đơn tại quầy đã thanh toán, lọc được theo kênh")
    void itPrm17() throws Exception {
        var seller = account("FAMILY_MEMBER", "Nguoi Ban", "seller@thors.test");
        int id = promotion("PRODUCT", "Giảm 20%", "PERCENT", 20, now.minusDays(2), now.plusDays(3), "ACTIVE", null,
                productA);
        orderItem(order(customer.id(), "Online", "DELIVERED", null, 320_000, 0), variantA, 2, 160_000, 200_000, id);
        orderItem(order(seller.id(), "In-Store", "COMPLETED", null, 160_000, 0), variantA, 1, 160_000, 200_000, id);
        orderItem(order(seller.id(), "In-Store", "AWAITING_PAYMENT", null, 160_000, 0), variantA, 1, 160_000, 200_000, id);
        orderItem(order(customer.id(), "Online", "CANCELLED", null, 160_000, 0), variantA, 1, 160_000, 200_000, id);

        JsonNode all = body(get(API + "/" + id + "/sales", ownerSession));
        JsonNode inStore = body(get(API + "/" + id + "/sales?channel=In-Store", ownerSession));

        assertEquals(2, all.path("orderCount").asInt());
        assertEquals(3, all.path("quantity").asInt());
        assertEquals(money(120_000), money(all.path("discountTotal")));
        assertEquals(money(480_000), money(all.path("revenue")));
        assertEquals(1, inStore.path("orderCount").asInt());
        assertEquals("In-Store", inStore.path("orders").get(0).path("orderType").asText());
        assertEquals(money(160_000), money(inStore.path("revenue")));
        error(get(API + "/" + id + "/sales?channel=Shopee", ownerSession), 400, "PROMOTION_CHANNEL_INVALID",
                "Kênh bán chỉ được là Online, In-Store hoặc Facebook.");
    }

    // ------------------------------------------------------------------ Phân quyền

    @Test
    @DisplayName("IT-PRM-18: Chỉ chủ cửa hàng quản lý khuyến mãi: thành viên gia đình, khách bị 403, chưa đăng nhập bị 401")
    void itPrm18() throws Exception {
        var family = login(account("FAMILY_MEMBER", "Thanh Vien", "family@thors.test"));
        var body = voucher("Giảm 30K", now.plusDays(1), now.plusDays(3));
        String forbidden = "Yêu cầu không hợp lệ hoặc không có quyền truy cập.";

        error(post(API, body, family), 403, "FORBIDDEN", forbidden);
        error(get(API, family), 403, "FORBIDDEN", forbidden);
        error(post(API, body, customerSession), 403, "FORBIDDEN", forbidden);
        error(get(API, null), 401, "UNAUTHENTICATED", "Vui lòng đăng nhập.");
        error(send(MockMvcRequestBuilders.post(API).contentType(MediaType.APPLICATION_JSON).content("{}"), null),
                401, "UNAUTHENTICATED", "Vui lòng đăng nhập.");
        assertEquals(0, promotionCount());
        assertNull(db.queryForObject("SELECT MAX(promotion_id) FROM promotion", Integer.class));
    }
}
