package com.thors.module.auth.controller;

import com.thors.common.*;
import com.thors.config.Settings;
import com.thors.integration.otp.OtpSender;
import com.thors.module.account.mapper.AccountMapper;
import com.thors.module.account.repository.AccountRepository;
import com.thors.module.account.repository.PasswordChangeRequirementRepository;
import com.thors.module.auth.dto.AuthRequests.*;
import com.thors.module.auth.entity.OtpChallenge;
import com.thors.module.auth.entity.PendingRegistration;
import com.thors.module.auth.repository.OtpRepository;
import com.thors.module.auth.service.*;
import com.thors.security.*;
import jakarta.servlet.http.*;
import jakarta.validation.Valid;
import java.io.Serializable;
import java.util.*;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.*;

/**
 * CỬA VÀO CỦA CHỨC NĂNG XÁC THỰC: nhận mọi request /api/auth/** từ frontend (features/auth/...).
 * Controller chỉ nhận dữ liệu, gọi service, cất / đọc dữ liệu tạm trong phiên (session) và trả JSON.
 * Kiểm tra mật khẩu, tạo tài khoản, đổi mật khẩu nằm ở AuthService; tạo / kiểm tra mã OTP ở OtpService.
 *
 * Các nhóm API:
 *   - Thông tin chung : GET /csrf, GET /capabilities, GET /me
 *   - Đăng nhập       : POST /login, POST /activation (tài khoản chưa xác minh), POST /logout
 *   - Đăng ký         : POST /register → POST /otp/verify (đúng mã mới tạo tài khoản)
 *   - Quên mật khẩu   : POST /forgot-password → POST /otp/verify → POST /reset-password
 *   - Mã OTP          : GET /otp/context, POST /otp/resend, POST /otp/verify (dùng chung cho các luồng trên)
 *   - Khi đã đăng nhập: POST /change-password, POST /verify-contact, POST /google/link
 *
 * Dữ liệu tạm cất trong phiên (session attribute):
 *   - PENDING_REGISTRATION : thông tin đăng ký đang chờ nhập OTP (chưa ghi DB)
 *   - OTP_CHALLENGE        : yêu cầu OTP đang chờ nhập (của luồng nào, gửi tới đâu)
 *   - RESET_TRACK          : đếm lần sai / khóa / lần gửi của luồng quên mật khẩu
 *   - RESET_GRANT          : "giấy phép" đặt lại mật khẩu sau khi nhập đúng OTP (hết hạn sau 10 phút)
 *
 * Quyền gọi: các API đăng nhập / đăng ký / quên mật khẩu / OTP mở cho người chưa đăng nhập
 * (permitAll trong security/SecurityConfig); còn lại phải đăng nhập.
 */
@RestController
@RequestMapping("/api/auth")
public class AuthController {
  private final AuthService auth;
  private final OtpService otp;
  private final AccountRepository users;
  private final SessionAccess sessions;
  private final OtpSender sender;
  private final Settings settings;
  private final PasswordChangeRequirementRepository passwordChanges;
  private final OtpRepository codes;

  public AuthController(
          AuthService auth,
          OtpService otp,
          AccountRepository users,
          SessionAccess sessions,
          OtpSender sender,
          Settings settings,
          PasswordChangeRequirementRepository passwordChanges,
          OtpRepository codes) {
    this.codes = codes;
    this.auth = auth;
    this.otp = otp;
    this.users = users;
    this.sessions = sessions;
    this.sender = sender;
    this.settings = settings;
    this.passwordChanges = passwordChanges;
  }

  /**
   * "GIẤY PHÉP" ĐẶT LẠI MẬT KHẨU, cất trong phiên sau khi nhập đúng OTP quên mật khẩu.
   * POST /reset-password chỉ chạy khi có giấy phép này và chưa hết hạn.
   *
   * @param user    id tài khoản được đặt lại mật khẩu
   * @param version authVersion lúc cấp phép; mật khẩu đổi sau đó thì giấy phép mất hiệu lực
   * @param expires hết hạn lúc nào (mili giây)
   */
  record ResetGrant(int user, long version, long expires) implements Serializable {}

