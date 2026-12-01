package com.thors.module.sales;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.thors.common.ApiErrors;
import com.thors.module.account.entity.Account;
import com.thors.module.payment.service.PayOSService;
import com.thors.module.promotion.repository.PromotionRepository;
import com.thors.module.promotion.service.PricingService;
import com.thors.module.sales.controller.InStoreSalesController;
import com.thors.module.sales.repository.InStoreSalesRepository;
import com.thors.module.sales.service.InStoreDraftCleaner;
import com.thors.module.sales.service.InStoreSaleCompleter;
import com.thors.module.sales.service.InStoreSaleValidator;
import com.thors.module.sales.service.InStoreSalesService;
import com.thors.module.warehouse.repository.WarehouseStore;
import com.thors.security.SessionAccess;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.Map;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.SimpleDriverDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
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
 * Integration test cho sheet "In-Store Sales" (Report Integration Test). Mỗi test đi theo một nhánh của
 * luồng Bán tại quầy: request HTTP -> InStoreSalesController -> InStoreSalesService / InStoreSaleCompleter
 * (@Transactional thật) -> InStoreSalesRepository + PricingService/PromotionRepository + WarehouseStore thật
 * -> H2 (sales-it-schema.sql), sau đó đọc thẳng DB để kiểm tra. Chỉ SessionAccess (ai đang đăng nhập) và
 * PayOSService (gọi HTTP ra PayOS) được mock.
 */
@SpringJUnitWebConfig(InStoreSalesIntegrationTest.Config.class)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
@DisplayName("In-Store Sales Integration Test")
class InStoreSalesIntegrationTest {

    static final Account OWNER = account(1, "OWNER");
    static final Account FAMILY = account(2, "FAMILY_MEMBER");
    static Account who = OWNER;

    static Account account(int id, String role) {
        return new Account(id, role, "U" + id, "", "u" + id + "@thors.vn", null, null, null, "ACTIVE", null, null, null, 0, null);
    }

    @TestConfiguration
    @EnableWebMvc
    @EnableTransactionManagement(proxyTargetClass = true)
    static class Config {
        @Bean
        DataSource dataSource() {
            var db = new SimpleDriverDataSource(new org.h2.Driver(),
                    "jdbc:h2:mem:pos" + UUID.randomUUID().toString().replace("-", "")
                            + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1", "sa", "");
            new ResourceDatabasePopulator(new ClassPathResource("sales-it-schema.sql")).execute(db);
            return db;
        }

        @Bean JdbcTemplate jdbc(DataSource ds) { return new JdbcTemplate(ds); }
        @Bean PlatformTransactionManager transactionManager(DataSource ds) { return new DataSourceTransactionManager(ds); }
        @Bean WarehouseStore warehouse(JdbcTemplate db) { return new WarehouseStore(db); }
        @Bean PromotionRepository promotionRepository(JdbcTemplate db) { return new PromotionRepository(db); }
        @Bean PricingService pricing(PromotionRepository r) { return new PricingService(r); }
        @Bean InStoreSalesRepository salesRepository(JdbcTemplate db) { return new InStoreSalesRepository(db); }
        @Bean InStoreSaleValidator validator() { return new InStoreSaleValidator(); }
        @Bean InStoreSaleCompleter completer(InStoreSalesRepository r, WarehouseStore w) { return new InStoreSaleCompleter(r, w); }
        @Bean PayOSService payOS() { return mock(PayOSService.class); }

        @Bean
        InStoreSalesService service(InStoreSalesRepository r, InStoreSaleValidator v, PricingService p, InStoreSaleCompleter c,
                                    PayOSService payOS, WarehouseStore w) {
            return new InStoreSalesService(r, v, p, c, payOS, w);
        }

        @Bean
        SessionAccess sessions() {
            var sessions = mock(SessionAccess.class);
            when(sessions.current()).thenAnswer(i -> who);
            return sessions;
        }

        @Bean InStoreSalesController controller(InStoreSalesService s, SessionAccess sa) { return new InStoreSalesController(s, sa); }
        @Bean ApiErrors apiErrors() { return new ApiErrors(); }
    }

