package com.thors.module.sales;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.thors.common.ApiException;
import com.thors.module.account.entity.Account;
import com.thors.module.payment.service.PayOSService;
import com.thors.module.promotion.dto.SalePrice;
import com.thors.module.promotion.service.PricingService;
import com.thors.module.sales.dto.CreateInStoreSaleRequest;
import com.thors.module.sales.dto.CreateInStoreSaleRequest.ItemRequest;
import com.thors.module.sales.dto.InStoreSaleDetailResponse;
import com.thors.module.sales.dto.InStoreSalePageResponse;
import com.thors.module.sales.dto.PaymentSummary;
import com.thors.module.sales.dto.VariantSale;
import com.thors.module.sales.entity.SaleVariant;
import com.thors.module.sales.repository.InStoreSalesRepository;
import com.thors.module.sales.repository.InStoreSalesRepository.Filter;
import com.thors.module.sales.repository.InStoreSalesRepository.OrderLine;
import com.thors.module.sales.repository.InStoreSalesRepository.PendingSale;
import com.thors.module.sales.repository.InStoreSalesRepository.VariantStock;
import com.thors.module.sales.service.InStoreSaleCompleter;
import com.thors.module.sales.service.InStoreSaleValidator;
import com.thors.module.sales.service.InStoreSalesService;
import com.thors.module.warehouse.repository.ProductUnits;
import com.thors.module.warehouse.repository.WarehouseStore;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Unit test cho sheet "InStoreSales" (Report Unit Test) – module Bán tại quầy (POS).
 * InStoreSalesService + InStoreSaleValidator + InStoreSaleCompleter là code thật; InStoreSalesRepository,
 * PricingService, PayOSService, WarehouseStore được mock (Mockito). Sổ hàng lỗi ProductUnits là lớp thật
 * chạy trên JdbcTemplate mock (số hàng lỗi đang mở lấy từ map {@code defects}).
 */
@DisplayName("In-Store Sales Unit Test")
class InStoreSalesUnitTest {

    static final Account OWNER = account(1, "OWNER");
    static final Account FAMILY = account(2, "FAMILY_MEMBER");
    static final String RID = "req-12345678";
    static final String TODAY = LocalDate.now(ZoneId.of("Asia/Ho_Chi_Minh")).format(DateTimeFormatter.BASIC_ISO_DATE);

    InStoreSalesRepository repo;
    PricingService pricing;
    PayOSService payOS;
    WarehouseStore warehouse;
    InStoreSaleValidator validator;
    InStoreSaleCompleter completer;
    InStoreSalesService service;
    final Map<Integer, Integer> defects = new HashMap<>();
    /** Giá sau khuyến mãi theo productId; không có = giá gốc. */
    final Map<Integer, BigDecimal> promoPrice = new HashMap<>();

    static Account account(int id, String role) {
        return new Account(id, role, "User " + id, "", "u" + id + "@thors.vn", null, null, null, "ACTIVE",
                null, null, null, 0, null);
    }

    static SaleVariant variant(int detailId, int stock, int held, boolean active) {
        return new SaleVariant(detailId, 10, "Áo thun", "M", "Đen", new BigDecimal("150000"), stock, held, 0, active);
    }

    static CreateInStoreSaleRequest request(String rid, List<ItemRequest> items, String discount, String method, String expected) {
        return new CreateInStoreSaleRequest(rid, items, discount == null ? null : new BigDecimal(discount), method,
                expected == null ? null : new BigDecimal(expected));
    }

    static ItemRequest item(Integer detailId, Integer qty) {
        return new ItemRequest(detailId, qty);
    }

    static InStoreSaleDetailResponse detail(int orderId, String status, String method) {
        return new InStoreSaleDetailResponse(orderId, "POS-" + TODAY + "-ABC123", null, LocalDateTime.now(), "User 1",
                new BigDecimal("300000"), BigDecimal.ZERO, new BigDecimal("300000"), status, method,
                "COMPLETED".equals(status) ? "PAID" : "UNPAID", List.of());
    }

    @BeforeEach
    void setUp() {
        repo = mock(InStoreSalesRepository.class);
        pricing = mock(PricingService.class);
        payOS = mock(PayOSService.class);
        warehouse = mock(WarehouseStore.class);
        JdbcTemplate unitsDb = mock(JdbcTemplate.class);
        when(unitsDb.queryForObject(anyString(), eq(Integer.class), any()))
                .thenAnswer(i -> defects.getOrDefault((Integer) i.getArgument(2), 0));
        when(warehouse.units()).thenReturn(new ProductUnits(unitsDb));
        when(pricing.quoter()).thenReturn((productId, price) -> {
            BigDecimal after = promoPrice.get(productId);
            return after == null ? new SalePrice(price, price, null) : new SalePrice(price, after, 7);
        });
        when(repo.findOrderIdByRequest(anyString())).thenReturn(Optional.empty());
        when(repo.insertOrder(anyString(), anyInt(), anyString(), any(), any(), any(), anyString(), any())).thenReturn(50);
        when(repo.findSale(anyInt())).thenAnswer(i -> Optional.of(detail(i.getArgument(0), "COMPLETED", "CASH")));
        when(repo.lockSale(50)).thenReturn(Optional.of(new PendingSale(50, "POS-" + TODAY + "-ABC123", 1, "AWAITING_PAYMENT",
                new BigDecimal("300000"))));
        when(repo.findOrderLines(50)).thenReturn(List.of(new OrderLine(900, 1, 2)));
        when(repo.deductStock(anyInt(), anyInt())).thenReturn(true);
        validator = new InStoreSaleValidator();
        completer = new InStoreSaleCompleter(repo, warehouse);
        service = new InStoreSalesService(repo, validator, pricing, completer, payOS, warehouse);
    }

