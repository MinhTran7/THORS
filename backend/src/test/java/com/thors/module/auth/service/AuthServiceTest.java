package com.thors.module.auth.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.thors.common.ApiException;
import com.thors.module.account.entity.Account;
import com.thors.module.account.repository.AccountRepository;
import com.thors.module.account.repository.PasswordChangeRequirementRepository;
import com.thors.module.auth.dto.AuthRequests.Register;
import com.thors.module.auth.entity.PendingRegistration;
import com.thors.module.auth.repository.OtpRepository;
import com.thors.module.notification.service.NotificationPublisher;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.springframework.security.crypto.password.PasswordEncoder;

/**
 * Unit test cho AuthService theo sheet "AuthService" của Report-5.1_Unit Test v1.4, lập từ sequence diagram
 * Đăng ký (bước 1: kiểm tra dữ liệu, chưa ghi DB; bước 2: nhập đúng OTP mới tạo tài khoản) và Đăng nhập bằng email.
 * Mọi phụ thuộc (AccountRepository, OtpRepository, OtpService, thông báo) là mock, không dùng DB.
 * Email đăng ký dùng gmail.com thật nên cần máy test có mạng (tra bản ghi MX).
 * Loại: N = Normal, A = Abnormal, B = Boundary.
 */
@DisplayName("AuthService Unit Test")
class AuthServiceTest {
  private static final String NEW_EMAIL = "minh.tran@gmail.com";
  private static final String EMAIL = "minh@thors.vn";
  private static final String HASH = "bcrypt:thors123";

  private AccountRepository users;
  private OtpRepository codes;
  private OtpService otp;
  private AuthService service;

  /** Mã hóa giả: "bcrypt:" + mật khẩu, để test không phụ thuộc BCrypt thật. */
  private final PasswordEncoder passwords =
      new PasswordEncoder() {
        public String encode(CharSequence raw) {
          return "bcrypt:" + raw;
        }

        public boolean matches(CharSequence raw, String hash) {
          return ("bcrypt:" + raw).equals(hash);
        }
      };

  @BeforeEach
  void setUp() {
    users = mock(AccountRepository.class);
    codes = mock(OtpRepository.class);
    otp = mock(OtpService.class);
    service = new AuthService(users, passwords, codes, otp, mock(NotificationPublisher.class),
        mock(PasswordChangeRequirementRepository.class));
  }

  private static Account account(int id, String email, String status, String hash) {
    return new Account(id, "CUSTOMER", "Trần Minh", hash, email, null, null, status, null, null, null, 0, null);
  }

  /** Tài khoản có trong DB: byIdentifier tìm thấy và lock trả lại chính nó. */
  private void stored(Account a) {
    when(users.byIdentifier(a.email())).thenReturn(Optional.of(a));
    when(users.lock(a.id())).thenReturn(a);
  }

  /** Gọi call, bắt buộc ném ApiException đúng mã HTTP, mã lỗi và đúng nguyên văn câu báo. */
  private static ApiException fails(Executable call, int status, String code, String message) {
    var e = assertThrows(ApiException.class, call);
    assertEquals(status, e.status);
    assertEquals(code, e.code);
    assertEquals(message, e.getMessage());
    return e;
  }

  private static Register register(String name, String email, String password, String confirm) {
    return new Register(name, email, password, confirm);
  }

  private static Register valid() {
    return register("Trần Minh", NEW_EMAIL, "thors123", "thors123");
  }

  private static PendingRegistration pending() {
    return new PendingRegistration("Trần Minh", NEW_EMAIL, HASH);
  }

  // ------------------------------------------------------------------ startRegistration

  @Nested
  @DisplayName("startRegistration(Register r) - đăng ký bước 1")
  class Start {
    @Test
    @DisplayName("UTC001 - N - dữ liệu hợp lệ: chưa ghi DB, giữ họ tên + email chuẩn hóa + mật khẩu đã mã hóa")
    void utc001() {
      when(users.byIdentifier(NEW_EMAIL)).thenReturn(Optional.empty());
      var p = service.startRegistration(register(" Trần   Minh ", " Minh.Tran@Gmail.com ", "thors123", "thors123"));
      assertEquals("Trần Minh", p.name);
      assertEquals(NEW_EMAIL, p.email);
      assertEquals(HASH, p.passwordHash);
      verify(otp).requireAvailable("EMAIL");
      verify(users, never()).create(any(), any(), any(), any(), any(), any(), any(), any(), anyBoolean());
    }

