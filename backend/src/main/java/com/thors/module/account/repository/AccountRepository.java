package com.thors.module.account.repository;

import com.thors.common.ApiException;
import com.thors.common.ContactNormalizer;
import com.thors.common.RowLocks;
import com.thors.common.StandaloneJpa;
import com.thors.module.account.entity.Account;
import com.thors.module.account.entity.AuditLogEntity;
import com.thors.module.account.entity.UserEntity;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.*;
import java.time.LocalDateTime;
import java.util.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.*;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

/**
 * Bảng user và audit_log (SQL_v4: vai trò ở cột user.role, không còn bảng role).
 * Ghi qua JPA ({@link UserJpaRepository}, {@link AuditLogJpaRepository}); đọc tài khoản và tìm kiếm vẫn dùng
 * SQL gốc vì kèm truy vấn con trên audit_log và điều kiện ghép động.
 */
@Repository
public class AccountRepository {
    private final JdbcTemplate db;
    private final UserJpaRepository users;
    private final AuditLogJpaRepository logs;

    /**
     * Tạo repository trong Spring.
     *
     * @param db  chạy SQL gốc (đọc / tìm kiếm)
     * @param jpa nơi lấy JPA repository của bảng user và audit_log (ghi)
     */
    @Autowired
    public AccountRepository(JdbcTemplate db, AccountJpa jpa) {
        this.db = db;
        this.users = jpa == null ? null : jpa.users();
        this.logs = jpa == null ? null : jpa.logs();
    }

    /** Tạo tay ngoài Spring (test): tự dựng JPA trên cùng DataSource. */
    public AccountRepository(JdbcTemplate db) {
        this(db, StandaloneJpa.bean(db.getDataSource(), AccountJpa.class));
    }

    /** Giá trị hợp lệ của user.role (khớp ràng buộc ck_user_role của SQL_v4). */
    private static final Set<String> ROLES = Set.of("ADMIN", "OWNER", "FAMILY_MEMBER", "STAFF", "CUSTOMER");

    // Computed aliases, not extra columns.
    private static final String SELECT = """
      SELECT u.*, u.role AS role_name,
        (SELECT a.new_value FROM audit_log a WHERE a.entity_affected='user'
          AND a.entity_id=u.user_id AND a.action_type='GOOGLE_LINK'
          ORDER BY a.log_id DESC LIMIT 1) AS linked_google_key,
        (SELECT COALESCE(MAX(a.log_id),0) FROM audit_log a WHERE a.entity_affected='user'
          AND a.entity_id=u.user_id AND a.action_type IN ('PASSWORD_INVALIDATE','STATUS_INVALIDATE')) AS session_revision,
        (SELECT a.user_id FROM audit_log a WHERE a.entity_affected='user'
          AND a.entity_id=u.user_id AND a.action_type='ACCOUNT_CREATE'
          ORDER BY a.log_id ASC LIMIT 1) AS account_creator
      FROM `user` u
      """;

    // 14 tham số, khớp record Account.
    private final RowMapper<Account> mapper = (rs, i) -> new Account(
            rs.getInt("user_id"),
            rs.getString("role_name"),
            rs.getString("full_name"),
            rs.getString("password_hash"),
            rs.getString("email"),
            rs.getString("phone"),
            null, // SQL_v4.1 bỏ cột user.address
            rs.getString("avatar_url"),
            rs.getString("account_status"),
            time(rs, "created_at"),
            time(rs, "email_verified_at"),
            rs.getString("linked_google_key"),
            rs.getLong("session_revision"),
            rs.getObject("account_creator", Integer.class));

    /** Một trang kết quả tìm kiếm tài khoản. */
    public record Page(List<Account> items, long total) {}

    /** Yêu cầu đặt lại mật khẩu của Shop Owner chưa được Admin xử lý. */
    public record OpenResetRequest(int userId, String fullName, String email, LocalDateTime requestedAt) {}

    /** Đọc cột thời gian; NULL thì trả null. */
    private static LocalDateTime time(ResultSet r, String col) throws SQLException {
        return r.getObject(col, LocalDateTime.class);
    }

    /**
     * Tìm tài khoản theo id.
     *
     * @param id id tài khoản
     * @return tài khoản, hoặc rỗng nếu không có
     */
    public Optional<Account> byId(int id) {
        return db.query(SELECT + " WHERE u.user_id=?", mapper, id).stream().findFirst();
    }

