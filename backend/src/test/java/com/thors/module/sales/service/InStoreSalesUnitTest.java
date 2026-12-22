package com.thors.module.sales.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.thors.common.ApiException;
import com.thors.module.account.entity.Account;
import com.thors.module.account.repository.AccountRepository;
import com.thors.module.order.repository.OrderRepository;
import com.thors.module.order.service.OrderService;
import com.thors.module.payment.service.PayOSService;
import com.thors.module.promotion.dto.SalePrice;
import com.thors.module.promotion.service.PricingService;
import com.thors.module.promotion.service.ShopTime;
import com.thors.module.sales.dto.CreateInStoreSaleRequest;
import com.thors.module.sales.dto.CreateInStoreSaleRequest.ItemRequest;
import com.thors.module.sales.dto.HoldDraftRequest;
import com.thors.module.sales.dto.HoldDraftResponse;
import com.thors.module.sales.dto.InStoreSaleDetailResponse;
import com.thors.module.sales.dto.InStoreSalePageResponse;
import com.thors.module.sales.dto.PaymentSummary;
import com.thors.module.sales.dto.SellerOption;
import com.thors.module.sales.dto.VariantBarcode;
import com.thors.module.sales.dto.VariantSale;
import com.thors.module.sales.entity.InStoreOrder;
import com.thors.module.sales.entity.InStoreOrderItem;
import com.thors.module.sales.repository.InStoreOrderRepository;
import com.thors.module.sales.repository.InStoreSalesRepository;
import com.thors.module.sales.repository.InStoreSalesRepository.Filter;
import com.thors.module.sales.repository.InStoreSalesRepository.Variant;
import com.thors.module.sales.repository.InStoreSalesRepository.VariantPrice;
import com.thors.module.sales.repository.InStoreSalesRepository.VariantStock;
import com.thors.module.warehouse.repository.WarehouseStore;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.IntStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.springframework.test.util.ReflectionTestUtils;

/**
 * Unit test cho chức năng "Bán tại quầy" (InStoreSalesService, InStoreSaleCompleter, InStoreSalesScheduler,
 * InStoreSalesRepository.colorImage), viết theo sheet "InStoreSales" của Report-5.1_Unit Test (UTC-POS-001..108).
 * Mỗi test mang đúng mã Test Case ID trong sheet.
 */
@DisplayName("Bán tại quầy - Unit Test")
class InStoreSalesUnitTest {

    static final String BAD_DATA = "Dữ liệu hóa đơn không hợp lệ. Vui lòng tải lại trang.";
    static final String NUMBER = "POS-20261214-ABC123";
    static final String RID = "req-12345678";
    static final Account OWNER = account(1, "OWNER");
    static final Account FAMILY = account(2, "FAMILY_MEMBER");

    // Tài khoản người bán theo vai trò
    static Account account(int id, String role) {
        return new Account(id, role, "User " + id, "", "u" + id + "@thors.vn", null, null, "ACTIVE",
                null, null, null, 0, null);
    }

    // Số tiền
    static BigDecimal vnd(long value) {
        return BigDecimal.valueOf(value);
    }

    // So sánh số tiền theo giá trị
    static void money(long expected, BigDecimal actual) {
        assertNotNull(actual);
        assertEquals(0, vnd(expected).compareTo(actual), "expected " + expected + " but was " + actual);
    }

    // Đọc trường private của entity
    static Object field(Object target, String name) {
        return ReflectionTestUtils.getField(target, name);
    }

    // Kiểm tra lỗi ApiException: HTTP status, mã lỗi và câu thông báo
    static void api(int status, String code, String message, Executable call) {
        ApiException e = assertThrows(ApiException.class, call);
        assertEquals(status, e.status);
        assertEquals(code, e.code);
        assertEquals(message, e.getMessage());
    }

    // Biến thể 101: Áo thun, màu Đen, size M, giá 150.000đ (sản phẩm 10)
    static Variant shirt(int available) {
        return new Variant(101, 10, "Áo thun", "M", "Đen", vnd(150000), available, true);
    }

    // Biến thể 102: Quần jean, màu Xanh, size 32, giá 300.000đ (sản phẩm 11)
    static Variant jeans(int available) {
        return new Variant(102, 11, "Quần jean", "32", "Xanh", vnd(300000), available, true);
    }

    // Một dòng hàng gửi lên
    static ItemRequest item(Integer detailId, Integer quantity) {
        return new ItemRequest(detailId, quantity);
    }

    // Đơn tại quầy có 1 dòng Áo thun (dòng id 900), đang chờ thanh toán
    static InStoreOrder order(int orderId, String requestKey, int sellerId, String method, int quantity, long discount) {
        InStoreOrder o = new InStoreOrder(NUMBER, sellerId, method, requestKey, ShopTime.nowUtc());
        ReflectionTestUtils.setField(o, "orderId", orderId);
        InStoreOrderItem line = new InStoreOrderItem(101, quantity, vnd(150000), vnd(150000), null, "Áo thun", "M", "Đen");
        ReflectionTestUtils.setField(line, "orderItemId", 900);
        o.fill(List.of(line), vnd(discount));
        return o;
    }

    // Hóa đơn chờ (giữ hàng) của tab "tab-0001", giữ quantity chiếc Áo thun
    static InStoreOrder draft(int sellerId, int quantity) {
        return order(40, InStoreOrder.DRAFT_KEY + "tab-0001", sellerId, InStoreOrder.CASH, quantity, 0);
    }

    // Chi tiết hóa đơn trả về giao diện
    static InStoreSaleDetailResponse detail(int orderId) {
        return new InStoreSaleDetailResponse(orderId, NUMBER, LocalDateTime.of(2026, 12, 14, 9, 0), "User 1",
                vnd(300000), BigDecimal.ZERO, vnd(300000), "COMPLETED", "CASH", "PAID", List.of());
    }

    // Dữ liệu bấm thanh toán, mặc định là Mẫu S của UTC-POS-001
    static final class Sale {
        String requestId = RID;
        List<ItemRequest> items = new ArrayList<>(List.of(item(101, 2)));
        BigDecimal discount = BigDecimal.ZERO;
        String method = "CASH";
        BigDecimal expected = vnd(300000);
        String draftKey;

        CreateInStoreSaleRequest build() {
            return new CreateInStoreSaleRequest(requestId, items, discount, method, expected, draftKey);
        }
    }

    // ================================================================== InStoreSalesService

    /** Phần dùng chung: các repository, kho, payOS, giá khuyến mãi giả lập. */
    abstract static class ServiceTests {
        InStoreOrderRepository orders;
        InStoreSalesRepository sales;
        InStoreSaleCompleter completer;
        PricingService pricing;
        PayOSService payOS;
        WarehouseStore warehouse;
        OrderRepository orderRecords;
        OrderService orderService;
        InStoreSalesService service;
        // Biến thể có trong kho; số chiếc lỗi theo biến thể; số tiền giảm khuyến mãi theo sản phẩm
        final Map<Integer, Variant> stock = new LinkedHashMap<>();
        final Map<Integer, Integer> defects = new HashMap<>();
        final Map<Integer, Long> promotionOff = new HashMap<>();

