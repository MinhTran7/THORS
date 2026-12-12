package com.thors.module.warehouse.entity;

import jakarta.persistence.*;
import org.hibernate.annotations.DynamicInsert;

/**
 * Bảng {@code product_unit}: sổ hàng lỗi (mỗi chiếc lỗi một dòng, xem ProductUnits). SQL_v4.1 gộp các cột
 * defect_* cũ vào một cột JSON {@code defect_info} ({"types","note","source","by","at","resolved_by",
 * "resolved_at","resolve_note"}); ảnh lỗi ở bảng media (UNIT_DEFECT). Lúc nhập = {@code created_at} do DB điền.
 * Các câu ghi lỗi viết SQL gốc (JSON_OBJECT / JSON_SET, giờ theo đồng hồ DB), nên không ánh xạ cột JSON ở đây.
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

    /** NULL / OPEN / FIXED / DISCARDED / RETURNED / SOLD. */
    @Column(name = "defect_status")
    public String defectStatus;
}
