package com.thors.it;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;

/**
 * Integration test cho sheet "Product" của Report-5.2: request HTTP → Spring Security → ProductController →
 * ProductService / ProductCodes → ProductRepository → H2 (it-v4-schema.sql). Đăng nhập thật, kiểm tra thẳng các bảng
 * product, product_detail, media, cart_item.
 */
@DisplayName("Product Integration Test")
class ProductIntegrationTest extends IntegrationTestBase {

    MockHttpSession owner;
    int aoThunNam;
    int giay;
    int soMi;
    int soMiM;

    @BeforeEach
    void seed() throws Exception {
        account("OWNER", "Chu Cua Hang", "owner@thors.vn");
        owner = login("owner@thors.vn");
        aoThunNam = category("Áo thun nam", null);
        giay = category("Giày", null);
        category("Giày nam", giay);
        soMi = product(aoThunNam, "Áo sơ mi trắng");
        soMiM = variant(soMi, "M", "Đen", 199000, 8);
        variant(soMi, "L", "Đen", 199000, 0);
    }

    Map<String, Object> v(String size, String color, long price) {
        return Map.of("size", size, "color", color, "price", price);
    }

    int products() {
        return count("SELECT COUNT(*) FROM product");
    }

    int details() {
        return count("SELECT COUNT(*) FROM product_detail");
    }

    @Test
    @DisplayName("IT-PROD-01 Family Member xem chi tiết sản phẩm: 200, có biến thể và version")
    void it01() throws Exception {
        account("FAMILY_MEMBER", "Nguoi Nha", "family@thors.vn");
        var r = get("/api/products/" + soMi, login("family@thors.vn"));
        assertEquals(200, r.getStatus(), r.getContentAsString());
        var b = body(r);
        assertEquals("Áo sơ mi trắng", b.path("product").path("productName").asText());
        assertEquals(2, b.path("variants").size());
        assertFalse(b.path("version").asText().isBlank());
    }

    @Test
    @DisplayName("IT-PROD-02 Mã sản phẩm không tồn tại: 404")
    void it02() throws Exception {
        error(get("/api/products/999999", owner), 404, "PRODUCT_NOT_FOUND", "Không tìm thấy sản phẩm.");
    }

    @Test
    @DisplayName("IT-PROD-03 Owner thêm sản phẩm 2 biến thể, bật bán online: 201, lưu sản phẩm và biến thể")
    void it03() throws Exception {
        var r = post("/api/products", Map.of("categoryId", aoThunNam, "productName", "Áo thun basic",
                "description", "Cotton 100%", "onlineSalesEnabled", true,
                "variants", List.of(v("M", "Đen", 199000), v("L", "Đen", 199000))), owner);
        assertEquals(201, r.getStatus(), r.getContentAsString());
        int id = body(r).path("productId").asInt();
        assertEquals("ACTIVE", string("SELECT status FROM product WHERE product_id = ?", id));
        assertEquals(aoThunNam, count("SELECT category_id FROM product WHERE product_id = ?", id));
        assertEquals(2, count("SELECT COUNT(*) FROM product_detail WHERE product_id = ? AND stock_quantity = 0"
                + " AND status = 'ACTIVE' AND online_sales_enabled = 1 AND barcode IS NOT NULL", id));
    }

    @Test
    @DisplayName("IT-PROD-04 Trùng tên trong cùng danh mục (bỏ qua hoa thường, dấu, khoảng trắng): 409, không lưu")
    void it04() throws Exception {
        product(aoThunNam, "Áo thun basic");
        int before = products();
        error(post("/api/products", Map.of("categoryId", aoThunNam, "productName", "ao thun  BASIC",
                        "variants", List.of(v("S", "Trắng", 150000))), owner),
                409, "PRODUCT_NAME_EXISTS", "Sản phẩm \"Áo thun basic\" đã tồn tại trong danh mục này.");
        assertEquals(before, products());
    }

