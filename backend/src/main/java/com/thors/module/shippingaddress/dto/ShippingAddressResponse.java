package com.thors.module.shippingaddress.dto;

public record ShippingAddressResponse(
        int addressId,
        String recipientName,
        String phone,
        String provinceCode,
        String provinceName,
        String wardCode,
        String wardName,
        String addressDetail,
        boolean isDefault) {
}
