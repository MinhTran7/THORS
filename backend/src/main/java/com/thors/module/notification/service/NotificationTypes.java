package com.thors.module.notification.service;

/** Giá trị cột notification.type và notification.related_entity_type đang dùng. */
public final class NotificationTypes {
    private NotificationTypes() {}

    // notification.type
    public static final String ACCOUNT_SECURITY = "ACCOUNT_SECURITY";
    public static final String PASSWORD_RESET_REQUEST = "PASSWORD_RESET_REQUEST";
    public static final String ORDER_STATUS = "ORDER_STATUS";
    public static final String PROMOTION = "PROMOTION";
    // Trả hàng / hoàn tiền: khách nhận khi phiếu đổi trạng thái, chủ shop nhận khi có yêu cầu mới / khách báo gửi hàng
    public static final String RETURN_REQUEST = "RETURN_REQUEST";

    /**
     * Các loại người dùng được tự tắt. Thông báo đơn hàng và bảo mật tài khoản luôn gửi, không cho tắt.
     */
    public static final java.util.Set<String> MUTABLE = java.util.Set.of(PROMOTION);

    /**
     * Admin chỉ quản lý tài khoản, không liên quan việc của cửa hàng: chỉ nhận / chỉ thấy các loại này
     * (bảo mật tài khoản, Owner xin đặt lại mật khẩu). Đơn hàng, kho, khuyến mãi... không gửi cho Admin.
     */
    public static final java.util.Set<String> ADMIN_TYPES = java.util.Set.of(ACCOUNT_SECURITY, PASSWORD_RESET_REQUEST);

    // notification.related_entity_type
    public static final String ENTITY_USER = "USER";
    public static final String ENTITY_ORDER = "ORDER";
    public static final String ENTITY_PROMOTION = "PROMOTION";
    public static final String ENTITY_PRODUCT_SALE = "PRODUCT_SALE";
    // Thông báo cho cửa hàng mở thẳng phiếu trả hàng (khách thì gắn ORDER để mở trang đơn)
    public static final String ENTITY_RETURN_REQUEST = "RETURN_REQUEST";
}