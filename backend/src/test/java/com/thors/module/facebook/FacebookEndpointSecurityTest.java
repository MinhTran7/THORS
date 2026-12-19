package com.thors.module.facebook;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;

/**
 * Chỉ endpoint gốc /api/facebook/webhook (Meta gọi) được mở công khai; các endpoint của màn hình
 * Social POS (đọc chat, gửi tin, tạo đơn) phải đăng nhập.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
// Mã xác thực webhook giả cho test, không dùng mã mặc định thật trong application.yml
@TestPropertySource(properties = "thors.facebook.webhook.verify-token=test-verify-token")
class FacebookEndpointSecurityTest {

    @Autowired
    MockMvc mvc;

    @Test
    @DisplayName("UTC-FB-052: Meta can verify the webhook without login")
    void metaCanVerifyWebhookWithoutLogin() throws Exception {
        mvc.perform(get("/api/facebook/webhook")
                        .param("hub.mode", "subscribe")
                        .param("hub.verify_token", "test-verify-token")
                        .param("hub.challenge", "12345"))
                .andExpect(status().isOk())
                .andExpect(content().string("12345"));
    }

    @Test
    @DisplayName("UTC-FB-053: Meta can push events without login or CSRF")
    void metaCanPushEventsWithoutLoginOrCsrf() throws Exception {
        mvc.perform(post("/api/facebook/webhook")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"object\":\"page\",\"entry\":[]}"))
                .andExpect(status().isOk());
    }

    @Test
    @DisplayName("UTC-FB-054: Anonymous user cannot read conversations (401)")
    void anonymousCannotReadConversationsOrMessages() throws Exception {
        mvc.perform(get("/api/facebook/webhook/conversations")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/facebook/webhook/messages")).andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("UTC-FB-055: Anonymous user cannot send messages or create orders (401)")
    void anonymousCannotSendMessagesOrCreateOrders() throws Exception {
        String sendBody = "{\"recipientPsid\":\"1\",\"message\":\"hi\"}";
        mvc.perform(post("/api/facebook/webhook/send").contentType(MediaType.APPLICATION_JSON).content(sendBody))
                .andExpect(status().is4xxClientError());
        mvc.perform(post("/api/facebook/webhook/order")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"items\":[{\"detailId\":1,\"quantity\":1}]}"))
                .andExpect(status().is4xxClientError());
    }
}
