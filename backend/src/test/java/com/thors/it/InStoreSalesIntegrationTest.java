package com.thors.it;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.thors.module.account.entity.Account;
import com.thors.module.order.service.OrderService;
import com.thors.module.promotion.service.ShopTime;
import com.thors.module.sales.service.InStoreSalesScheduler;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;

/**
 * Integration test Bán tại quầy (Report-5.2, tab In-Store Sales): gọi API /api/sales/in-store qua MockMvc với phiên
 * đăng nhập thật → InStoreSalesService / InStoreSaleCompleter / WarehouseStore / PricingService → MySQL (H2).
 * PayOS tắt (thors.payos.enabled=false) nên "giả lập đã chuyển khoản" đi theo luồng ghi thanh toán MANUAL.
 */
@DisplayName("Integration test - Bán tại quầy")
class InStoreSalesIntegrationTest extends IntegrationTestBase {
    static final String API = "/api/sales/in-store";
    static final String BAD_DATA = "Dữ liệu hóa đơn không hợp lệ. Vui lòng tải lại trang.";

    @Autowired OrderService orderService;
    @Autowired InStoreSalesScheduler scheduler;

    Account owner;
    Account family;
    MockHttpSession ownerSession;
    MockHttpSession familySession;
    int productA;
    int variantA;
    int variantB;
    int requestSeq;

    // Chủ cửa hàng, 1 thành viên gia đình; sản phẩm A (Đen/M 200.000đ, tồn 10) và B (Trắng/L 150.000đ, tồn 10)
    @BeforeEach
    void setUp() throws Exception {
        owner = account("OWNER", "Chu Cua Hang", "owner@thors.test");
        family = account("FAMILY_MEMBER", "Thanh Vien", "family@thors.test");
        ownerSession = login(owner);
        familySession = login(family);
        int category = category("Áo", null);
        productA = product(category, "Áo thun basic");
        int productB = product(category, "Áo sơ mi");
        variantA = variant(productA, "M", "Đen", 200_000, 10);
        variantB = variant(productB, "L", "Trắng", 150_000, 10);
    }

    // ------------------------------------------------------------------ dữ liệu

    // Yêu cầu thanh toán: các cặp (biến thể, số lượng), giảm giá, phương thức, tổng tiền hàng giao diện đang thấy
    Map<String, Object> sale(String method, long expectedSubtotal, long discount, int... detailAndQuantity) {
        Map<String, Object> body = new HashMap<>();
        body.put("requestId", "req-" + String.format("%08d", ++requestSeq));
        body.put("items", items(detailAndQuantity));
        body.put("discountAmount", discount);
        body.put("paymentMethod", method);
        body.put("expectedSubtotal", expectedSubtotal);
        return body;
    }

    static List<Map<String, Integer>> items(int... detailAndQuantity) {
        List<Map<String, Integer>> items = new java.util.ArrayList<>();
        for (int i = 0; i < detailAndQuantity.length; i += 2) {
            items.add(Map.of("detailId", detailAndQuantity[i], "quantity", detailAndQuantity[i + 1]));
        }
        return items;
    }

    // Gửi thanh toán, kiểm tra 201 và trả về chi tiết hóa đơn
    JsonNode create(Map<String, Object> body, MockHttpSession s) throws Exception {
        var r = post(API, body, s);
        assertEquals(201, r.getStatus(), r.getContentAsString());
        return body(r);
    }

    // Giữ hàng cho giỏ của một tab
    MockHttpServletResponse hold(String draftKey, MockHttpSession s, int... detailAndQuantity) throws Exception {
        return put(API + "/drafts/" + draftKey, Map.of("items", items(detailAndQuantity)), s);
    }

    // Số còn bán được của biến thể A theo API giá tại quầy
    int availableA() throws Exception {
        return body(get(API + "/prices/" + productA, ownerSession)).path(String.valueOf(variantA)).path("available").asInt();
    }

    int orderCount() {
        return count("SELECT COUNT(*) FROM orders");
    }

    LocalDateTime expiresAt(int orderId) {
        return db.queryForObject("SELECT payment_expires_at FROM orders WHERE order_id = ?", LocalDateTime.class, orderId);
    }

    static BigDecimal money(JsonNode n) {
        return n.decimalValue().stripTrailingZeros();
    }

    static BigDecimal money(long v) {
        return BigDecimal.valueOf(v).stripTrailingZeros();
    }

    // ------------------------------------------------------------------ Thanh toán tiền mặt

