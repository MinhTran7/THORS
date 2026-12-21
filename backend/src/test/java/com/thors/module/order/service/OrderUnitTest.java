package com.thors.module.order.service;

import static com.thors.module.notification.service.NotificationTypes.ENTITY_ORDER;
import static com.thors.module.notification.service.NotificationTypes.ORDER_STATUS;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.cloudinary.Cloudinary;
import com.cloudinary.Uploader;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.thors.common.ApiException;
import com.thors.module.account.entity.Account;
import com.thors.module.notification.service.NotificationPublisher;
import com.thors.module.order.client.GhnClient;
import com.thors.module.order.client.GhnClient.Area;
import com.thors.module.order.client.GhnClient.CreateRequest;
import com.thors.module.order.client.GhnClient.Created;
import com.thors.module.order.client.GhnClient.Item;
import com.thors.module.order.client.GhnClient.Suggestion;
import com.thors.module.order.client.GhnClient.Tracking;
import com.thors.module.order.controller.GhnController;
import com.thors.module.order.controller.GhnWebhookController;
import com.thors.module.order.controller.OrderControllerAccess;
import com.thors.module.order.dto.OrderViews.BankAccount;
import com.thors.module.order.dto.OrderViews.Detail;
import com.thors.module.order.dto.OrderViews.ListItem;
import com.thors.module.order.dto.OrderViews.Page;
import com.thors.module.order.dto.OrderViews.Shipment;
import com.thors.module.order.repository.DeliveryProofRepository;
import com.thors.module.order.repository.DeliveryProofRepository.Image;
import com.thors.module.order.repository.DeliveryProofRepository.Proof;
import com.thors.module.order.repository.OrderBoard;
import com.thors.module.order.repository.OrderRepository;
import com.thors.module.order.repository.OrderRepository.Due;
import com.thors.module.order.repository.OrderRepository.Found;
import com.thors.module.order.repository.OrderRepository.Payable;
import com.thors.module.order.repository.OrderRepository.ShipInput;
import com.thors.module.order.repository.OrderRepository.ShipItem;
import com.thors.module.order.repository.OrderRepository.Slice;
import com.thors.module.order.repository.OrderRepository.StockLine;
import com.thors.module.order.repository.OrderRepository.Tracked;
import com.thors.module.sales.service.InStoreSaleCompleter;
import com.thors.module.warehouse.repository.WarehouseStore;
import com.thors.security.SessionAccess;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.core.io.ClassPathResource;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.web.multipart.MultipartFile;

/**
 * Unit test cho chức năng "Đơn hàng online & giao hàng" (OrderService, DeliveryProofService, GhnShippingService,
 * GhnStatusService, GhnController, GhnWebhookController, GhnTrackingScheduler, OrderScheduler), viết theo sheet
 * "Order" của Report-5.1_Unit Test (UTC-ORD-001..193). Mỗi test mang đúng mã Test Case ID trong sheet.
 */
@DisplayName("Đơn hàng - Unit Test")
class OrderUnitTest {

    static final LocalDateTime AT = LocalDateTime.of(2026, 12, 1, 8, 0);
    static final String NO_ACCESS = "Vai trò này không được xem đơn hàng online.";
    static final String NOT_FOUND = "Không tìm thấy đơn hàng.";
    static final String CARRIER_MANAGED_MSG =
            "Đơn đã gửi GHN sẽ tự chuyển trạng thái khi GHN lấy hàng và giao thành công.";
    static final String GHN_SELF_ONLY = "Đơn đã gửi GHN: trạng thái giao do GHN báo về, cửa hàng không tự cập nhật.";
    static final String REFUND_REQUIRED_MSG =
            "Tài khoản nhận hoàn chưa đầy đủ hoặc là tài khoản ví trung gian. Hãy nhập STK ngân hàng cá nhân của khách trước khi xác nhận đã hoàn tiền.";
    static final String REFUND_OWNER_REJECT =
            "Đơn ORD-15 đã thanh toán 250.000 ₫ nhưng bị từ chối. Hãy chuyển khoản trả lại khách rồi bấm \"Đã hoàn tiền\".";
    static final String REFUND_TO_ACCOUNT = "Cửa hàng sẽ hoàn 250.000 ₫ cho đơn ORD-15 vào tài khoản 0123456789.";
    static final String REFUND_ASK_ACCOUNT =
            "Đơn ORD-15 sẽ được hoàn 250.000 ₫. Vui lòng vào chi tiết đơn để nhập tài khoản nhận tiền hoàn.";

    static final Account OWNER = acc(2, "OWNER", "Chủ Shop");
    static final Account FAMILY = acc(3, "FAMILY_MEMBER", null);
    static final Account CUSTOMER = acc(20, "CUSTOMER", "Nguyễn Văn A");
    static final Account OTHER_CUSTOMER = acc(21, "CUSTOMER", "Trần Thị B");
    static final Account ADMIN = acc(1, "ADMIN", "Quản trị");

    static final BankAccount PAYER = new BankAccount("970436", null, "0123456789", "NGUYEN VAN A");

    static Account acc(int id, String role, String fullName) {
        return new Account(id, role, fullName, "$2a$10$hash", "user" + id + "@shop.com", null, null, "ACTIVE", AT, AT,
                null, 0, null);
    }

    static Detail det(int id, String status, String method, String payStatus, long total, Shipment ship,
            BankAccount refund) {
        return new Detail(id, "ORD-" + id, AT, status, method, payStatus, null, total, null, 0, 0, total,
                "Nguyễn Văn A", "0912345678", "12 Lê Lợi", null, null, null, null, ship, null, List.of(), refund,
                null, null);
    }

    /** Đơn 15 'ORD-15', COD chưa thu tiền, 250.000 ₫, chưa có vận đơn. */
    static Detail det(String status) {
        return det(15, status, "COD", "UNPAID", 250_000, null, null);
    }

    static Detail det(String status, Shipment ship) {
        return det(15, status, "COD", "UNPAID", 250_000, ship, null);
    }

    static Shipment ship(String carrier, String status) {
        return new Shipment(carrier, "GHN".equals(carrier) ? "GHN123" : null, status, AT, null, null);
    }

    static void api(int status, String code, String message, Executable call) {
        ApiException e = assertThrows(ApiException.class, call);
        assertEquals(status, e.status);
        assertEquals(code, e.code);
        assertEquals(message, e.getMessage());
    }

    static String repeat(char c, int n) {
        return String.valueOf(c).repeat(n);
    }

    // ------------------------------------------------------------------
    // Nền chung cho các test của OrderService
    // ------------------------------------------------------------------

    abstract static class ServiceBase {
        OrderRepository orders;
        NotificationPublisher notices;
        GhnShippingService ghn;
        WarehouseStore warehouse;
        OrderMailService mail;
        InStoreSaleCompleter inStore;
        ApplicationEventPublisher events;
        OrderService service;

        @BeforeEach
        void setUp() {
            orders = mock(OrderRepository.class);
            notices = mock(NotificationPublisher.class);
            ghn = mock(GhnShippingService.class);
            warehouse = mock(WarehouseStore.class);
            mail = mock(OrderMailService.class);
            inStore = mock(InStoreSaleCompleter.class);
            events = mock(ApplicationEventPublisher.class);
            service = new OrderService(orders, notices, ghn, warehouse, mail, inStore, events);
            when(orders.isCustomerAccount(20)).thenReturn(true);
            when(orders.isCustomerAccount(21)).thenReturn(true);
            when(orders.storeUserIds()).thenReturn(List.of(2, 3, 4));
            when(orders.transition(anyInt(), any(), any(), any(), any(), any())).thenReturn(true);
        }

        /** Đơn online của khách 20. */
        Detail given(Detail d) {
            return given(20, "Online", d);
        }

        Detail given(int userId, String type, Detail d) {
            when(orders.find(eq(d.id()), anyBoolean())).thenReturn(Optional.of(new Found(userId, type, d)));
            return d;
        }

        Detail change(Account actor, String target, String reason, String carrier) {
            return service.changeStatus(actor, 15, target, reason, carrier, null, null, null, null);
        }

        void toCustomer(String title, String message) {
            verify(notices).toUser(20, ORDER_STATUS, title, message, ENTITY_ORDER, 15);
        }

        void toStore(String title, String message) {
            verify(notices).toRole("OWNER", ORDER_STATUS, title, message, ENTITY_ORDER, 15);
            verify(notices).toRole("FAMILY_MEMBER", ORDER_STATUS, title, message, ENTITY_ORDER, 15);
        }

        void toOwnerOnly(String title, String message) {
            verify(notices).toRole("OWNER", ORDER_STATUS, title, message, ENTITY_ORDER, 15);
            verify(notices, never()).toRole(eq("FAMILY_MEMBER"), any(), eq(title), any(), any(), any());
        }

        void toOthers(List<Integer> others, String title, String message) {
            verify(notices).toUsers(others, ORDER_STATUS, title, message, ENTITY_ORDER, 15);
        }

        void noCustomerNotice() {
            verify(notices, never()).toUser(anyInt(), any(), any(), any(), any(), any());
        }

        void noRefundNotice() {
            verify(notices, never()).toRole(any(), any(), eq("Cần hoàn tiền cho khách"), any(), any(), any());
        }
    }

    // ------------------------------------------------------------------
    // OrderService.list
    // ------------------------------------------------------------------

    @Nested
    @DisplayName("OrderService.list")
    class ListTests extends ServiceBase {

        static ListItem item(int i) {
            return new ListItem(i, "ORD-" + i, AT, "PENDING_CONFIRMATION", "COD", "UNPAID", 100_000, "A",
                    "0912345678", "12 Lê Lợi", 1, "Áo thun", null, List.of(), null, null, null);
        }

        void stubSearch(int items, long total) {
            List<ListItem> list = IntStream.rangeClosed(1, items).mapToObj(ListTests::item).toList();
            when(orders.search(any(), any(), any(), any(), any(), any(), any(), any(), any(), any(), anyInt(),
                    anyInt())).thenReturn(new Slice(list, total));
        }

        Page list(Account a, String status, String q, LocalDate from, LocalDate to, String pay, String source,
                String tab, String sub, String carrier, String sort, int page, int size) {
            return service.list(a, status, q, from, to, pay, source, tab, sub, carrier, sort, page, size);
        }

        Page simple(Account a, int page, int size) {
            return list(a, null, null, null, null, null, null, null, null, null, null, page, size);
        }

        void noSearch() {
            verify(orders, never()).search(any(), any(), any(), any(), any(), any(), any(), any(), any(), any(),
                    anyInt(), anyInt());
        }

        @Test
        @DisplayName("UTC-ORD-001: Khách xem đơn của mình, bỏ qua bộ lọc nguồn, cắt khoảng trắng từ khóa")
        void utcOrd001() {
            stubSearch(5, 5);
            Page p = list(CUSTOMER, null, " ORD ", null, null, null, "FACEBOOK", null, null, null, null, 0, 20);
            verify(orders).search(20, "Online", List.of(), "ORD", null, null, null, null, null, null, 0, 20);
            assertEquals(5, p.items().size());
            assertEquals(0, p.page());
            assertEquals(20, p.size());
            assertEquals(5, p.total());
            assertEquals(1, p.totalPages());
        }

        @Test
        @DisplayName("UTC-ORD-002: Owner lọc nhiều trạng thái, hình thức thanh toán và nguồn (chuẩn hóa chữ hoa)")
        void utcOrd002() {
            stubSearch(1, 1);
            list(OWNER, "PENDING_CONFIRMATION,AWAITING_PICKUP", null, null, null, "cod", "web", null, null, null,
                    null, 0, 20);
            verify(orders).search(null, "Online", List.of("PENDING_CONFIRMATION", "AWAITING_PICKUP"), null, null,
                    null, "COD", "WEB", null, null, 0, 20);
        }

        @Test
        @DisplayName("UTC-ORD-003: Family Member dùng tab, tab con, đơn vị vận chuyển, sắp xếp; status bị bỏ qua")
        void utcOrd003() {
            stubSearch(1, 1);
            list(FAMILY, "SHIPPING", null, null, null, null, null, "to_ship", "processed", "ghn", "order_asc", 0, 20);
            verify(orders).search(null, "Online", List.of(), null, null, null, null, null, null,
                    new OrderBoard.Filter("TO_SHIP", "PROCESSED", "GHN", "ORDER_ASC"), 0, 20);
        }

        @Test
        @DisplayName("UTC-ORD-004: Khách mở tab Trả hàng (status=RETURNS) -> returnDays = 3")
        void utcOrd004() {
            stubSearch(1, 1);
            list(CUSTOMER, "RETURNS", null, null, null, null, null, null, null, null, null, 0, 20);
            verify(orders).search(20, "Online", List.of(), null, null, null, null, null, 3, null, 0, 20);
        }

        @Test
        @DisplayName("UTC-ORD-005: page < 0 thành 0, size < 1 thành 1")
        void utcOrd005() {
            stubSearch(0, 0);
            simple(OWNER, -1, 0);
            verify(orders).search(null, "Online", List.of(), null, null, null, null, null, null, null, 0, 1);
        }

        @Test
        @DisplayName("UTC-ORD-006: size tối đa 50")
        void utcOrd006() {
            stubSearch(0, 0);
            simple(OWNER, 0, 51);
            verify(orders).search(null, "Online", List.of(), null, null, null, null, null, null, null, 0, 50);
        }

        @Test
        @DisplayName("UTC-ORD-007: total 101, size 50 -> totalPages 3")
        void utcOrd007() {
            stubSearch(50, 101);
            assertEquals(3, simple(OWNER, 0, 50).totalPages());
        }

        @Test
        @DisplayName("UTC-ORD-008: Admin không được xem đơn online")
        void utcOrd008() {
            api(403, "ROLE", NO_ACCESS, () -> simple(ADMIN, 0, 20));
            noSearch();
        }

        @Test
        @DisplayName("UTC-ORD-009: Trạng thái lọc không hợp lệ")
        void utcOrd009() {
            api(400, "ORDER_STATUS", "Trạng thái đơn hàng không hợp lệ.",
                    () -> list(OWNER, "SHIPPED", null, null, null, null, null, null, null, null, null, 0, 20));
        }

