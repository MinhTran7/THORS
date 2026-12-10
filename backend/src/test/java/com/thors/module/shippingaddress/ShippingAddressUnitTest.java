package com.thors.module.shippingaddress;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.thors.common.ApiException;
import com.thors.module.shippingaddress.dto.ShippingAddressRequest;
import com.thors.module.shippingaddress.dto.ShippingAddressResponse;
import com.thors.module.shippingaddress.entity.ShippingAddressEntity;
import com.thors.module.shippingaddress.repository.ShippingAddressRepository;
import com.thors.module.shippingaddress.service.AddressCatalog;
import com.thors.module.shippingaddress.service.ShippingAddressService;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * Unit test cho sheet "ShippingAddress" (Report Unit Test): ShippingAddressService thật (gồm cả phần kiểm tra dữ liệu),
 * ShippingAddressRepository (JPA, gồm cả knownPhones) được mock bằng Mockito.
 * Mỗi @DisplayName bắt đầu bằng mã UTCxxx để khớp 1:1 với dòng trong sheet.
 */
@DisplayName("Shipping Address Unit Test")
class ShippingAddressUnitTest {

    static final int CUSTOMER = 5;
    static final int OTHER_CUSTOMER = 6;

    ShippingAddressRepository repo;
    AddressCatalog catalog;
    ShippingAddressService service;

    @BeforeEach
    void setUp() {
        repo = mock(ShippingAddressRepository.class);
        when(repo.knownPhones(anyInt())).thenReturn(List.of());
        // save() của JPA trả về chính entity; dòng mới được gán id như DB tự tăng
        when(repo.save(any())).thenAnswer(i -> {
            ShippingAddressEntity e = i.getArgument(0);
            if (e.addressId() == null) ReflectionTestUtils.setField(e, "addressId", 100);
            return e;
        });
        catalog = mock(AddressCatalog.class);
        when(catalog.province(any())).thenReturn(new AddressCatalog.Unavailable());
        service = new ShippingAddressService(repo, catalog);
    }

    // ---- helpers ----

    static ShippingAddressRequest req(String name, String phone, String provinceCode, String provinceName,
                                      String wardCode, String wardName, String detail, Boolean isDefault) {
        return new ShippingAddressRequest(name, phone, provinceCode, provinceName, wardCode, wardName, detail, isDefault);
    }

    static ShippingAddressRequest valid(Boolean isDefault) {
        return req("Nguyễn Văn An", "0912345678", "1", "Thành phố Hà Nội", "9934", "Xã Hưng Đạo", "Số 186, đường 72", isDefault);
    }

    static ShippingAddressRequest withName(String name) {
        return req(name, "0912345678", "1", "Thành phố Hà Nội", "9934", "Xã Hưng Đạo", "Số 186, đường 72", false);
    }

    static ShippingAddressRequest withPhone(String phone) {
        return req("Nguyễn Văn An", phone, "1", "Thành phố Hà Nội", "9934", "Xã Hưng Đạo", "Số 186, đường 72", false);
    }

    static ShippingAddressRequest withDetail(String detail) {
        return req("Nguyễn Văn An", "0912345678", "1", "Thành phố Hà Nội", "9934", "Xã Hưng Đạo", detail, false);
    }

    static ShippingAddressEntity stored(int id, int userId, boolean isDefault) {
        ShippingAddressEntity a = new ShippingAddressEntity(userId);
        ReflectionTestUtils.setField(a, "addressId", id);
        a.edit("Trần Thị Bình", "0987654321", "79", "Thành phố Hồ Chí Minh", "26734", "Phường Bến Nghé", "12 Lê Lợi");
        a.setDefault(isDefault);
        return a;
    }

    /** Entity được ghi xuống DB qua save() (thêm mới hoặc sửa). */
    ShippingAddressEntity saved() {
        ArgumentCaptor<ShippingAddressEntity> captor = ArgumentCaptor.forClass(ShippingAddressEntity.class);
        verify(repo).save(captor.capture());
        return captor.getValue();
    }

