package com.thors.module.chat.repository;

import com.thors.module.chat.service.ChatKnowledge;
import com.thors.module.chat.service.ChatKnowledgeLoader;
import com.thors.module.chat.repository.ChatKnowledgeRepository.Stored;
import dev.langchain4j.data.document.Metadata;
import dev.langchain4j.data.embedding.Embedding;
import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.store.embedding.EmbeddingMatch;
import dev.langchain4j.store.embedding.EmbeddingSearchRequest;
import dev.langchain4j.store.embedding.EmbeddingSearchResult;
import dev.langchain4j.store.embedding.EmbeddingStore;
import dev.langchain4j.store.embedding.RelevanceScore;
import dev.langchain4j.store.embedding.filter.Filter;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Component;

/**
 * Kho vector của trợ lý AI theo chuẩn {@link EmbeddingStore} của LangChain4j (vai trò như FAISS / Chroma trong
 * LangChain Python), dữ liệu lưu bền vững trong bảng MySQL chat_knowledge, không cần kho vector riêng.
 *
 * <ul>
 *   <li>id của mỗi vector = "TYPE:key" (vd "PRODUCT:3", "PRODUCT:3#1", "POLICY:return").
 *   <li>Thêm: {@link #addAll(List, List, List)} với TextSegment có metadata type, key, {@link #HASH}, {@link #MODEL}
 *       (ghi vào các cột cùng tên của bảng).
 *   <li>Tìm: {@link #search} so cosine lần lượt với mọi vector trong bộ nhớ (kho chỉ vài trăm vector nên đủ nhanh,
 *       luôn chính xác); điểm trả về theo quy ước LangChain4j: {@link RelevanceScore#fromCosineSimilarity} = (cos+1)/2.
 *       Hỗ trợ Filter theo metadata (vd chỉ tìm PRODUCT).
 *   <li>Bộ nhớ được nạp từ DB lần đầu tìm và sau mỗi lần ghi / xóa ({@link #reload()}).
 * </ul>
 */
@Component
public class MySqlEmbeddingStore implements EmbeddingStore<TextSegment> {
    public static final String HASH = "hash";
    public static final String MODEL = "model";

    /** Một vector trong bộ nhớ. */
    private record Entry(String id, TextSegment segment, float[] vector) {}

    private final ChatKnowledgeRepository repo;
    /** null = chưa nạp lần nào. */
    private volatile List<Entry> index;

    public MySqlEmbeddingStore(ChatKnowledgeRepository repo) {
        this.repo = repo;
    }

    /** true nếu DB đã có bảng chat_knowledge. */
    public boolean ready() {
        return repo.ready();
    }

    /** Nạp lại bộ nhớ từ DB. */
    public void reload() {
        List<Entry> entries = new ArrayList<>();
        for (Stored s : repo.loadAll())
            entries.add(new Entry(s.id(), segment(s.type(), s.key(), s.content()), s.vector()));
        index = List.copyOf(entries);
    }

    /** Hash nội dung đã lưu của từng id (đọc thẳng DB), để biết chunk nào cần tạo embedding lại. */
    public Map<String, String> storedHashes() {
        Map<String, String> out = new HashMap<>();
        for (Stored s : repo.loadAll()) out.put(s.id(), s.hash());
        return out;
    }

    /** true nếu kho có ít nhất một vector thuộc các loại types (không có thì khỏi gọi Gemini). */
    public boolean hasAny(Set<String> types) {
        return entries().stream().anyMatch(e -> types.contains(e.segment().metadata().getString(ChatKnowledgeLoader.TYPE)));
    }

    /** Mã vector "TYPE:key". */
    public static String id(String type, String key) {
        return type + ":" + key;
    }

    /** Đoạn văn kèm metadata type, key theo kiểu của LangChain4j. */
    private static TextSegment segment(String type, String key, String text) {
        return TextSegment.from(text, Metadata.from(ChatKnowledgeLoader.TYPE, type).put(ChatKnowledgeLoader.KEY, key));
    }

    /** Các vector trong bộ nhớ; lần đầu dùng thì nạp từ DB. */
    private List<Entry> entries() {
        List<Entry> all = index;
        if (all == null) {
            if (!repo.ready()) return List.of();
            reload();
            all = index;
        }
        return all;
    }

