package com.thors.module.product.service;

import com.thors.common.ApiException;
import java.text.Normalizer;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.jdbc.BadSqlGrammarException;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Mã sản phẩm (SKU, cột product.sku) và mã biến thể (dùng lại cột product_detail.barcode).
 *
 * <ul>
 *   <li>SKU: chữ in hoa, số, dấu "-"; 3–30 ký tự; không trùng. Để trống thì tự tạo dạng TH + 6 chữ số
 *       (TH000001, TH000002…).</li>
 *   <li>Mã biến thể: nhập tay (chữ in hoa, số, dấu "-"; 3–32 ký tự, giới hạn cột barcode) hoặc để trống thì tự tạo
 *       dạng TH + 6 chữ số mã biến thể (biến thể #123 -> TH000123, trùng thì thêm -1, -2…), giống mã vạch module Kho.
 *       Mã đã có thì không bao giờ tự đổi để tem đã in vẫn đúng.</li>
 * </ul>
 * Cột product.sku đến từ migration 2026-11-10_product_sku.sql; DB chưa chạy migration thì bỏ qua SKU.
 */
public class ProductCodes {

    static final int SKU_MAX = 30;
    static final int CODE_MAX = 32;
    private static final Pattern SKU_PATTERN = Pattern.compile("[A-Z0-9](?:[A-Z0-9-]*[A-Z0-9])?");

    private final JdbcTemplate jdbc;

    public ProductCodes(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    // ==========================================
    // CHUẨN HÓA / KIỂM TRA
    // ==========================================

    /** Bỏ dấu tiếng Việt (đ → d), viết thường — dùng so trùng "Đen" với "Den" giống collation của DB. */
    public static String fold(String value) {
        if (value == null) return "";
        String s = value.trim().toLowerCase(Locale.ROOT).replace('đ', 'd');
        return Normalizer.normalize(s, Normalizer.Form.NFD).replaceAll("\\p{M}+", "");
    }

    /**
     * Khóa so trùng TÊN sản phẩm: bỏ dấu (đ → d), viết thường, gộp khoảng trắng thừa.
     * "Áo Polo Nam", "  áo   polo  NAM " và "Ao Polo Nam" cho cùng một khóa.
     */
    public static String nameKey(String value) {
        return fold(value).replaceAll("\\s+", " ").trim();
    }

    /** Khóa so trùng biến thể (size + màu), không phân biệt hoa/thường và dấu. */
    public static String variantKey(String size, String color) {
        return fold(size) + "\u0000" + fold(color);
    }

    /** null/rỗng → null (tự tạo). Sai định dạng → 400. */
    public static String normalizeSku(String raw) {
        return normalize(raw, SKU_MAX, "INVALID_SKU", "Mã sản phẩm (SKU)");
    }

    public static String normalizeVariantCode(String raw) {
        return normalize(raw, CODE_MAX, "INVALID_VARIANT_CODE", "Mã biến thể");
    }

    private static String normalize(String raw, int max, String code, String label) {
        if (raw == null || raw.isBlank()) return null;
        String value = raw.trim().toUpperCase(Locale.ROOT);
        if (value.length() < 3 || value.length() > max || !SKU_PATTERN.matcher(value).matches()) {
            throw new ApiException(400, code, label + " \"" + raw.trim() + "\" không hợp lệ: chỉ gồm chữ in hoa, số và dấu \"-\", dài 3–"
                    + max + " ký tự, không bắt đầu/kết thúc bằng \"-\".");
        }
        return value;
    }

    // ==========================================
    // TRUY VẤN DB
    // ==========================================

    /** DB đã có cột product.sku chưa. */
    public boolean supportsSku() {
        try {
            jdbc.queryForList("SELECT sku FROM product WHERE 1 = 0");
            return true;
        } catch (BadSqlGrammarException e) {
            return false;
        }
    }

    public boolean skuExists(String sku, Integer exceptProductId) {
        Integer n = exceptProductId == null
                ? jdbc.queryForObject("SELECT COUNT(*) FROM product WHERE sku = ?", Integer.class, sku)
                : jdbc.queryForObject("SELECT COUNT(*) FROM product WHERE sku = ? AND product_id <> ?",
                        Integer.class, sku, exceptProductId);
        return n != null && n > 0;
    }

    public boolean variantCodeExists(String code) {
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM product_detail WHERE barcode = ?", Integer.class, code);
        return n != null && n > 0;
    }

    /** Tiền tố SKU tự tạo: TH + 6 chữ số (vd TH000001), cùng kiểu mã của cửa hàng THORS. */
    static final String SKU_PREFIX = "TH";
    private static final Pattern NUMBERED_SKU = Pattern.compile(SKU_PREFIX + "(\\d{6,9})");

    /**
     * SKU kế tiếp: TH + (số lớn nhất trong các SKU dạng TH000123 + 1), đủ 6 chữ số (TH000124).
     * Không phụ thuộc danh mục; categoryId giữ lại để không đổi API.
     */
    public String suggestSku(Integer categoryId) {
        int max = 0;
        List<String> used = jdbc.queryForList(
                "SELECT sku FROM product WHERE sku LIKE ?", String.class, SKU_PREFIX + "%");
        if (used != null) {
            for (String sku : used) {
                Matcher m = sku == null ? null : NUMBERED_SKU.matcher(sku);
                if (m != null && m.matches()) max = Math.max(max, Integer.parseInt(m.group(1)));
            }
        }
        for (int n = max + 1; ; n++) {
            String candidate = String.format(Locale.ROOT, "%s%06d", SKU_PREFIX, n);
            if (!skuExists(candidate, null)) return candidate;
        }
    }

    /**
     * Gán mã cho mọi biến thể của sản phẩm còn trống mã, ngay lúc tạo/thêm biến thể (không cần bấm "Tạo mã" ở Kho).
     * Luôn dùng mã kho: TH + 6 số mã biến thể, vd TH000123 (giống nút "Tạo mã" ở Kho), không phụ thuộc SKU.
     * Mã đã có giữ nguyên.
     */
    public int fillMissingVariantCodes(int productId) {
        List<Integer> ids = jdbc.queryForList("""
                SELECT detail_id FROM product_detail
                WHERE product_id = ? AND (barcode IS NULL OR barcode = '')
                ORDER BY detail_id
                """, Integer.class, productId);
        Set<String> taken = new java.util.HashSet<>();
        int filled = 0;
        for (Integer detailId : ids) {
            String code = fallbackVariantCode(detailId, taken);
            filled += jdbc.update(
                    "UPDATE product_detail SET barcode = ? WHERE detail_id = ? AND (barcode IS NULL OR barcode = '')",
                    code, detailId);
        }
        return filled;
    }

    /** TH + 6 số mã biến thể (định dạng mã vạch cũ của module Kho), thêm hậu tố nếu trùng. */
    private String fallbackVariantCode(int detailId, Set<String> taken) {
        String base = String.format(Locale.ROOT, "TH%06d", detailId);
        String code = base;
        for (int n = 1; taken.contains(code) || variantCodeExists(code); n++) code = base + "-" + n;
        taken.add(code);
        return code;
    }
}
