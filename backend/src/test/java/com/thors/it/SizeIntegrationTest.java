package com.thors.it;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.thors.module.account.entity.Account;
import com.thors.module.fitting.repository.FittingSchema;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;

/**
 * Integration test cho sheet "Size" của Report-5.2: request HTTP → Spring Security (/api/body-profile/** chỉ CUSTOMER,
 * ghi bảng size chỉ OWNER, /api/shop/** công khai; CSRF, phiên) → BodyProfileController / SizeChartController /
 * ShopSizeGuideController → BodyProfileService / SizeChartService / SizeGuideService / SizeRecommender → H2
 * (it-v4-schema.sql: số đo lưu ở user.body_profile, bảng size lưu ở product.size_chart dạng JSON).
 */
@DisplayName("Size Integration Test")
class SizeIntegrationTest extends IntegrationTestBase {

    /**
     * Chạy phần fitting trên H2 mà không sửa code chính:
     *
     * <ul>
     *   <li>CAST(? AS JSON) của MySQL → ? (H2 sẽ đổi chuỗi thành một chuỗi JSON có ngoặc kép, sai dữ liệu);
     *       JSON_SET / DATE_FORMAT → hàm Java trong {@link FittingH2Functions} (CREATE ALIAS ở @BeforeEach).
     *   <li>FittingSchema dò cột bằng table_schema = DATABASE() (đúng trên MySQL); trên H2 table_schema là PUBLIC nên
     *       bản test dùng SCHEMA().
     * </ul>
     */
    @TestConfiguration
    static class H2Schema {
        @Bean
        static org.springframework.beans.factory.config.BeanPostProcessor fittingJsonOnH2() {
            return new org.springframework.beans.factory.config.BeanPostProcessor() {
                @Override
                public Object postProcessAfterInitialization(Object bean, String name) {
                    return bean instanceof javax.sql.DataSource ds && !(bean instanceof JsonCastDataSource)
                            ? new JsonCastDataSource(ds)
                            : bean;
                }
            };
        }

