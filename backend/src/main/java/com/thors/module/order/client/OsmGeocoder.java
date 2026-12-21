package com.thors.module.order.client;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.time.Duration;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.web.client.RestTemplateBuilder;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestTemplate;

/**
 * Tìm vị trí chính xác của địa chỉ giao bằng OpenStreetMap Nominatim (miễn phí, không cần key) để tính quãng
 * đường từ cửa hàng. Chỉ nhận khi chắc chắn; không chắc thì rỗng (đơn không được miễn phí ship).
 *
 * <p>Nominatim cho tối đa 1 yêu cầu/giây và yêu cầu nhớ kết quả: mỗi địa chỉ chỉ hỏi một lần (giữ trong bộ
 * nhớ), các lần hỏi cách nhau ít nhất 1 giây.
 */
@Component
public class OsmGeocoder {
    private static final Logger log = LoggerFactory.getLogger(OsmGeocoder.class);
    /** Khoảng cách tối thiểu giữa hai lần hỏi Nominatim (luật sử dụng: tối đa 1 lần / giây). */
    private static final long MIN_INTERVAL_MILLIS = 1_100;
    /** Một độ vĩ tuyến dài khoảng 111 km, dùng đổi bán kính km sang độ. */
    private static final double KM_PER_DEG_LAT = 111.0;
    /** Nới thêm khung tìm (km) cho chắc chắn không bỏ sót địa điểm sát mép. */
    private static final double BOX_MARGIN_KM = 1.0;
    /**
     * place_rank của Nominatim: 30 = tòa nhà / số nhà / địa điểm (trường, chợ...), 26-27 = con đường. Đường
     * dài vài km và hay khớp nhầm đường khác nên không dùng; chỉ nhận từ mức địa điểm cụ thể.
     */
    private static final int MIN_PLACE_RANK = 28;

    /** Tọa độ: vĩ độ, kinh độ. */
    public record Point(double lat, double lng) {}

    private final RestTemplate http;
    private final ObjectMapper json = new ObjectMapper();
    private final String baseUrl;
    private final String userAgent;
    /** Kết quả theo câu hỏi; Optional.empty() = đã hỏi nhưng không tìm thấy (hoặc không đủ chắc). */
    private final Map<String, Optional<Point>> cache = new ConcurrentHashMap<>();
    private long lastCallAt;

    public OsmGeocoder(
            RestTemplateBuilder builder,
            @Value("${thors.shipping.geocoder-url:https://nominatim.openstreetmap.org}") String baseUrl,
            @Value("${thors.shipping.geocoder-user-agent:shop-checkout/1.0}") String userAgent) {
        this.http = builder.setConnectTimeout(Duration.ofSeconds(3)).setReadTimeout(Duration.ofSeconds(5)).build();
        this.baseUrl = baseUrl.replaceAll("/+$", "");
        this.userAgent = userAgent;
    }

    /**
     * Vị trí chính xác của phần chi tiết địa chỉ ("THCS Cao Viên", "Chợ Bình Minh"...) trong Phường/Xã của khách,
     * chỉ tìm trong khung quanh {@code center} bán kính (đường thẳng) {@code radiusKm}. Chỉ một lần hỏi Nominatim.
     *
     * <p>Chỉ nhận khi kết quả là địa điểm cụ thể (không phải con đường hay vùng) và địa chỉ của kết quả có đúng
     * tên Phường/Xã. Không chắc, hoặc địa chỉ nằm ngoài khung, thì rỗng.
     */
    public Optional<Point> locateNear(String addressDetail, String wardName, Point center, double radiusKm) {
        String detail = trim(addressDetail);
        if (detail.length() < 3 || center == null || blank(wardName)) return Optional.empty();
        // Khung chữ nhật quanh cửa hàng; càng xa xích đạo một độ kinh tuyến càng ngắn nên phải chia cho cos(vĩ độ)
        double km = radiusKm + BOX_MARGIN_KM;
        double dLat = km / KM_PER_DEG_LAT;
        double dLng = km / (KM_PER_DEG_LAT * Math.cos(Math.toRadians(center.lat())));
        String viewbox = String.format(Locale.ROOT, "%.5f,%.5f,%.5f,%.5f",
                center.lng() - dLng, center.lat() + dLat, center.lng() + dLng, center.lat() - dLat);
        String wardKey = norm(wardName);
        return cached("place|" + detail + "|" + wardName + "|" + viewbox, () -> first(detail, viewbox)
                .filter(n -> n.path("place_rank").asInt(0) >= MIN_PLACE_RANK)
                .filter(n -> norm(n.path("display_name").asText("")).contains(wardKey))
                .map(OsmGeocoder::point));
    }

