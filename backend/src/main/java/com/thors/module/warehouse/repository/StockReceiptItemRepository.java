package com.thors.module.warehouse.repository;

import com.thors.module.warehouse.entity.StockReceiptItemEntity;
import java.math.BigDecimal;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

/** Đọc / ghi bảng stock_receipt_item (dòng hàng của phiếu kho). */
@Transactional
public interface StockReceiptItemRepository extends JpaRepository<StockReceiptItemEntity, Integer> {
    /** Các dòng của phiếu, theo thứ tự lập. */
    List<StockReceiptItemEntity> findByReceiptIdOrderByReceiptItemId(int receipt);

    /** Giá trị phiếu: Σ số lượng × đơn giá. */
    @Query("select coalesce(sum(i.quantity * i.unitPrice), 0) from StockReceiptItemEntity i where i.receiptId = :receipt")
    BigDecimal value(@Param("receipt") int receipt);

    /** Xóa mọi dòng của phiếu (sửa phiếu nháp ghi lại từ đầu). */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("delete from StockReceiptItemEntity i where i.receiptId = :receipt")
    int deleteLines(@Param("receipt") int receipt);

    /** Xóa một dòng (một câu DELETE, không đọc trước như deleteById). */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("delete from StockReceiptItemEntity i where i.receiptItemId = :id")
    int deleteLine(@Param("id") int id);

    /** Bắt đầu kiểm hàng: số đã quét của mọi dòng về 0. */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("update StockReceiptItemEntity i set i.scannedQuantity = 0 where i.receiptId = :receipt")
    int resetScans(@Param("receipt") int receipt);

    /** Đặt số đã quét (đã đếm) của một dòng khi kiểm hàng. */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("update StockReceiptItemEntity i set i.scannedQuantity = :scanned where i.receiptItemId = :id")
    int setScanned(@Param("id") int id, @Param("scanned") int scanned);

    /** Chốt nhận hàng: số nhận thực tế, giữ số trên phiếu ở expected_quantity. */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("update StockReceiptItemEntity i set i.quantity = :quantity, i.expectedQuantity = :expected"
            + " where i.receiptItemId = :id")
    int setReceived(@Param("id") int id, @Param("quantity") int quantity, @Param("expected") int expected);
}