    /** Địa chỉ mới được thêm: save() một entity chưa có id (id 100 do mock gán như DB). */
    ShippingAddressEntity inserted() {
        ShippingAddressEntity a = saved();
        assertEquals(100, a.addressId());
        return a;
    }

    ApiException createFails(ShippingAddressRequest r) {
        when(repo.countActive(CUSTOMER)).thenReturn(1);
        ApiException e = assertThrows(ApiException.class, () -> service.create(CUSTOMER, r));
        verify(repo, never()).save(any());
        return e;
    }

    static void assertError(ApiException e, int status, String code, String message) {
        assertEquals(status, e.status);
        assertEquals(code, e.code);
        assertEquals(message, e.getMessage());
    }

    static final String NAME_LENGTH = "Tên người nhận phải từ 4 đến 30 ký tự.";
    static final String PHONE_FORMAT = "Số điện thoại gồm 10 chữ số, bắt đầu bằng 0 (ví dụ 0912345678).";
    static final String DETAIL_LENGTH = "Số nhà, tên đường phải từ 2 đến 255 ký tự.";

    // ================= create =================

    @Test
    @DisplayName("UTC001 create: first address of the customer becomes default even when isDefault = false")
    void utc001_firstAddressBecomesDefault() {
        when(repo.countActive(CUSTOMER)).thenReturn(0);
        service.create(CUSTOMER, valid(false));
        ShippingAddressEntity a = inserted();
        assertTrue(a.isDefault());
        assertEquals(CUSTOMER, a.userId());
        assertEquals("Nguyễn Văn An", a.recipientName());
        verify(repo).lockCustomer(CUSTOMER);
        verify(repo, never()).clearDefault(anyInt());
    }

    @Test
    @DisplayName("UTC002 create: new address marked default clears the old default before insert")
    void utc002_newDefaultClearsOldDefault() {
        when(repo.countActive(CUSTOMER)).thenReturn(2);
        service.create(CUSTOMER, valid(true));
        InOrder order = inOrder(repo);
        order.verify(repo).clearDefault(CUSTOMER);
        order.verify(repo).save(any());
        assertTrue(inserted().isDefault());
    }

    @Test
    @DisplayName("UTC003 create: non-default address when the customer already has addresses keeps the old default")
    void utc003_nonDefaultKeepsOldDefault() {
        when(repo.countActive(CUSTOMER)).thenReturn(2);
        service.create(CUSTOMER, valid(false));
        assertFalse(inserted().isDefault());
        verify(repo, never()).clearDefault(anyInt());
    }

    @Test
    @DisplayName("UTC004 create: customer has 4 addresses -> 5th address is accepted (boundary)")
    void utc004_fourToFive() {
        when(repo.countActive(CUSTOMER)).thenReturn(4);
        service.create(CUSTOMER, valid(null));
        assertFalse(inserted().isDefault());
    }

    @Test
    @DisplayName("UTC005 create: customer already has 5 addresses -> 409 ADDRESS_LIMIT")
    void utc005_limitFive() {
        when(repo.countActive(CUSTOMER)).thenReturn(5);
        ApiException e = assertThrows(ApiException.class, () -> service.create(CUSTOMER, valid(false)));
        assertError(e, 409, "ADDRESS_LIMIT", "Bạn chỉ được lưu tối đa 5 địa chỉ giao hàng.");
        verify(repo, never()).save(any());
        verify(repo, never()).clearDefault(anyInt());
    }

    @Test
    @DisplayName("UTC006 create: phone with spaces/dots/dashes is normalised, name spaces collapsed, fields trimmed")
    void utc006_normalisation() {
        when(repo.countActive(CUSTOMER)).thenReturn(1);
        service.create(CUSTOMER, req("  Nguyễn   Văn  An ", " 091 234.56-78 ", " 1 ", "Thành phố Hà Nội ", "9934",
                " Xã Hưng Đạo", "  Số 186, đường 72  ", false));
        ShippingAddressEntity a = inserted();
        assertEquals("0912345678", a.phone());
        assertEquals("Nguyễn Văn An", a.recipientName());
        assertEquals("1", a.provinceCode());
        assertEquals("Thành phố Hà Nội", a.provinceName());
        assertEquals("Xã Hưng Đạo", a.wardName());
        assertEquals("Số 186, đường 72", a.addressDetail());
    }

