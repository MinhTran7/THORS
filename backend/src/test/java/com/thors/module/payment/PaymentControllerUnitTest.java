package com.thors.module.payment;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.thors.config.PublicUrls;
import com.thors.module.account.entity.Account;
import com.thors.module.payment.controller.PaymentController;
import com.thors.module.payment.dto.CreatePaymentLinkRequest;
import com.thors.module.payment.service.PayOSService;
import com.thors.security.SessionAccess;
import java.time.LocalDateTime;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

/** Trang quay về sau khi thanh toán PayOS: khách về đúng web đang mở; link gửi qua Messenger giữ frontend-url. */
class PaymentControllerUnitTest {

    PayOSService service;
    SessionAccess sessions;
    PaymentController controller;
    final CreatePaymentLinkRequest req = new CreatePaymentLinkRequest(10, null, null);

    @BeforeEach
    void setUp() {
        service = mock(PayOSService.class);
        sessions = mock(SessionAccess.class);
        controller = new PaymentController(service, sessions,
                new PublicUrls("http://localhost:3000,https://thors-shop.duckdns.org"));
    }

    static Account account(String role) {
        return new Account(1, role, "U1", "hash", "u1@example.com", "0900000000", "Hanoi", null,
                "ACTIVE", LocalDateTime.now(), LocalDateTime.now(), null, 1L, null);
    }

    static MockHttpServletRequest opened(String host) {
        var r = new MockHttpServletRequest();
        r.addHeader("Host", host);
        return r;
    }

    @Test
    @DisplayName("UTC-PAY-028: Customer on localhost returns to http://localhost:3000")
    void customerOnLocalhost() {
        var actor = account("CUSTOMER");
        when(sessions.current()).thenReturn(actor);
        controller.createPaymentLink(req, opened("localhost:3000"));
        verify(service).createPaymentLink(actor, req, "http://localhost:3000");
    }

    @Test
    @DisplayName("UTC-PAY-029: Customer on the domain returns to https://thors-shop.duckdns.org")
    void customerOnDomain() {
        var actor = account("CUSTOMER");
        when(sessions.current()).thenReturn(actor);
        var r = opened("127.0.0.1:8080");
        r.addHeader("X-Forwarded-Host", "thors-shop.duckdns.org");
        controller.createPaymentLink(req, r);
        verify(service).createPaymentLink(actor, req, "https://thors-shop.duckdns.org");
    }

    @Test
    @DisplayName("UTC-PAY-030: Unknown address or Owner / Family link for Messenger keeps thors.frontend-url")
    void otherCasesKeepFrontendUrl() {
        var customer = account("CUSTOMER");
        when(sessions.current()).thenReturn(customer);
        controller.createPaymentLink(req, opened("evil.example.com"));
        verify(service).createPaymentLink(customer, req, null);

        for (String role : new String[] {"OWNER", "FAMILY_MEMBER"}) {
            var staff = account(role);
            when(sessions.current()).thenReturn(staff);
            controller.createPaymentLink(req, opened("localhost:3000"));
            verify(service).createPaymentLink(staff, req, null);
        }
    }
}
