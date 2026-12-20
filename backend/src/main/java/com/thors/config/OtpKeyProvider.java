package com.thors.config;

import java.security.SecureRandom;
import java.util.HexFormat;
import org.springframework.stereotype.Component;

/**
 * KHÓA BÍ MẬT ĐỂ TẠO HMAC CỦA MÃ OTP (OtpService.hash).
 * Lấy từ thors.auth.otp-secret (ít nhất 32 ký tự). Để trống thì tự sinh khóa ngẫu nhiên lúc khởi động:
 * khi đó khởi động lại server thì mọi mã OTP đã gửi trước đó đều không dùng được nữa.
 */
@Component
public class OtpKeyProvider {
  private final String value;
  /**
   * Đọc khóa từ cấu hình, hoặc sinh khóa ngẫu nhiên 32 byte nếu để trống.
   *
   * @param settings cấu hình (thors.auth.otp-secret)
   * @throws IllegalStateException nếu khóa cấu hình ngắn hơn 32 ký tự (server không khởi động)
   */
  public OtpKeyProvider(Settings settings) {
    String configured=settings.auth().otpSecret();
    if (configured==null || configured.isBlank()) {
      byte[] random=new byte[32];
      new SecureRandom().nextBytes(random);
      value=HexFormat.of().formatHex(random);
    } else {
      if (configured.length()<32)
        throw new IllegalStateException("thors.auth.otp-secret cần ít nhất 32 ký tự; để trống để dùng khóa ngẫu nhiên cho phiên chạy hiện tại.");
      value=configured;
    }
  }
  /** @return khóa bí mật đang dùng */
  public String value() { return value; }
}
