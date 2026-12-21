package com.thors.module.facebook;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.thors.common.ApiException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.thors.module.facebook.dto.FacebookOrderRequest;
import com.thors.module.facebook.dto.FacebookOrderResponse;
import com.thors.module.facebook.dto.AddressCheckResponse;
import com.thors.module.account.entity.Account;
import com.thors.module.facebook.repository.FacebookOrderRepository;
import com.thors.module.facebook.repository.FacebookOrderRepository.NewOrder;
import com.thors.module.facebook.service.FacebookService;
import com.thors.module.order.client.GeoClient;
import com.thors.module.order.service.OrderService;
import com.thors.module.promotion.entity.Promotion;
import com.thors.module.promotion.repository.PromotionRepository;
import com.thors.security.SessionAccess;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * Bổ sung test cho FacebookService: kiểm tra dữ liệu khi tạo đơn từ Facebook POS, kiểm tra địa chỉ,
 * nhận tin nhắn webhook và gửi tin khi chưa cấu hình Page Token (FacebookOrderPricingTest đã có phần giá / voucher).
 */
class FacebookServiceUnitTest {

    private static final String PAGE_ID = "1375988095602878";

    private FacebookOrderRepository orders;
    private SessionAccess sessionAccess;
    private GeoClient geo;
    private OrderService orderService;
    private PromotionRepository promotionRepository;
    private FacebookService service;

    private static Account account(int id, String role) {
        return new Account(id, role, "Người dùng " + id, "hash", "u" + id + "@thors.shop", "0912345678", "Hà Nội",
                null, "ACTIVE", LocalDateTime.now(), LocalDateTime.now(), null, 1L, null);
    }

    @BeforeEach
    void setUp() {
        orders = mock(FacebookOrderRepository.class);
        sessionAccess = mock(SessionAccess.class);
        geo = mock(GeoClient.class);
        orderService = mock(OrderService.class);
        promotionRepository = mock(PromotionRepository.class);

        when(sessionAccess.current()).thenReturn(account(2, "OWNER"));
        when(geo.geocode(any())).thenReturn(Optional.empty());
        when(orders.heldQuantity(anyInt())).thenReturn(0);
        when(orders.insertOrder(any())).thenReturn(101);

        // pricing = null: giá bán = giá gốc của biến thể (không có giảm giá sản phẩm)
        service = new FacebookService(orders, sessionAccess, geo, orderService, null, null, promotionRepository);
    }

    private Map<String, Object> variantRow(long price, int stock) {
        Map<String, Object> row = new HashMap<>();
        row.put("detail_id", 10);
        row.put("product_id", 5);
        row.put("product_name", "Áo Thun THORS");
        row.put("size", "L");
        row.put("color", "Đen");
        row.put("price", BigDecimal.valueOf(price));
        row.put("stock_quantity", stock);
        row.put("variant_status", "ACTIVE");
        row.put("product_status", "ACTIVE");
        return row;
    }

    private void stubVariant(Map<String, Object> row) {
        when(orders.lockVariant(10)).thenReturn(Optional.of(row));
    }

    private static Map<String, Object> request(List<?> items) {
        Map<String, Object> req = new HashMap<>();
        req.put("psid", "psid_123456");
        req.put("customerName", "Nguyễn Văn A");
        req.put("customerPhone", "0912345678");
        req.put("customerAddress", "12 Nguyễn Trãi, Hà Nội");
        req.put("paymentMethod", "COD");
        req.put("items", items);
        return req;
    }

    private static Map<String, Object> line(Object detailId, Object quantity) {
        Map<String, Object> m = new HashMap<>();
        m.put("detailId", detailId);
        m.put("quantity", quantity);
        return m;
    }

    // Body JSON -> DTO giống cách Spring đọc @RequestBody (Jackson)
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private static FacebookOrderRequest toReq(Map<String, Object> body) {
        return MAPPER.convertValue(body, FacebookOrderRequest.class);
    }

    private ApiException createFails(Map<String, Object> req) {
        ApiException ex = assertThrows(ApiException.class, () -> service.createOrderFromFacebook(toReq(req)));
        verify(orders, never()).insertOrder(any());
        return ex;
    }

