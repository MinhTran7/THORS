package com.thors.module.order.client;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import java.time.Duration;
import java.util.Locale;
import java.util.Map;
import java.util.OptionalDouble;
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
 * Quãng đường đi thật (theo đường xá, xe chạy) giữa hai tọa độ, dùng OSRM trên dữ liệu OpenStreetMap: miễn phí,
 * không cần key. Mặc định gọi máy chủ công cộng router.project-osrm.org (đổi bằng thors.shipping.router-url).
 *
 * <p>Nhớ kết quả theo tọa độ làm tròn ~10 m nên khách kéo ghim qua lại không gọi lại nhiều lần.
 */
@Component
public class OsrmRouter {
    private static final Logger log = LoggerFactory.getLogger(OsrmRouter.class);

    private final RestTemplate http;
    private final ObjectMapper json = new ObjectMapper();
    private final String baseUrl;
    private final String userAgent;
    private final Map<String, Double> cache = new ConcurrentHashMap<>();

    public OsrmRouter(
            RestTemplateBuilder builder,
            @Value("${thors.shipping.router-url:https://router.project-osrm.org}") String baseUrl,
            @Value("${thors.shipping.geocoder-user-agent:shop-checkout/1.0}") String userAgent) {
        this.http = builder.setConnectTimeout(Duration.ofSeconds(3)).setReadTimeout(Duration.ofSeconds(5)).build();
        this.baseUrl = baseUrl.replaceAll("/+$", "");
        this.userAgent = userAgent;
    }

    /** Quãng đường đi (km); rỗng nếu không tìm được đường hoặc không gọi được OSRM (không ném lỗi). */
    public OptionalDouble drivingKm(double fromLat, double fromLng, double toLat, double toLng) {
        String key = String.format(Locale.ROOT, "%.4f,%.4f;%.4f,%.4f", fromLat, fromLng, toLat, toLng);
        Double cached = cache.get(key);
        if (cached != null) return OptionalDouble.of(cached);

        // OSRM nhận tọa độ theo thứ tự kinh độ,vĩ độ
        URI uri = URI.create(String.format(Locale.ROOT, "%s/route/v1/driving/%.6f,%.6f;%.6f,%.6f?overview=false",
                baseUrl, fromLng, fromLat, toLng, toLat));
        try {
            HttpHeaders headers = new HttpHeaders();
            headers.set(HttpHeaders.USER_AGENT, userAgent);
            String raw = http.exchange(uri, HttpMethod.GET, new HttpEntity<>(headers), String.class).getBody();
            JsonNode root = json.readTree(raw == null ? "{}" : raw);
            JsonNode route = root.path("routes").path(0);
            if (!"Ok".equals(root.path("code").asText()) || !route.has("distance")) {
                log.warn("OSRM không tìm được đường tới {}: {}", key, root.path("code").asText());
                return OptionalDouble.empty();
            }
            double km = route.path("distance").asDouble() / 1000.0;
            if (cache.size() > 20_000) cache.clear();
            cache.put(key, km);
            return OptionalDouble.of(km);
        } catch (Exception e) {
            log.warn("Không gọi được OSRM {}: {}", key, e.getMessage());
            return OptionalDouble.empty();
        }
    }
}
