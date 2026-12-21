package com.thors.security;

import com.thors.module.account.repository.AccountRepository;
import com.thors.module.account.repository.PasswordChangeRequirementRepository;
import jakarta.servlet.*;
import jakarta.servlet.http.*;
import java.io.IOException;
import java.util.Set;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * BỘ LỌC TRẠNG THÁI TÀI KHOẢN: chạy 1 lần cho MỌI request, ngay sau khi Spring đọc phiên từ cookie
 * (gắn trong SecurityConfig.security). Chỉ xử lý request của người đã đăng nhập; chưa đăng nhập thì cho đi tiếp.
 *
 * Hai việc:
 *   1. Phiên còn hiệu lực không? So SessionUser trong phiên với tài khoản trong DB. Tài khoản bị xóa / khóa,
 *      đã đổi mật khẩu hoặc đổi vai trò → hủy phiên; request đi tiếp như người chưa đăng nhập
 *      (API cần đăng nhập sẽ trả 401 ở bước luật đường dẫn).
 *   2. Tài khoản đang bị BẮT ĐỔI MẬT KHẨU (do Admin/Owner tạo hoặc reset) → chặn mọi API bằng
 *      403 PASSWORD_CHANGE_REQUIRED, trừ vài API trong ALLOWED_WHILE_PASSWORD_CHANGE_REQUIRED
 *      và trang shop công khai. Frontend (http.js) nhận mã này → ép sang trang đổi mật khẩu.
 */
public class AccountStateFilter extends OncePerRequestFilter {
  /** API vẫn dùng được khi tài khoản đang bị bắt đổi mật khẩu. */
  private static final Set<String> ALLOWED_WHILE_PASSWORD_CHANGE_REQUIRED =
      Set.of(
          "/api/auth/me",
          "/api/auth/logout",
          "/api/auth/change-password",
          "/api/auth/csrf",
          "/api/auth/capabilities");

  private final AccountRepository users;
  private final PasswordChangeRequirementRepository passwordChanges;

  public AccountStateFilter(AccountRepository users, PasswordChangeRequirementRepository passwordChanges) {
    this.users = users;
    this.passwordChanges = passwordChanges;
  }

  /**
   * Kiểm tra một request (xem 2 việc ở đầu lớp), rồi cho đi tiếp hoặc trả 403 ngay.
   *
   * @param req   request đang tới
   * @param res   response (ghi 403 nếu phải chặn)
   * @param chain các bộ lọc tiếp theo; gọi chain.doFilter để cho request đi tiếp
   */
  @Override
  protected void doFilterInternal(
      HttpServletRequest req, HttpServletResponse res, FilterChain chain)
      throws ServletException, IOException {
    var auth = SecurityContextHolder.getContext().getAuthentication();
    if (auth != null && auth.getPrincipal() instanceof SessionUser p) {
      // Một câu SQL đọc cả tài khoản lẫn cờ bắt đổi mật khẩu (trước đây 2 câu, câu sau còn tự mở transaction riêng).
      var state = users.sessionState(p.userId());
      var a = state.map(AccountRepository.SessionState::account);
      if (a.isEmpty() || !a.get().active() || a.get().authVersion() != p.authVersion()
          || !a.get().passwordHash().equals(p.passwordHash()) || !a.get().role().equals(p.role())) {
        SecurityContextHolder.clearContext();
        var s = req.getSession(false);
        if (s != null) s.invalidate();
      } else if (blockedUntilPasswordChange(req) && passwordChanges.ready() && state.get().mustChangePassword()) {
        res.setStatus(403);
        res.setContentType("application/json;charset=UTF-8");
        res.getWriter()
            .write(
                "{\"code\":\"PASSWORD_CHANGE_REQUIRED\",\"message\":\"Bạn cần đổi mật khẩu trước khi"
                    + " sử dụng hệ thống.\"}");
        return;
      }
    }
    chain.doFilter(req, res);
  }

  /**
   * Request này có bị chặn khi tài khoản đang bị bắt đổi mật khẩu không?
   * Chỉ chặn API (/api/...), trừ danh sách được phép và trang shop công khai; không chặn OAuth2, trang lỗi...
   *
   * @param req request đang tới
   * @return true nếu phải chặn
   */
  private static boolean blockedUntilPasswordChange(HttpServletRequest req) {
    String path = req.getRequestURI().substring(req.getContextPath().length());
    return path.startsWith("/api/")
        && !path.startsWith("/api/shop/")
        && !ALLOWED_WHILE_PASSWORD_CHANGE_REQUIRED.contains(path);
  }
}
