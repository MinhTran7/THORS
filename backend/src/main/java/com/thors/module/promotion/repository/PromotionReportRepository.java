package com.thors.module.promotion.repository;

import com.thors.module.promotion.dto.ProductCost;
import com.thors.module.promotion.dto.ProductDiscountReport;
import com.thors.module.promotion.dto.PromotionOrderDetail;
import com.thors.module.promotion.dto.VoucherReport;
import com.thors.module.promotion.service.ShopTime;
import com.thors.module.sales.repository.InStoreSalesRepository;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static com.thors.module.promotion.repository.PromotionRepository.COUNTED_ORDER;

@Repository
public class PromotionReportRepository {

    private final JdbcTemplate jdbc;

    public PromotionReportRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    // Đơn tại quầy chỉ tính khi đã thanh toán xong
    private static final String PAID_IN_STORE = "(o.order_type <> 'In-Store' OR o.order_status = 'COMPLETED')";

    private static final String CHANNEL = "CASE WHEN o.order_type = 'In-Store' THEN 'In-Store'"
            + " WHEN u.role = 'CUSTOMER' THEN 'Online' ELSE 'Facebook' END";

    // Các đơn đã dùng mã giảm giá, mới nhất trước
    public List<VoucherReport.Order> findOrders(int promotionId) {
        return jdbc.query("""
                SELECT o.order_id, o.order_number, o.order_date, COALESCE(u.full_name, o.delivery_name) AS customer_name,
                       o.items_amount, o.discount_amount, o.total_amount, o.order_status
                FROM orders o
                LEFT JOIN `user` u ON u.user_id = o.user_id
                WHERE o.promotion_id = ?
                ORDER BY o.order_date DESC, o.order_id DESC
                """, (rs, i) -> new VoucherReport.Order(rs.getInt("order_id"), rs.getString("order_number"),
                        ShopTime.fromUtc(rs.getObject("order_date", LocalDateTime.class)), rs.getString("customer_name"),
                        rs.getBigDecimal("items_amount"), rs.getBigDecimal("discount_amount"),
                        rs.getBigDecimal("total_amount"), rs.getString("order_status")),
                promotionId);
    }

    // Các đơn có sản phẩm được giảm bởi khuyến mãi này (lọc theo kênh bán nếu có)
    public List<ProductDiscountReport.Order> findSaleOrders(int promotionId, String channel) {
        return jdbc.query("""
                SELECT o.order_id, o.order_number, %1$s AS channel, o.order_date,
                       SUM(oi.quantity) AS quantity,
                       SUM(COALESCE(oi.original_price, oi.unit_price) * oi.quantity) AS original_amount,
                       SUM(oi.unit_price * oi.quantity) AS revenue
                FROM order_item oi
                JOIN orders o ON o.order_id = oi.order_id
                JOIN `user` u ON u.user_id = o.user_id
                WHERE oi.promotion_id = ? AND o.%2$s AND %3$s AND (? IS NULL OR %1$s = ?)
                GROUP BY o.order_id, o.order_number, channel, o.order_date
                ORDER BY o.order_date DESC, o.order_id DESC
                """.formatted(CHANNEL, COUNTED_ORDER, PAID_IN_STORE), (rs, i) -> new ProductDiscountReport.Order(rs.getInt("order_id"),
                        rs.getString("order_number"), rs.getString("channel"),
                        ShopTime.fromUtc(rs.getObject("order_date", LocalDateTime.class)), rs.getInt("quantity"),
                        rs.getBigDecimal("original_amount"),
                        rs.getBigDecimal("original_amount").subtract(rs.getBigDecimal("revenue")),
                        rs.getBigDecimal("revenue")),
                promotionId, channel, channel);
    }

    // Chi tiết một đơn dùng khuyến mãi
    public Optional<PromotionOrderDetail> findOrderDetail(int promotionId, int orderId) {
        return jdbc.query("""
                SELECT o.order_id, o.order_number, %s AS channel, o.order_date, o.order_status, o.items_amount,
                       IF(o.promotion_id IS NULL, 0, o.discount_amount) AS voucher_discount,
                       IF(o.promotion_id IS NULL, o.discount_amount, 0) AS other_discount,
                       o.shipping_fee, o.total_amount,
                       IF(o.order_type = 'Online', COALESCE(u.full_name, o.delivery_name), o.delivery_name) AS customer_name
                FROM orders o
                LEFT JOIN `user` u ON u.user_id = o.user_id
                WHERE o.order_id = ? AND %s
                  AND (o.promotion_id = ?
                       OR EXISTS (SELECT 1 FROM order_item oi WHERE oi.order_id = o.order_id AND oi.promotion_id = ?))
                """.formatted(CHANNEL, PAID_IN_STORE), (rs, i) -> new PromotionOrderDetail(rs.getInt("order_id"), rs.getString("order_number"),
                        rs.getString("channel"), ShopTime.fromUtc(rs.getObject("order_date", LocalDateTime.class)),
                        rs.getString("customer_name"), rs.getString("order_status"), rs.getBigDecimal("items_amount"),
                        rs.getBigDecimal("voucher_discount"), rs.getBigDecimal("other_discount"),
                        rs.getBigDecimal("shipping_fee"), rs.getBigDecimal("total_amount"),
                        findOrderLines(promotionId, orderId)),
                orderId, promotionId, promotionId).stream().findFirst();
    }

