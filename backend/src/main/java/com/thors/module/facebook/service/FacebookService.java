package com.thors.module.facebook.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.*;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestTemplate;

import jakarta.annotation.PostConstruct;
import com.thors.common.ApiException;
import com.thors.config.Settings;
import com.thors.module.account.entity.Account;
import com.thors.module.order.client.GeoClient;
import com.thors.module.order.service.OrderService;
import com.thors.module.promotion.entity.Promotion;
import com.thors.module.promotion.repository.PromotionRepository;
import com.thors.module.promotion.service.PricingService;
import com.thors.security.SessionAccess;
import org.springframework.beans.factory.annotation.Autowired;
import com.thors.module.facebook.dto.AddressCheckResponse;
import com.thors.module.facebook.dto.FacebookDraftRequest;
import com.thors.module.facebook.dto.FacebookOrderRequest;
import com.thors.module.facebook.dto.FacebookOrderResponse;
import com.thors.module.facebook.repository.FacebookOrderRepository;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

import java.math.BigDecimal;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.text.NumberFormat;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BiFunction;
import java.util.stream.Collectors;

@Service
public class FacebookService {

    private static final Logger log = LoggerFactory.getLogger(FacebookService.class);

    @Value("${thors.facebook.page-token:}")
    private String pageToken;

    @Value("${thors.facebook.page-id:1375988095602878}")
    private String pageId;

    // SQL của luồng tạo đơn (ghi vào orders / order_item của module Order)
    private final FacebookOrderRepository orders;
    private final SessionAccess sessionAccess;
    private final RestTemplate restTemplate = new RestTemplate();
    private final ObjectMapper objectMapper = new ObjectMapper();

    // Dịch vụ bản đồ (OpenStreetMap) dùng chung với luồng xác nhận đơn online
    private final GeoClient geo;

    // Gửi thông báo đơn mới cho những người xử lý đơn khác của cửa hàng
    private final OrderService orderService;
    private final Settings settings;
    private final PricingService pricing;
    private final PromotionRepository promotionRepository;

    // Khóa kho dùng chung (xem createOrderFromFacebook: đơn COD xác nhận ngay khi chốt); null trong unit test
    private com.thors.module.warehouse.repository.WarehouseStore warehouse;

    @Autowired(required = false)
    void setWarehouse(com.thors.module.warehouse.repository.WarehouseStore warehouse) {
        this.warehouse = warehouse;
    }

    public FacebookService(
            FacebookOrderRepository orders,
            SessionAccess sessionAccess,
            GeoClient geo,
            OrderService orderService) {
        this(orders, sessionAccess, geo, orderService, null, null, null);
    }

    public FacebookService(
            FacebookOrderRepository orders,
            SessionAccess sessionAccess,
            GeoClient geo,
            OrderService orderService,
            Settings settings) {
        this(orders, sessionAccess, geo, orderService, settings, null, null);
    }

    @Autowired
    public FacebookService(
            @Autowired(required = false) FacebookOrderRepository orders,
            @Autowired(required = false) SessionAccess sessionAccess,
            @Autowired(required = false) GeoClient geo,
            @Autowired(required = false) OrderService orderService,
            @Autowired(required = false) Settings settings,
            @Autowired(required = false) PricingService pricing,
            @Autowired(required = false) PromotionRepository promotionRepository) {
        this.orders = orders;
        this.sessionAccess = sessionAccess;
        this.geo = geo;
        this.orderService = orderService;
        this.settings = settings;
        this.pricing = pricing;
        this.promotionRepository = promotionRepository;
    }

    /** Thành viên gia đình chỉ được giảm tối đa bấy nhiêu % tiền hàng (bằng mức bán tại quầy). */
    private static final long FAMILY_DISCOUNT_PERCENT = 10;

    // ==========================================
    // SỐ ĐIỆN THOẠI & ĐỊA CHỈ GIAO HÀNG
    // ==========================================

    /**
     * Họ tên người nhận hợp lệ: chỉ chữ cái (kể cả tiếng Việt có dấu), khoảng trắng, dấu chấm, nháy đơn, gạch nối;
     * có ít nhất 2 chữ cái. Giống kiểm tra ở màn hình POS (addressParser.isValidReceiverName).
     */
    public static boolean isValidReceiverName(String value) {
        if (value == null) return false;
        String name = value.trim();
        return name.matches("[\\p{L}\\p{M}\\s.'-]+") && name.codePoints().filter(Character::isLetter).count() >= 2;
    }

    /**
     * Chuẩn hóa SĐT di động Việt Nam về dạng 10 số bắt đầu bằng 0: chấp nhận "+84 566 238 971",
     * "84566238971", "0566.238.971"... Trả về null nếu không phải SĐT di động hợp lệ (đầu 03/05/07/08/09).
     */
    public static String normalizeVnPhone(String value) {
        if (value == null) return null;
        String digits = value.replaceAll("[^0-9]", "");
        if (digits.startsWith("84") && digits.length() == 11) digits = "0" + digits.substring(2);
        return digits.matches("0[35789][0-9]{8}") ? digits : null;
    }

    /**
     * Kiểm tra địa chỉ giao trên bản đồ (cùng dịch vụ mà bước Owner xác nhận đơn dùng để chặn địa chỉ không
     * có thật). Địa chỉ nên theo dạng "Số nhà/đường, Phường/Xã, Tỉnh/Thành phố" để tìm theo từng phần.
     */
    public AddressCheckResponse checkAddress(String address) {
        if (address == null || address.isBlank()) {
            throw new ApiException(400, "ADDRESS_REQUIRED", "Vui lòng nhập địa chỉ giao hàng.");
        }
        if (geo == null) {
            return AddressCheckResponse.of("UNAVAILABLE");
        }
        GeoClient.Lookup lookup = geo.lookup(address.trim());
        if (lookup.place().isPresent()) {
            GeoClient.Place place = lookup.place().get();
            // HOUSE: khớp số nhà; STREET: khớp tên đường; AREA: chỉ khớp phường/xã
            return new AddressCheckResponse("FOUND", place.precision().name(), place.address(),
                    place.lat(), place.lng());
        }
        return AddressCheckResponse.of(lookup.unavailable() ? "UNAVAILABLE" : "NOT_FOUND");
    }

    // Lưu danh sách tin nhắn nhận được gần đây (in-memory)
    private final List<Map<String, Object>> recentMessages = new CopyOnWriteArrayList<>();

    /** Giữ tối đa bấy nhiêu tin nhắn gần nhất trong bộ nhớ (cũ hơn thì bỏ, lần đồng bộ sau lấy lại từ Facebook). */
    static final int MAX_RECENT_MESSAGES = 2000;

    /** Thêm tin nhắn vào bộ nhớ đệm, bỏ bớt tin cũ nhất khi vượt MAX_RECENT_MESSAGES để RAM không phình mãi. */
    private synchronized void addRecent(Map<String, Object> record) {
        recentMessages.add(record);
        int overflow = recentMessages.size() - MAX_RECENT_MESSAGES;
        if (overflow > 0) {
            recentMessages.subList(0, overflow).clear();
        }
    }

    // Map các cuộc trò chuyện theo PSID của khách hàng
    private final Map<String, Map<String, Object>> conversations = new ConcurrentHashMap<>();

    // updated_time (bản gốc Facebook) của mỗi hội thoại ở lượt đồng bộ trước: không đổi = không có tin mới
    // -> bỏ qua gọi API tải tin của hội thoại đó. Nhờ vậy lượt đồng bộ thường chỉ tốn 1 lệnh gọi, chạy dày được.
    private final Map<String, String> convUpdatedSeen = new ConcurrentHashMap<>();

    // Số lượt đồng bộ liên tiếp mà hội thoại của khách (PSID) không còn trong danh sách Facebook trả về.
    // Chỉ bỏ hội thoại khi vắng đủ MISSING_SYNCS_TO_REMOVE lượt liền, để một lần Graph trả thiếu / rỗng không xóa nhầm.
    private final Map<String, Integer> missingSyncs = new ConcurrentHashMap<>();
    static final int MISSING_SYNCS_TO_REMOVE = 3;

    // Cache profile khách hàng để không phải gọi Graph API nhiều lần
    private final Map<String, Map<String, String>> profileCache = new ConcurrentHashMap<>();

    /**
     * Lấy Tên thật và Ảnh đại diện thật của khách hàng từ Facebook Graph API
     */
    public Map<String, String> fetchCustomerProfile(String psid) {
        if (profileCache.containsKey(psid)) {
            Map<String, String> cached = profileCache.get(psid);
            if (cached != null && cached.containsKey("name") && !cached.get("name").startsWith("Khách FB")) {
                return cached;
            }
        }
        // Lần trước Facebook từ chối (vd. 400: app chưa được duyệt quyền xem hồ sơ người này) -> không gọi lại
        // trong PROFILE_RETRY_MS, tránh mỗi lần đồng bộ lại gọi API và ghi log cảnh báo lặp đi lặp lại
        Long failedAt = profileFailedAt.get(psid);
        if (failedAt != null && System.currentTimeMillis() - failedAt < PROFILE_RETRY_MS) {
            return Map.of("name", "Khách FB #" + (psid.length() > 6 ? psid.substring(psid.length() - 6) : psid), "avatar", "");
        }

        if (pageToken == null || pageToken.isBlank() || psid == null) {
            return Map.of("name",
                    "Khách FB #" + (psid != null && psid.length() > 6 ? psid.substring(psid.length() - 6) : psid),
                    "avatar", "");
        }

        try {
            String url = "https://graph.facebook.com/v21.0/" + psid
                    + "?fields=name,first_name,last_name,profile_pic&access_token=" + pageToken;
            Map<String, Object> resp = restTemplate.getForObject(url, Map.class);
            if (resp != null && resp.containsKey("name")) {
                String name = String.valueOf(resp.get("name"));
                String avatar = resp.get("profile_pic") != null ? String.valueOf(resp.get("profile_pic")) : "";
                Map<String, String> profile = Map.of("name", name, "avatar", avatar);
                profileCache.put(psid, profile);
                log.info("==> Đã lấy thông tin khách hàng từ Facebook: {} ({})", name, psid);
                return profile;
            }
        } catch (Exception e) {
            // Chỉ báo 1 lần mỗi PROFILE_RETRY_MS. KHÔNG in e.getMessage(): câu lỗi của RestTemplate chứa nguyên URL
            // kèm access_token (page token) -> lộ token ra log. Chỉ in mã lỗi + lý do Facebook trả về.
            profileFailedAt.put(psid, System.currentTimeMillis());
            String reason = e instanceof org.springframework.web.client.HttpStatusCodeException se
                    ? se.getStatusCode() + " " + graphErrorMessage(se.getResponseBodyAsString())
                    : e.getClass().getSimpleName();
            log.warn("Không lấy được profile khách {} (thử lại sau {} phút): {}", psid, PROFILE_RETRY_MS / 60000, reason);
        }

        return Map.of(
                "name", "Khách FB #" + (psid.length() > 6 ? psid.substring(psid.length() - 6) : psid),
                "avatar", "");
    }