    @Test
    @DisplayName("UTC002 - A - mật khẩu xác nhận không khớp")
    void utc002() {
      var e = fails(() -> service.startRegistration(register("Trần Minh", NEW_EMAIL, "thors123", "thors124")),
          400, "PASSWORD_CONFIRM", "Mật khẩu xác nhận không khớp.");
      assertEquals("Mật khẩu xác nhận không khớp.", e.getMessage());
      verifyNoInteractions(users);
    }

    @Test
    @DisplayName("UTC003 - A - không nhập ô xác nhận mật khẩu")
    void utc003() {
      fails(() -> service.startRegistration(register("Trần Minh", NEW_EMAIL, "thors123", null)), 400, "PASSWORD_CONFIRM", "Mật khẩu xác nhận không khớp.");
      verifyNoInteractions(users);
    }

    @Test
    @DisplayName("UTC004 - B - mật khẩu 7 ký tự")
    void utc004() {
      var e = fails(() -> service.startRegistration(register("Trần Minh", NEW_EMAIL, "thors12", "thors12")), 400, "PASSWORD", "Mật khẩu cần ít nhất 8 ký tự.");
      assertEquals("Mật khẩu cần ít nhất 8 ký tự.", e.getMessage());
      verifyNoInteractions(users);
    }

    @Test
    @DisplayName("UTC005 - A - email có 2 dấu chấm liền nhau")
    void utc005() {
      var e = fails(() -> service.startRegistration(register("Trần Minh", "minh..tran@gmail.com", "thors123", "thors123")),
          400, "EMAIL", "Email không được có hai dấu chấm liền nhau.");
      assertEquals("Email không được có hai dấu chấm liền nhau.", e.getMessage());
      verifyNoInteractions(users);
    }

    @Test
    @DisplayName("UTC006 - A - họ tên có số")
    void utc006() {
      var e = fails(() -> service.startRegistration(register("Minh 123", NEW_EMAIL, "thors123", "thors123")), 400, "NAME", "Họ tên chỉ gồm chữ cái, không có số hay ký tự đặc biệt.");
      assertEquals("Họ tên chỉ gồm chữ cái, không có số hay ký tự đặc biệt.", e.getMessage());
      verifyNoInteractions(users);
    }

    @Test
    @DisplayName("UTC007 - A - dịch vụ email OTP chưa cấu hình")
    void utc007() {
      doThrow(new ApiException(503, "DELIVERY_NOT_CONFIGURED", "Dịch vụ email OTP chưa được cấu hình."))
          .when(otp).requireAvailable("EMAIL");
      fails(() -> service.startRegistration(valid()), 503, "DELIVERY_NOT_CONFIGURED", "Dịch vụ email OTP chưa được cấu hình.");
      verifyNoInteractions(users);
    }

    @Test
    @DisplayName("UTC008 - A - email đã có tài khoản ACTIVE")
    void utc008() {
      stored(account(10, NEW_EMAIL, "ACTIVE", HASH));
      var e = fails(() -> service.startRegistration(valid()), 409, "EMAIL_IN_USE", "Email đã được sử dụng.");
      assertEquals("Email đã được sử dụng.", e.getMessage());
    }

    @Test
    @DisplayName("UTC009 - A - email đã có tài khoản LOCKED")
    void utc009() {
      stored(account(10, NEW_EMAIL, "LOCKED", HASH));
      fails(() -> service.startRegistration(valid()), 409, "EMAIL_IN_USE", "Email đã được sử dụng.");
    }

    @Test
    @DisplayName("UTC010 - N - email có tài khoản cũ chưa xác minh: vẫn cho đăng ký lại, chưa sửa tài khoản cũ")
    void utc010() {
      stored(account(10, NEW_EMAIL, "PENDING_VERIFICATION", "bcrypt:old"));
      var p = service.startRegistration(valid());
      assertEquals(NEW_EMAIL, p.email);
      verify(users, never()).password(anyInt(), any(), anyBoolean());
      verify(users, never()).name(anyInt(), any());
    }
  }

  // ------------------------------------------------------------------ completeRegistration

