package com.thors.module.returns;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.thors.common.ApiException;
import com.thors.module.returns.dto.ReturnableOrderResponse;
import com.thors.module.returns.repository.ReturnRepository;
import com.thors.module.returns.service.ReturnService;
import com.thors.security.SessionAccess;
import java.util.Optional;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Khách tự khai tài khoản nhận hoàn trên trang tra cứu đơn (đơn đã thanh toán bị hủy / từ chối). */
class ReturnRefundAccountPublicTest {

    private static final String NUMBER = "FB-20261211-ECA1A0";

    private ReturnRepository repo;
    private ReturnService service;

    @BeforeEach
    void setUp() {
        repo = mock(ReturnRepository.class);
        service = new ReturnService(repo, mock(SessionAccess.class));
    }

    private void order(String paymentStatus) {
        // Mỗi lần gọi trả bản mới (trackOrder sửa đối tượng: che SĐT / gắn tài khoản)
        when(repo.findOrderByNumber(NUMBER)).thenAnswer(inv -> {
            ReturnableOrderResponse o = new ReturnableOrderResponse();
            o.setOrderId(41);
            o.setOrderNumber(NUMBER);
            o.setOrderStatus("CANCELLED");
            o.setPaymentStatus(paymentStatus);
            o.setCustomerPhone("0566238971");
            return Optional.of(o);
        });
    }

    @Test
    @DisplayName("UTC-RET-048: Save the refund account and show the last 4 digits")
    void savesAccountAndShowsMaskedNumber() {
        order("REFUND_PENDING");
        when(repo.saveTrackingRefundAccount(41, "970422", "0123456789", "NGUYEN VAN DONG")).thenReturn(true);
        when(repo.findRefundAccount(41)).thenReturn(Optional.of(new String[] {"970422", "0123456789", "NGUYEN VAN DONG"}));

        ReturnableOrderResponse res = service.submitRefundAccount(NUMBER, "8971", "970422", "0123 456 789", " nguyen van dong ");

        verify(repo).saveTrackingRefundAccount(41, "970422", "0123456789", "NGUYEN VAN DONG");
        assertEquals("6789", res.getRefundAccountLast4());
        assertEquals("970422", res.getRefundBankBin());
    }

    @Test
    @DisplayName("UTC-RET-049: Wrong phone (PHONE_NOT_VERIFIED)")
    void wrongPhoneIsRejected() {
        order("REFUND_PENDING");
        ApiException ex = assertThrows(ApiException.class,
                () -> service.submitRefundAccount(NUMBER, "1111", "970422", "0123456789", "NGUYEN VAN DONG"));
        assertEquals(403, ex.status);
        assertEquals("PHONE_NOT_VERIFIED", ex.code);
        assertEquals("Vui lòng xác thực đúng 4 số cuối số điện thoại người nhận.", ex.getMessage());
        verify(repo, never()).saveTrackingRefundAccount(anyInt(), anyString(), anyString(), anyString());
    }

    @Test
    @DisplayName("UTC-RET-050: Order is not waiting for a refund (REFUND_NOT_PENDING)")
    void onlyWhenRefundPending() {
        order("PAID");
        ApiException ex = assertThrows(ApiException.class,
                () -> service.submitRefundAccount(NUMBER, "8971", "970422", "0123456789", "NGUYEN VAN DONG"));
        assertEquals(409, ex.status);
        assertEquals("REFUND_NOT_PENDING", ex.code);
        assertEquals("Đơn hàng này không ở trạng thái chờ hoàn tiền.", ex.getMessage());
    }

    @Test
    @DisplayName("UTC-RET-051: Invalid bank, number, name or company account (REFUND_ACCOUNT)")
    void invalidAccountsAreRejected() {
        order("REFUND_PENDING");
        assertRefundAccount("Vui lòng chọn ngân hàng nhận tiền hoàn.",
                () -> service.submitRefundAccount(NUMBER, "8971", "", "0123456789", "NGUYEN VAN DONG"));
        assertRefundAccount("Số tài khoản chỉ gồm 6–19 chữ số.",
                () -> service.submitRefundAccount(NUMBER, "8971", "970422", "12ab", "NGUYEN VAN DONG"));
        assertRefundAccount("Vui lòng nhập tên chủ tài khoản.",
                () -> service.submitRefundAccount(NUMBER, "8971", "970422", "0123456789", "  "));
        // Ví trung gian / tài khoản công ty
        assertRefundAccount("Không dùng tài khoản công ty trung gian / ví điện tử. Vui lòng nhập tài khoản ngân hàng cá nhân.",
                () -> service.submitRefundAccount(NUMBER, "8971", "970422", "0123456789", "CONG TY CP DICH VU DI DONG"));
        verify(repo, never()).saveTrackingRefundAccount(anyInt(), anyString(), anyString(), anyString());
    }

    private static void assertRefundAccount(String message, org.junit.jupiter.api.function.Executable call) {
        ApiException e = assertThrows(ApiException.class, call);
        assertEquals(400, e.status);
        assertEquals("REFUND_ACCOUNT", e.code);
        assertEquals(message, e.getMessage());
    }

    @Test
    @DisplayName("UTC-RET-052: Tracking without a phone hides the refund account")
    void trackingHidesAccountWhenNotVerified() {
        order("REFUND_PENDING");
        ReturnableOrderResponse res = service.trackOrder(NUMBER, "");
        assertNull(res.getRefundAccountLast4());
        verify(repo, never()).findRefundAccount(anyInt());
    }
}