    private Promotion voucher(int id, String type, LocalDateTime start, LocalDateTime end, Integer usageLimit) {
        return new Promotion(id, type, "Giảm 30K", null, "FIXED", BigDecimal.valueOf(30_000),
                BigDecimal.ZERO, null, usageLimit, 0, List.of(), start, end, "ACTIVE");
    }

    // ===== createOrderFromFacebook =====

    @Test
    @DisplayName("UTC-FB-008: COD order with +84 phone waits for confirmation")
    void createOrder_codWithPlus84Phone_pendingConfirmationAndNormalizedPhone() {
        stubVariant(variantRow(200_000L, 10));
        Map<String, Object> req = request(List.of(line(10, 1)));
        req.put("customerPhone", "+84 912 345 678");
        req.put("paymentMethod", "cod");

        FacebookOrderResponse res = service.createOrderFromFacebook(toReq(req));

        assertEquals(101, res.orderId());
        assertTrue(String.valueOf(res.orderNumber()).matches("FB-\\d{8}-[0-9A-F]{6}"), String.valueOf(res.orderNumber()));
        // COD: tạo ở "Chờ xác nhận" rồi xác nhận luôn bằng hàm của module Order (trừ kho, chờ lấy hàng)
        assertEquals("AWAITING_PICKUP", res.status());
        verify(orderService).changeStatus(any(), eq(101), eq("AWAITING_PICKUP"), any(), any(), any(), any(), any());
        assertEquals("COD", res.paymentMethod());
        assertEquals("0912345678", res.deliveryPhone());
        assertEquals(200_000L, res.itemsAmount());
        assertEquals(0L, res.shippingFee());
        assertEquals(200_000L, res.totalAmount());
        ArgumentCaptor<NewOrder> captor = ArgumentCaptor.forClass(NewOrder.class);
        verify(orders).insertOrder(captor.capture());
        assertEquals("PENDING_CONFIRMATION", captor.getValue().status());
        assertEquals("0912345678", captor.getValue().deliveryPhone());
        assertEquals(2, captor.getValue().actorId());
        verify(orders).insertItem(eq(101), eq(10), eq("Áo Thun THORS"), eq("L"), eq("Đen"), eq(1), eq(200_000L));
    }

    @Test
    @DisplayName("UTC-FB-009: Same variant lines above sellable stock (OUT_OF_STOCK)")
    void createOrder_sameVariantLinesOverSellable_outOfStock() {
        stubVariant(variantRow(200_000L, 5));
        when(orders.heldQuantity(10)).thenReturn(3);

        ApiException ex = createFails(request(List.of(line(10, 2), line(10, 1))));

        assertEquals(400, ex.status);
        assertEquals("OUT_OF_STOCK", ex.code);
        assertEquals("Sản phẩm \"Áo Thun THORS\" (L/Đen) chỉ còn 2 cái có thể bán (3 cái đang giữ cho đơn khác).",
                ex.getMessage());
    }

    @Test
    @DisplayName("UTC-FB-010: Same variant lines equal to sellable stock are created")
    void createOrder_sameVariantLinesEqualSellable_created() {
        stubVariant(variantRow(200_000L, 5));
        when(orders.heldQuantity(10)).thenReturn(3);

        FacebookOrderResponse res = service.createOrderFromFacebook(toReq(request(List.of(line(10, 1), line(10, 1)))));

        assertEquals(400_000L, res.itemsAmount());
        verify(orders, times(2)).insertItem(eq(101), eq(10), any(), any(), any(), eq(1), eq(200_000L));
    }

    @Test
    @DisplayName("UTC-FB-011: Blank name defaults from the PSID")
    void createOrder_blankName_defaultsFromPsid() {
        stubVariant(variantRow(200_000L, 10));
        Map<String, Object> req = request(List.of(line(10, 1)));
        req.put("customerName", "  ");
        req.put("psid", "psid_987654");

        FacebookOrderResponse res = service.createOrderFromFacebook(toReq(req));

        assertEquals("Khách Facebook (#987654)", res.deliveryName());
        ArgumentCaptor<NewOrder> captor = ArgumentCaptor.forClass(NewOrder.class);
        verify(orders).insertOrder(captor.capture());
        assertEquals("Khách Facebook (#987654)", captor.getValue().deliveryName());
        assertEquals("psid_987654", captor.getValue().facebookPsid());
    }

