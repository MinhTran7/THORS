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
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;

/**
 * Integration test Địa chỉ giao hàng (Report-5.2, tab ShippingAddressv2): gọi API /api/customer/addresses qua MockMvc
 * với phiên đăng nhập thật → ShippingAddressController → ShippingAddressService → AddressCatalog (danh mục tỉnh/phường,
 * thay bằng đồ giả vì là API mạng ngoài) và ShippingAddressRepository → DB (H2 chế độ MySQL). Kiểm tra thêm trang
 * thanh toán (/api/addresses) đọc và lưu cùng sổ địa chỉ. Mỗi test là một test case của sheet (cùng ID).
 */
@DisplayName("Integration test - Địa chỉ giao hàng")
class ShippingAddressIntegrationTest extends IntegrationTestBase {
    static final String API = "/api/customer/addresses";
    static final String CHECKOUT_API = "/api/addresses";
    static final String NOT_FOUND = "Không tìm thấy địa chỉ giao hàng.";
    static final String BAD_PHONE = "Số điện thoại gồm 10 chữ số, bắt đầu bằng 0 (ví dụ 0912345678).";

    @MockitoBean AddressCatalog catalog;

    Account customer;
    MockHttpSession session;

    // Danh mục giả: tỉnh 01 "Thành phố Hà Nội" có phường 00004 "Phường Ba Đình" và 00008 "Phường Ngọc Hà"; mã khác thì
    // không có. Khách hàng Nguyen Van An đã đăng nhập.
    @BeforeEach
    void setUp() throws Exception {
        var hanoi = new AddressCatalog.Province("Thành phố Hà Nội",
                Map.of("00004", "Phường Ba Đình", "00008", "Phường Ngọc Hà"), Instant.now());
        when(catalog.province(anyString())).thenReturn(new AddressCatalog.NotFound());
        when(catalog.province("01")).thenReturn(new AddressCatalog.Found(hanoi));
        customer = account("CUSTOMER", "Nguyen Van An", "an@thors.test");
        session = login(customer);
    }

    // ------------------------------------------------------------------ dữ liệu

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

    // Thêm n địa chỉ không mặc định (địa chỉ đầu tự thành mặc định); trả id địa chỉ cuối
    int createMany(int n) throws Exception {
        int last = 0;
        for (int i = 0; i < n; i++) last = create(address("Nguoi Nhan " + "ABCDEFG".charAt(i), false), session);
        return last;
    }

    MockHttpServletResponse delete(int id, MockHttpSession s) throws Exception {
        return send(MockMvcRequestBuilders.delete(API + "/" + id), s);
    }

    int addressCount() {
        return count("SELECT COUNT(*) FROM shipping_address");
    }

    int activeCount(int userId) {
        return count("SELECT COUNT(*) FROM shipping_address WHERE user_id = ? AND is_deleted = 0", userId);
    }

    int defaultId(int userId) {
        return count("SELECT address_id FROM shipping_address WHERE user_id = ? AND is_default = 1", userId);
    }

    int defaultCount(int userId) {
        return count("SELECT COUNT(*) FROM shipping_address WHERE user_id = ? AND is_default = 1", userId);
    }

    String column(String name, int id) {
        return string("SELECT " + name + " FROM shipping_address WHERE address_id = ?", id);
    }

    // ------------------------------------------------------------------ Function: Add an address

    @Test
    @DisplayName("IT-ADR-01: Địa chỉ đầu tiên tự thành mặc định; tên, số điện thoại được chuẩn hóa; tên tỉnh/phường lấy từ danh mục")
    void itAdr01() throws Exception {
        var body = address("  Tran   Thi Binh ", false);
        body.put("phone", "091.234-5678");

        var r = post(API, body, session);

        assertEquals(201, r.getStatus(), r.getContentAsString());
        var row = db.queryForMap("SELECT * FROM shipping_address WHERE user_id = ?", customer.id());
        assertEquals("Tran Thi Binh", row.get("recipient_name"));
        assertEquals("0912345678", row.get("phone"));
        assertEquals("01", row.get("province_code"));
        assertEquals("Thành phố Hà Nội", row.get("province_name"));
        assertEquals("Phường Ba Đình", row.get("ward_name"));
        assertEquals("12 Kim Mã", row.get("address_detail"));
        assertEquals(1, ((Number) row.get("is_default")).intValue());
        assertEquals(0, ((Number) row.get("is_deleted")).intValue());
    }

