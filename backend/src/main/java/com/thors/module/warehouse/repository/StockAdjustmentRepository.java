package com.thors.module.warehouse.repository;

import com.thors.module.warehouse.entity.StockAdjustmentEntity;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

/** Đọc / ghi thẻ kho (bảng stock_adjustment). */
@Transactional
public interface StockAdjustmentRepository extends JpaRepository<StockAdjustmentEntity, Integer> {
    /** Dòng đã ghi với khóa chống bấm lặp này (unique). */
    Optional<StockAdjustmentEntity> findByRequestKey(String key);

    /** Đơn Facebook đã trừ tồn và đủ thẻ kho: đánh dấu để bước xác nhận đơn không trừ lần nữa. */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(value = "UPDATE orders SET stock_deducted_at=CURRENT_TIMESTAMP WHERE order_id=:order"
            + " AND stock_deducted_at IS NULL", nativeQuery = true)
    int markOrderDeducted(@Param("order") int order);
}
