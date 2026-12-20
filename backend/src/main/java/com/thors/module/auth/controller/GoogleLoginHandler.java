package com.thors.module.auth.controller;

import com.thors.config.PublicUrls;
import com.thors.config.Settings;
import com.thors.module.auth.service.*;
import com.thors.security.*;
import jakarta.servlet.http.*;
import java.io.IOException;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.security.web.authentication.AuthenticationSuccessHandler;
import org.springframework.stereotype.Component;

/**
 * CHẠY KHI GOOGLE XÁC THỰC XONG (Spring gọi, khai báo trong security/SecurityConfig: oauth2Login successHandler).
 * Khác Facebook: Google luôn trả email ĐÃ XÁC MINH, nên không cần bước nhập OTP.
 * GoogleAccountService.resolve tìm / liên kết / tạo tài khoản → tạo phiên → về /auth/google/callback
 * (frontend GoogleCallback gọi /api/auth/me rồi chuyển trang). Lỗi → hủy phiên, về /login?error=<mã lỗi>.
 */
@Component
public class GoogleLoginHandler implements AuthenticationSuccessHandler {
  private final GoogleAccountService google;
  private final SessionAccess sessions;
  private final Settings settings;
  private final PublicUrls publicUrls;

  public GoogleLoginHandler(
      GoogleAccountService google, SessionAccess sessions, Settings settings, PublicUrls publicUrls) {
    this.google = google;
    this.sessions = sessions;
    this.settings = settings;
    this.publicUrls = publicUrls;
  }

  /**
   * Xử lý kết quả Google trả về. Nếu đang liên kết từ hồ sơ (GOOGLE_LINK_USER, đặt bởi
   * AuthController.link) thì gắn Google vào đúng tài khoản đó; quá 10 phút thì coi như hết hạn.
   *
   * @param req            request hiện tại
   * @param res            response (để chuyển hướng về frontend)
   * @param authentication kết quả xác thực của Google (id Google, email, họ tên, email đã xác minh chưa)
   * @throws IOException nếu không chuyển hướng được
   */
  @Override
  public void onAuthenticationSuccess(
      HttpServletRequest req, HttpServletResponse res, Authentication authentication)
      throws IOException {
    var session = req.getSession();
    var link = (SessionUser) session.getAttribute("GOOGLE_LINK_USER");
    var linkAt = (Long) session.getAttribute("GOOGLE_LINK_AT");
    session.removeAttribute("GOOGLE_LINK_USER");
    session.removeAttribute("GOOGLE_LINK_AT");
    try {
      if (link != null && (linkAt == null || System.currentTimeMillis() - linkAt > 600000))
        throw new IllegalArgumentException();
      var oidc = (OidcUser) authentication.getPrincipal();
      var a =
          google.resolve(
              oidc.getSubject(),
              oidc.getEmail(),
              oidc.getFullName(),
              Boolean.TRUE.equals(oidc.getEmailVerified()),
              link == null ? null : link.userId(),
              link == null ? null : link.authVersion());
      sessions.login(a, req, res);
      res.sendRedirect(publicUrls.baseFor(req, settings.frontendUrl()) + "/auth/google/callback");
    } catch (Exception e) {
      sessions.clear(req, res);
      String code = e instanceof com.thors.common.ApiException x ? x.code : "GOOGLE_FAILED";
      res.sendRedirect(
          publicUrls.baseFor(req, settings.frontendUrl()) + "/login?error=" + code.toLowerCase(java.util.Locale.ROOT));
    }
  }
}
