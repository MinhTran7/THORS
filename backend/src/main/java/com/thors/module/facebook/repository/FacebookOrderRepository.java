package com.thors.module.facebook.repository;

import java.sql.PreparedStatement;
import java.sql.Statement;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Repository;

/**
 * Truy vấn của luồng tạo đơn từ Facebook POS (FacebookService.createOrderFromFacebook).
 * Module Facebook không có bảng riêng (tin nhắn / hội thoại lấy từ Facebook Graph API, giữ trong RAM);
 * đơn được ghi vào bảng orders / order_item dùng chung với module Order.
 * Mọi câu lệnh chạy trong transaction của hàm gọi.
 */
@Repository
public class FacebookOrderRepository {

    private final JdbcTemplate jdbc;

    public FacebookOrderRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** Dữ liệu một đơn Facebook mới (trạng thái chờ xác nhận, chưa thanh toán). */
    public record NewOrder(int actorId, String orderNumber, String status, String paymentMethod,
                           long itemsAmount, Integer promotionId, String promotionName,
                           long promotionDiscountAmount, long shippingFee, long totalAmount,
                           String deliveryName, String deliveryPhone, String deliveryAddress,
                           String facebookPsid) {
    }

    /**
     * Đọc biến thể kèm tên / trạng thái sản phẩm và KHÓA dòng (FOR UPDATE) để hai đơn chốt cùng lúc
     * không giữ quá số hàng có thể bán. Rỗng nếu không có biến thể.
     */
    public Optional<Map<String, Object>> lockVariant(int detailId) {
        List<Map<String, Object>> rows = jdbc.queryForList("""
                SELECT pd.detail_id, pd.product_id, p.product_name, pd.size, pd.color, pd.price, pd.stock_quantity,
                       pd.status AS variant_status, p.status AS product_status
                FROM product_detail pd
                JOIN product p ON p.product_id = pd.product_id
                WHERE pd.detail_id = ?
                FOR UPDATE
                """, detailId);
        return rows.stream().findFirst();
    }

    /** Số hàng của biến thể đang giữ cho các đơn chưa xác nhận (reserved_quantity). */
    public int heldQuantity(int detailId) {
        Integer held = jdbc.queryForObject(
                "SELECT COALESCE(SUM(reserved_quantity), 0) FROM order_item WHERE detail_id = ? AND reserved_quantity > 0",
                Integer.class, detailId);
        return held == null ? 0 : held;
    }

    /**
     * Ghi ai chịu phí ship của đơn Facebook (SHOP / CUSTOMER) - chỉ để xem lại thỏa thuận, không cộng vào tổng đơn.
     * Schema v4: lưu ở shipment.fee_payer của chuyến giao đi (OUTBOUND). Lúc chốt đơn chưa có chuyến nào nên tạo
     * sẵn dòng OUTBOUND (carrier NULL = chưa xử lý giao, như OrderRepository.ensureOutbound), có rồi thì cập nhật.
     */
    public void setShippingPayer(int orderId, String payer) {
        int updated = jdbc.update(
                "UPDATE shipment SET fee_payer = ? WHERE order_id = ? AND direction = 'OUTBOUND'", payer, orderId);
        if (updated == 0) {
            jdbc.update("INSERT INTO shipment (order_id, direction, fee_payer) VALUES (?, 'OUTBOUND', ?)", orderId, payer);
        }
    }

    /** Thêm đơn vào bảng orders, trả order_id vừa tạo. */
    public int insertOrder(NewOrder o) {
        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbc.update(con -> {
            PreparedStatement ps = con.prepareStatement("""
                    INSERT INTO orders (
                        user_id, order_number, order_type, order_date,
                        order_status, payment_method, payment_status,
                        items_amount, promotion_id, promotion_name_snapshot, discount_amount,
                        shipping_fee, total_amount,
                        delivery_name, delivery_phone, delivery_address
                    ) VALUES (
                        ?, ?, 'Online', NOW(),
                        ?, ?, 'UNPAID',
                        ?, ?, ?, ?,
                        ?, ?,
                        ?, ?, ?
                    )
                    """, Statement.RETURN_GENERATED_KEYS);
            // Schema v4: user_id gộp created_by (người chốt đơn); promotion_discount_amount + coupon -> discount_amount;
            // bỏ preparation_status, delivery_lat / delivery_lng (tọa độ chỉ dùng để kiểm tra địa chỉ, không lưu)
            ps.setInt(1, o.actorId());
            ps.setString(2, o.orderNumber());
            ps.setString(3, o.status());
            ps.setString(4, o.paymentMethod());
            ps.setLong(5, o.itemsAmount());
            ps.setObject(6, o.promotionId(), java.sql.Types.INTEGER);
            ps.setString(7, o.promotionName());
            ps.setLong(8, o.promotionDiscountAmount());
            ps.setLong(9, o.shippingFee());
            ps.setLong(10, o.totalAmount());
            ps.setString(11, o.deliveryName());
            ps.setString(12, o.deliveryPhone());
            ps.setString(13, o.deliveryAddress());
            return ps;
        }, keyHolder);
        int orderId = Objects.requireNonNull(keyHolder.getKey(), "Không lấy được mã đơn vừa tạo.").intValue();
        if (o.facebookPsid() != null && !o.facebookPsid().isBlank()) {
            try {
                jdbc.update("UPDATE orders SET facebook_psid = ? WHERE order_id = ?", o.facebookPsid().trim(), orderId);
            } catch (DataAccessException ignored) {
                // DB chưa chạy migration 2026-11-27_order_facebook_psid.sql -> bỏ qua, vẫn tạo đơn bình thường
            }
        }
        return orderId;
    }

    /**
     * Thêm một dòng hàng. KHÔNG trừ tồn kho: chỉ GIỮ hàng (reserved_quantity = qty) cho đơn chờ xác nhận;
     * Owner xác nhận đơn (OrderService.changeStatus) mới trừ kho, hủy / từ chối / hết hạn thì trả lại phần giữ.
     */
    public void insertItem(int orderId, int detailId, Object productName, Object size, Object color,
                           int qty, long unitPrice) {
        jdbc.update("""
                INSERT INTO order_item (order_id, detail_id, product_name_snapshot, size_snapshot,
                                        color_snapshot, quantity, unit_price, reserved_quantity)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                """,
                orderId, detailId, productName, size, color, qty, unitPrice, qty);
    }
}
