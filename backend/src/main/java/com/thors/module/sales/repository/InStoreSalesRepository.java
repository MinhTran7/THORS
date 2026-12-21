package com.thors.module.sales.repository;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.thors.module.promotion.service.ShopTime;
import com.thors.module.sales.dto.InStoreSaleDetailResponse;
import com.thors.module.sales.dto.InStoreSalePageResponse;
import com.thors.module.sales.dto.PaymentSummary;
import com.thors.module.sales.dto.SellerOption;
import com.thors.module.sales.dto.VariantBarcode;
import com.thors.module.sales.entity.InStoreOrder;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.math.BigDecimal;
import java.text.Normalizer;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

@Repository
public class InStoreSalesRepository {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String HELD = "(SELECT COALESCE(SUM(reserved_quantity), 0) FROM order_item WHERE detail_id = pd.detail_id)";
    private static final String DEFECTS = "(SELECT COUNT(*) FROM product_unit WHERE detail_id = pd.detail_id AND defect_status = 'OPEN')";

    private final JdbcTemplate jdbc;

    public InStoreSalesRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public record Filter(String keyword, LocalDate fromDate, LocalDate toDate, Integer sellerId, String paymentMethod) {
    }

    // available: tồn trừ hàng đang giữ (chưa trừ hàng lỗi); defects: số chiếc đang báo lỗi
    public record VariantStock(BigDecimal price, int available, int defects) {
    }

    public record VariantPrice(int productId, BigDecimal price) {
    }

    public record Variant(int detailId, int productId, String productName, String size, String color, BigDecimal price,
                          int available, boolean active) {
        // Bản sao với số còn bán được mới
        public Variant withAvailable(int count) {
            return new Variant(detailId, productId, productName, size, color, price, count, active);
        }
    }

    // Lấy và khóa các biến thể để bán (một câu SQL cho cả giỏ): giá, số còn bán được (tồn trừ hàng đang giữ và
    // hàng lỗi, có thể âm), còn kinh doanh không. Biến thể không tồn tại thì không có trong kết quả
    public Map<Integer, Variant> lockVariants(Collection<Integer> detailIds) {
        Map<Integer, Variant> result = new LinkedHashMap<>();
        if (detailIds.isEmpty()) {
            return result;
        }
        String sql = "SELECT pd.detail_id, pd.product_id, p.product_name, pd.size, pd.color, pd.price, "
                + "pd.stock_quantity - " + HELD + " - " + DEFECTS + " AS available, pd.status = 'ACTIVE' AND p.status = 'ACTIVE' AS active "
                + "FROM product_detail pd JOIN product p ON p.product_id = pd.product_id "
                + "WHERE pd.detail_id IN (" + String.join(", ", Collections.nCopies(detailIds.size(), "?")) + ") "
                + "ORDER BY pd.detail_id FOR UPDATE";
        jdbc.query(sql, rs -> {
            result.put(rs.getInt("detail_id"), new Variant(rs.getInt("detail_id"), rs.getInt("product_id"),
                    rs.getString("product_name"), rs.getString("size"), rs.getString("color"), rs.getBigDecimal("price"),
                    rs.getInt("available"), rs.getBoolean("active")));
        }, detailIds.toArray());
        return result;
    }

    // Số còn bán được (tồn trừ hàng đang giữ và hàng lỗi, không âm) của một số biến thể (một câu SQL, không khóa)
    public Map<Integer, Integer> findAvailable(Collection<Integer> detailIds) {
        Map<Integer, Integer> result = new LinkedHashMap<>();
        if (detailIds.isEmpty()) {
            return result;
        }
        String sql = "SELECT pd.detail_id, GREATEST(pd.stock_quantity - " + HELD + " - " + DEFECTS + ", 0) AS available "
                + "FROM product_detail pd WHERE pd.detail_id IN (" + String.join(", ", Collections.nCopies(detailIds.size(), "?")) + ")";
        jdbc.query(sql, rs -> {
            result.put(rs.getInt("detail_id"), rs.getInt("available"));
        }, detailIds.toArray());
        return result;
    }

