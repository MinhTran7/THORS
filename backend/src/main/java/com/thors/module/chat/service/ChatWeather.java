package com.thors.module.chat.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import org.springframework.stereotype.Component;

/**
 * Thời tiết hiện tại và dự báo 7 ngày ở các thành phố Việt Nam cho trợ lý AI, lấy từ Open-Meteo (miễn phí cho mục đích
 * phi thương mại, không cần API key). Chỉ gửi đi tên thành phố, không gửi thông tin nào của khách.
 */
@Component
public class ChatWeather {
    private static final String GEOCODING = "https://geocoding-api.open-meteo.com/v1/search?count=10&language=vi&countryCode=VN&name=";
    private static final String FORECAST = "https://api.open-meteo.com/v1/forecast?latitude=%s&longitude=%s"
            + "&current=temperature_2m,apparent_temperature,relative_humidity_2m,weather_code"
            + "&daily=weather_code,temperature_2m_max,temperature_2m_min,precipitation_probability_max"
            + "&timezone=Asia%%2FHo_Chi_Minh&forecast_days=7";
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("EEEE dd/MM/yyyy", Locale.forLanguageTag("vi-VN"));

    private final ObjectMapper json = new ObjectMapper();
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();

    /** Thời tiết ở city; không biết thành phố này thì trả error. Không gọi được dịch vụ thì ném RuntimeException. */
    public ObjectNode weather(String city) {
        JsonNode place = city == null || city.isBlank() ? null : biggest(get(GEOCODING + URLEncoder.encode(city.trim(), StandardCharsets.UTF_8)));
        if (place == null)
            return json.createObjectNode().put("error", "Không tìm thấy thành phố này. Hãy dùng tên thành phố lớn gần nhất, ví dụ Hà Nội, Vinh.");
        JsonNode data = get(FORECAST.formatted(place.get("latitude").asText(), place.get("longitude").asText()));
        return summary(place.path("name").asText(), data);
    }

    /** Nơi đông dân nhất trong kết quả; bỏ nơi không có số dân vì tên làng xã hay trùng (Thạch Thất ra Lâm Đồng). */
    static JsonNode biggest(JsonNode search) {
        JsonNode best = null;
        for (JsonNode r : search.path("results"))
            if (r.path("population").asLong() > (best == null ? 0 : best.path("population").asLong())) best = r;
        return best;
    }

    /** Rút gọn dữ liệu Open-Meteo thành thời tiết hiện tại và dự báo từng ngày cho mô hình đọc. */
    ObjectNode summary(String name, JsonNode data) {
        ObjectNode out = json.createObjectNode().put("city", name);
        JsonNode now = data.path("current");
        out.putObject("now")
                .put("weather", describe(now.path("weather_code").asInt(-1)))
                .put("temperature_c", Math.round(now.path("temperature_2m").asDouble()))
                .put("feels_like_c", Math.round(now.path("apparent_temperature").asDouble()))
                .put("humidity_percent", now.path("relative_humidity_2m").asInt());
        JsonNode daily = data.path("daily");
        ArrayNode days = out.putArray("forecast");
        for (int i = 0; i < daily.path("time").size(); i++)
            days.addObject()
                    .put("date", LocalDate.parse(daily.path("time").get(i).asText()).format(DAY))
                    .put("weather", describe(daily.path("weather_code").path(i).asInt(-1)))
                    .put("min_c", Math.round(daily.path("temperature_2m_min").path(i).asDouble()))
                    .put("max_c", Math.round(daily.path("temperature_2m_max").path(i).asDouble()))
                    .put("rain_chance_percent", daily.path("precipitation_probability_max").path(i).asInt());
        return out;
    }

    /** Mã thời tiết WMO -> chữ. */
    static String describe(int code) {
        return switch (code) {
            case 0 -> "Trời quang";
            case 1, 2 -> "Ít mây";
            case 3 -> "Nhiều mây";
            case 45, 48 -> "Sương mù";
            case 51, 53, 55, 56, 57 -> "Mưa phùn";
            case 61, 80 -> "Mưa nhỏ";
            case 63, 66, 81 -> "Mưa vừa";
            case 65, 67, 82 -> "Mưa to";
            case 71, 73, 75, 77, 85, 86 -> "Tuyết";
            case 95, 96, 99 -> "Mưa dông";
            default -> "Không rõ";
        };
    }

    /** Gọi Open-Meteo và đọc JSON; lỗi thì ném IllegalStateException. */
    private JsonNode get(String url) {
        try {
            HttpResponse<byte[]> r = http.send(
                    HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(10)).GET().build(),
                    HttpResponse.BodyHandlers.ofByteArray());
            if (r.statusCode() != 200) throw new IllegalStateException("Open-Meteo trả lỗi HTTP " + r.statusCode());
            return json.readTree(r.body());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Bị ngắt khi gọi Open-Meteo", e);
        } catch (IOException e) {
            throw new IllegalStateException("Không gọi được Open-Meteo: " + e.getMessage(), e);
        }
    }
}