        @BeforeEach
        void setUp() {
            orders = mock(InStoreOrderRepository.class);
            sales = mock(InStoreSalesRepository.class);
            completer = mock(InStoreSaleCompleter.class);
            pricing = mock(PricingService.class);
            payOS = mock(PayOSService.class);
            warehouse = mock(WarehouseStore.class);
            orderRecords = mock(OrderRepository.class);
            orderService = mock(OrderService.class);
            service = new InStoreSalesService(orders, sales, completer, pricing, payOS, warehouse, orderRecords, orderService);

            // Câu SQL khóa biến thể trả số còn bán được đã trừ hàng lỗi; biến thể không có thì bỏ qua
            when(sales.lockVariants(anyCollection())).thenAnswer(i -> {
                Map<Integer, Variant> found = new LinkedHashMap<>();
                for (Integer id : i.<java.util.Collection<Integer>>getArgument(0)) {
                    if (stock.containsKey(id)) {
                        Variant v = stock.get(id);
                        found.put(id, v.withAvailable(v.available() - defects.getOrDefault(id, 0)));
                    }
                }
                return found;
            });
            // Sản phẩm có khuyến mãi id=7 thì giảm theo promotionOff, không có thì giữ giá gốc
            when(pricing.quoter()).thenReturn((productId, price) -> {
                Long off = promotionOff.get(productId);
                return off == null ? new SalePrice(price, price, null) : new SalePrice(price, price.subtract(vnd(off)), 7);
            });
            stock(shirt(5));
            stock(jeans(3));
            // save cấp id 50 cho đơn mới
            when(orders.save(any(InStoreOrder.class))).thenAnswer(i -> {
                InStoreOrder o = i.getArgument(0);
                if (o.orderId() == null) {
                    ReflectionTestUtils.setField(o, "orderId", 50);
                }
                return o;
            });
            when(sales.findSale(anyInt())).thenAnswer(i -> Optional.of(detail(i.getArgument(0))));
        }

        // Cho kho có biến thể v
        void stock(Variant v) {
            stock.put(v.detailId(), v);
        }

        // Cho tab "tab-0001" có hóa đơn chờ d
        void hasDraft(InStoreOrder d) {
            when(orders.lockByRequestKey(InStoreOrder.DRAFT_KEY + "tab-0001")).thenReturn(Optional.of(d));
        }

        // Đơn đã được truyền vào orders.save
        InStoreOrder saved() {
            ArgumentCaptor<InStoreOrder> captor = ArgumentCaptor.forClass(InStoreOrder.class);
            verify(orders).save(captor.capture());
            return captor.getValue();
        }

        // Dòng hàng duy nhất của đơn
        static InStoreOrderItem onlyLine(InStoreOrder o) {
            assertEquals(1, o.items().size());
            return o.items().get(0);
        }
    }

    @Nested
    @DisplayName("InStoreSalesService.createSale(Account seller, CreateInStoreSaleRequest request)")
    class CreateSaleTests extends ServiceTests {

        // Thanh toán thành công, trả đơn đã lưu
        InStoreOrder created(Account seller, Sale s) {
            assertEquals(50, service.createSale(seller, s.build()).orderId());
            return saved();
        }

        // Lỗi khi thanh toán: không lưu, không chốt đơn
        void rejected(int status, String code, String message, Account seller, Sale s) {
            api(status, code, message, () -> service.createSale(seller, s.build()));
            verify(orders, never()).save(any());
            verify(completer, never()).complete(anyInt(), any());
        }

        // Lỗi 400 INVALID_SALE
        void invalid(String message, Account seller, Sale s) {
            rejected(400, "INVALID_SALE", message, seller, s);
        }

        // Lỗi 400 dữ liệu gửi lên sai
        void bad(Sale s) {
            invalid(BAD_DATA, OWNER, s);
        }

        @Test
        @DisplayName("UTC-POS-001: Thanh toán tiền mặt: lưu đơn rồi chốt ngay")
        void pos001() {
            InStoreOrder o = created(OWNER, new Sale());

            InOrder order = inOrder(warehouse, orders, completer);
            order.verify(warehouse).lock();
            order.verify(orders).findByRequestKey("pos:" + RID);
            order.verify(orders).save(o);
            order.verify(completer).complete(50, "CASH");
            assertEquals(1, o.sellerId());
            assertEquals("CASH", o.paymentMethod());
            assertEquals("pos:" + RID, field(o, "requestKey"));
            String today = ShopTime.today().format(DateTimeFormatter.BASIC_ISO_DATE);
            assertTrue(o.orderNumber().matches("POS-" + today + "-[A-Z0-9]{6}"), o.orderNumber());
            InStoreOrderItem line = onlyLine(o);
            assertEquals(101, line.detailId());
            assertEquals(2, line.quantity());
            money(300000, o.totalAmount());
            assertNull(field(o, "paymentExpiresAt"));
        }

        @Test
        @DisplayName("UTC-POS-002: Chuyển khoản: giữ hàng 20 phút chờ khách trả, chưa chốt đơn")
        void pos002() {
            Sale s = new Sale();
            s.method = "transfer";
            LocalDateTime before = ShopTime.nowUtc().plusMinutes(20);

            InStoreOrder o = created(OWNER, s);

            LocalDateTime expires = (LocalDateTime) field(o, "paymentExpiresAt");
            assertEquals(InStoreOrder.TRANSFER, o.paymentMethod());
            assertTrue(o.isAwaitingPayment());
            assertFalse(expires.isBefore(before));
            assertFalse(expires.isAfter(ShopTime.nowUtc().plusMinutes(20)));
            verify(completer, never()).complete(anyInt(), any());
        }

        @Test
        @DisplayName("UTC-POS-003: Gộp các dòng cùng biến thể")
        void pos003() {
            Sale s = new Sale();
            s.items = List.of(item(101, 1), item(101, 1));

            assertEquals(2, onlyLine(created(OWNER, s)).quantity());
        }

        @Test
        @DisplayName("UTC-POS-004: Sản phẩm đang khuyến mãi bán theo giá sau khuyến mãi")
        void pos004() {
            promotionOff.put(11, 30000L);
            Sale s = new Sale();
            s.items = List.of(item(102, 1));
            s.expected = vnd(270000);

            InStoreOrderItem line = onlyLine(created(OWNER, s));

            money(270000, line.total());
            money(300000, (BigDecimal) field(line, "originalPrice"));
            assertEquals(7, field(line, "promotionId"));
        }

        @Test
        @DisplayName("UTC-POS-005: Chủ cửa hàng giảm giá tay 30.000đ")
        void pos005() {
            Sale s = new Sale();
            s.discount = vnd(30000);

            InStoreOrder o = created(OWNER, s);

            money(30000, (BigDecimal) field(o, "discountAmount"));
            money(270000, o.totalAmount());
        }

        @Test
        @DisplayName("UTC-POS-006: Thành viên gia đình giảm đúng 10%")
        void pos006() {
            Sale s = new Sale();
            s.discount = vnd(30000);

            money(270000, created(FAMILY, s).totalAmount());
        }

        @Test
        @DisplayName("UTC-POS-007: Thành viên gia đình giảm quá 10%")
        void pos007() {
            Sale s = new Sale();
            s.discount = vnd(30001);
            invalid("Thành viên gia đình chỉ được giảm tối đa 10% tổng tiền hàng.", FAMILY, s);
        }

        @Test
        @DisplayName("UTC-POS-008: Giảm bằng tổng tiền, trả tiền mặt 0đ")
        void pos008() {
            Sale s = new Sale();
            s.discount = vnd(300000);

            money(0, created(OWNER, s).totalAmount());
            verify(completer).complete(50, "CASH");
        }

        @Test
        @DisplayName("UTC-POS-009: Giảm vượt tổng tiền")
        void pos009() {
            Sale s = new Sale();
            s.discount = vnd(300001);
            invalid("Giảm giá không được vượt tổng tiền hàng.", OWNER, s);
        }

        @Test
        @DisplayName("UTC-POS-010: Chuyển khoản 0đ")
        void pos010() {
            Sale s = new Sale();
            s.discount = vnd(300000);
            s.method = "TRANSFER";
            bad(s);
        }

        @Test
        @DisplayName("UTC-POS-011: Giảm giá có số lẻ")
        void pos011() {
            Sale s = new Sale();
            s.discount = new BigDecimal("1000.5");
            bad(s);
        }