    @Test
    @DisplayName("UTC-FB-012: Customer cannot create Facebook orders (FORBIDDEN)")
    void createOrder_customerRole_forbidden() {
        when(sessionAccess.current()).thenReturn(account(9, "CUSTOMER"));

        ApiException ex = createFails(request(List.of(line(10, 1))));

        assertEquals(403, ex.status);
        assertEquals("FORBIDDEN", ex.code);
        assertEquals("Chỉ OWNER hoặc FAMILY_MEMBER được tạo đơn Facebook.", ex.getMessage());
    }

    @Test
    @DisplayName("UTC-FB-013: No session (UNAUTHENTICATED)")
    void createOrder_noSession_unauthenticated() {
        FacebookService noSession = new FacebookService(orders, null, geo, orderService);

        ApiException ex = assertThrows(ApiException.class,
                () -> noSession.createOrderFromFacebook(toReq(request(List.of(line(10, 1))))));

        assertEquals(401, ex.status);
        assertEquals("UNAUTHENTICATED", ex.code);
        assertEquals("Vui lòng đăng nhập.", ex.getMessage());
        verify(orders, never()).insertOrder(any());
    }

    @Test
    @DisplayName("UTC-FB-014: Cash payment (PAYMENT_METHOD)")
    void createOrder_cashPayment_rejected() {
        Map<String, Object> req = request(List.of(line(10, 1)));
        req.put("paymentMethod", "CASH");

        ApiException ex = createFails(req);

        assertEquals(400, ex.status);
        assertEquals("PAYMENT_METHOD", ex.code);
        assertEquals("Hình thức thanh toán chỉ hỗ trợ ONLINE hoặc COD.", ex.getMessage());
    }

    @Test
    @DisplayName("UTC-FB-015: Invalid phone (CUSTOMER_PHONE)")
    void createOrder_invalidPhone_rejected() {
        Map<String, Object> req = request(List.of(line(10, 1)));
        req.put("customerPhone", "123");

        ApiException ex = createFails(req);

        assertEquals(400, ex.status);
        assertEquals("CUSTOMER_PHONE", ex.code);
        assertEquals("Số điện thoại không hợp lệ. Cần 10 số di động, ví dụ 0912345678 hoặc +84 912 345 678.",
                ex.getMessage());
    }

    @Test
    @DisplayName("UTC-FB-016: Blank address (CUSTOMER_ADDRESS)")
    void createOrder_blankAddress_rejected() {
        Map<String, Object> req = request(List.of(line(10, 1)));
        req.put("customerAddress", "   ");

        ApiException ex = createFails(req);

        assertEquals(400, ex.status);
        assertEquals("CUSTOMER_ADDRESS", ex.code);
        assertEquals("Vui lòng nhập địa chỉ giao hàng.", ex.getMessage());
    }

    @Test
    @DisplayName("UTC-FB-017: Address of 256 characters (CUSTOMER_ADDRESS)")
    void createOrder_address256Chars_rejected() {
        Map<String, Object> req = request(List.of(line(10, 1)));
        req.put("customerAddress", "a".repeat(256));

        ApiException ex = createFails(req);

        assertEquals(400, ex.status);
        assertEquals("CUSTOMER_ADDRESS", ex.code);
        assertEquals("Địa chỉ giao hàng tối đa 255 ký tự.", ex.getMessage());
    }

    @Test
    @DisplayName("UTC-FB-018: No items (EMPTY_CART)")
    void createOrder_emptyItems_emptyCart() {
        ApiException ex = createFails(request(List.of()));

        assertEquals(400, ex.status);
        assertEquals("EMPTY_CART", ex.code);
        assertEquals("Đơn hàng phải có ít nhất 1 sản phẩm.", ex.getMessage());
    }

    @Test
    @DisplayName("UTC-FB-019: All quantities 0 or negative (EMPTY_CART)")
    void createOrder_allQuantitiesNotPositive_emptyCart() {
        ApiException ex = createFails(request(List.of(line(10, 0), line(11, -1))));

        assertEquals(400, ex.status);
        assertEquals("EMPTY_CART", ex.code);
        assertEquals("Đơn hàng phải có ít nhất 1 sản phẩm.", ex.getMessage());
        verify(orders, never()).lockVariant(anyInt());
        verify(orders, never()).insertItem(anyInt(), anyInt(), any(), any(), any(), anyInt(), anyLong());
    }

