package com.thors.module.auth.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.thors.common.ApiException;
import com.thors.module.account.entity.Account;
import com.thors.module.account.repository.AccountRepository;
import com.thors.module.auth.entity.OtpChallenge;
import com.thors.module.auth.service.FacebookAccountService.Pending;
import java.time.LocalDateTime;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;

/**
 * Unit test cho FacebookAccountService theo sheet "FacebookAccountService" của Report-5.1_Unit Test v1.4, lập từ
 * sequence diagram Đăng nhập - Facebook (bước 3.8 – 3.33). Chỉ luồng đăng nhập (p.actor = null), không gồm liên kết
 * Facebook từ trang hồ sơ. AccountRepository và OtpService là mock. Email mới dùng gmail.com nên cần máy test có mạng.
 * Loại: N = Normal, A = Abnormal, B = Boundary.
 */
@DisplayName("FacebookAccountService Unit Test")
class FacebookAccountServiceTest {
  private static final String SUB = "1001";
  private static final String EMAIL = "minh.fb@gmail.com";
  private static final String PENDING_HASH = "!FACEBOOK_PENDING:fb-1001";
  private static final String EXPIRED = "Phiên Facebook đã hết hạn. Vui lòng bắt đầu lại.";

  private AccountRepository users;
  private OtpService otp;
  private FacebookAccountService service;

  @BeforeEach
  void setUp() {
    users = mock(AccountRepository.class);
    otp = mock(OtpService.class);
    service = new FacebookAccountService(users, otp);
    when(users.byFacebook(any())).thenReturn(Optional.empty());
    when(users.byIdentifier(any())).thenReturn(Optional.empty());
    when(users.facebookKey(any())).thenAnswer(i -> "fb-" + i.getArgument(0));
  }

  private static Pending pending(String subject, String name) {
    return new Pending(subject, name, null, null, System.currentTimeMillis() + 600_000L);
  }

  private static Pending p() {
    return pending(SUB, "Trần Minh");
  }

  private static Account account(int id, String status, String hash, LocalDateTime verifiedAt) {
    return new Account(id, "CUSTOMER", "Trần Minh", hash, EMAIL, null, null, status, null, verifiedAt, null, 0, null);
  }

  /** Tài khoản a có trong DB: lock / byId trả lại chính nó. */
  private void stored(Account a) {
    when(users.lock(a.id())).thenReturn(a);
    when(users.byId(a.id())).thenReturn(Optional.of(a));
  }

  private static ApiException fails(Executable call, int status, String code, String message) {
    var e = assertThrows(ApiException.class, call);
    assertEquals(status, e.status);
    assertEquals(code, e.code);
    assertEquals(message, e.getMessage());
    return e;
  }

  private static OtpChallenge challenge(int user, String context) {
    return new OtpChallenge("token", user, context + "_EMAIL", "EMAIL", EMAIL, 0, context);
  }

  // ------------------------------------------------------------------ login

  @Nested
  @DisplayName("login(Pending p) - tìm tài khoản đã liên kết Facebook")
  class Login {
    @Test
    @DisplayName("UTC001 - N - đã liên kết tài khoản ACTIVE, email đã xác minh: trả tài khoản")
    void utc001() {
      var a = account(20, "ACTIVE", "!FACEBOOK_ONLY", LocalDateTime.now());
      when(users.byFacebook(SUB)).thenReturn(Optional.of(a));
      stored(a);
      assertSame(a, service.login(p()));
    }

    @Test
    @DisplayName("UTC002 - N - chưa liên kết: trả null để chuyển sang trang nhập email")
    void utc002() {
      assertNull(service.login(p()));
    }

    @Test
    @DisplayName("UTC003 - A - đã liên kết tài khoản LOCKED")
    void utc003() {
      var a = account(20, "LOCKED", "!FACEBOOK_ONLY", LocalDateTime.now());
      when(users.byFacebook(SUB)).thenReturn(Optional.of(a));
      stored(a);
      fails(() -> service.login(p()), 403, "ACCOUNT_BLOCKED", "Tài khoản chưa kích hoạt hoặc đã bị khóa.");
    }

