package com.thors.it;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.thors.module.account.entity.Account;
import java.time.LocalDate;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpSession;

/**
 * Integration test cho sheet "Dashboard" của Report-5.2: request HTTP → Spring Security (/api/dashboard/** chỉ OWNER /
 * FAMILY_MEMBER) → DashboardController → DashboardService (SQL thật) → H2 (it-v4-schema.sql: orders, order_item,
 * payment, user, product, product_detail, category). order_date lưu giờ UTC, ngày lọc theo giờ Việt Nam.
 */
@DisplayName("Dashboard Integration Test")
class DashboardIntegrationTest extends IntegrationTestBase {

    Account ownerAccount;
    Account family;
    Account customer;
    MockHttpSession owner;
    int aoThun;
    int jean;

    @BeforeEach
    void seed() throws Exception {
        ownerAccount = account("OWNER", "Chu Cua Hang", "owner@thors.vn");
        family = account("FAMILY_MEMBER", "Thanh Vien", "family@thors.vn");
        customer = account("CUSTOMER", "Khach Hang", "khach@thors.vn");
        owner = login("owner@thors.vn");
        int cat = category("Áo thun nam", null);
        aoThun = variant(product(cat, "Áo thun basic"), "M", "Đen", 199000, 20);
        jean = variant(product(cat, "Quần jean slim"), "30", "Xanh", 450000, 20);
    }

    /** Đơn lúc 10h sáng (giờ VN) ngày day = 03h UTC. */
    int order(String number, String type, int userId, String status, String payment, long total, String day) {
        return insert("INSERT INTO orders (order_number, order_type, user_id, order_status, payment_method,"
                        + " payment_status, items_amount, total_amount, order_date) VALUES (?, ?, ?, ?, 'COD', ?, ?, ?, ?)",
                number, type, userId, status, payment, total, total, LocalDate.parse(day).atTime(3, 0));
    }

    void item(int order, int detail, int qty, long price) {
        insert("INSERT INTO order_item (order_id, detail_id, quantity, unit_price, product_name_snapshot, size_snapshot,"
                + " color_snapshot) VALUES (?, ?, ?, ?, 'SP', 'M', 'Đen')", order, detail, qty, price);
    }

    /** Dữ liệu 20–22/11/2026: POS 500.000 đã trả; web 300.000 đã trả, hoàn 100.000; Facebook 200.000 COD chưa trả. */
    void threeOrders() {
        int pos = order("POS-1", "In-Store", ownerAccount.id(), "COMPLETED", "PAID", 500000, "2026-11-20");
        item(pos, aoThun, 2, 199000);
        int web = order("ORD-1", "Online", customer.id(), "COMPLETED", "PARTIALLY_REFUNDED", 300000, "2026-11-21");
        item(web, aoThun, 1, 199000);
        item(web, jean, 1, 450000);
        insert("INSERT INTO payment (order_id, provider, transaction_ref, payment_status, amount, refunded_amount)"
                + " VALUES (?, 'PAYOS', 'TX-1', 'SUCCESS', 300000, 100000)", web);
        int fb = order("FB-1", "Online", family.id(), "AWAITING_PICKUP", "UNPAID", 200000, "2026-11-22");
        item(fb, aoThun, 5, 199000);
    }

    JsonNode summary(String query, MockHttpSession session) throws Exception {
        var r = get("/api/dashboard/summary" + query, session);
        assertEquals(200, r.getStatus(), r.getContentAsString());
        return body(r);
    }

    @Test
    @DisplayName("IT-DASH-01 Owner mở bảng điều khiển không chọn ngày: 7 ngày gần nhất, toàn cửa hàng")
    void it01() throws Exception {
        var b = summary("", owner);
        assertEquals("SHOP", b.path("scope").asText());
        LocalDate today = LocalDate.now();
        assertEquals(today.toString(), b.path("to").asText());
        assertEquals(today.minusDays(6).toString(), b.path("from").asText());
        assertEquals(7, b.path("daily").size());
        for (String key : new String[] {"date", "IN_STORE", "WEB", "FACEBOOK", "total"})
            assertTrue(b.path("daily").get(0).has(key), key);
        for (String key : new String[] {"sales", "topProducts", "stock", "pending", "shop"}) assertTrue(b.has(key), key);
    }

