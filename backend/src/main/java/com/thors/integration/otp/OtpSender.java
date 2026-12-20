package com.thors.integration.otp;

/**
 * CỔNG GỬI MÃ OTP. OtpService chỉ gọi qua interface này, không biết gửi bằng gì;
 * bản thật là ConfiguredOtpSender (email), test có thể thay bản giả.
 */
public interface OtpSender {
  /**
   * Gửi mã tới người dùng.
   *
   * @param channel     kênh gửi: EMAIL (SMS hiện không dùng)
   * @param destination địa chỉ nhận (email)
   * @param code        mã 6 số
   * @param seconds     mã có hiệu lực bao nhiêu giây (ghi vào nội dung thư)
   */
  void send(String channel, String destination, String code, int seconds);

  /**
   * Kênh này đã được cấu hình để gửi chưa.
   *
   * @param channel kênh gửi
   * @return true nếu gửi được
   */
  boolean available(String channel);
}