    @Test
    @DisplayName("IT-POS-01: Bán tiền mặt: đơn hoàn tất, trừ tồn kho, ghi thanh toán và phiếu xuất kho")
    void itPos01() throws Exception {
        JsonNode sale = create(sale("CASH", 550_000, 0, variantA, 2, variantB, 1), ownerSession);

        int id = sale.path("orderId").asInt();
        assertEquals("COMPLETED", sale.path("orderStatus").asText());
        assertEquals("PAID", sale.path("paymentStatus").asText());
        assertEquals("CASH", sale.path("paymentMethod").asText());
        assertEquals(money(550_000), money(sale.path("totalAmount")));
        assertEquals("Chu Cua Hang", sale.path("sellerName").asText());
        assertTrue(sale.path("orderNumber").asText().startsWith("POS-"));
        assertEquals(8, stock(variantA));
        assertEquals(9, stock(variantB));
        var order = db.queryForMap("SELECT * FROM orders WHERE order_id = ?", id);
        assertEquals("In-Store", order.get("order_type"));
        assertEquals(owner.id(), ((Number) order.get("user_id")).intValue());
        assertNotNull(order.get("stock_deducted_at"));
        assertEquals(0, count("SELECT SUM(reserved_quantity) FROM order_item WHERE order_id = ?", id));
        assertEquals(1, count("SELECT COUNT(*) FROM payment WHERE order_id = ? AND payment_status = 'SUCCESS'"
                + " AND amount = 550000", id));
        assertEquals(-2, count("SELECT quantity_change FROM stock_adjustment WHERE detail_id = ?"
                + " AND movement_type = 'ORDER_OUT'", variantA));
    }

    @Test
    @DisplayName("IT-POS-02: Sản phẩm đang có khuyến mãi: dòng hàng lưu giá sau giảm, giá gốc và mã khuyến mãi")
    void itPos02() throws Exception {
        LocalDateTime now = ShopTime.now();
        int promotion = insert("INSERT INTO promotion (name, discount_type, discount_value, apply_scope, start_date,"
                        + " end_date, status, created_by) VALUES ('Giảm 20%', 'PERCENT', 20, 'PRODUCT', ?, ?, 'ACTIVE', ?)",
                now.minusDays(1), now.plusDays(1), owner.id());
        db.update("INSERT INTO promotion_product (promotion_id, product_id) VALUES (?, ?)", promotion, productA);

        JsonNode sale = create(sale("CASH", 320_000, 0, variantA, 2), ownerSession);

        JsonNode line = sale.path("items").get(0);
        assertEquals(money(160_000), money(line.path("unitPrice")));
        assertEquals(money(200_000), money(line.path("originalPrice")));
        assertEquals(money(320_000), money(sale.path("totalAmount")));
        assertEquals(promotion, count("SELECT promotion_id FROM order_item WHERE order_id = ?",
                sale.path("orderId").asInt()));
    }

    @Test
    @DisplayName("IT-POS-03: Giá vừa đổi do khuyến mãi (tổng tiền giao diện khác server): báo 409, không tạo đơn")
    void itPos03() throws Exception {
        LocalDateTime now = ShopTime.now();
        int promotion = insert("INSERT INTO promotion (name, discount_type, discount_value, apply_scope, start_date,"
                        + " end_date, status, created_by) VALUES ('Giảm 20%', 'PERCENT', 20, 'PRODUCT', ?, ?, 'ACTIVE', ?)",
                now.minusMinutes(1), now.plusDays(1), owner.id());
        db.update("INSERT INTO promotion_product (promotion_id, product_id) VALUES (?, ?)", promotion, productA);

        var r = post(API, sale("CASH", 200_000, 0, variantA, 1), ownerSession);

        error(r, 409, "PRICE_CHANGED",
                "Giá sản phẩm vừa thay đổi do khuyến mãi. Đã cập nhật lại giá, vui lòng kiểm tra và thanh toán lại.");
        assertEquals(0, orderCount());
        assertEquals(10, stock(variantA));
    }

