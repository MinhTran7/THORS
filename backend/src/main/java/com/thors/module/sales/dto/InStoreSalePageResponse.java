package com.thors.module.sales.dto;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

public record InStoreSalePageResponse(
        List<Item> items,
        long total,
        int totalPages
) {
    public record Item(
            int orderId,
            String orderNumber,
            LocalDateTime orderDate,
            String sellerName,
            BigDecimal totalAmount,
            String paymentMethod
    ) {
    }
}
