package com.thors.module.account.repository;

import com.thors.common.StandaloneJpa;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * Tài khoản phải đổi mật khẩu ở lần đăng nhập tới: cột user.must_change_password (SQL_v4, thay bảng
 * user_password_change_required cũ). Ghi/đọc qua JPA ({@link UserJpaRepository}).
 */
@Repository
public class PasswordChangeRequirementRepository {
  private final UserJpaRepository users;

  /**
   * Tạo repository trong Spring.
   *
   * @param jpa nơi lấy JPA repository của bảng user
   */
  @Autowired
  public PasswordChangeRequirementRepository(AccountJpa jpa) {
    this.users = jpa == null ? null : jpa.users();
  }

  /** Tạo tay ngoài Spring (test): tự dựng JPA trên cùng DataSource. */
  public PasswordChangeRequirementRepository(JdbcTemplate db) {
    this(StandaloneJpa.bean(db.getDataSource(), AccountJpa.class));
  }

  /** SQL_v4 luôn có cột must_change_password nên tính năng luôn bật (giữ hàm cho nơi gọi cũ). */
  public boolean ready() {
    return true;
  }

  /** Đánh dấu tài khoản phải đổi mật khẩu. */
  public void require(int userId) {
    if (!ready()) return;
    users.setMustChangePassword(userId, 1);
  }

  /**
   * Tài khoản có đang bị bắt đổi mật khẩu không.
   *
   * @param userId id tài khoản
   * @return true nếu phải đổi mật khẩu trước khi dùng hệ thống
   */
  public boolean required(int userId) {
    if (!ready()) return false;
    return users.countMustChangePassword(userId) > 0;
  }

  /**
   * Bỏ đánh dấu bắt đổi mật khẩu (sau khi người dùng đã đổi).
   *
   * @param userId id tài khoản
   */
  public void clear(int userId) {
    if (!ready()) return;
    users.setMustChangePassword(userId, 0);
  }
}
