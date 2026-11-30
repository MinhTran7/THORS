package com.thors.module.promotion.dto;

import java.math.BigDecimal;
import java.time.LocalDateTime;

// Một đơn có sản phẩm được giảm bởi khuyến mãi sản phẩm (tổng các dòng được giảm); chi tiết dòng hàng xem ở popup đơn
public record PromotionSaleOrder(
        int orderId,
        String orderNumber,
        String orderType,
        LocalDateTime orderDate,
        int quantity,
        BigDecimal originalAmount,
        BigDecimal discountAmount,
        BigDecimal revenue
) {
}