    @Test
    @DisplayName("UTC007 create: old-format phone the customer already has (+84..., knownPhones) is accepted")
    void utc007_knownOldPhoneAccepted() {
        when(repo.knownPhones(CUSTOMER)).thenReturn(List.of("+84900000003"));
        when(repo.countActive(CUSTOMER)).thenReturn(1);
        service.create(CUSTOMER, withPhone("+84900000003"));
        assertEquals("+84900000003", inserted().phone());
    }

    @Test
    @DisplayName("UTC008 create: old-format phone NOT known for this customer -> 400 PHONE_INVALID")
    void utc008_unknownOldPhoneRejected() {
        when(repo.knownPhones(CUSTOMER)).thenReturn(List.of("0987654321"));
        assertError(createFails(withPhone("+84900000003")), 400, "PHONE_INVALID", PHONE_FORMAT);
    }

    @Test
    @DisplayName("UTC009 create: recipient name 3 characters -> 400 ADDRESS_INVALID (boundary below min)")
    void utc009_name3() {
        assertError(createFails(withName("Anh")), 400, "ADDRESS_INVALID", NAME_LENGTH);
    }

    @Test
    @DisplayName("UTC010 create: recipient name 4 characters -> accepted (boundary min)")
    void utc010_name4() {
        when(repo.countActive(CUSTOMER)).thenReturn(1);
        service.create(CUSTOMER, withName("Linh"));
        assertEquals("Linh", inserted().recipientName());
    }

    @Test
    @DisplayName("UTC011 create: recipient name 30 characters -> accepted (boundary max)")
    void utc011_name30() {
        String name = "Nguyễn Thị Minh Khai Phương Th"; // 30 chars
        assertEquals(30, name.length());
        when(repo.countActive(CUSTOMER)).thenReturn(1);
        service.create(CUSTOMER, withName(name));
        assertEquals(name, inserted().recipientName());
    }

    @Test
    @DisplayName("UTC012 create: recipient name 31 characters -> 400 ADDRESS_INVALID (boundary above max)")
    void utc012_name31() {
        String name = "Nguyễn Thị Minh Khai Phương Tha"; // 31 chars
        assertEquals(31, name.length());
        assertError(createFails(withName(name)), 400, "ADDRESS_INVALID", NAME_LENGTH);
    }

    @Test
    @DisplayName("UTC013 create: name length is counted after collapsing spaces ('A   Bc' -> 'A Bc' = 4) -> accepted")
    void utc013_nameCollapsedBoundary() {
        when(repo.countActive(CUSTOMER)).thenReturn(1);
        service.create(CUSTOMER, withName("A   Bc"));
        assertEquals("A Bc", inserted().recipientName());
    }

    @Test
    @DisplayName("UTC014 create: recipient name contains digits -> 400 ADDRESS_INVALID")
    void utc014_nameDigits() {
        assertError(createFails(withName("Nguyen Van 2")), 400, "ADDRESS_INVALID",
                "Tên người nhận chỉ được gồm chữ cái và khoảng trắng.");
    }

    @Test
    @DisplayName("UTC015 create: recipient name contains special characters -> 400 ADDRESS_INVALID")
    void utc015_nameSpecial() {
        assertError(createFails(withName("Nguyễn Văn @n")), 400, "ADDRESS_INVALID",
                "Tên người nhận chỉ được gồm chữ cái và khoảng trắng.");
    }

    @Test
    @DisplayName("UTC016 create: recipient name blank -> 400 ADDRESS_INVALID 'là bắt buộc'")
    void utc016_nameBlank() {
        assertError(createFails(withName("   ")), 400, "ADDRESS_INVALID", "Tên người nhận là bắt buộc.");
    }

    @Test
    @DisplayName("UTC017 create: phone 9 digits -> 400 PHONE_INVALID")
    void utc017_phone9() {
        assertError(createFails(withPhone("091234567")), 400, "PHONE_INVALID", PHONE_FORMAT);
    }

