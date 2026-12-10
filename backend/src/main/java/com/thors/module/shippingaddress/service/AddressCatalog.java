package com.thors.module.shippingaddress.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

@Service
public class AddressCatalog {

    private static final Logger log = LoggerFactory.getLogger(AddressCatalog.class);
    private static final String BASE = "https://provinces.open-api.vn/api/v2/p/";
    private static final Duration TIMEOUT = Duration.ofSeconds(4);
    private static final Duration KEEP = Duration.ofHours(24);
    private static final ObjectMapper JSON = new ObjectMapper();

    public record Province(String name, Map<String, String> wards, Instant loadedAt) {
    }

    public sealed interface Result {
    }

    public record Found(Province province) implements Result {
    }

    public record NotFound() implements Result {
    }

    public record Unavailable() implements Result {
    }

    private final HttpClient http = HttpClient.newBuilder().connectTimeout(TIMEOUT).build();
    private final Map<String, Province> cache = new ConcurrentHashMap<>();

    // Thông tin một tỉnh và các phường của nó (nhớ tạm 24 giờ); lỗi mạng thì dùng bản đã nhớ nếu có
    public Result province(String code) {
        Province cached = cache.get(code);
        if (cached != null && cached.loadedAt().plus(KEEP).isAfter(Instant.now())) {
            return new Found(cached);
        }
        try {
            HttpRequest request = HttpRequest.newBuilder(URI.create(BASE + code + "?depth=2")).timeout(TIMEOUT).GET().build();
            HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() == 404) {
                return new NotFound();
            }
            if (response.statusCode() != 200) {
                log.warn("Danh mục địa chỉ trả về mã {}", response.statusCode());
                return fallback(cached);
            }
            JsonNode body = JSON.readTree(response.body());
            Map<String, String> wards = new HashMap<>();
            body.path("wards").forEach(w -> wards.put(w.path("code").asText(), w.path("name").asText()));
            Province province = new Province(body.path("name").asText(), wards, Instant.now());
            cache.put(code, province);
            return new Found(province);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return fallback(cached);
        } catch (Exception ex) {
            log.warn("Không kết nối được danh mục địa chỉ: {}", ex.toString());
            return fallback(cached);
        }
    }

    // Khi không gọi được API: dùng bản đã nhớ, không có thì báo không kiểm tra được
    private static Result fallback(Province cached) {
        return cached == null ? new Unavailable() : new Found(cached);
    }
}
