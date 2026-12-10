package com.thors.module.notification.repository;

import com.thors.module.notification.dto.NotificationViews.Item;
import com.thors.module.notification.service.NotificationTypes;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

/**
 * Bảng notification theo thors_v4: mỗi người nhận một dòng ({@code user_id}), {@code read_at} NULL = chưa đọc.
 * Bật/tắt theo loại nằm ở cột {@code user.muted_notification_types} (các loại cách nhau dấu phẩy).
 *
 * <p>Kiểm tra quyền sở hữu và đánh dấu đã đọc qua JPA ({@link NotificationJpaRepository}); danh sách, đếm,
 * lọc theo vai trò / loại đã tắt vẫn dùng SQL vì có điều kiện ghép động và truy vấn con; tạo thông báo dùng
 * SQL vì lý do ở {@link #insertFor}.
 */
@Repository
public class NotificationRepository {
    private final JdbcTemplate db;
    private final NotificationJpaRepository notices;

    public NotificationRepository(JdbcTemplate db, NotificationJpaRepository notices) {
        this.db = db;
        this.notices = notices;
    }

    public record Slice(List<Item> items, long total) {}

    /**
     * Admin chỉ thấy thông báo tài khoản/bảo mật (NotificationTypes.ADMIN_TYPES); thông báo cửa hàng gửi
     * nhầm hoặc từ trước vẫn ẩn. Cần alias n (notification).
     */
    private static final String VISIBLE =
            " AND (n.type IN ("
                    + NotificationTypes.ADMIN_TYPES.stream().sorted().map(t -> "'" + t + "'").collect(Collectors.joining(","))
                    + ") OR NOT EXISTS (SELECT 1 FROM `user` au WHERE au.user_id = n.user_id AND au.role = 'ADMIN'))";

    private static final String COLUMNS =
            "SELECT n.notification_id, n.title, n.message, n.type, n.related_entity_type, n.related_entity_id,"
                    + " n.read_at, n.created_at FROM notification n";

    private static LocalDateTime time(ResultSet rs, String column) throws SQLException {
        // Đọc nguyên giá trị UTC trong DB, không đổi theo múi giờ của máy chạy backend
        return rs.getObject(column, LocalDateTime.class);
    }

    // id và notificationId cùng là notification_id (v4 không còn user_notification_id riêng).
    private final RowMapper<Item> mapper =
            (rs, i) -> {
                LocalDateTime readAt = time(rs, "read_at");
                return new Item(
                        rs.getInt("notification_id"),
                        rs.getInt("notification_id"),
                        rs.getString("title"),
                        rs.getString("message"),
                        rs.getString("type"),
                        rs.getString("related_entity_type"),
                        rs.getObject("related_entity_id", Integer.class),
                        readAt != null,
                        readAt,
                        time(rs, "created_at"));
            };

    public Slice findByUser(int userId, boolean unreadOnly, int page, int size) {
        String where = " WHERE n.user_id = ?" + (unreadOnly ? " AND n.read_at IS NULL" : "") + VISIBLE;

        Long total = db.queryForObject("SELECT COUNT(*) FROM notification n" + where, Long.class, userId);

        List<Item> items =
                db.query(
                        COLUMNS + where + " ORDER BY n.created_at DESC, n.notification_id DESC LIMIT ? OFFSET ?",
                        mapper,
                        userId,
                        size,
                        (long) page * size);

        return new Slice(items, total == null ? 0 : total);
    }

    /** Một thông báo của người dùng; rỗng nếu không có hoặc của người khác. */
    public Optional<Item> findOne(int userId, int notificationId) {
        return db.query(COLUMNS + " WHERE n.notification_id = ? AND n.user_id = ?" + VISIBLE,
                        mapper, notificationId, userId)
                .stream()
                .findFirst();
    }

    public long countUnread(int userId) {
        Long n = db.queryForObject(
                "SELECT COUNT(*) FROM notification n WHERE n.user_id = ? AND n.read_at IS NULL" + VISIBLE,
                Long.class,
                userId);
        return n == null ? 0 : n;
    }

    /** Những người trong danh sách là Admin (không nhận thông báo của cửa hàng). */
    public List<Integer> adminsAmong(Collection<Integer> userIds) {
        if (userIds.isEmpty()) return List.of();
        return db.queryForList(
                "SELECT user_id FROM `user` WHERE role = 'ADMIN' AND user_id IN (" + marks(userIds) + ")",
                Integer.class,
                userIds.toArray());
    }

    /** Thông báo có thuộc về người dùng này không. */
    public boolean exists(int userId, int notificationId) {
        return notices.existsByNotificationIdAndUserId(notificationId, userId);
    }

