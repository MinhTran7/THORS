package com.thors.module.promotion.dto;

import java.math.BigDecimal;

public record SalePrice(BigDecimal originalPrice, BigDecimal price, Integer promotionId) {
}
