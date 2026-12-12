package com.thors.module.promotion.dto;

import java.math.BigDecimal;

public record ProductCost(int productId, BigDecimal minCost, BigDecimal maxCost) {
}
