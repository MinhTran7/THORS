package com.thors.module.shippingaddress.service;

import com.thors.common.ApiException;
import com.thors.module.address.repository.AddressRepository;
import com.thors.module.address.service.AddressService;
import com.thors.module.shippingaddress.dto.ShippingAddressRequest;
import com.thors.module.shippingaddress.entity.ShippingAddress;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.regex.Pattern;

@Component
public class ShippingAddressValidator {

    private static final Pattern NAME = Pattern.compile("[\\p{L}\\p{M} ]+");
    private static final int NAME_MAX = com.thors.module.address.service.AddressService.NAME_MAX;

    // Số điện thoại có sẵn của khách (tài khoản, địa chỉ đã lưu): giữ được dạng cũ (vd +84…), giống trang Đặt hàng
    private final AddressRepository addressRepository;

    @Autowired
    public ShippingAddressValidator(AddressRepository addressRepository) {
        this.addressRepository = addressRepository;
    }

    /** Dùng trong unit test: không có số nào "có sẵn", chỉ nhận dạng 0xxxxxxxxx. */
    public ShippingAddressValidator() {
        this(null);
    }

    public ShippingAddress validate(int userId, int addressId, ShippingAddressRequest r) {
        // Cùng quy tắc với trang Đặt hàng: chỉ chữ cái và khoảng trắng, 4–30 ký tự
        String name = text(r.recipientName(), "Tên người nhận", 1, 200).replaceAll("\\s+", " ");
        if (!NAME.matcher(name).matches()) {
            throw invalid("ADDRESS_INVALID", "Tên người nhận chỉ được gồm chữ cái và khoảng trắng.");
        }
        if (name.length() < 4 || name.length() > NAME_MAX) {
            throw invalid("ADDRESS_INVALID", "Tên người nhận phải từ 4 đến " + NAME_MAX + " ký tự.");
        }
        String phone = AddressService.normalizePhone(text(r.phone(), "Số điện thoại", 1, 20));
        List<String> known = addressRepository == null ? List.of() : addressRepository.knownPhones(userId);
        try {
            // Cùng luật với trang Đặt hàng (AddressService): 0xxxxxxxxx, hoặc số đã có sẵn của khách
            AddressService.requirePhone(phone, known);
        } catch (IllegalArgumentException e) {
            throw invalid("PHONE_INVALID", e.getMessage());
        }
        return new ShippingAddress(
                addressId,
                userId,
                name,
                phone,
                text(r.provinceCode(), "Tỉnh/Thành phố", 1, 20),
                text(r.provinceName(), "Tỉnh/Thành phố", 1, 100),
                text(r.wardCode(), "Phường/Xã", 1, 20),
                text(r.wardName(), "Phường/Xã", 1, 100),
                text(r.addressDetail(), "Số nhà, tên đường", 2, 255),
                Boolean.TRUE.equals(r.isDefault()));
    }

    private static String text(String value, String label, int min, int max) {
        String result = value == null ? "" : value.trim();
        if (result.isEmpty()) {
            throw invalid("ADDRESS_INVALID", label + " là bắt buộc.");
        }
        if (result.length() < min || result.length() > max) {
            throw invalid("ADDRESS_INVALID", label + " phải từ " + min + " đến " + max + " ký tự.");
        }
        return result;
    }

    private static ApiException invalid(String code, String message) {
        return new ApiException(400, code, message);
    }
}