    @Test
    @DisplayName("IT-POS-04: Không bán quá số còn bán được (tồn trừ hàng lỗi và hàng tab khác đang giữ)")
    void itPos04() throws Exception {
        db.update("INSERT INTO product_unit (detail_id, seq, serial_code, status, defect_status)"
                + " VALUES (?, 1, 'SN-A-1', 'IN_STOCK', 'OPEN')", variantA);
        assertEquals(200, hold("tab-family-1", familySession, variantA, 3).getStatus());

        var tooMany = post(API, sale("CASH", 1_400_000, 0, variantA, 7), ownerSession);

        error(tooMany, 400, "INVALID_SALE", "Áo thun basic · Đen · M chỉ có 6 sản phẩm có thể bán.");
        assertEquals(1, orderCount());
        assertEquals(10, stock(variantA));
        assertEquals(6, availableA());
        create(sale("CASH", 1_200_000, 0, variantA, 6), ownerSession);
        assertEquals(4, stock(variantA));
    }

    @Test
    @DisplayName("IT-POS-05: Thành viên gia đình giảm giá quá 10% bị từ chối, đúng 10% thì bán được")
    void itPos05() throws Exception {
        var over = post(API, sale("CASH", 400_000, 40_001, variantA, 2), familySession);
        JsonNode ok = create(sale("CASH", 400_000, 40_000, variantA, 2), familySession);

        error(over, 400, "INVALID_SALE", "Thành viên gia đình chỉ được giảm tối đa 10% tổng tiền hàng.");
        assertEquals(money(40_000), money(ok.path("discountAmount")));
        assertEquals(money(360_000), money(ok.path("totalAmount")));
        assertEquals("Thanh Vien", ok.path("sellerName").asText());
        assertEquals(1, orderCount());
        assertEquals(8, stock(variantA));
    }

    @Test
    @DisplayName("IT-POS-06: Bấm thanh toán lặp lại cùng requestId: chỉ 1 đơn, trừ kho 1 lần; khác nội dung thì 409")
    void itPos06() throws Exception {
        var body = sale("CASH", 400_000, 0, variantA, 2);
        JsonNode first = create(body, ownerSession);
        JsonNode again = create(body, ownerSession);
        var changed = new HashMap<>(body);
        changed.put("items", items(variantA, 3));
        changed.put("expectedSubtotal", 600_000);

        var r = post(API, changed, ownerSession);

        assertEquals(first.path("orderId").asInt(), again.path("orderId").asInt());
        assertEquals(1, orderCount());
        assertEquals(8, stock(variantA));
        error(r, 409, "SALE_ALREADY_CREATED", "Hóa đơn " + first.path("orderNumber").asText()
                + " đã được tạo từ lần bấm trước. Vui lòng kiểm tra lịch sử bán hàng.");
    }

    // ------------------------------------------------------------------ Giữ hàng cho giỏ đang soạn

    @Test
    @DisplayName("IT-POS-07: Giữ hàng cho tab làm giảm số còn bán được; bỏ giỏ thì trả hàng")
    void itPos07() throws Exception {
        var r = hold("tab-00000001", ownerSession, variantA, 3);

        assertEquals(200, r.getStatus(), r.getContentAsString());
        JsonNode held = body(r);
        assertTrue(held.path("orderNumber").asText().startsWith("POS-"));
        assertEquals(3, held.path("lines").get(0).path("quantity").asInt());
        assertEquals(3, count("SELECT reserved_quantity FROM order_item WHERE detail_id = ?", variantA));
        assertEquals("pos-draft:tab-00000001", string("SELECT request_key FROM orders"));
        assertEquals(7, availableA());
        assertEquals(10, stock(variantA));

        var released = send(MockMvcRequestBuilders.delete(API + "/drafts/tab-00000001"), ownerSession);

        assertEquals(204, released.getStatus());
        assertEquals(0, orderCount());
        assertEquals(10, availableA());
    }

    @Test
    @DisplayName("IT-POS-08: Thanh toán từ tab đang giữ hàng: dùng được phần mình giữ, hóa đơn chờ bị xóa")
    void itPos08() throws Exception {
        assertEquals(200, hold("tab-00000001", ownerSession, variantA, 10).getStatus());
        var body = sale("CASH", 2_000_000, 0, variantA, 10);
        body.put("draftKey", "tab-00000001");

        JsonNode sale = create(body, ownerSession);

        assertEquals("COMPLETED", sale.path("orderStatus").asText());
        assertEquals(1, orderCount());
        assertEquals(0, count("SELECT COUNT(*) FROM orders WHERE request_key LIKE 'pos-draft:%'"));
        assertEquals(0, stock(variantA));
    }

    // ------------------------------------------------------------------ Chuyển khoản