    @Test
    @DisplayName("UTC-FB-020: Non-numeric variant id (INVALID_ITEM)")
    void createOrder_nonNumericDetailId_invalidItem() {
        // detailId sai kiểu bị Jackson chặn ngay khi đọc body (HTTP 400), không vào tới service
        assertThrows(IllegalArgumentException.class, () -> toReq(request(List.of(line("abc", 1)))));

        // Thiếu detailId thì service báo INVALID_ITEM
        ApiException ex = createFails(request(List.of(line(null, 1))));

        assertEquals(400, ex.status);
        assertEquals("INVALID_ITEM", ex.code);
        assertEquals("Thông tin sản phẩm trong đơn không hợp lệ.", ex.getMessage());
    }

    @Test
    @DisplayName("UTC-FB-021: Variant without price (NO_PRICE)")
    void createOrder_variantWithoutPrice_noPrice() {
        Map<String, Object> row = variantRow(200_000L, 10);
        row.put("price", null);
        stubVariant(row);

        ApiException ex = createFails(request(List.of(line(10, 1))));

        assertEquals(400, ex.status);
        assertEquals("NO_PRICE", ex.code);
        assertEquals("Sản phẩm \"Áo Thun THORS\" (L/Đen) chưa có giá bán.", ex.getMessage());
    }

    @Test
    @DisplayName("UTC-FB-022: Inactive variant (PRODUCT_INACTIVE)")
    void createOrder_inactiveVariant_productInactive() {
        Map<String, Object> row = variantRow(200_000L, 10);
        row.put("variant_status", "INACTIVE");
        stubVariant(row);

        ApiException ex = createFails(request(List.of(line(10, 1))));

        assertEquals(400, ex.status);
        assertEquals("PRODUCT_INACTIVE", ex.code);
        assertEquals("Sản phẩm \"Áo Thun THORS\" (L/Đen) đang ngừng bán.", ex.getMessage());
    }

    @Test
    @DisplayName("UTC-FB-023: Product discount chosen as a voucher (PROMOTION_INVALID)")
    void createOrder_productDiscountChosenAsVoucher_promotionInvalid() {
        stubVariant(variantRow(200_000L, 10));
        LocalDateTime now = LocalDateTime.now();
        when(promotionRepository.lockById(1)).thenReturn(Optional.of(
                voucher(1, Promotion.PRODUCT_DISCOUNT, now.minusDays(1), now.plusDays(1), null)));
        Map<String, Object> req = request(List.of(line(10, 2)));
        req.put("promotionId", 1);

        ApiException ex = createFails(req);

        assertEquals(400, ex.status);
        assertEquals("PROMOTION_INVALID", ex.code);
        assertEquals("Giảm giá sản phẩm được áp dụng tự động, không cần chọn mã.", ex.getMessage());
    }

    @Test
    @DisplayName("UTC-FB-024: Expired voucher (PROMOTION_UNAVAILABLE)")
    void createOrder_expiredVoucher_promotionUnavailable() {
        stubVariant(variantRow(200_000L, 10));
        LocalDateTime now = LocalDateTime.now();
        when(promotionRepository.lockById(7)).thenReturn(Optional.of(
                voucher(7, Promotion.ORDER_VOUCHER, now.minusDays(10), now.minusDays(1), null)));
        Map<String, Object> req = request(List.of(line(10, 2)));
        req.put("promotionId", 7);

        ApiException ex = createFails(req);

        assertEquals(400, ex.status);
        assertEquals("PROMOTION_UNAVAILABLE", ex.code);
        assertEquals("Mã giảm giá hiện không khả dụng.", ex.getMessage());
    }

    @Test
    @DisplayName("UTC-FB-025: Voucher usage limit reached (PROMOTION_LIMIT)")
    void createOrder_voucherUsageLimitReached_promotionLimit() {
        stubVariant(variantRow(200_000L, 10));
        LocalDateTime now = LocalDateTime.now();
        when(promotionRepository.lockById(7)).thenReturn(Optional.of(
                voucher(7, Promotion.ORDER_VOUCHER, now.minusDays(1), now.plusDays(1), 50)));
        when(promotionRepository.countUsage(7)).thenReturn(50);
        Map<String, Object> req = request(List.of(line(10, 2)));
        req.put("promotionId", 7);

        ApiException ex = createFails(req);

        assertEquals(400, ex.status);
        assertEquals("PROMOTION_LIMIT", ex.code);
        assertEquals("Mã giảm giá đã hết lượt sử dụng.", ex.getMessage());
    }