    void stock(SaleVariant v) {
        when(repo.lockVariant(v.detailId())).thenReturn(Optional.of(v));
    }

    ApiException fails(CreateInStoreSaleRequest r) {
        return fails(OWNER, r);
    }

    ApiException fails(Account seller, CreateInStoreSaleRequest r) {
        return assertThrows(ApiException.class, () -> service.createSale(seller, r));
    }

    static void assertError(ApiException e, int status, String code, String message) {
        assertEquals(status, e.status);
        assertEquals(code, e.code);
        assertEquals(message, e.getMessage());
    }

    void verifyNothingSaved() {
        verify(repo, never()).insertOrder(anyString(), anyInt(), anyString(), any(), any(), any(), anyString(), any());
        verify(repo, never()).insertItem(anyInt(), any(), anyInt(), any());
    }

    // ==================== Mã yêu cầu (requestId) ====================

    @Test
    @DisplayName("UTC001 requestId null -> 400 INVALID_SALE")
    void utc001_requestIdNull() {
        assertError(fails(request(null, List.of(item(1, 1)), null, "CASH", "150000")), 400, "INVALID_SALE",
                "Mã yêu cầu thanh toán không hợp lệ. Vui lòng tải lại trang.");
        verifyNothingSaved();
    }

    @Test
    @DisplayName("UTC002 requestId 7 ký tự hoặc 65 ký tự -> từ chối")
    void utc002_requestIdLengthOutOfRange() {
        assertThrows(ApiException.class, () -> validator.requestId("abc1234"));
        ApiException e = assertThrows(ApiException.class, () -> validator.requestId("a".repeat(65)));
        assertEquals("Mã yêu cầu thanh toán không hợp lệ. Vui lòng tải lại trang.", e.getMessage());
    }

    @Test
    @DisplayName("UTC003 requestId 8 ký tự và 64 ký tự -> hợp lệ")
    void utc003_requestIdLengthBoundary() {
        assertEquals("abcd-123", validator.requestId("abcd-123"));
        String max = "A".repeat(64);
        assertEquals(max, validator.requestId(max));
    }

    @Test
    @DisplayName("UTC004 requestId có ký tự đặc biệt (gạch dưới, khoảng trắng) -> từ chối")
    void utc004_requestIdSpecialChars() {
        assertThrows(ApiException.class, () -> validator.requestId("abc_12345"));
        assertThrows(ApiException.class, () -> validator.requestId("abc 12345"));
    }

    // ==================== Dòng sản phẩm ====================

    @Test
    @DisplayName("UTC005 Danh sách sản phẩm rỗng hoặc null -> 400")
    void utc005_emptyItems() {
        assertError(fails(request(RID, List.of(), null, "CASH", "0")), 400, "INVALID_SALE", "Hóa đơn phải có ít nhất một sản phẩm.");
        assertError(fails(request(RID, null, null, "CASH", "0")), 400, "INVALID_SALE", "Hóa đơn phải có ít nhất một sản phẩm.");
        verifyNothingSaved();
    }

    @Test
    @DisplayName("UTC006 101 dòng sản phẩm -> 400 vượt quá 100 dòng")
    void utc006_tooManyLines() {
        List<ItemRequest> items = new ArrayList<>();
        for (int i = 1; i <= 101; i++) items.add(item(i, 1));
        assertError(fails(request(RID, items, null, "CASH", "0")), 400, "INVALID_SALE",
                "Một hóa đơn không được vượt quá 100 dòng sản phẩm.");
    }

    @Test
    @DisplayName("UTC007 Đúng 100 dòng sản phẩm -> chấp nhận, trả 100 biến thể")
    void utc007_hundredLinesAccepted() {
        List<ItemRequest> items = new ArrayList<>();
        for (int i = 1; i <= 100; i++) items.add(item(i, 1));
        assertEquals(100, validator.quantities(items).size());
    }

    @Test
    @DisplayName("UTC008 Dòng có detailId null/0 hoặc số lượng 0/âm/null -> 400")
    void utc008_invalidLine() {
        String msg = "Hóa đơn có sản phẩm hoặc số lượng không hợp lệ.";
        for (ItemRequest bad : new ItemRequest[] {item(null, 1), item(0, 1), item(1, 0), item(1, -2), item(1, null), null}) {
            List<ItemRequest> items = new ArrayList<>();
            items.add(bad);
            assertEquals(msg, assertThrows(ApiException.class, () -> validator.quantities(items)).getMessage());
        }
    }

