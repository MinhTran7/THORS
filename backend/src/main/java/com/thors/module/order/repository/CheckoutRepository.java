package com.thors.module.order.repository;

import com.thors.module.promotion.dto.SalePrice;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Repository;

import java.math.BigDecimal;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.util.List;
import java.util.Map;

/** Câu lệnh SQL của bước đặt hàng: khóa khách, đọc tồn kho, ghi bảng orders và order_item. */
@Repository
public class CheckoutRepository {

    private final JdbcTemplate jdbcTemplate;

    public CheckoutRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    /**
     * Khóa dòng của khách tới hết transaction đặt hàng: hai lần đặt của cùng một khách chạy lần lượt.
     * Phải là câu lệnh ĐẦU TIÊN của transaction (đọc khóa không tạo snapshot), để lần đặt thứ hai đọc giỏ hàng
     * sau khi lần đầu đã commit và xóa món khỏi giỏ -> báo "không còn trong giỏ" thay vì tạo đơn trùng.
     */
    public void lockCustomer(int userId) {
        jdbcTemplate.queryForList("SELECT user_id FROM `user` WHERE user_id = ? FOR UPDATE", Integer.class, userId);
    }

    /**
     * Biến thể + số lượng còn bán được = tồn kho − phần đang giữ cho các đơn chưa xuất kho
     * (order_item.reserved_quantity &gt; 0, cùng cách tính với màn hình Tồn kho).
     * FOR UPDATE: khóa dòng biến thể tới hết transaction đặt hàng, để hai khách đặt cùng lúc
     * không cùng lấy được món cuối cùng.
     */
    public Map<String, Object> findDetailForOrder(int detailId) {
        List<Map<String, Object>> rows = jdbcTemplate.queryForList("""
            SELECT
                pd.detail_id AS detailId,
                p.product_id AS productId,
                p.product_name AS productName,
                pd.size AS size,
                pd.color AS color,
                pd.price AS price,
                GREATEST(
                    pd.stock_quantity - COALESCE((
                        SELECT SUM(oi.reserved_quantity)
                        FROM order_item oi
                        WHERE oi.detail_id = pd.detail_id
                          AND oi.reserved_quantity > 0
                    ), 0),
                    0
                ) AS stock,
                (p.status = 'ACTIVE'
                 AND pd.status = 'ACTIVE'
                 AND pd.online_sales_enabled = 1) AS available
            FROM product_detail pd
            INNER JOIN product p ON p.product_id = pd.product_id
            WHERE pd.detail_id = ?
            FOR UPDATE
            """, detailId);
        return rows.isEmpty() ? null : rows.get(0);
    }

    /**
     * Đơn thanh toán online: giữ hàng trong {@code minutes} phút (tính theo giờ DB). Quá hạn chưa trả thì
     * OrderScheduler chuyển đơn sang EXPIRED và trả lại phần hàng đang giữ.
     */
    public int setPaymentDeadline(int orderId, int minutes) {
        return jdbcTemplate.update(
                "UPDATE orders SET payment_expires_at = DATE_ADD(NOW(), INTERVAL ? MINUTE)"
                        + " WHERE order_id = ? AND order_status = 'AWAITING_PAYMENT'",
                minutes, orderId);
    }

    /**
     * Ghi một dòng vào bảng orders và trả về order_id. COD vào thẳng "Chờ xác nhận"; ONLINE vào "Chờ thanh toán".
     * Tên khuyến mãi được chép lại (snapshot) để sau này sửa / xóa khuyến mãi thì đơn cũ không đổi theo.
     */
    public int insertOrder(String orderNumber, int userId,
                           String deliveryName, String deliveryPhone, String deliveryAddress,
                           BigDecimal itemsAmount, BigDecimal shippingFee, BigDecimal totalAmount,
                           String paymentMethod, Integer promotionId, String promotionName, BigDecimal promotionDiscount) {
        String method = "ONLINE".equalsIgnoreCase(paymentMethod) ? "ONLINE" : "COD";
        String status = "ONLINE".equals(method) ? "AWAITING_PAYMENT" : "PENDING_CONFIRMATION";
        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbcTemplate.update(con -> {
            PreparedStatement ps = con.prepareStatement("""
                INSERT INTO orders
                    (order_number, order_type, user_id, delivery_name, delivery_phone, delivery_address,
                     order_status, total_amount, payment_method, payment_status,
                     items_amount, shipping_fee, promotion_id, promotion_name_snapshot, discount_amount)
                VALUES (?, 'Online', ?, ?, ?, ?,
                        ?, ?, ?, 'UNPAID',
                        ?, ?, ?, ?, ?)
                """, Statement.RETURN_GENERATED_KEYS);
            ps.setString(1, orderNumber);
            ps.setInt(2, userId);
            ps.setString(3, deliveryName);
            ps.setString(4, deliveryPhone);
            ps.setString(5, deliveryAddress);
            ps.setString(6, status);
            ps.setBigDecimal(7, totalAmount);
            ps.setString(8, method);
            ps.setBigDecimal(9, itemsAmount);
            ps.setBigDecimal(10, shippingFee);
            if (promotionId != null) {
                ps.setInt(11, promotionId);
            } else {
                ps.setNull(11, java.sql.Types.INTEGER);
            }
            ps.setString(12, promotionName);
            ps.setBigDecimal(13, promotionDiscount != null ? promotionDiscount : BigDecimal.ZERO);
            return ps;
        }, keyHolder);
        Number key = keyHolder.getKey();
        return key == null ? 0 : key.intValue();
    }

    /**
     * Thêm dòng đơn (giá sau khuyến mãi, giá gốc, khuyến mãi đã áp dụng) và GIỮ luôn số hàng đó
     * (reserved_quantity = quantity) để khách khác không mua được.
     * Phần giữ tự về 0 khi: chủ shop xác nhận (trừ kho thật), đơn bị hủy / từ chối, hoặc hết hạn thanh toán
     * 10 phút (OrderRepository.transition / markStockDeducted).
     */
    public void insertItem(int orderId, int detailId, int quantity, SalePrice price,
                           String productName, String size, String color) {
        jdbcTemplate.update("""
            INSERT INTO order_item
                (order_id, detail_id, quantity, unit_price, original_price, promotion_id,
                 product_name_snapshot, size_snapshot, color_snapshot, reserved_quantity)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            """, orderId, detailId, quantity, price.price(), price.originalPrice(), price.promotionId(),
                productName, size, color, quantity);
    }
}
