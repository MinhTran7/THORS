package com.thors.module.account.repository;

import com.thors.module.account.dto.AuditLogViews.*;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

/**
 * Chỉ ĐỌC bảng audit_log. Không có insert/update/delete ở đây vì các dòng audit còn được code khác
 * dùng làm dữ liệu nội bộ (xem AccountRepository.SELECT).
 */
@Repository
public class AuditLogRepository {
    /**
     * Các action là dữ liệu nội bộ, không hiển thị trong System Logs: GOOGLE_LINK chứa hash liên kết
     * Google, PASSWORD_INVALIDATE/STATUS_INVALIDATE dùng để thu hồi session, OTP_SENT dùng để giới hạn
     * số lần gửi OTP (và quá nhiều, gây nhiễu). LOGIN_SUCCESS do hệ thống ghi để đếm số lần sai liên
     * tiếp khi đăng nhập; mỗi lần đăng nhập thành công đã có dòng LOGIN (Signed in) kèm địa chỉ IP
     * nên dòng này chỉ trùng lặp.
     */
    public static final List<String> HIDDEN =
            List.of("GOOGLE_LINK", "PASSWORD_INVALIDATE", "STATUS_INVALIDATE", "OTP_SENT", "LOGIN_SUCCESS");

    /**
     * Hành động không thành công: đăng nhập sai (LOGIN_FAILURE là giá trị OtpRepository đang ghi;
     * LOGIN_FAILED giữ cho dữ liệu cũ) và đăng nhập bị tạm dừng do sai nhiều lần (LOGIN_LOCK). Mọi
     * hành động còn lại, kể cả khóa/mở khóa tài khoản do quản lý thực hiện, tính là thành công: một
     * dòng nhật ký chỉ có hai kết quả là thành công hoặc thất bại.
     */
    public static final List<String> FAILED = List.of("LOGIN_FAILED", "LOGIN_FAILURE", "LOGIN_LOCK");

    /**
     * System Log của Admin chỉ gồm việc liên quan tài khoản (đăng nhập, đăng nhập sai, đổi/đặt lại mật
     * khẩu, khóa/mở khóa, tạo/sửa tài khoản...): các dòng này đều ghi entity_affected = 'user'. Việc của
     * cửa hàng (phiếu kho, kiểm kê, hàng lỗi... ghi 'warehouse') không thuộc phạm vi của Admin.
     */
    private static final String ACCOUNT_ONLY = "l.entity_affected = 'user'";

    /**
     * Các dòng đăng nhập do hệ thống ghi (user_id NULL). Khi hiển thị, người thực hiện là chính tài
     * khoản bị đăng nhập sai chứ không phải "System".
     */
    private static final Set<String> LOGIN_ATTEMPTS = Set.of("LOGIN_FAILED", "LOGIN_FAILURE", "LOGIN_LOCK");

    /**
     * Kết quả của một loại hành động: FAILED nếu thuộc danh sách FAILED, còn lại SUCCESS.
     *
     * @param action loại hành động
     * @return SUCCESS hoặc FAILED
     */
    public static String statusOf(String action) {
        return FAILED.contains(action) ? "FAILED" : "SUCCESS";
    }

    private static final String FROM =
            """
            FROM audit_log l
            LEFT JOIN `user` a ON a.user_id = l.user_id
            LEFT JOIN `user` t ON l.entity_affected = 'user' AND t.user_id = l.entity_id
            """;

    /** actor_type suy từ user_id: có người làm = USER, NULL = hệ thống. */
    private static final String COLUMNS =
            """
            SELECT l.log_id, l.user_id, a.full_name AS actor_name,
                   CASE WHEN l.user_id IS NULL THEN 'SYSTEM' ELSE 'USER' END AS actor_type, l.action_type,
                   l.entity_affected, l.entity_id, t.full_name AS target_name, t.role AS target_role,
                   l.old_value, l.new_value, l.performed_at
            """;