  @Nested
  @DisplayName("completeRegistration(PendingRegistration p) - đăng ký bước 2")
  class Complete {
    @Test
    @DisplayName("UTC011 - N - nhập đúng OTP, email chưa có tài khoản: tạo CUSTOMER ACTIVE đã xác minh email")
    void utc011() {
      var created = account(11, NEW_EMAIL, "ACTIVE", HASH);
      when(users.byIdentifier(NEW_EMAIL)).thenReturn(Optional.empty());
      when(users.create("CUSTOMER", "Trần Minh", HASH, NEW_EMAIL, null, "ACTIVE", null, null, true)).thenReturn(created);
      assertSame(created, service.completeRegistration(pending()));
      verify(users).audit(11, "ACCOUNT_VERIFIED", 11, "EMAIL");
    }

    @Test
    @DisplayName("UTC012 - N - email có tài khoản cũ chưa xác minh: ghi đè họ tên, mật khẩu rồi kích hoạt")
    void utc012() {
      var old = account(10, NEW_EMAIL, "PENDING_VERIFICATION", "bcrypt:old");
      stored(old);
      assertSame(old, service.completeRegistration(pending()));
      verify(users).name(10, "Trần Minh");
      verify(users).password(10, HASH, true);
      verify(users).verify(10, "EMAIL", true);
      verify(users).audit(10, "ACCOUNT_VERIFIED", 10, "EMAIL");
      verify(users, never()).create(any(), any(), any(), any(), any(), any(), any(), any(), anyBoolean());
    }

    @Test
    @DisplayName("UTC013 - A - trong lúc chờ OTP email đã được đăng ký xong")
    void utc013() {
      stored(account(10, NEW_EMAIL, "ACTIVE", HASH));
      fails(() -> service.completeRegistration(pending()), 409, "EMAIL_IN_USE", "Email đã được sử dụng.");
      verify(users, never()).create(any(), any(), any(), any(), any(), any(), any(), any(), anyBoolean());
    }
  }

  // ------------------------------------------------------------------ authenticate

  @Nested
  @DisplayName("authenticate(String identifier, String password) - đăng nhập bằng email")
  class Authenticate {
    private static final String CRED = "Email hoặc mật khẩu không đúng. Nếu đã sai 5 lần liên tiếp, vui lòng đợi 15 phút.";

    @Test
    @DisplayName("UTC014 - N - đúng email + mật khẩu, tài khoản ACTIVE")
    void utc014() {
      stored(account(10, EMAIL, "ACTIVE", HASH));
      assertEquals(10, service.authenticate(EMAIL, "thors123").id());
      verify(codes).loginSuccess(10);
    }

    @Test
    @DisplayName("UTC015 - N - email viết hoa + khoảng trắng vẫn đăng nhập được")
    void utc015() {
      stored(account(10, EMAIL, "ACTIVE", HASH));
      assertEquals(10, service.authenticate("  MINH@thors.VN ", "thors123").id());
      verify(codes).loginSuccess(10);
    }

    @Test
    @DisplayName("UTC016 - N - tài khoản chưa xác minh email đúng mật khẩu vẫn trả về")
    void utc016() {
      stored(account(10, EMAIL, "PENDING_VERIFICATION", HASH));
      assertTrue(service.authenticate(EMAIL, "thors123").pending());
      verify(codes).loginSuccess(10);
    }

    @Test
    @DisplayName("UTC017 - A - sai mật khẩu: 401 và ghi 1 lần sai")
    void utc017() {
      stored(account(10, EMAIL, "ACTIVE", HASH));
      var e = fails(() -> service.authenticate(EMAIL, "sai-mat-khau"), 401, "CREDENTIALS", "Email hoặc mật khẩu không đúng. Nếu đã sai 5 lần liên tiếp, vui lòng đợi 15 phút.");
      assertEquals(CRED, e.getMessage());
      verify(codes).loginFailure(10);
    }

    @Test
    @DisplayName("UTC018 - A - email chưa có tài khoản: cùng lỗi 401, không ghi lần sai")
    void utc018() {
      when(users.byIdentifier(EMAIL)).thenReturn(Optional.empty());
      var e = fails(() -> service.authenticate(EMAIL, "thors123"), 401, "CREDENTIALS", "Email hoặc mật khẩu không đúng. Nếu đã sai 5 lần liên tiếp, vui lòng đợi 15 phút.");
      assertEquals(CRED, e.getMessage());
      verify(codes, never()).loginFailure(anyInt());
    }

