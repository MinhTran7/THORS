package com.thors.module.warehouse.entity;

import java.util.Map;
import org.springframework.util.LinkedCaseInsensitiveMap;

/**
 * Đổi entity đọc bằng JPA thành một "dòng" có tên cột snake_case như kết quả SQL cũ (JdbcTemplate), để
 * service và giao diện vẫn nhận đúng các trường như trước. Tên cột không phân biệt hoa thường.
 */
public final class Rows {
    /** Lớp chỉ có hàm tĩnh, không tạo đối tượng. */
    private Rows() {}

    /** Các cặp tên cột, giá trị theo thứ tự. */
    public static Map<String, Object> of(Object... pairs) {
        var row = new LinkedCaseInsensitiveMap<Object>();
        for (int i = 0; i < pairs.length; i += 2) row.put((String) pairs[i], pairs[i + 1]);
        return row;
    }
}