        @Test
        @DisplayName("UTC-POS-012: Giảm giá âm")
        void pos012() {
            Sale s = new Sale();
            s.discount = vnd(-1);
            bad(s);
        }

        @Test
        @DisplayName("UTC-POS-013: Không gửi giảm giá coi như 0")
        void pos013() {
            Sale s = new Sale();
            s.discount = null;

            InStoreOrder o = created(OWNER, s);

            money(0, (BigDecimal) field(o, "discountAmount"));
            money(300000, o.totalAmount());
        }

        @Test
        @DisplayName("UTC-POS-014: Thiếu requestId")
        void pos014() {
            Sale s = new Sale();
            s.requestId = null;
            bad(s);
        }

        @Test
        @DisplayName("UTC-POS-015: requestId 7 ký tự")
        void pos015() {
            Sale s = new Sale();
            s.requestId = "abc1234";
            bad(s);
        }

        @Test
        @DisplayName("UTC-POS-016: requestId 8 ký tự được nhận")
        void pos016() {
            Sale s = new Sale();
            s.requestId = "abcd-123";

            assertEquals("pos:abcd-123", field(created(OWNER, s), "requestKey"));
        }

        @Test
        @DisplayName("UTC-POS-017: requestId 64 ký tự được nhận")
        void pos017() {
            Sale s = new Sale();
            s.requestId = "A".repeat(64);

            assertEquals("pos:" + s.requestId, field(created(OWNER, s), "requestKey"));
        }

        @Test
        @DisplayName("UTC-POS-018: requestId 65 ký tự")
        void pos018() {
            Sale s = new Sale();
            s.requestId = "A".repeat(65);
            bad(s);
        }

        @Test
        @DisplayName("UTC-POS-019: requestId có dấu gạch dưới")
        void pos019() {
            Sale s = new Sale();
            s.requestId = "abc_12345";
            bad(s);
        }

        @Test
        @DisplayName("UTC-POS-020: Hóa đơn không có sản phẩm")
        void pos020() {
            Sale s = new Sale();
            s.items = List.of();
            bad(s);
        }

        @Test
        @DisplayName("UTC-POS-021: 100 dòng được nhận")
        void pos021() {
            stock(shirt(100));
            Sale s = new Sale();
            s.items = Collections.nCopies(100, item(101, 1));
            s.expected = vnd(15_000_000);

            assertEquals(100, onlyLine(created(OWNER, s)).quantity());
        }

        @Test
        @DisplayName("UTC-POS-022: 101 dòng")
        void pos022() {
            Sale s = new Sale();
            s.items = Collections.nCopies(101, item(101, 1));
            bad(s);
            verify(warehouse, never()).lock();
        }

        @Test
        @DisplayName("UTC-POS-023: Số lượng bằng 0")
        void pos023() {
            Sale s = new Sale();
            s.items = List.of(item(101, 0));
            bad(s);
        }

        @Test
        @DisplayName("UTC-POS-024: Thiếu mã biến thể")
        void pos024() {
            Sale s = new Sale();
            s.items = List.of(item(null, 1));
            bad(s);
        }

        @Test
        @DisplayName("UTC-POS-025: Tổng số lượng tràn số")
        void pos025() {
            Sale s = new Sale();
            s.items = List.of(item(101, Integer.MAX_VALUE), item(101, 1));
            bad(s);
        }

        @Test
        @DisplayName("UTC-POS-026: Phương thức thanh toán không hợp lệ")
        void pos026() {
            Sale s = new Sale();
            s.method = "CARD";
            bad(s);
        }

        @Test
        @DisplayName("UTC-POS-027: Thiếu phương thức thanh toán")
        void pos027() {
            Sale s = new Sale();
            s.method = null;
            bad(s);
        }

        @Test
        @DisplayName("UTC-POS-028: Thiếu tổng tiền giao diện đang hiển thị")
        void pos028() {
            Sale s = new Sale();
            s.expected = null;
            bad(s);
        }

        @Test
        @DisplayName("UTC-POS-029: draftKey có ký tự không hợp lệ")
        void pos029() {
            Sale s = new Sale();
            s.draftKey = "bad key!";
            bad(s);
        }

        @Test
        @DisplayName("UTC-POS-030: Giá vừa đổi do khuyến mãi")
        void pos030() {
            promotionOff.put(11, 30000L);
            Sale s = new Sale();
            s.items = List.of(item(102, 1));
            s.expected = vnd(300000);
            rejected(409, "PRICE_CHANGED",
                    "Giá sản phẩm vừa thay đổi do khuyến mãi. Đã cập nhật lại giá, vui lòng kiểm tra và thanh toán lại.", OWNER, s);
        }

        @Test
        @DisplayName("UTC-POS-031: Biến thể không còn tồn tại")
        void pos031() {
            stock.remove(101);
            invalid("Có sản phẩm trong hóa đơn hiện không bán được, vui lòng xóa khỏi hóa đơn.", OWNER, new Sale());
        }

        @Test
        @DisplayName("UTC-POS-032: Biến thể đã ngừng bán")
        void pos032() {
            stock(new Variant(101, 10, "Áo thun", "M", "Đen", vnd(150000), 5, false));
            invalid("Áo thun · Đen · M hiện không bán được, vui lòng xóa khỏi hóa đơn.", OWNER, new Sale());
        }

        @Test
        @DisplayName("UTC-POS-033: Mua 6 khi chỉ còn 5")
        void pos033() {
            Sale s = new Sale();
            s.items = List.of(item(101, 6));
            s.expected = vnd(900000);
            invalid("Áo thun · Đen · M chỉ có 5 sản phẩm có thể bán.", OWNER, s);
        }

        @Test
        @DisplayName("UTC-POS-034: Mua đúng 5 khi còn 5")
        void pos034() {
            Sale s = new Sale();
            s.items = List.of(item(101, 5));
            s.expected = vnd(750000);

            assertEquals(5, onlyLine(created(OWNER, s)).quantity());
        }

        @Test
        @DisplayName("UTC-POS-035: Hàng lỗi không tính là còn bán được")
        void pos035() {
            defects.put(101, 1);
            Sale s = new Sale();
            s.items = List.of(item(101, 5));
            s.expected = vnd(750000);
            invalid("Áo thun · Đen · M chỉ có 4 sản phẩm có thể bán.", OWNER, s);
        }

        @Test
        @DisplayName("UTC-POS-036: Hàng tab đang giữ được tính vào số bán được, hóa đơn chờ thành hóa đơn bán")
        void pos036() {
            InStoreOrder d = draft(1, 2);
            hasDraft(d);
            stock(shirt(3));
            Sale s = new Sale();
            s.items = List.of(item(101, 5));
            s.expected = vnd(750000);
            s.draftKey = "tab-0001";

            assertEquals(40, service.createSale(OWNER, s.build()).orderId());

            assertSame(d, saved());
            verify(orders, never()).delete(any());
            verify(completer).complete(40, "CASH");
            assertEquals("pos:" + RID, field(d, "requestKey"));
            assertEquals(5, onlyLine(d).quantity());
            assertEquals(5, onlyLine(d).reservedQuantity());
            money(750000, d.totalAmount());
            // Hóa đơn chờ tạo từ hôm khác thì lấy mã mới theo ngày thanh toán
            assertTrue(d.orderNumber().startsWith("POS-" + ShopTime.today().format(DateTimeFormatter.BASIC_ISO_DATE)));
        }

        @Test
        @DisplayName("UTC-POS-037: Hóa đơn chờ của người bán khác")
        void pos037() {
            hasDraft(draft(2, 2));
            Sale s = new Sale();
            s.draftKey = "tab-0001";
            rejected(403, "FORBIDDEN", BAD_DATA, OWNER, s);
        }