    /** Tài khoản kèm cờ đang bị bắt đổi mật khẩu (cột user.must_change_password). */
    public record SessionState(Account account, boolean mustChangePassword) {}

    /**
     * Đọc tài khoản và cờ bắt đổi mật khẩu trong MỘT câu SQL, cho bộ lọc chạy ở mọi request
     * (DB ở cloud: mỗi câu thêm ~0,15 giây).
     *
     * @param id id tài khoản
     * @return trạng thái, hoặc rỗng nếu không có tài khoản
     */
    public Optional<SessionState> sessionState(int id) {
        return db.query(SELECT + " WHERE u.user_id=?",
                (rs, i) -> new SessionState(mapper.mapRow(rs, i), rs.getInt("must_change_password") == 1), id)
                .stream().findFirst();
    }

    /**
     * Khóa dòng user trong transaction hiện tại (SELECT ... FOR UPDATE) rồi đọc lại tài khoản mới nhất.
     * Dùng trước khi sửa tài khoản, để hai thao tác cùng lúc không ghi đè nhau
     * (vd AuthService.authenticate: 2 lần đăng nhập cùng lúc không đếm sai số lần sai).
     *
     * @param id id tài khoản
     * @return tài khoản (đọc sau khi khóa)
     * @throws ApiException 404 ACCOUNT_NOT_FOUND nếu không có
     */
    public Account lock(int id) {
        // Lock user separately to preserve lock order.
        var rows = db.queryForList("SELECT user_id FROM `user` WHERE user_id=? FOR UPDATE", id);
        if (rows.isEmpty()) {
            throw new ApiException(404, "ACCOUNT_NOT_FOUND", "Không tìm thấy tài khoản.");
        }
        return byId(id).orElseThrow();
    }

    /** Cấp tài khoản / liên kết lần lượt từng yêu cầu (khóa dòng lock.identity, xem {@link RowLocks}). */
    public void lockIdentityRegistry() {
        RowLocks.lock(db, RowLocks.IDENTITY);
    }

    /**
     * Tìm tài khoản theo email (có "@": so LOWER(TRIM(email))) hoặc số điện thoại (khớp cả dạng 0xxx và +84xxx).
     * Đăng nhập bằng email đi nhánh email.
     *
     * @param value email hoặc số điện thoại
     * @return tài khoản, hoặc rỗng nếu không có
     * @throws ApiException 409 IDENTIFIER_AMBIGUOUS nếu khớp nhiều tài khoản
     */
    public Optional<Account> byIdentifier(String value) {
        value = ContactNormalizer.identifier(value);
        final String identity = value;
        List<Account> found;
        if (value.contains("@")) {
            found = db.query(SELECT + " WHERE LOWER(TRIM(u.email))=?", mapper, value);
        } else {
            // Match legacy VN phone formats.
            found = db.query(SELECT + " WHERE u.phone IS NOT NULL", mapper).stream()
                    .filter(a -> identity.equals(normalizedPhone(a.phone())))
                    .toList();
        }
        if (found.size() > 1) {
            throw new ApiException(409, "IDENTIFIER_AMBIGUOUS",
                    "Số điện thoại được dùng bởi nhiều tài khoản. "
                            + "Hãy đăng nhập bằng email và liên hệ quản trị.");
        }
        return found.stream().findFirst();
    }

    /** Chuẩn hóa số điện thoại về một dạng để so trùng; số không hợp lệ thì trả null. */
    private String normalizedPhone(String value) {
        try {
            return ContactNormalizer.phone(value);
        } catch (ApiException e) {
            return null;
        }
    }

    /**
     * Bắt buộc số điện thoại chưa thuộc tài khoản khác.
     *
     * @param phone   số đã chuẩn hóa (null = không kiểm tra)
     * @param exclude id tài khoản được bỏ qua (chính người đang sửa); null = không bỏ qua ai
     * @throws ApiException 409 PHONE_IN_USE
     */
    private void ensurePhoneAvailable(String phone, Integer exclude) {
        if (phone == null) {
            return;
        }
        boolean exists = db.query(SELECT + " WHERE u.phone IS NOT NULL", mapper).stream()
                .anyMatch(a -> !Objects.equals(a.id(), exclude)
                        && phone.equals(normalizedPhone(a.phone())));
        if (exists) {
            throw new ApiException(409, "PHONE_IN_USE", "Số điện thoại đã được sử dụng.");
        }
    }

