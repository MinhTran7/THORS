package com.thors.module.chat.ai;

/** Lỗi khi gọi Gemini; quota = true khi hết hạn mức (HTTP 429); status = mã HTTP (0 nếu không có). */
public class GeminiException extends RuntimeException {
    public final boolean quota;
    public final int status;

    GeminiException(String message, boolean quota) {
        this(message, quota, 0);
    }

    GeminiException(String message, boolean quota, int status) {
        super(message);
        this.quota = quota;
        this.status = status;
    }
}
