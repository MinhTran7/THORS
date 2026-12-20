package com.thors.module.sales.dto;

import java.math.BigDecimal;
import java.util.List;

// holdSeconds: còn bao nhiêu giây thì hết giữ hàng (giỏ rỗng thì 0)
public record HoldDraftResponse(
        String orderNumber,
        List<Line> lines,
        long holdSeconds
) {
    // Giỏ rỗng / không giữ gì
    public HoldDraftResponse(String orderNumber, List<Line> lines) {
        this(orderNumber, lines, 0);
    }

    // max: số tối đa hóa đơn này bán được; price / originalPrice: giá sau khuyến mãi và giá gốc lúc giữ hàng
    public record Line(int detailId, int quantity, int max, BigDecimal price, BigDecimal originalPrice) {
    }
}
