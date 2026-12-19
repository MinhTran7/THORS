package com.thors.it;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.JsonNode;
import com.thors.module.account.entity.Account;
import com.thors.module.promotion.service.ShopTime;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockHttpSession;

/**
 * Integration test tab "Notification" (IT-NTF-01..12) của Report-5.2_Integration Test: CheckoutController /
 * PromotionController ↔ OrderService / PromotionNotifier ↔ NotificationPublisher ↔ NotificationRepository ↔ bảng
 * notification; NotificationController ↔ NotificationService ↔ NotificationRepository.
 */
class NotificationIntegrationTest extends IntegrationTestBase {

    Account customer;
    Account customerB;
    Account owner;
    Account family;
    Account admin;
    int productId;
    int detailId;

    @BeforeEach
    void seed() {
        customer = account("CUSTOMER", "Khách A", "customer@example.com");
        customerB = account("CUSTOMER", "Khách B", "customer-b@example.com");
        owner = account("OWNER", "Chủ shop", "owner@example.com");
        family = account("FAMILY_MEMBER", "Người nhà", "family@example.com");
        admin = account("ADMIN", "Quản trị", "admin@example.com");
        productId = product(category("Áo", null), "Áo thun basic");
        detailId = variant(productId, "M", "Trắng", 200_000, 10);
    }

    // ------------------------------------------------------------------ Hàm phụ

    MockHttpServletResponse checkout(MockHttpSession s, String paymentMethod) throws Exception {
        Map<String, Object> body = new HashMap<>();
        body.put("shippingAddress", Map.of("recipientName", "Khách A", "phone", "0912345678",
                "provinceName", "Hà Nội", "wardName", "Phường Láng", "addressDetail", "12 Láng Hạ"));
        body.put("paymentMethod", paymentMethod);
        body.put("items", List.of(Map.of("productVariantId", detailId, "quantity", 1)));
        var r = post("/api/checkout", body, s);
        assertEquals(201, r.getStatus(), r.getContentAsString());
        return r;
    }

    Map<String, Object> promotion(String type, LocalDateTime start, LocalDateTime end) {
        Map<String, Object> body = new HashMap<>();
        body.put("type", type);
        body.put("name", "Sale cuối tuần");
        body.put("description", "Giảm giá cuối tuần");
        body.put("discountType", "PERCENT");
        body.put("discountValue", 10);
        body.put("startDate", start.toString());
        body.put("endDate", end.toString());
        if ("ORDER_VOUCHER".equals(type)) {
            body.put("minOrderValue", 100_000);
            body.put("usageLimit", 100);
        } else {
            body.put("productIds", List.of(productId));
        }
        return body;
    }

    List<Map<String, Object>> rows(int userId) {
        return db.queryForList("SELECT * FROM notification WHERE user_id = ? ORDER BY notification_id", userId);
    }

    int unread(MockHttpSession s) throws Exception {
        var r = get("/api/notifications/unread-count", s);
        assertEquals(200, r.getStatus());
        return body(r).path("count").asInt();
    }

    // ------------------------------------------------------------------ Tạo thông báo

    @Test
    @DisplayName("IT-NTF-01: Đặt đơn COD tạo thông báo cho khách và cửa hàng, không gửi Admin")
    void itNtf01() throws Exception {
        JsonNode order = body(checkout(login(customer), "COD"));
        int orderId = order.path("id").asInt();
        String number = order.path("orderNumber").asText();

        var mine = rows(customer.id());
        assertEquals(1, mine.size());
        assertEquals("ORDER_STATUS", mine.get(0).get("type"));
        assertEquals("Đặt hàng thành công", mine.get(0).get("title"));
        assertEquals("Đơn " + number + " đã được ghi nhận và đang chờ cửa hàng xác nhận.", mine.get(0).get("message"));
        assertEquals("ORDER", mine.get(0).get("related_entity_type"));
        assertEquals(orderId, ((Number) mine.get(0).get("related_entity_id")).intValue());

        for (Account store : List.of(owner, family))
            assertEquals(List.of("Có đơn hàng online mới"), notificationTitles(store.id()), store.role());
        assertEquals(0, count("SELECT COUNT(*) FROM notification WHERE user_id = ?", admin.id()));
    }

    @Test
    @DisplayName("IT-NTF-02: Đặt đơn thanh toán online chỉ báo khách")
    void itNtf02() throws Exception {
        String number = body(checkout(login(customer), "ONLINE")).path("orderNumber").asText();
        assertEquals(List.of("Đặt hàng thành công"), notificationTitles(customer.id()));
        assertEquals(List.of("Đơn " + number + " đã được tạo. Vui lòng thanh toán để cửa hàng xử lý đơn."),
                notificationMessages(customer.id()));
        assertTrue(notificationTitles(owner.id()).isEmpty());
        assertTrue(notificationTitles(family.id()).isEmpty());
    }

