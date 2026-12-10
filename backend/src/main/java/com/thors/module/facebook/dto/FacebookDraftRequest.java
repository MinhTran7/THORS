package com.thors.module.facebook.dto;

import java.util.List;

/**
 * Body của PUT /api/facebook/webhook/draft: hóa đơn đang soạn cho một khách Facebook (chưa chốt).
 * Mỗi lần thêm / bớt món, Facebook POS gửi lại toàn bộ hóa đơn; server giữ hàng đúng theo danh sách này.
 *
 * Kèm thông tin đang gõ (người nhận, cách trả tiền, mã giảm giá, phí ship) để tải lại trang / đổi máy vẫn còn;
 * các trường này có thể thiếu (null), chỉ để lưu nháp, khi chốt đơn mới kiểm tra.
 *
 * @param psid  khách Facebook đang soạn hóa đơn
 * @param items các món và số lượng; rỗng = bỏ nháp, nhả hết hàng đang giữ
 */
public record FacebookDraftRequest(
        String psid,
        List<FacebookOrderRequest.Item> items,
        String customerName,
        String customerPhone,
        String customerAddress,
        String paymentMethod,
        Integer promotionId,
        Long shippingFee) {
}
