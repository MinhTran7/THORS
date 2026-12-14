package com.thors.module.auth.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.thors.common.ApiException;
import com.thors.config.OtpKeyProvider;
import com.thors.config.Settings;
import com.thors.integration.otp.OtpSender;
import com.thors.module.account.entity.Account;
import com.thors.module.account.repository.AccountRepository;
import com.thors.module.auth.entity.OtpChallenge;
import com.thors.module.auth.entity.PendingRegistration;
import com.thors.module.auth.repository.OtpRepository;
import java.time.Clock;
import java.time.LocalDateTime;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.mockito.ArgumentCaptor;

/**
 * Unit test cho OtpService theo sheet "OtpService" của Report-5.1_Unit Test v1.4:
 *  - OTP ĐĂNG KÝ: mã giữ trong PendingRegistration (session), chưa có tài khoản trong DB.
 *  - OTP lưu trong DB: kích hoạt tài khoản chưa xác minh khi đăng nhập (ACTIVATE) và đăng nhập Facebook lần đầu (FACEBOOK).
 * Repository và kênh gửi đều là mock. Cấu hình: hiệu lực 300 giây, gửi lại sau 60 giây, tối đa 5 lần gửi / giờ,
 * tối đa 5 lần nhập sai. Loại: N = Normal, A = Abnormal, B = Boundary.
 */
@DisplayName("OtpService Unit Test")
class OtpServiceTest {
  private static final String EMAIL = "minh@thors.vn";
  private static final String NEW_EMAIL = "minh.tran@gmail.com";
  private static final Settings SETTINGS =
      new Settings("http://localhost:3000", new Settings.Auth("k".repeat(32), 300, 60, 5), null, null, null, null);
  private static final String LOCKED_MSG = "Đã nhập sai OTP 5 lần. Vui lòng đợi hết 15 phút kể từ lần sai thứ 5 rồi gửi mã mới.";
  private static final String LOCK5_MSG = "Đã nhập sai OTP 5 lần. Mã đã bị hủy; vui lòng đợi 15 phút rồi gửi mã mới.";

  private OtpRepository codes;
  private AccountRepository users;
  private OtpSender sender;
  private OtpService service;

  /** Mã gửi qua email ở lần gửi gần nhất. */
  private String sentCode;
  /** Token và hash mà service lưu vào DB ở lần issue gần nhất. */
  private String token;
  private String hash;

  @BeforeEach
  void setUp() {
    codes = mock(OtpRepository.class);
    users = mock(AccountRepository.class);
    sender = mock(OtpSender.class);
    service = new OtpService(codes, users, sender, SETTINGS, new OtpKeyProvider(SETTINGS));
    when(sender.available("EMAIL")).thenReturn(true);
    doAnswer(i -> sentCode = i.getArgument(2)).when(sender).send(any(), any(), any(), anyInt());
    when(codes.create(anyInt(), any(), any(), any(), any())).thenAnswer(i -> i.getArgument(2));
  }

  private static Account account(String status, String email, long version) {
    return new Account(10, "CUSTOMER", "Trần Minh", "bcrypt:x", email, null, null, status, null, null, null, version, null);
  }

  private static LocalDateTime now() {
    return LocalDateTime.now(Clock.systemUTC());
  }

  private static long nowMs() {
    return System.currentTimeMillis();
  }

  private static ApiException fails(Executable call, int status, String code, String message) {
    var e = assertThrows(ApiException.class, call);
    assertEquals(status, e.status);
    assertEquals(code, e.code);
    assertEquals(message, e.getMessage());
    return e;
  }

  private static String other(String code) {
    return code.equals("000000") ? "111111" : "000000";
  }

  private static PendingRegistration pending() {
    return new PendingRegistration("Trần Minh", NEW_EMAIL, "bcrypt:thors123");
  }

  /** Gửi một mã (context) cho tài khoản id=10 chờ xác minh; ghi lại token và hash đã lưu DB. */
  private OtpChallenge issued(String context) {
    when(users.lock(10)).thenReturn(account("PENDING_VERIFICATION", EMAIL, 0));
    var challenge = service.issue(10, context, "EMAIL", false);
    var t = ArgumentCaptor.forClass(String.class);
    var h = ArgumentCaptor.forClass(String.class);
    verify(codes).create(eq(10), eq(context + "_EMAIL"), t.capture(), h.capture(), any());
    token = t.getValue();
    hash = h.getValue();
    return challenge;
  }

