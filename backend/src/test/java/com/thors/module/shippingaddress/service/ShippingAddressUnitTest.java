package com.thors.module.shippingaddress.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.thors.common.ApiException;
import com.thors.module.shippingaddress.dto.ShippingAddressRequest;
import com.thors.module.shippingaddress.dto.ShippingAddressResponse;
import com.thors.module.shippingaddress.entity.ShippingAddressEntity;
import com.thors.module.shippingaddress.repository.ShippingAddressRepository;
import com.thors.module.shippingaddress.service.AddressCatalog.Found;
import com.thors.module.shippingaddress.service.AddressCatalog.NotFound;
import com.thors.module.shippingaddress.service.AddressCatalog.Province;
import com.thors.module.shippingaddress.service.AddressCatalog.Result;
import com.thors.module.shippingaddress.service.AddressCatalog.Unavailable;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.text.Normalizer;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * Unit test cho chức năng "Địa chỉ giao hàng" (ShippingAddressService, AddressCatalog), viết theo sheet
 * "ShippingAddress" của Report-5.1_Unit Test (UTC-ADR-001..). Mỗi test mang đúng mã Test Case ID trong sheet.
 */
@DisplayName("Địa chỉ giao hàng - Unit Test")
class ShippingAddressUnitTest {

    static final int CUSTOMER = 5;
    static final String PHONE_RULE = "Số điện thoại gồm 10 chữ số, bắt đầu bằng 0 (ví dụ 0912345678).";
    static final String NAME_LENGTH = "Tên người nhận phải từ 4 đến 30 ký tự.";
    static final String DETAIL_LENGTH = "Số nhà, tên đường phải từ 2 đến 255 ký tự.";
    static final String NOT_FOUND = "Không tìm thấy địa chỉ giao hàng.";

    // Kiểm tra lỗi ApiException: HTTP status, mã lỗi và câu thông báo
    static void api(int status, String code, String message, Executable call) {
        ApiException e = assertThrows(ApiException.class, call);
        assertEquals(status, e.status);
        assertEquals(code, e.code);
        assertEquals(message, e.getMessage());
    }

    // Tỉnh Hà Nội (mã 1) trong danh mục, có phường 4 và 7
    static Province hanoi() {
        return new Province("Thành phố Hà Nội", Map.of("4", "Phường Ba Đình", "7", "Phường Hoàn Kiếm"), Instant.now());
    }

    // Địa chỉ đã lưu của khách 5: "Trần Thị Bình", TP.HCM
    static ShippingAddressEntity address(int id, boolean isDefault) {
        ShippingAddressEntity a = new ShippingAddressEntity(CUSTOMER);
        ReflectionTestUtils.setField(a, "addressId", id);
        a.edit("Trần Thị Bình", "0987654321", "79", "Thành phố Hồ Chí Minh", "26734", "Phường Bến Nghé", "12 Lê Lợi");
        a.setDefault(isDefault);
        return a;
    }

    // Dữ liệu form địa chỉ, mặc định là Mẫu A của UTC-ADR-001
    static final class Req {
        String name = "Nguyễn Văn An";
        String phone = "0912345678";
        String provinceCode = "1";
        String provinceName = "Thành phố Hà Nội";
        String wardCode = "4";
        String wardName = "Phường Ba Đình";
        String detail = "Số 12 Lê Lợi";
        Boolean isDefault = false;

        ShippingAddressRequest build() {
            return new ShippingAddressRequest(name, phone, provinceCode, provinceName, wardCode, wardName, detail, isDefault);
        }
    }

    // ================================================================== ShippingAddressService

    /** Phần dùng chung: repository và danh mục địa chỉ giả lập. */
    abstract static class ServiceTests {
        ShippingAddressRepository repository;
        AddressCatalog catalog;
        ShippingAddressService service;