  /**
   * GET /api/auth/csrf — trả CSRF token cho frontend.
   * Frontend (http.js refreshCsrf) gọi trước request POST/PUT/DELETE đầu tiên rồi gắn token vào header.
   *
   * @param token token Spring tạo sẵn cho phiên hiện tại
   * @return { token, headerName }: giá trị token và tên header phải gửi kèm
   */
  @GetMapping("/csrf")
  Object csrf(CsrfToken token) {
    return Map.of("token", token.getToken(), "headerName", token.getHeaderName());
  }

  /**
   * GET /api/auth/capabilities — hệ thống đang bật những cách đăng nhập / gửi mã nào.
   * Frontend (ChannelPicker.useCapabilities) dùng để khóa nút Google / Facebook nếu chưa cấu hình.
   *
   * @return { email, sms (luôn false), google, facebook, otpSeconds, resendSeconds }
   */
  @GetMapping("/capabilities")
  Object capabilities() {
    return Map.of(
            "email",
            sender.available("EMAIL"),
            "sms",
            false, // Phone is contact-only; SMS authentication is disabled.
            "google",
            settings.google().enabled(),
            "facebook",
            settings.facebook() != null && settings.facebook().enabled(),
            "otpSeconds",
            settings.auth().otpSeconds(),
            "resendSeconds",
            settings.auth().resendSeconds());
  }

  /**
   * GET /api/auth/me — "phiên hiện tại là ai?".
   * Frontend gọi khi mở app / F5 (AuthProvider) và sau khi đăng nhập Google / Facebook (GoogleCallback).
   *
   * @return thông tin tài khoản đang đăng nhập (không có mật khẩu) kèm cờ passwordChangeRequired
   * @throws ApiException 401 nếu chưa đăng nhập hoặc phiên hết hiệu lực (SessionAccess.current)
   */
  @GetMapping("/me")
  Object me() {
    var a = sessions.current();
    return AccountMapper.view(a, passwordChanges.required(a.id()));
  }

  /**
   * POST /api/auth/register — ĐĂNG KÝ bước 1 (frontend: RegisterPage).
   * Kiểm tra dữ liệu, gửi OTP tới email, cất thông tin đăng ký trong phiên. CHƯA tạo tài khoản;
   * frontend chuyển sang trang nhập mã (VerifyPage), nhập đúng ở POST /otp/verify mới tạo.
   *
   * @param r   { fullName, identifier (email), password, confirmPassword }
   * @param req request hiện tại (để cất dữ liệu vào phiên)
   * @return thông tin trang nhập mã (xem challenge())
   * @throws ApiException 400 dữ liệu sai, 409 EMAIL_IN_USE email đã có tài khoản, 503 chưa cấu hình gửi email
   */
  @PostMapping("/register")
  Object register(@Valid @RequestBody Register r, HttpServletRequest req) { // @Valid kiểm tra các ô không trống.
    // Chưa ghi DB: giữ thông tin đăng ký trong session, gửi OTP. Nhập đúng OTP (otp/verify) mới tạo tài khoản.
    var p = auth.startRegistration(r); //tức là sang Service
    var c = otp.issueRegistration(p);
    req.getSession().removeAttribute("RESET_GRANT");
    req.getSession().setAttribute("PENDING_REGISTRATION", p);
    req.getSession().setAttribute("OTP_CHALLENGE", c);
    return challenge(c, req);
  }

  /**
   * Lấy thông tin đăng ký đang chờ OTP trong phiên.
   *
   * @param req request hiện tại
   * @return thông tin đăng ký (họ tên, email, mật khẩu đã mã hóa, trạng thái OTP)
   * @throws ApiException 400 OTP_CONTEXT nếu phiên không còn (hết hạn, đã đăng ký xong, mở tab mới...)
   */
  private PendingRegistration pendingRegistration(HttpServletRequest req) {
    var p = (PendingRegistration) req.getSession().getAttribute("PENDING_REGISTRATION");
    if (p == null)
      throw new ApiException(400, "OTP_CONTEXT", "Yêu cầu OTP không còn hiệu lực. Vui lòng bắt đầu lại.");
    return p;
  }

