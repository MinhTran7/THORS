package com.thors.module.warehouse.entity;

import jakarta.persistence.*;
import org.hibernate.annotations.DynamicInsert;

/**
 * Bảng {@code product_unit}: sổ hàng lỗi (mỗi chiếc lỗi một dòng, xem ProductUnits). Các cột thời gian
 * (in_at, defect_at...) do câu UPDATE ghi bằng đồng hồ DB, nên không ánh xạ ở đây.
 */
@Entity
@Table(name = "product_unit")
@DynamicInsert
public class ProductUnitEntity {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "unit_id")
    public Integer unitId;

    @Column(name = "detail_id")
    public Integer detailId;

    /** Số thứ tự trong biến thể, không dùng lại. */
    @Column(name = "seq")
    public Integer seq;

    @Column(name = "serial_code")
    public String serialCode;

    /** IN_STOCK / SOLD / RETURNED_SUPPLIER / LOST... */
    @Column(name = "status")
    public String status;

    @Column(name = "note")
    public String note;
}
