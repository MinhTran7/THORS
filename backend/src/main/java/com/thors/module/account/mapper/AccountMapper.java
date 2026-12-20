package com.thors.module.account.mapper;

import com.thors.module.account.dto.AccountView;
import com.thors.module.account.entity.Account;

/**
 * ĐỔI Account (dữ liệu DB) THÀNH AccountView (dữ liệu gửi frontend).
 * Chỉ gồm các trường được phép lộ ra: KHÔNG bao giờ gửi password_hash.
 */
public final class AccountMapper {
  private AccountMapper() {}

  /**
   * Đổi tài khoản thành dữ liệu gửi frontend (không kèm cờ bắt đổi mật khẩu).
   *
   * @param a tài khoản
   * @return dữ liệu gửi frontend
   */
  public static AccountView view(Account a) {
    return view(a, false);
  }

  /**
   * Đổi tài khoản thành dữ liệu gửi frontend.
   * hasPassword = password_hash không bắt đầu bằng "!" (tài khoản chỉ đăng nhập Google / Facebook không có mật khẩu).
   *
   * @param a                      tài khoản
   * @param passwordChangeRequired tài khoản có đang bị bắt đổi mật khẩu không
   * @return dữ liệu gửi frontend
   */
  public static AccountView view(Account a, boolean passwordChangeRequired) {
    return new AccountView(
            a.id(),
            a.role(),
            a.fullName(),
            a.email(),
            a.phone(),
            a.status(),
            a.emailVerifiedAt() != null,
            false, // SMS verification is no longer supported; preserve API shape.
            a.googleSubject() != null,
            !a.passwordHash().startsWith("!"),
            a.avatarUrl(),
            passwordChangeRequired);
  }
}