    @Test
    @DisplayName("UTC004 - A - đã liên kết tài khoản ACTIVE nhưng email chưa xác minh")
    void utc004() {
      var a = account(20, "ACTIVE", "bcrypt:x", null);
      when(users.byFacebook(SUB)).thenReturn(Optional.of(a));
      stored(a);
      fails(() -> service.login(p()), 403, "FACEBOOK_EMAIL_REQUIRED", "Hãy đăng nhập THORS và xác minh email trước.");
    }

    @Test
    @DisplayName("UTC005 - A - không có thông tin Facebook trong session")
    void utc005() {
      fails(() -> service.login(null), 400, "FACEBOOK_EXPIRED", EXPIRED);
    }

    @Test
    @DisplayName("UTC006 - B - thông tin Facebook hết hạn 1 giây trước")
    void utc006() {
      var old = new Pending(SUB, "Trần Minh", null, null, System.currentTimeMillis() - 1000L);
      fails(() -> service.login(old), 400, "FACEBOOK_EXPIRED", EXPIRED);
    }

    @Test
    @DisplayName("UTC007 - A - Facebook id không hợp lệ")
    void utc007() {
      fails(() -> service.login(pending("abc", "Trần Minh")), 400, "FACEBOOK_FAILED", "Thông tin Facebook không hợp lệ.");
    }
  }

  // ------------------------------------------------------------------ send

  @Nested
  @DisplayName("send(Pending p, String enteredEmail) - nhập email, tạo tài khoản chờ xác minh, gửi OTP")
  class Send {
    @Test
    @DisplayName("UTC008 - N - email mới: tạo CUSTOMER chờ xác minh rồi gửi OTP")
    void utc008() {
      var created = account(20, "PENDING_VERIFICATION", PENDING_HASH, null);
      when(users.create("CUSTOMER", "Trần Minh", PENDING_HASH, EMAIL, null, "PENDING_VERIFICATION", null, null, false))
          .thenReturn(created);
      var c = challenge(20, "FACEBOOK");
      when(otp.issue(20, "FACEBOOK", "EMAIL", false)).thenReturn(c);
      assertSame(c, service.send(p(), EMAIL));
    }

    @Test
    @DisplayName("UTC009 - B - Facebook không gửi tên: họ tên 'Khách hàng Facebook'")
    void utc009() {
      when(users.create(any(), any(), any(), any(), any(), any(), any(), any(), anyBoolean()))
          .thenReturn(account(20, "PENDING_VERIFICATION", PENDING_HASH, null));
      service.send(pending(SUB, ""), EMAIL);
      verify(users).create("CUSTOMER", "Khách hàng Facebook", PENDING_HASH, EMAIL, null, "PENDING_VERIFICATION", null, null, false);
      verify(otp).issue(20, "FACEBOOK", "EMAIL", false);
    }

    @Test
    @DisplayName("UTC010 - N - tài khoản chờ của chính Facebook này: không tạo mới, gửi OTP")
    void utc010() {
      var a = account(20, "PENDING_VERIFICATION", PENDING_HASH, null);
      when(users.byIdentifier(EMAIL)).thenReturn(Optional.of(a));
      stored(a);
      service.send(p(), EMAIL);
      verify(users, never()).create(any(), any(), any(), any(), any(), any(), any(), any(), anyBoolean());
      verify(otp).issue(20, "FACEBOOK", "EMAIL", false);
    }

    @Test
    @DisplayName("UTC011 - A - email đã có tài khoản THORS: không gửi OTP")
    void utc011() {
      var a = account(10, "ACTIVE", "bcrypt:x", LocalDateTime.now());
      when(users.byIdentifier(EMAIL)).thenReturn(Optional.of(a));
      stored(a);
      fails(() -> service.send(p(), EMAIL), 409, "FACEBOOK_LINK_REQUIRED",
          "Email đã có tài khoản THORS. Hãy đăng nhập tài khoản đó rồi liên kết Facebook trong hồ sơ.");
      verifyNoInteractions(otp);
    }