    @Test
    @DisplayName("IT-NTF-03: Tạo khuyến mãi bắt đầu ngay gửi cho khách chưa tắt thông báo")
    void itNtf03() throws Exception {
        assertEquals(200, put("/api/notifications/preferences", Map.of("promotion", false), login(customerB)).getStatus());

        LocalDateTime start = ShopTime.now().truncatedTo(ChronoUnit.SECONDS);
        var r = post("/api/promotions", promotion("ORDER_VOUCHER", start, start.plusDays(3)), login(owner));
        assertEquals(201, r.getStatus(), r.getContentAsString());
        int promotionId = count("SELECT MAX(promotion_id) FROM promotion");

        var a = rows(customer.id());
        assertEquals(1, a.size());
        assertEquals("PROMOTION", a.get(0).get("type"));
        assertEquals("Mã giảm giá mới", a.get(0).get("title"));
        assertEquals("PROMOTION", a.get(0).get("related_entity_type"));
        assertEquals(promotionId, ((Number) a.get(0).get("related_entity_id")).intValue());
        assertTrue(rows(customerB.id()).isEmpty(), "Customer B đã tắt thông báo khuyến mãi");
        // afterCommit: thông báo trỏ tới khuyến mãi đã lưu
        assertEquals(1, count("SELECT COUNT(*) FROM promotion WHERE promotion_id = ?", promotionId));
    }

    @Test
    @DisplayName("IT-NTF-04: Khuyến mãi sắp diễn ra không gắn thực thể")
    void itNtf04() throws Exception {
        LocalDateTime start = ShopTime.now().plusDays(1).truncatedTo(ChronoUnit.MINUTES);
        var r = post("/api/promotions", promotion("PRODUCT_DISCOUNT", start, start.plusDays(3)), login(owner));
        assertEquals(201, r.getStatus(), r.getContentAsString());

        var a = rows(customer.id());
        assertEquals(1, a.size());
        assertEquals("Sắp có giảm giá sản phẩm", a.get(0).get("title"));
        assertNull(a.get(0).get("related_entity_type"));
        assertNull(a.get(0).get("related_entity_id"));
    }

    // ------------------------------------------------------------------ Xem và đánh dấu đã đọc

    @Test
    @DisplayName("IT-NTF-05: Danh sách và số chưa đọc khớp DB")
    void itNtf05() throws Exception {
        var s = login(customer);
        checkout(s, "COD");
        checkout(s, "COD");
        notification(customer.id(), "ORDER_STATUS", "Đã đọc", true);

        int unread = unread(s);
        assertEquals(count("SELECT COUNT(*) FROM notification WHERE user_id = ? AND read_at IS NULL", customer.id()), unread);
        assertEquals(2, unread);

        var r = get("/api/notifications?unreadOnly=true&page=0&size=20", s);
        assertEquals(200, r.getStatus());
        JsonNode page = body(r);
        assertEquals(unread, page.path("total").asInt());
        JsonNode items = page.path("items");
        assertEquals(unread, items.size());
        assertTrue(items.get(0).path("id").asInt() > items.get(1).path("id").asInt(), "Mới nhất trước");
        for (JsonNode n : items) assertFalse(n.path("read").asBoolean());
    }

    @Test
    @DisplayName("IT-NTF-06: Xem chi tiết rồi đánh dấu đã đọc")
    void itNtf06() throws Exception {
        var s = login(customer);
        checkout(s, "COD");
        int id = count("SELECT notification_id FROM notification WHERE user_id = ?", customer.id());
        int before = unread(s);

        var detail = get("/api/notifications/" + id, s);
        assertEquals(200, detail.getStatus());
        assertFalse(body(detail).path("read").asBoolean());

        var read = patch("/api/notifications/" + id + "/read", null, s);
        assertEquals(200, read.getStatus());
        assertEquals("Đã đánh dấu đã đọc.", body(read).path("message").asText());
        assertNotNull(db.queryForObject("SELECT read_at FROM notification WHERE notification_id = ?", Object.class, id));
        assertEquals(before - 1, unread(s));
    }

