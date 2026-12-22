package com.thors.module.chat.repository;

import com.thors.module.chat.dto.ChatViews;
import com.thors.module.chat.service.ChatService;
import com.thors.module.chat.dto.ChatViews.ConversationSummary;
import com.thors.module.chat.dto.ChatViews.Message;
import com.thors.module.chat.dto.ChatViews.OrderCard;
import com.thors.module.chat.dto.ChatViews.ProductCard;
import com.thors.module.promotion.service.PricingService;
import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.MatchResult;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Repository;

/**
 * Bảng chat_message. Mỗi khách có đúng một cuộc trò chuyện với cửa hàng, nên mã cuộc trò chuyện chính là
 * customer_id. Đã đọc ghi theo từng tin (read_at = lúc phía bên kia đọc); mốc "đã đọc tới tin nào" của mỗi
 * phía là tin lớn nhất của phía bên kia đã có read_at.
 */
@Repository
public class ChatRepository {

    /** Một cuộc trò chuyện (id = customerId): mốc đọc của hai phía. */
    public record Conversation(int id, int customerId, long customerLastReadId, long storeLastReadId) {}

    private final JdbcTemplate db;
    private final PricingService pricing;

    public ChatRepository(JdbcTemplate db, PricingService pricing) {
        this.db = db;
        this.pricing = pricing;
    }

    /** Bảng chat_message luôn có trong schema v4 (giữ hàm để ChatService / ChatBot và test không phải đổi). */
    public boolean ready() {
        return true;
    }

    // ------------------------------------------------------------------ Cuộc trò chuyện

    /** Cuộc trò chuyện của khách; empty nếu khách chưa có tin nào. */
    public Optional<Conversation> findByCustomer(int customerId) {
        return db.query(
                        """
                        SELECT COUNT(*) AS n,
                               COALESCE(MAX(CASE WHEN sender_side <> 'CUSTOMER' AND read_at IS NOT NULL THEN message_id END), 0) AS customer_read,
                               COALESCE(MAX(CASE WHEN sender_side = 'CUSTOMER' AND read_at IS NOT NULL THEN message_id END), 0) AS store_read
                        FROM chat_message WHERE customer_id = ?
                        """,
                        (rs, i) ->
                                rs.getLong("n") == 0
                                        ? null
                                        : new Conversation(customerId, customerId, rs.getLong("customer_read"), rs.getLong("store_read")),
                        customerId)
                .stream()
                .filter(java.util.Objects::nonNull)
                .findFirst();
    }

    /** conversationId chính là customer_id. */
    public Optional<Conversation> find(int conversationId) {
        return findByCustomer(conversationId);
    }

    /** Cuộc trò chuyện của khách; khách chưa nhắn lần nào thì là cuộc trò chuyện rỗng (chưa có dòng nào trong DB). */
    public Conversation findOrCreate(int customerId) {
        return findByCustomer(customerId).orElse(new Conversation(customerId, customerId, 0, 0));
    }

    /** Tên khách của một cuộc trò chuyện. */
    public String customerName(int customerId) {
        List<String> rows = db.queryForList("SELECT full_name FROM `user` WHERE user_id = ?", String.class, customerId);
        return rows.isEmpty() ? null : rows.get(0);
    }

    // ------------------------------------------------------------------ Tin nhắn

