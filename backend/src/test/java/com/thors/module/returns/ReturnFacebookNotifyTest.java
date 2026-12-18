package com.thors.module.returns;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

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
import org.mockito.ArgumentCaptor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.test.util.ReflectionTestUtils;

/** Phiếu trả hàng của đơn Facebook đổi trạng thái thì phát sự kiện để nhắn Messenger cho khách; đơn web thì không. */
class ReturnFacebookNotifyTest {

    private static final int RETURN_ID = 31;
    private static final int ORDER_ID = 260;

    private ReturnRepository repo;
    private ApplicationEventPublisher events;
    private ReturnService service;
    private ReturnRequestResponse ret;

    private static Account account(int id, String role) {
        return new Account(id, role, "Người dùng " + id, "hash", "u" + id + "@thors.vn", "0988888888", "Hà Nội",
                null, "ACTIVE", LocalDateTime.now(), LocalDateTime.now(), null, 1L, null);
    }

    private static ProcessReturnRequest action(String action, String note) {
        ProcessReturnRequest req = new ProcessReturnRequest();
        req.setAction(action);
        req.setNote(note);
        return req;
    }

    @BeforeEach
    void setUp() {
        repo = mock(ReturnRepository.class);
        events = mock(ApplicationEventPublisher.class);
        SessionAccess sessionAccess = mock(SessionAccess.class);
        service = new ReturnService(repo, sessionAccess);
        ReflectionTestUtils.setField(service, "events", events);

        ret = new ReturnRequestResponse();
        ret.setReturnRequestId(RETURN_ID);
        ret.setOrderId(ORDER_ID);
        ret.setOrderNumber("FB-20261201-0D268F");
        ret.setItems(List.of());
        when(repo.findReturnRequestById(RETURN_ID)).thenReturn(Optional.of(ret));
        when(sessionAccess.current()).thenReturn(account(1, "OWNER"));
    }

    @Test
    @DisplayName("UTC-RET-066: Approving a Facebook order publishes a Messenger event")
    void approveFacebookOrderPublishesEvent() {
        ret.setStatus("PENDING");
        when(repo.facebookPsid(ORDER_ID)).thenReturn("psid-123");

        service.processReturnRequest(RETURN_ID, action("APPROVE", null));

        ArgumentCaptor<ReturnService.FacebookReturnStatusEvent> captor = ArgumentCaptor.forClass(ReturnService.FacebookReturnStatusEvent.class);
        verify(events).publishEvent(captor.capture());
        assertEquals("APPROVED", captor.getValue().status());
        assertEquals("psid-123", captor.getValue().psid());
        assertEquals("FB-20261201-0D268F", captor.getValue().orderNumber());
    }

    @Test
    @DisplayName("UTC-RET-067: Rejecting a Facebook order sends the reason")
    void rejectFacebookOrderSendsReason() {
        ret.setStatus("PENDING");
        when(repo.facebookPsid(ORDER_ID)).thenReturn("psid-123");

        service.processReturnRequest(RETURN_ID, action("REJECT", "Sản phẩm đã qua sử dụng"));

        ArgumentCaptor<ReturnService.FacebookReturnStatusEvent> captor = ArgumentCaptor.forClass(ReturnService.FacebookReturnStatusEvent.class);
        verify(events).publishEvent(captor.capture());
        assertEquals("REJECTED", captor.getValue().status());
        assertEquals("Sản phẩm đã qua sử dụng", captor.getValue().reason());
    }

    @Test
    @DisplayName("UTC-RET-068: Web order publishes no event")
    void webOrderDoesNotPublish() {
        ret.setStatus("PENDING");
        when(repo.facebookPsid(ORDER_ID)).thenReturn(null); // đơn web: không có PSID

        service.processReturnRequest(RETURN_ID, action("APPROVE", null));

        verify(events, never()).publishEvent(any());
    }
}
