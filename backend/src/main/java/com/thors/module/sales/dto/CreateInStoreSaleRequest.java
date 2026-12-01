package com.thors.module.sales.dto;

import java.math.BigDecimal;
import java.util.List;

// draftKey: mã hóa đơn chờ đang giữ hàng cho giỏ này (có thể trống với giỏ chưa giữ hàng)
public record CreateInStoreSaleRequest(
        String requestId,
        List<ItemRequest> items,
        BigDecimal discountAmount,
        String paymentMethod,
        BigDecimal expectedSubtotal,
        String draftKey
) {
    public CreateInStoreSaleRequest(String requestId, List<ItemRequest> items, BigDecimal discountAmount,
                                    String paymentMethod, BigDecimal expectedSubtotal) {
        this(requestId, items, discountAmount, paymentMethod, expectedSubtotal, null);
    }

    public record ItemRequest(
            Integer detailId,
            Integer quantity
    ) {
    }
}