    @Test
    @DisplayName("IT-PROD-05 Danh mục đang có danh mục con: 400, không lưu")
    void it05() throws Exception {
        int before = products();
        error(post("/api/products", Map.of("categoryId", giay, "productName", "Giày lười da",
                        "variants", List.of(v("40", "Nâu", 650000))), owner),
                400, "CATEGORY_HAS_CHILDREN",
                "Danh mục này đang có danh mục con. Hãy chọn một danh mục con (ví dụ Giày nam, Giày nữ).");
        assertEquals(before, products());
    }

    @Test
    @DisplayName("IT-PROD-06 Hai biến thể trùng size + màu (chỉ khác dấu / hoa thường): 400, không lưu")
    void it06() throws Exception {
        int before = products();
        int beforeDetails = details();
        error(post("/api/products", Map.of("categoryId", aoThunNam, "productName", "Áo polo",
                        "variants", List.of(v("M", "Đen", 250000), v("M", "den", 250000))), owner),
                400, "VALIDATION_ERROR",
                "Biến thể size \"M\" và màu \"den\" bị trùng (không phân biệt hoa/thường và dấu).");
        assertEquals(before, products());
        assertEquals(beforeDetails, details());
    }

    @Test
    @DisplayName("IT-PROD-07 Tài khoản STAFF (vai trò đã bỏ) thêm sản phẩm: 403 FORBIDDEN")
    void it07() throws Exception {
        account("STAFF", "Nhan Vien", "staff@thors.vn");
        int before = products();
        error(post("/api/products", Map.of("categoryId", aoThunNam, "productName", "Áo len",
                        "variants", List.of(v("M", "Xám", 300000))), login("staff@thors.vn")),
                403, "FORBIDDEN", "Yêu cầu không hợp lệ hoặc không có quyền truy cập.");
        assertEquals(before, products());
    }

    @Test
    @DisplayName("IT-PROD-08 Nhập Excel có 2 dòng trùng tên cùng danh mục: 409, không lưu dòng nào")
    void it08() throws Exception {
        int before = products();
        error(post("/api/products/batch", Map.of("products", List.of(
                        Map.of("categoryId", aoThunNam, "productName", "Quần jean slim",
                                "variants", List.of(v("30", "Xanh", 450000))),
                        Map.of("categoryId", aoThunNam, "productName", "Quần Jean Slim",
                                "variants", List.of(v("31", "Xanh", 450000))))), owner),
                409, "PRODUCT_NAME_DUPLICATED_IN_FILE",
                "Sản phẩm [Quần Jean Slim]: trùng tên với sản phẩm \"Quần jean slim\" cùng danh mục trong file Excel.");
        assertEquals(before, products());
    }

    Map<String, Object> update(String name, String version, long price) {
        var variants = db.queryForList("SELECT detail_id, size, color FROM product_detail WHERE product_id = ?"
                + " ORDER BY detail_id", soMi).stream()
                .map(row -> (Object) Map.of("detailId", row.get("detail_id"), "size", row.get("size"),
                        "color", row.get("color"), "price", price))
                .toList();
        return Map.of("categoryId", aoThunNam, "productName", name, "description", "Áo sơ mi trắng chất cotton",
                "version", version, "variants", variants);
    }

    @Test
    @DisplayName("IT-PROD-09 Lưu bằng version cũ (người khác vừa sửa): 409, không ghi đè")
    void it09() throws Exception {
        String oldVersion = body(get("/api/products/" + soMi, owner)).path("version").asText();
        var first = put("/api/products/" + soMi, update("Áo sơ mi trắng", oldVersion, 209000), owner);
        assertEquals(200, first.getStatus(), first.getContentAsString());
        error(put("/api/products/" + soMi, update("Áo sơ mi trắng (sửa)", oldVersion, 199000), owner),
                409, "PRODUCT_VERSION_CONFLICT",
                "Sản phẩm vừa được người khác cập nhật. Vui lòng tải lại trang để xem dữ liệu mới nhất trước khi lưu.");
        assertEquals("Áo sơ mi trắng", string("SELECT product_name FROM product WHERE product_id = ?", soMi));
        assertEquals(209000, count("SELECT price FROM product_detail WHERE detail_id = ?", soMiM));
    }