    /**
     * Lưu một tin nhắn và trả về mã tin. side: CUSTOMER (khách), STORE (nhân viên), AUTO (tin tự động), FAQ (câu trả lời
     * sẵn), BOT (trợ lý AI), HANDOFF (báo đã chuyển nhân viên).
     */
    public long insertMessage(
            int conversationId, int senderId, String side, String body, String imageUrl, Integer orderId, Integer productId) {
        var key = new GeneratedKeyHolder();
        db.update(
                con -> {
                    var ps =
                            con.prepareStatement(
                                    "INSERT INTO chat_message (customer_id, sender_id, sender_side, body, image_url,"
                                            + " order_id, product_id, created_at) VALUES (?, ?, ?, ?, ?, ?, ?, UTC_TIMESTAMP())",
                                    Statement.RETURN_GENERATED_KEYS);
                    ps.setInt(1, conversationId);
                    ps.setInt(2, senderId);
                    ps.setString(3, side);
                    ps.setString(4, body);
                    ps.setString(5, imageUrl);
                    ps.setObject(6, orderId);
                    ps.setObject(7, productId);
                    return ps;
                },
                key);
        long id = key.getKey().longValue();
        // Người gửi coi như đã đọc mọi tin trước đó của phía bên kia; tin tự động / trợ lý AI thì không đánh dấu gì
        if (ChatService.CUSTOMER.equals(side) || ChatService.STORE.equals(side)) markRead(conversationId, side, id);
        return id;
    }

    /** Một dòng chat_message đọc từ DB, trước khi ghép thẻ đơn hàng / sản phẩm. */
    private record Row(
            long id, String side, int senderId, String senderName, String body, String imageUrl, Integer orderId,
            Integer productId, LocalDateTime createdAt) {}

    /**
     * Tin nhắn của cuộc trò chuyện. afterId > 0: các tin mới hơn afterId (để tự cập nhật). beforeId > 0: tối đa
     * limit tin cũ hơn beforeId (xem tin cũ). Cả hai bằng 0: limit tin mới nhất. Trả về theo thứ tự cũ → mới.
     */
    public List<Message> messages(int conversationId, long afterId, long beforeId, int limit) {
        String where;
        List<Object> args = new ArrayList<>(List.of(conversationId));
        if (afterId > 0) {
            where = " AND m.message_id > ? ORDER BY m.message_id ASC LIMIT ?";
            args.add(afterId);
        } else if (beforeId > 0) {
            where = " AND m.message_id < ? ORDER BY m.message_id DESC LIMIT ?";
            args.add(beforeId);
        } else {
            where = " ORDER BY m.message_id DESC LIMIT ?";
        }
        args.add(limit);
        List<Row> rows =
                db.query(
                        "SELECT m.message_id, m.sender_side, m.sender_id, u.full_name, m.body, m.image_url, m.order_id,"
                                + " m.product_id, m.created_at FROM chat_message m JOIN `user` u ON u.user_id = m.sender_id"
                                + " WHERE m.customer_id = ?"
                                + where,
                        (rs, i) ->
                                new Row(
                                        rs.getLong("message_id"),
                                        rs.getString("sender_side"),
                                        rs.getInt("sender_id"),
                                        rs.getString("full_name"),
                                        rs.getString("body"),
                                        rs.getString("image_url"),
                                        (Integer) rs.getObject("order_id", Integer.class),
                                        (Integer) rs.getObject("product_id", Integer.class),
                                        time(rs, "created_at")),
                        args.toArray());
        if (afterId <= 0) rows = reversed(rows);

        Map<String, Integer> orderIds = orderIdsIn(conversationId, rows.stream().map(Row::body).toList());
        Map<Integer, OrderCard> orders = orderCards(
                Stream.concat(rows.stream().map(Row::orderId).filter(id -> id != null), orderIds.values().stream()).toList());
        Map<Integer, ProductCard> products =
                productCards(rows.stream().map(Row::productId).filter(id -> id != null).toList());
        return rows.stream()
                .map(r -> new Message(
                        r.id(), r.side(), r.senderId(), r.senderName(), r.body(), r.imageUrl(),
                        r.orderId() == null ? null : orders.get(r.orderId()),
                        r.productId() == null ? null : products.get(r.productId()),
                        r.createdAt(),
                        orderNumbers(r.body()).stream()
                                .filter(orderIds::containsKey)
                                .map(n -> orders.get(orderIds.get(n)))
                                .toList()))
                .toList();
    }

    /** Mã đơn online viết trong tin nhắn, ví dụ ORD-20261220-CAB3B8. */
    private static final Pattern ORDER_NUMBER = Pattern.compile("\\bORD-[A-Za-z0-9]+(?:-[A-Za-z0-9]+)*");

