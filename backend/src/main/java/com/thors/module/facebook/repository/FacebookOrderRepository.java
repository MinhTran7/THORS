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
    /** Hạn thanh toán của đơn chuyển khoản: quá hạn chưa trả thì tự hủy, mã PayOS cũng hết hiệu lực cùng lúc. */
    public void setPaymentDeadline(int orderId, int hours) {
        jdbc.update("UPDATE orders SET payment_expires_at = DATE_ADD(NOW(), INTERVAL ? HOUR) WHERE order_id = ?",
                hours, orderId);
    }

    /** Đơn Facebook chuyển khoản đang chờ xác nhận và người đứng tên xác nhận khi khách đã trả tiền. */
    public record PendingTransfer(int orderId, int actorId) {}

    /** Đơn Facebook chuyển khoản đã quá số phút chờ mà khách chưa trả, cần nhắc người tạo đơn. */
    public record UnpaidReminder(int orderId, String orderNumber, long totalAmount, int actorId) {}

    /**
     * Đơn Facebook chuyển khoản tạo từ {@code minutes} phút trước trở lên mà khách vẫn chưa trả, đơn còn "Chờ xác nhận"
     * và còn hạn giữ đơn; bỏ các đơn đã có thông báo nhắc (cùng tiêu đề {@code title}) để mỗi đơn chỉ nhắc một lần,
     * kể cả sau khi khởi động lại server. Người nhận chọn như {@link #pendingFacebookTransfers()}.
     */
    public List<UnpaidReminder> unpaidTransfersToRemind(int minutes, String title) {
        return jdbc.query(
                """
                SELECT o.order_id, o.order_number, o.total_amount,
                       COALESCE(
                         CASE WHEN u.account_status = 'ACTIVE' AND u.role IN ('OWNER','FAMILY_MEMBER') THEN u.user_id END,
                         (SELECT w.user_id FROM `user` w WHERE w.role = 'OWNER' AND w.account_status = 'ACTIVE'
                           ORDER BY w.user_id LIMIT 1)) AS actor_id
                FROM orders o LEFT JOIN `user` u ON u.user_id = o.user_id
                WHERE o.order_type = 'Online' AND o.facebook_psid IS NOT NULL
                  AND o.order_status = 'PENDING_CONFIRMATION' AND o.payment_method = 'ONLINE'
                  AND o.payment_status <> 'PAID'
                  AND o.order_date <= NOW() - INTERVAL ? MINUTE
                  AND o.payment_expires_at >= NOW()
                  AND NOT EXISTS (SELECT 1 FROM notification n
                                  WHERE n.related_entity_type = 'ORDER' AND n.related_entity_id = o.order_id
                                    AND n.title = ?)
                """,
                (rs, i) -> new UnpaidReminder(rs.getInt("order_id"), rs.getString("order_number"),
                        rs.getLong("total_amount"), rs.getInt("actor_id")),
                minutes, title)
                .stream().filter(r -> r.actorId() > 0).toList();
    }

    /**
     * Đơn Facebook chuyển khoản còn "Chờ xác nhận": đã trả tiền (PAID) hoặc còn hạn thanh toán (chỉ đơn có hạn
     * payment_expires_at, đơn cũ trước quy tắc này không hỏi PayOS mãi). Người xác nhận là người đã chốt đơn nếu
     * còn hoạt động và là chủ shop / người nhà; không thì lấy chủ shop đang hoạt động. Không có ai thì bỏ qua đơn.
     */
    public List<PendingTransfer> pendingFacebookTransfers() {
        return jdbc.query(
                """
                SELECT o.order_id,
                       COALESCE(
                         CASE WHEN u.account_status = 'ACTIVE' AND u.role IN ('OWNER','FAMILY_MEMBER') THEN u.user_id END,
                         (SELECT w.user_id FROM `user` w WHERE w.role = 'OWNER' AND w.account_status = 'ACTIVE'
                           ORDER BY w.user_id LIMIT 1)) AS actor_id
                FROM orders o LEFT JOIN `user` u ON u.user_id = o.user_id
                WHERE o.order_type = 'Online' AND o.facebook_psid IS NOT NULL
                  AND o.order_status = 'PENDING_CONFIRMATION' AND o.payment_method = 'ONLINE'
                  AND (o.payment_status = 'PAID' OR o.payment_expires_at >= NOW())
                """,
                (rs, i) -> new PendingTransfer(rs.getInt("order_id"), rs.getInt("actor_id")))
                .stream().filter(p -> p.actorId() > 0).toList();
    }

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

    /**
     * Thông tin giao hàng của đơn Facebook gần nhất của khách (theo psid), để lần sau chọn khách là tự điền lại
     * tên / SĐT / địa chỉ. Rỗng nếu khách chưa từng có đơn.
     */
    public Optional<Map<String, Object>> lastDelivery(String psid) {
        return jdbc.queryForList("""
                SELECT order_number, delivery_name, delivery_phone, delivery_address
                FROM orders
                WHERE facebook_psid = ? AND order_type = 'Online'
                  AND delivery_address IS NOT NULL AND delivery_address <> ''
                ORDER BY order_id DESC
                LIMIT 1
                """, psid).stream().findFirst();
    }

    // ==========================================
    // HÓA ĐƠN ĐANG SOẠN (NHÁP) - GIỮ HÀNG TRƯỚC KHI CHỐT
    // ==========================================
    // Mỗi khách Facebook (psid) có tối đa 1 đơn nháp: orders.request_key = 'fb-draft:<psid>', loại In-Store,
    // AWAITING_PAYMENT, giống hóa đơn chờ 'pos-draft:' của bán tại quầy (không hiện ở danh sách đơn / doanh thu,
    // không bị tác vụ hủy đơn online quá hạn đụng vào). Dòng hàng giữ bằng order_item.reserved_quantity.
    // orders.order_date = lần sửa cuối, dùng để tự nhả nháp bị bỏ quên (deleteExpiredDrafts).

    /** Tiền tố request_key của đơn nháp Facebook. */
    public static final String DRAFT_KEY = "fb-draft:";

    /** Đơn nháp của khách, KHÓA dòng tới hết transaction (hai lần lưu cùng lúc không giữ chồng hàng). */
    public Optional<Integer> lockDraft(String key) {
        return jdbc.queryForList("SELECT order_id FROM orders WHERE request_key = ? FOR UPDATE", Integer.class, key)
                .stream().findFirst();
    }

    /** Tạo đơn nháp rỗng (tiền = 0, chưa có dòng hàng), trả order_id. */
    public int insertDraft(int actorId, String orderNumber, String key) {
        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbc.update(con -> {
            PreparedStatement ps = con.prepareStatement("""
                    INSERT INTO orders (user_id, order_number, order_type, order_date, order_status,
                                        payment_method, payment_status, items_amount, discount_amount,
                                        shipping_fee, total_amount, request_key)
                    VALUES (?, ?, 'In-Store', NOW(), 'AWAITING_PAYMENT', 'CASH', 'UNPAID', 0, 0, 0, 0, ?)
                    """, Statement.RETURN_GENERATED_KEYS);
            ps.setInt(1, actorId);
            ps.setString(2, orderNumber);
            ps.setString(3, key);
            return ps;
        }, keyHolder);
        return Objects.requireNonNull(keyHolder.getKey(), "Không lấy được mã đơn nháp vừa tạo.").intValue();
    }

    /** Vừa sửa nháp: tính lại hạn giữ từ bây giờ. */
    public void touchDraft(int orderId) {
        jdbc.update("UPDATE orders SET order_date = NOW() WHERE order_id = ?", orderId);
    }

    /**
     * Ghi thông tin đang soạn vào nháp (dùng sẵn các cột giao hàng / thanh toán của orders): cắt theo độ dài cột;
     * mã giảm giá không tồn tại thì để trống (khỏi lỗi khóa ngoại); tổng tiền nháp = phí ship (chưa tính món).
     */
    public void updateDraftInfo(int orderId, String name, String phone, String address, String paymentMethod,
                                Integer promotionId, long shippingFee) {
        jdbc.update("""
                UPDATE orders
                SET delivery_name = LEFT(?, 100), delivery_phone = LEFT(?, 15), delivery_address = LEFT(?, 255),
                    payment_method = ?, shipping_fee = ?, total_amount = ?,
                    promotion_id = (SELECT p.promotion_id FROM promotion p WHERE p.promotion_id = ?)
                WHERE order_id = ?
                """, name, phone, address, paymentMethod, shippingFee, shippingFee, promotionId, orderId);
    }

    /** Thông tin đang soạn đã lưu trong nháp của khách (rỗng nếu không có nháp). */
    public Optional<Map<String, Object>> draftInfo(String key) {
        return jdbc.queryForList("""
                SELECT delivery_name, delivery_phone, delivery_address, payment_method, promotion_id, shipping_fee
                FROM orders WHERE request_key = ?
                """, key).stream().findFirst();
    }

    /** Bỏ mọi dòng hàng của nháp (nhả hàng đang giữ) để ghi lại từ đầu. */
    public void clearDraftItems(int orderId) {
        jdbc.update("DELETE FROM order_item WHERE order_id = ?", orderId);
    }

    /** Xóa hẳn đơn nháp cùng các dòng hàng (nhả toàn bộ hàng đang giữ). */
    public void deleteDraft(int orderId) {
        clearDraftItems(orderId);
        jdbc.update("DELETE FROM orders WHERE order_id = ? AND request_key LIKE 'fb-draft:%'", orderId);
    }

    /** Các dòng hàng đang giữ trong nháp của khách (không khóa). */
    public List<Map<String, Object>> draftItems(String key) {
        return jdbc.queryForList("""
                SELECT oi.detail_id, pd.product_id, oi.product_name_snapshot AS product_name,
                       oi.size_snapshot AS size, oi.color_snapshot AS color, oi.unit_price, oi.quantity
                FROM order_item oi
                JOIN orders o ON o.order_id = oi.order_id
                JOIN product_detail pd ON pd.detail_id = oi.detail_id
                WHERE o.request_key = ?
                ORDER BY oi.order_item_id
                """, key);
    }

    /** Tồn kho hiện tại của biến thể (không khóa); rỗng nếu không có biến thể. */
    public Optional<Integer> stockOf(int detailId) {
        return jdbc.queryForList("SELECT stock_quantity FROM product_detail WHERE detail_id = ?", Integer.class, detailId)
                .stream().findFirst();
    }

    /** Nhả các đơn nháp không ai sửa quá {@code minutes} phút. Trả số nháp đã xóa. */
    public int deleteExpiredDrafts(int minutes) {
        String expired = "o.request_key LIKE 'fb-draft:%' AND o.order_date < NOW() - INTERVAL ? MINUTE";
        jdbc.update("DELETE oi FROM order_item oi JOIN orders o ON o.order_id = oi.order_id WHERE " + expired, minutes);
        return jdbc.update("DELETE o FROM orders o WHERE " + expired, minutes);
    }
}