    @Test
    @DisplayName("IT-PROD-10 Đổi size của biến thể đã có tồn kho: 400 VARIANT_LOCKED, biến thể không đổi")
    void it10() throws Exception {
        String version = body(get("/api/products/" + soMi, owner)).path("version").asText();
        var body = new java.util.HashMap<>(update("Áo sơ mi trắng", version, 199000));
        var variants = new java.util.ArrayList<Object>((List<?>) body.get("variants"));
        variants.set(0, Map.of("detailId", soMiM, "size", "XL", "color", "Đen", "price", 199000));
        body.put("variants", variants);
        error(put("/api/products/" + soMi, body, owner), 400, "VARIANT_LOCKED",
                "Biến thể #" + soMiM + " (M / Đen) đã có tồn kho hoặc lịch sử bán/nhập kho nên không thể đổi kích thước"
                        + " hoặc màu sắc. Chỉ được sửa giá; hãy thêm biến thể mới nếu cần.");
        assertEquals("M", string("SELECT size FROM product_detail WHERE detail_id = ?", soMiM));
    }

    @Test
    @DisplayName("IT-PROD-11 Owner ẩn sản phẩm: 200, status INACTIVE")
    void it11() throws Exception {
        var r = patch("/api/products/" + soMi + "/status", Map.of("status", "INACTIVE"), owner);
        assertEquals(200, r.getStatus(), r.getContentAsString());
        assertEquals("INACTIVE", body(r).path("status").asText());
        assertEquals("INACTIVE", string("SELECT status FROM product WHERE product_id = ?", soMi));
    }

    @Test
    @DisplayName("IT-PROD-12 Bật bán online cho sản phẩm đang ẩn: 400, cờ online không đổi")
    void it12() throws Exception {
        db.update("UPDATE product SET status = 'INACTIVE' WHERE product_id = ?", soMi);
        db.update("UPDATE product_detail SET online_sales_enabled = 0 WHERE product_id = ?", soMi);
        error(patch("/api/products/" + soMi + "/online", Map.of("enabled", true), owner),
                400, "PRODUCT_INACTIVE", "Sản phẩm đang ẩn. Hãy kích hoạt sản phẩm trước khi bật bán online.");
        assertEquals(0, count("SELECT COUNT(*) FROM product_detail WHERE product_id = ? AND online_sales_enabled = 1",
                soMi));
    }

    @Test
    @DisplayName("IT-PROD-13 Sản phẩm đã có đơn hàng: 409 PRODUCT_IN_USE, không xóa")
    void it13() throws Exception {
        var customer = account("CUSTOMER", "Khach Hang", "khach@thors.vn");
        int order = insert("INSERT INTO orders (order_number, order_type, user_id, order_status, payment_method,"
                + " payment_status, items_amount, total_amount) VALUES ('ORD-IT-0001', 'Online', ?, 'COMPLETED',"
                + " 'COD', 'PAID', 199000, 199000)", customer.id());
        insert("INSERT INTO order_item (order_id, detail_id, quantity, unit_price, product_name_snapshot,"
                + " size_snapshot, color_snapshot) VALUES (?, ?, 1, 199000, 'Áo sơ mi trắng', 'M', 'Đen')", order, soMiM);
        var r = send(MockMvcRequestBuilders.delete("/api/products/" + soMi), owner);
        error(r, 409, "PRODUCT_IN_USE",
                "Sản phẩm đã có đơn hàng nên không thể xóa vĩnh viễn. Hãy chuyển sang Ẩn để ngừng bán và giữ lịch sử.");
        assertEquals(1, count("SELECT COUNT(*) FROM product WHERE product_id = ?", soMi));
        assertEquals(2, count("SELECT COUNT(*) FROM product_detail WHERE product_id = ?", soMi));
    }

