package com.thors.module.payment.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.thors.common.ApiException;
import com.thors.config.Settings;
import com.thors.module.account.entity.Account;
import com.thors.module.order.service.OrderService;
import com.thors.module.payment.config.PayOSProperties;
import com.thors.module.payment.dto.*;
import com.thors.module.payment.repository.PaymentRepository;
import com.thors.module.payment.util.PayOSSignatureUtils;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class PayOSService {

    private static final Logger log = LoggerFactory.getLogger(PayOSService.class);
    // Vai trò cửa hàng được tạo link thanh toán hộ khách (đã bỏ STAFF, chỉ còn OWNER / FAMILY_MEMBER)
    private static final Set<String> STORE_ROLES = Set.of("OWNER", "FAMILY_MEMBER");

    private final PayOSProperties properties;
    private final Settings settings;
    private final PaymentRepository paymentRepository;
    private final ObjectMapper objectMapper;
    private final HttpClient httpClient;
    private final OrderService orderService;

    public PayOSService(
            PayOSProperties properties,
            Settings settings,
            PaymentRepository paymentRepository,
            ObjectMapper objectMapper,
            OrderService orderService) {
        this.properties = properties;
        this.settings = settings;
        this.paymentRepository = paymentRepository;
        this.objectMapper = objectMapper;
        this.orderService = orderService;
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(10))
                .build();
    }

    private void checkPayOSEnabled() {
        if (!properties.isEnabled()
                || properties.getClientId() == null || properties.getClientId().isBlank()
                || properties.getApiKey() == null || properties.getApiKey().isBlank()
                || properties.getChecksumKey() == null || properties.getChecksumKey().isBlank()) {
            throw new ApiException(400, "PAYOS_DISABLED", "Cổng thanh toán PayOS chưa được cấu hình hoặc chưa bật.");
        }
    }

    private void checkOrderAccess(Account actor, PaymentRepository.OrderPayable order) {
        if ("CUSTOMER".equals(actor.role()) && order.userId() != actor.id()) {
            throw new ApiException(403, "FORBIDDEN", "Bạn không có quyền truy cập đơn hàng này.");
        }
        if (!"CUSTOMER".equals(actor.role()) && !STORE_ROLES.contains(actor.role())) {
            throw new ApiException(403, "FORBIDDEN", "Vai trò này không được thực hiện thanh toán.");
        }
    }

    /**
     * Tạo link thanh toán / mã VietQR qua PayOS cho đơn hàng.
     */
    @Transactional
    public PaymentLinkResponse createPaymentLink(Account actor, CreatePaymentLinkRequest req) {
        checkPayOSEnabled();

        var order = paymentRepository.findOrderPayable(req.getOrderId())
                .orElseThrow(() -> new ApiException(404, "ORDER_NOT_FOUND", "Không tìm thấy đơn hàng."));

        checkOrderAccess(actor, order);

        if ("PAID".equalsIgnoreCase(order.paymentStatus())) {
            throw new ApiException(400, "ALREADY_PAID", "Đơn hàng đã được thanh toán thành công trước đó.");
        }

        if (List.of("CANCELLED", "REJECTED", "EXPIRED").contains(order.orderStatus())) {
            throw new ApiException(400, "INVALID_ORDER_STATUS", "Đơn hàng đã đóng hoặc bị hủy, không thể thanh toán.");
        }

        if (order.totalAmount() <= 0) {
            throw new ApiException(400, "INVALID_AMOUNT", "Số tiền thanh toán phải lớn hơn 0.");
        }

        // Đơn chuyển khoản chỉ được giữ 10 phút: quá hạn thì không tạo mã nữa (đơn sẽ bị hủy, hàng trả về kho)
        Long secondsLeft = paymentRepository.secondsUntilPaymentDeadline(order.orderId()).orElse(null);
        if (secondsLeft != null && secondsLeft <= 0) {
            throw new ApiException(400, "PAYMENT_EXPIRED",
                    "Đơn hàng đã quá thời gian thanh toán (10 phút) nên không thể thanh toán nữa. Vui lòng đặt lại đơn mới.");
        }

        // Đơn còn hạn giữ và đã có mã chưa trả: mở lại đúng mã cũ, không tạo mã mới (tránh khách có 2 mã cùng lúc).
        // Chỉ áp dụng cho đơn có hạn, vì link PayOS của các đơn này hết hạn đúng lúc hết hạn giữ đơn.
        if (secondsLeft != null) {
            PaymentLinkResponse reused = reopenPendingLink(actor, order, secondsLeft);
            if (reused != null) {
                return reused;
            }
        }

        // Tạo orderCode duy nhất (13 chữ số, nhỏ hơn 9007199254740991 của JS number)
        long orderCode = System.currentTimeMillis();

        // Chuẩn hóa nội dung chuyển khoản: Tối đa 25 ký tự, chỉ chứa chữ và số
        String cleanNumber = order.orderNumber().replaceAll("[^a-zA-Z0-9]", "");
        String description = "DH " + cleanNumber;
        if (description.length() > 25) {
            description = description.substring(0, 25);
        }

        String frontendUrl = settings.frontendUrl() != null && !settings.frontendUrl().isBlank()
                ? settings.frontendUrl()
                : "http://localhost:3000";

        String cancelUrl = req.getCancelUrl() != null && !req.getCancelUrl().isBlank()
                ? req.getCancelUrl()
                : frontendUrl + "/orders/" + order.orderId();

        String returnUrl = req.getReturnUrl() != null && !req.getReturnUrl().isBlank()
                ? req.getReturnUrl()
                : frontendUrl + "/orders/" + order.orderId() + "?payment=success";

        // Tính chữ ký PayOS
        String signature = PayOSSignatureUtils.createPaymentLinkSignature(
                order.totalAmount(), cancelUrl, description, orderCode, returnUrl, properties.getChecksumKey()
        );

        // Chuẩn bị items
        var rawItems = paymentRepository.findOrderItems(order.orderId());
        List<PayOSPaymentRequest.Item> items = new ArrayList<>();
        for (var it : rawItems) {
            items.add(new PayOSPaymentRequest.Item(
                    it.name() != null ? it.name() : "Sản phẩm",
                    Math.max(it.quantity(), 1),
                    Math.max(it.price(), 0)
            ));
        }

        PayOSPaymentRequest payosReq = new PayOSPaymentRequest();
        payosReq.setOrderCode(orderCode);
        payosReq.setAmount(order.totalAmount());
        payosReq.setDescription(description);
        payosReq.setBuyerName(order.deliveryName());
        payosReq.setBuyerPhone(order.deliveryPhone());
        payosReq.setBuyerAddress(order.deliveryAddress());
        payosReq.setItems(items);
        payosReq.setCancelUrl(cancelUrl);
        payosReq.setReturnUrl(returnUrl);
        payosReq.setSignature(signature);
        // Mã QR / link hết hạn cùng lúc với hạn giữ đơn
        if (secondsLeft != null) {
            payosReq.setExpiredAt(java.time.Instant.now().getEpochSecond() + secondsLeft);
        }

        try {
            String jsonPayload = objectMapper.writeValueAsString(payosReq);
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(properties.getEndpoint() + "/v2/payment-requests"))
                    .header("Content-Type", "application/json")
                    .header("x-client-id", properties.getClientId())
                    .header("x-api-key", properties.getApiKey())
                    .POST(HttpRequest.BodyPublishers.ofString(jsonPayload, StandardCharsets.UTF_8))
                    .timeout(Duration.ofSeconds(20))
                    .build();

            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            log.info("PayOS create-link response status: {}, body: {}", response.statusCode(), response.body());

            PayOSApiResponse apiResponse = objectMapper.readValue(response.body(), PayOSApiResponse.class);
            if (!apiResponse.isSuccess() || apiResponse.getData() == null) {
                String errMsg = apiResponse.getDesc() != null ? apiResponse.getDesc() : "Lỗi không xác định từ PayOS";
                throw new ApiException(400, "PAYOS_API_ERROR", "PayOS từ chối yêu cầu thanh toán: " + errMsg);
            }

            Map<String, Object> data = apiResponse.getData();
            String checkoutUrl = (String) data.get("checkoutUrl");
            String qrCode = (String) data.get("qrCode");
            String accountNumber = (String) data.get("accountNumber");
            String accountName = (String) data.get("accountName");
            String bin = (String) data.get("bin");
            String status = (String) data.getOrDefault("status", "PENDING");

            // Lưu lịch sử lần thử thanh toán vào bảng payment, kèm mã QR để lần sau mở lại đúng mã này
            paymentRepository.insertPaymentAttempt(order.orderId(), String.valueOf(orderCode), order.totalAmount(), "PAYOS");
            paymentRepository.saveLinkDetails(String.valueOf(orderCode), checkoutUrl, qrCode, accountNumber, accountName, bin);

            PaymentLinkResponse linkResponse = new PaymentLinkResponse(
                    order.orderId(),
                    order.orderNumber(),
                    orderCode,
                    order.totalAmount(),
                    checkoutUrl,
                    qrCode,
                    accountNumber,
                    accountName,
                    bin,
                    status
            );
            linkResponse.setExpiresInSeconds(secondsLeft);
            return linkResponse;

        } catch (ApiException ae) {
            throw ae;
        } catch (Exception e) {
            log.error("Lỗi khi kết nối PayOS API: {}", e.getMessage(), e);
            throw new ApiException(500, "PAYOS_CONNECT_ERROR", "Không thể kết nối cổng PayOS: " + e.getMessage());
        }
    }

    /**
     * Xử lý webhook từ PayOS (được gọi tự động khi khách thanh toán thành công).
     */
    @Transactional
    public Map<String, Object> handleWebhook(PayOSWebhookPayload payload) {
        checkPayOSEnabled();

        if (payload == null || payload.getData() == null) {
            throw new ApiException(400, "BAD_PAYLOAD", "Payload webhook rỗng.");
        }

        // Xác thực chữ ký webhook từ PayOS
        boolean valid = PayOSSignatureUtils.verifyWebhookSignature(
                payload.getData(), properties.getChecksumKey(), payload.getSignature()
        );

        if (!valid) {
            log.warn("PayOS webhook chữ ký không hợp lệ! signature={}", payload.getSignature());
            throw new ApiException(400, "INVALID_SIGNATURE", "Chữ ký webhook PayOS không hợp lệ.");
        }

        Map<String, Object> data = payload.getData();
        Object orderCodeObj = data.get("orderCode");
        String code = (String) data.getOrDefault("code", payload.getCode());

        if (orderCodeObj != null && "00".equals(code)) {
            String transactionRef = String.valueOf(orderCodeObj);
            var paymentOpt = paymentRepository.findByTransactionRef(transactionRef);

            if (paymentOpt.isPresent()) {
                var payment = paymentOpt.get();
                paymentRepository.markPaymentSuccess(payment.transactionRef());
                // PayOS gửi kèm tài khoản người chuyển (counterAccount*) -> lưu để hoàn tiền khi cần
                paymentRepository.savePayerAccount(payment.transactionRef(), data);
                // Cập nhật đơn và gửi thông báo (chỉ báo một lần dù webhook gọi lại)
                orderService.onOnlinePaymentPaid(payment.orderId());
                log.info("PayOS Webhook: Đã cập nhật thành công đơn hàng orderId={}, code={}", payment.orderId(), transactionRef);
            } else {
                log.warn("PayOS Webhook: Không tìm thấy giao dịch với transactionRef={}", transactionRef);
            }
        }

        return Map.of("error", 0, "message", "Webhook processed successfully");
    }

    /**
     * Kiểm tra trạng thái thanh toán đơn hàng (hỗ trợ kiểm tra trực tiếp qua PayOS nếu webhook bị trễ).
     */
    @Transactional
    public Map<String, Object> checkPaymentStatus(Account actor, int orderId) {
        var order = paymentRepository.findOrderPayable(orderId)
                .orElseThrow(() -> new ApiException(404, "ORDER_NOT_FOUND", "Không tìm thấy đơn hàng."));

        checkOrderAccess(actor, order);

        if ("PAID".equalsIgnoreCase(order.paymentStatus())) {
            return Map.of("paid", true, "orderId", orderId, "paymentStatus", "PAID");
        }

        var latestPayment = paymentRepository.findLatestByOrderId(orderId);
        if (latestPayment.isEmpty() || latestPayment.get().transactionRef() == null) {
            return Map.of("paid", false, "orderId", orderId, "paymentStatus", order.paymentStatus());
        }

        var p = latestPayment.get();
        if ("SUCCESS".equalsIgnoreCase(p.paymentStatus())) {
            orderService.onOnlinePaymentPaid(orderId);
            return Map.of("paid", true, "orderId", orderId, "paymentStatus", "PAID");
        }

        // Nếu PayOS đang bật, gọi trực tiếp PayOS API để đồng bộ trạng thái
        Map<String, Object> data = fetchPaymentRequest(p.transactionRef());
        if (data != null && "PAID".equalsIgnoreCase((String) data.get("status"))) {
            paymentRepository.markPaymentSuccess(p.transactionRef());
            // Giao dịch đầu tiên có tài khoản người chuyển (counterAccount*)
            if (data.get("transactions") instanceof List<?> list) {
                for (Object tx : list) {
                    if (tx instanceof Map<?, ?> m && m.get("counterAccountNumber") != null) {
                        @SuppressWarnings("unchecked")
                        Map<String, Object> txMap = (Map<String, Object>) m;
                        paymentRepository.savePayerAccount(p.transactionRef(), txMap);
                        break;
                    }
                }
            }
            orderService.onOnlinePaymentPaid(orderId);
            log.info("PayOS CheckStatus: Đã đồng bộ thành công trạng thái PAID cho orderId={}", orderId);
            return Map.of("paid", true, "orderId", orderId, "paymentStatus", "PAID");
        }

        return Map.of("paid", false, "orderId", orderId, "paymentStatus", order.paymentStatus());
    }

    /**
     * Hủy link PayOS mới nhất của đơn để khách không chuyển được nữa.
     * Trả về true nếu khách đã thanh toán (không hủy, đơn đã được đánh dấu PAID).
     */
    @Transactional
    public boolean cancelPaymentLink(Account actor, int orderId) {
        var latest = paymentRepository.findLatestByOrderId(orderId).orElse(null);
        if (latest == null || latest.transactionRef() == null || !properties.isEnabled()) {
            return false;
        }

        String ref = latest.transactionRef();
        try {
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(properties.getEndpoint() + "/v2/payment-requests/" + ref + "/cancel"))
                    .header("Content-Type", "application/json")
                    .header("x-client-id", properties.getClientId())
                    .header("x-api-key", properties.getApiKey())
                    .POST(HttpRequest.BodyPublishers.ofString(
                            "{\"cancellationReason\":\"Khách hủy chuyển khoản\"}", StandardCharsets.UTF_8))
                    .timeout(Duration.ofSeconds(10))
                    .build();
            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (objectMapper.readValue(response.body(), PayOSApiResponse.class).isSuccess()) {
                return false;
            }
        } catch (Exception e) {
            log.warn("Không hủy được link PayOS {}: {}", ref, e.getMessage());
        }

        // Hủy không được: link đã đóng thì coi như hủy xong, vừa được trả thì báo đã thanh toán
        Map<String, Object> data = fetchPaymentRequest(ref);
        String status = data == null ? null : (String) data.get("status");
        if ("CANCELLED".equalsIgnoreCase(status) || "EXPIRED".equalsIgnoreCase(status)) {
            return false;
        }
        if ("PAID".equalsIgnoreCase(status)) {
            return Boolean.TRUE.equals(checkPaymentStatus(actor, orderId).get("paid"));
        }
        throw new ApiException(502, "PAYOS_CANCEL_ERROR", "Không hủy được mã thanh toán, vui lòng thử lại.");
    }

    /**
     * Mã QR đã tạo trước đó cho đơn nếu vẫn dùng được; null nếu cần tạo mã mới.
     * Hỏi PayOS trước khi dùng lại, vì khách có thể đã hủy mã trên trang PayOS.
     */
    private PaymentLinkResponse reopenPendingLink(Account actor, PaymentRepository.OrderPayable order, long secondsLeft) {
        var saved = paymentRepository.findLatestPendingLink(order.orderId()).orElse(null);
        if (saved == null || saved.amount() != order.totalAmount()) {
            return null;
        }

        Map<String, Object> info = fetchPaymentRequest(saved.transactionRef());
        String status = info == null ? null : (String) info.get("status");
        if ("PAID".equalsIgnoreCase(status)) {
            // Khách đã trả bằng mã cũ nhưng webhook chưa tới: đồng bộ lại, không tạo thêm mã
            checkPaymentStatus(actor, order.orderId());
            throw new ApiException(400, "ALREADY_PAID", "Đơn hàng đã được thanh toán thành công trước đó.");
        }
        if (!"PENDING".equalsIgnoreCase(status)) {
            // Mã cũ đã bị hủy / hết hạn, hoặc không hỏi được PayOS: tạo mã mới
            return null;
        }

        PaymentLinkResponse res = new PaymentLinkResponse(
                order.orderId(),
                order.orderNumber(),
                Long.parseLong(saved.transactionRef()),
                saved.amount(),
                saved.checkoutUrl(),
                saved.qrCode(),
                saved.accountNumber(),
                saved.accountName(),
                saved.bin(),
                "PENDING"
        );
        res.setExpiresInSeconds(secondsLeft);
        log.info("PayOS: mở lại mã thanh toán cũ {} cho orderId={}", saved.transactionRef(), order.orderId());
        return res;
    }

    // Thông tin link thanh toán trên PayOS; null nếu PayOS tắt hoặc không gọi được
    /**
     * Hỏi lần cuối trước khi hủy đơn quá hạn. true = chắc chắn chưa trả tiền; false = đã trả (đã ghi nhận luôn) hoặc
     * không hỏi được PayOS (để lần sau, không hủy).
     */
    @Transactional
    public boolean isSurelyUnpaid(int orderId) {
        var latest = paymentRepository.findLatestByOrderId(orderId).orElse(null);
        if (latest == null || latest.transactionRef() == null) return true;
        if ("SUCCESS".equalsIgnoreCase(latest.paymentStatus())) {
            orderService.onOnlinePaymentPaid(orderId);
            return false;
        }
        Map<String, Object> data = fetchPaymentRequest(latest.transactionRef());
        if (data == null) return false;
        if (!"PAID".equalsIgnoreCase((String) data.get("status"))) return true;
        paymentRepository.markPaymentSuccess(latest.transactionRef());
        orderService.onOnlinePaymentPaid(orderId);
        return false;
    }

    private Map<String, Object> fetchPaymentRequest(String ref) {
        if (!properties.isEnabled() || properties.getApiKey() == null || properties.getApiKey().isBlank()) {
            return null;
        }
        try {
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(properties.getEndpoint() + "/v2/payment-requests/" + ref))
                    .header("x-client-id", properties.getClientId())
                    .header("x-api-key", properties.getApiKey())
                    .GET()
                    .timeout(Duration.ofSeconds(10))
                    .build();
            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (response.statusCode() != 200) {
                return null;
            }
            PayOSApiResponse apiResponse = objectMapper.readValue(response.body(), PayOSApiResponse.class);
            return apiResponse.isSuccess() ? apiResponse.getData() : null;
        } catch (Exception e) {
            log.warn("Không thể kiểm tra trạng thái từ PayOS: {}", e.getMessage());
            return null;
        }
    }
}