  /** Bản ghi OTP đang lưu trong DB cho mã vừa gửi. */
  private void storedCode(int attempts, LocalDateTime expires) {
    when(codes.lock(token, 10)).thenReturn(new OtpRepository.Code(token, 10, hash, expires, attempts));
  }

  // ------------------------------------------------------------------ requireAvailable

  @Nested
  @DisplayName("requireAvailable(String channel)")
  class RequireAvailable {
    @Test
    @DisplayName("UTC001 - N - dịch vụ email đã cấu hình")
    void utc001() {
      assertDoesNotThrow(() -> service.requireAvailable("EMAIL"));
    }

    @Test
    @DisplayName("UTC002 - A - dịch vụ email chưa cấu hình")
    void utc002() {
      when(sender.available("EMAIL")).thenReturn(false);
      fails(() -> service.requireAvailable("EMAIL"), 503, "DELIVERY_NOT_CONFIGURED", "Dịch vụ email OTP chưa được cấu hình.");
    }
  }

  // ------------------------------------------------------------------ issueRegistration

  @Nested
  @DisplayName("issueRegistration(PendingRegistration p) - đăng ký: gửi / gửi lại OTP")
  class IssueRegistration {
    @Test
    @DisplayName("UTC003 - N - gửi lần đầu: mã 6 chữ số, hiệu lực 300 giây, chỉ giữ mã đã băm")
    void utc003() {
      var p = pending();
      long before = nowMs();
      var c = service.issueRegistration(p);
      assertEquals(new OtpChallenge(p.token, 0, "REGISTER_EMAIL", "EMAIL", NEW_EMAIL, 0, "REGISTER"), c);
      verify(sender).send(eq("EMAIL"), eq(NEW_EMAIL), any(), eq(300));
      assertTrue(sentCode.matches("\\d{6}"));
      assertNotNull(p.codeHash);
      assertFalse(p.codeHash.contains(sentCode));
      assertEquals(0, p.attempts);
      assertEquals(1, p.sentAt.size());
      assertTrue(p.expiresAt >= before + 300_000L && p.expiresAt <= nowMs() + 300_000L);
      verifyNoInteractions(users, codes);
    }

    @Test
    @DisplayName("UTC004 - A - đang khóa 15 phút do nhập sai 5 lần")
    void utc004() {
      var p = pending();
      p.lockedUntil = nowMs() + 60_000L;
      fails(() -> service.issueRegistration(p), 429, "OTP_LOCKED", LOCKED_MSG);
      verify(sender, never()).send(any(), any(), any(), anyInt());
    }

    @Test
    @DisplayName("UTC005 - B - lần gửi trước mới cách 59 giây")
    void utc005() {
      var p = pending();
      p.sentAt.add(nowMs() - 59_000L);
      fails(() -> service.issueRegistration(p), 429, "OTP_COOLDOWN", "Vui lòng đợi 60 giây trước khi gửi lại OTP.");
      verify(sender, never()).send(any(), any(), any(), anyInt());
    }

    @Test
    @DisplayName("UTC006 - B - lần gửi trước đã cách 61 giây")
    void utc006() {
      var p = pending();
      p.sentAt.add(nowMs() - 61_000L);
      assertNotNull(service.issueRegistration(p));
      assertEquals(2, p.sentAt.size());
    }

    @Test
    @DisplayName("UTC007 - B - đã gửi 4 lần trong 1 giờ: lần thứ 5 vẫn gửi được")
    void utc007() {
      var p = pending();
      for (int i = 4; i >= 1; i--) p.sentAt.add(nowMs() - i * 120_000L);
      assertNotNull(service.issueRegistration(p));
      assertEquals(5, p.sentAt.size());
    }