        @Test
        @DisplayName("UTC-ORD-010: Từ khóa 101 ký tự")
        void utcOrd010() {
            api(400, "QUERY", "Từ khóa tìm kiếm quá dài.", () -> list(OWNER, null, repeat('a', 101), null, null,
                    null, null, null, null, null, null, 0, 20));
        }

        @Test
        @DisplayName("UTC-ORD-011: Từ khóa 100 ký tự vẫn tìm được")
        void utcOrd011() {
            stubSearch(0, 0);
            String q = repeat('a', 100);
            list(OWNER, null, q, null, null, null, null, null, null, null, null, 0, 20);
            verify(orders).search(null, "Online", List.of(), q, null, null, null, null, null, null, 0, 20);
        }

        @Test
        @DisplayName("UTC-ORD-012: Ngày bắt đầu sau ngày kết thúc")
        void utcOrd012() {
            api(400, "DATE_RANGE", "Ngày bắt đầu phải trước hoặc bằng ngày kết thúc.",
                    () -> list(OWNER, null, null, LocalDate.of(2026, 12, 10), LocalDate.of(2026, 12, 9), null, null,
                            null, null, null, null, 0, 20));
        }

        @Test
        @DisplayName("UTC-ORD-013: dateFrom = dateTo được chấp nhận")
        void utcOrd013() {
            stubSearch(0, 0);
            LocalDate d = LocalDate.of(2026, 12, 10);
            list(OWNER, null, null, d, d, null, null, null, null, null, null, 0, 20);
            verify(orders).search(null, "Online", List.of(), null, d, d, null, null, null, null, 0, 20);
        }

        @Test
        @DisplayName("UTC-ORD-014: Hình thức thanh toán không hợp lệ")
        void utcOrd014() {
            api(400, "PAYMENT_METHOD", "Hình thức thanh toán không hợp lệ.",
                    () -> list(OWNER, null, null, null, null, "MOMO", null, null, null, null, null, 0, 20));
        }

        @Test
        @DisplayName("UTC-ORD-015: Nguồn đơn không hợp lệ")
        void utcOrd015() {
            api(400, "SOURCE", "Nguồn đơn không hợp lệ.",
                    () -> list(OWNER, null, null, null, null, null, "SHOPEE", null, null, null, null, 0, 20));
        }

        @Test
        @DisplayName("UTC-ORD-016: Tab không hợp lệ")
        void utcOrd016() {
            api(400, "TAB", "Tab đơn hàng không hợp lệ.",
                    () -> list(OWNER, null, null, null, null, null, null, "ABC", null, null, null, 0, 20));
        }

        @Test
        @DisplayName("UTC-ORD-017: Tab SHIPPING không có tab con PROCESSED")
        void utcOrd017() {
            api(400, "SUB_TAB", "Tab con không hợp lệ.",
                    () -> list(OWNER, null, null, null, null, null, null, "SHIPPING", "PROCESSED", null, null, 0, 20));
        }

        @Test
        @DisplayName("UTC-ORD-018: Đơn vị vận chuyển lọc không hợp lệ")
        void utcOrd018() {
            api(400, "CARRIER", "Đơn vị vận chuyển không hợp lệ.",
                    () -> list(OWNER, null, null, null, null, null, null, "TO_SHIP", null, "JNT", null, 0, 20));
        }

        @Test
        @DisplayName("UTC-ORD-019: Cách sắp xếp không hợp lệ")
        void utcOrd019() {
            api(400, "SORT", "Cách sắp xếp không hợp lệ.",
                    () -> list(OWNER, null, null, null, null, null, null, "ALL", null, null, "RANDOM", 0, 20));
        }

        @Test
        @DisplayName("UTC-ORD-020: Khách gửi tab sai vẫn không lỗi, board = null")
        void utcOrd020() {
            stubSearch(0, 0);
            list(CUSTOMER, null, null, null, null, null, null, "ABC", null, null, null, 0, 20);
            verify(orders).search(20, "Online", List.of(), null, null, null, null, null, null, null, 0, 20);
        }
    }

    // ------------------------------------------------------------------
    // OrderService.boardCounts / counts / detail
    // ------------------------------------------------------------------

    @Nested
    @DisplayName("OrderService.boardCounts / counts / detail")
    class CountsAndDetail extends ServiceBase {

        @Test
        @DisplayName("UTC-ORD-021: Owner xem số đơn theo tab")
        void utcOrd021() {
            Map<String, Long> counts = Map.of("PENDING", 3L, "TO_SHIP", 2L);
            when(orders.boardCounts("Online", null)).thenReturn(counts);
            assertEquals(counts, service.boardCounts(OWNER, null));
        }

        @Test
        @DisplayName("UTC-ORD-022: Khách không xem được số đơn theo tab")
        void utcOrd022() {
            api(403, "ROLE", "Chỉ cửa hàng mới xem được số đơn theo tab.", () -> service.boardCounts(CUSTOMER, null));
        }

        @Test
        @DisplayName("UTC-ORD-023: Khách đếm đơn của mình, bỏ qua nguồn")
        void utcOrd023() {
            Map<String, Long> counts = Map.of("PENDING_CONFIRMATION", 1L);
            when(orders.countByStatus(20, "Online", null)).thenReturn(counts);
            assertEquals(counts, service.counts(CUSTOMER, "WEB"));
            verify(orders).countByStatus(20, "Online", null);
        }

        @Test
        @DisplayName("UTC-ORD-024: Family Member đếm đơn Facebook")
        void utcOrd024() {
            service.counts(FAMILY, "facebook");
            verify(orders).countByStatus(null, "Online", "FACEBOOK");
        }

        @Test
        @DisplayName("UTC-ORD-025: Khách xem chi tiết đơn của mình")
        void utcOrd025() {
            Detail d = given(det("PENDING_CONFIRMATION"));
            assertSame(d, service.detail(CUSTOMER, 15));
            verify(orders).find(15, false);
        }

        @Test
        @DisplayName("UTC-ORD-026: Owner xem chi tiết đơn kèm thông tin khách")
        void utcOrd026() {
            Detail d = given(det("PENDING_CONFIRMATION"));
            assertSame(d, service.detail(OWNER, 15));
            verify(orders).find(15, true);
        }

        @Test
        @DisplayName("UTC-ORD-027: Khách xem đơn của người khác -> 404")
        void utcOrd027() {
            given(det("PENDING_CONFIRMATION"));
            api(404, "ORDER_NOT_FOUND", NOT_FOUND, () -> service.detail(OTHER_CUSTOMER, 15));
        }

        @Test
        @DisplayName("UTC-ORD-028: Đơn tại cửa hàng không xem ở màn hình đơn online")
        void utcOrd028() {
            given(20, "In-Store", det(16, "COMPLETED", "CASH", "PAID", 100_000, null, null));
            api(404, "ORDER_NOT_FOUND", NOT_FOUND, () -> service.detail(OWNER, 16));
        }

        @Test
        @DisplayName("UTC-ORD-029: Không có đơn")
        void utcOrd029() {
            api(404, "ORDER_NOT_FOUND", NOT_FOUND, () -> service.detail(OWNER, 999));
        }

        @Test
        @DisplayName("UTC-ORD-030: Admin không xem đơn online")
        void utcOrd030() {
            api(403, "ROLE", NO_ACCESS, () -> service.detail(ADMIN, 15));
        }
    }

    // ------------------------------------------------------------------
    // DeliveryProofService.guardStatusChange
    // ------------------------------------------------------------------

    @Nested
    @DisplayName("DeliveryProofService.guardStatusChange")
    class Guard {
        final DeliveryProofService proofs =
                new DeliveryProofService(mock(DeliveryProofRepository.class), mock(OrderService.class), null);

        @Test
        @DisplayName("UTC-ORD-031: Chuyển sang SHIPPING không cần ảnh")
        void utcOrd031() {
            assertDoesNotThrow(() -> proofs.guardStatusChange("SHIPPING"));
        }

        @Test
        @DisplayName("UTC-ORD-032: Chuyển sang DELIVERED qua đường thường bị chặn")
        void utcOrd032() {
            api(400, "DELIVERY_PROOF_REQUIRED", "Cần tải ảnh minh chứng giao hàng trước khi xác nhận đã giao.",
                    () -> proofs.guardStatusChange("DELIVERED"));
        }
    }

    // ------------------------------------------------------------------
    // OrderService.changeStatus: kiểm tra chung
    // ------------------------------------------------------------------

    @Nested
    @DisplayName("OrderService.changeStatus - kiểm tra chung")
    class ChangeChecks extends ServiceBase {

        @Test
        @DisplayName("UTC-ORD-033: Admin không được đổi trạng thái")
        void utcOrd033() {
            api(403, "ROLE", NO_ACCESS, () -> change(ADMIN, "AWAITING_PICKUP", null, null));
        }

        @Test
        @DisplayName("UTC-ORD-034: Trạng thái đích null")
        void utcOrd034() {
            api(400, "ORDER_STATUS", "Trạng thái đơn hàng không hợp lệ.", () -> change(OWNER, null, null, null));
        }

        @Test
        @DisplayName("UTC-ORD-035: Trạng thái đích không tồn tại")
        void utcOrd035() {
            api(400, "ORDER_STATUS", "Trạng thái đơn hàng không hợp lệ.", () -> change(OWNER, "SHIPPED", null, null));
        }

        @Test
        @DisplayName("UTC-ORD-036: Lý do 256 ký tự")
        void utcOrd036() {
            api(400, "REASON", "Lý do quá dài (tối đa 255 ký tự).",
                    () -> change(OWNER, "REJECTED", repeat('a', 256), null));
            verify(orders, never()).find(anyInt(), anyBoolean());
        }

        @Test
        @DisplayName("UTC-ORD-037: Lý do 255 ký tự được chấp nhận")
        void utcOrd037() {
            given(det("PENDING_CONFIRMATION"));
            String reason = repeat('a', 255);
            change(OWNER, "REJECTED", reason, null);
            verify(orders).transition(15, "PENDING_CONFIRMATION", "REJECTED", 2, reason, null);
        }

        @Test
        @DisplayName("UTC-ORD-038: Chuyển sang SHIPPING thiếu hình thức giao")
        void utcOrd038() {
            api(400, "CARRIER", "Vui lòng chọn hình thức giao hàng.", () -> change(OWNER, "SHIPPING", null, null));
        }

        @Test
        @DisplayName("UTC-ORD-039: Hình thức giao GHTK không còn hỗ trợ")
        void utcOrd039() {
            api(400, "CARRIER", "Vui lòng chọn hình thức giao hàng.", () -> change(OWNER, "SHIPPING", null, "GHTK"));
        }

        @Test
        @DisplayName("UTC-ORD-040: Không có đơn")
        void utcOrd040() {
            api(404, "ORDER_NOT_FOUND", NOT_FOUND,
                    () -> service.changeStatus(OWNER, 999, "AWAITING_PICKUP", null, null, null, null, null, null));
        }

        @Test
        @DisplayName("UTC-ORD-041: Khách hủy đơn của người khác -> 404")
        void utcOrd041() {
            given(det("PENDING_CONFIRMATION"));
            api(404, "ORDER_NOT_FOUND", NOT_FOUND, () -> change(OTHER_CUSTOMER, "CANCELLED", null, null));
            verify(orders, never()).transition(anyInt(), any(), any(), any(), any(), any());
        }

        @Test
        @DisplayName("UTC-ORD-042: Owner bỏ qua bước xác nhận")
        void utcOrd042() {
            given(det("PENDING_CONFIRMATION"));
            api(409, "ORDER_TRANSITION", "Không thể chuyển đơn từ PENDING_CONFIRMATION sang SHIPPING.",
                    () -> change(OWNER, "SHIPPING", null, "SELF"));
        }

        @Test
        @DisplayName("UTC-ORD-043: Khách hủy đơn đã được xác nhận")
        void utcOrd043() {
            given(det("AWAITING_PICKUP"));
            api(409, "ORDER_TRANSITION", "Không thể chuyển đơn từ AWAITING_PICKUP sang CANCELLED.",
                    () -> change(CUSTOMER, "CANCELLED", null, null));
        }

        @Test
        @DisplayName("UTC-ORD-044: Owner không tự hoàn tất đơn")
        void utcOrd044() {
            given(det("DELIVERED"));
            api(409, "ORDER_TRANSITION", "Không thể chuyển đơn từ DELIVERED sang COMPLETED.",
                    () -> change(OWNER, "COMPLETED", null, null));
        }

        @Test
        @DisplayName("UTC-ORD-045: Đơn vừa bị đổi trạng thái")
        void utcOrd045() {
            given(det("PENDING_CONFIRMATION"));
            when(orders.transition(anyInt(), any(), any(), any(), any(), any())).thenReturn(false);
            api(409, "ORDER_STATE", "Trạng thái đơn vừa thay đổi, vui lòng tải lại trang.",
                    () -> change(OWNER, "REJECTED", null, null));
            verifyNoInteractions(notices);
        }

        @Test
        @DisplayName("UTC-ORD-194: Xác nhận đơn chuyển khoản chưa thanh toán")
        void utcOrd194() {
            given(det(15, "PENDING_CONFIRMATION", "ONLINE", "UNPAID", 250_000, null, null));
            api(409, "PAYMENT_REQUIRED",
                    "Khách chưa thanh toán đơn chuyển khoản này nên chưa xác nhận / giao hàng được.",
                    () -> change(OWNER, "AWAITING_PICKUP", null, null));
            verify(orders, never()).transition(anyInt(), any(), any(), any(), any(), any());
            verifyNoInteractions(notices);
        }
    }

    // ------------------------------------------------------------------
    // OrderService.changeStatus: xác nhận / từ chối / hủy / hoàn tất / giao
    // ------------------------------------------------------------------

    @Nested
    @DisplayName("OrderService.changeStatus - xác nhận đơn")
    class Confirm extends ServiceBase {
        final OrderMailService.Recipient recipient = new OrderMailService.Recipient("Nguyễn Văn A", "a@mail.vn");

        Detail pending() {
            Detail d = given(det("PENDING_CONFIRMATION"));
            when(orders.unshippedLines(15)).thenReturn(List.of(new StockLine(101, 501, 2, 2), new StockLine(102, 502, 1, 0)));
            when(orders.customerRecipient(15)).thenReturn(Optional.of(recipient));
            return d;
        }

