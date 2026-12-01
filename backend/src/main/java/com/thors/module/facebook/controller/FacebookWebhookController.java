package com.thors.module.facebook.controller;

import com.thors.module.facebook.service.FacebookService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.Collection;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/facebook/webhook")
public class FacebookWebhookController {

    private static final Logger log = LoggerFactory.getLogger(FacebookWebhookController.class);

    @Value("${thors.facebook.webhook.verify-token:thors_secret_webhook_token_2026}")
    private String verifyToken;

    private final FacebookService facebookService;
    // Tải ảnh nhân viên chọn từ máy lên Cloudinary để gửi cho khách (tuỳ chọn: chưa cấu hình thì báo lỗi)
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.cloudinary.Cloudinary cloudinary;

    private static final long MAX_IMAGE_BYTES = 10L * 1024 * 1024;

    public FacebookWebhookController(FacebookService facebookService) {
        this.facebookService = facebookService;
    }

    /**
     * Xác thực Webhook với Meta (GET request)
     */
    @GetMapping
    public ResponseEntity<String> verifyWebhook(
            @RequestParam(name = "hub.mode", required = false) String mode,
            @RequestParam(name = "hub.verify_token", required = false) String token,
            @RequestParam(name = "hub.challenge", required = false) String challenge) {

        log.info("Nhận yêu cầu xác thực Webhook Facebook: mode={}, token={}, challenge={}", mode, token, challenge);

        if ("subscribe".equals(mode) && verifyToken.equals(token)) {
            log.info("Xác thực Webhook Facebook thành công!");
            return ResponseEntity.ok(challenge);
        } else {
            log.warn("Xác thực Webhook thất bại! Expected token={}, Nhận được token={}", verifyToken, token);
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body("Mã xác thực Verify Token không khớp");
        }
    }

    /**
     * Nhận sự kiện từ Facebook (POST request)
     */
    @PostMapping
    public ResponseEntity<String> handleWebhookEvent(@RequestBody Map<String, Object> payload) {
        log.info("==> [FACEBOOK WEBHOOK EVENT] Nhận sự kiện từ Meta: {}", payload);

        // Chuyển cho FacebookService xử lý bóc tách tin nhắn
        facebookService.processWebhookPayload(payload);

        return ResponseEntity.ok("EVENT_RECEIVED");
    }

    /**
     * Lấy danh sách tin nhắn nhận được (dành cho Frontend hiển thị)
     */
    @GetMapping("/messages")
    public ResponseEntity<List<Map<String, Object>>> getRecentMessages() {
        return ResponseEntity.ok(facebookService.getRecentMessages());
    }

    /**
     * Lấy danh sách cuộc hội thoại khách hàng
     */
    @GetMapping("/conversations")
    public ResponseEntity<Collection<Map<String, Object>>> getConversations() {
        return ResponseEntity.ok(facebookService.getConversations());
    }

    /**
     * Đồng bộ toàn bộ lịch sử tin nhắn và hội thoại từ Facebook Graph API
     */
    @PostMapping("/sync")
    public ResponseEntity<Map<String, Object>> syncConversations() {
        facebookService.syncConversationsFromFacebook();
        return ResponseEntity.ok(Map.of(
                "success", true,
                "conversationsCount", facebookService.getConversations().size(),
                "messagesCount", facebookService.getRecentMessages().size()
        ));
    }

    // (Bỏ GET /sync - 26/11/2026: đồng bộ là thao tác ghi, GET không cần CSRF nên trang lạ cũng kích hoạt được;
    //  FacebookPOSPage chỉ gọi POST /sync.)