    @Test
    @DisplayName("IT-POS-09: Chọn chuyển khoản: đơn chờ thanh toán, giữ hàng 20 phút, chưa trừ tồn")
    void itPos09() throws Exception {
        LocalDateTime before = ShopTime.nowUtc();

        JsonNode sale = create(sale("TRANSFER", 400_000, 0, variantA, 2), ownerSession);

        int id = sale.path("orderId").asInt();
        assertEquals("AWAITING_PAYMENT", sale.path("orderStatus").asText());
        assertEquals("UNPAID", sale.path("paymentStatus").asText());
        assertEquals("ONLINE", sale.path("paymentMethod").asText());
        assertEquals(10, stock(variantA));
        assertEquals(8, availableA());
        assertEquals(2, count("SELECT reserved_quantity FROM order_item WHERE order_id = ?", id));
        long minutes = Duration.between(before, expiresAt(id)).toMinutes();
        assertTrue(minutes >= 19 && minutes <= 20, "Hạn giữ hàng (UTC) phải khoảng 20 phút: " + expiresAt(id));
        assertEquals(0, count("SELECT COUNT(*) FROM payment WHERE order_id = ?", id));
    }

    @Test
    @DisplayName("IT-POS-10: Giả lập khách đã chuyển khoản: đơn hoàn tất, ghi thanh toán MANUAL, trừ tồn")
    void itPos10() throws Exception {
        int id = create(sale("TRANSFER", 400_000, 0, variantA, 2), ownerSession).path("orderId").asInt();

        var r = post(API + "/" + id + "/simulate-paid", null, ownerSession);

        assertEquals(200, r.getStatus(), r.getContentAsString());
        JsonNode sale = body(r);
        assertEquals("COMPLETED", sale.path("orderStatus").asText());
        assertEquals("PAID", sale.path("paymentStatus").asText());
        assertEquals("ONLINE", sale.path("paymentMethod").asText());
        assertEquals(8, stock(variantA));
        assertEquals(8, availableA());
        assertEquals(1, count("SELECT COUNT(*) FROM payment WHERE order_id = ? AND provider = 'MANUAL'"
                + " AND payment_status = 'SUCCESS' AND amount = 400000", id));
        assertEquals(1, count("SELECT COUNT(*) FROM stock_adjustment WHERE detail_id = ? AND movement_type = 'ORDER_OUT'",
                variantA));
    }

    @Test
    @DisplayName("IT-POS-11: Hủy đơn chờ chuyển khoản và giữ lại hàng vào tab: đơn bị hủy, hàng chuyển sang hóa đơn chờ")
    void itPos11() throws Exception {
        int id = create(sale("TRANSFER", 400_000, 0, variantA, 2), ownerSession).path("orderId").asInt();

        var r = post(API + "/" + id + "/cancel", Map.of("draftKey", "tab-00000002"), ownerSession);

        assertEquals(200, r.getStatus(), r.getContentAsString());
        assertEquals("CANCELLED", body(r).path("orderStatus").asText());
        assertEquals("Người bán hủy hóa đơn", string("SELECT cancel_reason FROM orders WHERE order_id = ?", id));
        assertEquals(0, count("SELECT reserved_quantity FROM order_item WHERE order_id = ?", id));
        assertEquals(2, count("SELECT oi.reserved_quantity FROM order_item oi JOIN orders o ON o.order_id = oi.order_id"
                + " WHERE o.request_key = 'pos-draft:tab-00000002'"));
        assertEquals(8, availableA());
        assertEquals(10, stock(variantA));
    }

    @Test
    @DisplayName("IT-POS-12: Tiếp tục giữ đơn chờ chuyển khoản: hạn giữ hàng được gia hạn thêm 20 phút")
    void itPos12() throws Exception {
        int id = create(sale("TRANSFER", 400_000, 0, variantA, 2), ownerSession).path("orderId").asInt();
        db.update("UPDATE orders SET payment_expires_at = ? WHERE order_id = ?", ShopTime.nowUtc().plusMinutes(1), id);

        var r = put(API + "/" + id + "/hold", Map.of(), ownerSession);

        assertEquals(200, r.getStatus(), r.getContentAsString());
        assertEquals("AWAITING_PAYMENT", body(r).path("orderStatus").asText());
        long minutes = Duration.between(ShopTime.nowUtc(), expiresAt(id)).toMinutes();
        assertTrue(minutes >= 19 && minutes <= 20, "Hạn giữ hàng mới: " + expiresAt(id));
    }