  /**
   * POST /api/auth/login — đăng nhập bằng email + mật khẩu (frontend: LoginPage.jsx → http.js).
   * 1. @Valid kiểm tra record Login (không trống), sai → 400.
   * 2. AuthService.authenticate kiểm tra email, mật khẩu, khóa 15 phút, trạng thái tài khoản.
   *    Lỗi → ném ApiException (401 / 403 / 429), ApiErrors đổi thành JSON trả về.
   * 3. Tài khoản chưa xác minh email → trả verificationRequired = true, KHÔNG tạo phiên.
   * 4. Ngược lại → SessionAccess.login tạo phiên (cookie JSESSIONID) và trả thông tin tài khoản.
   *
   * @param r   { identifier (email), password }
   * @param req request hiện tại (để tạo phiên)
   * @param res response hiện tại (để gửi cookie phiên)
   * @return chưa xác minh: { verificationRequired: true, identifier, channel, deliveryAvailable };
   *         thành công: { verificationRequired: false, passwordChangeRequired, account }
   */
  @PostMapping("/login")
  Object login(@Valid @RequestBody Login r, HttpServletRequest req, HttpServletResponse res) {
    var a = auth.authenticate(r.identifier(), r.password());
    // Tài khoản PENDING_VERIFICATION: frontend chuyển sang bước gửi mã xác minh (POST /api/auth/activation)
    if (a.pending())
      return Map.of(
              "verificationRequired",
              true,
              "identifier",
              r.identifier().trim(),
              "channel", "EMAIL",
              "deliveryAvailable", sender.available("EMAIL"));
    // Tài khoản đang hoạt động: tạo phiên đăng nhập, ghi audit LOGIN
    sessions.login(a, req, res);
    boolean mustChange = passwordChanges.required(a.id());
    // AccountMapper.view: chỉ lấy các trường được phép gửi ra ngoài (không gửi password_hash)
    return Map.of(
            "verificationRequired", false,
            "passwordChangeRequired", mustChange,
            "account", AccountMapper.view(a, mustChange));
  }

  /**
   * POST /api/auth/activation — gửi mã xác minh cho tài khoản CHƯA XÁC MINH email.
   * Gọi khi đăng nhập trả verificationRequired = true và người dùng bấm "Gửi mã xác minh" (LoginPage).
   * Kiểm tra lại email + mật khẩu (để người lạ không gửi mã vào email người khác), rồi gửi OTP.
   *
   * @param r   { identifier (email), password } — giống lúc đăng nhập
   * @param req request hiện tại (để cất OTP_CHALLENGE)
   * @return thông tin trang nhập mã (xem challenge())
   * @throws ApiException 400 ALREADY_ACTIVE nếu tài khoản đã xác minh; các lỗi đăng nhập của authenticate()
   */
  @PostMapping("/activation")
  Object activation(@Valid @RequestBody Activation r, HttpServletRequest req) {
    // Email sai định dạng → báo lỗi ngay, không gửi OTP kích hoạt
    ContactNormalizer.newEmail(r.identifier());
    var a = auth.authenticate(r.identifier(), r.password());
    if (!a.pending())
      throw new ApiException(400, "ALREADY_ACTIVE", "Tài khoản không cần kích hoạt.");
    var c = otp.issue(a.id(), "ACTIVATE", "EMAIL", false);
    req.getSession().setAttribute("OTP_CHALLENGE", c);
    return challenge(c, req);
  }