    // Khách lấy hồ sơ thất bại -> thời điểm thất bại (không gọi lại Graph API trong 6 giờ)
    private final Map<String, Long> profileFailedAt = new ConcurrentHashMap<>();
    private static final long PROFILE_RETRY_MS = 6L * 60 * 60 * 1000;

    /** Lấy "error.message" trong body lỗi của Graph API (không chứa token); không đọc được thì bỏ trống. */
    private String graphErrorMessage(String body) {
        try {
            Map<String, Object> m = objectMapper.readValue(body, Map.class);
            if (m.get("error") instanceof Map<?, ?> err && err.get("message") != null) {
                return String.valueOf(err.get("message"));
            }
        } catch (Exception ignored) {
            // body không phải JSON
        }
        return "";
    }

    /**
     * Xử lý webhook payload từ Facebook đẩy về
     */
    public void processWebhookPayload(Map<String, Object> payload) {
        try {
            // Payload có nội dung tin nhắn của khách: chỉ ghi ở mức DEBUG, không ghi ra file ở thư mục chạy
            log.debug("==> Đang xử lý sự kiện Facebook Webhook: {}", payload);

            List<Map<String, Object>> entries = (List<Map<String, Object>>) payload.get("entry");
            if (entries == null || entries.isEmpty()) {
                return;
            }

            for (Map<String, Object> entry : entries) {
                List<Map<String, Object>> messagingList = (List<Map<String, Object>>) entry.get("messaging");
                if (messagingList == null)
                    continue;

                for (Map<String, Object> messaging : messagingList) {
                    Map<String, Object> sender = (Map<String, Object>) messaging.get("sender");
                    Map<String, Object> recipient = (Map<String, Object>) messaging.get("recipient");
                    Map<String, Object> message = (Map<String, Object>) messaging.get("message");

                    if (sender == null || message == null)
                        continue;

                    String senderPsid = String.valueOf(sender.get("id"));
                    String rawText = message.get("text") != null ? String.valueOf(message.get("text")) : "";
                    // Khách gửi riêng một link: Facebook để link trong attachments (type "fallback"), text trống
                    String webhookLink = rawText.isBlank() ? webhookLinkUrl(message) : null;
                    String text = webhookLink != null ? webhookLink : rawText;
                    String mid = message.get("mid") != null ? String.valueOf(message.get("mid"))
                            : UUID.randomUUID().toString();

                    // Bỏ qua tin nhắn do chính Page gửi ra
                    if (pageId != null && pageId.equals(senderPsid)) {
                        continue;
                    }

                    // Meta gửi lại sự kiện (khi lần trước phản hồi chậm / lỗi): tin đã có thì bỏ qua,
                    // không thêm bản trùng và không tăng số tin chưa đọc
                    if (message.get("mid") != null
                            && recentMessages.stream().anyMatch(r -> mid.equals(r.get("mid")))) {
                        continue;
                    }

                    // Lấy profile thật của khách hàng (Tên + Avatar)
                    Map<String, String> profile = fetchCustomerProfile(senderPsid);
                    String customerName = profile.getOrDefault("name", "Khách Facebook");
                    String customerAvatar = profile.getOrDefault("avatar", "");

                    Map<String, Object> msgRecord = new HashMap<>();
                    msgRecord.put("mid", mid);
                    msgRecord.put("senderPsid", senderPsid);
                    msgRecord.put("senderName", customerName);
                    msgRecord.put("senderAvatar", customerAvatar);
                    msgRecord.put("text", text);
                    // Nhãn dán / ảnh khách gửi: lấy link ảnh trong attachments để hiện đúng hình (không chỉ chữ thay thế)
                    String imageUrl = webhookImageUrl(message);
                    if (imageUrl != null) msgRecord.put("imageUrl", imageUrl);
                    msgRecord.put("timestamp",
                            LocalDateTime.now().format(DateTimeFormatter.ofPattern("HH:mm:ss dd/MM/yyyy")));
                    msgRecord.put("from", "CUSTOMER");

                    addRecent(msgRecord);

                    // Cập nhật cuộc hội thoại
                    conversations.compute(senderPsid, (k, v) -> {
                        Map<String, Object> conv = v != null ? v : new HashMap<>();
                        conv.put("psid", senderPsid);
                        conv.put("name", customerName);
                        conv.put("avatar", customerAvatar);
                        conv.put("lastMessage", text);
                        conv.put("lastTimestamp",
                                LocalDateTime.now().format(DateTimeFormatter.ofPattern("HH:mm:ss dd/MM/yyyy")));
                        conv.put("unreadCount", ((Integer) conv.getOrDefault("unreadCount", 0)) + 1);
                        // Lúc nhận tin qua webhook: lượt đồng bộ không bỏ hội thoại mới này dù danh sách Graph chưa kịp có
                        conv.put("webhookAt", System.currentTimeMillis());
                        return conv;
                    });

                    // Nội dung tin của khách (có thể chứa SĐT, địa chỉ) chỉ ghi ở mức DEBUG
                    log.info("==> Nhận tin nhắn từ khách (PSID={})", senderPsid);
                    log.debug("Nội dung tin nhắn từ {} (PSID={}): {}", customerName, senderPsid, text);
                }
            }
        } catch (Exception e) {
            log.error("Lỗi khi xử lý sự kiện Facebook Webhook", e);
        }
    }

    /**
     * Gửi tin nhắn trả lời khách hàng qua Messenger API (trả về chi tiết kết quả)
     */
    public Map<String, Object> sendMessageToCustomerWithDetails(String recipientPsid, String text) {
        return sendMessageToCustomerWithDetails(recipientPsid, text, null);
    }

    /**
     * Như trên; tag khác null thì gửi kèm nhãn tin (messaging_type = MESSAGE_TAG) để gửi được ngoài cửa sổ 24 giờ
     * (vd. POST_PURCHASE_UPDATE cho cập nhật sau mua hàng như trả hàng / hoàn tiền).
     */
    public Map<String, Object> sendMessageToCustomerWithDetails(String recipientPsid, String text, String tag) {
        if (pageToken == null || pageToken.isBlank()) {
            log.warn("Chưa cấu hình thors.facebook.page-token, không thể gửi tin nhắn");
            return Map.of("success", false, "error", "Chưa cấu hình Facebook Page Token trên hệ thống.");
        }

        try {
            String url = "https://graph.facebook.com/v21.0/me/messages?access_token=" + pageToken;

            Map<String, Object> body = new HashMap<>();
            body.put("recipient", Map.of("id", recipientPsid));
            body.put("message", Map.of("text", text));
            if (tag != null && !tag.isBlank()) {
                body.put("messaging_type", "MESSAGE_TAG");
                body.put("tag", tag);
            }

            HttpHeaders headers = new HttpHeaders();
            headers.setContentType(MediaType.APPLICATION_JSON);

            HttpEntity<Map<String, Object>> entity = new HttpEntity<>(body, headers);
            ResponseEntity<String> response = restTemplate.postForEntity(url, entity, String.class);

            if (response.getStatusCode().is2xxSuccessful()) {
                // Tin chốt đơn có SĐT, địa chỉ khách: nội dung chỉ ghi ở mức DEBUG
                log.info("==> Gửi tin nhắn thành công tới PSID {}", recipientPsid);
                log.debug("Nội dung tin đã gửi tới PSID {}: {}", recipientPsid, text);

                String nowIso = java.time.Instant.now().toString();
                String formattedTime = LocalDateTime.now().format(DateTimeFormatter.ofPattern("HH:mm:ss dd/MM/yyyy"));

                // Lấy message_id thật do Facebook trả về
                String fbMid = null;
                try {
                    Map<String, Object> respMap = objectMapper.readValue(response.getBody(), Map.class);
                    if (respMap != null && respMap.containsKey("message_id")) {
                        fbMid = String.valueOf(respMap.get("message_id"));
                    }
                } catch (Exception ignored) {
                }
                String finalMid = (fbMid != null && !fbMid.isBlank()) ? fbMid : UUID.randomUUID().toString();

                Map<String, Object> sentRecord = new HashMap<>();
                sentRecord.put("mid", finalMid);
                sentRecord.put("senderPsid", recipientPsid);
                sentRecord.put("senderName", "THORS");
                sentRecord.put("text", text);
                sentRecord.put("rawTime", nowIso);
                sentRecord.put("timestamp", formattedTime);
                sentRecord.put("from", "SHOP");
                addRecent(sentRecord);

                // Cập nhật tin nhắn gần nhất vào danh sách hội thoại
                conversations.computeIfPresent(recipientPsid, (k, conv) -> {
                    conv.put("lastMessage", "Bạn: " + text);
                    conv.put("lastTimestamp", formattedTime);
                    return conv;
                });

                return Map.of("success", true, "mid", finalMid);
            }
        } catch (Exception e) {
            // Không in exception: câu lỗi chứa URL kèm access_token (lộ page token); body lỗi in ở dưới
            log.error("Lỗi khi gọi Facebook Send API tới PSID {}: {}", recipientPsid, e.getClass().getSimpleName());
            String errMsg = "Lỗi gửi tin qua Facebook.";
            if (e instanceof org.springframework.web.client.HttpStatusCodeException se) {
                String respBody = se.getResponseBodyAsString();
                log.error("Facebook API error body: {}", respBody);
                if (respBody.contains("2018278") || respBody.contains("ngoài khoảng thời gian cho phép")
                        || respBody.contains("outside the allowed window")) {
                    errMsg = "Khách hàng đã quá 24h chưa gửi tin nhắn mới cho Fanpage (chính sách bảo vệ 24h của Meta). Hãy nhờ khách gửi 1 tin bất kỳ (như 'alo' hoặc '.') vào Fanpage để mở lại cửa sổ gửi tin nhắn!";
                } else if (respBody.contains("\"code\":551") || respBody.contains("1545041")) {
                    // (#551) "Người này hiện không có mặt": Fanpage đang chặn khách (hoặc khách chặn / không còn dùng Messenger)
                    errMsg = "Không gửi được tin cho khách này: Fanpage đang chặn khách (hoặc khách đã chặn Fanpage). "
                            + "Hãy bỏ chặn khách trong phần quản lý Fanpage trên Facebook rồi gửi lại.";
                } else {
                    errMsg = "Meta Graph API lỗi: " + se.getStatusCode();
                }
            }
            return Map.of("success", false, "error", errMsg);
        }
        return Map.of("success", false, "error", "Không thể gửi tin nhắn tới Facebook.");
    }

