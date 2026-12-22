package com.thors.module.order.dto;

import java.math.BigDecimal;
import java.util.List;

/**
 * Dữ liệu trang Đặt hàng gửi lên khi khách bấm "Đặt hàng". Không có giá sản phẩm hay tổng tiền: backend tự tính.
 * Địa chỉ: gửi shippingAddressId hoặc shippingAddress. Hàng: gửi cartItemIds hoặc items (không gửi cả hai).
 */
public record CreateOrderRequest(
        Integer shippingAddressId,          // khi chọn địa chỉ đã lưu
        ShippingAddressInput shippingAddress, // khi không lưu địa chỉ mới
        String paymentMethod,               // "COD" | "ONLINE"
        String note,
        List<Integer> cartItemIds,          // mua từ giỏ hàng
        List<Item> items,                   // "Mua ngay"
        Integer promotionId,
        String requestId,                   // mã chống gửi trùng do trang Đặt hàng tạo cho mỗi lần đặt
        BigDecimal shippingFee              // phí ship khách đang thấy; khác phí tính lại thì báo khách xem lại
) {
    /** Giữ constructor cũ (không có requestId) cho code / test đang dùng. */
    public CreateOrderRequest(Integer shippingAddressId, ShippingAddressInput shippingAddress, String paymentMethod,
                              String note, List<Integer> cartItemIds, List<Item> items, Integer promotionId) {
        this(shippingAddressId, shippingAddress, paymentMethod, note, cartItemIds, items, promotionId, null);
    }

    /** Giữ constructor cũ (không có phí ship) cho code / test đang dùng. */
    public CreateOrderRequest(Integer shippingAddressId, ShippingAddressInput shippingAddress, String paymentMethod,
                              String note, List<Integer> cartItemIds, List<Item> items, Integer promotionId,
                              String requestId) {
        this(shippingAddressId, shippingAddress, paymentMethod, note, cartItemIds, items, promotionId, requestId, null);
    }

    /** Địa chỉ nhận nhập mới, theo địa giới 2 cấp (Tỉnh/Thành, Phường/Xã). */
    public record ShippingAddressInput(
            String recipientName,
            String phone,
            String provinceName,
            String wardName,
            String addressDetail) {}

    /** Một món "Mua ngay": biến thể (màu + size) và số lượng. */
    public record Item(Integer productVariantId, Integer quantity) {}
}
