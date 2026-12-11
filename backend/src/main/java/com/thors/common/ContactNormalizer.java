package com.thors.common;

import java.util.Locale;

public final class ContactNormalizer {
  private ContactNormalizer() {}

  // Kiểm tra + chuẩn hóa email (kiểm tra dữ liệu nhập lần 2 ở backend, sau Yup ở frontend):
  // phải có dạng xxx@yyy.zzz, bỏ khoảng trắng đầu/cuối, đổi chữ thường, tối đa 100 ký tự. Sai → 400 EMAIL.
  public static String email(String value) {
    if (value == null || !value.trim().matches("^[^\\s@]+@[^\\s@]+\\.[^\\s@]+$"))
      throw new ApiException(400, "EMAIL", "Email không hợp lệ.");
    String e = value.trim().toLowerCase(Locale.ROOT);
    if (e.length() > 100) throw new ApiException(400, "EMAIL", "Email quá dài.");
    return e;
  }

  // Email ở mọi bước sắp GỬI OTP — đăng ký, quên mật khẩu, kích hoạt tài khoản, hoàn tất Facebook
  // (kiểm tra lần 2, sau Yup ở frontend): luật phổ biến như các app khác —
  // phần trước @ gồm chữ không dấu, số, . _ % + - (không mở/đóng bằng dấu chấm, tối đa 64 ký tự),
  // tên miền có đuôi từ 2 chữ cái, không khoảng trắng, không 2 dấu chấm liền nhau, tối đa 100 ký tự.
  // Đăng nhập và các chỗ khác vẫn dùng email() để không chặn tài khoản cũ.
  public static String newEmail(String value) {
    String e = value == null ? "" : value.trim().toLowerCase(Locale.ROOT);
    if (e.isEmpty()) throw new ApiException(400, "EMAIL", "Nhập email.");
    if (e.length() > 100) throw new ApiException(400, "EMAIL", "Email tối đa 100 ký tự.");
    if (e.matches(".*\\s.*")) throw new ApiException(400, "EMAIL", "Email không được có khoảng trắng.");
    if (e.contains("..")) throw new ApiException(400, "EMAIL", "Email không được có hai dấu chấm liền nhau.");
    if (e.split("@", -1)[0].length() > 64) throw new ApiException(400, "EMAIL", "Phần trước @ tối đa 64 ký tự.");
    if (!e.matches("[a-z0-9](?:[a-z0-9._%+-]*[a-z0-9])?@(?:[a-z0-9](?:[a-z0-9-]*[a-z0-9])?\\.)+[a-z]{2,}"))
      throw new ApiException(400, "EMAIL", "Email chưa đúng định dạng, ví dụ: ten@gmail.com.");
    String domain = e.substring(e.indexOf('@') + 1);
    // null = chưa tra được DNS → cho qua và không nhớ kết quả (lần sau tra lại)
    if (Boolean.FALSE.equals(MAIL_DOMAINS.computeIfAbsent(domain, ContactNormalizer::receivesMail)))
      throw new ApiException(400, "EMAIL",
              "Tên miền @" + domain + " không nhận được email. Vui lòng kiểm tra lại địa chỉ email.");
    return e;
  }

  // Kết quả tra DNS theo tên miền, nhớ lại để lần sau không phải tra nữa
  private static final java.util.Map<String, Boolean> MAIL_DOMAINS = new java.util.concurrent.ConcurrentHashMap<>();

  /**
   * Tên miền có nhận email không: tra bản ghi MX trong DNS (như các app khác vẫn làm).
   *  - Tên miền không tồn tại, không có MX, hoặc MX rỗng "." (vd gmail.co tự khai báo không nhận mail) → false.
   *  - Không tra được (mất mạng, DNS chậm) → null = cho qua, để không chặn nhầm người dùng; OTP vẫn là bước xác minh cuối.
   * Chỉ biết được tên miền có hộp thư hay không; hộp thư cụ thể có tồn tại không thì chỉ OTP mới xác nhận được.
   */
  private static Boolean receivesMail(String domain) {
    var env = new java.util.Hashtable<String, String>();
    env.put("java.naming.factory.initial", "com.sun.jndi.dns.DnsContextFactory");
    env.put("com.sun.jndi.dns.timeout.initial", "2000");
    env.put("com.sun.jndi.dns.timeout.retries", "1");
    try {
      var ctx = new javax.naming.directory.InitialDirContext(env);
      try {
        var mx = ctx.getAttributes(domain, new String[] {"MX"}).get("MX");
        if (mx == null) return false;
        for (int i = 0; i < mx.size(); i++) {
          String[] parts = String.valueOf(mx.get(i)).trim().split("\\s+");
          String host = parts[parts.length - 1];
          if (!host.equals(".") && !host.isEmpty()) return true;
        }
        return false;
      } finally {
        ctx.close();
      }
    } catch (javax.naming.NameNotFoundException notFound) {
      return false;
    } catch (javax.naming.NamingException unreachable) {
      return null;
    }
  }

