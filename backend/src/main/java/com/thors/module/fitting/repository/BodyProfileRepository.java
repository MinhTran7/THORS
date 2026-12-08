package com.thors.module.fitting.repository;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.thors.module.fitting.dto.BodyProfileRequest;
import com.thors.module.fitting.entity.BodyProfile;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * Số đo cơ thể của khách. thors_v4 bỏ bảng body_profile: số đo nằm trong cột JSON user.body_profile
 * {"gender","height_cm","weight_kg","chest_cm","waist_cm","hip_cm","foot_length_cm","fit_preference","updated_at"};
 * NULL = chưa khai.
 */
@Repository
public class BodyProfileRepository {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final DateTimeFormatter TIME = DateTimeFormatter.ISO_LOCAL_DATE_TIME;

    private final JdbcTemplate jdbc;

    public BodyProfileRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    private static BigDecimal dec(JsonNode n, String field) {
        JsonNode v = n.get(field);
        return v == null || v.isNull() ? null : new BigDecimal(v.asText());
    }

    private static String text(JsonNode n, String field) {
        JsonNode v = n.get(field);
        return v == null || v.isNull() ? null : v.asText();
    }

    public Optional<BodyProfile> findByUserId(int userId) {
        return jdbc.query(
                        "SELECT body_profile, updated_at FROM `user` WHERE user_id = ? AND body_profile IS NOT NULL",
                        (rs, i) -> {
                            JsonNode n;
                            try {
                                n = JSON.readTree(rs.getString("body_profile"));
                            } catch (java.io.IOException e) {
                                throw new IllegalStateException("Cột user.body_profile không phải JSON hợp lệ.", e);
                            }
                            String at = text(n, "updated_at");
                            LocalDateTime updated = at != null
                                    ? LocalDateTime.parse(at.replace(' ', 'T'))
                                    : rs.getTimestamp("updated_at").toLocalDateTime();
                            return new BodyProfile(
                                    userId,
                                    text(n, "gender"),
                                    dec(n, "height_cm"),
                                    dec(n, "weight_kg"),
                                    dec(n, "chest_cm"),
                                    dec(n, "waist_cm"),
                                    dec(n, "hip_cm"),
                                    dec(n, "foot_length_cm"),
                                    text(n, "fit_preference"),
                                    updated);
                        },
                        userId)
                .stream()
                .findFirst();
    }

    /** Ghi đè toàn bộ số đo của khách (cột JSON user.body_profile). */
    public void upsert(int userId, BodyProfileRequest p) {
        ObjectNode n = JSON.createObjectNode();
        n.put("gender", p.gender());
        n.put("height_cm", p.heightCm());
        n.put("weight_kg", p.weightKg());
        n.put("chest_cm", p.chestCm());
        n.put("waist_cm", p.waistCm());
        n.put("hip_cm", p.hipCm());
        n.put("foot_length_cm", p.footLengthCm());
        n.put("fit_preference", p.fitPreference());
        n.put("updated_at", LocalDateTime.now(java.time.ZoneOffset.UTC).withNano(0).format(TIME));
        jdbc.update("UPDATE `user` SET body_profile = CAST(? AS JSON) WHERE user_id = ?", n.toString(), userId);
    }

    public void delete(int userId) {
        jdbc.update("UPDATE `user` SET body_profile = NULL WHERE user_id = ?", userId);
    }
}
