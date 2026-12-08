package com.thors.module.account.repository;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** Tài khoản phải đổi mật khẩu ở lần đăng nhập tới (cột user.must_change_password, 0/1). */
@Repository
public class PasswordChangeRequirementRepository {
  private final JdbcTemplate db;

  public PasswordChangeRequirementRepository(JdbcTemplate db) {
    this.db = db;
  }

  /** Đánh dấu tài khoản phải đổi mật khẩu. */
  public void require(int userId) {
    db.update("UPDATE `user` SET must_change_password=1 WHERE user_id=?", userId);
  }

  public boolean required(int userId) {
    Integer n = db.queryForObject(
            "SELECT COUNT(*) FROM `user` WHERE user_id=? AND must_change_password=1", Integer.class, userId);
    return n != null && n > 0;
  }

  public void clear(int userId) {
    db.update("UPDATE `user` SET must_change_password=0 WHERE user_id=?", userId);
  }
}