    @Test
    @DisplayName("UTC008 - B - đã gửi 5 lần trong 1 giờ")
    void utc008() {
      var p = pending();
      for (int i = 5; i >= 1; i--) p.sentAt.add(nowMs() - i * 120_000L);
      fails(() -> service.issueRegistration(p), 429, "OTP_LIMIT", "Đã đạt giới hạn gửi OTP. Vui lòng thử lại sau.");
    }

    @Test
    @DisplayName("UTC009 - N - các lần gửi cũ hơn 1 giờ không còn bị đếm")
    void utc009() {
      var p = pending();
      for (int i = 5; i >= 1; i--) p.sentAt.add(nowMs() - 3_600_000L - i * 1000L);
      assertNotNull(service.issueRegistration(p));
      assertEquals(1, p.sentAt.size());
    }

    @Test
    @DisplayName("UTC010 - A - dịch vụ email chưa cấu hình")
    void utc010() {
      when(sender.available("EMAIL")).thenReturn(false);
      var p = pending();
      fails(() -> service.issueRegistration(p), 503, "DELIVERY_NOT_CONFIGURED", "Dịch vụ email OTP chưa được cấu hình.");
      verify(sender, never()).send(any(), any(), any(), anyInt());
    }

    @Test
    @DisplayName("UTC011 - A - máy chủ email lỗi: mã cũ giữ nguyên, không tính lần gửi")
    void utc011() {
      var p = pending();
      p.sentAt.add(nowMs() - 61_000L);
      p.codeHash = "ma-cu";
      p.token = "token-cu";
      doThrow(new ApiException(503, "DELIVERY_FAILED", "Chưa gửi được OTP. Vui lòng thử lại sau."))
          .when(sender).send(any(), any(), any(), anyInt());
      fails(() -> service.issueRegistration(p), 503, "DELIVERY_FAILED", "Chưa gửi được OTP. Vui lòng thử lại sau.");
      assertEquals("ma-cu", p.codeHash);
      assertEquals("token-cu", p.token);
      assertEquals(1, p.sentAt.size());
    }
  }

  // ------------------------------------------------------------------ verifyRegistration

  @Nested
  @DisplayName("verifyRegistration(PendingRegistration p, String value) - đăng ký: kiểm tra mã")
  class VerifyRegistration {
    private PendingRegistration sent() {
      var p = pending();
      service.issueRegistration(p);
      return p;
    }

    @Test
    @DisplayName("UTC012 - N - đúng mã: xác minh thành công, mã bị hủy")
    void utc012() {
      var p = sent();
      assertEquals(new OtpService.Check(true, "OK", "Xác minh thành công."), service.verifyRegistration(p, sentCode));
      assertNull(p.codeHash);
    }

    @Test
    @DisplayName("UTC013 - A - sai mã lần đầu")
    void utc013() {
      var p = sent();
      var r = service.verifyRegistration(p, other(sentCode));
      assertEquals(new OtpService.Check(false, "OTP_INVALID", "Mã OTP không đúng. Tối đa 5 lần thử."), r);
      assertEquals(1, p.attempts);
    }

    @Test
    @DisplayName("UTC014 - B - sai mã lần thứ 4")
    void utc014() {
      var p = sent();
      p.attempts = 3;
      assertEquals("OTP_INVALID", service.verifyRegistration(p, other(sentCode)).code());
      assertEquals(4, p.attempts);
    }

    @Test
    @DisplayName("UTC015 - B - sai mã lần thứ 5: hủy mã, khóa 15 phút")
    void utc015() {
      var p = sent();
      p.attempts = 4;
      long before = nowMs();
      assertEquals(new OtpService.Check(false, "OTP_LOCKED", LOCK5_MSG), service.verifyRegistration(p, other(sentCode)));
      assertNull(p.codeHash);
      assertTrue(p.lockedUntil >= before + 15 * 60_000L);
    }

    @Test
    @DisplayName("UTC016 - A - đang khóa 15 phút, nhập đúng mã cũng không nhận")
    void utc016() {
      var p = sent();
      p.lockedUntil = nowMs() + 60_000L;
      assertEquals(new OtpService.Check(false, "OTP_LOCKED", LOCKED_MSG), service.verifyRegistration(p, sentCode));
    }