        @BeforeEach
        void setUp() {
            repository = mock(ShippingAddressRepository.class);
            catalog = mock(AddressCatalog.class);
            service = new ShippingAddressService(repository, catalog);
            // Khách 5 có 1 địa chỉ, chưa dùng số điện thoại cũ nào; danh mục có tỉnh 1; save cấp id 21
            when(repository.countActive(CUSTOMER)).thenReturn(1);
            when(repository.knownPhones(CUSTOMER)).thenReturn(List.of());
            when(catalog.province("1")).thenReturn(new Found(hanoi()));
            when(repository.save(any(ShippingAddressEntity.class))).thenAnswer(i -> {
                ShippingAddressEntity e = i.getArgument(0);
                ReflectionTestUtils.setField(e, "addressId", 21);
                return e;
            });
        }

        // Địa chỉ đã được truyền vào repository.save
        ShippingAddressEntity saved() {
            ArgumentCaptor<ShippingAddressEntity> captor = ArgumentCaptor.forClass(ShippingAddressEntity.class);
            verify(repository).save(captor.capture());
            return captor.getValue();
        }

        // Cho findActive trả địa chỉ a của khách 5
        void given(ShippingAddressEntity a) {
            when(repository.findActive(CUSTOMER, a.addressId())).thenReturn(Optional.of(a));
        }

        // Thêm địa chỉ thành công, trả địa chỉ đã lưu
        ShippingAddressEntity created(Req r) {
            assertEquals(21, service.create(CUSTOMER, r.build()));
            return saved();
        }

        // Lỗi 400 khi thêm địa chỉ: không khóa khách, không lưu
        void rejected(String code, String message, Req r) {
            api(400, code, message, () -> service.create(CUSTOMER, r.build()));
            verify(repository, never()).lockCustomer(anyInt());
            verify(repository, never()).save(any());
        }

        // Lỗi 400 ADDRESS_INVALID khi thêm địa chỉ
        void invalid(String message, Req r) {
            rejected("ADDRESS_INVALID", message, r);
        }
    }

    @Nested
    @DisplayName("ShippingAddressService.create(int userId, ShippingAddressRequest request)")
    class CreateTests extends ServiceTests {

        @Test
        @DisplayName("UTC-ADR-001: Địa chỉ đầu tiên tự thành mặc định")
        void adr001() {
            when(repository.countActive(CUSTOMER)).thenReturn(0);

            ShippingAddressEntity a = created(new Req());

            InOrder order = inOrder(repository);
            order.verify(repository).lockCustomer(CUSTOMER);
            order.verify(repository).countActive(CUSTOMER);
            order.verify(repository).save(a);
            assertEquals(CUSTOMER, a.userId());
            assertEquals("Nguyễn Văn An", a.recipientName());
            assertEquals("0912345678", a.phone());
            assertEquals("Thành phố Hà Nội", a.provinceName());
            assertEquals("Phường Ba Đình", a.wardName());
            assertEquals("Số 12 Lê Lợi", a.addressDetail());
            assertTrue(a.isDefault());
            verify(repository, never()).clearDefault(anyInt());
        }

        @Test
        @DisplayName("UTC-ADR-002: Chọn làm mặc định thì bỏ mặc định cũ trước khi lưu")
        void adr002() {
            when(repository.countActive(CUSTOMER)).thenReturn(2);
            Req r = new Req();
            r.isDefault = true;

            ShippingAddressEntity a = created(r);

            InOrder order = inOrder(repository);
            order.verify(repository).clearDefault(CUSTOMER);
            order.verify(repository).save(a);
            assertTrue(a.isDefault());
        }

        @Test
        @DisplayName("UTC-ADR-003: Không chọn mặc định thì giữ mặc định cũ")
        void adr003() {
            when(repository.countActive(CUSTOMER)).thenReturn(2);

            ShippingAddressEntity a = created(new Req());

            assertFalse(a.isDefault());
            verify(repository, never()).clearDefault(anyInt());
        }

        @Test
        @DisplayName("UTC-ADR-004: isDefault = null coi như không chọn mặc định")
        void adr004() {
            when(repository.countActive(CUSTOMER)).thenReturn(2);
            Req r = new Req();
            r.isDefault = null;

            assertFalse(created(r).isDefault());
            verify(repository, never()).clearDefault(anyInt());
        }

        @Test
        @DisplayName("UTC-ADR-005: Thêm địa chỉ thứ 5 được lưu")
        void adr005() {
            when(repository.countActive(CUSTOMER)).thenReturn(4);

            created(new Req());
        }

