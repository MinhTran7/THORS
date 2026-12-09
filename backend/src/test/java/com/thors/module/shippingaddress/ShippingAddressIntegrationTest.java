package com.thors.module.shippingaddress;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.thors.common.ApiErrors;
import com.thors.common.ApiException;
import com.thors.module.account.entity.Account;
import com.thors.module.shippingaddress.controller.ShippingAddressController;
import com.thors.module.shippingaddress.repository.ShippingAddressRepository;
import com.thors.module.shippingaddress.service.AddressCatalog;
import com.thors.module.shippingaddress.service.ShippingAddressService;
import com.thors.security.SessionAccess;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import jakarta.persistence.EntityManagerFactory;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.jdbc.datasource.SimpleDriverDataSource;
import org.springframework.orm.jpa.JpaTransactionManager;
import org.springframework.orm.jpa.LocalContainerEntityManagerFactoryBean;
import org.springframework.orm.jpa.vendor.HibernateJpaVendorAdapter;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.junit.jupiter.web.SpringJUnitWebConfig;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;

/**
 * Integration test cho sheet "Shipping Address" (Report Integration Test). Mỗi test đi trọn luồng:
 * request HTTP (MockMvc) → ShippingAddressController → ShippingAddressService (@Transactional thật)
 * → ShippingAddressRepository (JPA/Hibernate thật) → H2 (bảng user và
 * shipping_address theo database thors_v4, gồm khóa duy nhất "một địa chỉ mặc định / khách"), rồi đọc thẳng DB.
 * Chỉ SessionAccess (ai đang đăng nhập) được giả lập; lỗi đổi sang JSON bằng ApiErrors thật.
 */
@SpringJUnitWebConfig(ShippingAddressIntegrationTest.Config.class)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
@DisplayName("Shipping Address Integration Test")
class ShippingAddressIntegrationTest {

    static final Account CUSTOMER_A = account(5, "CUSTOMER");
    static final Account CUSTOMER_B = account(6, "CUSTOMER");
    /** Người đang đăng nhập trong request kế tiếp; null = chưa đăng nhập. */
    static Account who = CUSTOMER_A;

    static Account account(int id, String role) {
        return new Account(id, role, "U" + id, "", "u" + id + "@thors.vn", null, null, null, "ACTIVE", null, null, null, 0, null);
    }

