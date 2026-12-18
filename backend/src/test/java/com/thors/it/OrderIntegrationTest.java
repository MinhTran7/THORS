package com.thors.it;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;

import com.fasterxml.jackson.databind.JsonNode;
import com.thors.module.account.entity.Account;
import com.thors.module.order.client.GhnClient;
import com.thors.module.order.service.GhnTrackingScheduler;
import com.thors.module.order.service.OrderScheduler;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;

/**
 * Integration test tab "Order" (IT-ORD-01..29) của Report-5.2_Integration Test: CheckoutController / OrderController /
 * GhnController / GhnWebhookController ↔ OrderService / DeliveryProofService / GhnShippingService / GhnStatusService /
 * OrderScheduler / GhnTrackingScheduler ↔ OrderRepository ↔ DB ↔ NotificationPublisher. GHN API và Cloudinary là đồ
 * giả; tác vụ định kỳ được gọi trực tiếp thay vì chờ.
 */
class OrderIntegrationTest extends IntegrationTestBase {
    static final String TRACKING = "GHN-LBK7X9";

    @Autowired OrderScheduler scheduler;
    @Autowired GhnTrackingScheduler tracking;

    Account owner;
    Account family;
    Account customer;
    Account customerB;
    int detailId;
    MockHttpSession ownerS;
    MockHttpSession customerS;

    @BeforeEach
    void seed() throws Exception {
        Account admin = account("ADMIN", "Quản trị viên", "admin@example.com");
        owner = account("OWNER", "Chủ shop Minh", "owner@example.com", "0901000001", admin.id());
        family = account("FAMILY_MEMBER", "Người nhà Lan", "family@example.com", "0901000002", owner.id());
        customer = account("CUSTOMER", "Khách A", "customer@example.com", "0912345678", null);
        customerB = account("CUSTOMER", "Khách B", "customer-b@example.com", "0987654321", null);
        detailId = variant(product(category("Áo", null), "Áo thun basic"), "M", "Trắng", 200_000, 10);
        ownerS = login(owner);
        customerS = login(customer);
    }

    // ------------------------------------------------------------------ Hàm phụ

    JsonNode checkout(MockHttpSession s, String paymentMethod) throws Exception {
        Map<String, Object> body = new HashMap<>();
        body.put("shippingAddress", Map.of("recipientName", "Khách A", "phone", "0912345678",
                "provinceName", "Hà Nội", "wardName", "Phường Láng", "addressDetail", "12 Láng Hạ"));
        body.put("paymentMethod", paymentMethod);
        body.put("items", List.of(Map.of("productVariantId", detailId, "quantity", 2)));
        var r = post("/api/checkout", body, s);
        assertEquals(201, r.getStatus(), r.getContentAsString());
        return body(r);
    }

    /** POST với tham số dạng form/query (OrderController nhận @RequestParam). */
    MockHttpServletResponse form(String path, MockHttpSession s, String... kv) throws Exception {
        var req = MockMvcRequestBuilders.post(path);
        for (int i = 0; i < kv.length; i += 2) req.param(kv[i], kv[i + 1]);
        return send(req, s);
    }

    MockHttpServletResponse status(int id, MockHttpSession s, String... kv) throws Exception {
        return form("/api/orders/" + id + "/status", s, kv);
    }

    void ok(MockHttpServletResponse r) throws Exception {
        assertEquals(200, r.getStatus(), r.getContentAsString());
    }

    int cod() throws Exception {
        return checkout(customerS, "COD").path("id").asInt();
    }

    int confirmed() throws Exception {
        int id = cod();
        ok(status(id, ownerS, "status", "AWAITING_PICKUP"));
        return id;
    }

    int selfShipping() throws Exception {
        int id = confirmed();
        ok(status(id, ownerS, "status", "SHIPPING", "carrier", "SELF"));
        return id;
    }

    int delivered() throws Exception {
        int id = selfShipping();
        ok(deliveredWith(id, new MockMultipartFile("images", "a.jpg", "image/jpeg", jpg(64))));
        return id;
    }

    MockHttpServletResponse deliveredWith(int id, MockMultipartFile... images) throws Exception {
        var req = multipart("/api/orders/" + id + "/delivered");
        for (var f : images) req.file(f);
        req.param("note", "Giao cho bảo vệ");
        return send(req, ownerS);
    }

