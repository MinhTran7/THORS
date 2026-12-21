package com.thors.module.account.repository;

import com.thors.module.account.entity.UserEntity;
import jakarta.persistence.LockModeType;
import java.time.LocalDateTime;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Ghi bảng {@code user} qua JPA. Mỗi lệnh UPDATE chạy ngay (một lượt gửi tới DB) rồi xóa bộ nhớ đệm của
 * EntityManager, để lần đọc sau trong cùng transaction thấy giá trị mới. Gắn @Transactional để gọi được cả
 * khi bên ngoài chưa mở transaction (khi đã có thì chạy chung).
 */
@Transactional
public interface UserJpaRepository extends JpaRepository<UserEntity, Integer> {

  /** Đọc và khóa dòng user (SELECT ... FOR UPDATE) tới hết transaction. */
  @Lock(LockModeType.PESSIMISTIC_WRITE)
  @Query("select u from UserEntity u where u.userId = :id")
  Optional<UserEntity> lockById(@Param("id") int id);

  // ===== Mã OTP =====

  /** Lưu mã OTP mới (token:HMAC) và hạn dùng, đặt lại số lần sai về 0. */
  @Modifying(flushAutomatically = true, clearAutomatically = true)
  @Query("update UserEntity u set u.verificationCodeHash = :hash, u.verificationExpiresAt = :expires,"
      + " u.verificationAttemptCount = 0 where u.userId = :id")
  int setCode(@Param("id") int id, @Param("hash") String hash, @Param("expires") LocalDateTime expires);

  /** Xóa mã đang có (dùng một lần / thu hồi mọi mã cũ). */
  @Modifying(flushAutomatically = true, clearAutomatically = true)
  @Query("update UserEntity u set u.verificationCodeHash = null, u.verificationExpiresAt = null,"
      + " u.verificationAttemptCount = 0 where u.userId = :id")
  int clearCode(@Param("id") int id);

  /** Như {@link #clearCode} nhưng chỉ khi mã hiện tại vẫn là lần gửi {@code like} (token + ":%"). */
  @Modifying(flushAutomatically = true, clearAutomatically = true)
  @Query("update UserEntity u set u.verificationCodeHash = null, u.verificationExpiresAt = null,"
      + " u.verificationAttemptCount = 0 where u.userId = :id and u.verificationCodeHash like :like")
  int clearCodeIf(@Param("id") int id, @Param("like") String like);

  /** Ghi số lần nhập sai, chỉ khi mã hiện tại vẫn là lần gửi {@code like} (token + ":%"). */
  @Modifying(flushAutomatically = true, clearAutomatically = true)
  @Query("update UserEntity u set u.verificationAttemptCount = :attempts"
      + " where u.userId = :id and u.verificationCodeHash like :like")
  int setAttemptsIf(@Param("id") int id, @Param("attempts") int attempts, @Param("like") String like);

  /** Nhập sai lần thứ 5: hủy mã và ghi số lần sai = 5. */
  @Modifying(flushAutomatically = true, clearAutomatically = true)
  @Query("update UserEntity u set u.verificationAttemptCount = 5, u.verificationCodeHash = null,"
      + " u.verificationExpiresAt = null where u.userId = :id and u.verificationCodeHash like :like")
  int lockCodeIf(@Param("id") int id, @Param("like") String like);

  // ===== Tài khoản =====

  /** Đã xác minh email; giờ xác minh lấy theo đồng hồ DB như trước. */
  @Modifying(flushAutomatically = true, clearAutomatically = true)
  @Query(value = "UPDATE `user` SET email_verified_at=CURRENT_TIMESTAMP WHERE user_id=:id", nativeQuery = true)
  int verifyEmail(@Param("id") int id);

  /** Đánh dấu email đã xác minh và chuyển tài khoản sang ACTIVE. */
  @Modifying(flushAutomatically = true, clearAutomatically = true)
  @Query(value = "UPDATE `user` SET email_verified_at=CURRENT_TIMESTAMP,account_status='ACTIVE' WHERE user_id=:id",
      nativeQuery = true)
  int verifyEmailAndActivate(@Param("id") int id);

  /** Ghi mật khẩu mới (đã mã hóa). */
  @Modifying(flushAutomatically = true, clearAutomatically = true)
  @Query("update UserEntity u set u.passwordHash = :hash where u.userId = :id")
  int setPassword(@Param("id") int id, @Param("hash") String hash);

  /** Ghi mật khẩu mới và chuyển tài khoản về PENDING_VERIFICATION. */
  @Modifying(flushAutomatically = true, clearAutomatically = true)
  @Query("update UserEntity u set u.passwordHash = :hash, u.accountStatus = 'PENDING_VERIFICATION'"
      + " where u.userId = :id")
  int setPasswordPending(@Param("id") int id, @Param("hash") String hash);

  /** Đổi trạng thái tài khoản. */
  @Modifying(flushAutomatically = true, clearAutomatically = true)
  @Query("update UserEntity u set u.accountStatus = :status where u.userId = :id")
  int setStatus(@Param("id") int id, @Param("status") String status);

  /** Đổi số điện thoại. */
  @Modifying(flushAutomatically = true, clearAutomatically = true)
  @Query("update UserEntity u set u.phone = :phone where u.userId = :id")
  int setPhone(@Param("id") int id, @Param("phone") String phone);

  @Modifying(flushAutomatically = true, clearAutomatically = true)
  /** Họ tên + số điện thoại (SQL_v4.1 bỏ cột user.address). */
  @Query("update UserEntity u set u.fullName = :name, u.phone = :phone where u.userId = :id")
  int setProfile(@Param("id") int id, @Param("name") String name, @Param("phone") String phone);

  /** Đổi đường dẫn ảnh đại diện (null = gỡ). */
  @Modifying(flushAutomatically = true, clearAutomatically = true)
  @Query("update UserEntity u set u.avatarUrl = :url where u.userId = :id")
  int setAvatar(@Param("id") int id, @Param("url") String url);

  /** Đổi họ tên. */
  @Modifying(flushAutomatically = true, clearAutomatically = true)
  @Query("update UserEntity u set u.fullName = :name where u.userId = :id")
  int setName(@Param("id") int id, @Param("name") String name);

  /** Cờ phải đổi mật khẩu ở lần đăng nhập tới (thay bảng user_password_change_required). */
  @Modifying(flushAutomatically = true, clearAutomatically = true)
  @Query("update UserEntity u set u.mustChangePassword = :required where u.userId = :id")
  int setMustChangePassword(@Param("id") int id, @Param("required") int required);

  /**
   * Đếm 1 nếu tài khoản đang bị bắt đổi mật khẩu, 0 nếu không. Chỉ đọc nên không tự mở transaction
   * (chạy chung nếu đã có): gọi ở mọi lần đăng nhập / tải trang, mỗi transaction riêng tốn thêm 3 lượt tới DB cloud.
   */
  @Transactional(propagation = Propagation.SUPPORTS)
  @Query("select count(u) from UserEntity u where u.userId = :id and u.mustChangePassword = 1")
  long countMustChangePassword(@Param("id") int id);

  /** Số tài khoản có vai trò này. */
  long countByRole(String role);
}