    @Autowired WebApplicationContext context;
    @Autowired JdbcTemplate db;
    @Autowired PayOSService payOS;
    @Autowired InStoreSaleCompleter completer;
    @Autowired InStoreSalesService service;
    final ObjectMapper json = new ObjectMapper();
    MockMvc mvc;

    @BeforeEach
    void setup() {
        who = OWNER;
        mvc = MockMvcBuilders.webAppContextSetup(context).build();
    }

    // ---------- helpers ----------

    record Res(int status, JsonNode body) {
        String message() { return body.path("message").asText(); }
        String code() { return body.path("code").asText(); }
    }

    Res call(MockHttpServletRequestBuilder req) throws Exception {
        MockHttpServletResponse r = mvc.perform(req).andReturn().getResponse();
        String text = r.getContentAsString(StandardCharsets.UTF_8);
        return new Res(r.getStatus(), text.isBlank() ? json.nullNode() : json.readTree(text));
    }

    Res sell(String requestId, String itemsJson, Object discount, String method, Object expected) throws Exception {
        String body = "{\"requestId\":\"" + requestId + "\",\"items\":" + itemsJson + ",\"discountAmount\":" + discount
                + ",\"paymentMethod\":\"" + method + "\",\"expectedSubtotal\":" + expected + "}";
        return call(post("/api/sales/in-store").contentType(MediaType.APPLICATION_JSON).content(body));
    }

    Res hold(String draftKey, String itemsJson) throws Exception {
        return call(put("/api/sales/in-store/drafts/" + draftKey).contentType(MediaType.APPLICATION_JSON)
                .content("{\"items\":" + itemsJson + "}"));
    }

    Res sellDraft(String requestId, String draftKey, String itemsJson, String method, Object expected) throws Exception {
        String body = "{\"requestId\":\"" + requestId + "\",\"draftKey\":\"" + draftKey + "\",\"items\":" + itemsJson
                + ",\"discountAmount\":0,\"paymentMethod\":\"" + method + "\",\"expectedSubtotal\":" + expected + "}";
        return call(post("/api/sales/in-store").contentType(MediaType.APPLICATION_JSON).content(body));
    }

    long held(int detailId) {
        return count("SELECT COALESCE(SUM(reserved_quantity),0) FROM order_item WHERE detail_id=?", detailId);
    }

    long drafts() {
        return count("SELECT COUNT(*) FROM orders WHERE stock_hold_key LIKE 'pos-draft:%'");
    }

    int available(int detailId) throws Exception {
        return call(get("/api/sales/in-store/prices/10")).body().get(String.valueOf(detailId)).get("available").asInt();
    }

    int stock(int detailId) {
        return db.queryForObject("SELECT stock_quantity FROM product_detail WHERE detail_id=?", Integer.class, detailId);
    }

    long count(String sql, Object... args) {
        return db.queryForObject(sql, Long.class, args);
    }

    Map<String, Object> order(int id) {
        return db.queryForMap("SELECT * FROM orders WHERE order_id=?", id);
    }

    void onlineHold(int detailId, int qty) {
        db.update("INSERT INTO orders(order_number,order_date,order_type,user_id,order_status,total_amount,created_by,payment_method,"
                + "payment_status,items_amount) VALUES('ONL-1',CURRENT_TIMESTAMP,'Online',1,'PENDING_CONFIRMATION',0,1,'COD','UNPAID',0)");
        db.update("INSERT INTO order_item(order_id,detail_id,quantity,unit_price,product_name_snapshot,size_snapshot,color_snapshot,"
                + "reserved_quantity) VALUES((SELECT MAX(order_id) FROM orders),?,?,150000,'Áo thun','L','Đen',?)", detailId, qty, qty);
    }

    void defect(int detailId, int seq) {
        db.update("INSERT INTO product_unit(detail_id,seq,serial_code,status,defect_status,defect_at) VALUES(?,?,?,'IN_STOCK','OPEN',CURRENT_TIMESTAMP)",
                detailId, seq, "TH" + detailId + "-" + seq);
    }

    void promotion20OnProduct10() {
        db.update("INSERT INTO promotion(promotion_id,promotion_type,name,discount_value,start_date,end_date,status,created_by,"
                + "discount_type,apply_scope) VALUES(5,'PRODUCT_DISCOUNT','Giảm 20%',20,DATEADD('DAY',-1,CURRENT_TIMESTAMP),"
                + "DATEADD('DAY',1,CURRENT_TIMESTAMP),'ACTIVE',1,'PERCENT','PRODUCTS')");
        db.update("INSERT INTO promotion_product VALUES(5,10)");
    }

