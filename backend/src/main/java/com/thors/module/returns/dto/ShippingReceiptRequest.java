package com.thors.module.returns.dto;

import java.math.BigDecimal;

/**
 * Body của PUT /api/returns/mine/orders/{orderId}/shipping-receipt: khách báo đã gửi hàng trả về
 * (mã vận đơn, tiền cước đã trả, ảnh biên lai cước). Sửa lại được khi phiếu còn ở trạng thái Đã duyệt.
 */
public class ShippingReceiptRequest {
    private String trackingCode;
    private BigDecimal shippingFee;
    private String receiptUrl;

    public String getTrackingCode() {
        return trackingCode;
    }

    public void setTrackingCode(String trackingCode) {
        this.trackingCode = trackingCode;
    }

    public BigDecimal getShippingFee() {
        return shippingFee;
    }

    public void setShippingFee(BigDecimal shippingFee) {
        this.shippingFee = shippingFee;
    }

    public String getReceiptUrl() {
        return receiptUrl;
    }

    public void setReceiptUrl(String receiptUrl) {
        this.receiptUrl = receiptUrl;
    }
}
