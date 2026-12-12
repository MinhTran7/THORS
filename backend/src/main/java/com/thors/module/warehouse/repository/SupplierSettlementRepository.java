package com.thors.module.warehouse.repository;

import com.thors.module.warehouse.entity.SupplierSettlementEntity;
import java.math.BigDecimal;
import java.util.Collection;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

/** Đọc / ghi bảng supplier_settlement (thanh toán / đối trừ với nhà cung cấp). Khoản đã hủy không được tính. */
@Transactional
public interface SupplierSettlementRepository extends JpaRepository<SupplierSettlementEntity, Integer> {
    /** Khoản đã ghi với khóa chống bấm lặp này. */
    Optional<SupplierSettlementEntity> findByRequestKey(String key);

    /** Tổng tiền các khoản còn hiệu lực của một phiếu trả, theo loại. */
    @Query("select coalesce(sum(x.amount), 0) from SupplierSettlementEntity x where x.voidedAt is null"
            + " and x.returnId = :doc and x.settlementType in :types")
    BigDecimal sumForReturn(@Param("doc") int returnId, @Param("types") Collection<String> types);

    /** Tổng tiền các khoản còn hiệu lực trừ vào một phiếu nhập, theo loại. */
    @Query("select coalesce(sum(x.amount), 0) from SupplierSettlementEntity x where x.voidedAt is null"
            + " and x.targetReceiptId = :doc and x.settlementType in :types")
    BigDecimal sumForReceipt(@Param("doc") int receipt, @Param("types") Collection<String> types);

    /** Số hàng nhà cung cấp đã nhận đổi (còn hiệu lực) cho một dòng phiếu trả. */
    @Query("select coalesce(sum(x.quantity), 0) from SupplierSettlementEntity x where x.voidedAt is null"
            + " and x.returnItemId = :item and x.settlementType = 'EXCHANGE'")
    long exchanged(@Param("item") int returnItem);

    /** Hủy một khoản (chỉ khi chưa hủy); giữ dòng để còn lịch sử. */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(value = "UPDATE supplier_settlement SET voided_by=:by,voided_at=CURRENT_TIMESTAMP,void_reason=:reason"
            + " WHERE settlement_id=:id AND voided_at IS NULL", nativeQuery = true)
    int voidEntry(@Param("id") int id, @Param("by") int by, @Param("reason") String reason);
}
