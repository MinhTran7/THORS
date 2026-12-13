package com.thors.module.facebook.dto;

import java.util.List;

/**
 * Body của POST /api/facebook/webhook/order: nhân viên chốt đơn cho khách trên Facebook POS.
 * Mọi trường đều có thể thiếu (null); FacebookService.createOrderFromFacebook kiểm tra và báo lỗi tiếng Việt.
 *
 * @param shippingPayer ai chịu phí ship: SHOP / CUSTOMER (khác SHOP thì coi là khách trả)
 * @param paymentMethod ONLINE (PayOS) hoặc COD, mặc định ONLINE
 * @param manualDiscount số tiền người bán tự giảm thêm (VNĐ, đã đổi từ % nếu nhập %), như bán tại quầy
 */
public record FacebookOrderRequest(
        String psid,
        String customerName,
        String customerPhone,
        String customerAddress,
        String paymentMethod,
        Integer promotionId,
        Long shippingFee,
        String shippingPayer,
        List<Item> items,
        Long manualDiscount) {

    /** Một dòng trong giỏ: biến thể (product_detail) và số lượng mua. */
    public record Item(Integer detailId, Integer quantity) {
    }
}