    // ---------- tests ----------

    @Test
    @DisplayName("IT-POS-01 Bán tiền mặt: hoàn tất, trừ tồn, ghi sổ kho, payment, hóa đơn")
    void itPos01_cashSale() throws Exception {
        Res r = sell("cash-0000001", "[{\"detailId\":1,\"quantity\":2}]", 0, "CASH", 300000);
        assertEquals(201, r.status(), r.body().toString());
        int id = r.body().get("orderId").asInt();
        assertEquals("COMPLETED", r.body().get("orderStatus").asText());
        assertEquals("PAID", r.body().get("paymentStatus").asText());
        assertEquals("CASH", r.body().get("paymentMethod").asText());
        assertTrue(r.body().get("orderNumber").asText().startsWith("POS-"));
        assertTrue(r.body().get("invoiceNumber").asText().startsWith("INV-"));
        assertEquals("https://img/ao-thun.jpg", r.body().get("items").get(0).get("imageUrl").asText());
        assertEquals(8, stock(1));
        assertEquals("In-Store", order(id).get("order_type"));
        assertEquals("pos:cash-0000001", order(id).get("stock_hold_key"));
        assertEquals(1, count("SELECT COUNT(*) FROM payment WHERE order_id=? AND payment_method='CASH' AND payment_status='SUCCESS' AND amount=300000", id));
        assertEquals(1, count("SELECT COUNT(*) FROM invoice WHERE order_id=? AND issued_by=1 AND issuer_type='USER'", id));
        assertEquals(0, count("SELECT COALESCE(SUM(reserved_quantity),0) FROM order_item WHERE order_id=?", id));
        assertEquals(1, count("SELECT COUNT(*) FROM stock_adjustment WHERE detail_id=1 AND movement_type='ORDER_OUT' AND quantity_change=-2"
                + " AND idempotency_key LIKE 'POS_OUT:item:%'"));
    }

    @Test
    @DisplayName("IT-POS-02 Bán chuyển khoản: chờ thanh toán, giữ hàng, chưa trừ tồn; giá biến thể trừ phần đang giữ")
    void itPos02_transferAwaiting() throws Exception {
        Res r = sell("transfer-001", "[{\"detailId\":1,\"quantity\":2}]", 0, "TRANSFER", 300000);
        assertEquals(201, r.status(), r.body().toString());
        int id = r.body().get("orderId").asInt();
        assertEquals("AWAITING_PAYMENT", r.body().get("orderStatus").asText());
        assertEquals("ONLINE", r.body().get("paymentMethod").asText());
        assertEquals("UNPAID", r.body().get("paymentStatus").asText());
        assertTrue(r.body().get("invoiceNumber").isNull());
        assertEquals(10, stock(1));
        assertEquals(2, count("SELECT SUM(reserved_quantity) FROM order_item WHERE order_id=?", id));
        assertEquals(0, count("SELECT COUNT(*) FROM invoice"));
        Res prices = call(get("/api/sales/in-store/prices/10"));
        assertEquals(8, prices.body().get("1").get("available").asInt());
        assertEquals(150000, prices.body().get("1").get("price").asInt());
    }

    @Test
    @DisplayName("IT-POS-03 Khuyến mãi sản phẩm đang chạy: lưu giá sau khuyến mãi, giá gốc và promotion_id")
    void itPos03_promotionPrice() throws Exception {
        promotion20OnProduct10();
        assertEquals(120000, call(get("/api/sales/in-store/prices/10")).body().get("1").get("price").asInt());
        Res r = sell("promo-00001", "[{\"detailId\":1,\"quantity\":2},{\"detailId\":3,\"quantity\":1}]", 0, "CASH", 540000);
        assertEquals(201, r.status(), r.body().toString());
        int id = r.body().get("orderId").asInt();
        var line = db.queryForMap("SELECT unit_price, original_price, promotion_id FROM order_item WHERE order_id=? AND detail_id=1", id);
        assertEquals(120000, ((Number) line.get("unit_price")).intValue());
        assertEquals(150000, ((Number) line.get("original_price")).intValue());
        assertEquals(5, ((Number) line.get("promotion_id")).intValue());
        assertNull(db.queryForMap("SELECT promotion_id FROM order_item WHERE order_id=? AND detail_id=3", id).get("promotion_id"));
        assertEquals(540000, ((Number) order(id).get("items_amount")).intValue());
    }

