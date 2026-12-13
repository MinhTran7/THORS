package com.thors.module.sales.entity;

import jakarta.persistence.*;
import org.hibernate.annotations.DynamicUpdate;

import java.math.BigDecimal;

@Entity
@Table(name = "order_item")
@DynamicUpdate
public class InStoreOrderItem {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "order_item_id")
    private Integer orderItemId;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "order_id", nullable = false, updatable = false)
    private InStoreOrder order;

    @Column(name = "detail_id", nullable = false, updatable = false)
    private Integer detailId;

    @Column(name = "quantity", nullable = false, updatable = false)
    private Integer quantity;

    @Column(name = "unit_price", nullable = false, updatable = false)
    private BigDecimal unitPrice;

    @Column(name = "original_price", updatable = false)
    private BigDecimal originalPrice;

    @Column(name = "promotion_id", updatable = false)
    private Integer promotionId;

    @Column(name = "product_name_snapshot", nullable = false, updatable = false)
    private String productName;

    @Column(name = "size_snapshot", nullable = false, updatable = false)
    private String size;

    @Column(name = "color_snapshot", nullable = false, updatable = false)
    private String color;

    @Column(name = "reserved_quantity", nullable = false)
    private Integer reservedQuantity;

    protected InStoreOrderItem() {
    }

    // Dòng hàng mới, giữ đủ số lượng bán trong kho
    public InStoreOrderItem(int detailId, int quantity, BigDecimal unitPrice, BigDecimal originalPrice, Integer promotionId,
                         String productName, String size, String color) {
        this.detailId = detailId;
        this.quantity = quantity;
        this.unitPrice = unitPrice;
        this.originalPrice = originalPrice;
        this.promotionId = promotionId;
        this.productName = productName;
        this.size = size;
        this.color = color;
        this.reservedQuantity = quantity;
    }

    // Các hàm đọc thông tin dòng hàng
    public Integer orderItemId() {
        return orderItemId;
    }

    public int detailId() {
        return detailId;
    }

    public int quantity() {
        return quantity;
    }

    public int reservedQuantity() {
        return reservedQuantity;
    }

    // Thành tiền của dòng
    public BigDecimal total() {
        return unitPrice.multiply(BigDecimal.valueOf(quantity));
    }

    // Gắn dòng vào đơn
    void attach(InStoreOrder order) {
        this.order = order;
    }

    // Bỏ giữ hàng của dòng
    void release() {
        reservedQuantity = 0;
    }
}
