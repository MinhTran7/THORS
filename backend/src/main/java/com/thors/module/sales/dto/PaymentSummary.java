package com.thors.module.sales.dto;

import java.math.BigDecimal;

// Tiền thu tại quầy theo cách thanh toán trong một khoảng ngày (biểu đồ tròn ở bảng điều khiển)
public record PaymentSummary(BigDecimal cash, long cashOrders, BigDecimal transfer, long transferOrders) {
}