        @Test
        @DisplayName("UTC-ORD-046: Owner xác nhận đơn: khóa kho, xuất bán, báo khách, gửi email, báo người khác")
        void utcOrd046() {
            Detail d = pending();
            assertSame(d, change(OWNER, "AWAITING_PICKUP", null, null));
            InOrder order = inOrder(warehouse, orders);
            order.verify(warehouse).lock();
            order.verify(orders).transition(15, "PENDING_CONFIRMATION", "AWAITING_PICKUP", 2, null, null);
            verify(warehouse).sell(2, 501, 2, 2, 101, "ORDER_OUT:item:101", "Xuất bán đơn online ORD-15");
            verify(warehouse).sell(2, 502, 1, 0, 102, "ORDER_OUT:item:102", "Xuất bán đơn online ORD-15");
            verify(orders).markStockDeducted(15);
            toCustomer("Đơn hàng đã được xác nhận", "Đơn ORD-15 đã được xác nhận và đang chờ lấy hàng.");
            verify(mail).sendConfirmedAfterCommit(recipient, d);
            toOthers(List.of(3, 4), "Đơn hàng đã được xử lý", "Đơn ORD-15 đã được Chủ Shop xác nhận.");
        }

        @Test
        @DisplayName("UTC-ORD-047: Người nhà chưa có tên -> 'người nhà'")
        void utcOrd047() {
            pending();
            change(FAMILY, "AWAITING_PICKUP", null, null);
            toOthers(List.of(2, 4), "Đơn hàng đã được xử lý", "Đơn ORD-15 đã được người nhà xác nhận.");
        }

        @Test
        @DisplayName("UTC-ORD-048: Khách không có email vẫn xác nhận được")
        void utcOrd048() {
            pending();
            when(orders.customerRecipient(15)).thenReturn(Optional.empty());
            change(OWNER, "AWAITING_PICKUP", null, null);
            verify(mail, never()).sendConfirmedAfterCommit(any(), any());
            verify(orders).markStockDeducted(15);
        }

        @Test
        @DisplayName("UTC-ORD-049: Kho không đủ hàng -> ném lại lỗi, không gửi thông báo")
        void utcOrd049() {
            pending();
            ApiException stock = new ApiException(400, "INVALID", "Biến thể #501 không đủ hàng có thể bán.");
            when(warehouse.sell(anyInt(), anyInt(), anyInt(), anyInt(), anyInt(), any(), any())).thenThrow(stock);
            assertSame(stock, assertThrows(ApiException.class, () -> change(OWNER, "AWAITING_PICKUP", null, null)));
            verify(orders, never()).markStockDeducted(anyInt());
            verifyNoInteractions(notices);
        }

        @Test
        @DisplayName("UTC-ORD-050: Đơn Facebook: không báo khách, phát sự kiện gửi Messenger")
        void utcOrd050() {
            given(2, "Online", det("PENDING_CONFIRMATION"));
            when(orders.findFacebookPsid(15)).thenReturn("psid-1");
            change(OWNER, "AWAITING_PICKUP", null, null);
            noCustomerNotice();
            verify(events).publishEvent((Object) new OrderService.FacebookOrderStatusEvent(
                    15, "ORD-15", "psid-1", "AWAITING_PICKUP", null, null, 250_000, false, false));
        }
    }

    @Nested
    @DisplayName("OrderService.changeStatus - từ chối đơn")
    class Reject extends ServiceBase {

        Detail paid() {
            Detail d = given(det(15, "PENDING_CONFIRMATION", "ONLINE", "PAID", 250_000, null, null));
            when(orders.markRefundPendingIfPaid(15)).thenReturn(1);
            return d;
        }

        @Test
        @DisplayName("UTC-ORD-051: Từ chối đơn COD, lý do mặc định")
        void utcOrd051() {
            given(det("PENDING_CONFIRMATION"));
            change(OWNER, "REJECTED", null, null);
            verify(orders).transition(15, "PENDING_CONFIRMATION", "REJECTED", 2, "Cửa hàng từ chối đơn", null);
            toCustomer("Đơn hàng bị từ chối", "Đơn ORD-15 bị từ chối: Cửa hàng từ chối đơn");
            toOthers(List.of(3, 4), "Đơn hàng đã được xử lý",
                    "Đơn ORD-15 đã bị Chủ Shop từ chối: Cửa hàng từ chối đơn.");
            noRefundNotice();
        }

        @Test
        @DisplayName("UTC-ORD-052: Lý do được cắt khoảng trắng")
        void utcOrd052() {
            given(det("PENDING_CONFIRMATION"));
            change(OWNER, "REJECTED", " Hết hàng ", null);
            verify(orders).transition(15, "PENDING_CONFIRMATION", "REJECTED", 2, "Hết hàng", null);
            toCustomer("Đơn hàng bị từ chối", "Đơn ORD-15 bị từ chối: Hết hàng");
        }

        @Test
        @DisplayName("UTC-ORD-053: Từ chối đơn đã thanh toán, có tài khoản người trả hợp lệ")
        void utcOrd053() {
            paid();
            when(orders.payerAccount(15)).thenReturn(PAYER);
            change(OWNER, "REJECTED", "Hết hàng", null);
            verify(orders).saveRefundAccount(15, PAYER);
            toOwnerOnly("Cần hoàn tiền cho khách", REFUND_OWNER_REJECT);
            toCustomer("Đơn hàng đang chờ hoàn tiền", REFUND_TO_ACCOUNT);
        }

        @Test
        @DisplayName("UTC-ORD-054: Tài khoản người trả là ví trung gian -> nhắc khách nhập tài khoản")
        void utcOrd054() {
            paid();
            when(orders.payerAccount(15)).thenReturn(
                    new BankAccount("970436", null, "0123456789", "CONG TY CP DICH VU DI DONG TRUC TUYEN"));
            change(OWNER, "REJECTED", "Hết hàng", null);
            verify(orders, never()).saveRefundAccount(anyInt(), any());
            toCustomer("Đơn hàng đang chờ hoàn tiền", REFUND_ASK_ACCOUNT);
        }

        @Test
        @DisplayName("UTC-ORD-055: Không có tài khoản người trả")
        void utcOrd055() {
            paid();
            change(OWNER, "REJECTED", "Hết hàng", null);
            verify(orders, never()).saveRefundAccount(anyInt(), any());
            toOwnerOnly("Cần hoàn tiền cho khách", REFUND_OWNER_REJECT);
            toCustomer("Đơn hàng đang chờ hoàn tiền", REFUND_ASK_ACCOUNT);
        }
    }

    @Nested
    @DisplayName("OrderService.changeStatus - khách hủy đơn")
    class Cancel extends ServiceBase {
        static final String MISSING =
                "Đơn đã thanh toán: vui lòng nhập ngân hàng, số tài khoản và tên chủ tài khoản để nhận tiền hoàn.";

        void paid() {
            given(det(15, "PENDING_CONFIRMATION", "ONLINE", "PAID", 250_000, null, null));
            when(orders.markRefundPendingIfPaid(15)).thenReturn(1);
        }

        Detail cancel(BankAccount refund) {
            return service.changeStatus(CUSTOMER, 15, "CANCELLED", null, null, null, null, null, refund);
        }

        void refundError(String message, BankAccount refund) {
            paid();
            api(400, "REFUND_ACCOUNT", message, () -> cancel(refund));
            verify(orders, never()).transition(anyInt(), any(), any(), any(), any(), any());
        }

        @Test
        @DisplayName("UTC-ORD-056: Khách hủy đơn COD đang chờ xác nhận -> báo cửa hàng")
        void utcOrd056() {
            given(det("PENDING_CONFIRMATION"));
            cancel(null);
            verify(orders).transition(15, "PENDING_CONFIRMATION", "CANCELLED", 20, "Khách hủy đơn", null);
            toStore("Khách đã hủy đơn", "Đơn ORD-15 đã bị khách hủy: Khách hủy đơn");
        }

        @Test
        @DisplayName("UTC-ORD-057: Khách hủy đơn chờ thanh toán -> không báo cửa hàng")
        void utcOrd057() {
            given(det(15, "AWAITING_PAYMENT", "ONLINE", "UNPAID", 250_000, null, null));
            cancel(null);
            verify(orders).transition(15, "AWAITING_PAYMENT", "CANCELLED", 20, "Khách hủy đơn", null);
            verify(notices, never()).toRole(any(), any(), any(), any(), any(), any());
        }

        @Test
        @DisplayName("UTC-ORD-058: Khách hủy đơn đã trả tiền, tài khoản hoàn được chuẩn hóa")
        void utcOrd058() {
            paid();
            cancel(new BankAccount("970436", " VCB ", " 0123 456 789 ", "nguyen van a"));
            verify(orders).saveRefundAccount(15, new BankAccount("970436", "VCB", "0123456789", "NGUYEN VAN A"));
            toOwnerOnly("Cần hoàn tiền cho khách",
                    "Đơn ORD-15 đã thanh toán 250.000 ₫ nhưng bị khách hủy. Hãy chuyển khoản trả lại khách rồi bấm \"Đã hoàn tiền\".");
            toCustomer("Đơn hàng đang chờ hoàn tiền", REFUND_TO_ACCOUNT);
        }

        @Test
        @DisplayName("UTC-ORD-059: Đơn đã trả tiền mà không nhập tài khoản hoàn")
        void utcOrd059() {
            refundError(MISSING, null);
        }

        @Test
        @DisplayName("UTC-ORD-060: Mã BIN 5 số")
        void utcOrd060() {
            refundError("Ngân hàng nhận tiền hoàn không hợp lệ.",
                    new BankAccount("97043", null, "0123456789", "NGUYEN VAN A"));
        }

        @Test
        @DisplayName("UTC-ORD-061: Số tài khoản 5 chữ số")
        void utcOrd061() {
            refundError("Số tài khoản chỉ gồm 6–19 chữ số.", new BankAccount("970436", null, "12345", "NGUYEN VAN A"));
        }

        @Test
        @DisplayName("UTC-ORD-062: Số tài khoản 20 chữ số")
        void utcOrd062() {
            refundError("Số tài khoản chỉ gồm 6–19 chữ số.",
                    new BankAccount("970436", null, repeat('1', 20), "NGUYEN VAN A"));
        }

        @Test
        @DisplayName("UTC-ORD-063: Số tài khoản 6 và 19 chữ số hợp lệ")
        void utcOrd063() {
            paid();
            String n19 = "1234567890123456789";
            cancel(new BankAccount("970436", null, "123456", "NGUYEN VAN A"));
            cancel(new BankAccount("970436", null, n19, "NGUYEN VAN A"));
            verify(orders).saveRefundAccount(15, new BankAccount("970436", null, "123456", "NGUYEN VAN A"));
            verify(orders).saveRefundAccount(15, new BankAccount("970436", null, n19, "NGUYEN VAN A"));
        }

        @Test
        @DisplayName("UTC-ORD-064: Tên chủ tài khoản 101 ký tự")
        void utcOrd064() {
            refundError("Tên chủ tài khoản quá dài.", new BankAccount("970436", null, "0123456789", repeat('A', 101)));
        }

        @Test
        @DisplayName("UTC-ORD-065: Tài khoản ví điện tử")
        void utcOrd065() {
            refundError(
                    "Không dùng tài khoản công ty trung gian / ví điện tử. Vui lòng nhập tài khoản ngân hàng cá nhân của khách.",
                    new BankAccount("970436", null, "0123456789", "ZaloPay"));
        }
    }

    @Nested
    @DisplayName("OrderService.changeStatus - hoàn tất và giao hàng")
    class CompleteAndShip extends ServiceBase {

        @Test
        @DisplayName("UTC-ORD-066: Khách xác nhận đã nhận hàng")
        void utcOrd066() {
            given(det("DELIVERED"));
            change(CUSTOMER, "COMPLETED", null, null);
            verify(orders).transition(15, "DELIVERED", "COMPLETED", 20, null, null);
            toStore("Khách đã nhận hàng", "Đơn ORD-15 đã được khách xác nhận nhận hàng.");
        }

        @Test
        @DisplayName("UTC-ORD-067: Khách bấm đã nhận khi đơn còn đang giao")
        void utcOrd067() {
            given(det("SHIPPING"));
            api(409, "ORDER_TRANSITION", "Không thể chuyển đơn từ SHIPPING sang COMPLETED.",
                    () -> change(CUSTOMER, "COMPLETED", null, null));
        }

        @Test
        @DisplayName("UTC-ORD-068: Cửa hàng tự giao")
        void utcOrd068() {
            given(det("AWAITING_PICKUP"));
            change(OWNER, "SHIPPING", null, " SELF ");
            verify(orders).transition(15, "AWAITING_PICKUP", "SHIPPING", 2, null, "SELF");
            verifyNoInteractions(ghn);
            toCustomer("Đơn hàng đang được giao", "Đơn ORD-15 đang được cửa hàng giao đến bạn.");
            toOthers(List.of(3, 4), "Đơn hàng đã được xử lý", "Đơn ORD-15 đã được Chủ Shop chuyển sang đang giao.");
        }

        @Test
        @DisplayName("UTC-ORD-069: Gửi GHN: tạo vận đơn, đơn vẫn chờ lấy hàng")
        void utcOrd069() {
            given(det("AWAITING_PICKUP"));
            service.changeStatus(OWNER, 15, "SHIPPING", null, "GHN", 800, 201, 20101, null);
            verify(ghn).ship(15, "AWAITING_PICKUP", 800, 201, 20101);
            verify(orders, never()).transition(anyInt(), any(), any(), any(), any(), any());
            toCustomer("Đơn hàng đã được gửi GHN",
                    "Đơn ORD-15 đã được tạo vận đơn GHN và đang chờ GHN đến lấy hàng.");
            toOthers(List.of(3, 4), "Đơn hàng đã được xử lý", "Đơn ORD-15 đã được Chủ Shop gửi GHN.");
        }

        @Test
        @DisplayName("UTC-ORD-070: Đơn đã có vận đơn GHN không tự giao được")
        void utcOrd070() {
            given(det("AWAITING_PICKUP", ship("GHN", "AWAITING_PICKUP")));
            api(409, "CARRIER_MANAGED", CARRIER_MANAGED_MSG, () -> change(OWNER, "SHIPPING", null, "SELF"));
        }

