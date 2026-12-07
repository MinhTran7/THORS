package com.thors.module.warehouse.entity;

import jakarta.persistence.*;
import org.hibernate.annotations.DynamicInsert;

/**
 * Bảng {@code product_location}: "sản phẩm có ở tầng này" (quantity 1 = có, 0 = đã chuyển đi; kho không
 * đếm số lượng theo vị trí). {@code images} là mảng JSON [{"url","public_id"}] (SQL_v4, thay bảng
 * product_location_image), lưu và đọc dạng chuỗi JSON.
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

    @Column(name = "images")
    public String images;
}