    void ghnCatalog() {
        when(ghn.provinces()).thenReturn(List.of(new GhnClient.Area("201", "Hà Nội", List.of())));
        when(ghn.wards(201)).thenReturn(List.of(new GhnClient.Area("1001", "Phường Láng", List.of())));
        when(ghn.suggest(any())).thenReturn(new GhnClient.Suggestion("201", "1001"));
        when(ghn.create(any())).thenReturn(new GhnClient.Created(TRACKING, 32_000, "2026-12-15T10:00:00Z"));
    }

    int ghnShipped() throws Exception {
        ghnCatalog();
        int id = confirmed();
        ok(status(id, ownerS, "status", "SHIPPING", "carrier", "GHN", "ghnProvinceId", "201", "ghnWardId", "1001",
                "weightG", "600"));
        return id;
    }

    MockHttpServletResponse webhook(String key, Map<String, Object> body) throws Exception {
        return post("/api/ghn/webhook/" + key, body, null);
    }

    Map<String, Object> event(String status, String time) {
        return Map.of("OrderCode", TRACKING, "Status", status, "Time", time);
    }

    int awaitingPayment() throws Exception {
        return checkout(customerS, "ONLINE").path("id").asInt();
    }

    int paidOnline() throws Exception {
        int id = awaitingPayment();
        ok(post("/api/orders/" + id + "/paid", null, ownerS));
        return id;
    }

    /** Đơn đã thanh toán online bị cửa hàng từ chối: REFUND_PENDING, chưa có tài khoản hoàn. */
    int refundPendingWithoutAccount() throws Exception {
        int id = paidOnline();
        ok(status(id, ownerS, "status", "REJECTED", "reason", "Hết hàng"));
        return id;
    }

    /** Khách hủy đơn đã thanh toán online kèm tài khoản hoàn (IT-ORD-06). */
    MockHttpServletResponse customerCancelPaid(int id) throws Exception {
        return status(id, customerS, "status", "CANCELLED", "reason", "Đổi ý", "refundBankBin", "970436",
                "refundAccountNumber", "0123456789", "refundAccountName", "Nguyen Van A");
    }

    Map<String, Object> order(int id) {
        return db.queryForMap("SELECT * FROM orders WHERE order_id = ?", id);
    }

    String shipmentStatus(int id) {
        return string("SELECT status FROM shipment WHERE order_id = ? AND direction = 'OUTBOUND'", id);
    }

    String number(int id) {
        return (String) order(id).get("order_number");
    }

    static String vnd(long amount) {
        return String.format(Locale.ROOT, "%,d", amount).replace(',', '.') + " ₫";
    }

    int notifications() {
        return count("SELECT COUNT(*) FROM notification");
    }

    // ------------------------------------------------------------------ Xem và xử lý đơn online

    @Test
    @DisplayName("IT-ORD-01: Danh sách đơn theo tab và bảng đếm khớp nhau")
    void itOrd01() throws Exception {
        cod();
        confirmed();
        confirmed();
        selfShipping();
        awaitingPayment();
        insert("INSERT INTO orders (order_number, order_type, user_id, order_status, payment_method, payment_status,"
                + " items_amount, total_amount) VALUES ('POS-1', 'In-Store', ?, 'AWAITING_PICKUP', 'CASH', 'PAID', 1, 1)",
                owner.id());

        var counts = get("/api/orders/board-counts", ownerS);
        ok(counts);
        var page = get("/api/orders?tab=TO_SHIP&sub=UNPROCESSED&page=0&size=20", ownerS);
        ok(page);
        int db = count("SELECT COUNT(*) FROM orders o LEFT JOIN shipment s ON s.order_id = o.order_id"
                + " AND s.direction = 'OUTBOUND' WHERE o.order_type = 'Online' AND o.order_status = 'AWAITING_PICKUP'"
                + " AND (s.carrier IS NULL)");
        assertEquals(2, db);
        assertEquals(db, body(counts).path("TO_SHIP.UNPROCESSED").asInt(), body(counts).toString());
        assertEquals(db, body(page).path("total").asInt());
        for (JsonNode item : body(page).path("items"))
            assertNotEquals("POS-1", item.path("orderNumber").asText(), "Chỉ có đơn Online");
    }

