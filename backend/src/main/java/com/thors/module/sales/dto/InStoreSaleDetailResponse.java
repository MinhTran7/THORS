package com.thors.module.sales.dto;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

public record InStoreSaleDetailResponse(
        int orderId,
        String orderNumber,
        LocalDateTime orderDate,
        String sellerName,
        BigDecimal subtotal,
        BigDecimal discountAmount,
        BigDecimal totalAmount,
        String orderStatus,
        String paymentMethod,
        String paymentStatus,
        List<SaleItemDetail> items
) {
    public record SaleItemDetail(
            int orderItemId,
            String productName,
            String size,
            String color,
            int quantity,
            BigDecimal originalPrice,
            BigDecimal unitPrice,
            BigDecimal totalPrice,
            String imageUrl
    ) {
    }
}