    @TestConfiguration
    @EnableWebMvc
    @EnableTransactionManagement
    @EnableJpaRepositories(basePackageClasses = ShippingAddressRepository.class)
    static class Config {
        @Bean
        DataSource dataSource() {
            var db = new SimpleDriverDataSource(new org.h2.Driver(),
                    "jdbc:h2:mem:addr" + UUID.randomUUID().toString().replace("-", "")
                            + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;NON_KEYWORDS=USER;DB_CLOSE_DELAY=-1", "sa", "");
            var jdbc = new JdbcTemplate(db);
            // Cột theo database thors_v4 (bảng user rút gọn: chỉ cột cần cho module này)
            jdbc.execute("""
                    CREATE TABLE `user` (
                      user_id INT AUTO_INCREMENT PRIMARY KEY,
                      full_name VARCHAR(100) NOT NULL,
                      phone VARCHAR(15) DEFAULT NULL)""");
            jdbc.execute("""
                    CREATE TABLE shipping_address (
                      address_id INT AUTO_INCREMENT PRIMARY KEY,
                      user_id INT NOT NULL,
                      recipient_name VARCHAR(100) NOT NULL,
                      phone VARCHAR(15) NOT NULL,
                      province_code VARCHAR(20) NOT NULL,
                      province_name VARCHAR(100) NOT NULL,
                      ward_code VARCHAR(20) NOT NULL,
                      ward_name VARCHAR(100) NOT NULL,
                      address_detail VARCHAR(255) NOT NULL,
                      is_default INT NOT NULL DEFAULT 0,
                      is_deleted INT NOT NULL DEFAULT 0,
                      created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
                      updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
                      default_user_id INT GENERATED ALWAYS AS (CASE WHEN is_default = 1 AND is_deleted = 0 THEN user_id END),
                      CONSTRAINT uq_shipping_address_default UNIQUE (default_user_id),
                      CONSTRAINT fk_shipping_address_user FOREIGN KEY (user_id) REFERENCES `user` (user_id),
                      CONSTRAINT chk_shipping_address_default_active CHECK (is_default <> 1 OR is_deleted <> 1),
                      CONSTRAINT chk_shipping_address_required CHECK (CHAR_LENGTH(TRIM(recipient_name)) >= 2
                        AND CHAR_LENGTH(TRIM(phone)) >= 10 AND TRIM(province_code) <> '' AND TRIM(province_name) <> ''
                        AND TRIM(ward_code) <> '' AND TRIM(ward_name) <> '' AND CHAR_LENGTH(TRIM(address_detail)) >= 2))""");
            return db;
        }

        @Bean JdbcTemplate jdbc(DataSource ds) { return new JdbcTemplate(ds); }

        // JPA thật (Hibernate) trên H2, không tự tạo bảng: chạy đúng entity / JPQL như khi chạy ứng dụng
        @Bean
        LocalContainerEntityManagerFactoryBean entityManagerFactory(DataSource ds) {
            var factory = new LocalContainerEntityManagerFactoryBean();
            factory.setDataSource(ds);
            factory.setPackagesToScan("com.thors.module.shippingaddress.entity");
            factory.setJpaVendorAdapter(new HibernateJpaVendorAdapter());
            factory.setJpaPropertyMap(Map.of("hibernate.hbm2ddl.auto", "none"));
            return factory;
        }

        @Bean PlatformTransactionManager transactionManager(EntityManagerFactory emf) { return new JpaTransactionManager(emf); }
        @Bean AddressCatalog catalog() {
            var catalog = mock(AddressCatalog.class);
            when(catalog.province(org.mockito.ArgumentMatchers.any())).thenReturn(new AddressCatalog.Unavailable());
            return catalog;
        }

        @Bean ShippingAddressService service(ShippingAddressRepository r, AddressCatalog c) { return new ShippingAddressService(r, c); }

        @Bean SessionAccess sessions() {
            var sessions = mock(SessionAccess.class);
            when(sessions.current()).thenAnswer(i -> {
                if (who == null) throw new ApiException(401, "UNAUTHENTICATED", "Vui lòng đăng nhập.");
                return who;
            });
            return sessions;
        }

        @Bean ShippingAddressController controller(ShippingAddressService s, SessionAccess sa) { return new ShippingAddressController(s, sa); }
        @Bean ApiErrors apiErrors() { return new ApiErrors(); }
    }

    @Autowired WebApplicationContext context;
    @Autowired JdbcTemplate db;
    final ObjectMapper json = new ObjectMapper();
    MockMvc mvc;

    static final String BASE = "/api/customer/addresses";

    @BeforeEach
    void setup() {
        who = CUSTOMER_A;
        mvc = MockMvcBuilders.webAppContextSetup(context).build();
        // Khách A (id 5) có số tài khoản dạng cũ +84900000003; khách B (id 6) chưa có địa chỉ
        db.update("INSERT INTO `user`(user_id, full_name, phone) VALUES (5, 'Noah Williams', '+84900000003'), (6, 'Lan Béo', NULL)");
    }

    // ---------- helpers ----------

    static Map<String, Object> body(String name, String phone, String detail, Boolean isDefault) {
        Map<String, Object> b = new LinkedHashMap<>();
        b.put("recipientName", name);
        b.put("phone", phone);
        b.put("provinceCode", "1");
        b.put("provinceName", "Thành phố Hà Nội");
        b.put("wardCode", "9934");
        b.put("wardName", "Xã Hưng Đạo");
        b.put("addressDetail", detail);
        b.put("isDefault", isDefault);
        return b;
    }

    static Map<String, Object> valid(String detail, Boolean isDefault) {
        return body("Nguyễn Văn An", "0912345678", detail, isDefault);
    }

    MockHttpServletResponse call(MockHttpServletRequestBuilder request, Object body) throws Exception {
        if (body != null) request.contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(body));
        return mvc.perform(request).andReturn().getResponse();
    }

    JsonNode expect(int status, MockHttpServletRequestBuilder request, Object body) throws Exception {
        var r = call(request, body);
        String text = r.getContentAsString(StandardCharsets.UTF_8);
        assertEquals(status, r.getStatus(), text);
        return text.isEmpty() ? null : json.readTree(text);
    }

    void expectError(int status, String code, String message, MockHttpServletRequestBuilder request, Object body) throws Exception {
        JsonNode err = expect(status, request, body);
        assertEquals(code, err.get("code").asText());
        assertEquals(message, err.get("message").asText());
    }

