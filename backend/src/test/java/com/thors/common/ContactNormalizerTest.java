package com.thors.common;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;

/**
 * Unit test cho ContactNormalizer (kiểm tra dữ liệu nhập ở backend) theo sheet "ContactNormalizer"
 * của Report-5.1_Unit Test v1.4: email khi đăng nhập, email / mật khẩu / họ tên khi đăng ký.
 * Ca newEmail có tên miền thật (gmail.com, gmail.co) cần máy test có mạng để tra bản ghi MX.
 * Loại: N = Normal, A = Abnormal, B = Boundary.
 */
@DisplayName("ContactNormalizer Unit Test")
class ContactNormalizerTest {

  /** Gọi call, bắt buộc ném ApiException 400 với đúng code và câu báo. */
  private static void fails(Executable call, String code, String message) {
    var e = assertThrows(ApiException.class, call);
    assertEquals(400, e.status);
    assertEquals(code, e.code);
    assertEquals(message, e.getMessage());
  }

  private static final String EMAIL_BAD = "Email không hợp lệ.";
  private static final String FORMAT = "Email chưa đúng định dạng, ví dụ: ten@gmail.com.";
  private static final String MIX = "Mật khẩu phải có cả chữ và số.";
  private static final String NAME_BAD = "Họ tên chỉ gồm chữ cái, không có số hay ký tự đặc biệt.";

  @Nested
  @DisplayName("email(String value) - email khi đăng nhập")
  class Email {
    @Test
    @DisplayName("UTC001 - N - email hợp lệ được giữ nguyên")
    void utc001() {
      assertEquals("minh@thors.vn", ContactNormalizer.email("minh@thors.vn"));
    }

    @Test
    @DisplayName("UTC002 - N - bỏ khoảng trắng đầu/cuối và đổi chữ thường")
    void utc002() {
      assertEquals("minh@thors.vn", ContactNormalizer.email("  Minh@THORS.vn  "));
    }

    @Test
    @DisplayName("UTC003 - A - email null")
    void utc003() {
      fails(() -> ContactNormalizer.email(null), "EMAIL", EMAIL_BAD);
    }

    @Test
    @DisplayName("UTC004 - A - thiếu ký tự @")
    void utc004() {
      fails(() -> ContactNormalizer.email("minh.thors.vn"), "EMAIL", EMAIL_BAD);
    }

    @Test
    @DisplayName("UTC005 - A - có khoảng trắng ở giữa")
    void utc005() {
      fails(() -> ContactNormalizer.email("minh tran@thors.vn"), "EMAIL", EMAIL_BAD);
    }

    @Test
    @DisplayName("UTC006 - A - thiếu đuôi tên miền")
    void utc006() {
      fails(() -> ContactNormalizer.email("minh@thors"), "EMAIL", EMAIL_BAD);
    }

    @Test
    @DisplayName("UTC007 - A - chuỗi rỗng")
    void utc007() {
      fails(() -> ContactNormalizer.email(""), "EMAIL", EMAIL_BAD);
    }

    @Test
    @DisplayName("UTC008 - A - có 2 dấu @")
    void utc008() {
      fails(() -> ContactNormalizer.email("minh@@thors.vn"), "EMAIL", EMAIL_BAD);
    }

    @Test
    @DisplayName("UTC009 - B - email dài đúng 100 ký tự")
    void utc009() {
      String e = "a".repeat(91) + "@thors.vn";
      assertEquals(100, e.length());
      assertEquals(e, ContactNormalizer.email(e));
    }

    @Test
    @DisplayName("UTC010 - B - email dài 101 ký tự")
    void utc010() {
      fails(() -> ContactNormalizer.email("a".repeat(92) + "@thors.vn"), "EMAIL", "Email quá dài.");
    }
  }

  @Nested
  @DisplayName("newEmail(String value) - email khi đăng ký")
  class NewEmail {
    @Test
    @DisplayName("UTC011 - N - bỏ khoảng trắng, đổi chữ thường, tên miền nhận được email")
    void utc011() {
      assertEquals("minh.tran@gmail.com", ContactNormalizer.newEmail("  Minh.Tran@Gmail.com "));
    }

