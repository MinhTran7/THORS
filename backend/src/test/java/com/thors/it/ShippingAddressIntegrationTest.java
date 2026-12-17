package com.thors.it;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import com.thors.module.account.entity.Account;
import com.thors.module.shippingaddress.service.AddressCatalog;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;

/**
 * Integration test Địa chỉ giao hàng (Report-5.2, tab Shipping Address): gọi API /api/customer/addresses qua
 * MockMvc với phiên đăng nhập thật → ShippingAddressService → MySQL (H2). Danh mục tỉnh/phường (API mạng ngoài)
 * được thay bằng đồ giả.
 */
@DisplayName("Integration test - Địa chỉ giao hàng")
class ShippingAddressIntegrationTest extends IntegrationTestBase {
    static final String API = "/api/customer/addresses";

    @MockitoBean AddressCatalog catalog;

    Account customer;
    MockHttpSession session;

    // Danh mục giả: tỉnh 01 Hà Nội có phường 00004 Ba Đình và 00008 Ngọc Hà; tỉnh 99 không tồn tại
    @BeforeEach
    void setUp() throws Exception {
        var hanoi = new AddressCatalog.Province("Thành phố Hà Nội",
                Map.of("00004", "Phường Ba Đình", "00008", "Phường Ngọc Hà"), Instant.now());
        when(catalog.province(anyString())).thenReturn(new AddressCatalog.NotFound());
        when(catalog.province("01")).thenReturn(new AddressCatalog.Found(hanoi));
        customer = account("CUSTOMER", "Nguyen Van An", "an@thors.test");
        session = login(customer);
    }

    // Dữ liệu địa chỉ hợp lệ, có thể sửa từng trường
    Map<String, Object> address(String name, boolean isDefault) {
        Map<String, Object> body = new HashMap<>();
        body.put("recipientName", name);
        body.put("phone", "0912345678");
        body.put("provinceCode", "01");
        body.put("provinceName", "Hà Nội");
        body.put("wardCode", "00004");
        body.put("wardName", "Ba Đình");
        body.put("addressDetail", "12 Kim Mã");
        body.put("isDefault", isDefault);
        return body;
    }

    // Thêm địa chỉ qua API, kiểm tra 201 và trả về id mới nhất
    int create(Map<String, Object> body, MockHttpSession s) throws Exception {
        var r = post(API, body, s);
        assertEquals(201, r.getStatus(), r.getContentAsString());
        return count("SELECT MAX(address_id) FROM shipping_address");
    }

    int activeCount(int userId) {
        return count("SELECT COUNT(*) FROM shipping_address WHERE user_id = ? AND is_deleted = 0", userId);
    }

    int defaultId(int userId) {
        return count("SELECT address_id FROM shipping_address WHERE user_id = ? AND is_default = 1", userId);
    }

    // ------------------------------------------------------------------ Thêm địa chỉ

    @Test
    @DisplayName("IT-ADR-01: Địa chỉ đầu tiên tự thành mặc định, tên tỉnh/phường lấy từ danh mục")
    void itAdr01() throws Exception {
        var body = address("  Tran   Thi Binh ", false);
        body.put("phone", "091.234-5678");

        var r = post(API, body, session);

        assertEquals(201, r.getStatus(), r.getContentAsString());
        var row = db.queryForMap("SELECT * FROM shipping_address WHERE user_id = ?", customer.id());
        assertEquals("Tran Thi Binh", row.get("recipient_name"));
        assertEquals("0912345678", row.get("phone"));
        assertEquals("Thành phố Hà Nội", row.get("province_name"));
        assertEquals("Phường Ba Đình", row.get("ward_name"));
        assertEquals(1, ((Number) row.get("is_default")).intValue());
        assertEquals(0, ((Number) row.get("is_deleted")).intValue());
    }

