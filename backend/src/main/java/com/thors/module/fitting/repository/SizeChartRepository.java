package com.thors.module.fitting.repository;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.thors.module.fitting.entity.SizeChartRow;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * Schema v4: bảng size không còn bảng product_size_chart riêng mà nằm trong cột JSON product.size_chart:
 * mảng [{"size_label","height_min","height_max",...,"foot_min","foot_max"}] theo thứ tự hiển thị
 * (vị trí trong mảng = sort_order cũ, bắt đầu từ 0). NULL = sản phẩm chưa có bảng size riêng.
 */
@Repository
public class SizeChartRepository {

    private static final ObjectMapper JSON = new ObjectMapper();

    private final JdbcTemplate jdbc;

    public SizeChartRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** v4 luôn có foot_min / foot_max (size giày) trong JSON bảng size. */
    public boolean supportsFoot() {
        return true;
    }

    public List<SizeChartRow> findByProduct(int productId) {
        List<String> found = jdbc.queryForList(
                "SELECT size_chart FROM product WHERE product_id = ? AND size_chart IS NOT NULL", String.class, productId);
        if (found.isEmpty() || found.get(0) == null) return List.of();
        JsonNode array;
        try {
            array = JSON.readTree(found.get(0));
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Cột product.size_chart không phải JSON hợp lệ (product_id = " + productId + ")", e);
        }
        List<SizeChartRow> rows = new ArrayList<>();
        if (array == null || !array.isArray()) return rows;
        int order = 0;
        for (JsonNode n : array) {
            rows.add(new SizeChartRow(
                    text(n, "size_label"),
                    decimal(n, "height_min"),
                    decimal(n, "height_max"),
                    decimal(n, "weight_min"),
                    decimal(n, "weight_max"),
                    decimal(n, "chest_min"),
                    decimal(n, "chest_max"),
                    decimal(n, "waist_min"),
                    decimal(n, "waist_max"),
                    decimal(n, "hip_min"),
                    decimal(n, "hip_max"),
                    decimal(n, "foot_min"),
                    decimal(n, "foot_max"),
                    order++));
        }
        return rows;
    }

    /** Ghi đè cả bảng size của sản phẩm (thay cả mảng JSON; rỗng thì về NULL) - gọi trong @Transactional. */
    public void replace(int productId, List<SizeChartRow> rows) {
        if (rows.isEmpty()) {
            jdbc.update("UPDATE product SET size_chart = NULL WHERE product_id = ?", productId);
            return;
        }
        // Giữ đúng thứ tự cũ: ORDER BY sort_order, size_label
        List<SizeChartRow> sorted = rows.stream()
                .sorted(Comparator.comparing((SizeChartRow r) -> r.sortOrder() == null ? Integer.MAX_VALUE : r.sortOrder())
                        .thenComparing(r -> r.sizeLabel() == null ? "" : r.sizeLabel()))
                .toList();
        List<Map<String, Object>> array = new ArrayList<>();
        for (SizeChartRow r : sorted) {
            Map<String, Object> o = new LinkedHashMap<>();
            o.put("size_label", r.sizeLabel());
            putIfPresent(o, "height_min", r.heightMin());
            putIfPresent(o, "height_max", r.heightMax());
            putIfPresent(o, "weight_min", r.weightMin());
            putIfPresent(o, "weight_max", r.weightMax());
            putIfPresent(o, "chest_min", r.chestMin());
            putIfPresent(o, "chest_max", r.chestMax());
            putIfPresent(o, "waist_min", r.waistMin());
            putIfPresent(o, "waist_max", r.waistMax());
            putIfPresent(o, "hip_min", r.hipMin());
            putIfPresent(o, "hip_max", r.hipMax());
            putIfPresent(o, "foot_min", r.footMin());
            putIfPresent(o, "foot_max", r.footMax());
            array.add(o);
        }
        String json;
        try {
            json = JSON.writeValueAsString(array);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Không ghi được bảng size dạng JSON", e);
        }
        jdbc.update("UPDATE product SET size_chart = CAST(? AS JSON) WHERE product_id = ?", json, productId);
    }

    private static void putIfPresent(Map<String, Object> o, String key, Object value) {
        if (value != null) o.put(key, value);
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

    public boolean productExists(int productId) {
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM product WHERE product_id = ?", Integer.class, productId);
        return n != null && n > 0;
    }

    /**
     * Danh mục của sản phẩm: tên từ danh mục con lên tới gốc (tối đa 4 cấp) + đối tượng gần nhất có đặt
     * (MEN / WOMEN / ...). Dùng để chọn bảng size chuẩn.
     */
    public record CategoryInfo(int categoryId, List<String> names, String targetGroup) {
    }

    public CategoryInfo categoryInfo(int productId) {
        return jdbc.query("""
                SELECT c1.category_id,
                       c1.category_name AS n1, c2.category_name AS n2, c3.category_name AS n3, c4.category_name AS n4,
                       COALESCE(c1.target_group, c2.target_group, c3.target_group, c4.target_group) AS target_group
                FROM product p
                JOIN category c1 ON c1.category_id = p.category_id
                LEFT JOIN category c2 ON c2.category_id = c1.parent_id
                LEFT JOIN category c3 ON c3.category_id = c2.parent_id
                LEFT JOIN category c4 ON c4.category_id = c3.parent_id
                WHERE p.product_id = ?
                """, (rs, i) -> new CategoryInfo(
                        rs.getInt("category_id"),
                        java.util.stream.Stream.of(rs.getString("n1"), rs.getString("n2"), rs.getString("n3"), rs.getString("n4"))
                                .filter(java.util.Objects::nonNull).toList(),
                        rs.getString("target_group")),
                productId).stream().findFirst().orElse(null);
    }

    /** Các sản phẩm khác cùng danh mục (để áp dụng chung một bảng size). */
    public List<Integer> otherProductsInCategory(int categoryId, int excludeProductId) {
        return jdbc.queryForList(
                "SELECT product_id FROM product WHERE category_id = ? AND product_id <> ?",
                Integer.class, categoryId, excludeProductId);
    }

    /** Các size đang có của sản phẩm (mọi màu, kể cả đang ẩn) - để kiểm tra size Owner nhập. */
    public List<String> sizesOf(int productId) {
        return jdbc.queryForList(
                "SELECT DISTINCT size FROM product_detail WHERE product_id = ? ORDER BY size", String.class, productId);
    }
}
