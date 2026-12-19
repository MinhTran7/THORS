package com.thors.it;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;

/**
 * Integration test cho sheet "Category" của Report-5.2: request HTTP → Spring Security (vai trò, CSRF, phiên) →
 * CategoryController → CategoryService → CategoryRepository → H2 (it-v4-schema.sql), rồi đọc thẳng bảng category /
 * product để kiểm tra. Đăng nhập thật qua /api/auth/login.
 */
@DisplayName("Category Integration Test")
class CategoryIntegrationTest extends IntegrationTestBase {

    MockHttpSession owner;
    int giay;
    int giayNu;
    int phuKien;

    @BeforeEach
    void seed() throws Exception {
        account("OWNER", "Chu Cua Hang", "owner@thors.vn");
        owner = login("owner@thors.vn");
        giay = category("Giày", null);
        giayNu = category("Giày nữ", giay);
        phuKien = category("Phụ kiện", null);
        db.update("UPDATE category SET status = 'INACTIVE' WHERE category_id = ?", phuKien);
    }

    int categories() {
        return count("SELECT COUNT(*) FROM category");
    }

    @Test
    @DisplayName("IT-CAT-01 Family Member xem danh sách danh mục quản trị: có cả danh mục ngưng, mới nhất trước")
    void it01() throws Exception {
        account("FAMILY_MEMBER", "Nguoi Nha", "family@thors.vn");
        var r = get("/api/categories", login("family@thors.vn"));
        assertEquals(200, r.getStatus(), r.getContentAsString());
        var list = body(r);
        assertEquals(3, list.size());
        assertEquals(phuKien, list.get(0).path("categoryId").asInt());
        assertEquals("INACTIVE", list.get(0).path("status").asText());
        assertEquals(giay, list.get(2).path("categoryId").asInt());
        assertEquals(giay, list.get(1).path("parentId").asInt());
    }

    @Test
    @DisplayName("IT-CAT-02 Owner thêm danh mục con, đối tượng 'nữ' và icon: lưu WOMEN, icon viết thường")
    void it02() throws Exception {
        var r = post("/api/categories", Map.of("categoryName", "  Giày cao gót ", "description", "Giày nữ cao gót",
                "parentId", giayNu, "targetGroup", "nữ", "icon", "Skin"), owner);
        assertEquals(201, r.getStatus(), r.getContentAsString());
        var b = body(r);
        assertEquals("Giày cao gót", b.path("categoryName").asText());
        assertEquals("ACTIVE", b.path("status").asText());
        assertEquals(giayNu, b.path("parentId").asInt());
        assertEquals("WOMEN", b.path("targetGroup").asText());
        var row = db.queryForMap("SELECT * FROM category WHERE category_name = 'Giày cao gót'");
        assertEquals(giayNu, ((Number) row.get("parent_id")).intValue());
        assertEquals("WOMEN", row.get("target_group"));
        assertEquals("skin", row.get("icon"));
        assertEquals("ACTIVE", row.get("status"));
    }

    @Test
    @DisplayName("IT-CAT-03 Family Member tạo nhanh danh mục gốc: 201")
    void it03() throws Exception {
        account("FAMILY_MEMBER", "Thanh Vien", "family@thors.vn");
        var r = post("/api/categories", Map.of("categoryName", "Mũ nón", "description", ""), login("family@thors.vn"));
        assertEquals(201, r.getStatus(), r.getContentAsString());
        assertTrue(body(r).path("parentId").isNull());
        var row = db.queryForMap("SELECT * FROM category WHERE category_name = 'Mũ nón'");
        assertNull(row.get("parent_id"));
        assertNull(row.get("target_group"));
        assertEquals("ACTIVE", row.get("status"));
    }

    @Test
    @DisplayName("IT-CAT-04 Trùng tên (không phân biệt hoa thường): 409, không lưu")
    void it04() throws Exception {
        category("Áo thun", null);
        int before = categories();
        var r = post("/api/categories", Map.of("categoryName", "áo thun"), owner);
        error(r, 409, "CATEGORY_NAME_EXISTS", "Danh mục \"áo thun\" đã tồn tại. Muốn chia theo Nam / Nữ / Trẻ em, hãy chọn \"áo thun\" làm danh mục cha và đặt tên riêng, ví dụ \"áo thun trẻ em\".");
        assertEquals(before, categories());
    }

