package com.thors.module.returns;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.thors.common.ApiException;
import com.thors.module.account.entity.Account;
import com.thors.module.returns.dto.ReturnRequestResponse;
import com.thors.module.returns.dto.ShippingReceiptRequest;
import com.thors.module.returns.repository.ReturnRepository;
import com.thors.module.returns.service.ReturnService;
import com.thors.security.SessionAccess;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Khách báo biên lai cước gửi hàng trả về (mã vận đơn, tiền cước, ảnh biên lai) cho đơn của mình. */
class ReturnShippingReceiptTest {

    private static final int CUSTOMER_ID = 7;
    private static final int ORDER_ID = 243;
    private static final int RETURN_ID = 19;
    private static final String RECEIPT = "https://res.cloudinary.com/demo/image/upload/receipt.jpg";

    private ReturnRepository repo;
    private SessionAccess sessionAccess;
    private ReturnService service;
    private ReturnRequestResponse ret;

    private static Account account(int id, String role) {
        return new Account(id, role, "Người dùng " + id, "hash", "u" + id + "@thors.vn", "0988888888", "Hà Nội",
                null, "ACTIVE", LocalDateTime.now(), LocalDateTime.now(), null, 1L, null);
    }

    private static ShippingReceiptRequest receipt(String tracking, String fee, String url) {
        ShippingReceiptRequest r = new ShippingReceiptRequest();
        r.setTrackingCode(tracking);
        r.setShippingFee(fee == null ? null : new BigDecimal(fee));
        r.setReceiptUrl(url);
        return r;
    }

    @BeforeEach
    void setUp() {
        repo = mock(ReturnRepository.class);
        sessionAccess = mock(SessionAccess.class);
        service = new ReturnService(repo, sessionAccess);

        ret = new ReturnRequestResponse();
        ret.setReturnRequestId(RETURN_ID);
        ret.setOrderId(ORDER_ID);
        ret.setStatus("APPROVED");
        ret.setReturnShippingPayer("SHOP");
        ret.setBankAccountNumber("0359071455");
        when(repo.orderOwnerId(ORDER_ID)).thenReturn(CUSTOMER_ID);
        when(repo.latestReturnRequestIdForOrder(ORDER_ID)).thenReturn(Optional.of(RETURN_ID));
        when(repo.findReturnRequestById(RETURN_ID)).thenReturn(Optional.of(ret));
        when(sessionAccess.current()).thenReturn(account(CUSTOMER_ID, "CUSTOMER"));
    }

    @Test
    void customerSubmitsReceiptWhenApproved() {
        service.submitMyShippingReceipt(ORDER_ID, receipt(" S123456 ", "32000", RECEIPT));

        verify(repo).updateShippingReceipt(RETURN_ID, "S123456", new BigDecimal("32000"), RECEIPT);
        verify(repo).audit(eq(CUSTOMER_ID), eq("RETURN_SHIPPING_RECEIPT"), eq(RETURN_ID), anyString());
    }

    @Test
    void freeShipmentNeedsNoReceipt() {
        service.submitMyShippingReceipt(ORDER_ID, receipt("VTP1", "0", null));

        verify(repo).updateShippingReceipt(RETURN_ID, "VTP1", new BigDecimal("0"), null);
    }

    @Test
    void validatesInput() {
        assertEquals("RECEIPT_REQUIRED", code(receipt("GHN1", "25000", " ")));
        assertEquals("TRACKING_REQUIRED", code(receipt("  ", "0", null)));
        assertEquals("INVALID_SHIPPING_FEE", code(receipt("GHN1", "-1", null)));
        assertEquals("INVALID_SHIPPING_FEE", code(receipt("GHN1", "2000001", RECEIPT)));
        assertEquals("INVALID_SHIPPING_FEE", code(receipt("GHN1", null, null)));
        assertEquals("INVALID_RECEIPT", code(receipt("GHN1", "20000", "javascript:alert(1)")));
        verify(repo, never()).updateShippingReceipt(anyInt(), any(), any(), any());
    }

    @Test
    void onlyWhileApproved() {
        ret.setStatus("PENDING");
        assertEquals("INVALID_STATE", code(receipt("S1", "0", null)));
        ret.setStatus("RECEIVED");
        assertEquals("INVALID_STATE", code(receipt("S1", "0", null)));
    }

    @Test
    void someoneElsesOrderIsNotFound() {
        when(repo.orderOwnerId(ORDER_ID)).thenReturn(99);

        ApiException e = assertThrows(ApiException.class, () -> service.submitMyShippingReceipt(ORDER_ID, receipt("S1", "0", null)));
        assertEquals(404, e.status);
        assertEquals(404, assertThrows(ApiException.class, () -> service.getMyShippingReceipt(ORDER_ID)).status);
    }

    @Test
    void staffCannotUseCustomerEndpoint() {
        when(sessionAccess.current()).thenReturn(account(1, "OWNER"));

        assertEquals(403, assertThrows(ApiException.class, () -> service.getMyShippingReceipt(ORDER_ID)).status);
    }

    @Test
    void getReturnsOnlyShippingFieldsNotBankAccount() {
        ret.setReturnTrackingCode("S1");
        ret.setCustomerShippingFee(new BigDecimal("30000"));
        ret.setShippingReceiptUrl(RECEIPT);

        Map<String, Object> out = service.getMyShippingReceipt(ORDER_ID);

        assertEquals(RETURN_ID, out.get("returnRequestId"));
        assertEquals("S1", out.get("trackingCode"));
        assertEquals(RECEIPT, out.get("receiptUrl"));
        assertFalse(out.containsKey("bankAccountNumber"));

        when(repo.latestReturnRequestIdForOrder(ORDER_ID)).thenReturn(Optional.empty());
        assertTrue(service.getMyShippingReceipt(ORDER_ID).isEmpty());
    }

    private String code(ShippingReceiptRequest r) {
        return assertThrows(ApiException.class, () -> service.submitMyShippingReceipt(ORDER_ID, r)).code;
    }
}