  /**
   * POST /api/auth/forgot-password — QUÊN MẬT KHẨU bước 1 (frontend: ForgotPage).
   * Gửi OTP tới email nếu tài khoản tồn tại, đang hoạt động, đã xác minh email và không phải Admin.
   * Để KHÔNG LỘ email nào có tài khoản: luôn trả cùng một câu và luôn đưa sang trang nhập mã
   * (email không đủ điều kiện thì cất một yêu cầu OTP giả, nhập mã nào cũng sai).
   *
   * @param r   { identifier (email) }
   * @param req request hiện tại (để cất OTP_CHALLENGE, RESET_TRACK)
   * @return { message } — câu chung, không cho biết email có tài khoản hay không
   * @throws ApiException 400 nếu email sai định dạng
   */
  @PostMapping("/forgot-password")
  Object forgot(@Valid @RequestBody Forgot r, HttpServletRequest req) {
    String channel = "EMAIL";
    // Email sai định dạng → báo lỗi ngay, không tạo bước OTP
    String email = ContactNormalizer.newEmail(r.identifier());
    req.getSession().removeAttribute("RESET_GRANT");
    req.getSession().removeAttribute("OTP_CHALLENGE");
    // A placeholder gives missing/ineligible accounts the same public OTP page.
    req.getSession().setAttribute("OTP_CHALLENGE",
            new OtpChallenge(UUID.randomUUID().toString(), 0, "RESET_" + channel, channel, "", 0, "RESET"));
    // Bắt đầu đếm mới: 0 lần sai, không khóa, vừa gửi lúc này
    req.getSession().setAttribute("RESET_TRACK", new long[] {0, 0, System.currentTimeMillis()});
    try {
      var a = users.byIdentifier(email);
      if (a.isPresent()
              && a.get().active()
              && !"ADMIN".equals(a.get().role())
              && a.get().verified(channel)) {
        var c = otp.issue(a.get().id(), "RESET", channel, true);
        req.getSession().setAttribute("OTP_CHALLENGE", c);
      }
    } catch (ApiException e) {
      if (!Set.of("OTP_LOCKED", "OTP_COOLDOWN", "OTP_LIMIT", "DELIVERY_NOT_CONFIGURED",
              "DELIVERY_FAILED", "IDENTIFIER_AMBIGUOUS", "CONTACT_UNVERIFIED", "ACCOUNT_BLOCKED").contains(e.code)) throw e;
      // Do not disclose account existence through a rate-limit or delivery error.
    }
    return Map.of(
            "message",
            "Nếu tài khoản có kênh đã xác minh phù hợp, hệ thống sẽ gửi OTP. Admin cần liên hệ quản trị"
                    + " nội bộ.");
  }

  /**
   * GET /api/auth/otp/context — trạng thái trang nhập mã hiện tại (VerifyPage gọi khi mở / F5).
   * KHÔNG gửi mã mới, chỉ đọc lại: luồng nào, gửi tới đâu, còn mấy lần nhập, bao lâu nữa được gửi lại.
   *
   * @param req request hiện tại
   * @return thông tin trang nhập mã (xem challenge())
   * @throws ApiException 400 OTP_CONTEXT nếu không có yêu cầu OTP nào đang chờ
   */
  @GetMapping("/otp/context")
  Object context(HttpServletRequest req) {
    var c = getChallenge(req);
    return challenge(c, req);
  }

  /**
   * POST /api/auth/otp/resend — GỬI LẠI MÃ OTP (nút "Gửi lại mã" ở VerifyPage). Mã cũ bị thay bằng mã mới.
   * Xử lý theo luồng:
   *   - Đăng ký      : gửi lại từ thông tin đăng ký trong phiên (chưa có tài khoản).
   *   - Quên mật khẩu: kiểm tra khóa 15 phút / chờ 60 giây trong phiên (giống nhau cho email có / không có
   *                    tài khoản), rồi gửi mã mới nếu là tài khoản thật; lỗi gửi được giấu đi để không lộ email.
   *   - Còn lại (kích hoạt, xác minh email hồ sơ): OtpService tự kiểm tra giới hạn và gửi.
   *
   * @param req request hiện tại
   * @return thông tin trang nhập mã sau khi gửi (xem challenge())
   * @throws ApiException 429 OTP_LOCKED đang khóa, 429 OTP_COOLDOWN chưa đủ 60 giây, 400 OTP_CONTEXT hết phiên
   */
  @PostMapping("/otp/resend")
  Object resend(HttpServletRequest req) {
    var old = getChallenge(req);
    // Đăng ký (chưa có tài khoản trong DB): gửi lại mã từ thông tin trong session
    if ("REGISTER".equals(old.context()) && old.userId() == 0) {
      var p = pendingRegistration(req);
      var c = otp.issueRegistration(p);
      req.getSession().setAttribute("PENDING_REGISTRATION", p);
      req.getSession().setAttribute("OTP_CHALLENGE", c);
      return challenge(c, req);
    }
    if ("RESET".equals(old.context())) {
      // Khóa / chờ 60 giây tính trong session, giống nhau cho email có / không có tài khoản
      long now = System.currentTimeMillis();
      long[] t = resetTrack(req);
      if (t[1] > now)
        throw new ApiException(429, "OTP_LOCKED", "Đã nhập sai OTP 5 lần. Vui lòng đợi hết 15 phút kể từ lần sai thứ 5 rồi gửi mã mới.");
      if (t[2] + settings.auth().resendSeconds() * 1000L > now)
        throw new ApiException(429, "OTP_COOLDOWN", "Vui lòng đợi 60 giây trước khi gửi lại OTP.");
      req.getSession().setAttribute("RESET_TRACK", new long[] {0, 0, now});
      if (old.userId() != 0) {
        try {
          var c = otp.issue(old.userId(), old.context(), old.channel(), true);
          req.getSession().setAttribute("OTP_CHALLENGE", c);
          return challenge(c, req);
        } catch (ApiException e) {
          if (!Set.of("OTP_LOCKED", "OTP_COOLDOWN", "OTP_LIMIT", "DELIVERY_NOT_CONFIGURED",
                  "DELIVERY_FAILED", "CONTACT_UNVERIFIED", "ACCOUNT_BLOCKED", "ACCOUNT_NOT_FOUND").contains(e.code)) throw e;
        }
      }
      return challenge(old, req);
    }
    var c = otp.issue(old.userId(), old.context(), old.channel(), "RESET".equals(old.context()));
    req.getSession().setAttribute("OTP_CHALLENGE", c);
    return challenge(c, req);
  }