    @Test
    @DisplayName("IT-ADR-02: Thêm địa chỉ mặc định mới thì địa chỉ mặc định cũ bị bỏ mặc định")
    void itAdr02() throws Exception {
        int first = create(address("Dia Chi Mot", false), session);
        int second = create(address("Dia Chi Hai", true), session);

        assertEquals(second, defaultId(customer.id()));
        assertEquals(0, count("SELECT is_default FROM shipping_address WHERE address_id = ?", first));
        assertEquals(1, count("SELECT COUNT(*) FROM shipping_address WHERE user_id = ? AND is_default = 1",
                customer.id()));
    }

    @Test
    @DisplayName("IT-ADR-03: Đã có 5 địa chỉ thì không thêm được địa chỉ thứ 6")
    void itAdr03() throws Exception {
        for (int i = 0; i < 5; i++) create(address("Nguoi Nhan " + "ABCDE".charAt(i), false), session);

        var r = post(API, address("Nguoi Nhan Sau", false), session);

        error(r, 409, "ADDRESS_LIMIT", "Bạn chỉ được lưu tối đa 5 địa chỉ giao hàng.");
        assertEquals(5, activeCount(customer.id()));
    }

    @Test
    @DisplayName("IT-ADR-04: Địa chỉ đã xóa không tính vào giới hạn 5 địa chỉ")
    void itAdr04() throws Exception {
        int last = 0;
        for (int i = 0; i < 5; i++) last = create(address("Nguoi Nhan " + "ABCDE".charAt(i), false), session);
        assertEquals(204, send(MockMvcRequestBuilders.delete(API + "/" + last), session).getStatus());

        var r = post(API, address("Nguoi Nhan Moi", false), session);

        assertEquals(201, r.getStatus(), r.getContentAsString());
        assertEquals(5, activeCount(customer.id()));
        assertEquals(6, count("SELECT COUNT(*) FROM shipping_address WHERE user_id = ?", customer.id()));
    }

    @Test
    @DisplayName("IT-ADR-05: Số điện thoại sai định dạng bị từ chối, không lưu gì")
    void itAdr05() throws Exception {
        var body = address("Tran Thi Binh", false);
        body.put("phone", "123456789");

        var r = post(API, body, session);

        error(r, 400, "PHONE_INVALID", "Số điện thoại gồm 10 chữ số, bắt đầu bằng 0 (ví dụ 0912345678).");
        assertEquals(0, count("SELECT COUNT(*) FROM shipping_address"));
    }

    @Test
    @DisplayName("IT-ADR-06: Số điện thoại cũ đã lưu trong tài khoản vẫn được chấp nhận dù khác mẫu")
    void itAdr06() throws Exception {
        var old = account("CUSTOMER", "Le Van Cuong", "cuong@thors.test");
        db.update("UPDATE `user` SET phone = '+84912345678' WHERE user_id = ?", old.id()); // số cũ có từ trước
        var s = login(old);
        var body = address("Le Van Cuong", false);
        body.put("phone", "+84912345678");

        var r = post(API, body, s);

        assertEquals(201, r.getStatus(), r.getContentAsString());
        assertEquals("+84912345678", string("SELECT phone FROM shipping_address WHERE user_id = ?", old.id()));
    }

    @Test
    @DisplayName("IT-ADR-07: Tỉnh không có trong danh mục hoặc phường không thuộc tỉnh bị từ chối")
    void itAdr07() throws Exception {
        var badProvince = address("Tran Thi Binh", false);
        badProvince.put("provinceCode", "99");
        var badWard = address("Tran Thi Binh", false);
        badWard.put("wardCode", "26734");

        error(post(API, badProvince, session), 400, "ADDRESS_INVALID",
                "Tỉnh/Thành phố không hợp lệ. Vui lòng chọn lại.");
        error(post(API, badWard, session), 400, "ADDRESS_INVALID",
                "Phường/Xã không thuộc Tỉnh/Thành phố đã chọn. Vui lòng chọn lại.");
        assertEquals(0, count("SELECT COUNT(*) FROM shipping_address"));
    }

