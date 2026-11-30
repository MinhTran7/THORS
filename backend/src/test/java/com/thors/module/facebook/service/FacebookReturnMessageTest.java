package com.thors.module.facebook.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.thors.module.returns.service.ReturnService.FacebookReturnStatusEvent;
import java.math.BigDecimal;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** Nội dung tin Messenger báo khách đơn Facebook khi phiếu trả hàng đổi trạng thái. */
class FacebookReturnMessageTest {

    private final FacebookService service = new FacebookService(null, null, null, null);

    private static FacebookReturnStatusEvent event(String status, String reason, BigDecimal amount) {
        return new FacebookReturnStatusEvent(31, "FB-20261201-0D268F", "psid-1", status, reason, amount);
    }

    @Test
    void approvedTellsCustomerStaffWillMessageAboutShipping() {
        String msg = service.buildReturnStatusMessage(event("APPROVED", null, null));
        assertTrue(msg.contains("đã duyệt yêu cầu trả hàng đơn FB-20261201-0D268F"), msg);
        assertTrue(msg.contains("phí vận chuyển"), msg);
        assertTrue(msg.contains("/tracking/FB-20261201-0D268F"), msg);
    }

    @Test
    void rejectedIncludesReason() {
        String msg = service.buildReturnStatusMessage(event("REJECTED", "Quá thời hạn 3 ngày trả hàng", null));
        assertTrue(msg.contains("chưa được chấp nhận"), msg);
        assertTrue(msg.contains("Lý do: Quá thời hạn 3 ngày trả hàng"), msg);
    }

    @Test
    void completedShowsRefundAmount() {
        String msg = service.buildReturnStatusMessage(event("COMPLETED", null, new BigDecimal("155000")));
        assertTrue(msg.contains("chuyển khoản hoàn 155.000 ₫"), msg);

        String noMoney = service.buildReturnStatusMessage(event("COMPLETED", null, BigDecimal.ZERO));
        assertFalse(noMoney.contains("chuyển khoản hoàn"), noMoney);
    }

    @Test
    void unknownStatusSendsNothing() {
        assertNull(service.buildReturnStatusMessage(event("PENDING", null, null)));
    }

    @Test
    void noPageTokenFailsWithoutCallingFacebook() {
        Map<String, Object> res = service.sendMessageToCustomerWithDetails("psid-1", "hi", "POST_PURCHASE_UPDATE");
        assertEquals(false, res.get("success"));
    }
}
