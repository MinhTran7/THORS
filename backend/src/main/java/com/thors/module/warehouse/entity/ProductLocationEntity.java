package com.thors.module.warehouse.entity;

import jakarta.persistence.*;
import java.time.LocalDateTime;
import java.util.Map;
import org.hibernate.annotations.DynamicInsert;

/**
 * Bảng {@code product_location}: "sản phẩm có ở tầng này" (quantity 1 = có, 0 = đã chuyển đi; kho không
 * đếm số lượng theo vị trí). Ảnh thực tế tại vị trí nằm ở bảng media (owner_type = LOCATION, SQL_v4.1).
 */
@Entity
@Table(name = "product_location")
@DynamicInsert
public class ProductLocationEntity {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "product_location_id")
    public Integer productLocationId;

    @Column(name = "detail_id")
    public Integer detailId;

    @Column(name = "shelf_level_id")
    public Integer shelfLevelId;

    /** 1 = màu/size có ở tầng này, 0 = đã chuyển đi / hết hàng (không phải số chiếc). */
    @Column(name = "quantity")
    public Integer quantity;

    @Column(name = "description")
    public String description;

    /** DB tự điền (ON UPDATE CURRENT_TIMESTAMP). */
    @Column(name = "updated_at", insertable = false, updatable = false)
    public LocalDateTime updatedAt;

    /** Yêu cầu của Family chờ chủ cửa hàng xác nhận: PLACE / MOVE / EDIT; null = không có. */
    @Column(name = "pending_action")
    public String pendingAction;

    /** MOVE: tầng muốn chuyển tới (null = bỏ khỏi kệ). */
    @Column(name = "pending_shelf_level_id")
    public Integer pendingShelfLevelId;

    @Column(name = "pending_description")
    public String pendingDescription;

    /** JSON {"keep":[media_id],"add":[ảnh mới]}; keep = null: giữ mọi ảnh đang có. */
    @Column(name = "pending_images")
    public String pendingImages;

    @Column(name = "requested_by")
    public Integer requestedBy;

    @Column(name = "requested_at")
    public LocalDateTime requestedAt;

    /** Dòng có tên cột như {@code SELECT * FROM product_location}. */
    public Map<String, Object> row() {
        return Rows.of(
                "product_location_id", productLocationId,
                "detail_id", detailId,
                "shelf_level_id", shelfLevelId,
                "quantity", quantity,
                "description", description,
                "updated_at", updatedAt,
                "pending_action", pendingAction,
                "pending_shelf_level_id", pendingShelfLevelId,
                "pending_description", pendingDescription,
                "requested_by", requestedBy,
                "requested_at", requestedAt);
    }
}
