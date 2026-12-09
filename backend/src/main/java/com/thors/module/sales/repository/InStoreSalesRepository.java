package com.thors.module.sales.repository;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.thors.module.promotion.service.ShopTime;
import com.thors.module.sales.dto.InStoreSaleDetailResponse;
import com.thors.module.sales.dto.InStoreSalePageResponse;
import com.thors.module.sales.dto.PaymentSummary;
import com.thors.module.sales.dto.SellerOption;
import com.thors.module.sales.entity.InStoreOrder;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import jakarta.persistence.PersistenceContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.math.BigDecimal;
import java.text.Normalizer;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

@Repository
public class InStoreSalesRepository {

    private static final ObjectMapper JSON = new ObjectMapper();

    private static final String HELD = "(SELECT COALESCE(SUM(reserved_quantity), 0) FROM order_item WHERE detail_id = pd.detail_id)";

    @PersistenceContext
    private EntityManager em;

    private final JdbcTemplate jdbc;

    public InStoreSalesRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public record Filter(String keyword, LocalDate fromDate, LocalDate toDate, Integer sellerId, String paymentMethod) {
    }

    public record VariantStock(BigDecimal price, int available) {
    }

    public record Variant(int detailId, int productId, String productName, String size, String color, BigDecimal price,
                          int stockQuantity, int held, int defective, boolean active) {
        public int available() {
            return stockQuantity - held - defective;
        }

        public Variant withDefective(int count) {
            return new Variant(detailId, productId, productName, size, color, price, stockQuantity, held, count, active);
        }

        public Variant releasing(int ownHeld) {
            return new Variant(detailId, productId, productName, size, color, price, stockQuantity, held - ownHeld, defective, active);
        }
    }

    // Lưu đơn mới (đơn đã có trong DB thì JPA tự cập nhật khi kết thúc giao dịch)
    public void save(InStoreOrder order) {
        if (order.orderId() == null) {
            em.persist(order);
        }
    }

    // Xóa đơn cùng các dòng hàng của nó (dùng cho hóa đơn chờ)
    public void delete(InStoreOrder order) {
        em.remove(order);
    }

    // Ghi ngay các thay đổi JPA xuống DB, để các câu SQL tự viết phía sau đọc được dữ liệu mới
    public void flush() {
        em.flush();
    }

    // Lấy và khóa một đơn tại quầy theo mã đơn
    public Optional<InStoreOrder> lockById(int orderId) {
        return em.createQuery("SELECT o FROM InStoreOrder o WHERE o.orderId = :id AND o.orderType = 'In-Store'", InStoreOrder.class)
                .setParameter("id", orderId)
                .setLockMode(LockModeType.PESSIMISTIC_WRITE)
                .getResultStream().findFirst();
    }

    // Lấy và khóa hóa đơn chờ của một tab theo draftKey
    public Optional<InStoreOrder> lockDraft(String draftKey) {
        return em.createQuery("SELECT o FROM InStoreOrder o WHERE o.requestKey = :key", InStoreOrder.class)
                .setParameter("key", InStoreOrder.DRAFT_KEY + draftKey)
                .setLockMode(LockModeType.PESSIMISTIC_WRITE)
                .getResultStream().findFirst();
    }

    // Lấy và khóa các hóa đơn chờ không được cập nhật từ trước mốc "before" (giờ UTC)
    public List<InStoreOrder> lockIdleDrafts(LocalDateTime before) {
        return em.createQuery("SELECT o FROM InStoreOrder o WHERE o.requestKey LIKE :prefix AND o.orderDate < :before",
                        InStoreOrder.class)
                .setParameter("prefix", InStoreOrder.DRAFT_KEY + "%")
                .setParameter("before", before)
                .setLockMode(LockModeType.PESSIMISTIC_WRITE)
                .getResultList();
    }

    // Các đơn đang chờ chuyển khoản đã quá hạn giữ hàng (đơn cũ chưa có hạn thì tính từ lúc tạo)
    public List<ExpiredTransfer> findExpiredTransfers(LocalDateTime now, LocalDateTime createdBefore) {
        String sql = "SELECT order_id, user_id FROM orders WHERE order_type = 'In-Store' AND order_status = 'AWAITING_PAYMENT' "
                + "AND request_key LIKE ? AND (payment_expires_at < ? OR (payment_expires_at IS NULL AND order_date < ?))";
        return jdbc.query(sql, (rs, i) -> new ExpiredTransfer(rs.getInt("order_id"), rs.getInt("user_id")),
                InStoreOrder.SALE_KEY + "%", now, createdBefore);
    }

    public record ExpiredTransfer(int orderId, int sellerId) {
    }

    // Tìm đơn đã tạo từ lần bấm thanh toán trước (cùng requestId)
    public Optional<InStoreOrder> findByRequestId(String requestId) {
        return em.createQuery("SELECT o FROM InStoreOrder o WHERE o.requestKey = :key", InStoreOrder.class)
                .setParameter("key", InStoreOrder.SALE_KEY + requestId)
                .getResultStream().findFirst();
    }

    // Mã đơn đã có ai dùng chưa
    public boolean existsByOrderNumber(String orderNumber) {
        return !em.createQuery("SELECT o.orderId FROM InStoreOrder o WHERE o.orderNumber = :number", Integer.class)
                .setParameter("number", orderNumber)
                .getResultList().isEmpty();
    }