    /**
     * Gửi hình ảnh (Mã QR VietQR / hình ảnh sản phẩm) tới khách hàng qua Facebook
     * Messenger API
     */
    public boolean sendImageToCustomer(String recipientPsid, String imageUrl) {
        if (pageToken == null || pageToken.isBlank() || imageUrl == null || imageUrl.isBlank()) {
            log.warn("Thiếu pageToken hoặc imageUrl, không thể gửi ảnh");
            return false;
        }

        try {
            String url = "https://graph.facebook.com/v21.0/me/messages?access_token=" + pageToken;

            Map<String, Object> body = Map.of(
                    "recipient", Map.of("id", recipientPsid),
                    "message", Map.of(
                            "attachment", Map.of(
                                    "type", "image",
                                    "payload", Map.of(
                                            "url", imageUrl,
                                            "is_reusable", true))));

            HttpHeaders headers = new HttpHeaders();
            headers.setContentType(MediaType.APPLICATION_JSON);

            HttpEntity<Map<String, Object>> entity = new HttpEntity<>(body, headers);
            ResponseEntity<String> response = restTemplate.postForEntity(url, entity, String.class);

            if (response.getStatusCode().is2xxSuccessful()) {
                log.info("==> Gửi ảnh thành công tới PSID {}: {}", recipientPsid, imageUrl);

                String nowIso = java.time.Instant.now().toString();
                String formattedTime = LocalDateTime.now().format(DateTimeFormatter.ofPattern("HH:mm:ss dd/MM/yyyy"));

                String fbMid = null;
                try {
                    Map<String, Object> respMap = objectMapper.readValue(response.getBody(), Map.class);
                    if (respMap != null && respMap.containsKey("message_id")) {
                        fbMid = String.valueOf(respMap.get("message_id"));
                    }
                } catch (Exception ignored) {
                }
                String finalMid = (fbMid != null && !fbMid.isBlank()) ? fbMid : UUID.randomUUID().toString();

                Map<String, Object> sentRecord = new HashMap<>();
                sentRecord.put("mid", finalMid);
                sentRecord.put("senderPsid", recipientPsid);
                sentRecord.put("senderName", "THORS");
                // Ảnh hiện thẳng trong khung chat; không ghi chữ "[Hình ảnh mã QR VietQR]" vì giờ gửi được cả ảnh mẫu sản phẩm
                sentRecord.put("text", "");
                sentRecord.put("imageUrl", imageUrl);
                sentRecord.put("rawTime", nowIso);
                sentRecord.put("timestamp", formattedTime);
                sentRecord.put("from", "SHOP");
                addRecent(sentRecord);

                conversations.computeIfPresent(recipientPsid, (k, conv) -> {
                    conv.put("lastMessage", "Bạn đã gửi 1 hình ảnh");
                    conv.put("lastTimestamp", formattedTime);
                    return conv;
                });

                return true;
            }
        } catch (Exception e) {
            if (e instanceof org.springframework.web.client.HttpStatusCodeException se) {
                log.error("Lỗi khi gửi ảnh qua Facebook tới PSID {}: HTTP {} - {}", recipientPsid, se.getStatusCode(),
                        se.getResponseBodyAsString());
            } else {
                log.error("Lỗi khi gửi ảnh qua Facebook tới PSID {}: {}", recipientPsid, e.getClass().getSimpleName()); // không in URL kèm token
            }
        }
        return false;
    }

    @PostConstruct
    public void init() {
        // Tự động đồng bộ lịch sử tin nhắn và hội thoại từ Fanpage khi khởi động
        new Thread(() -> {
            try {
                Thread.sleep(1000);
                syncConversationsFromFacebook();
            } catch (Exception ignored) {
            }
        }).start();
    }