    // Các dòng hàng của đơn, kèm ảnh đúng màu đã bán
    private List<PromotionOrderDetail.Line> findOrderLines(int promotionId, int orderId) {
        Map<Integer, List<String>> images = new HashMap<>();
        jdbc.query("""
                SELECT m.owner_id AS product_id, m.url FROM media m
                WHERE m.owner_type = 'PRODUCT' AND m.deleted_at IS NULL AND m.owner_id IN (
                    SELECT pd.product_id FROM order_item oi JOIN product_detail pd ON pd.detail_id = oi.detail_id
                    WHERE oi.order_id = ?)
                ORDER BY m.is_primary DESC, m.media_id ASC
                """, rs -> {
                    images.computeIfAbsent(rs.getInt("product_id"), k -> new ArrayList<>()).add(rs.getString("url"));
                }, orderId);
        return jdbc.query("""
                SELECT oi.product_name_snapshot, oi.size_snapshot, oi.color_snapshot, oi.quantity, oi.original_price,
                       oi.unit_price, oi.promotion_id <=> ? AS promoted, pd.product_id, p.description
                FROM order_item oi
                LEFT JOIN product_detail pd ON pd.detail_id = oi.detail_id
                LEFT JOIN product p ON p.product_id = pd.product_id
                WHERE oi.order_id = ?
                ORDER BY oi.order_item_id
                """, (rs, i) -> new PromotionOrderDetail.Line(rs.getString("product_name_snapshot"),
                        rs.getString("size_snapshot"), rs.getString("color_snapshot"), rs.getInt("quantity"),
                        rs.getBigDecimal("original_price"), rs.getBigDecimal("unit_price"), rs.getBoolean("promoted"),
                        InStoreSalesRepository.colorImage(images.getOrDefault(rs.getInt("product_id"), List.of()),
                                rs.getString("description"), rs.getString("color_snapshot"))),
                promotionId, orderId);
    }

    // Giá nhập của từng sản phẩm theo lần nhập kho gần nhất của mỗi biến thể:
    // khoảng giá nhập (thấp nhất - cao nhất) và cặp giá bán / giá nhập của từng biến thể đang bán
    public List<ProductCost> findProductCosts() {
        Map<Integer, List<BigDecimal>> costs = new LinkedHashMap<>();
        Map<Integer, List<ProductCost.VariantCost>> variants = new HashMap<>();
        jdbc.query("""
                SELECT pd.product_id, pd.status, pd.price, c.unit_price AS cost
                FROM (SELECT i.detail_id, i.unit_price,
                             ROW_NUMBER() OVER (PARTITION BY i.detail_id
                                                ORDER BY r.confirmed_at DESC, r.receipt_id DESC, i.receipt_item_id DESC) AS rn
                      FROM stock_receipt_item i
                      JOIN stock_receipt r ON r.receipt_id = i.receipt_id
                      WHERE r.receipt_type = 'RECEIPT' AND r.status = 'CONFIRMED') c
                JOIN product_detail pd ON pd.detail_id = c.detail_id
                WHERE c.rn = 1
                ORDER BY pd.product_id, pd.detail_id
                """, rs -> {
            int productId = rs.getInt("product_id");
            BigDecimal price = rs.getBigDecimal("price");
            BigDecimal cost = rs.getBigDecimal("cost");
            costs.computeIfAbsent(productId, k -> new ArrayList<>()).add(cost);
            if ("ACTIVE".equals(rs.getString("status")) && price != null) {
                variants.computeIfAbsent(productId, k -> new ArrayList<>()).add(new ProductCost.VariantCost(price, cost));
            }
        });
        return costs.entrySet().stream()
                .map(e -> new ProductCost(e.getKey(),
                        e.getValue().stream().min(BigDecimal::compareTo).orElse(null),
                        e.getValue().stream().max(BigDecimal::compareTo).orElse(null),
                        variants.getOrDefault(e.getKey(), List.of())))
                .toList();
    }
}
