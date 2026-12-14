package com.thors.module.payment;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import com.thors.common.ApiException;
import com.thors.config.Settings;
import com.thors.module.account.entity.Account;
import com.thors.module.order.service.OrderService;
import com.thors.module.payment.config.PayOSProperties;
import com.thors.module.payment.dto.CreatePaymentLinkRequest;
import com.thors.module.payment.dto.PaymentLinkResponse;
import com.thors.module.payment.dto.PayOSWebhookPayload;
import com.thors.module.payment.repository.PaymentRepository;
import com.thors.module.payment.service.PayOSService;
import com.thors.module.payment.util.PayOSSignatureUtils;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.slf4j.LoggerFactory;

/**
 * Bổ sung cho PayOSServiceTest: mọi nhánh lỗi của createPaymentLink / handleWebhook / checkPaymentStatus.
 * PaymentRepository và OrderService là mock; PayOS API là HttpServer cục bộ (properties.endpoint trỏ vào đó).
 */
@ExtendWith(MockitoExtension.class)
class PayOSServiceUnitTest {

    private static final String CHECKSUM = "ad6ef479d6609c2abb01733a5b4a148b0a739f3b094984d606ca57c3e618041a";

    @Mock
    private PaymentRepository paymentRepository;

    @Mock
    private OrderService orderService;

    private PayOSProperties properties;
    private final ObjectMapper objectMapper = new ObjectMapper();
    private PayOSService service;

    // PayOS giả: trả body theo đường dẫn, ghi lại request cuối cùng
    private HttpServer server;
    private final Map<String, String> responses = new ConcurrentHashMap<>();
    private volatile String lastBody;
    private volatile String lastClientId;
    private volatile String lastApiKey;

    private ListAppender<ILoggingEvent> logs;
    private Logger serviceLogger;
    private Level previousLevel;

    private static Account account(int id, String role) {
        return new Account(id, role, "U" + id, "hash", "u" + id + "@example.com", "0900000000", "Hanoi", null,
                "ACTIVE", LocalDateTime.now(), LocalDateTime.now(), null, 1L, null);
    }

    private static PaymentRepository.OrderPayable order(int userId, long total, String paymentStatus, String orderStatus) {
        return new PaymentRepository.OrderPayable(
                10, "ORD-10", userId, total, paymentStatus, orderStatus, "ONLINE", "Receiver", "0912345678", "Address");
    }

    @BeforeEach
    void setUp() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            lastBody = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            lastClientId = exchange.getRequestHeaders().getFirst("x-client-id");
            lastApiKey = exchange.getRequestHeaders().getFirst("x-api-key");
            String body = responses.getOrDefault(exchange.getRequestURI().getPath(), "{\"code\":\"99\",\"desc\":\"not mocked\"}");
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();

        properties = new PayOSProperties();
        properties.setEnabled(true);
        properties.setClientId("test-client-id");
        properties.setApiKey("test-api-key");
        properties.setChecksumKey(CHECKSUM);
        properties.setEndpoint("http://127.0.0.1:" + server.getAddress().getPort());

        Settings settings = new Settings("http://localhost:3000", null, null, null, null, null);
        service = new PayOSService(properties, settings, paymentRepository, objectMapper, orderService);

