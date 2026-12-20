package com.thors.module.account.entity;

import java.time.LocalDateTime;

/** Một dòng của bảng user (kèm vài giá trị tính từ audit_log). */
public record Account(
        int id,
        String role,
        String fullName,
        String passwordHash,
        String email,
        String phone,
        String avatarUrl,
        String status,
        LocalDateTime createdAt,
        LocalDateTime emailVerifiedAt,
        String googleSubject,
        long authVersion,
        Integer createdBy) {

  /**
   * Chữ ký cũ còn tham số address (bảng user đã bỏ cột address; địa chỉ nằm ở shipping_address). Giữ để
   * code / test của module khác chưa sửa vẫn biên dịch được; giá trị address bị bỏ qua.
   */
  public Account(
          int id,
          String role,
          String fullName,
          String passwordHash,
          String email,
          String phone,
          String address,
          String avatarUrl,
          String status,
          LocalDateTime createdAt,
          LocalDateTime emailVerifiedAt,
          String googleSubject,
          long authVersion,
          Integer createdBy) {
    this(id, role, fullName, passwordHash, email, phone, avatarUrl, status, createdAt, emailVerifiedAt,
            googleSubject, authVersion, createdBy);
  }

  /** Tài khoản đang hoạt động (ACTIVE): đăng nhập và dùng được. */
  public boolean active() {
    return "ACTIVE".equals(status);
  }

  /**
   * Tài khoản chờ xác minh email (PENDING_VERIFICATION): đăng nhập đúng mật khẩu vẫn phải nhập OTP trước.
   */
  public boolean pending() {
    return "PENDING_VERIFICATION".equals(status);
  }

  /** Đã xác minh qua kênh channel (THORS chỉ xác minh bằng email). */
  public boolean verified(String channel) {
    return "EMAIL".equals(channel) && emailVerifiedAt != null;
  }
}