  /**
   * POST /api/auth/otp/verify — KIỂM TRA MÃ OTP người dùng nhập (VerifyPage). Kết quả theo luồng:
   *   - Quên mật khẩu: đúng → cấp RESET_GRANT 10 phút, frontend sang trang đặt lại mật khẩu.
   *                    Sai 5 lần → khóa 15 phút (đếm trong phiên, giống nhau cho email có / không có tài khoản).
   *   - Đăng ký      : đúng → LÚC NÀY mới tạo tài khoản trong DB (AuthService.completeRegistration).
   *   - Kích hoạt / xác minh email hồ sơ: đúng → OtpService đánh dấu email đã xác minh.
   *
   * @param r   { code } — mã 6 chữ số
   * @param req request hiện tại
   * @return { context (luồng nào), message }
   * @throws ApiException 400 OTP_INVALID / mã khác từ OtpService nếu sai; 429 OTP_LOCKED nếu sai quá 5 lần
   */
  @PostMapping("/otp/verify")
  Object verify(@Valid @RequestBody Code r, HttpServletRequest req) {
    var c = getChallenge(req);
    // Quên mật khẩu: đếm số lần sai trong session như nhau cho email có / không có tài khoản
    if ("RESET".equals(c.context())) {
      long now = System.currentTimeMillis();
      long[] t = resetTrack(req);
      if (t[1] > now || t[0] >= 5)
        throw new ApiException(429, "OTP_LOCKED", "Đã nhập sai OTP 5 lần. Vui lòng đợi hết 15 phút kể từ lần sai thứ 5 rồi gửi mã mới.");
      boolean ok = c.userId() != 0 && otp.verify(c, r.code()).success();
      if (!ok) {
        t[0]++;
        if (t[0] >= 5) t[1] = now + 15 * 60_000L;
        req.getSession().setAttribute("RESET_TRACK", t);
        if (t[0] >= 5)
          throw new ApiException(429, "OTP_LOCKED", "Đã nhập sai OTP 5 lần. Mã đã bị hủy; vui lòng đợi 15 phút rồi gửi mã mới.");
        throw resetOtpError();
      }
      req.getSession().removeAttribute("OTP_CHALLENGE");
      req.getSession().removeAttribute("RESET_TRACK");
      req.getSession().setAttribute("RESET_GRANT",
              new ResetGrant(c.userId(), c.authVersion(), System.currentTimeMillis() + 600000));
      return Map.of("context", c.context(), "message", "Xác minh thành công.");
    }
    // Đăng ký: nhập đúng OTP → lúc này mới tạo tài khoản trong DB
    if ("REGISTER".equals(c.context()) && c.userId() == 0) {
      var p = pendingRegistration(req);
      var check = otp.verifyRegistration(p, r.code());
      // Ghi lại vào session để lưu số lần nhập sai / khóa 15 phút
      req.getSession().setAttribute("PENDING_REGISTRATION", p);
      if (!check.success()) throw new ApiException(400, check.code(), check.message());
      auth.completeRegistration(p);
      req.getSession().removeAttribute("PENDING_REGISTRATION");
      req.getSession().removeAttribute("OTP_CHALLENGE");
      return Map.of("context", c.context(), "message", check.message());
    }
    var check = otp.verify(c, r.code());
    if (!check.success() && "RESET".equals(c.context())) throw resetOtpError();
    if (!check.success()) throw new ApiException(400, check.code(), check.message());
    req.getSession().removeAttribute("OTP_CHALLENGE");
    if ("RESET".equals(c.context()))
      req.getSession()
              .setAttribute(
                      "RESET_GRANT",
                      new ResetGrant(c.userId(), c.authVersion(), System.currentTimeMillis() + 600000));
    return Map.of("context", c.context(), "message", check.message());
  }

