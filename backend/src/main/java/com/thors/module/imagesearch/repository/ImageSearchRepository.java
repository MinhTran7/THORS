package com.thors.module.imagesearch.repository;

import org.springframework.jdbc.BadSqlGrammarException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Chỉ đọc. Cùng điều kiện "sản phẩm khách nhìn thấy trên web" với ShopRepository:
 * sản phẩm ACTIVE, danh mục ACTIVE, có biến thể ACTIVE đang bật bán online.
 */
@Repository
public class ImageSearchRepository {

    private static final String VISIBLE = """
        p.status = 'ACTIVE'
        AND EXISTS (SELECT 1 FROM category c WHERE c.category_id = p.category_id AND c.status = 'ACTIVE')
        AND EXISTS (SELECT 1 FROM product_detail pd
                    WHERE pd.product_id = p.product_id AND pd.status = 'ACTIVE' AND pd.online_sales_enabled = 1)
        """;

    /** Một ảnh sản phẩm cần có vector. */
    public record CatalogImage(long imageId, int productId, String imageUrl) {}

    private final JdbcTemplate jdbcTemplate;

    public ImageSearchRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public List<CatalogImage> findCatalogImages() {
        return jdbcTemplate.query("""
            SELECT m.media_id, m.owner_id AS product_id, m.url
            FROM media m
            INNER JOIN product p ON p.product_id = m.owner_id
            WHERE m.owner_type = 'PRODUCT' AND m.deleted_at IS NULL AND
            """ + VISIBLE + " ORDER BY m.owner_id, m.is_primary DESC, m.media_id",
                (rs, i) -> new CatalogImage(rs.getLong("media_id"), rs.getInt("product_id"), rs.getString("url")));
    }

    /**
     * Danh mục gốc (cấp trên cùng, vd "Dép", "Balo") của một sản phẩm. categoryNames: tên mọi cấp danh mục của sản phẩm,
     * từ danh mục của nó lên đến gốc (vd "Thắt Lưng Nam", "Phụ Kiện").
     */
    public record ProductRoot(int productId, int rootCategoryId, String rootCategoryName, List<String> categoryNames) {
        public ProductRoot(int productId, int rootCategoryId, String rootCategoryName) {
            this(productId, rootCategoryId, rootCategoryName, List.of(rootCategoryName));
        }
    }

    /**
     * Danh mục gốc của mọi sản phẩm còn hiện trên web. Danh mục có thể lồng nhiều cấp
     * (Dép → Dép nữ → Dép Đế Thấp Nữ) nên đi ngược parent_id đến gốc.
     * DB chưa chạy migration category_hierarchy (chưa có parent_id) thì mỗi danh mục là gốc của chính nó.
     */
    public List<ProductRoot> findVisibleProductRoots() {
        Map<Integer, Integer> parent = new HashMap<>();
        Map<Integer, String> name = new HashMap<>();
        try {
            jdbcTemplate.query("SELECT category_id, parent_id, category_name FROM category", rs -> {
                int id = rs.getInt("category_id");
                int p = rs.getInt("parent_id");
                if (!rs.wasNull()) parent.put(id, p);
                name.put(id, rs.getString("category_name"));
            });
        } catch (BadSqlGrammarException e) {
            jdbcTemplate.query("SELECT category_id, category_name FROM category",
                    rs -> { name.put(rs.getInt("category_id"), rs.getString("category_name")); });
        }
        List<ProductRoot> out = new ArrayList<>();
        jdbcTemplate.query("SELECT p.product_id, p.category_id FROM product p WHERE " + VISIBLE, rs -> {
            int root = rs.getInt("category_id");
            List<String> names = new ArrayList<>(List.of(name.getOrDefault(root, "")));
            for (int depth = 0; depth < 10 && parent.containsKey(root); depth++) {
                root = parent.get(root);
                names.add(name.getOrDefault(root, ""));
            }
            out.add(new ProductRoot(rs.getInt("product_id"), root, name.getOrDefault(root, ""), List.copyOf(names)));
        });
        return out;
    }

    /** Thông tin hiển thị thẻ sản phẩm (tên, danh mục, ảnh chính, giá thấp/cao nhất) của các sản phẩm còn hiện trên web. */
    public List<Map<String, Object>> findProductCards(Collection<Integer> productIds) {
        if (productIds.isEmpty()) {
            return Collections.emptyList();
        }
        String marks = String.join(",", Collections.nCopies(productIds.size(), "?"));
        return jdbcTemplate.queryForList("""
            SELECT p.product_id AS productId,
                   p.product_name AS productName,
                   (SELECT c.category_name FROM category c WHERE c.category_id = p.category_id) AS categoryName,
                   (SELECT m.url FROM media m
                     WHERE m.owner_type = 'PRODUCT' AND m.owner_id = p.product_id AND m.deleted_at IS NULL
                     ORDER BY m.is_primary DESC, m.media_id ASC LIMIT 1) AS imageUrl,
                   (SELECT MIN(pd.price) FROM product_detail pd
                     WHERE pd.product_id = p.product_id AND pd.status = 'ACTIVE' AND pd.online_sales_enabled = 1) AS minPrice,
                   (SELECT MAX(pd.price) FROM product_detail pd
                     WHERE pd.product_id = p.product_id AND pd.status = 'ACTIVE' AND pd.online_sales_enabled = 1) AS maxPrice
            FROM product p
            WHERE p.product_id IN (""" + marks + ") AND " + VISIBLE,
                productIds.toArray());
    }
}