    // Giá gốc, số còn lại sau khi trừ hàng đang giữ và số hàng lỗi của các biến thể trong một sản phẩm (một câu SQL)
    public Map<Integer, VariantStock> findVariantStocks(int productId) {
        String sql = "SELECT pd.detail_id, pd.price, GREATEST(pd.stock_quantity - " + HELD + ", 0) AS available, " + DEFECTS + " AS defects "
                + "FROM product_detail pd WHERE pd.product_id = ? AND pd.price IS NOT NULL";
        Map<Integer, VariantStock> result = new LinkedHashMap<>();
        jdbc.query(sql, rs -> {
            result.put(rs.getInt("detail_id"), new VariantStock(rs.getBigDecimal("price"), rs.getInt("available"), rs.getInt("defects")));
        }, productId);
        return result;
    }

    // Giá gốc của mọi biến thể đã có giá: mã biến thể -> (mã sản phẩm, giá)
    public Map<Integer, VariantPrice> findVariantPrices() {
        Map<Integer, VariantPrice> result = new LinkedHashMap<>();
        jdbc.query("SELECT detail_id, product_id, price FROM product_detail WHERE price IS NOT NULL", rs -> {
            result.put(rs.getInt("detail_id"), new VariantPrice(rs.getInt("product_id"), rs.getBigDecimal("price")));
        });
        return result;
    }

    // Mọi biến thể có mã vạch và chưa bị xóa (cho ô tìm kiếm ở quầy), kèm số còn bán được.
    // Hàng đang giữ và hàng lỗi được gom một lần cho mọi biến thể (không chạy câu con cho từng dòng)
    public List<VariantBarcode> findBarcodes() {
        String sql = "SELECT pd.detail_id, pd.product_id, pd.barcode, p.product_name, pd.color, pd.size, pd.price, pd.stock_quantity, "
                + "GREATEST(pd.stock_quantity - COALESCE(h.held, 0) - COALESCE(u.defects, 0), 0) AS available "
                + "FROM product_detail pd JOIN product p ON p.product_id = pd.product_id "
                + "LEFT JOIN (SELECT detail_id, SUM(reserved_quantity) AS held FROM order_item WHERE reserved_quantity > 0 GROUP BY detail_id) h "
                + "ON h.detail_id = pd.detail_id "
                + "LEFT JOIN (SELECT detail_id, COUNT(*) AS defects FROM product_unit WHERE defect_status = 'OPEN' GROUP BY detail_id) u "
                + "ON u.detail_id = pd.detail_id "
                + "WHERE pd.barcode IS NOT NULL AND pd.barcode <> '' AND pd.status <> 'DELETED' "
                + "ORDER BY p.product_name, pd.color, pd.size, pd.detail_id";
        return jdbc.query(sql, (rs, i) -> new VariantBarcode(rs.getInt("detail_id"), rs.getInt("product_id"), rs.getString("barcode"),
                rs.getString("product_name"), rs.getString("color"), rs.getString("size"), rs.getBigDecimal("price"),
                rs.getInt("stock_quantity"), rs.getInt("available")));
    }

    // Ghi một lần thanh toán tiền mặt thành công
    public void insertCashPayment(int orderId, BigDecimal amount, LocalDateTime paidAt) {
        jdbc.update("INSERT INTO payment (order_id, payment_status, amount, paid_at) VALUES (?, 'SUCCESS', ?, ?)",
                orderId, amount, paidAt);
    }

    // Đánh dấu các lần chuyển khoản đang chờ của đơn là thất bại (khi hủy đơn)
    public void failPendingPayments(int orderId, String reason) {
        jdbc.update("UPDATE payment SET payment_status = 'FAILED', failure_reason = ? WHERE order_id = ? AND payment_status = 'PENDING'",
                reason, orderId);
    }

    // Đếm số hóa đơn đã hoàn tất khớp bộ lọc (để phân trang)
    public long countSales(Filter filter) {
        List<Object> args = new ArrayList<>();
        String sql = "SELECT COUNT(*) FROM orders o JOIN `user` u ON u.user_id = o.user_id" + where(filter, args);
        return jdbc.queryForObject(sql, Long.class, args.toArray());
    }

