package com.thors.module.warehouse.entity;

import jakarta.persistence.*;
import java.time.LocalDateTime;
import org.hibernate.annotations.DynamicInsert;

/**
 * Bảng {@code media} (SQL_v4.1): ảnh dùng chung của nhiều phần. Kho dùng hai loại:
 * LOCATION (ảnh thực tế tại vị trí, owner_id = product_location_id, thay cột product_location.images) và
 * UNIT_DEFECT (ảnh báo lỗi, owner_id = unit_id, thay cột product_unit.defect_photos).
 * Xóa ảnh = xóa mềm ({@code deleted_at}).
 */
@Entity(name = "WarehouseMedia")
@Table(name = "media")
@DynamicInsert
public class WarehouseMedia {
    public static final String LOCATION = "LOCATION", UNIT_DEFECT = "UNIT_DEFECT";

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "media_id")
    public Integer mediaId;

    /** LOCATION / UNIT_DEFECT (Kho), PRODUCT... (module khác). */
    @Column(name = "owner_type")
    public String ownerType;

    @Column(name = "owner_id")
    public Integer ownerId;

    @Column(name = "url")
    public String url;

    /** Để thay/xóa ảnh trên Cloudinary. */
    @Column(name = "cloud_public_id")
    public String cloudPublicId;

    @Column(name = "uploaded_by")
    public Integer uploadedBy;

    @Column(name = "deleted_at", insertable = false)
    public LocalDateTime deletedAt;
}
