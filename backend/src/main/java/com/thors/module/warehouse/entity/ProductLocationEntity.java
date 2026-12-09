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

    @Column(name = "quantity")
    public Integer quantity;

    @Column(name = "description")
    public String description;

    /** DB tự điền (ON UPDATE CURRENT_TIMESTAMP). */
    @Column(name = "updated_at", insertable = false, updatable = false)
    public LocalDateTime updatedAt;

    /** Dòng có tên cột như {@code SELECT * FROM product_location}. */
    public Map<String, Object> row() {
        return Rows.of(
                "product_location_id", productLocationId,
                "detail_id", detailId,
                "shelf_level_id", shelfLevelId,
                "quantity", quantity,
                "description", description,
                "updated_at", updatedAt);
    }
}