    // Một trang lịch sử hóa đơn đã hoàn tất, mới nhất trước
    public List<InStoreSalePageResponse.Item> findSales(Filter filter, int limit, long offset) {
        List<Object> args = new ArrayList<>();
        String sql = "SELECT o.order_id, o.order_number, o.order_date, u.full_name, o.total_amount, o.payment_method "
                + "FROM orders o JOIN `user` u ON u.user_id = o.user_id" + where(filter, args)
                + " ORDER BY o.order_date DESC, o.order_id DESC LIMIT ? OFFSET ?";
        args.add(limit);
        args.add(offset);
        return jdbc.query(sql, (rs, i) -> new InStoreSalePageResponse.Item(rs.getInt("order_id"), rs.getString("order_number"),
                ShopTime.fromUtc(rs.getObject("order_date", LocalDateTime.class)), rs.getString("full_name"),
                rs.getBigDecimal("total_amount"), rs.getString("payment_method")), args.toArray());
    }

    // Chi tiết một hóa đơn tại quầy kèm tên người bán và các dòng hàng
    public Optional<InStoreSaleDetailResponse> findSale(int orderId) {
        String sql = "SELECT o.order_id, o.order_number, o.order_date, u.full_name, o.items_amount, o.discount_amount, "
                + "o.total_amount, o.order_status, o.payment_method, o.payment_status "
                + "FROM orders o JOIN `user` u ON u.user_id = o.user_id "
                + "WHERE o.order_id = ? AND o.order_type = 'In-Store'";
        return jdbc.query(sql, (rs, i) -> new InStoreSaleDetailResponse(rs.getInt("order_id"), rs.getString("order_number"),
                ShopTime.fromUtc(rs.getObject("order_date", LocalDateTime.class)), rs.getString("full_name"),
                rs.getBigDecimal("items_amount"), rs.getBigDecimal("discount_amount"), rs.getBigDecimal("total_amount"),
                rs.getString("order_status"), rs.getString("payment_method"), rs.getString("payment_status"),
                findSaleItems(orderId)), orderId).stream().findFirst();
    }

    // Các dòng hàng của một hóa đơn, mỗi dòng kèm ảnh đúng màu đã bán
    private List<InStoreSaleDetailResponse.SaleItemDetail> findSaleItems(int orderId) {
        Map<Integer, List<String>> images = findProductImages(orderId);
        String sql = "SELECT oi.order_item_id, oi.product_name_snapshot, oi.size_snapshot, oi.color_snapshot, oi.quantity, "
                + "oi.unit_price, COALESCE(oi.original_price, oi.unit_price) AS original_price, pd.product_id, p.description "
                + "FROM order_item oi "
                + "JOIN product_detail pd ON pd.detail_id = oi.detail_id "
                + "JOIN product p ON p.product_id = pd.product_id "
                + "WHERE oi.order_id = ? ORDER BY oi.order_item_id";
        return jdbc.query(sql, (rs, i) -> {
            BigDecimal unitPrice = rs.getBigDecimal("unit_price");
            int quantity = rs.getInt("quantity");
            String color = rs.getString("color_snapshot");
            List<String> productImages = images.getOrDefault(rs.getInt("product_id"), List.of());
            return new InStoreSaleDetailResponse.SaleItemDetail(rs.getInt("order_item_id"), rs.getString("product_name_snapshot"),
                    rs.getString("size_snapshot"), color, quantity, rs.getBigDecimal("original_price"), unitPrice,
                    unitPrice.multiply(BigDecimal.valueOf(quantity)), colorImage(productImages, rs.getString("description"), color));
        }, orderId);
    }

    // Ảnh đang dùng của các sản phẩm trong hóa đơn, nhóm theo sản phẩm, ảnh chính đứng đầu
    private Map<Integer, List<String>> findProductImages(int orderId) {
        String sql = "SELECT m.owner_id, m.url FROM media m "
                + "WHERE m.owner_type = 'PRODUCT' AND m.deleted_at IS NULL AND m.owner_id IN ("
                + "SELECT pd.product_id FROM order_item oi JOIN product_detail pd ON pd.detail_id = oi.detail_id WHERE oi.order_id = ?) "
                + "ORDER BY m.is_primary DESC, m.media_id";
        Map<Integer, List<String>> images = new HashMap<>();
        jdbc.query(sql, rs -> {
            images.computeIfAbsent(rs.getInt("owner_id"), k -> new ArrayList<>()).add(rs.getString("url"));
        }, orderId);
        return images;
    }

