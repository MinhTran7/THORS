package com.thors.it;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.thors.module.account.entity.Account;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;

/**
 * Integration test cho sheet "Returns" của Report-5.2: request HTTP → Spring Security (vai trò, CSRF, đường dẫn công
 * khai /api/returns/track/**, /api/returns/public) → ReturnController → ReturnService → ReturnRepository → H2
 * (it-v4-schema.sql). Kiểm tra thẳng các bảng orders, return_request, return_request_item, product_detail,
 * stock_adjustment, payment.
 */
@DisplayName("Returns Integration Test")
class ReturnsIntegrationTest extends IntegrationTestBase {

    MockHttpSession owner;
    Account ownerAccount;
    Account khachA;
    int aoThun;
    int detail;

    @BeforeEach
    void seed() throws Exception {
        ownerAccount = account("OWNER", "Chu Cua Hang", "owner@thors.vn");
        owner = login("owner@thors.vn");
        khachA = account("CUSTOMER", "Khach A", "khacha@thors.vn", "0912345678", null);
        int cat = category("Áo thun nam", null);
        aoThun = product(cat, "Áo thun basic");
        detail = variant(aoThun, "M", "Đen", 199000, 10);
    }

    /** Đơn có 1 dòng hàng (qty 2 × 199.000), đã thanh toán; deliveredDaysAgo = null thì không có vận đơn giao. */
    int[] order(String number, String type, int userId, String status, String phone, Integer deliveredDaysAgo) {
        int id = insert("INSERT INTO orders (order_number, order_type, user_id, delivery_name, delivery_phone,"
                        + " delivery_address, order_status, payment_method, payment_status, items_amount, total_amount)"
                        + " VALUES (?, ?, ?, 'Nguyen Van An', ?, '12 Lê Lợi, Phường Bến Nghé, TP Hồ Chí Minh', ?,"
                        + " 'COD', 'PAID', 398000, 398000)",
                number, type, userId, phone, status);
        int item = insert("INSERT INTO order_item (order_id, detail_id, quantity, unit_price, product_name_snapshot,"
                + " size_snapshot, color_snapshot) VALUES (?, ?, 2, 199000, 'Áo thun basic', 'M', 'Đen')", id, detail);
        insert("INSERT INTO payment (order_id, provider, transaction_ref, payment_status, amount, paid_at)"
                + " VALUES (?, 'CASH', ?, 'SUCCESS', 398000, ?)", id, "TX-" + number, LocalDateTime.now());
        if (deliveredDaysAgo != null) {
            insert("INSERT INTO shipment (order_id, direction, status, delivered_at) VALUES (?, 'OUTBOUND', 'DELIVERED', ?)",
                    id, LocalDateTime.now(ZoneOffset.UTC).minusDays(deliveredDaysAgo));
        }
        return new int[] {id, item};
    }

    int returns() {
        return count("SELECT COUNT(*) FROM return_request");
    }