    /**
     * Điểm giữa của Phường/Xã (ranh giới hành chính trên bản đồ), dùng khi không tìm được vị trí chính xác của
     * địa chỉ: vùng quanh cửa hàng bản đồ ghi rất ít địa điểm (cả "Bách Hóa Xanh" nơi đặt cửa hàng cũng không có),
     * nên trước đây địa chỉ sát cửa hàng vẫn bị tính phí. Chỉ nhận kết quả là ranh giới hành chính có đúng tên
     * Phường/Xã và Tỉnh/Thành; không chắc thì rỗng.
     */
    public Optional<Point> locateWard(String wardName, String provinceName) {
        if (blank(wardName) || blank(provinceName)) return Optional.empty();
        String wardKey = norm(wardName);
        String provinceKey = norm(provinceName).replaceFirst("^(thanh pho|tinh) ", "");
        return cached("ward|" + wardName + "|" + provinceName, () -> first(wardName.trim() + ", " + provinceName.trim(), null)
                .filter(n -> "boundary".equals(n.path("category").asText()) && "administrative".equals(n.path("type").asText()))
                .filter(n -> {
                    String shown = norm(n.path("display_name").asText(""));
                    return shown.startsWith(wardKey) && shown.contains(provinceKey);
                })
                .map(OsmGeocoder::point));
    }

    /** Trả kết quả đã nhớ, chưa có thì hỏi rồi nhớ lại (nhớ cả kết quả "không tìm thấy"). */
    private Optional<Point> cached(String key, java.util.function.Supplier<Optional<Point>> lookup) {
        String k = key.toLowerCase(Locale.ROOT).replaceAll("\\s+", " ");
        Optional<Point> hit = cache.get(k);
        if (hit != null) return hit;
        Optional<Point> found;
        try {
            found = lookup.get();
        } catch (RuntimeException e) {
            // Lỗi mạng: không nhớ lại, lần sau hỏi lại
            log.warn("Không tìm được tọa độ '{}': {}", key, e.getMessage());
            return Optional.empty();
        }
        if (cache.size() > 20_000) cache.clear();
        cache.put(k, found);
        return found;
    }

    /** Kết quả đầu tiên của Nominatim, chỉ tìm trong khung viewbox (null = tìm toàn quốc). */
    private synchronized Optional<JsonNode> first(String query, String viewbox) {
        long wait = lastCallAt + MIN_INTERVAL_MILLIS - System.currentTimeMillis();
        if (wait > 0) {
            try {
                Thread.sleep(wait);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return Optional.empty();
            }
        }
        lastCallAt = System.currentTimeMillis();

        String url = baseUrl + "/search?format=jsonv2&limit=1&countrycodes=vn&q="
                + URLEncoder.encode(query, StandardCharsets.UTF_8)
                + (viewbox == null ? "" : "&bounded=1&viewbox=" + viewbox);
        HttpHeaders headers = new HttpHeaders();
        headers.set(HttpHeaders.USER_AGENT, userAgent);
        headers.set(HttpHeaders.ACCEPT_LANGUAGE, "vi");
        String raw = http.exchange(URI.create(url), HttpMethod.GET, new HttpEntity<>(headers), String.class).getBody();
        try {
            JsonNode arr = json.readTree(raw == null ? "[]" : raw);
            return arr.isArray() && !arr.isEmpty() ? Optional.of(arr.get(0)) : Optional.empty();
        } catch (Exception e) {
            throw new IllegalStateException("Nominatim trả dữ liệu không đọc được", e);
        }
    }

    private static Point point(JsonNode n) {
        return new Point(n.path("lat").asDouble(), n.path("lon").asDouble());
    }

    /** Chữ thường, bỏ dấu, gộp khoảng trắng: "Xã Bình Minh" -> "xa binh minh". */
    static String norm(String s) {
        String noMarks = Normalizer.normalize(s == null ? "" : s, Normalizer.Form.NFD)
                .replaceAll("\\p{M}", "").replace('đ', 'd').replace('Đ', 'D');
        return noMarks.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", " ").trim();
    }

    private static String trim(String s) {
        return s == null ? "" : s.trim();
    }

    private static boolean blank(String s) {
        return s == null || s.isBlank();
    }
}
