package com.thors.module.facebook.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** Lấy link khách gửi riêng (không kèm chữ) qua Messenger (webhook và Graph API) để khung chat không bỏ mất tin. */
class FacebookMessageLinkTest {

    @Test
    @DisplayName("UTC-FB-064: Webhook link in fallback attachment")
    void webhookFallbackLink() {
        Map<String, Object> link = Map.of("attachments", List.of(
                Map.of("type", "fallback", "payload", Map.of("url", "https://thors-shop.duckdns.org/products/62"))));
        assertEquals("https://thors-shop.duckdns.org/products/62", FacebookService.webhookLinkUrl(link));

        Map<String, Object> mixed = Map.of("attachments", List.of(
                Map.of("type", "image", "payload", Map.of("url", "https://photo.jpg")),
                Map.of("type", "fallback", "payload", Map.of("url", "https://shopee.vn/ao-thun"))));
        assertEquals("https://shopee.vn/ao-thun", FacebookService.webhookLinkUrl(mixed));
    }

    @Test
    @DisplayName("UTC-FB-065: Webhook message without link")
    void webhookNoLink() {
        assertNull(FacebookService.webhookLinkUrl(Map.of("text", "Hello")));
        assertNull(FacebookService.webhookLinkUrl(Map.of("attachments", List.of(
                Map.of("type", "image", "payload", Map.of("url", "https://photo.jpg"))))));
        assertNull(FacebookService.webhookLinkUrl(Map.of("attachments", List.of(
                Map.of("type", "fallback", "payload", Map.of("title", "Bài viết"))))));
        assertNull(FacebookService.webhookLinkUrl(Map.of("attachments", List.of(
                Map.of("type", "fallback", "payload", Map.of("url", "ftp://a.txt"))))));
        assertNull(FacebookService.webhookLinkUrl(null));
    }

    @Test
    @DisplayName("UTC-FB-066: Graph shared link")
    void graphSharedLink() {
        Map<String, Object> m = Map.of("id", "m1", "message", "",
                "shares", Map.of("data", List.of(Map.of("link", "https://thors-shop.duckdns.org/products/62"))));
        assertEquals("https://thors-shop.duckdns.org/products/62", FacebookService.graphShareLink(m));
    }

    @Test
    @DisplayName("UTC-FB-067: Graph share hidden by Facebook")
    void graphHiddenShare() {
        Map<String, Object> m = Map.of("id", "m1", "message", "",
                "shares", Map.of("data", List.of(Map.of("id", "m1", "name", "File đính kèm không hiển thị"))));
        String text = FacebookService.graphShareLink(m);
        assertTrue(text.startsWith("📎 Khách đã gửi một link / file đính kèm"));
        assertTrue(text.contains("mở Messenger để xem"));
    }

    @Test
    @DisplayName("UTC-FB-068: Graph message without share")
    void graphNoShare() {
        assertNull(FacebookService.graphShareLink(Map.of("id", "m1", "message", "Hello")));
        assertNull(FacebookService.graphShareLink(Map.of("id", "m1", "shares", Map.of("data", List.of()))));
        assertNull(FacebookService.graphShareLink(null));
    }
}
