package com.thors.module.order.service;

import java.util.List;

/**
 * Giá trị cột orders.order_status và vòng đời của một đơn online:
 *
 * <pre>
 * Đặt hàng COD     -> PENDING_CONFIRMATION
 * Đặt hàng ONLINE  -> AWAITING_PAYMENT -> (trả tiền) PENDING_CONFIRMATION
 *                                      -> (quá 10 phút) EXPIRED
 * PENDING_CONFIRMATION -> AWAITING_PICKUP (cửa hàng xác nhận, trừ kho) -> SHIPPING -> DELIVERED -> COMPLETED
 *                      -> REJECTED (cửa hàng từ chối) / CANCELLED (khách hủy)
 * </pre>
 *
 * Luật ai được chuyển từ trạng thái nào sang trạng thái nào nằm ở OrderService (OWNER_FLOW, CUSTOMER_FLOW).
 */
public final class OrderStatus {
    private OrderStatus() {}

    /** Đơn chuyển khoản vừa đặt, chờ khách trả tiền. */
    public static final String AWAITING_PAYMENT = "AWAITING_PAYMENT";
    /** Chờ cửa hàng xác nhận. */
    public static final String PENDING_CONFIRMATION = "PENDING_CONFIRMATION";
    /** Cửa hàng đã xác nhận (đã trừ kho), chờ lấy hàng đi giao. */
    public static final String AWAITING_PICKUP = "AWAITING_PICKUP";
    /** Đang giao (cửa hàng tự giao hoặc GHN). */
    public static final String SHIPPING = "SHIPPING";
    /** Đã giao, chờ khách bấm "Đã nhận hàng". */
    public static final String DELIVERED = "DELIVERED";
    /** Khách xác nhận đã nhận, hoặc hệ thống tự hoàn tất sau 3 ngày. */
    public static final String COMPLETED = "COMPLETED";
    /** Đã hủy. */
    public static final String CANCELLED = "CANCELLED";
    /** Cửa hàng từ chối đơn. */
    public static final String REJECTED = "REJECTED";
    /** Quá hạn thanh toán. */
    public static final String EXPIRED = "EXPIRED";

    public static final List<String> ALL =
            List.of(
                    AWAITING_PAYMENT,
                    PENDING_CONFIRMATION,
                    AWAITING_PICKUP,
                    SHIPPING,
                    DELIVERED,
                    COMPLETED,
                    CANCELLED,
                    REJECTED,
                    EXPIRED);

    /** Giá trị cột orders.order_type của đơn mua trên website. */
    public static final String TYPE_ONLINE = "Online";
}