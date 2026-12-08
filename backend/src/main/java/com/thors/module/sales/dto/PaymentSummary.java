package com.thors.module.sales.dto;

import java.math.BigDecimal;

public record PaymentSummary(BigDecimal cash, long cashOrders, BigDecimal transfer, long transferOrders) {
}