        @Test
        @DisplayName("UTC-ORD-071: Hình thức giao viết thường không hợp lệ")
        void utcOrd071() {
            given(det("AWAITING_PICKUP"));
            api(400, "CARRIER", "Vui lòng chọn hình thức giao hàng.", () -> change(OWNER, "SHIPPING", null, "self"));
        }

        @Test
        @DisplayName("UTC-ORD-072: GHN báo lỗi địa chỉ -> ném lại, không thông báo")
        void utcOrd072() {
            given(det("AWAITING_PICKUP"));
            ApiException err = new ApiException(400, "GHN_ADDRESS",
                    "Vui lòng chọn Tỉnh/Thành và Phường/Xã theo GHN cho địa chỉ giao.");
            when(ghn.ship(anyInt(), any(), any(), any(), any())).thenThrow(err);
            assertSame(err, assertThrows(ApiException.class,
                    () -> service.changeStatus(OWNER, 15, "SHIPPING", null, "GHN", null, null, null, null)));
            verifyNoInteractions(notices);
        }

        @Test
        @DisplayName("UTC-ORD-073: Đơn GHN không tự bấm Đã giao")
        void utcOrd073() {
            given(det("SHIPPING", ship("GHN", "IN_TRANSIT")));
            api(409, "CARRIER_MANAGED", CARRIER_MANAGED_MSG, () -> change(OWNER, "DELIVERED", null, null));
        }

        @Test
        @DisplayName("UTC-ORD-112: Cửa hàng xác nhận đã giao đơn tự giao")
        void utcOrd112() {
            given(det("SHIPPING", ship("SELF", "IN_TRANSIT")));
            change(OWNER, "DELIVERED", null, null);
            verify(orders).transition(15, "SHIPPING", "DELIVERED", 2, null, null);
            toCustomer("Đơn hàng đã giao", "Đơn ORD-15 đã được giao thành công.");
            toOthers(List.of(3, 4), "Đơn hàng đã được xử lý",
                    "Đơn ORD-15 đã được Chủ Shop xác nhận giao thành công.");
        }
    }

    // ------------------------------------------------------------------
    // GhnShippingService.ship
    // ------------------------------------------------------------------

    @Nested
    @DisplayName("GhnShippingService.ship")
    class GhnShip {
        GhnClient client;
        OrderRepository orders;
        GhnShippingService svc;
        final Created created = new Created("GHN123", 30_000, "2026-12-12T10:00:00Z");

        ShipInput input(String phone, String method, String payStatus, Integer weight) {
            return new ShipInput("ORD-15", "Nguyễn Văn A", phone, "12 Lê Lợi", method, payStatus, 350_000, weight);
        }

        @BeforeEach
        void setUp() {
            client = mock(GhnClient.class);
            orders = mock(OrderRepository.class);
            svc = new GhnShippingService(client, orders, 500);
            when(orders.findShipInput(15)).thenReturn(Optional.of(input("0912345678", "COD", "UNPAID", null)));
            when(client.provinces()).thenReturn(List.of(new Area("201", "Hà Nội", List.of())));
            when(client.wards(201)).thenReturn(List.of(new Area("20101", "Phường Ba Đình", List.of())));
            when(orders.shipItems(15)).thenReturn(List.of(new ShipItem("Áo thun - M - Đen", "501", 1, 150_000),
                    new ShipItem("Quần jean - L", "502", 1, 200_000)));
            when(client.create(any())).thenReturn(created);
            when(orders.shipWithCarrier(anyInt(), any(), any(), any(), anyLong(), anyInt())).thenReturn(true);
        }

        CreateRequest sent() {
            ArgumentCaptor<CreateRequest> captor = ArgumentCaptor.forClass(CreateRequest.class);
            verify(client).create(captor.capture());
            return captor.getValue();
        }

        void error(String code, String message, Integer weight, Integer province, Integer ward) {
            api(400, code, message, () -> svc.ship(15, "AWAITING_PICKUP", weight, province, ward));
            verify(client, never()).create(any());
        }

        @Test
        @DisplayName("UTC-ORD-074: Tạo vận đơn COD với cân nặng mặc định 500 g")
        void utcOrd074() {
            assertEquals(created, svc.ship(15, "AWAITING_PICKUP", null, 201, 20101));
            assertEquals(new CreateRequest("ORD-15", "Nguyễn Văn A", "0912345678", "12 Lê Lợi", "Hà Nội",
                    "Phường Ba Đình", 350_000, 500, "Đơn ORD-15",
                    List.of(new Item("Áo thun - M - Đen", "501", 1, 150_000, 250),
                            new Item("Quần jean - L", "502", 1, 200_000, 250))), sent());
            verify(orders).shipWithCarrier(15, "AWAITING_PICKUP", "GHN", "GHN123", 30_000, 500);
        }

        @Test
        @DisplayName("UTC-ORD-075: Đơn đã thanh toán online -> không thu hộ")
        void utcOrd075() {
            when(orders.findShipInput(15)).thenReturn(Optional.of(input("0912345678", "ONLINE", "PAID", null)));
            svc.ship(15, "AWAITING_PICKUP", 1200, 201, 20101);
            CreateRequest r = sent();
            assertEquals(0, r.codAmount());
            assertEquals(1200, r.weightG());
        }

        @Test
        @DisplayName("UTC-ORD-076: Dùng cân nặng đã lưu ở đơn")
        void utcOrd076() {
            when(orders.findShipInput(15)).thenReturn(Optional.of(input("0912345678", "COD", "UNPAID", 800)));
            svc.ship(15, "AWAITING_PICKUP", null, 201, 20101);
            assertEquals(800, sent().weightG());
        }

        @Test
        @DisplayName("UTC-ORD-077: Cân nặng 50000 g")
        void utcOrd077() {
            svc.ship(15, "AWAITING_PICKUP", 50_000, 201, 20101);
            assertEquals(50_000, sent().weightG());
        }

        @Test
        @DisplayName("UTC-ORD-078: Cân nặng 50001 g")
        void utcOrd078() {
            error("GHN_WEIGHT", "Cân nặng phải từ 1 đến 50000 gram.", 50_001, 201, 20101);
        }

        @Test
        @DisplayName("UTC-ORD-079: Cân nặng 0 g")
        void utcOrd079() {
            error("GHN_WEIGHT", "Cân nặng phải từ 1 đến 50000 gram.", 0, 201, 20101);
        }

        @Test
        @DisplayName("UTC-ORD-080: Không có đơn")
        void utcOrd080() {
            api(404, "ORDER_NOT_FOUND", NOT_FOUND, () -> svc.ship(999, "AWAITING_PICKUP", 500, 201, 20101));
        }

        @Test
        @DisplayName("UTC-ORD-081: Thiếu số điện thoại người nhận")
        void utcOrd081() {
            when(orders.findShipInput(15)).thenReturn(Optional.of(input("  ", "COD", "UNPAID", null)));
            error("GHN_ADDRESS", "Đơn thiếu tên, số điện thoại hoặc địa chỉ người nhận.", 500, 201, 20101);
        }

        @Test
        @DisplayName("UTC-ORD-082: Chưa chọn Phường/Xã")
        void utcOrd082() {
            error("GHN_ADDRESS", "Vui lòng chọn Tỉnh/Thành và Phường/Xã theo GHN cho địa chỉ giao.", 500, 201, null);
        }

        @Test
        @DisplayName("UTC-ORD-083: Tỉnh không có trong danh mục")
        void utcOrd083() {
            error("GHN_ADDRESS", "Tỉnh/Thành không có trong danh mục GHN.", 500, 999, 20101);
        }

        @Test
        @DisplayName("UTC-ORD-084: Phường/Xã không thuộc tỉnh đã chọn")
        void utcOrd084() {
            error("GHN_ADDRESS", "Phường/Xã không thuộc Tỉnh/Thành đã chọn.", 500, 201, 30101);
        }

        @Test
        @DisplayName("UTC-ORD-085: Đơn không có sản phẩm")
        void utcOrd085() {
            when(orders.shipItems(15)).thenReturn(List.of());
            error("GHN_ITEMS", "Đơn không có sản phẩm nào.", 500, 201, 20101);
        }

        @Test
        @DisplayName("UTC-ORD-086: Cân nặng mỗi sản phẩm tối thiểu 1 g")
        void utcOrd086() {
            when(orders.shipItems(15)).thenReturn(List.of(new ShipItem("Tất", "503", 5, 20_000)));
            svc.ship(15, "AWAITING_PICKUP", 2, 201, 20101);
            assertEquals(1, sent().items().get(0).weightG());
        }

        @Test
        @DisplayName("UTC-ORD-087: Không lưu được vận đơn -> hủy vận đơn vừa tạo")
        void utcOrd087() {
            when(orders.shipWithCarrier(anyInt(), any(), any(), any(), anyLong(), anyInt())).thenReturn(false);
            api(409, "ORDER_STATE", "Đơn vừa thay đổi hoặc đã có vận đơn, vui lòng tải lại trang.",
                    () -> svc.ship(15, "AWAITING_PICKUP", 500, 201, 20101));
            verify(client).cancel("GHN123");
        }

        @Test
        @DisplayName("UTC-ORD-088: Lỗi DB khi lưu vận đơn -> hủy vận đơn, ném lại lỗi")
        void utcOrd088() {
            var db = new DataAccessResourceFailureException("db down");
            when(orders.shipWithCarrier(anyInt(), any(), any(), any(), anyLong(), anyInt())).thenThrow(db);
            assertSame(db, assertThrows(DataAccessResourceFailureException.class,
                    () -> svc.ship(15, "AWAITING_PICKUP", 500, 201, 20101)));
            verify(client).cancel("GHN123");
        }

        @Test
        @DisplayName("UTC-ORD-089: Hủy vận đơn cũng lỗi -> vẫn báo lỗi gốc")
        void utcOrd089() {
            when(orders.shipWithCarrier(anyInt(), any(), any(), any(), anyLong(), anyInt())).thenReturn(false);
            doThrow(new RuntimeException("GHN down")).when(client).cancel("GHN123");
            api(409, "ORDER_STATE", "Đơn vừa thay đổi hoặc đã có vận đơn, vui lòng tải lại trang.",
                    () -> svc.ship(15, "AWAITING_PICKUP", 500, 201, 20101));
        }

        @Test
        @DisplayName("UTC-ORD-090: GHN từ chối tạo vận đơn")
        void utcOrd090() {
            when(client.create(any())).thenThrow(new ApiException(502, "GHN", "GHN: Số điện thoại không hợp lệ"));
            api(502, "GHN", "GHN: Số điện thoại không hợp lệ", () -> svc.ship(15, "AWAITING_PICKUP", 500, 201, 20101));
            verify(orders, never()).shipWithCarrier(anyInt(), any(), any(), any(), anyLong(), anyInt());
        }
    }

    // ------------------------------------------------------------------
    // GhnController.suggest
    // ------------------------------------------------------------------

    @Nested
    @DisplayName("GhnController.suggest")
    class Suggest {
        GhnClient client;
        OrderRepository orders;
        SessionAccess sessions;
        GhnController controller;

        @BeforeEach
        void setUp() {
            client = mock(GhnClient.class);
            orders = mock(OrderRepository.class);
            sessions = mock(SessionAccess.class);
            controller = new GhnController(client, orders, sessions);
            when(sessions.current()).thenReturn(OWNER);
        }

        @Test
        @DisplayName("UTC-ORD-091: Gợi ý Tỉnh / Phường-Xã theo địa chỉ giao")
        void utcOrd091() {
            String address = "12 Lê Lợi, Ba Đình, Hà Nội";
            when(orders.findShipInput(15)).thenReturn(Optional.of(
                    new ShipInput("ORD-15", "Nguyễn Văn A", "0912345678", address, "COD", "UNPAID", 350_000, null)));
            Suggestion s = new Suggestion("201", "20101");
            when(client.suggest(address)).thenReturn(s);
            assertEquals(s, OrderControllerAccess.suggest(controller, 15));
            verify(client).suggest(address);
        }

        @Test
        @DisplayName("UTC-ORD-092: Khách không dùng được gợi ý")
        void utcOrd092() {
            when(sessions.current()).thenReturn(CUSTOMER);
            api(403, "ROLE", "Chỉ cửa hàng được dùng chức năng này.", () -> OrderControllerAccess.suggest(controller, 15));
        }

        @Test
        @DisplayName("UTC-ORD-093: Không có đơn")
        void utcOrd093() {
            api(404, "ORDER_NOT_FOUND", NOT_FOUND, () -> OrderControllerAccess.suggest(controller, 999));
        }
    }

    // ------------------------------------------------------------------
    // DeliveryProofService.confirmDelivered / view
    // ------------------------------------------------------------------

    @Nested
    @DisplayName("DeliveryProofService.confirmDelivered / view")
    class Proofs {
        static final String URL = "https://res.cloudinary.com/testcloud/image/upload/v1/thors/delivery-proofs/";
        static final String URL_A = URL + "o15_a.png";
        static final String URL_B = URL + "o15_b.png";
        static final String URL_C = URL + "o15_c.png";
        static final String ID_A = "thors/delivery-proofs/o15_a";
        static final String ID_B = "thors/delivery-proofs/o15_b";
        static final String ID_C = "thors/delivery-proofs/o15_c";

        DeliveryProofRepository proofs;
        OrderService orders;
        Cloudinary cloudinary;
        Uploader uploader;
        DeliveryProofService svc;
        final Detail delivered = det("DELIVERED", ship("SELF", "DELIVERED"));
        final Proof proof = new Proof(List.of(URL_A, URL_B), "Giao tận tay", AT, "Chủ Shop");

