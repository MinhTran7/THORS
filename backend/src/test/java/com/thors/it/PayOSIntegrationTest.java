package com.thors.it;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpServer;
import com.thors.module.account.entity.Account;
import com.thors.module.payment.util.PayOSSignatureUtils;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;

/**
 * Integration test cho sheet "PayOS" của Report-5.2: request HTTP (khách / PayOS) → Spring Security (phiên, CSRF;
 * webhook công khai, bỏ CSRF) → PaymentController → PayOSService / PayOSSignatureUtils → PaymentRepository /
 * OrderService (onOnlinePaymentPaid, thông báo) → H2 (it-v4-schema.sql). PayOS API là một HTTP server giả chạy cục bộ
 * (không gọi PayOS thật); khóa checksum chỉ dùng cho test.
 */
@DisplayName("PayOS Integration Test")
class PayOSIntegrationTest extends IntegrationTestBase {

    static final String CHECKSUM = "it-checksum-key";
    /** Trạng thái PayOS trả về khi hỏi GET /v2/payment-requests/{orderCode}. */
    static final Map<String, String> PAYOS_STATUS = new ConcurrentHashMap<>();
    static final HttpServer PAYOS = fakePayOS();

    static HttpServer fakePayOS() {
        try {
            var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/v2/payment-requests", ex -> {
                String body;
                if ("POST".equals(ex.getRequestMethod())) {
                    body = "{\"code\":\"00\",\"desc\":\"success\",\"data\":{\"checkoutUrl\":\"https://pay.payos.vn/web/it\","
                            + "\"qrCode\":\"000201010212\",\"accountNumber\":\"0123456789\",\"accountName\":\"THORS STUDIO\","
                            + "\"bin\":\"970422\",\"status\":\"PENDING\"}}";
                } else {
                    String ref = ex.getRequestURI().getPath().replaceAll(".*/", "");
                    body = "{\"code\":\"00\",\"desc\":\"success\",\"data\":{\"status\":\""
                            + PAYOS_STATUS.getOrDefault(ref, "PENDING") + "\",\"transactions\":[{\"counterAccountNumber\":"
                            + "\"0123456789\",\"counterAccountName\":\"NGUYEN VAN AN\"}]}}";
                }
                byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
                ex.getResponseHeaders().add("Content-Type", "application/json");
                ex.sendResponseHeaders(200, bytes.length);
                ex.getResponseBody().write(bytes);
                ex.close();
            });
            server.start();
            return server;
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    @DynamicPropertySource
    static void payos(DynamicPropertyRegistry r) {
        r.add("thors.payos.enabled", () -> "true");
        r.add("thors.payos.client-id", () -> "it-client");
        r.add("thors.payos.api-key", () -> "it-api-key");
        r.add("thors.payos.checksum-key", () -> CHECKSUM);
        r.add("thors.payos.endpoint", () -> "http://127.0.0.1:" + PAYOS.getAddress().getPort());
    }

    @AfterAll
    static void stopPayOS() {
        PAYOS.stop(0);
    }

    Account khachA;
    Account ownerAccount;
    MockHttpSession sessionA;

    @BeforeEach
    void seed() throws Exception {
        PAYOS_STATUS.clear();
        ownerAccount = account("OWNER", "Chu Cua Hang", "owner@thors.vn");
        khachA = account("CUSTOMER", "Khach A", "khacha@thors.vn", "0912345678", null);
        sessionA = login("khacha@thors.vn");
    }

    /** Đơn online của khách; expiresInMinutes = hạn thanh toán so với bây giờ (UTC). */
    int order(String number, int userId, String status, String paymentStatus, long expiresInMinutes) {
        int id = insert("INSERT INTO orders (order_number, order_type, user_id, delivery_name, delivery_phone,"
                        + " delivery_address, order_status, payment_method, payment_status, items_amount, shipping_fee,"
                        + " total_amount, payment_expires_at) VALUES (?, 'Online', ?, 'Nguyen Van An', '0912345678',"
                        + " '12 Lê Lợi, TP Hồ Chí Minh', ?, 'ONLINE', ?, 398000, 30000, 428000, ?)",
                number, userId, status, paymentStatus,
                LocalDateTime.now(ZoneOffset.UTC).plusMinutes(expiresInMinutes));
        insert("INSERT INTO order_item (order_id, detail_id, quantity, unit_price, product_name_snapshot, size_snapshot,"
                + " color_snapshot) VALUES (?, 1, 2, 199000, 'Áo thun basic', 'M', 'Đen')", id);
        return id;
    }

