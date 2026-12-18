package com.thors.module.facebook;

import com.thors.module.facebook.controller.FacebookWebhookController;
import com.thors.module.facebook.service.FacebookService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class FacebookWebhookControllerTest {
    private FacebookWebhookController controller;
    private FacebookService facebookService;
    // Mã giả cho test, không dùng mã thật của hệ thống (tránh lộ khi chụp evidence)
    private final String verifyToken = "test-verify-token";

    @BeforeEach
    void setUp() {
        facebookService = mock(FacebookService.class);
        controller = new FacebookWebhookController(facebookService);
        ReflectionTestUtils.setField(controller, "verifyToken", verifyToken);
    }

    @Test
    @DisplayName("UTC-FB-001: Correct mode and token return the challenge")
    void testVerifyWebhook_Success() {
        ResponseEntity<String> response = controller.verifyWebhook("subscribe", verifyToken, "1158201444");
        assertEquals(HttpStatus.OK, response.getStatusCode());
        assertEquals("1158201444", response.getBody());
    }

    @Test
    @DisplayName("UTC-FB-002: Wrong verify token returns 403")
    void testVerifyWebhook_InvalidToken() {
        ResponseEntity<String> response = controller.verifyWebhook("subscribe", "wrong-token", "1158201444");
        assertEquals(HttpStatus.FORBIDDEN, response.getStatusCode());
        assertEquals("Mã xác thực Verify Token không khớp", response.getBody());
    }

    @Test
    @DisplayName("UTC-FB-003: Wrong mode returns 403")
    void testVerifyWebhook_InvalidMode() {
        ResponseEntity<String> response = controller.verifyWebhook("unsubscribe", verifyToken, "1158201444");
        assertEquals(HttpStatus.FORBIDDEN, response.getStatusCode());
        assertEquals("Mã xác thực Verify Token không khớp", response.getBody());
    }

    @Test
    @DisplayName("UTC-FB-004: Webhook event is passed to the service")
    void testHandleWebhookEvent_Success() {
        Map<String, Object> payload = Map.of("object", "page");
        ResponseEntity<String> response = controller.handleWebhookEvent(payload);
        assertEquals(HttpStatus.OK, response.getStatusCode());
        assertEquals("EVENT_RECEIVED", response.getBody());
        verify(facebookService).processWebhookPayload(payload);
    }
}