        @Test
        @DisplayName("UTC-ADR-006: Đã có 5 địa chỉ thì không thêm được")
        void adr006() {
            when(repository.countActive(CUSTOMER)).thenReturn(5);
            Req r = new Req();
            r.isDefault = true;

            api(409, "ADDRESS_LIMIT", "Bạn chỉ được lưu tối đa 5 địa chỉ giao hàng.",
                    () -> service.create(CUSTOMER, r.build()));
            verify(repository, never()).clearDefault(anyInt());
            verify(repository, never()).save(any());
        }

        @Test
        @DisplayName("UTC-ADR-007: Chuẩn hóa khoảng trắng tên, số điện thoại, địa chỉ")
        void adr007() {
            Req r = new Req();
            r.name = "  Nguyễn   Văn  An ";
            r.phone = " 091 234.56-78 ";
            r.detail = "  Số 12 Lê Lợi  ";

            ShippingAddressEntity a = created(r);

            assertEquals("Nguyễn Văn An", a.recipientName());
            assertEquals("0912345678", a.phone());
            assertEquals("Số 12 Lê Lợi", a.addressDetail());
        }

        @Test
        @DisplayName("UTC-ADR-008: Tên tỉnh và phường lấy theo danh mục")
        void adr008() {
            Req r = new Req();
            r.provinceName = "HN";
            r.wardName = "Ba Dinh";

            ShippingAddressEntity a = created(r);

            assertEquals("1", a.provinceCode());
            assertEquals("Thành phố Hà Nội", a.provinceName());
            assertEquals("4", a.wardCode());
            assertEquals("Phường Ba Đình", a.wardName());
        }

        @Test
        @DisplayName("UTC-ADR-009: Danh mục không truy cập được thì giữ tên gửi lên")
        void adr009() {
            when(catalog.province("1")).thenReturn(new Unavailable());
            Req r = new Req();
            r.provinceName = "HN";
            r.wardName = "Ba Dinh";

            ShippingAddressEntity a = created(r);

            assertEquals("HN", a.provinceName());
            assertEquals("Ba Dinh", a.wardName());
        }

        @Test
        @DisplayName("UTC-ADR-010: Tỉnh không có trong danh mục")
        void adr010() {
            when(catalog.province("1")).thenReturn(new NotFound());
            invalid("Tỉnh/Thành phố không hợp lệ. Vui lòng chọn lại.", new Req());
        }

        @Test
        @DisplayName("UTC-ADR-011: Phường không thuộc tỉnh đã chọn")
        void adr011() {
            Req r = new Req();
            r.wardCode = "999";
            invalid("Phường/Xã không thuộc Tỉnh/Thành phố đã chọn. Vui lòng chọn lại.", r);
        }

        @Test
        @DisplayName("UTC-ADR-012: Tên người nhận chỉ có khoảng trắng")
        void adr012() {
            Req r = new Req();
            r.name = "   ";
            invalid("Tên người nhận là bắt buộc.", r);
        }

        @Test
        @DisplayName("UTC-ADR-013: Tên người nhận có chữ số")
        void adr013() {
            Req r = new Req();
            r.name = "Nguyen Van 2";
            invalid("Tên người nhận chỉ được gồm chữ cái và khoảng trắng.", r);
        }

        @Test
        @DisplayName("UTC-ADR-014: Tên có dấu dạng tổ hợp (NFD) vẫn hợp lệ")
        void adr014() {
            Req r = new Req();
            r.name = Normalizer.normalize("Lê Thị Hà", Normalizer.Form.NFD);

            assertEquals(r.name, created(r).recipientName());
        }

        @Test
        @DisplayName("UTC-ADR-015: Tên 3 ký tự")
        void adr015() {
            Req r = new Req();
            r.name = "Anh";
            invalid(NAME_LENGTH, r);
        }

        @Test
        @DisplayName("UTC-ADR-016: Tên 4 ký tự được lưu")
        void adr016() {
            Req r = new Req();
            r.name = "Linh";

            assertEquals("Linh", created(r).recipientName());
        }

