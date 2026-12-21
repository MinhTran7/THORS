package com.thors.module.payment.controller;

import com.thors.config.PublicUrls;
import com.thors.module.account.entity.Account;
import com.thors.module.payment.dto.CreatePaymentLinkRequest;
import com.thors.module.payment.dto.PayOSWebhookPayload;
import com.thors.module.payment.dto.PaymentLinkResponse;
import com.thors.module.payment.service.PayOSService;
import com.thors.security.SessionAccess;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import java.util.Map;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

// Controller mỏng: chỉ lấy người đang đăng nhập rồi chuyển hết nghiệp vụ sang PayOSService (xem tổng quan luồng ở đó)
@RestController
@RequestMapping("/api/payment/payos")
public class PaymentController {

    private final PayOSService payOSService;
    private final SessionAccess sessions;
    private final PublicUrls publicUrls;

    public PaymentController(PayOSService payOSService, SessionAccess sessions, PublicUrls publicUrls) {
        this.payOSService = payOSService;
        this.sessions = sessions;
        this.publicUrls = publicUrls;
    }

    /**
     * POST /api/payment/payos/create-link
     * Tạo link thanh toán VietQR / PayOS cho đơn hàng trực tuyến.
     */
    @PostMapping("/create-link")
    public PaymentLinkResponse createPaymentLink(@Valid @RequestBody CreatePaymentLinkRequest req,
            HttpServletRequest request) {
        Account actor = sessions.current();
        // Khách tự thanh toán trên trình duyệt: trả xong quay về đúng web đang mở (localhost hoặc tên miền).
        // Owner / Family tạo link gửi khách qua Messenger: khách trả trên điện thoại nên giữ thors.frontend-url.
        String frontendBase = "CUSTOMER".equals(actor.role()) ? publicUrls.baseFor(request, null) : null;
        return payOSService.createPaymentLink(actor, req, frontendBase);
    }

    /**
     * GET /api/payment/payos/status/{orderId}
     * Kiểm tra trạng thái thanh toán đơn hàng (đồng bộ với PayOS nếu cần).
     */
    @GetMapping("/status/{orderId}")
    public Map<String, Object> checkStatus(@PathVariable int orderId) {
        return payOSService.checkPaymentStatus(sessions.current(), orderId);
    }

    /**
     * GET /api/payment/payos/pending-transfer?psid=
     * Đơn mới nhất của khách Messenger nếu còn chờ chuyển khoản (để mở lại hộp mã QR); rỗng nếu không có.
     */
    @GetMapping("/pending-transfer")
    public Map<String, Object> pendingTransfer(@RequestParam String psid) {
        return payOSService.pendingFacebookTransfer(sessions.current(), psid);
    }

    /**
     * POST /api/payment/payos/cancel/{orderId}
     * Hủy link PayOS của đơn (khách không chuyển khoản được nữa). Trả paid = true nếu khách đã trả tiền rồi.
     */
    @PostMapping("/cancel/{orderId}")
    public Map<String, Object> cancelLink(@PathVariable int orderId) {
        return payOSService.cancelLink(sessions.current(), orderId);
    }

    /**
     * POST /api/payment/payos/webhook
     * Webhook công khai từ hệ thống PayOS để nhận thông báo thanh toán thành công tự động.
     */
    @PostMapping("/webhook")
    public ResponseEntity<Map<String, Object>> webhook(@RequestBody PayOSWebhookPayload payload) {
        Map<String, Object> result = payOSService.handleWebhook(payload);
        return ResponseEntity.ok(result);
    }
}

