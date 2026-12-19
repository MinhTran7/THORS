package com.thors.it;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.thors.module.account.entity.Account;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.StreamSupport;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;

/**
 * Integration test cho sheet "Facebook" (Social POS) của Report-5.2: request từ Meta và từ màn hình Social POS →
 * Spring Security (webhook gốc công khai, bỏ CSRF; /api/facebook/webhook/** chỉ OWNER / FAMILY_MEMBER) →
 * FacebookWebhookController → FacebookService → FacebookOrderRepository / PricingService / PromotionRepository /
 * OrderService → H2 (it-v4-schema.sql). Không gọi Graph API thật (page token rỗng).
 */
@DisplayName("Facebook POS Integration Test")
// Mã xác thực webhook giả cho test, không dùng mã mặc định thật trong application.yml
@TestPropertySource(properties = "thors.facebook.webhook.verify-token=test-verify-token")
class FacebookPosIntegrationTest extends IntegrationTestBase {

    MockHttpSession owner;
    Account ownerAccount;
    int detail;

    @BeforeEach
    void seed() throws Exception {
        ownerAccount = account("OWNER", "Chu Cua Hang", "owner@thors.vn");
        owner = login("owner@thors.vn");
        int cat = category("Áo thun nam", null);
        detail = variant(product(cat, "Áo thun basic"), "M", "Đen", 199000, 10);
    }

    Map<String, Object> orderBody(Map<String, Object> changes) {
        var m = new HashMap<String, Object>(Map.of("psid", "24561234567890", "customerName", "Nguyễn Văn An",
                "customerPhone", "+84 912 345 678", "customerAddress", "12 Lê Lợi, Phường Bến Nghé, TP Hồ Chí Minh",
                "paymentMethod", "COD", "shippingFee", 30000,
                "items", List.of(Map.of("detailId", detail, "quantity", 2))));
        m.putAll(changes);
        return m;
    }

    int orders() {
        return count("SELECT COUNT(*) FROM orders");
    }