    @Test
    @DisplayName("IT-ORD-02: Khách không xem được đơn của khách khác")
    void itOrd02() throws Exception {
        int other = checkout(login(customerB), "COD").path("id").asInt();
        error(get("/api/orders/" + other, customerS), 404, "ORDER_NOT_FOUND", "Không tìm thấy đơn hàng.");
    }

    @Test
    @DisplayName("IT-ORD-03: Owner xác nhận đơn COD: trừ tồn kho, báo khách và người nhà")
    void itOrd03() throws Exception {
        int id = cod();
        int before = stock(detailId);
        int notesOwner = notificationTitles(owner.id()).size();
        ok(status(id, ownerS, "status", "AWAITING_PICKUP"));
        assertEquals("AWAITING_PICKUP", order(id).get("order_status"));
        assertEquals(before - 2, stock(detailId));
        assertTrue(count("SELECT COUNT(*) FROM notification WHERE user_id = ? AND type = 'ORDER_STATUS' AND title = ?",
                customer.id(), "Đơn hàng đã được xác nhận") == 1);
        assertTrue(notificationMessages(family.id()).contains("Đơn " + number(id) + " đã được Chủ shop Minh xác nhận."),
                notificationMessages(family.id()).toString());
        assertEquals(notesOwner, notificationTitles(owner.id()).size(), "Owner không tự nhận");
    }

    @Test
    @DisplayName("IT-ORD-04: Owner từ chối đơn kèm lý do")
    void itOrd04() throws Exception {
        int id = cod();
        ok(status(id, ownerS, "status", "REJECTED", "reason", "Hết size"));
        assertEquals("REJECTED", order(id).get("order_status"));
        assertEquals("Hết size", order(id).get("cancel_reason"));
        assertTrue(notificationMessages(customer.id()).contains("Đơn " + number(id) + " bị từ chối: Hết size"));
    }

    @Test
    @DisplayName("IT-ORD-05: Lý do quá 255 ký tự bị từ chối")
    void itOrd05() throws Exception {
        int id = cod();
        error(status(id, ownerS, "status", "REJECTED", "reason", "x".repeat(256)), 400, "REASON",
                "Lý do quá dài (tối đa 255 ký tự).");
        assertEquals("PENDING_CONFIRMATION", order(id).get("order_status"));
    }

    @Test
    @DisplayName("IT-ORD-06: Khách hủy đơn đã thanh toán online, chuyển chờ hoàn tiền")
    void itOrd06() throws Exception {
        int id = paidOnline();
        int familyNotes = notificationTitles(family.id()).size();
        ok(customerCancelPaid(id));
        assertEquals("CANCELLED", order(id).get("order_status"));
        assertEquals("REFUND_PENDING", order(id).get("payment_status"));
        assertEquals("NGUYEN VAN A", string("SELECT refund_account_name FROM payment WHERE order_id = ?"
                + " AND payment_status = 'SUCCESS'", id));
        assertTrue(notificationTitles(owner.id()).contains("Cần hoàn tiền cho khách"));
        assertFalse(notificationTitles(family.id()).subList(familyNotes, notificationTitles(family.id()).size())
                .contains("Cần hoàn tiền cho khách"), "Chỉ Owner nhận");
    }

    @Test
    @DisplayName("IT-ORD-07: Khách xác nhận đã nhận hàng")
    void itOrd07() throws Exception {
        int id = delivered();
        ok(status(id, customerS, "status", "COMPLETED"));
        assertEquals("COMPLETED", order(id).get("order_status"));
        for (Account store : List.of(owner, family))
            assertTrue(notificationTitles(store.id()).contains("Khách đã nhận hàng"), store.role());
    }

    @Test
    @DisplayName("IT-ORD-08: Family Member không được xác nhận đã thu tiền")
    void itOrd08() throws Exception {
        int id = awaitingPayment();
        error(post("/api/orders/" + id + "/paid", null, login(family)), 403, "ROLE", "Chỉ Owner được xác nhận đã thu tiền.");
        assertEquals("UNPAID", order(id).get("payment_status"));
    }

