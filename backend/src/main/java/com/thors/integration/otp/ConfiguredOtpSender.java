package com.thors.integration.otp;

import com.thors.common.ApiException;
import com.thors.config.Settings;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.stereotype.Component;

/**
 * GỬI MÃ OTP THẬT theo cấu hình (thors.delivery.* trong application.yml).
 *   - EMAIL: gửi thư qua máy chủ mail (Spring JavaMailSender). Đây là kênh đang dùng.
 *   - SMS : gửi tin qua Twilio. Còn code nhưng hệ thống không dùng (capabilities luôn báo sms = false).
 */
@Component
public class ConfiguredOtpSender implements OtpSender {
  private final Settings settings;
  private final ObjectProvider<JavaMailSender> mail;
  private final HttpClient http =
      HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();

  /**
   * @param settings cấu hình gửi (bật email / SMS, địa chỉ gửi, khóa Twilio)
   * @param mail     bộ gửi mail của Spring; không có nếu chưa cấu hình máy chủ mail
   */
  public ConfiguredOtpSender(Settings settings, ObjectProvider<JavaMailSender> mail) {
    this.settings = settings;
    this.mail = mail;
  }

  /**
   * Kênh đã cấu hình đủ chưa. EMAIL: đã bật + có máy chủ mail + có địa chỉ gửi.
   * SMS: đã bật + có đủ thông tin tài khoản Twilio.
   *
   * @param channel EMAIL hoặc SMS
   * @return true nếu gửi được
   */
  public boolean available(String channel) {
    var d = settings.delivery();
    return "EMAIL".equals(channel)
        ? d.emailEnabled() && mail.getIfAvailable() != null && !d.emailFrom().isBlank()
        : "SMS".equals(channel)
            && d.smsEnabled()
            && !d.smsAccountSid().isBlank()
            && !d.smsAuthToken().isBlank()
            && !d.smsFrom().isBlank();
  }

  /**
   * Gửi mã. Email: thư tiếng Việt có dấu, ghi rõ thời hạn (phút nếu chia hết 60, không thì giây).
   * Mọi lỗi gửi đều đổi thành một câu chung để không lộ chi tiết máy chủ.
   *
   * @param channel EMAIL hoặc SMS
   * @param dest    địa chỉ nhận
   * @param code    mã 6 số
   * @param seconds thời hạn mã (giây)
   * @throws ApiException 503 DELIVERY_NOT_CONFIGURED chưa cấu hình; 503 DELIVERY_FAILED gửi lỗi
   */
  public void send(String channel, String dest, String code, int seconds) {
    if (!available(channel))
      throw new ApiException(
          503,
          "DELIVERY_NOT_CONFIGURED",
          "Kênh gửi OTP chưa được cấu hình. Vui lòng liên hệ người quản trị.");
    // 300 giây -> 5 phút; số lẻ phút thì vẫn ghi theo giây.
    boolean minutes = seconds % 60 == 0;
    int amount = minutes ? seconds / 60 : seconds;
    // SMS giữ không dấu (tin có dấu bị tính nhiều tin hơn); email viết có dấu.
    String text =
        "THORS: Ma xac minh cua ban la "
            + code
            + ". Co hieu luc "
            + amount
            + (minutes ? " phut" : " giay")
            + ". Khong chia se ma nay.";
    try {
      if ("EMAIL".equals(channel)) {
        var m = new SimpleMailMessage();
        m.setFrom(settings.delivery().emailFrom());
        m.setTo(dest);
        m.setSubject("THORS - Mã xác minh tài khoản");
        m.setText(
            "Xin chào,\n\n"
                + "Mã xác minh THORS của bạn là: "
                + code
                + "\n\nMã có hiệu lực trong "
                + amount
                + (minutes ? " phút" : " giây")
                + ". Vui lòng không chia sẻ mã này với bất kỳ ai.\n\n"
                + "Nếu bạn không yêu cầu mã này, hãy bỏ qua email.\n\n"
                + "Trân trọng,\nTHORS");
        mail.getObject().send(m);
      } else {
        var d = settings.delivery();
        if (!d.smsAccountSid().matches("AC[a-fA-F0-9]{32}")) throw new IllegalArgumentException();
        String payload = "To=" + enc(dest) + "&From=" + enc(d.smsFrom()) + "&Body=" + enc(text);
        var req =
            HttpRequest.newBuilder(
                    URI.create(
                        "https://api.twilio.com/2010-04-01/Accounts/"
                            + d.smsAccountSid()
                            + "/Messages.json"))
                .timeout(Duration.ofSeconds(15))
                .header("Content-Type", "application/x-www-form-urlencoded")
                .header(
                    "Authorization",
                    "Basic "
                        + Base64.getEncoder()
                            .encodeToString(
                                (d.smsAccountSid() + ":" + d.smsAuthToken())
                                    .getBytes(StandardCharsets.UTF_8)))
                .POST(HttpRequest.BodyPublishers.ofString(payload))
                .build();
        var response = http.send(req, HttpResponse.BodyHandlers.discarding());
        if (response.statusCode() != 201) throw new IllegalStateException();
      }
    } catch (Exception e) {
      if (e instanceof InterruptedException) Thread.currentThread().interrupt();
      throw new ApiException(503, "DELIVERY_FAILED", "Chưa gửi được OTP. Vui lòng thử lại sau.");
    }
  }

  /** Mã hóa chuỗi để đặt vào body form gửi Twilio (dấu cách, ký tự đặc biệt...). */
  private static String enc(String s) {
    return URLEncoder.encode(s, StandardCharsets.UTF_8);
  }
}