    @Test
    @DisplayName("IT-ADR-02: Thêm địa chỉ mặc định mới thì địa chỉ mặc định cũ bị bỏ mặc định")
    void itAdr02() throws Exception {
        int first = create(address("Dia Chi Mot", false), session);

        int second = create(address("Dia Chi Hai", true), session);

        assertEquals(second, defaultId(customer.id()));
        assertEquals("0", column("is_default", first));
        assertEquals(1, defaultCount(customer.id()));
    }

    @Test
    @DisplayName("IT-ADR-03: Đã có 5 địa chỉ thì không thêm được địa chỉ thứ 6: 409")
    void itAdr03() throws Exception {
        createMany(5);

        var r = post(API, address("Nguoi Nhan Sau", false), session);

        error(r, 409, "ADDRESS_LIMIT", "Bạn chỉ được lưu tối đa 5 địa chỉ giao hàng.");
        assertEquals(5, activeCount(customer.id()));
    }

    @Test
    @DisplayName("IT-ADR-04: Địa chỉ đã xóa không tính vào giới hạn 5 địa chỉ")
    void itAdr04() throws Exception {
        int last = createMany(5);
        assertEquals(204, delete(last, session).getStatus());

        var r = post(API, address("Nguoi Nhan Moi", false), session);

        assertEquals(201, r.getStatus(), r.getContentAsString());
        assertEquals(5, activeCount(customer.id()));
        assertEquals(6, addressCount());
    }

    @Test
    @DisplayName("IT-ADR-05: Số điện thoại sai mẫu: 400, không lưu")
    void itAdr05() throws Exception {
        var body = address("Tran Thi Binh", false);
        body.put("phone", "123456789");

        error(post(API, body, session), 400, "PHONE_INVALID", BAD_PHONE);
        assertEquals(0, addressCount());
    }

    @Test
    @DisplayName("IT-ADR-06: Tên người nhận có chữ số: 400, không lưu")
    void itAdr06() throws Exception {
        error(post(API, address("Tran Thi 2", false), session), 400, "ADDRESS_INVALID",
                "Tên người nhận chỉ được gồm chữ cái và khoảng trắng.");
        assertEquals(0, addressCount());
    }

    @Test
    @DisplayName("IT-ADR-07: Tên người nhận ngắn hơn 4 ký tự: 400, không lưu")
    void itAdr07() throws Exception {
        error(post(API, address("Anh", false), session), 400, "ADDRESS_INVALID",
                "Tên người nhận phải từ 4 đến 30 ký tự.");
        assertEquals(0, addressCount());
    }

    @Test
    @DisplayName("IT-ADR-08: Bỏ trống số nhà, tên đường: 400, không lưu")
    void itAdr08() throws Exception {
        var body = address("Tran Thi Binh", false);
        body.put("addressDetail", "   ");

        error(post(API, body, session), 400, "ADDRESS_INVALID", "Số nhà, tên đường là bắt buộc.");
        assertEquals(0, addressCount());
    }

    @Test
    @DisplayName("IT-ADR-09: Số điện thoại cũ đã lưu trong tài khoản vẫn được chấp nhận dù khác mẫu")
    void itAdr09() throws Exception {
        var old = account("CUSTOMER", "Le Van Cuong", "cuong@thors.test");
        db.update("UPDATE `user` SET phone = '+84912345678' WHERE user_id = ?", old.id());
        var body = address("Le Van Cuong", false);
        body.put("phone", "+84912345678");

        var r = post(API, body, login(old));

        assertEquals(201, r.getStatus(), r.getContentAsString());
        assertEquals("+84912345678", string("SELECT phone FROM shipping_address WHERE user_id = ?", old.id()));
    }

    @Test
    @DisplayName("IT-ADR-10: Tỉnh không có trong danh mục địa chỉ: 400, không lưu")
    void itAdr10() throws Exception {
        var body = address("Tran Thi Binh", false);
        body.put("provinceCode", "99");

        error(post(API, body, session), 400, "ADDRESS_INVALID", "Tỉnh/Thành phố không hợp lệ. Vui lòng chọn lại.");
        assertEquals(0, addressCount());
    }

