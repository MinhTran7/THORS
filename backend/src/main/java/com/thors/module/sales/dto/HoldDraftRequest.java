package com.thors.module.sales.dto;

import java.util.List;

// Toàn bộ giỏ hàng hiện tại của một hóa đơn chờ; items rỗng = nhả hết hàng đang giữ
public record HoldDraftRequest(
        List<CreateInStoreSaleRequest.ItemRequest> items
) {
}