    /** Thêm thẳng vào DB một địa chỉ, trả về id. */
    int seed(int userId, String detail, boolean isDefault, boolean deleted) {
        db.update("""
                INSERT INTO shipping_address (user_id, recipient_name, phone, province_code, province_name, ward_code, ward_name,
                  address_detail, is_default, is_deleted) VALUES (?, 'Trần Thị Bình', '0987654321', '79', 'Thành phố Hồ Chí Minh',
                  '26734', 'Phường Bến Nghé', ?, ?, ?)""", userId, detail, isDefault ? 1 : 0, deleted ? 1 : 0);
        return db.queryForObject("SELECT MAX(address_id) FROM shipping_address", Integer.class);
    }

    int number(String sql, Object... args) {
        Number n = db.queryForObject(sql, Number.class, args);
        return n == null ? 0 : n.intValue();
    }

    int active(int userId) {
        return number("SELECT COUNT(*) FROM shipping_address WHERE user_id = ? AND is_deleted = 0", userId);
    }

    int defaultId(int userId) {
        return number("SELECT address_id FROM shipping_address WHERE user_id = ? AND is_default = 1 AND is_deleted = 0", userId);
    }

    Map<String, Object> row(int id) {
        return db.queryForMap("SELECT * FROM shipping_address WHERE address_id = ?", id);
    }

    // ---------- tests ----------

    @Test
    @DisplayName("IT-ADDR-01 Add first address: 201, saved as default with normalised name / phone, returned by GET list")
    void it01_addFirstAddressBecomesDefault() throws Exception {
        expect(201, post(BASE), body("  Nguyễn   Văn  An ", "091 234 5678", " Số 186, đường 72 ", false));

        assertEquals(1, active(5));
        Map<String, Object> r = db.queryForMap("SELECT * FROM shipping_address WHERE user_id = 5");
        assertEquals("Nguyễn Văn An", r.get("recipient_name"));
        assertEquals("0912345678", r.get("phone"));
        assertEquals("Số 186, đường 72", r.get("address_detail"));
        assertEquals(1, ((Number) r.get("is_default")).intValue(), "first address is forced to default");

        JsonNode list = expect(200, get(BASE), null);
        assertEquals(1, list.size());
        assertTrue(list.get(0).get("isDefault").asBoolean());
        assertEquals("Xã Hưng Đạo", list.get(0).get("wardName").asText());
    }

    @Test
    @DisplayName("IT-ADDR-02 Add a new address marked default: old default cleared, only one default, list shows default first")
    void it02_addNewDefault() throws Exception {
        int old = seed(5, "12 Lê Lợi", true, false);
        expect(201, post(BASE), valid("Số 3 Hàng Bài", true));

        assertEquals(2, active(5));
        assertEquals(0, ((Number) row(old).get("is_default")).intValue());
        assertEquals(1, number("SELECT COUNT(*) FROM shipping_address WHERE user_id = 5 AND is_default = 1"));
        int created = defaultId(5);
        assertEquals("Số 3 Hàng Bài", row(created).get("address_detail"));

        JsonNode list = expect(200, get(BASE), null);
        assertEquals(created, list.get(0).get("addressId").asInt());
        assertEquals(old, list.get(1).get("addressId").asInt());
    }

    @Test
    @DisplayName("IT-ADDR-03 Limit: 4 -> 5th address accepted, 6th address 409 ADDRESS_LIMIT, still 5 rows")
    void it03_limitFive() throws Exception {
        seed(5, "Địa chỉ 1", true, false);
        for (int i = 2; i <= 4; i++) seed(5, "Địa chỉ " + i, false, false);

        expect(201, post(BASE), valid("Địa chỉ 5", false));
        assertEquals(5, active(5));

        expectError(409, "ADDRESS_LIMIT", "Bạn chỉ được lưu tối đa 5 địa chỉ giao hàng.", post(BASE), valid("Địa chỉ 6", false));
        assertEquals(5, active(5));
        assertEquals(0, number("SELECT COUNT(*) FROM shipping_address WHERE address_detail = 'Địa chỉ 6'"));
    }

    @Test
    @DisplayName("IT-ADDR-04 Soft-deleted addresses do not count toward the limit (4 active + 1 deleted -> add OK)")
    void it04_deletedNotCounted() throws Exception {
        seed(5, "Địa chỉ 1", true, false);
        for (int i = 2; i <= 4; i++) seed(5, "Địa chỉ " + i, false, false);
        seed(5, "Đã xóa", false, true);

        expect(201, post(BASE), valid("Địa chỉ mới", false));
        assertEquals(5, active(5));
    }