    // ------------------------------------------------------------------ Thêm

    /** Thêm / cập nhật nhiều vector; id phải là "TYPE:key" khớp metadata của segment. */
    @Override
    public void addAll(List<String> ids, List<Embedding> embeddings, List<TextSegment> segments) {
        if (ids.size() != embeddings.size() || ids.size() != segments.size())
            throw new IllegalArgumentException("ids, embeddings, segments phải cùng số phần tử.");
        for (int i = 0; i < ids.size(); i++) {
            TextSegment s = segments.get(i);
            Metadata m = s.metadata();
            String type = m.getString(ChatKnowledgeLoader.TYPE);
            String key = m.getString(ChatKnowledgeLoader.KEY);
            if (type == null || key == null || !ids.get(i).equals(id(type, key)))
                throw new IllegalArgumentException("id " + ids.get(i) + " không khớp metadata type/key của segment.");
            repo.upsert(type, key, s.text(), m.getString(HASH), embeddings.get(i).vector(), m.getString(MODEL));
        }
        reload();
    }

    @Override
    public String add(Embedding embedding, TextSegment segment) {
        String id = id(segment.metadata().getString(ChatKnowledgeLoader.TYPE), segment.metadata().getString(ChatKnowledgeLoader.KEY));
        addAll(List.of(id), List.of(embedding), List.of(segment));
        return id;
    }

    @Override
    public List<String> addAll(List<Embedding> embeddings, List<TextSegment> segments) {
        List<String> ids = segments.stream()
                .map(s -> id(s.metadata().getString(ChatKnowledgeLoader.TYPE), s.metadata().getString(ChatKnowledgeLoader.KEY)))
                .toList();
        addAll(ids, embeddings, segments);
        return ids;
    }

    /** Bảng bắt buộc có nội dung đoạn văn, nên không nhận vector đứng một mình. */
    @Override
    public String add(Embedding embedding) {
        throw new UnsupportedOperationException("Cần kèm TextSegment (type, key, hash, model).");
    }

    @Override
    public void add(String id, Embedding embedding) {
        throw new UnsupportedOperationException("Cần kèm TextSegment (type, key, hash, model).");
    }

    @Override
    public List<String> addAll(List<Embedding> embeddings) {
        throw new UnsupportedOperationException("Cần kèm TextSegment (type, key, hash, model).");
    }

    // ------------------------------------------------------------------ Xóa

    @Override
    public void removeAll(Collection<String> ids) {
        if (ids.isEmpty()) return;
        repo.delete(ids);
        reload();
    }

    @Override
    public void removeAll(Filter filter) {
        removeAll(entries().stream().filter(e -> filter.test(e.segment().metadata())).map(Entry::id).toList());
    }

    @Override
    public void removeAll() {
        removeAll(entries().stream().map(Entry::id).toList());
    }

    // ------------------------------------------------------------------ Tìm

    /**
     * Tìm các đoạn gần nghĩa nhất với câu hỏi: (1) lọc theo metadata, (2) tính cosine giữa vector câu hỏi và từng vector
     * trong kho, (3) bỏ đoạn dưới điểm tối thiểu, (4) xếp điểm giảm dần và lấy maxResults đoạn đầu.
     */
    @Override
    public EmbeddingSearchResult<TextSegment> search(EmbeddingSearchRequest request) {
        float[] q = request.queryEmbedding().vector();
        Filter filter = request.filter();
        List<EmbeddingMatch<TextSegment>> matches = entries().stream()
                .filter(e -> filter == null || filter.test(e.segment().metadata()))
                .map(e -> new EmbeddingMatch<>(
                        RelevanceScore.fromCosineSimilarity(ChatKnowledge.cosine(q, e.vector())),
                        e.id(),
                        Embedding.from(e.vector()),
                        e.segment()))
                .filter(m -> m.score() >= request.minScore())
                .sorted(Comparator.comparingDouble((EmbeddingMatch<TextSegment> m) -> m.score()).reversed())
                .limit(request.maxResults())
                .toList();
        return new EmbeddingSearchResult<>(matches);
    }
}