    @Test
    @DisplayName("UTC017 - B - mã hết hạn 1 giây trước")
    void utc017() {
      var p = sent();
      p.expiresAt = nowMs() - 1000L;
      assertEquals(new OtpService.Check(false, "OTP_EXPIRED", "Mã đã hết hạn hoặc không còn hiệu lực."),
          service.verifyRegistration(p, sentCode));
    }

    @Test
    @DisplayName("UTC018 - B - mã còn hạn 1 giây")
    void utc018() {
      var p = sent();
      p.expiresAt = nowMs() + 1000L;
      assertTrue(service.verifyRegistration(p, sentCode).success());
    }

    @Test
    @DisplayName("UTC019 - A - không còn mã (đã dùng)")
    void utc019() {
      var p = sent();
      String code = sentCode;
      assertTrue(service.verifyRegistration(p, code).success());
      assertEquals("OTP_EXPIRED", service.verifyRegistration(p, code).code());
    }

    @Test
    @DisplayName("UTC020 - A - đã gửi lại mã mới, nhập mã của lần trước")
    void utc020() {
      var p = sent();
      String old = sentCode;
      p.sentAt.set(0, nowMs() - 61_000L);
      service.issueRegistration(p);
      assumeDifferent(old, sentCode);
      assertEquals("OTP_INVALID", service.verifyRegistration(p, old).code());
      assertEquals(1, p.attempts);
    }

    @Test
    @DisplayName("UTC021 - A - không nhập mã (null)")
    void utc021() {
      var p = sent();
      assertEquals("OTP_INVALID", service.verifyRegistration(p, null).code());
      assertEquals(1, p.attempts);
    }

    /** Hai lần gửi có thể trùng mã ngẫu nhiên (1/1.000.000): khi đó bỏ qua ca này. */
    private void assumeDifferent(String a, String b) {
      org.junit.jupiter.api.Assumptions.assumeFalse(a.equals(b));
    }
  }

  // ------------------------------------------------------------------ issue

  @Nested
  @DisplayName("issue(int userId, String context, String channel, boolean requireVerified)")
  class Issue {
    @Test
    @DisplayName("UTC022 - N - tài khoản chưa xác minh (ACTIVATE): gửi mã, DB chỉ lưu hash, hết hạn sau 300 giây")
    void utc022() {
      var before = now();
      var challenge = issued("ACTIVATE");
      assertTrue(sentCode.matches("\\d{6}"));
      assertNotEquals(sentCode, hash);
      assertEquals(new OtpChallenge(token, 10, "ACTIVATE_EMAIL", "EMAIL", EMAIL, 0, "ACTIVATE"), challenge);
      var expires = ArgumentCaptor.forClass(LocalDateTime.class);
      verify(codes).create(anyInt(), any(), any(), any(), expires.capture());
      assertFalse(expires.getValue().isBefore(before.plusSeconds(300)));
      assertTrue(expires.getValue().isBefore(now().plusSeconds(301)));
    }

    @Test
    @DisplayName("UTC023 - N - tài khoản tạo từ Facebook (FACEBOOK): gửi mã")
    void utc023() {
      assertEquals("FACEBOOK_EMAIL", issued("FACEBOOK").purpose());
    }

    @Test
    @DisplayName("UTC024 - A - kênh SMS không được hỗ trợ")
    void utc024() {
      fails(() -> service.issue(10, "ACTIVATE", "SMS", false), 400, "CHANNEL", "THORS chỉ hỗ trợ OTP qua email.");
      verifyNoInteractions(users);
    }

    @Test
    @DisplayName("UTC025 - A - tài khoản bị khóa")
    void utc025() {
      when(users.lock(10)).thenReturn(account("LOCKED", EMAIL, 0));
      fails(() -> service.issue(10, "ACTIVATE", "EMAIL", false), 403, "ACCOUNT_BLOCKED",
          "Tài khoản không thể thực hiện thao tác này.");
      verify(sender, never()).send(any(), any(), any(), anyInt());
    }

    @Test
    @DisplayName("UTC026 - A - tài khoản không có email")
    void utc026() {
      when(users.lock(10)).thenReturn(account("PENDING_VERIFICATION", null, 0));
      fails(() -> service.issue(10, "ACTIVATE", "EMAIL", false), 400, "CONTACT_UNVERIFIED",
          "Kênh này chưa được xác minh cho tài khoản.");
    }

