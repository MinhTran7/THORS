package com.thors.module.warehouse.entity;

import jakarta.persistence.*;
import org.hibernate.annotations.DynamicInsert;

/** Bảng {@code stock_count_item}: một dòng của phiếu kiểm kê (số máy lúc đếm và số đếm được). */
@Entity
@Table(name = "stock_count_item")
@DynamicInsert
public class StockCountItemEntity {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "count_item_id")
    public Integer countItemId;

    @Column(name = "count_id")
    public Integer countId;

    @Column(name = "detail_id")
    public Integer detailId;

    /** NULL: kho không kiểm theo vị trí. */
    @Column(name = "product_location_id")
    public Integer productLocationId;

    @Column(name = "system_quantity")
    public Integer systemQuantity;

    @Column(name = "counted_quantity")
    public Integer countedQuantity;

    /** Bắt buộc khi lệch: COUNT_ERROR / DAMAGED / LOST / FOUND / UNKNOWN_SURPLUS (MISSING_DOCUMENT: phiếu cũ). */
    @Column(name = "reason_code")
    public String reasonCode;

    @Column(name = "note")
    public String note;
}