    /**
     * Gửi tin nhắn trả lời khách hàng từ hệ thống THORS
     */
    @PostMapping("/send")
    public ResponseEntity<Map<String, Object>> sendMessage(@RequestBody Map<String, String> request) {
        String recipientPsid = request.get("recipientPsid");
        String message = request.get("message");

        if (recipientPsid == null || message == null || message.isBlank()) {
            return ResponseEntity.badRequest().body(Map.of("error", "recipientPsid và message không được để trống"));
        }

        Map<String, Object> result = facebookService.sendMessageToCustomerWithDetails(recipientPsid, message);
        return ResponseEntity.ok(result);
    }

    /**
     * Tải ảnh từ máy nhân viên lên Cloudinary (thư mục thors/facebook), trả về link https để gửi bằng /send-image.
     * Chỉ nhận ảnh, tối đa 10MB (Messenger nhận ảnh tối đa 25MB). Quyền: như các endpoint POS khác (OWNER, FAMILY_MEMBER).
     */
    @PostMapping(value = "/upload-image", consumes = "multipart/form-data")
    public ResponseEntity<Map<String, Object>> uploadImage(@RequestParam("file") org.springframework.web.multipart.MultipartFile file) {
        if (file == null || file.isEmpty()) {
            return ResponseEntity.badRequest().body(Map.of("message", "Vui lòng chọn ảnh."));
        }
        if (file.getSize() > MAX_IMAGE_BYTES) {
            return ResponseEntity.badRequest().body(Map.of("message", "Ảnh tối đa 10MB."));
        }
        String type = file.getContentType();
        if (type == null || !type.startsWith("image/")) {
            return ResponseEntity.badRequest().body(Map.of("message", "Chỉ gửi được tệp ảnh."));
        }
        if (cloudinary == null) {
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).body(Map.of("message", "Dịch vụ tải ảnh chưa được cấu hình."));
        }
        try {
            Map<?, ?> result = cloudinary.uploader().upload(file.getBytes(),
                    com.cloudinary.utils.ObjectUtils.asMap("folder", "thors/facebook", "resource_type", "image"));
            return ResponseEntity.ok(Map.of("url", String.valueOf(result.get("secure_url"))));
        } catch (Exception e) {
            log.error("Không tải được ảnh gửi khách lên Cloudinary: {}", e.getMessage());
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).body(Map.of("message", "Không tải được ảnh lên. Vui lòng thử lại."));
        }
    }

    /**
     * Gửi hình ảnh (Mã QR VietQR / hình ảnh sản phẩm) tới khách hàng qua Messenger
     */
    @PostMapping("/send-image")
    public ResponseEntity<Map<String, Object>> sendImage(@RequestBody Map<String, String> request) {
        String recipientPsid = request.get("recipientPsid");
        String imageUrl = request.get("imageUrl");

        if (recipientPsid == null || imageUrl == null || imageUrl.isBlank()) {
            return ResponseEntity.badRequest().body(Map.of("error", "recipientPsid và imageUrl không được để trống"));
        }

        boolean success = facebookService.sendImageToCustomer(recipientPsid, imageUrl);
        return ResponseEntity.ok(Map.of("success", success));
    }

    /**
     * Kiểm tra địa chỉ giao trên bản đồ trước khi chốt đơn (cùng dịch vụ bước Owner xác nhận đơn dùng).
     * Trả về status FOUND / NOT_FOUND / UNAVAILABLE, kèm precision (HOUSE / STREET / AREA) khi tìm thấy.
     */
    @GetMapping("/address-check")
    public ResponseEntity<Map<String, Object>> checkAddress(@RequestParam("address") String address) {
        return ResponseEntity.ok(facebookService.checkAddress(address));
    }

    /**
     * Tạo đơn hàng Facebook lưu trực tiếp vào Quản lý Đơn hàng (orders)
     */
    @PostMapping("/order")
    public ResponseEntity<Map<String, Object>> createFacebookOrder(@RequestBody Map<String, Object> payload) {
        Map<String, Object> order = facebookService.createOrderFromFacebook(payload);
        return ResponseEntity.status(HttpStatus.CREATED).body(order);
    }
}