    // Đơn này có phải hóa đơn chờ (chưa thanh toán, chỉ đang giữ hàng) không
    public boolean isDraft(int orderId) {
        return !em.createQuery("SELECT o.orderId FROM InStoreOrder o WHERE o.orderId = :id AND o.requestKey LIKE :prefix", Integer.class)
                .setParameter("id", orderId)
                .setParameter("prefix", InStoreOrder.DRAFT_KEY + "%")
                .getResultList().isEmpty();
    }

    // Lấy và khóa một biến thể để bán: giá, tồn, số đang giữ cho các đơn, còn bán không
    public Optional<Variant> lockVariant(int detailId) {
        String sql = "SELECT pd.detail_id, pd.product_id, p.product_name, pd.size, pd.color, pd.price, pd.stock_quantity, "
                + HELD + " AS held, pd.status = 'ACTIVE' AND p.status = 'ACTIVE' AS active "
                + "FROM product_detail pd JOIN product p ON p.product_id = pd.product_id "
                + "WHERE pd.detail_id = ? FOR UPDATE";
        return jdbc.query(sql, (rs, i) -> new Variant(rs.getInt("detail_id"), rs.getInt("product_id"), rs.getString("product_name"),
                rs.getString("size"), rs.getString("color"), rs.getBigDecimal("price"), rs.getInt("stock_quantity"),
                rs.getInt("held"), 0, rs.getBoolean("active")), detailId).stream().findFirst();
    }

    // Giá gốc và số còn bán được (tồn trừ số đang giữ) của các biến thể trong một sản phẩm
    public Map<Integer, VariantStock> findVariantStocks(int productId) {
        String sql = "SELECT pd.detail_id, pd.price, GREATEST(pd.stock_quantity - " + HELD + ", 0) AS available "
                + "FROM product_detail pd WHERE pd.product_id = ? AND pd.price IS NOT NULL";
        Map<Integer, VariantStock> result = new LinkedHashMap<>();
        jdbc.query(sql, rs -> {
            result.put(rs.getInt("detail_id"), new VariantStock(rs.getBigDecimal("price"), rs.getInt("available")));
        }, productId);
        return result;
    }

    // Ghi một lần thanh toán tiền mặt thành công
    public void insertCashPayment(int orderId, BigDecimal amount, LocalDateTime paidAt) {
        String sql = "INSERT INTO payment (order_id, payment_status, amount, paid_at) VALUES (?, 'SUCCESS', ?, ?)";
        jdbc.update(sql, orderId, amount, paidAt);
    }

    // Đánh dấu các lần chuyển khoản đang chờ của đơn là thất bại (khi người bán hủy)
    public void failPendingPayments(int orderId, String reason) {
        String sql = "UPDATE payment SET payment_status = 'FAILED', failure_reason = ? WHERE order_id = ? AND payment_status = 'PENDING'";
        jdbc.update(sql, reason, orderId);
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

    // Ảnh đang dùng của các sản phẩm có trong hóa đơn, theo từng sản phẩm, ảnh chính đứng đầu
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
        if (description != null && description.trim().startsWith("{")) {
            try {
                JsonNode imageColors = JSON.readTree(description).path("imageColors");
                for (String url : images) {
                    if (!colorKey(color).isEmpty() && colorKey(color).equals(colorKey(imageColors.path(url).asText("")))) {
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

    // Những người từng bán tại quầy (cho bộ lọc lịch sử)
    public List<SellerOption> findSellers() {
        String sql = "SELECT DISTINCT u.user_id, u.full_name FROM orders o JOIN `user` u ON u.user_id = o.user_id "
                + "WHERE o.order_type = 'In-Store' AND o.order_status = 'COMPLETED' ORDER BY u.full_name";
        return jdbc.query(sql, (rs, i) -> new SellerOption(rs.getInt("user_id"), rs.getString("full_name")));
    }

    // Tiền thu từ đơn tại quầy đã hoàn tất, chia theo tiền mặt / chuyển khoản trong khoảng [from, to), đã trừ tiền hoàn;
    // sellerId = null thì tính cả cửa hàng
    public PaymentSummary paymentSummary(LocalDateTime from, LocalDateTime to, Integer sellerId) {
        String sql = "SELECT o.payment_method, COUNT(*) AS orders, "
                + "SUM(o.total_amount - (SELECT COALESCE(SUM(p.refunded_amount), 0) FROM payment p WHERE p.order_id = o.order_id)) AS amount "
                + "FROM orders o WHERE o.order_type = 'In-Store' AND o.order_status = 'COMPLETED' "
                + "AND o.payment_status IN ('PAID', 'REFUND_PENDING', 'PARTIALLY_REFUNDED', 'REFUNDED') "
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
        String where = " WHERE o.order_type = 'In-Store' AND o.order_status = 'COMPLETED'";
        if (f.keyword() != null) {
            String keyword = "%" + f.keyword().replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%";
            where += " AND (o.order_number LIKE ? OR u.full_name LIKE ?)";
            args.add(keyword);
            args.add(keyword);
        }
        if (f.fromDate() != null) {
            where += " AND o.order_date >= ?";
            args.add(ShopTime.toUtc(f.fromDate().atStartOfDay()));
        }
        if (f.toDate() != null) {
            where += " AND o.order_date < ?";
            args.add(ShopTime.toUtc(f.toDate().plusDays(1).atStartOfDay()));
        }
        if (f.sellerId() != null) {
            where += " AND o.user_id = ?";
            args.add(f.sellerId());
        }
        if (f.paymentMethod() != null) {
            where += " AND o.payment_method = ?";
            args.add(f.paymentMethod());
        }
        return where;
    }
}
