package com.thors.module.returns;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.thors.common.ApiException;
import com.thors.module.returns.dto.ReturnableOrderResponse;
import com.thors.module.returns.repository.ReturnRepository;
import com.thors.module.returns.service.ReturnService;
import com.thors.security.SessionAccess;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Trang tra cứu đơn công khai: xác thực 4 số cuối SĐT và nút "Đã nhận được hàng". */
class TrackingPhoneVerificationTest {

    private static final String NUMBER = "ORD-20261108-FB5F22";

    private ReturnRepository repo;
    private ReturnService service;
    private ReturnableOrderResponse order;

    @BeforeEach
    void setUp() {
        repo = mock(ReturnRepository.class);
        service = new ReturnService(repo, mock(SessionAccess.class));
        order = new ReturnableOrderResponse();
        order.setOrderId(46);
        order.setOrderNumber(NUMBER);
        order.setOrderStatus("DELIVERED");
        order.setCustomerPhone("0566238971");
        order.setDeliveryAddress("Thành An Đông Lỗ, Xã Hiệp Hoà, Tỉnh Bắc Ninh");
        when(repo.findOrderByNumber(NUMBER)).thenReturn(Optional.of(order));
        when(repo.findOrderItemsWithReturnedStats(anyInt())).thenReturn(List.of());
    }

    @Test
    @DisplayName("UTC-RET-005: Last 4 digits or the full number verify")
    void lastFourDigitsOrFullNumberVerify() {
        assertTrue(service.trackOrder(NUMBER, "8971").isVerified());
        assertTrue(service.trackOrder(NUMBER, "0566 238 971").isVerified());
        assertTrue(service.trackOrder(NUMBER, "+84566238971").isVerified());
    }

    @Test
    @DisplayName("UTC-RET-006: Short or wrong input does not verify")
    void shortOrWrongInputDoesNotVerify() {
        assertFalse(service.trackOrder(NUMBER, "1").isVerified());    // trước đây 1 chữ số trùng số cuối là qua
        assertFalse(service.trackOrder(NUMBER, "971").isVerified());
        assertFalse(service.trackOrder(NUMBER, "1234").isVerified());
        assertFalse(service.trackOrder(NUMBER, "").isVerified());
    }

    @Test
    @DisplayName("UTC-RET-007: Order without a phone never verifies")
    void orderWithoutPhoneNeverVerifies() {
        order.setCustomerPhone(null);
        assertFalse(service.trackOrder(NUMBER, "0000").isVerified()); // trước đây nhập gì cũng qua
    }

    @Test
    @DisplayName("UTC-RET-011: Verified customer confirms receipt")
    void verifiedCustomerCanConfirmReceived() {
        when(repo.markOrderReceived(46)).thenReturn(true);

        service.confirmReceived(NUMBER, "8971");

        verify(repo).markOrderReceived(46);
    }

    @Test
    @DisplayName("UTC-RET-012: Confirm receipt with a wrong phone (PHONE_NOT_VERIFIED)")
    void confirmReceivedRequiresPhone() {
        ApiException e = assertThrows(ApiException.class, () -> service.confirmReceived(NUMBER, "1"));

        assertEquals(403, e.status);
        assertEquals("PHONE_NOT_VERIFIED", e.code);
        assertEquals("Vui lòng xác thực đúng 4 số cuối số điện thoại người nhận.", e.getMessage());
        verify(repo, never()).markOrderReceived(anyInt());
    }

    @Test
    @DisplayName("UTC-RET-009: 5 wrong attempts lock the order (PHONE_TOO_MANY_ATTEMPTS)")
    void fiveWrongAttemptsLockTheOrderEvenForTheRightPhone() {
        for (int i = 0; i < 5; i++) {
            assertFalse(service.trackOrder(NUMBER, "000" + i).isVerified());
        }

        // Đang khóa: nhập đúng cũng bị chặn, để không dò tiếp được
        ApiException e = assertThrows(ApiException.class, () -> service.trackOrder(NUMBER, "8971"));
        assertEquals(429, e.status);
        assertEquals("PHONE_TOO_MANY_ATTEMPTS", e.code);
        assertEquals("Bạn đã nhập sai số điện thoại quá 5 lần. Vui lòng thử lại sau 15 phút.", e.getMessage());
        // Khóa áp cho cả nút "Đã nhận được hàng" (cùng mã đơn)
        assertEquals(429, assertThrows(ApiException.class, () -> service.confirmReceived(NUMBER, "8971")).status);
        verify(repo, never()).markOrderReceived(anyInt());
    }

    @Test
    @DisplayName("UTC-RET-010: Opening the page is not counted; a correct phone resets the counter")
    void openingPageWithoutPhoneIsNotCountedAndSuccessResetsCounter() {
        // Mỗi lần tra cứu đọc đơn mới từ DB (trackOrder che SĐT ngay trên object trả về khi chưa xác thực)
        when(repo.findOrderByNumber(NUMBER)).thenAnswer(inv -> {
            ReturnableOrderResponse fresh = new ReturnableOrderResponse();
            fresh.setOrderId(46);
            fresh.setOrderNumber(NUMBER);
            fresh.setOrderStatus("DELIVERED");
            fresh.setCustomerPhone("0566238971");
            fresh.setDeliveryAddress("Thành An Đông Lỗ, Xã Hiệp Hoà, Tỉnh Bắc Ninh");
            return Optional.of(fresh);
        });
        for (int i = 0; i < 10; i++) {
            assertFalse(service.trackOrder(NUMBER, "").isVerified()); // mở trang lần đầu, chưa nhập SĐT
        }
        for (int i = 0; i < 4; i++) {
            service.trackOrder(NUMBER, "000" + i);
        }
        assertTrue(service.trackOrder(NUMBER, "8971").isVerified()); // lần đúng xóa bộ đếm
        for (int i = 0; i < 4; i++) {
            assertFalse(service.trackOrder(NUMBER, "111" + i).isVerified()); // chưa bị khóa
        }
    }

    @Test
    @DisplayName("UTC-RET-013: Confirm receipt before delivery (ORDER_NOT_DELIVERED)")
    void confirmReceivedOnlyForDeliveredOrders() {
        order.setOrderStatus("SHIPPING");

        ApiException e = assertThrows(ApiException.class, () -> service.confirmReceived(NUMBER, "8971"));

        assertEquals(409, e.status);
        assertEquals("ORDER_NOT_DELIVERED", e.code);
        assertEquals("Đơn hàng chưa được giao nên chưa thể xác nhận đã nhận hàng.", e.getMessage());
        verify(repo, never()).markOrderReceived(anyInt());
    }
}