        @Test
        @DisplayName("UTC-POS-038: Bấm thanh toán lặp lại cùng nội dung trả đơn cũ")
        void pos038() {
            when(orders.findByRequestKey("pos:" + RID)).thenReturn(Optional.of(order(60, "pos:" + RID, 1, "CASH", 2, 0)));

            assertEquals(60, service.createSale(OWNER, new Sale().build()).orderId());
            verify(orders, never()).save(any());
            verify(sales, never()).lockVariants(any());
        }

        @Test
        @DisplayName("UTC-POS-039: Bấm thanh toán lặp lại nhưng nội dung khác")
        void pos039() {
            when(orders.findByRequestKey("pos:" + RID)).thenReturn(Optional.of(order(60, "pos:" + RID, 1, "CASH", 2, 0)));
            Sale s = new Sale();
            s.items = List.of(item(101, 3));
            s.expected = vnd(450000);
            rejected(409, "SALE_ALREADY_CREATED",
                    "Hóa đơn " + NUMBER + " đã được tạo từ lần bấm trước. Vui lòng kiểm tra lịch sử bán hàng.", OWNER, s);
        }

        @Test
        @DisplayName("UTC-POS-040: Không gửi dữ liệu thanh toán")
        void pos040() {
            api(400, "INVALID_SALE", BAD_DATA, () -> service.createSale(OWNER, null));
            verify(orders, never()).save(any());
        }
    }

    @Nested
    @DisplayName("InStoreSalesService.holdDraft(Account seller, String draftKey, HoldDraftRequest request)")
    class HoldDraftTests extends ServiceTests {

        // Giữ hàng cho tab "tab-0001"
        HoldDraftResponse hold(Account seller, ItemRequest... items) {
            return service.holdDraft(seller, "tab-0001", new HoldDraftRequest(List.of(items)));
        }

        @Test
        @DisplayName("UTC-POS-041: Tạo hóa đơn chờ giữ hàng cho tab")
        void pos041() {
            HoldDraftResponse r = hold(OWNER, item(101, 2));

            InStoreOrder d = saved();
            assertEquals(InStoreOrder.DRAFT_KEY + "tab-0001", field(d, "requestKey"));
            assertEquals(1, d.sellerId());
            assertEquals(2, onlyLine(d).reservedQuantity());
            assertEquals(d.orderNumber(), r.orderNumber());
            assertEquals(List.of(new HoldDraftResponse.Line(101, 2, 5, vnd(150000), vnd(150000))), r.lines());
            assertEquals(1200, r.holdSeconds());
        }

        @Test
        @DisplayName("UTC-POS-042: Tăng số lượng, cộng cả hàng tab đang giữ")
        void pos042() {
            InStoreOrder d = draft(1, 2);
            ReflectionTestUtils.setField(d, "orderDate", ShopTime.nowUtc().minusMinutes(15));
            hasDraft(d);
            stock(shirt(3));
            LocalDateTime before = ShopTime.nowUtc();

            HoldDraftResponse r = hold(OWNER, item(101, 4));

            assertSame(d, saved());
            assertEquals(4, onlyLine(d).quantity());
            assertEquals(List.of(new HoldDraftResponse.Line(101, 4, 5, vnd(150000), vnd(150000))), r.lines());
            assertEquals(1200, r.holdSeconds());
            // Đổi giỏ thì đồng hồ giữ hàng 20 phút tính lại từ bây giờ
            assertFalse(((LocalDateTime) field(d, "orderDate")).isBefore(before));
        }

        @Test
        @DisplayName("UTC-POS-043: Giảm số lượng đang giữ không cần kiểm tra lại")
        void pos043() {
            hasDraft(draft(1, 3));
            stock(new Variant(101, 10, "Áo thun", "M", "Đen", vnd(150000), 0, false));

            HoldDraftResponse r = hold(OWNER, item(101, 2));

            assertEquals(List.of(new HoldDraftResponse.Line(101, 2, 3, vnd(150000), vnd(150000))), r.lines());
        }

        @Test
        @DisplayName("UTC-POS-044: Giỏ rỗng thì bỏ hóa đơn chờ")
        void pos044() {
            InStoreOrder d = draft(1, 2);
            hasDraft(d);

            HoldDraftResponse r = hold(OWNER);

            verify(orders).delete(d);
            verify(orders, never()).save(any());
            assertEquals(new HoldDraftResponse(null, List.of()), r);
        }

        @Test
        @DisplayName("UTC-POS-045: Không gửi danh sách, tab chưa có hóa đơn chờ")
        void pos045() {
            HoldDraftResponse r = service.holdDraft(OWNER, "tab-0001", null);

            assertEquals(new HoldDraftResponse(null, List.of()), r);
            verify(orders, never()).delete(any());
            verify(orders, never()).save(any());
        }

        @Test
        @DisplayName("UTC-POS-046: Thiếu draftKey")
        void pos046() {
            api(400, "INVALID_SALE", BAD_DATA,
                    () -> service.holdDraft(OWNER, null, new HoldDraftRequest(List.of(item(101, 1)))));
            verify(warehouse, never()).lock();
        }

        @Test
        @DisplayName("UTC-POS-047: draftKey 5 ký tự")
        void pos047() {
            api(400, "INVALID_SALE", BAD_DATA,
                    () -> service.holdDraft(OWNER, "short", new HoldDraftRequest(List.of(item(101, 1)))));
        }

        @Test
        @DisplayName("UTC-POS-048: Giữ 6 khi chỉ còn 5")
        void pos048() {
            api(400, "INVALID_SALE", "Áo thun · Đen · M chỉ có 5 sản phẩm có thể bán.", () -> hold(OWNER, item(101, 6)));
            verify(orders, never()).save(any());
        }

        @Test
        @DisplayName("UTC-POS-049: Hóa đơn chờ của người bán khác")
        void pos049() {
            hasDraft(draft(2, 2));

            api(403, "FORBIDDEN", BAD_DATA, () -> hold(OWNER, item(101, 1)));
        }

        @Test
        @DisplayName("UTC-POS-050: Hóa đơn chờ ghi giá khuyến mãi nhưng chưa gắn mã khuyến mãi")
        void pos050() {
            promotionOff.put(11, 30000L);

            HoldDraftResponse r = hold(OWNER, item(102, 1));

            InStoreOrderItem line = onlyLine(saved());
            money(270000, line.total());
            assertNull(field(line, "promotionId"));
            // Giao diện lấy giá mới nhất từ kết quả giữ hàng
            assertEquals(List.of(new HoldDraftResponse.Line(102, 1, 3, vnd(270000), vnd(300000))), r.lines());
        }

        // Bấm "Tiếp tục giữ" (fit = true) cho tab "tab-0001"
        HoldDraftResponse renew(ItemRequest... items) {
            return service.holdDraft(OWNER, "tab-0001", new HoldDraftRequest(List.of(items), true));
        }

        @Test
        @DisplayName("UTC-POS-051: Tiếp tục giữ: dòng thiếu hàng giảm về số còn bán được")
        void pos051() {
            InStoreOrder d = draft(1, 2);
            hasDraft(d);
            stock(shirt(1));

            HoldDraftResponse r = renew(item(101, 5));

            assertSame(d, saved());
            assertEquals(3, onlyLine(d).quantity());
            assertEquals(List.of(new HoldDraftResponse.Line(101, 3, 3, vnd(150000), vnd(150000))), r.lines());
            assertEquals(1200, r.holdSeconds());
        }

        @Test
        @DisplayName("UTC-POS-052: Tiếp tục giữ: bỏ dòng đã ngừng bán, không báo lỗi")
        void pos052() {
            stock(new Variant(102, 11, "Quần jean", "32", "Xanh", vnd(300000), 3, false));

            HoldDraftResponse r = renew(item(101, 2), item(102, 1));

            InStoreOrderItem line = onlyLine(saved());
            assertEquals(101, line.detailId());
            assertEquals(2, line.quantity());
            assertEquals(List.of(new HoldDraftResponse.Line(101, 2, 5, vnd(150000), vnd(150000))), r.lines());
        }