    @Test
    @DisplayName("UTC018 create: phone 11 digits -> 400 PHONE_INVALID")
    void utc018_phone11() {
        assertError(createFails(withPhone("09123456789")), 400, "PHONE_INVALID", PHONE_FORMAT);
    }

    @Test
    @DisplayName("UTC019 create: phone 10 digits not starting with 0 -> 400 PHONE_INVALID")
    void utc019_phoneNotZero() {
        assertError(createFails(withPhone("1912345678")), 400, "PHONE_INVALID", PHONE_FORMAT);
    }

    @Test
    @DisplayName("UTC020 create: phone null -> 400 ADDRESS_INVALID 'Số điện thoại là bắt buộc.'")
    void utc020_phoneNull() {
        assertError(createFails(withPhone(null)), 400, "ADDRESS_INVALID", "Số điện thoại là bắt buộc.");
    }

    @Test
    @DisplayName("UTC021 create: province not selected (provinceCode null) -> 400 ADDRESS_INVALID")
    void utc021_provinceMissing() {
        assertError(createFails(req("Nguyễn Văn An", "0912345678", null, null, "9934", "Xã Hưng Đạo", "Số 1", false)),
                400, "ADDRESS_INVALID", "Tỉnh/Thành phố là bắt buộc.");
    }

    @Test
    @DisplayName("UTC022 create: ward not selected (wardCode empty) -> 400 ADDRESS_INVALID")
    void utc022_wardMissing() {
        assertError(createFails(req("Nguyễn Văn An", "0912345678", "1", "Thành phố Hà Nội", "", "", "Số 1", false)),
                400, "ADDRESS_INVALID", "Phường/Xã là bắt buộc.");
    }

    @Test
    @DisplayName("UTC023 create: provinceCode 21 characters -> 400 ADDRESS_INVALID (code max 20)")
    void utc023_provinceCodeTooLong() {
        assertError(createFails(req("Nguyễn Văn An", "0912345678", "1".repeat(21), "Thành phố Hà Nội", "9934",
                "Xã Hưng Đạo", "Số 1", false)), 400, "ADDRESS_INVALID", "Tỉnh/Thành phố phải từ 1 đến 20 ký tự.");
    }

    @Test
    @DisplayName("UTC024 create: wardName 101 characters -> 400 ADDRESS_INVALID (name max 100)")
    void utc024_wardNameTooLong() {
        assertError(createFails(req("Nguyễn Văn An", "0912345678", "1", "Thành phố Hà Nội", "9934",
                "X".repeat(101), "Số 1", false)), 400, "ADDRESS_INVALID", "Phường/Xã phải từ 1 đến 100 ký tự.");
    }

    @Test
    @DisplayName("UTC025 create: addressDetail 1 character -> 400 ADDRESS_INVALID (boundary below min)")
    void utc025_detail1() {
        assertError(createFails(withDetail("A")), 400, "ADDRESS_INVALID", DETAIL_LENGTH);
    }

    @Test
    @DisplayName("UTC026 create: addressDetail 2 characters -> accepted (boundary min)")
    void utc026_detail2() {
        when(repo.countActive(CUSTOMER)).thenReturn(1);
        service.create(CUSTOMER, withDetail("12"));
        assertEquals("12", inserted().addressDetail());
    }

    @Test
    @DisplayName("UTC027 create: addressDetail 255 characters -> accepted (boundary max)")
    void utc027_detail255() {
        when(repo.countActive(CUSTOMER)).thenReturn(1);
        service.create(CUSTOMER, withDetail("a".repeat(255)));
        assertEquals(255, inserted().addressDetail().length());
    }

    @Test
    @DisplayName("UTC028 create: addressDetail 256 characters -> 400 ADDRESS_INVALID (boundary above max)")
    void utc028_detail256() {
        assertError(createFails(withDetail("a".repeat(256))), 400, "ADDRESS_INVALID", DETAIL_LENGTH);
    }

    @Test
    @DisplayName("UTC029 create: addressDetail only spaces -> 400 ADDRESS_INVALID 'là bắt buộc'")
    void utc029_detailBlank() {
        assertError(createFails(withDetail("   ")), 400, "ADDRESS_INVALID", "Số nhà, tên đường là bắt buộc.");
    }

