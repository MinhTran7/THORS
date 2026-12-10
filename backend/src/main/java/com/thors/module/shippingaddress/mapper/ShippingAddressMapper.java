package com.thors.module.shippingaddress.mapper;

import com.thors.module.shippingaddress.dto.ShippingAddressRequest;
import com.thors.module.shippingaddress.dto.ShippingAddressResponse;
import com.thors.module.shippingaddress.entity.ShippingAddressEntity;

public final class ShippingAddressMapper {
    private ShippingAddressMapper() {
    }

    // Entity -> dữ liệu trả về giao diện
    public static ShippingAddressResponse toResponse(ShippingAddressEntity a) {
        return new ShippingAddressResponse(a.addressId(), a.recipientName(), a.phone(), a.provinceCode(),
                a.provinceName(), a.wardCode(), a.wardName(), a.addressDetail(), a.isDefault());
    }

    // Tạo entity mới từ dữ liệu đã kiểm tra
    public static ShippingAddressEntity toEntity(int userId, ShippingAddressRequest r) {
        ShippingAddressEntity a = new ShippingAddressEntity(userId);
        updateEntity(a, r);
        a.setDefault(Boolean.TRUE.equals(r.isDefault()));
        return a;
    }

    // Chép dữ liệu đã kiểm tra vào entity khi sửa
    public static void updateEntity(ShippingAddressEntity a, ShippingAddressRequest r) {
        a.edit(r.recipientName(), r.phone(), r.provinceCode(), r.provinceName(), r.wardCode(), r.wardName(),
                r.addressDetail());
    }
}
