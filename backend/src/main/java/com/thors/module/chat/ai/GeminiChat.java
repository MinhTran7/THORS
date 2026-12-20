package com.thors.module.chat.ai;

import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.googleai.GoogleAiGeminiChatModel;
import java.time.Duration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Mô hình chat Gemini của trợ lý AI qua LangChain4j ({@link GoogleAiGeminiChatModel}). Cấu hình trong local.properties
 * (giống trước): thors.ai.gemini-api-key (lấy ở Google AI Studio), thors.ai.gemini-model (mặc định
 * gemini-3.5-flash-lite, có trong gói miễn phí). Chưa có key thì {@link #configured()} = false và trợ lý không chạy.
 *
 * <p>returnThinking + sendThinking: giữ "thoughtSignature" của lượt mô hình gọi công cụ và gửi lại ở lượt sau (mô hình
 * Gemini mới bắt buộc), đồng thời tách phần suy nghĩ ra khỏi câu trả lời.
 *
 * <p>Lưu ý gói miễn phí: Google có thể dùng nội dung gửi lên để cải thiện sản phẩm, nên ChatBot chỉ gửi dữ liệu tối
 * thiểu (không gửi số điện thoại, địa chỉ, email của khách).
 */
@Component
public class GeminiChat {
    private static final Logger log = LoggerFactory.getLogger(GeminiChat.class);

    private final String modelName;
    private final ChatModel model;

    public GeminiChat(
            @Value("${thors.ai.gemini-api-key:}") String apiKey,
            @Value("${thors.ai.gemini-model:gemini-3.5-flash-lite}") String modelName,
            @Value("${thors.ai.gemini-base-url:https://generativelanguage.googleapis.com/v1beta}") String baseUrl) {
        String key = apiKey == null ? "" : apiKey.trim();
        this.modelName = modelName == null || modelName.isBlank() ? "gemini-3.5-flash-lite" : modelName.trim();
        if (key.isEmpty()) {
            this.model = null;
            log.info("Chưa cấu hình thors.ai.gemini-api-key: trợ lý AI trong chat tắt");
            return;
        }
        // temperature thấp (0.3): trả lời ổn định, bám dữ liệu, ít sáng tạo; giới hạn 800 token để câu trả lời ngắn
        this.model = GoogleAiGeminiChatModel.builder()
                .apiKey(key)
                .baseUrl(baseUrl.replaceAll("/+$", ""))
                .modelName(this.modelName)
                .temperature(0.3)
                .maxOutputTokens(800)
                .timeout(Duration.ofSeconds(40))
                .maxRetries(1)
                .returnThinking(true)
                .sendThinking(true)
                .build();
    }

    /** Đã có Gemini API key chưa. */
    public boolean configured() {
        return model != null;
    }

    public String modelName() {
        return modelName;
    }

    /** Mô hình để gắn vào AiServices; chưa cấu hình key thì ném GeminiException. */
    public ChatModel model() {
        if (model == null) throw new GeminiException("Chưa cấu hình Gemini API key.", false);
        return model;
    }
}
