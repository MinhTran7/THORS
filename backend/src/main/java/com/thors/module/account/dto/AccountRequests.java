package com.thors.module.account.dto;

import jakarta.validation.constraints.*;

/**
 * KHUÔN DỮ LIỆU frontend gửi lên các API /api/accounts/**. Mỗi record là body của một API;
 * các chú thích @NotBlank / @NotEmpty / @Size được kiểm tra khi controller có @Valid (sai → 400).
 */
public class AccountRequests {
  /**
   * Tạo tài khoản (POST /api/accounts).
   * Câu báo tiếng Việt cho mọi ô bắt buộc (không có message thì Spring trả "must not be blank").
   * Ô mật khẩu mới dùng @NotEmpty để mật khẩu toàn dấu cách nhận câu "không được có khoảng trắng" của
   * ContactNormalizer.password.
   */
  public record Create(
          @NotBlank(message = "Chọn vai trò.") String role,
          @NotBlank(message = "Nhập họ và tên.") String fullName,
          @NotBlank(message = "Nhập email.") @Email(message = "Email không hợp lệ.") String email,
          String phone,
          @NotEmpty(message = "Nhập mật khẩu.") String password,
          @NotEmpty(message = "Xác nhận mật khẩu.") String confirmPassword) {}

  /** Admin sửa tài khoản (PATCH /api/accounts/{id}); status null = giữ nguyên. */
  public record Edit(@NotBlank(message = "Nhập họ và tên.") String fullName, String status) {}

  /**
   * fullName bắt buộc; phone null / rỗng = giữ nguyên. Ảnh đại diện không đổi qua đây mà qua
   * PUT/DELETE /api/accounts/profile/avatar (backend tự tải ảnh lên và ghi link). Địa chỉ giao hàng quản
   * lý ở sổ địa chỉ (shipping_address).
   */
  public record UpdateProfile(
          @NotBlank(message = "Nhập họ và tên.") @Size(max = 100, message = "Họ tên tối đa 100 ký tự.") String fullName,
          @Size(max = 15, message = "Số điện thoại gồm 10 chữ số, bắt đầu bằng 0.") String phone) {}

  /** Đổi trạng thái (PATCH /api/accounts/{id}/status): ACTIVE, LOCKED hoặc DISABLED. */
  public record StatusChange(@NotBlank(message = "Chọn trạng thái.") String status) {}

  /** Đặt lại mật khẩu thay người dùng (POST /api/accounts/{id}/reset-password). */
  public record Password(
          @NotEmpty(message = "Nhập mật khẩu mới.") String password,
          @NotEmpty(message = "Xác nhận mật khẩu.") String confirmPassword) {}

  /** Thêm số điện thoại (POST /api/accounts/profile/phone). */
  public record Phone(@NotBlank(message = "Nhập số điện thoại.") String phone) {}

  /** Chủ cửa hàng quên mật khẩu gửi yêu cầu để Admin đặt lại. */
  public record PasswordResetRequest(@NotBlank(message = "Nhập email.") String identifier) {}
}