    @Test
    @DisplayName("IT-ORD-09: Owner xác nhận đã thu tiền đơn online")
    void itOrd09() throws Exception {
        int id = awaitingPayment();
        ok(post("/api/orders/" + id + "/paid", null, ownerS));
        assertEquals(1, count("SELECT COUNT(*) FROM payment WHERE order_id = ? AND provider = 'MANUAL'"
                + " AND payment_status = 'SUCCESS'", id));
        assertEquals("PAID", order(id).get("payment_status"));
        assertEquals("PENDING_CONFIRMATION", order(id).get("order_status"));
        assertTrue(notificationTitles(customer.id()).contains("Thanh toán thành công"));
        for (Account store : List.of(owner, family))
            assertTrue(notificationTitles(store.id()).contains("Có đơn hàng online mới"), store.role());
    }

    // ------------------------------------------------------------------ Giao hàng

    @Test
    @DisplayName("IT-ORD-10: Chuyển đơn sang Đang giao bằng cửa hàng tự giao")
    void itOrd10() throws Exception {
        int id = confirmed();
        int ownerNotes = notificationTitles(owner.id()).size();
        ok(status(id, ownerS, "status", "SHIPPING", "carrier", "SELF"));
        assertEquals("SHIPPING", order(id).get("order_status"));
        assertEquals("SELF", string("SELECT carrier FROM shipment WHERE order_id = ?", id));
        assertTrue(notificationMessages(customer.id()).contains("Đơn " + number(id) + " đang được cửa hàng giao đến bạn."));
        assertTrue(notificationTitles(customer.id()).contains("Đơn hàng đang được giao"));
        assertTrue(notificationMessages(family.id()).contains(
                "Đơn " + number(id) + " đã được Chủ shop Minh chuyển sang đang giao."));
        assertEquals(ownerNotes, notificationTitles(owner.id()).size(), "Owner không tự nhận");
    }

    @Test
    @DisplayName("IT-ORD-11: Gửi đơn qua GHN tạo vận đơn")
    void itOrd11() throws Exception {
        ghnCatalog();
        int id = confirmed();
        var suggest = get("/api/ghn/suggest?orderId=" + id, ownerS);
        ok(suggest);
        assertEquals("201", body(suggest).path("provinceId").asText());
        assertEquals("1001", body(suggest).path("wardId").asText());

        ok(status(id, ownerS, "status", "SHIPPING", "carrier", "GHN", "ghnProvinceId", "201", "ghnWardId", "1001",
                "weightG", "600"));
        assertEquals("AWAITING_PICKUP", order(id).get("order_status"));
        var s = db.queryForMap("SELECT * FROM shipment WHERE order_id = ?", id);
        assertEquals("GHN", s.get("carrier"));
        assertEquals(TRACKING, s.get("tracking_number"));
        assertTrue(notificationMessages(customer.id()).contains(
                "Đơn " + number(id) + " đã được tạo vận đơn GHN và đang chờ GHN đến lấy hàng."));

        ArgumentCaptor<GhnClient.CreateRequest> req = ArgumentCaptor.forClass(GhnClient.CreateRequest.class);
        verify(ghn, times(1)).create(req.capture());
        assertEquals("Khách A", req.getValue().toName());
        assertEquals("0912345678", req.getValue().toPhone());
        assertEquals("Hà Nội", req.getValue().toProvinceName());
        assertEquals("Phường Láng", req.getValue().toWardName());
        assertEquals("CREATED", s.get("status"), "Vận đơn GHN vừa tạo");
    }

    @Test
    @DisplayName("IT-ORD-12: Xác nhận đã giao kèm ảnh minh chứng")
    void itOrd12() throws Exception {
        int id = selfShipping();
        ok(deliveredWith(id, new MockMultipartFile("images", "a.jpg", "image/jpeg", jpg(64)),
                new MockMultipartFile("images", "b.jpg", "image/jpeg", jpg(80))));
        assertEquals("DELIVERED", order(id).get("order_status"));
        assertEquals("DELIVERED", shipmentStatus(id));

        var proof = get("/api/orders/" + id + "/delivery-proof", ownerS);
        ok(proof);
        assertEquals(2, body(proof).path("proof").path("imageUrls").size(), body(proof).toString());
        assertEquals("Giao cho bảo vệ", body(proof).path("proof").path("note").asText());

        ArgumentCaptor<Map> options = ArgumentCaptor.forClass(Map.class);
        verify(uploader, times(2)).upload(any(), options.capture());
        for (Map<?, ?> o : options.getAllValues()) {
            assertEquals("thors/delivery-proofs", o.get("folder"));
            assertTrue(o.get("public_id").toString().startsWith("o" + id + "_"), o.toString());
        }
        assertTrue(notificationTitles(customer.id()).contains("Đơn hàng đã giao"));
    }

