package com.thors.module.returns.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import com.thors.module.returns.dto.ReturnableOrderResponse;
import java.time.LocalDateTime;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Hạn khách tự gửi yêu cầu trả hàng online (ReturnService.customerReturnBlock): 3 ngày kể từ lúc giao,
 * mỗi đơn một yêu cầu (bị từ chối thì được gửi lại). Viết theo sheet "Returns" UTC-RET-014..017.
 */
class ReturnWindowUnitTest {
    private static final LocalDateTime DELIVERED = LocalDateTime.of(2026, 11, 13, 9, 47, 42); // UTC

    private static ReturnableOrderResponse order(LocalDateTime deliveredAt, String lastReturnStatus) {
        ReturnableOrderResponse o = new ReturnableOrderResponse();
        o.setDeliveredAt(deliveredAt);
        o.setActiveReturnStatus(lastReturnStatus);
        return o;
    }

    @Test
    @DisplayName("UTC-RET-014: One minute before the 3-day deadline the customer may still send a request")
    void oneMinuteBeforeDeadlineIsAllowed() {
        assertNull(ReturnService.customerReturnBlock(order(DELIVERED, null), DELIVERED.plusDays(3).minusMinutes(1)));
    }

    @Test
    @DisplayName("UTC-RET-015: Exactly 3 days after delivery is blocked, deadline shown in Vietnam time")
    void exactlyThreeDaysIsBlocked() {
        assertEquals("Đã quá hạn 3 ngày kể từ lúc giao hàng (hạn trả đến 16:47 16/11/2026). "
                        + "Vui lòng liên hệ cửa hàng nếu cần hỗ trợ.",
                ReturnService.customerReturnBlock(order(DELIVERED, null), DELIVERED.plusDays(3)));
    }

    @Test
    @DisplayName("UTC-RET-016: No delivery time recorded blocks online returns")
    void noDeliveryTimeIsBlocked() {
        assertEquals("Chưa ghi nhận thời điểm giao thành công của đơn này nên không gửi yêu cầu trả hàng online được."
                        + " Vui lòng liên hệ cửa hàng.",
                ReturnService.customerReturnBlock(order(null, null), DELIVERED));
    }

    @Test
    @DisplayName("UTC-RET-017: One request per order; a rejected request may be sent again")
    void onePerOrderUnlessRejected() {
        LocalDateTime now = DELIVERED.plusDays(1);
        assertEquals("Đơn hàng này đã trả hàng xong, không thể gửi thêm yêu cầu trả hàng.",
                ReturnService.customerReturnBlock(order(DELIVERED, "COMPLETED"), now));
        assertEquals("Đơn hàng này đang có một yêu cầu trả hàng đang được xử lý.",
                ReturnService.customerReturnBlock(order(DELIVERED, "PENDING"), now));
        assertEquals("Đơn hàng này đang có một yêu cầu trả hàng đang được xử lý.",
                ReturnService.customerReturnBlock(order(DELIVERED, "APPROVED"), now));
        assertNull(ReturnService.customerReturnBlock(order(DELIVERED, "REJECTED"), now));
    }
}