  /**
   * POST /api/auth/reset-password — QUÊN MẬT KHẨU bước cuối (frontend: ResetPage).
   * Chỉ chạy khi trong phiên có RESET_GRANT còn hạn (đã nhập đúng OTP). Đặt mật khẩu mới,
   * thu hồi mọi phiên cũ của tài khoản, hủy phiên hiện tại → người dùng đăng nhập lại.
   *
   * @param r   { password, confirmPassword }
   * @param req request hiện tại (đọc RESET_GRANT)
   * @param res response hiện tại (xóa cookie phiên)
   * @return { message }
   * @throws ApiException 400 RESET_INVALID nếu chưa nhập đúng OTP hoặc đã quá 10 phút; lỗi mật khẩu từ AuthService
   */
  @PostMapping("/reset-password")
  Object reset(@Valid @RequestBody Reset r, HttpServletRequest req, HttpServletResponse res) {
    var session = req.getSession(false);
    var grant = session == null ? null : (ResetGrant) session.getAttribute("RESET_GRANT");
    if (grant == null || grant.expires() < System.currentTimeMillis())
      throw new ApiException(400, "RESET_INVALID", "Vui lòng xác minh OTP trước.");
    auth.reset(grant.user(), grant.version(), r.password(), r.confirmPassword());
    sessions.clear(req, res);
    return Map.of("message", "Đã đặt lại mật khẩu. Vui lòng đăng nhập lại.");
  }

  /**
   * POST /api/auth/logout — ĐĂNG XUẤT (frontend: AuthProvider.logout). Hủy phiên và xóa cookie.
   *
   * @param req request hiện tại
   * @param res response hiện tại (xóa cookie phiên)
   * @return { message }
   */
  @PostMapping("/logout")
  Object logout(HttpServletRequest req, HttpServletResponse res) {
    sessions.clear(req, res);
    return Map.of("message", "Đã đăng xuất.");
  }

  /**
   * POST /api/auth/change-password — ĐỔI MẬT KHẨU khi đang đăng nhập (frontend: ChangePasswordPage),
   * gồm cả lần đổi bắt buộc đầu tiên. Đổi xong thì hủy phiên → người dùng đăng nhập lại bằng mật khẩu mới.
   *
   * @param r   { currentPassword, password, confirmPassword }
   * @param req request hiện tại
   * @param res response hiện tại (xóa cookie phiên)
   * @return { message }
   * @throws ApiException 401 chưa đăng nhập; 400 PASSWORD_CURRENT / PASSWORD_SAME / lỗi mật khẩu mới
   */
  @PostMapping("/change-password")
  Object change(
          @Valid @RequestBody ChangePassword r, HttpServletRequest req, HttpServletResponse res) {
    auth.change(sessions.current(), r);
    sessions.clear(req, res);
    return Map.of("message", "Đã đổi mật khẩu. Vui lòng đăng nhập lại.");
  }

