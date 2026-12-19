package com.thors.module.facebook.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** Lấy link ảnh của nhãn dán / hình khách gửi qua Messenger (webhook và Graph API) để khung chat hiện đúng ảnh. */
class FacebookMessageImageTest {

    @Test
    @DisplayName("UTC-FB-036: Webhook sticker and image URL")
    void webhookStickerAndImage() {
        // Nhãn dán: type image kèm sticker_id
        Map<String, Object> sticker = Map.of("attachments", List.of(
                Map.of("type", "image", "payload", Map.of("url", "https://scontent.xx.fbcdn.net/sticker.png", "sticker_id", 369239263222822L))));
        assertEquals("https://scontent.xx.fbcdn.net/sticker.png", FacebookService.webhookImageUrl(sticker));

        // Video trước, ảnh sau: lấy ảnh
        Map<String, Object> mixed = Map.of("attachments", List.of(
                Map.of("type", "video", "payload", Map.of("url", "https://video.mp4")),
                Map.of("type", "image", "payload", Map.of("url", "https://photo.jpg"))));
        assertEquals("https://photo.jpg", FacebookService.webhookImageUrl(mixed));
    }

    @Test
    @DisplayName("UTC-FB-037: Webhook message without image")
    void webhookWithoutImage() {
        assertNull(FacebookService.webhookImageUrl(Map.of("text", "Hello")));
        assertNull(FacebookService.webhookImageUrl(Map.of("attachments", List.of(Map.of("type", "file", "payload", Map.of("url", "https://a.pdf"))))));
        assertNull(FacebookService.webhookImageUrl(null));
    }

    @Test
    @DisplayName("UTC-FB-038: Graph sticker, then attachment")
    void graphStickerThenAttachment() {
        assertEquals("https://sticker.png", FacebookService.graphImageUrl(Map.of("id", "m1", "sticker", "https://sticker.png")));

        Map<String, Object> photo = Map.of("attachments", Map.of("data", List.of(
                Map.of("mime_type", "image/jpeg", "image_data", Map.of("url", "https://photo.jpg", "preview_url", "https://small.jpg")))));
        assertEquals("https://photo.jpg", FacebookService.graphImageUrl(photo));

        Map<String, Object> previewOnly = Map.of("attachments", Map.of("data", List.of(
                Map.of("image_data", Map.of("preview_url", "https://small.jpg")))));
        assertEquals("https://small.jpg", FacebookService.graphImageUrl(previewOnly));

        Map<String, Object> fileImage = Map.of("attachments", Map.of("data", List.of(
                Map.of("mime_type", "image/png", "file_url", "https://file.png"))));
        assertEquals("https://file.png", FacebookService.graphImageUrl(fileImage));
    }

    @Test
    @DisplayName("UTC-FB-039: Graph message without image")
    void graphWithoutImage() {
        assertNull(FacebookService.graphImageUrl(Map.of("id", "m1", "message", "Hello")));
        assertNull(FacebookService.graphImageUrl(Map.of("attachments", Map.of("data", List.of(
                Map.of("mime_type", "application/pdf", "file_url", "https://a.pdf"))))));
        assertNull(FacebookService.graphImageUrl(null));
    }
}
