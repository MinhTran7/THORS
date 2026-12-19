package com.thors.module.auth;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.thors.common.ApiException;
import com.thors.integration.otp.OtpSender;
import com.thors.module.account.entity.Account;
import com.thors.module.account.repository.AccountRepository;
import com.thors.module.auth.controller.FacebookLoginHandler;
import com.thors.module.auth.controller.GoogleLoginHandler;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.*;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.client.authentication.OAuth2AuthenticationToken;
import org.springframework.security.oauth2.core.oidc.OidcIdToken;
import org.springframework.security.oauth2.core.oidc.user.DefaultOidcUser;
import org.springframework.security.oauth2.core.user.DefaultOAuth2User;
import org.springframework.security.web.authentication.AuthenticationSuccessHandler;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

/**
 * Integration test cho sheet "Auth" của Report-5.2_Integration Test. Mỗi test đi theo một nhánh
 * (alt) của sequence diagram Đăng nhập (email, Google, Facebook) / Đăng ký (gửi thông tin, xác minh
 * OTP): request HTTP thật qua Spring Security (CSRF, session) → AuthController / FacebookController
 * → AuthService / OtpService / GoogleAccountService / FacebookAccountService → AccountRepository → DB
 * (H2, chế độ MySQL).
 *
 * <p>Phần giả lập: dịch vụ gửi email (ghi lại mã OTP thay vì gửi SMTP) và bước Google/Facebook trả
 * hồ sơ người dùng (bước đổi code lấy hồ sơ cần máy chủ Google/Facebook thật). Test dựng hồ sơ OAuth
 * rồi gọi đúng bộ xử lý Spring Security dùng khi đăng nhập OAuth thành công (GoogleLoginHandler /
 * FacebookLoginHandler) trên cùng session của trình duyệt; các bước sau đó đi qua HTTP thật.
 */
@SpringBootTest(
        properties = {
          "thors.google.enabled=true",
          "thors.google.client-id=test-google-client",
          "thors.google.client-secret=test-google-secret",
          "thors.facebook.enabled=true",
          "thors.facebook.client-id=test-facebook-app",
          "thors.facebook.client-secret=test-facebook-secret"
        })
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(AuthFlowIntegrationTest.Mail.class)
@DisplayName("Auth Integration Test")
@TestClassOrder(ClassOrderer.OrderAnnotation.class)
class AuthFlowIntegrationTest {

  @TestConfiguration
  static class Mail {
    @Bean
    @Primary
    FakeMail fakeMail() {
      return new FakeMail();
    }
  }

  /** Thay SMTP: lưu mã OTP theo email; fail = true giả lập máy chủ email lỗi. */
  static class FakeMail implements OtpSender {
    final Map<String, String> inbox = new ConcurrentHashMap<>();
    volatile boolean fail;

    public void send(String channel, String destination, String code, int seconds) {
      if (fail) throw new ApiException(503, "DELIVERY_FAILED", "Chưa gửi được OTP. Vui lòng thử lại sau.");
      inbox.put(destination, code);
    }

    public boolean available(String channel) {
      return "EMAIL".equals(channel);
    }
  }

  @Autowired MockMvc mvc;
  @Autowired ObjectMapper json;
  @Autowired JdbcTemplate db;
  @Autowired AccountRepository users;
  @Autowired PasswordEncoder passwords;
  @Autowired FakeMail mail;
  @Autowired GoogleLoginHandler googleHandler;
  @Autowired FacebookLoginHandler facebookHandler;

  static final String EMAIL = "minh@gmail.com";
  static final String PASSWORD = "thors123";
  static final String FRONTEND = "http://localhost:3000";
  static final String MSG_CREDENTIALS = "Email hoặc mật khẩu không đúng. Nếu đã sai 5 lần liên tiếp, vui lòng đợi 15 phút.";
  static final String MSG_LOGIN_COOLDOWN = "Đã nhập sai mật khẩu 5 lần. Vui lòng đợi hết 15 phút kể từ lần sai thứ 5.";
  static final String MSG_ACCOUNT_BLOCKED = "Tài khoản đã bị khóa hoặc vô hiệu hóa.";
  static final String MSG_FACEBOOK_LINK_REQUIRED = "Email đã có tài khoản THORS. Hãy đăng nhập tài khoản đó rồi liên kết Facebook trong hồ sơ.";
  static final String MSG_PASSWORD_CONFIRM = "Mật khẩu xác nhận không khớp.";
  static final String MSG_PASSWORD = "Mật khẩu cần ít nhất 8 ký tự.";
  static final String MSG_EMAIL = "Email chưa đúng định dạng, ví dụ: ten@gmail.com.";
  static final String MSG_EMAIL_IN_USE = "Email đã được sử dụng.";
  static final String MSG_DELIVERY_FAILED = "Chưa gửi được OTP. Vui lòng thử lại sau.";
  static final String MSG_OTP_INVALID = "Mã OTP không đúng. Tối đa 5 lần thử.";
  static final String MSG_OTP_EXPIRED = "Mã đã hết hạn hoặc không còn hiệu lực.";
  static final String MSG_OTP_CONTEXT = "Yêu cầu OTP không còn hiệu lực. Vui lòng bắt đầu lại.";
  static final String MSG_OTP_COOLDOWN = "Vui lòng đợi 60 giây trước khi gửi lại OTP.";
  static final String MSG_PASSWORD_CURRENT = "Mật khẩu hiện tại không đúng.";
  static final String MSG_OTP_LOCKED_NOW = "Đã nhập sai OTP 5 lần. Mã đã bị hủy; vui lòng đợi 15 phút rồi gửi mã mới.";
  static final String MSG_OTP_LOCKED_LATER = "Đã nhập sai OTP 5 lần. Vui lòng đợi hết 15 phút kể từ lần sai thứ 5 rồi gửi mã mới.";
  static final String MSG_UNAUTHENTICATED = "Vui lòng đăng nhập.";
  static final String MSG_FORBIDDEN = "Yêu cầu không hợp lệ hoặc không có quyền truy cập.";