    /**
     * Khóa liên kết Google lưu trong audit_log: "google:" + SHA-256 của id Google (không lưu id Google thật).
     *
     * @param sub id Google
     * @return khóa liên kết
     */
    public String googleKey(String sub) {
        try {
            return "google:" + HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(sub.getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * Tìm tài khoản đã liên kết với id Google này (dòng audit_log GOOGLE_LINK).
     *
     * @param sub id Google
     * @return tài khoản, hoặc rỗng nếu chưa liên kết
     */
    public Optional<Account> byGoogle(String sub) {
        var found = db.query(
                SELECT + " WHERE EXISTS (SELECT 1 FROM audit_log a"
                        + " WHERE a.entity_affected='user' AND a.entity_id=u.user_id"
                        + " AND a.action_type='GOOGLE_LINK' AND a.new_value=?)",
                mapper, googleKey(sub));
        if (found.size() > 1) {
            throw new ApiException(409, "GOOGLE_IN_USE", "Liên kết Google không hợp lệ.");
        }
        return found.stream().findFirst();
    }

    /**
     * Khóa liên kết Facebook: "facebook:" + SHA-256 của id Facebook.
     *
     * @param subject id Facebook
     * @return khóa liên kết
     */
    public String facebookKey(String subject) {
        return "facebook:" + googleKey(subject).substring("google:".length());
    }

    /**
     * Tìm tài khoản đã liên kết với id Facebook này (dòng audit_log FACEBOOK_LINK).
     *
     * @param subject id Facebook
     * @return tài khoản, hoặc rỗng nếu chưa liên kết
     */
    public Optional<Account> byFacebook(String subject) {
        var found = db.query(SELECT + " WHERE EXISTS (SELECT 1 FROM audit_log a"
                + " WHERE a.entity_affected='user' AND a.entity_id=u.user_id"
                + " AND a.action_type='FACEBOOK_LINK' AND a.new_value=?)", mapper, facebookKey(subject));
        if (found.size() > 1) throw new ApiException(409, "FACEBOOK_IN_USE", "Liên kết Facebook không hợp lệ.");
        return found.stream().findFirst();
    }

    /**
     * Khóa Facebook đang liên kết với tài khoản.
     *
     * @param userId id tài khoản
     * @return khóa liên kết, hoặc null nếu chưa liên kết
     */
    public String facebookLink(int userId) {
        return logs.findFirstByEntityAffectedAndEntityIdAndActionTypeOrderByLogIdDesc("user", (long) userId, "FACEBOOK_LINK")
                .map(AuditLogJpaRepository.Entry::getNewValue).orElse(null);
    }

    /**
     * Liên kết Facebook vào tài khoản (ghi audit_log FACEBOOK_LINK). Đã liên kết đúng Facebook này thì không ghi lại.
     *
     * @param userId  id tài khoản
     * @param subject id Facebook
     * @throws ApiException 409 FACEBOOK_IN_USE / FACEBOOK_ALREADY_LINKED
     */
    @Transactional
    public void linkFacebook(int userId, String subject) {
        lockIdentityRegistry();
        lock(userId);
        var other = byFacebook(subject);
        if (other.isPresent() && other.get().id() != userId)
            throw new ApiException(409, "FACEBOOK_IN_USE", "Facebook đã liên kết tài khoản khác.");
        var current = facebookLink(userId);
        var key = facebookKey(subject);
        if (current != null && !current.equals(key))
            throw new ApiException(409, "FACEBOOK_ALREADY_LINKED", "Tài khoản đã liên kết Facebook khác.");
        if (current == null) audit(userId, "FACEBOOK_LINK", userId, key);
    }

    /** Số tài khoản Admin (dùng khi khởi động để tạo Admin đầu tiên nếu chưa có). */
    public int countAdmin() {
        return (int) users.countByRole("ADMIN");
    }

    /**
     * Tạo tài khoản mới (ghi audit ACCOUNT_CREATE; có id Google thì liên kết luôn).
     * Kiểm tra: có email, email / số điện thoại chưa dùng, vai trò hợp lệ.
     *
     * @param role          vai trò: ADMIN, OWNER, FAMILY_MEMBER, STAFF, CUSTOMER
     * @param name          họ tên đã chuẩn hóa
     * @param hash          mật khẩu đã mã hóa (hoặc chuỗi bắt đầu bằng "!" nếu không có mật khẩu)
     * @param email         email
     * @param phone         số điện thoại (có thể null)
     * @param status        trạng thái ban đầu
     * @param creator       id người tạo; null = tự đăng ký / hệ thống
     * @param subject       id Google để liên kết; null nếu không có
     * @param emailVerified true = đánh dấu email đã xác minh ngay
     * @return tài khoản vừa tạo
     * @throws ApiException 400 EMAIL; 409 EMAIL_IN_USE / PHONE_IN_USE
     */
    @Transactional
    public Account create(String role, String name, String hash, String email, String phone,
                          String status, Integer creator, String subject, boolean emailVerified) {

        lockIdentityRegistry();

        final String normalizedEmail = ContactNormalizer.optionalEmail(email);
        String enteredPhone = ContactNormalizer.phoneInput(phone);

        if (normalizedEmail == null) {
            throw new ApiException(400, "EMAIL", "Email là bắt buộc.");
        }

        ensurePhoneAvailable(ContactNormalizer.phone(enteredPhone), null);

        if (byIdentifier(normalizedEmail).isPresent()) {
            throw new ApiException(409, "EMAIL_IN_USE", "Email đã được sử dụng.");
        }

        if (!ROLES.contains(role)) {
            throw new IllegalArgumentException("Vai trò không hợp lệ: " + role);
        }
        var user = new UserEntity();
        user.role = role;
        user.fullName = name;
        user.passwordHash = hash;
        user.email = normalizedEmail;
        user.phone = enteredPhone;
        user.accountStatus = status;
        user.emailVerifiedAt = emailVerified ? LocalDateTime.now(java.time.Clock.systemUTC()) : null;
        int id = users.save(user).userId;
        audit(creator, "ACCOUNT_CREATE", id, role);
        if (subject != null) {
            linkGoogle(id, subject);
        }
        return byId(id).orElseThrow();
    }

    /**
     * Đánh dấu email đã xác minh.
     *
     * @param id       id tài khoản
     * @param channel  kênh (chỉ nhận EMAIL)
     * @param activate true = đồng thời chuyển tài khoản sang ACTIVE
     * @throws ApiException 400 CHANNEL nếu không phải EMAIL
     */
    public void verify(int id, String channel, boolean activate) {
        if (!"EMAIL".equals(channel)) {
            throw new ApiException(400, "CHANNEL", "THORS chỉ xác minh bằng email.");
        }
        if (activate) users.verifyEmailAndActivate(id);
        else users.verifyEmail(id);
    }

    /**
     * Ghi mật khẩu mới (đã mã hóa) và ghi audit PASSWORD_INVALIDATE.
     * Dòng audit này làm authVersion đổi → mọi phiên đăng nhập cũ của tài khoản hết hiệu lực.
     *
     * @param id      id tài khoản
     * @param hash    mật khẩu mới đã mã hóa
     * @param pending true = đồng thời chuyển tài khoản về PENDING_VERIFICATION
     */
    @Transactional
    public void password(int id, String hash, boolean pending) {
        lock(id);
        if (pending) users.setPasswordPending(id, hash);
        else users.setPassword(id, hash);
        audit(null, "PASSWORD_INVALIDATE", id, "Thu hồi các phiên đăng nhập và quyền đặt lại mật khẩu cũ");
    }

    /**
     * Liên kết Google vào tài khoản (ghi audit_log GOOGLE_LINK). Đã liên kết đúng Google này thì không ghi lại.
     *
     * @param id  id tài khoản
     * @param sub id Google
     * @throws ApiException 409 GOOGLE_IN_USE / GOOGLE_ALREADY_LINKED
     */
    @Transactional
    public void linkGoogle(int id, String sub) {
        lockIdentityRegistry();
        var a = lock(id);
        String key = googleKey(sub);
        var existing = byGoogle(sub);
        if (existing.isPresent() && existing.get().id() != id) {
            throw new ApiException(409, "GOOGLE_IN_USE", "Google đã liên kết với tài khoản khác.");
        }
        if (a.googleSubject() != null && !a.googleSubject().equals(key)) {
            throw new ApiException(409, "GOOGLE_ALREADY_LINKED", "Tài khoản đã liên kết Google khác.");
        }
        if (a.googleSubject() == null) {
            audit(id, "GOOGLE_LINK", id, key);
        }
    }

    /**
     * Thêm số điện thoại cho tài khoản.
     *
     * @param id    id tài khoản
     * @param phone số điện thoại người dùng nhập
     * @throws ApiException 409 PHONE_IN_USE
     */
    public void addPhone(int id, String phone) {
        phone = ContactNormalizer.phoneInput(phone);
        ensurePhoneAvailable(ContactNormalizer.phone(phone), id);
        users.setPhone(id, phone);
    }

    /** Ghi đè các trường hồ sơ; người gọi truyền giá trị cuối cùng (đã chuẩn hóa). SQL_v4 không còn user.address. */
    public void updateProfile(int id, String name, String phone) {
        // So trùng theo dạng chuẩn +84 để khớp cả số cũ đã lưu dạng +84 lẫn dạng 0xxxxxxxxx
        ensurePhoneAvailable(normalizedPhone(phone), id);
        users.setProfile(id, name, phone);
    }

    /** Chỉ AccountService.setAvatar gọi, với link do backend nhận từ Cloudinary (hoặc null để gỡ). */
    public void avatar(int id, String avatarUrl) {
        users.setAvatar(id, avatarUrl);
    }

    /**
     * Đổi họ tên.
     *
     * @param id   id tài khoản
     * @param name họ tên đã chuẩn hóa
     */
    public void name(int id, String name) {
        users.setName(id, name);
    }

    /**
     * Đổi trạng thái tài khoản và ghi audit STATUS_INVALIDATE.
     * Dòng audit này làm authVersion đổi → mọi phiên đăng nhập cũ của tài khoản hết hiệu lực.
     *
     * @param id     id tài khoản
     * @param status trạng thái mới
     */
    @Transactional
    public void status(int id, String status) {
        lock(id);
        users.setStatus(id, status);
        audit(null, "STATUS_INVALIDATE", id, status);
    }

    /**
     * Tất cả tài khoản người này được quản lý (Admin: mọi tài khoản; Owner: STAFF / FAMILY_MEMBER do mình tạo).
     *
     * @param actor người đang đăng nhập
     * @return danh sách, mới nhất trước
     */
    public List<Account> managed(Account actor) {
        return "ADMIN".equals(actor.role())
                ? db.query(SELECT + " ORDER BY u.user_id DESC", mapper)
                : db.query(
                SELECT
                        + " WHERE u.role IN ('STAFF','FAMILY_MEMBER')"
                        + " AND EXISTS (SELECT 1 FROM audit_log a"
                        + " WHERE a.entity_affected='user'"
                        + " AND a.entity_id=u.user_id"
                        + " AND a.action_type='ACCOUNT_CREATE'"
                        + " AND a.user_id=?)"
                        + " ORDER BY u.user_id DESC",
                mapper, actor.id());
    }

    /** Phạm vi nhìn thấy: ADMIN mọi tài khoản; OWNER chỉ STAFF/FAMILY_MEMBER do chính mình tạo. */
    private static void scope(Account actor, StringBuilder where, List<Object> args) {
        if ("ADMIN".equals(actor.role())) return;
        where.append(" AND u.role IN ('STAFF','FAMILY_MEMBER') AND EXISTS"
                + " (SELECT 1 FROM audit_log a WHERE a.entity_affected='user' AND a.entity_id=u.user_id"
                + " AND a.action_type='ACCOUNT_CREATE' AND a.user_id=?)");
        args.add(actor.id());
    }

    /** Đếm tài khoản trong phạm vi của actor, nhóm theo trạng thái và vai trò. */
    public com.thors.module.account.dto.AccountSummary summary(Account actor) {
        var where = new StringBuilder(" WHERE 1=1");
        List<Object> args = new ArrayList<>();
        scope(actor, where, args);
        Map<String, Long> byStatus = new LinkedHashMap<>();
        Map<String, Long> byRole = new LinkedHashMap<>();
        long[] total = {0};
        db.query("SELECT u.role AS role_name, u.account_status, COUNT(*) AS n FROM `user` u"
                        + where + " GROUP BY u.role, u.account_status",
                rs -> {
                    long n = rs.getLong("n");
                    total[0] += n;
                    byStatus.merge(rs.getString("account_status"), n, Long::sum);
                    byRole.merge(rs.getString("role_name"), n, Long::sum);
                }, args.toArray());
        return new com.thors.module.account.dto.AccountSummary(total[0], byStatus, byRole);
    }

    /**
     * Tìm tài khoản trong phạm vi quản lý, có lọc và phân trang.
     *
     * @param actor  người đang đăng nhập (quyết định phạm vi nhìn thấy)
     * @param q      từ khóa tìm theo tên / email / số điện thoại; null = không lọc
     * @param role   lọc vai trò; null = không lọc
     * @param status lọc trạng thái; null = không lọc
     * @param page   trang (từ 0)
     * @param size   số dòng mỗi trang
     * @return các tài khoản trong trang + tổng số
     */
    public Page search(Account actor, String q, String role, String status, int page, int size) {
        var where = new StringBuilder(" WHERE 1=1");
        List<Object> args = new ArrayList<>();
        scope(actor, where, args);
        if (role != null) { where.append(" AND u.role=?"); args.add(role); }
        if (status != null) { where.append(" AND u.account_status=?"); args.add(status); }
        if (q != null) {
            String like = "%" + q.toLowerCase().replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%";
            where.append(" AND (LOWER(u.full_name) LIKE ? OR LOWER(u.email) LIKE ? OR u.phone LIKE ?)");
            args.add(like); args.add(like); args.add(like);
        }
        Long total = db.queryForObject("SELECT COUNT(*) FROM `user` u" + where, Long.class, args.toArray());
        List<Object> pageArgs = new ArrayList<>(args);
        pageArgs.add(size);
        pageArgs.add((long) page * size);
        var items = db.query(SELECT + where + " ORDER BY u.user_id DESC LIMIT ? OFFSET ?",
                mapper, pageArgs.toArray());
        return new Page(items, total == null ? 0 : total);
    }

    // Yêu cầu đặt lại mật khẩu của Owner: dòng PASSWORD_RESET_REQUEST mới nhất chưa có thao tác đổi
    // hoặc đặt lại mật khẩu nào xảy ra sau nó.
    private static final String OPEN_RESET = """
      FROM audit_log req
      JOIN `user` u ON u.user_id = req.entity_id
      WHERE req.action_type = 'PASSWORD_RESET_REQUEST' AND req.entity_affected = 'user'
        AND u.role = 'OWNER'
        AND req.log_id = (SELECT MAX(x.log_id) FROM audit_log x
            WHERE x.entity_affected = 'user' AND x.entity_id = req.entity_id
              AND x.action_type = 'PASSWORD_RESET_REQUEST')
        AND NOT EXISTS (SELECT 1 FROM audit_log c
            WHERE c.entity_affected = 'user' AND c.entity_id = req.entity_id
              AND c.log_id > req.log_id
              AND c.action_type IN ('PASSWORD_RESET_ADMIN','PASSWORD_RESET','PASSWORD_CHANGE'))
      """;

    /**
     * Các yêu cầu đặt lại mật khẩu của chủ cửa hàng chưa được xử lý, mới nhất trước.
     *
     * @return danh sách yêu cầu
     */
    public List<OpenResetRequest> openResetRequests() {
        return db.query("SELECT u.user_id, u.full_name, u.email, req.performed_at " + OPEN_RESET
                        + " ORDER BY req.log_id DESC",
                (rs, i) -> new OpenResetRequest(rs.getInt("user_id"), rs.getString("full_name"),
                        rs.getString("email"), time(rs, "performed_at")));
    }

    /**
     * Chủ cửa hàng này có yêu cầu đặt lại mật khẩu đang chờ không.
     *
     * @param userId id tài khoản
     * @return true nếu có
     */
    public boolean hasOpenResetRequest(int userId) {
        Integer n = db.queryForObject("SELECT COUNT(*) " + OPEN_RESET + " AND req.entity_id = ?",
                Integer.class, userId);
        return n != null && n > 0;
    }

    /**
     * Ghi 1 dòng audit_log về tài khoản target.
     * Vd SessionAccess.login ghi action "LOGIN" kèm IP sau khi đăng nhập thành công.
     *
     * @param actor  người làm; null = hệ thống
     * @param action loại hành động
     * @param target id tài khoản bị tác động
     * @param detail ghi chú
     */
    public void audit(Integer actor, String action, int target, String detail) {
        logs.save(AuditLogEntity.of(actor, action, "user", target, detail));
    }
}