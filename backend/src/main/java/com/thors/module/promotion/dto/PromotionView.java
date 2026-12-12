package com.thors.module.promotion.dto;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

public record PromotionView(
        int promotionId,
        String type,
        String name,
        String description,
        String discountType,
        BigDecimal discountValue,
        BigDecimal minOrderValue,
        BigDecimal maxDiscountAmount,
        Integer usageLimit,
        Integer usedCount,
        List<Integer> productIds,
        LocalDateTime startDate,
        LocalDateTime endDate,
        String status,
        String schedule,
        boolean canEdit,
        boolean canAdjust,
        boolean canEnable,
        boolean canDisable,
        boolean canEndEarly,
        boolean canDelete
) {
}