    @Test
    @DisplayName("IT-DASH-02 Doanh thu theo kênh và doanh thu thuần (gộp − hoàn) trong khoảng ngày chọn")
    void it02() throws Exception {
        threeOrders();
        var b = summary("?from=2026-11-20&to=2026-11-22", owner);
        assertEquals(3, b.path("daily").size());
        var ch = b.path("sales").path("byChannel");
        assertEquals(500000, ch.path("IN_STORE").path("netRevenue").asLong());
        assertEquals(200000, ch.path("WEB").path("netRevenue").asLong());
        assertEquals(1, ch.path("FACEBOOK").path("ordersCreated").asLong());
        assertEquals(0, ch.path("FACEBOOK").path("paidOrders").asLong());
        assertEquals(0, ch.path("FACEBOOK").path("netRevenue").asLong());
        var s = b.path("sales");
        assertEquals(800000, s.path("grossRevenue").asLong());
        assertEquals(100000, s.path("refunded").asLong());
        assertEquals(700000, s.path("netRevenue").asLong());
        assertEquals(3, s.path("ordersCreated").asLong());
        assertEquals(2, s.path("paidOrders").asLong());
        assertEquals(400000, s.path("averageOrderValue").asLong());
    }

    @Test
    @DisplayName("IT-DASH-03 Đơn hủy được đếm là hủy, không tính vào doanh thu")
    void it03() throws Exception {
        threeOrders();
        order("ORD-2", "Online", customer.id(), "CANCELLED", "UNPAID", 150000, "2026-11-21");
        var s = summary("?from=2026-11-20&to=2026-11-22", owner).path("sales");
        assertEquals(4, s.path("ordersCreated").asLong());
        assertEquals(1, s.path("ordersCancelled").asLong());
        assertEquals(700000, s.path("netRevenue").asLong());
    }

    @Test
    @DisplayName("IT-DASH-04 Sản phẩm bán chạy chỉ tính đơn đã thu tiền, xếp theo số lượng")
    void it04() throws Exception {
        threeOrders();
        var top = summary("?from=2026-11-20&to=2026-11-22", owner).path("topProducts");
        assertEquals(2, top.size());
        assertEquals("Áo thun basic", top.get(0).path("productName").asText());
        assertEquals(3, top.get(0).path("quantity").asLong());
        assertEquals(597000, top.get(0).path("itemsAmount").asLong());
        assertEquals("Quần jean slim", top.get(1).path("productName").asText());
        assertEquals(1, top.get(1).path("quantity").asLong());
    }

    @Test
    @DisplayName("IT-DASH-05 Cảnh báo kho dùng công thức của kho (còn bán = tồn − đang giữ): OUT và LOW")
    void it05() throws Exception {
        int cat = category("Phụ kiện", null);
        int het = variant(product(cat, "Mũ lưỡi trai"), "F", "Đen", 99000, 0);
        int sapHet = variant(product(cat, "Thắt lưng da"), "F", "Nâu", 250000, 5);
        db.update("UPDATE product_detail SET min_stock_quantity = 2 WHERE detail_id = ?", sapHet);
        int held = order("ORD-H", "Online", customer.id(), "PENDING_CONFIRMATION", "UNPAID", 750000, "2026-11-21");
        insert("INSERT INTO order_item (order_id, detail_id, quantity, unit_price, product_name_snapshot, size_snapshot,"
                + " color_snapshot, reserved_quantity) VALUES (?, ?, 3, 250000, 'Thắt lưng da', 'F', 'Nâu', 3)",
                held, sapHet);
        int an = product(cat, "Ví ẩn");
        variant(an, "F", "Đen", 150000, 0);
        db.update("UPDATE product SET status = 'INACTIVE' WHERE product_id = ?", an);
        var stock = summary("", owner).path("stock");
        assertTrue(stock.path("thresholdSupported").asBoolean());
        assertEquals(1, stock.path("outOfStock").asLong());
        assertEquals(1, stock.path("lowStock").asLong());
        var alerts = stock.path("alerts");
        assertEquals(2, alerts.size());
        assertEquals(het, alerts.get(0).path("detailId").asInt());
        assertEquals("OUT", alerts.get(0).path("state").asText());
        assertEquals(sapHet, alerts.get(1).path("detailId").asInt());
        assertEquals(5, alerts.get(1).path("stockQuantity").asInt());
        assertEquals(2, alerts.get(1).path("sellable").asInt());
        assertEquals(2, alerts.get(1).path("minStock").asInt());
        assertEquals("LOW", alerts.get(1).path("state").asText());
    }