    @Test
    @DisplayName("IT-ORD-13: Không xác nhận đã giao tay cho đơn GHN")
    void itOrd13() throws Exception {
        int id = ghnShipped();
        assertEquals("APPLIED", body(webhook(GHN_WEBHOOK_KEY, event("picked", "2026-12-12T03:00:00Z"))).path("result").asText());
        assertEquals("SHIPPING", order(id).get("order_status"));
        error(deliveredWith(id, new MockMultipartFile("images", "a.jpg", "image/jpeg", jpg(64))), 409, "CARRIER_MANAGED",
                "Đơn đã gửi GHN sẽ tự chuyển trạng thái khi GHN giao thành công.");
        verify(uploader, never()).upload(any(), anyMap());
    }

    @Test
    @DisplayName("IT-ORD-14: Báo giao không thành công (tự giao)")
    void itOrd14() throws Exception {
        int id = selfShipping();
        assertEquals("IN_TRANSIT", shipmentStatus(id));
        ok(form("/api/orders/" + id + "/delivery-failed", ownerS, "reason", "Khách không nghe máy"));
        assertEquals("FAILED", shipmentStatus(id));
        assertEquals("SHIPPING", order(id).get("order_status"));
        assertTrue(notificationTitles(customer.id()).contains("Giao hàng không thành công"));
        assertTrue(notificationMessages(customer.id()).contains("Cửa hàng chưa giao được đơn " + number(id)
                + " (Khách không nghe máy). Cửa hàng sẽ liên hệ với bạn để giao lại."));
    }

    @Test
    @DisplayName("IT-ORD-15: Giao lại sau khi giao không thành công")
    void itOrd15() throws Exception {
        int id = selfShipping();
        ok(form("/api/orders/" + id + "/delivery-failed", ownerS, "reason", "Khách không nghe máy"));
        ok(form("/api/orders/" + id + "/redeliver", ownerS));
        assertEquals("IN_TRANSIT", shipmentStatus(id));
        assertTrue(notificationTitles(customer.id()).contains("Đơn hàng đang được giao lại"));
        assertTrue(notificationMessages(customer.id()).contains("Cửa hàng đang giao lại đơn " + number(id) + " đến bạn."));
    }

    @Test
    @DisplayName("IT-ORD-16: Giao lại khi đơn chưa báo giao không thành công")
    void itOrd16() throws Exception {
        int id = selfShipping();
        error(form("/api/orders/" + id + "/redeliver", ownerS), 409, "ORDER_STATE",
                "Chỉ giao lại được đơn đang ở trạng thái giao không thành công.");
    }

    @Test
    @DisplayName("IT-ORD-17: Hủy đơn COD sau khi giao không thành công")
    void itOrd17() throws Exception {
        int id = selfShipping();
        ok(form("/api/orders/" + id + "/delivery-failed", ownerS, "reason", "Khách không nghe máy"));
        ok(form("/api/orders/" + id + "/cancel-failed", ownerS, "reason", "Khách từ chối nhận"));
        assertEquals("CANCELLED", order(id).get("order_status"));
        assertEquals("Giao không thành công: Khách từ chối nhận", order(id).get("cancel_reason"));
        assertTrue(notificationTitles(customer.id()).contains("Đơn hàng đã bị hủy"));
        for (Account store : List.of(owner, family)) {
            assertTrue(notificationTitles(store.id()).contains("Đơn hủy sau khi giao không thành công"), store.role());
            assertTrue(notificationMessages(store.id()).stream().anyMatch(m -> m.contains("nhập lại hàng hoàn")));
        }
    }

    // ------------------------------------------------------------------ GHN báo trạng thái

    @Test
    @DisplayName("IT-ORD-18: Webhook GHN \"picked\" chuyển vận đơn sang đang giao")
    void itOrd18() throws Exception {
        int id = ghnShipped();
        var r = webhook(GHN_WEBHOOK_KEY, event("picked", "2026-12-12T03:00:00Z"));
        ok(r);
        assertEquals(200, body(r).path("code").asInt());
        assertEquals("APPLIED", body(r).path("result").asText());
        assertEquals("IN_TRANSIT", shipmentStatus(id));
        assertTrue(notificationMessages(customer.id()).contains(
                "GHN đã lấy hàng đơn " + number(id) + " và đang giao đến bạn."));
        for (Account store : List.of(owner, family))
            assertTrue(notificationTitles(store.id()).contains("GHN đã lấy hàng"), store.role());
    }

