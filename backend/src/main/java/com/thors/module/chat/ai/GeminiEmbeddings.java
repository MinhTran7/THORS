package com.thors.module.chat.ai;

import dev.langchain4j.data.embedding.Embedding;
import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.exception.HttpException;
import dev.langchain4j.exception.RateLimitException;
import dev.langchain4j.model.embedding.EmbeddingModel;
import dev.langchain4j.model.googleai.GoogleAiEmbeddingModel;
import dev.langchain4j.model.googleai.GoogleAiEmbeddingModel.TaskType;
import java.time.Duration;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Embedding model của kho tri thức (RAG): Gemini qua LangChain4j ({@link GoogleAiEmbeddingModel}). Cấu hình trong
 * local.properties (giống trước): thors.ai.gemini-api-key, thors.ai.gemini-embedding-model (mặc định
 * gemini-embedding-001), thors.ai.gemini-embedding-dims (mặc định 768). Chưa có key thì {@link #configured()} = false.
 *
 * <p>Gemini cần biết vector dùng để làm gì nên có 2 model: {@link TaskType#RETRIEVAL_DOCUMENT} cho các chunk lưu vào
 * kho, {@link TaskType#RETRIEVAL_QUERY} cho câu hỏi của khách.
 *
 * <p>Không gửi "title" kèm chunk (GoogleAiEmbeddingModel mặc định lấy metadata "title" khi RETRIEVAL_DOCUMENT): vector
 * vẫn y như cách gọi API cũ nên các embedding đã lưu trong chat_knowledge dùng tiếp được, không phải tạo lại. Tên sản
 * phẩm đã có sẵn trong nội dung chunk.
 */
@Component
public class GeminiEmbeddings {
    private static final Logger log = LoggerFactory.getLogger(GeminiEmbeddings.class);

    /** Số chunk gửi trong một lần gọi; lỗi giữa chừng thì các lần trước đã được lưu. */
    public static final int BATCH = 50;

    /** Tên metadata không bao giờ có trong chunk, để LangChain4j không gửi title. */
    private static final String NO_TITLE = "thors_no_title";

    private final String modelName;
    private final EmbeddingModel documents;
    private final EmbeddingModel queries;

    public GeminiEmbeddings(
            @Value("${thors.ai.gemini-api-key:}") String apiKey,
            @Value("${thors.ai.gemini-base-url:https://generativelanguage.googleapis.com/v1beta}") String baseUrl,
            @Value("${thors.ai.gemini-embedding-model:gemini-embedding-001}") String modelName,
            @Value("${thors.ai.gemini-embedding-dims:768}") int dims) {
        String key = apiKey == null ? "" : apiKey.trim();
        this.modelName = modelName == null || modelName.isBlank() ? "gemini-embedding-001" : modelName.trim();
        if (key.isEmpty()) {
            this.documents = null;
            this.queries = null;
            log.info("Chưa cấu hình thors.ai.gemini-api-key: kho tri thức chat (embedding) tắt");
            return;
        }
        String url = baseUrl.replaceAll("/+$", "");
        Integer dimensionality = dims > 0 ? dims : null;
        this.documents = build(key, url, this.modelName, dimensionality, TaskType.RETRIEVAL_DOCUMENT);
        this.queries = build(key, url, this.modelName, dimensionality, TaskType.RETRIEVAL_QUERY);
    }

    /** Tạo model embedding cho một mục đích (lưu tài liệu hoặc tìm kiếm). */
    private static EmbeddingModel build(String key, String url, String model, Integer dims, TaskType task) {
        return GoogleAiEmbeddingModel.builder()
                .apiKey(key)
                .baseUrl(url)
                .modelName(model)
                .outputDimensionality(dims)
                .taskType(task)
                .titleMetadataKey(NO_TITLE)
                .timeout(Duration.ofSeconds(40))
                .maxRetries(1)
                .build();
    }

    /** Đã có Gemini API key chưa. */
    public boolean configured() {
        return documents != null;
    }

    /** Tên model embedding (lưu cùng vector và đưa vào hash). */
    public String modelName() {
        return modelName;
    }

    /** Vector cho các chunk lưu vào kho, cùng thứ tự với chunks. */
    public List<float[]> embedDocuments(List<TextSegment> chunks) {
        if (chunks.isEmpty()) return List.of();
        List<Embedding> out = call(() -> requireConfigured(documents).embedAll(chunks).content());
        if (out.size() != chunks.size())
            throw new GeminiException("Gemini trả số embedding không khớp (" + out.size() + "/" + chunks.size() + ").", false);
        return out.stream().map(Embedding::vector).toList();
    }

    /** Vector cho câu hỏi của khách. */
    public float[] embedQuery(String query) {
        return call(() -> requireConfigured(queries).embed(query).content()).vector();
    }

    /** Model RETRIEVAL_QUERY để gắn vào EmbeddingStoreContentRetriever; chưa cấu hình key thì ném GeminiException. */
    public EmbeddingModel queryModel() {
        return requireConfigured(queries);
    }

    private static EmbeddingModel requireConfigured(EmbeddingModel m) {
        if (m == null) throw new GeminiException("Chưa cấu hình Gemini API key.", false);
        return m;
    }

    /** Đổi lỗi của LangChain4j thành GeminiException (quota = true khi hết hạn mức, HTTP 429) như trước. */
    public static <T> T call(java.util.function.Supplier<T> action) {
        try {
            return action.get();
        } catch (GeminiException e) {
            throw e;
        } catch (RuntimeException e) {
            int status = statusOf(e);
            boolean quota = status == 429 || e instanceof RateLimitException;
            log.warn("Gemini embedding lỗi{}: {}", status > 0 ? " HTTP " + status : "", e.getMessage());
            String message = status > 0 ? "Gemini trả lỗi HTTP " + status : "Không gọi được Gemini embedding (" + e.getClass().getSimpleName() + ")";
            throw new GeminiException(message + ".", quota, status);
        }
    }

    /** Mã HTTP nằm trong chuỗi nguyên nhân của lỗi; 0 nếu không phải lỗi HTTP. */
    private static int statusOf(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause())
            if (t instanceof HttpException h) return h.statusCode();
        return 0;
    }
}