  @BeforeEach
  void clean() {
    SecurityContextHolder.clearContext();
    db.update("DELETE FROM audit_log");
    db.update("DELETE FROM `user`");
    mail.inbox.clear();
    mail.fail = false;
  }

  @AfterEach
  void clearContext() {
    SecurityContextHolder.clearContext();
  }

  // ---------- helpers ----------

  MockHttpServletResponse post(String path, Object body, MockHttpSession session) throws Exception {
    return mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post(path)
                    .session(session).with(csrf())
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(json.writeValueAsString(body)))
            .andReturn().getResponse();
  }

  MockHttpServletResponse get(String path, MockHttpSession session) throws Exception {
    return mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get(path)
                    .session(session))
            .andReturn().getResponse();
  }

  MockHttpServletResponse me(MockHttpSession session) throws Exception {
    return get("/api/auth/me", session);
  }

  JsonNode body(MockHttpServletResponse r) throws Exception {
    return json.readTree(r.getContentAsString());
  }

  Map<String, Object> registration(String password, String confirm) {
    return Map.of("fullName", "Trần Minh", "identifier", EMAIL, "password", password, "confirmPassword", confirm);
  }

  MockHttpSession registered() throws Exception {
    var s = new MockHttpSession();
    assertEquals(200, post("/api/auth/register", registration(PASSWORD, PASSWORD), s).getStatus());
    return s;
  }

  /** Thông tin đăng ký đang chờ OTP trong phiên (chưa có tài khoản trong DB). */
  com.thors.module.auth.entity.PendingRegistration pending(MockHttpSession s) {
    return (com.thors.module.auth.entity.PendingRegistration) s.getAttribute("PENDING_REGISTRATION");
  }

  /** Tài khoản cũ còn chờ xác minh email (tạo từ trước khi đổi luồng đăng ký). */
  Account unverified(String email) {
    return users.create("CUSTOMER", "Người dùng", passwords.encode(PASSWORD), email, null, "PENDING_VERIFICATION", null, null, false);
  }

  Account active(String role, String email) {
    return users.create(role, "Người dùng", passwords.encode(PASSWORD), email, null, "ACTIVE", null, null, true);
  }

  MockHttpSession login(String email, String password) throws Exception {
    var s = new MockHttpSession();
    assertEquals(200, post("/api/auth/login", Map.of("identifier", email, "password", password), s).getStatus());
    return s;
  }

  /** Phản hồi lỗi phải đúng mã HTTP, mã lỗi và câu thông báo. */
  void error(MockHttpServletResponse r, int status, String code, String message) throws Exception {
    assertEquals(status, r.getStatus(), r.getContentAsString());
    assertEquals(code, body(r).get("code").asText());
    assertEquals(message, body(r).get("message").asText());
  }

  /** Chưa đăng nhập / phiên đã hết: 401 UNAUTHENTICATED. */
  void signedOut(MockHttpServletResponse r) throws Exception {
    error(r, 401, "UNAUTHENTICATED", MSG_UNAUTHENTICATED);
  }

  int count(String sql, Object... args) {
    return db.queryForObject(sql, Integer.class, args);
  }

  int audits(String action) {
    return count("SELECT COUNT(*) FROM audit_log WHERE action_type=?", action);
  }

  String wrong(String code) {
    return code.equals("000000") ? "111111" : "000000";
  }

  /** Kết quả khi Google/Facebook trả người dùng về hệ thống: phản hồi redirect và session sau đó. */
  record OAuthReturn(MockHttpServletResponse response, MockHttpSession session) {
    String redirect() {
      return response.getRedirectedUrl();
    }
  }

  /** Chạy bộ xử lý Spring Security dùng khi đăng nhập OAuth thành công, trên session của trình duyệt. */
  OAuthReturn oauthReturn(
          AuthenticationSuccessHandler handler, String uri, MockHttpSession session, OAuth2AuthenticationToken token)
          throws Exception {
    var req = new MockHttpServletRequest("GET", uri);
    req.setSession(session);
    var res = new MockHttpServletResponse();
    try {
      handler.onAuthenticationSuccess(req, res, token);
    } finally {
      SecurityContextHolder.clearContext();
    }
    var after = (MockHttpSession) req.getSession(false);
    return new OAuthReturn(res, after == null ? session : after);
  }

  /** Google trả hồ sơ (id, email, tên, email đã xác minh hay chưa) về /login/oauth2/code/google. */
  OAuthReturn googleReturn(MockHttpSession s, String sub, String email, String name, boolean verified)
          throws Exception {
    var idToken = OidcIdToken.withTokenValue("google-id-token")
            .subject(sub)
            .claim("email", email)
            .claim("email_verified", verified)
            .claim("name", name)
            .issuedAt(Instant.now())
            .expiresAt(Instant.now().plusSeconds(300))
            .build();
    var user = new DefaultOidcUser(List.of(new SimpleGrantedAuthority("OIDC_USER")), idToken);
    var token = new OAuth2AuthenticationToken(user, user.getAuthorities(), "google");
    return oauthReturn(googleHandler, "/login/oauth2/code/google", s, token);
  }

  /** Facebook trả hồ sơ (id, tên, email) về /login/oauth2/code/facebook. */
  OAuthReturn facebookReturn(MockHttpSession s, String id, String name, String email) throws Exception {
    var attrs = new HashMap<String, Object>();
    attrs.put("id", id);
    attrs.put("name", name);
    if (email != null) attrs.put("email", email);
    var authorities = List.of(new SimpleGrantedAuthority("OAUTH2_USER"));
    var user = new DefaultOAuth2User(authorities, attrs, "id");
    var token = new OAuth2AuthenticationToken(user, authorities, "facebook");
    return oauthReturn(facebookHandler, "/login/oauth2/code/facebook", s, token);
  }

  // ---------- Đăng nhập: 1. Email và mật khẩu ----------

  @Nested
  @Order(1)
  @TestMethodOrder(MethodOrderer.MethodName.class)
  @DisplayName("Đăng nhập bằng email và mật khẩu (Đăng nhập 1.1-1.16)")
  class LoginEmail {
    @Test
    @DisplayName("IT-AUTH-01 - đúng mật khẩu: tạo phiên mới, /me trả đúng tài khoản, ghi LOGIN")
    void it01() throws Exception {
      var a = active("OWNER", EMAIL);
      var s = new MockHttpSession();
      String before = s.getId();
      var r = post("/api/auth/login", Map.of("identifier", EMAIL, "password", PASSWORD), s);

      assertEquals(200, r.getStatus());
      assertFalse(body(r).get("verificationRequired").asBoolean());
      assertEquals(a.id(), body(r).get("account").get("id").asInt());
      assertNotEquals(before, s.getId(), "đổi session id sau khi đăng nhập");
      var who = me(s);
      assertEquals(200, who.getStatus());
      assertEquals(a.id(), body(who).get("id").asInt());
      assertEquals("OWNER", body(who).get("role").asText());
      assertFalse(r.getContentAsString().contains("password_hash"));
      assertFalse(r.getContentAsString().contains("passwordHash"));
      assertEquals(1, audits("LOGIN"));
    }

    @Test
    @DisplayName("IT-AUTH-02 - sai mật khẩu / email không tồn tại: cùng 401 CREDENTIALS, ghi LOGIN_FAILURE")
    void it02() throws Exception {
      active("CUSTOMER", EMAIL);
      var s = new MockHttpSession();
      var wrongPassword = post("/api/auth/login", Map.of("identifier", EMAIL, "password", "sai-mat-khau"), s);
      var unknown = post("/api/auth/login", Map.of("identifier", "khong-co@gmail.com", "password", "sai-mat-khau"), new MockHttpSession());

      error(wrongPassword, 401, "CREDENTIALS", MSG_CREDENTIALS);
      assertEquals(wrongPassword.getStatus(), unknown.getStatus());
      assertEquals(wrongPassword.getContentAsString(), unknown.getContentAsString());
      assertEquals(1, audits("LOGIN_FAILURE"));
      assertEquals(0, audits("LOGIN"));
      signedOut(me(s));
    }

    @Test
    @DisplayName("IT-AUTH-03 - sai 5 lần liên tiếp: lần 6 dù đúng mật khẩu vẫn 429 LOGIN_COOLDOWN")
    void it03() throws Exception {
      active("CUSTOMER", EMAIL);
      for (int i = 0; i < 5; i++)
        error(post("/api/auth/login", Map.of("identifier", EMAIL, "password", "sai-mat-khau"), new MockHttpSession()), 401, "CREDENTIALS", MSG_CREDENTIALS);
      var s = new MockHttpSession();
      var r = post("/api/auth/login", Map.of("identifier", EMAIL, "password", PASSWORD), s);
      error(r, 429, "LOGIN_COOLDOWN", MSG_LOGIN_COOLDOWN);
      assertEquals(5, audits("LOGIN_FAILURE"));
      assertEquals(1, audits("LOGIN_LOCK"));
      signedOut(me(s));
    }

    @Test
    @DisplayName("IT-AUTH-04 - tài khoản bị khóa: 403 ACCOUNT_BLOCKED, phiên cũ bị hủy")
    void it04() throws Exception {
      var a = active("CUSTOMER", EMAIL);
      var old = login(EMAIL, PASSWORD);
      users.status(a.id(), "LOCKED");
      var s = new MockHttpSession();
      var r = post("/api/auth/login", Map.of("identifier", EMAIL, "password", PASSWORD), s);
      error(r, 403, "ACCOUNT_BLOCKED", MSG_ACCOUNT_BLOCKED);
      signedOut(me(s));
      signedOut(me(old));
    }

    @Test
    @DisplayName("IT-AUTH-05 - tài khoản chưa xác minh email: trả verificationRequired, không tạo phiên")
    void it05() throws Exception {
      unverified(EMAIL);
      var s = new MockHttpSession();
      var r = post("/api/auth/login", Map.of("identifier", EMAIL, "password", PASSWORD), s);
      assertEquals(200, r.getStatus());
      assertTrue(body(r).get("verificationRequired").asBoolean());
      assertEquals("EMAIL", body(r).get("channel").asText());
      signedOut(me(s));
      assertEquals(0, audits("LOGIN"));
    }
  }

  // ---------- Đăng nhập: 2. Google ----------

  @Nested
  @Order(2)
  @TestMethodOrder(MethodOrderer.MethodName.class)
  @DisplayName("Đăng nhập bằng Google (Đăng nhập 2.1-2.29)")
  class LoginGoogle {
    @Test
    @DisplayName("IT-AUTH-06 - bấm Đăng nhập bằng Google: chuyển sang trang đăng nhập của Google")
    void it06() throws Exception {
      var r = get("/oauth2/authorization/google", new MockHttpSession());
      assertEquals(302, r.getStatus());
      String url = r.getRedirectedUrl();
      assertTrue(url.startsWith("https://accounts.google.com/o/oauth2/v2/auth"), url);
      assertTrue(url.contains("client_id=test-google-client"), url);
      assertTrue(url.contains("response_type=code"), url);
      assertTrue(url.contains("state="), url);
    }

    @Test
    @DisplayName("IT-AUTH-07 - email Google mới: tạo CUSTOMER đã xác minh và liên kết Google, tạo phiên, /me trả tài khoản")
    void it07() throws Exception {
      var back = googleReturn(new MockHttpSession(), "google-sub-1", "moi@gmail.com", "Khách Google", true);

      assertEquals(FRONTEND + "/auth/google/callback", back.redirect());
      var who = me(back.session());
      assertEquals(200, who.getStatus());
      assertEquals("moi@gmail.com", body(who).get("email").asText());
      assertEquals("CUSTOMER", body(who).get("role").asText());
      assertTrue(body(who).get("emailVerified").asBoolean());
      assertTrue(body(who).get("googleLinked").asBoolean());
      assertFalse(body(who).get("passwordEnabled").asBoolean(), "không có mật khẩu cục bộ");
      var saved = users.byGoogle("google-sub-1").orElseThrow();
      assertEquals(body(who).get("id").asInt(), saved.id());
      assertEquals("ACTIVE", saved.status());
      assertNotNull(saved.emailVerifiedAt());
      assertEquals(1, audits("ACCOUNT_CREATE"));
      assertEquals(1, audits("GOOGLE_LINK"));
      assertEquals(1, audits("LOGIN"));
    }

    @Test
    @DisplayName("IT-AUTH-08 - liên kết Google từ tài khoản đang đăng nhập: cùng email thì lưu liên kết, giữ vai trò")
    void it08() throws Exception {
      var a = active("OWNER", EMAIL);
      var s = login(EMAIL, PASSWORD);
      var link = post("/api/auth/google/link", Map.of(), s);
      assertEquals(200, link.getStatus());
      assertEquals("/oauth2/authorization/google", body(link).get("url").asText());

      var back = googleReturn(s, "google-sub-link", EMAIL, "Owner Google", true);

      assertEquals(FRONTEND + "/auth/google/callback", back.redirect());
      var who = me(back.session());
      assertEquals(200, who.getStatus());
      assertEquals(a.id(), body(who).get("id").asInt());
      assertEquals("OWNER", body(who).get("role").asText());
      assertTrue(body(who).get("googleLinked").asBoolean());
      assertEquals(a.id(), users.byGoogle("google-sub-link").orElseThrow().id());
      assertEquals(1, audits("GOOGLE_LINK"));
      assertEquals(1, count("SELECT COUNT(*) FROM `user`"), "không tạo tài khoản mới");
    }

    @Test
    @DisplayName("IT-AUTH-09 - Google đã liên kết, tài khoản đang hoạt động: đăng nhập đúng tài khoản đó")
    void it09() throws Exception {
      var a = active("OWNER", EMAIL);
      users.linkGoogle(a.id(), "google-sub-3");

      var back = googleReturn(new MockHttpSession(), "google-sub-3", EMAIL, "Owner", true);

      assertEquals(FRONTEND + "/auth/google/callback", back.redirect());
      var who = me(back.session());
      assertEquals(200, who.getStatus());
      assertEquals(a.id(), body(who).get("id").asInt());
      assertEquals("OWNER", body(who).get("role").asText());
      assertEquals(1, count("SELECT COUNT(*) FROM `user`"));
      assertEquals(1, audits("LOGIN"));
    }

    @Test
    @DisplayName("IT-AUTH-10 - Google đã liên kết nhưng tài khoản bị khóa: về /login?error=account_blocked, không tạo phiên")
    void it10() throws Exception {
      var a = active("CUSTOMER", EMAIL);
      users.linkGoogle(a.id(), "google-sub-4");
      users.status(a.id(), "LOCKED");

      var back = googleReturn(new MockHttpSession(), "google-sub-4", EMAIL, "Khách", true);

      assertEquals(FRONTEND + "/login?error=account_blocked", back.redirect());
      assertTrue(back.session().isInvalid(), "xóa phiên");
      assertEquals(0, audits("LOGIN"), "không tạo phiên (SessionAccess.login luôn ghi LOGIN)");
    }

    @Test
    @DisplayName("IT-AUTH-11 - email Google trùng tài khoản chưa liên kết: tự liên kết rồi đăng nhập, Admin cũng vậy")
    void it11() throws Exception {
      var a = active("OWNER", EMAIL);

      var back = googleReturn(new MockHttpSession(), "google-sub-2", EMAIL, "Owner", true);

      assertEquals(FRONTEND + "/auth/google/callback", back.redirect());
      assertEquals(a.id(), users.byGoogle("google-sub-2").orElseThrow().id(), "Google gắn vào đúng tài khoản cũ");
      assertEquals("OWNER", users.byId(a.id()).orElseThrow().role(), "giữ nguyên vai trò");
      assertEquals(1, count("SELECT COUNT(*) FROM `user`"), "không tạo tài khoản mới");

      var admin = active("ADMIN", "admin@gmail.com");
      var adminBack = googleReturn(new MockHttpSession(), "google-sub-3", "admin@gmail.com", "Admin", true);
      assertEquals(FRONTEND + "/auth/google/callback", adminBack.redirect(), "Admin cũng đăng nhập Google được luôn");
      assertEquals(admin.id(), users.byGoogle("google-sub-3").orElseThrow().id());
      assertEquals("ADMIN", users.byId(admin.id()).orElseThrow().role(), "giữ nguyên vai trò Admin");
    }

    @Test
    @DisplayName("IT-AUTH-12 - Google chưa xác minh email: về /login?error=google_email, không tạo tài khoản")
    void it12() throws Exception {
      var back = googleReturn(new MockHttpSession(), "google-sub-5", "chua-xac-minh@gmail.com", "Khách", false);

      assertEquals(FRONTEND + "/login?error=google_email", back.redirect());
      assertTrue(back.session().isInvalid(), "xóa phiên");
      assertEquals(0, count("SELECT COUNT(*) FROM `user`"));
      assertEquals(0, count("SELECT COUNT(*) FROM audit_log"));
    }
  }

  // ---------- Đăng nhập: 3. Facebook ----------

  @Nested
  @Order(3)
  @TestMethodOrder(MethodOrderer.MethodName.class)
  @DisplayName("Đăng nhập bằng Facebook (Đăng nhập 3.1-3.38)")
  class LoginFacebook {
    @Test
    @DisplayName("IT-AUTH-13 - bấm Đăng nhập bằng Facebook: chuyển sang trang đăng nhập của Facebook")
    void it13() throws Exception {
      var r = get("/oauth2/authorization/facebook", new MockHttpSession());
      assertEquals(302, r.getStatus());
      String url = r.getRedirectedUrl();
      assertTrue(url.startsWith("https://www.facebook.com/v23.0/dialog/oauth"), url);
      assertTrue(url.contains("client_id=test-facebook-app"), url);
      assertTrue(url.contains("response_type=code"), url);
      assertTrue(url.contains("state="), url);
    }

    @Test
    @DisplayName("IT-AUTH-14 - lần đầu dùng Facebook: nhập email, xác minh OTP rồi mới tạo tài khoản, liên kết và tạo phiên")
    void it14() throws Exception {
      var back = facebookReturn(new MockHttpSession(), "1001", "Khách Facebook", "fb@gmail.com");
      assertEquals(FRONTEND + "/auth/facebook/complete", back.redirect());
      var s = back.session();
      assertNotNull(s.getAttribute("FACEBOOK_PENDING"));
      signedOut(me(s));
      assertEquals(0, count("SELECT COUNT(*) FROM `user`"));

      var ctx = get("/api/auth/facebook/context", s);
      assertEquals(200, ctx.getStatus());
      assertEquals("fb@gmail.com", body(ctx).get("email").asText());
      assertFalse(body(ctx).get("linking").asBoolean());
      assertFalse(body(ctx).get("sent").asBoolean());

      var sent = post("/api/auth/facebook/email", Map.of("email", "fb@gmail.com"), s);
      assertEquals(200, sent.getStatus());
      assertEquals("f***@gmail.com", body(sent).get("destination").asText());
      var pending = users.byIdentifier("fb@gmail.com").orElseThrow();
      assertEquals("CUSTOMER", pending.role());
      assertEquals("PENDING_VERIFICATION", pending.status());
      assertTrue(users.byFacebook("1001").isEmpty(), "chưa liên kết trước khi nhập đúng OTP");
      assertEquals(1, audits("OTP_SENT"));
      String code = mail.inbox.get("fb@gmail.com");
      assertTrue(code.matches("[0-9]{6}"));

      var r = post("/api/auth/facebook/verify", Map.of("code", code), s);
      assertEquals(200, r.getStatus());
      assertEquals(pending.id(), body(r).get("account").get("id").asInt());
      var saved = users.byId(pending.id()).orElseThrow();
      assertEquals("ACTIVE", saved.status());
      assertNotNull(saved.emailVerifiedAt());
      assertEquals(saved.id(), users.byFacebook("1001").orElseThrow().id());
      assertEquals(1, audits("FACEBOOK_LINK"));
      assertEquals(1, audits("FACEBOOK_EMAIL_VERIFIED"));
      assertEquals(1, audits("LOGIN"));
      assertNull(s.getAttribute("FACEBOOK_PENDING"));
      var who = me(s);
      assertEquals(200, who.getStatus());
      assertEquals(saved.id(), body(who).get("id").asInt());
    }

    @Test
    @DisplayName("IT-AUTH-15 - Facebook đã liên kết, tài khoản hợp lệ: tạo phiên ngay, về /auth/facebook/callback")
    void it15() throws Exception {
      var a = active("CUSTOMER", EMAIL);
      users.linkFacebook(a.id(), "1002");

      var back = facebookReturn(new MockHttpSession(), "1002", "Khách", EMAIL);

      assertEquals(FRONTEND + "/auth/facebook/callback", back.redirect());
      var who = me(back.session());
      assertEquals(200, who.getStatus());
      assertEquals(a.id(), body(who).get("id").asInt());
      assertEquals(1, count("SELECT COUNT(*) FROM `user`"));
      assertEquals(1, audits("LOGIN"));
      assertTrue(mail.inbox.isEmpty(), "không cần OTP");
    }

    @Test
    @DisplayName("IT-AUTH-16 - Facebook đã liên kết nhưng tài khoản bị khóa: về /login?error=account_blocked, không tạo phiên")
    void it16() throws Exception {
      var a = active("CUSTOMER", EMAIL);
      users.linkFacebook(a.id(), "1003");
      users.status(a.id(), "LOCKED");

      var back = facebookReturn(new MockHttpSession(), "1003", "Khách", EMAIL);

      assertEquals(FRONTEND + "/login?error=account_blocked", back.redirect());
      assertTrue(back.session().isInvalid(), "xóa phiên");
      assertEquals(0, audits("LOGIN"));
    }

    @Test
    @DisplayName("IT-AUTH-17 - lần đầu dùng Facebook nhưng email đã có tài khoản: 409 FACEBOOK_LINK_REQUIRED, không gửi OTP")
    void it17() throws Exception {
      active("CUSTOMER", EMAIL);
      var back = facebookReturn(new MockHttpSession(), "1004", "Khách", null);
      assertEquals(FRONTEND + "/auth/facebook/complete", back.redirect());

      var r = post("/api/auth/facebook/email", Map.of("email", EMAIL), back.session());

      error(r, 409, "FACEBOOK_LINK_REQUIRED", MSG_FACEBOOK_LINK_REQUIRED);
      assertEquals(1, count("SELECT COUNT(*) FROM `user`"));
      assertTrue(users.byFacebook("1004").isEmpty());
      assertTrue(mail.inbox.isEmpty());
      signedOut(me(back.session()));
    }

    @Test
    @DisplayName("IT-AUTH-18 - liên kết Facebook từ tài khoản đang đăng nhập: OTP gửi tới email THORS, nhập đúng thì lưu liên kết")
    void it18() throws Exception {
      var a = active("CUSTOMER", EMAIL);
      var s = login(EMAIL, PASSWORD);
      var link = post("/api/auth/facebook/link", Map.of(), s);
      assertEquals(200, link.getStatus());
      assertEquals("/oauth2/authorization/facebook", body(link).get("url").asText());

      var back = facebookReturn(s, "1005", "Tên Facebook", "khac@facebook.com");
      assertEquals(FRONTEND + "/auth/facebook/complete", back.redirect());
      var fs = back.session();
      var ctx = get("/api/auth/facebook/context", fs);
      assertEquals(200, ctx.getStatus());
      assertTrue(body(ctx).get("linking").asBoolean());

      var sent = post("/api/auth/facebook/email", Map.of("email", "bat-ky@gmail.com"), fs);
      assertEquals(200, sent.getStatus());
      assertEquals("m***@gmail.com", body(sent).get("destination").asText(), "mã gửi tới email của tài khoản THORS");
      assertNull(mail.inbox.get("bat-ky@gmail.com"));

      var r = post("/api/auth/facebook/verify", Map.of("code", mail.inbox.get(EMAIL)), fs);
      assertEquals(200, r.getStatus());
      assertEquals(a.id(), users.byFacebook("1005").orElseThrow().id());
      assertEquals(1, audits("FACEBOOK_LINK"));
      assertEquals(1, count("SELECT COUNT(*) FROM `user`"), "không tạo tài khoản mới");
      var who = me(fs);
      assertEquals(200, who.getStatus());
      assertEquals(a.id(), body(who).get("id").asInt());
      assertTrue(body(who).get("passwordEnabled").asBoolean(), "giữ mật khẩu cũ");
      login(EMAIL, PASSWORD);
    }
  }

  // ---------- Đăng ký: giai đoạn 1 ----------

  @Nested
  @Order(4)
  @TestMethodOrder(MethodOrderer.MethodName.class)
  @DisplayName("Đăng ký - giai đoạn 1: gửi thông tin (Đăng ký 1.1-1.23)")
  class RegisterSubmit {
    @Test
    @DisplayName("IT-AUTH-19 - đăng ký hợp lệ: chưa tạo user, giữ thông tin + OTP đã băm trong phiên, gửi email")
    void it19() throws Exception {
      var s = new MockHttpSession();
      var r = post("/api/auth/register", registration(PASSWORD, PASSWORD), s);

      assertEquals(200, r.getStatus());
      assertEquals("REGISTER", body(r).get("context").asText());
      assertEquals("m***@gmail.com", body(r).get("destination").asText());
      assertEquals(300, body(r).get("otpSeconds").asInt());
      assertEquals(0, count("SELECT COUNT(*) FROM `user`"), "nhập đúng OTP mới tạo tài khoản");
      assertEquals(0, count("SELECT COUNT(*) FROM audit_log"));
      var p = pending(s);
      assertEquals(EMAIL, p.email);
      assertTrue(p.passwordHash.startsWith("$2"), "mật khẩu giữ dạng BCrypt");
      String code = mail.inbox.get(EMAIL);
      assertTrue(code.matches("[0-9]{6}"));
      assertNotNull(p.codeHash);
      assertNotEquals(code, p.codeHash);
      assertNotNull(s.getAttribute("OTP_CHALLENGE"));
    }

    @Test
    @DisplayName("IT-AUTH-20 - dữ liệu không hợp lệ: 400, không ghi DB, không gửi email")
    void it20() throws Exception {
      var mismatch = post("/api/auth/register", registration(PASSWORD, "thors124"), new MockHttpSession());
      error(mismatch, 400, "PASSWORD_CONFIRM", MSG_PASSWORD_CONFIRM);

      var shortPassword = post("/api/auth/register", registration("12345", "12345"), new MockHttpSession());
      error(shortPassword, 400, "PASSWORD", MSG_PASSWORD);

      var body = new HashMap<>(registration(PASSWORD, PASSWORD));
      body.put("identifier", "minh@thors");
      var badEmail = post("/api/auth/register", body, new MockHttpSession());
      error(badEmail, 400, "EMAIL", MSG_EMAIL);

      assertEquals(0, count("SELECT COUNT(*) FROM `user`"));
      assertEquals(0, count("SELECT COUNT(*) FROM audit_log"));
      assertTrue(mail.inbox.isEmpty());
    }

    @Test
    @DisplayName("IT-AUTH-21 - email đã có tài khoản: 409 EMAIL_IN_USE, không tạo thêm user")
    void it21() throws Exception {
      active("CUSTOMER", EMAIL);
      var r = post("/api/auth/register", registration(PASSWORD, PASSWORD), new MockHttpSession());
      error(r, 409, "EMAIL_IN_USE", MSG_EMAIL_IN_USE);
      assertEquals(1, count("SELECT COUNT(*) FROM `user`"));
      assertEquals(0, audits("OTP_SENT"));
      assertTrue(mail.inbox.isEmpty());
    }

    @Test
    @DisplayName("IT-AUTH-22 - gửi email thất bại: 503, hủy giao dịch (không còn user, audit, mã OTP)")
    void it22() throws Exception {
      mail.fail = true;
      var s = new MockHttpSession();
      var r = post("/api/auth/register", registration(PASSWORD, PASSWORD), s);
      error(r, 503, "DELIVERY_FAILED", MSG_DELIVERY_FAILED);
      assertEquals(0, count("SELECT COUNT(*) FROM `user`"));
      assertEquals(0, count("SELECT COUNT(*) FROM audit_log"));
      assertNull(s.getAttribute("OTP_CHALLENGE"));
    }

    @Test
    @DisplayName("IT-AUTH-23 - client gửi kèm role ADMIN: hệ thống vẫn tạo CUSTOMER")
    void it23() throws Exception {
      var body = new HashMap<String, Object>(registration(PASSWORD, PASSWORD));
      body.put("role", "ADMIN");
      var s = new MockHttpSession();
      assertEquals(200, post("/api/auth/register", body, s).getStatus());
      assertEquals(200, post("/api/auth/otp/verify", Map.of("code", mail.inbox.get(EMAIL)), s).getStatus());
      assertEquals("CUSTOMER", users.byIdentifier(EMAIL).orElseThrow().role());
    }

    @Test
    @DisplayName("IT-AUTH-24 - thiếu CSRF token: Spring Security chặn 403, không tạo user")
    void it24() throws Exception {
      var r = mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post("/api/auth/register")
                      .contentType(MediaType.APPLICATION_JSON)
                      .content(json.writeValueAsString(registration(PASSWORD, PASSWORD))))
              .andReturn().getResponse();
      error(r, 403, "FORBIDDEN", MSG_FORBIDDEN);
      assertEquals(0, count("SELECT COUNT(*) FROM `user`"));
    }
  }

  // ---------- Đăng ký: giai đoạn 2 ----------

  @Nested
  @Order(5)
  @TestMethodOrder(MethodOrderer.MethodName.class)
  @DisplayName("Đăng ký - giai đoạn 2: xác minh OTP (Đăng ký 2.1-2.18)")
  class RegisterVerify {
    @Test
    @DisplayName("IT-AUTH-25 - mã đúng: lúc này mới tạo tài khoản ACTIVE đã xác minh email, đăng nhập được")
    void it25() throws Exception {
      var s = registered();
      var r = post("/api/auth/otp/verify", Map.of("code", mail.inbox.get(EMAIL)), s);

      assertEquals(200, r.getStatus());
      assertEquals("REGISTER", body(r).get("context").asText());
      var a = users.byIdentifier(EMAIL).orElseThrow();
      assertEquals("ACTIVE", a.status());
      assertNotNull(a.emailVerifiedAt());
      assertEquals(1, audits("ACCOUNT_VERIFIED"));
      assertNull(s.getAttribute("OTP_CHALLENGE"));
      assertNull(s.getAttribute("PENDING_REGISTRATION"));
      login(EMAIL, PASSWORD);
    }

    @Test
    @DisplayName("IT-AUTH-26 - mã sai: 400 OTP_INVALID, tăng số lần sai, chưa tạo tài khoản")
    void it26() throws Exception {
      var s = registered();
      var r = post("/api/auth/otp/verify", Map.of("code", wrong(mail.inbox.get(EMAIL))), s);
      error(r, 400, "OTP_INVALID", MSG_OTP_INVALID);
      assertEquals(1, pending(s).attempts);
      assertEquals(0, count("SELECT COUNT(*) FROM `user`"));
      assertEquals(0, audits("ACCOUNT_VERIFIED"));
    }

    @Test
    @DisplayName("IT-AUTH-27 - sai 5 lần: hủy mã, khóa 15 phút, mã đúng nhập sau bị từ chối OTP_LOCKED")
    void it27() throws Exception {
      var s = registered();
      String correct = mail.inbox.get(EMAIL);
      MockHttpServletResponse last = null;
      for (int i = 0; i < 4; i++)
        error(post("/api/auth/otp/verify", Map.of("code", wrong(correct)), s), 400, "OTP_INVALID", MSG_OTP_INVALID);
      last = post("/api/auth/otp/verify", Map.of("code", wrong(correct)), s);
      error(last, 400, "OTP_LOCKED", MSG_OTP_LOCKED_NOW);
      assertEquals(5, pending(s).attempts);
      assertNull(pending(s).codeHash);
      var after = post("/api/auth/otp/verify", Map.of("code", correct), s);
      error(after, 400, "OTP_LOCKED", MSG_OTP_LOCKED_LATER);
      assertEquals(0, count("SELECT COUNT(*) FROM `user`"));
    }

    @Test
    @DisplayName("IT-AUTH-28 - mã hết hạn (quá 5 phút): 400 OTP_EXPIRED, không tạo tài khoản")
    void it28() throws Exception {
      var s = registered();
      pending(s).expiresAt = System.currentTimeMillis() - 60_000;
      var r = post("/api/auth/otp/verify", Map.of("code", mail.inbox.get(EMAIL)), s);
      error(r, 400, "OTP_EXPIRED", MSG_OTP_EXPIRED);
      assertEquals(0, count("SELECT COUNT(*) FROM `user`"));
      assertEquals(0, audits("ACCOUNT_VERIFIED"));
    }

    @Test
    @DisplayName("IT-AUTH-29 - mã đã dùng thành công: nhập lại lần 2 bị từ chối 400 OTP_CONTEXT")
    void it29() throws Exception {
      var s = registered();
      String code = mail.inbox.get(EMAIL);
      assertEquals(200, post("/api/auth/otp/verify", Map.of("code", code), s).getStatus());
      var again = post("/api/auth/otp/verify", Map.of("code", code), s);
      error(again, 400, "OTP_CONTEXT", MSG_OTP_CONTEXT);
      assertEquals(1, audits("ACCOUNT_VERIFIED"));
    }

    @Test
    @DisplayName("IT-AUTH-30 - gửi lại mã: trong 60 giây bị chặn; sau 60 giây mã cũ hết hiệu lực")
    void it30() throws Exception {
      var s = registered();
      String old = mail.inbox.get(EMAIL);
      var early = post("/api/auth/otp/resend", Map.of(), s);
      error(early, 429, "OTP_COOLDOWN", MSG_OTP_COOLDOWN);

      // lần gửi trước lùi về 61 giây trước (thời điểm gửi giữ trong phiên)
      var sent = pending(s).sentAt;
      sent.set(sent.size() - 1, System.currentTimeMillis() - 61_000);
      assertEquals(200, post("/api/auth/otp/resend", Map.of(), s).getStatus());
      String fresh = mail.inbox.get(EMAIL);
      assertEquals(2, pending(s).sentAt.size());
      if (!fresh.equals(old)) error(post("/api/auth/otp/verify", Map.of("code", old), s), 400, "OTP_INVALID", MSG_OTP_INVALID);
      assertEquals(200, post("/api/auth/otp/verify", Map.of("code", fresh), s).getStatus());
    }
  }

  // ---------- Ngoài sequence: đăng xuất, quên / đổi mật khẩu ----------

  @Nested
  @Order(6)
  @TestMethodOrder(MethodOrderer.MethodName.class)
  @DisplayName("Đăng xuất, quên mật khẩu và đổi mật khẩu (ngoài sequence Đăng nhập / Đăng ký)")
  class Passwords {
    @Test
    @DisplayName("IT-AUTH-31 - đăng xuất: hủy phiên, gọi /me sau đó trả 401")
    void it31() throws Exception {
      active("CUSTOMER", EMAIL);
      var s = login(EMAIL, PASSWORD);
      assertEquals(200, me(s).getStatus());
      var out = post("/api/auth/logout", Map.of(), s);
      assertEquals(200, out.getStatus());
      assertTrue(s.isInvalid(), "hủy session phía server");
      var cookie = out.getCookie("JSESSIONID");
      assertNotNull(cookie, "trả cookie xóa JSESSIONID");
      assertEquals(0, cookie.getMaxAge());
      signedOut(me(s));
    }

    @Test
    @DisplayName("IT-AUTH-32 - quên mật khẩu: OTP email → đặt mật khẩu mới → phiên cũ bị hủy")
    void it32() throws Exception {
      active("CUSTOMER", EMAIL);
      var old = login(EMAIL, PASSWORD);
      var s = new MockHttpSession();
      assertEquals(200, post("/api/auth/forgot-password", Map.of("identifier", EMAIL), s).getStatus());
      assertEquals(200, post("/api/auth/otp/verify", Map.of("code", mail.inbox.get(EMAIL)), s).getStatus());
      var r = post("/api/auth/reset-password", Map.of("password", "moi-123456", "confirmPassword", "moi-123456"), s);

      assertEquals(200, r.getStatus());
      assertEquals(1, audits("PASSWORD_RESET"));
      signedOut(me(old));
      error(post("/api/auth/login", Map.of("identifier", EMAIL, "password", PASSWORD), new MockHttpSession()), 401, "CREDENTIALS", MSG_CREDENTIALS);
      login(EMAIL, "moi-123456");
    }

    @Test
    @DisplayName("IT-AUTH-33 - quên mật khẩu với email không tồn tại: cùng câu trả lời, không gửi email")
    void it33() throws Exception {
      active("CUSTOMER", EMAIL);
      var known = post("/api/auth/forgot-password", Map.of("identifier", EMAIL), new MockHttpSession());
      mail.inbox.clear();
      var missing = post("/api/auth/forgot-password", Map.of("identifier", "khong-co@gmail.com"), new MockHttpSession());
      assertEquals(known.getStatus(), missing.getStatus());
      assertEquals(known.getContentAsString(), missing.getContentAsString());
      assertTrue(mail.inbox.isEmpty());
    }

    @Test
    @DisplayName("IT-AUTH-34 - đổi mật khẩu: sai mật khẩu hiện tại 400; đúng thì đổi và phải đăng nhập lại")
    void it34() throws Exception {
      active("CUSTOMER", EMAIL);
      var s = login(EMAIL, PASSWORD);
      var bad = post("/api/auth/change-password",
              Map.of("currentPassword", "sai-mat-khau", "password", "moi-123456", "confirmPassword", "moi-123456"), s);
      error(bad, 400, "PASSWORD_CURRENT", MSG_PASSWORD_CURRENT);

      var ok = post("/api/auth/change-password",
              Map.of("currentPassword", PASSWORD, "password", "moi-123456", "confirmPassword", "moi-123456"), s);
      assertEquals(200, ok.getStatus());
      assertEquals(1, audits("PASSWORD_CHANGE"));
      signedOut(me(s));
      login(EMAIL, "moi-123456");
    }
  }
}