    @Test
    @DisplayName("IT-POS-13: Khách chuyển tiền sau khi đơn đã hủy: đơn vẫn hủy, chuyển sang chờ hoàn tiền, không trừ tồn")
    void itPos13() throws Exception {
        int id = create(sale("TRANSFER", 400_000, 0, variantA, 2), ownerSession).path("orderId").asInt();
        assertEquals(200, post(API + "/" + id + "/cancel", null, ownerSession).getStatus());

        var simulated = post(API + "/" + id + "/simulate-paid", null, ownerSession);
        orderService.onOnlinePaymentPaid(id);

        assertEquals("CANCELLED", body(simulated).path("orderStatus").asText());
        var order = db.queryForMap("SELECT * FROM orders WHERE order_id = ?", id);
        assertEquals("CANCELLED", order.get("order_status"));
        assertEquals("REFUND_PENDING", order.get("payment_status"));
        assertEquals(10, stock(variantA));
        assertEquals(10, availableA());
    }

    // ------------------------------------------------------------------ Lịch sử, tổng tiền, chi tiết

    @Test
    @DisplayName("IT-POS-14: Lịch sử chỉ có đơn đã thanh toán, lọc theo người bán / phương thức / từ khóa, có phân trang")
    void itPos14() throws Exception {
        JsonNode first = create(sale("CASH", 200_000, 0, variantA, 1), ownerSession);
        create(sale("CASH", 150_000, 0, variantB, 1), ownerSession);
        create(sale("CASH", 200_000, 0, variantA, 1), familySession);
        int transfer = create(sale("TRANSFER", 150_000, 0, variantB, 1), ownerSession).path("orderId").asInt();
        create(sale("TRANSFER", 200_000, 0, variantA, 1), ownerSession);
        post(API + "/" + transfer + "/simulate-paid", null, ownerSession);

        JsonNode all = body(get(API, ownerSession));
        JsonNode bySeller = body(get(API + "?sellerId=" + family.id(), ownerSession));
        JsonNode byMethod = body(get(API + "?paymentMethod=TRANSFER", ownerSession));
        JsonNode byNumber = body(get(API + "?q=" + first.path("orderNumber").asText(), ownerSession));
        JsonNode page = body(get(API + "?page=1&size=3", ownerSession));

        assertEquals(4, all.path("total").asInt());
        assertEquals(1, bySeller.path("total").asInt());
        assertEquals("Thanh Vien", bySeller.path("items").get(0).path("sellerName").asText());
        assertEquals(1, byMethod.path("total").asInt());
        assertEquals(transfer, byMethod.path("items").get(0).path("orderId").asInt());
        assertEquals(first.path("orderId").asInt(), byNumber.path("items").get(0).path("orderId").asInt());
        assertEquals(2, page.path("totalPages").asInt());
        assertEquals(1, page.path("items").size());
        error(get(API + "?fromDate=2026-12-10&toDate=2026-12-01", ownerSession), 400, "INVALID_SALE",
                "Từ ngày không được sau đến ngày.");
    }

    @Test
    @DisplayName("IT-POS-15: Tổng tiền mặt / chuyển khoản: chủ cửa hàng thấy cả cửa hàng, thành viên chỉ thấy đơn của mình")
    void itPos15() throws Exception {
        create(sale("CASH", 400_000, 20_000, variantA, 2), ownerSession);
        create(sale("CASH", 150_000, 0, variantB, 1), familySession);
        int transfer = create(sale("TRANSFER", 200_000, 0, variantA, 1), ownerSession).path("orderId").asInt();
        post(API + "/" + transfer + "/simulate-paid", null, ownerSession);
        create(sale("TRANSFER", 150_000, 0, variantB, 1), ownerSession);

        JsonNode shop = body(get(API + "/payment-summary", ownerSession));
        JsonNode mine = body(get(API + "/payment-summary", familySession));

        assertEquals(money(530_000), money(shop.path("cash")));
        assertEquals(2, shop.path("cashOrders").asInt());
        assertEquals(money(200_000), money(shop.path("transfer")));
        assertEquals(1, shop.path("transferOrders").asInt());
        assertEquals(money(150_000), money(mine.path("cash")));
        assertEquals(1, mine.path("cashOrders").asInt());
        assertEquals(0, mine.path("transferOrders").asInt());
    }