        @Test
        @DisplayName("UTC-POS-053: Tiếp tục giữ: mọi dòng đều hết hàng thì không giữ gì")
        void pos053() {
            stock(shirt(1));
            defects.put(101, 1);

            HoldDraftResponse r = renew(item(101, 2));

            assertEquals(new HoldDraftResponse(null, List.of(), 0), r);
            verify(orders, never()).save(any());
            verify(orders, never()).delete(any());
        }

        @Test
        @DisplayName("UTC-POS-054: Tiếp tục giữ: hóa đơn chờ cũ có mọi dòng đã ngừng bán thì bị xóa")
        void pos054() {
            InStoreOrder d = draft(1, 2);
            hasDraft(d);
            stock(new Variant(101, 10, "Áo thun", "M", "Đen", vnd(150000), 0, false));

            HoldDraftResponse r = renew(item(101, 2));

            verify(orders).delete(d);
            verify(orders, never()).save(any());
            assertEquals(new HoldDraftResponse(null, List.of(), 0), r);
        }
    }

    @Nested
    @DisplayName("InStoreSalesService.releaseDraft(Account seller, String draftKey)")
    class ReleaseDraftTests extends ServiceTests {

        @Test
        @DisplayName("UTC-POS-055: Bỏ hóa đơn chờ của tab")
        void pos055() {
            InStoreOrder d = draft(1, 2);
            hasDraft(d);

            service.releaseDraft(OWNER, "tab-0001");

            InOrder order = inOrder(warehouse, orders);
            order.verify(warehouse).lock();
            order.verify(orders).delete(d);
        }

        @Test
        @DisplayName("UTC-POS-056: draftKey rỗng thì không làm gì")
        void pos056() {
            service.releaseDraft(OWNER, "  ");

            verifyNoInteractions(warehouse, orders);
        }

        @Test
        @DisplayName("UTC-POS-057: Hóa đơn chờ của người bán khác")
        void pos057() {
            hasDraft(draft(2, 2));

            api(403, "FORBIDDEN", BAD_DATA, () -> service.releaseDraft(OWNER, "tab-0001"));
            verify(orders, never()).delete(any());
        }
    }

    @Nested
    @DisplayName("InStoreSalesService.releaseIdleDrafts()")
    class ReleaseIdleDraftsTests extends ServiceTests {

        @Test
        @DisplayName("UTC-POS-058: Xóa các hóa đơn chờ quá 20 phút không thao tác")
        void pos058() {
            List<InStoreOrder> idle = List.of(draft(1, 1), draft(3, 2));
            when(orders.lockIdleDrafts(eq(InStoreOrder.DRAFT_KEY), any())).thenReturn(idle);
            LocalDateTime before = ShopTime.nowUtc().minusMinutes(20);

            assertEquals(2, service.releaseIdleDrafts());

            ArgumentCaptor<LocalDateTime> cutoff = ArgumentCaptor.forClass(LocalDateTime.class);
            InOrder order = inOrder(warehouse, orders);
            order.verify(warehouse).lock();
            order.verify(orders).lockIdleDrafts(eq(InStoreOrder.DRAFT_KEY), cutoff.capture());
            order.verify(orders).deleteAll(idle);
            assertFalse(cutoff.getValue().isBefore(before));
            assertFalse(cutoff.getValue().isAfter(ShopTime.nowUtc().minusMinutes(20)));
        }
    }

    /** Đơn 50 đang chờ khách chuyển khoản. */
    abstract static class TransferTests extends ServiceTests {
        InStoreOrder pending;

        @BeforeEach
        void awaiting() {
            pending = order(50, "pos:" + RID, 1, InStoreOrder.TRANSFER, 2, 0);
            when(orders.isAwaitingTransfer(50)).thenReturn(true);
            when(payOS.cancelPaymentLink(OWNER, 50)).thenReturn(false);
            when(completer.lockAwaiting(50)).thenReturn(Optional.of(pending));
        }
    }

    @Nested
    @DisplayName("InStoreSalesService.cancel(Account seller, int orderId, String draftKey)")
    class CancelTests extends TransferTests {

        @Test
        @DisplayName("UTC-POS-059: Hủy đơn chờ chuyển khoản, trả hàng về kho")
        void pos059() {
            assertEquals(50, service.cancel(OWNER, 50, null).orderId());

            InOrder order = inOrder(payOS, sales);
            order.verify(payOS).cancelPaymentLink(OWNER, 50);
            order.verify(sales).failPendingPayments(50, "Người bán hủy hóa đơn");
            assertTrue(pending.isCancelled());
            assertEquals("Người bán hủy hóa đơn", field(pending, "cancelReason"));
            assertEquals(0, onlyLine(pending).reservedQuantity());
            verify(orders, never()).save(any());
        }

        @Test
        @DisplayName("UTC-POS-060: Hủy đơn và giữ lại hàng vào giỏ của tab")
        void pos060() {
            service.cancel(OWNER, 50, "tab-0001");

            assertTrue(pending.isCancelled());
            InStoreOrder d = saved();
            assertEquals(InStoreOrder.DRAFT_KEY + "tab-0001", field(d, "requestKey"));
            assertEquals(Map.of(101, 2), d.quantities());
            assertEquals(2, onlyLine(d).reservedQuantity());
        }

        @Test
        @DisplayName("UTC-POS-061: payOS báo khách đã trả thì không hủy")
        void pos061() {
            when(payOS.cancelPaymentLink(OWNER, 50)).thenReturn(true);

            service.cancel(OWNER, 50, null);

            assertTrue(pending.isAwaitingPayment());
            verify(sales, never()).failPendingPayments(anyInt(), any());
        }

        @Test
        @DisplayName("UTC-POS-062: Đơn không còn chờ chuyển khoản")
        void pos062() {
            when(orders.isAwaitingTransfer(50)).thenReturn(false);

            assertEquals(50, service.cancel(OWNER, 50, null).orderId());
            verify(payOS, never()).cancelPaymentLink(any(), anyInt());
            assertTrue(pending.isAwaitingPayment());
        }

        @Test
        @DisplayName("UTC-POS-063: draftKey không hợp lệ")
        void pos063() {
            api(400, "INVALID_SALE", BAD_DATA, () -> service.cancel(OWNER, 50, "bad"));
            verify(payOS, never()).cancelPaymentLink(any(), anyInt());
            assertTrue(pending.isAwaitingPayment());
        }
    }

    @Nested
    @DisplayName("InStoreSalesService.simulateTransferPaid(Account seller, int orderId)")
    class SimulateTransferPaidTests extends TransferTests {

        @Test
        @DisplayName("UTC-POS-064: Giả lập khách đã chuyển khoản")
        void pos064() {
            assertEquals(50, service.simulateTransferPaid(OWNER, 50).orderId());

            InOrder order = inOrder(payOS, warehouse, orderRecords, orderService);
            order.verify(payOS).cancelPaymentLink(OWNER, 50);
            order.verify(warehouse).lock();
            order.verify(orderRecords).recordManualPayment(50);
            order.verify(orderService).onOnlinePaymentPaid(50);
        }

        @Test
        @DisplayName("UTC-POS-065: payOS báo khách đã trả thật thì không ghi thêm")
        void pos065() {
            when(payOS.cancelPaymentLink(OWNER, 50)).thenReturn(true);

            service.simulateTransferPaid(OWNER, 50);

            verify(orderRecords, never()).recordManualPayment(anyInt());
            verify(orderService, never()).onOnlinePaymentPaid(anyInt());
        }

