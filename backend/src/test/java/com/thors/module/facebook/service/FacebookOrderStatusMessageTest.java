package com.thors.module.facebook.service;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.thors.module.order.service.OrderService.FacebookOrderStatusEvent;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** Nội dung tin Messenger báo khách đơn Facebook khi đơn bị hủy / hết hạn / giao không thành công / giao lại. */
class FacebookOrderStatusMessageTest {

    private final FacebookService service = new FacebookService(null, null, null, null);

    private static FacebookOrderStatusEvent event(String status, String reason, boolean refundPending, boolean accountKnown) {
        return new FacebookOrderStatusEvent(
                7, "FB-20261212-1BA0CC", "psid-1", status, reason, null, 199_000L, refundPending, accountKnown);
    }

    @Test
    @DisplayName("UTC-FB-044: Cancelled unpaid order message")
    void cancelledUnpaidShowsReasonAndApology() {
        String msg = service.buildOrderStatusMessage(event("CANCELLED", "Giao không thành công: Khách không nghe máy", false, false));
        assertTrue(msg.contains("FB-20261212-1BA0CC đã bị hủy"), msg);
        assertTrue(msg.contains("Lý do: Giao không thành công: Khách không nghe máy"), msg);
        assertTrue(msg.contains("Xin lỗi"), msg);
        assertFalse(msg.contains("hoàn lại"), msg);
        assertTrue(msg.contains("/tracking/FB-20261212-1BA0CC"), msg);
    }

    @Test
    @DisplayName("UTC-FB-045: Cancelled paid order message")
    void cancelledPaidPromisesRefundOrAsksForAccount() {
        String known = service.buildOrderStatusMessage(event("CANCELLED", null, true, true));
        assertTrue(known.contains("hoàn lại 199.000 ₫"), known);

        String unknown = service.buildOrderStatusMessage(event("CANCELLED", null, true, false));
        assertTrue(unknown.contains("Số tài khoản"), unknown);
    }

    @Test
    @DisplayName("UTC-FB-046: Expired order message")
    void expiredTellsCustomerToReorder() {
        String msg = service.buildOrderStatusMessage(event("EXPIRED", null, false, false));
        assertTrue(msg.contains("đã hết hạn"), msg);
        assertTrue(msg.contains("lên lại đơn"), msg);
    }

    @Test
    @DisplayName("UTC-FB-047: Delivery failed and redelivering messages")
    void deliveryFailedAndRedelivering() {
        String failed = service.buildOrderStatusMessage(event("DELIVERY_FAILED", "Không liên lạc được", false, false));
        assertTrue(failed.contains("chưa giao được đơn hàng FB-20261212-1BA0CC"), failed);
        assertTrue(failed.contains("Lý do: Không liên lạc được"), failed);

        String again = service.buildOrderStatusMessage(event("REDELIVERING", null, false, false));
        assertTrue(again.contains("đang được giao lại"), again);
    }

    @Test
    @DisplayName("UTC-FB-048: Rejected paid order without account asks for one")
    void rejectedStillWorksAfterRefactor() {
        String msg = service.buildOrderStatusMessage(event("REJECTED", "Hết hàng", true, false));
        assertTrue(msg.contains("đã bị từ chối"), msg);
        assertTrue(msg.contains("Lý do: Hết hàng"), msg);
        assertTrue(msg.contains("Số tài khoản"), msg);
    }

    @Test
    @DisplayName("UTC-FB-049: Unknown order status sends nothing")
    void unknownStatusSendsNothing() {
        assertNull(service.buildOrderStatusMessage(event("COMPLETED", null, false, false)));
    }
}
