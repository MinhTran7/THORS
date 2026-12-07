package com.thors.module.warehouse.entity;

import jakarta.persistence.*;
import java.math.BigDecimal;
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

    @Column(name = "is_active")
    public Boolean isActive;
}