    @Test
    @DisplayName("UTC-FB-028: Shipping fee above 10,000,000 (SHIPPING_FEE)")
    void createOrder_shippingFeeAboveTenMillion_rejected() {
        stubVariant(variantRow(200_000L, 10));
        Map<String, Object> req = request(List.of(line(10, 1)));
        req.put("shippingFee", 10_000_001);

        ApiException ex = createFails(req);

        assertEquals(400, ex.status);
        assertEquals("SHIPPING_FEE", ex.code);
        assertEquals("Phí vận chuyển phải từ 0 đến 10.000.000 ₫.", ex.getMessage());
    }

    @Test
    @DisplayName("UTC-FB-029: Family member discount above 10% (DISCOUNT)")
    void createOrder_familyMemberDiscountOverTenPercent_rejected() {
        when(sessionAccess.current()).thenReturn(account(3, "FAMILY_MEMBER"));
        stubVariant(variantRow(200_000L, 10));
        Map<String, Object> req = request(List.of(line(10, 1)));
        req.put("manualDiscount", 20_001);

        ApiException ex = createFails(req);

        assertEquals(400, ex.status);
        assertEquals("DISCOUNT", ex.code);
        assertEquals("Thành viên gia đình chỉ được giảm tối đa 10% tổng tiền hàng.", ex.getMessage());
    }

    @Test
    @DisplayName("UTC-FB-030: Customer name of 101 characters (CUSTOMER_NAME)")
    void createOrder_customerName101Chars_rejected() {
        Map<String, Object> req = request(List.of(line(10, 1)));
        req.put("customerName", "A".repeat(101));

        ApiException ex = createFails(req);

        assertEquals(400, ex.status);
        assertEquals("CUSTOMER_NAME", ex.code);
        assertEquals("Họ tên người nhận tối đa 100 ký tự.", ex.getMessage());
    }

    @Test
    @DisplayName("UTC-FB-051: Customer name with digits (CUSTOMER_NAME)")
    void createOrder_customerNameWithDigits_rejected() {
        Map<String, Object> req = request(List.of(line(10, 1)));
        req.put("customerName", "Nguyen 123");

        ApiException ex = createFails(req);

        assertEquals(400, ex.status);
        assertEquals("CUSTOMER_NAME", ex.code);
        assertEquals("Họ tên người nhận chỉ gồm chữ cái (ít nhất 2 chữ), không có số hay ký hiệu.", ex.getMessage());
    }

    @Test
    @DisplayName("UTC-FB-052: Vietnamese name with dot and hyphen is accepted")
    void createOrder_vietnameseNameWithPunctuation_accepted() {
        stubVariant(variantRow(200_000L, 10));
        Map<String, Object> req = request(List.of(line(10, 1)));
        req.put("customerName", "Lê Thị-Ánh N.");

        FacebookOrderResponse res = service.createOrderFromFacebook(toReq(req));

        assertEquals("Lê Thị-Ánh N.", res.deliveryName());
    }

    @Test
    @DisplayName("UTC-FB-053: Address without any letter (CUSTOMER_ADDRESS)")
    void createOrder_addressWithoutLetters_rejected() {
        Map<String, Object> req = request(List.of(line(10, 1)));
        req.put("customerAddress", "12/3, 45");

        ApiException ex = createFails(req);

        assertEquals(400, ex.status);
        assertEquals("CUSTOMER_ADDRESS", ex.code);
        assertEquals("Địa chỉ giao hàng phải có số nhà, tên đường hoặc thôn/xóm.", ex.getMessage());
    }

    // ===== checkAddress =====

    @Test
    @DisplayName("UTC-FB-031: Blank address check (ADDRESS_REQUIRED)")
    void checkAddress_blank_addressRequired() {
        ApiException ex = assertThrows(ApiException.class, () -> service.checkAddress("  "));

        assertEquals(400, ex.status);
        assertEquals("ADDRESS_REQUIRED", ex.code);
        assertEquals("Vui lòng nhập địa chỉ giao hàng.", ex.getMessage());
        verify(geo, never()).lookup(any());
    }