    /** Các mã đơn trong một tin, theo thứ tự xuất hiện, không trùng. */
    private static List<String> orderNumbers(String body) {
        return body == null ? List.of() : ORDER_NUMBER.matcher(body).results().map(MatchResult::group).distinct().toList();
    }

    /** Mã đơn được nhắc trong các tin -> id đơn; chỉ gồm đơn online của chính khách trong cuộc trò chuyện. */
    private Map<String, Integer> orderIdsIn(int customerId, List<String> bodies) {
        Map<String, Integer> out = new HashMap<>();
        List<String> numbers = bodies.stream().flatMap(b -> orderNumbers(b).stream()).distinct().toList();
        if (numbers.isEmpty()) return out;
        List<Object> args = new ArrayList<>(List.of(customerId));
        args.addAll(numbers);
        db.query(
                "SELECT order_id, order_number FROM orders WHERE user_id = ? AND order_type = 'Online' AND order_number IN ("
                        + String.join(",", Collections.nCopies(numbers.size(), "?")) + ")",
                rs -> {
                    out.put(rs.getString("order_number"), rs.getInt("order_id"));
                },
                args.toArray());
        return out;
    }

    /** Còn tin cũ hơn messageId không. */
    public boolean hasOlder(int conversationId, long messageId) {
        Integer n =
                db.queryForObject(
                        "SELECT COUNT(*) FROM chat_message WHERE customer_id = ? AND message_id < ?",
                        Integer.class,
                        conversationId,
                        messageId);
        return n != null && n > 0;
    }

    /**
     * Phía side đã đọc tới tin upTo: các tin của phía bên kia có message_id &lt;= upTo mà chưa đọc được ghi read_at.
     * Khách đọc thì đánh dấu mọi tin không phải của khách (nhân viên, tin tự động, trợ lý AI); cửa hàng đọc thì
     * đánh dấu tin của khách.
     */
    public void markRead(int conversationId, String side, long upTo) {
        String others = ChatService.CUSTOMER.equals(side) ? "sender_side <> 'CUSTOMER'" : "sender_side = 'CUSTOMER'";
        db.update(
                "UPDATE chat_message SET read_at = UTC_TIMESTAMP()"
                        + " WHERE customer_id = ? AND " + others + " AND message_id <= ? AND read_at IS NULL",
                conversationId,
                upTo);
    }

    // ------------------------------------------------------------------ Danh sách và số tin chưa đọc

    /** Danh sách cuộc trò chuyện cho cửa hàng, mới nhất trước; q lọc theo tên / email khách. */
    public List<ConversationSummary> conversations(String q, int limit) {
        List<Object> args = new ArrayList<>();
        String filter = "";
        if (q != null && !q.isBlank()) {
            String like = "%" + q.trim().toLowerCase().replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%";
            filter = " WHERE LOWER(u.full_name) LIKE ? OR LOWER(u.email) LIKE ?";
            args.add(like);
            args.add(like);
        }
        args.add(limit);
        return db.query(
                """
                SELECT c.customer_id, c.last_id, c.unread, u.full_name, u.email, u.avatar_url,
                       lm.created_at AS last_message_at, lm.body AS last_body, lm.image_url AS last_image,
                       lm.order_id AS last_order, lm.product_id AS last_product, lm.sender_side AS last_side
                FROM (SELECT customer_id, MAX(message_id) AS last_id,
                             SUM(CASE WHEN sender_side = 'CUSTOMER' AND read_at IS NULL THEN 1 ELSE 0 END) AS unread
                      FROM chat_message GROUP BY customer_id) c
                JOIN `user` u ON u.user_id = c.customer_id
                JOIN chat_message lm ON lm.message_id = c.last_id
                """
                        + filter
                        + " ORDER BY c.last_id DESC LIMIT ?",
                (rs, i) ->
                        new ConversationSummary(
                                rs.getInt("customer_id"),
                                rs.getInt("customer_id"),
                                rs.getString("full_name"),
                                rs.getString("email"),
                                rs.getString("avatar_url"),
                                preview(rs.getString("last_body"), rs.getString("last_image"),
                                        rs.getObject("last_order") != null, rs.getObject("last_product") != null),
                                rs.getString("last_side"),
                                time(rs, "last_message_at"),
                                rs.getInt("unread")),
                args.toArray());
    }