    @Test
    @DisplayName("UTC019 - A - tài khoản chỉ đăng nhập Google (password_hash='!GOOGLE_ONLY')")
    void utc019() {
      stored(account(10, EMAIL, "ACTIVE", "!GOOGLE_ONLY"));
      fails(() -> service.authenticate(EMAIL, "!GOOGLE_ONLY"), 401, "CREDENTIALS", "Email hoặc mật khẩu không đúng. Nếu đã sai 5 lần liên tiếp, vui lòng đợi 15 phút.");
      verify(codes).loginFailure(10);
    }

    @Test
    @DisplayName("UTC020 - A - đúng mật khẩu nhưng đang bị khóa 15 phút")
    void utc020() {
      stored(account(10, EMAIL, "ACTIVE", HASH));
      when(codes.loginCoolingDown(10)).thenReturn(true);
      var e = fails(() -> service.authenticate(EMAIL, "thors123"), 429, "LOGIN_COOLDOWN", "Đã nhập sai mật khẩu 5 lần. Vui lòng đợi hết 15 phút kể từ lần sai thứ 5.");
      assertEquals("Đã nhập sai mật khẩu 5 lần. Vui lòng đợi hết 15 phút kể từ lần sai thứ 5.", e.getMessage());
      verify(codes, never()).loginSuccess(anyInt());
    }

    @Test
    @DisplayName("UTC021 - A - sai mật khẩu khi đang bị khóa: 401, không đếm thêm lần sai")
    void utc021() {
      stored(account(10, EMAIL, "ACTIVE", HASH));
      when(codes.loginCoolingDown(10)).thenReturn(true);
      fails(() -> service.authenticate(EMAIL, "sai-mat-khau"), 401, "CREDENTIALS", "Email hoặc mật khẩu không đúng. Nếu đã sai 5 lần liên tiếp, vui lòng đợi 15 phút.");
      verify(codes, never()).loginFailure(anyInt());
    }

    @Test
    @DisplayName("UTC022 - A - đúng mật khẩu nhưng tài khoản LOCKED")
    void utc022() {
      stored(account(10, EMAIL, "LOCKED", HASH));
      var e = fails(() -> service.authenticate(EMAIL, "thors123"), 403, "ACCOUNT_BLOCKED", "Tài khoản đã bị khóa hoặc vô hiệu hóa.");
      assertEquals("Tài khoản đã bị khóa hoặc vô hiệu hóa.", e.getMessage());
    }

    @Test
    @DisplayName("UTC023 - A - đúng mật khẩu nhưng tài khoản DISABLED")
    void utc023() {
      stored(account(10, EMAIL, "DISABLED", HASH));
      fails(() -> service.authenticate(EMAIL, "thors123"), 403, "ACCOUNT_BLOCKED", "Tài khoản đã bị khóa hoặc vô hiệu hóa.");
    }

    @Test
    @DisplayName("UTC024 - B - mật khẩu null được coi như chuỗi rỗng")
    void utc024() {
      stored(account(10, EMAIL, "ACTIVE", HASH));
      fails(() -> service.authenticate(EMAIL, null), 401, "CREDENTIALS", "Email hoặc mật khẩu không đúng. Nếu đã sai 5 lần liên tiếp, vui lòng đợi 15 phút.");
      verify(codes).loginFailure(10);
    }

    @Test
    @DisplayName("UTC025 - A - mật khẩu sai chữ hoa / thường")
    void utc025() {
      stored(account(10, EMAIL, "ACTIVE", HASH));
      fails(() -> service.authenticate(EMAIL, "THORS123"), 401, "CREDENTIALS", "Email hoặc mật khẩu không đúng. Nếu đã sai 5 lần liên tiếp, vui lòng đợi 15 phút.");
      verify(codes).loginFailure(10);
    }

    @Test
    @DisplayName("UTC026 - A - email sai dạng: 400, không tra tài khoản")
    void utc026() {
      var e = fails(() -> service.authenticate("minh.thors.vn", "thors123"), 400, "EMAIL", "Email không hợp lệ.");
      assertEquals("Email không hợp lệ.", e.getMessage());
      verifyNoInteractions(users);
    }
  }
}