    private static final RowMapper<Item> MAPPER =
            (rs, i) -> {
                String action = rs.getString("action_type");
                String newValue = rs.getString("new_value");
                // Đăng nhập ghi địa chỉ IP dưới dạng "IP x.x.x.x" trong new_value.
                String ip = newValue != null && newValue.startsWith("IP ") ? newValue.substring(3) : null;
                String actorName = rs.getString("actor_name");
                String actorType = rs.getString("actor_type");
                if (actorName == null && LOGIN_ATTEMPTS.contains(action)) {
                    actorName = rs.getString("target_name");
                    if (actorName != null) actorType = "USER";
                }
                return new Item(
                        rs.getLong("log_id"),
                        rs.getObject("user_id", Integer.class),
                        actorName,
                        actorType,
                        action,
                        statusOf(action),
                        rs.getString("entity_affected"),
                        rs.getObject("entity_id", Long.class),
                        rs.getString("target_name"),
                        rs.getString("target_role"),
                        ip,
                        rs.getString("old_value"),
                        newValue,
                        rs.getObject("performed_at", LocalDateTime.class));
            };

    private final JdbcTemplate db;

    /** @param db chạy SQL đọc audit_log */
    public AuditLogRepository(JdbcTemplate db) {
        this.db = db;
    }

    /**
     * Tìm nhật ký tài khoản (chỉ entity_affected = 'user', bỏ các loại trong HIDDEN) theo bộ lọc, có phân trang.
     *
     * @param f    điều kiện lọc; trường null thì không lọc
     * @param page trang (từ 0)
     * @param size số dòng mỗi trang
     * @return một trang nhật ký
     */
    public Page search(Filter f, int page, int size) {
        var where = new StringBuilder(" WHERE " + ACCOUNT_ONLY + " AND l.action_type NOT IN (" + marks(HIDDEN.size()) + ")");
        List<Object> args = new ArrayList<>(HIDDEN);

        if (f.action() != null) {
            where.append(" AND l.action_type = ?");
            args.add(f.action());
        }
        if (f.status() != null) {
            switch (f.status()) {
                case "FAILED" -> {
                    where.append(" AND l.action_type IN (" + marks(FAILED.size()) + ")");
                    args.addAll(FAILED);
                }
                default -> {
                    where.append(" AND l.action_type NOT IN (" + marks(FAILED.size()) + ")");
                    args.addAll(FAILED);
                }
            }
        }
        if (f.actorId() != null) {
            where.append(" AND l.user_id = ?");
            args.add(f.actorId());
        }
        if (f.targetId() != null) {
            where.append(" AND l.entity_affected = 'user' AND l.entity_id = ?");
            args.add(f.targetId());
        }
        if (f.q() != null) {
            String like = like(f.q());
            where.append(
                    " AND (LOWER(a.full_name) LIKE ? OR LOWER(t.full_name) LIKE ?"
                            + " OR LOWER(l.action_type) LIKE ? OR LOWER(l.new_value) LIKE ?)");
            for (int i = 0; i < 4; i++) args.add(like);
        }
        dateRange(where, args, "l.performed_at", f.from(), f.to(), f.offset());

        long total = db.queryForObject("SELECT COUNT(*) " + FROM + where, Long.class, args.toArray());

        List<Object> pageArgs = new ArrayList<>(args);
        pageArgs.add(size);
        pageArgs.add((long) page * size);
        List<Item> items =
                db.query(
                        COLUMNS
                                + FROM
                                + where
                                + " ORDER BY l.performed_at DESC, l.log_id DESC LIMIT ? OFFSET ?",
                        MAPPER,
                        pageArgs.toArray());

        int totalPages = (int) ((total + size - 1) / size);
        return new Page(items, page, size, total, totalPages);
    }

    /**
     * Số liệu cho các thẻ thống kê trong khoảng ngày [from, to] theo múi giờ của người xem (offset
     * phút lệch về phía đông UTC), cùng cách tính ranh giới ngày với {@link #search}. from/to null thì
     * không giới hạn phía đó; cả hai null là toàn bộ lịch sử.
     */
    public Summary summary(LocalDate from, LocalDate to, int offset) {
        var where = new StringBuilder(" WHERE entity_affected = 'user' AND action_type NOT IN (" + marks(HIDDEN.size()) + ")");
        List<Object> args = new ArrayList<>(HIDDEN);
        dateRange(where, args, "performed_at", from, to, offset);
        Map<String, Long> counts = new HashMap<>();
        db.query(
                "SELECT action_type, COUNT(*) AS n FROM audit_log" + where + " GROUP BY action_type",
                rs -> {
                    counts.put(rs.getString("action_type"), rs.getLong("n"));
                },
                args.toArray());
        long events = counts.values().stream().mapToLong(Long::longValue).sum();
        long failed = FAILED.stream().mapToLong(a -> counts.getOrDefault(a, 0L)).sum();
        long wrongSignIns = counts.getOrDefault("LOGIN_FAILED", 0L) + counts.getOrDefault("LOGIN_FAILURE", 0L);
        long pausedSignIns = counts.getOrDefault("LOGIN_LOCK", 0L);
        return new Summary(events, events - failed, failed, wrongSignIns, pausedSignIns);
    }