    @Test
    @DisplayName("UTC009 Gộp dòng cùng biến thể, sắp theo detailId")
    void utc009_mergeLines() {
        Map<Integer, Integer> q = validator.quantities(List.of(item(5, 2), item(1, 1), item(5, 3)));
        assertEquals(List.of(1, 5), new ArrayList<>(q.keySet()));
        assertEquals(5, q.get(5));
        assertEquals(1, q.get(1));
    }

    @Test
    @DisplayName("UTC010 Tổng số lượng gộp vượt Integer.MAX_VALUE -> 400 vượt giới hạn")
    void utc010_quantityOverflow() {
        ApiException e = assertThrows(ApiException.class,
                () -> validator.quantities(List.of(item(1, Integer.MAX_VALUE), item(1, 1))));
        assertError(e, 400, "INVALID_SALE", "Số lượng sản phẩm vượt giới hạn cho phép.");
    }

    // ==================== Biến thể và tồn kho ====================

    @Test
    @DisplayName("UTC011 Biến thể không tồn tại -> 400")
    void utc011_variantMissing() {
        when(repo.lockVariant(99)).thenReturn(Optional.empty());
        assertError(fails(request(RID, List.of(item(99, 1)), null, "CASH", "150000")), 400, "INVALID_SALE",
                "Có sản phẩm trong hóa đơn không còn tồn tại. Vui lòng xóa sản phẩm đó và thêm lại.");
        verifyNothingSaved();
    }

    @Test
    @DisplayName("UTC012 Biến thể/sản phẩm ngừng hoạt động -> 400")
    void utc012_variantInactive() {
        stock(variant(1, 10, 0, false));
        assertError(fails(request(RID, List.of(item(1, 1)), null, "CASH", "150000")), 400, "INVALID_SALE",
                "Sản phẩm hoặc biến thể đã ngừng hoạt động: Áo thun");
        verifyNothingSaved();
    }

    @Test
    @DisplayName("UTC013 Tồn 5, giữ cho đơn khác 2, hàng lỗi 1, mua 3 -> 'chỉ còn 2 sản phẩm'")
    void utc013_notEnoughAfterHeldAndDefective() {
        stock(variant(1, 5, 2, true));
        defects.put(1, 1);
        assertError(fails(request(RID, List.of(item(1, 3)), null, "CASH", "450000")), 400, "INVALID_SALE",
                "Áo thun · Đen · M: chỉ còn 2 sản phẩm.");
        verifyNothingSaved();
    }

    @Test
    @DisplayName("UTC014 Số còn bán được = 0 -> 'đã hết hàng'")
    void utc014_outOfStock() {
        stock(variant(1, 3, 2, true));
        defects.put(1, 1);
        assertError(fails(request(RID, List.of(item(1, 1)), null, "CASH", "150000")), 400, "INVALID_SALE",
                "Áo thun · Đen · M: đã hết hàng.");
    }

    @Test
    @DisplayName("UTC015 Mua đúng bằng số còn bán được -> tạo hóa đơn")
    void utc015_quantityEqualsAvailable() {
        stock(variant(1, 5, 2, true));
        defects.put(1, 1);
        service.createSale(OWNER, request(RID, List.of(item(1, 2)), null, "CASH", "300000"));
        verify(repo).insertItem(eq(50), any(), eq(2), any());
    }

    // ==================== Đối chiếu giá, khuyến mãi ====================

    @Test
    @DisplayName("UTC016 expectedSubtotal khác tổng tính lại -> 409 PRICE_CHANGED")
    void utc016_priceChanged() {
        stock(variant(1, 10, 0, true));
        assertError(fails(request(RID, List.of(item(1, 2)), null, "CASH", "280000")), 409, "PRICE_CHANGED",
                "Giá sản phẩm vừa thay đổi do khuyến mãi. Đã cập nhật lại giá, vui lòng kiểm tra và thanh toán lại.");
        verifyNothingSaved();
    }

    @Test
    @DisplayName("UTC017 Thiếu expectedSubtotal -> 400")
    void utc017_missingExpectedSubtotal() {
        stock(variant(1, 10, 0, true));
        assertError(fails(request(RID, List.of(item(1, 1)), null, "CASH", null)), 400, "INVALID_SALE",
                "Thiếu tổng tiền hàng để đối chiếu giá.");
    }

    @Test
    @DisplayName("UTC018 Có khuyến mãi sản phẩm -> tính theo giá sau khuyến mãi, lưu giá gốc và promotionId")
    void utc018_promotionPrice() {
        stock(variant(1, 10, 0, true));
        promoPrice.put(10, new BigDecimal("120000"));
        service.createSale(OWNER, request(RID, List.of(item(1, 2)), null, "CASH", "240000"));
        ArgumentCaptor<SalePrice> price = ArgumentCaptor.forClass(SalePrice.class);
        verify(repo).insertItem(eq(50), any(), eq(2), price.capture());
        assertEquals(new SalePrice(new BigDecimal("150000"), new BigDecimal("120000"), 7), price.getValue());
        verify(repo).insertOrder(anyString(), eq(1), eq("CASH"), eq(new BigDecimal("240000")), eq(BigDecimal.ZERO),
                eq(new BigDecimal("240000")), eq(RID), any());
    }

    // ==================== Giảm giá tay ====================

