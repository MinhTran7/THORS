package com.thors.module.order;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.thors.module.address.repository.AddressRepository;
import com.thors.module.cart.repository.CartRepository;
import com.thors.module.notification.repository.NotificationRepository;
import com.thors.module.notification.service.NotificationPublisher;
import com.thors.module.notification.service.NotificationTypes;
import com.thors.module.order.client.GhnClient;
import com.thors.module.order.client.OsmGeocoder;
import com.thors.module.order.client.OsrmRouter;
import com.thors.module.order.controller.CheckoutController;
import com.thors.module.order.service.GhnShippingService;
import com.thors.module.order.dto.CreateOrderRequest;
import com.thors.module.order.repository.CheckoutRepository;
import com.thors.module.order.repository.OrderRepository;
import com.thors.module.order.repository.OrderRepository.Due;
import com.thors.module.order.service.CheckoutService;
import com.thors.module.order.service.OrderScheduler;
import com.thors.module.order.service.OrderMailService;
import com.thors.module.order.service.OrderService;
import com.thors.module.order.service.ShippingFeeService;
import com.thors.module.promotion.entity.Promotion;
import com.thors.module.promotion.repository.PromotionRepository;
import com.thors.module.promotion.dto.SalePrice;
import com.thors.module.promotion.service.PricingService;
import com.thors.module.warehouse.repository.WarehouseStore;
import com.thors.security.SessionUser;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalDouble;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.ResponseEntity;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.server.ResponseStatusException;

/**
 * Unit test theo sơ đồ tuần tự "THORS_Order_PlaceOrder_v5.drawio" (Place Order: Buy Now / Checkout from
 * Cart), sheet "PlaceOrder" của Report-5.1_Unit Test (UTC-PO-001..051).
 *
 * <p>Mỗi nhóm @Nested ứng với một khung alt / opt / loop trong sơ đồ; tên nhóm ghi số bước tương ứng. Phần
 * giao diện (bước 1–12: ShopProductPage, CartPage, CheckoutPage, sessionStorage) là frontend nên không nằm
 * trong unit test backend.
 */
@DisplayName("Place Order (theo sơ đồ v5) Unit Test")
class PlaceOrderFlowUnitTest {
    private static final int USER_ID = 10;
    private static final int ORDER_ID = 77;

    private CheckoutRepository checkout;
    private CartRepository carts;
    private AddressRepository addresses;
    private PromotionRepository promotions;
    private PricingService pricing;
    private OrderService orderService;
    private ShippingFeeService shippingFees;
    private CheckoutService service;

    @BeforeEach
    void setUp() {
        checkout = mock(CheckoutRepository.class);
        carts = mock(CartRepository.class);
        addresses = mock(AddressRepository.class);
        promotions = mock(PromotionRepository.class);
        pricing = mock(PricingService.class);
        orderService = mock(OrderService.class);
        // Phí ship: test không gọi GHN/OSM, mặc định coi như giao trong bán kính miễn phí (0đ).
        // Nhóm "Phí vận chuyển" (UTC-PO-052..) đổi lại phí trả về bằng shipFee(...)
        shippingFees = mock(ShippingFeeService.class);
        when(shippingFees.quote(any(), any(), any()))
                .thenReturn(new ShippingFeeService.Quote(BigDecimal.ZERO, ShippingFeeService.SOURCE_SELF, 0.0, 5.0));
        service = new CheckoutService(checkout, carts, addresses, promotions, pricing, orderService, shippingFees);

        // Không có giảm giá theo sản phẩm: giá bán = giá gốc
        when(pricing.quote(anyInt(), any())).thenAnswer(inv -> notDiscounted(inv.<BigDecimal>getArgument(1)));
        // Biến thể 7: Áo thun M/Đen 150.000, tồn 2. Biến thể 8: Quần jean 30/Xanh 300.000, tồn 5.
        when(checkout.findDetailForOrder(7)).thenReturn(variant(7, 3, "Áo thun", "M", "Đen", "150000", 2, true));
        when(checkout.findDetailForOrder(8)).thenReturn(variant(8, 4, "Quần jean", "30", "Xanh", "300000", 5, true));
        // insertOrder luôn trả orderId = 77
        when(checkout.insertOrder(anyString(), anyInt(), anyString(), anyString(), anyString(),
                any(), any(), any(), anyString(), any(), any(), any())).thenReturn(ORDER_ID);
    }

    // ------------------------------------------------------------------ helpers

    private static Map<String, Object> variant(int detailId, int productId, String name, String size, String color,
            String price, int stock, boolean available) {
        Map<String, Object> m = new HashMap<>();
        m.put("detailId", detailId);
        m.put("productId", productId);
        m.put("productName", name);
        m.put("size", size);
        m.put("color", color);
        m.put("price", new BigDecimal(price));
        m.put("stock", stock);
        m.put("available", available);
        return m;
    }

    /** Giá bán (SalePrice) khi sản phẩm không có giảm giá: giá bán = giá gốc, không gắn khuyến mãi. */
    private static SalePrice notDiscounted(BigDecimal price) {
        return new SalePrice(price, price, null);
    }

    private static SalePrice notDiscounted(String price) {
        return notDiscounted(new BigDecimal(price));
    }

    private static CreateOrderRequest.ShippingAddressInput newAddress(String name, String phone) {
        return new CreateOrderRequest.ShippingAddressInput(name, phone, "Hà Nội", "Phường Láng", "12 Chùa Láng");
    }

    private static CreateOrderRequest.ShippingAddressInput newAddress() {
        return newAddress("Nguyen Van A", "0912345678");
    }

    private static CreateOrderRequest.Item item(Integer variantId, Integer qty) {
        return new CreateOrderRequest.Item(variantId, qty);
    }

    /** Buy Now: items + địa chỉ nhập mới. */
    private static CreateOrderRequest buyNow(String payment, Integer promotionId, CreateOrderRequest.Item... items) {
        return new CreateOrderRequest(null, newAddress(), payment, null, null, List.of(items), promotionId);
    }

    /** Checkout from Cart: cartItemIds + địa chỉ nhập mới. */
    private static CreateOrderRequest fromCart(Integer... cartItemIds) {
        return new CreateOrderRequest(null, newAddress(), "COD", null, List.of(cartItemIds), null, null);
    }

    private Map<String, Object> place(CreateOrderRequest request) {
        return service.placeOrder(USER_ID, request);
    }

