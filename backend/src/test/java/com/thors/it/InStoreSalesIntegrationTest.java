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
 * Integration test Bán tại quầy (Report-5.2, tab InStoreSalesv2): gọi API /api/sales/in-store qua MockMvc với phiên
 * đăng nhập thật → InStoreSalesController → InStoreSalesService / InStoreSaleCompleter → PricingService (Khuyến mãi),
 * WarehouseStore (Kho: tồn, hàng lỗi, thẻ kho), OrderService (luồng đã thanh toán) → DB (H2 chế độ MySQL). PayOS tắt
 * (thors.payos.enabled=false) nên "giả lập đã chuyển khoản" đi theo luồng ghi thanh toán MANUAL. Mỗi test là một test
 * case của sheet (cùng ID).
 */
@DisplayName("Integration test - Bán tại quầy")
class InStoreSalesIntegrationTest extends IntegrationTestBase {
    static final String API = "/api/sales/in-store";
    static final String BAD_DATA = "Dữ liệu hóa đơn không hợp lệ. Vui lòng tải lại trang.";
    static final String FORBIDDEN = "Yêu cầu không hợp lệ hoặc không có quyền truy cập.";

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

    // Tạo hóa đơn, trả order_id
    int createId(Map<String, Object> body, MockHttpSession s) throws Exception {
        return create(body, s).path("orderId").asInt();
    }

    // Giữ hàng cho giỏ của một tab
    MockHttpServletResponse hold(String draftKey, MockHttpSession s, int... detailAndQuantity) throws Exception {
        return put(API + "/drafts/" + draftKey, Map.of("items", items(detailAndQuantity)), s);
    }

    // Bấm "Tiếp tục giữ": giữ theo số còn bán được (fit = true)
    MockHttpServletResponse renew(String draftKey, MockHttpSession s, int... detailAndQuantity) throws Exception {
        return put(API + "/drafts/" + draftKey, Map.of("items", items(detailAndQuantity), "fit", true), s);
    }

    MockHttpServletResponse release(String draftKey, MockHttpSession s) throws Exception {
        return send(MockMvcRequestBuilders.delete(API + "/drafts/" + draftKey), s);
    }

    // Số lượng đang giữ trong hóa đơn chờ của một tab
    int heldInTab(String draftKey) {
        return count("SELECT COALESCE(SUM(oi.reserved_quantity), 0) FROM order_item oi JOIN orders o"
                + " ON o.order_id = oi.order_id WHERE o.request_key = ?", "pos-draft:" + draftKey);
    }

    int draftCount(String draftKey) {
        return count("SELECT COUNT(*) FROM orders WHERE request_key = ?", "pos-draft:" + draftKey);
    }

    // Đẩy lần thao tác cuối của hóa đơn chờ về quá khứ (giả lập để quên giỏ)
    void idle(String draftKey, int minutes) {
        db.update("UPDATE orders SET order_date = ? WHERE request_key = ?", ShopTime.nowUtc().minusMinutes(minutes),
                "pos-draft:" + draftKey);
    }

    // Số còn bán được của biến thể A theo API giá tại quầy
    int availableA() throws Exception {
        return body(get(API + "/prices/" + productA, ownerSession)).path(String.valueOf(variantA)).path("available").asInt();
    }

    int orderCount() {
        return count("SELECT COUNT(*) FROM orders");
    }

    // Dòng thanh toán PENDING mà link payOS tạo ra cho đơn chuyển khoản (PayOS tắt trong test nên ghi thẳng); trả payment_id
    int pendingPayment(int orderId, String transactionRef, long amount) {
        return insert("INSERT INTO payment (order_id, provider, transaction_ref, payment_status, amount)"
                + " VALUES (?, 'PAYOS', ?, 'PENDING', ?)", orderId, transactionRef, amount);
    }

    LocalDateTime expiresAt(int orderId) {
        return db.queryForObject("SELECT payment_expires_at FROM orders WHERE order_id = ?", LocalDateTime.class, orderId);
    }

    // Chủ cửa hàng tạo khuyến mãi giảm 20% cho sản phẩm A qua API Khuyến mãi (bắt đầu 1 phút trước); trả promotion_id
    int discountOnA() throws Exception {
        LocalDateTime now = ShopTime.now().withNano(0);
        var r = post("/api/promotions", Map.of("type", "PRODUCT_DISCOUNT", "name", "Giảm 20%", "discountType", "PERCENT",
                "discountValue", 20, "startDate", now.minusMinutes(1).toString(), "endDate", now.plusDays(1).toString(),
                "productIds", List.of(productA)), ownerSession);
        assertEquals(201, r.getStatus(), r.getContentAsString());
        return count("SELECT MAX(promotion_id) FROM promotion");
    }

    // Lịch sử: 1 đơn tiền mặt của chủ (A), 1 đơn tiền mặt của thành viên (B), 1 đơn chuyển khoản đã trả của chủ (B),
    // 1 đơn chuyển khoản còn chờ (A), 1 đơn chuyển khoản đã hủy (A); trả [đơn tiền mặt chủ, đơn chuyển khoản đã trả]
    int[] history() throws Exception {
        int cash = createId(sale("CASH", 200_000, 0, variantA, 1), ownerSession);
        createId(sale("CASH", 150_000, 0, variantB, 1), familySession);
        int paid = createId(sale("TRANSFER", 150_000, 0, variantB, 1), ownerSession);
        assertEquals(200, post(API + "/" + paid + "/simulate-paid", null, ownerSession).getStatus());
        createId(sale("TRANSFER", 200_000, 0, variantA, 1), ownerSession);
        int cancelled = createId(sale("TRANSFER", 200_000, 0, variantA, 1), ownerSession);
        assertEquals(200, post(API + "/" + cancelled + "/cancel", null, ownerSession).getStatus());
        return new int[] {cash, paid};
    }

