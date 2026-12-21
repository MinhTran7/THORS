package com.thors.module.chat.service;

import com.thors.common.ApiException;
import com.thors.module.imagesearch.service.ImageSearchResult;
import com.thors.module.imagesearch.service.ImageSearchService;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import org.springframework.stereotype.Component;

/**
 * Tìm sản phẩm theo ảnh khách gửi trong chat: tải ảnh từ Cloudinary rồi dùng lại bộ tìm bằng ảnh của trang cửa hàng
 * ({@link ImageSearchService}, chạy ngay trên máy chủ). Ảnh của khách không được gửi cho Gemini.
 */
@Component
public class ChatImageSearch {
    /** Chỉ tải ảnh đã lên qua /api/chat/upload (ChatService.send cũng chỉ nhận địa chỉ này). */
    static final String ALLOWED = "https://res.cloudinary.com/";

    private final ImageSearchService search;
    private final HttpClient http =
            HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).followRedirects(HttpClient.Redirect.NEVER).build();

    public ChatImageSearch(ImageSearchService search) {
        this.search = search;
    }

    /** Kết quả tìm cho một ảnh; không tải / không đọc được ảnh hoặc tính năng chưa sẵn sàng thì ném ApiException. */
    public ImageSearchResult search(String imageUrl) {
        return search.search(download(imageUrl));
    }

    /** Tải ảnh khách gửi về bộ nhớ, tối đa 5 MB. Chỉ nhận địa chỉ Cloudinary để không bị lợi dụng gọi tới máy khác (SSRF). */
    private byte[] download(String imageUrl) {
        if (imageUrl == null || !imageUrl.startsWith(ALLOWED))
            throw new ApiException(400, "IMAGE_URL", "Ảnh không hợp lệ.");
        try {
            HttpRequest request = HttpRequest.newBuilder(URI.create(imageUrl)).timeout(Duration.ofSeconds(15)).GET().build();
            HttpResponse<InputStream> response = http.send(request, HttpResponse.BodyHandlers.ofInputStream());
            try (InputStream in = response.body()) {
                if (response.statusCode() != 200) throw new IOException("HTTP " + response.statusCode());
                byte[] bytes = in.readNBytes((int) ChatService.MAX_IMAGE_BYTES + 1);
                if (bytes.length > ChatService.MAX_IMAGE_BYTES) throw new IOException("ảnh quá lớn");
                return bytes;
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new ApiException(503, "IMAGE_DOWNLOAD", "Không tải được ảnh khách gửi.");
        } catch (IOException | IllegalArgumentException e) {
            throw new ApiException(502, "IMAGE_DOWNLOAD", "Không tải được ảnh khách gửi.");
        }
    }
}
