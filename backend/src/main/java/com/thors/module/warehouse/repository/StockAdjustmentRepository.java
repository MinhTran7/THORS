package com.thors.module.warehouse.repository;

import com.thors.module.warehouse.entity.StockAdjustmentEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

/** Ghi thẻ kho (bảng stock_adjustment) và yêu cầu xếp/chuyển kệ nằm trên cùng bảng. */
@Transactional
public interface StockAdjustmentRepository extends JpaRepository<StockAdjustmentEntity, Integer> {
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(value = "UPDATE stock_adjustment SET request_status='APPROVED',decided_by=:by,decided_at=CURRENT_TIMESTAMP"
            + " WHERE adjustment_id=:id", nativeQuery = true)
    int approveRequest(@Param("id") int id, @Param("by") int by);

    /** Từ chối (REJECTED, lý do ghi vào cột reason) hoặc tự hủy (CANCELLED, reason giữ nguyên). */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(value = "UPDATE stock_adjustment SET request_status=:status,decided_by=:by,decided_at=CURRENT_TIMESTAMP,"
            + "reason=COALESCE(:reason,reason) WHERE adjustment_id=:id", nativeQuery = true)
    int endRequest(
            @Param("id") int id, @Param("status") String status, @Param("by") int by, @Param("reason") String reason);

    /** Đơn Facebook đã trừ tồn và đủ thẻ kho: đánh dấu để bước xác nhận đơn không trừ lần nữa. */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(value = "UPDATE orders SET stock_deducted_at=CURRENT_TIMESTAMP WHERE order_id=:order"
            + " AND stock_deducted_at IS NULL", nativeQuery = true)
    int markOrderDeducted(@Param("order") int order);
}