    @Test
    @DisplayName("IT-CAT-05 Tên danh mục để trống: 400, không lưu")
    void it05() throws Exception {
        int before = categories();
        error(post("/api/categories", Map.of("categoryName", "   ", "description", "Test"), owner),
                400, "CATEGORY_NAME_REQUIRED", "Vui lòng nhập tên danh mục.");
        assertEquals(before, categories());
    }

    @Test
    @DisplayName("IT-CAT-06 Danh mục cha đang ngưng: 400, không lưu")
    void it06() throws Exception {
        int before = categories();
        error(post("/api/categories", Map.of("categoryName", "Thắt lưng", "parentId", phuKien), owner),
                400, "PARENT_CATEGORY_INACTIVE", "Danh mục cha \"Phụ kiện\" đang ngưng hoạt động.");
        assertEquals(before, categories());
    }

    @Test
    @DisplayName("IT-CAT-07 Tài khoản STAFF (vai trò đã bỏ) thêm danh mục: 403 FORBIDDEN, không vào tới controller")
    void it07() throws Exception {
        account("STAFF", "Nhan Vien", "staff@thors.vn");
        int before = categories();
        error(post("/api/categories", Map.of("categoryName", "Túi xách"), login("staff@thors.vn")),
                403, "FORBIDDEN", "Yêu cầu không hợp lệ hoặc không có quyền truy cập.");
        assertEquals(before, categories());
    }