        @BeforeEach
        void setUp() throws IOException {
            proofs = mock(DeliveryProofRepository.class);
            orders = mock(OrderService.class);
            cloudinary = spy(new Cloudinary(Map.of("cloud_name", "testcloud", "api_key", "k", "api_secret", "s")));
            uploader = mock(Uploader.class);
            doReturn(uploader).when(cloudinary).uploader();
            svc = new DeliveryProofService(proofs, orders, cloudinary);
            when(orders.detail(any(), eq(15))).thenReturn(det("SHIPPING", ship("SELF", "IN_TRANSIT")));
            when(orders.changeStatus(any(), eq(15), eq("DELIVERED"), any(), any(), any(), any(), any()))
                    .thenReturn(delivered);
            when(uploader.upload(any(), anyMap())).thenReturn(
                    Map.of("secure_url", URL_A), Map.of("secure_url", URL_B), Map.of("secure_url", URL_C));
            when(proofs.find(15)).thenReturn(Optional.of(proof));
        }

        static byte[] image(String format) {
            try {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                ImageIO.write(new BufferedImage(8, 8, BufferedImage.TYPE_INT_RGB), format, out);
                return out.toByteArray();
            } catch (IOException e) {
                throw new IllegalStateException(e);
            }
        }

        static MultipartFile png(String name) {
            return new MockMultipartFile("images", name, "image/png", image("png"));
        }

        static List<MultipartFile> pngs(int n) {
            List<MultipartFile> out = new ArrayList<>();
            for (int i = 0; i < n; i++) out.add(png("p" + i + ".png"));
            return out;
        }

        Map<String, Object> confirm(Account actor, List<MultipartFile> images, String note) {
            return svc.confirmDelivered(actor, 15, images, note);
        }

        void noUpload() {
            verifyNoInteractions(uploader);
        }

        @Test
        @DisplayName("UTC-ORD-094: Owner xác nhận đã giao kèm 2 ảnh và ghi chú")
        @SuppressWarnings({"unchecked", "rawtypes"})
        void utcOrd094() throws IOException {
            Map<String, Object> result = confirm(OWNER, pngs(2), " Giao tận tay ");
            ArgumentCaptor<Map> options = ArgumentCaptor.forClass(Map.class);
            verify(uploader, times(2)).upload(any(), options.capture());
            for (Map o : options.getAllValues()) {
                assertEquals("thors/delivery-proofs", o.get("folder"));
                assertTrue(o.get("public_id").toString().startsWith("o15_"));
            }
            verify(orders).changeStatus(OWNER, 15, "DELIVERED", null, null, null, null, null);
            verify(proofs).insert(15, List.of(new Image(URL_A, ID_A), new Image(URL_B, ID_B)), "Giao tận tay", 2);
            assertSame(delivered, result.get("order"));
            assertSame(proof, result.get("proof"));
        }

        @Test
        @DisplayName("UTC-ORD-095: Người nhà gửi 1 ảnh JPG, ghi chú trống")
        void utcOrd095() {
            confirm(FAMILY, List.of(new MockMultipartFile("images", "a.jpg", "image/jpeg", image("jpg"))), "  ");
            verify(proofs).insert(15, List.of(new Image(URL_A, ID_A)), null, 3);
        }

        @Test
        @DisplayName("UTC-ORD-096: Gửi đủ 3 ảnh")
        void utcOrd096() throws IOException {
            confirm(OWNER, pngs(3), null);
            verify(uploader, times(3)).upload(any(), anyMap());
            verify(proofs).insert(15, List.of(new Image(URL_A, ID_A), new Image(URL_B, ID_B), new Image(URL_C, ID_C)),
                    null, 2);
        }

        @Test
        @DisplayName("UTC-ORD-097: Gửi 4 ảnh")
        void utcOrd097() {
            api(400, "DELIVERY_PROOF_COUNT", "Tối đa 3 ảnh minh chứng.", () -> confirm(OWNER, pngs(4), null));
            noUpload();
        }

        @Test
        @DisplayName("UTC-ORD-098: Không gửi ảnh")
        void utcOrd098() {
            api(400, "DELIVERY_PROOF_REQUIRED", "Vui lòng chụp ít nhất 1 ảnh lúc giao hàng.",
                    () -> confirm(OWNER, null, null));
        }

        @Test
        @DisplayName("UTC-ORD-099: Chỉ có file rỗng và null")
        void utcOrd099() {
            List<MultipartFile> files =
                    Arrays.asList(new MockMultipartFile("images", "e.png", "image/png", new byte[0]), null);
            api(400, "DELIVERY_PROOF_REQUIRED", "Vui lòng chụp ít nhất 1 ảnh lúc giao hàng.",
                    () -> confirm(OWNER, files, null));
        }

        @Test
        @DisplayName("UTC-ORD-100: Ảnh 5 MB + 1 byte")
        void utcOrd100() {
            MultipartFile big = new MockMultipartFile("images", "big.png", "image/png", new byte[5 * 1024 * 1024 + 1]);
            api(400, "DELIVERY_PROOF_SIZE", "Mỗi ảnh tối đa 5 MB.", () -> confirm(OWNER, List.of(big), null));
        }

        @Test
        @DisplayName("UTC-ORD-101: Ảnh GIF")
        void utcOrd101() {
            MultipartFile gif = new MockMultipartFile("images", "a.gif", "image/gif", image("gif"));
            api(400, "DELIVERY_PROOF_INVALID", "Chỉ nhận ảnh JPG hoặc PNG hợp lệ.",
                    () -> confirm(OWNER, List.of(gif), null));
        }

        @Test
        @DisplayName("UTC-ORD-102: File .jpg nội dung là văn bản")
        void utcOrd102() {
            MultipartFile text = new MockMultipartFile("images", "a.jpg", "image/jpeg", "xin chao".getBytes());
            api(400, "DELIVERY_PROOF_INVALID", "Chỉ nhận ảnh JPG hoặc PNG hợp lệ.",
                    () -> confirm(OWNER, List.of(text), null));
        }

        @Test
        @DisplayName("UTC-ORD-103: Ghi chú 256 ký tự")
        void utcOrd103() {
            api(400, "NOTE", "Ghi chú quá dài (tối đa 255 ký tự).",
                    () -> confirm(OWNER, pngs(1), repeat('a', 256)));
        }

        @Test
        @DisplayName("UTC-ORD-104: Ghi chú 255 ký tự")
        void utcOrd104() {
            String note = repeat('a', 255);
            confirm(OWNER, pngs(1), note);
            verify(proofs).insert(15, List.of(new Image(URL_A, ID_A)), note, 2);
        }

        @Test
        @DisplayName("UTC-ORD-105: Khách không xác nhận giao được")
        void utcOrd105() {
            api(403, "ROLE", "Chỉ chủ shop và người nhà được xử lý đơn hàng online.",
                    () -> confirm(CUSTOMER, pngs(1), null));
        }

        @Test
        @DisplayName("UTC-ORD-106: Đơn chưa ở trạng thái đang giao")
        void utcOrd106() {
            when(orders.detail(any(), eq(15))).thenReturn(det("AWAITING_PICKUP"));
            api(409, "ORDER_TRANSITION", "Chỉ xác nhận đã giao được khi đơn đang giao.",
                    () -> confirm(OWNER, pngs(1), null));
            noUpload();
        }

        @Test
        @DisplayName("UTC-ORD-107: Đơn GHN không xác nhận bằng ảnh")
        void utcOrd107() {
            when(orders.detail(any(), eq(15))).thenReturn(det("SHIPPING", ship("GHN", "IN_TRANSIT")));
            api(409, "CARRIER_MANAGED", "Đơn đã gửi GHN sẽ tự chuyển trạng thái khi GHN giao thành công.",
                    () -> confirm(OWNER, pngs(1), null));
        }

        @Test
        @DisplayName("UTC-ORD-108: Cloudinary lỗi mạng")
        void utcOrd108() throws IOException {
            when(uploader.upload(any(), anyMap())).thenThrow(new IOException("network"));
            api(502, "DELIVERY_PROOF_UPLOAD", "Không tải được ảnh lên. Vui lòng thử lại.",
                    () -> confirm(OWNER, pngs(1), null));
            verify(orders, never()).changeStatus(any(), anyInt(), any(), any(), any(), any(), any(), any());
        }

        @Test
        @DisplayName("UTC-ORD-109: Ảnh thứ 2 không có secure_url -> xóa ảnh 1")
        void utcOrd109() throws IOException {
            when(uploader.upload(any(), anyMap())).thenReturn(Map.of("secure_url", URL_A), Map.of());
            api(502, "DELIVERY_PROOF_UPLOAD", "Không tải được ảnh lên. Vui lòng thử lại.",
                    () -> confirm(OWNER, pngs(2), null));
            verify(uploader).destroy(eq(ID_A), anyMap());
        }

        @Test
        @DisplayName("UTC-ORD-110: Đổi trạng thái lỗi -> xóa ảnh, ném lại lỗi gốc")
        void utcOrd110() throws IOException {
            ApiException err = new ApiException(409, "ORDER_STATE", "Trạng thái đơn vừa thay đổi, vui lòng tải lại trang.");
            when(orders.changeStatus(any(), eq(15), eq("DELIVERED"), any(), any(), any(), any(), any())).thenThrow(err);
            assertSame(err, assertThrows(ApiException.class, () -> confirm(OWNER, pngs(2), null)));
            verify(uploader).destroy(eq(ID_A), anyMap());
            verify(uploader).destroy(eq(ID_B), anyMap());
            verify(proofs, never()).insert(anyInt(), anyList(), any(), anyInt());
        }

        @Test
        @DisplayName("UTC-ORD-111: Lưu minh chứng lỗi -> xóa ảnh, ném lại lỗi")
        void utcOrd111() throws IOException {
            var db = new DataAccessResourceFailureException("db down");
            doThrow(db).when(proofs).insert(anyInt(), anyList(), any(), anyInt());
            assertSame(db, assertThrows(DataAccessResourceFailureException.class, () -> confirm(OWNER, pngs(1), null)));
            verify(uploader).destroy(eq(ID_A), anyMap());
        }

        @Test
        @DisplayName("UTC-ORD-113: Owner xem minh chứng có tên người giao")
        void utcOrd113() {
            Map<String, Object> view = svc.view(OWNER, 15);
            verify(orders).detail(OWNER, 15);
            assertEquals(true, view.get("required"));
            assertSame(proof, view.get("proof"));
        }

        @Test
        @DisplayName("UTC-ORD-114: Khách xem minh chứng không thấy tên người giao")
        void utcOrd114() {
            Map<String, Object> view = svc.view(CUSTOMER, 15);
            assertEquals(new Proof(List.of(URL_A, URL_B), "Giao tận tay", AT, null), view.get("proof"));
        }

        @Test
        @DisplayName("UTC-ORD-115: Đơn chưa có minh chứng")
        void utcOrd115() {
            when(proofs.find(15)).thenReturn(Optional.empty());
            Map<String, Object> view = svc.view(OWNER, 15);
            assertEquals(true, view.get("required"));
            assertNull(view.get("proof"));
        }

        @Test
        @DisplayName("UTC-ORD-116: Khách xem minh chứng đơn của người khác")
        void utcOrd116() {
            when(orders.detail(OTHER_CUSTOMER, 15)).thenThrow(new ApiException(404, "ORDER_NOT_FOUND", NOT_FOUND));
            api(404, "ORDER_NOT_FOUND", NOT_FOUND, () -> svc.view(OTHER_CUSTOMER, 15));
            verifyNoInteractions(proofs);
        }
    }

    // ------------------------------------------------------------------
    // Giao không thành công / giao lại / hủy sau giao không thành công
    // ------------------------------------------------------------------

    @Nested
    @DisplayName("OrderService.markDeliveryFailed / redeliver / cancelFailedDelivery")
    class FailedDelivery extends ServiceBase {

        @Test
        @DisplayName("UTC-ORD-117: Báo giao không thành công")
        void utcOrd117() {
            Detail d = given(det("SHIPPING", ship("SELF", "IN_TRANSIT")));
            when(orders.markDeliveryFailed(15, "Khách không nghe máy")).thenReturn(true);
            assertSame(d, service.markDeliveryFailed(OWNER, 15, " Khách không nghe máy "));
            toCustomer("Giao hàng không thành công",
                    "Cửa hàng chưa giao được đơn ORD-15 (Khách không nghe máy). Cửa hàng sẽ liên hệ với bạn để giao lại.");
            toOthers(List.of(3, 4), "Giao hàng không thành công",
                    "Đơn ORD-15 được Chủ Shop báo giao không thành công: Khách không nghe máy.");
        }

        @Test
        @DisplayName("UTC-ORD-118: Lý do chỉ có khoảng trắng")
        void utcOrd118() {
            api(400, "REASON", "Vui lòng chọn hoặc nhập lý do.", () -> service.markDeliveryFailed(OWNER, 15, "   "));
        }

        @Test
        @DisplayName("UTC-ORD-119: Lý do 256 ký tự")
        void utcOrd119() {
            api(400, "REASON", "Lý do quá dài (tối đa 255 ký tự).",
                    () -> service.markDeliveryFailed(OWNER, 15, repeat('a', 256)));
        }

        @Test
        @DisplayName("UTC-ORD-120: Khách không báo giao không thành công được")
        void utcOrd120() {
            api(403, "ROLE", "Chỉ chủ shop và người nhà được xử lý giao hàng.",
                    () -> service.markDeliveryFailed(CUSTOMER, 15, "Khách vắng nhà"));
        }

        @Test
        @DisplayName("UTC-ORD-121: Đơn chưa giao")
        void utcOrd121() {
            given(det("AWAITING_PICKUP"));
            api(409, "ORDER_TRANSITION", "Chỉ xử lý được đơn đang giao.",
                    () -> service.markDeliveryFailed(OWNER, 15, "Khách vắng nhà"));
        }

        @Test
        @DisplayName("UTC-ORD-122: Đơn GHN")
        void utcOrd122() {
            given(det("SHIPPING", ship("GHN", "IN_TRANSIT")));
            api(409, "CARRIER_MANAGED", GHN_SELF_ONLY, () -> service.markDeliveryFailed(OWNER, 15, "Khách vắng nhà"));
        }

        @Test
        @DisplayName("UTC-ORD-123: Đơn đã được báo giao không thành công")
        void utcOrd123() {
            given(det("SHIPPING", ship("SELF", "FAILED")));
            api(409, "ORDER_STATE",
                    "Đơn đã được báo giao không thành công hoặc vừa thay đổi, vui lòng tải lại trang.",
                    () -> service.markDeliveryFailed(OWNER, 15, "Khách vắng nhà"));
            verifyNoInteractions(notices);
        }

