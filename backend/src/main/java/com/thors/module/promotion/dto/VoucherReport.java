package com.thors.module.promotion.dto;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

public record VoucherReport(
        int orderCount,
        BigDecimal discountTotal,
        BigDecimal revenue,
        Integer remaining,
        List<Order> orders
) {
    public record Order(int orderId, String orderNumber, LocalDateTime orderDate, String customerName,
                        BigDecimal itemsAmount, BigDecimal discountAmount, BigDecimal totalAmount, String orderStatus) {
    }
}