    @Test
    @DisplayName("IT-CAT-08 Owner gửi POST không có CSRF token: 403, không lưu")
    void it08() throws Exception {
        int before = categories();
        var r = mvc.perform(MockMvcRequestBuilders.post("/api/categories").session(owner)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("categoryName", "Túi xách"))))
                .andReturn().getResponse();
        r.setCharacterEncoding("UTF-8");
        error(r, 403, "FORBIDDEN", "Yêu cầu không hợp lệ hoặc không có quyền truy cập.");
        assertEquals(before, categories());
    }

    @Test
    @DisplayName("IT-CAT-09 Chọn danh mục con của chính nó làm cha (vòng lặp): 400, dữ liệu không đổi")
    void it09() throws Exception {
        error(put("/api/categories/" + giay, Map.of("categoryName", "Giày", "parentId", giayNu), owner),
                400, "CATEGORY_PARENT_CYCLE", "Không thể chọn danh mục con / cháu của \"Giày\" làm danh mục cha.");
        assertNull(db.queryForObject("SELECT parent_id FROM category WHERE category_id = ?", Integer.class, giay));
    }

    @Test
    @DisplayName("IT-CAT-10 Ngưng danh mục cha còn 2 con đang hoạt động: 409, trạng thái không đổi")
    void it10() throws Exception {
        category("Giày nam", giay);
        error(patch("/api/categories/" + giay + "/status", Map.of("status", "INACTIVE"), owner),
                409, "CATEGORY_HAS_ACTIVE_CHILDREN",
                "Còn 2 danh mục con đang hoạt động. Hãy ngưng các danh mục con trước.");
        assertEquals("ACTIVE", string("SELECT status FROM category WHERE category_id = ?", giay));
    }

    @Test
    @DisplayName("IT-CAT-11 Ngưng danh mục lá: 200, lưu INACTIVE")
    void it11() throws Exception {
        int caoGot = category("Giày cao gót", giayNu);
        var r = patch("/api/categories/" + caoGot + "/status", Map.of("status", "INACTIVE"), owner);
        assertEquals(200, r.getStatus(), r.getContentAsString());
        assertEquals("INACTIVE", string("SELECT status FROM category WHERE category_id = ?", caoGot));
    }

    @Test
    @DisplayName("IT-CAT-12 Trạng thái không hợp lệ: 400, trạng thái không đổi")
    void it12() throws Exception {
        int mu = category("Mũ nón", null);
        error(patch("/api/categories/" + mu + "/status", Map.of("status", "DELETED"), owner),
                400, "INVALID_CATEGORY_STATUS", "Trạng thái danh mục không hợp lệ.");
        assertEquals("ACTIVE", string("SELECT status FROM category WHERE category_id = ?", mu));
    }

    @Test
    @DisplayName("IT-CAT-13 Chuyển sản phẩm đã chọn từ danh mục cha sang danh mục lá: 200, product.category_id đổi")
    void it13() throws Exception {
        int p1 = product(giay, "Giày A");
        int p2 = product(giay, "Giày B");
        int p3 = product(giay, "Giày C");
        var direct = get("/api/categories/" + giay + "/direct-products", owner);
        assertEquals(200, direct.getStatus(), direct.getContentAsString());
        assertEquals(3, body(direct).size());
        var r = post("/api/categories/" + giay + "/transfer-products",
                Map.of("targetCategoryId", giayNu, "productIds", List.of(p1, p2)), owner);
        assertEquals(200, r.getStatus(), r.getContentAsString());
        var b = body(r);
        assertEquals(2, b.path("movedCount").asInt());
        assertEquals(1, b.path("remainingCount").asInt());
        assertEquals("Giày nữ", b.path("targetCategoryName").asText());
        assertEquals(giayNu, count("SELECT category_id FROM product WHERE product_id = ?", p1));
        assertEquals(giayNu, count("SELECT category_id FROM product WHERE product_id = ?", p2));
        assertEquals(giay, count("SELECT category_id FROM product WHERE product_id = ?", p3));
    }

    @Test
    @DisplayName("IT-CAT-14 Danh mục đích là danh mục cha (không phải lá): 400, không chuyển sản phẩm nào")
    void it14() throws Exception {
        int mu = category("Mũ nón", null);
        int p = product(mu, "Mũ lưỡi trai");
        error(post("/api/categories/" + mu + "/transfer-products", Map.of("targetCategoryId", giay), owner),
                400, "TARGET_CATEGORY_HAS_CHILDREN",
                "Danh mục \"Giày\" là danh mục cha. Hãy chọn một danh mục con (danh mục lá).");
        assertEquals(mu, count("SELECT category_id FROM product WHERE product_id = ?", p));
    }

    @Test
    @DisplayName("IT-CAT-15 Owner sửa danh mục: 200, đổi tên và mô tả")
    void it15() throws Exception {
        var r = put("/api/categories/" + giayNu,
                Map.of("categoryName", "Giày búp bê", "description", "Mô tả mới", "parentId", giay), owner);
        assertEquals(200, r.getStatus(), r.getContentAsString());
        var row = db.queryForMap("SELECT * FROM category WHERE category_id = ?", giayNu);
        assertEquals("Giày búp bê", row.get("category_name"));
        assertEquals("Mô tả mới", row.get("description"));
        assertEquals(giay, ((Number) row.get("parent_id")).intValue());
    }

    @Test
    @DisplayName("IT-CAT-16 Sửa tên trùng danh mục khác: 409, tên không đổi")
    void it16() throws Exception {
        error(put("/api/categories/" + giayNu, Map.of("categoryName", "phụ kiện", "parentId", giay), owner),
                409, "CATEGORY_NAME_EXISTS", "Tên danh mục đã tồn tại.");
        assertEquals("Giày nữ", string("SELECT category_name FROM category WHERE category_id = ?", giayNu));
    }

    @Test
    @DisplayName("IT-CAT-17 Chuyển sản phẩm nhưng không chọn sản phẩm nào: 400, không chuyển")
    void it17() throws Exception {
        int p = product(giay, "Giày A");
        error(post("/api/categories/" + giay + "/transfer-products",
                Map.of("targetCategoryId", giayNu, "productIds", List.of()), owner),
                400, "PRODUCTS_REQUIRED", "Vui lòng chọn ít nhất một sản phẩm để chuyển.");
        assertEquals(giay, count("SELECT category_id FROM product WHERE product_id = ?", p));
    }

    @Test
    @DisplayName("IT-CAT-18 Danh mục đích đang ngưng: 400, không chuyển sản phẩm nào")
    void it18() throws Exception {
        int p = product(giay, "Giày A");
        error(post("/api/categories/" + giay + "/transfer-products",
                Map.of("targetCategoryId", phuKien, "productIds", List.of(p)), owner),
                400, "TARGET_CATEGORY_INACTIVE", "Danh mục đích \"Phụ kiện\" đang ngưng hoạt động.");
        assertEquals(giay, count("SELECT category_id FROM product WHERE product_id = ?", p));
    }
}