    @Test
    @DisplayName("UTC012 - A - email có 2 dấu chấm liền nhau: không tạo tài khoản")
    void utc012() {
      fails(() -> service.send(p(), "minh..fb@gmail.com"), 400, "EMAIL", "Email không được có hai dấu chấm liền nhau.");
      verify(users, never()).create(any(), any(), any(), any(), any(), any(), any(), any(), anyBoolean());
    }
  }

  // ------------------------------------------------------------------ finish

  @Nested
  @DisplayName("finish(Pending p, OtpChallenge c, String code) - nhập OTP, kích hoạt và liên kết Facebook")
  class Finish {
    private Account waiting() {
      var a = account(20, "PENDING_VERIFICATION", PENDING_HASH, null);
      stored(a);
      return a;
    }

    @Test
    @DisplayName("UTC013 - N - đúng mã: liên kết Facebook, kích hoạt, ghi FACEBOOK_EMAIL_VERIFIED")
    void utc013() {
      var a = waiting();
      var c = challenge(20, "FACEBOOK");
      when(otp.verify(c, "123456")).thenReturn(new OtpService.Check(true, "OK", "Xác minh thành công."));
      var r = service.finish(p(), c, "123456");
      assertTrue(r.check().success());
      assertSame(a, r.account());
      verify(users).linkFacebook(20, SUB);
      verify(users).verify(20, "EMAIL", true);
      verify(users).password(20, "!FACEBOOK_ONLY", false);
      verify(users).audit(20, "FACEBOOK_EMAIL_VERIFIED", 20, "EMAIL");
    }

    @Test
    @DisplayName("UTC014 - A - sai mã: không liên kết, không kích hoạt")
    void utc014() {
      waiting();
      var c = challenge(20, "FACEBOOK");
      when(otp.verify(c, "000000"))
          .thenReturn(new OtpService.Check(false, "OTP_INVALID", "Mã OTP không đúng. Tối đa 5 lần thử."));
      var r = service.finish(p(), c, "000000");
      assertEquals("OTP_INVALID", r.check().code());
      assertNull(r.account());
      verify(users, never()).linkFacebook(anyInt(), any());
      verify(users, never()).verify(anyInt(), any(), anyBoolean());
    }

    @Test
    @DisplayName("UTC015 - A - chưa gửi mã OTP")
    void utc015() {
      fails(() -> service.finish(p(), null, "123456"), 400, "OTP_CONTEXT", "Hãy gửi mã OTP trước.");
    }

    @Test
    @DisplayName("UTC016 - A - mã đang chờ là mã đăng ký thường")
    void utc016() {
      fails(() -> service.finish(p(), challenge(20, "REGISTER"), "123456"), 400, "OTP_CONTEXT", "Hãy gửi mã OTP trước.");
    }

    @Test
    @DisplayName("UTC017 - A - tài khoản không còn chờ xác minh")
    void utc017() {
      stored(account(20, "ACTIVE", PENDING_HASH, null));
      fails(() -> service.finish(p(), challenge(20, "FACEBOOK"), "123456"), 400, "FACEBOOK_EXPIRED",
          "Yêu cầu đăng ký không còn hiệu lực.");
      verifyNoInteractions(otp);
    }

    @Test
    @DisplayName("UTC018 - A - thông tin Facebook trong session đã hết hạn")
    void utc018() {
      var old = new Pending(SUB, "Trần Minh", null, null, System.currentTimeMillis() - 1000L);
      fails(() -> service.finish(old, challenge(20, "FACEBOOK"), "123456"), 400, "FACEBOOK_EXPIRED", EXPIRED);
    }
  }
}
