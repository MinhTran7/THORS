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
 * LƯU MÃ OTP VÀ BỘ ĐẾM ĐĂNG NHẬP SAI trong DB. Không có bảng riêng:
 *   - Mã OTP đang dùng: các cột verification_* của bảng user (mỗi tài khoản 1 mã),
 *     lưu dạng "token:HMAC" — không lưu mã thật.
 *   - Lịch sử gửi mã / khóa / đăng nhập sai: ghi thành dòng audit_log (OTP_SENT, OTP_LOCK,
 *     LOGIN_FAILURE, LOGIN_SUCCESS, LOGIN_LOCK). Nhờ vậy khởi động lại server vẫn nhớ đang khóa.
 * Đọc / ghi qua JPA: {@link UserJpaRepository} (bảng user) và {@link AuditLogJpaRepository} (audit_log).
 */
@Repository
public class OtpRepository {
  private static final String USER = "user";
  private final UserJpaRepository users;
  private final AuditLogJpaRepository logs;

  /**
   * Tạo repository trong Spring.
   *
   * @param jpa nơi lấy JPA repository của bảng user và audit_log
   */
  @Autowired
  public OtpRepository(AccountJpa jpa) {
    this.users = jpa == null ? null : jpa.users();
    this.logs = jpa == null ? null : jpa.logs();
  }

  /** Tạo tay ngoài Spring (test): tự dựng JPA trên cùng DataSource. */
  public OtpRepository(JdbcTemplate db) {
    this(StandaloneJpa.bean(db.getDataSource(), AccountJpa.class));
  }

  /**
   * Mã OTP đang có của một tài khoản (đọc từ bảng user). Mỗi tài khoản chỉ có 1 mã còn hiệu lực.
   *
   * @param id       token của lần gửi
   * @param userId   id tài khoản
   * @param hash     HMAC của mã
   * @param expires  hết hạn lúc nào (giờ UTC)
   * @param attempts số lần đã nhập sai
   */
  public record Code(String id, int userId, String hash, LocalDateTime expires, int attempts) {}

  /**
   * Lấy mã OTP của tài khoản và KHÓA DÒNG user (SELECT ... FOR UPDATE) tới hết transaction,
   * để hai lần nhập mã cùng lúc không đếm sai số lần.
   *
   * @param token token của lần gửi (trong OtpChallenge)
   * @param user  id tài khoản
   * @return mã nếu token khớp mã đang lưu; null nếu mã đã bị thay / hủy
   */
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

  /** Số lần sai đọc từ DB; cột trống thì là 0. */
  private static int attempts(Integer count) {
    return count == null ? 0 : count;
  }

  /**
   * Lần gửi mã gần nhất (giờ UTC, đọc dòng audit_log OTP_SENT mới nhất); chưa gửi lần nào → null.
   *
   * @param user id tài khoản
   * @return thời điểm gửi gần nhất hoặc null
   */
  public LocalDateTime lastSent(int user) {
    return latest(user, "OTP_SENT");
  }

  /**
   * Trạng thái mã của tài khoản, để trang nhập mã hiện số lần còn lại.
   *
   * @param active   mã còn dùng được không (có mã và chưa hết hạn)
   * @param attempts số lần đã nhập sai
   */
  public record State(boolean active, int attempts) {}
  /**
   * Đọc trạng thái mã hiện tại của tài khoản.
   *
   * @param user id tài khoản
   * @return trạng thái mã; không có tài khoản → (không còn mã, 0 lần sai)
   */
  public State state(int user) {
    return users.findById(user)
            .map(u -> new State(
                    u.verificationCodeHash != null && u.verificationExpiresAt != null
                            && u.verificationExpiresAt.isAfter(LocalDateTime.now(java.time.Clock.systemUTC())),
                    attempts(u.verificationAttemptCount)))
            .orElse(new State(false, 0));
  }

  /**
   * Lần bị khóa OTP gần nhất (giờ UTC); chưa từng bị khóa → null.
   *
   * @param user id tài khoản
   * @return thời điểm bị khóa gần nhất hoặc null
   */
  public LocalDateTime lastLock(int user) {
    return latest(user, "OTP_LOCK");
  }

  /**
   * Tài khoản có đang bị khóa OTP 15 phút không (do nhập sai mã 5 lần).
   * Đọc từ audit_log nên khởi động lại server vẫn còn khóa.
   *
   * @param user id tài khoản
   * @return true nếu lần khóa gần nhất chưa quá 15 phút
   */
  public boolean otpCoolingDown(int user) {
    var last = latest(user, "OTP_LOCK");
    return last != null && last.plusMinutes(15).isAfter(LocalDateTime.now(java.time.Clock.systemUTC()));
  }

  /**
   * Lúc ghi gần nhất của một loại sự kiện về tài khoản trong audit_log.
   *
   * @param user   id tài khoản
   * @param action loại sự kiện, vd OTP_SENT
   * @return thời điểm gần nhất hoặc null nếu chưa có
   */
  private LocalDateTime latest(int user, String action) {
    return logs.findFirstByEntityAffectedAndEntityIdAndActionTypeOrderByLogIdDesc(USER, (long) user, action)
            .map(AuditLogJpaRepository.Entry::getPerformedAt).orElse(null);
  }

  // ===== Đếm số lần đăng nhập sai / khóa 15 phút (dùng trong AuthService.authenticate) =====
  // Không có bảng riêng: mọi sự kiện đăng nhập ghi vào audit_log với entity_affected='user', entity_id = user_id.

