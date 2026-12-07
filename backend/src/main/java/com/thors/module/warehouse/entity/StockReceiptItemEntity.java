package com.thors.module.warehouse.entity;

import jakarta.persistence.*;
import java.math.BigDecimal;
import org.hibernate.annotations.DynamicInsert;

/** Bảng {@code stock_receipt_item}: một dòng hàng của phiếu kho. */
@Entity
@Table(name = "stock_receipt_item")
@DynamicInsert
public class StockReceiptItemEntity {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "receipt_item_id")
    public Integer receiptItemId;

    @Column(name = "receipt_id")
    public Integer receiptId;

    @Column(name = "detail_id")
    public Integer detailId;

    /** Dòng của phiếu nguồn (đơn đặt / phiếu nhập / phiếu trả). */
    @Column(name = "source_receipt_item_id")
    public Integer sourceReceiptItemId;

    @Column(name = "quantity")
    public Integer quantity;

    @Column(name = "expected_quantity")
    public Integer expectedQuantity;

    @Column(name = "scanned_quantity")
    public Integer scannedQuantity;

    @Column(name = "unit_price")
    public BigDecimal unitPrice;
}