    @Test
    @DisplayName("IT-ADDR-05 Validation: invalid name / phone / detail -> 400 with exact message, nothing saved")
    void it05_validationNothingSaved() throws Exception {
        expectError(400, "ADDRESS_INVALID", "Tên người nhận phải từ 4 đến 30 ký tự.", post(BASE), body("Anh", "0912345678", "Số 1", false));
        expectError(400, "ADDRESS_INVALID", "Tên người nhận chỉ được gồm chữ cái và khoảng trắng.", post(BASE),
                body("Nguyen Van 2", "0912345678", "Số 1", false));
        expectError(400, "PHONE_INVALID", "Số điện thoại gồm 10 chữ số, bắt đầu bằng 0 (ví dụ 0912345678).", post(BASE),
                body("Nguyễn Văn An", "091234567", "Số 1", false));
        expectError(400, "ADDRESS_INVALID", "Số nhà, tên đường phải từ 2 đến 255 ký tự.", post(BASE),
                body("Nguyễn Văn An", "0912345678", "A", false));
        Map<String, Object> noWard = valid("Số 1", false);
        noWard.put("wardCode", null);
        noWard.put("wardName", null);
        expectError(400, "ADDRESS_INVALID", "Phường/Xã là bắt buộc.", post(BASE), noWard);

        assertEquals(0, number("SELECT COUNT(*) FROM shipping_address"));
    }

    @Test
    @DisplayName("IT-ADDR-06 Old-format phone: own account phone +84900000003 accepted; same number for customer B rejected")
    void it06_knownPhone() throws Exception {
        expect(201, post(BASE), body("Noah Williams", "+84900000003", "Số 1", false));
        assertEquals("+84900000003", db.queryForObject("SELECT phone FROM shipping_address WHERE user_id = 5", String.class));

        who = CUSTOMER_B;
        expectError(400, "PHONE_INVALID", "Số điện thoại gồm 10 chữ số, bắt đầu bằng 0 (ví dụ 0912345678).", post(BASE),
                body("Lan Béo", "+84900000003", "Số 2", false));
        assertEquals(0, active(6));
    }

    @Test
    @DisplayName("IT-ADDR-07 Edit address: GET detail, PUT new data -> 204, row updated, default flag unchanged")
    void it07_edit() throws Exception {
        int def = seed(5, "12 Lê Lợi", true, false);
        int other = seed(5, "45 Nguyễn Huệ", false, false);

        JsonNode detail = expect(200, get(BASE + "/" + other), null);
        assertEquals("45 Nguyễn Huệ", detail.get("addressDetail").asText());
        assertEquals(false, detail.get("isDefault").asBoolean());

        expect(204, put(BASE + "/" + other), body("Lê Thị Hoa", "0911222333", "99 Trần Hưng Đạo", false));
        Map<String, Object> r = row(other);
        assertEquals("Lê Thị Hoa", r.get("recipient_name"));
        assertEquals("0911222333", r.get("phone"));
        assertEquals("99 Trần Hưng Đạo", r.get("address_detail"));
        assertEquals(0, ((Number) r.get("is_default")).intValue());
        assertEquals(def, defaultId(5));

        // Sửa với dữ liệu sai: 400, dữ liệu cũ giữ nguyên
        expectError(400, "PHONE_INVALID", "Số điện thoại gồm 10 chữ số, bắt đầu bằng 0 (ví dụ 0912345678).",
                put(BASE + "/" + other), body("Lê Thị Hoa", "123", "99 Trần Hưng Đạo", false));
        assertEquals("0911222333", row(other).get("phone"));
    }

    @Test
    @DisplayName("IT-ADDR-08 Edit with isDefault = true moves the default to the edited address")
    void it08_editSwitchDefault() throws Exception {
        int def = seed(5, "12 Lê Lợi", true, false);
        int other = seed(5, "45 Nguyễn Huệ", false, false);

        expect(204, put(BASE + "/" + other), valid("45 Nguyễn Huệ", true));
        assertEquals(other, defaultId(5));
        assertEquals(0, ((Number) row(def).get("is_default")).intValue());
        assertEquals(1, number("SELECT COUNT(*) FROM shipping_address WHERE user_id = 5 AND is_default = 1"));
    }

