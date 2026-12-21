package com.thors.module.order.repository;

import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** Đọc địa chỉ giao của đơn online cho hộp thoại "Giao hàng". */
@Repository
public class DeliveryRepository {
    private final JdbcTemplate db;

    public DeliveryRepository(JdbcTemplate db) {
        this.db = db;
    }

    /**
     * shippingFee: phí ship khách trả (0 = khách trong bán kính tự giao, miễn phí); orderDate: giờ UTC như cột
     * orders.order_date; facebook: đơn tạo từ Facebook Messenger (không qua trang Đặt hàng).
     */
    public record Geo(String address, java.math.BigDecimal shippingFee, java.time.LocalDateTime orderDate,
                      boolean facebook) {}

    /** Thông tin giao của một đơn online; empty nếu không có đơn này. */
    public Optional<Geo> findOnline(int orderId) {
        List<Geo> rows =
                db.query(
                        """
                        SELECT delivery_address, shipping_fee, order_date, facebook_psid IS NOT NULL AS facebook
                        FROM orders WHERE order_id = ? AND order_type = 'Online'""",
                        (rs, i) -> new Geo(rs.getString("delivery_address"), rs.getBigDecimal("shipping_fee"),
                                rs.getObject("order_date", java.time.LocalDateTime.class), rs.getBoolean("facebook")),
                        orderId);
        return rows.stream().findFirst();
    }
}
