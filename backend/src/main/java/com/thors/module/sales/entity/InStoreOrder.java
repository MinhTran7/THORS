package com.thors.module.sales.entity;

import jakarta.persistence.*;
import org.hibernate.annotations.DynamicInsert;
import org.hibernate.annotations.DynamicUpdate;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

@Entity
@Table(name = "orders")
@DynamicInsert
@DynamicUpdate
public class InStoreOrder {
    public static final String IN_STORE = "In-Store";
    public static final String CASH = "CASH";
    public static final String TRANSFER = "ONLINE";
    public static final String AWAITING_PAYMENT = "AWAITING_PAYMENT";
    public static final String COMPLETED = "COMPLETED";
    public static final String CANCELLED = "CANCELLED";
    public static final String SALE_KEY = "pos:";
    public static final String DRAFT_KEY = "pos-draft:";

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "order_id")
    private Integer orderId;

    @Column(name = "order_number", nullable = false, updatable = false)
    private String orderNumber;

    @Column(name = "order_type", nullable = false, updatable = false)
    private String orderType;

    @Column(name = "user_id", nullable = false, updatable = false)
    private Integer sellerId;

    @Column(name = "order_date", nullable = false)
    private LocalDateTime orderDate;

    @Column(name = "order_status", nullable = false)
    private String orderStatus;

    @Column(name = "payment_method", nullable = false)
    private String paymentMethod;

    @Column(name = "payment_status", nullable = false)
    private String paymentStatus;

    @Column(name = "items_amount", nullable = false)
    private BigDecimal itemsAmount;

    @Column(name = "discount_amount", nullable = false)
    private BigDecimal discountAmount;

    @Column(name = "shipping_fee", nullable = false)
    private BigDecimal shippingFee;

    @Column(name = "total_amount", nullable = false)
    private BigDecimal totalAmount;

    @Column(name = "request_key", updatable = false)
    private String requestKey;

    @Column(name = "cancelled_at")
    private LocalDateTime cancelledAt;

    @Column(name = "cancel_reason")
    private String cancelReason;

    @Column(name = "stock_deducted_at")
    private LocalDateTime stockDeductedAt;

    @Column(name = "payment_expires_at")
    private LocalDateTime paymentExpiresAt;

    @OneToMany(mappedBy = "order", cascade = CascadeType.ALL, orphanRemoval = true)
    @OrderBy("orderItemId")
    private List<InStoreOrderItem> items = new ArrayList<>();

    protected InStoreOrder() {
    }

    public InStoreOrder(String orderNumber, int sellerId, String paymentMethod, String requestKey, LocalDateTime orderDate) {
        this.orderNumber = orderNumber;
        this.orderType = IN_STORE;
        this.sellerId = sellerId;
        this.orderDate = orderDate;
        this.orderStatus = AWAITING_PAYMENT;
        this.paymentMethod = paymentMethod;
        this.paymentStatus = "UNPAID";
        this.itemsAmount = BigDecimal.ZERO;
        this.discountAmount = BigDecimal.ZERO;
        this.shippingFee = BigDecimal.ZERO;
        this.totalAmount = BigDecimal.ZERO;
        this.requestKey = requestKey;
    }

    public Integer orderId() {
        return orderId;
    }

    public String orderNumber() {
        return orderNumber;
    }

    public int sellerId() {
        return sellerId;
    }

    public String orderStatus() {
        return orderStatus;
    }

    public String paymentMethod() {
        return paymentMethod;
    }

    public BigDecimal totalAmount() {
        return totalAmount;
    }

    public List<InStoreOrderItem> items() {
        return items;
    }

    public boolean isAwaitingPayment() {
        return AWAITING_PAYMENT.equals(orderStatus);
    }

    public boolean isCancelled() {
        return CANCELLED.equals(orderStatus);
    }

    public Map<Integer, Integer> quantities() {
        Map<Integer, Integer> result = new HashMap<>();
        items.forEach(item -> result.merge(item.detailId(), item.quantity(), Integer::sum));
        return result;
    }

    public Map<Integer, Integer> heldQuantities() {
        Map<Integer, Integer> result = new HashMap<>();
        items.forEach(item -> result.merge(item.detailId(), item.reservedQuantity(), Integer::sum));
        return result;
    }

    public void fill(List<InStoreOrderItem> lines, BigDecimal discount) {
        items.clear();
        lines.forEach(line -> {
            line.attach(this);
            items.add(line);
        });
        itemsAmount = lines.stream().map(InStoreOrderItem::total).reduce(BigDecimal.ZERO, BigDecimal::add);
        discountAmount = discount;
        totalAmount = itemsAmount.subtract(discount);
    }

    public void touch(LocalDateTime at) {
        orderDate = at;
    }

    public void holdUntil(LocalDateTime until) {
        paymentExpiresAt = until;
    }

    public void complete(String method, LocalDateTime at) {
        items.forEach(InStoreOrderItem::release);
        orderStatus = COMPLETED;
        paymentStatus = "PAID";
        paymentMethod = method;
        stockDeductedAt = at;
    }

    public void cancel(String reason, LocalDateTime at) {
        items.forEach(InStoreOrderItem::release);
        orderStatus = CANCELLED;
        cancelReason = reason;
        cancelledAt = at;
    }

    public void markRefundPending() {
        paymentStatus = "REFUND_PENDING";
    }
}