    @Test
    @DisplayName("IT-POS-04 Giá đổi do khuyến mãi (expectedSubtotal cũ) -> 409 PRICE_CHANGED, không ghi DB")
    void itPos04_priceChanged() throws Exception {
        promotion20OnProduct10();
        Res r = sell("stale-00001", "[{\"detailId\":1,\"quantity\":2}]", 0, "CASH", 300000);
        assertEquals(409, r.status());
        assertEquals("PRICE_CHANGED", r.code());
        assertEquals("Giá sản phẩm vừa thay đổi do khuyến mãi. Đã cập nhật lại giá, vui lòng kiểm tra và thanh toán lại.", r.message());
        assertEquals(0, count("SELECT COUNT(*) FROM orders"));
        assertEquals(10, stock(1));
    }

    @Test
    @DisplayName("IT-POS-05 Hàng giữ cho đơn online + hàng lỗi -> báo 'chỉ còn N sản phẩm' / 'đã hết hàng'")
    void itPos05_heldAndDefective() throws Exception {
        onlineHold(2, 1);
        defect(2, 1);
        Res r = sell("held-000001", "[{\"detailId\":2,\"quantity\":2}]", 0, "CASH", 300000);
        assertEquals(400, r.status());
        assertEquals("Áo thun · Đen · L: chỉ còn 1 sản phẩm.", r.message());
        defect(2, 2);
        r = sell("held-000002", "[{\"detailId\":2,\"quantity\":1}]", 0, "CASH", 150000);
        assertEquals("Áo thun · Đen · L: đã hết hàng.", r.message());
        assertEquals(1, count("SELECT COUNT(*) FROM orders"));
        assertEquals(3, stock(2));
    }

    @Test
    @DisplayName("IT-POS-06 Family member giảm giá: quá 10% -> 400; đúng 10% -> tạo hóa đơn")
    void itPos06_familyDiscountLimit() throws Exception {
        who = FAMILY;
        Res r = sell("fam-0000001", "[{\"detailId\":1,\"quantity\":2}]", 30001, "CASH", 300000);
        assertEquals(400, r.status());
        assertEquals("Thành viên gia đình chỉ được giảm tối đa 10% tổng tiền hàng.", r.message());
        r = sell("fam-0000002", "[{\"detailId\":1,\"quantity\":2}]", 30000, "CASH", 300000);
        assertEquals(201, r.status(), r.body().toString());
        assertEquals(270000, r.body().get("totalAmount").asInt());
        assertEquals(30000, r.body().get("manualDiscount").asInt());
        assertEquals("Người nhà", r.body().get("sellerName").asText());
        assertEquals(1, count("SELECT COUNT(*) FROM payment WHERE amount=270000"));
    }

    @Test
    @DisplayName("IT-POS-07 Sản phẩm ngừng bán / yêu cầu sai -> 400 JSON đúng thông báo")
    void itPos07_invalidRequests() throws Exception {
        Res r = sell("inact-00001", "[{\"detailId\":4,\"quantity\":1}]", 0, "CASH", 100000);
        assertEquals(400, r.status());
        assertEquals("INVALID_SALE", r.code());
        assertEquals("Sản phẩm hoặc biến thể đã ngừng hoạt động: Áo ngừng bán", r.message());
        r = sell("short", "[{\"detailId\":1,\"quantity\":1}]", 0, "CASH", 150000);
        assertEquals("Mã yêu cầu thanh toán không hợp lệ. Vui lòng tải lại trang.", r.message());
        r = sell("zero-000001", "[{\"detailId\":1,\"quantity\":1}]", 150000, "TRANSFER", 150000);
        assertEquals("Hóa đơn 0 đ không cần chuyển khoản, vui lòng chọn tiền mặt.", r.message());
        assertEquals(0, count("SELECT COUNT(*) FROM orders"));
    }