        @Test
        @DisplayName("UTC-ADR-017: Tên 30 ký tự được lưu")
        void adr017() {
            Req r = new Req();
            r.name = "Nguyễn Thị Minh Khai Phương Th";
            assertEquals(30, r.name.length());

            assertEquals(r.name, created(r).recipientName());
        }

        @Test
        @DisplayName("UTC-ADR-018: Tên 31 ký tự")
        void adr018() {
            Req r = new Req();
            r.name = "Nguyễn Thị Minh Khai Phương Tha";
            assertEquals(31, r.name.length());
            invalid(NAME_LENGTH, r);
        }

        @Test
        @DisplayName("UTC-ADR-019: Tên 'A   Bc' gộp khoảng trắng còn 4 ký tự")
        void adr019() {
            Req r = new Req();
            r.name = "A   Bc";

            assertEquals("A Bc", created(r).recipientName());
        }

        @Test
        @DisplayName("UTC-ADR-020: Thiếu số điện thoại")
        void adr020() {
            Req r = new Req();
            r.phone = null;
            invalid("Số điện thoại là bắt buộc.", r);
        }

        @Test
        @DisplayName("UTC-ADR-021: Số điện thoại nhập 21 ký tự")
        void adr021() {
            Req r = new Req();
            r.phone = "0912 345 678 0912 345";
            assertEquals(21, r.phone.length());
            invalid("Số điện thoại phải từ 1 đến 20 ký tự.", r);
        }

        @Test
        @DisplayName("UTC-ADR-022: Số điện thoại 9 chữ số")
        void adr022() {
            Req r = new Req();
            r.phone = "091234567";
            rejected("PHONE_INVALID", PHONE_RULE, r);
            verify(repository, never()).knownPhones(anyInt());
        }

        @Test
        @DisplayName("UTC-ADR-023: Số điện thoại 11 chữ số")
        void adr023() {
            Req r = new Req();
            r.phone = "09123456789";
            rejected("PHONE_INVALID", PHONE_RULE, r);
        }

        @Test
        @DisplayName("UTC-ADR-024: Số điện thoại không bắt đầu bằng 0")
        void adr024() {
            Req r = new Req();
            r.phone = "1912345678";
            rejected("PHONE_INVALID", PHONE_RULE, r);
        }

        @Test
        @DisplayName("UTC-ADR-025: Số cũ khách đã dùng được chấp nhận")
        void adr025() {
            when(repository.knownPhones(CUSTOMER)).thenReturn(List.of("+84900000003"));
            Req r = new Req();
            r.phone = "+84900000003";

            assertEquals("+84900000003", created(r).phone());
        }

        @Test
        @DisplayName("UTC-ADR-026: Số cũ trong dữ liệu có khoảng trắng / null vẫn so khớp")
        void adr026() {
            when(repository.knownPhones(CUSTOMER)).thenReturn(java.util.Arrays.asList(null, " +84900000003 "));
            Req r = new Req();
            r.phone = "+84900000003";

            assertEquals("+84900000003", created(r).phone());
        }

        @Test
        @DisplayName("UTC-ADR-027: Số sai mẫu và khách chưa từng dùng")
        void adr027() {
            when(repository.knownPhones(CUSTOMER)).thenReturn(List.of("0987654321"));
            Req r = new Req();
            r.phone = "+84900000003";
            rejected("PHONE_INVALID", PHONE_RULE, r);
        }

        @Test
        @DisplayName("UTC-ADR-028: Thiếu mã tỉnh")
        void adr028() {
            Req r = new Req();
            r.provinceCode = null;
            invalid("Tỉnh/Thành phố là bắt buộc.", r);
        }

        @Test
        @DisplayName("UTC-ADR-029: Mã tỉnh không phải số")
        void adr029() {
            Req r = new Req();
            r.provinceCode = "HN";
            invalid("Tỉnh/Thành phố không hợp lệ. Vui lòng chọn lại.", r);
            verify(catalog, never()).province(any());
        }

        @Test
        @DisplayName("UTC-ADR-030: Mã tỉnh 21 ký tự")
        void adr030() {
            Req r = new Req();
            r.provinceCode = "1".repeat(21);
            invalid("Tỉnh/Thành phố phải từ 1 đến 20 ký tự.", r);
        }