    @Test
    @DisplayName("IT-ADDR-09 Set default (PATCH /{id}/default): 204, exactly one default; unknown id -> 404")
    void it09_setDefault() throws Exception {
        int def = seed(5, "12 Lê Lợi", true, false);
        int other = seed(5, "45 Nguyễn Huệ", false, false);

        expect(204, patch(BASE + "/" + other + "/default"), null);
        assertEquals(other, defaultId(5));
        assertEquals(0, ((Number) row(def).get("is_default")).intValue());

        expectError(404, "ADDRESS_NOT_FOUND", "Không tìm thấy địa chỉ giao hàng.", patch(BASE + "/9999/default"), null);
        assertEquals(other, defaultId(5));
    }

    @Test
    @DisplayName("IT-ADDR-10 Delete non-default address: 204, soft delete (is_deleted = 1), gone from list and detail 404")
    void it10_softDelete() throws Exception {
        seed(5, "12 Lê Lợi", true, false);
        int other = seed(5, "45 Nguyễn Huệ", false, false);

        expect(204, delete(BASE + "/" + other), null);
        assertEquals(1, ((Number) row(other).get("is_deleted")).intValue(), "row is kept, only flagged as deleted");
        JsonNode list = expect(200, get(BASE), null);
        assertEquals(1, list.size());
        expectError(404, "ADDRESS_NOT_FOUND", "Không tìm thấy địa chỉ giao hàng.", get(BASE + "/" + other), null);
    }

    @Test
    @DisplayName("IT-ADDR-11 Delete default address -> 409 DEFAULT_ADDRESS_CANNOT_DELETE, row unchanged")
    void it11_defaultCannotBeDeleted() throws Exception {
        int def = seed(5, "12 Lê Lợi", true, false);
        seed(5, "45 Nguyễn Huệ", false, false);

        expectError(409, "DEFAULT_ADDRESS_CANNOT_DELETE",
                "Không thể xóa địa chỉ mặc định. Vui lòng chọn địa chỉ khác làm mặc định trước.", delete(BASE + "/" + def), null);
        assertEquals(0, ((Number) row(def).get("is_deleted")).intValue());
        assertEquals(def, defaultId(5));
    }

    @Test
    @DisplayName("IT-ADDR-12 Isolation: customer B cannot see / edit / set default / delete customer A's address (404)")
    void it12_isolation() throws Exception {
        int a1 = seed(5, "12 Lê Lợi", true, false);
        int a2 = seed(5, "45 Nguyễn Huệ", false, false);

        who = CUSTOMER_B;
        assertEquals(0, expect(200, get(BASE), null).size(), "B sees an empty address book");
        String nf = "Không tìm thấy địa chỉ giao hàng.";
        expectError(404, "ADDRESS_NOT_FOUND", nf, get(BASE + "/" + a1), null);
        expectError(404, "ADDRESS_NOT_FOUND", nf, put(BASE + "/" + a2), body("Lan Béo", "0911222333", "Đổi trộm", false));
        expectError(404, "ADDRESS_NOT_FOUND", nf, patch(BASE + "/" + a2 + "/default"), null);
        expectError(404, "ADDRESS_NOT_FOUND", nf, delete(BASE + "/" + a2), null);

        assertEquals("45 Nguyễn Huệ", row(a2).get("address_detail"));
        assertEquals(0, ((Number) row(a2).get("is_deleted")).intValue());
        assertEquals(a1, defaultId(5));

        // B thêm địa chỉ đầu tiên của mình: là mặc định của B, không ảnh hưởng mặc định của A
        expect(201, post(BASE), body("Lan Béo", "0911222333", "7 Phố Huế", false));
        assertEquals(1, ((Number) db.queryForObject("SELECT is_default FROM shipping_address WHERE user_id = 6", Number.class)).intValue());
        assertEquals(a1, defaultId(5));
    }

    @Test
    @DisplayName("IT-ADDR-13 Not logged in -> 401 UNAUTHENTICATED on list and create, nothing saved")
    void it13_unauthenticated() throws Exception {
        who = null;
        expectError(401, "UNAUTHENTICATED", "Vui lòng đăng nhập.", get(BASE), null);
        expectError(401, "UNAUTHENTICATED", "Vui lòng đăng nhập.", post(BASE), valid("Số 1", false));
        assertEquals(0, number("SELECT COUNT(*) FROM shipping_address"));
    }
}
