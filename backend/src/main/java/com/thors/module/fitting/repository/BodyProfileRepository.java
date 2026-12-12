package com.thors.module.fitting.repository;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.thors.module.fitting.dto.BodyProfileRequest;
import com.thors.module.fitting.entity.BodyProfile;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * Schema v4: số đo không còn bảng body_profile riêng mà nằm trong cột JSON user.body_profile
 * ({"gender","height_cm","weight_kg","chest_cm","waist_cm","hip_cm","foot_length_cm","fit_preference","updated_at"}).
 * NULL = khách chưa khai số đo. Tên hàm / kiểu trả về giữ nguyên như bản dùng bảng cũ.
 */
@Repository
public class BodyProfileRepository {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final DateTimeFormatter UPDATED_AT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private final JdbcTemplate jdbc;

    public BodyProfileRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public Optional<BodyProfile> findByUserId(int userId) {
        return jdbc.query(
                "SELECT user_id, body_profile, updated_at FROM `user` WHERE user_id = ? AND body_profile IS NOT NULL",
                (rs, rowNum) -> toProfile(rs.getInt("user_id"), rs.getString("body_profile"), rs.getTimestamp("updated_at")),
                userId).stream().findFirst();
    }

    /**
     * Thêm mới hoặc cập nhật: ghi đè cả cục JSON số đo của khách (số đo cũ bị thay bằng số đo mới).
     * updated_at lấy giờ của DB (NOW()) như cột DEFAULT CURRENT_TIMESTAMP của bảng cũ.
     */
    public void upsert(int userId, BodyProfileRequest p) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("gender", p.gender());
        body.put("height_cm", p.heightCm());
        body.put("weight_kg", p.weightKg());
        putIfPresent(body, "chest_cm", p.chestCm());
        putIfPresent(body, "waist_cm", p.waistCm());
        putIfPresent(body, "hip_cm", p.hipCm());
        putIfPresent(body, "foot_length_cm", p.footLengthCm());
        putIfPresent(body, "fit_preference", p.fitPreference());
        jdbc.update("UPDATE `user` SET body_profile = JSON_SET(CAST(? AS JSON), '$.updated_at',"
                        + " DATE_FORMAT(NOW(), '%Y-%m-%d %H:%i:%s')) WHERE user_id = ?",
                write(body), userId);
    }

    public void delete(int userId) {
        jdbc.update("UPDATE `user` SET body_profile = NULL WHERE user_id = ?", userId);
    }

    private static void putIfPresent(Map<String, Object> body, String key, Object value) {
        if (value != null) body.put(key, value);
    }

    private static String write(Object value) {
        try {
            return JSON.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Không ghi được số đo dạng JSON", e);
        }
    }

    private static BodyProfile toProfile(int userId, String json, Timestamp userUpdatedAt) {
        JsonNode n;
        try {
            n = JSON.readTree(json);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Cột user.body_profile không phải JSON hợp lệ (user_id = " + userId + ")", e);
        }
        LocalDateTime updatedAt = parseTime(text(n, "updated_at"));
        if (updatedAt == null && userUpdatedAt != null) updatedAt = userUpdatedAt.toLocalDateTime();
        return new BodyProfile(
                userId,
                text(n, "gender"),
                decimal(n, "height_cm"),
                decimal(n, "weight_kg"),
                decimal(n, "chest_cm"),
                decimal(n, "waist_cm"),
                decimal(n, "hip_cm"),
                decimal(n, "foot_length_cm"),
                text(n, "fit_preference"),
                updatedAt);
    }

    private static String text(JsonNode n, String key) {
        JsonNode v = n.get(key);
        return v == null || v.isNull() ? null : v.asText();
    }

    private static BigDecimal decimal(JsonNode n, String key) {
        JsonNode v = n.get(key);
        if (v == null || v.isNull()) return null;
        if (v.isNumber()) return v.decimalValue();
        String s = v.asText().trim();
        return s.isEmpty() ? null : new BigDecimal(s);
    }

    private static LocalDateTime parseTime(String s) {
        if (s == null || s.isBlank()) return null;
        try {
            return LocalDateTime.parse(s.length() > 19 ? s.substring(0, 19) : s, UPDATED_AT);
        } catch (DateTimeParseException e) {
            return null;
        }
    }
}