    // Chọn ảnh gắn với màu đã bán (mô tả sản phẩm lưu imageColors: url -> màu); không có thì lấy ảnh chính
    public static String colorImage(List<String> images, String description, String color) {
        if (images.isEmpty()) {
            return null;
        }
        String wanted = colorKey(color);
        if (!wanted.isEmpty() && description != null && description.trim().startsWith("{")) {
            try {
                JsonNode imageColors = JSON.readTree(description).path("imageColors");
                for (String url : images) {
                    if (wanted.equals(colorKey(imageColors.path(url).asText("")))) {
                        return url;
                    }
                }
            } catch (Exception ignored) {
            }
        }
        return images.get(0);
    }

    // Chuẩn hóa tên màu để so sánh: bỏ dấu, chữ thường ("Đen" = "den")
    private static String colorKey(String color) {
        String text = Normalizer.normalize(color == null ? "" : color.toLowerCase(), Normalizer.Form.NFD).replaceAll("\\p{M}", "");
        return text.replace('đ', 'd').replaceAll("\\s+", " ").trim();
    }

    // Những người từng bán thành công tại quầy (cho bộ lọc lịch sử)
    public List<SellerOption> findSellers() {
        String sql = "SELECT DISTINCT u.user_id, u.full_name FROM orders o JOIN `user` u ON u.user_id = o.user_id "
                + "WHERE o.order_type = 'In-Store' AND o.order_status = 'COMPLETED' ORDER BY u.full_name";
        return jdbc.query(sql, (rs, i) -> new SellerOption(rs.getInt("user_id"), rs.getString("full_name")));
    }

    // Tiền thu từ đơn tại quầy đã hoàn tất trong [from, to), chia tiền mặt / chuyển khoản, đã trừ tiền hoàn;
    // sellerId = null thì tính cả cửa hàng
    public PaymentSummary paymentSummary(LocalDateTime from, LocalDateTime to, Integer sellerId) {
        String sql = "SELECT o.payment_method, COUNT(*) AS orders, "
                + "SUM(o.total_amount - (SELECT COALESCE(SUM(p.refunded_amount), 0) FROM payment p WHERE p.order_id = o.order_id)) AS amount "
                + "FROM orders o WHERE o.order_type = 'In-Store' AND o.order_status = 'COMPLETED' "
                + "AND o.order_date >= ? AND o.order_date < ?"
                + (sellerId == null ? "" : " AND o.user_id = ?")
                + " GROUP BY o.payment_method";
        List<Object> args = new ArrayList<>(List.of(from, to));
        if (sellerId != null) {
            args.add(sellerId);
        }
        BigDecimal cash = BigDecimal.ZERO;
        BigDecimal transfer = BigDecimal.ZERO;
        long cashOrders = 0;
        long transferOrders = 0;
        for (Map<String, Object> row : jdbc.queryForList(sql, args.toArray())) {
            BigDecimal amount = (BigDecimal) row.get("amount");
            long orders = ((Number) row.get("orders")).longValue();
            if (InStoreOrder.TRANSFER.equals(row.get("payment_method"))) {
                transfer = amount;
                transferOrders = orders;
            } else {
                cash = amount;
                cashOrders = orders;
            }
        }
        return new PaymentSummary(cash, cashOrders, transfer, transferOrders);
    }

    // Điều kiện WHERE của lịch sử: chỉ đơn tại quầy đã hoàn tất, cộng các bộ lọc người dùng chọn
    private static String where(Filter f, List<Object> args) {
        StringBuilder where = new StringBuilder(" WHERE o.order_type = 'In-Store' AND o.order_status = 'COMPLETED'");
        if (f.keyword() != null) {
            String keyword = "%" + f.keyword().replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%";
            where.append(" AND (o.order_number LIKE ? OR u.full_name LIKE ?)");
            args.add(keyword);
            args.add(keyword);
        }
        if (f.fromDate() != null) {
            where.append(" AND o.order_date >= ?");
            args.add(ShopTime.toUtc(f.fromDate().atStartOfDay()));
        }
        if (f.toDate() != null) {
            where.append(" AND o.order_date < ?");
            args.add(ShopTime.toUtc(f.toDate().plusDays(1).atStartOfDay()));
        }
        if (f.sellerId() != null) {
            where.append(" AND o.user_id = ?");
            args.add(f.sellerId());
        }
        if (f.paymentMethod() != null) {
            where.append(" AND o.payment_method = ?");
            args.add(f.paymentMethod());
        }
        return where.toString();
    }
}
