package com.thors.module.account.entity;

import jakarta.persistence.*;
import java.time.LocalDateTime;
import org.hibernate.annotations.DynamicInsert;

/**
 * Bảng {@code user} (SQL_v4): vai trò nằm ở cột {@code role}, cờ phải đổi mật khẩu ở {@code must_change_password}.
 * Chỉ ánh xạ các cột Auth / quản lý tài khoản dùng; cột số đo cơ thể do module khác quản lý.
 * {@link DynamicInsert}: trường null không đưa vào INSERT, để DB tự điền giá trị mặc định.
 */
@Entity
@Table(name = "`user`")
@DynamicInsert
public class UserEntity {
  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  @Column(name = "user_id")
  public Integer userId;

  @Column(name = "role")
  public String role;

  @Column(name = "full_name")
  public String fullName;

  @Column(name = "email")
  public String email;

  @Column(name = "phone")
  public String phone;

  @Column(name = "avatar_url")
  public String avatarUrl;

  @Column(name = "password_hash")
  public String passwordHash;

  /** 1 = phải đổi mật khẩu ở lần đăng nhập tới (cột int ở SQL_v4.1). */
  @Column(name = "must_change_password")
  public Integer mustChangePassword;

  @Column(name = "account_status")
  public String accountStatus;

  @Column(name = "email_verified_at")
  public LocalDateTime emailVerifiedAt;

  @Column(name = "verification_code_hash")
  public String verificationCodeHash;

  @Column(name = "verification_expires_at")
  public LocalDateTime verificationExpiresAt;

  @Column(name = "verification_attempt_count")
  public Integer verificationAttemptCount;

  @Column(name = "created_at", insertable = false, updatable = false)
  public LocalDateTime createdAt;
}