    /**
     * Đồng bộ toàn bộ lịch sử tin nhắn & hội thoại từ Facebook Graph API
     */
    public synchronized void syncConversationsFromFacebook() {
        if (pageToken == null || pageToken.isBlank()) {
            return;
        }

        try {
            log.debug("==> Đang đồng bộ hội thoại và tin nhắn từ Facebook Graph API...");
            String convUrl = "https://graph.facebook.com/v21.0/me/conversations?fields=id,updated_time,snippet,unread_count,participants&limit=100&access_token="
                    + pageToken;
            Map<String, Object> resp = restTemplate.getForObject(convUrl, Map.class);
            if (resp == null || !resp.containsKey("data")) {
                return;
            }

            List<Map<String, Object>> convList = (List<Map<String, Object>>) resp.get("data");
            if (convList == null)
                return;

            Set<String> existingMids = recentMessages.stream()
                    .map(m -> String.valueOf(m.get("mid")))
                    .collect(Collectors.toSet());

            // PSID các khách còn hội thoại trên Fanpage ở lượt này (để bỏ những hội thoại Fanpage đã xóa)
            Set<String> seenPsids = new HashSet<>();
            for (Map<String, Object> convData : convList) {
                String convId = String.valueOf(convData.get("id"));
                Map<String, Object> participantsWrapper = (Map<String, Object>) convData.get("participants");
                if (participantsWrapper == null)
                    continue;
                List<Map<String, Object>> participants = (List<Map<String, Object>>) participantsWrapper.get("data");
                if (participants == null)
                    continue;

                // Tìm khách hàng (người tham gia không phải là Page)
                Map<String, Object> customerParticipant = null;
                for (Map<String, Object> p : participants) {
                    String pId = String.valueOf(p.get("id"));
                    if (!pId.equals(pageId)) {
                        customerParticipant = p;
                        break;
                    }
                }
                if (customerParticipant == null)
                    continue;

                String customerPsid = String.valueOf(customerParticipant.get("id"));
                seenPsids.add(customerPsid);
                String customerName = customerParticipant.get("name") != null
                        ? String.valueOf(customerParticipant.get("name"))
                        : "Khách Facebook";

                // Thử lấy avatar từ profile nếu có
                Map<String, String> prof = fetchCustomerProfile(customerPsid);
                String customerAvatar = prof.getOrDefault("avatar", "");

                String snippet = convData.get("snippet") != null ? String.valueOf(convData.get("snippet")) : "";
                Integer unreadCount = convData.get("unread_count") instanceof Number
                        ? ((Number) convData.get("unread_count")).intValue()
                        : 0;
                String updatedTime = formatFacebookTime(convData.get("updated_time"));

                // Lưu cuộc trò chuyện
                final String finalCustomerName = customerName;
                final String finalCustomerAvatar = customerAvatar;
                conversations.compute(customerPsid, (k, existing) -> {
                    Map<String, Object> conv = existing != null ? existing : new HashMap<>();
                    conv.put("psid", customerPsid);
                    conv.put("name", finalCustomerName);
                    conv.put("avatar", finalCustomerAvatar);
                    conv.put("lastMessage", snippet);
                    conv.put("lastTimestamp", updatedTime);
                    // Mã hội thoại Facebook: để khi bỏ hội thoại thì xóa luôn mốc updated_time đã thấy
                    conv.put("convId", convId);
                    conv.put("unreadCount", unreadCount);
                    return conv;
                });

                // Hội thoại không có gì mới kể từ lượt trước -> khỏi tải lại tin nhắn
                String rawUpdated = convData.get("updated_time") != null ? String.valueOf(convData.get("updated_time")) : "";
                if (!rawUpdated.isEmpty() && rawUpdated.equals(convUpdatedSeen.get(convId))) {
                    continue;
                }

                // Tải tin nhắn của cuộc trò chuyện này
                try {
                    String msgUrl = "https://graph.facebook.com/v21.0/" + convId
                            // sticker: link ảnh nhãn dán; attachments: ảnh khách / shop gửi (image_data.url)
                            // Dấu { } phải mã hoá sẵn (%7B %7D) và gửi dạng URI: getForObject(String) coi {…} là biến mẫu -> lỗi
                            // shares: link khách gửi riêng (không kèm chữ) nằm ở đây, trường message để trống
                            + "/messages?fields=id,created_time,from,message,sticker,attachments%7Bimage_data,mime_type,file_url%7D,shares%7Blink%7D"
                            + "&limit=50&access_token=" + pageToken;
                    Map<String, Object> msgResp = restTemplate.getForObject(java.net.URI.create(msgUrl), Map.class);
                    if (msgResp != null && msgResp.containsKey("data")) {
                        List<Map<String, Object>> msgList = (List<Map<String, Object>>) msgResp.get("data");
                        if (msgList != null) {
                            List<Map<String, Object>> chronologicalList = new ArrayList<>(msgList);
                            Collections.reverse(chronologicalList);

                            for (Map<String, Object> m : chronologicalList) {
                                String mid = String.valueOf(m.get("id"));
                                if (existingMids.contains(mid)) {
                                    // Tin đã có nhưng trước đây chưa lấy ảnh (nhãn dán / hình): bổ sung link ảnh
                                    String img = graphImageUrl(m);
                                    if (img != null) {
                                        recentMessages.stream()
                                                .filter(r -> mid.equals(r.get("mid")) && r.get("imageUrl") == null)
                                                .forEach(r -> r.put("imageUrl", img));
                                    }
                                    // Tin link đã lưu trước đây với chữ trống: bổ sung link
                                    String sharedLink = graphShareLink(m);
                                    if (sharedLink != null) {
                                        recentMessages.stream()
                                                .filter(r -> mid.equals(r.get("mid"))
                                                        && (r.get("text") == null || String.valueOf(r.get("text")).isBlank()))
                                                .forEach(r -> r.put("text", sharedLink));
                                    }
                                    continue;
                                }

                                String rawText = m.get("message") != null ? String.valueOf(m.get("message")) : "";
                                String sharedLink = rawText.isBlank() ? graphShareLink(m) : null;
                                String text = sharedLink != null ? sharedLink : rawText;
                                Map<String, Object> fromObj = (Map<String, Object>) m.get("from");
                                String fromId = fromObj != null ? String.valueOf(fromObj.get("id")) : "";
                                boolean isShop = pageId != null && pageId.equals(fromId);

                                // Bỏ qua nếu tin nhắn của Shop vừa gửi đã được ghi nhận trước đó
                                // Tin gửi từ POS đã lưu mid thật (message_id) nên đã bị chặn ở existingMids phía trên.
                                // Chỉ so chữ với tin cũ mang mid tự sinh (UUID, không bắt đầu "m_") và có chữ: trước đây
                                // so mọi tin nên tin shop lặp chữ ("dạ", ảnh không chữ) bị mất dù mid khác nhau.
                                boolean duplicateShopMsg = isShop && !text.isBlank() && recentMessages.stream()
                                        .anyMatch(existing -> "SHOP".equals(existing.get("from"))
                                                && customerPsid.equals(existing.get("senderPsid"))
                                                && !String.valueOf(existing.get("mid")).startsWith("m_")
                                                && text.equals(existing.get("text")));
                                if (duplicateShopMsg) {
                                    existingMids.add(mid);
                                    continue;
                                }

                                String rawTime = m.get("created_time") != null ? String.valueOf(m.get("created_time"))
                                        : "";

                                Map<String, Object> record = new HashMap<>();
                                record.put("mid", mid);
                                record.put("senderPsid", customerPsid);
                                record.put("senderName", isShop ? "THORS" : finalCustomerName);
                                record.put("senderAvatar", isShop ? "" : finalCustomerAvatar);
                                record.put("text", text);
                                String graphImage = graphImageUrl(m);
                                if (graphImage != null) record.put("imageUrl", graphImage);
                                record.put("rawTime", rawTime);
                                record.put("timestamp", formatFacebookTime(rawTime));
                                record.put("from", isShop ? "SHOP" : "CUSTOMER");

                                addRecent(record);
                                existingMids.add(mid);
                            }
                        }
                        // Chỉ ghi nhận khi tải thành công: lỗi mạng thì lượt sau tải lại
                        if (!rawUpdated.isEmpty()) convUpdatedSeen.put(convId, rawUpdated);
                    }
                } catch (Exception ex) {
                    log.warn("Không lấy được tin nhắn cho hội thoại {}: {}", convId, ex.getMessage());
                }
            }

            // Hội thoại Fanpage đã xóa (Graph API không còn trả về): bỏ khỏi danh sách và tin nhắn trong bộ nhớ, nếu không
            // nó cứ hiện mãi tới khi khởi động lại server. Chỉ làm khi lấy được trọn danh sách (không còn trang sau), và
            // bỏ qua hội thoại vừa có tin qua webhook (< 60 giây) vì danh sách Graph có thể chưa kịp có hội thoại mới.
            // Danh sách rỗng (Graph lỗi tạm / thiếu quyền) thì không bỏ gì. Hội thoại phải vắng MISSING_SYNCS_TO_REMOVE
            // lượt liền mới bỏ.
            boolean fullList = !convList.isEmpty()
                    && !(resp.get("paging") instanceof Map<?, ?> paging && paging.get("next") != null);
            seenPsids.forEach(missingSyncs::remove);
            if (fullList) {
                long now = System.currentTimeMillis();
                for (String psid : List.copyOf(conversations.keySet())) {
                    if (seenPsids.contains(psid)) continue;
                    Map<String, Object> conv = conversations.get(psid);
                    if (conv != null && conv.get("webhookAt") instanceof Long at && now - at < 60_000) continue;
                    if (missingSyncs.merge(psid, 1, Integer::sum) < MISSING_SYNCS_TO_REMOVE) continue;
                    missingSyncs.remove(psid);
                    conversations.remove(psid);
                    recentMessages.removeIf(m -> psid.equals(String.valueOf(m.get("senderPsid"))));
                    // Hội thoại quay lại sau này (cùng updated_time) vẫn tải lại tin nhắn
                    if (conv != null && conv.get("convId") != null) convUpdatedSeen.remove(String.valueOf(conv.get("convId")));
                    log.info("==> Hội thoại PSID {} không còn trên Fanpage (đã bị xóa), bỏ khỏi danh sách", psid);
                }
            }

            log.debug("==> Đã đồng bộ thành công {} hội thoại và {} tin nhắn từ Facebook",
                    conversations.size(), recentMessages.size());
        } catch (Exception e) {
            log.error("Lỗi khi đồng bộ hội thoại từ Facebook Graph API: {}", e.getMessage(), e);
        }
    }

    /**
     * Link ảnh của tin nhắn webhook: message.attachments[].payload.url (nhãn dán cũng là type "image" kèm sticker_id).
     * null nếu tin không có ảnh (chỉ chữ, hoặc video / tệp).
     */
    static String webhookImageUrl(Map<String, Object> message) {
        if (message == null || !(message.get("attachments") instanceof List<?> list)) return null;
        for (Object item : list) {
            if (!(item instanceof Map<?, ?> att)) continue;
            Object type = att.get("type");
            if (type != null && !"image".equals(String.valueOf(type))) continue;
            if (att.get("payload") instanceof Map<?, ?> payload && payload.get("url") != null) {
                String url = String.valueOf(payload.get("url"));
                if (url.startsWith("http")) return url;
            }
        }
        return null;
    }

    /**
     * Link khách gửi qua webhook: message.attachments[] type "fallback", link ở payload.url. null nếu không có.
     */
    static String webhookLinkUrl(Map<String, Object> message) {
        if (message == null || !(message.get("attachments") instanceof List<?> list)) return null;
        for (Object item : list) {
            if (!(item instanceof Map<?, ?> att) || !"fallback".equals(String.valueOf(att.get("type")))) continue;
            if (att.get("payload") instanceof Map<?, ?> payload && payload.get("url") != null) {
                String url = String.valueOf(payload.get("url"));
                if (url.startsWith("http")) return url;
            }
        }
        return null;
    }

    /**
     * Link khách gửi, lấy qua Graph API: shares.data[].link. null nếu không có.
     */
    static String graphShareLink(Map<String, Object> m) {
        if (m == null || !(m.get("shares") instanceof Map<?, ?> shares) || !(shares.get("data") instanceof List<?> data)) {
            return null;
        }
        boolean hiddenShare = false;
        for (Object item : data) {
            if (!(item instanceof Map<?, ?> share)) continue;
            if (share.get("link") != null) {
                String link = String.valueOf(share.get("link"));
                if (link.startsWith("http")) return link;
            }
            hiddenShare = true;
        }
        // Facebook chặn không trả link (bài viết / reel / link một số trang: chỉ có name "File đính kèm không hiển thị"):
        // vẫn hiện một dòng báo để nhân viên mở Messenger xem, thay vì mất hẳn tin
        return hiddenShare ? "📎 Khách đã gửi một link / file đính kèm mà Facebook không cho xem tại đây, vui lòng mở Messenger để xem." : null;
    }

    /**
     * Link ảnh của tin nhắn lấy qua Graph API: trường sticker (link nhãn dán), hoặc attachments.data[].image_data.url
     * (ảnh; không có url thì preview_url). null nếu không có ảnh.
     */
    static String graphImageUrl(Map<String, Object> m) {
        if (m == null) return null;
        Object sticker = m.get("sticker");
        if (sticker != null && String.valueOf(sticker).startsWith("http")) return String.valueOf(sticker);
        if (m.get("attachments") instanceof Map<?, ?> attachments && attachments.get("data") instanceof List<?> data) {
            for (Object item : data) {
                if (!(item instanceof Map<?, ?> att)) continue;
                if (att.get("image_data") instanceof Map<?, ?> img) {
                    Object url = img.get("url") != null ? img.get("url") : img.get("preview_url");
                    if (url != null && String.valueOf(url).startsWith("http")) return String.valueOf(url);
                }
                Object mime = att.get("mime_type");
                if (mime != null && String.valueOf(mime).startsWith("image/") && att.get("file_url") != null) {
                    return String.valueOf(att.get("file_url"));
                }
            }
        }
        return null;
    }