  /**
   * POST /api/auth/verify-contact — gửi OTP để XÁC MINH EMAIL trong hồ sơ của người đang đăng nhập.
   * Nhập mã ở POST /otp/verify như các luồng khác.
   *
   * @param r   { channel } — kênh nhận mã (EMAIL)
   * @param req request hiện tại (để cất OTP_CHALLENGE)
   * @return thông tin trang nhập mã (xem challenge())
   * @throws ApiException 401 chưa đăng nhập; lỗi gửi mã từ OtpService
   */
  @PostMapping("/verify-contact")
  Object contact(@Valid @RequestBody Channel r, HttpServletRequest req) {
    var c = otp.issue(sessions.current().id(), "CONTACT", r.channel(), false);
    req.getSession().setAttribute("OTP_CHALLENGE", c);
    return challenge(c, req);
  }

  /**
   * POST /api/auth/google/link — bắt đầu LIÊN KẾT Google vào tài khoản đang đăng nhập (trang hồ sơ).
   * Ghi trong phiên "ai đang liên kết, lúc nào", rồi trả đường dẫn để frontend chuyển sang Google.
   * Google trả về thì GoogleLoginHandler đọc thông tin này để gắn Google vào đúng tài khoản.
   *
   * @param req request hiện tại (cất GOOGLE_LINK_USER, GOOGLE_LINK_AT)
   * @return { url: "/oauth2/authorization/google" }
   * @throws ApiException 401 chưa đăng nhập; 503 GOOGLE_NOT_CONFIGURED; 400 GOOGLE_EMAIL_MISMATCH nếu tài khoản không có email
   */
  @PostMapping("/google/link")
  Object link(HttpServletRequest req) {
    var a = sessions.current();
    if (!settings.google().enabled())
      throw new ApiException(503, "GOOGLE_NOT_CONFIGURED", "Google chưa được cấu hình.");
    if (a.email() == null)
      throw new ApiException(400, "GOOGLE_EMAIL_MISMATCH", "Tài khoản cần có email trùng email Google để liên kết.");
    req.getSession().setAttribute("GOOGLE_LINK_USER", SessionUser.from(a));
    req.getSession().setAttribute("GOOGLE_LINK_AT", System.currentTimeMillis());
    return Map.of("url", "/oauth2/authorization/google");
  }

  /**
   * Lấy yêu cầu OTP đang chờ nhập trong phiên.
   *
   * @param req request hiện tại
   * @return yêu cầu OTP (luồng nào, tài khoản nào, gửi tới đâu)
   * @throws ApiException 400 OTP_CONTEXT nếu không có (phiên hết hạn hoặc chưa bắt đầu luồng nào)
   */
  private OtpChallenge getChallenge(HttpServletRequest req) {
    var s = req.getSession(false);
    var c = s == null ? null : (OtpChallenge) s.getAttribute("OTP_CHALLENGE");
    if (c == null)
      throw new ApiException(
              400, "OTP_CONTEXT", "Yêu cầu OTP không còn hiệu lực. Vui lòng bắt đầu lại.");
    return c;
  }

  /**
   * Tạo câu trả lời cho TRANG NHẬP MÃ: luồng nào, kênh nào, gửi tới đâu (đã che bớt), thời hạn mã
   * và trạng thái hiện tại (otpState). Địa chỉ nhận được che: email "a***@gmail.com";
   * luồng quên mật khẩu chỉ ghi "liên hệ đã xác minh" để không lộ email nào có tài khoản.
   *
   * @param c   yêu cầu OTP đang chờ
   * @param req request hiện tại
   * @return { context, channel, destination, otpSeconds, resendSeconds, attemptsLeft, lockSeconds, resendIn, codeActive }
   */
  private Object challenge(OtpChallenge c, HttpServletRequest req) {
    String d = c.destination();
    String masked =
            "RESET".equals(c.context()) ? "liên hệ đã xác minh" : "EMAIL".equals(c.channel())
                    ? d.substring(0, 1) + "***" + d.substring(d.indexOf('@'))
                    : "***" + d.substring(Math.max(0, d.length() - 4));
    var body = new HashMap<String, Object>();
    body.put("context", c.context());
    body.put("channel", c.channel());
    body.put("destination", masked);
    body.put("otpSeconds", settings.auth().otpSeconds());
    body.put("resendSeconds", settings.auth().resendSeconds());
    body.putAll(otpState(c, req));
    return body;
  }