    @Test
    @DisplayName("IT-NTF-07: Không xem được thông báo của người khác")
    void itNtf07() throws Exception {
        int ofB = notification(customerB.id(), "ORDER_STATUS", "Của B", false);
        var s = login(customer);

        error(get("/api/notifications/" + ofB, s), 404, "NOTIFICATION_NOT_FOUND", "Không tìm thấy thông báo.");
        error(patch("/api/notifications/" + ofB + "/read", null, s), 404, "NOTIFICATION_NOT_FOUND",
                "Không tìm thấy thông báo.");
        assertNull(db.queryForObject("SELECT read_at FROM notification WHERE notification_id = ?", Object.class, ofB));
    }

    @Test
    @DisplayName("IT-NTF-08: Đánh dấu tất cả đã đọc")
    void itNtf08() throws Exception {
        notification(customer.id(), "ORDER_STATUS", "Một", false);
        notification(customer.id(), "PROMOTION", "Hai", false);
        notification(customer.id(), "PROMOTION", "Ba", false);
        var s = login(customer);

        var r = post("/api/notifications/read-all", null, s);
        assertEquals(200, r.getStatus());
        assertEquals(3, body(r).path("updated").asInt());
        assertEquals(0, unread(s));
    }

    @Test
    @DisplayName("IT-NTF-09: Admin chỉ thấy thông báo tài khoản / bảo mật")
    void itNtf09() throws Exception {
        notification(admin.id(), "ORDER_STATUS", "Đơn hàng", false);
        notification(admin.id(), "ACCOUNT_SECURITY", "Bảo mật", false);
        notification(admin.id(), "PASSWORD_RESET_REQUEST", "Yêu cầu đặt lại mật khẩu", false);
        var s = login(admin);

        var r = get("/api/notifications?page=0&size=20", s);
        assertEquals(200, r.getStatus());
        JsonNode items = body(r).path("items");
        assertEquals(2, items.size());
        for (JsonNode n : items)
            assertTrue(List.of("ACCOUNT_SECURITY", "PASSWORD_RESET_REQUEST").contains(n.path("type").asText()));
        assertEquals(2, unread(s));
    }

    // ------------------------------------------------------------------ Cài đặt nhận thông báo

    @Test
    @DisplayName("IT-NTF-10: Tắt rồi bật lại thông báo khuyến mãi")
    void itNtf10() throws Exception {
        var s = login(customerB);
        var initial = get("/api/notifications/preferences", s);
        assertEquals(200, initial.getStatus());
        assertEquals(json.readTree("{\"available\":true,\"promotion\":true}"), body(initial));

        var off = put("/api/notifications/preferences", Map.of("promotion", false), s);
        assertEquals(200, off.getStatus());
        assertEquals(json.readTree("{\"available\":true,\"promotion\":false}"), body(off));
        assertTrue(string("SELECT muted_notification_types FROM `user` WHERE user_id = ?", customerB.id())
                .contains("PROMOTION"));

        var on = put("/api/notifications/preferences", Map.of("promotion", true), s);
        assertEquals(200, on.getStatus());
        assertTrue(body(on).path("promotion").asBoolean());
        assertNull(string("SELECT muted_notification_types FROM `user` WHERE user_id = ?", customerB.id()));
    }

    @Test
    @DisplayName("IT-NTF-11: Thiếu giá trị bật / tắt")
    void itNtf11() throws Exception {
        error(put("/api/notifications/preferences", Map.of(), login(customer)), 400, "NOTIFICATION_PREFERENCES",
                "Vui lòng chọn bật hoặc tắt thông báo khuyến mãi.");
    }

    @Test
    @DisplayName("IT-NTF-12: Tắt khuyến mãi không ảnh hưởng thông báo đơn hàng")
    void itNtf12() throws Exception {
        var s = login(customerB);
        assertEquals(200, put("/api/notifications/preferences", Map.of("promotion", false), s).getStatus());
        checkout(s, "COD");
        assertEquals(List.of("Đặt hàng thành công"), notificationTitles(customerB.id()));
    }

    // ------------------------------------------------------------------ Tab SecurityTest (TC-SEC)

    @Test
    @DisplayName("TC-SEC-011: Không đọc được thông báo của người khác")
    void tcSec011() throws Exception {
        int ofA = notification(customer.id(), "ORDER_STATUS", "Thông báo riêng của A", false);
        var r = get("/api/notifications/" + ofA, login(customerB));
        error(r, 404, "NOTIFICATION_NOT_FOUND", "Không tìm thấy thông báo.");
        assertFalse(r.getContentAsString().contains("Thông báo riêng của A"));
        assertNull(db.queryForObject("SELECT read_at FROM notification WHERE notification_id = ?", Object.class, ofA));
    }
}