        @Test
        @DisplayName("UTC-ADR-031: Tên tỉnh 101 ký tự")
        void adr031() {
            Req r = new Req();
            r.provinceName = "T".repeat(101);
            invalid("Tỉnh/Thành phố phải từ 1 đến 100 ký tự.", r);
        }

        @Test
        @DisplayName("UTC-ADR-032: Thiếu mã phường")
        void adr032() {
            Req r = new Req();
            r.wardCode = "";
            invalid("Phường/Xã là bắt buộc.", r);
        }

        @Test
        @DisplayName("UTC-ADR-033: Mã phường không phải số")
        void adr033() {
            Req r = new Req();
            r.wardCode = "4a";
            invalid("Phường/Xã không hợp lệ. Vui lòng chọn lại.", r);
        }

        @Test
        @DisplayName("UTC-ADR-034: Tên phường 101 ký tự")
        void adr034() {
            Req r = new Req();
            r.wardName = "P".repeat(101);
            invalid("Phường/Xã phải từ 1 đến 100 ký tự.", r);
        }

        @Test
        @DisplayName("UTC-ADR-035: Tên phường 100 ký tự được lưu (danh mục không truy cập được)")
        void adr035() {
            when(catalog.province("1")).thenReturn(new Unavailable());
            Req r = new Req();
            r.wardName = "P".repeat(100);

            assertEquals(100, created(r).wardName().length());
        }

        @Test
        @DisplayName("UTC-ADR-036: Số nhà, tên đường chỉ có khoảng trắng")
        void adr036() {
            Req r = new Req();
            r.detail = "   ";
            invalid("Số nhà, tên đường là bắt buộc.", r);
        }

        @Test
        @DisplayName("UTC-ADR-037: Số nhà, tên đường 1 ký tự")
        void adr037() {
            Req r = new Req();
            r.detail = "A";
            invalid(DETAIL_LENGTH, r);
        }

        @Test
        @DisplayName("UTC-ADR-038: Số nhà, tên đường 2 ký tự được lưu")
        void adr038() {
            Req r = new Req();
            r.detail = "12";

            assertEquals("12", created(r).addressDetail());
        }

        @Test
        @DisplayName("UTC-ADR-039: Số nhà, tên đường 255 ký tự được lưu")
        void adr039() {
            Req r = new Req();
            r.detail = "D".repeat(255);

            assertEquals(255, created(r).addressDetail().length());
        }

        @Test
        @DisplayName("UTC-ADR-040: Số nhà, tên đường 256 ký tự")
        void adr040() {
            Req r = new Req();
            r.detail = "D".repeat(256);
            invalid(DETAIL_LENGTH, r);
        }
    }

    @Nested
    @DisplayName("ShippingAddressService.update(int userId, int addressId, ShippingAddressRequest request)")
    class UpdateTests extends ServiceTests {

        // Mẫu A với địa chỉ mới "Số 99 Trần Hưng Đạo"
        Req changes(boolean isDefault) {
            Req r = new Req();
            r.detail = "Số 99 Trần Hưng Đạo";
            r.isDefault = isDefault;
            return r;
        }

        @Test
        @DisplayName("UTC-ADR-041: Sửa nội dung địa chỉ, không đổi mặc định")
        void adr041() {
            ShippingAddressEntity a = address(11, false);
            given(a);

            service.update(CUSTOMER, 11, changes(false).build());

            InOrder order = inOrder(repository);
            order.verify(repository).lockCustomer(CUSTOMER);
            order.verify(repository).findActive(CUSTOMER, 11);
            assertEquals("Nguyễn Văn An", a.recipientName());
            assertEquals("0912345678", a.phone());
            assertEquals("Thành phố Hà Nội", a.provinceName());
            assertEquals("Phường Ba Đình", a.wardName());
            assertEquals("Số 99 Trần Hưng Đạo", a.addressDetail());
            assertFalse(a.isDefault());
            verify(repository, never()).clearDefault(anyInt());
            verify(repository, never()).markDefault(anyInt(), anyInt());
        }

