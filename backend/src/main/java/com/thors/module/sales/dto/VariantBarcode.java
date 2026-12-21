package com.thors.module.sales.dto;

import java.math.BigDecimal;

// Một mã vạch trong ô tìm kiếm ở quầy; stockQuantity là tồn kho thật,
// available là số còn bán được (tồn trừ hàng đang giữ và hàng lỗi, không âm)
public record VariantBarcode(
        int detailId,
        int productId,
        String barcode,
        String productName,
        String color,
        String size,
        BigDecimal price,
        int stockQuantity,
        int available
) {
}
