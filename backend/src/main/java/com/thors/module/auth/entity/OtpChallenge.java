package com.thors.module.auth.entity;

import java.io.Serializable;

/**
 * YÊU CẦU OTP ĐANG CHỜ NHẬP, cất trong phiên (OTP_CHALLENGE / FACEBOOK_CHALLENGE). KHÔNG chứa mã thật.
 * Khi người dùng nhập mã, server lấy cái này ra để biết mã thuộc luồng nào, tài khoản nào.
 *
 * @param codeId      id lần gửi mã (token), dùng để tìm mã trong DB và tạo HMAC
 * @param userId      id tài khoản; 0 = đăng ký (chưa có tài khoản)
 * @param purpose     mục đích = context + "_" + kênh, vd RESET_EMAIL
 * @param channel     kênh gửi (EMAIL)
 * @param destination email đã nhận mã (rỗng với yêu cầu giả ở luồng quên mật khẩu)
 * @param authVersion phiên bản đăng nhập lúc gửi; mật khẩu / trạng thái đổi sau đó thì mã mất hiệu lực
 * @param context     luồng: REGISTER, ACTIVATE, RESET, CONTACT, FACEBOOK
 */
public record OtpChallenge(
    String codeId,
    int userId,
    String purpose,
    String channel,
    String destination,
    long authVersion,
    String context)
    implements Serializable {}