    @Test
    @DisplayName("IT-POS-08 Bấm thanh toán lại cùng requestId: cùng giỏ trả đơn cũ; khác giỏ -> 409 SALE_ALREADY_CREATED")
    void itPos08_duplicateRequest() throws Exception {
        Res first = sell("dup-0000001", "[{\"detailId\":1,\"quantity\":2}]", 0, "CASH", 300000);
        Res again = sell("dup-0000001", "[{\"detailId\":1,\"quantity\":1},{\"detailId\":1,\"quantity\":1}]", 0, "CASH", 300000);
        assertEquals(201, again.status());
        assertEquals(first.body().get("orderId").asInt(), again.body().get("orderId").asInt());
        assertEquals(1, count("SELECT COUNT(*) FROM orders"));
        assertEquals(8, stock(1));
        Res other = sell("dup-0000001", "[{\"detailId\":1,\"quantity\":3}]", 0, "CASH", 450000);
        assertEquals(409, other.status());
        assertEquals("SALE_ALREADY_CREATED", other.code());
        assertEquals("Hóa đơn " + first.body().get("orderNumber").asText()
                + " đã được tạo từ lần bấm trước. Vui lòng kiểm tra lịch sử bán hàng.", other.message());
    }

    @Test
    @DisplayName("IT-POS-09 Hủy hóa đơn chờ chuyển khoản: CANCELLED, nhả giữ hàng; hủy lần hai trả nguyên trạng")
    void itPos09_cancelTransfer() throws Exception {
        int id = sell("cancel-0001", "[{\"detailId\":1,\"quantity\":2}]", 0, "TRANSFER", 300000).body().get("orderId").asInt();
        db.update("INSERT INTO payment(order_id,transaction_ref,payment_method,payment_status,amount) VALUES(?,'ref-1','ONLINE','PENDING',300000)", id);
        when(payOS.cancelPaymentLink(any(), anyInt())).thenReturn(false);
        Res r = call(post("/api/sales/in-store/" + id + "/cancel"));
        assertEquals(200, r.status(), r.body().toString());
        assertEquals("CANCELLED", r.body().get("orderStatus").asText());
        assertEquals("Người bán hủy hóa đơn", order(id).get("cancel_reason"));
        assertNotNull(order(id).get("cancelled_at"));
        assertEquals(0, count("SELECT SUM(reserved_quantity) FROM order_item WHERE order_id=?", id));
        assertEquals("FAILED", db.queryForObject("SELECT payment_status FROM payment WHERE order_id=?", String.class, id));
        assertEquals(10, stock(1));
        assertEquals("CANCELLED", call(post("/api/sales/in-store/" + id + "/cancel")).body().get("orderStatus").asText());
        verify(payOS, times(1)).cancelPaymentLink(any(), anyInt());
    }

    @Test
    @DisplayName("IT-POS-10 PayOS báo đã nhận chuyển khoản: hóa đơn hoàn tất ONLINE, trừ tồn, xuất hóa đơn")
    void itPos10_transferPaid() throws Exception {
        int id = sell("paid-000001", "[{\"detailId\":1,\"quantity\":2}]", 0, "TRANSFER", 300000).body().get("orderId").asInt();
        completer.onTransferPaid(id);
        Res r = call(get("/api/sales/in-store/" + id));
        assertEquals("COMPLETED", r.body().get("orderStatus").asText());
        assertEquals("ONLINE", r.body().get("paymentMethod").asText());
        assertEquals("PAID", r.body().get("paymentStatus").asText());
        assertTrue(r.body().get("invoiceNumber").asText().startsWith("INV-"));
        assertEquals(8, stock(1));
        assertEquals(0, count("SELECT COUNT(*) FROM payment WHERE order_id=?", id));
        assertEquals(0, count("SELECT SUM(reserved_quantity) FROM order_item WHERE order_id=?", id));
        completer.onTransferPaid(id);
        assertEquals(8, stock(1));
    }

