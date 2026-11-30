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

  record ResetGrant(int user, long version, long expires) implements Serializable {}

  // GET /api/auth/csrf: trả CSRF token cho frontend (http.js refreshCsrf gọi trước request POST đầu tiên)
  @GetMapping("/csrf")
  Object csrf(CsrfToken token) {
    return Map.of("token", token.getToken(), "headerName", token.getHeaderName());
  }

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

  @GetMapping("/me")
  Object me() {
    var a = sessions.current();
    return AccountMapper.view(a, passwordChanges.required(a.id()));
  }

  @PostMapping("/register")
  Object register(@Valid @RequestBody Register r, HttpServletRequest req) {
    // Chưa ghi DB: giữ thông tin đăng ký trong session, gửi OTP. Nhập đúng OTP (otp/verify) mới tạo tài khoản.
    var p = auth.startRegistration(r);
    var c = otp.issueRegistration(p);
    req.getSession().removeAttribute("RESET_GRANT");
    req.getSession().setAttribute("PENDING_REGISTRATION", p);
    req.getSession().setAttribute("OTP_CHALLENGE", c);
    return challenge(c, req);
  }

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

  @GetMapping("/otp/context")
  Object context(HttpServletRequest req) {
    var c = getChallenge(req);
    return challenge(c, req);
  }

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

  @PostMapping("/logout")
  Object logout(HttpServletRequest req, HttpServletResponse res) {
    sessions.clear(req, res);
    return Map.of("message", "Đã đăng xuất.");
  }

  @PostMapping("/change-password")
  Object change(
          @Valid @RequestBody ChangePassword r, HttpServletRequest req, HttpServletResponse res) {
    auth.change(sessions.current(), r);
    sessions.clear(req, res);
    return Map.of("message", "Đã đổi mật khẩu. Vui lòng đăng nhập lại.");
  }

  @PostMapping("/verify-contact")
  Object contact(@Valid @RequestBody Channel r, HttpServletRequest req) {
    var c = otp.issue(sessions.current().id(), "CONTACT", r.channel(), false);
    req.getSession().setAttribute("OTP_CHALLENGE", c);
    return challenge(c, req);
  }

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

  private OtpChallenge getChallenge(HttpServletRequest req) {
    var s = req.getSession(false);
    var c = s == null ? null : (OtpChallenge) s.getAttribute("OTP_CHALLENGE");
    if (c == null)
      throw new ApiException(
              400, "OTP_CONTEXT", "Yêu cầu OTP không còn hiệu lực. Vui lòng bắt đầu lại.");
    return c;
  }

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

  // Quên mật khẩu: [số lần nhập sai, khóa tới (ms), lần gửi gần nhất (ms)] trong session
  private long[] resetTrack(HttpServletRequest req) {
    var t = (long[]) req.getSession().getAttribute("RESET_TRACK");
    return t != null ? t : new long[] {0, 0, 0};
  }

  private ApiException resetOtpError() {
    return new ApiException(400, "OTP_INVALID", "Mã OTP không đúng, hết hạn hoặc yêu cầu không còn hiệu lực. Nếu đã nhập sai 5 lần, hãy đợi 15 phút rồi yêu cầu mã mới.");
  }
}
