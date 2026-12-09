package com.thors.module.chat.ai;

import dev.langchain4j.service.Result;

/**
 * Trợ lý AI dựng bằng AiServices của LangChain4j (xem {@link ChatBot#reply}). System prompt, lịch sử chat, công cụ
 * ({@link ChatTools}) và phần chính sách / FAQ tìm được (RAG) do AiServices tự ghép vào yêu cầu gửi Gemini.
 *
 * <p>Trả {@link Result} để biết các công cụ đã chạy (handoff_to_staff trả ngay, không có câu trả lời chữ).
 */
public interface ChatAssistant {
    Result<String> reply(String customerMessage);
}