  private static final List<String> LOGIN_EVENTS =
          List.of("LOGIN_FAILURE", "LOGIN_SUCCESS", "LOGIN_LOCK", "PASSWORD_INVALIDATE");

  /**
   * 6 sự kiện đăng nhập gần nhất của tài khoản (mới nhất trước):
   * LOGIN_FAILURE / LOGIN_SUCCESS / LOGIN_LOCK / PASSWORD_INVALIDATE.
   *
   * @param user id tài khoản
   * @return danh sách sự kiện
   */
  private List<AuditLogJpaRepository.Entry> loginEvents(int user) {
    return logs.findTop6ByEntityAffectedAndEntityIdAndActionTypeInOrderByLogIdDesc(USER, (long) user, LOGIN_EVENTS);
  }
  /**
   * Tài khoản có đang bị khóa đăng nhập 15 phút không: sự kiện MỚI NHẤT là LOGIN_LOCK và chưa quá 15 phút.
   *
   * @param user id tài khoản
   * @return true nếu đang bị khóa
   */
  public boolean loginCoolingDown(int user) {
    var events=loginEvents(user);
    return !events.isEmpty() && "LOGIN_LOCK".equals(events.get(0).getActionType())
            && events.get(0).getPerformedAt().plusMinutes(15).isAfter(LocalDateTime.now(java.time.Clock.systemUTC()));
  }
  /**
   * Ghi 1 lần đăng nhập sai. Đếm số LOGIN_FAILURE liên tiếp tính từ mới nhất (gặp sự kiện khác thì dừng);
   * nếu lần này là lần sai thứ 5 → ghi thêm LOGIN_LOCK (bắt đầu khóa 15 phút).
   *
   * @param user id tài khoản
   */
  public void loginFailure(int user) {
    int failures=0;
    for (var event:loginEvents(user)) {
      if (!"LOGIN_FAILURE".equals(event.getActionType())) break;
      failures++;
    }
    loginAudit(user,"LOGIN_FAILURE");
    if (failures+1>=5) loginAudit(user,"LOGIN_LOCK");
  }
  /**
   * Ghi đăng nhập đúng mật khẩu → chuỗi sai liên tiếp coi như về 0.
   *
   * @param user id tài khoản
   */
  public void loginSuccess(int user) { loginAudit(user,"LOGIN_SUCCESS"); }
  /**
   * Ghi 1 sự kiện đăng nhập vào audit_log (do hệ thống ghi).
   *
   * @param user   id tài khoản
   * @param action loại sự kiện: LOGIN_FAILURE, LOGIN_SUCCESS, LOGIN_LOCK
   */
  private void loginAudit(int user,String action) {
    system(user, action, "LOGIN_LOCK".equals(action)?"Password login paused for 15 minutes":action);
  }
  /**
   * Số lần đã gửi mã cho tài khoản trong 1 giờ qua (giới hạn số lần gửi / giờ).
   *
   * @param user id tài khoản
   * @return số lần gửi
   */
  public int sentLastHour(int user) {
    return (int) logs.countByEntityAffectedAndEntityIdAndActionTypeAndPerformedAtAfter(USER, (long) user, "OTP_SENT",
            LocalDateTime.now(java.time.Clock.systemUTC()).minusHours(1));
  }
  /**
   * Hủy mọi mã OTP của tài khoản (xóa mã trong bảng user). Gọi khi đổi / đặt lại mật khẩu.
   *
   * @param user id tài khoản
   */
  public void invalidateAll(int user) {
    // Erasing HMAC makes an OTP single-use and revokes all earlier challenges.
    users.clearCode(user);
  }

  /**
   * Lưu mã mới (thay mã cũ, đặt lại số lần sai) và ghi audit_log OTP_SENT.
   *
   * @param user    id tài khoản
   * @param purpose mục đích, vd RESET_EMAIL (ghi vào audit_log)
   * @param token   token của lần gửi
   * @param hash    HMAC của mã
   * @param expires hết hạn lúc nào (giờ UTC)
   * @return token (dùng làm codeId trong OtpChallenge)
   */
  public String create(int user, String purpose, String token, String hash, LocalDateTime expires) {
    users.setCode(user, token + ":" + hash, expires);
    system(user, "OTP_SENT", purpose);
    return token;
  }

  /**
   * Ghi 1 lần nhập sai mã. Đủ 5 lần → hủy mã và ghi OTP_LOCK (khóa 15 phút).
   * Chỉ cập nhật nếu mã trong DB vẫn là mã này (đã có mã mới thì bỏ qua).
   *
   * @param code mã vừa nhập sai
   */
  public void wrong(Code code) {
    int next = code.attempts() + 1;
    if (next >= 5) {
      users.lockCodeIf(code.userId(), code.id() + ":%");
      system(code.userId(), "OTP_LOCK", "15 minutes");
    } else {
      users.setAttemptsIf(code.userId(), next, code.id() + ":%");
    }
  }

  /**
   * Nhập đúng: hủy mã để không dùng lại được (mã dùng 1 lần).
   *
   * @param code mã vừa dùng
   */
  public void used(Code code) {
    users.clearCodeIf(code.userId(), code.id() + ":%");
  }

  /**
   * Ghi 1 dòng audit_log về tài khoản do hệ thống ghi (user_id NULL = hệ thống).
   *
   * @param user   id tài khoản bị ảnh hưởng
   * @param action loại sự kiện
   * @param detail ghi chú
   */
  private void system(int user, String action, String detail) {
    logs.save(AuditLogEntity.of(null, action, USER, user, detail));
  }
}
