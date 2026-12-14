package com.thors.module.auth.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.thors.common.ApiException;
import com.thors.module.account.entity.Account;
import com.thors.module.account.repository.AccountRepository;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;

/**
 * Unit test cho GoogleAccountService theo sheet "GoogleAccountService" của Report-5.1_Unit Test v1.4, lập từ
 * sequence diagram Đăng nhập - Google (bước 2.8 – 2.18). Chỉ luồng đăng nhập (linkUser = null), không gồm liên
 * kết Google từ trang hồ sơ. AccountRepository là mock.
 * Loại: N = Normal, A = Abnormal, B = Boundary.
 */
@DisplayName("GoogleAccountService Unit Test")
class GoogleAccountServiceTest {
  private static final String SUB = "g-123";
  private static final String EMAIL = "minh@gmail.com";
  private static final String BLOCKED = "Tài khoản chưa kích hoạt hoặc đã bị khóa.";

  private AccountRepository users;
  private GoogleAccountService service;

  @BeforeEach
  void setUp() {
    users = mock(AccountRepository.class);
    service = new GoogleAccountService(users);
    when(users.byGoogle(any())).thenReturn(Optional.empty());
    when(users.byIdentifier(any())).thenReturn(Optional.empty());
    when(users.googleKey(any())).thenAnswer(i -> "key-" + i.getArgument(0));
  }

  private static Account account(String status, String googleKey) {
    return new Account(10, "CUSTOMER", "Trần Minh", "bcrypt:x", EMAIL, null, null, status, null, null, googleKey, 0, null);
  }

  /** Google id đã liên kết với tài khoản a. */
  private void linked(String sub, Account a) {
    when(users.byGoogle(sub)).thenReturn(Optional.of(a));
  }

  /** Email đã có tài khoản a (chưa liên kết Google này). */
  private void byEmail(Account a) {
    when(users.byIdentifier(EMAIL)).thenReturn(Optional.of(a));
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

  private Account login(String sub, String email, String name, boolean verified) {
    return service.resolve(sub, email, name, verified, null, null);
  }

  private void noCreate() {
    verify(users, never()).create(any(), any(), any(), any(), any(), any(), any(), any(), anyBoolean());
  }

  @Nested
  @DisplayName("resolve(subject, email, name, verified, linkUser=null, linkVersion=null) - đăng nhập Google")
  class Resolve {
    @Test
    @DisplayName("UTC001 - N - Google đã liên kết tài khoản ACTIVE: trả tài khoản đó")
    void utc001() {
      var a = account("ACTIVE", "key-" + SUB);
      linked(SUB, a);
      assertSame(a, login(SUB, EMAIL, "Trần Minh", true));
      noCreate();
    }

    @Test
    @DisplayName("UTC002 - A - Google chưa xác minh email")
    void utc002() {
      fails(() -> login(SUB, EMAIL, "Trần Minh", false), 400, "GOOGLE_EMAIL", "Google chưa xác minh email.");
      verify(users, never()).byGoogle(any());
    }

    @Test
    @DisplayName("UTC003 - A - Google id rỗng")
    void utc003() {
      fails(() -> login("", EMAIL, "Trần Minh", true), 400, "GOOGLE_EMAIL", "Google chưa xác minh email.");
    }

    @Test
    @DisplayName("UTC004 - B - Google id dài 256 ký tự")
    void utc004() {
      fails(() -> login("1".repeat(256), EMAIL, "Trần Minh", true), 400, "GOOGLE_EMAIL", "Google chưa xác minh email.");
    }

    @Test
    @DisplayName("UTC005 - B - Google id dài 255 ký tự đã liên kết: đăng nhập được")
    void utc005() {
      String sub = "1".repeat(255);
      var a = account("ACTIVE", "key-" + sub);
      linked(sub, a);
      assertSame(a, login(sub, EMAIL, "Trần Minh", true));
    }

    @Test
    @DisplayName("UTC006 - A - Google đã liên kết tài khoản LOCKED")
    void utc006() {
      linked(SUB, account("LOCKED", "key-" + SUB));
      fails(() -> login(SUB, EMAIL, "Trần Minh", true), 403, "ACCOUNT_BLOCKED", BLOCKED);
    }

    @Test
    @DisplayName("UTC007 - A - Google đã liên kết tài khoản DISABLED")
    void utc007() {
      linked(SUB, account("DISABLED", "key-" + SUB));
      fails(() -> login(SUB, EMAIL, "Trần Minh", true), 403, "ACCOUNT_BLOCKED", BLOCKED);
    }

    @Test
    @DisplayName("UTC008 - N - email đã có tài khoản ACTIVE: tự liên kết Google, xác minh email")
    void utc008() {
      var a = account("ACTIVE", null);
      byEmail(a);
      assertSame(a, login(SUB, EMAIL, "Trần Minh", true));
      verify(users).linkGoogle(10, SUB);
      verify(users).verify(10, "EMAIL", false);
      noCreate();
    }

    @Test
    @DisplayName("UTC009 - N - email có tài khoản chờ xác minh: liên kết Google và kích hoạt")
    void utc009() {
      byEmail(account("PENDING_VERIFICATION", null));
      login(SUB, EMAIL, "Trần Minh", true);
      verify(users).linkGoogle(10, SUB);
      verify(users).verify(10, "EMAIL", true);
    }

    @Test
    @DisplayName("UTC010 - A - email có tài khoản LOCKED: không liên kết")
    void utc010() {
      byEmail(account("LOCKED", null));
      fails(() -> login(SUB, EMAIL, "Trần Minh", true), 403, "ACCOUNT_BLOCKED", BLOCKED);
      verify(users, never()).linkGoogle(anyInt(), any());
    }

    @Test
    @DisplayName("UTC011 - A - tài khoản của email đã liên kết Google khác")
    void utc011() {
      byEmail(account("ACTIVE", "key-g-999"));
      fails(() -> login(SUB, EMAIL, "Trần Minh", true), 409, "GOOGLE_ALREADY_LINKED", "Tài khoản đã liên kết Google khác.");
      verify(users, never()).linkGoogle(anyInt(), any());
    }

    @Test
    @DisplayName("UTC012 - N - email mới: tạo tài khoản CUSTOMER ACTIVE không có mật khẩu, liên kết Google")
    void utc012() {
      var created = account("ACTIVE", "key-" + SUB);
      when(users.create("CUSTOMER", "Trần Minh", "!GOOGLE_ONLY", EMAIL, null, "ACTIVE", null, SUB, true)).thenReturn(created);
      assertSame(created, login(SUB, EMAIL, "Trần Minh", true));
    }

    @Test
    @DisplayName("UTC013 - B - email mới, Google không gửi tên: họ tên = email")
    void utc013() {
      login(SUB, EMAIL, null, true);
      verify(users).create("CUSTOMER", EMAIL, "!GOOGLE_ONLY", EMAIL, null, "ACTIVE", null, SUB, true);
    }

    @Test
    @DisplayName("UTC014 - N - email viết hoa + khoảng trắng được chuẩn hóa rồi mới tìm")
    void utc014() {
      var a = account("ACTIVE", null);
      byEmail(a);
      assertSame(a, login(SUB, " Minh@Gmail.COM ", "Trần Minh", true));
      verify(users).byIdentifier(EMAIL);
      noCreate();
    }
  }
}
