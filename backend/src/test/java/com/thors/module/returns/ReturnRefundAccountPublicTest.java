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
    void wrongPhoneIsRejected() {
        order("REFUND_PENDING");
        ApiException ex = assertThrows(ApiException.class,
                () -> service.submitRefundAccount(NUMBER, "1111", "970422", "0123456789", "NGUYEN VAN DONG"));
        assertEquals(403, ex.status);
        verify(repo, never()).saveTrackingRefundAccount(anyInt(), anyString(), anyString(), anyString());
    }

    @Test
    void onlyWhenRefundPending() {
        order("PAID");
        ApiException ex = assertThrows(ApiException.class,
                () -> service.submitRefundAccount(NUMBER, "8971", "970422", "0123456789", "NGUYEN VAN DONG"));
        assertEquals(409, ex.status);
    }

    @Test
    void invalidAccountsAreRejected() {
        order("REFUND_PENDING");
        assertEquals(400, assertThrows(ApiException.class,
                () -> service.submitRefundAccount(NUMBER, "8971", "", "0123456789", "NGUYEN VAN DONG")).status);
        assertEquals(400, assertThrows(ApiException.class,
                () -> service.submitRefundAccount(NUMBER, "8971", "970422", "12ab", "NGUYEN VAN DONG")).status);
        assertEquals(400, assertThrows(ApiException.class,
                () -> service.submitRefundAccount(NUMBER, "8971", "970422", "0123456789", "  ")).status);
        // Ví trung gian / tài khoản công ty
        assertEquals(400, assertThrows(ApiException.class,
                () -> service.submitRefundAccount(NUMBER, "8971", "970422", "0123456789", "CONG TY CP DICH VU DI DONG")).status);
        verify(repo, never()).saveTrackingRefundAccount(anyInt(), anyString(), anyString(), anyString());
    }

    @Test
    void trackingHidesAccountWhenNotVerified() {
        order("REFUND_PENDING");
        ReturnableOrderResponse res = service.trackOrder(NUMBER, "");
        assertNull(res.getRefundAccountLast4());
        verify(repo, never()).findRefundAccount(anyInt());
    }
}