    @Test
    @DisplayName("UTC019 Giảm giá âm -> 400")
    void utc019_negativeDiscount() {
        stock(variant(1, 10, 0, true));
        assertError(fails(request(RID, List.of(item(1, 1)), "-1000", "CASH", "150000")), 400, "INVALID_SALE",
                "Giảm giá phải là số VNĐ nguyên và không âm.");
    }

    @Test
    @DisplayName("UTC020 Giảm giá lẻ 1000.5 -> 400; 1000.00 được coi là 1000")
    void utc020_fractionalDiscount() {
        assertEquals("Giảm giá phải là số VNĐ nguyên và không âm.", assertThrows(ApiException.class,
                () -> validator.discount(new BigDecimal("1000.5"), new BigDecimal("150000"), OWNER)).getMessage());
        assertEquals(new BigDecimal("1000"), validator.discount(new BigDecimal("1000.00"), new BigDecimal("150000"), OWNER));
    }

    @Test
    @DisplayName("UTC021 Giảm giá lớn hơn tổng tiền hàng -> 400")
    void utc021_discountOverSubtotal() {
        stock(variant(1, 10, 0, true));
        assertError(fails(request(RID, List.of(item(1, 1)), "150001", "CASH", "150000")), 400, "INVALID_SALE",
                "Giảm giá không được vượt tổng tiền hàng.");
    }

    @Test
    @DisplayName("UTC022 Owner giảm bằng đúng tổng tiền (hóa đơn 0 đ, tiền mặt) -> hoàn tất, không ghi payment")
    void utc022_ownerFullDiscountZeroTotal() {
        stock(variant(1, 10, 0, true));
        when(repo.lockSale(50)).thenReturn(Optional.of(new PendingSale(50, "POS-X", 1, "AWAITING_PAYMENT", BigDecimal.ZERO)));
        service.createSale(OWNER, request(RID, List.of(item(1, 2)), "300000", "CASH", "300000"));
        verify(repo).insertOrder(anyString(), eq(1), eq("CASH"), eq(new BigDecimal("300000")), eq(new BigDecimal("300000")),
                eq(BigDecimal.ZERO), eq(RID), any());
        verify(repo).markCompleted(eq(50), eq("CASH"), any());
        verify(repo, never()).insertPayment(anyInt(), anyString(), any(), any());
    }

    @Test
    @DisplayName("UTC023 Family member giảm đúng 10% tổng tiền hàng -> chấp nhận")
    void utc023_familyTenPercentBoundary() {
        stock(variant(1, 10, 0, true));
        service.createSale(FAMILY, request(RID, List.of(item(1, 2)), "30000", "CASH", "300000"));
        verify(repo).insertOrder(anyString(), eq(2), eq("CASH"), eq(new BigDecimal("300000")), eq(new BigDecimal("30000")),
                eq(new BigDecimal("270000")), eq(RID), any());
    }

    @Test
    @DisplayName("UTC024 Family member giảm 10% + 1đ -> 400 giới hạn 10%")
    void utc024_familyOverTenPercent() {
        stock(variant(1, 10, 0, true));
        assertError(fails(FAMILY, request(RID, List.of(item(1, 2)), "30001", "CASH", "300000")), 400, "INVALID_SALE",
                "Thành viên gia đình chỉ được giảm tối đa 10% tổng tiền hàng.");
        verifyNothingSaved();
    }

    @Test
    @DisplayName("UTC025 Owner giảm 50% (không bị giới hạn 10%); giảm null -> 0")
    void utc025_ownerNoLimitAndNullDiscount() {
        assertEquals(new BigDecimal("150000"), validator.discount(new BigDecimal("150000"), new BigDecimal("300000"), OWNER));
        assertEquals(BigDecimal.ZERO, validator.discount(null, new BigDecimal("300000"), FAMILY));
    }

    // ==================== Phương thức thanh toán ====================

    @Test
    @DisplayName("UTC026 Phương thức thanh toán null -> 400")
    void utc026_paymentMethodNull() {
        stock(variant(1, 10, 0, true));
        assertError(fails(request(RID, List.of(item(1, 1)), null, null, "150000")), 400, "INVALID_SALE",
                "Vui lòng chọn phương thức thanh toán.");
    }

    @Test
    @DisplayName("UTC027 ' cash ' -> CASH; 'transfer' -> ONLINE (không phân biệt hoa thường, bỏ khoảng trắng)")
    void utc027_paymentMethodMapping() {
        assertEquals("CASH", validator.paymentMethod(" cash "));
        assertEquals("ONLINE", validator.paymentMethod("transfer"));
        assertEquals("ONLINE", validator.paymentMethod("TRANSFER"));
    }

    @Test
    @DisplayName("UTC028 Phương thức 'COD' hoặc 'ONLINE' -> 400")
    void utc028_paymentMethodInvalid() {
        String msg = "Phương thức thanh toán chỉ được là tiền mặt hoặc chuyển khoản.";
        assertEquals(msg, assertThrows(ApiException.class, () -> validator.paymentMethod("COD")).getMessage());
        assertEquals(msg, assertThrows(ApiException.class, () -> validator.paymentMethod("ONLINE")).getMessage());
    }

