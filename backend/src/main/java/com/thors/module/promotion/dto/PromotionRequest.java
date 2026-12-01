package com.thors.module.promotion.dto;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

public record PromotionRequest(
        String type,
        String name,
        String description,
        String discountType,
        BigDecimal discountValue,
        BigDecimal minOrderValue,
        BigDecimal maxDiscountAmount,
        LocalDateTime startDate,
        LocalDateTime endDate,
        Integer usageLimit,
        String applyScope,
        List<Integer> productIds,
        // Lúc mở form tạo/sửa (giờ máy người dùng): giờ bắt đầu không được trước mốc này
        LocalDateTime openedAt
) {
    public PromotionRequest(String type, String name, String description, String discountType, BigDecimal discountValue,
                            BigDecimal minOrderValue, BigDecimal maxDiscountAmount, LocalDateTime startDate,
                            LocalDateTime endDate, Integer usageLimit, String applyScope, List<Integer> productIds) {
        this(type, name, description, discountType, discountValue, minOrderValue, maxDiscountAmount, startDate, endDate,
                usageLimit, applyScope, productIds, null);
    }
}
