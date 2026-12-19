package com.thors.module.returns.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.thors.module.returns.dto.ReturnRequestResponse;
import java.math.BigDecimal;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** Nội dung email "đã hoàn tiền" gửi khách khi hoàn tất yêu cầu đổi trả. */
class ReturnMailServiceTest {

    private static ReturnRequestResponse completed(BigDecimal shippingFee) {
        ReturnRequestResponse r = new ReturnRequestResponse();
        r.setReturnRequestId(18);
        r.setOrderNumber("ORD-20261130-C84306");
        r.setBankCode("MB");
        r.setBankAccountNumber("0123453242424");
        r.setBankAccountName("NGUYEN VAN A");
        r.setReturnShippingFee(shippingFee);
        ReturnRequestResponse.ItemDetail item = new ReturnRequestResponse.ItemDetail();
        item.setProductName("Áo baby doll");
        item.setSize("M");
        item.setColor("Xám");
        item.setQuantityReceived(1);
        item.setRefundAmount(new BigDecimal("190000"));
        r.setItems(List.of(item));
        return r;
    }

    @Test
    @DisplayName("UTC-RET-069: Refund email lists items, total and a masked account")
    void bodyListsItemsTotalAndMaskedAccount() {
        String body = ReturnMailService.refundedBody(new ReturnMailService.Recipient("Đông", "a@b.vn"), completed(BigDecimal.ZERO));

        assertTrue(body.startsWith("Xin chào Đông,"));
        assertTrue(body.contains("đơn ORD-20261130-C84306"));
        assertTrue(body.contains("Áo baby doll (M / Xám) x1"));
        assertTrue(body.contains("Tổng tiền hoàn: 190.000 ₫"));
        assertTrue(body.contains("MB ****2424 - NGUYEN VAN A")); // chỉ lộ 4 số cuối
        assertFalse(body.contains("0123453242424"));
        assertFalse(body.contains("Bồi hoàn phí gửi hàng")); // không có phí ship thì không ghi
    }

    @Test
    @DisplayName("UTC-RET-070: Shipping reimbursement is added to the total")
    void shippingReimbursementAddedToTotal() {
        String body = ReturnMailService.refundedBody(new ReturnMailService.Recipient(null, "a@b.vn"), completed(new BigDecimal("30000")));

        assertTrue(body.startsWith("Xin chào bạn,"));
        assertTrue(body.contains("Bồi hoàn phí gửi hàng: 30.000 ₫"));
        assertTrue(body.contains("Tổng tiền hoàn: 220.000 ₫"));
    }

    @Test
    @DisplayName("UTC-RET-071: Mask an account number")
    void maskShortAccountUnchanged() {
        assertEquals("1234", ReturnMailService.maskAccount("1234"));
        assertEquals("****5678", ReturnMailService.maskAccount("12345678"));
    }
}