    @Test
    @DisplayName("IT-POS-11 Tiền chuyển khoản về sau khi đã hủy -> REFUND_PENDING, không trừ tồn")
    void itPos11_paidAfterCancel() throws Exception {
        int id = sell("late-000001", "[{\"detailId\":1,\"quantity\":1}]", 0, "TRANSFER", 150000).body().get("orderId").asInt();
        when(payOS.cancelPaymentLink(any(), anyInt())).thenReturn(false);
        call(post("/api/sales/in-store/" + id + "/cancel"));
        completer.onTransferPaid(id);
        assertEquals("CANCELLED", order(id).get("order_status"));
        assertEquals("REFUND_PENDING", order(id).get("payment_status"));
        assertEquals(10, stock(1));
    }

    @Test
    @DisplayName("IT-POS-12 Lịch sử bán hàng: chỉ đơn hoàn tất, lọc từ khóa/phương thức/người bán/ngày, phân trang")
    void itPos12_history() throws Exception {
        sell("hist-000001", "[{\"detailId\":1,\"quantity\":1}]", 0, "CASH", 150000);
        who = FAMILY;
        sell("hist-000002", "[{\"detailId\":3,\"quantity\":1}]", 0, "CASH", 300000);
        int transfer = sell("hist-000003", "[{\"detailId\":1,\"quantity\":1}]", 0, "TRANSFER", 150000).body().get("orderId").asInt();
        Res all = call(get("/api/sales/in-store"));
        assertEquals(2, all.body().get("total").asInt());
        assertEquals(1, all.body().get("totalPages").asInt());
        completer.onTransferPaid(transfer);
        assertEquals(3, call(get("/api/sales/in-store")).body().get("total").asInt());
        assertEquals(1, call(get("/api/sales/in-store").param("paymentMethod", "TRANSFER")).body().get("total").asInt());
        assertEquals(1, call(get("/api/sales/in-store").param("q", "người nhà").param("paymentMethod", "CASH")).body().get("total").asInt());
        assertEquals(2, call(get("/api/sales/in-store").param("sellerId", "2")).body().get("total").asInt());
        Res paged = call(get("/api/sales/in-store").param("size", "2").param("page", "1"));
        assertEquals(1, paged.body().get("items").size());
        assertEquals(2, paged.body().get("totalPages").asInt());
        String today = LocalDate.now().toString();
        assertEquals(3, call(get("/api/sales/in-store").param("fromDate", today).param("toDate", today)).body().get("total").asInt());
        assertEquals(0, call(get("/api/sales/in-store").param("fromDate", LocalDate.now().plusDays(1).toString())).body().get("total").asInt());
        Res bad = call(get("/api/sales/in-store").param("fromDate", "2026-12-05").param("toDate", "2026-12-01"));
        assertEquals(400, bad.status());
        assertEquals("Từ ngày không được sau đến ngày.", bad.message());
        Res sellers = call(get("/api/sales/in-store/sellers"));
        assertEquals(2, sellers.body().size());
    }

    @Test
    @DisplayName("IT-POS-13 Tổng tiền mặt / chuyển khoản: Owner xem cả cửa hàng, Family chỉ xem đơn mình bán")
    void itPos13_paymentSummary() throws Exception {
        sell("sum-0000001", "[{\"detailId\":1,\"quantity\":2}]", 0, "CASH", 300000);
        int t = sell("sum-0000002", "[{\"detailId\":3,\"quantity\":1}]", 0, "TRANSFER", 300000).body().get("orderId").asInt();
        completer.onTransferPaid(t);
        who = FAMILY;
        sell("sum-0000003", "[{\"detailId\":1,\"quantity\":1}]", 0, "CASH", 150000);
        sell("sum-0000004", "[{\"detailId\":1,\"quantity\":1}]", 0, "TRANSFER", 150000); // chưa trả -> không tính
        Res fam = call(get("/api/sales/in-store/payment-summary"));
        assertEquals(150000, fam.body().get("cash").asInt());
        assertEquals(1, fam.body().get("cashOrders").asInt());
        assertEquals(0, fam.body().get("transferOrders").asInt());
        who = OWNER;
        Res owner = call(get("/api/sales/in-store/payment-summary"));
        assertEquals(450000, owner.body().get("cash").asInt());
        assertEquals(2, owner.body().get("cashOrders").asInt());
        assertEquals(300000, owner.body().get("transfer").asInt());
        assertEquals(1, owner.body().get("transferOrders").asInt());
    }

