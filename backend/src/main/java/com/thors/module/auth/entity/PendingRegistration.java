package com.thors.module.auth.entity;

import java.io.Serializable;
import java.util.ArrayList;
import java.util.List;

/**
 * Thông tin ĐĂNG KÝ đang chờ xác minh OTP. Chỉ nằm trong HTTP session, CHƯA ghi vào DB.
 * Khi nhập đúng OTP (AuthService.completeRegistration) mới tạo tài khoản trong bảng `user`.
 * Bỏ ngang / hết phiên → không để lại tài khoản rác, email vẫn đăng ký lại được.
 */
public class PendingRegistration implements Serializable {
  public final String name;
  public final String email;
  public final String passwordHash;
  // Mã OTP hiện tại: token (id của lần gửi) + HMAC của mã, hạn dùng, số lần nhập sai
  public String token;
  public String codeHash;
  public long expiresAt;
  public int attempts;
  // Nhập sai 5 lần → khóa gửi / nhập mã tới thời điểm này
  public long lockedUntil;
  // Thời điểm các lần gửi mã (giới hạn 60 giây / lần và số lần gửi mỗi giờ)
  public final List<Long> sentAt = new ArrayList<>();

  /**
   * Tạo thông tin đăng ký (gọi từ AuthService.startRegistration). Chưa có mã OTP; OtpService.issueRegistration điền sau.
   *
   * @param name         họ tên đã chuẩn hóa
   * @param email        email đã chuẩn hóa
   * @param passwordHash mật khẩu đã mã hóa
   */
  public PendingRegistration(String name, String email, String passwordHash) {
    this.name = name;
    this.email = email;
    this.passwordHash = passwordHash;
  }
}