    /** Dòng xem trước của tin cuối cùng trong danh sách. */
    static String preview(String body, String image, boolean order, boolean product) {
        if (body != null && !body.isBlank()) return body.length() > 80 ? body.substring(0, 80) + "…" : body;
        if (image != null) return "[Hình ảnh]";
        if (order) return "[Đơn hàng]";
        if (product) return "[Sản phẩm]";
        return "";
    }

    /** Số tin phía cửa hàng gửi mà khách chưa đọc. */
    public int unreadForCustomer(int customerId) {
        Integer n =
                db.queryForObject(
                        "SELECT COUNT(*) FROM chat_message WHERE customer_id = ? AND sender_side <> 'CUSTOMER' AND read_at IS NULL",
                        Integer.class,
                        customerId);
        return n == null ? 0 : n;
    }

    /** Số cuộc trò chuyện có tin khách gửi mà cửa hàng chưa đọc. */
    public int unreadConversationsForStore() {
        Integer n =
                db.queryForObject(
                        "SELECT COUNT(DISTINCT customer_id) FROM chat_message WHERE sender_side = 'CUSTOMER' AND read_at IS NULL",
                        Integer.class);
        return n == null ? 0 : n;
    }

    // ------------------------------------------------------------------ Tự trả lời

    /** Thời điểm (UTC) của tin nhắn ngay trước tin messageId trong cuộc trò chuyện; null nếu đây là tin đầu tiên. */
    public LocalDateTime previousMessageAt(int conversationId, long messageId) {
        List<LocalDateTime> rows =
                db.query(
                        "SELECT created_at FROM chat_message WHERE customer_id = ? AND message_id < ?"
                                + " ORDER BY message_id DESC LIMIT 1",
                        (rs, i) -> time(rs, "created_at"),
                        conversationId,
                        messageId);
        return rows.isEmpty() ? null : rows.get(0);
    }

    /** Thời điểm (UTC) tin tự động gần nhất (chào, ngoài giờ, câu hỏi thường gặp) của cuộc trò chuyện; null nếu chưa có. */
    public LocalDateTime lastAutoAt(int conversationId) {
        LocalDateTime auto = lastSideAt(conversationId, ChatService.AUTO);
        LocalDateTime faq = lastSideAt(conversationId, ChatService.FAQ);
        return auto == null || (faq != null && faq.isAfter(auto)) ? faq : auto;
    }

    /** Thời điểm (UTC) tin gần nhất do phía side gửi trong cuộc trò chuyện; null nếu chưa có. */
    public LocalDateTime lastSideAt(int conversationId, String side) {
        List<LocalDateTime> rows =
                db.query(
                        "SELECT created_at FROM chat_message WHERE customer_id = ? AND sender_side = ?"
                                + " ORDER BY message_id DESC LIMIT 1",
                        (rs, i) -> time(rs, "created_at"),
                        conversationId,
                        side);
        return rows.isEmpty() ? null : rows.get(0);
    }

    /** Số tin có chữ (không tính tin chỉ có thẻ sản phẩm) do phía side gửi từ thời điểm sinceUtc; conversationId = null thì đếm mọi cuộc trò chuyện. */
    public int countSideSince(String side, LocalDateTime sinceUtc, Integer conversationId) {
        Integer n =
                conversationId == null
                        ? db.queryForObject(
                                "SELECT COUNT(*) FROM chat_message WHERE sender_side = ? AND body IS NOT NULL AND created_at >= ?",
                                Integer.class, side, sinceUtc)
                        : db.queryForObject(
                                "SELECT COUNT(*) FROM chat_message WHERE sender_side = ? AND body IS NOT NULL AND created_at >= ? AND customer_id = ?",
                                Integer.class, side, sinceUtc, conversationId);
        return n == null ? 0 : n;
    }