    @Test
    @DisplayName("UTC029 Chuyển khoản hóa đơn 0 đ -> 400")
    void utc029_zeroTransfer() {
        stock(variant(1, 10, 0, true));
        assertError(fails(request(RID, List.of(item(1, 1)), "150000", "TRANSFER", "150000")), 400, "INVALID_SALE",
                "Hóa đơn 0 đ không cần chuyển khoản, vui lòng chọn tiền mặt.");
        verifyNothingSaved();
    }

    // ==================== Gửi lại cùng requestId ====================

    @Test
    @DisplayName("UTC030 Gửi lại cùng requestId, cùng giỏ hàng và cách thanh toán -> trả hóa đơn cũ, không tạo mới")
    void utc030_duplicateSameCart() {
        stock(variant(1, 10, 0, true));
        when(repo.findOrderIdByRequest(RID)).thenReturn(Optional.of(40));
        when(repo.findOrderLines(40)).thenReturn(List.of(new OrderLine(800, 1, 2)));
        InStoreSaleDetailResponse sale = service.createSale(OWNER, request(RID, List.of(item(1, 1), item(1, 1)), null, "cash", "300000"));
        assertEquals(40, sale.orderId());
        verifyNothingSaved();
        verify(repo, never()).deductStock(anyInt(), anyInt());
    }

    @Test
    @DisplayName("UTC031 Gửi lại cùng requestId nhưng giỏ hàng khác -> 409 SALE_ALREADY_CREATED")
    void utc031_duplicateDifferentCart() {
        stock(variant(1, 10, 0, true));
        when(repo.findOrderIdByRequest(RID)).thenReturn(Optional.of(40));
        when(repo.findOrderLines(40)).thenReturn(List.of(new OrderLine(800, 1, 2)));
        assertError(fails(request(RID, List.of(item(1, 3)), null, "CASH", "450000")), 409, "SALE_ALREADY_CREATED",
                "Hóa đơn POS-" + TODAY + "-ABC123 đã được tạo từ lần bấm trước. Vui lòng kiểm tra lịch sử bán hàng.");
        verifyNothingSaved();
    }

    @Test
    @DisplayName("UTC032 Gửi lại cùng requestId, cùng giỏ nhưng đổi sang chuyển khoản -> 409 SALE_ALREADY_CREATED")
    void utc032_duplicateDifferentMethod() {
        stock(variant(1, 10, 0, true));
        when(repo.findOrderIdByRequest(RID)).thenReturn(Optional.of(40));
        when(repo.findOrderLines(40)).thenReturn(List.of(new OrderLine(800, 1, 2)));
        assertEquals("SALE_ALREADY_CREATED", fails(request(RID, List.of(item(1, 2)), null, "TRANSFER", "300000")).code);
    }

    // ==================== Hoàn tất hóa đơn ====================

    @Test
    @DisplayName("UTC033 Tiền mặt -> trừ tồn, ghi sổ kho, nhả giữ hàng, ghi payment, hoàn tất, xuất hóa đơn INV")
    void utc033_cashCompletes() {
        stock(variant(1, 10, 0, true));
        InStoreSaleDetailResponse sale = service.createSale(OWNER, request(RID, List.of(item(1, 2)), null, "CASH", "300000"));
        assertEquals("COMPLETED", sale.orderStatus());
        var order = inOrder(repo, warehouse);
        order.verify(repo).insertItem(eq(50), any(), eq(2), any());
        order.verify(repo).deductStock(1, 2);
        order.verify(warehouse).recordSold(1, 1, 2, 900, "POS_OUT:item:900", "Bán tại cửa hàng POS-" + TODAY + "-ABC123");
        order.verify(repo).releaseItems(50);
        order.verify(repo).insertPayment(eq(50), eq("CASH"), eq(new BigDecimal("300000")), any());
        order.verify(repo).markCompleted(eq(50), eq("CASH"), any());
        ArgumentCaptor<String> invoice = ArgumentCaptor.forClass(String.class);
        order.verify(repo).insertInvoice(eq(50), invoice.capture(), eq(1), any());
        assertTrue(invoice.getValue().matches("INV-" + TODAY + "-[0-9A-F]{6}"), invoice.getValue());
    }

    @Test
    @DisplayName("UTC034 Mã hóa đơn bán dạng POS-yyyyMMdd-XXXXXX, lưu requestId, trạng thái chờ")
    void utc034_orderNumberFormat() {
        stock(variant(1, 10, 0, true));
        service.createSale(OWNER, request(RID, List.of(item(1, 1)), null, "CASH", "150000"));
        ArgumentCaptor<String> number = ArgumentCaptor.forClass(String.class);
        verify(repo).insertOrder(number.capture(), eq(1), eq("CASH"), any(), any(), any(), eq(RID), any());
        assertTrue(number.getValue().matches("POS-" + TODAY + "-[0-9A-F]{6}"), number.getValue());
    }