    /** Chỉ cập nhật khi chưa đọc, nên gọi lại nhiều lần vẫn giữ nguyên read_at đầu tiên. */
    public int markRead(int userId, int notificationId) {
        return notices.markRead(notificationId, userId);
    }

    public int markAllRead(int userId) {
        return notices.markAllRead(userId);
    }

    // ---------------------------------------------------------------- Tạo thông báo

    // Tạo thông báo cố ý dùng JdbcTemplate, không qua JPA: NotificationPublisher nuốt lỗi để thông báo hỏng
    // không làm hỏng thao tác chính, nhưng lỗi đi qua repository JPA (@Transactional) sẽ đánh dấu transaction
    // của thao tác chính phải rollback (đơn hàng, đổi mật khẩu... bị hủy theo). JdbcTemplate không làm vậy.

    private static final String INSERT_COLUMNS =
            "INSERT INTO notification (user_id, title, message, type, related_entity_type, related_entity_id)";

    /** Gửi cho từng người trong danh sách: mỗi người một dòng chưa đọc. Trả về số dòng đã thêm. */
    public int insertFor(
            Collection<Integer> userIds, String type, String title, String message, String entityType, Integer entityId) {
        String t = limit(type, 30), ti = limit(title, 200), e = limit(entityType, 50);
        var rows = userIds.stream().distinct().map(id -> new Object[] {id, ti, message, t, e, entityId}).toList();
        db.batchUpdate(INSERT_COLUMNS + " VALUES (?, ?, ?, ?, ?, ?)", rows);
        return rows.size();
    }

    /**
     * Gửi cho mọi tài khoản ACTIVE của một vai trò (một câu INSERT ... SELECT). skipMutedType khác null thì bỏ
     * qua người đã tắt loại thông báo đó.
     */
    public int insertForRole(
            String roleName, String skipMutedType, String type, String title, String message, String entityType,
            Integer entityId) {
        String sql = INSERT_COLUMNS
                + " SELECT u.user_id, ?, ?, ?, ?, ? FROM `user` u WHERE u.role = ? AND u.account_status = 'ACTIVE'";
        List<Object> args = new ArrayList<>(
                Arrays.asList(limit(title, 200), message, limit(type, 30), limit(entityType, 50), entityId, roleName));
        if (skipMutedType != null) {
            sql += " AND FIND_IN_SET(?, COALESCE(u.muted_notification_types, '')) = 0";
            args.add(skipMutedType);
        }
        return db.update(sql, args.toArray());
    }

    // ---------------------------------------------------------------- Bật / tắt theo loại (user.muted_notification_types)

    /** Những người trong danh sách đã tắt loại thông báo này. */
    public List<Integer> mutedAmong(String type, Collection<Integer> userIds) {
        if (userIds.isEmpty()) return List.of();
        List<Object> args = new ArrayList<>();
        args.add(type);
        args.addAll(userIds);
        return db.queryForList(
                "SELECT user_id FROM `user` WHERE FIND_IN_SET(?, muted_notification_types) > 0"
                        + " AND user_id IN (" + marks(userIds) + ")",
                Integer.class,
                args.toArray());
    }

    public boolean isMuted(int userId, String type) {
        Integer n = db.queryForObject(
                "SELECT COUNT(*) FROM `user` WHERE user_id = ? AND FIND_IN_SET(?, muted_notification_types) > 0",
                Integer.class,
                userId,
                type);
        return n != null && n > 0;
    }

    /** muted = true thì thêm loại vào danh sách đã tắt (bỏ qua nếu đã có), false thì bỏ ra. Rỗng lưu NULL. */
    @Transactional
    public void setMuted(int userId, String type, boolean muted) {
        // Khóa dòng user để hai lần bật/tắt cùng lúc không ghi đè nhau
        // Cột NULL (chưa tắt gì) cho một phần tử null: không dùng stream().findFirst() (ném NPE với null)
        List<String> rows = db.queryForList(
                "SELECT muted_notification_types FROM `user` WHERE user_id = ? FOR UPDATE", String.class, userId);
        String current = rows.isEmpty() ? null : rows.get(0);
        var types = new LinkedHashSet<String>();
        if (current != null)
            Arrays.stream(current.split(",")).map(String::trim).filter(s -> !s.isEmpty()).forEach(types::add);
        boolean changed = muted ? types.add(type) : types.remove(type);
        if (!changed) return;
        db.update(
                "UPDATE `user` SET muted_notification_types = ? WHERE user_id = ?",
                types.isEmpty() ? null : String.join(",", types),
                userId);
    }

    private static String marks(Collection<?> values) {
        return String.join(",", java.util.Collections.nCopies(values.size(), "?"));
    }

    private static String limit(String value, int max) {
        return value == null || value.length() <= max ? value : value.substring(0, max);
    }
}
