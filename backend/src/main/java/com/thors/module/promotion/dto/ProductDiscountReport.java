package com.thors.module.promotion.dto;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

public record ProductDiscountReport(
        int orderCount,
        int quantity,
        BigDecimal discountTotal,
        BigDecimal revenue,
        List<Order> orders
) {
    public record Order(int orderId, String orderNumber, String orderType, LocalDateTime orderDate, int quantity,
                        BigDecimal originalAmount, BigDecimal discountAmount, BigDecimal revenue) {
    }
}
