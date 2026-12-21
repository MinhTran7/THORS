package com.thors.module.payment.repository;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class PaymentRepository {

    private final JdbcTemplate db;

    public PaymentRepository(JdbcTemplate db) {
        this.db = db;
    }

    public record PaymentRecord(
            int paymentId,
            int orderId,
            String transactionRef,
            String paymentMethod,
            String paymentStatus,
            long amount,
            LocalDateTime attemptedAt,
            String provider,
            LocalDateTime paidAt,
            String failureReason
    ) {}

    public record OrderPayable(
            int orderId,
            String orderNumber,
            int userId,
            long totalAmount,
            String paymentStatus,
            String orderStatus,
            String paymentMethod,
            String deliveryName,
            String deliveryPhone,
            String deliveryAddress
    ) {}

    /** Đơn Facebook chuyển khoản còn chờ khách trả tiền (để mở lại hộp mã QR, kể cả sau khi tải lại trang). */
    public record PendingTransfer(int orderId, String orderNumber, long totalAmount) {}

    public record OrderItemSimple(
            String name,
            int quantity,
            long price
    ) {}

    /**
     * Số giây còn lại tới hạn thanh toán (tính bằng giờ DB để không lệch múi giờ); rỗng nếu đơn không có hạn.
     * Âm = đã quá hạn.
     */
    public Optional<Long> secondsUntilPaymentDeadline(int orderId) {
        List<Long> rows = db.query(
                "SELECT TIMESTAMPDIFF(SECOND, NOW(), payment_expires_at) AS left_seconds FROM orders"
                        + " WHERE order_id = ? AND payment_expires_at IS NOT NULL",
                (rs, i) -> rs.getLong("left_seconds"),
                orderId);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    /**
     * Chỉ xét ĐƠN MỚI NHẤT của khách Messenger: đơn đó là chuyển khoản, còn "Chờ xác nhận", chưa trả và còn hạn giữ đơn thì
     * trả về; đơn mới nhất đã trả / đã hủy / là COD thì rỗng (không mở lại mã của các đơn cũ hơn còn treo).
     */
    public Optional<PendingTransfer> findPendingFacebookTransfer(String psid) {
        List<PendingTransfer> rows = db.query(
                """
                SELECT order_id, order_number, total_amount, order_status, payment_method, payment_status,
                       COALESCE(payment_expires_at >= NOW(), 0) AS still_open
                FROM orders
                WHERE order_type = 'Online' AND facebook_psid = ?
                ORDER BY order_id DESC LIMIT 1
                """,
                (rs, i) -> "PENDING_CONFIRMATION".equals(rs.getString("order_status"))
                                && "ONLINE".equalsIgnoreCase(rs.getString("payment_method"))
                                && !"PAID".equalsIgnoreCase(rs.getString("payment_status"))
                                && rs.getInt("still_open") == 1
                        ? new PendingTransfer(rs.getInt("order_id"), rs.getString("order_number"), rs.getLong("total_amount"))
                        : null,
                psid);
        return rows.isEmpty() || rows.get(0) == null ? Optional.empty() : Optional.of(rows.get(0));
    }

    public Optional<OrderPayable> findOrderPayable(int orderId) {
        String sql = """
            SELECT order_id, order_number, user_id, total_amount, payment_status,
                   order_status, payment_method, delivery_name, delivery_phone, delivery_address
            FROM orders
            WHERE order_id = ?
        """;
        try {
            OrderPayable order = db.queryForObject(sql, (rs, i) -> new OrderPayable(
                    rs.getInt("order_id"),
                    rs.getString("order_number"),
                    rs.getInt("user_id"),
                    rs.getLong("total_amount"),
                    rs.getString("payment_status"),
                    rs.getString("order_status"),
                    rs.getString("payment_method"),
                    rs.getString("delivery_name"),
                    rs.getString("delivery_phone"),
                    rs.getString("delivery_address")
            ), orderId);
            return Optional.ofNullable(order);
        } catch (EmptyResultDataAccessException e) {
            return Optional.empty();
        }
    }

    public List<OrderItemSimple> findOrderItems(int orderId) {
        String sql = """
            SELECT product_name_snapshot, quantity, unit_price
            FROM order_item
            WHERE order_id = ?
        """;
        return db.query(sql, (rs, i) -> new OrderItemSimple(
                rs.getString("product_name_snapshot"),
                rs.getInt("quantity"),
                rs.getLong("unit_price")
        ), orderId);
    }

    /** Mã QR / link PayOS đã tạo cho một lần thử thanh toán, để mở lại đúng mã đó thay vì tạo mã mới. */
    public record SavedLink(
            String transactionRef,
            long amount,
            String checkoutUrl,
            String qrCode,
            String accountNumber,
            String accountName,
            String bin
    ) {}

    /**
     * Link PayOS gần nhất của đơn còn đang chờ thanh toán (PENDING) và đã lưu mã QR.
     * Rỗng nếu chưa có, hoặc DB chưa chạy migration 2026-12-09_payment_link_reuse.sql (khi đó tạo mã mới như cũ).
     */
    public Optional<SavedLink> findLatestPendingLink(int orderId) {
        String sql = """
            SELECT transaction_ref, amount, link_checkout_url, link_qr_code,
                   link_account_number, link_account_name, link_bank_bin
            FROM payment
            WHERE order_id = ? AND provider = 'PAYOS' AND payment_status = 'PENDING'
              AND transaction_ref IS NOT NULL AND link_qr_code IS NOT NULL
            ORDER BY payment_id DESC
            LIMIT 1
        """;
        try {
            List<SavedLink> rows = db.query(sql, (rs, i) -> new SavedLink(
                    rs.getString("transaction_ref"),
                    rs.getLong("amount"),
                    rs.getString("link_checkout_url"),
                    rs.getString("link_qr_code"),
                    rs.getString("link_account_number"),
                    rs.getString("link_account_name"),
                    rs.getString("link_bank_bin")
            ), orderId);
            return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
        } catch (org.springframework.jdbc.BadSqlGrammarException e) {
            return Optional.empty();
        }
    }

    /** Lưu link và mã QR PayOS vừa tạo. Bỏ qua nếu DB chưa có các cột link_* (chưa chạy migration). */
    public void saveLinkDetails(String transactionRef, String checkoutUrl, String qrCode,
                                String accountNumber, String accountName, String bin) {
        try {
            db.update(
                    "UPDATE payment SET link_checkout_url = ?, link_qr_code = ?, link_account_number = ?,"
                            + " link_account_name = ?, link_bank_bin = ? WHERE transaction_ref = ?",
                    checkoutUrl, qrCode, accountNumber, accountName, bin, transactionRef);
        } catch (org.springframework.jdbc.BadSqlGrammarException e) {
            // chưa chạy migration: không lưu được, lần sau sẽ tạo mã mới như trước
        }
    }

    public void insertPaymentAttempt(int orderId, String transactionRef, long amount, String provider) {
        String sql = """
            INSERT INTO payment (order_id, transaction_ref, payment_status, amount, provider, attempted_at)
            VALUES (?, ?, 'PENDING', ?, ?, NOW())
        """;
        db.update(sql, orderId, transactionRef, amount, provider);
    }

    public Optional<PaymentRecord> findByTransactionRef(String transactionRef) {
        String sql = """
            SELECT p.payment_id, p.order_id, p.transaction_ref, o.payment_method, p.payment_status,
                   p.amount, p.attempted_at, p.provider, p.paid_at, p.failure_reason
            FROM payment p
            JOIN orders o ON o.order_id = p.order_id
            WHERE p.transaction_ref = ?
        """;
        try {
            PaymentRecord rec = db.queryForObject(sql, (rs, i) -> new PaymentRecord(
                    rs.getInt("payment_id"),
                    rs.getInt("order_id"),
                    rs.getString("transaction_ref"),
                    rs.getString("payment_method"),
                    rs.getString("payment_status"),
                    rs.getLong("amount"),
                    rs.getTimestamp("attempted_at") != null ? rs.getTimestamp("attempted_at").toLocalDateTime() : null,
                    rs.getString("provider"),
                    rs.getTimestamp("paid_at") != null ? rs.getTimestamp("paid_at").toLocalDateTime() : null,
                    rs.getString("failure_reason")
            ), transactionRef);
            return Optional.ofNullable(rec);
        } catch (EmptyResultDataAccessException e) {
            return Optional.empty();
        }
    }

    public Optional<PaymentRecord> findLatestByOrderId(int orderId) {
        String sql = """
            SELECT p.payment_id, p.order_id, p.transaction_ref, o.payment_method, p.payment_status,
                   p.amount, p.attempted_at, p.provider, p.paid_at, p.failure_reason
            FROM payment p
            JOIN orders o ON o.order_id = p.order_id
            WHERE p.order_id = ?
            ORDER BY p.payment_id DESC
            LIMIT 1
        """;
        try {
            PaymentRecord rec = db.queryForObject(sql, (rs, i) -> new PaymentRecord(
                    rs.getInt("payment_id"),
                    rs.getInt("order_id"),
                    rs.getString("transaction_ref"),
                    rs.getString("payment_method"),
                    rs.getString("payment_status"),
                    rs.getLong("amount"),
                    rs.getTimestamp("attempted_at") != null ? rs.getTimestamp("attempted_at").toLocalDateTime() : null,
                    rs.getString("provider"),
                    rs.getTimestamp("paid_at") != null ? rs.getTimestamp("paid_at").toLocalDateTime() : null,
                    rs.getString("failure_reason")
            ), orderId);
            return Optional.ofNullable(rec);
        } catch (EmptyResultDataAccessException e) {
            return Optional.empty();
        }
    }

    public void markPaymentSuccess(String transactionRef) {
        String sql = """
            UPDATE payment
            SET payment_status = 'SUCCESS', paid_at = NOW(), failure_reason = NULL
            WHERE transaction_ref = ?
        """;
        db.update(sql, transactionRef);
    }

    /**
     * Lưu tài khoản người chuyển PayOS gửi kèm (counterAccount*). Bỏ qua nếu PayOS không gửi số tài khoản
     * hoặc DB chưa có cột (chưa chạy migration 2026-11-11_refund_bank_account.sql).
     */
    public void savePayerAccount(String transactionRef, java.util.Map<String, Object> source) {
        if (source == null) return;
        String number = text(source.get("counterAccountNumber"));
        if (number == null) return;
        try {
            db.update(
                    // Schema v4 bỏ payer_bank_name: tên ngân hàng tra lại từ BIN khi hiển thị
                    "UPDATE payment SET payer_bank_bin = ?, payer_account_number = ?,"
                            + " payer_account_name = ? WHERE transaction_ref = ?",
                    text(source.get("counterAccountBankId")),
                    number,
                    text(source.get("counterAccountName")),
                    transactionRef);
        } catch (org.springframework.jdbc.BadSqlGrammarException e) {
            // chưa chạy migration: không lưu được, vẫn ghi nhận thanh toán bình thường
        }
    }

    private static String text(Object value) {
        if (value == null) return null;
        String s = String.valueOf(value).trim();
        return s.isEmpty() || "null".equalsIgnoreCase(s) ? null : s;
    }

    public void markPaymentFailed(String transactionRef, String reason) {
        String sql = """
            UPDATE payment
            SET payment_status = 'FAILED', failure_reason = ?
            WHERE transaction_ref = ?
        """;
        db.update(sql, reason, transactionRef);
    }

    public void markOrderPaid(int orderId) {
        String sql = """
            UPDATE orders
            SET payment_status = 'PAID',
                order_status = CASE WHEN order_status = 'AWAITING_PAYMENT' THEN 'PENDING_CONFIRMATION' ELSE order_status END
            WHERE order_id = ?
              -- Đơn đã chờ hoàn / đã hoàn tiền (huỷ, trả hàng) thì không ghi đè lại thành PAID khi PayOS báo đã thanh toán
              AND payment_status NOT IN ('REFUND_PENDING', 'PARTIALLY_REFUNDED', 'REFUNDED')
        """;
        db.update(sql, orderId);
    }
}

