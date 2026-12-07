package com.thors.module.warehouse.entity;

import jakarta.persistence.*;
import org.hibernate.annotations.DynamicInsert;

/** Bảng {@code shelf_level}: một tầng của kệ. {@code levelName} trống = hiển thị mã kệ + số tầng (vd A2). */
@Entity
@Table(name = "shelf_level")
@DynamicInsert
public class ShelfLevelEntity {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "shelf_level_id")
    public Integer shelfLevelId;

    @Column(name = "rack_id")
    public Integer rackId;

    @Column(name = "level_number")
    public Integer levelNumber;

    @Column(name = "level_name")
    public String levelName;

    /** AVAILABLE / FULL / MAINTENANCE. */
    @Column(name = "status")
    public String status;

    @Column(name = "is_active")
    public Boolean isActive;
}
