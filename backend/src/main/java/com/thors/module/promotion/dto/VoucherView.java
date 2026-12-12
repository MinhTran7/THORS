package com.thors.module.promotion.dto;

import java.math.BigDecimal;
import java.time.LocalDateTime;

public record VoucherView(
        int promotionId,
        String name,
        String description,
        String discountType,
        BigDecimal discountValue,
        BigDecimal minOrderValue,
        BigDecimal maxDiscountAmount,
        LocalDateTime startDate,
        LocalDateTime endDate,
        Integer remaining
) {
}