    public String formatFacebookTime(Object timeObj) {
        if (timeObj == null)
            return LocalDateTime.now().format(DateTimeFormatter.ofPattern("HH:mm:ss dd/MM/yyyy"));
        try {
            String timeStr = String.valueOf(timeObj);
            OffsetDateTime odt = OffsetDateTime.parse(timeStr, DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ssZ"));
            ZonedDateTime vnTime = odt.atZoneSameInstant(ZoneId.of("Asia/Ho_Chi_Minh"));
            return vnTime.format(DateTimeFormatter.ofPattern("HH:mm:ss dd/MM/yyyy"));
        } catch (Exception e) {
            try {
                OffsetDateTime odt = OffsetDateTime.parse(String.valueOf(timeObj),
                        DateTimeFormatter.ISO_OFFSET_DATE_TIME);
                return odt.atZoneSameInstant(ZoneId.of("Asia/Ho_Chi_Minh"))
                        .format(DateTimeFormatter.ofPattern("HH:mm:ss dd/MM/yyyy"));
            } catch (Exception ignored) {
                return String.valueOf(timeObj);
            }
        }
    }

    private volatile long lastSyncTime = 0;
    // Đồng bộ ngầm cách nhau 30 giây, tính từ lúc lượt trước XONG (tin mới đã về tức thì qua webhook, đồng bộ chỉ để bù tin sót).
    // Trước đây 10 giây tính từ lúc bắt đầu, mà mỗi lượt mất ~12 giây -> các lượt nối đuôi nhau không nghỉ,
    // xếp hàng chiếm hết luồng chung (ForkJoinPool) mà gửi tin "đang giao", mail đơn hàng... cũng dùng -> các việc đó bị chậm.
    // Nay lượt đồng bộ chỉ tải tin của hội thoại có thay đổi (convUpdatedSeen), thường chỉ 1 lệnh gọi nhẹ -> hạ xuống 4 giây
    // để khi chạy máy cá nhân (không có webhook) tin khách vẫn hiện gần như ngay.
    private static final long AUTO_SYNC_INTERVAL_MS = 4_000;
    // Đang có một lượt đồng bộ ngầm chạy -> các lần gọi khác bỏ qua, không xếp hàng chờ
    private final AtomicBoolean backgroundSyncRunning = new AtomicBoolean(false);
    // Một luồng riêng cho đồng bộ ngầm (luồng daemon, không chặn tắt ứng dụng), không dùng chung ForkJoinPool
    private final ExecutorService syncExecutor = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "fb-sync");
        t.setDaemon(true);
        return t;
    });

    /** Chưa có dữ liệu: đồng bộ ngay (chờ kết quả); đã có: quá hạn thì chạy ngầm, đang chạy thì thôi. */
    private void syncIfStale(boolean empty) {
        if (empty) {
            syncConversationsFromFacebook();
            lastSyncTime = System.currentTimeMillis();
            return;
        }
        if (System.currentTimeMillis() - lastSyncTime <= AUTO_SYNC_INTERVAL_MS) return;
        if (!backgroundSyncRunning.compareAndSet(false, true)) return;
        try {
            syncExecutor.execute(() -> {
                try {
                    syncConversationsFromFacebook();
                } finally {
                    lastSyncTime = System.currentTimeMillis();
                    backgroundSyncRunning.set(false);
                }
            });
        } catch (RuntimeException e) {
            backgroundSyncRunning.set(false);
        }
    }

    public List<Map<String, Object>> getRecentMessages() {
        syncIfStale(recentMessages.isEmpty());
        return recentMessages;
    }

    public Collection<Map<String, Object>> getConversations() {
        syncIfStale(conversations.isEmpty());
        return conversations.values();
    }

    // (Bỏ logToFile - ghi payload webhook ra facebook_webhook_events.log ở thư mục chạy - 26/11/2026:
    //  file chứa tin nhắn khách, phình mãi; đã có log.debug trong processWebhookPayload.)

    /**
     * Tạo đơn hàng từ Facebook POS và lưu trực tiếp vào Quản lý Đơn hàng (orders)
     */
    @Transactional
    public FacebookOrderResponse createOrderFromFacebook(FacebookOrderRequest req) {
        if (orders == null) {
            throw new ApiException(500, "DB_ERROR", "Dịch vụ cơ sở dữ liệu chưa sẵn sàng.");
        }

        // Bắt buộc có người bán đăng nhập; không tự gán user #1 khi thiếu phiên
        if (sessionAccess == null) {
            throw new ApiException(401, "UNAUTHENTICATED", "Vui lòng đăng nhập.");
        }
        Account actor = sessionAccess.current();
        if (!"OWNER".equals(actor.role()) && !"FAMILY_MEMBER".equals(actor.role())) {
            throw new ApiException(403, "FORBIDDEN", "Chỉ OWNER hoặc FAMILY_MEMBER được tạo đơn Facebook.");
        }
        int actorId = actor.id();

        String customerName = req.customerName() != null ? req.customerName().trim() : "";
        String customerPhone = req.customerPhone() != null ? req.customerPhone().trim() : "";
        String customerAddress = req.customerAddress() != null ? req.customerAddress().trim() : "";
        String paymentMethod = req.paymentMethod() != null
                ? req.paymentMethod().trim().toUpperCase()
                : "ONLINE";
        if (!"ONLINE".equals(paymentMethod) && !"COD".equals(paymentMethod)) {
            throw new ApiException(400, "PAYMENT_METHOD", "Hình thức thanh toán chỉ hỗ trợ ONLINE hoặc COD.");
        }
        String psid = req.psid() != null ? req.psid() : "";
        // Đơn COD được xác nhận (trừ kho) ngay trong lần chốt này: khóa kho TRƯỚC khi khóa các biến thể, cùng thứ tự
        // với bán tại quầy / xác nhận đơn (khóa kho rồi mới tới biến thể), tránh hai bên chờ nhau (deadlock)
        if ("COD".equals(paymentMethod) && warehouse != null) warehouse.lock();
        // Hóa đơn đang soạn của khách đã giữ hàng (đơn nháp): bỏ nháp trước để phần giữ đó không bị tính là
        // "đang giữ cho đơn khác" khi kiểm tra tồn bên dưới. Chốt lỗi thì transaction quay lại, nháp vẫn còn.
        if (DRAFT_PSID.matcher(psid.trim()).matches()) {
            orders.lockDraft(FacebookOrderRepository.DRAFT_KEY + psid.trim()).ifPresent(orders::deleteDraft);
        }

        // Tên nhập vào phải là tên người: chỉ chữ cái (có dấu), khoảng trắng, dấu chấm / nháy / gạch nối, ít nhất 2 chữ.
        // Bỏ trống thì vẫn tự đặt "Khách Facebook (#…)" như cũ (màn hình POS không cho bỏ trống).
        if (!customerName.isBlank() && !isValidReceiverName(customerName)) {
            throw new ApiException(400, "CUSTOMER_NAME",
                    "Họ tên người nhận chỉ gồm chữ cái (ít nhất 2 chữ), không có số hay ký hiệu.");
        }
        if (customerName.isBlank()) {
            customerName = "Khách Facebook"
                    + (psid.length() > 6 ? " (#" + psid.substring(psid.length() - 6) + ")" : "");
        }
        if (customerName.length() > 100) {
            throw new ApiException(400, "CUSTOMER_NAME", "Họ tên người nhận tối đa 100 ký tự.");
        }

        // SĐT lưu thống nhất dạng 0xxxxxxxxx (trang tra cứu đơn so 4 số cuối với số này)
        String normalizedPhone = normalizeVnPhone(customerPhone);
        if (normalizedPhone == null) {
            throw new ApiException(400, "CUSTOMER_PHONE",
                    "Số điện thoại không hợp lệ. Cần 10 số di động, ví dụ 0912345678 hoặc +84 912 345 678.");
        }
        customerPhone = normalizedPhone;

        if (customerAddress.isBlank()) {
            throw new ApiException(400, "CUSTOMER_ADDRESS", "Vui lòng nhập địa chỉ giao hàng.");
        }
        // Toàn số / ký hiệu (vd "12", "...") thì không giao được: phải có chữ (tên đường, thôn/xóm, phường, tỉnh)
        if (customerAddress.codePoints().noneMatch(Character::isLetter)) {
            throw new ApiException(400, "CUSTOMER_ADDRESS",
                    "Địa chỉ giao hàng phải có số nhà, tên đường hoặc thôn/xóm.");
        }
        if (customerAddress.length() > 255) {
            throw new ApiException(400, "CUSTOMER_ADDRESS", "Địa chỉ giao hàng tối đa 255 ký tự.");
        }

        // Trước đây tìm tọa độ trên bản đồ để lưu vào orders.delivery_lat / delivery_lng. Schema v4 bỏ hai cột này
        // nên không gọi bản đồ lúc chốt đơn nữa (đỡ chậm); kiểm tra địa chỉ vẫn làm ở màn hình POS (checkAddress).

        List<FacebookOrderRequest.Item> rawList = req.items();
        if (rawList == null || rawList.isEmpty()) {
            throw new ApiException(400, "EMPTY_CART", "Đơn hàng phải có ít nhất 1 sản phẩm.");
        }

        long shippingFee = parseShippingFee(req.shippingFee());
        // Phí ship cộng vào tổng đơn (COD shipper thu cả ship, chuyển khoản khách chuyển cả ship); shop chịu ship thì 0
        if ("SHOP".equalsIgnoreCase(req.shippingPayer()) && shippingFee > 0) {
            throw new ApiException(400, "SHIPPING_FEE", "Shop chịu ship thì phí ship trên hóa đơn phải là 0 ₫.");
        }
        Integer requestedPromotionId = parsePositiveInt(req.promotionId(), "PROMOTION_ID",
                "Mã giảm giá không hợp lệ.");

        var quoter = pricing != null ? pricing.quoter() : null;
        BiFunction<Integer, BigDecimal, BigDecimal> salePrice =
                quoter != null ? (pid, p) -> quoter.apply(pid, p).price() : (pid, p) -> p;
        long itemsAmount = 0;
        List<Map<String, Object>> validItems = new ArrayList<>();
        Map<Integer, Integer> requestedQtyByDetail = new HashMap<>();

        for (FacebookOrderRequest.Item it : rawList) {
            // detailId / quantity sai kiểu (vd "abc") đã bị Jackson chặn khi đọc body (400); ở đây chỉ còn thiếu trường
            if (it == null || it.detailId() == null || it.quantity() == null) {
                throw new ApiException(400, "INVALID_ITEM", "Thông tin sản phẩm trong đơn không hợp lệ.");
            }
            int detailId = it.detailId();
            int quantity = it.quantity();
            if (quantity <= 0)
                continue;

            // Khóa dòng biến thể (FOR UPDATE) để hai đơn chốt cùng lúc không giữ quá số hàng có thể bán
            Map<String, Object> row = orders.lockVariant(detailId)
                    .orElseThrow(() -> new ApiException(400, "PRODUCT_NOT_FOUND",
                            "Không tìm thấy thông tin sản phẩm (ID: " + detailId + ")."));
            int productId = ((Number) row.get("product_id")).intValue();
            int stock = ((Number) row.get("stock_quantity")).intValue();
            String pName = String.valueOf(row.get("product_name"));
            String size = String.valueOf(row.get("size"));
            String color = String.valueOf(row.get("color"));
            if (row.get("price") == null) {
                throw new ApiException(400, "NO_PRICE",
                        "Sản phẩm \"" + pName + "\" (" + size + "/" + color + ") chưa có giá bán.");
            }
            BigDecimal basePrice = row.get("price") instanceof BigDecimal bd
                    ? bd
                    : new BigDecimal(String.valueOf(row.get("price")));
            long price = salePrice.apply(productId, basePrice).longValue();

            if (!"ACTIVE".equals(row.get("variant_status")) || !"ACTIVE".equals(row.get("product_status"))) {
                throw new ApiException(400, "PRODUCT_INACTIVE",
                        "Sản phẩm \"" + pName + "\" (" + size + "/" + color + ") đang ngừng bán.");
            }

            // Có thể bán = tồn − hàng đang giữ cho các đơn khác chưa xác nhận (cùng công thức màn hình Tồn kho)
            int sellable = Math.max(0, stock - orders.heldQuantity(detailId));

            // Cùng một biến thể ở nhiều dòng: cộng dồn rồi mới so với số có thể bán
            int totalRequestedForVariant = requestedQtyByDetail.merge(detailId, quantity, Integer::sum);
            if (totalRequestedForVariant > sellable) {
                throw new ApiException(400, "OUT_OF_STOCK",
                        "Sản phẩm \"" + pName + "\" (" + size + "/" + color + ") chỉ còn " + sellable
                                + " cái có thể bán" + (sellable < stock ? " (" + (stock - sellable) + " cái đang giữ cho đơn khác)" : "") + ".");
            }

            long lineTotal = price * quantity;
            itemsAmount += lineTotal;

            Map<String, Object> itemData = new HashMap<>(row);
            itemData.put("buyQuantity", quantity);
            itemData.put("unitPrice", price);
            validItems.add(itemData);
        }

        // Mọi dòng có số lượng <= 0 (đã bỏ qua) -> không tạo đơn rỗng 0đ
        if (validItems.isEmpty()) {
            throw new ApiException(400, "EMPTY_CART", "Đơn hàng phải có ít nhất 1 sản phẩm.");
        }

        Integer promotionId = null;
        String promotionName = null;
        long promotionDiscount = 0;
        if (requestedPromotionId != null) {
            if (promotionRepository == null) {
                throw new ApiException(500, "PROMO_UNAVAILABLE", "Dịch vụ khuyến mãi chưa sẵn sàng.");
            }
            Promotion promo = promotionRepository.lockById(requestedPromotionId)
                    .orElseThrow(() -> new ApiException(400, "PROMOTION_NOT_FOUND", "Mã giảm giá không tồn tại."));
            if (!promo.isOrderVoucher()) {
                throw new ApiException(400, "PROMOTION_INVALID",
                        "Giảm giá sản phẩm được áp dụng tự động, không cần chọn mã.");
            }
            LocalDateTime now = LocalDateTime.now();
            if (!"ACTIVE".equals(promo.status()) || now.isBefore(promo.startDate()) || !now.isBefore(promo.endDate())) {
                throw new ApiException(400, "PROMOTION_UNAVAILABLE", "Mã giảm giá hiện không khả dụng.");
            }
            if (promo.usageLimit() != null && promotionRepository.countUsage(promo.promotionId()) >= promo.usageLimit()) {
                throw new ApiException(400, "PROMOTION_LIMIT", "Mã giảm giá đã hết lượt sử dụng.");
            }
            BigDecimal itemsDec = BigDecimal.valueOf(itemsAmount);
            if (itemsDec.compareTo(promo.minOrderValue()) < 0) {
                throw new ApiException(400, "PROMOTION_MIN_ORDER",
                        "Đơn hàng chưa đạt giá trị tối thiểu để áp dụng mã giảm giá.");
            }
            promotionDiscount = promo.discountOf(itemsDec).longValue();
            promotionId = promo.promotionId();
            promotionName = promo.name();
        }

        // Giảm giá người bán tự nhập (cùng quy tắc với bán tại quầy), cộng chung vào orders.discount_amount
        long manualDiscount = req.manualDiscount() == null ? 0L : req.manualDiscount();
        if (manualDiscount < 0 || manualDiscount > itemsAmount - promotionDiscount) {
            throw new ApiException(400, "DISCOUNT", "Giảm giá phải từ 0 ₫ đến không quá tiền hàng.");
        }
        if ("FAMILY_MEMBER".equals(actor.role()) && manualDiscount * 100 > itemsAmount * FAMILY_DISCOUNT_PERCENT) {
            throw new ApiException(400, "DISCOUNT",
                    "Thành viên gia đình chỉ được giảm tối đa " + FAMILY_DISCOUNT_PERCENT + "% tổng tiền hàng.");
        }
        long discountAmount = promotionDiscount + manualDiscount;
        long totalAmount = Math.max(0L, itemsAmount - discountAmount) + shippingFee;
        // Mã đơn Facebook có tiền tố riêng cùng khuôn với ORD- (web), POS- / INV- (tại quầy):
        // FB-ngàyVN-6 ký tự, để nhìn mã là biết đơn từ kênh nào (trước đây là ORD-...-FBxxxx, lẫn với đơn web)
        String dateStr = LocalDate.now(java.time.ZoneId.of("Asia/Ho_Chi_Minh")).format(DateTimeFormatter.BASIC_ISO_DATE);
        String suffix = UUID.randomUUID().toString().replace("-", "").substring(0, 6).toUpperCase();
        String orderNumber = "FB-" + dateStr + "-" + suffix;

        String initialStatus = "PENDING_CONFIRMATION";

        int orderId = orders.insertOrder(new FacebookOrderRepository.NewOrder(
                actorId, orderNumber, initialStatus, paymentMethod,
                itemsAmount, promotionId, promotionName, discountAmount, shippingFee, totalAmount,
                customerName, customerPhone, customerAddress, psid));
        // Ai chịu phí ship (nhân viên chọn khi chốt): SHOP / CUSTOMER, mặc định khách trả. Không cộng vào tổng đơn.
        String shippingPayer = "SHOP".equalsIgnoreCase(req.shippingPayer()) ? "SHOP" : "CUSTOMER";
        orders.setShippingPayer(orderId, shippingPayer);
        if ("ONLINE".equals(paymentMethod)) orders.setPaymentDeadline(orderId, TRANSFER_HOLD_HOURS);

        for (Map<String, Object> line : validItems) {
            int detailId = ((Number) line.get("detail_id")).intValue();
            int qty = ((Number) line.get("buyQuantity")).intValue();
            long unitPrice = ((Number) line.get("unitPrice")).longValue();

            // KHÔNG trừ tồn kho khi chốt đơn: chỉ GIỮ hàng (reserved_quantity) cho đơn chờ xác nhận.
            // Owner xác nhận đơn (OrderService.changeStatus -> AWAITING_PICKUP) mới trừ kho + ghi thẻ kho
            // "Xuất bán", dùng đúng phần đã giữ này; hủy / từ chối / hết hạn thì trả lại phần giữ.
            orders.insertItem(orderId, detailId, line.get("product_name"), line.get("size"), line.get("color"),
                    qty, unitPrice);
        }

        log.info("==> Đã tạo đơn hàng Facebook #{} ({}) cho khách: {} - Tổng tiền: {}",
                orderId, orderNumber, customerName, totalAmount);

        if (orderService != null) orderService.notifyFacebookOrderCreated(actor, orderId, orderNumber);

        // COD: người bán vừa kiểm tra và chốt đơn với khách nên XÁC NHẬN LUÔN bằng đúng hàm xác nhận của module Order
        // (trừ kho theo phần đã giữ, ghi thẻ kho "Xuất bán", nhắn Messenger "đã xác nhận"), khỏi vào Quản lý đơn bấm lại.
        // Chuyển khoản (ONLINE) để "Chờ xác nhận" tới khi khách trả tiền: Facebook POS tự xác nhận khi thấy đã thanh toán.
        String resultStatus = initialStatus;
        if ("COD".equals(paymentMethod) && orderService != null) {
            orderService.changeStatus(actor, orderId, "AWAITING_PICKUP", null, null, null, null, null);
            resultStatus = "AWAITING_PICKUP";
        }

        // promotionName = null khi không áp mã (không đưa vào JSON)
        return new FacebookOrderResponse(orderId, orderNumber, itemsAmount, discountAmount, promotionName,
                shippingFee, shippingPayer, totalAmount, customerName, customerPhone, customerAddress,
                resultStatus, paymentMethod);
    }

    // ==========================================
    // HÓA ĐƠN ĐANG SOẠN: GIỮ HÀNG NGAY KHI THÊM MÓN
    // ==========================================

    /** Đơn chuyển khoản giữ hàng tối đa chừng này giờ chờ khách trả tiền. */
    public static final int TRANSFER_HOLD_HOURS = 12;

    /** Hóa đơn đang soạn không ai sửa quá 30 phút thì tự nhả hàng (FacebookDraftCleaner). */
    public static final int DRAFT_HOLD_MINUTES = 30;
    private static final java.util.regex.Pattern DRAFT_PSID = java.util.regex.Pattern.compile("[A-Za-z0-9_-]{1,64}");
    private static final int DRAFT_MAX_LINES = 50;
    private static final int DRAFT_MAX_QTY = 999;

    /**
     * Lưu hóa đơn đang soạn của một khách và GIỮ hàng cho nó (như hóa đơn chờ ở bán tại quầy): ghi lại toàn bộ
     * danh sách món, mỗi món giữ tối đa số còn bán (tồn − hàng đang giữ cho đơn khác). Danh sách rỗng = bỏ nháp.
     * Trả về: held (detailId -> số đã giữ được), available (detailId -> số tối đa hóa đơn này được có).
     */
    @Transactional
    public Map<String, Object> saveDraft(FacebookDraftRequest req) {
        requireSeller();
        String key = draftKey(req == null ? null : req.psid());
        int actorId = sessionAccess.current().id();

        // Gộp các dòng trùng biến thể; xếp theo detailId để mọi lần lưu khóa biến thể cùng thứ tự (tránh deadlock)
        Map<Integer, Integer> wanted = new TreeMap<>();
        if (req.items() != null) {
            for (FacebookOrderRequest.Item it : req.items()) {
                if (it == null || it.detailId() == null || it.quantity() == null || it.quantity() <= 0) continue;
                wanted.merge(it.detailId(), it.quantity(), Integer::sum);
            }
        }
        if (wanted.size() > DRAFT_MAX_LINES) {
            throw new ApiException(400, "DRAFT_TOO_LARGE", "Hóa đơn tối đa " + DRAFT_MAX_LINES + " món khác nhau.");
        }

        Optional<Integer> existing = orders.lockDraft(key);
        existing.ifPresent(orders::clearDraftItems);
        Map<String, Integer> held = new LinkedHashMap<>();
        Map<String, Integer> available = new LinkedHashMap<>();
        if (wanted.isEmpty()) {
            existing.ifPresent(orders::deleteDraft);
            return Map.of("held", held, "available", available);
        }

        int draftId;
        if (existing.isPresent()) {
            draftId = existing.get();
            orders.touchDraft(draftId);
        } else {
            String dateStr = LocalDate.now(ZoneId.of("Asia/Ho_Chi_Minh")).format(DateTimeFormatter.BASIC_ISO_DATE);
            String suffix = UUID.randomUUID().toString().replace("-", "").substring(0, 6).toUpperCase();
            try {
                draftId = orders.insertDraft(actorId, "FBD-" + dateStr + "-" + suffix, key);
            } catch (org.springframework.dao.DuplicateKeyException e) {
                // Hai lần lưu đầu tiên cho cùng khách chạy song song: lần sau gửi lại là được
                throw new ApiException(409, "DRAFT_BUSY", "Hóa đơn đang được cập nhật, vui lòng thử lại.");
            }
        }

        // Thông tin đang gõ (chỉ lưu nháp, chốt đơn mới kiểm tra hợp lệ)
        String draftPayment = req.paymentMethod() != null && "COD".equalsIgnoreCase(req.paymentMethod().trim()) ? "COD" : "ONLINE";
        long draftFee = req.shippingFee() == null ? 0L : Math.max(0L, Math.min(req.shippingFee(), 10_000_000L));
        Integer draftPromotion = req.promotionId() != null && req.promotionId() > 0 ? req.promotionId() : null;
        orders.updateDraftInfo(draftId, blankToNull(req.customerName()), blankToNull(req.customerPhone()),
                blankToNull(req.customerAddress()), draftPayment, draftPromotion, draftFee);

        var quoter = pricing != null ? pricing.quoter() : null;
        int lines = 0;
        for (Map.Entry<Integer, Integer> e : wanted.entrySet()) {
            int detailId = e.getKey();
            int qty = Math.min(e.getValue(), DRAFT_MAX_QTY);
            Map<String, Object> row = orders.lockVariant(detailId).orElse(null);
            boolean sellableVariant = row != null && row.get("price") != null
                    && "ACTIVE".equals(row.get("variant_status")) && "ACTIVE".equals(row.get("product_status"));
            int sellable = 0;
            if (sellableVariant) {
                int stock = ((Number) row.get("stock_quantity")).intValue();
                // Phần giữ cũ của chính nháp này đã bỏ ở trên, nên heldQuantity chỉ còn hàng giữ cho đơn khác
                sellable = Math.max(0, stock - orders.heldQuantity(detailId));
            }
            int hold = Math.min(qty, sellable);
            if (hold > 0) {
                int productId = ((Number) row.get("product_id")).intValue();
                BigDecimal basePrice = row.get("price") instanceof BigDecimal bd
                        ? bd : new BigDecimal(String.valueOf(row.get("price")));
                long price = quoter != null ? quoter.apply(productId, basePrice).price().longValue() : basePrice.longValue();
                orders.insertItem(draftId, detailId, row.get("product_name"), row.get("size"), row.get("color"), hold, price);
                lines++;
            }
            held.put(String.valueOf(detailId), hold);
            available.put(String.valueOf(detailId), sellable);
        }
        // Không giữ được món nào (hết hàng cả) thì không để lại nháp rỗng
        if (lines == 0) orders.deleteDraft(draftId);
        return Map.of("held", held, "available", available);
    }

    /**
     * Hóa đơn đang soạn của khách (để mở lại sau khi tải lại trang) và số tối đa hóa đơn này được có của các món
     * {@code detailIds} (tồn − hàng giữ cho đơn khác, đã cộng lại phần chính nháp này đang giữ). Không gia hạn giữ.
     */
    @Transactional(readOnly = true)
    public Map<String, Object> getDraft(String psid, List<Integer> detailIds) {
        requireSeller();
        String key = draftKey(psid);
        List<Map<String, Object>> items = orders.draftItems(key);
        Map<Integer, Integer> own = new HashMap<>();
        for (Map<String, Object> it : items) {
            own.merge(((Number) it.get("detail_id")).intValue(), ((Number) it.get("quantity")).intValue(), Integer::sum);
        }
        Set<Integer> ids = new TreeSet<>(own.keySet());
        if (detailIds != null) detailIds.stream().filter(Objects::nonNull).limit(DRAFT_MAX_LINES).forEach(ids::add);

        Map<String, Integer> available = new LinkedHashMap<>();
        for (int detailId : ids) {
            Optional<Integer> stock = orders.stockOf(detailId);
            if (stock.isEmpty()) continue;
            int mine = own.getOrDefault(detailId, 0);
            available.put(String.valueOf(detailId), Math.max(0, stock.get() - orders.heldQuantity(detailId) + mine));
        }
        // Thông tin đang soạn đã lưu (người nhận, cách trả tiền, mã giảm giá, phí ship); {} nếu chưa có nháp
        Map<String, Object> info = new LinkedHashMap<>();
        orders.draftInfo(key).ifPresent(row -> {
            info.put("customerName", row.get("delivery_name"));
            info.put("customerPhone", row.get("delivery_phone"));
            info.put("customerAddress", row.get("delivery_address"));
            info.put("paymentMethod", row.get("payment_method"));
            info.put("promotionId", row.get("promotion_id"));
            info.put("shippingFee", row.get("shipping_fee"));
        });
        return Map.of("items", items, "available", available, "info", info);
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }

    /**
     * Tên / SĐT / địa chỉ giao hàng của đơn Facebook gần nhất của khách (rỗng nếu chưa từng mua), để Facebook POS
     * tự điền khi chọn khách. Khóa: orderNumber, name, phone, address.
     */
    @Transactional(readOnly = true)
    public Map<String, Object> getLastDelivery(String psid) {
        requireSeller();
        String key = draftKey(psid); // dùng chung bước kiểm tra psid hợp lệ
        return orders.lastDelivery(key.substring(FacebookOrderRepository.DRAFT_KEY.length()))
                .<Map<String, Object>>map(row -> {
                    Map<String, Object> out = new LinkedHashMap<>();
                    out.put("orderNumber", row.get("order_number"));
                    out.put("name", row.get("delivery_name"));
                    out.put("phone", row.get("delivery_phone"));
                    out.put("address", row.get("delivery_address"));
                    return out;
                })
                .orElseGet(Map::of);
    }

    /** Chỉ người bán (OWNER / FAMILY_MEMBER) đã đăng nhập được giữ hàng cho khách Facebook. */
    private void requireSeller() {
        if (orders == null) {
            throw new ApiException(500, "DB_ERROR", "Dịch vụ cơ sở dữ liệu chưa sẵn sàng.");
        }
        if (sessionAccess == null) {
            throw new ApiException(401, "UNAUTHENTICATED", "Vui lòng đăng nhập.");
        }
        Account actor = sessionAccess.current();
        if (!"OWNER".equals(actor.role()) && !"FAMILY_MEMBER".equals(actor.role())) {
            throw new ApiException(403, "FORBIDDEN", "Chỉ OWNER hoặc FAMILY_MEMBER được soạn đơn Facebook.");
        }
    }

    private static String draftKey(String psid) {
        String p = psid == null ? "" : psid.trim();
        if (!DRAFT_PSID.matcher(p).matches()) {
            throw new ApiException(400, "PSID", "Chưa chọn khách Facebook hợp lệ.");
        }
        return FacebookOrderRepository.DRAFT_KEY + p;
    }

    // Phí ship: thiếu thì 0; giá trị không phải số đã bị Jackson chặn khi đọc body
    private static long parseShippingFee(Long fee) {
        if (fee == null) return 0L;
        if (fee < 0 || fee > 10_000_000L) {
            throw new ApiException(400, "SHIPPING_FEE", "Phí vận chuyển phải từ 0 đến 10.000.000 ₫.");
        }
        return fee;
    }

    private static Integer parsePositiveInt(Integer val, String code, String msg) {
        if (val == null) return null;
        if (val <= 0) throw new ApiException(400, code, msg);
        return val;
    }

    /** Tự động nhắn tin Messenger cho khách khi trạng thái đơn Facebook thay đổi (chạy sau commit, best-effort). */
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onFacebookOrderStatusChanged(OrderService.FacebookOrderStatusEvent event) {
        if (event == null || event.psid() == null || event.psid().isBlank()) return;
        CompletableFuture.runAsync(() -> {
            try {
                String message = buildOrderStatusMessage(event);
                if (message == null) return;
                Map<String, Object> res = sendMessageToCustomerWithDetails(event.psid(), message);
                // Quá 24 giờ kể từ tin cuối của khách (đơn giao / hủy / hoàn tiền thường sau vài ngày): Meta chặn tin thường
                // -> gửi lại kèm nhãn POST_PURCHASE_UPDATE (nhãn dành cho cập nhật sau mua hàng, không dùng để chào hàng)
                if (!Boolean.TRUE.equals(res.get("success")) && String.valueOf(res.get("error")).contains("24h")) {
                    res = sendMessageToCustomerWithDetails(event.psid(), message, "POST_PURCHASE_UPDATE");
                }
                if (!Boolean.TRUE.equals(res.get("success"))) {
                    log.warn("Không gửi được tin nhắn trạng thái {} cho đơn {} (PSID={}): {}",
                            event.targetStatus(), event.orderNumber(), event.psid(), res.get("error"));
                }
            } catch (Exception ex) {
                log.warn("Lỗi gửi tin nhắn Messenger cho đơn {}: {}", event.orderNumber(), ex.getMessage());
            }
        });
    }

    /**
     * Nhắn Messenger cho khách đơn Facebook khi phiếu trả hàng đổi trạng thái (chạy sau commit, chạy ngầm, lỗi chỉ ghi log:
     * gửi tin không được thì không làm hỏng việc duyệt / từ chối / hoàn tiền). Thử gửi thường trước; nếu quá 24 giờ kể từ
     * tin cuối của khách (lỗi 2018278) thì gửi lại kèm nhãn POST_PURCHASE_UPDATE. Vẫn không được thì nhân viên nhắn tay.
     */
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onFacebookReturnStatusChanged(com.thors.module.returns.service.ReturnService.FacebookReturnStatusEvent event) {
        if (event == null || event.psid() == null || event.psid().isBlank()) return;
        CompletableFuture.runAsync(() -> {
            try {
                String message = buildReturnStatusMessage(event);
                if (message == null) return;
                Map<String, Object> res = sendMessageToCustomerWithDetails(event.psid(), message);
                if (!Boolean.TRUE.equals(res.get("success")) && String.valueOf(res.get("error")).contains("24h")) {
                    res = sendMessageToCustomerWithDetails(event.psid(), message, "POST_PURCHASE_UPDATE");
                }
                if (!Boolean.TRUE.equals(res.get("success"))) {
                    log.warn("Không nhắn được Messenger cho phiếu trả hàng #{} ({}) đơn {}: {}",
                            event.returnRequestId(), event.status(), event.orderNumber(), res.get("error"));
                }
            } catch (Exception ex) {
                log.warn("Lỗi nhắn Messenger cho phiếu trả hàng #{}: {}", event.returnRequestId(), ex.getMessage());
            }
        });
    }

    String buildReturnStatusMessage(com.thors.module.returns.service.ReturnService.FacebookReturnStatusEvent e) {
        String base = settings != null && settings.frontendUrl() != null && !settings.frontendUrl().isBlank()
                ? settings.frontendUrl().replaceAll("/+$", "")
                : "http://localhost:3000";
        String trackingUrl = base + "/tracking/" + URLEncoder.encode(e.orderNumber(), StandardCharsets.UTF_8);
        String order = "đơn " + e.orderNumber();
        return switch (e.status()) {
            case "APPROVED" -> "✅ Shop đã duyệt yêu cầu trả hàng " + order + ".\n"
                    + "Nhân viên sẽ nhắn bạn ngay tại đây cách gửi hàng trả và phí vận chuyển.\n"
                    + "🔍 Theo dõi: " + trackingUrl;
            case "REJECTED" -> "❌ Yêu cầu trả hàng " + order + " chưa được chấp nhận.\n"
                    + (e.reason() != null && !e.reason().isBlank() ? "Lý do: " + e.reason() + "\n" : "")
                    + "Bạn cần hỗ trợ thêm cứ nhắn shop nhé!\n"
                    + "🔍 Chi tiết: " + trackingUrl;
            case "RECEIVED" -> "📦 Shop đã nhận được hàng trả của " + order + " và đang kiểm tra để hoàn tiền cho bạn.\n"
                    + "🔍 Theo dõi: " + trackingUrl;
            case "COMPLETED" -> {
                String money = e.refundAmount() != null && e.refundAmount().signum() > 0
                        ? NumberFormat.getInstance(Locale.forLanguageTag("vi-VN")).format(e.refundAmount()) + " ₫"
                        : null;
                yield "💰 Shop đã hoàn tất trả hàng " + order
                        + (money != null ? " và chuyển khoản hoàn " + money + " vào tài khoản của bạn" : "") + ".\n"
                        + "Cảm ơn bạn đã mua sắm tại THORS!\n"
                        + "🔍 Chi tiết: " + trackingUrl;
            }
            default -> null;
        };
    }

    String buildOrderStatusMessage(OrderService.FacebookOrderStatusEvent e) {
        String base = settings != null && settings.frontendUrl() != null && !settings.frontendUrl().isBlank()
                ? settings.frontendUrl().replaceAll("/+$", "")
                : "http://localhost:3000";
        String trackingUrl = base + "/tracking/" + URLEncoder.encode(e.orderNumber(), StandardCharsets.UTF_8);
        String moneyText = NumberFormat.getInstance(Locale.forLanguageTag("vi-VN")).format(e.totalAmount()) + " ₫";

        return switch (e.targetStatus()) {
            case "AWAITING_PICKUP" ->
                "✅ Đơn hàng " + e.orderNumber()
                        + " đã được shop xác nhận và đang chuẩn bị hàng để giao đến bạn.\n"
                        + "🔍 Theo dõi đơn tại: " + trackingUrl;
            case "REJECTED" ->
                "❌ Đơn hàng " + e.orderNumber() + " đã bị từ chối.\n"
                        + reasonLine(e) + refundLine(e, moneyText)
                        + "🔍 Chi tiết đơn: " + trackingUrl;
            // Hủy sau khi giao không thành công / GHN hủy vận đơn: báo lý do + hoàn tiền (nếu đã chuyển khoản) như khi từ chối
            case "CANCELLED" ->
                "❌ Đơn hàng " + e.orderNumber() + " đã bị hủy.\n"
                        + reasonLine(e) + refundLine(e, moneyText)
                        + "🔍 Chi tiết đơn: " + trackingUrl;
            // Đơn chuyển khoản quá hạn giữ đơn mà chưa thanh toán: hệ thống tự hủy, hàng đã nhả lại kho
            case "EXPIRED" ->
                "⏰ Đơn hàng " + e.orderNumber()
                        + " đã hết hạn vì chưa nhận được thanh toán, shop đã hủy đơn.\n"
                        + "Nếu bạn vẫn muốn mua, nhắn shop để lên lại đơn nhé!";
            case "DELIVERY_FAILED" ->
                "⚠️ Shop chưa giao được đơn hàng " + e.orderNumber() + ".\n"
                        + reasonLine(e)
                        + "Shop sẽ liên hệ với bạn để hẹn giao lại. Bạn cần đổi thời gian / địa chỉ nhận thì nhắn shop ngay tại đây nhé!\n"
                        + "🔍 Theo dõi đơn tại: " + trackingUrl;
            case "REDELIVERING" ->
                "🚚 Đơn hàng " + e.orderNumber() + " đang được giao lại đến bạn.\n"
                        + "🔍 Theo dõi hành trình tại: " + trackingUrl;
            case "SHIPPING" -> {
                String via = "GHN".equals(e.carrier())
                        ? "đã được bàn giao cho Giao Hàng Nhanh (GHN)"
                        : "đang trên đường giao đến bạn";
                yield "🚚 Đơn hàng " + e.orderNumber() + " " + via + ".\n"
                        + "🔍 Theo dõi hành trình tại: " + trackingUrl;
            }
            case "DELIVERED" ->
                "📦 Đơn hàng " + e.orderNumber()
                        + " đã giao thành công! Cảm ơn bạn đã mua sắm tại THORS ❤️\n"
                        + "🔍 Xem chi tiết đơn tại: " + trackingUrl;
            case "REFUNDED" ->
                "💸 Shop đã chuyển khoản hoàn " + moneyText + " cho đơn hàng " + e.orderNumber()
                        + " rồi nhé! Bạn kiểm tra tài khoản giúp shop ạ.\n"
                        + "🔍 Chi tiết đơn: " + trackingUrl;
            default -> null;
        };
    }

    /** Dòng "Lý do: ..." của tin trạng thái đơn (không có lý do thì bỏ trống). */
    private static String reasonLine(OrderService.FacebookOrderStatusEvent e) {
        return (e.reason() != null && !e.reason().isBlank()) ? "Lý do: " + e.reason() + "\n" : "";
    }

    /** Dòng hoàn tiền khi đơn bị từ chối / hủy: đã chuyển khoản thì báo hoàn (hoặc xin STK), chưa thì xin lỗi. */
    private static String refundLine(OrderService.FacebookOrderStatusEvent e, String moneyText) {
        if (!e.refundPending())
            return "Xin lỗi bạn vì sự bất tiện này. Nếu cần đổi sang mẫu khác, bạn nhắn shop hỗ trợ nhé!\n";
        return e.refundAccountKnown()
                ? "💰 Cửa hàng sẽ hoàn lại " + moneyText + " vào tài khoản ngân hàng của bạn trong thời gian sớm nhất.\n"
                : "💰 Đơn đã thanh toán " + moneyText
                        + ". Bạn mở link chi tiết đơn bên dưới (nhập 4 số cuối SĐT người nhận) để khai tài khoản nhận hoàn,"
                        + " hoặc nhắn shop Tên ngân hàng + Số tài khoản + Tên chủ TK ngay tại đây để shop chuyển khoản hoàn tiền nhé!\n";
    }
}
