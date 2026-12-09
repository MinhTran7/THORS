package com.thors.module.warehouse.entity;

import jakarta.persistence.*;
import java.math.BigDecimal;
import java.util.Map;
import org.hibernate.annotations.DynamicInsert;

/** Bảng {@code rack}: kệ trên bản đồ kho 2D. */
@Entity
@Table(name = "rack")
@DynamicInsert
public class RackEntity {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "rack_id")
    public Integer rackId;

    @Column(name = "rack_code")
    public String rackCode;

    @Column(name = "zone")
    public String zone;

    @Column(name = "coordinate_x")
    public BigDecimal coordinateX;

    @Column(name = "coordinate_y")
    public BigDecimal coordinateY;

    /** 1 = đang dùng, 0 = ẩn (cột int ở SQL_v4.1). */
    @Column(name = "is_active")
    public Integer isActive;

    /** Dòng có tên cột như {@code SELECT * FROM rack}. */
    public Map<String, Object> row() {
        return Rows.of(
                "rack_id", rackId,
                "rack_code", rackCode,
                "zone", zone,
                "coordinate_x", coordinateX,
                "coordinate_y", coordinateY,
                "is_active", isActive);
    }
}