        @Bean
        @Primary
        FittingSchema h2FittingSchema(JdbcTemplate jdbc) {
            return new FittingSchema(jdbc) {
                @Override
                public boolean hasColumn(String table, String column) {
                    Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM information_schema.columns"
                                    + " WHERE table_schema = SCHEMA() AND table_name = ? AND column_name = ?",
                            Integer.class, table, column);
                    return n != null && n > 0;
                }
            };
        }
    }

    /** Bỏ CAST(? AS JSON) trong câu SQL trước khi gửi xuống H2 (cột size_chart / body_profile là TEXT trên H2). */
    static class JsonCastDataSource extends org.springframework.jdbc.datasource.DelegatingDataSource {
        JsonCastDataSource(javax.sql.DataSource target) {
            super(target);
        }

        static Object[] rewrite(Object[] args) {
            if (args != null && args.length > 0 && args[0] instanceof String sql)
                args[0] = sql.replaceAll("(?i)CAST\\(\\s*\\?\\s+AS\\s+JSON\\s*\\)", "?");
            return args;
        }

        @Override
        public java.sql.Connection getConnection() throws java.sql.SQLException {
            return wrap(super.getConnection());
        }

        @Override
        public java.sql.Connection getConnection(String user, String password) throws java.sql.SQLException {
            return wrap(super.getConnection(user, password));
        }

        static java.sql.Connection wrap(java.sql.Connection target) {
            return (java.sql.Connection) java.lang.reflect.Proxy.newProxyInstance(
                    JsonCastDataSource.class.getClassLoader(), new Class<?>[] {java.sql.Connection.class},
                    (p, m, args) -> {
                        try {
                            return m.invoke(target, m.getName().equals("prepareStatement") ? rewrite(args) : args);
                        } catch (java.lang.reflect.InvocationTargetException e) {
                            throw e.getCause();
                        }
                    });
        }
    }

    @BeforeEach
    void h2JsonFunctions() {
        db.execute("CREATE ALIAS IF NOT EXISTS JSON_SET FOR 'com.thors.it.FittingH2Functions.jsonSet'");
        db.execute("CREATE ALIAS IF NOT EXISTS DATE_FORMAT FOR 'com.thors.it.FittingH2Functions.dateFormat'");
    }

    Account customer;
    MockHttpSession khach;
    MockHttpSession owner;
    int aoThunNam;
    int ao;
    int detailM;

    @BeforeEach
    void seed() throws Exception {
        account("OWNER", "Chu Cua Hang", "owner@thors.vn");
        customer = account("CUSTOMER", "Khach Hang", "khach@thors.vn");
        owner = login("owner@thors.vn");
        khach = login("khach@thors.vn");
        aoThunNam = category("Áo thun nam", null);
        db.update("UPDATE category SET target_group = 'MEN' WHERE category_id = ?", aoThunNam);
        ao = product(aoThunNam, "Áo thun basic");
        detailM = variant(ao, "M", "Đen", 199000, 5);
        variant(ao, "L", "Đen", 199000, 5);
    }

    static Map<String, Object> row(String size, double hMin, double hMax, double wMin, double wMax, double cMin,
            double cMax) {
        return Map.of("sizeLabel", size, "heightMin", hMin, "heightMax", hMax, "weightMin", wMin, "weightMax", wMax,
                "chestMin", cMin, "chestMax", cMax);
    }

    static final List<Map<String, Object>> CHART = List.of(
            row("M", 165, 171, 57, 65, 88, 92), row("L", 170, 176, 64, 72, 92, 96));

    String chartJson(int productId) {
        return string("SELECT size_chart FROM product WHERE product_id = ?", productId);
    }

    String profileJson() {
        return string("SELECT body_profile FROM `user` WHERE user_id = ?", customer.id());
    }

    void saveChart() throws Exception {
        var r = put("/api/products/" + ao + "/size-chart", Map.of("rows", CHART), owner);
        assertEquals(200, r.getStatus(), r.getContentAsString());
    }

    JsonNode guide(MockHttpSession session) throws Exception {
        var r = get("/api/shop/products/" + ao + "/size-guide", session);
        assertEquals(200, r.getStatus(), r.getContentAsString());
        return body(r);
    }

    @Test
    @DisplayName("IT-SIZE-01 Khách chưa lưu số đo: 204 No Content")
    void it01() throws Exception {
        var r = get("/api/body-profile/me", khach);
        assertEquals(204, r.getStatus(), r.getContentAsString());
        assertEquals("", r.getContentAsString());
    }

    @Test
    @DisplayName("IT-SIZE-02 Khách lưu số đo rồi lưu lại: chỉ 1 bản ghi, làm tròn 1 chữ số thập phân")
    void it02() throws Exception {
        var first = put("/api/body-profile/me", Map.of("gender", "male", "heightCm", 168, "weightKg", 60.26,
                "chestCm", 90), khach);
        assertEquals(200, first.getStatus(), first.getContentAsString());
        var b = body(first);
        assertEquals("MALE", b.path("gender").asText());
        assertEquals(168.0, b.path("heightCm").asDouble());
        assertEquals(60.3, b.path("weightKg").asDouble());
        assertEquals("REGULAR", b.path("fitPreference").asText());
        assertTrue(b.path("waistCm").isNull());
        var second = put("/api/body-profile/me", Map.of("gender", "MALE", "heightCm", 169, "weightKg", 61,
                "chestCm", 90, "fitPreference", "slim"), khach);
        assertEquals(200, second.getStatus(), second.getContentAsString());
        assertEquals(169.0, body(second).path("heightCm").asDouble());
        assertEquals("SLIM", body(second).path("fitPreference").asText());
        var saved = json.readTree(profileJson());
        assertEquals(169.0, saved.path("height_cm").asDouble());
        assertEquals("SLIM", saved.path("fit_preference").asText());
        assertEquals(1, count("SELECT COUNT(*) FROM `user` WHERE body_profile IS NOT NULL"));
    }

    @Test
    @DisplayName("IT-SIZE-03 Chiều cao ngoài khoảng cho phép: 400, số đo đã lưu không đổi")
    void it03() throws Exception {
        assertEquals(200, put("/api/body-profile/me", Map.of("gender", "MALE", "heightCm", 168, "weightKg", 60), khach)
                .getStatus());
        String before = profileJson();
        error(put("/api/body-profile/me", Map.of("gender", "FEMALE", "heightCm", 250, "weightKg", 50), khach),
                400, "BODY_PROFILE_INVALID", "Chiều cao phải từ 120 đến 220 cm.");
        assertEquals(before, profileJson());
    }

    @Test
    @DisplayName("IT-SIZE-04 Owner gọi API số đo chỉ dành cho khách: 403 FORBIDDEN")
    void it04() throws Exception {
        error(put("/api/body-profile/me", Map.of("gender", "MALE", "heightCm", 170, "weightKg", 65), owner),
                403, "FORBIDDEN", "Yêu cầu không hợp lệ hoặc không có quyền truy cập.");
        assertEquals(0, count("SELECT COUNT(*) FROM `user` WHERE body_profile IS NOT NULL"));
    }

    @Test
    @DisplayName("IT-SIZE-05 Khách xóa số đo đã lưu: 204, xem lại cũng 204")
    void it05() throws Exception {
        assertEquals(200, put("/api/body-profile/me", Map.of("gender", "MALE", "heightCm", 168, "weightKg", 60), khach)
                .getStatus());
        var r = send(MockMvcRequestBuilders.delete("/api/body-profile/me"), khach);
        assertEquals(204, r.getStatus(), r.getContentAsString());
        assertEquals(204, get("/api/body-profile/me", khach).getStatus());
        assertNull(profileJson());
    }

    @Test
    @DisplayName("IT-SIZE-06 Owner lưu bảng size (ghi đè): 200, đúng thứ tự, số có 1 chữ số thập phân")
    void it06() throws Exception {
        db.update("UPDATE product SET size_chart = ? WHERE product_id = ?",
                "[{\"size_label\":\"S\",\"chest_min\":80,\"chest_max\":84}]", ao);
        var r = put("/api/products/" + ao + "/size-chart", Map.of("rows", CHART), owner);
        assertEquals(200, r.getStatus(), r.getContentAsString());
        var b = body(r);
        assertEquals(2, b.size());
        assertEquals("M", b.get(0).path("sizeLabel").asText());
        assertEquals(0, b.get(0).path("sortOrder").asInt());
        assertEquals("L", b.get(1).path("sizeLabel").asText());
        assertEquals(1, b.get(1).path("sortOrder").asInt());
        assertEquals(165.0, b.get(0).path("heightMin").asDouble());
        var saved = json.readTree(chartJson(ao));
        assertEquals(2, saved.size());
        assertEquals("M", saved.get(0).path("size_label").asText());
        assertFalse(chartJson(ao).contains("\"S\""));
    }

    @Test
    @DisplayName("IT-SIZE-07 Size mà sản phẩm không có: 400, giữ bảng cũ")
    void it07() throws Exception {
        saveChart();
        String before = chartJson(ao);
        error(put("/api/products/" + ao + "/size-chart",
                        Map.of("rows", List.of(Map.of("sizeLabel", "XXL", "chestMin", 100, "chestMax", 104))), owner),
                400, "SIZE_CHART_INVALID", "Size \"XXL\" không có trong sản phẩm này.");
        assertEquals(before, chartJson(ao));
    }

    @Test
    @DisplayName("IT-SIZE-08 Chỉ nhập 'từ' cho một số đo: 400, giữ bảng cũ")
    void it08() throws Exception {
        saveChart();
        String before = chartJson(ao);
        error(put("/api/products/" + ao + "/size-chart",
                        Map.of("rows", List.of(Map.of("sizeLabel", "M", "heightMin", 165))), owner),
                400, "SIZE_CHART_INVALID", "Size M: nhập đủ cả \"từ\" và \"đến\" cho chiều cao.");
        assertEquals(before, chartJson(ao));
    }

    @Test
    @DisplayName("IT-SIZE-09 Family Member xem được nhưng không lưu được bảng size")
    void it09() throws Exception {
        saveChart();
        account("FAMILY_MEMBER", "Thanh Vien", "family@thors.vn");
        var family = login("family@thors.vn");
        var r = get("/api/products/" + ao + "/size-chart", family);
        assertEquals(200, r.getStatus(), r.getContentAsString());
        assertEquals(2, body(r).size());
        String before = chartJson(ao);
        error(put("/api/products/" + ao + "/size-chart", Map.of("rows", CHART), family),
                403, "FORBIDDEN", "Yêu cầu không hợp lệ hoặc không có quyền truy cập.");
        assertEquals(before, chartJson(ao));
    }

    @Test
    @DisplayName("IT-SIZE-10 Sao chép từ sản phẩm không có size trùng: 400, giữ bảng cũ")
    void it10() throws Exception {
        saveChart();
        int giay = product(category("Giày", null), "Giày thể thao");
        for (String s : List.of("39", "40", "41")) variant(giay, s, "Trắng", 650000, 3);
        db.update("UPDATE product SET size_chart = ? WHERE product_id = ?",
                "[{\"size_label\":\"39\",\"foot_min\":24,\"foot_max\":24.5}]", giay);
        String before = chartJson(ao);
        error(post("/api/products/" + ao + "/size-chart/copy?from=" + giay, null, owner),
                400, "SIZE_CHART_INVALID",
                "Sản phẩm nguồn không có bảng size, hoặc không có size nào trùng với sản phẩm này.");
        assertEquals(before, chartJson(ao));
    }

    @Test
    @DisplayName("IT-SIZE-11 Áp dụng bảng size cho cả danh mục: sản phẩm khác chỉ nhận size mình có")
    void it11() throws Exception {
        saveChart();
        int p6 = product(aoThunNam, "Áo thun cổ tròn");
        variant(p6, "M", "Trắng", 199000, 1);
        variant(p6, "L", "Trắng", 199000, 1);
        int p7 = product(aoThunNam, "Áo thun oversize");
        variant(p7, "M", "Xám", 219000, 1);
        variant(p7, "XL", "Xám", 219000, 1);
        int p8 = product(aoThunNam, "Áo thun trẻ em");
        variant(p8, "XS", "Hồng", 99000, 1);
        var r = post("/api/products/" + ao + "/size-chart/apply-to-category", null, owner);
        assertEquals(200, r.getStatus(), r.getContentAsString());
        assertEquals(2, body(r).path("updated").asInt());
        assertEquals(2, json.readTree(chartJson(p6)).size());
        var c7 = json.readTree(chartJson(p7));
        assertEquals(1, c7.size());
        assertEquals("M", c7.get(0).path("size_label").asText());
        assertNull(chartJson(p8));
    }

    @Test
    @DisplayName("IT-SIZE-12 Khách vãng lai xem hướng dẫn chọn size: có bảng size, không có gợi ý")
    void it12() throws Exception {
        saveChart();
        var g = guide(null);
        assertEquals(2, g.path("chart").size());
        assertTrue(g.path("recommendation").isNull() || g.path("recommendation").isMissingNode());
        assertFalse(g.path("hasSavedProfile").asBoolean());
        assertFalse(g.path("standard").asBoolean());
        assertEquals("TOP", g.path("kind").asText());
    }

    @Test
    @DisplayName("IT-SIZE-13 Khách đã lưu số đo: gợi ý size vừa nhất; size hết hàng thì gợi ý size thay thế")
    void it13() throws Exception {
        saveChart();
        db.update("UPDATE product_detail SET stock_quantity = 0 WHERE detail_id = ?", detailM);
        assertEquals(200, put("/api/body-profile/me", Map.of("gender", "MALE", "heightCm", 168, "weightKg", 60,
                "chestCm", 90), khach).getStatus());
        var g = guide(khach);
        assertTrue(g.path("hasSavedProfile").asBoolean());
        var rec = g.path("recommendation");
        assertEquals("M", rec.path("recommendedSize").asText());
        assertEquals("HIGH", rec.path("confidence").asText());
        assertTrue(rec.path("usedSavedProfile").asBoolean());
        assertFalse(rec.path("inStock").asBoolean());
        assertEquals("L", rec.path("alternativeSize").asText());
        assertEquals("M", rec.path("sizes").get(0).path("size").asText());
    }

    @Test
    @DisplayName("IT-SIZE-14 Khách vãng lai thử số đo khác (POST, có CSRF của phiên ẩn danh); cân nặng sai bị từ chối")
    void it14() throws Exception {
        saveChart();
        var guest = new MockHttpSession();
        var body = new HashMap<String, Object>(Map.of("heightCm", 175, "weightKg", 70, "chestCm", 95,
                "fitPreference", "LOOSE"));
        var r = post("/api/shop/products/" + ao + "/size-guide", body, guest);
        assertEquals(200, r.getStatus(), r.getContentAsString());
        var g = body(r);
        assertEquals("L", g.path("recommendation").path("recommendedSize").asText());
        assertFalse(g.path("recommendation").path("usedSavedProfile").asBoolean());
        assertFalse(g.path("hasSavedProfile").asBoolean());
        error(post("/api/shop/products/" + ao + "/size-guide", Map.of("heightCm", 175, "weightKg", 10), guest),
                400, "BODY_PROFILE_INVALID", "Cân nặng phải từ 30 đến 200 kg.");
        assertEquals(0, count("SELECT COUNT(*) FROM `user` WHERE body_profile IS NOT NULL"));
    }

    @Test
    @DisplayName("IT-SIZE-15 Khách lưu số đo không chọn giới tính: 400, không lưu")
    void it15() throws Exception {
        error(put("/api/body-profile/me", Map.of("heightCm", 170, "weightKg", 60), khach),
                400, "BODY_PROFILE_INVALID", "Vui lòng chọn giới tính (Nam / Nữ).");
        assertNull(profileJson());
    }

    @Test
    @DisplayName("IT-SIZE-16 Bảng size nhập cùng một size 2 lần: 400, giữ bảng cũ")
    void it16() throws Exception {
        saveChart();
        String before = chartJson(ao);
        error(put("/api/products/" + ao + "/size-chart", Map.of("rows", List.of(
                        row("M", 165, 171, 57, 65, 88, 92), row("M", 166, 172, 58, 66, 89, 93))), owner),
                400, "SIZE_CHART_INVALID", "Size \"M\" bị nhập 2 lần.");
        assertEquals(before, chartJson(ao));
    }

    @Test
    @DisplayName("IT-SIZE-17 Sao chép bảng size từ chính sản phẩm đó: 400, giữ bảng cũ")
    void it17() throws Exception {
        saveChart();
        String before = chartJson(ao);
        error(post("/api/products/" + ao + "/size-chart/copy?from=" + ao, null, owner),
                400, "SIZE_CHART_INVALID", "Hãy chọn một sản phẩm khác để sao chép.");
        assertEquals(before, chartJson(ao));
    }

    @Test
    @DisplayName("IT-SIZE-18 Áp dụng cho cả danh mục khi sản phẩm chưa có bảng size: 400")
    void it18() throws Exception {
        int other = product(aoThunNam, "Áo thun cổ tròn");
        variant(other, "M", "Trắng", 199000, 1);
        error(post("/api/products/" + ao + "/size-chart/apply-to-category", null, owner),
                400, "SIZE_CHART_INVALID", "Hãy lưu bảng size cho sản phẩm này trước khi áp dụng cho cả danh mục.");
        assertNull(chartJson(other));
    }
}
