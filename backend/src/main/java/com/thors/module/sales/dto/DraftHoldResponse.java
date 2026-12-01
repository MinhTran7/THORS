package com.thors.module.sales.dto;

import java.util.List;

// Hàng đang giữ cho một hóa đơn chờ. max: số tối đa hóa đơn này giữ được của biến thể (gồm phần đang giữ)
public record DraftHoldResponse(
        List<Line> lines
) {
    public record Line(int detailId, int quantity, int max) {
    }
}
