package com.thors.module.fitting.repository;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.thors.module.fitting.entity.SizeChartRow;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * Bảng size của sản phẩm. thors_v4 bỏ bảng product_size_chart: bảng size là cột JSON product.size_chart
 * = [{"size_label","height_min",...,"foot_min","foot_max"}], thứ tự mảng = thứ tự hiển thị.
 */
@Repository
public class SizeChartRepository {

    private static final ObjectMapper JSON = new ObjectMapper();

    private final JdbcTemplate jdbc;

    public SizeChartRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** thors_v4 luôn có foot_min / foot_max trong JSON. */
    public boolean supportsFoot() {
        return true;
    }

    private static BigDecimal dec(JsonNode n, String field) {
        JsonNode v = n.get(field);
        return v == null || v.isNull() ? null : new BigDecimal(v.asText());
    }

    public List<SizeChartRow> findByProduct(int productId) {
        var raw = jdbc.queryForList(
                "SELECT size_chart FROM product WHERE product_id = ? AND size_chart IS NOT NULL", String.class, productId);
        var rows = new ArrayList<SizeChartRow>();
        if (raw.isEmpty() || raw.get(0) == null) return rows;
        JsonNode arr;
        try {
            arr = JSON.readTree(raw.get(0));
        } catch (java.io.IOException e) {
            throw new IllegalStateException("Cột product.size_chart không phải JSON hợp lệ.", e);
        }
        int i = 0;
        for (JsonNode n : arr) {
            rows.add(new SizeChartRow(
                    n.path("size_label").asText(null),
                    dec(n, "height_min"), dec(n, "height_max"),
                    dec(n, "weight_min"), dec(n, "weight_max"),
                    dec(n, "chest_min"), dec(n, "chest_max"),
                    dec(n, "waist_min"), dec(n, "waist_max"),
                    dec(n, "hip_min"), dec(n, "hip_max"),
                    dec(n, "foot_min"), dec(n, "foot_max"),
                    n.has("sort_order") && !n.get("sort_order").isNull() ? n.get("sort_order").asInt() : i));
            i++;
        }
        rows.sort(java.util.Comparator.comparing((SizeChartRow r) -> r.sortOrder() == null ? 0 : r.sortOrder())
                .thenComparing(SizeChartRow::sizeLabel, java.util.Comparator.nullsLast(String::compareTo)));
        return rows;
    }

    /** Ghi đè cả bảng size của sản phẩm (cột JSON product.size_chart); danh sách rỗng = xóa bảng size. */
    public void replace(int productId, List<SizeChartRow> rows) {
        if (rows.isEmpty()) {
            jdbc.update("UPDATE product SET size_chart = NULL WHERE product_id = ?", productId);
            return;
        }
        var sorted = new ArrayList<>(rows);
        sorted.sort(java.util.Comparator.comparing((SizeChartRow r) -> r.sortOrder() == null ? 0 : r.sortOrder()));
        ArrayNode arr = JSON.createArrayNode();
        for (var r : sorted) {
            ObjectNode n = arr.addObject();
            n.put("size_label", r.sizeLabel());
            n.put("height_min", r.heightMin());
            n.put("height_max", r.heightMax());
            n.put("weight_min", r.weightMin());
            n.put("weight_max", r.weightMax());
            n.put("chest_min", r.chestMin());
            n.put("chest_max", r.chestMax());
            n.put("waist_min", r.waistMin());
            n.put("waist_max", r.waistMax());
            n.put("hip_min", r.hipMin());
            n.put("hip_max", r.hipMax());
            n.put("foot_min", r.footMin());
            n.put("foot_max", r.footMax());
        }
        jdbc.update("UPDATE product SET size_chart = CAST(? AS JSON) WHERE product_id = ?", arr.toString(), productId);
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