    @Test
    @DisplayName("UTC027 - A - đang bị khóa 15 phút do nhập sai OTP 5 lần")
    void utc027() {
      when(users.lock(10)).thenReturn(account("PENDING_VERIFICATION", EMAIL, 0));
      when(codes.otpCoolingDown(10)).thenReturn(true);
      fails(() -> service.issue(10, "ACTIVATE", "EMAIL", false), 429, "OTP_LOCKED", LOCKED_MSG);
    }

    @Test
    @DisplayName("UTC028 - B - gửi lại khi mới qua 59 giây")
    void utc028() {
      when(users.lock(10)).thenReturn(account("PENDING_VERIFICATION", EMAIL, 0));
      when(codes.lastSent(10)).thenReturn(now().minusSeconds(59));
      fails(() -> service.issue(10, "ACTIVATE", "EMAIL", false), 429, "OTP_COOLDOWN",
          "Vui lòng đợi 60 giây trước khi gửi lại OTP.");
    }

    @Test
    @DisplayName("UTC029 - B - gửi lại khi đã qua 61 giây")
    void utc029() {
      when(users.lock(10)).thenReturn(account("PENDING_VERIFICATION", EMAIL, 0));
      when(codes.lastSent(10)).thenReturn(now().minusSeconds(61));
      assertNotNull(service.issue(10, "ACTIVATE", "EMAIL", false));
    }

    @Test
    @DisplayName("UTC030 - B - đã gửi đủ 5 lần trong giờ")
    void utc030() {
      when(users.lock(10)).thenReturn(account("PENDING_VERIFICATION", EMAIL, 0));
      when(codes.sentLastHour(10)).thenReturn(5);
      fails(() -> service.issue(10, "ACTIVATE", "EMAIL", false), 429, "OTP_LIMIT",
          "Đã đạt giới hạn gửi OTP. Vui lòng thử lại sau.");
    }

    @Test
    @DisplayName("UTC031 - A - dịch vụ email chưa cấu hình: không lưu mã")
    void utc031() {
      when(users.lock(10)).thenReturn(account("PENDING_VERIFICATION", EMAIL, 0));
      when(sender.available("EMAIL")).thenReturn(false);
      fails(() -> service.issue(10, "ACTIVATE", "EMAIL", false), 503, "DELIVERY_NOT_CONFIGURED",
          "Kênh gửi OTP chưa được cấu hình.");
      verify(codes, never()).create(anyInt(), any(), any(), any(), any());
    }
  }

  // ------------------------------------------------------------------ verify

  @Nested
  @DisplayName("verify(OtpChallenge challenge, String value)")
  class Verify {
    @Test
    @DisplayName("UTC032 - N - đúng mã kích hoạt (ACTIVATE): đánh dấu đã dùng, kích hoạt tài khoản")
    void utc032() {
      var challenge = issued("ACTIVATE");
      storedCode(0, now().plusSeconds(300));
      assertEquals(new OtpService.Check(true, "OK", "Xác minh thành công."), service.verify(challenge, sentCode));
      verify(codes).used(any());
      verify(users).verify(10, "EMAIL", true);
      verify(users).audit(10, "ACCOUNT_VERIFIED", 10, "EMAIL");
    }

    @Test
    @DisplayName("UTC033 - N - đúng mã Facebook (FACEBOOK): đánh dấu đã dùng, không tự kích hoạt")
    void utc033() {
      var challenge = issued("FACEBOOK");
      storedCode(0, now().plusSeconds(300));
      assertTrue(service.verify(challenge, sentCode).success());
      verify(codes).used(any());
      verify(users, never()).verify(anyInt(), any(), anyBoolean());
    }

    @Test
    @DisplayName("UTC034 - A - sai mã lần đầu")
    void utc034() {
      var challenge = issued("ACTIVATE");
      storedCode(0, now().plusSeconds(300));
      assertEquals(new OtpService.Check(false, "OTP_INVALID", "Mã OTP không đúng. Tối đa 5 lần thử."),
          service.verify(challenge, other(sentCode)));
      verify(codes).wrong(any());
      verify(codes, never()).used(any());
    }