    @Test
    @DisplayName("UTC-FB-032: Address found returns the place")
    void checkAddress_found_returnsPlace() {
        when(geo.lookup("12 Nguyễn Trãi, Hà Nội")).thenReturn(new GeoClient.Lookup(Optional.of(
                new GeoClient.Place("12 Nguyễn Trãi, Thanh Xuân, Hà Nội", 21.0, 105.8, GeoClient.Precision.HOUSE)),
                false));

        AddressCheckResponse res = service.checkAddress(" 12 Nguyễn Trãi, Hà Nội ");

        assertEquals("FOUND", res.status());
        assertEquals("HOUSE", res.precision());
        assertEquals("12 Nguyễn Trãi, Thanh Xuân, Hà Nội", res.matchedAddress());
        assertEquals(21.0, res.lat().doubleValue());
        assertEquals(105.8, res.lng().doubleValue());
    }

    @Test
    @DisplayName("UTC-FB-033: Address not found")
    void checkAddress_notFound_returnsNotFound() {
        when(geo.lookup("Số 999 Đường Không Tồn Tại")).thenReturn(new GeoClient.Lookup(Optional.empty(), false));

        AddressCheckResponse res = service.checkAddress("Số 999 Đường Không Tồn Tại");

        assertEquals(AddressCheckResponse.of("NOT_FOUND"), res);
    }

    // ===== processWebhookPayload =====

    private static Map<String, Object> textEvent(String senderId, String mid, String text) {
        Map<String, Object> messaging = new HashMap<>();
        messaging.put("sender", Map.of("id", senderId));
        messaging.put("recipient", Map.of("id", PAGE_ID));
        messaging.put("message", Map.of("mid", mid, "text", text));
        Map<String, Object> entry = new HashMap<>();
        entry.put("id", PAGE_ID);
        entry.put("messaging", List.of(messaging));
        Map<String, Object> payload = new HashMap<>();
        payload.put("object", "page");
        payload.put("entry", List.of(entry));
        return payload;
    }

    @Test
    @DisplayName("UTC-FB-034: Customer text is saved to the conversation")
    void processWebhookPayload_customerText_savedToConversation() {
        ReflectionTestUtils.setField(service, "pageId", PAGE_ID);

        service.processWebhookPayload(textEvent("24681357913579", "m_1", "Áo còn size L không?"));

        Collection<Map<String, Object>> convs = new ArrayList<>(service.getConversations());
        assertEquals(1, convs.size());
        Map<String, Object> conv = convs.iterator().next();
        assertEquals("24681357913579", conv.get("psid"));
        assertEquals("Khách FB #913579", conv.get("name"));
        assertEquals("Áo còn size L không?", conv.get("lastMessage"));
        assertEquals(1, conv.get("unreadCount"));
        List<Map<String, Object>> msgs = service.getRecentMessages();
        assertEquals(1, msgs.size());
        assertEquals("m_1", msgs.get(0).get("mid"));
        assertEquals("CUSTOMER", msgs.get(0).get("from"));
    }

    @Test
    @DisplayName("UTC-FB-035: Message sent by the page itself is ignored")
    void processWebhookPayload_messageFromPageItself_ignored() {
        ReflectionTestUtils.setField(service, "pageId", PAGE_ID);

        service.processWebhookPayload(textEvent(PAGE_ID, "m_2", "Shop chào bạn"));

        assertTrue(service.getConversations().isEmpty());
        assertTrue(service.getRecentMessages().isEmpty());
    }

    // ===== sendMessageToCustomerWithDetails =====

    @Test
    @DisplayName("UTC-FB-050: Send message without a page token returns an error")
    void sendMessage_noPageToken_returnsError() {
        ReflectionTestUtils.setField(service, "pageToken", "");

        Map<String, Object> res = service.sendMessageToCustomerWithDetails("psid_1", "Xin chào");

        assertFalse((Boolean) res.get("success"));
        assertEquals("Chưa cấu hình Facebook Page Token trên hệ thống.", res.get("error"));
    }
}