    /** Cuộc chat có tin khách chưa được trả lời; firstMessageId là tin chưa trả lời đầu tiên. */
    public record Waiting(int conversationId, long firstMessageId) {}

    /**
     * Các cuộc chat có tin khách chưa ai trả lời (nhân viên, trợ lý AI hay tin chuyển nhân viên; tin tự động AUTO
     * không tính là trả lời). Câu hỏi thường gặp khách bấm (tin ngay sau là FAQ) đã được trả lời nên bỏ qua, nhưng các
     * tin khác của khách trước đó vẫn tính là đang chờ. Chỉ xét tin khách gửi từ fromUtc, và tin chưa trả lời đầu tiên
     * phải gửi trước toUtc.
     */
    public List<Waiting> unanswered(LocalDateTime fromUtc, LocalDateTime toUtc) {
        return db.query(
                """
                SELECT m.customer_id, MIN(m.message_id) AS first_id
                FROM chat_message m
                WHERE m.sender_side = 'CUSTOMER' AND m.created_at >= ?
                  AND m.message_id > COALESCE((SELECT MAX(r.message_id) FROM chat_message r
                       WHERE r.customer_id = m.customer_id AND r.sender_side IN ('STORE', 'BOT', 'HANDOFF')), 0)
                  AND COALESCE((SELECT n.sender_side FROM chat_message n
                       WHERE n.customer_id = m.customer_id AND n.message_id > m.message_id
                       ORDER BY n.message_id LIMIT 1), '') <> 'FAQ'
                GROUP BY m.customer_id
                HAVING MIN(m.created_at) <= ?
                """,
                (rs, i) -> new Waiting(rs.getInt("customer_id"), rs.getLong("first_id")),
                fromUtc,
                toUtc);
    }

    /** Tài khoản đứng tên tin tự động (chat_message.sender_id bắt buộc): chủ cửa hàng đầu tiên còn hoạt động. */
    public Optional<Integer> storeSenderId() {
        return db.queryForList(
                        "SELECT user_id FROM `user` WHERE role = 'OWNER'"
                                + " ORDER BY (account_status = 'ACTIVE') DESC, user_id LIMIT 1",
                        Integer.class)
                .stream()
                .findFirst();
    }

    /** Một đơn online đang xử lý của khách (để trả lời "Đơn của tôi tới đâu rồi?"). */
    public record ActiveOrder(String orderNumber, String status, LocalDateTime orderDate, String carrier, String trackingNumber) {}

    /** Một đơn gần đây của khách cho trợ lý AI: không có SĐT / địa chỉ / tên người nhận. */
    public record RecentOrder(
            int id, String orderNumber, String status, LocalDateTime orderDate, long totalAmount, String carrier,
            String trackingNumber, LocalDateTime deliveredAt, String cancelReason, String items,
            String shipmentStatus, LocalDateTime shipmentUpdatedAt) {}

    /** Chuyến giao đi của đơn (bí danh s). */
    private static final String SHIP_JOIN = " LEFT JOIN shipment s ON s.order_id = o.order_id AND s.direction = 'OUTBOUND'";

    private static final String RECENT_ORDER_SELECT =
            "SELECT o.order_id, o.order_number, o.order_status, o.order_date, o.total_amount, s.carrier,"
                    + " s.tracking_number, s.delivered_at, o.cancel_reason, s.status AS shipment_status, s.updated_at,"
                    + " (SELECT GROUP_CONCAT(CONCAT(oi.product_name_snapshot, ' (', COALESCE(oi.size_snapshot, ''), ' ',"
                    + "   COALESCE(oi.color_snapshot, ''), ') x', oi.quantity) ORDER BY oi.order_item_id SEPARATOR '; ')"
                    + "   FROM order_item oi WHERE oi.order_id = o.order_id) AS items"
                    + " FROM orders o" + SHIP_JOIN + " WHERE o.user_id = ? AND o.order_type = 'Online'";

