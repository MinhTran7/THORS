package com.thors.module.chat.service;

import com.thors.module.chat.ai.GeminiEmbeddings;
import com.thors.module.chat.repository.ChatKnowledgeRepository;
import com.thors.module.chat.repository.MySqlEmbeddingStore;
import com.thors.module.chat.repository.ChatKnowledgeRepository.ProductDoc;
import dev.langchain4j.data.embedding.Embedding;
import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.rag.content.Content;
import dev.langchain4j.rag.content.ContentMetadata;
import dev.langchain4j.rag.content.retriever.ContentRetriever;
import dev.langchain4j.rag.content.retriever.EmbeddingStoreContentRetriever;
import dev.langchain4j.rag.query.Query;
import dev.langchain4j.store.embedding.RelevanceScore;
import dev.langchain4j.store.embedding.filter.MetadataFilterBuilder;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Kho tri thức của trợ lý AI (RAG) dựng bằng LangChain4j, theo đúng các bước của mô hình vector store + retriever
 * (như FAISS + as_retriever bên LangChain Python), chỉ khác kho vector là bảng MySQL:
 * <ol>
 *   <li>Load + Split: {@link ChatKnowledgeLoader} nạp sản phẩm / FAQ / chính sách thành Document rồi cắt chunk.
 *   <li>Embed: {@link GeminiEmbeddings} (gemini-embedding-001, RETRIEVAL_DOCUMENT).
 *   <li>Store: {@link MySqlEmbeddingStore} (EmbeddingStore trên bảng chat_knowledge). {@link #sync()} chỉ tạo
 *       embedding cho chunk mới / đổi nội dung (so hash), xóa chunk không còn.
 *   <li>Retrieve: {@link #search} dùng EmbeddingStoreContentRetriever (RETRIEVAL_QUERY, lọc theo loại, điểm tối thiểu).
 * </ol>
 *
 * <p>Xem sơ đồ SD1, SD2 trong docs/CHAT_RAG.md.
 */
@Component
public class ChatKnowledge {
    private static final Logger log = LoggerFactory.getLogger(ChatKnowledge.class);

    public static final String PRODUCT = "PRODUCT";
    public static final String FAQ = "FAQ";
    public static final String POLICY = "POLICY";

    /**
     * Điểm cosine tối thiểu để coi một đoạn là liên quan. Thử với dữ liệu thật: điểm Gemini dồn trong khoảng hẹp
     * (đoạn đúng ~0.67–0.76, đoạn không liên quan vẫn ~0.61–0.67), nên dùng thêm {@link #MAX_GAP}.
     */
    static final double MIN_SCORE = 0.65;
    /** Chỉ giữ đoạn không thấp hơn điểm cao nhất quá bấy nhiêu. */
    static final double MAX_GAP = 0.05;

    /** Chính sách đổi trả, đọc từ resources/chat-knowledge/policies/return.txt. */
    static final String RETURN_POLICY = ChatKnowledgeLoader.filePolicy("return");

    /** Một đoạn kiến thức tìm được và điểm giống nhau (cosine). */
    public record Hit(String type, String key, String content, double score) {}

    /** Kết quả một lần đồng bộ; skipped != null khi không chạy được (và lý do). */
    public record SyncResult(int total, int embedded, int removed, String skipped) {}

    private final MySqlEmbeddingStore store;
    private final GeminiEmbeddings embeddings;
    private final ChatKnowledgeLoader loader;

    public ChatKnowledge(ChatKnowledgeRepository repo, MySqlEmbeddingStore store, GeminiEmbeddings embeddings, ChatAutoReply settings) {
        this.store = store;
        this.embeddings = embeddings;
        this.loader = new ChatKnowledgeLoader(repo, settings);
    }

    // ------------------------------------------------------------------ Đồng bộ (SD1)

    /** Đồng bộ kho tri thức 1 phút sau khi khởi động rồi mỗi 30 phút, để sản phẩm / chính sách mới sửa được cập nhật. */
    @Scheduled(fixedDelay = 30 * 60_000L, initialDelay = 60_000L)
    void scheduledSync() {
        try {
            SyncResult r = sync();
            if (r.skipped() == null && (r.embedded() > 0 || r.removed() > 0))
                log.info("Kho tri thức chat: {} đoạn, tạo embedding {} đoạn, xóa {} đoạn", r.total(), r.embedded(), r.removed());
        } catch (RuntimeException e) {
            log.warn("Không đồng bộ được kho tri thức chat: {}", e.getMessage());
        }
    }

    /**
     * So dữ liệu hiện tại của cửa hàng với kho đã lưu. Chỉ chunk mới hoặc đổi nội dung (hash khác) mới gọi Gemini, để tiết
     * kiệm hạn mức; chunk không còn (sản phẩm ngừng bán) thì xóa.
     */
    public SyncResult sync() {
        if (!embeddings.configured()) return new SyncResult(0, 0, 0, "Chưa cấu hình Gemini API key");
        if (!store.ready()) return new SyncResult(0, 0, 0, "Chưa chạy migration 2026-11-24_chat_rag.sql");

        String model = embeddings.modelName();
        List<TextSegment> chunks = loader.chunks();
        Map<String, String> storedHash = store.storedHashes();

        // Chunk mới hoặc đổi nội dung: gắn hash + model vào metadata để store ghi vào bảng
        Set<String> keep = new LinkedHashSet<>();
        List<String> changedIds = new ArrayList<>();
        List<TextSegment> changed = new ArrayList<>();
        for (TextSegment c : chunks) {
            String id = idOf(c);
            keep.add(id);
            String h = hash(model, c.text());
            if (h.equals(storedHash.get(id))) continue;
            changedIds.add(id);
            changed.add(TextSegment.from(c.text(), c.metadata().copy().put(MySqlEmbeddingStore.HASH, h).put(MySqlEmbeddingStore.MODEL, model)));
        }

        // Gửi theo lô, lưu ngay sau mỗi lô
        for (int from = 0; from < changed.size(); from += GeminiEmbeddings.BATCH) {
            int to = Math.min(from + GeminiEmbeddings.BATCH, changed.size());
            List<TextSegment> batch = changed.subList(from, to);
            List<Embedding> vectors = embeddings.embedDocuments(batch).stream().map(Embedding::from).toList();
            store.addAll(changedIds.subList(from, to), vectors, batch);
        }

        List<String> gone = storedHash.keySet().stream().filter(id -> !keep.contains(id)).toList();
        store.removeAll(gone);
        store.reload();
        return new SyncResult(chunks.size(), changed.size(), gone.size(), null);
    }

    /** Nạp lại bộ nhớ của kho vector từ DB. */
    void reload() {
        store.reload();
    }

    /** Mã "TYPE:key" của một chunk. */
    private static String idOf(TextSegment s) {
        return MySqlEmbeddingStore.id(s.metadata().getString(ChatKnowledgeLoader.TYPE), s.metadata().getString(ChatKnowledgeLoader.KEY));
    }

    /** Chính sách của cửa hàng: {mã, nội dung} (file chat-knowledge/policies/*.txt rồi đến giờ làm việc). */
    static List<String[]> policies(String workingHours) {
        return ChatKnowledgeLoader.policies(workingHours).stream()
                .map(d -> new String[] {d.metadata().getString(ChatKnowledgeLoader.KEY), d.text()})
                .toList();
    }

    /** Đoạn văn mô tả một sản phẩm để tạo vector: tên, danh mục, mô tả. */
    static String productText(ProductDoc p) {
        String text = p.name() + ". Danh mục: " + p.category();
        // Không cắt mô tả: đoạn dài được ChatKnowledgeLoader chia thành nhiều chunk
        String d = descriptionText(p.description());
        return d.isEmpty() ? text : text + ". " + d;
    }

    /** Điểm nổi bật của mô tả có cấu trúc (frontend productDescription.jsx, HIGHLIGHTS) -> nhãn tiếng Việt. */
    private static final Map<String, String> HIGHLIGHTS = Map.ofEntries(
            Map.entry("water", "Trượt nước"), Map.entry("warm", "Giữ ấm"), Map.entry("comfort", "Thoải mái"),
            Map.entry("breathable", "Thoáng khí"), Map.entry("quickdry", "Nhanh khô"), Map.entry("stretch", "Co giãn"),
            Map.entry("windproof", "Chống gió"), Map.entry("uv", "Chống UV"), Map.entry("durable", "Bền bỉ"),
            Map.entry("light", "Siêu nhẹ"), Map.entry("antibac", "Kháng khuẩn"), Map.entry("easywash", "Dễ giặt"));

    /** Các trường thông số được đưa vào chữ: {khóa JSON, nhãn}. Bảo quản / Đổi trả / ảnh theo màu thì bỏ. */
    private static final String[][] SPEC_FIELDS = {
        {"material", "Chất liệu"}, {"fit", "Kiểu dáng"}, {"suitable", "Phù hợp"}, {"features", "Tính năng"}
    };

    private static final com.fasterxml.jackson.databind.ObjectMapper JSON = new com.fasterxml.jackson.databind.ObjectMapper();

    /**
     * Mô tả sản phẩm trong DB -> chữ dễ đọc cho embedding và cho mô hình. Mô tả có cấu trúc là JSON {"v":1,...}
     * (cách đọc giống parseDescription ở frontend): lấy mô tả ngắn, điểm nổi bật, chất liệu, kiểu dáng, phù hợp,
     * tính năng. Mô tả cũ (chữ thường / HTML) thì bỏ thẻ HTML. Không phải JSON hợp lệ có "v" thì coi là chữ thường.
     */
    static String descriptionText(String raw) {
        if (raw == null) return "";
        String trimmed = raw.trim();
        if (trimmed.startsWith("{")) {
            try {
                com.fasterxml.jackson.databind.JsonNode d = JSON.readTree(trimmed);
                if (d != null && d.isObject() && d.hasNonNull("v") && !d.path("v").asText("").isEmpty()
                        && !"0".equals(d.path("v").asText()) && !"false".equals(d.path("v").asText())) {
                    List<String> parts = new ArrayList<>();
                    addPart(parts, d.path("intro").asText(""));
                    List<String> labels = new ArrayList<>();
                    for (com.fasterxml.jackson.databind.JsonNode h : d.path("highlights"))
                        if (HIGHLIGHTS.containsKey(h.asText())) labels.add(HIGHLIGHTS.get(h.asText()));
                    if (!labels.isEmpty()) parts.add("Nổi bật: " + String.join(", ", labels));
                    for (String[] f : SPEC_FIELDS) {
                        String value = d.path(f[0]).isTextual() ? d.path(f[0]).asText() : "";
                        if (!clean(value).isEmpty()) addPart(parts, f[1] + ": " + value);
                    }
                    return String.join(". ", parts);
                }
            } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
                // không phải JSON hợp lệ -> coi là chữ thường
            }
        }
        return clean(raw);
    }

    /** Thêm một ý vào mô tả (bỏ HTML và dấu chấm cuối); ý rỗng thì bỏ qua. */
    private static void addPart(List<String> parts, String text) {
        String t = clean(text).replaceAll("[.\\s]+$", "");
        if (!t.isEmpty()) parts.add(t);
    }

    /** Bỏ thẻ HTML, gộp khoảng trắng. */
    private static String clean(String text) {
        return text == null ? "" : text.replaceAll("<[^>]+>", " ").replaceAll("\\s+", " ").trim();
    }

    /** SHA-256 của tên model + nội dung: đổi nội dung hoặc đổi model thì hash đổi và vector được tạo lại. */
    static String hash(String model, String content) {
        try {
            byte[] h = MessageDigest.getInstance("SHA-256").digest((model + "\n" + content).getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(h);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    // ------------------------------------------------------------------ Tìm theo nghĩa (SD2)

    /**
     * Tối đa k đoạn thuộc các loại types gần nghĩa nhất với query (điểm ≥ {@link #MIN_SCORE}), điểm giảm dần.
     * Trả [] khi query rỗng hoặc chỉ mục chưa có đoạn nào thuộc types (không gọi Gemini). Gemini lỗi thì ném
     * GeminiException để nơi gọi quay về cách tìm cũ.
     */
    public List<Hit> search(String query, Set<String> types, int k) {
        if (query == null || query.isBlank()) return List.of();
        if (!store.hasAny(types)) return List.of();

        ContentRetriever retriever = EmbeddingStoreContentRetriever.builder()
                .embeddingStore(store)
                .embeddingModel(embeddings.queryModel())
                .filter(MetadataFilterBuilder.metadataKey(ChatKnowledgeLoader.TYPE).isIn(types))
                .maxResults(k)
                // store trả điểm theo quy ước LangChain4j (cos+1)/2 nên đổi ngưỡng cosine sang cùng thang
                .minScore(RelevanceScore.fromCosineSimilarity(MIN_SCORE))
                .build();
        List<Content> found = GeminiEmbeddings.call(() -> retriever.retrieve(Query.from(query.trim())));
        if (found.isEmpty()) return List.of();

        List<Hit> hits = found.stream().map(ChatKnowledge::toHit).toList(); // điểm giảm dần
        // Bỏ các đoạn kém đoạn tốt nhất quá xa: thường chỉ là nhiễu
        double best = hits.get(0).score();
        return hits.stream().filter(h -> h.score() >= best - MAX_GAP).toList();
    }

    /** Content của retriever -> Hit; điểm đổi lại về cosine: cos = 2 * relevance - 1. */
    private static Hit toHit(Content c) {
        TextSegment s = c.textSegment();
        Object relevance = c.metadata().get(ContentMetadata.SCORE);
        double cos = relevance instanceof Number n ? 2 * n.doubleValue() - 1 : 0;
        return new Hit(s.metadata().getString(ChatKnowledgeLoader.TYPE), s.metadata().getString(ChatKnowledgeLoader.KEY), s.text(), cos);
    }

    /** Độ giống nhau cosine; 0 khi khác số chiều hoặc có vector 0. */
    public static double cosine(float[] a, float[] b) {
        if (a == null || b == null || a.length != b.length) return 0;
        double dot = 0, na = 0, nb = 0;
        for (int i = 0; i < a.length; i++) {
            dot += a[i] * (double) b[i];
            na += a[i] * (double) a[i];
            nb += b[i] * (double) b[i];
        }
        if (na == 0 || nb == 0) return 0;
        return dot / (Math.sqrt(na) * Math.sqrt(nb));
    }

    // ------------------------------------------------------------------ Lưu vector (float32 little-endian)

    /** Vector -> byte để lưu vào cột nhị phân embedding (4 byte mỗi số). */
    public static byte[] toBytes(float[] v) {
        ByteBuffer buf = ByteBuffer.allocate(v.length * 4).order(ByteOrder.LITTLE_ENDIAN);
        for (float f : v) buf.putFloat(f);
        return buf.array();
    }

    /** Byte đọc từ DB -> vector (ngược với toBytes). */
    public static float[] fromBytes(byte[] b) {
        if (b == null || b.length % 4 != 0)
            throw new IllegalArgumentException("Dữ liệu vector không hợp lệ (" + (b == null ? 0 : b.length) + " byte).");
        ByteBuffer buf = ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN);
        float[] v = new float[b.length / 4];
        for (int i = 0; i < v.length; i++) v[i] = buf.getFloat();
        return v;
    }
}
