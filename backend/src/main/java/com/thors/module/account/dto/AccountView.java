package com.thors.module.account.dto;

/**
 * THÔNG TIN TÀI KHOẢN GỬI FRONTEND (tạo bởi AccountMapper). Không có password_hash.
 *
 * @param emailVerified   đã xác minh email chưa
 * @param phoneVerified   luôn false (không còn xác minh số điện thoại; giữ để không đổi dạng JSON)
 * @param googleLinked    đã liên kết Google chưa
 * @param passwordEnabled có mật khẩu không (false = chỉ đăng nhập Google / Facebook)
 */
public record AccountView(
        int id,
        String role,
        String fullName,
        String email,
        String phone,
        String status,
        boolean emailVerified,
        boolean phoneVerified,
        boolean googleLinked,
        boolean passwordEnabled,
        String avatarUrl,
        /** true: phải đổi mật khẩu trước khi dùng hệ thống (tài khoản do Admin / Owner tạo). */
        boolean passwordChangeRequired) {}