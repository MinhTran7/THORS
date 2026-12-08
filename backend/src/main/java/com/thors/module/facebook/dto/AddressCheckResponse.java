package com.thors.module.facebook.dto;

import com.fasterxml.jackson.annotation.JsonInclude;

/**
 * Kết quả GET /api/facebook/webhook/address-check.
 * status: FOUND / NOT_FOUND / UNAVAILABLE. Chỉ khi FOUND mới có precision (HOUSE / STREET / AREA),
 * matchedAddress, lat, lng; các trường null không đưa vào JSON (giữ đúng dạng trả về cũ).
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record AddressCheckResponse(
        String status,
        String precision,
        String matchedAddress,
        Double lat,
        Double lng) {

    public static AddressCheckResponse of(String status) {
        return new AddressCheckResponse(status, null, null, null, null);
    }
}