        @Test
        @DisplayName("UTC-ORD-124: Không có đơn")
        void utcOrd124() {
            api(404, "ORDER_NOT_FOUND", NOT_FOUND, () -> service.markDeliveryFailed(OWNER, 999, "Khách vắng nhà"));
        }

        @Test
        @DisplayName("UTC-ORD-125: Giao lại đơn")
        void utcOrd125() {
            given(det("SHIPPING", ship("SELF", "FAILED")));
            when(orders.redeliver(15)).thenReturn(true);
            service.redeliver(OWNER, 15);
            verify(orders).redeliver(15);
            toCustomer("Đơn hàng đang được giao lại", "Cửa hàng đang giao lại đơn ORD-15 đến bạn.");
            toOthers(List.of(3, 4), "Đơn hàng được giao lại", "Đơn ORD-15 được Chủ Shop giao lại.");
        }

        @Test
        @DisplayName("UTC-ORD-126: Giao lại đơn chưa báo giao không thành công")
        void utcOrd126() {
            given(det("SHIPPING", ship("SELF", "IN_TRANSIT")));
            api(409, "ORDER_STATE", "Chỉ giao lại được đơn đang ở trạng thái giao không thành công.",
                    () -> service.redeliver(OWNER, 15));
        }

        @Test
        @DisplayName("UTC-ORD-127: Giao lại đơn GHN")
        void utcOrd127() {
            given(det("SHIPPING", ship("GHN", "FAILED")));
            api(409, "CARRIER_MANAGED", GHN_SELF_ONLY, () -> service.redeliver(OWNER, 15));
        }

        @Test
        @DisplayName("UTC-ORD-128: Hủy đơn COD sau giao không thành công")
        void utcOrd128() {
            Detail d = given(det("SHIPPING", ship("SELF", "FAILED")));
            when(orders.cancelFailedDelivery(15, "Giao không thành công: Khách từ chối nhận")).thenReturn(true);
            assertSame(d, service.cancelFailedDelivery(OWNER, 15, "Khách từ chối nhận"));
            verify(orders, never()).saveRefundAccount(anyInt(), any());
            noRefundNotice();
            toCustomer("Đơn hàng đã bị hủy", "Đơn ORD-15 đã bị hủy. Giao không thành công: Khách từ chối nhận.");
            toStore("Đơn hủy sau khi giao không thành công",
                    "Đơn ORD-15 đã được Chủ Shop hủy (Khách từ chối nhận). Hàng đã xuất kho, hãy báo bộ phận kho nhập lại hàng hoàn.");
        }

        @Test
        @DisplayName("UTC-ORD-129: Hủy đơn đã thanh toán online sau giao không thành công")
        void utcOrd129() {
            given(det(15, "SHIPPING", "ONLINE", "PAID", 250_000, ship("SELF", "FAILED"), null));
            when(orders.cancelFailedDelivery(anyInt(), any())).thenReturn(true);
            when(orders.markRefundPendingIfPaid(15)).thenReturn(1);
            when(orders.payerAccount(15)).thenReturn(PAYER);
            service.cancelFailedDelivery(OWNER, 15, "Khách từ chối nhận");
            verify(orders).saveRefundAccount(15, PAYER);
            toOwnerOnly("Cần hoàn tiền cho khách",
                    "Đơn ORD-15 đã thanh toán 250.000 ₫ nhưng bị hủy vì giao không thành công. Hãy chuyển khoản trả lại khách rồi bấm \"Đã hoàn tiền\".");
            toCustomer("Đơn hàng đang chờ hoàn tiền", REFUND_TO_ACCOUNT);
        }

        @Test
        @DisplayName("UTC-ORD-130: Lý do 255 ký tự -> lý do hủy cắt còn 255")
        void utcOrd130() {
            given(det("SHIPPING", ship("SELF", "FAILED")));
            when(orders.cancelFailedDelivery(anyInt(), any())).thenReturn(true);
            String reason = repeat('a', 255);
            service.cancelFailedDelivery(OWNER, 15, reason);
            verify(orders).cancelFailedDelivery(15, ("Giao không thành công: " + reason).substring(0, 255));
        }

        @Test
        @DisplayName("UTC-ORD-131: Đơn chưa báo giao không thành công")
        void utcOrd131() {
            given(det("SHIPPING", ship("SELF", "IN_TRANSIT")));
            api(409, "ORDER_STATE", "Chỉ hủy được đơn đã báo giao không thành công.",
                    () -> service.cancelFailedDelivery(OWNER, 15, "Khách từ chối nhận"));
        }

        @Test
        @DisplayName("UTC-ORD-132: Đơn vừa đổi trạng thái")
        void utcOrd132() {
            given(det("SHIPPING", ship("SELF", "FAILED")));
            api(409, "ORDER_STATE", "Trạng thái đơn vừa thay đổi, vui lòng tải lại trang.",
                    () -> service.cancelFailedDelivery(OWNER, 15, "Khách từ chối nhận"));
        }

        @Test
        @DisplayName("UTC-ORD-133: Thiếu lý do")
        void utcOrd133() {
            api(400, "REASON", "Vui lòng chọn hoặc nhập lý do.", () -> service.cancelFailedDelivery(OWNER, 15, null));
        }
    }

    // ------------------------------------------------------------------
    // GhnStatusService.apply
    // ------------------------------------------------------------------

    @Nested
    @DisplayName("GhnStatusService.apply")
    class GhnStatus {
        OrderRepository orders;
        NotificationPublisher notices;
        GhnStatusService svc;

        @BeforeEach
        void setUp() {
            orders = mock(OrderRepository.class);
            notices = mock(NotificationPublisher.class);
            svc = new GhnStatusService(orders, notices);
            when(orders.isCustomerAccount(20)).thenReturn(true);
        }

        void tracked(String shipmentStatus, String lastEvent, LocalDateTime updatedAt) {
            when(orders.findByTrackingForUpdate("GHN", "GHN123")).thenReturn(Optional.of(
                    new Tracked(15, 20, "ORD-15", "SHIPPING", shipmentStatus, lastEvent, updatedAt)));
        }

        void toCustomer(String title, String message) {
            verify(notices).toUser(20, ORDER_STATUS, title, message, ENTITY_ORDER, 15);
        }

        void toStore(String title, String message) {
            verify(notices).toRole("OWNER", ORDER_STATUS, title, message, ENTITY_ORDER, 15);
            verify(notices).toRole("FAMILY_MEMBER", ORDER_STATUS, title, message, ENTITY_ORDER, 15);
        }

        void toStoreTitle(String title) {
            verify(notices).toRole(eq("OWNER"), eq(ORDER_STATUS), eq(title), any(), eq(ENTITY_ORDER), eq(15));
            verify(notices).toRole(eq("FAMILY_MEMBER"), eq(ORDER_STATUS), eq(title), any(), eq(ENTITY_ORDER), eq(15));
        }

        void toCustomerTitle(String title) {
            verify(notices).toUser(eq(20), eq(ORDER_STATUS), eq(title), any(), eq(ENTITY_ORDER), eq(15));
        }

        @Test
        @DisplayName("UTC-ORD-134: GHN đã lấy hàng -> Đang giao")
        void utcOrd134() {
            tracked("AWAITING_PICKUP", null, null);
            assertEquals(GhnStatusService.Result.APPLIED, svc.apply("GHN123", "picked", "2026-12-10T03:00:00Z", null));
            verify(orders).applyShipmentEvent(15, "IN_TRANSIT", "GHN123|picked|2026-12-10T03:00:00Z",
                    LocalDateTime.of(2026, 12, 10, 3, 0), true, false);
            verify(orders).markShippingByCarrier(15);
            toCustomer("Đơn hàng đang được giao", "GHN đã lấy hàng đơn ORD-15 và đang giao đến bạn.");
            toStoreTitle("GHN đã lấy hàng");
        }

        @Test
        @DisplayName("UTC-ORD-135: GHN giao thành công")
        void utcOrd135() {
            tracked("IN_TRANSIT", null, null);
            when(orders.markDeliveredByCarrier(15)).thenReturn(true);
            assertEquals(GhnStatusService.Result.APPLIED,
                    svc.apply("GHN123", "delivered", "2026-12-11T08:00:00Z", null));
            verify(orders).applyShipmentEvent(15, "DELIVERED", "GHN123|delivered|2026-12-11T08:00:00Z",
                    LocalDateTime.of(2026, 12, 11, 8, 0), false, true);
            toCustomer("Đơn hàng đã giao", "Đơn ORD-15 đã được GHN giao thành công.");
            toStoreTitle("GHN đã giao đơn");
        }

        @Test
        @DisplayName("UTC-ORD-136: Đơn không còn đang giao -> không báo khách, vẫn báo cửa hàng")
        void utcOrd136() {
            tracked("IN_TRANSIT", null, null);
            assertEquals(GhnStatusService.Result.APPLIED,
                    svc.apply("GHN123", "delivered", "2026-12-11T08:00:00Z", null));
            verify(notices, never()).toUser(anyInt(), any(), any(), any(), any(), any());
            toStoreTitle("GHN đã giao đơn");
        }

        @Test
        @DisplayName("UTC-ORD-137: GHN giao không thành công")
        void utcOrd137() {
            tracked("IN_TRANSIT", null, null);
            assertEquals(GhnStatusService.Result.APPLIED,
                    svc.apply("GHN123", "delivery_fail", "2026-12-11T08:00:00Z", null));
            verify(orders).applyShipmentEvent(eq(15), eq("FAILED"), any(), any(), eq(false), eq(false));
            toCustomer("Giao hàng không thành công",
                    "GHN chưa giao được đơn ORD-15. Cửa hàng sẽ liên hệ với bạn để sắp xếp lại việc giao hàng.");
            toStore("GHN giao không thành công",
                    "Đơn ORD-15 giao không thành công (delivery_fail). Vui lòng kiểm tra trên GHN.");
        }

        @Test
        @DisplayName("UTC-ORD-138: Đơn đang hoàn về")
        void utcOrd138() {
            tracked("FAILED", null, null);
            assertEquals(GhnStatusService.Result.APPLIED, svc.apply("GHN123", "return", "2026-12-12T01:00:00Z", null));
            verify(orders).applyShipmentEvent(eq(15), eq("RETURNING"), any(), any(), eq(false), eq(false));
            toCustomerTitle("Đơn hàng đang được hoàn về");
            toStoreTitle("Đơn đang hoàn về");
        }

        @Test
        @DisplayName("UTC-ORD-139: Đơn đã hoàn về")
        void utcOrd139() {
            tracked("RETURNING", null, null);
            assertEquals(GhnStatusService.Result.APPLIED,
                    svc.apply("GHN123", "returned", "2026-12-13T01:00:00Z", null));
            verify(orders).applyShipmentEvent(eq(15), eq("RETURNED"), any(), any(), eq(false), eq(false));
            toCustomerTitle("Đơn hàng đã hoàn về cửa hàng");
            toStoreTitle("Đơn đã hoàn về");
        }

        @Test
        @DisplayName("UTC-ORD-140: Vận đơn bị hủy có lý do")
        void utcOrd140() {
            tracked("AWAITING_PICKUP", null, null);
            when(orders.markCancelledByCarrier(15, "Vận đơn GHN bị hủy: Shop hủy")).thenReturn(true);
            assertEquals(GhnStatusService.Result.APPLIED,
                    svc.apply("GHN123", "cancel", "2026-12-10T05:00:00Z", " Shop hủy "));
            verify(orders).markCancelledByCarrier(15, "Vận đơn GHN bị hủy: Shop hủy");
            toCustomer("Đơn hàng đã bị hủy", "Đơn ORD-15 đã bị hủy. Vận đơn GHN bị hủy: Shop hủy.");
            toStoreTitle("Vận đơn GHN đã bị hủy");
        }

        @Test
        @DisplayName("UTC-ORD-141: Vận đơn bị hủy không có lý do")
        void utcOrd141() {
            tracked("AWAITING_PICKUP", null, null);
            svc.apply("GHN123", "cancel", "2026-12-10T05:00:00Z", null);
            verify(orders).markCancelledByCarrier(15, "Vận đơn GHN bị hủy");
        }

        @Test
        @DisplayName("UTC-ORD-142: Trạng thái GHN được chuẩn hóa chữ thường, bỏ khoảng trắng")
        void utcOrd142() {
            tracked("AWAITING_PICKUP", null, null);
            assertEquals(GhnStatusService.Result.APPLIED,
                    svc.apply("GHN123", " DELIVERING ", "2026-12-10T05:00:00Z", null));
            verify(orders).applyShipmentEvent(15, "IN_TRANSIT", "GHN123|delivering|2026-12-10T05:00:00Z",
                    LocalDateTime.of(2026, 12, 10, 5, 0), true, false);
        }

        @Test
        @DisplayName("UTC-ORD-143: Cùng nhóm trạng thái -> ghi sự kiện, không báo lại")
        void utcOrd143() {
            tracked("IN_TRANSIT", "GHN123|picked|2026-12-10T03:00:00Z", LocalDateTime.of(2026, 12, 10, 3, 0));
            assertEquals(GhnStatusService.Result.APPLIED,
                    svc.apply("GHN123", "transporting", "2026-12-10T06:00:00Z", null));
            verify(orders).applyShipmentEvent(eq(15), eq("IN_TRANSIT"), any(), any(), eq(true), eq(false));
            verify(orders, never()).markShippingByCarrier(anyInt());
            verifyNoInteractions(notices);
        }

        @Test
        @DisplayName("UTC-ORD-144: Trạng thái GHN không xử lý")
        void utcOrd144() {
            assertEquals(GhnStatusService.Result.IGNORED_STATUS, svc.apply("GHN123", "weight_change", null, null));
            verify(orders, never()).findByTrackingForUpdate(any(), any());
        }

        @Test
        @DisplayName("UTC-ORD-145: Trạng thái null")
        void utcOrd145() {
            assertEquals(GhnStatusService.Result.IGNORED_STATUS, svc.apply("GHN123", null, null, null));
        }

