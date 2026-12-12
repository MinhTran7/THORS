package com.thors.module.facebook.dto;

import com.fasterxml.jackson.annotation.JsonInclude;

/**
 * Kết quả tạo đơn Facebook, Facebook POS dùng để soạn tin nhắn chốt đơn và tạo link PayOS.
 * promotionName chỉ có khi đơn áp mã giảm giá (null thì không đưa vào JSON, như trước đây).
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record FacebookOrderResponse(
        int orderId,
        String orderNumber,
        long itemsAmount,
        long promotionDiscountAmount,
        String promotionName,
        long shippingFee,
        String shippingPayer,
        long totalAmount,
        String deliveryName,
        String deliveryPhone,
        String deliveryAddress,
        String status,
        String paymentMethod) {
}