    @Test
    @DisplayName("UTC035 - B - sai mã lần thứ 5: hủy mã")
    void utc035() {
      var challenge = issued("ACTIVATE");
      storedCode(4, now().plusSeconds(300));
      assertEquals(new OtpService.Check(false, "OTP_LOCKED", LOCK5_MSG), service.verify(challenge, other(sentCode)));
      verify(codes).wrong(any());
    }

    @Test
    @DisplayName("UTC036 - B - đã sai đủ 5 lần, nhập đúng cũng không nhận")
    void utc036() {
      var challenge = issued("ACTIVATE");
      storedCode(5, now().plusSeconds(300));
      assertEquals("OTP_EXPIRED", service.verify(challenge, sentCode).code());
      verify(codes, never()).used(any());
    }

    @Test
    @DisplayName("UTC037 - B - mã đã quá hạn 1 giây")
    void utc037() {
      var challenge = issued("ACTIVATE");
      storedCode(0, now().minusSeconds(1));
      assertEquals(new OtpService.Check(false, "OTP_EXPIRED", "Mã đã hết hạn hoặc không còn hiệu lực."),
          service.verify(challenge, sentCode));
    }

    @Test
    @DisplayName("UTC038 - B - mã còn hạn 1 giây")
    void utc038() {
      var challenge = issued("ACTIVATE");
      storedCode(0, now().plusSeconds(1));
      assertTrue(service.verify(challenge, sentCode).success());
      verify(users).audit(10, "ACCOUNT_VERIFIED", 10, "EMAIL");
    }

    @Test
    @DisplayName("UTC039 - A - mã không còn trong DB")
    void utc039() {
      var challenge = issued("ACTIVATE");
      when(codes.lock(token, 10)).thenReturn(null);
      assertEquals("OTP_EXPIRED", service.verify(challenge, sentCode).code());
    }

    @Test
    @DisplayName("UTC040 - A - đang bị khóa 15 phút")
    void utc040() {
      var challenge = issued("ACTIVATE");
      when(codes.otpCoolingDown(10)).thenReturn(true);
      assertEquals(new OtpService.Check(false, "OTP_LOCKED", LOCKED_MSG), service.verify(challenge, sentCode));
      verify(codes, never()).lock(any(), anyInt());
    }

    @Test
    @DisplayName("UTC041 - A - đã đổi mật khẩu sau khi gửi mã (authVersion khác)")
    void utc041() {
      var challenge = issued("ACTIVATE");
      storedCode(0, now().plusSeconds(300));
      when(users.lock(10)).thenReturn(account("PENDING_VERIFICATION", EMAIL, 1));
      assertEquals("OTP_EXPIRED", service.verify(challenge, sentCode).code());
    }

    @Test
    @DisplayName("UTC042 - A - email tài khoản đã đổi sau khi gửi mã")
    void utc042() {
      var challenge = issued("ACTIVATE");
      storedCode(0, now().plusSeconds(300));
      when(users.lock(10)).thenReturn(account("PENDING_VERIFICATION", "khac@thors.vn", 0));
      assertEquals("OTP_EXPIRED", service.verify(challenge, sentCode).code());
    }

    @Test
    @DisplayName("UTC043 - A - tài khoản bị khóa trong lúc chờ nhập mã")
    void utc043() {
      var challenge = issued("ACTIVATE");
      storedCode(0, now().plusSeconds(300));
      when(users.lock(10)).thenReturn(account("LOCKED", EMAIL, 0));
      assertEquals(new OtpService.Check(false, "ACCOUNT_BLOCKED", "Tài khoản không thể thực hiện thao tác này."),
          service.verify(challenge, sentCode));
    }

    @Test
    @DisplayName("UTC044 - A - không nhập mã (null)")
    void utc044() {
      var challenge = issued("ACTIVATE");
      storedCode(0, now().plusSeconds(300));
      assertEquals("OTP_INVALID", service.verify(challenge, null).code());
      verify(codes).wrong(any());
    }
  }
}
