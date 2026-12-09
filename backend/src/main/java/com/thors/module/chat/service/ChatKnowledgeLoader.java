package com.thors.module.chat.service;

import com.thors.module.chat.repository.ChatKnowledgeRepository;
import com.thors.module.chat.repository.ChatKnowledgeRepository.ProductDoc;
import dev.langchain4j.data.document.Document;
import dev.langchain4j.data.document.DocumentParser;
import dev.langchain4j.data.document.DocumentSplitter;
import dev.langchain4j.data.document.Metadata;
import dev.langchain4j.data.document.loader.UrlDocumentLoader;
import dev.langchain4j.data.document.parser.TextDocumentParser;
import dev.langchain4j.data.document.splitter.DocumentBySentenceSplitter;
import dev.langchain4j.data.segment.TextSegment;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;

/**
 * Nạp kho tri thức của trợ lý AI thành các {@link Document} của LangChain4j (bước "Load" của RAG) rồi cắt thành các
 * chunk ({@link #chunks()}, bước "Split"). Mỗi Document có metadata {@link #TYPE} (PRODUCT / FAQ / POLICY), {@link #KEY}
 * và {@link #TITLE} (tên sản phẩm / câu hỏi, gắn lên đầu các chunk sau chunk đầu để chunk vẫn biết mình thuộc về đâu).
 *
 * <p>Key của chunk: chunk đầu giữ nguyên key của Document (vd "3", "return"), các chunk sau thêm "#số thứ tự"
 * (vd "3#1", "3#2"); dùng {@link #sourceKey} để lấy lại key gốc (product_id...).
 *
 * <p>Nguồn dữ liệu:
 * <ul>
 *   <li>PRODUCT: sản phẩm đang bán trong DB, đọc mỗi lần nạp (dữ liệu thay đổi liên tục nên không xuất ra file).
 *   <li>FAQ: câu hỏi thường gặp có đáp án trong cài đặt chat (admin sửa trên web).
 *   <li>POLICY: các file {@value #POLICY_PATTERN} (tên file = key) đọc bằng {@link UrlDocumentLoader}, cộng thêm giờ
 *       làm việc lấy từ cài đặt.
 * </ul>
 * Không dùng ClassPathDocumentLoader vì nó cần thư mục thật; khi chạy bằng file jar của Spring Boot, tài nguyên nằm
 * trong jar lồng nhau nên dùng PathMatchingResourcePatternResolver tìm file rồi nạp qua URL.
 */
public class ChatKnowledgeLoader {
    public static final String TYPE = "type";
    public static final String KEY = "key";
    public static final String TITLE = "title";

    /**
     * Độ dài tối đa của một chunk (ký tự) và phần gối đầu giữa hai chunk liền nhau (LangChain4j lấy nguyên câu cuối
     * của chunk trước, tổng không quá CHUNK_OVERLAP ký tự).
     */
    static final int CHUNK_SIZE = 1200;
    static final int CHUNK_OVERLAP = 200;
    /**
     * Cắt theo câu (câu dài hơn CHUNK_SIZE thì cắt theo từ, rồi theo ký tự). Không dùng DocumentSplitters.recursive:
     * khi văn bản có nhiều đoạn mà một đoạn dài hơn CHUNK_SIZE, nó sinh chunk chỉ chứa phần gối đầu và lặp lại đoạn
     * trước (đã thử với LangChain4j 1.8.0). Văn bản được gộp khoảng trắng thành một dòng trước khi cắt nên không
     * cần tách theo đoạn.
     */
    private static final DocumentSplitter SPLITTER = new DocumentBySentenceSplitter(CHUNK_SIZE, CHUNK_OVERLAP);
    private static final String CHUNK_SEPARATOR = "#";

    static final String POLICY_PATTERN = "classpath*:chat-knowledge/policies/*.txt";

    private static final DocumentParser PARSER = new TextDocumentParser(StandardCharsets.UTF_8);
    /** Chính sách đọc từ file chỉ đổi khi build lại nên nạp một lần. */
    private static volatile List<Document> filePolicies;

    private final ChatKnowledgeRepository repo;
    private final ChatAutoReply settings;

    public ChatKnowledgeLoader(ChatKnowledgeRepository repo, ChatAutoReply settings) {
        this.repo = repo;
        this.settings = settings;
    }

    /** Toàn bộ đoạn kiến thức hiện tại, theo thứ tự: sản phẩm, FAQ, chính sách. */
    public List<Document> load() {
        List<Document> docs = new ArrayList<>();
        for (ProductDoc p : repo.productsForIndex())
            docs.add(document(ChatKnowledge.PRODUCT, String.valueOf(p.id()), ChatKnowledge.productText(p), p.name()));
        for (ChatAutoReply.Faq f : settings.faqs())
            if (f.answer() != null)
                docs.add(document(ChatKnowledge.FAQ, f.id(), "Hỏi: " + f.question() + "\nĐáp: " + f.answer(),
                        "Hỏi: " + f.question()));
        docs.addAll(policies(settings.workingHoursText()));
        return docs;
    }