    // id các hóa đơn trong một trang lịch sử
    static List<Integer> orderIds(JsonNode page) {
        List<Integer> ids = new java.util.ArrayList<>();
        page.path("items").forEach(i -> ids.add(i.path("orderId").asInt()));
        return ids;
    }

    static BigDecimal money(JsonNode n) {
        return n.decimalValue().stripTrailingZeros();
    }

    static BigDecimal money(long v) {
        return BigDecimal.valueOf(v).stripTrailingZeros();
    }

    // ------------------------------------------------------------------ Function: Create a sale

    @Test
    @DisplayName("IT-POS-01: Bán tiền mặt: đơn hoàn tất, trừ tồn, ghi thanh toán và dòng thẻ kho")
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
        // Dòng thẻ kho do module Kho ghi: gắn với dòng hàng của hóa đơn, lý do có số hóa đơn, người bán là người xuất
        var card = db.queryForMap("SELECT * FROM stock_adjustment WHERE detail_id = ?", variantA);
        assertEquals(-2, ((Number) card.get("quantity_change")).intValue());
        assertEquals("ORDER_OUT", card.get("movement_type"));
        assertEquals(count("SELECT order_item_id FROM order_item WHERE order_id = ? AND detail_id = ?", id, variantA),
                ((Number) card.get("order_item_id")).intValue());
        assertEquals("Bán tại cửa hàng " + sale.path("orderNumber").asText(), card.get("reason"));
        assertEquals(owner.id(), ((Number) card.get("adjusted_by")).intValue());
    }

    @Test
    @DisplayName("IT-POS-02: Sản phẩm đang có khuyến mãi (tạo qua API Khuyến mãi): dòng hàng lưu giá sau giảm, giá gốc, mã khuyến mãi")
    void itPos02() throws Exception {
        int promotion = discountOnA();

        JsonNode sale = create(sale("CASH", 320_000, 0, variantA, 2), ownerSession);

        JsonNode line = sale.path("items").get(0);
        assertEquals(money(160_000), money(line.path("unitPrice")));
        assertEquals(money(200_000), money(line.path("originalPrice")));
        assertEquals(money(320_000), money(sale.path("totalAmount")));
        assertEquals(promotion, count("SELECT promotion_id FROM order_item WHERE order_id = ?",
                sale.path("orderId").asInt()));
    }

    @Test
    @DisplayName("IT-POS-03: Giá vừa đổi do khuyến mãi mới (tổng tiền giao diện khác server): 409, không tạo đơn")
    void itPos03() throws Exception {
        assertEquals(money(200_000), money(body(get(API + "/prices/" + productA, ownerSession))
                .path(String.valueOf(variantA)).path("price")));
        discountOnA();

        var r = post(API, sale("CASH", 200_000, 0, variantA, 1), ownerSession);

        error(r, 409, "PRICE_CHANGED",
                "Giá sản phẩm vừa thay đổi do khuyến mãi. Đã cập nhật lại giá, vui lòng kiểm tra và thanh toán lại.");
        assertEquals(0, orderCount());
        assertEquals(10, stock(variantA));
        assertEquals(money(160_000), money(body(get(API + "/prices/" + productA, ownerSession))
                .path(String.valueOf(variantA)).path("price")));
    }

    @Test
    @DisplayName("IT-POS-04: Bán quá số còn bán được (tồn trừ hàng lỗi và hàng tab khác đang giữ): 400")
    void itPos04() throws Exception {
        db.update("INSERT INTO product_unit (detail_id, seq, serial_code, status, defect_status)"
                + " VALUES (?, 1, 'SN-A-1', 'IN_STOCK', 'OPEN')", variantA);
        assertEquals(200, hold("tab-family-1", familySession, variantA, 3).getStatus());
        assertEquals(6, availableA());

        var r = post(API, sale("CASH", 1_400_000, 0, variantA, 7), ownerSession);

        error(r, 400, "INVALID_SALE", "Áo thun basic · Đen · M chỉ có 6 sản phẩm có thể bán.");
        assertEquals(1, orderCount());
        assertEquals(10, stock(variantA));
    }

    @Test
    @DisplayName("IT-POS-05: Một dòng của hóa đơn nhiều dòng không đủ hàng: cả hóa đơn bị từ chối, không trừ kho dòng nào")
    void itPos05() throws Exception {
        var r = post(API, sale("CASH", 2_050_000, 0, variantA, 2, variantB, 11), ownerSession);

        error(r, 400, "INVALID_SALE", "Áo sơ mi · Trắng · L chỉ có 10 sản phẩm có thể bán.");
        assertEquals(0, orderCount());
        assertEquals(10, stock(variantA));
        assertEquals(10, stock(variantB));
        assertEquals(0, count("SELECT COUNT(*) FROM stock_adjustment"));
        assertEquals(0, count("SELECT COUNT(*) FROM payment"));
    }

    @Test
    @DisplayName("IT-POS-06: Biến thể đã ngừng bán: 400, không tạo đơn")
    void itPos06() throws Exception {
        db.update("UPDATE product_detail SET status = 'INACTIVE' WHERE detail_id = ?", variantA);

        var r = post(API, sale("CASH", 200_000, 0, variantA, 1), ownerSession);

        error(r, 400, "INVALID_SALE", "Áo thun basic · Đen · M hiện không bán được, vui lòng xóa khỏi hóa đơn.");
        assertEquals(0, orderCount());
        assertEquals(10, stock(variantA));
    }

    @Test
    @DisplayName("IT-POS-07: Thành viên gia đình giảm giá quá 10%: 400, không tạo đơn")
    void itPos07() throws Exception {
        var r = post(API, sale("CASH", 400_000, 40_001, variantA, 2), familySession);

        error(r, 400, "INVALID_SALE", "Thành viên gia đình chỉ được giảm tối đa 10% tổng tiền hàng.");
        assertEquals(0, orderCount());
        assertEquals(10, stock(variantA));
    }

    @Test
    @DisplayName("IT-POS-08: Thành viên gia đình giảm đúng 10%: bán được, ghi đúng người bán và tiền giảm")
    void itPos08() throws Exception {
        JsonNode sale = create(sale("CASH", 400_000, 40_000, variantA, 2), familySession);

        assertEquals("COMPLETED", sale.path("orderStatus").asText());
        assertEquals(money(40_000), money(sale.path("discountAmount")));
        assertEquals(money(360_000), money(sale.path("totalAmount")));
        assertEquals("Thanh Vien", sale.path("sellerName").asText());
        assertEquals(family.id(), count("SELECT user_id FROM orders WHERE order_id = ?", sale.path("orderId").asInt()));
        assertEquals(8, stock(variantA));
    }

    @Test
    @DisplayName("IT-POS-09: Chủ cửa hàng giảm giá vượt tổng tiền hàng: 400, không tạo đơn")
    void itPos09() throws Exception {
        var r = post(API, sale("CASH", 200_000, 200_001, variantA, 1), ownerSession);

        error(r, 400, "INVALID_SALE", "Giảm giá không được vượt tổng tiền hàng.");
        assertEquals(0, orderCount());
    }

    @Test
    @DisplayName("IT-POS-10: Bấm thanh toán lặp lại cùng requestId: trả lại đơn cũ, chỉ 1 đơn, trừ kho 1 lần")
    void itPos10() throws Exception {
        var body = sale("CASH", 400_000, 0, variantA, 2);
        JsonNode first = create(body, ownerSession);

        JsonNode again = create(body, ownerSession);

        assertEquals(first.path("orderId").asInt(), again.path("orderId").asInt());
        assertEquals(1, orderCount());
        assertEquals(8, stock(variantA));
        assertEquals(1, count("SELECT COUNT(*) FROM stock_adjustment"));
    }

    @Test
    @DisplayName("IT-POS-11: Cùng requestId nhưng khác nội dung: 409, không tạo đơn mới")
    void itPos11() throws Exception {
        var body = sale("CASH", 400_000, 0, variantA, 2);
        JsonNode first = create(body, ownerSession);
        var changed = new HashMap<>(body);
        changed.put("items", items(variantA, 3));
        changed.put("expectedSubtotal", 600_000);

        var r = post(API, changed, ownerSession);

        error(r, 409, "SALE_ALREADY_CREATED", "Hóa đơn " + first.path("orderNumber").asText()
                + " đã được tạo từ lần bấm trước. Vui lòng kiểm tra lịch sử bán hàng.");
        assertEquals(1, orderCount());
        assertEquals(8, stock(variantA));
    }

    // ------------------------------------------------------------------ Function: Hold goods for a sale tab

    @Test
    @DisplayName("IT-POS-12: Giữ hàng cho tab: tạo hóa đơn chờ, giảm số còn bán được, chưa trừ tồn, hạn giữ 20 phút")
    void itPos12() throws Exception {
        var r = hold("tab-00000001", ownerSession, variantA, 3);

        assertEquals(200, r.getStatus(), r.getContentAsString());
        JsonNode held = body(r);
        assertTrue(held.path("orderNumber").asText().startsWith("POS-"));
        assertEquals(3, held.path("lines").get(0).path("quantity").asInt());
        assertEquals(1200, held.path("holdSeconds").asInt());
        assertEquals(3, heldInTab("tab-00000001"));
        assertEquals(7, availableA());
        assertEquals(10, stock(variantA));
    }

    @Test
    @DisplayName("IT-POS-13: Bỏ giỏ của tab: xóa hóa đơn chờ, trả hàng về số còn bán được")
    void itPos13() throws Exception {
        assertEquals(200, hold("tab-00000001", ownerSession, variantA, 3).getStatus());

        var r = release("tab-00000001", ownerSession);

        assertEquals(204, r.getStatus(), r.getContentAsString());
        assertEquals(0, orderCount());
        assertEquals(10, availableA());
    }

    @Test
    @DisplayName("IT-POS-14: Thanh toán từ tab đang giữ hàng: dùng được phần mình giữ, hóa đơn chờ thành hóa đơn bán")
    void itPos14() throws Exception {
        assertEquals(200, hold("tab-00000001", ownerSession, variantA, 10).getStatus());
        var body = sale("CASH", 2_000_000, 0, variantA, 10);
        body.put("draftKey", "tab-00000001");

        JsonNode sale = create(body, ownerSession);

        assertEquals("COMPLETED", sale.path("orderStatus").asText());
        assertEquals(1, orderCount());
        assertEquals(0, draftCount("tab-00000001"));
        assertEquals(0, stock(variantA));
    }

    @Test
    @DisplayName("IT-POS-15: Giữ thêm quá số còn bán được: 400, giỏ giữ nguyên số cũ")
    void itPos15() throws Exception {
        assertEquals(200, hold("tab-00000001", ownerSession, variantA, 2).getStatus());
        assertEquals(200, hold("tab-family-1", familySession, variantA, 8).getStatus());

        var r = hold("tab-00000001", ownerSession, variantA, 3);

        error(r, 400, "INVALID_SALE", "Áo thun basic · Đen · M chỉ có 2 sản phẩm có thể bán.");
        assertEquals(2, heldInTab("tab-00000001"));
        assertEquals(8, heldInTab("tab-family-1"));
    }

    @Test
    @DisplayName("IT-POS-16: Tiếp tục giữ sau khi giỏ đã bị trả hàng: dòng thiếu giảm về số còn lại, dòng ngừng bán bị bỏ, hạn giữ tính lại")
    void itPos16() throws Exception {
        assertEquals(200, hold("tab-00000001", ownerSession, variantA, 3, variantB, 2).getStatus());
        idle("tab-00000001", 21);
        scheduler.releaseIdleHolds();
        assertEquals(0, orderCount());
        assertEquals(200, hold("tab-family-1", familySession, variantA, 8).getStatus());
        db.update("UPDATE product_detail SET status = 'INACTIVE' WHERE detail_id = ?", variantB);
        LocalDateTime before = ShopTime.nowUtc().minusSeconds(1);

        var r = renew("tab-00000001", ownerSession, variantA, 3, variantB, 2);

        assertEquals(200, r.getStatus(), r.getContentAsString());
        JsonNode held = body(r);
        assertEquals(1200, held.path("holdSeconds").asInt());
        assertEquals(1, held.path("lines").size());
        JsonNode line = held.path("lines").get(0);
        assertEquals(variantA, line.path("detailId").asInt());
        assertEquals(2, line.path("quantity").asInt());
        assertEquals(2, line.path("max").asInt());
        assertEquals(2, heldInTab("tab-00000001"));
        assertEquals(0, count("SELECT COUNT(*) FROM order_item WHERE detail_id = ?", variantB));
        LocalDateTime touched = db.queryForObject(
                "SELECT order_date FROM orders WHERE request_key = 'pos-draft:tab-00000001'", LocalDateTime.class);
        assertFalse(touched.isBefore(before), "Hạn giữ phải tính lại từ lúc bấm: " + touched);
        assertEquals(0, availableA());
    }

    @Test
    @DisplayName("IT-POS-17: Tiếp tục giữ khi mọi dòng đã ngừng bán: xóa hóa đơn chờ, không báo lỗi")
    void itPos17() throws Exception {
        assertEquals(200, hold("tab-00000001", ownerSession, variantA, 2).getStatus());
        db.update("UPDATE product_detail SET status = 'INACTIVE' WHERE detail_id = ?", variantA);

        var r = renew("tab-00000001", ownerSession, variantA, 2);

        assertEquals(200, r.getStatus(), r.getContentAsString());
        JsonNode held = body(r);
        assertTrue(held.path("orderNumber").isNull());
        assertEquals(0, held.path("lines").size());
        assertEquals(0, held.path("holdSeconds").asInt());
        assertEquals(0, draftCount("tab-00000001"));
    }

    @Test
    @DisplayName("IT-POS-18: Hàng đang giữ ở quầy không cho khách online thêm vào giỏ quá số còn lại")
    void itPos18() throws Exception {
        var customer = login(account("CUSTOMER", "Nguyen Van An", "an@thors.test"));
        assertEquals(200, hold("tab-00000001", ownerSession, variantA, 8).getStatus());

        var tooMany = post("/api/cart/items", Map.of("detailId", variantA, "quantity", 3), customer);
        var ok = post("/api/cart/items", Map.of("detailId", variantA, "quantity", 2), customer);

        assertEquals(400, tooMany.getStatus(), tooMany.getContentAsString());
        assertEquals("Chỉ còn 2 sản phẩm trong kho.", body(tooMany).path("message").asText());
        assertEquals(201, ok.getStatus(), ok.getContentAsString());
        assertEquals(2, count("SELECT quantity FROM cart_item WHERE detail_id = ?", variantA));
    }

    @Test
    @DisplayName("IT-POS-19: Bỏ giỏ ở quầy thì khách online thêm được phần hàng vừa được trả")
    void itPos19() throws Exception {
        var customer = login(account("CUSTOMER", "Nguyen Van An", "an@thors.test"));
        assertEquals(200, hold("tab-00000001", ownerSession, variantA, 8).getStatus());
        assertEquals(204, release("tab-00000001", ownerSession).getStatus());

        var r = post("/api/cart/items", Map.of("detailId", variantA, "quantity", 7), customer);

        assertEquals(201, r.getStatus(), r.getContentAsString());
        assertEquals(7, count("SELECT quantity FROM cart_item WHERE detail_id = ?", variantA));
        assertEquals(10, stock(variantA));
    }

    @Test
    @DisplayName("IT-POS-20: Không sửa được giỏ (tab) của người bán khác: 403, giỏ giữ nguyên")
    void itPos20() throws Exception {
        assertEquals(200, hold("tab-00000001", ownerSession, variantA, 2).getStatus());

        var r = hold("tab-00000001", familySession, variantA, 5);

        error(r, 403, "FORBIDDEN", BAD_DATA);
        assertEquals(2, heldInTab("tab-00000001"));
        assertEquals(owner.id(), count("SELECT user_id FROM orders WHERE request_key = 'pos-draft:tab-00000001'"));
    }

    // ------------------------------------------------------------------ Function: Bank transfer payment

    @Test
    @DisplayName("IT-POS-21: Chọn chuyển khoản: đơn chờ thanh toán, giữ hàng 20 phút, chưa trừ tồn")
    void itPos21() throws Exception {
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
    @DisplayName("IT-POS-22: Giả lập khách đã chuyển khoản: đơn hoàn tất, ghi thanh toán MANUAL, trừ tồn, ghi thẻ kho")
    void itPos22() throws Exception {
        int id = createId(sale("TRANSFER", 400_000, 0, variantA, 2), ownerSession);

        var r = post(API + "/" + id + "/simulate-paid", null, ownerSession);

        assertEquals(200, r.getStatus(), r.getContentAsString());
        JsonNode sale = body(r);
        assertEquals("COMPLETED", sale.path("orderStatus").asText());
        assertEquals("PAID", sale.path("paymentStatus").asText());
        assertEquals(8, stock(variantA));
        assertEquals(8, availableA());
        assertEquals(1, count("SELECT COUNT(*) FROM payment WHERE order_id = ? AND provider = 'MANUAL'"
                + " AND payment_status = 'SUCCESS' AND amount = 400000", id));
        assertEquals(-2, count("SELECT quantity_change FROM stock_adjustment WHERE detail_id = ?"
                + " AND movement_type = 'ORDER_OUT'", variantA));
    }

    @Test
    @DisplayName("IT-POS-23: Hủy đơn chờ chuyển khoản: đơn bị hủy, hàng giữ được trả lại")
    void itPos23() throws Exception {
        int id = createId(sale("TRANSFER", 400_000, 0, variantA, 2), ownerSession);
        int payment = pendingPayment(id, "900000023", 400_000);

        var r = post(API + "/" + id + "/cancel", null, ownerSession);

        assertEquals(200, r.getStatus(), r.getContentAsString());
        assertEquals("CANCELLED", body(r).path("orderStatus").asText());
        assertEquals("Người bán hủy hóa đơn", string("SELECT cancel_reason FROM orders WHERE order_id = ?", id));
        assertEquals("FAILED", string("SELECT payment_status FROM payment WHERE payment_id = ?", payment));
        assertEquals("Người bán hủy hóa đơn", string("SELECT failure_reason FROM payment WHERE payment_id = ?", payment));
        assertEquals(0, count("SELECT reserved_quantity FROM order_item WHERE order_id = ?", id));
        assertEquals(10, availableA());
        assertEquals(10, stock(variantA));
    }

    @Test
    @DisplayName("IT-POS-24: Hủy đơn chờ chuyển khoản và giữ lại hàng vào tab: hàng chuyển sang hóa đơn chờ của tab")
    void itPos24() throws Exception {
        int id = createId(sale("TRANSFER", 400_000, 0, variantA, 2), ownerSession);

        var r = post(API + "/" + id + "/cancel", Map.of("draftKey", "tab-00000002"), ownerSession);

        assertEquals(200, r.getStatus(), r.getContentAsString());
        assertEquals("CANCELLED", body(r).path("orderStatus").asText());
        assertEquals(0, count("SELECT reserved_quantity FROM order_item WHERE order_id = ?", id));
        assertEquals(2, heldInTab("tab-00000002"));
        assertEquals(8, availableA());
        assertEquals(10, stock(variantA));
    }

    @Test
    @DisplayName("IT-POS-25: Tiếp tục giữ đơn chờ chuyển khoản: hạn giữ hàng gia hạn thêm 20 phút")
    void itPos25() throws Exception {
        int id = createId(sale("TRANSFER", 400_000, 0, variantA, 2), ownerSession);
        db.update("UPDATE orders SET payment_expires_at = ? WHERE order_id = ?", ShopTime.nowUtc().plusMinutes(1), id);

        var r = put(API + "/" + id + "/hold", Map.of(), ownerSession);

        assertEquals(200, r.getStatus(), r.getContentAsString());
        assertEquals("AWAITING_PAYMENT", body(r).path("orderStatus").asText());
        long minutes = Duration.between(ShopTime.nowUtc(), expiresAt(id)).toMinutes();
        assertTrue(minutes >= 19 && minutes <= 20, "Hạn giữ hàng mới: " + expiresAt(id));
        assertEquals(8, availableA());
    }

    @Test
    @DisplayName("IT-POS-26: Khách chuyển tiền sau khi đơn đã hủy: đơn vẫn hủy, chuyển sang chờ hoàn tiền, không trừ tồn")
    void itPos26() throws Exception {
        int id = createId(sale("TRANSFER", 400_000, 0, variantA, 2), ownerSession);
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

    // ------------------------------------------------------------------ Function: Automatic jobs

    @Test
    @DisplayName("IT-POS-27: Job mỗi phút hủy đơn chuyển khoản quá hạn giữ hàng, đơn chưa quá hạn giữ nguyên")
    void itPos27() throws Exception {
        int expired = createId(sale("TRANSFER", 400_000, 0, variantA, 2), ownerSession);
        int active = createId(sale("TRANSFER", 150_000, 0, variantB, 1), ownerSession);
        db.update("UPDATE orders SET payment_expires_at = ? WHERE order_id = ?", ShopTime.nowUtc().minusMinutes(1),
                expired);
        int payment = pendingPayment(expired, "900000027", 400_000);

        scheduler.releaseIdleHolds();

        var order = db.queryForMap("SELECT * FROM orders WHERE order_id = ?", expired);
        assertEquals("CANCELLED", order.get("order_status"));
        assertEquals("Hết thời gian chờ chuyển khoản", order.get("cancel_reason"));
        assertEquals("FAILED", string("SELECT payment_status FROM payment WHERE payment_id = ?", payment));
        assertEquals("Hết thời gian chờ chuyển khoản", string("SELECT failure_reason FROM payment WHERE payment_id = ?", payment));
        // Trang bán hàng mở lại hóa đơn sau khi hết hạn: chi tiết đơn là CANCELLED
        var detail = get(API + "/" + expired, ownerSession);
        assertEquals(200, detail.getStatus(), detail.getContentAsString());
        assertEquals("CANCELLED", body(detail).path("orderStatus").asText());
        assertEquals("AWAITING_PAYMENT", string("SELECT order_status FROM orders WHERE order_id = ?", active));
        assertEquals(10, availableA());
        assertFalse(notificationTitles(owner.id()).contains("Cần hoàn tiền cho khách"));
    }

    @Test
    @DisplayName("IT-POS-28: Job mỗi phút xóa giỏ bỏ quên trên 20 phút và trả hàng, giỏ mới thao tác giữ nguyên")
    void itPos28() throws Exception {
        assertEquals(200, hold("tab-00000001", ownerSession, variantA, 3).getStatus());
        assertEquals(200, hold("tab-00000002", ownerSession, variantB, 2).getStatus());
        idle("tab-00000001", 21);
        assertEquals(7, availableA());

        scheduler.releaseIdleHolds();

        assertEquals(0, draftCount("tab-00000001"));
        assertEquals(1, draftCount("tab-00000002"));
        assertEquals(2, heldInTab("tab-00000002"));
        assertEquals(10, availableA());
    }

    // ------------------------------------------------------------------ Function: Sales history and takings

    @Test
    @DisplayName("IT-POS-29: Lịch sử chỉ có hóa đơn đã thanh toán (không có đơn chờ chuyển khoản, đơn hủy)")
    void itPos29() throws Exception {
        history();

        JsonNode all = body(get(API, ownerSession));

        assertEquals(3, all.path("total").asInt());
        for (int id : orderIds(all)) {
            assertEquals("COMPLETED", string("SELECT order_status FROM orders WHERE order_id = ?", id));
        }
    }

    @Test
    @DisplayName("IT-POS-30: Lọc lịch sử theo người bán")
    void itPos30() throws Exception {
        history();

        JsonNode page = body(get(API + "?sellerId=" + family.id(), ownerSession));

        assertEquals(1, page.path("total").asInt());
        assertEquals("Thanh Vien", page.path("items").get(0).path("sellerName").asText());
    }

    @Test
    @DisplayName("IT-POS-31: Lọc lịch sử theo phương thức thanh toán chuyển khoản")
    void itPos31() throws Exception {
        int paid = history()[1];

        JsonNode page = body(get(API + "?paymentMethod=TRANSFER", ownerSession));

        assertEquals(1, page.path("total").asInt());
        assertEquals(List.of(paid), orderIds(page));
    }

    @Test
    @DisplayName("IT-POS-32: Tìm hóa đơn trong lịch sử theo mã hóa đơn")
    void itPos32() throws Exception {
        int cash = history()[0];
        String number = string("SELECT order_number FROM orders WHERE order_id = ?", cash);

        JsonNode page = body(get(API + "?q=" + number, ownerSession));

        assertEquals(1, page.path("total").asInt());
        assertEquals(List.of(cash), orderIds(page));
    }

    @Test
    @DisplayName("IT-POS-33: Phân trang lịch sử")
    void itPos33() throws Exception {
        history();

        JsonNode page = body(get(API + "?page=1&size=2", ownerSession));

        assertEquals(3, page.path("total").asInt());
        assertEquals(2, page.path("totalPages").asInt());
        assertEquals(1, page.path("items").size());
    }

    @Test
    @DisplayName("IT-POS-34: Lọc lịch sử với từ ngày sau đến ngày: 400")
    void itPos34() throws Exception {
        error(get(API + "?fromDate=2026-12-10&toDate=2026-12-01", ownerSession), 400, "INVALID_SALE",
                "Từ ngày không được sau đến ngày.");
    }

    @Test
    @DisplayName("IT-POS-35: Tổng tiền mặt / chuyển khoản hôm nay của cả cửa hàng (chủ cửa hàng xem)")
    void itPos35() throws Exception {
        createId(sale("CASH", 400_000, 20_000, variantA, 2), ownerSession);
        createId(sale("CASH", 150_000, 0, variantB, 1), familySession);
        int transfer = createId(sale("TRANSFER", 200_000, 0, variantA, 1), ownerSession);
        assertEquals(200, post(API + "/" + transfer + "/simulate-paid", null, ownerSession).getStatus());
        createId(sale("TRANSFER", 150_000, 0, variantB, 1), ownerSession);

        JsonNode shop = body(get(API + "/payment-summary", ownerSession));

        assertEquals(money(530_000), money(shop.path("cash")));
        assertEquals(2, shop.path("cashOrders").asInt());
        assertEquals(money(200_000), money(shop.path("transfer")));
        assertEquals(1, shop.path("transferOrders").asInt());
    }

    @Test
    @DisplayName("IT-POS-36: Thành viên gia đình chỉ thấy tổng tiền các đơn của mình")
    void itPos36() throws Exception {
        createId(sale("CASH", 400_000, 20_000, variantA, 2), ownerSession);
        createId(sale("CASH", 150_000, 0, variantB, 1), familySession);
        int transfer = createId(sale("TRANSFER", 200_000, 0, variantA, 1), ownerSession);
        assertEquals(200, post(API + "/" + transfer + "/simulate-paid", null, ownerSession).getStatus());

        JsonNode mine = body(get(API + "/payment-summary", familySession));

        assertEquals(money(150_000), money(mine.path("cash")));
        assertEquals(1, mine.path("cashOrders").asInt());
        assertEquals(money(0), money(mine.path("transfer")));
        assertEquals(0, mine.path("transferOrders").asInt());
    }

    @Test
    @DisplayName("IT-POS-37: Xem chi tiết hóa đơn: dòng hàng có ảnh đúng màu đã bán")
    void itPos37() throws Exception {
        String black = CLOUD + "products/ao-den.png";
        String white = CLOUD + "products/ao-trang.png";
        productImage(productA, white);
        insert("INSERT INTO media (owner_type, owner_id, url, is_primary) VALUES ('PRODUCT', ?, ?, 0)", productA, black);
        db.update("UPDATE product SET description = ? WHERE product_id = ?",
                "{\"imageColors\":{\"" + black + "\":\"Đen\",\"" + white + "\":\"Trắng\"}}", productA);
        int id = createId(sale("CASH", 200_000, 0, variantA, 1), ownerSession);

        JsonNode detail = body(get(API + "/" + id, ownerSession));

        assertEquals("COMPLETED", detail.path("orderStatus").asText());
        assertEquals("Chu Cua Hang", detail.path("sellerName").asText());
        JsonNode line = detail.path("items").get(0);
        assertEquals("Áo thun basic", line.path("productName").asText());
        assertEquals("Đen", line.path("color").asText());
        assertEquals("M", line.path("size").asText());
        assertEquals(black, line.path("imageUrl").asText());
        assertEquals(money(200_000), money(line.path("totalPrice")));
    }

    @Test
    @DisplayName("IT-POS-38: Danh sách người bán cho bộ lọc chỉ gồm người đã có hóa đơn hoàn tất")
    void itPos38() throws Exception {
        createId(sale("CASH", 200_000, 0, variantA, 1), ownerSession);
        createId(sale("TRANSFER", 150_000, 0, variantB, 1), familySession);

        JsonNode sellers = body(get(API + "/sellers", ownerSession));

        assertEquals(1, sellers.size());
        assertEquals(owner.id(), sellers.get(0).path("id").asInt());
        assertEquals("Chu Cua Hang", sellers.get(0).path("name").asText());
    }

    @Test
    @DisplayName("IT-POS-39: Xem hóa đơn không tồn tại: 404")
    void itPos39() throws Exception {
        error(get(API + "/999999", ownerSession), 404, "NOT_FOUND", "Không tìm thấy thông tin hóa đơn.");
    }

    // ------------------------------------------------------------------ Function: Access control

    @Test
    @DisplayName("IT-POS-40: Khách hàng không tạo được đơn bán tại quầy: 403, không tạo đơn")
    void itPos40() throws Exception {
        var customer = login(account("CUSTOMER", "Khach Hang", "khach@thors.test"));

        error(post(API, sale("CASH", 200_000, 0, variantA, 1), customer), 403, "FORBIDDEN", FORBIDDEN);
        assertEquals(0, orderCount());
        assertEquals(10, stock(variantA));
    }

    @Test
    @DisplayName("IT-POS-41: Khách hàng không xem được lịch sử bán tại quầy: 403")
    void itPos41() throws Exception {
        var customer = login(account("CUSTOMER", "Khach Hang", "khach@thors.test"));

        error(get(API, customer), 403, "FORBIDDEN", FORBIDDEN);
    }

    @Test
    @DisplayName("IT-POS-42: Chưa đăng nhập gọi API bán tại quầy: 401")
    void itPos42() throws Exception {
        error(get(API, null), 401, "UNAUTHENTICATED", "Vui lòng đăng nhập.");
        error(post(API, sale("CASH", 200_000, 0, variantA, 1), null), 401, "UNAUTHENTICATED", "Vui lòng đăng nhập.");
        assertEquals(0, orderCount());
    }

    // ------------------------------------------------------------------ Function: Draft reused at checkout, barcode list

    @Test
    @DisplayName("IT-POS-43: Đổi giỏ: chỉ dòng thay đổi được ghi lại, dòng giữ nguyên không bị xóa tạo lại")
    void itPos43() throws Exception {
        assertEquals(200, hold("tab-reuse-01", ownerSession, variantA, 1, variantB, 2).getStatus());
        String lineOf = "SELECT oi.order_item_id FROM order_item oi JOIN orders o ON o.order_id = oi.order_id"
                + " WHERE o.request_key = 'pos-draft:tab-reuse-01' AND oi.detail_id = ?";
        int lineA = count(lineOf, variantA);
        int lineB = count(lineOf, variantB);

        JsonNode r = body(hold("tab-reuse-01", ownerSession, variantA, 3, variantB, 2));

        assertEquals(lineA, count(lineOf, variantA));
        assertEquals(lineB, count(lineOf, variantB));
        assertEquals(3, count("SELECT reserved_quantity FROM order_item WHERE order_item_id = ?", lineA));
        assertEquals(3, count("SELECT quantity FROM order_item WHERE order_item_id = ?", lineA));
        assertEquals(1, count("SELECT COUNT(*) FROM orders WHERE request_key = 'pos-draft:tab-reuse-01' AND total_amount = 900000"));
        assertEquals(2, r.path("lines").size());

        // Bỏ dòng B: chỉ dòng B bị xóa, hàng B được trả lại
        assertEquals(200, hold("tab-reuse-01", ownerSession, variantA, 3).getStatus());
        assertEquals(3, heldInTab("tab-reuse-01"));
        assertEquals(lineA, count(lineOf, variantA));
        assertEquals(0, count("SELECT COUNT(*) FROM order_item WHERE order_item_id = ?", lineB));
    }

    @Test
    @DisplayName("IT-POS-44: Thanh toán từ tab đang giữ hàng: hóa đơn chờ thành hóa đơn bán, ghi đúng khuyến mãi, trừ kho một lần")
    void itPos44() throws Exception {
        assertEquals(200, hold("tab-reuse-02", ownerSession, variantA, 1).getStatus());
        int draftId = count("SELECT order_id FROM orders WHERE request_key = 'pos-draft:tab-reuse-02'");
        int promotion = discountOnA();
        Map<String, Object> request = sale("CASH", 320_000 + 150_000, 0, variantA, 2, variantB, 1);
        request.put("draftKey", "tab-reuse-02");

        JsonNode sale = create(request, ownerSession);

        assertEquals(draftId, sale.path("orderId").asInt());
        assertEquals("COMPLETED", sale.path("orderStatus").asText());
        assertEquals(1, orderCount());
        assertEquals(0, draftCount("tab-reuse-02"));
        assertEquals(8, stock(variantA));
        assertEquals(9, stock(variantB));
        assertEquals(0, count("SELECT SUM(reserved_quantity) FROM order_item WHERE order_id = ?", draftId));
        assertEquals(1, count("SELECT COUNT(*) FROM order_item WHERE order_id = ? AND detail_id = ? AND quantity = 2"
                + " AND unit_price = 160000 AND original_price = 200000 AND promotion_id = ?", draftId, variantA, promotion));

        // Bấm lặp lại cùng requestId: trả đúng hóa đơn đó, không trừ kho lần nữa
        var again = post(API, request, ownerSession);
        assertEquals(draftId, body(again).path("orderId").asInt());
        assertEquals(8, stock(variantA));
    }

    @Test
    @DisplayName("IT-POS-45: Giá đổi lúc thanh toán từ tab đang giữ hàng: báo lỗi, hóa đơn chờ còn nguyên")
    void itPos45() throws Exception {
        assertEquals(200, hold("tab-reuse-03", ownerSession, variantA, 2).getStatus());
        discountOnA();
        Map<String, Object> request = sale("CASH", 400_000, 0, variantA, 2);
        request.put("draftKey", "tab-reuse-03");

        error(post(API, request, ownerSession), 409, "PRICE_CHANGED",
                "Giá sản phẩm vừa thay đổi do khuyến mãi. Đã cập nhật lại giá, vui lòng kiểm tra và thanh toán lại.");

        assertEquals(1, draftCount("tab-reuse-03"));
        assertEquals(2, heldInTab("tab-reuse-03"));
        assertEquals(10, stock(variantA));
    }

    @Test
    @DisplayName("IT-POS-46: Danh sách mã vạch: chỉ biến thể có mã và chưa xóa, kèm số còn bán được; khách không xem được")
    void itPos46() throws Exception {
        db.update("UPDATE product_detail SET barcode = 'TH900001' WHERE detail_id = ?", variantA);
        db.update("UPDATE product_detail SET barcode = 'TH900002', status = 'DELETED' WHERE detail_id = ?", variantB);
        assertEquals(200, hold("tab-codes-46", ownerSession, variantA, 3).getStatus());

        JsonNode codes = body(get(API + "/barcodes", familySession));

        assertEquals(1, codes.size());
        assertEquals("TH900001", codes.get(0).path("barcode").asText());
        assertEquals(variantA, codes.get(0).path("detailId").asInt());
        assertEquals(productA, codes.get(0).path("productId").asInt());
        assertEquals(10, codes.get(0).path("stockQuantity").asInt());
        assertEquals(7, codes.get(0).path("available").asInt());
        assertEquals(money(200_000), money(codes.get(0).path("price")));
        assertEquals(403, get(API + "/barcodes", login(account("CUSTOMER", "Khach", "khach@thors.test"))).getStatus());
    }

    @Test
    @DisplayName("IT-POS-47: Số còn bán được của các món trong giỏ: trừ hàng đang giữ và hàng lỗi, bỏ mã không có; khách không xem được")
    void itPos47() throws Exception {
        db.update("INSERT INTO product_unit (detail_id, seq, serial_code, status, defect_status)"
                + " VALUES (?, 1, 'SN-A-47', 'IN_STOCK', 'OPEN')", variantA);
        assertEquals(200, hold("tab-avail-47", ownerSession, variantA, 3).getStatus());

        JsonNode available = body(get(API + "/available?ids=" + variantA + "," + variantB + ",999999", familySession));

        assertEquals(2, available.size());
        assertEquals(6, available.path(String.valueOf(variantA)).asInt());
        assertEquals(10, available.path(String.valueOf(variantB)).asInt());
        assertEquals(0, body(get(API + "/available", familySession)).size());
        assertEquals(403, get(API + "/available?ids=" + variantA, login(account("CUSTOMER", "Khach", "khach@thors.test"))).getStatus());
    }

    // ------------------------------------------------------------------ Function: Branches of the payment sequences

    @Test
    @DisplayName("IT-POS-48: Bán tiền mặt tổng 0đ (giảm bằng tổng tiền hàng): đơn hoàn tất, trừ tồn, không ghi thanh toán")
    void itPos48() throws Exception {
        JsonNode sale = create(sale("CASH", 200_000, 200_000, variantA, 1), ownerSession);

        int id = sale.path("orderId").asInt();
        assertEquals("COMPLETED", sale.path("orderStatus").asText());
        assertEquals(money(0), money(sale.path("totalAmount")));
        assertEquals(9, stock(variantA));
        assertEquals(-1, count("SELECT quantity_change FROM stock_adjustment WHERE detail_id = ?", variantA));
        assertEquals(0, count("SELECT COUNT(*) FROM payment WHERE order_id = ?", id));
    }

    @Test
    @DisplayName("IT-POS-49: payOS báo khách đã chuyển khoản: hỏi trạng thái thì đơn hoàn tất, trừ tồn, không ghi thêm thanh toán tiền mặt")
    void itPos49() throws Exception {
        int id = createId(sale("TRANSFER", 400_000, 0, variantA, 2), ownerSession);
        int payment = pendingPayment(id, "900000049", 400_000);
        String status = "/api/payment/payos/status/" + id;

        // Khách chưa chuyển: trang hỏi trạng thái mỗi 3 giây thấy chưa trả, hàng vẫn đang giữ
        JsonNode before = body(get(status, ownerSession));
        assertFalse(before.path("paid").asBoolean());
        assertEquals(10, stock(variantA));
        assertEquals(8, availableA());

        // Khách chuyển xong: payOS đánh dấu giao dịch thành công (như webhook markPaymentSuccess)
        db.update("UPDATE payment SET payment_status = 'SUCCESS', paid_at = ? WHERE payment_id = ?", ShopTime.nowUtc(), payment);
        var paid = get(status, ownerSession);

        assertEquals(200, paid.getStatus(), paid.getContentAsString());
        assertTrue(body(paid).path("paid").asBoolean());
        JsonNode detail = body(get(API + "/" + id, ownerSession));
        assertEquals("COMPLETED", detail.path("orderStatus").asText());
        assertEquals("PAID", detail.path("paymentStatus").asText());
        assertEquals("ONLINE", detail.path("paymentMethod").asText());
        assertEquals(8, stock(variantA));
        assertEquals(8, availableA());
        assertEquals(0, count("SELECT SUM(reserved_quantity) FROM order_item WHERE order_id = ?", id));
        assertEquals(-2, count("SELECT quantity_change FROM stock_adjustment WHERE detail_id = ?"
                + " AND movement_type = 'ORDER_OUT'", variantA));
        assertEquals(1, count("SELECT COUNT(*) FROM payment WHERE order_id = ?", id));
        // Trang hỏi lại lần nữa: vẫn đã trả, không trừ kho lần hai
        assertTrue(body(get(status, ownerSession)).path("paid").asBoolean());
        assertEquals(8, stock(variantA));
    }
}
