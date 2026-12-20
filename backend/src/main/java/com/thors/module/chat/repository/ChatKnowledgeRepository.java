package com.thors.module.chat.repository;

import com.thors.module.chat.service.ChatKnowledge;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** Bảng chat_knowledge: các đoạn kiến thức và vector embedding của trợ lý AI (khóa chính source_type + source_key). */
@Repository
public class ChatKnowledgeRepository {

    /** Một dòng đã lưu: loại, khóa, nội dung, hash và vector. */
    public record Stored(String type, String key, String content, String hash, float[] vector) {
        /** Mã của đoạn trong kho vector: "TYPE:key". */
        public String id() {
            return type + ":" + key;
        }
    }

    /** Một sản phẩm đang bán, để lập đoạn kiến thức. */
    public record ProductDoc(int id, String name, String category, String description) {}

    private final JdbcTemplate db;

    public ChatKnowledgeRepository(JdbcTemplate db) {
        this.db = db;
    }

    /** Bảng chat_knowledge luôn có trong schema v4 (giữ hàm để code gọi và test không phải đổi). */
    public boolean ready() {
        return true;
    }

    /** Đọc toàn bộ đoạn kiến thức kèm vector để nạp vào bộ nhớ. */
    public List<Stored> loadAll() {
        return db.query(
                "SELECT source_type, source_key, content, content_hash, embedding FROM chat_knowledge",
                (rs, i) -> new Stored(
                        rs.getString("source_type"),
                        rs.getString("source_key"),
                        rs.getString("content"),
                        rs.getString("content_hash"),
                        ChatKnowledge.fromBytes(rs.getBytes("embedding"))));
    }

    /** Thêm đoạn mới, hoặc ghi đè nội dung và vector nếu đoạn đã có. */
    public void upsert(String type, String key, String content, String hash, float[] vector, String model) {
        db.update(
                "INSERT INTO chat_knowledge (source_type, source_key, content, content_hash, embedding, model, updated_at)"
                        + " VALUES (?, ?, ?, ?, ?, ?, UTC_TIMESTAMP())"
                        + " ON DUPLICATE KEY UPDATE content = VALUES(content), content_hash = VALUES(content_hash),"
                        + " embedding = VALUES(embedding), model = VALUES(model), updated_at = UTC_TIMESTAMP()",
                type, key, content, hash, ChatKnowledge.toBytes(vector), model);
    }

    /** Xóa các dòng theo id dạng "TYPE:key" (vd sản phẩm đã ngừng bán). */
    public void delete(Collection<String> ids) {
        List<Object[]> gone = new ArrayList<>();
        for (String id : ids) {
            int colon = id.indexOf(':');
            if (colon > 0) gone.add(new Object[] {id.substring(0, colon), id.substring(colon + 1)});
        }
        if (!gone.isEmpty()) db.batchUpdate("DELETE FROM chat_knowledge WHERE source_type = ? AND source_key = ?", gone);
    }

    /** Sản phẩm đang bán online (cùng điều kiện với trang cửa hàng). */
    public List<ProductDoc> productsForIndex() {
        return db.query(
                "SELECT p.product_id, p.product_name, c.category_name, p.description"
                        + " FROM product p"
                        + " INNER JOIN category c ON c.category_id = p.category_id AND c.status = 'ACTIVE'"
                        + " WHERE p.status = 'ACTIVE' AND EXISTS (SELECT 1 FROM product_detail pd"
                        + "   WHERE pd.product_id = p.product_id AND pd.status = 'ACTIVE' AND pd.online_sales_enabled = 1)"
                        + " ORDER BY p.product_id",
                (rs, i) -> new ProductDoc(
                        rs.getInt("product_id"),
                        rs.getString("product_name"),
                        rs.getString("category_name"),
                        rs.getString("description")));
    }
}