    /** Toàn bộ đoạn kiến thức đã cắt thành chunk, cùng thứ tự với {@link #load()}. */
    public List<TextSegment> chunks() {
        List<TextSegment> out = new ArrayList<>();
        for (Document d : load()) out.addAll(split(d));
        return out;
    }

    /**
     * Cắt một Document thành các chunk tối đa {@link #CHUNK_SIZE} ký tự (gối đầu {@link #CHUNK_OVERLAP}). Khoảng trắng
     * được chuẩn hóa trước khi cắt ({@link #normalizeWhitespace}) và mỗi chunk bỏ khoảng trắng đầu / cuối. Đoạn ngắn
     * hơn CHUNK_SIZE giữ nguyên một chunk. Chunk thứ 2 trở đi được gắn TITLE ở đầu và key "key#i".
     */
    static List<TextSegment> split(Document d) {
        String type = d.metadata().getString(TYPE);
        String key = d.metadata().getString(KEY);
        String title = d.metadata().getString(TITLE);
        List<TextSegment> parts = SPLITTER.split(Document.from(normalizeWhitespace(d.text()), d.metadata()));
        List<TextSegment> out = new ArrayList<>(parts.size());
        for (TextSegment part : parts) {
            String text = part.text().strip();
            if (text.isEmpty()) continue; // chunk chỉ có khoảng trắng thì bỏ
            int i = out.size();
            if (i > 0 && title != null && !title.isBlank()) text = title + " (tiếp): " + text;
            Metadata m = Metadata.from(TYPE, type).put(KEY, i == 0 ? key : key + CHUNK_SEPARATOR + i);
            if (title != null) m.put(TITLE, title);
            out.add(TextSegment.from(text, m));
        }
        return out;
    }

    /**
     * Chuẩn hóa khoảng trắng: mọi chuỗi khoảng trắng (dấu cách, tab, xuống dòng, khoảng trắng không ngắt NBSP...) -> 1
     * dấu cách, bỏ khoảng trắng đầu / cuối.
     */
    static String normalizeWhitespace(String text) {
        if (text == null) return "";
        return text.replaceAll("[\\s\\u00A0\\u2007\\u202F]+", " ").strip();
    }

    /** Key gốc của chunk: "3#2" -> "3", "return" -> "return". */
    public static String sourceKey(String chunkKey) {
        int i = chunkKey.indexOf(CHUNK_SEPARATOR);
        return i < 0 ? chunkKey : chunkKey.substring(0, i);
    }

    /** Chính sách: các file trong chat-knowledge/policies (theo tên file) rồi đến giờ làm việc. */
    static List<Document> policies(String workingHours) {
        List<Document> docs = new ArrayList<>(filePolicies());
        docs.add(document(ChatKnowledge.POLICY, "hours", "Giờ làm việc của nhân viên: " + workingHours + " (giờ Việt Nam)."));
        return docs;
    }

    /** Nội dung file chính sách theo key (tên file không có .txt); không có file thì báo lỗi. */
    static String filePolicy(String key) {
        return filePolicies().stream()
                .filter(d -> key.equals(d.metadata().getString(KEY)))
                .map(Document::text)
                .findFirst()
                .orElseThrow(() -> new IllegalStateException("Thiếu file chat-knowledge/policies/" + key + ".txt"));
    }

    static Document document(String type, String key, String text) {
        return document(type, key, text, null);
    }

    /** title = null: chunk sau chunk đầu không gắn tiêu đề. */
    static Document document(String type, String key, String text, String title) {
        Metadata m = Metadata.from(TYPE, type).put(KEY, key);
        if (title != null && !title.isBlank()) m.put(TITLE, title);
        return Document.from(text, m);
    }

    private static List<Document> filePolicies() {
        List<Document> cached = filePolicies;
        if (cached == null) filePolicies = cached = loadFilePolicies();
        return cached;
    }

    private static List<Document> loadFilePolicies() {
        try {
            Resource[] files = new PathMatchingResourcePatternResolver().getResources(POLICY_PATTERN);
            Arrays.sort(files, Comparator.comparing(Resource::getFilename));
            List<Document> docs = new ArrayList<>();
            for (Resource file : files) {
                Document loaded = UrlDocumentLoader.load(file.getURL(), PARSER);
                String key = file.getFilename().replaceFirst("\\.txt$", "");
                docs.add(document(ChatKnowledge.POLICY, key, loaded.text().trim()));
            }
            return List.copyOf(docs);
        } catch (IOException e) {
            throw new UncheckedIOException("Không đọc được chat-knowledge/policies", e);
        }
    }
}
