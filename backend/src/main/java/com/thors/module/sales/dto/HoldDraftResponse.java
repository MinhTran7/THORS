package com.thors.module.sales.dto;

import java.util.List;

public record HoldDraftResponse(
        String orderNumber,
        List<Line> lines
) {
    public record Line(int detailId, int quantity, int max) {
    }
}