    /** Một dòng kết quả của RECENT_ORDER_SELECT -> RecentOrder. */
    private static RecentOrder recentOrder(ResultSet rs) throws SQLException {
        return new RecentOrder(
                rs.getInt("order_id"),
                rs.getString("order_number"),
                rs.getString("order_status"),
                time(rs, "order_date"),
                rs.getLong("total_amount"),
                rs.getString("carrier"),
                rs.getString("tracking_number"),
                time(rs, "delivered_at"),
                rs.getString("cancel_reason"),
                rs.getString("items"),
                rs.getString("shipment_status"),
                time(rs, "updated_at"));
    }

    /** Các đơn online mới nhất của khách, mọi trạng thái. */
    public List<RecentOrder> recentOrders(int customerId, int limit) {
        return db.query(
                RECENT_ORDER_SELECT + " ORDER BY o.order_date DESC LIMIT ?", (rs, i) -> recentOrder(rs), customerId, limit);
    }

    /** Đơn online của khách có trạng thái thuộc statuses, mới nhất trước, tối đa limit đơn. */
    public List<RecentOrder> ordersWithStatus(int customerId, Collection<String> statuses, int limit) {
        if (statuses.isEmpty()) return List.of();
        String in = String.join(", ", java.util.Collections.nCopies(statuses.size(), "?"));
        List<Object> args = new ArrayList<>();
        args.add(customerId);
        args.addAll(statuses);
        args.add(limit);
        return db.query(
                RECENT_ORDER_SELECT + " AND o.order_status IN (" + in + ") ORDER BY o.order_date DESC LIMIT ?",
                (rs, i) -> recentOrder(rs), args.toArray());
    }

    /** Đơn online có mã orderNumber CỦA CHÍNH khách customerId; đơn của người khác trả empty như không có. */
    public Optional<RecentOrder> ownOrder(int customerId, String orderNumber) {
        return db.query(RECENT_ORDER_SELECT + " AND o.order_number = ?", (rs, i) -> recentOrder(rs), customerId, orderNumber)
                .stream()
                .findFirst();
    }

    /** Mã các yêu cầu trả hàng thuộc đơn của khách, mới nhất trước. */
    public List<Integer> returnRequestIds(int customerId, int limit) {
        return db.queryForList(
                "SELECT rr.return_request_id FROM return_request rr JOIN orders o ON o.order_id = rr.order_id"
                        + " WHERE o.user_id = ? ORDER BY rr.requested_at DESC, rr.return_request_id DESC LIMIT ?",
                Integer.class, customerId, limit);
    }

    /** Các đơn còn đang xử lý của khách, cho câu trả lời sẵn "Đơn của tôi tới đâu rồi?". */
    public List<ActiveOrder> activeOrders(int customerId, int limit) {
        return db.query(
                "SELECT o.order_number, o.order_status, o.order_date, s.carrier, s.tracking_number FROM orders o" + SHIP_JOIN
                        + " WHERE o.user_id = ? AND o.order_type = 'Online'"
                        + " AND o.order_status IN ('AWAITING_PAYMENT', 'PENDING_CONFIRMATION', 'AWAITING_PICKUP', 'SHIPPING', 'DELIVERED')"
                        + " ORDER BY o.order_date DESC LIMIT ?",
                (rs, i) ->
                        new ActiveOrder(
                                rs.getString("order_number"),
                                rs.getString("order_status"),
                                time(rs, "order_date"),
                                rs.getString("carrier"),
                                rs.getString("tracking_number")),
                customerId,
                limit);
    }

    // ------------------------------------------------------------------ Kiểm tra và thẻ đính kèm

    /** Chủ đơn hàng (orders.user_id); empty nếu không có đơn online này. */
    public Optional<Integer> orderOwner(int orderId) {
        return db.queryForList(
                        "SELECT user_id FROM orders WHERE order_id = ? AND order_type = 'Online'", Integer.class, orderId)
                .stream()
                .findFirst();
    }

    /** Có sản phẩm mang mã này không. */
    public boolean productExists(int productId) {
        Integer n = db.queryForObject("SELECT COUNT(*) FROM product WHERE product_id = ?", Integer.class, productId);
        return n != null && n > 0;
    }