  /**
   * Trạng thái cho trang nhập mã (F5 cũng đúng, KHÔNG gửi mã mới):
   *   attemptsLeft: còn mấy lần nhập (0 khi mã hết hạn / bị hủy / đang khóa)
   *   lockSeconds : còn bao nhiêu giây bị khóa do nhập sai 5 lần (0 = không khóa)
   *   resendIn    : còn bao nhiêu giây mới được bấm "Gửi lại mã"
   *   codeActive  : mã hiện tại còn dùng được không
   * Đọc từ 3 nơi tùy luồng: đăng ký → phiên (PENDING_REGISTRATION); quên mật khẩu → phiên (RESET_TRACK);
   * kích hoạt / xác minh email hồ sơ → DB (OtpRepository).
   *
   * @param c   yêu cầu OTP đang chờ
   * @param req request hiện tại
   * @return { attemptsLeft, lockSeconds, resendIn, codeActive }
   */
  private Map<String, Object> otpState(OtpChallenge c, HttpServletRequest req) {
    long now = System.currentTimeMillis();
    long resendMs = settings.auth().resendSeconds() * 1000L;
    int used;
    long lockUntil;
    long lastSent;
    boolean active;
    if ("REGISTER".equals(c.context()) && c.userId() == 0) {
      // Đăng ký: chưa có tài khoản, mọi thứ nằm trong session
      var p = pendingRegistration(req);
      used = p.attempts;
      lockUntil = p.lockedUntil;
      lastSent = p.sentAt.isEmpty() ? 0 : p.sentAt.get(p.sentAt.size() - 1);
      active = p.codeHash != null && p.expiresAt > now;
    } else if ("RESET".equals(c.context())) {
      // Quên mật khẩu: đếm trong session cho cả email có / không có tài khoản → không lộ email nào có tài khoản
      long[] t = resetTrack(req);
      used = (int) t[0];
      lockUntil = t[1];
      lastSent = t[2];
      active = lockUntil <= now && used < 5 && lastSent + settings.auth().otpSeconds() * 1000L > now;
    } else {
      // Kích hoạt / xác minh email hồ sơ: đọc từ DB
      var s = codes.state(c.userId());
      used = s.attempts();
      var lock = codes.lastLock(c.userId());
      lockUntil = lock == null ? 0 : lock.plusMinutes(15).toInstant(java.time.ZoneOffset.UTC).toEpochMilli();
      var sent = codes.lastSent(c.userId());
      lastSent = sent == null ? 0 : sent.toInstant(java.time.ZoneOffset.UTC).toEpochMilli();
      active = s.active();
    }
    long lockMs = Math.max(0, lockUntil - now);
    long resendWait = Math.max(lockMs, Math.max(0, lastSent + resendMs - now));
    return Map.of(
            "attemptsLeft", lockMs > 0 || !active ? 0 : Math.max(0, 5 - used),
            "lockSeconds", (lockMs + 999) / 1000,
            "resendIn", (resendWait + 999) / 1000,
            "codeActive", active && lockMs == 0);
  }

  /**
   * Bộ đếm của luồng QUÊN MẬT KHẨU, cất trong phiên (không đọc DB để không lộ email nào có tài khoản).
   *
   * @param req request hiện tại
   * @return mảng 3 số: [0] số lần nhập sai, [1] khóa tới lúc nào (ms, 0 = không khóa),
   *         [2] lần gửi mã gần nhất (ms). Chưa có thì trả {0, 0, 0}.
   */
  private long[] resetTrack(HttpServletRequest req) {
    var t = (long[]) req.getSession().getAttribute("RESET_TRACK");
    return t != null ? t : new long[] {0, 0, 0};
  }

  /**
   * Lỗi chung khi nhập sai OTP quên mật khẩu: cùng một câu cho mọi trường hợp (mã sai, hết hạn,
   * email không có tài khoản) để không lộ email nào có tài khoản.
   *
   * @return lỗi 400 OTP_INVALID
   */
  private ApiException resetOtpError() {
    return new ApiException(400, "OTP_INVALID", "Mã OTP không đúng, hết hạn hoặc yêu cầu không còn hiệu lực. Nếu đã nhập sai 5 lần, hãy đợi 15 phút rồi yêu cầu mã mới.");
  }
}
