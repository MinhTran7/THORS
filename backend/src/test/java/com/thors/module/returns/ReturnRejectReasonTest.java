package com.thors.module.returns;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.thors.common.ApiException;
import com.thors.module.account.entity.Account;
import com.thors.module.returns.dto.ProcessReturnRequest;
import com.thors.module.returns.dto.ReturnRequestResponse;
import com.thors.module.returns.repository.ReturnRepository;
import com.thors.module.returns.service.ReturnService;
import com.thors.security.SessionAccess;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Từ chối yêu cầu trả hàng phải có lý do (≥ 5 ký tự); lý do lưu ở audit_log (RETURN_REJECTED). */
class ReturnRejectReasonTest {

    private static final int RETURN_ID = 22;

    private ReturnRepository repo;
    private ReturnService service;
    private ReturnRequestResponse ret;

    private static Account account(int id, String role) {
        return new Account(id, role, "Người dùng " + id, "hash", "u" + id + "@thors.vn", "0988888888", "Hà Nội",
                null, "ACTIVE", LocalDateTime.now(), LocalDateTime.now(), null, 1L, null);
    }

    private static ProcessReturnRequest reject(String note) {
        ProcessReturnRequest req = new ProcessReturnRequest();
        req.setAction("REJECT");
        req.setNote(note);
        return req;
    }

    @BeforeEach
    void setUp() {
        repo = mock(ReturnRepository.class);
        SessionAccess sessionAccess = mock(SessionAccess.class);
        service = new ReturnService(repo, sessionAccess);

        ret = new ReturnRequestResponse();
        ret.setReturnRequestId(RETURN_ID);
        ret.setOrderId(243);
        ret.setOrderNumber("ORD-1");
        ret.setItems(List.of());
        when(repo.findReturnRequestById(RETURN_ID)).thenReturn(Optional.of(ret));
        when(sessionAccess.current()).thenReturn(account(1, "OWNER"));
    }

    @Test
    @DisplayName("UTC-RET-038: Reject without a 5-character reason (REJECT_REASON_REQUIRED)")
    void rejectNeedsReason() {
        ret.setStatus("APPROVED");

        String msg = "Vui lòng nhập lý do từ chối (ít nhất 5 ký tự) để báo cho khách.";
        ApiException none = assertThrows(ApiException.class, () -> service.processReturnRequest(RETURN_ID, reject(null)));
        assertEquals(400, none.status);
        assertEquals("REJECT_REASON_REQUIRED", none.code);
        assertEquals(msg, none.getMessage());
        ApiException tooShort = assertThrows(ApiException.class, () -> service.processReturnRequest(RETURN_ID, reject("  ab  ")));
        assertEquals("REJECT_REASON_REQUIRED", tooShort.code);
        assertEquals(msg, tooShort.getMessage());
        verify(repo, never()).updateReturnRequestStatus(anyInt(), eq("REJECTED"), any(), any());
    }

    @Test
    @DisplayName("UTC-RET-039: Reject stores the trimmed reason in the audit log")
    void rejectStoresReasonInAuditLog() {
        ret.setStatus("PENDING");

        service.processReturnRequest(RETURN_ID, reject("  Ảnh không thấy lỗi, sản phẩm đã qua sử dụng  "));

        verify(repo).updateReturnRequestStatus(eq(RETURN_ID), eq("REJECTED"), eq(1), any());
        verify(repo).audit(1, "RETURN_REJECTED", RETURN_ID, "Ảnh không thấy lỗi, sản phẩm đã qua sử dụng");
    }

    @Test
    @DisplayName("UTC-RET-040: Reject a completed request (INVALID_STATE)")
    void cannotRejectFinishedRequest() {
        ret.setStatus("COMPLETED");

        ApiException e = assertThrows(ApiException.class,
                () -> service.processReturnRequest(RETURN_ID, reject("Sản phẩm đã qua sử dụng")));
        assertEquals(400, e.status);
        assertEquals("INVALID_STATE", e.code);
        assertEquals("Không thể từ chối yêu cầu đã hoàn tất hoặc đã bị từ chối.", e.getMessage());
    }
}