    @Test
    @DisplayName("UTC035 Chuyển khoản -> tạo hóa đơn ONLINE chờ thanh toán, chưa trừ tồn, chưa xuất hóa đơn")
    void utc035_transferAwaitsPayment() {
        stock(variant(1, 10, 0, true));
        when(repo.findSale(50)).thenReturn(Optional.of(detail(50, "AWAITING_PAYMENT", "ONLINE")));
        InStoreSaleDetailResponse sale = service.createSale(OWNER, request(RID, List.of(item(1, 2)), null, "TRANSFER", "300000"));
        assertEquals("AWAITING_PAYMENT", sale.orderStatus());
        verify(repo).insertOrder(anyString(), eq(1), eq("ONLINE"), any(), any(), eq(new BigDecimal("300000")), eq(RID), any());
        verify(repo).insertItem(eq(50), any(), eq(2), any());
        verify(repo, never()).deductStock(anyInt(), anyInt());
        verify(repo, never()).markCompleted(anyInt(), anyString(), any());
        verify(repo, never()).insertInvoice(anyInt(), anyString(), anyInt(), any());
    }

    @Test
    @DisplayName("UTC036 Hoàn tất khi tồn vừa thay đổi (trừ tồn thất bại) -> 409, không đánh dấu hoàn tất")
    void utc036_completeStockChanged() {
        stock(variant(1, 10, 0, true));
        when(repo.deductStock(1, 2)).thenReturn(false);
        assertError(fails(request(RID, List.of(item(1, 2)), null, "CASH", "300000")), 409, "INVALID_SALE",
                "Tồn kho vừa thay đổi. Vui lòng tải lại sản phẩm và thử lại.");
        verify(repo, never()).markCompleted(anyInt(), anyString(), any());
        verify(repo, never()).insertPayment(anyInt(), anyString(), any(), any());
    }

    @Test
    @DisplayName("UTC037 complete() hóa đơn đã hoàn tất -> 400 SALE_NOT_PENDING; không tồn tại -> 404")
    void utc037_completeNotPendingOrMissing() {
        when(repo.lockSale(60)).thenReturn(Optional.of(new PendingSale(60, "POS-Y", 1, "COMPLETED", BigDecimal.TEN)));
        assertError(assertThrows(ApiException.class, () -> completer.complete(60, "CASH")), 400, "SALE_NOT_PENDING",
                "Hóa đơn không còn chờ thanh toán.");
        when(repo.lockSale(61)).thenReturn(Optional.empty());
        assertError(assertThrows(ApiException.class, () -> completer.complete(61, "CASH")), 404, "NOT_FOUND",
                "Không tìm thấy hóa đơn bán hàng tại quầy.");
    }

    // ==================== Hủy hóa đơn chờ chuyển khoản ====================

    @Test
    @DisplayName("UTC038 Hủy hóa đơn đã hoàn tất -> trả về nguyên trạng, không gọi PayOS")
    void utc038_cancelNotPending() {
        InStoreSaleDetailResponse sale = service.cancel(OWNER, 50);
        assertEquals("COMPLETED", sale.orderStatus());
        verify(payOS, never()).cancelPaymentLink(any(), anyInt());
        verify(repo, never()).markCancelled(anyInt(), anyString(), any());
    }

    @Test
    @DisplayName("UTC039 Hủy hóa đơn chờ chuyển khoản, PayOS hủy link được -> FAILED payment, nhả hàng, CANCELLED")
    void utc039_cancelAwaiting() {
        when(repo.findSale(50)).thenReturn(Optional.of(detail(50, "AWAITING_PAYMENT", "ONLINE")),
                Optional.of(detail(50, "CANCELLED", "ONLINE")));
        when(payOS.cancelPaymentLink(OWNER, 50)).thenReturn(false);
        InStoreSaleDetailResponse sale = service.cancel(OWNER, 50);
        assertEquals("CANCELLED", sale.orderStatus());
        verify(repo).failPendingPayments(50, "Người bán hủy hóa đơn");
        verify(repo).releaseItems(50);
        verify(repo).markCancelled(eq(50), eq("Người bán hủy hóa đơn"), any());
    }

    @Test
    @DisplayName("UTC040 Hủy nhưng PayOS báo khách vừa thanh toán -> không hủy")
    void utc040_cancelButJustPaid() {
        when(repo.findSale(50)).thenReturn(Optional.of(detail(50, "AWAITING_PAYMENT", "ONLINE")),
                Optional.of(detail(50, "COMPLETED", "ONLINE")));
        when(payOS.cancelPaymentLink(OWNER, 50)).thenReturn(true);
        assertEquals("COMPLETED", service.cancel(OWNER, 50).orderStatus());
        verify(repo, never()).markCancelled(anyInt(), anyString(), any());
        verify(repo, never()).releaseItems(anyInt());
    }

    @Test
    @DisplayName("UTC041 Hủy nhưng khi khóa lại hóa đơn đã được thanh toán -> không hủy")
    void utc041_cancelRaceWithPayment() {
        when(repo.findSale(50)).thenReturn(Optional.of(detail(50, "AWAITING_PAYMENT", "ONLINE")));
        when(repo.lockSale(50)).thenReturn(Optional.of(new PendingSale(50, "POS-X", 1, "COMPLETED", BigDecimal.TEN)));
        when(payOS.cancelPaymentLink(OWNER, 50)).thenReturn(false);
        service.cancel(OWNER, 50);
        verify(repo, never()).failPendingPayments(anyInt(), anyString());
        verify(repo, never()).markCancelled(anyInt(), anyString(), any());
    }

