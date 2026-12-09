package com.thors.module.facebook.dto;

/** Body của POST /api/facebook/webhook/send: nhân viên trả lời khách từ Facebook POS. */
public record SendMessageRequest(String recipientPsid, String message) {
}
