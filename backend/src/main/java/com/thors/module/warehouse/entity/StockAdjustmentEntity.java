package com.thors.module.warehouse.entity;

import jakarta.persistence.*;
import org.hibernate.annotations.DynamicInsert;

/**
 * Bảng {@code stock_adjustment}: thẻ kho, mỗi biến động tồn một dòng (nhập, xuất bán, trả NCC, điều chỉnh,
 * xếp kệ). {@code adjusted_at} do DB điền.
 */
@Entity
@Table(name = "stock_adjustment")
@DynamicInsert
public class StockAdjustmentEntity {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "adjustment_id")
    public Integer adjustmentId;

    @Column(name = "detail_id")
    public Integer detailId;

    /** ADJUSTMENT / RECEIPT / ORDER_OUT / MOVE / RESTOCK / SUPPLIER_RETURN. */
    @Column(name = "movement_type")
    public String movementType;

    /** MOVE = 0, nhập dương, xuất âm. */
    @Column(name = "quantity_change")
    public Integer quantityChange;

    @Column(name = "movement_quantity")
    public Integer movementQuantity;

    @Column(name = "source_location_id")
    public Integer sourceLocationId;

    @Column(name = "destination_location_id")
    public Integer destinationLocationId;

    @Column(name = "order_item_id")
    public Integer orderItemId;

    @Column(name = "receipt_item_id")
    public Integer receiptItemId;

    @Column(name = "reason")
    public String reason;

    /** Chống ghi hai lần khi bấm lặp (unique; SQL_v4.1 đổi tên từ idempotency_key). */
    @Column(name = "request_key")
    public String requestKey;

    @Column(name = "adjusted_by")
    public Integer adjustedBy;

    /** Một dòng thẻ kho đã điền sẵn các cột chung. */
    public static StockAdjustmentEntity of(
            int detail, String type, int change, String reason, int actor, String key) {
        var m = new StockAdjustmentEntity();
        m.detailId = detail;
        m.movementType = type;
        m.quantityChange = change;
        m.movementQuantity = Math.abs(change);
        m.reason = reason;
        m.adjustedBy = actor;
        m.requestKey = key;
        return m;
    }
}
