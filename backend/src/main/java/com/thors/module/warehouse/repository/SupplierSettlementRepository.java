package com.thors.module.warehouse.repository;

import com.thors.module.warehouse.entity.SupplierSettlementEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

/** Ghi bảng supplier_settlement (thanh toán / đối trừ với nhà cung cấp). */
@Transactional
public interface SupplierSettlementRepository extends JpaRepository<SupplierSettlementEntity, Integer> {
    /** Hủy một khoản (chỉ khi chưa hủy); giữ dòng để còn lịch sử. */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(value = "UPDATE supplier_settlement SET voided_by=:by,voided_at=CURRENT_TIMESTAMP,void_reason=:reason"
            + " WHERE settlement_id=:id AND voided_at IS NULL", nativeQuery = true)
    int voidEntry(@Param("id") int id, @Param("by") int by, @Param("reason") String reason);
}