    /** Bước 36: throw IllegalArgumentException với đúng thông báo, và không có đơn nào được ghi. */
    private void rejected(String message, CreateOrderRequest request) {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> place(request));
        assertEquals(message, e.getMessage());
        verify(checkout, never()).insertOrder(anyString(), anyInt(), any(), any(), any(),
                any(), any(), any(), any(), any(), any(), any());
        verify(checkout, never()).insertItem(anyInt(), anyInt(), anyInt(), any(), any(), any(), any());
    }

    /** Bắt các tham số insertOrder: [0]=orderNumber … [11]=promotionDiscount. */
    private record Inserted(String orderNumber, String name, String phone, String address, BigDecimal items,
            BigDecimal shipping, BigDecimal total, String payment, Integer promotionId, String promotionName,
            BigDecimal discount) {}

    private Inserted inserted() {
        var number = ArgumentCaptor.forClass(String.class);
        var name = ArgumentCaptor.forClass(String.class);
        var phone = ArgumentCaptor.forClass(String.class);
        var address = ArgumentCaptor.forClass(String.class);
        var items = ArgumentCaptor.forClass(BigDecimal.class);
        var shipping = ArgumentCaptor.forClass(BigDecimal.class);
        var total = ArgumentCaptor.forClass(BigDecimal.class);
        var payment = ArgumentCaptor.forClass(String.class);
        var promoId = ArgumentCaptor.forClass(Integer.class);
        var promoName = ArgumentCaptor.forClass(String.class);
        var discount = ArgumentCaptor.forClass(BigDecimal.class);
        verify(checkout).insertOrder(number.capture(), eq(USER_ID), name.capture(), phone.capture(), address.capture(),
                items.capture(), shipping.capture(), total.capture(), payment.capture(), promoId.capture(),
                promoName.capture(), discount.capture());
        return new Inserted(number.getValue(), name.getValue(), phone.getValue(), address.getValue(), items.getValue(),
                shipping.getValue(), total.getValue(), payment.getValue(), promoId.getValue(), promoName.getValue(),
                discount.getValue());
    }

    private static void money(String expected, BigDecimal actual) {
        assertEquals(0, new BigDecimal(expected).compareTo(actual), "mong đợi " + expected + " nhưng là " + actual);
    }

    /** Voucher theo đơn: id 5, đang chạy (hôm qua -> ngày mai). */
    private static Promotion voucher(String type, String value, String minOrder, Integer usageLimit, String status,
            LocalDateTime start, LocalDateTime end) {
        // Cùng quy tắc với migration 2026-11-25: có đơn tối thiểu là mã giảm giá online, không có là giảm giá sản phẩm
        String promotionType = new BigDecimal(minOrder).signum() > 0 ? Promotion.ORDER_VOUCHER : Promotion.PRODUCT_DISCOUNT;
        return new Promotion(5, promotionType, "Giảm đơn", null, type, new BigDecimal(value),
                new BigDecimal(minOrder), null, usageLimit, 0, List.of(), start, end, status);
    }

    private static Promotion voucher(String type, String value, String minOrder) {
        LocalDateTime now = LocalDateTime.now();
        return voucher(type, value, minOrder, null, "ACTIVE", now.minusDays(1), now.plusDays(1));
    }

    // ================================================================== alt [no session] / [logged in] (13-15, 37, 70)

    @Nested
    @DisplayName("CheckoutController - alt [no session] / [logged in] (bước 13, 14, 15, 37, 70)")
    class Controller {
        private CheckoutService checkoutService;
        private CheckoutController controller;
        private final CreateOrderRequest request = buyNow("COD", null, item(7, 1));

        @BeforeEach
        void setUpController() {
            checkoutService = mock(CheckoutService.class);
            controller = new CheckoutController(checkoutService);
        }

        @AfterEach
        void clearSession() {
            SecurityContextHolder.clearContext();
        }

        private void login(Object principal) {
            SecurityContextHolder.getContext()
                    .setAuthentication(new UsernamePasswordAuthenticationToken(principal, null, List.of()));
        }

        @Test
        @DisplayName("UTC-PO-001: chưa đăng nhập / hết phiên -> 401 'Vui lòng đăng nhập.'")
        void po001() {
            ResponseStatusException e = assertThrows(ResponseStatusException.class, () -> controller.placeOrder(request));
            assertEquals(401, e.getStatusCode().value());
            assertEquals("Vui lòng đăng nhập.", e.getReason());
            verifyNoInteractions(checkoutService);
        }

        @Test
        @DisplayName("UTC-PO-002: phiên không phải SessionUser (anonymousUser) -> 401")
        void po002() {
            login("anonymousUser");
            ResponseStatusException e = assertThrows(ResponseStatusException.class, () -> controller.placeOrder(request));
            assertEquals(401, e.getStatusCode().value());
            verifyNoInteractions(checkoutService);
        }

        @Test
        @DisplayName("UTC-PO-003: đã đăng nhập -> gọi placeOrder(userId=10, request) và trả 201")
        void po003() {
            login(new SessionUser(USER_ID, 0, "hash", "CUSTOMER"));
            Map<String, Object> body = Map.of("id", ORDER_ID, "orderNumber", "ORD-20261123-ABC123");
            when(checkoutService.placeOrder(USER_ID, request)).thenReturn(body);

            ResponseEntity<Map<String, Object>> response = controller.placeOrder(request);

            assertEquals(201, response.getStatusCode().value());
            assertEquals(body, response.getBody());
            verify(checkoutService).placeOrder(USER_ID, request);
        }

        @Test
        @DisplayName("UTC-PO-004: service ném IllegalArgumentException -> 400 {message}")
        void po004() {
            ResponseEntity<Map<String, String>> response =
                    controller.handleValidationError(new IllegalArgumentException("Số lượng phải lớn hơn 0."));

            assertEquals(400, response.getStatusCode().value());
            assertEquals(Map.of("message", "Số lượng phải lớn hơn 0."), response.getBody());
        }
    }

    // ================================================================== opt [shippingAddressId is given] (16-19)

    @Nested
    @DisplayName("placeOrder - opt [shippingAddressId is given] / địa chỉ nhập mới (bước 16-19)")
    class Receiver {
        @Test
        @DisplayName("UTC-PO-005: chọn địa chỉ đã lưu id=3 -> findOne(10, 3), người nhận lấy từ địa chỉ đó")
        void po005() {
            when(addresses.findOne(USER_ID, 3)).thenReturn(Map.of("recipientName", "Tran Thi B", "phone", "0987654321",
                    "addressDetail", "5 Kim Mã", "wardName", "Phường Kim Mã", "provinceName", "Hà Nội"));
            var request = new CreateOrderRequest(3, null, "COD", null, null, List.of(item(7, 1)), null);

            place(request);

            verify(addresses).findOne(USER_ID, 3);
            Inserted o = inserted();
            assertEquals("Tran Thi B", o.name());
            assertEquals("0987654321", o.phone());
            assertEquals("5 Kim Mã, Phường Kim Mã, Hà Nội", o.address());
        }

        @Test
        @DisplayName("UTC-PO-006: địa chỉ đã lưu không tồn tại / không thuộc khách (id=99) -> lỗi")
        void po006() {
            when(addresses.findOne(USER_ID, 99)).thenReturn(null);
            rejected("Địa chỉ nhận hàng không hợp lệ.",
                    new CreateOrderRequest(99, null, "COD", null, null, List.of(item(7, 1)), null));
        }

        @Test
        @DisplayName("UTC-PO-007: không chọn địa chỉ đã lưu, cũng không nhập địa chỉ mới -> lỗi")
        void po007() {
            rejected("Vui lòng chọn địa chỉ nhận hàng.",
                    new CreateOrderRequest(null, null, "COD", null, null, List.of(item(7, 1)), null));
            verifyNoInteractions(addresses);
        }

        @Test
        @DisplayName("UTC-PO-008: địa chỉ mới để trống họ tên người nhận -> lỗi")
        void po008() {
            rejected("Vui lòng nhập họ tên người nhận.",
                    new CreateOrderRequest(null, newAddress("   ", "0912345678"), "COD", null, null,
                            List.of(item(7, 1)), null));
        }

        @Test
        @DisplayName("UTC-PO-009: số điện thoại +84912345678 đã có sẵn của khách (tài khoản / địa chỉ cũ) -> được chấp nhận")
        void po009() {
            // Số +84… chỉ được dùng khi đã có sẵn; số nhập mới phải dạng 0xxxxxxxxx
            when(addresses.knownPhones(USER_ID)).thenReturn(List.of("+84912345678"));
            place(new CreateOrderRequest(null, newAddress("Nguyen Van A", "+84912345678"), "COD", null, null,
                    List.of(item(7, 1)), null));
            assertEquals("+84912345678", inserted().phone());
        }

        @Test
        @DisplayName("UTC-PO-010: số điện thoại chỉ có 9 chữ số (091234567) -> lỗi")
        void po010() {
            rejected("Số điện thoại gồm 10 chữ số, bắt đầu bằng 0 (ví dụ 0912345678).",
                    new CreateOrderRequest(null, newAddress("Nguyen Van A", "091234567"), "COD", null, null,
                            List.of(item(7, 1)), null));
        }

        @Test
        @DisplayName("UTC-PO-011: họ tên người nhận dài 31 ký tự (tối đa 30) -> lỗi")
        void po011() {
            rejected("Họ tên người nhận tối đa 30 ký tự.",
                    new CreateOrderRequest(null, newAddress("A".repeat(31), "0912345678"), "COD", null, null,
                            List.of(item(7, 1)), null));
        }
    }

    // ================================================================== alt [cartItemIds] / [items] (20-31)

    @Nested
    @DisplayName("placeOrder - alt [Checkout from Cart] loop [each cartItemId] (bước 20-27, 67-68)")
    class FromCart {
        @Test
        @DisplayName("UTC-PO-012: giỏ có 2 món (id 5, 6) -> đọc từng món, ghi 2 dòng đơn, xóa 2 món khỏi giỏ")
        void po012() {
            when(carts.findItem(USER_ID, 5)).thenReturn(Map.of("detailId", 7, "quantity", 1));
            when(carts.findItem(USER_ID, 6)).thenReturn(Map.of("detailId", 8, "quantity", 2));

            place(fromCart(5, 6));

            verify(checkout).findDetailForOrder(7);
            verify(checkout).findDetailForOrder(8);
            verify(checkout).insertItem(ORDER_ID, 7, 1, notDiscounted("150000"), "Áo thun", "M", "Đen");
            verify(checkout).insertItem(ORDER_ID, 8, 2, notDiscounted("300000"), "Quần jean", "30", "Xanh");
            verify(carts).deleteItem(USER_ID, 5);
            verify(carts).deleteItem(USER_ID, 6);
            money("750000", inserted().total());
        }

        @Test
        @DisplayName("UTC-PO-013: cartItemIds bị trùng [5, 5] -> chỉ xử lý 1 lần")
        void po013() {
            when(carts.findItem(USER_ID, 5)).thenReturn(Map.of("detailId", 7, "quantity", 1));

            place(fromCart(5, 5));

            verify(carts, times(1)).findItem(USER_ID, 5);
            verify(checkout, times(1)).insertItem(anyInt(), anyInt(), anyInt(), any(), any(), any(), any());
            verify(carts, times(1)).deleteItem(USER_ID, 5);
        }

        @Test
        @DisplayName("UTC-PO-014: món không còn trong giỏ (findItem trả null) -> lỗi, không xóa giỏ")
        void po014() {
            when(carts.findItem(USER_ID, 5)).thenReturn(null);
            rejected("Có sản phẩm không còn trong giỏ hàng.", fromCart(5));
            verify(carts, never()).deleteItem(anyInt(), anyInt());
        }

        @Test
        @DisplayName("UTC-PO-015: cartItemId = 0 -> lỗi mã không hợp lệ")
        void po015() {
            rejected("Mã sản phẩm trong giỏ không hợp lệ.", fromCart(0));
            verify(carts, never()).findItem(anyInt(), anyInt());
        }
    }

    @Nested
    @DisplayName("placeOrder - alt [Buy Now] loop [each item] (bước 28-31)")
    class BuyNow {
        @Test
        @DisplayName("UTC-PO-016: mua ngay 2 biến thể (7 x1, 8 x1) -> đọc từng biến thể, tổng 450.000")
        void po016() {
            place(buyNow("COD", null, item(7, 1), item(8, 1)));

            verify(checkout).findDetailForOrder(7);
            verify(checkout).findDetailForOrder(8);
            money("450000", inserted().items());
            verifyNoInteractions(carts);
        }

        @Test
        @DisplayName("UTC-PO-017: productVariantId = null -> lỗi biến thể không hợp lệ")
        void po017() {
            rejected("Biến thể sản phẩm không hợp lệ.", buyNow("COD", null, item(null, 1)));
        }

        @Test
        @DisplayName("UTC-PO-018: không tìm thấy sản phẩm (findDetailForOrder trả null) -> lỗi")
        void po018() {
            when(checkout.findDetailForOrder(9)).thenReturn(null);
            rejected("Không tìm thấy sản phẩm.", buyNow("COD", null, item(9, 1)));
        }

        @Test
        @DisplayName("UTC-PO-019: sản phẩm không bán online -> lỗi")
        void po019() {
            when(checkout.findDetailForOrder(7)).thenReturn(variant(7, 3, "Áo thun", "M", "Đen", "150000", 2, false));
            rejected("\"Áo thun\" hiện không được bán online.", buyNow("COD", null, item(7, 1)));
        }

        @Test
        @DisplayName("UTC-PO-020: số lượng 3 > tồn kho 2 -> lỗi hết hàng")
        void po020() {
            rejected("\"Áo thun\" chỉ còn 2 sản phẩm trong kho.", buyNow("COD", null, item(7, 3)));
        }

        @Test
        @DisplayName("UTC-PO-021: số lượng 2 = tồn kho 2 -> đặt được")
        void po021() {
            place(buyNow("COD", null, item(7, 2)));
            verify(checkout).insertItem(ORDER_ID, 7, 2, notDiscounted("150000"), "Áo thun", "M", "Đen");
        }

        @Test
        @DisplayName("UTC-PO-022: gửi cả cartItemIds lẫn items -> lỗi")
        void po022() {
            rejected("Đơn hàng chưa có sản phẩm nào.",
                    new CreateOrderRequest(null, newAddress(), "COD", null, List.of(5), List.of(item(7, 1)), null));
        }

        @Test
        @DisplayName("UTC-PO-023: không gửi cartItemIds cũng không gửi items -> lỗi")
        void po023() {
            rejected("Đơn hàng chưa có sản phẩm nào.",
                    new CreateOrderRequest(null, newAddress(), "COD", null, List.of(), List.of(), null));
        }
    }

    // ================================================================== opt [promotionId is given] (32-35)

    @Nested
    @DisplayName("placeOrder - opt [promotionId is given] (bước 32-35)")
    class PromotionStep {
        @Test
        @DisplayName("UTC-PO-024: voucher giảm 50.000, đơn 300.000 -> tổng 250.000, lưu khuyến mãi vào đơn")
        void po024() {
            when(promotions.lockById(5)).thenReturn(Optional.of(voucher("FIXED", "50000", "200000")));

            Map<String, Object> result = place(buyNow("COD", 5, item(7, 2)));

            Inserted o = inserted();
            money("300000", o.items());
            money("50000", o.discount());
            money("250000", o.total());
            assertEquals(Integer.valueOf(5), o.promotionId());
            assertEquals("Giảm đơn", o.promotionName());
            money("50000", (BigDecimal) result.get("discountAmount"));
            assertEquals("Giảm đơn", result.get("promotionName"));
        }

        @Test
        @DisplayName("UTC-PO-025: voucher giảm 10% đơn 300.000 -> giảm 30.000")
        void po025() {
            when(promotions.lockById(5)).thenReturn(Optional.of(voucher("PERCENT", "10", "100000")));
            place(buyNow("COD", 5, item(7, 2)));
            money("30000", inserted().discount());
        }

        @Test
        @DisplayName("UTC-PO-026: khuyến mãi không tồn tại -> lỗi")
        void po026() {
            when(promotions.lockById(5)).thenReturn(Optional.empty());
            rejected("Khuyến mãi không tồn tại.", buyNow("COD", 5, item(7, 1)));
        }

        @Test
        @DisplayName("UTC-PO-027: chọn mã giảm giá theo sản phẩm (minOrderValue = 0) -> lỗi")
        void po027() {
            when(promotions.lockById(5)).thenReturn(Optional.of(voucher("FIXED", "50000", "0")));
            rejected("Giảm giá sản phẩm được áp dụng tự động, không cần chọn mã.", buyNow("COD", 5, item(7, 1)));
        }

        @Test
        @DisplayName("UTC-PO-028: khuyến mãi đang tạm dừng (status INACTIVE) -> lỗi")
        void po028() {
            LocalDateTime now = LocalDateTime.now();
            when(promotions.lockById(5)).thenReturn(Optional.of(
                    voucher("FIXED", "50000", "100000", null, "INACTIVE", now.minusDays(1), now.plusDays(1))));
            rejected("Khuyến mãi hiện không khả dụng.", buyNow("COD", 5, item(7, 1)));
        }

        @Test
        @DisplayName("UTC-PO-029: khuyến mãi đã hết hạn (endDate là hôm qua) -> lỗi")
        void po029() {
            LocalDateTime now = LocalDateTime.now();
            when(promotions.lockById(5)).thenReturn(Optional.of(
                    voucher("FIXED", "50000", "100000", null, "ACTIVE", now.minusDays(10), now.minusDays(1))));
            rejected("Khuyến mãi hiện không khả dụng.", buyNow("COD", 5, item(7, 1)));
        }

        @Test
        @DisplayName("UTC-PO-030: khuyến mãi chưa bắt đầu (startDate là ngày mai) -> lỗi")
        void po030() {
            LocalDateTime now = LocalDateTime.now();
            when(promotions.lockById(5)).thenReturn(Optional.of(
                    voucher("FIXED", "50000", "100000", null, "ACTIVE", now.plusDays(1), now.plusDays(10))));
            rejected("Khuyến mãi hiện không khả dụng.", buyNow("COD", 5, item(7, 1)));
        }

        @Test
        @DisplayName("UTC-PO-031: đã dùng 10/10 lượt -> lỗi hết lượt")
        void po031() {
            LocalDateTime now = LocalDateTime.now();
            when(promotions.lockById(5)).thenReturn(Optional.of(
                    voucher("FIXED", "50000", "100000", 10, "ACTIVE", now.minusDays(1), now.plusDays(1))));
            when(promotions.countUsage(5)).thenReturn(10);
            rejected("Khuyến mãi đã hết lượt sử dụng.", buyNow("COD", 5, item(7, 1)));
        }

        @Test
        @DisplayName("UTC-PO-032: đã dùng 9/10 lượt -> vẫn áp dụng được")
        void po032() {
            LocalDateTime now = LocalDateTime.now();
            when(promotions.lockById(5)).thenReturn(Optional.of(
                    voucher("FIXED", "50000", "100000", 10, "ACTIVE", now.minusDays(1), now.plusDays(1))));
            when(promotions.countUsage(5)).thenReturn(9);
            place(buyNow("COD", 5, item(7, 1)));
            assertEquals(Integer.valueOf(5), inserted().promotionId());
        }

        @Test
        @DisplayName("UTC-PO-033: đơn 300.000 < tối thiểu 300.001 -> lỗi chưa đạt giá trị tối thiểu")
        void po033() {
            when(promotions.lockById(5)).thenReturn(Optional.of(voucher("FIXED", "50000", "300001")));
            rejected("Đơn hàng chưa đạt giá trị tối thiểu để áp dụng khuyến mãi.", buyNow("COD", 5, item(7, 2)));
        }

        @Test
        @DisplayName("UTC-PO-034: đơn 300.000 = tối thiểu 300.000 -> áp dụng được")
        void po034() {
            when(promotions.lockById(5)).thenReturn(Optional.of(voucher("FIXED", "50000", "300000")));
            place(buyNow("COD", 5, item(7, 2)));
            money("250000", inserted().total());
        }

        @Test
        @DisplayName("UTC-PO-035: mức giảm 500.000 lớn hơn tiền hàng 300.000 -> chỉ giảm 300.000, tổng = 0")
        void po035() {
            when(promotions.lockById(5)).thenReturn(Optional.of(voucher("FIXED", "500000", "1")));
            place(buyNow("COD", 5, item(7, 2)));
            Inserted o = inserted();
            money("300000", o.discount());
            money("0", o.total());
        }
    }

    // ================================================================== calculate total, insertOrder, insertItem (39-45)

    @Nested
    @DisplayName("placeOrder - calculate total, insertOrder, loop insertItem (bước 39-45)")
    class Insert {
        @Test
        @DisplayName("UTC-PO-036: sản phẩm đang giảm giá còn 120.000 -> dòng đơn dùng giá giảm, tổng 240.000")
        void po036() {
            // Khuyến mãi sản phẩm id 9: giá gốc 150.000 -> giá bán 120.000
            SalePrice sale = new SalePrice(new BigDecimal("150000"), new BigDecimal("120000"), 9);
            when(pricing.quote(eq(3), any())).thenReturn(sale);

            place(buyNow("COD", null, item(7, 2)));

            verify(checkout).insertItem(ORDER_ID, 7, 2, sale, "Áo thun", "M", "Đen");
            Inserted o = inserted();
            money("240000", o.items());
            money("0", o.shipping());
            money("240000", o.total());
            assertTrue(o.orderNumber().matches("ORD-\\d{8}-[0-9A-F]{6}"));
        }

        @Test
        @DisplayName("UTC-PO-037: paymentMethod 'online' (viết thường) -> lưu là ONLINE")
        void po037() {
            place(buyNow("online", null, item(7, 1)));
            assertEquals("ONLINE", inserted().payment());
        }

        @Test
        @DisplayName("UTC-PO-038: paymentMethod 'BANK' -> lưu là COD")
        void po038() {
            place(buyNow("BANK", null, item(7, 1)));
            assertEquals("COD", inserted().payment());
        }

        @Test
        @DisplayName("UTC-PO-039: mã đơn bị trùng lần đầu -> sinh mã mới và ghi lại thành công")
        void po039() {
            when(checkout.insertOrder(anyString(), anyInt(), anyString(), anyString(), anyString(),
                    any(), any(), any(), anyString(), any(), any(), any()))
                    .thenThrow(new DuplicateKeyException("duplicate order_number"))
                    .thenReturn(ORDER_ID);

            Map<String, Object> result = place(buyNow("COD", null, item(7, 1)));

            var numbers = ArgumentCaptor.forClass(String.class);
            verify(checkout, times(2)).insertOrder(numbers.capture(), anyInt(), anyString(), anyString(), anyString(),
                    any(), any(), any(), anyString(), any(), any(), any());
            assertNotEquals(numbers.getAllValues().get(0), numbers.getAllValues().get(1));
            assertEquals(ORDER_ID, result.get("id"));
        }

        @Test
        @DisplayName("UTC-PO-040: mã đơn trùng cả 3 lần -> ném DuplicateKeyException, không ghi dòng đơn")
        void po040() {
            when(checkout.insertOrder(anyString(), anyInt(), anyString(), anyString(), anyString(),
                    any(), any(), any(), anyString(), any(), any(), any()))
                    .thenThrow(new DuplicateKeyException("duplicate order_number"));

            assertThrows(DuplicateKeyException.class, () -> place(buyNow("COD", null, item(7, 1))));

            verify(checkout, times(3)).insertOrder(anyString(), anyInt(), anyString(), anyString(), anyString(),
                    any(), any(), any(), anyString(), any(), any(), any());
            verify(checkout, never()).insertItem(anyInt(), anyInt(), anyInt(), any(), any(), any(), any());
        }
    }

    // ================================================================== opt [paymentMethod = ONLINE] (46-47)

    @Nested
    @DisplayName("placeOrder - opt [paymentMethod = ONLINE] (bước 46-47)")
    class PaymentDeadline {
        @Test
        @DisplayName("UTC-PO-041: thanh toán ONLINE -> setPaymentDeadline(orderId, 10), trả paymentHoldMinutes = 10")
        void po041() {
            Map<String, Object> result = place(buyNow("ONLINE", null, item(7, 1)));
            verify(checkout).setPaymentDeadline(ORDER_ID, 10);
            assertEquals(10, result.get("paymentHoldMinutes"));
        }

        @Test
        @DisplayName("UTC-PO-042: thanh toán COD -> không đặt hạn thanh toán")
        void po042() {
            Map<String, Object> result = place(buyNow("COD", null, item(7, 1)));
            verify(checkout, never()).setPaymentDeadline(anyInt(), anyInt());
            assertFalse(result.containsKey("paymentHoldMinutes"));
        }
    }

    // ================================================================== opt [not paid within 10 minutes] (48-66)

    @Nested
    @DisplayName("Hết hạn thanh toán - loop [every 1 minute] (bước 48-66)")
    class Expiry {
        private OrderRepository orders;
        private NotificationPublisher notifications;
        private OrderService realOrderService;

        @BeforeEach
        void setUpExpiry() {
            orders = mock(OrderRepository.class);
            notifications = mock(NotificationPublisher.class);
            realOrderService = new OrderService(orders, notifications, mock(GhnShippingService.class),
                    mock(WarehouseStore.class), mock(OrderMailService.class));
        }

        @Test
        @DisplayName("UTC-PO-043: OrderScheduler chạy -> gọi OrderService.expireUnpaidOrders()")
        void po043() {
            OrderService mocked = mock(OrderService.class);
            when(mocked.expireUnpaidOrders()).thenReturn(1);

            new OrderScheduler(mocked).expireUnpaid();

            verify(mocked).expireUnpaidOrders();
        }

        @Test
        @DisplayName("UTC-PO-044: expireUnpaidOrders() lỗi -> scheduler chỉ ghi log, không ném lỗi ra ngoài")
        void po044() {
            OrderService mocked = mock(OrderService.class);
            when(mocked.expireUnpaidOrders()).thenThrow(new RuntimeException("DB down"));

            assertDoesNotThrow(() -> new OrderScheduler(mocked).expireUnpaid());
        }

        @Test
        @DisplayName("UTC-PO-045: 1 đơn quá hạn -> transition AWAITING_PAYMENT -> EXPIRED, báo khách, trả về 1")
        void po045() {
            when(orders.expiredUnpaid()).thenReturn(List.of(new Due(ORDER_ID, USER_ID, "ORD-77")));
            when(orders.transition(ORDER_ID, "AWAITING_PAYMENT", "EXPIRED", null, "Hết hạn thanh toán", null))
                    .thenReturn(true);
            when(orders.isCustomerAccount(USER_ID)).thenReturn(true); // chỉ báo cho tài khoản khách

            assertEquals(1, realOrderService.expireUnpaidOrders());

            verify(orders).transition(ORDER_ID, "AWAITING_PAYMENT", "EXPIRED", null, "Hết hạn thanh toán", null);
            verify(notifications).toUser(eq(USER_ID), eq(NotificationTypes.ORDER_STATUS), eq("Đơn hàng đã hết hạn"),
                    eq("Đơn ORD-77 đã quá 10 phút chưa thanh toán nên đã bị hủy."),
                    eq(NotificationTypes.ENTITY_ORDER), eq(ORDER_ID));
        }

        @Test
        @DisplayName("UTC-PO-046: opt [moved = true] không thỏa (khách vừa trả tiền) -> không báo, trả về 0")
        void po046() {
            when(orders.expiredUnpaid()).thenReturn(List.of(new Due(ORDER_ID, USER_ID, "ORD-77")));
            when(orders.transition(anyInt(), anyString(), anyString(), any(), any(), any())).thenReturn(false);

            assertEquals(0, realOrderService.expireUnpaidOrders());

            verifyNoInteractions(notifications);
        }

        @Test
        @DisplayName("UTC-PO-047: không có đơn quá hạn -> trả về 0")
        void po047() {
            when(orders.expiredUnpaid()).thenReturn(List.of());
            assertEquals(0, realOrderService.expireUnpaidOrders());
            verify(orders, never()).transition(anyInt(), anyString(), anyString(), any(), any(), any());
        }

        @Test
        @DisplayName("UTC-PO-048: NotificationPublisher.toUser -> insertFor ghi 1 dòng notification cho khách")
        void po048() {
            NotificationRepository repo = mock(NotificationRepository.class);
            when(repo.adminsAmong(any())).thenReturn(List.of()); // khách không phải Admin

            new NotificationPublisher(repo).toUser(USER_ID, NotificationTypes.ORDER_STATUS,
                    "Đơn hàng đã hết hạn", "Đơn ORD-77 đã quá 10 phút chưa thanh toán nên đã bị hủy.",
                    NotificationTypes.ENTITY_ORDER, ORDER_ID);

            verify(repo).insertFor(List.of(USER_ID), NotificationTypes.ORDER_STATUS, "Đơn hàng đã hết hạn",
                    "Đơn ORD-77 đã quá 10 phút chưa thanh toán nên đã bị hủy.", NotificationTypes.ENTITY_ORDER, ORDER_ID);
            // Thông báo đơn hàng không tắt được nên không cần lọc người đã tắt
            verify(repo, never()).mutedAmong(anyString(), any());
        }

        @Test
        @DisplayName("UTC-PO-049: ghi notification lỗi -> chỉ ghi log, không ném lỗi ra ngoài")
        void po049() {
            NotificationRepository repo = mock(NotificationRepository.class);
            when(repo.adminsAmong(any())).thenReturn(List.of());
            when(repo.insertFor(any(), anyString(), anyString(), anyString(), any(), any()))
                    .thenThrow(new RuntimeException("DB down"));

            assertDoesNotThrow(() -> new NotificationPublisher(repo)
                    .toUser(USER_ID, NotificationTypes.ORDER_STATUS, "Đơn hàng đã hết hạn", "msg",
                            NotificationTypes.ENTITY_ORDER, ORDER_ID));
            verify(repo).insertFor(any(), anyString(), anyString(), anyString(), any(), any());
        }
    }

    // ================================================================== opt [Checkout from Cart] deleteItem, return (67-71)

    @Nested
    @DisplayName("placeOrder - opt [Checkout from Cart] xóa giỏ, trả kết quả (bước 67-71)")
    class Result {
        @Test
        @DisplayName("UTC-PO-050: Buy Now -> không xóa gì trong giỏ hàng")
        void po050() {
            place(buyNow("COD", null, item(7, 1)));
            verify(carts, never()).deleteItem(anyInt(), anyInt());
        }

        @Test
        @DisplayName("UTC-PO-051: đơn COD không khuyến mãi -> trả đúng {id, orderNumber, totalAmount, shippingFee, paymentMethod}")
        void po051() {
            Map<String, Object> result = place(buyNow("COD", null, item(7, 1)));

            assertEquals(List.of("id", "orderNumber", "totalAmount", "shippingFee", "paymentMethod"), List.copyOf(result.keySet()));
            assertEquals(ORDER_ID, result.get("id"));
            assertEquals(inserted().orderNumber(), result.get("orderNumber"));
            money("150000", (BigDecimal) result.get("totalAmount"));
            assertEquals("COD", result.get("paymentMethod"));
        }
    }

    // ================================================================== phí vận chuyển (tính trước bước 39)

    /** ShippingFeeService (mock) trả phí fee, nguồn source cho mọi địa chỉ. */
    private void shipFee(String fee, String source, Double distanceKm) {
        when(shippingFees.quote(any(), any(), any()))
                .thenReturn(new ShippingFeeService.Quote(new BigDecimal(fee), source, distanceKm, 5.0));
    }

    /** Buy Now kèm phí ship khách đang thấy trên trang Đặt hàng (trường shippingFee của request). */
    private static CreateOrderRequest buyNowSeeingFee(String seenFee, CreateOrderRequest.Item... items) {
        return new CreateOrderRequest(null, newAddress(), "COD", null, null, List.of(items), null, null,
                seenFee == null ? null : new BigDecimal(seenFee));
    }

    @Nested
    @DisplayName("placeOrder - tính phí vận chuyển và cộng vào tổng tiền (trước bước 39)")
    class ShippingFeeStep {
        @Test
        @DisplayName("UTC-PO-052: địa chỉ trong bán kính 5 km (SELF) -> phí ship 0, tổng = tiền hàng; tính phí theo đúng địa chỉ nhận")
        void po052() {
            shipFee("0", ShippingFeeService.SOURCE_SELF, 3.2);

            Map<String, Object> result = place(buyNow("COD", null, item(7, 2)));

            verify(shippingFees).quote("Hà Nội", "Phường Láng", "12 Chùa Láng");
            Inserted o = inserted();
            money("0", o.shipping());
            money("300000", o.total());
            money("0", (BigDecimal) result.get("shippingFee"));
        }

        @Test
        @DisplayName("UTC-PO-053: địa chỉ xa, GHN báo phí 32.000 -> lưu phí ship 32.000, tổng = 150.000 + 32.000")
        void po053() {
            shipFee("32000", ShippingFeeService.SOURCE_GHN, 12.4);

            Map<String, Object> result = place(buyNow("COD", null, item(7, 1)));

            Inserted o = inserted();
            money("150000", o.items());
            money("32000", o.shipping());
            money("182000", o.total());
            money("32000", (BigDecimal) result.get("shippingFee"));
            money("182000", (BigDecimal) result.get("totalAmount"));
        }

        @Test
        @DisplayName("UTC-PO-054: GHN không trả lời được (DEFAULT) -> phí mặc định 30.000 cộng vào tổng")
        void po054() {
            shipFee("30000", ShippingFeeService.SOURCE_DEFAULT, null);

            place(buyNow("COD", null, item(7, 2)));

            Inserted o = inserted();
            money("30000", o.shipping());
            money("330000", o.total());
        }

        @Test
        @DisplayName("UTC-PO-055: voucher giảm 50.000 và phí ship 30.000 -> tổng = 300.000 - 50.000 + 30.000 = 280.000")
        void po055() {
            shipFee("30000", ShippingFeeService.SOURCE_DEFAULT, null);
            when(promotions.lockById(5)).thenReturn(Optional.of(voucher("FIXED", "50000", "200000")));

            place(buyNow("COD", 5, item(7, 2)));

            Inserted o = inserted();
            money("50000", o.discount());
            money("30000", o.shipping());
            money("280000", o.total());
        }

        @Test
        @DisplayName("UTC-PO-056: tiền hàng 300.000 + ship 30.000 vẫn chưa đạt tối thiểu 300.001 -> lỗi (tối thiểu chỉ tính tiền hàng)")
        void po056() {
            shipFee("30000", ShippingFeeService.SOURCE_DEFAULT, null);
            when(promotions.lockById(5)).thenReturn(Optional.of(voucher("FIXED", "50000", "300001")));

            rejected("Đơn hàng chưa đạt giá trị tối thiểu để áp dụng khuyến mãi.", buyNow("COD", 5, item(7, 2)));
        }

        @Test
        @DisplayName("UTC-PO-057: voucher giảm 500.000 > tiền hàng 300.000, ship 30.000 -> chỉ giảm tiền hàng, tổng = 30.000")
        void po057() {
            shipFee("30000", ShippingFeeService.SOURCE_DEFAULT, null);
            when(promotions.lockById(5)).thenReturn(Optional.of(voucher("FIXED", "500000", "1")));

            place(buyNow("COD", 5, item(7, 2)));

            Inserted o = inserted();
            money("300000", o.discount());
            money("30000", o.total());
        }

        @Test
        @DisplayName("UTC-PO-058: phí khách đang thấy 30.000 = phí tính lại 30.000 -> đặt được")
        void po058() {
            shipFee("30000", ShippingFeeService.SOURCE_DEFAULT, null);

            place(buyNowSeeingFee("30000", item(7, 1)));

            money("180000", inserted().total());
        }

        @Test
        @DisplayName("UTC-PO-059: phí khách đang thấy 0 nhưng phí tính lại 30.000 -> lỗi 'Phí vận chuyển vừa thay đổi', không ghi đơn")
        void po059() {
            shipFee("30000", ShippingFeeService.SOURCE_DEFAULT, null);

            rejected("Phí vận chuyển vừa thay đổi thành 30.000đ, vui lòng kiểm tra lại tổng tiền rồi đặt hàng.",
                    buyNowSeeingFee("0", item(7, 1)));
            verify(orderService, never()).notifyOrderPlaced(anyInt(), anyInt(), any(), any());
        }

        @Test
        @DisplayName("UTC-PO-060: phí khách thấy 30000.00 (khác số lẻ) = 30.000 -> vẫn coi là bằng nhau, đặt được")
        void po060() {
            shipFee("30000", ShippingFeeService.SOURCE_DEFAULT, null);

            place(buyNowSeeingFee("30000.00", item(7, 1)));

            money("30000", inserted().shipping());
        }

        @Test
        @DisplayName("UTC-PO-061: không gửi phí khách đang thấy (null) -> không so sánh, dùng phí tính lại 32.000")
        void po061() {
            shipFee("32000", ShippingFeeService.SOURCE_GHN, 9.0);

            place(buyNowSeeingFee(null, item(7, 1)));

            money("32000", inserted().shipping());
        }

        @Test
        @DisplayName("UTC-PO-062: chọn địa chỉ đã lưu id=3 -> tính phí theo Tỉnh / Phường / chi tiết của địa chỉ đó")
        void po062() {
            when(addresses.findOne(USER_ID, 3)).thenReturn(Map.of("recipientName", "Tran Thi B", "phone", "0987654321",
                    "addressDetail", "5 Kim Mã", "wardName", "Phường Kim Mã", "provinceName", "Hà Nội"));

            place(new CreateOrderRequest(3, null, "COD", null, null, List.of(item(7, 1)), null));

            verify(shippingFees).quote("Hà Nội", "Phường Kim Mã", "5 Kim Mã");
        }

        @Test
        @DisplayName("UTC-PO-063: địa chỉ không hợp lệ -> báo lỗi địa chỉ trước, không gọi tính phí ship")
        void po063() {
            rejected("Vui lòng chọn địa chỉ nhận hàng.",
                    new CreateOrderRequest(null, null, "COD", null, null, List.of(item(7, 1)), null));
            verifyNoInteractions(shippingFees);
        }
    }

    @Nested
    @DisplayName("CheckoutController - POST /api/checkout/shipping-fee (trang Đặt hàng lấy phí ship)")
    class ShippingFeeEndpoint {
        private CheckoutService checkoutService;
        private CheckoutController controller;
        private final CheckoutController.ShippingFeeRequest request =
                new CheckoutController.ShippingFeeRequest("Hà Nội", "Phường Láng", "12 Chùa Láng");

        @BeforeEach
        void setUpController() {
            checkoutService = mock(CheckoutService.class);
            controller = new CheckoutController(checkoutService);
        }

        @AfterEach
        void clearSession() {
            SecurityContextHolder.clearContext();
        }

        @Test
        @DisplayName("UTC-PO-064: đã đăng nhập -> trả {shippingFee, source, distanceKm, freeRadiusKm}")
        void po064() {
            SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                    new SessionUser(USER_ID, 0, "hash", "CUSTOMER"), null, List.of()));
            when(checkoutService.shippingFee("Hà Nội", "Phường Láng", "12 Chùa Láng")).thenReturn(
                    new ShippingFeeService.Quote(new BigDecimal("32000"), ShippingFeeService.SOURCE_GHN, 12.4, 5.0));

            Map<String, Object> body = controller.shippingFee(request);

            assertEquals(List.of("shippingFee", "source", "distanceKm", "freeRadiusKm"), List.copyOf(body.keySet()));
            money("32000", (BigDecimal) body.get("shippingFee"));
            assertEquals("GHN", body.get("source"));
            assertEquals(12.4, body.get("distanceKm"));
            assertEquals(5.0, body.get("freeRadiusKm"));
        }

        @Test
        @DisplayName("UTC-PO-065: chưa đăng nhập -> 401, không gọi tính phí (tránh bị gọi tràn lan tới GHN)")
        void po065() {
            ResponseStatusException e = assertThrows(ResponseStatusException.class, () -> controller.shippingFee(request));
            assertEquals(401, e.getStatusCode().value());
            verifyNoInteractions(checkoutService);
        }
    }

    @Nested
    @DisplayName("ShippingFeeService.quote - quy tắc tính phí vận chuyển")
    class ShippingFeeRules {
        private static final double STORE_LAT = 20.900063;
        private static final double STORE_LNG = 105.749828;
        /** Điểm giữa phường cách cửa hàng khoảng 1 km (đường thẳng). */
        private final OsmGeocoder.Point nearWard = new OsmGeocoder.Point(20.909, 105.750);
        /** Điểm giữa phường cách cửa hàng khoảng 17 km (đường thẳng). */
        private final OsmGeocoder.Point farWard = new OsmGeocoder.Point(21.030, 105.850);
        private final OsmGeocoder.Point house = new OsmGeocoder.Point(20.905, 105.752);

        private GhnClient ghn;
        private OsmGeocoder geocoder;
        private OsrmRouter router;
        private ShippingFeeService fees;

        @BeforeEach
        void setUpFees() {
            ghn = mock(GhnClient.class);
            geocoder = mock(OsmGeocoder.class);
            router = mock(OsrmRouter.class);
            fees = new ShippingFeeService(ghn, geocoder, router, 30000, 500, STORE_LAT, STORE_LNG, 5);
            // Mặc định: không định vị được địa chỉ, GHN chưa cấu hình
            when(geocoder.locateNear(any(), any(), any(), anyDouble())).thenReturn(Optional.empty());
            when(geocoder.locateWard(any(), any())).thenReturn(Optional.empty());
            when(router.drivingKm(anyDouble(), anyDouble(), anyDouble(), anyDouble())).thenReturn(OptionalDouble.empty());
            when(ghn.isConfigured()).thenReturn(false);
        }

        /** Tìm được vị trí chính xác của địa chỉ, quãng đường đi thật = km. */
        private void houseAt(double km) {
            when(geocoder.locateNear(eq("12 Chùa Láng"), eq("Phường Láng"), any(), eq(5.0))).thenReturn(Optional.of(house));
            when(router.drivingKm(STORE_LAT, STORE_LNG, house.lat(), house.lng())).thenReturn(OptionalDouble.of(km));
        }

        /** GHN đã cấu hình, nhận ra địa chỉ và báo phí fee. */
        private void ghnQuotes(long fee) {
            when(ghn.isConfigured()).thenReturn(true);
            when(ghn.suggest("Phường Láng, Hà Nội")).thenReturn(new GhnClient.Suggestion("201", "1001"));
            when(ghn.provinces()).thenReturn(List.of(new GhnClient.Area("201", "Hà Nội", List.of())));
            when(ghn.wards(201)).thenReturn(List.of(new GhnClient.Area("1001", "Phường Láng", List.of())));
            when(ghn.previewFee(any())).thenReturn(fee);
        }

        private ShippingFeeService.Quote quote() {
            return fees.quote("Hà Nội", "Phường Láng", "12 Chùa Láng");
        }

        @Test
        @DisplayName("UTC-PO-066: chưa chọn Phường / Xã -> lỗi 'Vui lòng chọn địa chỉ nhận hàng để tính phí vận chuyển.'")
        void po066() {
            IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                    () -> fees.quote("Hà Nội", "  ", "12 Chùa Láng"));
            assertEquals("Vui lòng chọn địa chỉ nhận hàng để tính phí vận chuyển.", e.getMessage());
            verifyNoInteractions(geocoder, router, ghn);
        }

        @Test
        @DisplayName("UTC-PO-067: quãng đường 3,2 km -> cửa hàng tự giao, miễn phí (SELF), không hỏi GHN")
        void po067() {
            houseAt(3.2);

            ShippingFeeService.Quote q = quote();

            money("0", q.fee());
            assertEquals("SELF", q.source());
            assertEquals(3.2, q.distanceKm());
            assertEquals(5.0, q.freeRadiusKm());
            verify(ghn, never()).previewFee(any());
        }

        @Test
        @DisplayName("UTC-PO-068: quãng đường đúng 5,0 km -> vẫn miễn phí (SELF)")
        void po068() {
            houseAt(5.0);
            ShippingFeeService.Quote q = quote();
            money("0", q.fee());
            assertEquals("SELF", q.source());
        }

        @Test
        @DisplayName("UTC-PO-069: quãng đường 5,1 km -> tính phí GHN 32.000 (nguồn GHN), giữ số km")
        void po069() {
            houseAt(5.1);
            ghnQuotes(32000);

            ShippingFeeService.Quote q = quote();

            money("32000", q.fee());
            assertEquals("GHN", q.source());
            assertEquals(5.1, q.distanceKm());
        }

        @Test
        @DisplayName("UTC-PO-070: hỏi phí GHN -> gửi đúng tên Tỉnh / Phường theo danh mục GHN, cân nặng 500 g, không thu hộ")
        void po070() {
            ghnQuotes(32000);

            quote();

            var request = ArgumentCaptor.forClass(GhnClient.CreateRequest.class);
            verify(ghn).previewFee(request.capture());
            assertEquals("Hà Nội", request.getValue().toProvinceName());
            assertEquals("Phường Láng", request.getValue().toWardName());
            assertEquals(500, request.getValue().weightG());
            assertEquals(0, request.getValue().codAmount());
        }

        @Test
        @DisplayName("UTC-PO-071: không tìm được số nhà, điểm giữa phường cách ~1 km -> dùng quãng đường tới điểm giữa phường (2,4 km), miễn phí")
        void po071() {
            when(geocoder.locateWard("Phường Láng", "Hà Nội")).thenReturn(Optional.of(nearWard));
            when(router.drivingKm(STORE_LAT, STORE_LNG, nearWard.lat(), nearWard.lng())).thenReturn(OptionalDouble.of(2.4));

            ShippingFeeService.Quote q = quote();

            assertEquals("SELF", q.source());
            assertEquals(2.4, q.distanceKm());
        }

        @Test
        @DisplayName("UTC-PO-072: điểm giữa phường xa ~17 km (đường thẳng) -> không hỏi đường đi, không miễn phí")
        void po072() {
            when(geocoder.locateWard("Phường Láng", "Hà Nội")).thenReturn(Optional.of(farWard));

            ShippingFeeService.Quote q = quote();

            assertNull(q.distanceKm());
            assertEquals("DEFAULT", q.source());
            verify(router, never()).drivingKm(anyDouble(), anyDouble(), anyDouble(), anyDouble());
        }

        @Test
        @DisplayName("UTC-PO-073: không định vị được địa chỉ, GHN chưa cấu hình -> phí mặc định 30.000 (DEFAULT), distanceKm = null")
        void po073() {
            ShippingFeeService.Quote q = quote();

            money("30000", q.fee());
            assertEquals("DEFAULT", q.source());
            assertNull(q.distanceKm());
        }

        @Test
        @DisplayName("UTC-PO-074: tìm được vị trí nhưng không tính được đường đi (OSRM lỗi) -> không miễn phí, phí mặc định")
        void po074() {
            when(geocoder.locateNear(any(), any(), any(), anyDouble())).thenReturn(Optional.of(house));

            ShippingFeeService.Quote q = quote();

            assertNull(q.distanceKm());
            money("30000", q.fee());
        }

        @Test
        @DisplayName("UTC-PO-075: GHN ném lỗi khi hỏi phí -> chỉ ghi log, dùng phí mặc định 30.000")
        void po075() {
            ghnQuotes(32000);
            when(ghn.previewFee(any())).thenThrow(new RuntimeException("GHN timeout"));

            ShippingFeeService.Quote q = quote();

            money("30000", q.fee());
            assertEquals("DEFAULT", q.source());
        }

        @Test
        @DisplayName("UTC-PO-076: GHN không nhận ra Phường / Xã (wardId = null) -> phí mặc định, không hỏi phí")
        void po076() {
            ghnQuotes(32000);
            when(ghn.suggest("Phường Láng, Hà Nội")).thenReturn(new GhnClient.Suggestion("201", null));

            ShippingFeeService.Quote q = quote();

            assertEquals("DEFAULT", q.source());
            verify(ghn, never()).previewFee(any());
        }

        @Test
        @DisplayName("UTC-PO-077: hỏi phí 2 lần cùng Phường (khác cách viết hoa / khoảng trắng) -> chỉ gọi GHN 1 lần, cùng phí")
        void po077() {
            ghnQuotes(32000);

            ShippingFeeService.Quote first = quote();
            ShippingFeeService.Quote second = fees.quote("  hà nội ", "PHƯỜNG  LÁNG", "12 Chùa Láng");

            verify(ghn, times(1)).previewFee(any());
            money("32000", first.fee());
            money("32000", second.fee());
            assertEquals("GHN", second.source());
        }
    }
}