    @Test
    @DisplayName("IT-ADR-11: Phường không thuộc tỉnh đã chọn: 400, không lưu")
    void itAdr11() throws Exception {
        var body = address("Tran Thi Binh", false);
        body.put("wardCode", "26734");

        error(post(API, body, session), 400, "ADDRESS_INVALID",
                "Phường/Xã không thuộc Tỉnh/Thành phố đã chọn. Vui lòng chọn lại.");
        assertEquals(0, addressCount());
    }

    @Test
    @DisplayName("IT-ADR-12: Danh mục địa chỉ không truy cập được: vẫn lưu với tên tỉnh/phường khách gửi lên")
    void itAdr12() throws Exception {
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

    // ------------------------------------------------------------------ Function: Edit an address

    @Test
    @DisplayName("IT-ADR-13: Sửa địa chỉ: DB cập nhật, tên phường lấy từ danh mục, vẫn là mặc định")
    void itAdr13() throws Exception {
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
    @DisplayName("IT-ADR-14: Sửa địa chỉ và chọn làm mặc định: đổi địa chỉ mặc định")
    void itAdr14() throws Exception {
        int first = create(address("Dia Chi Mot", false), session);
        int second = create(address("Dia Chi Hai", false), session);

        var r = put(API + "/" + second, address("Dia Chi Hai", true), session);

        assertEquals(204, r.getStatus(), r.getContentAsString());
        assertEquals(second, defaultId(customer.id()));
        assertEquals("0", column("is_default", first));
        assertEquals(1, defaultCount(customer.id()));
    }

    @Test
    @DisplayName("IT-ADR-15: Sửa với số điện thoại sai: 400, DB giữ nguyên")
    void itAdr15() throws Exception {
        int id = create(address("Dia Chi Mot", false), session);
        var bad = address("Dia Chi Moi", false);
        bad.put("phone", "12345");

        error(put(API + "/" + id, bad, session), 400, "PHONE_INVALID", BAD_PHONE);
        assertEquals("Dia Chi Mot", column("recipient_name", id));
        assertEquals("0912345678", column("phone", id));
    }

    @Test
    @DisplayName("IT-ADR-16: Sửa địa chỉ đã xóa: 404, DB giữ nguyên")
    void itAdr16() throws Exception {
        create(address("Dia Chi Mot", false), session);
        int second = create(address("Dia Chi Hai", false), session);
        assertEquals(204, delete(second, session).getStatus());

        error(put(API + "/" + second, address("Dia Chi Moi", false), session), 404, "ADDRESS_NOT_FOUND", NOT_FOUND);
        assertEquals("Dia Chi Hai", column("recipient_name", second));
    }

    // ------------------------------------------------------------------ Function: Set the default address

    @Test
    @DisplayName("IT-ADR-17: Đặt một địa chỉ làm mặc định: chỉ còn 1 địa chỉ mặc định")
    void itAdr17() throws Exception {
        int first = create(address("Dia Chi Mot", false), session);
        int second = create(address("Dia Chi Hai", false), session);

        var r = patch(API + "/" + second + "/default", null, session);

        assertEquals(204, r.getStatus(), r.getContentAsString());
        assertEquals(second, defaultId(customer.id()));
        assertEquals("0", column("is_default", first));
        assertEquals(1, defaultCount(customer.id()));
    }

    @Test
    @DisplayName("IT-ADR-18: Đặt địa chỉ đã xóa làm mặc định: 404, mặc định cũ giữ nguyên")
    void itAdr18() throws Exception {
        int first = create(address("Dia Chi Mot", false), session);
        int second = create(address("Dia Chi Hai", false), session);
        assertEquals(204, delete(second, session).getStatus());

        error(patch(API + "/" + second + "/default", null, session), 404, "ADDRESS_NOT_FOUND", NOT_FOUND);
        assertEquals(first, defaultId(customer.id()));
        assertEquals("0", column("is_default", second));
    }

    // ------------------------------------------------------------------ Function: Delete an address

    @Test
    @DisplayName("IT-ADR-19: Xóa địa chỉ không mặc định là xóa mềm, không còn trong danh sách")
    void itAdr19() throws Exception {
        int first = create(address("Dia Chi Mot", false), session);
        int second = create(address("Dia Chi Hai", false), session);

        var r = delete(second, session);

        assertEquals(204, r.getStatus(), r.getContentAsString());
        assertEquals("1", column("is_deleted", second));
        JsonNode list = body(get(API, session));
        assertEquals(1, list.size());
        assertEquals(first, list.get(0).path("addressId").asInt());
    }

    @Test
    @DisplayName("IT-ADR-20: Không xóa được địa chỉ mặc định: 409")
    void itAdr20() throws Exception {
        int first = create(address("Dia Chi Mot", false), session);

        var r = delete(first, session);

        error(r, 409, "DEFAULT_ADDRESS_CANNOT_DELETE",
                "Không thể xóa địa chỉ mặc định. Vui lòng chọn địa chỉ khác làm mặc định trước.");
        assertEquals("0", column("is_deleted", first));
        assertEquals(first, defaultId(customer.id()));
    }

    // ------------------------------------------------------------------ Function: View addresses

    @Test
    @DisplayName("IT-ADR-21: Danh sách xếp địa chỉ mặc định trước rồi mới nhất trước")
    void itAdr21() throws Exception {
        int first = create(address("Dia Chi Mot", false), session);
        int second = create(address("Dia Chi Hai", false), session);
        int third = create(address("Dia Chi Ba", false), session);

        JsonNode list = body(get(API, session));

        assertEquals(3, list.size());
        assertEquals(first, list.get(0).path("addressId").asInt());
        assertTrue(list.get(0).path("isDefault").asBoolean());
        assertEquals(third, list.get(1).path("addressId").asInt());
        assertEquals(second, list.get(2).path("addressId").asInt());
    }

    @Test
    @DisplayName("IT-ADR-22: Xem chi tiết một địa chỉ: đúng dữ liệu đã lưu")
    void itAdr22() throws Exception {
        create(address("Dia Chi Mot", false), session);
        int second = create(address("Dia Chi Hai", false), session);

        JsonNode detail = body(get(API + "/" + second, session));

        assertEquals(second, detail.path("addressId").asInt());
        assertEquals("Dia Chi Hai", detail.path("recipientName").asText());
        assertEquals("0912345678", detail.path("phone").asText());
        assertEquals("Thành phố Hà Nội", detail.path("provinceName").asText());
        assertEquals("Phường Ba Đình", detail.path("wardName").asText());
        assertEquals("12 Kim Mã", detail.path("addressDetail").asText());
        assertFalse(detail.path("isDefault").asBoolean());
    }

    @Test
    @DisplayName("IT-ADR-23: Xem chi tiết địa chỉ đã xóa: 404")
    void itAdr23() throws Exception {
        create(address("Dia Chi Mot", false), session);
        int second = create(address("Dia Chi Hai", false), session);
        assertEquals(204, delete(second, session).getStatus());

        error(get(API + "/" + second, session), 404, "ADDRESS_NOT_FOUND", NOT_FOUND);
    }

    // ------------------------------------------------------------------ Function: Address book at checkout

    @Test
    @DisplayName("IT-ADR-24: Trang thanh toán đọc cùng sổ địa chỉ: mặc định đứng đầu, địa chỉ đã xóa bị ẩn")
    void itAdr24() throws Exception {
        int first = create(address("Dia Chi Mot", false), session);
        int second = create(address("Dia Chi Hai", true), session);
        int third = create(address("Dia Chi Ba", false), session);
        assertEquals(204, delete(third, session).getStatus());

        JsonNode picker = body(get(CHECKOUT_API, session)).path("items");

        assertEquals(2, picker.size(), picker.toString());
        assertEquals(second, picker.get(0).path("id").asInt());
        // H2 trả tên cột viết thường (wardname), MySQL giữ nguyên wardName: đọc được cả hai
        JsonNode top = picker.get(0);
        assertEquals("Phường Ba Đình", (top.has("wardName") ? top.path("wardName") : top.path("wardname")).asText());
        assertEquals(first, picker.get(1).path("id").asInt());
    }

    @Test
    @DisplayName("IT-ADR-25: Địa chỉ lưu ở trang thanh toán hiện ở trang Địa chỉ giao hàng")
    void itAdr25() throws Exception {
        int first = create(address("Dia Chi Mot", false), session);

        var saved = post(CHECKOUT_API, address("Dia Chi Thanh Toan", false), session);

        assertEquals(201, saved.getStatus(), saved.getContentAsString());
        int fromCheckout = body(saved).path("id").asInt();
        JsonNode list = body(get(API, session));
        assertEquals(2, list.size());
        assertEquals(first, list.get(0).path("addressId").asInt());
        assertEquals(fromCheckout, list.get(1).path("addressId").asInt());
        assertEquals("Dia Chi Thanh Toan", list.get(1).path("recipientName").asText());
    }

    @Test
    @DisplayName("IT-ADR-26: Trang Địa chỉ giao hàng và trang thanh toán dùng chung giới hạn 5 địa chỉ")
    void itAdr26() throws Exception {
        createMany(4);
        assertEquals(201, post(CHECKOUT_API, address("Nguoi Nhan Nam", false), session).getStatus());

        var onPage = post(API, address("Nguoi Nhan Sau", false), session);
        var atCheckout = post(CHECKOUT_API, address("Nguoi Nhan Bay", false), session);

        error(onPage, 409, "ADDRESS_LIMIT", "Bạn chỉ được lưu tối đa 5 địa chỉ giao hàng.");
        assertEquals(400, atCheckout.getStatus(), atCheckout.getContentAsString());
        assertEquals("Bạn chỉ được lưu tối đa 5 địa chỉ. Hãy xóa bớt ở trang Địa chỉ giao hàng, hoặc bỏ chọn"
                + " \"Lưu địa chỉ này\".", body(atCheckout).path("message").asText());
        assertEquals(5, activeCount(customer.id()));
    }

    // ------------------------------------------------------------------ Function: Access control and data isolation

    @Test
    @DisplayName("IT-ADR-27: Khách khác không xem được địa chỉ của mình: chi tiết 404, danh sách rỗng")
    void itAdr27() throws Exception {
        int id = create(address("Tran Thi Binh", false), session);
        var other = login(account("CUSTOMER", "Hoang Van Em", "em@thors.test"));

        error(get(API + "/" + id, other), 404, "ADDRESS_NOT_FOUND", NOT_FOUND);
        assertEquals(0, body(get(API, other)).size());
    }

    @Test
    @DisplayName("IT-ADR-28: Khách khác không sửa, xóa, đặt mặc định được địa chỉ của mình: 404, DB giữ nguyên")
    void itAdr28() throws Exception {
        int id = create(address("Tran Thi Binh", false), session);
        var other = login(account("CUSTOMER", "Hoang Van Em", "em@thors.test"));

        error(put(API + "/" + id, address("Ke La Mat", false), other), 404, "ADDRESS_NOT_FOUND", NOT_FOUND);
        error(delete(id, other), 404, "ADDRESS_NOT_FOUND", NOT_FOUND);
        error(patch(API + "/" + id + "/default", null, other), 404, "ADDRESS_NOT_FOUND", NOT_FOUND);
        assertEquals("Tran Thi Binh", column("recipient_name", id));
        assertEquals("0", column("is_deleted", id));
        assertEquals(customer.id(), count("SELECT user_id FROM shipping_address WHERE address_id = ?", id));
    }

    @Test
    @DisplayName("IT-ADR-29: Chưa đăng nhập: 401")
    void itAdr29() throws Exception {
        error(get(API, null), 401, "UNAUTHENTICATED", "Vui lòng đăng nhập.");
        error(post(API, address("Tran Thi Binh", false), null), 401, "UNAUTHENTICATED", "Vui lòng đăng nhập.");
        assertEquals(0, addressCount());
    }

    @Test
    @DisplayName("IT-ADR-30: Chủ cửa hàng không dùng sổ địa chỉ của khách: 403")
    void itAdr30() throws Exception {
        var owner = login(account("OWNER", "Chu Cua Hang", "owner@thors.test"));

        error(post(API, address("Tran Thi Binh", false), owner), 403, "FORBIDDEN",
                "Yêu cầu không hợp lệ hoặc không có quyền truy cập.");
        assertEquals(0, addressCount());
    }

    @Test
    @DisplayName("IT-ADR-31: JSON gửi lên bị hỏng: 400, không lưu")
    void itAdr31() throws Exception {
        var r = send(MockMvcRequestBuilders.post(API).contentType(MediaType.APPLICATION_JSON).content("{bad"), session);

        error(r, 400, "INVALID_REQUEST", "Thông tin gửi lên không đúng định dạng.");
        assertEquals(0, addressCount());
    }
}
