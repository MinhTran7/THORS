package com.thors.module.sales.dto;

import java.util.List;

// fit = true: giữ theo số còn bán được (dòng thiếu thì giảm, hết hàng thì bỏ) thay vì báo lỗi
public record HoldDraftRequest(
        List<CreateInStoreSaleRequest.ItemRequest> items,
        Boolean fit
) {
    // Giữ hàng thường: thiếu hàng thì báo lỗi
    public HoldDraftRequest(List<CreateInStoreSaleRequest.ItemRequest> items) {
        this(items, false);
    }

    // Có giữ theo số còn bán được không
    public boolean fitToStock() {
        return Boolean.TRUE.equals(fit);
    }
}
