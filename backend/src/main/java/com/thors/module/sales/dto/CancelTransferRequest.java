package com.thors.module.sales.dto;

// Hủy đơn chờ chuyển khoản; draftKey: tab cần giữ lại hàng vào hóa đơn chờ (null thì trả hàng về kho)
public record CancelTransferRequest(
        String draftKey
) {
}