        @Test
        @DisplayName("UTC-ORD-146: Vận đơn không có trong hệ thống")
        void utcOrd146() {
            assertEquals(GhnStatusService.Result.UNKNOWN_ORDER, svc.apply("GHN999", "picked", null, null));
            verify(orders, never()).applyShipmentEvent(anyInt(), any(), any(), any(), anyBoolean(), anyBoolean());
        }

        @Test
        @DisplayName("UTC-ORD-147: Sự kiện gửi lại")
        void utcOrd147() {
            tracked("IN_TRANSIT", "GHN123|picked|2026-12-10T03:00:00Z", LocalDateTime.of(2026, 12, 10, 3, 0));
            assertEquals(GhnStatusService.Result.DUPLICATE,
                    svc.apply("GHN123", "picked", "2026-12-10T03:00:00Z", null));
            verify(orders, never()).applyShipmentEvent(anyInt(), any(), any(), any(), anyBoolean(), anyBoolean());
        }

        @Test
        @DisplayName("UTC-ORD-148: Sự kiện cũ hơn sự kiện đã ghi")
        void utcOrd148() {
            tracked("IN_TRANSIT", "GHN123|transporting|2026-12-10T06:00:00Z", LocalDateTime.of(2026, 12, 10, 6, 0));
            assertEquals(GhnStatusService.Result.STALE, svc.apply("GHN123", "picked", "2026-12-10T05:59:59Z", null));
            verify(orders, never()).applyShipmentEvent(anyInt(), any(), any(), any(), anyBoolean(), anyBoolean());
        }

        @Test
        @DisplayName("UTC-ORD-149: Thời điểm không đọc được -> dùng giờ hiện tại (UTC)")
        void utcOrd149() {
            tracked("AWAITING_PICKUP", null, null);
            LocalDateTime before = LocalDateTime.now(ZoneOffset.UTC).minusSeconds(1);
            assertEquals(GhnStatusService.Result.APPLIED, svc.apply("GHN123", "picked", "abc", null));
            LocalDateTime after = LocalDateTime.now(ZoneOffset.UTC).plusSeconds(1);
            ArgumentCaptor<LocalDateTime> at = ArgumentCaptor.forClass(LocalDateTime.class);
            verify(orders).applyShipmentEvent(eq(15), eq("IN_TRANSIT"), eq("GHN123|picked|abc"), at.capture(),
                    eq(true), eq(false));
            assertTrue(!at.getValue().isBefore(before) && !at.getValue().isAfter(after));
        }

        @Test
        @DisplayName("UTC-ORD-150: Đơn Facebook -> không báo khách, vẫn báo cửa hàng")
        void utcOrd150() {
            tracked("AWAITING_PICKUP", null, null);
            when(orders.isCustomerAccount(20)).thenReturn(false);
            assertEquals(GhnStatusService.Result.APPLIED, svc.apply("GHN123", "picked", "2026-12-10T03:00:00Z", null));
            verify(notices, never()).toUser(anyInt(), any(), any(), any(), any(), any());
            toStoreTitle("GHN đã lấy hàng");
        }
    }

    // ------------------------------------------------------------------
    // GhnWebhookController.receive
    // ------------------------------------------------------------------

    @Nested
    @DisplayName("GhnWebhookController.receive")
    class Webhook {
        final ObjectMapper json = new ObjectMapper();
        GhnStatusService statuses;
        GhnWebhookController controller;

        @BeforeEach
        void setUp() {
            statuses = mock(GhnStatusService.class);
            controller = new GhnWebhookController(statuses, "s3cret");
        }

        JsonNode body(String text) throws IOException {
            return json.readTree(text);
        }

        JsonNode valid() throws IOException {
            return body("{\"OrderCode\":\"GHN123\",\"Status\":\"delivered\",\"Time\":\"2026-12-11T08:00:00Z\",\"Reason\":null}");
        }

        @Test
        @DisplayName("UTC-ORD-151: Webhook hợp lệ")
        void utcOrd151() throws IOException {
            when(statuses.apply("GHN123", "delivered", "2026-12-11T08:00:00Z", null))
                    .thenReturn(GhnStatusService.Result.APPLIED);
            ResponseEntity<Object> r = OrderControllerAccess.receive(controller, "s3cret", valid());
            verify(statuses).apply("GHN123", "delivered", "2026-12-11T08:00:00Z", null);
            assertEquals(200, r.getStatusCode().value());
            assertEquals(Map.of("code", 200, "result", "APPLIED"), r.getBody());
        }

        @Test
        @DisplayName("UTC-ORD-152: Sai chuỗi bí mật")
        void utcOrd152() throws IOException {
            assertEquals(404, OrderControllerAccess.receive(controller, "wrong", valid()).getStatusCode().value());
            verifyNoInteractions(statuses);
        }

        @Test
        @DisplayName("UTC-ORD-153: Chưa cấu hình chuỗi bí mật -> webhook tắt")
        void utcOrd153() throws IOException {
            GhnWebhookController off = new GhnWebhookController(statuses, "");
            assertEquals(404, OrderControllerAccess.receive(off, "", valid()).getStatusCode().value());
            verifyNoInteractions(statuses);
        }

        @Test
        @DisplayName("UTC-ORD-154: Thiếu body")
        void utcOrd154() {
            ResponseEntity<Object> r = OrderControllerAccess.receive(controller, "s3cret", null);
            assertEquals(400, r.getStatusCode().value());
            assertEquals(Map.of("message", "Thiếu dữ liệu"), r.getBody());
        }

        @Test
        @DisplayName("UTC-ORD-155: Loại webhook không có Status -> bỏ qua")
        void utcOrd155() throws IOException {
            ResponseEntity<Object> r = OrderControllerAccess.receive(controller, "s3cret",
                    body("{\"OrderCode\":\"GHN123\",\"Type\":\"update_weight\"}"));
            assertEquals(200, r.getStatusCode().value());
            assertEquals(Map.of("code", 200, "result", "IGNORED"), r.getBody());
            verifyNoInteractions(statuses);
        }
    }

    // ------------------------------------------------------------------
    // GhnTrackingScheduler.poll
    // ------------------------------------------------------------------

    @Nested
    @DisplayName("GhnTrackingScheduler.poll")
    class Poll {
        GhnClient client;
        GhnStatusService statuses;
        OrderRepository orders;
        final Tracking t1 = new Tracking("picked", "2026-12-10T03:00:00Z", null);
        final Tracking t2 = new Tracking("delivered", "2026-12-11T08:00:00Z", null);

        @BeforeEach
        void setUp() {
            client = mock(GhnClient.class);
            statuses = mock(GhnStatusService.class);
            orders = mock(OrderRepository.class);
            when(client.isConfigured()).thenReturn(true);
            when(orders.activeTrackingNumbers("GHN")).thenReturn(List.of("GHN1", "GHN2"));
            when(client.detail("GHN1")).thenReturn(t1);
            when(client.detail("GHN2")).thenReturn(t2);
            when(statuses.apply("GHN1", "picked", "2026-12-10T03:00:00Z", null))
                    .thenReturn(GhnStatusService.Result.APPLIED);
            when(statuses.apply("GHN2", "delivered", "2026-12-11T08:00:00Z", null))
                    .thenReturn(GhnStatusService.Result.DUPLICATE);
        }

        GhnTrackingScheduler scheduler(boolean enabled) {
            return new GhnTrackingScheduler(client, statuses, orders, enabled);
        }

        @Test
        @DisplayName("UTC-ORD-156: Hỏi trạng thái từng vận đơn đang giao")
        void utcOrd156() {
            scheduler(true).poll();
            verify(client).detail("GHN1");
            verify(client).detail("GHN2");
            verify(statuses).apply("GHN1", "picked", "2026-12-10T03:00:00Z", null);
            verify(statuses).apply("GHN2", "delivered", "2026-12-11T08:00:00Z", null);
        }

        @Test
        @DisplayName("UTC-ORD-157: Một vận đơn lỗi vẫn xử lý vận đơn còn lại")
        void utcOrd157() {
            when(client.detail("GHN1")).thenThrow(new ApiException(502, "GHN_UNREACHABLE", "Không kết nối được GHN."));
            assertDoesNotThrow(() -> scheduler(true).poll());
            verify(statuses, never()).apply(eq("GHN1"), any(), any(), any());
            verify(statuses).apply("GHN2", "delivered", "2026-12-11T08:00:00Z", null);
        }

        @Test
        @DisplayName("UTC-ORD-158: Tắt hỏi định kỳ")
        void utcOrd158() {
            scheduler(false).poll();
            verify(orders, never()).activeTrackingNumbers(any());
            verify(client, never()).detail(any());
        }

        @Test
        @DisplayName("UTC-ORD-159: Chưa cấu hình GHN")
        void utcOrd159() {
            when(client.isConfigured()).thenReturn(false);
            scheduler(true).poll();
            verify(client, never()).detail(any());
        }

        @Test
        @DisplayName("UTC-ORD-160: Tối đa 100 vận đơn mỗi lần")
        void utcOrd160() {
            when(orders.activeTrackingNumbers("GHN"))
                    .thenReturn(IntStream.rangeClosed(1, 150).mapToObj(i -> "C" + i).toList());
            when(client.detail(any())).thenReturn(t1);
            scheduler(true).poll();
            verify(client, times(100)).detail(any());
        }
    }

    // ------------------------------------------------------------------
    // Việc nền: hết hạn thanh toán / tự hoàn tất / OrderScheduler
    // ------------------------------------------------------------------

    @Nested
    @DisplayName("OrderService.expireUnpaidOrders / autoCompleteDelivered, OrderScheduler")
    class Background extends ServiceBase {

        @Test
        @DisplayName("UTC-ORD-161: Hết hạn 2 đơn chờ thanh toán")
        void utcOrd161() {
            when(orders.expiredUnpaid()).thenReturn(List.of(new Due(31, 20, "ORD-31"), new Due(32, 21, "ORD-32")));
            assertEquals(2, service.expireUnpaidOrders());
            verify(orders).transition(31, "AWAITING_PAYMENT", "EXPIRED", null, "Hết hạn thanh toán", null);
            verify(orders).transition(32, "AWAITING_PAYMENT", "EXPIRED", null, "Hết hạn thanh toán", null);
            verify(notices).toUser(20, ORDER_STATUS, "Đơn hàng đã hết hạn",
                    "Đơn ORD-31 đã quá 10 phút chưa thanh toán nên đã bị hủy.", ENTITY_ORDER, 31);
            verify(notices).toUser(21, ORDER_STATUS, "Đơn hàng đã hết hạn",
                    "Đơn ORD-32 đã quá 10 phút chưa thanh toán nên đã bị hủy.", ENTITY_ORDER, 32);
        }

        @Test
        @DisplayName("UTC-ORD-162: Khách vừa thanh toán đơn 32 -> chỉ hết hạn 1 đơn")
        void utcOrd162() {
            when(orders.expiredUnpaid()).thenReturn(List.of(new Due(31, 20, "ORD-31"), new Due(32, 21, "ORD-32")));
            when(orders.transition(eq(32), any(), any(), any(), any(), any())).thenReturn(false);
            assertEquals(1, service.expireUnpaidOrders());
            verify(notices, never()).toUser(eq(21), any(), any(), any(), any(), any());
        }

        @Test
        @DisplayName("UTC-ORD-163: Không có đơn quá hạn")
        void utcOrd163() {
            when(orders.expiredUnpaid()).thenReturn(List.of());
            assertEquals(0, service.expireUnpaidOrders());
            verify(orders, never()).transition(anyInt(), any(), any(), any(), any(), any());
        }

        @Test
        @DisplayName("UTC-ORD-164: Tự hoàn tất đơn đã giao quá 3 ngày")
        void utcOrd164() {
            when(orders.deliveredLongAgo(3)).thenReturn(List.of(new Due(41, 20, "ORD-41")));
            assertEquals(1, service.autoCompleteDelivered());
            verify(orders).transition(41, "DELIVERED", "COMPLETED", null, null, null);
            verify(notices).toUser(20, ORDER_STATUS, "Đơn hàng hoàn tất",
                    "Đơn ORD-41 đã tự động hoàn tất sau 3 ngày kể từ khi giao.", ENTITY_ORDER, 41);
            String store = "Đơn ORD-41 đã tự hoàn tất vì khách chưa xác nhận sau 3 ngày kể từ khi giao.";
            verify(notices).toRole("OWNER", ORDER_STATUS, "Đơn hàng tự động hoàn tất", store, ENTITY_ORDER, 41);
            verify(notices).toRole("FAMILY_MEMBER", ORDER_STATUS, "Đơn hàng tự động hoàn tất", store, ENTITY_ORDER, 41);
        }

        @Test
        @DisplayName("UTC-ORD-165: Khách vừa bấm đã nhận -> không hoàn tất lại")
        void utcOrd165() {
            when(orders.deliveredLongAgo(3)).thenReturn(List.of(new Due(41, 20, "ORD-41")));
            when(orders.transition(anyInt(), any(), any(), any(), any(), any())).thenReturn(false);
            assertEquals(0, service.autoCompleteDelivered());
            verifyNoInteractions(notices);
        }

        @Test
        @DisplayName("UTC-ORD-166: Lỗi khi hết hạn đơn chỉ ghi log")
        void utcOrd166() {
            OrderService svc = mock(OrderService.class);
            when(svc.expireUnpaidOrders()).thenThrow(new RuntimeException("db down"));
            assertDoesNotThrow(() -> new OrderScheduler(svc).expireUnpaid());
        }

        @Test
        @DisplayName("UTC-ORD-167: Lỗi khi tự hoàn tất chỉ ghi log")
        void utcOrd167() {
            OrderService svc = mock(OrderService.class);
            when(svc.autoCompleteDelivered()).thenThrow(new RuntimeException("db down"));
            assertDoesNotThrow(() -> new OrderScheduler(svc).run());
        }
    }

    // ------------------------------------------------------------------
    // Hoàn tiền và thanh toán online
    // ------------------------------------------------------------------

    @Nested
    @DisplayName("OrderService.saveRefundAccount / markRefunded / confirmOnlinePaid / onOnlinePaymentPaid")
    class Payments extends ServiceBase {
        final BankAccount input = new BankAccount("970436", "VCB", "0123456789", "Nguyen Van A");

        Detail refundPending(BankAccount refund) {
            return given(det(15, "CANCELLED", "ONLINE", "REFUND_PENDING", 250_000, null, refund));
        }

