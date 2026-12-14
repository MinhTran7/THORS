package com.thors.module.facebook.controller;

import com.thors.module.facebook.dto.AddressCheckResponse;
import com.thors.module.facebook.dto.FacebookOrderRequest;
import com.thors.module.facebook.dto.FacebookOrderResponse;
import com.thors.module.facebook.dto.SendImageRequest;
import com.thors.module.facebook.dto.SendMessageRequest;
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

    // Tính phí ship theo quãng đường, dùng chung với trang Đặt hàng của web
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.thors.module.order.service.ShippingFeeService shippingFees;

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

        // Không ghi verify token ra log (log có thể bị chia sẻ khi nhờ người khác xem lỗi)
        log.info("Nhận yêu cầu xác thực Webhook Facebook: mode={}", mode);

        if ("subscribe".equals(mode) && verifyToken.equals(token)) {
            log.info("Xác thực Webhook Facebook thành công!");
            return ResponseEntity.ok(challenge);
        } else {
            log.warn("Xác thực Webhook thất bại: verify token không khớp (mode={})", mode);
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body("Mã xác thực Verify Token không khớp");
        }
    }

    /**
     * Nhận sự kiện từ Facebook (POST request)
     */
    @PostMapping
    public ResponseEntity<String> handleWebhookEvent(@RequestBody Map<String, Object> payload) {
        // Payload có nội dung tin nhắn của khách: chỉ ghi đầy đủ ở mức DEBUG
        log.debug("==> [FACEBOOK WEBHOOK EVENT] Nhận sự kiện từ Meta: {}", payload);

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
     * Gửi tin nhắn trả lời khách hàng từ hệ thống THORS
     */
    @PostMapping("/send")
    public ResponseEntity<Map<String, Object>> sendMessage(@RequestBody SendMessageRequest request) {
        String recipientPsid = request.recipientPsid();
        String message = request.message();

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
    public ResponseEntity<Map<String, Object>> sendImage(@RequestBody SendImageRequest request) {
        String recipientPsid = request.recipientPsid();
        String imageUrl = request.imageUrl();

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
    public ResponseEntity<AddressCheckResponse> checkAddress(@RequestParam("address") String address) {
        return ResponseEntity.ok(facebookService.checkAddress(address));
    }

    /**
     * Phí ship khách trả cho địa chỉ đang chốt (cùng cách tính với đơn web: tự giao miễn phí trong bán kính, ngoài
     * bán kính theo phí GHN). Trả fee, source, distanceKm, freeRadiusKm, byStreet, areaDistanceKm.
     *
     * <p>Khác đơn web: không định vị được địa điểm cụ thể thì tính theo tên đường (byStreet = true, người bán đã
     * trao đổi trực tiếp với khách nên chấp nhận sai số dọc con đường). Chỉ biết Phường/Xã thì trả areaDistanceKm
     * để tham khảo, không dùng để miễn ship.
     */
    @GetMapping("/shipping-fee")
    public ResponseEntity<?> shippingFee(@RequestParam("province") String province,
            @RequestParam("ward") String ward, @RequestParam("street") String street) {
        if (shippingFees == null || province.isBlank() || ward.isBlank()) {
            return ResponseEntity.badRequest().body(Map.of("message", "Chưa tính được phí ship cho địa chỉ này."));
        }
        var quote = shippingFees.quote(province, ward, street);
        java.math.BigDecimal fee = quote.fee();
        String source = quote.source();
        Double distanceKm = quote.distanceKm();
        Double areaDistanceKm = null;
        boolean byStreet = false;
        if (distanceKm == null) {
            AddressCheckResponse place = facebookService.checkAddress(street + ", " + ward + ", " + province);
            if (place != null && place.lat() != null && place.lng() != null) {
                Double km = shippingFees.drivingKmFromStore(place.lat(), place.lng());
                if ("AREA".equals(place.precision())) {
                    areaDistanceKm = km;
                } else if (km != null) {
                    distanceKm = km;
                    byStreet = "STREET".equals(place.precision());
                    if (km <= quote.freeRadiusKm()) {
                        fee = java.math.BigDecimal.ZERO;
                        source = com.thors.module.order.service.ShippingFeeService.SOURCE_SELF;
                    }
                }
            }
        }
        Map<String, Object> body = new java.util.LinkedHashMap<>();
        body.put("fee", fee);
        body.put("source", source);
        body.put("distanceKm", distanceKm);
        body.put("freeRadiusKm", quote.freeRadiusKm());
        body.put("byStreet", byStreet);
        body.put("areaDistanceKm", areaDistanceKm);
        return ResponseEntity.ok(body);
    }

    /**
     * Tạo đơn hàng Facebook lưu trực tiếp vào Quản lý Đơn hàng (orders)
     */
    @PostMapping("/order")
    public ResponseEntity<FacebookOrderResponse> createFacebookOrder(@RequestBody FacebookOrderRequest payload) {
        FacebookOrderResponse order = facebookService.createOrderFromFacebook(payload);
        return ResponseEntity.status(HttpStatus.CREATED).body(order);
    }

    /**
     * Lưu hóa đơn đang soạn của khách và giữ hàng cho nó (gửi lại toàn bộ hóa đơn mỗi lần thêm / bớt món).
     * Trả held (số đã giữ được) và available (số tối đa hóa đơn được có) theo từng detailId.
     */
    @PutMapping("/draft")
    public ResponseEntity<Map<String, Object>> saveDraft(@RequestBody com.thors.module.facebook.dto.FacebookDraftRequest payload) {
        return ResponseEntity.ok(facebookService.saveDraft(payload));
    }

    /** Tên / SĐT / địa chỉ giao hàng của đơn Facebook gần nhất của khách ({} nếu chưa từng mua). */
    @GetMapping("/last-delivery")
    public ResponseEntity<Map<String, Object>> lastDelivery(@RequestParam("psid") String psid) {
        return ResponseEntity.ok(facebookService.getLastDelivery(psid));
    }

    /** Hóa đơn đang soạn của khách (mở lại sau khi tải trang) + số tối đa được có của các món ids. */
    @GetMapping("/draft")
    public ResponseEntity<Map<String, Object>> getDraft(
            @RequestParam("psid") String psid,
            @RequestParam(name = "ids", required = false) List<Integer> ids) {
        return ResponseEntity.ok(facebookService.getDraft(psid, ids));
    }
}