    // ================= update =================

    @Test
    @DisplayName("UTC030 update: valid data, isDefault = false -> address updated, default flags untouched")
    void utc030_updateNonDefault() {
        ShippingAddressEntity a = stored(11, CUSTOMER, false);
        when(repo.findActive(CUSTOMER, 11)).thenReturn(Optional.of(a));
        service.update(CUSTOMER, 11, valid(false));
        assertEquals(11, a.addressId());
        assertEquals(CUSTOMER, a.userId());
        assertEquals("Số 186, đường 72", a.addressDetail());
        assertFalse(a.isDefault());
        verify(repo, never()).clearDefault(anyInt());
        verify(repo, never()).markDefault(anyInt(), anyInt());
    }

    @Test
    @DisplayName("UTC031 update: isDefault = true -> address updated, old default cleared, this one marked default")
    void utc031_updateSwitchDefault() {
        ShippingAddressEntity a = stored(11, CUSTOMER, false);
        when(repo.findActive(CUSTOMER, 11)).thenReturn(Optional.of(a));
        service.update(CUSTOMER, 11, valid(true));
        assertEquals("Số 186, đường 72", a.addressDetail());
        InOrder order = inOrder(repo);
        order.verify(repo).clearDefault(CUSTOMER);
        order.verify(repo).markDefault(CUSTOMER, 11);
    }

    @Test
    @DisplayName("UTC032 update: address id does not exist / is deleted -> 404 ADDRESS_NOT_FOUND")
    void utc032_updateNotFound() {
        when(repo.findActive(CUSTOMER, 99)).thenReturn(Optional.empty());
        ApiException e = assertThrows(ApiException.class, () -> service.update(CUSTOMER, 99, valid(false)));
        assertError(e, 404, "ADDRESS_NOT_FOUND", "Không tìm thấy địa chỉ giao hàng.");
        verify(repo, never()).save(any());
    }

    @Test
    @DisplayName("UTC033 update: invalid phone -> 400 PHONE_INVALID, repository is not touched")
    void utc033_updateInvalidPhone() {
        ApiException e = assertThrows(ApiException.class, () -> service.update(CUSTOMER, 11, withPhone("12345")));
        assertError(e, 400, "PHONE_INVALID", PHONE_FORMAT);
        verify(repo, never()).lockCustomer(anyInt());
        verify(repo, never()).save(any());
    }

    @Test
    @DisplayName("UTC034 update: keeps the old +84 phone already saved on the address (knownPhones)")
    void utc034_updateKeepsKnownPhone() {
        when(repo.knownPhones(CUSTOMER)).thenReturn(List.of("+84900000003"));
        ShippingAddressEntity a = stored(11, CUSTOMER, true);
        when(repo.findActive(CUSTOMER, 11)).thenReturn(Optional.of(a));
        service.update(CUSTOMER, 11, withPhone("+84900000003"));
        assertEquals("+84900000003", a.phone());
        assertTrue(a.isDefault(), "editing does not drop the default flag");
    }

    // ================= setDefault =================

    @Test
    @DisplayName("UTC035 setDefault: own address -> old default cleared then this address marked default")
    void utc035_setDefault() {
        when(repo.findActive(CUSTOMER, 12)).thenReturn(Optional.of(stored(12, CUSTOMER, false)));
        service.setDefault(CUSTOMER, 12);
        InOrder order = inOrder(repo);
        order.verify(repo).lockCustomer(CUSTOMER);
        order.verify(repo).clearDefault(CUSTOMER);
        order.verify(repo).markDefault(CUSTOMER, 12);
    }

    @Test
    @DisplayName("UTC036 setDefault: address not found / of another customer -> 404, default unchanged")
    void utc036_setDefaultNotFound() {
        when(repo.findActive(CUSTOMER, 77)).thenReturn(Optional.empty());
        ApiException e = assertThrows(ApiException.class, () -> service.setDefault(CUSTOMER, 77));
        assertError(e, 404, "ADDRESS_NOT_FOUND", "Không tìm thấy địa chỉ giao hàng.");
        verify(repo, never()).clearDefault(anyInt());
        verify(repo, never()).markDefault(anyInt(), anyInt());
    }

