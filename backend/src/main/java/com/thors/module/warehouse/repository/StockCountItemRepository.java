package com.thors.module.warehouse.repository;

import com.thors.module.warehouse.entity.StockCountItemEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

/** Ghi dòng phiếu kiểm kê (bảng stock_count_item). */
@Transactional
public interface StockCountItemRepository extends JpaRepository<StockCountItemEntity, Integer> {
    /** Xóa mọi dòng đếm của phiếu kiểm kê (sửa phiếu ghi lại từ đầu). */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("delete from StockCountItemEntity i where i.countId = :count")
    int deleteLines(@Param("count") int count);
}
