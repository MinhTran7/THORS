package com.thors.module.warehouse.entity;

import jakarta.persistence.*;
import java.util.Map;
import org.hibernate.annotations.DynamicInsert;

/**
 * Bảng {@code shelf_level}: một tầng của kệ. {@code levelName} trống = hiển thị mã kệ + số tầng (vd A2)
 * (cột thêm lại bằng database/migrations/2026-12-08_shelf_level_name.sql).
 *
 * <p>SQL_v4.1 gộp cột is_active vào {@code status}: INACTIVE = tầng bị ẩn (ngừng dùng). Giao diện vẫn nhận
 * hai trường như trước: {@code is_active} (0/1) và {@code status} (AVAILABLE / FULL / MAINTENANCE).
 */
@Entity
@Table(name = "shelf_level")
@DynamicInsert
public class ShelfLevelEntity {
    public static final String INACTIVE = "INACTIVE";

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

    /** AVAILABLE / FULL / MAINTENANCE / INACTIVE (ẩn). */
    @Column(name = "status")
    public String status;

    /** Tầng còn dùng không (status khác INACTIVE). */
    public boolean active() {
        return !INACTIVE.equals(status);
    }

    /** Giá trị ghi vào cột status: tầng ẩn = INACTIVE, không thì trạng thái đã chọn. */
    public static String stored(String status, boolean active) {
        return active ? status : INACTIVE;
    }

    /** Dòng như {@code SELECT * FROM shelf_level} trước SQL_v4.1 (có is_active, status không có INACTIVE). */
    public Map<String, Object> row() {
        return Rows.of(
                "shelf_level_id", shelfLevelId,
                "rack_id", rackId,
                "level_number", levelNumber,
                "level_name", levelName,
                "status", active() ? status : "AVAILABLE",
                "is_active", active() ? 1 : 0);
    }
}
