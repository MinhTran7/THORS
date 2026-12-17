package com.thors.module.sales.dto;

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

    public record Line(int detailId, int quantity, int max) {
    }
}