        @Test
        @DisplayName("UTC-POS-066: Đơn không còn chờ chuyển khoản")
        void pos066() {
            when(orders.isAwaitingTransfer(50)).thenReturn(false);

            service.simulateTransferPaid(OWNER, 50);

            verify(payOS, never()).cancelPaymentLink(any(), anyInt());
            verify(orderRecords, never()).recordManualPayment(anyInt());
        }
    }

    @Nested
    @DisplayName("InStoreSalesService.keepTransfer(int orderId)")
    class KeepTransferTests extends TransferTests {

        @Test
        @DisplayName("UTC-POS-067: Gia hạn giữ hàng thêm 20 phút")
        void pos067() {
            LocalDateTime before = ShopTime.nowUtc().plusMinutes(20);

            assertEquals(50, service.keepTransfer(50).orderId());

            LocalDateTime expires = (LocalDateTime) field(pending, "paymentExpiresAt");
            assertFalse(expires.isBefore(before));
            assertFalse(expires.isAfter(ShopTime.nowUtc().plusMinutes(20)));
        }

        @Test
        @DisplayName("UTC-POS-068: Đơn không còn chờ chuyển khoản")
        void pos068() {
            when(orders.isAwaitingTransfer(50)).thenReturn(false);

            service.keepTransfer(50);

            verify(completer, never()).lockAwaiting(anyInt());
            assertNull(field(pending, "paymentExpiresAt"));
        }
    }

    @Nested
    @DisplayName("InStoreSalesService.findExpiredTransfers() / expireTransfer(Account seller, int orderId)")
    class ExpireTransferTests extends TransferTests {

        @Test
        @DisplayName("UTC-POS-069: Tìm đơn chờ chuyển khoản quá hạn")
        void pos069() {
            when(orders.findExpiredTransfers(eq(InStoreOrder.SALE_KEY), any(), any())).thenReturn(List.of(pending));

            assertEquals(List.of(pending), service.findExpiredTransfers());

            ArgumentCaptor<LocalDateTime> now = ArgumentCaptor.forClass(LocalDateTime.class);
            ArgumentCaptor<LocalDateTime> createdBefore = ArgumentCaptor.forClass(LocalDateTime.class);
            verify(orders).findExpiredTransfers(eq(InStoreOrder.SALE_KEY), now.capture(), createdBefore.capture());
            assertEquals(now.getValue().minusMinutes(20), createdBefore.getValue());
        }

        @Test
        @DisplayName("UTC-POS-070: Tự hủy đơn quá hạn, không giữ lại hàng")
        void pos070() {
            service.expireTransfer(OWNER, 50);

            verify(sales).failPendingPayments(50, "Hết thời gian chờ chuyển khoản");
            assertTrue(pending.isCancelled());
            assertEquals("Hết thời gian chờ chuyển khoản", field(pending, "cancelReason"));
            verify(orders, never()).save(any());
        }
    }

    @Nested
    @DisplayName("InStoreSalesService.listSales(String q, LocalDate fromDate, LocalDate toDate, Integer sellerId, String paymentMethod, int page, int size)")
    class ListSalesTests extends ServiceTests {
        final LocalDate from = LocalDate.of(2026, 12, 1);
        final LocalDate to = LocalDate.of(2026, 12, 14);

        @Test
        @DisplayName("UTC-POS-071: Lọc theo từ khóa, ngày, người bán, phương thức và phân trang")
        void pos071() {
            Filter filter = new Filter("POS-1", from, to, 3, InStoreOrder.TRANSFER);
            List<InStoreSalePageResponse.Item> items = List.of(
                    new InStoreSalePageResponse.Item(50, NUMBER, LocalDateTime.of(2026, 12, 14, 9, 0), "User 3", vnd(300000), "ONLINE"));
            when(sales.countSales(filter)).thenReturn(25L);
            when(sales.findSales(filter, 10, 20L)).thenReturn(items);

            InStoreSalePageResponse page = service.listSales("  POS-1 ", from, to, 3, "transfer", 2, 10);

            assertEquals(new InStoreSalePageResponse(items, 25, 3), page);
        }

        @Test
        @DisplayName("UTC-POS-072: Bộ lọc rỗng thì không lọc")
        void pos072() {
            service.listSales("   ", null, null, 0, "", 0, 20);

            Filter none = new Filter(null, null, null, null, null);
            verify(sales).countSales(none);
            verify(sales).findSales(none, 20, 0L);
        }

        @Test
        @DisplayName("UTC-POS-073: Trang âm và cỡ trang 100")
        void pos073() {
            service.listSales(null, null, null, null, null, -1, 100);

            verify(sales).findSales(any(), eq(50), eq(0L));
        }

        @Test
        @DisplayName("UTC-POS-074: Cỡ trang 0")
        void pos074() {
            when(sales.countSales(any())).thenReturn(3L);

            InStoreSalePageResponse page = service.listSales(null, null, null, null, null, 1, 0);

            verify(sales).findSales(any(), eq(1), eq(1L));
            assertEquals(3, page.totalPages());
        }

        @Test
        @DisplayName("UTC-POS-075: Từ ngày sau đến ngày")
        void pos075() {
            api(400, "INVALID_SALE", "Từ ngày không được sau đến ngày.",
                    () -> service.listSales(null, to, from, null, null, 0, 20));
            verify(sales, never()).countSales(any());
            verify(sales, never()).findSales(any(), anyInt(), anyLong());
        }

        @Test
        @DisplayName("UTC-POS-076: Phương thức thanh toán không hợp lệ")
        void pos076() {
            api(400, "INVALID_SALE", BAD_DATA, () -> service.listSales(null, null, null, null, "CARD", 0, 20));
        }

        @Test
        @DisplayName("UTC-POS-077: Không có hóa đơn nào")
        void pos077() {
            when(sales.countSales(any())).thenReturn(0L);

            InStoreSalePageResponse page = service.listSales(null, null, null, null, null, 0, 20);

            assertEquals(0, page.total());
            assertEquals(0, page.totalPages());
        }
    }

    @Nested
    @DisplayName("InStoreSalesService.getSale(int orderId)")
    class GetSaleTests extends ServiceTests {

        @Test
        @DisplayName("UTC-POS-078: Chi tiết hóa đơn")
        void pos078() {
            assertEquals(detail(50), service.getSale(50));
            verify(sales).findSale(50);
            verify(orders, never()).flush(); // chỉ đọc, không mở transaction
        }

        @Test
        @DisplayName("UTC-POS-079: Không có hóa đơn")
        void pos079() {
            when(sales.findSale(99)).thenReturn(Optional.empty());

            api(404, "NOT_FOUND", "Không tìm thấy thông tin hóa đơn.", () -> service.getSale(99));
        }
    }

    @Nested
    @DisplayName("InStoreSalesService.paymentSummary(Account viewer, LocalDate fromDate, LocalDate toDate)")
    class PaymentSummaryTests extends ServiceTests {
        final LocalDate day = LocalDate.of(2026, 12, 14);

        @Test
        @DisplayName("UTC-POS-080: Chủ cửa hàng xem tổng thu cả cửa hàng trong ngày")
        void pos080() {
            PaymentSummary summary = new PaymentSummary(vnd(500000), 2, vnd(300000), 1);
            when(sales.paymentSummary(any(), any(), any())).thenReturn(summary);

            assertEquals(summary, service.paymentSummary(OWNER, day, day));
            verify(sales).paymentSummary(LocalDateTime.of(2026, 12, 13, 17, 0), LocalDateTime.of(2026, 12, 14, 17, 0), null);
        }

        @Test
        @DisplayName("UTC-POS-081: Thành viên gia đình chỉ xem đơn của mình")
        void pos081() {
            service.paymentSummary(FAMILY, day, day);

            verify(sales).paymentSummary(any(), any(), eq(2));
        }