    @Test
    @DisplayName("UTC012 - A - email null")
    void utc012() {
      fails(() -> ContactNormalizer.newEmail(null), "EMAIL", "Nhập email.");
    }

    @Test
    @DisplayName("UTC013 - A - chỉ có dấu cách")
    void utc013() {
      fails(() -> ContactNormalizer.newEmail("   "), "EMAIL", "Nhập email.");
    }

    @Test
    @DisplayName("UTC014 - A - có dấu cách ở giữa")
    void utc014() {
      fails(() -> ContactNormalizer.newEmail("minh tran@gmail.com"), "EMAIL", "Email không được có khoảng trắng.");
    }

    @Test
    @DisplayName("UTC015 - A - 2 dấu chấm liền nhau")
    void utc015() {
      fails(() -> ContactNormalizer.newEmail("minh..tran@gmail.com"), "EMAIL",
          "Email không được có hai dấu chấm liền nhau.");
    }

    @Test
    @DisplayName("UTC016 - A - mở đầu bằng dấu chấm")
    void utc016() {
      fails(() -> ContactNormalizer.newEmail(".minh@gmail.com"), "EMAIL", FORMAT);
    }

    @Test
    @DisplayName("UTC017 - A - có chữ có dấu")
    void utc017() {
      fails(() -> ContactNormalizer.newEmail("trần@gmail.com"), "EMAIL", FORMAT);
    }

    @Test
    @DisplayName("UTC018 - B - đuôi tên miền chỉ 1 chữ")
    void utc018() {
      fails(() -> ContactNormalizer.newEmail("minh@gmail.c"), "EMAIL", FORMAT);
    }

    @Test
    @DisplayName("UTC019 - B - phần trước @ đúng 64 ký tự")
    void utc019() {
      String e = "a".repeat(64) + "@gmail.com";
      assertEquals(e, ContactNormalizer.newEmail(e));
    }

    @Test
    @DisplayName("UTC020 - B - phần trước @ 65 ký tự")
    void utc020() {
      fails(() -> ContactNormalizer.newEmail("a".repeat(65) + "@gmail.com"), "EMAIL", "Phần trước @ tối đa 64 ký tự.");
    }

    @Test
    @DisplayName("UTC021 - B - email dài 101 ký tự")
    void utc021() {
      String e = "a".repeat(91) + "@gmail.com";
      assertEquals(101, e.length());
      fails(() -> ContactNormalizer.newEmail(e), "EMAIL", "Email tối đa 100 ký tự.");
    }

    @Test
    @DisplayName("UTC022 - A - tên miền khai báo không nhận email (gmail.co)")
    void utc022() {
      fails(() -> ContactNormalizer.newEmail("minh@gmail.co"), "EMAIL",
          "Tên miền @gmail.co không nhận được email. Vui lòng kiểm tra lại địa chỉ email.");
    }
  }

  @Nested
  @DisplayName("password(String p) - mật khẩu mới khi đăng ký")
  class Password {
    @Test
    @DisplayName("UTC023 - N - mật khẩu hợp lệ 'Thors@2026'")
    void utc023() {
      assertDoesNotThrow(() -> ContactNormalizer.password("Thors@2026"));
    }

    @Test
    @DisplayName("UTC024 - A - mật khẩu null")
    void utc024() {
      fails(() -> ContactNormalizer.password(null), "PASSWORD", "Nhập mật khẩu.");
    }

    @Test
    @DisplayName("UTC025 - A - 8 dấu cách")
    void utc025() {
      fails(() -> ContactNormalizer.password("        "), "PASSWORD", "Mật khẩu không được có khoảng trắng.");
    }

    @Test
    @DisplayName("UTC026 - A - có dấu cách ở giữa")
    void utc026() {
      fails(() -> ContactNormalizer.password("thors 123"), "PASSWORD", "Mật khẩu không được có khoảng trắng.");
    }

    @Test
    @DisplayName("UTC027 - B - 7 ký tự")
    void utc027() {
      fails(() -> ContactNormalizer.password("thors12"), "PASSWORD", "Mật khẩu cần ít nhất 8 ký tự.");
    }