        @Test
        @DisplayName("UTC-ORD-168: Khách nhập tài khoản nhận hoàn tiền")
        void utcOrd168() {
            refundPending(null);
            when(orders.saveRefundAccount(anyInt(), any())).thenReturn(true);
            service.saveRefundAccount(CUSTOMER, 15, input);
            verify(orders, atLeastOnce()).find(15, false);
            verify(orders).saveRefundAccount(15, new BankAccount("970436", "VCB", "0123456789", "NGUYEN VAN A"));
            toOwnerOnly("Khách đã gửi tài khoản nhận hoàn tiền",
                    "Đơn ORD-15: quét mã VietQR trong chi tiết đơn để hoàn tiền cho khách.");
        }

        @Test
        @DisplayName("UTC-ORD-169: Owner nhập giúp tài khoản hoàn tiền")
        void utcOrd169() {
            refundPending(null);
            when(orders.saveRefundAccount(anyInt(), any())).thenReturn(true);
            service.saveRefundAccount(OWNER, 15, input);
            verify(orders, atLeastOnce()).find(15, true);
            toCustomer("Đã ghi nhận tài khoản nhận hoàn tiền",
                    "Cửa hàng sẽ hoàn tiền đơn ORD-15 vào tài khoản 0123456789.");
        }

        @Test
        @DisplayName("UTC-ORD-170: Người nhà không nhập tài khoản hoàn")
        void utcOrd170() {
            api(403, "ROLE", "Chỉ khách hàng hoặc Owner nhập tài khoản nhận tiền hoàn.",
                    () -> service.saveRefundAccount(FAMILY, 15, input));
        }

        @Test
        @DisplayName("UTC-ORD-171: Khách nhập tài khoản cho đơn người khác")
        void utcOrd171() {
            refundPending(null);
            api(404, "ORDER_NOT_FOUND", NOT_FOUND, () -> service.saveRefundAccount(OTHER_CUSTOMER, 15, input));
        }

        @Test
        @DisplayName("UTC-ORD-172: Đơn không chờ hoàn tiền")
        void utcOrd172() {
            given(det(15, "PENDING_CONFIRMATION", "ONLINE", "PAID", 250_000, null, null));
            api(409, "REFUND_STATE", "Đơn này không ở trạng thái chờ hoàn tiền.",
                    () -> service.saveRefundAccount(CUSTOMER, 15, input));
        }

        @Test
        @DisplayName("UTC-ORD-173: Đơn chưa có giao dịch thanh toán")
        void utcOrd173() {
            refundPending(null);
            api(409, "REFUND_UNAVAILABLE",
                    "Đơn chưa có giao dịch thanh toán thành công nên chưa lưu được tài khoản hoàn tiền.",
                    () -> service.saveRefundAccount(CUSTOMER, 15, input));
        }

        @Test
        @DisplayName("UTC-ORD-174: Mã BIN là chữ")
        void utcOrd174() {
            refundPending(null);
            api(400, "REFUND_ACCOUNT", "Ngân hàng nhận tiền hoàn không hợp lệ.",
                    () -> service.saveRefundAccount(CUSTOMER, 15,
                            new BankAccount("VCB", "VCB", "0123456789", "NGUYEN VAN A")));
        }

        @Test
        @DisplayName("UTC-ORD-175: Owner xác nhận đã hoàn tiền")
        void utcOrd175() {
            Detail d = refundPending(PAYER);
            when(orders.markRefunded(15)).thenReturn(1);
            assertSame(d, service.markRefunded(OWNER, 15));
            verify(orders).markRefunded(15);
            toCustomer("Đã hoàn tiền", "Cửa hàng đã hoàn 250.000 ₫ cho đơn ORD-15.");
        }

        @Test
        @DisplayName("UTC-ORD-176: Người nhà không xác nhận hoàn tiền")
        void utcOrd176() {
            api(403, "ROLE", "Chỉ Owner được xác nhận đã hoàn tiền.", () -> service.markRefunded(FAMILY, 15));
        }

        @Test
        @DisplayName("UTC-ORD-177: Chưa có tài khoản nhận hoàn")
        void utcOrd177() {
            refundPending(null);
            api(409, "REFUND_ACCOUNT_REQUIRED", REFUND_REQUIRED_MSG, () -> service.markRefunded(OWNER, 15));
        }

        @Test
        @DisplayName("UTC-ORD-178: Tài khoản nhận hoàn là ví trung gian")
        void utcOrd178() {
            refundPending(new BankAccount("970436", null, "0123456789", "CTY M_SERVICE"));
            api(409, "REFUND_ACCOUNT_REQUIRED", REFUND_REQUIRED_MSG, () -> service.markRefunded(OWNER, 15));
        }

        @Test
        @DisplayName("UTC-ORD-179: Đơn đã hoàn tiền rồi")
        void utcOrd179() {
            refundPending(PAYER);
            api(409, "REFUND_STATE", "Đơn này không ở trạng thái chờ hoàn tiền.", () -> service.markRefunded(OWNER, 15));
        }

        @Test
        @DisplayName("UTC-ORD-180: Không có đơn")
        void utcOrd180() {
            api(404, "ORDER_NOT_FOUND", NOT_FOUND, () -> service.markRefunded(OWNER, 999));
        }

        @Test
        @DisplayName("UTC-ORD-181: Owner xác nhận đã thu tiền đơn chờ thanh toán")
        void utcOrd181() {
            given(det(15, "AWAITING_PAYMENT", "ONLINE", "UNPAID", 250_000, null, null));
            when(orders.findPayableForUpdate(15)).thenReturn(
                    Optional.of(new Payable(15, 20, "ORD-15", "Online", "AWAITING_PAYMENT", "UNPAID")));
            service.confirmOnlinePaid(OWNER, 15);
            verify(orders).recordManualPayment(15);
            verify(orders).markOnlinePaid(15);
            toCustomer("Thanh toán thành công", "Đơn ORD-15 đã được thanh toán và đang chờ cửa hàng xác nhận.");
            toStore("Có đơn hàng online mới", "Đơn ORD-15 đang chờ xác nhận.");
        }

        @Test
        @DisplayName("UTC-ORD-182: Đơn đã thanh toán rồi")
        void utcOrd182() {
            Detail d = given(det(15, "PENDING_CONFIRMATION", "ONLINE", "PAID", 250_000, null, null));
            assertSame(d, service.confirmOnlinePaid(OWNER, 15));
            verify(orders, never()).recordManualPayment(anyInt());
        }

        @Test
        @DisplayName("UTC-ORD-183: Đơn COD")
        void utcOrd183() {
            given(det("PENDING_CONFIRMATION"));
            api(409, "PAYMENT_METHOD", "Chỉ áp dụng cho đơn thanh toán chuyển khoản / online.",
                    () -> service.confirmOnlinePaid(OWNER, 15));
        }

        @Test
        @DisplayName("UTC-ORD-184: Đơn đã đóng")
        void utcOrd184() {
            given(det(15, "CANCELLED", "ONLINE", "UNPAID", 250_000, null, null));
            api(409, "ORDER_STATE", "Đơn hàng đã đóng, không thể xác nhận thanh toán.",
                    () -> service.confirmOnlinePaid(OWNER, 15));
        }

        @Test
        @DisplayName("UTC-ORD-185: Người nhà không xác nhận thu tiền")
        void utcOrd185() {
            api(403, "ROLE", "Chỉ Owner được xác nhận đã thu tiền.", () -> service.confirmOnlinePaid(FAMILY, 15));
        }

        @Test
        @DisplayName("UTC-ORD-186: Khách trả tiền cho đơn đã hết hạn -> báo Owner hoàn tiền")
        void utcOrd186() {
            when(orders.findPayableForUpdate(15)).thenReturn(
                    Optional.of(new Payable(15, 20, "ORD-15", "Online", "EXPIRED", "UNPAID")));
            service.onOnlinePaymentPaid(15);
            verify(orders).markOnlinePaid(15);
            toCustomer("Đã nhận thanh toán cho đơn đã đóng",
                    "Cửa hàng đã nhận tiền cho đơn ORD-15 nhưng đơn đã đóng trước đó. Cửa hàng sẽ liên hệ để hoàn tiền cho bạn.");
            toOwnerOnly("Cần hoàn tiền cho khách",
                    "Đơn ORD-15 đã hết hạn thanh toán nhưng khách vừa thanh toán online. Vui lòng hoàn tiền cho khách.");
        }

        @Test
        @DisplayName("UTC-ORD-187: Gọi lặp cho đơn đã PAID")
        void utcOrd187() {
            when(orders.findPayableForUpdate(15)).thenReturn(
                    Optional.of(new Payable(15, 20, "ORD-15", "Online", "PENDING_CONFIRMATION", "PAID")));
            service.onOnlinePaymentPaid(15);
            verify(orders, never()).markOnlinePaid(anyInt());
            verifyNoInteractions(notices);
        }

        @Test
        @DisplayName("UTC-ORD-188: Đơn tại cửa hàng chuyển khoản -> giao cho module bán hàng")
        void utcOrd188() {
            when(orders.findPayableForUpdate(16)).thenReturn(
                    Optional.of(new Payable(16, 20, "POS-16", "In-Store", "AWAITING_PAYMENT", "UNPAID")));
            service.onOnlinePaymentPaid(16);
            verify(inStore).onTransferPaid(16);
            verify(orders, never()).markOnlinePaid(anyInt());
        }
    }

    // ------------------------------------------------------------------
    // OrderRepository: lọc nguồn đơn (chạy SQL thật trên H2, schema v4)
    // ------------------------------------------------------------------

    /**
     * Đơn gắn tài khoản CUSTOMER là đơn web, đơn gắn tài khoản cửa hàng (Social POS tạo hộ khách Facebook) là
     * đơn Facebook. Dùng chung it-v4-schema.sql với test tích hợp để không lệch khi bảng thay đổi.
     */
    @Nested
    @DisplayName("OrderRepository.search / countByStatus - lọc nguồn đơn")
    class SourceFilter {
        OrderRepository orders;

        @BeforeEach
        void setUp() {
            var dataSource = new DriverManagerDataSource("jdbc:h2:mem:source_" + UUID.randomUUID()
                    + ";MODE=MySQL;DB_CLOSE_DELAY=-1;DATABASE_TO_LOWER=TRUE", "sa", "");
            new ResourceDatabasePopulator(new ClassPathResource("it-v4-schema.sql")).execute(dataSource);
            JdbcTemplate db = new JdbcTemplate(dataSource);
            db.update("""
                    INSERT INTO `user` (user_id, role, full_name, email, password_hash)
                    VALUES (10, 'CUSTOMER', 'Khach', 'khach@thors.vn', 'x'),
                           (20, 'OWNER', 'Chu shop', 'owner@thors.vn', 'x'),
                           (30, 'FAMILY_MEMBER', 'Nguoi nha', 'family@thors.vn', 'x')""");
            // 2 đơn web của khách, 2 đơn Facebook do cửa hàng tạo, 1 đơn tại quầy không thuộc danh sách online
            db.update("""
                    INSERT INTO orders (order_id, order_number, order_type, user_id, order_status, payment_method,
                      payment_status, items_amount, total_amount)
                    VALUES (1, 'ORD-W1', 'Online', 10, 'PENDING_CONFIRMATION', 'COD', 'UNPAID', 100, 100),
                           (2, 'ORD-W2', 'Online', 10, 'COMPLETED', 'COD', 'PAID', 100, 100),
                           (3, 'ORD-FB1', 'Online', 20, 'PENDING_CONFIRMATION', 'COD', 'UNPAID', 100, 100),
                           (4, 'ORD-FB2', 'Online', 30, 'SHIPPING', 'COD', 'UNPAID', 100, 100),
                           (5, 'ORD-S1', 'In-Store', 30, 'COMPLETED', 'CASH', 'PAID', 100, 100)""");
            orders = new OrderRepository(db);
        }

        Slice search(List<String> statuses, String source) {
            return orders.search(null, "Online", statuses, null, null, null, null, source, 0, 20);
        }

        Set<String> numbers(Slice slice) {
            return slice.items().stream().map(ListItem::orderNumber).collect(Collectors.toSet());
        }

        @Test
        @DisplayName("UTC-ORD-189: Không lọc nguồn: trả về mọi đơn online, không tính đơn tại quầy")
        void utcOrd189() {
            Slice all = search(null, null);
            assertEquals(4, all.total());
            assertEquals(Set.of("ORD-W1", "ORD-W2", "ORD-FB1", "ORD-FB2"), numbers(all));
        }

        @Test
        @DisplayName("UTC-ORD-190: Nguồn WEB: chỉ đơn do tài khoản khách đặt")
        void utcOrd190() {
            Slice web = search(null, "WEB");
            assertEquals(2, web.total());
            assertEquals(Set.of("ORD-W1", "ORD-W2"), numbers(web));
        }

        @Test
        @DisplayName("UTC-ORD-191: Nguồn FACEBOOK: chỉ đơn do tài khoản cửa hàng tạo")
        void utcOrd191() {
            Slice facebook = search(null, "FACEBOOK");
            assertEquals(2, facebook.total());
            assertEquals(Set.of("ORD-FB1", "ORD-FB2"), numbers(facebook));
        }

        @Test
        @DisplayName("UTC-ORD-192: Lọc nguồn kết hợp lọc trạng thái")
        void utcOrd192() {
            assertEquals(1, search(List.of("PENDING_CONFIRMATION"), "FACEBOOK").total());
        }

        @Test
        @DisplayName("UTC-ORD-193: Đếm đơn theo trạng thái có áp dụng lọc nguồn")
        void utcOrd193() {
            assertEquals(Map.of("PENDING_CONFIRMATION", 1L, "COMPLETED", 1L),
                    orders.countByStatus(null, "Online", "WEB"));
            assertEquals(Map.of("PENDING_CONFIRMATION", 1L, "SHIPPING", 1L),
                    orders.countByStatus(null, "Online", "FACEBOOK"));
            assertEquals(Map.of("PENDING_CONFIRMATION", 2L, "COMPLETED", 1L, "SHIPPING", 1L),
                    orders.countByStatus(null, "Online", null));
        }
    }
}