        @Test
        @DisplayName("UTC-POS-082: Không chọn ngày thì lấy hôm nay")
        void pos082() {
            LocalDate today = ShopTime.today();

            service.paymentSummary(FAMILY, null, null);

            verify(sales).paymentSummary(ShopTime.toUtc(today.atStartOfDay()), ShopTime.toUtc(today.plusDays(1).atStartOfDay()), 2);
        }

        @Test
        @DisplayName("UTC-POS-083: Chỉ chọn đến ngày thì từ ngày = đến ngày")
        void pos083() {
            service.paymentSummary(OWNER, null, day);

            verify(sales).paymentSummary(LocalDateTime.of(2026, 12, 13, 17, 0), LocalDateTime.of(2026, 12, 14, 17, 0), null);
        }

        @Test
        @DisplayName("UTC-POS-084: Từ ngày sau đến ngày")
        void pos084() {
            api(400, "INVALID_SALE", "Từ ngày không được sau đến ngày.",
                    () -> service.paymentSummary(OWNER, day.plusDays(1), day));
        }
    }

    @Nested
    @DisplayName("InStoreSalesService.variantSales(int productId) / salePrices()")
    class VariantSalesTests extends ServiceTests {

        @Test
        @DisplayName("UTC-POS-085: Giá sau khuyến mãi và số còn bán được (trừ hàng lỗi)")
        void pos085() {
            Map<Integer, VariantStock> stocks = new LinkedHashMap<>();
            stocks.put(101, new VariantStock(vnd(150000), 5, 1));
            stocks.put(103, new VariantStock(vnd(200000), 2, 0));
            when(sales.findVariantStocks(10)).thenReturn(stocks);
            promotionOff.put(10, 15000L);

            Map<Integer, VariantSale> result = service.variantSales(10);

            assertEquals(List.of(101, 103), List.copyOf(result.keySet()));
            money(135000, result.get(101).price());
            assertEquals(4, result.get(101).available());
            money(185000, result.get(103).price());
            assertEquals(2, result.get(103).available());
            // Số hàng lỗi có sẵn trong câu SQL, không hỏi DB riêng cho từng biến thể
            verify(warehouse, never()).units();
        }

        @Test
        @DisplayName("UTC-POS-086: Hàng lỗi nhiều hơn tồn thì còn 0")
        void pos086() {
            when(sales.findVariantStocks(10)).thenReturn(Map.of(101, new VariantStock(vnd(150000), 1, 3)));

            assertEquals(0, service.variantSales(10).get(101).available());
        }

        @Test
        @DisplayName("UTC-POS-087: Giá gốc và giá khuyến mãi của mọi biến thể")
        void pos087() {
            Map<Integer, VariantPrice> prices = new LinkedHashMap<>();
            prices.put(101, new VariantPrice(10, vnd(150000)));
            prices.put(102, new VariantPrice(11, vnd(300000)));
            when(sales.findVariantPrices()).thenReturn(prices);
            promotionOff.put(11, 30000L);

            Map<Integer, SalePrice> result = service.salePrices();

            assertEquals(new SalePrice(vnd(150000), vnd(150000), null), result.get(101));
            assertEquals(new SalePrice(vnd(300000), vnd(270000), 7), result.get(102));
        }
    }

    @Nested
    @DisplayName("InStoreSalesService.listSellers()")
    class ListSellersTests extends ServiceTests {

        @Test
        @DisplayName("UTC-POS-088: Danh sách người bán lấy từ các hóa đơn đã hoàn tất")
        void pos088() {
            List<SellerOption> sellers = List.of(new SellerOption(1, "Chủ cửa hàng"), new SellerOption(2, "Thành viên gia đình"));
            when(sales.findSellers()).thenReturn(sellers);

            assertEquals(sellers, service.listSellers());
            verify(sales).findSellers();
        }
    }

    @Nested
    @DisplayName("InStoreSalesService.availableOf(List<Integer> detailIds)")
    class AvailableOfTests extends ServiceTests {

        @Test
        @DisplayName("UTC-POS-089: Bỏ mã trùng và mã rỗng rồi hỏi số còn bán được")
        void pos089() {
            when(sales.findAvailable(List.of(101, 102))).thenReturn(Map.of(101, 3, 102, 0));

            Map<Integer, Integer> result = service.availableOf(java.util.Arrays.asList(101, 102, 101, null));

            assertEquals(Map.of(101, 3, 102, 0), result);
            verify(sales).findAvailable(List.of(101, 102));
        }

        @Test
        @DisplayName("UTC-POS-090: Không gửi danh sách thì hỏi với danh sách rỗng")
        void pos090() {
            when(sales.findAvailable(List.of())).thenReturn(Map.of());

            assertEquals(Map.of(), service.availableOf(null));
            verify(sales).findAvailable(List.of());
        }

        @Test
        @DisplayName("UTC-POS-091: Gửi 201 mã thì chỉ hỏi 200 mã đầu")
        void pos091() {
            List<Integer> ids = IntStream.rangeClosed(1, 201).boxed().toList();
            List<Integer> first200 = IntStream.rangeClosed(1, 200).boxed().toList();
            when(sales.findAvailable(first200)).thenReturn(Map.of());

            service.availableOf(ids);

            verify(sales).findAvailable(first200);
        }
    }

    @Nested
    @DisplayName("InStoreSalesService.listBarcodes()")
    class ListBarcodesTests extends ServiceTests {

        @Test
        @DisplayName("UTC-POS-092: Danh sách mã vạch kèm số còn bán được")
        void pos092() {
            List<VariantBarcode> codes = List.of(
                    new VariantBarcode(101, 10, "8930000000101", "Áo thun", "Đen", "M", vnd(150000), 5, 4));
            when(sales.findBarcodes()).thenReturn(codes);

            assertEquals(codes, service.listBarcodes());
            verify(sales).findBarcodes();
        }
    }

    // ================================================================== InStoreSaleCompleter

    /** Phần dùng chung: completer thật trên repository và kho giả lập. */
    abstract static class CompleterTests {
        InStoreOrderRepository orders;
        InStoreSalesRepository sales;
        WarehouseStore warehouse;
        InStoreSaleCompleter completer;

        @BeforeEach
        void setUp() {
            orders = mock(InStoreOrderRepository.class);
            sales = mock(InStoreSalesRepository.class);
            warehouse = mock(WarehouseStore.class);
            completer = new InStoreSaleCompleter(orders, sales, warehouse);
        }

        // Cho lockById trả đơn o
        InStoreOrder given(InStoreOrder o) {
            when(orders.lockById(o.orderId())).thenReturn(Optional.of(o));
            return o;
        }

        // Kho đã trừ dòng 900 (2 chiếc Áo thun) của đơn 50
        void soldLine900() {
            verify(warehouse).sell(1, 101, 2, 2, 900, "POS_OUT:item:900", "Bán tại cửa hàng " + NUMBER);
        }
    }

    @Nested
    @DisplayName("InStoreSaleCompleter.complete(int orderId, String paymentMethod)")
    class CompleteTests extends CompleterTests {

        @Test
        @DisplayName("UTC-POS-093: Chốt đơn tiền mặt: trừ kho, ghi thanh toán")
        void pos093() {
            InStoreOrder o = given(order(50, "pos:" + RID, 1, "CASH", 2, 0));

            completer.complete(50, "CASH");

            InOrder order = inOrder(warehouse, orders, sales);
            order.verify(warehouse).lock();
            order.verify(orders).lockById(50);
            order.verify(warehouse).sell(1, 101, 2, 2, 900, "POS_OUT:item:900", "Bán tại cửa hàng " + NUMBER);
            order.verify(sales).insertCashPayment(eq(50), argThat(a -> a.compareTo(vnd(300000)) == 0), any());
            assertEquals("COMPLETED", o.orderStatus());
            assertEquals("PAID", field(o, "paymentStatus"));
            assertNotNull(field(o, "stockDeductedAt"));
            assertEquals(0, o.items().get(0).reservedQuantity());
        }

