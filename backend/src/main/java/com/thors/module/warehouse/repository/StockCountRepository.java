package com.thors.module.warehouse.repository;

import com.thors.module.warehouse.entity.StockCountEntity;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

/** Đọc / ghi phiếu kiểm kê (bảng stock_count). Hàm ghi trả số dòng đổi: 0 = phiếu không còn ở trạng thái chờ. */
@Transactional
public interface StockCountRepository extends JpaRepository<StockCountEntity, Integer> {
    /** Phiếu đã tạo với khóa chống bấm lặp này. */
    Optional<StockCountEntity> findByRequestKey(String key);

    /** Lưu lại phiếu: ghi chú mới và chụp lại số hệ thống (giờ DB). */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(value = "UPDATE stock_count SET note=:note,counted_at=CURRENT_TIMESTAMP WHERE count_id=:id", nativeQuery = true)
    int resave(@Param("id") int id, @Param("note") String note);

    /** Gửi xác nhận: DRAFT → PENDING_CONFIRMATION (phiếu không ở nháp thì không đổi). */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("update StockCountEntity c set c.status = 'PENDING_CONFIRMATION' where c.countId = :id and c.status = 'DRAFT'")
    int submit(@Param("id") int id);

    /** Xác nhận phiếu nháp / chờ xác nhận: ghi người và lúc xác nhận. */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(value = "UPDATE stock_count SET status='CONFIRMED',confirmed_by=:by,confirmed_at=CURRENT_TIMESTAMP"
            + " WHERE count_id=:id AND status IN ('DRAFT','PENDING_CONFIRMATION')", nativeQuery = true)
    int confirm(@Param("id") int id, @Param("by") int by);

    /** Từ chối phiếu đang chờ xác nhận, kèm lý do, người và lúc từ chối. */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(value = "UPDATE stock_count SET status='REJECTED',status_reason=:reason,confirmed_by=:by,"
            + "confirmed_at=CURRENT_TIMESTAMP WHERE count_id=:id AND status='PENDING_CONFIRMATION'", nativeQuery = true)
    int reject(@Param("id") int id, @Param("reason") String reason, @Param("by") int by);

    /** Hủy phiếu nháp / chờ xác nhận, kèm lý do. */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("update StockCountEntity c set c.status = 'CANCELLED', c.statusReason = :reason"
            + " where c.countId = :id and c.status in ('DRAFT', 'PENDING_CONFIRMATION')")
    int cancel(@Param("id") int id, @Param("reason") String reason);
}