    MockHttpServletResponse postNoCsrf(String path, Object body) throws Exception {
        var r = mvc.perform(MockMvcRequestBuilders.post(path).contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(body))).andReturn().getResponse();
        r.setCharacterEncoding("UTF-8");
        return r;
    }

    Map<String, Object> publicReturn(String number, String phone, int item, int qty) {
        return Map.of("orderNumber", number, "customerPhone", phone, "reason", "Áo bị lỗi đường may",
                "requestType", "RETURN", "evidenceUrls", CLOUD + "thors/returns/a.jpg",
                "items", List.of(Map.of("orderItemId", item, "quantityReturned", qty)));
    }

    @Test
    @DisplayName("IT-RET-01 Tra cứu đơn chưa giao để làm trả hàng: 400 ORDER_NOT_RETURNABLE")
    void it01() throws Exception {
        order("ORD-20261127-FB9C8D", "Online", khachA.id(), "PENDING_CONFIRMATION", "0912345678", null);
        error(get("/api/returns/orders/ORD-20261127-FB9C8D", owner), 400, "ORDER_NOT_RETURNABLE",
                "Chỉ có thể hoàn hàng cho đơn hàng đã hoàn tất hoặc giao thành công.");
    }

    @Test
    @DisplayName("IT-RET-02 Family Member mở danh sách quản lý trả hàng: 403 FORBIDDEN")
    void it02() throws Exception {
        account("FAMILY_MEMBER", "Thanh Vien", "family@thors.vn");
        error(get("/api/returns?status=ALL&page=1&pageSize=10", login("family@thors.vn")),
                403, "FORBIDDEN", "Yêu cầu không hợp lệ hoặc không có quyền truy cập.");
    }

    @Test
    @DisplayName("IT-RET-03 Khách vãng lai tra cứu đơn: chưa nhập SĐT thì bị che, nhập đúng 4 số cuối thì xem đủ")
    void it03() throws Exception {
        order("ORD-20261125-FB1A2B", "Online", khachA.id(), "DELIVERED", "0912345678", 2);
        var masked = body(get("/api/returns/track/ORD-20261125-FB1A2B", null));
        assertFalse(masked.path("verified").asBoolean());
        assertEquals("0912******", masked.path("customerPhone").asText());
        assertEquals("12 Lê ******", masked.path("deliveryAddress").asText());
        var full = body(get("/api/returns/track/ORD-20261125-FB1A2B?phone=5678", null));
        assertTrue(full.path("verified").asBoolean());
        assertEquals("0912345678", full.path("customerPhone").asText());
        assertEquals("12 Lê Lợi, Phường Bến Nghé, TP Hồ Chí Minh", full.path("deliveryAddress").asText());
    }

    @Test
    @DisplayName("IT-RET-04 Khách xác nhận đã nhận hàng với đúng SĐT: 200, đơn DELIVERED → COMPLETED")
    void it04() throws Exception {
        int[] o = order("ORD-20261125-FB1A2B", "Online", khachA.id(), "DELIVERED", "0912345678", 2);
        var r = post("/api/returns/track/ORD-20261125-FB1A2B/received", Map.of("phone", "5678"), new MockHttpSession());
        assertEquals(200, r.getStatus(), r.getContentAsString());
        assertTrue(body(r).path("verified").asBoolean());
        assertEquals("COMPLETED", body(r).path("orderStatus").asText());
        assertEquals("COMPLETED", string("SELECT order_status FROM orders WHERE order_id = ?", o[0]));
    }

    @Test
    @DisplayName("IT-RET-05 Xác nhận đã nhận hàng với SĐT sai: 403, đơn không đổi")
    void it05() throws Exception {
        int[] o = order("ORD-20261126-FB5E6F", "Online", khachA.id(), "DELIVERED", "0987654321", 2);
        error(post("/api/returns/track/ORD-20261126-FB5E6F/received", Map.of("phone", "1111"), new MockHttpSession()),
                403, "PHONE_NOT_VERIFIED", "Vui lòng xác thực đúng 4 số cuối số điện thoại người nhận.");
        assertEquals("DELIVERED", string("SELECT order_status FROM orders WHERE order_id = ?", o[0]));
    }

    @Test
    @DisplayName("IT-RET-06 Khách gửi yêu cầu trả hàng công khai (không đăng nhập, không CSRF): 201 PENDING, tồn kho không đổi")
    void it06() throws Exception {
        int[] o = order("ORD-20261125-FB1A2B", "Online", khachA.id(), "DELIVERED", "0912345678", 2);
        var r = postNoCsrf("/api/returns/public", publicReturn("ORD-20261125-FB1A2B", "0912345678", o[1], 1));
        assertEquals(201, r.getStatus(), r.getContentAsString());
        var b = body(r);
        assertEquals("PENDING", b.path("status").asText());
        assertEquals("RETURN", b.path("requestType").asText());
        int id = b.path("returnRequestId").asInt();
        assertEquals("PENDING", string("SELECT status FROM return_request WHERE return_request_id = ?", id));
        assertEquals("Áo bị lỗi đường may", string("SELECT reason FROM return_request WHERE return_request_id = ?", id));
        var item = db.queryForMap("SELECT * FROM return_request_item WHERE return_request_id = ?", id);
        assertEquals(1, ((Number) item.get("quantity_returned")).intValue());
        assertEquals(0, ((Number) item.get("quantity_received")).intValue());
        assertEquals(0, ((Number) item.get("quantity_restocked")).intValue());
        assertEquals(199000, ((Number) item.get("refund_amount")).intValue());
        assertEquals(10, stock(detail));
        assertTrue(notificationTitles(khachA.id()).contains("Đã gửi yêu cầu trả hàng"));
    }

    @Test
    @DisplayName("IT-RET-07 Yêu cầu trả hàng công khai với SĐT không khớp: 400, không lưu")
    void it07() throws Exception {
        int[] o = order("ORD-20261126-FB5E6F", "Online", khachA.id(), "DELIVERED", "0987654321", 2);
        error(postNoCsrf("/api/returns/public", publicReturn("ORD-20261126-FB5E6F", "0900000000", o[1], 1)),
                400, "PHONE_MISMATCH", "Số điện thoại xác thực không khớp với đơn hàng.");
        assertEquals(0, returns());
    }

    @Test
    @DisplayName("IT-RET-08 Gửi yêu cầu trả hàng sau hạn 3 ngày kể từ lúc giao: 400 RETURN_NOT_ALLOWED, không lưu")
    void it08() throws Exception {
        int[] o = order("ORD-20261110-WB0001", "Online", khachA.id(), "COMPLETED", "0933111222", 4);
        var r = postNoCsrf("/api/returns/public", publicReturn("ORD-20261110-WB0001", "0933111222", o[1], 1));
        assertEquals(400, r.getStatus(), r.getContentAsString());
        var b = body(r);
        assertEquals("RETURN_NOT_ALLOWED", b.path("code").asText());
        // Giờ hạn trả phụ thuộc thời điểm chạy nên so khớp theo mẫu: "(hạn trả đến <giờ ngày>)"
        assertTrue(b.path("message").asText().matches(
                "Đã quá hạn 3 ngày kể từ lúc giao hàng \\(hạn trả đến .+\\)\\. Vui lòng liên hệ cửa hàng nếu cần hỗ trợ\\."),
                b.toString());
        assertEquals(0, returns());
    }

    @Test
    @DisplayName("IT-RET-09 Khách B gửi yêu cầu trả hàng cho đơn của khách A: 403, không lưu")
    void it09() throws Exception {
        order("ORD-20261124-WB0007", "Online", khachA.id(), "DELIVERED", "0912345678", 1);
        int item = count("SELECT order_item_id FROM order_item oi JOIN orders o ON o.order_id = oi.order_id"
                + " WHERE o.order_number = 'ORD-20261124-WB0007'");
        account("CUSTOMER", "Khach B", "khachb@thors.vn", "0988777666", null);
        error(post("/api/returns", Map.of("orderNumber", "ORD-20261124-WB0007", "reason", "Sai màu",
                        "items", List.of(Map.of("orderItemId", item, "quantityReturned", 1))), login("khachb@thors.vn")),
                403, "FORBIDDEN", "Bạn chỉ có thể yêu cầu hoàn hàng cho đơn hàng của chính mình.");
        assertEquals(0, returns());
    }

    @Test
    @DisplayName("IT-RET-10 Số lượng trả lớn hơn số còn được trả: 400 QUANTITY_EXCEEDED, không lưu")
    void it10() throws Exception {
        int[] o = order("ORD-20261125-FB1A2B", "Online", khachA.id(), "DELIVERED", "0912345678", 2);
        var first = postNoCsrf("/api/returns/public", publicReturn("ORD-20261125-FB1A2B", "0912345678", o[1], 1));
        assertEquals(201, first.getStatus(), first.getContentAsString());
        error(post("/api/returns", Map.of("orderNumber", "ORD-20261125-FB1A2B", "reason", "Khách đổi ý",
                        "items", List.of(Map.of("orderItemId", o[1], "quantityReturned", 3))), owner),
                400, "QUANTITY_EXCEEDED",
                "Số lượng trả (3) vượt quá số lượng còn được phép hoàn (1) của sản phẩm Áo thun basic");
        assertEquals(1, returns());
    }

    @Test
    @DisplayName("IT-RET-11 Owner tạo trả hàng tại quầy hoàn tất ngay: 201 COMPLETED, nhập lại kho và ghi hoàn tiền")
    void it11() throws Exception {

        int[] o = order("POS-20261120-A1B2C3", "In-Store", ownerAccount.id(), "COMPLETED", null, null);
        var r = post("/api/returns", Map.of("orderNumber", "POS-20261120-A1B2C3", "reason", "Khách trả tại quầy",
                "instantComplete", true, "items", List.of(Map.of("orderItemId", o[1], "quantityReturned", 1))), owner);
        assertEquals(201, r.getStatus(), r.getContentAsString());
        assertEquals("COMPLETED", body(r).path("status").asText());
        int id = body(r).path("returnRequestId").asInt();
        var item = db.queryForMap("SELECT * FROM return_request_item WHERE return_request_id = ?", id);
        assertEquals(1, ((Number) item.get("quantity_received")).intValue());
        assertEquals(1, ((Number) item.get("quantity_restocked")).intValue());
        assertEquals(199000, ((Number) item.get("refund_amount")).intValue());
        assertEquals(11, stock(detail));
        assertEquals("Nhập lại kho từ hoàn hàng tại quầy #POS-20261120-A1B2C3 (Yêu cầu #" + id + ")",
                string("SELECT reason FROM stock_adjustment WHERE detail_id = ? AND movement_type = 'RESTOCK'"
                        + " AND quantity_change = 1", detail));
        assertEquals(199000, count("SELECT refunded_amount FROM payment WHERE order_id = ?", o[0]));
        assertEquals("PARTIALLY_REFUNDED", string("SELECT payment_status FROM orders WHERE order_id = ?", o[0]));
    }

    @Test
    @DisplayName("IT-RET-15 Trả hết hàng của đơn tại quầy (quá nửa giá trị đơn): 201 COMPLETED, hoàn đủ, không báo vượt hạn mức")
    void it15() throws Exception {
        int[] o = order("POS-20261218-8D586B", "In-Store", ownerAccount.id(), "COMPLETED", null, null);
        var r = post("/api/returns", Map.of("orderNumber", "POS-20261218-8D586B", "reason", "Khách trả hết",
                "instantComplete", true, "items", List.of(Map.of("orderItemId", o[1], "quantityReturned", 2))), owner);
        assertEquals(201, r.getStatus(), r.getContentAsString());
        assertEquals("COMPLETED", body(r).path("status").asText());
        assertEquals(12, stock(detail));
        assertEquals(398000, count("SELECT refunded_amount FROM payment WHERE order_id = ?", o[0]));
        assertEquals("REFUNDED", string("SELECT payment_status FROM orders WHERE order_id = ?", o[0]));
    }

    /** Yêu cầu trả hàng công khai 1 cái của đơn ORD-20261125-FB1A2B; trả {orderId, returnRequestId, itemId}. */
    int[] pendingReturn() throws Exception {
        int[] o = order("ORD-20261125-FB1A2B", "Online", khachA.id(), "DELIVERED", "0912345678", 2);
        var r = postNoCsrf("/api/returns/public", publicReturn("ORD-20261125-FB1A2B", "0912345678", o[1], 1));
        assertEquals(201, r.getStatus(), r.getContentAsString());
        int id = body(r).path("returnRequestId").asInt();
        int item = count("SELECT return_request_item_id FROM return_request_item WHERE return_request_id = ?", id);
        return new int[] {o[0], id, item};
    }

    @Test
    @DisplayName("IT-RET-12 Owner duyệt yêu cầu PENDING: 200 APPROVED, lưu người xử lý")
    void it12() throws Exception {
        int[] rr = pendingReturn();
        var r = post("/api/returns/" + rr[1] + "/process", Map.of("action", "APPROVE", "returnShippingPayer", "SHOP",
                "returnTrackingCode", "GHN123456"), owner);
        assertEquals(200, r.getStatus(), r.getContentAsString());
        assertEquals("APPROVED", body(r).path("status").asText());
        var row = db.queryForMap("SELECT * FROM return_request WHERE return_request_id = ?", rr[1]);
        assertEquals("APPROVED", row.get("status"));
        assertEquals(ownerAccount.id(), ((Number) row.get("processed_by")).intValue());
        assertNotNull(row.get("processed_at"));
        assertTrue(notificationTitles(khachA.id()).contains("Yêu cầu trả hàng đã được duyệt"));
    }

    /** Duyệt (kèm mã vận đơn trả) rồi ghi nhận đã nhận hàng. */
    void approveAndReceive(int id) throws Exception {
        var a = post("/api/returns/" + id + "/process", Map.of("action", "APPROVE", "returnTrackingCode", "GHN123456"),
                owner);
        assertEquals(200, a.getStatus(), a.getContentAsString());
        var b = post("/api/returns/" + id + "/process", Map.of("action", "RECEIVE"), owner);
        assertEquals(200, b.getStatus(), b.getContentAsString());
        assertEquals("RECEIVED", body(b).path("status").asText());
    }

    @Test
    @DisplayName("IT-RET-13 Hoàn tất với số nhập kho lớn hơn số thực nhận: 400, không đổi kho / tiền / trạng thái")
    void it13() throws Exception {
        int[] rr = pendingReturn();
        approveAndReceive(rr[1]);
        error(post("/api/returns/" + rr[1] + "/process", Map.of("action", "COMPLETE", "items", List.of(Map.of(
                        "returnRequestItemId", rr[2], "quantityReceived", 1, "quantityRestocked", 2,
                        "refundAmount", 199000))), owner),
                400, "INVALID_RESTOCKED_QTY", "Số lượng nhập lại kho không được vượt quá số lượng thực nhận.");
        assertEquals("RECEIVED", string("SELECT status FROM return_request WHERE return_request_id = ?", rr[1]));
        assertEquals(10, stock(detail));
        assertEquals(0, count("SELECT COUNT(*) FROM stock_adjustment"));
        assertEquals(0, count("SELECT refunded_amount FROM payment WHERE order_id = ?", rr[0]));
    }

    @Test
    @DisplayName("IT-RET-14 Hoàn tất hợp lệ: 200 COMPLETED, cộng tồn kho, ghi thẻ kho và tiền hoàn")
    void it14() throws Exception {
        int[] rr = pendingReturn();
        approveAndReceive(rr[1]);
        var r = post("/api/returns/" + rr[1] + "/process", Map.of("action", "COMPLETE", "items", List.of(Map.of(
                "returnRequestItemId", rr[2], "quantityReceived", 1, "quantityRestocked", 1,
                "refundAmount", 199000))), owner);
        assertEquals(200, r.getStatus(), r.getContentAsString());
        assertEquals("COMPLETED", body(r).path("status").asText());
        var item = db.queryForMap("SELECT * FROM return_request_item WHERE return_request_item_id = ?", rr[2]);
        assertEquals(1, ((Number) item.get("quantity_received")).intValue());
        assertEquals(1, ((Number) item.get("quantity_restocked")).intValue());
        assertEquals(11, stock(detail));
        assertEquals("Nhập lại kho từ đơn hoàn #ORD-20261125-FB1A2B (Yêu cầu #" + rr[1] + ")",
                string("SELECT reason FROM stock_adjustment WHERE detail_id = ? AND movement_type = 'RESTOCK'", detail));
        assertEquals(199000, count("SELECT refunded_amount FROM payment WHERE order_id = ?", rr[0]));
        assertEquals("PARTIALLY_REFUNDED", string("SELECT payment_status FROM orders WHERE order_id = ?", rr[0]));
    }

    @Test
    @DisplayName("IT-RET-16 Từ chối yêu cầu với lý do dưới 5 ký tự: 400, trạng thái không đổi")
    void it16() throws Exception {
        int[] rr = pendingReturn();
        error(post("/api/returns/" + rr[1] + "/process", Map.of("action", "REJECT", "note", "Ngan"), owner),
                400, "REJECT_REASON_REQUIRED", "Vui lòng nhập lý do từ chối (ít nhất 5 ký tự) để báo cho khách.");
        assertEquals("PENDING", string("SELECT status FROM return_request WHERE return_request_id = ?", rr[1]));
    }

    @Test
    @DisplayName("IT-RET-17 Từ chối yêu cầu với lý do hợp lệ: 200 REJECTED, báo cho khách")
    void it17() throws Exception {
        int[] rr = pendingReturn();
        var r = post("/api/returns/" + rr[1] + "/process", Map.of("action", "REJECT", "note", "Áo đã qua sử dụng"), owner);
        assertEquals(200, r.getStatus(), r.getContentAsString());
        assertEquals("REJECTED", body(r).path("status").asText());
        assertEquals("REJECTED", string("SELECT status FROM return_request WHERE return_request_id = ?", rr[1]));
        assertEquals(10, stock(detail));
        assertTrue(notificationTitles(khachA.id()).contains("Yêu cầu trả hàng không được chấp nhận"));
    }

    @Test
    @DisplayName("IT-RET-18 Gửi thêm yêu cầu khi đơn đang có yêu cầu PENDING: 400 RETURN_ALREADY_EXISTS, không lưu")
    void it18() throws Exception {
        int[] rr = pendingReturn();
        int item = count("SELECT order_item_id FROM order_item WHERE order_id = ?", rr[0]);
        error(postNoCsrf("/api/returns/public", publicReturn("ORD-20261125-FB1A2B", "0912345678", item, 1)),
                400, "RETURN_ALREADY_EXISTS", "Đơn hàng này đang có một yêu cầu hoàn trả đang được xử lý.");
        assertEquals(1, returns());
    }

    @Test
    @DisplayName("IT-RET-19 Tra cứu mã đơn không tồn tại: 404 ORDER_NOT_FOUND")
    void it19() throws Exception {
        error(get("/api/returns/track/ORD-00000000-NOPE00", null), 404, "ORDER_NOT_FOUND",
                "Không tìm thấy đơn hàng với mã: ORD-00000000-NOPE00");
    }
}