    @Test
    @DisplayName("UTC028 - B - đúng 8 ký tự")
    void utc028() {
      assertDoesNotThrow(() -> ContactNormalizer.password("thors123"));
    }

    @Test
    @DisplayName("UTC029 - B - đúng 64 ký tự")
    void utc029() {
      assertDoesNotThrow(() -> ContactNormalizer.password("a".repeat(63) + "1"));
    }

    @Test
    @DisplayName("UTC030 - B - 65 ký tự")
    void utc030() {
      fails(() -> ContactNormalizer.password("a".repeat(64) + "1"), "PASSWORD", "Mật khẩu tối đa 64 ký tự.");
    }

    @Test
    @DisplayName("UTC031 - A - chỉ có chữ")
    void utc031() {
      fails(() -> ContactNormalizer.password("thorsabc"), "PASSWORD", MIX);
    }

    @Test
    @DisplayName("UTC032 - A - chỉ có số")
    void utc032() {
      fails(() -> ContactNormalizer.password("12345678"), "PASSWORD", MIX);
    }

    @Test
    @DisplayName("UTC033 - B - 26 ký tự có dấu = đúng 72 byte")
    void utc033() {
      String p = "ệ".repeat(23) + "123";
      assertEquals(72, p.getBytes(java.nio.charset.StandardCharsets.UTF_8).length);
      assertDoesNotThrow(() -> ContactNormalizer.password(p));
    }

    @Test
    @DisplayName("UTC034 - B - 25 ký tự có dấu = 73 byte")
    void utc034() {
      String p = "ệ".repeat(24) + "1";
      assertEquals(73, p.getBytes(java.nio.charset.StandardCharsets.UTF_8).length);
      fails(() -> ContactNormalizer.password(p), "PASSWORD",
          "Mật khẩu có nhiều chữ có dấu nên bị quá dài. Hãy bớt chữ có dấu hoặc rút ngắn mật khẩu.");
    }
  }

  @Nested
  @DisplayName("personName(String n) - họ tên khi đăng ký")
  class PersonName {
    @Test
    @DisplayName("UTC035 - N - bỏ khoảng trắng đầu/cuối, gộp khoảng trắng giữa")
    void utc035() {
      assertEquals("Trần Minh", ContactNormalizer.personName("  Trần   Minh  "));
    }

    @Test
    @DisplayName("UTC036 - A - họ tên null")
    void utc036() {
      fails(() -> ContactNormalizer.personName(null), "NAME", "Nhập họ tên.");
    }

    @Test
    @DisplayName("UTC037 - A - chỉ có dấu cách")
    void utc037() {
      fails(() -> ContactNormalizer.personName("   "), "NAME", "Nhập họ tên.");
    }

    @Test
    @DisplayName("UTC038 - B - 1 ký tự")
    void utc038() {
      fails(() -> ContactNormalizer.personName("A"), "NAME", "Họ tên cần ít nhất 2 ký tự.");
    }

    @Test
    @DisplayName("UTC039 - B - 2 ký tự")
    void utc039() {
      assertEquals("An", ContactNormalizer.personName("An"));
    }

    @Test
    @DisplayName("UTC040 - B - 100 ký tự")
    void utc040() {
      assertEquals("a".repeat(100), ContactNormalizer.personName("a".repeat(100)));
    }

    @Test
    @DisplayName("UTC041 - B - 101 ký tự")
    void utc041() {
      fails(() -> ContactNormalizer.personName("a".repeat(101)), "NAME", "Họ tên tối đa 100 ký tự.");
    }

    @Test
    @DisplayName("UTC042 - A - có số")
    void utc042() {
      fails(() -> ContactNormalizer.personName("Minh 123"), "NAME", NAME_BAD);
    }

    @Test
    @DisplayName("UTC043 - A - có ký tự đặc biệt")
    void utc043() {
      fails(() -> ContactNormalizer.personName("Minh@Tran"), "NAME", NAME_BAD);
    }
  }
}
