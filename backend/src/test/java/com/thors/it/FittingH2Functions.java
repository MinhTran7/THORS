package com.thors.it;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.sql.Timestamp;
import java.time.format.DateTimeFormatter;

/**
 * Hàm MySQL mà phần số đo / bảng size (fitting) dùng nhưng H2 không có, đăng ký bằng CREATE ALIAS trong
 * SizeIntegrationTest. Chỉ phục vụ test trên H2, không dùng ở code chính.
 */
public final class FittingH2Functions {
    private static final ObjectMapper JSON = new ObjectMapper();

    private FittingH2Functions() {
    }

    /** JSON_SET(json, '$.key', value) chỉ cho khóa cấp 1 (đủ cho '$.updated_at'). */
    public static String jsonSet(String json, String path, String value) throws Exception {
        if (json == null) return null;
        ObjectNode node = (ObjectNode) JSON.readTree(json);
        node.put(path.replaceFirst("^\\$\\.", ""), value);
        return JSON.writeValueAsString(node);
    }

    /** DATE_FORMAT(time, '%Y-%m-%d %H:%i:%s') của MySQL. */
    public static String dateFormat(Timestamp time, String pattern) {
        if (time == null) return null;
        String java = pattern.replace("%Y", "yyyy").replace("%m", "MM").replace("%d", "dd").replace("%H", "HH")
                .replace("%i", "mm").replace("%s", "ss");
        return time.toLocalDateTime().format(DateTimeFormatter.ofPattern(java));
    }
}
