package com.thors.module.auth.repository;

import com.thors.common.StandaloneJpa;
import com.thors.module.account.entity.AuditLogEntity;
import com.thors.module.account.repository.AccountJpa;
import com.thors.module.account.repository.AuditLogJpaRepository;
import com.thors.module.account.repository.UserJpaRepository;
import java.time.LocalDateTime;
import java.util.List;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * One active email OTP per user using four persistent user fields and audit_log.
 * Ghi / đọc qua JPA: cột verification_* của bảng user ({@link UserJpaRepository}) và nhật ký
 * audit_log ({@link AuditLogJpaRepository}).
 */
@Repository
public class OtpRepository {
  private static final String USER = "user";
  private final UserJpaRepository users;
  private final AuditLogJpaRepository logs;

  @Autowired
  public OtpRepository(AccountJpa jpa) {
    this.users = jpa == null ? null : jpa.users();
    this.logs = jpa == null ? null : jpa.logs();
  }

  /** Tạo tay ngoài Spring (test): tự dựng JPA trên cùng DataSource. */
  public OtpRepository(JdbcTemplate db) {
    this(StandaloneJpa.bean(db.getDataSource(), AccountJpa.class));
  }

  /** One active code per account: UUID:HMAC in user.verification_code_hash. */
  public record Code(String id, int userId, String hash, LocalDateTime expires, int attempts) {}

  public Code lock(String token, int user) {
    // Purpose is authenticated by the HMAC in OtpService (and held in the HTTP session),
    // not stored as another database column.
    // Khóa dòng user (SELECT ... FOR UPDATE) tới hết transaction
    return users.lockById(user)
            .filter(u -> u.verificationCodeHash != null && u.verificationCodeHash.startsWith(token + ":"))
            .map(u -> new Code(token, user, u.verificationCodeHash.substring(token.length() + 1),
                    u.verificationExpiresAt, attempts(u.verificationAttemptCount)))
            .orElse(null);
  }

  private static int attempts(Integer count) {
    return count == null ? 0 : count;
  }

  /** The latest successful issue time is already recorded in the audit history. */
  public LocalDateTime lastSent(int user) {
    return latest(user, "OTP_SENT");
  }

  /** Mã đang có của tài khoản (để trang nhập mã hiện số lần còn lại): còn dùng được không + số lần đã nhập sai. */
  public record State(boolean active, int attempts) {}
  public State state(int user) {
    return users.findById(user)
            .map(u -> new State(
                    u.verificationCodeHash != null && u.verificationExpiresAt != null
                            && u.verificationExpiresAt.isAfter(LocalDateTime.now(java.time.Clock.systemUTC())),
                    attempts(u.verificationAttemptCount)))
            .orElse(new State(false, 0));
  }

  /** Lần bị khóa OTP gần nhất (giờ UTC), chưa từng bị khóa → null. */
  public LocalDateTime lastLock(int user) {
    return latest(user, "OTP_LOCK");
  }

  /** Persist an OTP lock via audit_log so it survives a server restart. */
  public boolean otpCoolingDown(int user) {
    var last = latest(user, "OTP_LOCK");
    return last != null && last.plusMinutes(15).isAfter(LocalDateTime.now(java.time.Clock.systemUTC()));
  }

  /** Lúc ghi gần nhất của một loại sự kiện về user (audit_log), chưa có → null. */
  private LocalDateTime latest(int user, String action) {
    return logs.findFirstByEntityAffectedAndEntityIdAndActionTypeOrderByLogIdDesc(USER, (long) user, action)
            .map(AuditLogJpaRepository.Entry::getPerformedAt).orElse(null);
  }

  // ===== Đếm số lần đăng nhập sai / khóa 15 phút (dùng trong AuthService.authenticate) =====
  // Không có bảng riêng: mọi sự kiện đăng nhập ghi vào audit_log với entity_affected='user', entity_id = user_id.

  private static final List<String> LOGIN_EVENTS =
          List.of("LOGIN_FAILURE", "LOGIN_SUCCESS", "LOGIN_LOCK", "PASSWORD_INVALIDATE");

  // Lấy 6 sự kiện đăng nhập gần nhất của user (mới nhất trước): LOGIN_FAILURE / LOGIN_SUCCESS / LOGIN_LOCK / PASSWORD_INVALIDATE
  private List<AuditLogJpaRepository.Entry> loginEvents(int user) {
    return logs.findTop6ByEntityAffectedAndEntityIdAndActionTypeInOrderByLogIdDesc(USER, (long) user, LOGIN_EVENTS);
  }
  // Đang bị khóa khi sự kiện MỚI NHẤT là LOGIN_LOCK và chưa quá 15 phút (giờ UTC)
  public boolean loginCoolingDown(int user) {
    var events=loginEvents(user);
    return !events.isEmpty() && "LOGIN_LOCK".equals(events.get(0).getActionType())
            && events.get(0).getPerformedAt().plusMinutes(15).isAfter(LocalDateTime.now(java.time.Clock.systemUTC()));
  }
  // Ghi 1 lần sai. Đếm số LOGIN_FAILURE liên tiếp tính từ mới nhất (gặp sự kiện khác thì dừng đếm);
  // nếu lần này là lần sai thứ 5 → ghi thêm LOGIN_LOCK (bắt đầu khóa 15 phút).
  public void loginFailure(int user) {
    int failures=0;
    for (var event:loginEvents(user)) {
      if (!"LOGIN_FAILURE".equals(event.getActionType())) break;
      failures++;
    }
    loginAudit(user,"LOGIN_FAILURE");
    if (failures+1>=5) loginAudit(user,"LOGIN_LOCK");
  }
  // Ghi đăng nhập đúng mật khẩu → chuỗi sai liên tiếp coi như về 0
  public void loginSuccess(int user) { loginAudit(user,"LOGIN_SUCCESS"); }
  // Ghi 1 dòng audit_log do hệ thống thực hiện (user_id NULL, actor_type SYSTEM)
  private void loginAudit(int user,String action) {
    system(user, action, "LOGIN_LOCK".equals(action)?"Password login paused for 15 minutes":action);
  }
  public int sentLastHour(int user) {
    return (int) logs.countByEntityAffectedAndEntityIdAndActionTypeAndPerformedAtAfter(USER, (long) user, "OTP_SENT",
            LocalDateTime.now(java.time.Clock.systemUTC()).minusHours(1));
  }
  public void invalidateAll(int user) {
    // Erasing HMAC makes an OTP single-use and revokes all earlier challenges.
    users.clearCode(user);
  }

  public String create(int user, String purpose, String token, String hash, LocalDateTime expires) {
    users.setCode(user, token + ":" + hash, expires);
    system(user, "OTP_SENT", purpose);
    return token;
  }

  public void wrong(Code code) {
    int next = code.attempts() + 1;
    if (next >= 5) {
      users.lockCodeIf(code.userId(), code.id() + ":%");
      system(code.userId(), "OTP_LOCK", "15 minutes");
    } else {
      users.setAttemptsIf(code.userId(), next, code.id() + ":%");
    }
  }

  public void used(Code code) {
    users.clearCodeIf(code.userId(), code.id() + ":%");
  }

  /** Một dòng audit_log về user do hệ thống ghi (user_id NULL, actor_type SYSTEM). */
  private void system(int user, String action, String detail) {
    logs.save(AuditLogEntity.of(null, action, USER, user, detail));
  }
}
