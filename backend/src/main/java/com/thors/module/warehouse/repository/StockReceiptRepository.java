package com.thors.module.warehouse.repository;

import com.thors.module.warehouse.entity.StockReceiptEntity;
import java.math.BigDecimal;
import java.util.Collection;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

/**
 * Đọc / ghi bảng stock_receipt (đơn đặt / phiếu nhập / phiếu trả NCC). Câu ghi thời điểm (confirmed_at, closed_at)
 * viết SQL gốc để lấy đúng đồng hồ DB như trước. Hàm ghi trả số dòng đổi: 0 = phiếu không còn ở trạng thái chờ.
 * Lý do từ chối / hủy / đóng phiếu cùng nằm ở cột status_reason (SQL_v4.1).
 */
@Transactional
public interface StockReceiptRepository extends JpaRepository<StockReceiptEntity, Integer> {
    /** Các phiếu nhập (hoặc loại khác) lập từ phiếu {@code source} đang ở một trong các trạng thái. */
    List<StockReceiptEntity> findBySourceReceiptIdAndReceiptTypeAndStatusInOrderByReceiptId(
            int source, String type, Collection<String> statuses);

    /** Đếm các phiếu loại {@code type} lập từ phiếu {@code source} đang ở một trong các trạng thái. */
    long countBySourceReceiptIdAndReceiptTypeAndStatusIn(int source, String type, Collection<String> statuses);

    /** Sửa nhà cung cấp và ghi chú của phiếu. */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("update StockReceiptEntity r set r.manufacturerName = :manufacturer, r.note = :note where r.receiptId = :id")
    int setHeader(@Param("id") int id, @Param("manufacturer") String manufacturer, @Param("note") String note);

    /** Đặt trạng thái phiếu (không kiểm tra trạng thái cũ). */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("update StockReceiptEntity r set r.status = :status where r.receiptId = :id")
    int setStatus(@Param("id") int id, @Param("status") String status);

    /** Đổi trạng thái {@code from} → {@code to}; không ở {@code from} thì không đổi. */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("update StockReceiptEntity r set r.status = :to where r.receiptId = :id and r.status = :from")
    int moveStatus(@Param("id") int id, @Param("from") String from, @Param("to") String to);

    /** Chủ cửa hàng xác nhận / duyệt: trạng thái mới, người và lúc xác nhận. */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(value = "UPDATE stock_receipt SET status=:status,confirmed_by=:by,confirmed_at=CURRENT_TIMESTAMP"
            + " WHERE receipt_id=:id", nativeQuery = true)
    int confirm(@Param("id") int id, @Param("status") String status, @Param("by") int by);

    /** Chốt nhận hàng của phiếu nhập. */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(value = "UPDATE stock_receipt SET status='CONFIRMED',confirmed_by=:by,confirmed_at=CURRENT_TIMESTAMP,"
            + "receive_note=:note WHERE receipt_id=:id", nativeQuery = true)
    int receive(@Param("id") int id, @Param("by") int by, @Param("note") String note);

    /** Đóng phiếu kèm lý do và lúc đóng (không kiểm tra trạng thái cũ). */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(value = "UPDATE stock_receipt SET status='CLOSED',closed_at=CURRENT_TIMESTAMP,status_reason=:reason"
            + " WHERE receipt_id=:id", nativeQuery = true)
    int close(@Param("id") int id, @Param("reason") String reason);

    /** Đóng đơn đặt đã xác nhận (nhận thiếu → tự đóng). */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(value = "UPDATE stock_receipt SET status='CLOSED',closed_at=CURRENT_TIMESTAMP,status_reason=:reason"
            + " WHERE receipt_id=:id AND status='CONFIRMED'", nativeQuery = true)
    int closeConfirmed(@Param("id") int id, @Param("reason") String reason);

    /** Hủy / từ chối kèm lý do. */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("update StockReceiptEntity r set r.status = :status, r.statusReason = :reason where r.receiptId = :id")
    int end(@Param("id") int id, @Param("status") String status, @Param("reason") String reason);

    /** Hủy đơn đặt đã xác nhận mà chưa nhận hàng. */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("update StockReceiptEntity r set r.status = 'CANCELLED', r.statusReason = :reason"
            + " where r.receiptId = :id and r.status = 'CONFIRMED'")
    int cancelConfirmed(@Param("id") int id, @Param("reason") String reason);

    /** Bắt đầu theo dõi thanh toán với "chưa trả gì" (chỉ khi chưa khai). */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("update StockReceiptEntity r set r.paidBeforeTracking = 0"
            + " where r.receiptId = :id and r.paidBeforeTracking is null")
    int startPaymentTracking(@Param("id") int id);

    /** Khai báo số đã trả trước khi có theo dõi thanh toán. */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("update StockReceiptEntity r set r.paidBeforeTracking = :paid where r.receiptId = :id")
    int setPaidBefore(@Param("id") int id, @Param("paid") BigDecimal paid);
}