        @Test
        @DisplayName("UTC-ADR-042: Sửa và chọn làm mặc định")
        void adr042() {
            ShippingAddressEntity a = address(11, false);
            given(a);

            service.update(CUSTOMER, 11, changes(true).build());

            InOrder order = inOrder(repository);
            order.verify(repository).clearDefault(CUSTOMER);
            order.verify(repository).markDefault(CUSTOMER, 11);
            assertEquals("Số 99 Trần Hưng Đạo", a.addressDetail());
        }

        @Test
        @DisplayName("UTC-ADR-043: Địa chỉ mặc định sửa với isDefault = false vẫn là mặc định")
        void adr043() {
            ShippingAddressEntity a = address(11, true);
            given(a);

            service.update(CUSTOMER, 11, changes(false).build());

            assertTrue(a.isDefault());
            verify(repository, never()).clearDefault(anyInt());
        }

        @Test
        @DisplayName("UTC-ADR-044: Chuẩn hóa tên và lấy tên phường theo danh mục khi sửa")
        void adr044() {
            ShippingAddressEntity a = address(11, false);
            given(a);
            Req r = changes(false);
            r.name = "  Trần   Thị Bình ";
            r.wardCode = "7";
            r.wardName = "Hoan Kiem";

            service.update(CUSTOMER, 11, r.build());

            assertEquals("Trần Thị Bình", a.recipientName());
            assertEquals("7", a.wardCode());
            assertEquals("Phường Hoàn Kiếm", a.wardName());
        }

        @Test
        @DisplayName("UTC-ADR-045: Địa chỉ không tồn tại")
        void adr045() {
            api(404, "ADDRESS_NOT_FOUND", NOT_FOUND, () -> service.update(CUSTOMER, 99, changes(true).build()));
            verify(repository, never()).markDefault(anyInt(), anyInt());
        }

        @Test
        @DisplayName("UTC-ADR-046: Số điện thoại sai thì không khóa khách, không tìm địa chỉ")
        void adr046() {
            ShippingAddressEntity a = address(11, false);
            given(a);
            Req r = changes(false);
            r.phone = "12345";

            api(400, "PHONE_INVALID", PHONE_RULE, () -> service.update(CUSTOMER, 11, r.build()));
            verify(repository, never()).lockCustomer(anyInt());
            verify(repository, never()).findActive(anyInt(), anyInt());
            assertEquals("12 Lê Lợi", a.addressDetail());
        }

        @Test
        @DisplayName("UTC-ADR-047: Tỉnh không có trong danh mục thì địa chỉ giữ nguyên")
        void adr047() {
            ShippingAddressEntity a = address(11, false);
            given(a);
            when(catalog.province("1")).thenReturn(new NotFound());

            api(400, "ADDRESS_INVALID", "Tỉnh/Thành phố không hợp lệ. Vui lòng chọn lại.",
                    () -> service.update(CUSTOMER, 11, changes(false).build()));
            assertEquals("12 Lê Lợi", a.addressDetail());
            assertEquals("Thành phố Hồ Chí Minh", a.provinceName());
        }
    }

    @Nested
    @DisplayName("ShippingAddressService.setDefault(int userId, int addressId)")
    class SetDefaultTests extends ServiceTests {

        @Test
        @DisplayName("UTC-ADR-048: Đặt địa chỉ làm mặc định")
        void adr048() {
            given(address(12, false));

            service.setDefault(CUSTOMER, 12);

            InOrder order = inOrder(repository);
            order.verify(repository).lockCustomer(CUSTOMER);
            order.verify(repository).findActive(CUSTOMER, 12);
            order.verify(repository).clearDefault(CUSTOMER);
            order.verify(repository).markDefault(CUSTOMER, 12);
        }

        @Test
        @DisplayName("UTC-ADR-049: Địa chỉ đã là mặc định vẫn đặt lại bình thường")
        void adr049() {
            given(address(11, true));

            service.setDefault(CUSTOMER, 11);

            InOrder order = inOrder(repository);
            order.verify(repository).clearDefault(CUSTOMER);
            order.verify(repository).markDefault(CUSTOMER, 11);
        }

