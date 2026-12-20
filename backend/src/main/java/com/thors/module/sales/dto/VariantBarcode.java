package com.thors.module.sales.dto;

import java.math.BigDecimal;

// Một mã vạch trong ô tìm kiếm ở quầy; stockQuantity là tồn kho thật (chưa trừ hàng đang giữ)
public record VariantBarcode(
        int detailId,
        int productId,
        String barcode,
        String productName,
        String color,
        String size,
        BigDecimal price,
        int stockQuantity
) {
}