  public static String optionalEmail(String value) {
    return value == null || value.isBlank() ? null : email(value);
  }

  public static final String PHONE_RULE = "Số điện thoại gồm 10 chữ số, bắt đầu bằng 0.";

  /**
   * Số điện thoại người dùng nhập vào tài khoản: đúng 10 chữ số, bắt đầu bằng 0 (cho phép khoảng trắng,
   * dấu chấm, gạch ngang khi gõ). Trả về dạng 0xxxxxxxxx để lưu; trống = null. Việc so trùng / đăng nhập
   * vẫn dùng {@link #phone} để nhận cả số cũ đã lưu dạng +84.
   */
  public static String phoneInput(String value) {
    if (value == null || value.isBlank()) return null;
    String p = value.trim().replaceAll("[ .\\-]", "");
    if (!p.matches("0\\d{9}")) throw new ApiException(400, "PHONE", PHONE_RULE);
    return p;
  }

  public static String channel(String value) {
    return identifier(value).contains("@") ? "EMAIL" : "SMS";
  }

  public static String phone(String value) {
    if (value == null || value.isBlank()) return null;
    String p = value.trim().replaceAll("[ \u002d()]", "");
    if (p.startsWith("0")) p = "+84" + p.substring(1);
    if (p.startsWith("84")) p = "+" + p;
    // Số VN đủ 10 chữ số: 0 + 9 số, hoặc +84 thay cho số 0 (+84 + 9 số)
    if (!p.matches("\\+84[0-9]{9}"))
      throw new ApiException(
              400, "PHONE", "Số điện thoại gồm 10 chữ số, bắt đầu bằng 0.");
    return p;
  }

  public static String identifier(String value) {
    if (value == null || value.isBlank())
      throw new ApiException(400, "IDENTIFIER", "Nhập email hoặc số điện thoại.");
    return value.contains("@") ? email(value) : phone(value);
  }

  // Mật khẩu MỚI (đăng ký, đặt lại, đổi mật khẩu, tạo / đặt lại tài khoản người nhà) - kiểm tra lần 2 sau Yup ở
  // frontend (features/auth/validation.js), cùng thứ tự câu báo: 8–64 ký tự, có ít nhất 1 chữ cái và 1 chữ số,
  // không có khoảng trắng (trước đây "   123" - 3 dấu cách + 123 - vẫn đặt được). Đăng nhập không dùng luật này
  // nên mật khẩu cũ không đạt luật mới vẫn đăng nhập được.
  public static void password(String p) {
    if (p == null || p.isEmpty()) throw new ApiException(400, "PASSWORD", "Nhập mật khẩu.");
    if (p.codePoints().anyMatch(Character::isWhitespace))
      throw new ApiException(400, "PASSWORD", "Mật khẩu không được có khoảng trắng.");
    if (p.length() < 8) throw new ApiException(400, "PASSWORD", "Mật khẩu cần ít nhất 8 ký tự.");
    if (p.length() > 64) throw new ApiException(400, "PASSWORD", "Mật khẩu tối đa 64 ký tự.");
    if (p.codePoints().noneMatch(Character::isLetter) || p.chars().noneMatch(c -> c >= '0' && c <= '9'))
      throw new ApiException(400, "PASSWORD", "Mật khẩu phải có cả chữ và số.");
    // BCrypt chỉ dùng 72 byte đầu; chữ có dấu chiếm 2–3 byte nên mật khẩu nhiều chữ có dấu sẽ vượt giới hạn.
    if (p.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > 72)
      throw new ApiException(400, "PASSWORD",
              "Mật khẩu có nhiều chữ có dấu nên bị quá dài. Hãy bớt chữ có dấu hoặc rút ngắn mật khẩu.");
  }

  public static String name(String n) {
    if (n == null || n.isBlank() || n.trim().length() > 100)
      throw new ApiException(400, "NAME", "Họ tên cần 1–100 ký tự.");
    return n.trim();
  }

  // Họ tên khi khách tự ĐĂNG KÝ (kiểm tra lần 2, sau Yup ở frontend): 2–100 ký tự, chỉ chữ cái
  // (có dấu tiếng Việt). Khoảng trắng thừa giữa các chữ tự gộp còn 1, không báo lỗi.
  // Google/Facebook/tài khoản nội bộ vẫn dùng name().
  public static String personName(String n) {
    String v = n == null ? "" : n.replaceAll("\\s+", " ").trim();
    if (v.isEmpty()) throw new ApiException(400, "NAME", "Nhập họ tên.");
    if (v.length() < 2) throw new ApiException(400, "NAME", "Họ tên cần ít nhất 2 ký tự.");
    if (v.length() > 100) throw new ApiException(400, "NAME", "Họ tên tối đa 100 ký tự.");
    if (!v.matches("[\\p{L}\\p{M} ]+"))
      throw new ApiException(400, "NAME", "Họ tên chỉ gồm chữ cái, không có số hay ký tự đặc biệt.");
    return v;
  }
}
