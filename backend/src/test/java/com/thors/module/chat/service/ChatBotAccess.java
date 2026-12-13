package com.thors.module.chat.service;

import java.time.ZonedDateTime;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * Cho com.thors.it.ChatIntegrationTest: chạy đúng bước "đỡ lời khi nhân viên chưa trả lời" mà lịch mỗi phút gọi,
 * với thời điểm do test chọn (thay cho chờ vài phút), và chờ luồng trợ lý chạy xong việc đang có.
 */
public final class ChatBotAccess {
    private ChatBotAccess() {}

    public static void answerWaiting(ChatBot bot, ZonedDateTime nowVn) {
        bot.answerWaiting(nowVn);
    }

    /** Chờ luồng chat-bot làm xong các việc đã nhận (luồng đơn nên việc gửi sau cùng chạy sau cùng). */
    public static void drain(ChatBot bot) throws Exception {
        ExecutorService worker = (ExecutorService) ReflectionTestUtils.getField(bot, "worker");
        worker.submit(() -> {}).get(30, TimeUnit.SECONDS);
    }

    public static ZonedDateTime nowVn() {
        return ZonedDateTime.now(ChatAutoReply.VN);
    }
}