    @Test
    @DisplayName("IT-POS-14 Xem chi tiết / hủy hóa đơn không tồn tại -> 404 NOT_FOUND")
    void itPos14_notFound() throws Exception {
        Res r = call(get("/api/sales/in-store/999"));
        assertEquals(404, r.status());
        assertEquals("NOT_FOUND", r.code());
        assertEquals("Không tìm thấy hóa đơn bán hàng tại quầy.", r.message());
        assertEquals(404, call(post("/api/sales/in-store/999/cancel")).status());
    }

    @Test
    @DisplayName("IT-POS-15 Thêm vào hóa đơn chờ là giữ hàng ngay: kênh khác thấy số còn bán được giảm, tab khác không lấy quá phần còn lại")
    void itPos15_draftHoldsStock() throws Exception {
        Res a = hold("tab-a-000001", "[{\"detailId\":1,\"quantity\":8}]");
        assertEquals(200, a.status(), a.body().toString());
        assertEquals(8, a.body().get("lines").get(0).get("quantity").asInt());
        assertEquals(10, a.body().get("lines").get(0).get("max").asInt());
        assertEquals(10, stock(1));
        assertEquals(8, held(1));
        assertEquals(2, available(1));
        var draft = db.queryForMap("SELECT * FROM orders WHERE stock_hold_key='pos-draft:tab-a-000001'");
        assertEquals("In-Store", draft.get("order_type"));
        assertEquals(1200000, ((Number) draft.get("items_amount")).intValue());

        Res b = hold("tab-b-000001", "[{\"detailId\":1,\"quantity\":3}]");
        assertEquals(400, b.status());
        assertEquals("Áo thun · Đen · M: chỉ còn 2 sản phẩm.", b.message());
        assertEquals(0, count("SELECT COUNT(*) FROM orders WHERE stock_hold_key='pos-draft:tab-b-000001'"));

        Res sale = sell("other-00001", "[{\"detailId\":1,\"quantity\":3}]", 0, "CASH", 450000);
        assertEquals("Áo thun · Đen · M: chỉ còn 2 sản phẩm.", sale.message());
        assertEquals(0, call(get("/api/sales/in-store")).body().get("total").asInt());
    }

    @Test
    @DisplayName("IT-POS-16 Sửa giỏ hóa đơn chờ: tăng / giảm / bỏ dòng cập nhật phần giữ; giỏ rỗng hoặc đóng tab thì nhả hết")
    void itPos16_draftUpdates() throws Exception {
        hold("tab-a-000002", "[{\"detailId\":1,\"quantity\":2}]");
        hold("tab-a-000002", "[{\"detailId\":1,\"quantity\":5},{\"detailId\":3,\"quantity\":1}]");
        assertEquals(5, held(1));
        assertEquals(1, held(3));
        assertEquals(1, drafts());
        hold("tab-a-000002", "[{\"detailId\":3,\"quantity\":1}]");
        assertEquals(0, held(1));
        assertEquals(1, held(3));
        Res empty = hold("tab-a-000002", "[]");
        assertEquals(200, empty.status());
        assertEquals(0, drafts());
        assertEquals(0, count("SELECT COUNT(*) FROM order_item"));

        hold("tab-a-000002", "[{\"detailId\":1,\"quantity\":4}]");
        assertEquals(204, call(delete("/api/sales/in-store/drafts/tab-a-000002")).status());
        assertEquals(0, drafts());
        assertEquals(0, held(1));
        assertEquals(204, call(delete("/api/sales/in-store/drafts/tab-a-000002")).status());
    }

    @Test
    @DisplayName("IT-POS-17 Thanh toán tiền mặt hóa đơn chờ: được bán cả phần chính nó đang giữ, hóa đơn chờ chuyển thành hóa đơn thật")
    void itPos17_cashFromDraft() throws Exception {
        promotion20OnProduct10();
        hold("tab-a-000003", "[{\"detailId\":1,\"quantity\":10}]");
        assertEquals(0, available(1));
        // Hóa đơn chờ chưa bán: không gắn khuyến mãi lên dòng hàng (báo cáo / khóa sửa khuyến mãi không tính)
        assertEquals(0, count("SELECT COUNT(*) FROM order_item WHERE promotion_id IS NOT NULL"));
        Res r = sellDraft("draftcash-01", "tab-a-000003", "[{\"detailId\":1,\"quantity\":10}]", "CASH", 1200000);
        assertEquals(201, r.status(), r.body().toString());
        assertEquals("COMPLETED", r.body().get("orderStatus").asText());
        assertEquals(0, stock(1));
        assertEquals(0, held(1));
        assertEquals(0, drafts());
        assertEquals(1, count("SELECT COUNT(*) FROM orders"));
        assertEquals(10, count("SELECT SUM(quantity) FROM order_item WHERE promotion_id = 5"));
    }