    @Test
    @DisplayName("IT-ADR-08: Danh mục địa chỉ không truy cập được thì vẫn lưu với tên khách gửi lên")
    void itAdr08() throws Exception {
        when(catalog.province("79")).thenReturn(new AddressCatalog.Unavailable());
        var body = address("Tran Thi Binh", false);
        body.put("provinceCode", "79");
        body.put("provinceName", "TP Hồ Chí Minh");
        body.put("wardCode", "26734");
        body.put("wardName", "Phường Bến Thành");

        var r = post(API, body, session);

        assertEquals(201, r.getStatus(), r.getContentAsString());
        var row = db.queryForMap("SELECT * FROM shipping_address WHERE user_id = ?", customer.id());
        assertEquals("TP Hồ Chí Minh", row.get("province_name"));
        assertEquals("Phường Bến Thành", row.get("ward_name"));
    }

    // ------------------------------------------------------------------ Sửa địa chỉ, đặt mặc định

    @Test
    @DisplayName("IT-ADR-09: Sửa địa chỉ cập nhật dữ liệu trong DB, giữ nguyên địa chỉ mặc định")
    void itAdr09() throws Exception {
        int id = create(address("Tran Thi Binh", false), session);
        var body = address("Pham Van Dung", false);
        body.put("phone", "0987654321");
        body.put("wardCode", "00008");
        body.put("addressDetail", "45 Đội Cấn");

        var r = put(API + "/" + id, body, session);

        assertEquals(204, r.getStatus(), r.getContentAsString());
        var row = db.queryForMap("SELECT * FROM shipping_address WHERE address_id = ?", id);
        assertEquals("Pham Van Dung", row.get("recipient_name"));
        assertEquals("0987654321", row.get("phone"));
        assertEquals("Phường Ngọc Hà", row.get("ward_name"));
        assertEquals("45 Đội Cấn", row.get("address_detail"));
        assertEquals(1, ((Number) row.get("is_default")).intValue());
    }

    @Test
    @DisplayName("IT-ADR-10: Sửa địa chỉ và chọn làm mặc định thì đổi địa chỉ mặc định")
    void itAdr10() throws Exception {
        int first = create(address("Dia Chi Mot", false), session);
        int second = create(address("Dia Chi Hai", false), session);

        var r = put(API + "/" + second, address("Dia Chi Hai", true), session);

        assertEquals(204, r.getStatus(), r.getContentAsString());
        assertEquals(second, defaultId(customer.id()));
        assertEquals(0, count("SELECT is_default FROM shipping_address WHERE address_id = ?", first));
    }

    @Test
    @DisplayName("IT-ADR-11: Đặt một địa chỉ làm mặc định qua PATCH /{id}/default")
    void itAdr11() throws Exception {
        create(address("Dia Chi Mot", false), session);
        int second = create(address("Dia Chi Hai", false), session);

        var r = patch(API + "/" + second + "/default", null, session);

        assertEquals(204, r.getStatus(), r.getContentAsString());
        assertEquals(second, defaultId(customer.id()));
        assertEquals(1, count("SELECT COUNT(*) FROM shipping_address WHERE user_id = ? AND is_default = 1",
                customer.id()));
    }

    // ------------------------------------------------------------------ Xóa địa chỉ

    @Test
    @DisplayName("IT-ADR-12: Xóa địa chỉ không mặc định là xóa mềm, không còn trong danh sách")
    void itAdr12() throws Exception {
        create(address("Dia Chi Mot", false), session);
        int second = create(address("Dia Chi Hai", false), session);

        var r = send(MockMvcRequestBuilders.delete(API + "/" + second), session);

        assertEquals(204, r.getStatus(), r.getContentAsString());
        assertEquals(1, count("SELECT is_deleted FROM shipping_address WHERE address_id = ?", second));
        assertEquals(1, body(get(API, session)).size());
        error(get(API + "/" + second, session), 404, "ADDRESS_NOT_FOUND", "Không tìm thấy địa chỉ giao hàng.");
    }

