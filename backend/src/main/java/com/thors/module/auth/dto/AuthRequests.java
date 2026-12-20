package com.thors.module.auth.dto;

import jakarta.validation.constraints.*;

/**
 * KHUÔN DỮ LIỆU frontend gửi lên các API /api/auth/**. Mỗi record là body của một API.
 * Các chú thích @NotBlank / @NotEmpty / @Pattern được kiểm tra khi controller có @Valid;
 * sai → 400 kèm câu báo ghi trong message (ApiErrors trả về).
 */
public final class AuthRequests {
  private AuthRequests() {}

  // Ô mật khẩu MỚI dùng @NotEmpty (không phải @NotBlank): mật khẩu toàn dấu cách đi tiếp tới
  // ContactNormalizer.password để nhận đúng câu "Mật khẩu không được có khoảng trắng."
  public record Register(
          @NotBlank(message = "Nhập họ tên.") String fullName,
          @NotBlank(message = "Nhập email hoặc số điện thoại.") String identifier,
          @NotEmpty(message = "Nhập mật khẩu.") String password,
          @NotEmpty(message = "Xác nhận mật khẩu.") String confirmPassword) {}

  // Dữ liệu gửi lên khi đăng nhập: POST /api/auth/login { identifier, password }.
  // identifier là email. @NotBlank: trống thì ApiErrors.validation trả 400 với câu lỗi ghi ở đây.
  public record Login(
          @NotBlank(message = "Nhập email hoặc số điện thoại.") String identifier,
          @NotBlank(message = "Nhập mật khẩu.") String password) {}

  public record Activation(
          @NotBlank(message = "Nhập email hoặc số điện thoại.") String identifier,
          @NotBlank(message = "Nhập mật khẩu.") String password) {}

  public record Forgot(@NotBlank(message = "Nhập email.") String identifier) {}

  public record Code(
          @Pattern(regexp = "[0-9]{6}", message = "OTP gồm 6 chữ số.") @NotNull String code) {}

  public record Reset(
          @NotEmpty(message = "Nhập mật khẩu mới.") String password,
          @NotEmpty(message = "Xác nhận mật khẩu.") String confirmPassword) {}

  public record Channel(@NotBlank(message = "Chọn cách nhận mã.") String channel) {}

  // Trước đây @NotBlank không có câu báo → mật khẩu toàn dấu cách hiện "must not be blank" (tiếng Anh)
  public record ChangePassword(
          @NotEmpty(message = "Nhập mật khẩu hiện tại.") String currentPassword,
          @NotEmpty(message = "Nhập mật khẩu mới.") String password,
          @NotEmpty(message = "Xác nhận mật khẩu.") String confirmPassword) {}
}