    @Test
    @DisplayName("IT-POS-16: Xem chi tiết hóa đơn: ảnh đúng màu đã bán, danh sách người bán; hóa đơn không có thì 404")
    void itPos16() throws Exception {
        String black = CLOUD + "products/ao-den.png";
        String white = CLOUD + "products/ao-trang.png";
        productImage(productA, white);
        insert("INSERT INTO media (owner_type, owner_id, url, is_primary) VALUES ('PRODUCT', ?, ?, 0)", productA, black);
        db.update("UPDATE product SET description = ? WHERE product_id = ?",
                "{\"imageColors\":{\"" + black + "\":\"Đen\",\"" + white + "\":\"Trắng\"}}", productA);
        int id = create(sale("CASH", 200_000, 0, variantA, 1), ownerSession).path("orderId").asInt();

        JsonNode detail = body(get(API + "/" + id, ownerSession));
        JsonNode sellers = body(get(API + "/sellers", ownerSession));

        JsonNode line = detail.path("items").get(0);
        assertEquals("Áo thun basic", line.path("productName").asText());
        assertEquals("Đen", line.path("color").asText());
        assertEquals(black, line.path("imageUrl").asText());
        assertEquals(money(200_000), money(line.path("totalPrice")));
        assertEquals(1, sellers.size());
        assertEquals("Chu Cua Hang", sellers.get(0).path("name").asText());
        error(get(API + "/999999", ownerSession), 404, "NOT_FOUND", "Không tìm thấy thông tin hóa đơn.");
    }

    // ------------------------------------------------------------------ Phân quyền, job tự động

    @Test
    @DisplayName("IT-POS-17: Nhân viên kho, khách bị 403; chưa đăng nhập bị 401; không sửa được giỏ của người bán khác")
    void itPos17() throws Exception {
        var staff = login(account("STAFF", "Nhan Vien Kho", "staff@thors.test"));
        var customer = login(account("CUSTOMER", "Khach Hang", "khach@thors.test"));
        String forbidden = "Yêu cầu không hợp lệ hoặc không có quyền truy cập.";
        assertEquals(200, hold("tab-00000001", ownerSession, variantA, 2).getStatus());

        error(post(API, sale("CASH", 200_000, 0, variantA, 1), staff), 403, "FORBIDDEN", forbidden);
        error(get(API, customer), 403, "FORBIDDEN", forbidden);
        error(get(API, null), 401, "UNAUTHENTICATED", "Vui lòng đăng nhập.");
        error(hold("tab-00000001", familySession, variantA, 5), 403, "FORBIDDEN", BAD_DATA);
        assertEquals(1, orderCount());
        assertEquals(2, count("SELECT reserved_quantity FROM order_item WHERE detail_id = ?", variantA));
        assertEquals(10, stock(variantA));
    }

    @Test
    @DisplayName("IT-POS-18: Job mỗi phút: hủy đơn chuyển khoản quá hạn và xóa giỏ bỏ quên trên 20 phút, trả hàng về")
    void itPos18() throws Exception {
        int transfer = create(sale("TRANSFER", 400_000, 0, variantA, 2), ownerSession).path("orderId").asInt();
        int active = create(sale("TRANSFER", 150_000, 0, variantB, 1), ownerSession).path("orderId").asInt();
        assertEquals(200, hold("tab-00000001", ownerSession, variantA, 3).getStatus());
        assertEquals(200, hold("tab-00000002", ownerSession, variantB, 2).getStatus());
        db.update("UPDATE orders SET payment_expires_at = ? WHERE order_id = ?", ShopTime.nowUtc().minusMinutes(1),
                transfer);
        db.update("UPDATE orders SET order_date = ? WHERE request_key = 'pos-draft:tab-00000001'",
                ShopTime.nowUtc().minusMinutes(21));
        assertEquals(5, availableA());

        scheduler.releaseIdleHolds();

        var expired = db.queryForMap("SELECT * FROM orders WHERE order_id = ?", transfer);
        assertEquals("CANCELLED", expired.get("order_status"));
        assertEquals("Hết thời gian chờ chuyển khoản", expired.get("cancel_reason"));
        assertEquals("AWAITING_PAYMENT", string("SELECT order_status FROM orders WHERE order_id = ?", active));
        assertEquals(0, count("SELECT COUNT(*) FROM orders WHERE request_key = 'pos-draft:tab-00000001'"));
        assertEquals(1, count("SELECT COUNT(*) FROM orders WHERE request_key = 'pos-draft:tab-00000002'"));
        assertEquals(10, availableA());
        assertFalse(notificationTitles(owner.id()).contains("Cần hoàn tiền cho khách"));
    }
}
