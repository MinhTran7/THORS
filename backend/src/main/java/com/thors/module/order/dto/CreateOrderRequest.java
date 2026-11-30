package com.thors.module.order.dto;

import java.util.List;

public record CreateOrderRequest(
        Integer shippingAddressId,          // khi chọn địa chỉ đã lưu
        ShippingAddressInput shippingAddress, // khi không lưu địa chỉ mới
        String paymentMethod,               // "COD" | "BANK"
        String note,
        List<Integer> cartItemIds,          // mua từ giỏ hàng
        List<Item> items,                   // "Mua ngay"
        Integer promotionId,
        String requestId                    // mã chống gửi trùng do trang Đặt hàng tạo cho mỗi lần đặt
) {
    /** Giữ constructor cũ (không có requestId) cho code / test đang dùng. */
    public CreateOrderRequest(Integer shippingAddressId, ShippingAddressInput shippingAddress, String paymentMethod,
                              String note, List<Integer> cartItemIds, List<Item> items, Integer promotionId) {
        this(shippingAddressId, shippingAddress, paymentMethod, note, cartItemIds, items, promotionId, null);
    }

    public record ShippingAddressInput(
            String recipientName,
            String phone,
            String provinceName,
            String wardName,
            String addressDetail) {}

    public record Item(Integer productVariantId, Integer quantity) {}
}
