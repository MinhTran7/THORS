package com.thors.module.facebook.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.thors.module.returns.service.ReturnService.FacebookReturnStatusEvent;
import java.math.BigDecimal;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** Nội dung tin Messenger báo khách đơn Facebook khi phiếu trả hàng đổi trạng thái. */
class FacebookReturnMessageTest {

    private final FacebookService service = new FacebookService(null, null, null, null);

    private static FacebookReturnStatusEvent event(String status, String reason, BigDecimal amount) {
        return new FacebookReturnStatusEvent(31, "FB-20261201-0D268F", "psid-1", status, reason, amount);
    }

    @Test
    @DisplayName("UTC-FB-040: Approved return message")
    void approvedTellsCustomerStaffWillMessageAboutShipping() {
        String msg = service.buildReturnStatusMessage(event("APPROVED", null, null));
        assertTrue(msg.contains("đã duyệt yêu cầu trả hàng đơn FB-20261201-0D268F"), msg);
        assertTrue(msg.contains("phí vận chuyển"), msg);
        assertTrue(msg.contains("/tracking/FB-20261201-0D268F"), msg);
    }

    @Test
    @DisplayName("UTC-FB-041: Rejected return message includes the reason")
    void rejectedIncludesReason() {
        String msg = service.buildReturnStatusMessage(event("REJECTED", "Quá thời hạn 3 ngày trả hàng", null));
        assertTrue(msg.contains("chưa được chấp nhận"), msg);
        assertTrue(msg.contains("Lý do: Quá thời hạn 3 ngày trả hàng"), msg);
    }

    @Test
    @DisplayName("UTC-FB-042: Completed return message shows the refund")
    void completedShowsRefundAmount() {
        String msg = service.buildReturnStatusMessage(event("COMPLETED", null, new BigDecimal("155000")));
        assertTrue(msg.contains("chuyển khoản hoàn 155.000 ₫"), msg);

        String noMoney = service.buildReturnStatusMessage(event("COMPLETED", null, BigDecimal.ZERO));
        assertFalse(noMoney.contains("chuyển khoản hoàn"), noMoney);
    }

    @Test
    @DisplayName("UTC-FB-043: Unknown return status sends nothing")
    void unknownStatusSendsNothing() {
        assertNull(service.buildReturnStatusMessage(event("PENDING", null, null)));
    }

    @Test
    @DisplayName("UTC-FB-051: Tagged message without a page token returns an error")
    void noPageTokenFailsWithoutCallingFacebook() {
        Map<String, Object> res = service.sendMessageToCustomerWithDetails("psid-1", "hi", "POST_PURCHASE_UPDATE");
        assertEquals(false, res.get("success"));
        assertEquals("Chưa cấu hình Facebook Page Token trên hệ thống.", res.get("error"));
    }
}