    @Test
    @DisplayName("IT-ADR-13: Không xóa được địa chỉ mặc định")
    void itAdr13() throws Exception {
        int first = create(address("Dia Chi Mot", false), session);

        var r = send(MockMvcRequestBuilders.delete(API + "/" + first), session);

        error(r, 409, "DEFAULT_ADDRESS_CANNOT_DELETE",
                "Không thể xóa địa chỉ mặc định. Vui lòng chọn địa chỉ khác làm mặc định trước.");
        assertEquals(0, count("SELECT is_deleted FROM shipping_address WHERE address_id = ?", first));
        assertEquals(first, defaultId(customer.id()));
    }

    // ------------------------------------------------------------------ Xem địa chỉ

    @Test
    @DisplayName("IT-ADR-14: Danh sách xếp địa chỉ mặc định trước rồi mới nhất trước; xem chi tiết đúng dữ liệu")
    void itAdr14() throws Exception {
        int first = create(address("Dia Chi Mot", false), session);
        int second = create(address("Dia Chi Hai", false), session);
        int third = create(address("Dia Chi Ba", false), session);

        JsonNode list = body(get(API, session));
        JsonNode detail = body(get(API + "/" + second, session));

        assertEquals(3, list.size());
        assertEquals(first, list.get(0).path("addressId").asInt());
        assertTrue(list.get(0).path("isDefault").asBoolean());
        assertEquals(third, list.get(1).path("addressId").asInt());
        assertEquals(second, list.get(2).path("addressId").asInt());
        assertEquals("Dia Chi Hai", detail.path("recipientName").asText());
        assertEquals("Thành phố Hà Nội", detail.path("provinceName").asText());
        assertEquals("Phường Ba Đình", detail.path("wardName").asText());
        assertFalse(detail.path("isDefault").asBoolean());
    }

    @Test
    @DisplayName("IT-ADR-15: Khách khác không xem, sửa, xóa được địa chỉ của mình")
    void itAdr15() throws Exception {
        int id = create(address("Tran Thi Binh", false), session);
        var other = login(account("CUSTOMER", "Hoang Van Em", "em@thors.test"));
        String notFound = "Không tìm thấy địa chỉ giao hàng.";

        error(get(API + "/" + id, other), 404, "ADDRESS_NOT_FOUND", notFound);
        error(put(API + "/" + id, address("Ke La Mat", false), other), 404, "ADDRESS_NOT_FOUND", notFound);
        error(send(MockMvcRequestBuilders.delete(API + "/" + id), other), 404, "ADDRESS_NOT_FOUND", notFound);
        assertEquals(0, body(get(API, other)).size());
        assertEquals("Tran Thi Binh", string("SELECT recipient_name FROM shipping_address WHERE address_id = ?", id));
        assertEquals(0, count("SELECT is_deleted FROM shipping_address WHERE address_id = ?", id));
    }

    // ------------------------------------------------------------------ Phân quyền

    @Test
    @DisplayName("IT-ADR-16: Chưa đăng nhập bị 401, Chủ cửa hàng bị 403, JSON hỏng bị 400")
    void itAdr16() throws Exception {
        var owner = login(account("OWNER", "Chu Cua Hang", "owner@thors.test"));

        error(get(API, null), 401, "UNAUTHENTICATED", "Vui lòng đăng nhập.");
        error(post(API, address("Tran Thi Binh", false), owner), 403, "FORBIDDEN",
                "Yêu cầu không hợp lệ hoặc không có quyền truy cập.");
        error(send(MockMvcRequestBuilders.post(API).contentType(MediaType.APPLICATION_JSON).content("{bad"), session),
                400, "INVALID_REQUEST", "Thông tin gửi lên không đúng định dạng.");
        assertEquals(0, count("SELECT COUNT(*) FROM shipping_address"));
    }
}
