package com.thors.module.auth.service;

import com.thors.common.*;
import com.thors.module.account.entity.Account;
import com.thors.module.account.repository.AccountRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * NGHIỆP VỤ ĐĂNG NHẬP / LIÊN KẾT GOOGLE (gọi từ GoogleLoginHandler sau khi Google xác thực xong).
 * Google luôn trả email đã xác minh, nên được tin dùng để tìm / tạo tài khoản mà không cần OTP.
 */
@Service
public class GoogleAccountService {
  private final AccountRepository users;

  public GoogleAccountService(AccountRepository users) {
    this.users = users;
  }

  /**
   * TÌM / LIÊN KẾT / TẠO tài khoản từ thông tin Google. Thứ tự:
   *   1. Đang liên kết từ hồ sơ (linkUser): email Google phải trùng email tài khoản → gắn Google vào.
   *   2. Google này đã liên kết tài khoản → trả tài khoản đó (nếu đang hoạt động).
   *   3. Email đã có tài khoản THORS → tự gắn Google vào và kích hoạt nếu đang chờ xác minh.
   *   4. Chưa có gì → tạo tài khoản CUSTOMER mới, password_hash "!GOOGLE_ONLY" (chỉ đăng nhập bằng Google).
   * Khóa bảng định danh để hai lần đăng nhập cùng lúc không tạo trùng tài khoản.
   *
   * @param subject     id Google của người dùng
   * @param email       email Google
   * @param name        họ tên trên Google
   * @param verified    Google đã xác minh email chưa (phải true)
   * @param linkUser    id tài khoản đang liên kết từ hồ sơ; null nếu là đăng nhập
   * @param linkVersion authVersion của tài khoản lúc bấm liên kết
   * @return tài khoản để tạo phiên đăng nhập
   * @throws ApiException 400 GOOGLE_EMAIL; 401 LINK_EXPIRED; 403 ACCOUNT_BLOCKED;
   *                      409 GOOGLE_EMAIL_MISMATCH / GOOGLE_IN_USE / GOOGLE_ALREADY_LINKED
   */
  @Transactional
  public Account resolve(
          String subject,
          String email,
          String name,
          boolean verified,
          Integer linkUser,
          Long linkVersion) {
    if (!verified || subject == null || subject.isBlank() || subject.length() > 255)
      throw new ApiException(400, "GOOGLE_EMAIL", "Google chưa xác minh email.");
    users.lockIdentityRegistry();
    var linked = users.byGoogle(subject);
    if (linkUser != null) {
      var actor = users.lock(linkUser);
      if (!actor.active() || linkVersion == null || actor.authVersion() != linkVersion)
        throw new ApiException(401, "LINK_EXPIRED", "Phiên liên kết đã hết hiệu lực.");
      if (actor.email() == null || !ContactNormalizer.email(actor.email()).equals(ContactNormalizer.email(email)))
        throw new ApiException(
                409,
                "GOOGLE_EMAIL_MISMATCH",
                "Hãy chọn tài khoản Google có cùng email với tài khoản THORS.");
      if (linked.isPresent() && linked.get().id() != actor.id())
        throw new ApiException(409, "GOOGLE_IN_USE", "Google đã liên kết với tài khoản khác.");
      if (actor.googleSubject() != null && !actor.googleSubject().equals(users.googleKey(subject)))
        throw new ApiException(409, "GOOGLE_ALREADY_LINKED", "Tài khoản đã liên kết Google khác.");
      users.linkGoogle(actor.id(), subject);
      users.verify(actor.id(), "EMAIL", false);
      return users.byId(actor.id()).orElseThrow();
    }
    if (linked.isPresent()) {
      var a = linked.get();
      if (!a.active())
        throw new ApiException(403, "ACCOUNT_BLOCKED", "Tài khoản chưa kích hoạt hoặc đã bị khóa.");
      return a;
    }
    String normalized = ContactNormalizer.email(email);
    var existing = users.byIdentifier(normalized);
    if (existing.isPresent()) {
      // Email đã có tài khoản THORS (vd đăng ký bằng email trước đó): Google đã xác minh email này thuộc về
      // người đang đăng nhập → tự liên kết Google vào tài khoản đó và đăng nhập luôn, không bắt liên kết thủ công.
      // Áp dụng cho mọi vai trò, kể cả Admin: ai giữ được email này vốn đã đặt lại mật khẩu được bằng OTP email.
      var a = users.lock(existing.get().id());
      if (!a.active() && !a.pending())
        throw new ApiException(403, "ACCOUNT_BLOCKED", "Tài khoản chưa kích hoạt hoặc đã bị khóa.");
      if (a.googleSubject() != null && !a.googleSubject().equals(users.googleKey(subject)))
        throw new ApiException(409, "GOOGLE_ALREADY_LINKED", "Tài khoản đã liên kết Google khác.");
      users.linkGoogle(a.id(), subject);
      // Tài khoản cũ còn chờ xác minh email: Google đã xác minh → kích hoạt luôn
      users.verify(a.id(), "EMAIL", a.pending());
      return users.byId(a.id()).orElseThrow();
    }
    return users.create(
            "CUSTOMER",
            ContactNormalizer.name(name == null || name.isBlank() ? normalized : name),
            "!GOOGLE_ONLY",
            normalized,
            null,
            "ACTIVE",
            null,
            subject,
            true);
  }
}
