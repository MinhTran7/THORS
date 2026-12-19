package com.thors.module.returns;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.thors.common.ApiException;
import com.thors.module.returns.repository.ReturnRepository;
import com.thors.module.returns.service.ReturnService;
import com.thors.security.SessionAccess;
import java.lang.reflect.Method;
import java.math.BigDecimal;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Tiền hoàn trả hàng tính theo phần khách thực trả (đã trừ voucher / giảm tay của đơn) và không vượt số đã trả.
 * Ví dụ thật: đơn 720.000 đ tiền hàng, voucher -100.000 đ, khách trả 620.000 đ, trước đây hoàn 720.000 đ.
 */
class ReturnRefundCapTest {

    private static final int ORDER_ID = 108;

    private ReturnRepository repo;
    private ReturnService service;

    @BeforeEach
    void setUp() {
        repo = mock(ReturnRepository.class);
        service = new ReturnService(repo, mock(SessionAccess.class));
        when(repo.orderAmounts(ORDER_ID)).thenReturn(
                new ReturnRepository.OrderAmounts(new BigDecimal("720000"), new BigDecimal("620000"), BigDecimal.ZERO));
    }

    private Object ratio() throws Exception {
        Method m = ReturnService.class.getDeclaredMethod("paidRatio", int.class);
        m.setAccessible(true);
        return m.invoke(service, ORDER_ID);
    }

    private void ensure(BigDecimal refund) throws Throwable {
        Method m = ReturnService.class.getDeclaredMethod("ensureRefundWithinPaid", int.class, BigDecimal.class);
        m.setAccessible(true);
        try {
            m.invoke(service, ORDER_ID, refund);
        } catch (java.lang.reflect.InvocationTargetException e) {
            throw e.getCause();
        }
    }

    private static BigDecimal defaultRefund(BigDecimal unitPrice, int qty, Object ratio) throws Exception {
        Method m = ReturnService.class.getDeclaredMethod("defaultRefund", BigDecimal.class, int.class, ratio.getClass());
        m.setAccessible(true);
        return (BigDecimal) m.invoke(null, unitPrice, qty, ratio);
    }

    @Test
    @DisplayName("UTC-RET-041: Default refund shares the order voucher")
    void defaultRefundSharesOrderVoucher() throws Exception {
        // 4 chiếc x 180.000 = 720.000 -> hoàn đúng 620.000 (khách đã trả)
        assertEquals(new BigDecimal("620000"), defaultRefund(new BigDecimal("180000"), 4, ratio()));
        // Trả 1 chiếc: 180.000 x 620/720 = 155.000
        assertEquals(new BigDecimal("155000"), defaultRefund(new BigDecimal("180000"), 1, ratio()));
    }

    @Test
    @DisplayName("UTC-RET-042: No discount keeps the full price")
    void noDiscountKeepsFullPrice() throws Exception {
        when(repo.orderAmounts(ORDER_ID)).thenReturn(
                new ReturnRepository.OrderAmounts(new BigDecimal("155000"), new BigDecimal("155000"), BigDecimal.ZERO));
        assertEquals(new BigDecimal("155000"), defaultRefund(new BigDecimal("155000"), 1, ratio()));
    }

    @Test
    @DisplayName("UTC-RET-043: Refund above the amount paid (REFUND_EXCEEDS_PAID)")
    void refundOverPaidIsRejected() {
        when(repo.completedRefundTotal(ORDER_ID)).thenReturn(new BigDecimal("540000"));
        // Đã hoàn 540.000, còn tối đa 80.000: hoàn 180.000 nữa là vượt
        ApiException ex = assertThrows(ApiException.class, () -> ensure(new BigDecimal("180000")));
        assertEquals(400, ex.status);
        assertEquals("REFUND_EXCEEDS_PAID", ex.code);
        assertEquals("Tổng tiền hoàn vượt số khách đã trả cho tiền hàng của đơn (còn hoàn tối đa 80.000 ₫).", ex.getMessage());
        assertDoesNotThrow(() -> ensure(new BigDecimal("80000")));
    }
}
