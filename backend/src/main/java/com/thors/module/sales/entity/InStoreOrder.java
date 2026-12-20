package com.thors.module.sales.entity;

import jakarta.persistence.*;
import org.hibernate.annotations.DynamicInsert;
import org.hibernate.annotations.DynamicUpdate;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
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

    @Column(name = "order_number", nullable = false)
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

    @Column(name = "request_key")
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

    // Đơn mới tại quầy: chờ thanh toán, chưa có tiền hàng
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

    // Các hàm đọc thông tin đơn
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

    // Đơn còn chờ thanh toán không
    public boolean isAwaitingPayment() {
        return AWAITING_PAYMENT.equals(orderStatus);
    }

    // Đơn đã bị hủy chưa
    public boolean isCancelled() {
        return CANCELLED.equals(orderStatus);
    }

    // Số lượng bán theo từng biến thể
    public Map<Integer, Integer> quantities() {
        Map<Integer, Integer> result = new HashMap<>();
        items.forEach(item -> result.merge(item.detailId(), item.quantity(), Integer::sum));
        return result;
    }

    // Số lượng đang giữ trong kho theo từng biến thể
    public Map<Integer, Integer> heldQuantities() {
        Map<Integer, Integer> result = new HashMap<>();
        items.forEach(item -> result.merge(item.detailId(), item.reservedQuantity(), Integer::sum));
        return result;
    }

    // Đổi các dòng hàng thành đúng danh sách lines rồi tính lại tiền hàng, giảm giá, tổng tiền.
    // Dòng cũ cùng biến thể thì sửa tại chỗ, nên chỉ ghi xuống DB những dòng thật sự thay đổi
    public void fill(List<InStoreOrderItem> lines, BigDecimal discount) {
        Map<Integer, InStoreOrderItem> wanted = new LinkedHashMap<>();
        lines.forEach(line -> wanted.put(line.detailId(), line));
        for (InStoreOrderItem item : List.copyOf(items)) {
            InStoreOrderItem line = wanted.remove(item.detailId());
            if (line == null) {
                items.remove(item);
            } else {
                item.copyFrom(line);
            }
        }
        wanted.values().forEach(line -> {
            line.attach(this);
            items.add(line);
        });
        itemsAmount = lines.stream().map(InStoreOrderItem::total).reduce(BigDecimal.ZERO, BigDecimal::add);
        discountAmount = discount;
        totalAmount = itemsAmount.subtract(discount);
    }

    // Bấm thanh toán: hóa đơn chờ của tab thành hóa đơn bán (dùng lại đơn và các dòng đang giữ hàng)
    public void toSale(String number, String method, String key, LocalDateTime at) {
        orderNumber = number;
        paymentMethod = method;
        requestKey = key;
        orderDate = at;
    }

    // Ghi lại lần thao tác cuối (để biết giỏ bị bỏ quên bao lâu)
    public void touch(LocalDateTime at) {
        orderDate = at;
    }

    // Hạn giữ hàng khi chờ chuyển khoản
    public void holdUntil(LocalDateTime until) {
        paymentExpiresAt = until;
    }

    // Chốt đơn đã thanh toán: bỏ giữ hàng (kho đã trừ thật)
    public void complete(String method, LocalDateTime at) {
        items.forEach(InStoreOrderItem::release);
        orderStatus = COMPLETED;
        paymentStatus = "PAID";
        paymentMethod = method;
        stockDeductedAt = at;
    }

    // Hủy đơn và trả lại hàng đang giữ
    public void cancel(String reason, LocalDateTime at) {
        items.forEach(InStoreOrderItem::release);
        orderStatus = CANCELLED;
        cancelReason = reason;
        cancelledAt = at;
    }

    // Khách chuyển tiền sau khi đơn đã hủy: chờ hoàn tiền
    public void markRefundPending() {
        paymentStatus = "REFUND_PENDING";
    }
}
