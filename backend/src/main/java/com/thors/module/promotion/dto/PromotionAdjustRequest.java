package com.thors.module.promotion.dto;

import java.time.LocalDateTime;

public record PromotionAdjustRequest(
        LocalDateTime endDate,
        Integer usageLimit
) {
}
