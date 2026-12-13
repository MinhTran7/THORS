package com.thors.module.promotion.dto;

import java.math.BigDecimal;
import java.util.List;

public record ProductCost(int productId, BigDecimal minCost, BigDecimal maxCost, List<VariantCost> variants) {

    // Giá bán và giá nhập của một biến thể đang bán
    public record VariantCost(BigDecimal price, BigDecimal cost) {
    }
}