    /** Danh sách action_type đang có trong log, dùng cho dropdown lọc ở giao diện. */
    public List<String> actions() {
        return db.queryForList(
                "SELECT DISTINCT action_type FROM audit_log WHERE entity_affected = 'user' AND action_type NOT IN ("
                        + marks(HIDDEN.size())
                        + ") ORDER BY action_type",
                String.class,
                HIDDEN.toArray());
    }

    /**
     * Hoạt động gần đây của một tài khoản cho chính chủ xem: mọi sự kiện tác động lên tài khoản đó
     * (do chính họ hoặc người quản lý thực hiện, kể cả đăng nhập sai) cộng các lần đăng nhập thành
     * công của họ. Chỉ lấy action không nằm trong HIDDEN.
     */
    public List<Activity> recentFor(int userId, int limit) {
        List<Object> args = new ArrayList<>(HIDDEN);
        args.add(userId);
        args.add(userId);
        args.add(limit);
        return db.query(
                "SELECT l.log_id, l.user_id, l.action_type, l.new_value, l.performed_at FROM audit_log l"
                        + " WHERE l.action_type NOT IN ("
                        + marks(HIDDEN.size())
                        + ") AND ((l.entity_affected = 'user' AND l.entity_id = ?)"
                        + " OR (l.user_id = ? AND l.action_type = 'LOGIN'))"
                        + " ORDER BY l.performed_at DESC, l.log_id DESC LIMIT ?",
                activityMapper(userId),
                args.toArray());
    }

    /** Lần đăng nhập thành công gần nhất của tài khoản, null nếu chưa có dòng LOGIN nào. */
    public Activity lastLogin(int userId) {
        List<Activity> rows =
                db.query(
                        "SELECT l.log_id, l.user_id, l.action_type, l.new_value, l.performed_at FROM audit_log l"
                                + " WHERE l.user_id = ? AND l.action_type = 'LOGIN'"
                                + " ORDER BY l.performed_at DESC, l.log_id DESC LIMIT 1",
                        activityMapper(userId),
                        userId);
        return rows.isEmpty() ? null : rows.get(0);
    }

    /**
     * Đổi một dòng audit_log thành hoạt động hiển thị ở trang hồ sơ: tách IP từ new_value ("IP x.x.x.x"),
     * đánh dấu byManager khi người làm là tài khoản khác.
     *
     * @param me id chủ hồ sơ
     * @return bộ đổi dòng
     */
    private static RowMapper<Activity> activityMapper(int me) {
        return (rs, i) -> {
            String action = rs.getString("action_type");
            String newValue = rs.getString("new_value");
            String ip = newValue != null && newValue.startsWith("IP ") ? newValue.substring(3) : null;
            Integer actor = rs.getObject("user_id", Integer.class);
            return new Activity(
                    rs.getLong("log_id"),
                    action,
                    statusOf(action),
                    actor != null && actor != me,
                    ip,
                    rs.getObject("performed_at", LocalDateTime.class));
        };
    }

    /** Ngày from/to theo giờ địa phương của người xem, quy về UTC (cột performed_at lưu UTC). */
    private static void dateRange(
            StringBuilder where, List<Object> args, String column, LocalDate from, LocalDate to, int offset) {
        if (from != null) {
            where.append(" AND ").append(column).append(" >= ?");
            args.add(from.atStartOfDay().minusMinutes(offset));
        }
        if (to != null) {
            where.append(" AND ").append(column).append(" < ?");
            args.add(to.plusDays(1).atStartOfDay().minusMinutes(offset));
        }
    }

    /** Tạo mẫu LIKE "%từ khóa%" (chữ thường), thoát các ký tự đặc biệt \ % _ để tìm đúng nguyên văn. */
    private static String like(String q) {
        return "%"
                + q.toLowerCase().replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_")
                + "%";
    }

    /** Chuỗi n dấu "?" cách nhau bằng dấu phẩy, dùng cho câu SQL IN (?, ?, ...). */
    private static String marks(int n) {
        return String.join(",", Collections.nCopies(n, "?"));
    }
}