    @Test
    @DisplayName("IT-ORD-19: GHN gửi lại cùng sự kiện")
    void itOrd19() throws Exception {
        ghnShipped();
        ok(webhook(GHN_WEBHOOK_KEY, event("picked", "2026-12-12T03:00:00Z")));
        int notes = notifications();
        var r = webhook(GHN_WEBHOOK_KEY, event("picked", "2026-12-12T03:00:00Z"));
        ok(r);
        assertEquals("DUPLICATE", body(r).path("result").asText());
        assertEquals(notes, notifications());
    }

    @Test
    @DisplayName("IT-ORD-20: Webhook \"delivered\" chuyển đơn sang Đã giao")
    void itOrd20() throws Exception {
        int id = ghnShipped();
        ok(webhook(GHN_WEBHOOK_KEY, event("picked", "2026-12-12T03:00:00Z")));
        var r = webhook(GHN_WEBHOOK_KEY, event("delivered", "2026-12-12T08:00:00Z"));
        ok(r);
        assertEquals("APPLIED", body(r).path("result").asText());
        assertEquals("DELIVERED", order(id).get("order_status"));
        assertTrue(notificationMessages(customer.id()).contains("Đơn " + number(id) + " đã được GHN giao thành công."));
    }

    @Test
    @DisplayName("IT-ORD-21: Webhook sai khóa bí mật")
    void itOrd21() throws Exception {
        int id = ghnShipped();
        String before = shipmentStatus(id);
        assertEquals(404, webhook("sai-khoa", event("picked", "2026-12-12T03:00:00Z")).getStatus());
        assertEquals(before, shipmentStatus(id));
    }

    @Test
    @DisplayName("IT-ORD-22: Webhook không có Status (sự kiện đổi cân nặng)")
    void itOrd22() throws Exception {
        int id = ghnShipped();
        var before = db.queryForMap("SELECT * FROM shipment WHERE order_id = ?", id);
        int notes = notifications();
        var r = webhook(GHN_WEBHOOK_KEY, Map.of("OrderCode", TRACKING, "Type", "update_weight"));
        ok(r);
        assertEquals(200, body(r).path("code").asInt());
        assertEquals("IGNORED", body(r).path("result").asText());
        assertEquals(before, db.queryForMap("SELECT * FROM shipment WHERE order_id = ?", id));
        assertEquals(notes, notifications());
    }

    @Test
    @DisplayName("IT-ORD-23: Hỏi định kỳ GHN cập nhật khi webhook bị lỡ")
    void itOrd23() throws Exception {
        int id = ghnShipped();
        when(ghn.detail(TRACKING)).thenReturn(new GhnClient.Tracking("delivering", "2026-12-12T04:00:00Z", null));
        tracking.poll();
        assertEquals("IN_TRANSIT", shipmentStatus(id));
        assertEquals("SHIPPING", order(id).get("order_status"));
        assertTrue(notificationTitles(customer.id()).contains("Đơn hàng đang được giao"));
    }

    // ------------------------------------------------------------------ Tác vụ định kỳ và hoàn tiền

    @Test
    @DisplayName("IT-ORD-24: Đơn online quá 10 phút chưa thanh toán tự hết hạn")
    void itOrd24() throws Exception {
        int id = awaitingPayment();
        db.update("UPDATE orders SET payment_expires_at = ? WHERE order_id = ?",
                LocalDateTime.now(ZoneOffset.UTC).minusMinutes(11), id);
        scheduler.expireUnpaid();
        assertEquals("EXPIRED", order(id).get("order_status"));
        assertEquals("Hết hạn thanh toán", order(id).get("cancel_reason"));
        assertTrue(notificationTitles(customer.id()).contains("Đơn hàng đã hết hạn"));
        assertTrue(notificationMessages(customer.id()).contains(
                "Đơn " + number(id) + " đã quá 10 phút chưa thanh toán nên đã bị hủy."));
    }

