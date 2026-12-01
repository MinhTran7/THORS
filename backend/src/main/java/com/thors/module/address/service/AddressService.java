package com.thors.module.address.service;

import com.thors.module.address.dto.CreateAddressRequest;
import com.thors.module.address.repository.AddressRepository;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

@Service
public class AddressService {

    /** Số mới nhập: 10 chữ số, bắt đầu bằng 0. Số +84… chỉ chấp nhận khi đã có sẵn trong database. */
    private static final Pattern PHONE = Pattern.compile("^0\\d{9}$");
    public static final int NAME_MAX = 30;
    /** Cùng giới hạn với trang "Địa chỉ giao hàng" (ShippingAddressService.MAX_ADDRESSES). */
    private static final int MAX_ADDRESSES = 5;
    /** Họ tên người nhận: chỉ chữ cái (kể cả chữ có dấu) và khoảng trắng đơn giữa các từ. */
    public static final Pattern NAME = Pattern.compile("^[\\p{L}\\p{M}]+( [\\p{L}\\p{M}]+)*$");

    private final AddressRepository addressRepository;

    public AddressService(AddressRepository addressRepository) {
        this.addressRepository = addressRepository;
    }

    @Transactional(readOnly = true)
    public List<Map<String, Object>> list(int userId) {
        return addressRepository.findByUser(userId);
    }

    @Transactional
    public int create(int userId, CreateAddressRequest request) {
        String name = required(request.recipientName(), "Vui lòng nhập họ tên người nhận.").replaceAll("\\s+", " ");
        if (!NAME.matcher(name).matches()) {
            throw new IllegalArgumentException("Họ tên chỉ được gồm chữ cái và khoảng trắng (không số, ký tự đặc biệt, emoji).");
        }
        requireNameLength(name);
        String phone = normalizePhone(required(request.phone(), "Vui lòng nhập số điện thoại."));
        requirePhone(phone, addressRepository.knownPhones(userId));
        // province_code và ward_code là cột bắt buộc trong bảng shipping_address
        String provinceCode = required(request.provinceCode(), "Vui lòng chọn tỉnh / thành phố.");
        String province = required(request.provinceName(), "Vui lòng chọn tỉnh / thành phố.");
        String wardCode = required(request.wardCode(), "Vui lòng chọn phường / xã.");
        String ward = required(request.wardName(), "Vui lòng chọn phường / xã.");
        String detail = required(request.addressDetail(), "Vui lòng nhập địa chỉ cụ thể.");
        // Khớp ràng buộc chk_shipping_address_required của bảng shipping_address (không thì DB báo lỗi
        // khó hiểu "Không thể xử lý yêu cầu")
        if (detail.length() < 2) {
            throw new IllegalArgumentException("Địa chỉ cụ thể cần ít nhất 2 ký tự (số nhà, tên đường).");
        }
        if (detail.length() > 255) {
            throw new IllegalArgumentException("Địa chỉ cụ thể tối đa 255 ký tự.");
        }

        // Khóa theo khách rồi mới đếm: không vượt giới hạn khi gửi nhiều yêu cầu cùng lúc
        addressRepository.lockCustomer(userId);
        int count = addressRepository.countByUser(userId);
        if (count >= MAX_ADDRESSES) {
            throw new IllegalArgumentException("Bạn chỉ được lưu tối đa " + MAX_ADDRESSES
                    + " địa chỉ. Hãy xóa bớt ở trang Địa chỉ giao hàng, hoặc bỏ chọn \"Lưu địa chỉ này\".");
        }

        // Địa chỉ đầu tiên của khách luôn là mặc định
        boolean makeDefault = Boolean.TRUE.equals(request.isDefault()) || count == 0;
        if (makeDefault) {
            addressRepository.clearDefault(userId);
        }
        return addressRepository.insert(userId, name, phone,
                provinceCode, province,
                wardCode, ward,
                detail, makeDefault);
    }

    /** Họ tên người nhận: 4–50 ký tự. */
    public static void requireNameLength(String name) {
        if (name.length() < 4) throw new IllegalArgumentException("Họ tên người nhận cần ít nhất 4 ký tự.");
        if (name.length() > NAME_MAX)
            throw new IllegalArgumentException("Họ tên người nhận tối đa " + NAME_MAX + " ký tự.");
    }

    /** Bỏ dấu cách, dấu chấm, gạch ngang người dùng gõ kèm (vd "091 234.5678"). Dùng chung cho mọi nơi lưu địa chỉ. */
    public static String normalizePhone(String phone) {
        return phone == null ? "" : phone.trim().replaceAll("[\\s.-]", "");
    }

    /** Số mới phải dạng 0xxxxxxxxx; số đã có sẵn của khách (tài khoản, địa chỉ cũ) thì giữ nguyên được. */
    public static void requirePhone(String phone, List<String> known) {
        if (PHONE.matcher(phone).matches()) return;
        if (known != null && known.stream().anyMatch(k -> k != null && k.trim().equals(phone))) return;
        throw new IllegalArgumentException("Số điện thoại gồm 10 chữ số, bắt đầu bằng 0 (ví dụ 0912345678).");
    }

    private String required(String value, String message) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(message);
        }
        return value.trim();
    }
}