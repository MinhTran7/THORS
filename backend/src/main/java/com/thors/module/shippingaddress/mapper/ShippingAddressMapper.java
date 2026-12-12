package com.thors.module.shippingaddress.mapper;

import com.thors.module.shippingaddress.dto.ShippingAddressRequest;
import com.thors.module.shippingaddress.dto.ShippingAddressResponse;
import com.thors.module.shippingaddress.entity.ShippingAddressEntity;

public final class ShippingAddressMapper {
    private ShippingAddressMapper() {
    }

    public static ShippingAddressResponse toResponse(ShippingAddressEntity a) {
        return new ShippingAddressResponse(a.addressId, a.recipientName, a.phone, a.provinceCode,
                a.provinceName, a.wardCode, a.wardName, a.addressDetail, a.isDefault());
    }

    public static ShippingAddressEntity toEntity(int userId, ShippingAddressRequest r) {
        ShippingAddressEntity a = new ShippingAddressEntity();
        a.userId = userId;
        updateEntity(a, r);
        a.setDefault(Boolean.TRUE.equals(r.isDefault()));
        return a;
    }

    public static void updateEntity(ShippingAddressEntity a, ShippingAddressRequest r) {
        a.recipientName = r.recipientName();
        a.phone = r.phone();
        a.provinceCode = r.provinceCode();
        a.provinceName = r.provinceName();
        a.wardCode = r.wardCode();
        a.wardName = r.wardName();
        a.addressDetail = r.addressDetail();
    }
}