        @Test
        @DisplayName("UTC-ADR-050: Địa chỉ không tồn tại")
        void adr050() {
            api(404, "ADDRESS_NOT_FOUND", NOT_FOUND, () -> service.setDefault(CUSTOMER, 77));
            verify(repository, never()).clearDefault(anyInt());
            verify(repository, never()).markDefault(anyInt(), anyInt());
        }
    }

    @Nested
    @DisplayName("ShippingAddressService.delete(int userId, int addressId)")
    class DeleteTests extends ServiceTests {

        @Test
        @DisplayName("UTC-ADR-051: Xóa mềm địa chỉ không mặc định")
        void adr051() {
            ShippingAddressEntity a = address(12, false);
            given(a);

            service.delete(CUSTOMER, 12);

            verify(repository).lockCustomer(CUSTOMER);
            assertTrue(a.isDeleted());
            verify(repository, never()).delete(any());
        }

        @Test
        @DisplayName("UTC-ADR-052: Không xóa được địa chỉ mặc định")
        void adr052() {
            ShippingAddressEntity a = address(11, true);
            given(a);

            api(409, "DEFAULT_ADDRESS_CANNOT_DELETE",
                    "Không thể xóa địa chỉ mặc định. Vui lòng chọn địa chỉ khác làm mặc định trước.",
                    () -> service.delete(CUSTOMER, 11));
            assertFalse(a.isDeleted());
        }

        @Test
        @DisplayName("UTC-ADR-053: Địa chỉ của khách khác")
        void adr053() {
            when(repository.findActive(CUSTOMER, 20)).thenReturn(Optional.empty());

            api(404, "ADDRESS_NOT_FOUND", NOT_FOUND, () -> service.delete(CUSTOMER, 20));
        }
    }

    @Nested
    @DisplayName("ShippingAddressService.list(int userId)")
    class ListTests extends ServiceTests {

        @Test
        @DisplayName("UTC-ADR-054: Danh sách địa chỉ giữ thứ tự, đủ thông tin")
        void adr054() {
            when(repository.findActiveByUser(CUSTOMER)).thenReturn(List.of(address(11, true), address(12, false)));

            List<ShippingAddressResponse> list = service.list(CUSTOMER);

            assertEquals(List.of(11, 12), list.stream().map(ShippingAddressResponse::addressId).toList());
            assertTrue(list.get(0).isDefault());
            assertFalse(list.get(1).isDefault());
            assertEquals("Trần Thị Bình", list.get(0).recipientName());
        }

        @Test
        @DisplayName("UTC-ADR-055: Khách chưa có địa chỉ")
        void adr055() {
            when(repository.findActiveByUser(CUSTOMER)).thenReturn(List.of());

            assertTrue(service.list(CUSTOMER).isEmpty());
        }
    }

    @Nested
    @DisplayName("ShippingAddressService.detail(int userId, int addressId)")
    class DetailTests extends ServiceTests {

        @Test
        @DisplayName("UTC-ADR-056: Chi tiết địa chỉ")
        void adr056() {
            given(address(11, true));

            ShippingAddressResponse r = service.detail(CUSTOMER, 11);

            assertEquals(new ShippingAddressResponse(11, "Trần Thị Bình", "0987654321", "79", "Thành phố Hồ Chí Minh",
                    "26734", "Phường Bến Nghé", "12 Lê Lợi", true), r);
        }

        @Test
        @DisplayName("UTC-ADR-057: Địa chỉ không tồn tại")
        void adr057() {
            api(404, "ADDRESS_NOT_FOUND", NOT_FOUND, () -> service.detail(CUSTOMER, 99));
        }
    }

    // ================================================================== AddressCatalog

    @Nested
    @DisplayName("AddressCatalog.province(String code)")
    class CatalogTests {
        static final String HANOI_JSON = """
                {"code": 1, "name": "Thành phố Hà Nội",
                 "wards": [{"code": 4, "name": "Phường Ba Đình"}, {"code": 7, "name": "Phường Hoàn Kiếm"}]}""";

        AddressCatalog catalog;
        HttpClient http;
        HttpResponse<String> response;
        Map<String, Province> cache;