    @Test
    @DisplayName("IT-DASH-06 Đơn online đang chờ và thông tin cửa hàng là số đếm thật")
    void it06() throws Exception {
        order("A1", "Online", customer.id(), "PENDING_CONFIRMATION", "UNPAID", 1000, "2026-11-21");
        order("A2", "Online", customer.id(), "PENDING_CONFIRMATION", "UNPAID", 1000, "2026-11-21");
        order("A3", "Online", customer.id(), "AWAITING_PICKUP", "UNPAID", 1000, "2026-11-21");
        order("A4", "Online", customer.id(), "AWAITING_PAYMENT", "UNPAID", 1000, "2026-11-21");
        order("P1", "In-Store", ownerAccount.id(), "AWAITING_PAYMENT", "UNPAID", 1000, "2026-11-21");
        var b = summary("", owner);
        assertEquals(2, b.path("pending").path("pendingConfirmation").asLong());
        assertEquals(1, b.path("pending").path("awaitingPickup").asLong());
        assertEquals(1, b.path("pending").path("awaitingPayment").asLong());
        var shop = b.path("shop");
        assertEquals(count("SELECT COUNT(*) FROM product WHERE status = 'ACTIVE'"), shop.path("activeProducts").asInt());
        assertEquals(count("SELECT COUNT(*) FROM category WHERE status = 'ACTIVE'"), shop.path("activeCategories").asInt());
        assertEquals(2, shop.path("onlineVariants").asInt());
        assertEquals(1, shop.path("activeMembers").asInt());
    }

    @Test
    @DisplayName("IT-DASH-07 Family Member chỉ thấy đơn mình tạo, không có khối đơn chờ / cửa hàng")
    void it07() throws Exception {
        threeOrders();
        var b = summary("?from=2026-11-20&to=2026-11-22", login("family@thors.vn"));
        assertEquals("MINE", b.path("scope").asText());
        assertEquals(1, b.path("sales").path("ordersCreated").asLong());
        assertFalse(b.has("pending"));
        assertFalse(b.has("shop"));
        assertTrue(b.has("stock"));
    }

    @Test
    @DisplayName("IT-DASH-08 Ngày bắt đầu sau ngày kết thúc: 400")
    void it08() throws Exception {
        error(get("/api/dashboard/summary?from=2026-11-25&to=2026-11-20", owner), 400, "DATE_RANGE",
                "Ngày bắt đầu phải trước hoặc bằng ngày kết thúc.");
    }

    @Test
    @DisplayName("IT-DASH-09 Khoảng ngày dài hơn 366 ngày: 400")
    void it09() throws Exception {
        error(get("/api/dashboard/summary?from=2025-01-01&to=2026-11-28", owner), 400, "DATE_RANGE",
                "Chỉ xem được tối đa 366 ngày mỗi lần.");
    }

    @Test
    @DisplayName("IT-DASH-10 Ngày không đúng định dạng ISO: 400")
    void it10() throws Exception {
        error(get("/api/dashboard/summary?from=20/11/2026", owner), 400, "INVALID_REQUEST",
                "Thông tin gửi lên không đúng định dạng.");
    }

    @Test
    @DisplayName("IT-DASH-11 Tài khoản STAFF (vai trò đã bỏ) mở bảng điều khiển: 403 FORBIDDEN")
    void it11() throws Exception {
        account("STAFF", "Nhan Vien", "staff@thors.vn");
        error(get("/api/dashboard/summary", login("staff@thors.vn")), 403, "FORBIDDEN",
                "Yêu cầu không hợp lệ hoặc không có quyền truy cập.");
    }

    @Test
    @DisplayName("IT-DASH-12 Chưa đăng nhập: 401")
    void it12() throws Exception {
        error(get("/api/dashboard/summary", null), 401, "UNAUTHENTICATED", "Vui lòng đăng nhập.");
    }
}