        @Test
        @DisplayName("UTC-POS-094: Đơn 0đ không ghi thanh toán")
        void pos094() {
            InStoreOrder o = given(order(50, "pos:" + RID, 1, "CASH", 2, 300000));

            completer.complete(50, "CASH");

            soldLine900();
            assertEquals("COMPLETED", o.orderStatus());
            verify(sales, never()).insertCashPayment(anyInt(), any(), any());
        }

        @Test
        @DisplayName("UTC-POS-095: Đơn không còn chờ thanh toán")
        void pos095() {
            InStoreOrder o = order(50, "pos:" + RID, 1, "CASH", 2, 0);
            o.complete("CASH", ShopTime.nowUtc());
            given(o);

            api(400, "SALE_NOT_PENDING", BAD_DATA, () -> completer.complete(50, "CASH"));
            verify(warehouse, never()).sell(anyInt(), anyInt(), anyInt(), anyInt(), anyInt(), any(), any());
        }

        @Test
        @DisplayName("UTC-POS-096: Không có đơn")
        void pos096() {
            when(orders.lockById(99)).thenReturn(Optional.empty());

            api(404, "NOT_FOUND", BAD_DATA, () -> completer.complete(99, "CASH"));
        }
    }

    @Nested
    @DisplayName("InStoreSaleCompleter.lockAwaiting(int orderId)")
    class LockAwaitingTests extends CompleterTests {

        @Test
        @DisplayName("UTC-POS-097: Đơn đang chờ thanh toán: khóa kho rồi khóa đơn, trả về đơn")
        void pos097() {
            InStoreOrder o = given(order(50, "pos:" + RID, 1, InStoreOrder.TRANSFER, 2, 0));

            Optional<InStoreOrder> result = completer.lockAwaiting(50);

            assertSame(o, result.orElseThrow());
            InOrder order = inOrder(warehouse, orders);
            order.verify(warehouse).lock();
            order.verify(orders).lockById(50);
            verify(warehouse, never()).sell(anyInt(), anyInt(), anyInt(), anyInt(), anyInt(), any(), any());
        }

        @Test
        @DisplayName("UTC-POS-098: Đơn đã hủy thì không trả về")
        void pos098() {
            InStoreOrder o = order(50, "pos:" + RID, 1, InStoreOrder.TRANSFER, 2, 0);
            o.cancel("Người bán hủy hóa đơn", ShopTime.nowUtc());
            given(o);

            assertTrue(completer.lockAwaiting(50).isEmpty());
        }

        @Test
        @DisplayName("UTC-POS-099: Không có đơn")
        void pos099() {
            when(orders.lockById(99)).thenReturn(Optional.empty());

            assertTrue(completer.lockAwaiting(99).isEmpty());
        }
    }

    @Nested
    @DisplayName("InStoreSaleCompleter.onTransferPaid(int orderId)")
    class OnTransferPaidTests extends CompleterTests {

        @Test
        @DisplayName("UTC-POS-100: Khách đã chuyển khoản thì chốt đơn")
        void pos100() {
            InStoreOrder o = given(order(50, "pos:" + RID, 1, InStoreOrder.TRANSFER, 2, 0));

            completer.onTransferPaid(50);

            soldLine900();
            assertEquals("COMPLETED", o.orderStatus());
            assertEquals(InStoreOrder.TRANSFER, o.paymentMethod());
            verify(sales, never()).insertCashPayment(anyInt(), any(), any());
        }

        @Test
        @DisplayName("UTC-POS-101: Khách chuyển khoản sau khi đơn đã hủy")
        void pos101() {
            InStoreOrder o = order(50, "pos:" + RID, 1, InStoreOrder.TRANSFER, 2, 0);
            o.cancel("Hết thời gian chờ chuyển khoản", ShopTime.nowUtc());
            given(o);

            completer.onTransferPaid(50);

            assertEquals("REFUND_PENDING", field(o, "paymentStatus"));
            assertTrue(o.isCancelled());
            verify(warehouse, never()).sell(anyInt(), anyInt(), anyInt(), anyInt(), anyInt(), any(), any());
        }

        @Test
        @DisplayName("UTC-POS-102: Không có đơn")
        void pos102() {
            when(orders.lockById(99)).thenReturn(Optional.empty());

            assertDoesNotThrow(() -> completer.onTransferPaid(99));
            verify(warehouse, never()).sell(anyInt(), anyInt(), anyInt(), anyInt(), anyInt(), any(), any());
        }
    }

    // ================================================================== InStoreSalesScheduler

    @Nested
    @DisplayName("InStoreSalesScheduler.releaseIdleHolds()")
    class SchedulerTests {
        InStoreSalesService service;
        AccountRepository accounts;
        InStoreSalesScheduler scheduler;

        @BeforeEach
        void setUp() {
            service = mock(InStoreSalesService.class);
            accounts = mock(AccountRepository.class);
            scheduler = new InStoreSalesScheduler(service, accounts);
        }

        @Test
        @DisplayName("UTC-POS-103: Lỗi ở một đơn không làm dừng các đơn khác")
        void pos103() {
            when(service.findExpiredTransfers()).thenReturn(List.of(
                    order(50, "pos:a1234567", 2, InStoreOrder.TRANSFER, 1, 0),
                    order(51, "pos:b1234567", 1, InStoreOrder.TRANSFER, 1, 0)));
            when(accounts.byId(2)).thenReturn(Optional.of(FAMILY));
            when(accounts.byId(1)).thenReturn(Optional.of(OWNER));
            doThrow(new IllegalStateException("payOS lỗi")).when(service).expireTransfer(FAMILY, 50);

            assertDoesNotThrow(() -> scheduler.releaseIdleHolds());

            verify(service).releaseIdleDrafts();
            verify(service).expireTransfer(OWNER, 51);
        }

        @Test
        @DisplayName("UTC-POS-104: Lỗi khi trả hàng hóa đơn chờ thì dừng lượt này")
        void pos104() {
            when(service.releaseIdleDrafts()).thenThrow(new IllegalStateException("DB lỗi"));

            assertDoesNotThrow(() -> scheduler.releaseIdleHolds());

            verify(service, never()).findExpiredTransfers();
        }
    }

    // ================================================================== InStoreSalesRepository.colorImage

    @Nested
    @DisplayName("InStoreSalesRepository.colorImage(List<String> images, String description, String color)")
    class ColorImageTests {
        final List<String> images = List.of("a.jpg", "b.jpg");

        @Test
        @DisplayName("UTC-POS-105: Chọn ảnh đúng màu (không phân biệt dấu, hoa thường)")
        void pos105() {
            assertEquals("b.jpg", InStoreSalesRepository.colorImage(images,
                    "{\"imageColors\": {\"a.jpg\": \"Trắng\", \"b.jpg\": \"Đen\"}}", "đen"));
        }

        @Test
        @DisplayName("UTC-POS-106: Không có ảnh đúng màu thì lấy ảnh chính")
        void pos106() {
            assertEquals("a.jpg", InStoreSalesRepository.colorImage(images,
                    "{\"imageColors\": {\"b.jpg\": \"Đen\"}}", "Xanh"));
        }

        @Test
        @DisplayName("UTC-POS-107: Sản phẩm không có ảnh")
        void pos107() {
            assertNull(InStoreSalesRepository.colorImage(List.of(), "{}", "Đen"));
        }

        @Test
        @DisplayName("UTC-POS-108: Mô tả không phải JSON thì lấy ảnh chính")
        void pos108() {
            assertEquals("a.jpg", InStoreSalesRepository.colorImage(images, "Áo thun cotton", "Đen"));
        }
    }
}
