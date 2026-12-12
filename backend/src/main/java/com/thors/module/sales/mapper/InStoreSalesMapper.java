package com.thors.module.sales.mapper;

import com.thors.module.promotion.dto.SalePrice;
import com.thors.module.sales.entity.InStoreOrder;
import com.thors.module.sales.entity.InStoreOrderItem;
import com.thors.module.sales.repository.InStoreSalesRepository.Variant;

import java.time.LocalDateTime;

public final class InStoreSalesMapper {

    private InStoreSalesMapper() {
    }

    public static InStoreOrder toDraft(String orderNumber, int sellerId, String draftKey, LocalDateTime at) {
        return new InStoreOrder(orderNumber, sellerId, InStoreOrder.CASH, InStoreOrder.DRAFT_KEY + draftKey, at);
    }

    public static InStoreOrder toSale(String orderNumber, int sellerId, String paymentMethod, String requestId, LocalDateTime at) {
        return new InStoreOrder(orderNumber, sellerId, paymentMethod, InStoreOrder.SALE_KEY + requestId, at);
    }

    public static InStoreOrderItem toItem(Variant variant, int quantity, SalePrice price) {
        return new InStoreOrderItem(variant.detailId(), quantity, price.price(), price.originalPrice(), price.promotionId(),
                variant.productName(), variant.size(), variant.color());
    }

    public static SalePrice toDraftPrice(SalePrice price) {
        return new SalePrice(price.originalPrice(), price.price(), null);
    }
}