    @Test
    @DisplayName("UTC042 Hủy hóa đơn không tồn tại -> 404 NOT_FOUND")
    void utc042_cancelNotFound() {
        when(repo.findSale(404)).thenReturn(Optional.empty());
        assertError(assertThrows(ApiException.class, () -> service.cancel(OWNER, 404)), 404, "NOT_FOUND",
                "Không tìm thấy hóa đơn bán hàng tại quầy.");
        verify(payOS, never()).cancelPaymentLink(any(), anyInt());
    }

    // ==================== PayOS báo đã nhận chuyển khoản ====================

    @Test
    @DisplayName("UTC043 onTransferPaid hóa đơn đang chờ -> hoàn tất ONLINE, không ghi payment tiền mặt, có hóa đơn")
    void utc043_transferPaidCompletes() {
        completer.onTransferPaid(50);
        verify(repo).deductStock(1, 2);
        verify(repo).markCompleted(eq(50), eq("ONLINE"), any());
        verify(repo, never()).insertPayment(anyInt(), anyString(), any(), any());
        verify(repo).insertInvoice(eq(50), anyString(), eq(1), any());
    }

    @Test
    @DisplayName("UTC044 onTransferPaid hóa đơn đã hủy -> đánh dấu REFUND_PENDING, không trừ tồn")
    void utc044_transferPaidAfterCancel() {
        when(repo.lockSale(50)).thenReturn(Optional.of(new PendingSale(50, "POS-X", 1, "CANCELLED", BigDecimal.TEN)));
        completer.onTransferPaid(50);
        verify(repo).markRefundPending(50);
        verify(repo, never()).deductStock(anyInt(), anyInt());
        verify(repo, never()).markCompleted(anyInt(), anyString(), any());
    }

    @Test
    @DisplayName("UTC045 onTransferPaid hóa đơn không tồn tại hoặc đã hoàn tất -> không làm gì")
    void utc045_transferPaidMissingOrCompleted() {
        when(repo.lockSale(70)).thenReturn(Optional.empty());
        completer.onTransferPaid(70);
        when(repo.lockSale(71)).thenReturn(Optional.of(new PendingSale(71, "POS-Z", 1, "COMPLETED", BigDecimal.TEN)));
        completer.onTransferPaid(71);
        verify(repo, never()).markRefundPending(anyInt());
        verify(repo, never()).markCompleted(anyInt(), anyString(), any());
        verify(repo, never()).deductStock(anyInt(), anyInt());
    }

    // ==================== Lịch sử bán hàng ====================

    @Test
    @DisplayName("UTC046 listSales page -1, size 500 -> trang 0, tối đa 50 dòng, tính số trang")
    void utc046_listPagingCap() {
        when(repo.countSales(any())).thenReturn(120L);
        when(repo.findSales(any(), anyInt(), anyLong())).thenReturn(List.of());
        InStoreSalePageResponse page = service.listSales(null, null, null, null, null, -1, 500);
        verify(repo).findSales(any(), eq(50), eq(0L));
        assertEquals(120, page.total());
        assertEquals(3, page.totalPages());
    }

    @Test
    @DisplayName("UTC047 listSales size 0 -> 1 dòng/trang; page 2 size 10 -> offset 20")
    void utc047_listPagingMinimum() {
        when(repo.countSales(any())).thenReturn(5L);
        service.listSales(null, null, null, null, null, 0, 0);
        verify(repo).findSales(any(), eq(1), eq(0L));
        InStoreSalePageResponse page = service.listSales(null, null, null, null, null, 2, 10);
        verify(repo).findSales(any(), eq(10), eq(20L));
        assertEquals(1, page.totalPages());
    }

    @Test
    @DisplayName("UTC048 listSales lọc: từ khóa được trim, sellerId 0 bỏ qua, 'transfer' -> ONLINE")
    void utc048_listFilters() {
        when(repo.countSales(any())).thenReturn(0L);
        LocalDate from = LocalDate.of(2026, 11, 1), to = LocalDate.of(2026, 11, 30);
        service.listSales("  POS-1 ", from, to, 0, "transfer", 0, 10);
        ArgumentCaptor<Filter> f = ArgumentCaptor.forClass(Filter.class);
        verify(repo).countSales(f.capture());
        assertEquals(new Filter("POS-1", from, to, null, "ONLINE"), f.getValue());
        service.listSales("   ", null, null, 3, " ", 0, 10);
        verify(repo).countSales(new Filter(null, null, null, 3, null));
    }