    // ================= delete =================

    @Test
    @DisplayName("UTC037 delete: non-default address -> soft deleted")
    void utc037_deleteNonDefault() {
        ShippingAddressEntity address = stored(12, CUSTOMER, false);
        when(repo.findActive(CUSTOMER, 12)).thenReturn(Optional.of(address));
        service.delete(CUSTOMER, 12);
        assertTrue(address.isDeleted());
    }

    @Test
    @DisplayName("UTC038 delete: default address -> 409 DEFAULT_ADDRESS_CANNOT_DELETE, nothing deleted")
    void utc038_deleteDefault() {
        ShippingAddressEntity address = stored(11, CUSTOMER, true);
        when(repo.findActive(CUSTOMER, 11)).thenReturn(Optional.of(address));
        ApiException e = assertThrows(ApiException.class, () -> service.delete(CUSTOMER, 11));
        assertError(e, 409, "DEFAULT_ADDRESS_CANNOT_DELETE",
                "Không thể xóa địa chỉ mặc định. Vui lòng chọn địa chỉ khác làm mặc định trước.");
        assertFalse(address.isDeleted());
    }

    @Test
    @DisplayName("UTC039 delete: address belongs to another customer -> 404 ADDRESS_NOT_FOUND, nothing deleted")
    void utc039_deleteOtherCustomer() {
        // Địa chỉ 20 thuộc khách 6: truy vấn theo (user 5, id 20) không trả về dòng nào
        ShippingAddressEntity other = stored(20, OTHER_CUSTOMER, false);
        when(repo.findActive(OTHER_CUSTOMER, 20)).thenReturn(Optional.of(other));
        when(repo.findActive(CUSTOMER, 20)).thenReturn(Optional.empty());
        ApiException e = assertThrows(ApiException.class, () -> service.delete(CUSTOMER, 20));
        assertError(e, 404, "ADDRESS_NOT_FOUND", "Không tìm thấy địa chỉ giao hàng.");
        assertFalse(other.isDeleted());
    }

    // ================= list / detail =================

    @Test
    @DisplayName("UTC040 list: returns the customer's addresses in repository order (default first)")
    void utc040_list() {
        when(repo.findActiveByUser(CUSTOMER)).thenReturn(List.of(stored(11, CUSTOMER, true), stored(12, CUSTOMER, false)));
        List<ShippingAddressResponse> list = service.list(CUSTOMER);
        assertEquals(2, list.size());
        assertEquals(11, list.get(0).addressId());
        assertTrue(list.get(0).isDefault());
        assertEquals(12, list.get(1).addressId());
        assertEquals("12 Lê Lợi", list.get(1).addressDetail());
    }

    @Test
    @DisplayName("UTC041 list: customer without addresses -> empty list")
    void utc041_listEmpty() {
        when(repo.findActiveByUser(CUSTOMER)).thenReturn(List.of());
        assertTrue(service.list(CUSTOMER).isEmpty());
    }

    @Test
    @DisplayName("UTC042 detail: own address -> all fields returned")
    void utc042_detail() {
        when(repo.findActive(CUSTOMER, 11)).thenReturn(Optional.of(stored(11, CUSTOMER, true)));
        ShippingAddressResponse r = service.detail(CUSTOMER, 11);
        assertEquals("Trần Thị Bình", r.recipientName());
        assertEquals("0987654321", r.phone());
        assertEquals("Thành phố Hồ Chí Minh", r.provinceName());
        assertEquals("Phường Bến Nghé", r.wardName());
        assertTrue(r.isDefault());
    }

    @Test
    @DisplayName("UTC043 detail: address not found -> 404 ADDRESS_NOT_FOUND")
    void utc043_detailNotFound() {
        when(repo.findActive(CUSTOMER, 99)).thenReturn(Optional.empty());
        ApiException e = assertThrows(ApiException.class, () -> service.detail(CUSTOMER, 99));
        assertError(e, 404, "ADDRESS_NOT_FOUND", "Không tìm thấy địa chỉ giao hàng.");
    }
}
