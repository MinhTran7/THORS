package com.thors.module.sales.dto;

import java.util.List;

public record HoldDraftRequest(
        List<CreateInStoreSaleRequest.ItemRequest> items
) {
}
