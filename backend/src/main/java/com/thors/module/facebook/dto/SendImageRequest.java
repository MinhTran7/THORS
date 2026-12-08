package com.thors.module.facebook.dto;

/** Body của POST /api/facebook/webhook/send-image: gửi ảnh (mã QR, ảnh sản phẩm) cho khách qua Messenger. */
public record SendImageRequest(String recipientPsid, String imageUrl) {
}