    @Test
    @DisplayName("IT-POS-18 Chuyển khoản từ hóa đơn chờ vẫn giữ hàng; hủy chuyển khoản thì hàng quay lại giữ cho hóa đơn chờ")
    void itPos18_transferThenCancelKeepsHold() throws Exception {
        hold("tab-a-000004", "[{\"detailId\":1,\"quantity\":2}]");
        Res r = sellDraft("drafttr-0001", "tab-a-000004", "[{\"detailId\":1,\"quantity\":2}]", "TRANSFER", 300000);
        assertEquals(201, r.status(), r.body().toString());
        int id = r.body().get("orderId").asInt();
        assertEquals(0, drafts());
        assertEquals(2, held(1));
        assertEquals(2, count("SELECT SUM(reserved_quantity) FROM order_item WHERE order_id=?", id));

        when(payOS.cancelPaymentLink(any(), anyInt())).thenReturn(false);
        Res c = call(post("/api/sales/in-store/" + id + "/cancel").contentType(MediaType.APPLICATION_JSON)
                .content("{\"draftKey\":\"tab-a-000004\"}"));
        assertEquals("CANCELLED", c.body().get("orderStatus").asText());
        assertEquals(0, count("SELECT SUM(reserved_quantity) FROM order_item WHERE order_id=?", id));
        assertEquals(1, drafts());
        assertEquals(2, held(1));
        assertEquals(8, available(1));
        // Thanh toán lại bằng tiền mặt từ chính hóa đơn chờ đó
        Res again = sellDraft("drafttr-0002", "tab-a-000004", "[{\"detailId\":1,\"quantity\":2}]", "CASH", 300000);
        assertEquals("COMPLETED", again.body().get("orderStatus").asText());
        assertEquals(8, stock(1));
        assertEquals(0, held(1));
    }

    @Test
    @DisplayName("IT-POS-19 Tồn bị chỉnh xuống dưới phần đang giữ: vẫn bớt được, không tăng được; người bán khác không sửa được hóa đơn chờ")
    void itPos19_stockDroppedAndOwnership() throws Exception {
        hold("tab-a-000005", "[{\"detailId\":1,\"quantity\":5}]");
        db.update("UPDATE product_detail SET stock_quantity=3 WHERE detail_id=1");
        assertEquals(200, hold("tab-a-000005", "[{\"detailId\":1,\"quantity\":4}]").status());
        Res more = hold("tab-a-000005", "[{\"detailId\":1,\"quantity\":5}]");
        assertEquals(400, more.status());
        assertEquals("Áo thun · Đen · M: chỉ còn 3 sản phẩm.", more.message());
        assertEquals(4, held(1));

        who = FAMILY;
        assertEquals(403, hold("tab-a-000005", "[]").status());
        assertEquals(403, call(delete("/api/sales/in-store/drafts/tab-a-000005")).status());
        assertEquals(4, held(1));
        assertEquals(400, hold("bad key!", "[]").status());
    }

    @Test
    @DisplayName("IT-POS-20 Hóa đơn chờ bỏ quên quá 24 giờ thì tự nhả hàng; hóa đơn chờ mới vẫn giữ")
    void itPos20_staleDraftsReleased() throws Exception {
        hold("tab-old-00001", "[{\"detailId\":1,\"quantity\":3}]");
        hold("tab-new-00001", "[{\"detailId\":3,\"quantity\":1}]");
        db.update("UPDATE orders SET order_date=DATEADD('HOUR',-25,CURRENT_TIMESTAMP) WHERE stock_hold_key='pos-draft:tab-old-00001'");
        new InStoreDraftCleaner(service).releaseStale();
        assertEquals(0, held(1));
        assertEquals(1, held(3));
        assertEquals(1, drafts());
    }
}
