package com.thors.config;

import com.thors.common.ContactNormalizer;
import com.thors.module.account.repository.AccountRepository;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

@Component
public class StartupChecks implements ApplicationRunner {
  private final Settings settings;
  private final AccountRepository users;
  private final PasswordEncoder passwords;
  private final TransactionTemplate tx;
  private final JdbcTemplate db;

  public StartupChecks(
          Settings settings,
          AccountRepository users,
          PasswordEncoder passwords,
          TransactionTemplate tx,
          JdbcTemplate db) {
    this.settings = settings;
    this.users = users;
    this.passwords = passwords;
    this.tx = tx;
    this.db = db;
  }

  @Override
  public void run(ApplicationArguments args) {
    if (settings.google().enabled()
            && (settings.google().clientId().isBlank()
            || settings.google().clientSecret().isBlank())) {
      throw new IllegalStateException(
              "Set Google OAuth credentials before enabling Google login.");
    }

    try {
      db.queryForList(
              "SELECT user_id,role,full_name,password_hash,email,phone,account_status,must_change_password,"
                      + "email_verified_at,verification_code_hash,verification_expires_at,verification_attempt_count"
                      + " FROM `user` WHERE 1=0");

      db.queryForList(
              "SELECT log_id,user_id,action_type,entity_affected,entity_id,"
                      + "old_value,new_value,performed_at"
                      + " FROM audit_log WHERE 1=0");
    } catch (org.springframework.dao.DataAccessException e) {
      throw new IllegalStateException(
              "Không đọc được schema THORS v4 (30 bảng). "
                      + "Kiểm tra kết nối và dùng đúng database hiện tại; "
                      + "backend không tự sửa hoặc tạo bảng.",
              e);
    }

    if (settings.bootstrap().enabled()) {
      tx.executeWithoutResult(
              s -> {
                // Khóa danh tính đã xếp hàng việc tạo tài khoản, nên hai server khởi động cùng lúc không tạo hai Admin
                users.lockIdentityRegistry();

                if (users.countAdmin() == 0) {
                  var b = settings.bootstrap();

                  ContactNormalizer.password(b.password());

                  users.create(
                          "ADMIN",
                          ContactNormalizer.name(b.name()),
                          passwords.encode(b.password()),
                          ContactNormalizer.email(b.email()),
                          ContactNormalizer.phoneInput(b.phone()),
                          "PENDING_VERIFICATION",
                          null,
                          null,
                          false);
                }
              });
    }
  }
}