        @BeforeEach
        @SuppressWarnings("unchecked")
        void setUp() {
            catalog = new AddressCatalog();
            http = mock(HttpClient.class);
            response = mock(HttpResponse.class);
            ReflectionTestUtils.setField(catalog, "http", http);
            cache = (Map<String, Province>) ReflectionTestUtils.getField(catalog, "cache");
        }

        @AfterEach
        void clearInterrupt() {
            Thread.interrupted();
        }

        // API trả mã HTTP và nội dung
        void apiReturns(int status, String body) throws Exception {
            when(response.statusCode()).thenReturn(status);
            when(response.body()).thenReturn(body);
            doReturn(response).when(http).send(any(), any());
        }

        // Bản đã nhớ của tỉnh 1, nạp cách đây một khoảng thời gian
        Province remembered(Duration age) {
            Province p = new Province("Hà Nội (cũ)", Map.of("4", "Ba Đình (cũ)"), Instant.now().minus(age));
            cache.put("1", p);
            return p;
        }

        @Test
        @DisplayName("UTC-ADR-058: Đã nhớ trong 24 giờ thì không gọi API")
        void adr058() throws Exception {
            Province p = remembered(Duration.ofHours(1));

            assertEquals(new Found(p), catalog.province("1"));
            verify(http, never()).send(any(), any());
        }

        @Test
        @DisplayName("UTC-ADR-059: Gọi API, đọc tên tỉnh và các phường rồi nhớ lại")
        void adr059() throws Exception {
            apiReturns(200, HANOI_JSON);

            Result result = catalog.province("1");

            ArgumentCaptor<HttpRequest> request = ArgumentCaptor.forClass(HttpRequest.class);
            verify(http).send(request.capture(), any());
            assertEquals(URI.create("https://provinces.open-api.vn/api/v2/p/1?depth=2"), request.getValue().uri());
            Province p = assertInstanceOf(Found.class, result).province();
            assertEquals("Thành phố Hà Nội", p.name());
            assertEquals(Map.of("4", "Phường Ba Đình", "7", "Phường Hoàn Kiếm"), p.wards());
            assertSame(p, cache.get("1"));
        }

        @Test
        @DisplayName("UTC-ADR-060: Bản nhớ quá 24 giờ thì gọi API lấy bản mới")
        void adr060() throws Exception {
            remembered(Duration.ofHours(25));
            apiReturns(200, HANOI_JSON);

            Province p = assertInstanceOf(Found.class, catalog.province("1")).province();

            assertEquals("Thành phố Hà Nội", p.name());
            verify(http).send(any(), any());
        }

        @Test
        @DisplayName("UTC-ADR-061: API trả 404 là tỉnh không tồn tại")
        void adr061() throws Exception {
            apiReturns(404, "");

            assertInstanceOf(NotFound.class, catalog.province("999"));
            assertTrue(cache.isEmpty());
        }

        @Test
        @DisplayName("UTC-ADR-062: API lỗi 500, chưa có bản nhớ")
        void adr062() throws Exception {
            apiReturns(500, "");

            assertInstanceOf(Unavailable.class, catalog.province("1"));
        }

        @Test
        @DisplayName("UTC-ADR-063: API lỗi 500 thì dùng bản nhớ cũ")
        void adr063() throws Exception {
            Province old = remembered(Duration.ofHours(25));
            apiReturns(500, "");

            assertEquals(new Found(old), catalog.province("1"));
        }

        @Test
        @DisplayName("UTC-ADR-064: Lỗi mạng, chưa có bản nhớ")
        void adr064() throws Exception {
            doThrow(new IOException("timeout")).when(http).send(any(), any());

            assertInstanceOf(Unavailable.class, catalog.province("1"));
        }

        @Test
        @DisplayName("UTC-ADR-065: Bị ngắt (interrupt) thì dùng bản nhớ cũ và giữ cờ interrupt")
        void adr065() throws Exception {
            Province old = remembered(Duration.ofHours(25));
            doThrow(new InterruptedException()).when(http).send(any(), any());

            assertEquals(new Found(old), catalog.province("1"));
            assertTrue(Thread.currentThread().isInterrupted());
        }
    }
}
