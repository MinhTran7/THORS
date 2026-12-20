package com.thors.security;

import com.thors.module.account.entity.Account;
import java.io.Serializable;

/**
 * "THẺ" CẤT TRONG PHIÊN ĐĂNG NHẬP: chụp lại vài thông tin của tài khoản tại lúc đăng nhập.
 * Mỗi request, AccountStateFilter và SessionAccess.current() so thẻ này với tài khoản trong DB;
 * khác nhau (bị khóa, đổi mật khẩu, đổi vai trò) là phiên hết hiệu lực → đăng xuất trên mọi thiết bị.
 * Serializable: để lưu được vào phiên (session).
 *
 * @param userId       id tài khoản (bảng user)
 * @param authVersion  phiên bản đăng nhập = id dòng audit_log PASSWORD_INVALIDATE / STATUS_INVALIDATE gần nhất
 *                     (AccountRepository, cột session_revision); đổi mật khẩu / khóa tài khoản ghi dòng mới
 *                     → số này tăng → phiên cũ hết hiệu lực
 * @param passwordHash mật khẩu đã mã hóa lúc đăng nhập (không phải mật khẩu thật)
 * @param role         vai trò lúc đăng nhập: CUSTOMER, OWNER, FAMILY_MEMBER, ADMIN...
 */
public record SessionUser(int userId, long authVersion, String passwordHash, String role) implements Serializable {
  /**
   * Tạo thẻ từ tài khoản vừa đăng nhập (gọi trong SessionAccess.login).
   *
   * @param a tài khoản vừa đăng nhập
   * @return thẻ để cất vào phiên
   */
  public static SessionUser from(Account a) {
    return new SessionUser(a.id(), a.authVersion(), a.passwordHash(), a.role());
  }
}