    MockHttpServletResponse raw(MockHttpSession session, String path, Object body) throws Exception {
        var req = MockMvcRequestBuilders.post(path).contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(body));
        if (session != null) req.session(session);
        var r = mvc.perform(req).andReturn().getResponse();
        r.setCharacterEncoding("UTF-8");
        return r;
    }

    @Test
    @DisplayName("IT-FB-01 Meta xác thực webhook đúng verify token: 200, trả lại challenge")
    void it01() throws Exception {
        var r = get("/api/facebook/webhook?hub.mode=subscribe&hub.verify_token=test-verify-token"
                + "&hub.challenge=1158201444", null);
        assertEquals(200, r.getStatus());
        assertEquals("1158201444", r.getContentAsString());
    }

    @Test
    @DisplayName("IT-FB-02 Sai verify token: 403")
    void it02() throws Exception {
        var r = get("/api/facebook/webhook?hub.mode=subscribe&hub.verify_token=wrong_token&hub.challenge=1158201444",
                null);
        assertEquals(403, r.getStatus());
        assertEquals("Mã xác thực Verify Token không khớp", r.getContentAsString());
    }

    @Test
    @DisplayName("IT-FB-03 Meta đẩy tin nhắn khách (không cookie, không CSRF): 200 EVENT_RECEIVED, hội thoại cập nhật")
    void it03() throws Exception {
        String psid = "2456" + System.nanoTime();
        var payload = Map.of("object", "page", "entry", List.of(Map.of("messaging", List.of(Map.of(
                "sender", Map.of("id", psid), "recipient", Map.of("id", "page-1"),
                "message", Map.of("mid", "m_" + psid, "text", "Shop ơi áo này còn size M không?"))))));
        var r = raw(null, "/api/facebook/webhook", payload);
        assertEquals(200, r.getStatus(), r.getContentAsString());
        assertEquals("EVENT_RECEIVED", r.getContentAsString());
        var conv = StreamSupport.stream(body(get("/api/facebook/webhook/conversations", owner)).spliterator(), false)
                .filter(c -> psid.equals(c.path("psid").asText())).findFirst().orElseThrow();
        assertEquals("Shop ơi áo này còn size M không?", conv.path("lastMessage").asText());
        assertEquals(1, conv.path("unreadCount").asInt());
        var msg = StreamSupport.stream(body(get("/api/facebook/webhook/messages", owner)).spliterator(), false)
                .filter(m -> ("m_" + psid).equals(m.path("mid").asText())).findFirst().orElseThrow();
        assertEquals("CUSTOMER", msg.path("from").asText());
    }

    @Test
    @DisplayName("IT-FB-04 Customer mở danh sách hội thoại POS: 403 FORBIDDEN")
    void it04() throws Exception {
        account("CUSTOMER", "Khach Hang", "khach@thors.vn");
        error(get("/api/facebook/webhook/conversations", login("khach@thors.vn")),
                403, "FORBIDDEN", "Yêu cầu không hợp lệ hoặc không có quyền truy cập.");
    }

    @Test
    @DisplayName("IT-FB-05 Gửi trả lời với nội dung rỗng: 400, không gửi Graph API")
    void it05() throws Exception {
        account("FAMILY_MEMBER", "Thanh Vien", "family@thors.vn");
        var r = post("/api/facebook/webhook/send", Map.of("recipientPsid", "24561234567890", "message", "   "),
                login("family@thors.vn"));
        assertEquals(400, r.getStatus(), r.getContentAsString());
        assertEquals("recipientPsid và message không được để trống", body(r).path("error").asText());
    }

    @Test
    @DisplayName("IT-FB-06 Kiểm tra địa chỉ giao hàng để trống: 400")
    void it06() throws Exception {
        error(send(MockMvcRequestBuilders.get("/api/facebook/webhook/address-check").param("address", "  "), owner),
                400, "ADDRESS_REQUIRED", "Vui lòng nhập địa chỉ giao hàng.");
    }

    @Test
    @DisplayName("IT-FB-07 Family Member tạo đơn COD: 201, đơn chốt sang chờ lấy hàng, trừ kho, báo Owner")
    void it07() throws Exception {
        var family = account("FAMILY_MEMBER", "Thanh Vien", "family@thors.vn");
        var r = post("/api/facebook/webhook/order", orderBody(Map.of()), login("family@thors.vn"));
        assertEquals(201, r.getStatus(), r.getContentAsString());
        var b = body(r);
        assertTrue(b.path("orderNumber").asText().matches("FB-\\d{8}-[0-9A-F]{6}"), b.toString());
        assertEquals("AWAITING_PICKUP", b.path("status").asText());
        assertEquals("COD", b.path("paymentMethod").asText());
        assertEquals(398000, b.path("itemsAmount").asLong());
        assertEquals(30000, b.path("shippingFee").asLong());
        assertEquals(428000, b.path("totalAmount").asLong());
        assertEquals("0912345678", b.path("deliveryPhone").asText());
        var o = db.queryForMap("SELECT * FROM orders WHERE order_number = ?", b.path("orderNumber").asText());
        assertEquals("AWAITING_PICKUP", o.get("order_status"));
        assertEquals("UNPAID", o.get("payment_status"));
        assertEquals(family.id(), ((Number) o.get("user_id")).intValue());
        assertEquals("24561234567890", o.get("facebook_psid"));
        var item = db.queryForMap("SELECT * FROM order_item WHERE order_id = ?", o.get("order_id"));
        assertEquals(2, ((Number) item.get("quantity")).intValue());
        assertEquals(199000, ((Number) item.get("unit_price")).intValue());
        assertEquals(0, ((Number) item.get("reserved_quantity")).intValue());
        assertTrue(o.get("stock_deducted_at") != null, "stock_deducted_at");
        assertEquals(8, stock(detail));
        assertTrue(notificationTitles(ownerAccount.id()).contains("Có đơn hàng Facebook mới"));
        assertTrue(notificationTitles(family.id()).stream().noneMatch("Có đơn hàng Facebook mới"::equals));
    }

    @Test
    @DisplayName("IT-FB-08 Số điện thoại không hợp lệ: 400, không tạo đơn")
    void it08() throws Exception {
        error(post("/api/facebook/webhook/order", orderBody(Map.of("customerPhone", "091234")), owner),
                400, "CUSTOMER_PHONE",
                "Số điện thoại không hợp lệ. Cần 10 số di động, ví dụ 0912345678 hoặc +84 912 345 678.");
        assertEquals(0, orders());
    }

    @Test
    @DisplayName("IT-FB-09 Hình thức thanh toán không hỗ trợ: 400, không tạo đơn")
    void it09() throws Exception {
        error(post("/api/facebook/webhook/order", orderBody(Map.of("paymentMethod", "BANK")), owner),
                400, "PAYMENT_METHOD", "Hình thức thanh toán chỉ hỗ trợ ONLINE hoặc COD.");
        assertEquals(0, orders());
    }

    @Test
    @DisplayName("IT-FB-10 Số lượng vượt số còn bán (tồn − hàng đang giữ): 400, không lưu")
    void it10() throws Exception {
        int jean = variant(product(category("Quần", null), "Quần jean slim"), "30", "Xanh", 450000, 3);
        var other = account("CUSTOMER", "Khach Khac", "khac@thors.vn");
        int held = insert("INSERT INTO orders (order_number, order_type, user_id, order_status, payment_method,"
                + " payment_status, items_amount, total_amount) VALUES ('ORD-IT-HOLD', 'Online', ?,"
                + " 'PENDING_CONFIRMATION', 'COD', 'UNPAID', 900000, 900000)", other.id());
        insert("INSERT INTO order_item (order_id, detail_id, quantity, unit_price, product_name_snapshot, size_snapshot,"
                + " color_snapshot, reserved_quantity) VALUES (?, ?, 2, 450000, 'Quần jean slim', '30', 'Xanh', 2)",
                held, jean);
        error(post("/api/facebook/webhook/order",
                        orderBody(Map.of("items", List.of(Map.of("detailId", jean, "quantity", 2)))), owner),
                400, "OUT_OF_STOCK",
                "Sản phẩm \"Quần jean slim\" (30/Xanh) chỉ còn 1 cái có thể bán (2 cái đang giữ cho đơn khác).");
        assertEquals(1, orders());
    }

    @Test
    @DisplayName("IT-FB-11 Biến thể thuộc sản phẩm đang ẩn: 400, không lưu")
    void it11() throws Exception {
        int p = product(category("Áo sơ mi", null), "Áo sơ mi trắng");
        int d = variant(p, "M", "Trắng", 250000, 5);
        db.update("UPDATE product SET status = 'INACTIVE' WHERE product_id = ?", p);
        error(post("/api/facebook/webhook/order",
                        orderBody(Map.of("items", List.of(Map.of("detailId", d, "quantity", 1)))), owner),
                400, "PRODUCT_INACTIVE", "Sản phẩm \"Áo sơ mi trắng\" (M/Trắng) đang ngừng bán.");
        assertEquals(0, orders());
    }

    @Test
    @DisplayName("IT-FB-12 Mã giảm giá chưa đạt giá trị đơn tối thiểu: 400, không lưu")
    void it12() throws Exception {
        int promo = insert("INSERT INTO promotion (name, discount_type, discount_value, min_order_value, apply_scope,"
                        + " start_date, end_date, status, created_by) VALUES ('FREESHIP500', 'FIXED', 30000, 500000,"
                        + " 'ORDER', ?, ?, 'ACTIVE', ?)",
                LocalDateTime.now().minusDays(1), LocalDateTime.now().plusDays(5), ownerAccount.id());
        error(post("/api/facebook/webhook/order", orderBody(Map.of("promotionId", promo)), owner),
                400, "PROMOTION_MIN_ORDER", "Đơn hàng chưa đạt giá trị tối thiểu để áp dụng mã giảm giá.");
        assertEquals(0, orders());
    }

    @Test
    @DisplayName("IT-FB-13 Tạo đơn không có CSRF token: 403, không lưu")
    void it13() throws Exception {
        error(raw(owner, "/api/facebook/webhook/order", orderBody(Map.of())),
                403, "FORBIDDEN", "Yêu cầu không hợp lệ hoặc không có quyền truy cập.");
        assertEquals(0, orders());
    }

    @Test
    @DisplayName("IT-FB-14 Đơn không có sản phẩm nào: 400, không tạo đơn")
    void it14() throws Exception {
        error(post("/api/facebook/webhook/order", orderBody(Map.of("items", List.of())), owner),
                400, "EMPTY_CART", "Đơn hàng phải có ít nhất 1 sản phẩm.");
        assertEquals(0, orders());
    }

    @Test
    @DisplayName("IT-FB-15 Owner tạo đơn chuyển khoản (ONLINE): 201 chờ xác nhận, giữ hàng nhưng chưa trừ kho")
    void it15() throws Exception {
        var r = post("/api/facebook/webhook/order", orderBody(Map.of("paymentMethod", "ONLINE")), owner);
        assertEquals(201, r.getStatus(), r.getContentAsString());
        var b = body(r);
        assertEquals("PENDING_CONFIRMATION", b.path("status").asText());
        assertEquals("ONLINE", b.path("paymentMethod").asText());
        var o = db.queryForMap("SELECT * FROM orders WHERE order_number = ?", b.path("orderNumber").asText());
        assertEquals("PENDING_CONFIRMATION", o.get("order_status"));
        assertEquals("UNPAID", o.get("payment_status"));
        assertEquals(2, count("SELECT reserved_quantity FROM order_item WHERE order_id = ?", o.get("order_id")));
        assertEquals(10, stock(detail));
    }

    @Test
    @DisplayName("IT-FB-16 Family Member giảm giá quá 10% tiền hàng: 400, không tạo đơn")
    void it16() throws Exception {
        account("FAMILY_MEMBER", "Thanh Vien", "family@thors.vn");
        error(post("/api/facebook/webhook/order", orderBody(Map.of("manualDiscount", 50000)), login("family@thors.vn")),
                400, "DISCOUNT", "Thành viên gia đình chỉ được giảm tối đa 10% tổng tiền hàng.");
        assertEquals(0, orders());
    }

    @Test
    @DisplayName("IT-FB-17 Shop chịu phí ship nhưng phí ship khác 0: 400, không tạo đơn")
    void it17() throws Exception {
        error(post("/api/facebook/webhook/order", orderBody(Map.of("shippingPayer", "SHOP", "shippingFee", 30000)), owner),
                400, "SHIPPING_FEE", "Shop chịu ship thì phí ship trên hóa đơn phải là 0 ₫.");
        assertEquals(0, orders());
    }
}