    /** Ảnh đại diện của sản phẩm có mã ở biểu thức productId (ảnh chính trước, rồi ảnh thêm sớm nhất). */
    private static String productImage(String productId) {
        return "(SELECT m.url FROM media m WHERE m.owner_type = 'PRODUCT' AND m.owner_id = " + productId
                + " AND m.deleted_at IS NULL ORDER BY m.is_primary DESC, m.media_id LIMIT 1)";
    }

    /** Thẻ đơn hàng cho nhiều mã cùng lúc (một câu SQL cho cả trang tin nhắn, không hỏi DB theo từng tin). */
    private Map<Integer, OrderCard> orderCards(Collection<Integer> ids) {
        Map<Integer, OrderCard> out = new HashMap<>();
        if (ids.isEmpty()) return out;
        List<Integer> distinct = ids.stream().distinct().toList();
        String in = String.join(",", Collections.nCopies(distinct.size(), "?"));
        db.query(
                "SELECT o.order_id, o.order_number, o.order_status, o.total_amount,"
                        + " (SELECT COALESCE(SUM(oi.quantity), 0) FROM order_item oi WHERE oi.order_id = o.order_id) AS item_count,"
                        + " (SELECT m.url FROM order_item oi2 JOIN product_detail pd ON pd.detail_id = oi2.detail_id"
                        + "   JOIN media m ON m.owner_type = 'PRODUCT' AND m.owner_id = pd.product_id AND m.deleted_at IS NULL"
                        + "   WHERE oi2.order_id = o.order_id ORDER BY oi2.order_item_id, m.is_primary DESC, m.media_id LIMIT 1) AS image_url"
                        + " FROM orders o WHERE o.order_id IN (" + in + ")",
                rs -> {
                    out.put(
                            rs.getInt("order_id"),
                            new OrderCard(
                                    rs.getInt("order_id"),
                                    rs.getString("order_number"),
                                    rs.getString("order_status"),
                                    rs.getLong("total_amount"),
                                    rs.getString("image_url"),
                                    rs.getInt("item_count")));
                },
                distinct.toArray());
        return out;
    }

    /** Thẻ sản phẩm; minPrice đã trừ khuyến mãi đang chạy, để khớp với giá trợ lý AI nói. */
    private Map<Integer, ProductCard> productCards(Collection<Integer> ids) {
        Map<Integer, ProductCard> out = new HashMap<>();
        if (ids.isEmpty()) return out;
        List<Integer> distinct = ids.stream().distinct().toList();
        String in = String.join(",", Collections.nCopies(distinct.size(), "?"));
        var prices = pricing.quoter();
        db.query(
                "SELECT p.product_id, p.product_name,"
                        + " (SELECT MIN(pd.price) FROM product_detail pd WHERE pd.product_id = p.product_id) AS min_price, "
                        + productImage("p.product_id") + " AS image_url"
                        + " FROM product p WHERE p.product_id IN (" + in + ")",
                rs -> {
                    BigDecimal price = rs.getBigDecimal("min_price");
                    out.put(
                            rs.getInt("product_id"),
                            new ProductCard(
                                    rs.getInt("product_id"),
                                    rs.getString("product_name"),
                                    rs.getString("image_url"),
                                    price == null ? null : prices.apply(rs.getInt("product_id"), price).price().longValue()));
                },
                distinct.toArray());
        return out;
    }

    /**
     * Đọc cột thời gian nguyên giá trị UTC trong DB (như OrderRepository). Không dùng getTimestamp().toLocalDateTime():
     * cách đó đổi sang múi giờ của máy chạy backend (giờ VN) nên lệch 7 tiếng.
     */
    private static LocalDateTime time(ResultSet rs, String column) throws SQLException {
        return rs.getObject(column, LocalDateTime.class);
    }

    private static <T> List<T> reversed(List<T> list) {
        List<T> copy = new ArrayList<>(list);
        Collections.reverse(copy);
        return copy;
    }
}