        serviceLogger = (Logger) LoggerFactory.getLogger(PayOSService.class);
        // application-test.yml đặt root=WARN; bật INFO cho logger này để kiểm tra log
        previousLevel = serviceLogger.getLevel();
        serviceLogger.setLevel(Level.INFO);
        logs = new ListAppender<>();
        logs.start();
        serviceLogger.addAppender(logs);
    }

    @AfterEach
    void tearDown() {
        serviceLogger.detachAppender(logs);
        serviceLogger.setLevel(previousLevel);
        server.stop(0);
    }

    private boolean logged(Level level, String fragment) {
        return logs.list.stream().anyMatch(e -> e.getLevel() == level && e.getFormattedMessage().contains(fragment));
    }

    private static void assertApi(ApiException ex, int status, String code, String message) {
        assertEquals(status, ex.status);
        assertEquals(code, ex.code);
        assertEquals(message, ex.getMessage());
    }

    private Map<String, Object> lastRequestJson() throws Exception {
        return objectMapper.readValue(lastBody, new TypeReference<Map<String, Object>>() {});
    }

    // ------------------------------------------------------------------
    // createPaymentLink
    // ------------------------------------------------------------------

    @Test
    void createLink_disabledThrowsPayosDisabled() {
        properties.setEnabled(false);
        ApiException ex = assertThrows(ApiException.class,
                () -> service.createPaymentLink(account(1, "CUSTOMER"), new CreatePaymentLinkRequest(10, null, null)));
        assertApi(ex, 400, "PAYOS_DISABLED", "Cổng thanh toán PayOS chưa được cấu hình hoặc chưa bật.");
        verifyNoInteractions(paymentRepository);
    }

    @Test
    void createLink_blankChecksumKeyThrowsPayosDisabled() {
        properties.setChecksumKey("  ");
        ApiException ex = assertThrows(ApiException.class,
                () -> service.createPaymentLink(account(1, "CUSTOMER"), new CreatePaymentLinkRequest(10, null, null)));
        assertApi(ex, 400, "PAYOS_DISABLED", "Cổng thanh toán PayOS chưa được cấu hình hoặc chưa bật.");
        verifyNoInteractions(paymentRepository);
    }

    @Test
    void createLink_orderNotFound() {
        when(paymentRepository.findOrderPayable(999)).thenReturn(Optional.empty());
        ApiException ex = assertThrows(ApiException.class,
                () -> service.createPaymentLink(account(1, "CUSTOMER"), new CreatePaymentLinkRequest(999, null, null)));
        assertApi(ex, 404, "ORDER_NOT_FOUND", "Không tìm thấy đơn hàng.");
    }

    @Test
    void createLink_customerOnOthersOrderForbidden() {
        when(paymentRepository.findOrderPayable(10)).thenReturn(Optional.of(order(99, 100000, "UNPAID", "AWAITING_PAYMENT")));
        ApiException ex = assertThrows(ApiException.class,
                () -> service.createPaymentLink(account(1, "CUSTOMER"), new CreatePaymentLinkRequest(10, null, null)));
        assertApi(ex, 403, "FORBIDDEN", "Bạn không có quyền truy cập đơn hàng này.");
        verify(paymentRepository, never()).secondsUntilPaymentDeadline(anyInt());
    }

    @Test
    void createLink_nonStoreRoleForbidden() {
        when(paymentRepository.findOrderPayable(10)).thenReturn(Optional.of(order(1, 100000, "UNPAID", "AWAITING_PAYMENT")));
        ApiException ex = assertThrows(ApiException.class,
                () -> service.createPaymentLink(account(5, "ADMIN"), new CreatePaymentLinkRequest(10, null, null)));
        assertApi(ex, 403, "FORBIDDEN", "Vai trò này không được thực hiện thanh toán.");
    }

    @Test
    void createLink_alreadyPaid() {
        when(paymentRepository.findOrderPayable(10)).thenReturn(Optional.of(order(1, 100000, "PAID", "COMPLETED")));
        ApiException ex = assertThrows(ApiException.class,
                () -> service.createPaymentLink(account(1, "CUSTOMER"), new CreatePaymentLinkRequest(10, null, null)));
        assertApi(ex, 400, "ALREADY_PAID", "Đơn hàng đã được thanh toán thành công trước đó.");
    }

    @ParameterizedTest
    @ValueSource(strings = {"CANCELLED", "REJECTED", "EXPIRED"})
    void createLink_closedOrderStatusRejected(String status) {
        when(paymentRepository.findOrderPayable(10)).thenReturn(Optional.of(order(1, 100000, "UNPAID", status)));
        ApiException ex = assertThrows(ApiException.class,
                () -> service.createPaymentLink(account(1, "CUSTOMER"), new CreatePaymentLinkRequest(10, null, null)));
        assertApi(ex, 400, "INVALID_ORDER_STATUS", "Đơn hàng đã đóng hoặc bị hủy, không thể thanh toán.");
    }

    @Test
    void createLink_zeroAmountRejected() {
        when(paymentRepository.findOrderPayable(10)).thenReturn(Optional.of(order(1, 0, "UNPAID", "AWAITING_PAYMENT")));
        ApiException ex = assertThrows(ApiException.class,
                () -> service.createPaymentLink(account(1, "CUSTOMER"), new CreatePaymentLinkRequest(10, null, null)));
        assertApi(ex, 400, "INVALID_AMOUNT", "Số tiền thanh toán phải lớn hơn 0.");
    }

    @Test
    void createLink_paymentDeadlinePassed() {
        when(paymentRepository.findOrderPayable(10)).thenReturn(Optional.of(order(1, 200000, "UNPAID", "AWAITING_PAYMENT")));
        when(paymentRepository.secondsUntilPaymentDeadline(10)).thenReturn(Optional.of(0L));
        ApiException ex = assertThrows(ApiException.class,
                () -> service.createPaymentLink(account(1, "CUSTOMER"), new CreatePaymentLinkRequest(10, null, null)));
        assertApi(ex, 400, "PAYMENT_EXPIRED",
                "Đơn hàng đã quá thời gian thanh toán (10 phút) nên không thể thanh toán nữa. Vui lòng đặt lại đơn mới.");
        verify(paymentRepository, never()).findOrderItems(anyInt());
    }

    @Test
    @SuppressWarnings("unchecked")
    void createLink_successReturnsQrAndSavesAttempt() throws Exception {
        responses.put("/v2/payment-requests", "{\"code\":\"00\",\"desc\":\"success\",\"data\":{"
                + "\"checkoutUrl\":\"https://pay.payos.vn/web/abc\",\"qrCode\":\"000201qr\","
                + "\"accountNumber\":\"123456789\",\"accountName\":\"THORS SHOP\",\"bin\":\"970422\",\"status\":\"PENDING\"}}");
        when(paymentRepository.findOrderPayable(10)).thenReturn(Optional.of(order(1, 200000, "UNPAID", "AWAITING_PAYMENT")));
        when(paymentRepository.secondsUntilPaymentDeadline(10)).thenReturn(Optional.of(500L));
        when(paymentRepository.findOrderItems(10)).thenReturn(List.of(
                new PaymentRepository.OrderItemSimple("Áo thun", 2, 100000),
                new PaymentRepository.OrderItemSimple(null, 0, -5)));

        long before = Instant.now().getEpochSecond();
        PaymentLinkResponse res = service.createPaymentLink(account(1, "CUSTOMER"),
                new CreatePaymentLinkRequest(10, "http://shop/cancel", "http://shop/return"));

        assertEquals(10, res.getOrderId());
        assertEquals("ORD-10", res.getOrderNumber());
        assertEquals(200000, res.getAmount());
        assertEquals("https://pay.payos.vn/web/abc", res.getCheckoutUrl());
        assertEquals("000201qr", res.getQrCode());
        assertEquals("123456789", res.getAccountNumber());
        assertEquals("THORS SHOP", res.getAccountName());
        assertEquals("970422", res.getBin());
        assertEquals("PENDING", res.getStatus());
        assertEquals(500L, res.getExpiresInSeconds());
        verify(paymentRepository).insertPaymentAttempt(10, String.valueOf(res.getOrderCode()), 200000L, "PAYOS");

        // Request gửi PayOS: header khóa, mô tả "DH ORD10", chữ ký đúng, item chuẩn hóa, hạn link = now + 500s
        assertEquals("test-client-id", lastClientId);
        assertEquals("test-api-key", lastApiKey);
        Map<String, Object> sent = lastRequestJson();
        assertEquals("DH ORD10", sent.get("description"));
        assertEquals(PayOSSignatureUtils.createPaymentLinkSignature(200000, "http://shop/cancel", "DH ORD10",
                res.getOrderCode(), "http://shop/return", CHECKSUM), sent.get("signature"));
        List<Map<String, Object>> items = (List<Map<String, Object>>) sent.get("items");
        assertEquals("Áo thun", items.get(0).get("name"));
        assertEquals(2, items.get(0).get("quantity"));
        assertEquals("Sản phẩm", items.get(1).get("name"));
        assertEquals(1, items.get(1).get("quantity"));
        assertEquals(0, ((Number) items.get(1).get("price")).intValue());
        long expiredAt = ((Number) sent.get("expiredAt")).longValue();
        assertTrue(expiredAt >= before + 500 && expiredAt <= Instant.now().getEpochSecond() + 500);
        assertTrue(logged(Level.INFO, "PayOS create-link response status: 200"));
    }

    @Test
    void createLink_staffNoDeadlineUsesDefaultUrlsAndTruncatesDescription() throws Exception {
        responses.put("/v2/payment-requests", "{\"code\":\"00\",\"desc\":\"success\",\"data\":{"
                + "\"checkoutUrl\":\"https://pay.payos.vn/web/xyz\",\"qrCode\":\"qr\"}}");
        when(paymentRepository.findOrderPayable(10)).thenReturn(Optional.of(new PaymentRepository.OrderPayable(
                10, "ORD-2026-11-28-ABCDEFGHIJKLMNOP", 99, 150000, "UNPAID", "AWAITING_PAYMENT", "ONLINE",
                "Receiver", "0912345678", "Address")));
        when(paymentRepository.secondsUntilPaymentDeadline(10)).thenReturn(Optional.empty());
        when(paymentRepository.findOrderItems(10)).thenReturn(List.of());

        PaymentLinkResponse res = service.createPaymentLink(account(3, "STAFF"), new CreatePaymentLinkRequest(10, null, null));

        assertEquals("https://pay.payos.vn/web/xyz", res.getCheckoutUrl());
        assertEquals("PENDING", res.getStatus()); // PayOS không trả status -> mặc định PENDING
        assertNull(res.getExpiresInSeconds());
        Map<String, Object> sent = lastRequestJson();
        assertEquals("DH ORD20261128ABCDEFGHIJK", sent.get("description"));
        assertEquals(25, ((String) sent.get("description")).length());
        assertEquals("http://localhost:3000/orders/10", sent.get("cancelUrl"));
        assertEquals("http://localhost:3000/orders/10?payment=success", sent.get("returnUrl"));
        assertFalse(sent.containsKey("expiredAt"));
        assertTrue(logged(Level.INFO, "PayOS create-link response status: 200"));
        verify(paymentRepository).insertPaymentAttempt(10, String.valueOf(res.getOrderCode()), 150000L, "PAYOS");
    }

    @Test
    void createLink_payosRejectsRequest() {
        responses.put("/v2/payment-requests", "{\"code\":\"20\",\"desc\":\"Invalid parameters\",\"data\":null}");
        when(paymentRepository.findOrderPayable(10)).thenReturn(Optional.of(order(1, 200000, "UNPAID", "AWAITING_PAYMENT")));
        when(paymentRepository.secondsUntilPaymentDeadline(10)).thenReturn(Optional.of(500L));
        when(paymentRepository.findOrderItems(10)).thenReturn(List.of());

        ApiException ex = assertThrows(ApiException.class,
                () -> service.createPaymentLink(account(1, "CUSTOMER"), new CreatePaymentLinkRequest(10, null, null)));
        assertApi(ex, 400, "PAYOS_API_ERROR", "PayOS từ chối yêu cầu thanh toán: Invalid parameters");
        assertTrue(logged(Level.INFO, "PayOS create-link response status: 200"));
        verify(paymentRepository, never()).insertPaymentAttempt(anyInt(), anyString(), anyLong(), anyString());
    }

    @Test
    void createLink_payosUnreachable() throws Exception {
        int closedPort;
        try (ServerSocket s = new ServerSocket(0)) {
            closedPort = s.getLocalPort();
        }
        properties.setEndpoint("http://127.0.0.1:" + closedPort);
        when(paymentRepository.findOrderPayable(10)).thenReturn(Optional.of(order(1, 200000, "UNPAID", "AWAITING_PAYMENT")));
        when(paymentRepository.secondsUntilPaymentDeadline(10)).thenReturn(Optional.of(500L));
        when(paymentRepository.findOrderItems(10)).thenReturn(List.of());

        ApiException ex = assertThrows(ApiException.class,
                () -> service.createPaymentLink(account(1, "CUSTOMER"), new CreatePaymentLinkRequest(10, null, null)));
        assertEquals(500, ex.status);
        assertEquals("PAYOS_CONNECT_ERROR", ex.code);
        assertTrue(ex.getMessage().startsWith("Không thể kết nối cổng PayOS: "));
        assertTrue(logged(Level.ERROR, "Lỗi khi kết nối PayOS API"));
        verify(paymentRepository, never()).insertPaymentAttempt(anyInt(), anyString(), anyLong(), anyString());
    }

    // ------------------------------------------------------------------
    // createPaymentLink: mở lại mã QR cũ khi đơn còn hạn

    private static final String OLD_REF = "1765000000000";

    private static PaymentRepository.SavedLink savedLink() {
        return new PaymentRepository.SavedLink(OLD_REF, 200000, "https://pay.payos.vn/web/old", "000201old",
                "123456789", "THORS SHOP", "970422");
    }

    @Test
    void createLink_reopensPendingLinkInsteadOfCreatingNewOne() {
        responses.put("/v2/payment-requests/" + OLD_REF, "{\"code\":\"00\",\"desc\":\"success\",\"data\":{\"status\":\"PENDING\"}}");
        when(paymentRepository.findOrderPayable(10)).thenReturn(Optional.of(order(1, 200000, "UNPAID", "AWAITING_PAYMENT")));
        when(paymentRepository.secondsUntilPaymentDeadline(10)).thenReturn(Optional.of(300L));
        when(paymentRepository.findLatestPendingLink(10)).thenReturn(Optional.of(savedLink()));

        PaymentLinkResponse res = service.createPaymentLink(account(1, "CUSTOMER"), new CreatePaymentLinkRequest(10, null, null));

        assertEquals(Long.parseLong(OLD_REF), res.getOrderCode());
        assertEquals("https://pay.payos.vn/web/old", res.getCheckoutUrl());
        assertEquals("000201old", res.getQrCode());
        assertEquals("970422", res.getBin());
        assertEquals("PENDING", res.getStatus());
        assertEquals(300L, res.getExpiresInSeconds());
        verify(paymentRepository, never()).insertPaymentAttempt(anyInt(), anyString(), anyLong(), anyString());
        verify(paymentRepository, never()).findOrderItems(anyInt());
    }

    @Test
    void createLink_oldLinkCancelledOnPayosCreatesNewOne() {
        responses.put("/v2/payment-requests/" + OLD_REF, "{\"code\":\"00\",\"desc\":\"success\",\"data\":{\"status\":\"CANCELLED\"}}");
        responses.put("/v2/payment-requests", "{\"code\":\"00\",\"desc\":\"success\",\"data\":{"
                + "\"checkoutUrl\":\"https://pay.payos.vn/web/new\",\"qrCode\":\"000201new\"}}");
        when(paymentRepository.findOrderPayable(10)).thenReturn(Optional.of(order(1, 200000, "UNPAID", "AWAITING_PAYMENT")));
        when(paymentRepository.secondsUntilPaymentDeadline(10)).thenReturn(Optional.of(300L));
        when(paymentRepository.findLatestPendingLink(10)).thenReturn(Optional.of(savedLink()));
        when(paymentRepository.findOrderItems(10)).thenReturn(List.of());

        PaymentLinkResponse res = service.createPaymentLink(account(1, "CUSTOMER"), new CreatePaymentLinkRequest(10, null, null));

        assertEquals("000201new", res.getQrCode());
        String newRef = String.valueOf(res.getOrderCode());
        assertNotEquals(OLD_REF, newRef);
        verify(paymentRepository).insertPaymentAttempt(10, newRef, 200000L, "PAYOS");
        verify(paymentRepository).saveLinkDetails(newRef, "https://pay.payos.vn/web/new", "000201new", null, null, null);
    }

    @Test
    void createLink_oldLinkAlreadyPaidDoesNotCreateNewOne() {
        responses.put("/v2/payment-requests/" + OLD_REF, "{\"code\":\"00\",\"desc\":\"success\",\"data\":{\"status\":\"PAID\"}}");
        when(paymentRepository.findOrderPayable(10)).thenReturn(Optional.of(order(1, 200000, "UNPAID", "AWAITING_PAYMENT")));
        when(paymentRepository.secondsUntilPaymentDeadline(10)).thenReturn(Optional.of(300L));
        when(paymentRepository.findLatestPendingLink(10)).thenReturn(Optional.of(savedLink()));

        ApiException ex = assertThrows(ApiException.class,
                () -> service.createPaymentLink(account(1, "CUSTOMER"), new CreatePaymentLinkRequest(10, null, null)));
        assertApi(ex, 400, "ALREADY_PAID", "Đơn hàng đã được thanh toán thành công trước đó.");
        verify(paymentRepository, never()).insertPaymentAttempt(anyInt(), anyString(), anyLong(), anyString());
    }

    // ------------------------------------------------------------------
    // handleWebhook
    // ------------------------------------------------------------------

    private PayOSWebhookPayload signedPayload(Map<String, Object> data, String code) {
        PayOSWebhookPayload payload = new PayOSWebhookPayload();
        payload.setCode(code);
        payload.setDesc("success");
        payload.setData(data);
        payload.setSignature(PayOSSignatureUtils.createDataSignature(data, CHECKSUM));
        return payload;
    }

    private static PaymentRepository.PaymentRecord pendingRecord() {
        return new PaymentRepository.PaymentRecord(
                1, 10, "1793600000", "ONLINE", "PENDING", 200000, LocalDateTime.now(), "PAYOS", null, null);
    }

    @Test
    void webhook_disabledThrowsPayosDisabled() {
        properties.setEnabled(false);
        Map<String, Object> data = new HashMap<>(Map.of("orderCode", 1793600000L, "code", "00"));
        ApiException ex = assertThrows(ApiException.class, () -> service.handleWebhook(signedPayload(data, "00")));
        assertApi(ex, 400, "PAYOS_DISABLED", "Cổng thanh toán PayOS chưa được cấu hình hoặc chưa bật.");
        verifyNoInteractions(paymentRepository, orderService);
    }

    @Test
    void webhook_nullPayloadOrDataThrowsBadPayload() {
        ApiException ex1 = assertThrows(ApiException.class, () -> service.handleWebhook(null));
        assertApi(ex1, 400, "BAD_PAYLOAD", "Payload webhook rỗng.");

        PayOSWebhookPayload noData = new PayOSWebhookPayload();
        noData.setCode("00");
        noData.setSignature("sig");
        ApiException ex2 = assertThrows(ApiException.class, () -> service.handleWebhook(noData));
        assertApi(ex2, 400, "BAD_PAYLOAD", "Payload webhook rỗng.");
        verifyNoInteractions(paymentRepository, orderService);
    }

    @Test
    void webhook_invalidSignatureRejectedAndLogged() {
        Map<String, Object> data = new HashMap<>(Map.of("orderCode", 1793600000L, "code", "00"));
        PayOSWebhookPayload payload = signedPayload(data, "00");
        payload.setSignature("bad-signature");

        ApiException ex = assertThrows(ApiException.class, () -> service.handleWebhook(payload));
        assertApi(ex, 400, "INVALID_SIGNATURE", "Chữ ký webhook PayOS không hợp lệ.");
        assertTrue(logged(Level.WARN, "PayOS webhook chữ ký không hợp lệ! signature=bad-signature"));
        verifyNoInteractions(paymentRepository, orderService);
    }

    @Test
    void webhook_successMarksPaidSavesPayerAndNotifies() {
        Map<String, Object> data = new HashMap<>();
        data.put("orderCode", 1793600000L);
        data.put("amount", 200000);
        data.put("code", "00");
        data.put("counterAccountNumber", "0123456789");
        data.put("counterAccountName", "NGUYEN VAN A");
        when(paymentRepository.findByTransactionRef("1793600000")).thenReturn(Optional.of(pendingRecord()));

        Map<String, Object> res = service.handleWebhook(signedPayload(data, "00"));

        assertEquals(Map.of("error", 0, "message", "Webhook processed successfully"), res);
        verify(paymentRepository).markPaymentSuccess("1793600000");
        verify(paymentRepository).savePayerAccount("1793600000", data);
        verify(orderService).onOnlinePaymentPaid(10);
        assertTrue(logged(Level.INFO, "PayOS Webhook: Đã cập nhật thành công đơn hàng orderId=10, code=1793600000"));
    }

    @Test
    void webhook_nonSuccessCodeIgnored() {
        Map<String, Object> data = new HashMap<>(Map.of("orderCode", 1793600000L, "code", "01"));

        Map<String, Object> res = service.handleWebhook(signedPayload(data, "01"));

        assertEquals(0, res.get("error"));
        assertEquals("Webhook processed successfully", res.get("message"));
        verifyNoInteractions(paymentRepository, orderService);
    }

    @Test
    void webhook_unknownOrderCodeOnlyLogs() {
        Map<String, Object> data = new HashMap<>(Map.of("orderCode", 1111111111L, "code", "00"));
        when(paymentRepository.findByTransactionRef("1111111111")).thenReturn(Optional.empty());

        Map<String, Object> res = service.handleWebhook(signedPayload(data, "00"));

        assertEquals(0, res.get("error"));
        verify(paymentRepository, never()).markPaymentSuccess(anyString());
        verify(paymentRepository, never()).savePayerAccount(anyString(), anyMap());
        verifyNoInteractions(orderService);
        assertTrue(logged(Level.WARN, "PayOS Webhook: Không tìm thấy giao dịch với transactionRef=1111111111"));
    }

    @Test
    void webhook_missingDataCodeFallsBackToPayloadCode() {
        Map<String, Object> data = new HashMap<>(Map.of("orderCode", 1793600000L, "amount", 200000));
        when(paymentRepository.findByTransactionRef("1793600000")).thenReturn(Optional.of(pendingRecord()));

        Map<String, Object> res = service.handleWebhook(signedPayload(data, "00"));

        assertEquals(0, res.get("error"));
        verify(paymentRepository).markPaymentSuccess("1793600000");
        verify(orderService).onOnlinePaymentPaid(10);
        assertTrue(logged(Level.INFO, "PayOS Webhook: Đã cập nhật thành công đơn hàng orderId=10"));
    }

    // ------------------------------------------------------------------
    // checkPaymentStatus
    // ------------------------------------------------------------------

    @Test
    void checkStatus_orderNotFound() {
        when(paymentRepository.findOrderPayable(999)).thenReturn(Optional.empty());
        ApiException ex = assertThrows(ApiException.class,
                () -> service.checkPaymentStatus(account(1, "CUSTOMER"), 999));
        assertApi(ex, 404, "ORDER_NOT_FOUND", "Không tìm thấy đơn hàng.");
    }

    @Test
    void checkStatus_alreadyPaidReturnsPaid() {
        when(paymentRepository.findOrderPayable(10)).thenReturn(Optional.of(order(1, 200000, "PAID", "COMPLETED")));

        Map<String, Object> res = service.checkPaymentStatus(account(1, "CUSTOMER"), 10);

        assertEquals(Map.of("paid", true, "orderId", 10, "paymentStatus", "PAID"), res);
        verify(paymentRepository, never()).findLatestByOrderId(anyInt());
        verifyNoInteractions(orderService);
    }

    @Test
    void checkStatus_noPaymentAttemptReturnsUnpaid() {
        when(paymentRepository.findOrderPayable(10)).thenReturn(Optional.of(order(1, 200000, "UNPAID", "AWAITING_PAYMENT")));
        when(paymentRepository.findLatestByOrderId(10)).thenReturn(Optional.empty());

        Map<String, Object> res = service.checkPaymentStatus(account(1, "CUSTOMER"), 10);

        assertEquals(Map.of("paid", false, "orderId", 10, "paymentStatus", "UNPAID"), res);
        verifyNoInteractions(orderService);
    }

    @Test
    void checkStatus_latestAttemptSuccessSyncsOrder() {
        when(paymentRepository.findOrderPayable(10)).thenReturn(Optional.of(order(1, 200000, "UNPAID", "AWAITING_PAYMENT")));
        when(paymentRepository.findLatestByOrderId(10)).thenReturn(Optional.of(new PaymentRepository.PaymentRecord(
                1, 10, "1793600000", "ONLINE", "SUCCESS", 200000, LocalDateTime.now(), "PAYOS", LocalDateTime.now(), null)));

        Map<String, Object> res = service.checkPaymentStatus(account(1, "CUSTOMER"), 10);

        assertEquals(Map.of("paid", true, "orderId", 10, "paymentStatus", "PAID"), res);
        verify(orderService).onOnlinePaymentPaid(10);
        verify(paymentRepository, never()).markPaymentSuccess(anyString());
    }

    @Test
    @SuppressWarnings("unchecked")
    void checkStatus_payosReportsPaidMarksSuccessAndSavesPayer() {
        responses.put("/v2/payment-requests/1793600000", "{\"code\":\"00\",\"desc\":\"success\",\"data\":{"
                + "\"status\":\"PAID\",\"transactions\":[{\"amount\":200000},"
                + "{\"counterAccountNumber\":\"0123456789\",\"counterAccountName\":\"NGUYEN VAN A\"}]}}");
        when(paymentRepository.findOrderPayable(10)).thenReturn(Optional.of(order(1, 200000, "UNPAID", "AWAITING_PAYMENT")));
        when(paymentRepository.findLatestByOrderId(10)).thenReturn(Optional.of(pendingRecord()));

        Map<String, Object> res = service.checkPaymentStatus(account(1, "CUSTOMER"), 10);

        assertEquals(Map.of("paid", true, "orderId", 10, "paymentStatus", "PAID"), res);
        verify(paymentRepository).markPaymentSuccess("1793600000");
        verify(paymentRepository).savePayerAccount(eq("1793600000"),
                argThat((Map<String, Object> m) -> "0123456789".equals(m.get("counterAccountNumber"))));
        verify(orderService).onOnlinePaymentPaid(10);
        assertTrue(logged(Level.INFO, "PayOS CheckStatus: Đã đồng bộ thành công trạng thái PAID cho orderId=10"));
    }

    @Test
    void checkStatus_payosStillPendingReturnsUnpaid() {
        responses.put("/v2/payment-requests/1793600000",
                "{\"code\":\"00\",\"desc\":\"success\",\"data\":{\"status\":\"PENDING\"}}");
        when(paymentRepository.findOrderPayable(10)).thenReturn(Optional.of(order(1, 200000, "UNPAID", "AWAITING_PAYMENT")));
        when(paymentRepository.findLatestByOrderId(10)).thenReturn(Optional.of(pendingRecord()));

        Map<String, Object> res = service.checkPaymentStatus(account(1, "CUSTOMER"), 10);

        assertEquals(Map.of("paid", false, "orderId", 10, "paymentStatus", "UNPAID"), res);
        verify(paymentRepository, never()).markPaymentSuccess(anyString());
        verifyNoInteractions(orderService);
    }
}