    @Test
    @DisplayName("IT-PROD-14 Xóa sản phẩm chưa phát sinh dữ liệu: 200, xóa sản phẩm, biến thể, ảnh và giỏ hàng")
    void it14() throws Exception {
        int p = product(aoThunNam, "Áo thun basic");
        int d = variant(p, "M", "Đen", 199000, 0);
        productImage(p, CLOUD + "thors/products/a.png");
        var customer = account("CUSTOMER", "Khach Hang", "khach@thors.vn");
        insert("INSERT INTO cart_item (user_id, detail_id, quantity) VALUES (?, ?, 1)", customer.id(), d);
        var r = send(MockMvcRequestBuilders.delete("/api/products/" + p), owner);
        assertEquals(200, r.getStatus(), r.getContentAsString());
        assertEquals(0, count("SELECT COUNT(*) FROM product WHERE product_id = ?", p));
        assertEquals(0, count("SELECT COUNT(*) FROM product_detail WHERE product_id = ?", p));
        assertEquals(0, count("SELECT COUNT(*) FROM media WHERE owner_type = 'PRODUCT' AND owner_id = ?"
                + " AND deleted_at IS NULL", p));
        assertEquals(0, count("SELECT COUNT(*) FROM cart_item WHERE detail_id = ?", d));
    }

    @Test
    @DisplayName("IT-PROD-15 Owner nhập Excel 2 sản phẩm khác tên: 201, lưu cả 2 sản phẩm")
    void it15() throws Exception {
        int before = products();
        var r = post("/api/products/batch", Map.of("products", List.of(
                Map.of("categoryId", aoThunNam, "productName", "Quần jean slim",
                        "variants", List.of(v("30", "Xanh", 450000))),
                Map.of("categoryId", aoThunNam, "productName", "Áo khoác gió",
                        "variants", List.of(v("L", "Đen", 350000))))), owner);
        assertEquals(201, r.getStatus(), r.getContentAsString());
        assertEquals(before + 2, products());
        assertEquals(1, count("SELECT COUNT(*) FROM product WHERE product_name = 'Áo khoác gió' AND status = 'ACTIVE'"));
    }

    @Test
    @DisplayName("IT-PROD-16 Nhập Excel sản phẩm đã có trong danh mục: 409, không lưu dòng nào")
    void it16() throws Exception {
        int before = products();
        error(post("/api/products/batch", Map.of("products", List.of(
                        Map.of("categoryId", aoThunNam, "productName", "Áo khoác gió",
                                "variants", List.of(v("L", "Đen", 350000))),
                        Map.of("categoryId", aoThunNam, "productName", "áo sơ mi trắng",
                                "variants", List.of(v("S", "Đen", 199000))))), owner),
                409, "PRODUCT_NAME_EXISTS",
                "Sản phẩm [áo sơ mi trắng]: đã tồn tại trong danh mục này (\"Áo sơ mi trắng\").");
        assertEquals(before, products());
    }

    @Test
    @DisplayName("IT-PROD-17 Owner bật bán online cho sản phẩm đang bán: 200, các biến thể bật online")
    void it17() throws Exception {
        db.update("UPDATE product_detail SET online_sales_enabled = 0 WHERE product_id = ?", soMi);
        var r = patch("/api/products/" + soMi + "/online", Map.of("enabled", true), owner);
        assertEquals(200, r.getStatus(), r.getContentAsString());
        assertEquals(2, body(r).path("onlineVariantCount").asInt());
        assertEquals(2, count("SELECT COUNT(*) FROM product_detail WHERE product_id = ? AND online_sales_enabled = 1",
                soMi));
    }

    @Test
    @DisplayName("IT-PROD-18 Bật bán online khi mọi biến thể giá 0đ: 400, cờ online không đổi")
    void it18() throws Exception {
        db.update("UPDATE product_detail SET online_sales_enabled = 0, price = 0 WHERE product_id = ?", soMi);
        error(patch("/api/products/" + soMi + "/online", Map.of("enabled", true), owner),
                400, "NO_SELLABLE_VARIANT",
                "Sản phẩm chưa có biến thể đang hoạt động và có giá bán (lớn hơn 0đ) để bật bán online.");
        assertEquals(0, count("SELECT COUNT(*) FROM product_detail WHERE product_id = ? AND online_sales_enabled = 1",
                soMi));
    }
}