    @Test
    @DisplayName("UTC049 listSales từ ngày sau đến ngày -> 400; cùng một ngày -> hợp lệ")
    void utc049_listDateRange() {
        assertError(assertThrows(ApiException.class, () -> service.listSales(null, LocalDate.of(2026, 12, 2),
                LocalDate.of(2026, 12, 1), null, null, 0, 10)), 400, "INVALID_SALE", "Từ ngày không được sau đến ngày.");
        when(repo.countSales(any())).thenReturn(0L);
        assertEquals(0, service.listSales(null, LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 1), null, null, 0, 10).total());
    }

    @Test
    @DisplayName("UTC050 listSales lọc phương thức không hợp lệ 'COD' -> 400")
    void utc050_listInvalidMethod() {
        assertEquals("Phương thức thanh toán chỉ được là tiền mặt hoặc chuyển khoản.", assertThrows(ApiException.class,
                () -> service.listSales(null, null, null, null, "COD", 0, 10)).getMessage());
    }

    @Test
    @DisplayName("UTC051 getSaleDetail không tồn tại -> 404")
    void utc051_detailNotFound() {
        when(repo.findSale(77)).thenReturn(Optional.empty());
        assertError(assertThrows(ApiException.class, () -> service.getSaleDetail(77)), 404, "NOT_FOUND",
                "Không tìm thấy hóa đơn bán hàng tại quầy.");
    }

    // ==================== Tổng tiền theo phương thức, giá biến thể ====================

    @Test
    @DisplayName("UTC052 paymentSummary Owner không truyền ngày -> hôm nay, toàn cửa hàng")
    void utc052_summaryOwnerDefaultToday() {
        PaymentSummary expected = new PaymentSummary(BigDecimal.TEN, 1, BigDecimal.ONE, 1);
        LocalDate today = LocalDate.now();
        when(repo.paymentSummary(today.atStartOfDay(), today.plusDays(1).atStartOfDay(), null)).thenReturn(expected);
        assertSame(expected, service.paymentSummary(OWNER, null, null));
    }

    @Test
    @DisplayName("UTC053 paymentSummary Family member -> chỉ đơn của mình, khoảng ngày gồm cả hai đầu")
    void utc053_summaryFamilyOwnSales() {
        LocalDate from = LocalDate.of(2026, 11, 1), to = LocalDate.of(2026, 11, 30);
        service.paymentSummary(FAMILY, from, to);
        verify(repo).paymentSummary(from.atStartOfDay(), LocalDate.of(2026, 12, 1).atStartOfDay(), 2);
    }

    @Test
    @DisplayName("UTC054 paymentSummary từ ngày sau đến ngày -> 400")
    void utc054_summaryInvalidRange() {
        assertEquals("Từ ngày không được sau đến ngày.", assertThrows(ApiException.class,
                () -> service.paymentSummary(OWNER, LocalDate.of(2026, 12, 5), LocalDate.of(2026, 12, 1))).getMessage());
        verify(repo, never()).paymentSummary(any(), any(), any());
    }

    @Test
    @DisplayName("UTC055 variantSales -> giá sau khuyến mãi, số còn bán = còn lại - hàng lỗi (không âm)")
    void utc055_variantSales() {
        Map<Integer, VariantStock> stocks = new LinkedHashMap<>();
        stocks.put(1, new VariantStock(new BigDecimal("150000"), 5));
        stocks.put(2, new VariantStock(new BigDecimal("150000"), 1));
        when(repo.findVariantStocks(10)).thenReturn(stocks);
        promoPrice.put(10, new BigDecimal("135000"));
        defects.put(1, 2);
        defects.put(2, 3);
        Map<Integer, VariantSale> result = service.variantSales(10);
        assertEquals(new VariantSale(new BigDecimal("135000"), 3), result.get(1));
        assertEquals(new VariantSale(new BigDecimal("135000"), 0), result.get(2));
    }

    // ---- InStoreSalesRepository.colorImage: ảnh dòng hóa đơn theo màu của biến thể ----

    private static final List<String> IMAGES = List.of("https://x/chinh.jpg", "https://x/den.jpg", "https://x/be.jpg");
    private static final String COLOR_DESC =
            "{\"v\":1,\"intro\":\"Áo\",\"imageColors\":{\"https://x/den.jpg\":\"Đen\",\"https://x/be.jpg\":\"Be\"}}";

    @Test
    @DisplayName("UTC056 colorImage -> ảnh đúng màu, không phân biệt hoa thường và dấu")
    void utc056_colorImageMatchesColor() {
        assertEquals("https://x/den.jpg", InStoreSalesRepository.colorImage(IMAGES, COLOR_DESC, "den"));
        assertEquals("https://x/be.jpg", InStoreSalesRepository.colorImage(IMAGES, COLOR_DESC, " BE "));
    }

    @Test
    @DisplayName("UTC057 colorImage -> màu chưa có ảnh riêng / mô tả chữ thường / null thì lấy ảnh chính")
    void utc057_colorImageFallsBackToMain() {
        assertEquals("https://x/chinh.jpg", InStoreSalesRepository.colorImage(IMAGES, COLOR_DESC, "Trắng"));
        assertEquals("https://x/chinh.jpg", InStoreSalesRepository.colorImage(IMAGES, "Áo thun cotton", "Đen"));
        assertEquals("https://x/chinh.jpg", InStoreSalesRepository.colorImage(IMAGES, null, null));
    }

    @Test
    @DisplayName("UTC058 colorImage -> ảnh đã xóa trong imageColors bị bỏ qua")
    void utc058_colorImageIgnoresDeletedImage() {
        String desc = "{\"v\":1,\"imageColors\":{\"https://x/da-xoa.jpg\":\"Đen\"}}";
        assertEquals("https://x/chinh.jpg", InStoreSalesRepository.colorImage(IMAGES, desc, "Đen"));
    }

    @Test
    @DisplayName("UTC059 colorImage -> sản phẩm không có ảnh thì trả null")
    void utc059_colorImageNoImages() {
        assertNull(InStoreSalesRepository.colorImage(List.of(), COLOR_DESC, "Đen"));
    }
}
