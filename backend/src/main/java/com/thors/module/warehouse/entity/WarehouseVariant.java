package com.thors.module.warehouse.entity;

import jakarta.persistence.*;

/**
 * Các cột của bảng {@code product_detail} mà Kho ghi: tồn, ngưỡng tối thiểu, giá bán, mã vạch, trạng thái.
 * Biến thể được tạo ở module Sản phẩm; Kho không thêm dòng mới qua entity này.
 */
@Entity(name = "WarehouseVariant")
@Table(name = "product_detail")
public class WarehouseVariant {
    @Id
    @Column(name = "detail_id")
    public Integer detailId;

    @Column(name = "product_id")
    public Integer productId;

    @Column(name = "barcode")
    public String barcode;

    @Column(name = "size")
    public String size;

    @Column(name = "color")
    public String color;

    @Column(name = "price")
    public java.math.BigDecimal price;

    @Column(name = "stock_quantity")
    public Integer stockQuantity;

    @Column(name = "min_stock_quantity")
    public Integer minStockQuantity;

    /** 1 = bán online (cột int ở SQL_v4.1). */
    @Column(name = "online_sales_enabled")
    public Integer onlineSalesEnabled;

    @Column(name = "status")
    public String status;
}