    int payments() {
        return count("SELECT COUNT(*) FROM payment");
    }

    MockHttpServletResponse createLink(Object orderId, MockHttpSession session) throws Exception {
        return post("/api/payment/payos/create-link", orderId == null ? Map.of() : Map.of("orderId", orderId), session);
    }

    MockHttpServletResponse webhook(Map<String, Object> data, String signature) throws Exception {
        var payload = Map.of("code", "00", "desc", "success", "success", true, "data", data, "signature", signature);
        var r = mvc.perform(MockMvcRequestBuilders.post("/api/payment/payos/webhook")
                .contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(payload)))
                .andReturn().getResponse();
        r.setCharacterEncoding("UTF-8");
        return r;
    }

    Map<String, Object> paidData(long orderCode, long amount) {
        var data = new LinkedHashMap<String, Object>();
        data.put("orderCode", orderCode);
        data.put("amount", amount);
        data.put("description", "DH ORD20261128AB12CD");
        data.put("code", "00");
        data.put("desc", "success");
        data.put("reference", "FT123");
        data.put("counterAccountNumber", "0123456789");
        data.put("counterAccountName", "NGUYEN VAN AN");
        data.put("counterAccountBankName", "Vietcombank");
        return data;
    }

    @Test
    @DisplayName("IT-PAY-01 Khách tạo link PayOS cho đơn của mình: 200, có link + QR, lưu lần thanh toán PENDING")
    void it01() throws Exception {
        int id = order("ORD-20261128-AB12CD", khachA.id(), "AWAITING_PAYMENT", "UNPAID", 10);
        var r = createLink(id, sessionA);
        assertEquals(200, r.getStatus(), r.getContentAsString());
        var b = body(r);
        assertEquals("ORD-20261128-AB12CD", b.path("orderNumber").asText());
        assertEquals(13, b.path("orderCode").asText().length());
        assertEquals(428000, b.path("amount").asLong());
        assertEquals("https://pay.payos.vn/web/it", b.path("checkoutUrl").asText());
        assertEquals("000201010212", b.path("qrCode").asText());
        assertEquals("PENDING", b.path("status").asText());
        long left = b.path("expiresInSeconds").asLong();
        assertTrue(left > 0 && left <= 600, "expiresInSeconds = " + left);
        var p = db.queryForMap("SELECT * FROM payment WHERE order_id = ?", id);
        assertEquals(b.path("orderCode").asText(), p.get("transaction_ref"));
        assertEquals("PENDING", p.get("payment_status"));
        assertEquals(428000, ((Number) p.get("amount")).intValue());
        assertEquals("PAYOS", p.get("provider"));
    }

    @Test
    @DisplayName("IT-PAY-02 Thiếu orderId: 400, không gọi PayOS, không lưu")
    void it02() throws Exception {
        error(createLink(null, sessionA), 400, "VALIDATION", "orderId không được để trống");
        assertEquals(0, payments());
    }

    @Test
    @DisplayName("IT-PAY-03 Khách B thanh toán đơn của khách A: 403")
    void it03() throws Exception {
        int id = order("ORD-20261128-AB12CD", khachA.id(), "AWAITING_PAYMENT", "UNPAID", 10);
        account("CUSTOMER", "Khach B", "khachb@thors.vn");
        error(createLink(id, login("khachb@thors.vn")), 403, "FORBIDDEN", "Bạn không có quyền truy cập đơn hàng này.");
        assertEquals(0, payments());
    }

    @Test
    @DisplayName("IT-PAY-04 Đơn đã thanh toán: 400 ALREADY_PAID")
    void it04() throws Exception {
        int id = order("ORD-20261127-PAID01", khachA.id(), "PENDING_CONFIRMATION", "PAID", 10);
        error(createLink(id, sessionA), 400, "ALREADY_PAID", "Đơn hàng đã được thanh toán thành công trước đó.");
        assertEquals(0, payments());
    }

    @Test
    @DisplayName("IT-PAY-05 Đơn đã hủy: 400 INVALID_ORDER_STATUS")
    void it05() throws Exception {
        int id = order("ORD-20261127-CANC01", khachA.id(), "CANCELLED", "UNPAID", 10);
        error(createLink(id, sessionA), 400, "INVALID_ORDER_STATUS",
                "Đơn hàng đã đóng hoặc bị hủy, không thể thanh toán.");
        assertEquals(0, payments());
    }

    @Test
    @DisplayName("IT-PAY-06 Đã quá 10 phút thanh toán: 400 PAYMENT_EXPIRED")
    void it06() throws Exception {
        int id = order("ORD-20261127-EXP001", khachA.id(), "AWAITING_PAYMENT", "UNPAID", -1);
        error(createLink(id, sessionA), 400, "PAYMENT_EXPIRED",
                "Đơn hàng đã quá thời gian thanh toán (10 phút) nên không thể thanh toán nữa. Vui lòng đặt lại đơn mới.");
        assertEquals(0, payments());
    }

    @Test
    @DisplayName("IT-PAY-07 Tạo link không có CSRF token: 403")
    void it07() throws Exception {
        int id = order("ORD-20261128-AB12CD", khachA.id(), "AWAITING_PAYMENT", "UNPAID", 10);
        var r = mvc.perform(MockMvcRequestBuilders.post("/api/payment/payos/create-link").session(sessionA)
                .contentType(MediaType.APPLICATION_JSON).content("{\"orderId\":" + id + "}")).andReturn().getResponse();
        r.setCharacterEncoding("UTF-8");
        error(r, 403, "FORBIDDEN", "Yêu cầu không hợp lệ hoặc không có quyền truy cập.");
        assertEquals(0, payments());
    }

    /** Tạo đơn + link; trả {orderId, orderCode}. */
    long[] linked() throws Exception {
        int id = order("ORD-20261128-AB12CD", khachA.id(), "AWAITING_PAYMENT", "UNPAID", 10);
        var r = createLink(id, sessionA);
        assertEquals(200, r.getStatus(), r.getContentAsString());
        return new long[] {id, body(r).path("orderCode").asLong()};
    }

    @Test
    @DisplayName("IT-PAY-08 Webhook '00' đúng chữ ký: 200, payment SUCCESS, đơn PAID → chờ xác nhận, gửi thông báo")
    void it08() throws Exception {
        long[] l = linked();
        var data = paidData(l[1], 428000);
        var r = webhook(data, PayOSSignatureUtils.createDataSignature(data, CHECKSUM));
        assertEquals(200, r.getStatus(), r.getContentAsString());
        assertEquals(0, body(r).path("error").asInt());
        assertEquals("Webhook processed successfully", body(r).path("message").asText());
        var p = db.queryForMap("SELECT * FROM payment WHERE order_id = ?", (int) l[0]);
        assertEquals("SUCCESS", p.get("payment_status"));
        assertNotNull(p.get("paid_at"));
        assertEquals("0123456789", p.get("payer_account_number"));
        assertEquals("NGUYEN VAN AN", p.get("payer_account_name"));
        var o = db.queryForMap("SELECT * FROM orders WHERE order_id = ?", (int) l[0]);
        assertEquals("PAID", o.get("payment_status"));
        assertEquals("PENDING_CONFIRMATION", o.get("order_status"));
        assertTrue(notificationTitles(khachA.id()).contains("Thanh toán thành công"));
        assertTrue(!notificationTitles(ownerAccount.id()).isEmpty());
    }

    @Test
    @DisplayName("IT-PAY-09 Webhook sai chữ ký: 400 INVALID_SIGNATURE, dữ liệu không đổi")
    void it09() throws Exception {
        long[] l = linked();
        error(webhook(paidData(l[1], 428000), "abc123"), 400, "INVALID_SIGNATURE",
                "Chữ ký webhook PayOS không hợp lệ.");
        assertEquals("PENDING", string("SELECT payment_status FROM payment WHERE order_id = ?", (int) l[0]));
        assertEquals("UNPAID", string("SELECT payment_status FROM orders WHERE order_id = ?", (int) l[0]));
    }

    @Test
    @DisplayName("IT-PAY-10 PayOS gửi lại đúng webhook đó: 200, không cập nhật / thông báo trùng")
    void it10() throws Exception {
        long[] l = linked();
        var data = paidData(l[1], 428000);
        String sig = PayOSSignatureUtils.createDataSignature(data, CHECKSUM);
        assertEquals(200, webhook(data, sig).getStatus());
        int notes = count("SELECT COUNT(*) FROM notification");
        var r = webhook(data, sig);
        assertEquals(200, r.getStatus(), r.getContentAsString());
        assertEquals("PAID", string("SELECT payment_status FROM orders WHERE order_id = ?", (int) l[0]));
        assertEquals("PENDING_CONFIRMATION", string("SELECT order_status FROM orders WHERE order_id = ?", (int) l[0]));
        assertEquals(notes, count("SELECT COUNT(*) FROM notification"));
    }

    @Test
    @DisplayName("IT-PAY-11 Webhook đúng chữ ký nhưng orderCode lạ (PayOS gửi thử): 200, không đổi gì")
    void it11() throws Exception {
        long[] l = linked();
        var data = new LinkedHashMap<String, Object>(Map.of("orderCode", 123, "amount", 3000, "code", "00",
                "desc", "success"));
        var r = webhook(data, PayOSSignatureUtils.createDataSignature(data, CHECKSUM));
        assertEquals(200, r.getStatus(), r.getContentAsString());
        assertEquals(0, body(r).path("error").asInt());
        assertEquals("PENDING", string("SELECT payment_status FROM payment WHERE order_id = ?", (int) l[0]));
        assertEquals("UNPAID", string("SELECT payment_status FROM orders WHERE order_id = ?", (int) l[0]));
    }

    @Test
    @DisplayName("IT-PAY-12 Webhook không tới nhưng khách đã trả: kiểm tra trạng thái đồng bộ PAID từ PayOS")
    void it12() throws Exception {
        long[] l = linked();
        PAYOS_STATUS.put(String.valueOf(l[1]), "PAID");
        var r = get("/api/payment/payos/status/" + l[0], sessionA);
        assertEquals(200, r.getStatus(), r.getContentAsString());
        var b = body(r);
        assertTrue(b.path("paid").asBoolean());
        assertEquals("PAID", b.path("paymentStatus").asText());
        var p = db.queryForMap("SELECT * FROM payment WHERE order_id = ?", (int) l[0]);
        assertEquals("SUCCESS", p.get("payment_status"));
        assertNotNull(p.get("paid_at"));
        assertEquals("0123456789", p.get("payer_account_number"));
        assertEquals("PAID", string("SELECT payment_status FROM orders WHERE order_id = ?", (int) l[0]));
        assertEquals("PENDING_CONFIRMATION", string("SELECT order_status FROM orders WHERE order_id = ?", (int) l[0]));
    }

    @Test
    @DisplayName("IT-PAY-13 Webhook đúng chữ ký nhưng code khác '00' (thanh toán không thành công): 200, đơn không đổi")
    void it13() throws Exception {
        long[] l = linked();
        var data = paidData(l[1], 428000);
        data.put("code", "01");
        data.put("desc", "failed");
        var r = webhook(data, PayOSSignatureUtils.createDataSignature(data, CHECKSUM));
        assertEquals(200, r.getStatus(), r.getContentAsString());
        assertEquals(0, body(r).path("error").asInt());
        assertEquals("PENDING", string("SELECT payment_status FROM payment WHERE order_id = ?", (int) l[0]));
        assertEquals("UNPAID", string("SELECT payment_status FROM orders WHERE order_id = ?", (int) l[0]));
    }

    @Test
    @DisplayName("IT-PAY-14 Kiểm tra trạng thái khi PayOS chưa nhận tiền: 200, paid = false, đơn vẫn UNPAID")
    void it14() throws Exception {
        long[] l = linked();
        var r = get("/api/payment/payos/status/" + l[0], sessionA);
        assertEquals(200, r.getStatus(), r.getContentAsString());
        assertEquals(false, body(r).path("paid").asBoolean());
        assertEquals("UNPAID", body(r).path("paymentStatus").asText());
        assertEquals("PENDING", string("SELECT payment_status FROM payment WHERE order_id = ?", (int) l[0]));
    }

    @Test
    @DisplayName("IT-PAY-15 Kiểm tra trạng thái đơn không tồn tại: 404 ORDER_NOT_FOUND")
    void it15() throws Exception {
        error(get("/api/payment/payos/status/999999", sessionA), 404, "ORDER_NOT_FOUND", "Không tìm thấy đơn hàng.");
    }

    @Test
    @DisplayName("IT-PAY-16 Khách B kiểm tra trạng thái đơn của khách A: 403 FORBIDDEN")
    void it16() throws Exception {
        int id = order("ORD-20261128-AB12CD", khachA.id(), "AWAITING_PAYMENT", "UNPAID", 10);
        account("CUSTOMER", "Khach B", "khachb@thors.vn");
        error(get("/api/payment/payos/status/" + id, login("khachb@thors.vn")), 403, "FORBIDDEN",
                "Bạn không có quyền truy cập đơn hàng này.");
    }
}
