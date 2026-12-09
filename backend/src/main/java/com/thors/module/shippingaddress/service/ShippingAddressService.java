package com.thors.module.shippingaddress.service;

import com.thors.common.ApiException;
import com.thors.module.shippingaddress.dto.ShippingAddressRequest;
import com.thors.module.shippingaddress.dto.ShippingAddressResponse;
import com.thors.module.shippingaddress.entity.ShippingAddressEntity;
import com.thors.module.shippingaddress.mapper.ShippingAddressMapper;
import com.thors.module.shippingaddress.repository.ShippingAddressRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.regex.Pattern;

@Service
public class ShippingAddressService {
    private static final int MAX_ADDRESSES = 5;
    private static final int NAME_MIN = 4;
    private static final int NAME_MAX = 30;
    private static final Pattern NAME = Pattern.compile("[\\p{L}\\p{M} ]+");
    private static final Pattern PHONE = Pattern.compile("^0\\d{9}$");
    private static final int PHONE_MIN_LENGTH = 10;
    private static final Pattern CODE = Pattern.compile("^\\d+$");

    private final ShippingAddressRepository addresses;
    private final AddressCatalog catalog;

    public ShippingAddressService(ShippingAddressRepository addresses, AddressCatalog catalog) {
        this.addresses = addresses;
        this.catalog = catalog;
    }

    @Transactional(readOnly = true)
    public List<ShippingAddressResponse> list(int userId) {
        return addresses.findActiveByUser(userId).stream().map(ShippingAddressMapper::toResponse).toList();
    }

    @Transactional(readOnly = true)
    public ShippingAddressResponse detail(int userId, int addressId) {
        return ShippingAddressMapper.toResponse(find(userId, addressId));
    }

    @Transactional
    public int create(int userId, ShippingAddressRequest request) {
        ShippingAddressEntity address = ShippingAddressMapper.toEntity(userId, validate(userId, request));
        addresses.lockCustomer(userId);
        int count = addresses.countActive(userId);
        if (count >= MAX_ADDRESSES) {
            throw new ApiException(409, "ADDRESS_LIMIT", "Bạn chỉ được lưu tối đa " + MAX_ADDRESSES + " địa chỉ giao hàng.");
        }
        if (count == 0) {
            address.setDefault(true);
        } else if (address.isDefault()) {
            addresses.clearDefault(userId);
        }
        return addresses.save(address).addressId();
    }

    @Transactional
    public void update(int userId, int addressId, ShippingAddressRequest request) {
        ShippingAddressRequest changes = validate(userId, request);
        ShippingAddressEntity address = lockAndFind(userId, addressId);
        ShippingAddressMapper.updateEntity(address, changes);
        if (changes.isDefault()) {
            makeDefault(userId, addressId);
        }
    }

    @Transactional
    public void setDefault(int userId, int addressId) {
        lockAndFind(userId, addressId);
        makeDefault(userId, addressId);
    }

    @Transactional
    public void delete(int userId, int addressId) {
        if (lockAndFind(userId, addressId).isDefault()) {
            throw new ApiException(409, "DEFAULT_ADDRESS_CANNOT_DELETE",
                    "Không thể xóa địa chỉ mặc định. Vui lòng chọn địa chỉ khác làm mặc định trước.");
        }
        addresses.softDelete(userId, addressId);
    }

    private ShippingAddressEntity lockAndFind(int userId, int addressId) {
        addresses.lockCustomer(userId);
        return find(userId, addressId);
    }

    private void makeDefault(int userId, int addressId) {
        addresses.clearDefault(userId);
        addresses.markDefault(userId, addressId);
    }

    private ShippingAddressEntity find(int userId, int addressId) {
        return addresses.findActive(userId, addressId)
                .orElseThrow(() -> new ApiException(404, "ADDRESS_NOT_FOUND", "Không tìm thấy địa chỉ giao hàng."));
    }

    private ShippingAddressRequest validate(int userId, ShippingAddressRequest r) {
        String name = required(r.recipientName(), "Tên người nhận").replaceAll("\\s+", " ");
        if (!NAME.matcher(name).matches()) {
            throw invalid("ADDRESS_INVALID", "Tên người nhận chỉ được gồm chữ cái và khoảng trắng.");
        }
        if (name.length() < NAME_MIN || name.length() > NAME_MAX) {
            throw invalid("ADDRESS_INVALID", "Tên người nhận phải từ " + NAME_MIN + " đến " + NAME_MAX + " ký tự.");
        }
        String phone = text(r.phone(), "Số điện thoại", 1, 20).replaceAll("[\\s.-]", "");
        validatePhone(userId, phone);

        String provinceCode = code(r.provinceCode(), "Tỉnh/Thành phố");
        String provinceName = text(r.provinceName(), "Tỉnh/Thành phố", 1, 100);
        String wardCode = code(r.wardCode(), "Phường/Xã");
        String wardName = text(r.wardName(), "Phường/Xã", 1, 100);
        String detail = text(r.addressDetail(), "Số nhà, tên đường", 2, 255);
        boolean isDefault = Boolean.TRUE.equals(r.isDefault());

        AddressCatalog.Result found = catalog.province(provinceCode);
        if (found instanceof AddressCatalog.NotFound) {
            throw invalid("ADDRESS_INVALID", "Tỉnh/Thành phố không hợp lệ. Vui lòng chọn lại.");
        }
        if (found instanceof AddressCatalog.Found f) {
            AddressCatalog.Province province = f.province();
            String officialWard = province.wards().get(wardCode);
            if (officialWard == null) {
                throw invalid("ADDRESS_INVALID", "Phường/Xã không thuộc Tỉnh/Thành phố đã chọn. Vui lòng chọn lại.");
            }
            provinceName = province.name();
            wardName = officialWard;
        }
        return new ShippingAddressRequest(name, phone, provinceCode, provinceName, wardCode, wardName, detail, isDefault);
    }

    private static String code(String value, String label) {
        String result = text(value, label, 1, 20);
        if (!CODE.matcher(result).matches()) {
            throw invalid("ADDRESS_INVALID", label + " không hợp lệ. Vui lòng chọn lại.");
        }
        return result;
    }

    private void validatePhone(int userId, String phone) {
        if (PHONE.matcher(phone).matches()) return;
        boolean known = phone.length() >= PHONE_MIN_LENGTH && addresses.knownPhones(userId).stream()
                .anyMatch(k -> k != null && k.trim().equals(phone));
        if (!known) {
            throw invalid("PHONE_INVALID", "Số điện thoại gồm 10 chữ số, bắt đầu bằng 0 (ví dụ 0912345678).");
        }
    }

    private static String required(String value, String label) {
        String result = value == null ? "" : value.trim();
        if (result.isEmpty()) {
            throw invalid("ADDRESS_INVALID", label + " là bắt buộc.");
        }
        return result;
    }

    private static String text(String value, String label, int min, int max) {
        String result = required(value, label);
        if (result.length() < min || result.length() > max) {
            throw invalid("ADDRESS_INVALID", label + " phải từ " + min + " đến " + max + " ký tự.");
        }
        return result;
    }

    private static ApiException invalid(String code, String message) {
        return new ApiException(400, code, message);
    }
}