    @Test
    @DisplayName("IT-ORD-25: Đơn đã giao quá 3 ngày tự hoàn tất")
    void itOrd25() throws Exception {
        int id = delivered();
        db.update("UPDATE shipment SET delivered_at = ? WHERE order_id = ?",
                LocalDateTime.now(ZoneOffset.UTC).minusDays(4), id);
        scheduler.run();
        assertEquals("COMPLETED", order(id).get("order_status"));
        assertTrue(notificationTitles(customer.id()).contains("Đơn hàng hoàn tất"));
        for (Account store : List.of(owner, family))
            assertTrue(notificationTitles(store.id()).contains("Đơn hàng tự động hoàn tất"), store.role());
    }

    @Test
    @DisplayName("IT-ORD-26: Owner xác nhận đã hoàn tiền")
    void itOrd26() throws Exception {
        int id = paidOnline();
        ok(customerCancelPaid(id));
        ok(post("/api/orders/" + id + "/refunded", null, ownerS));
        assertEquals("REFUNDED", order(id).get("payment_status"));
        long total = ((Number) order(id).get("total_amount")).longValue();
        assertTrue(notificationTitles(customer.id()).contains("Đã hoàn tiền"));
        assertTrue(notificationMessages(customer.id()).contains(
                "Cửa hàng đã hoàn " + vnd(total) + " cho đơn " + number(id) + "."));
    }

    @Test
    @DisplayName("IT-ORD-27: Không xác nhận hoàn tiền khi chưa có tài khoản nhận")
    void itOrd27() throws Exception {
        int id = refundPendingWithoutAccount();
        error(post("/api/orders/" + id + "/refunded", null, ownerS), 409, "REFUND_ACCOUNT_REQUIRED",
                "Tài khoản nhận hoàn chưa đầy đủ hoặc là tài khoản ví trung gian. Hãy nhập STK ngân hàng cá nhân của khách"
                        + " trước khi xác nhận đã hoàn tiền.");
        assertEquals("REFUND_PENDING", order(id).get("payment_status"));
    }

    @Test
    @DisplayName("IT-ORD-28: Khách gửi tài khoản nhận hoàn tiền")
    void itOrd28() throws Exception {
        int id = refundPendingWithoutAccount();
        ok(put("/api/orders/" + id + "/refund-account", Map.of("bankBin", "970436", "bankName", "VCB",
                "accountNumber", "0123 456 789", "accountName", "Nguyen Van A"), customerS));
        var p = db.queryForMap("SELECT refund_account_number, refund_account_name FROM payment WHERE order_id = ?"
                + " AND payment_status = 'SUCCESS'", id);
        assertEquals("0123456789", p.get("refund_account_number"));
        assertEquals("NGUYEN VAN A", p.get("refund_account_name"));
        assertTrue(notificationTitles(owner.id()).contains("Khách đã gửi tài khoản nhận hoàn tiền"));
    }

    @Test
    @DisplayName("IT-ORD-29: Số tài khoản hoàn tiền sai định dạng")
    void itOrd29() throws Exception {
        int id = refundPendingWithoutAccount();
        error(put("/api/orders/" + id + "/refund-account", Map.of("bankBin", "970436", "bankName", "VCB",
                        "accountNumber", "12345", "accountName", "Nguyen Van A"), customerS),
                400, "REFUND_ACCOUNT", "Số tài khoản chỉ gồm 6–19 chữ số.");
    }

    // ------------------------------------------------------------------ Tab SecurityTest (TC-SEC)

    @Test
    @DisplayName("TC-SEC-001: Khách không xem được đơn của khách khác, không lộ dữ liệu đơn")
    void tcSec001() throws Exception {
        int ofA = cod();
        var r = get("/api/orders/" + ofA, login(customerB));
        error(r, 404, "ORDER_NOT_FOUND", "Không tìm thấy đơn hàng.");
        assertFalse(r.getContentAsString().contains(number(ofA)), "Không lộ mã đơn");
    }

    @Test
    @DisplayName("TC-SEC-002: Family Member không được xác nhận đã hoàn tiền")
    void tcSec002() throws Exception {
        int id = paidOnline();
        ok(customerCancelPaid(id));
        error(post("/api/orders/" + id + "/refunded", null, login(family)), 403, "FORBIDDEN",
                "Yêu cầu không hợp lệ hoặc không có quyền truy cập.");
        assertEquals("REFUND_PENDING", order(id).get("payment_status"));
    }
}
