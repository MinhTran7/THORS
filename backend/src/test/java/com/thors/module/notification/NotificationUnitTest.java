package com.thors.module.notification;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.thors.common.ApiException;
import com.thors.module.account.entity.Account;
import com.thors.module.notification.dto.NotificationViews.Item;
import com.thors.module.notification.dto.NotificationViews.Page;
import com.thors.module.notification.dto.NotificationViews.Preferences;
import com.thors.module.notification.dto.NotificationViews.UpdatePreferences;
import com.thors.module.notification.repository.NotificationJpaRepository;
import com.thors.module.notification.repository.NotificationRepository;
import com.thors.module.notification.repository.NotificationRepository.Slice;
import com.thors.module.notification.service.NotificationPublisher;
import com.thors.module.notification.service.NotificationService;
import com.thors.module.order.service.GhnShippingService;
import com.thors.module.order.repository.OrderRepository;
import com.thors.module.order.service.OrderMailService;
import com.thors.module.order.service.OrderService;
import com.thors.module.warehouse.repository.WarehouseStore;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.IntStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.mockito.invocation.Invocation;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Unit test cho chức năng "Thông báo", viết theo sheet "Notification" của Report-5.1_Unit Test
 * (UTC-NTF-001..051). Mỗi test mang đúng mã Test Case ID trong sheet.
 */
@DisplayName("Thông báo - Unit Test")
class NotificationUnitTest {
    private static final LocalDateTime AT = LocalDateTime.of(2026, 12, 12, 9, 0);
    private static final String ORDER_STATUS = "ORDER_STATUS";
    private static final String PROMOTION = "PROMOTION";

    private static Account account(int id, String role, String fullName) {
        return new Account(id, role, fullName, "$2a$10$hash", "user" + id + "@shop.com", null, null,
                "ACTIVE", AT, AT, null, 0, null);
    }

    private static Account account(int id) {
        return account(id, "CUSTOMER", "User " + id);
    }

    private static void api(int status, String code, String message, Executable call) {
        ApiException e = assertThrows(ApiException.class, call);
        assertEquals(status, e.status);
        assertEquals(code, e.code);
        assertEquals(message, e.getMessage());
    }

    private static Item item(int id, String title, boolean read) {
        return new Item(id, id, title, "Nội dung " + id, ORDER_STATUS, "ORDER", 15, read, null, AT);
    }

    private static List<Item> items(int n) {
        return IntStream.range(1, n + 1).mapToObj(i -> item(i, "Tiêu đề " + i, false)).toList();
    }

    /** Tham số thô của lần gọi cuối cùng tới phương thức tên name trên mock. */
    private static Object[] lastCall(Object mock, String name) {
        Invocation last = mockingDetails(mock).getInvocations().stream()
                .filter(i -> i.getMethod().getName().equals(name))
                .reduce((a, b) -> b)
                .orElseThrow(() -> new AssertionError("Không có lời gọi " + name));
        return last.getRawArguments();
    }

    private static long calls(Object mock, String name) {
        return mockingDetails(mock).getInvocations().stream()
                .filter(i -> i.getMethod().getName().equals(name))
                .count();
    }

    // ================================================================== OrderService.notifyOrderPlaced

    @Nested
    @DisplayName("OrderService.notifyOrderPlaced(int customerId, int orderId, String orderNumber, String orderStatus)")
    class NotifyOrderPlacedTests {
        private OrderRepository orders;
        private NotificationPublisher notifications;
        private OrderService service;

        @BeforeEach
        void setUp() {
            orders = mock(OrderRepository.class);
            notifications = mock(NotificationPublisher.class);
            service = new OrderService(orders, notifications, mock(GhnShippingService.class),
                    mock(WarehouseStore.class), mock(OrderMailService.class));
        }

        @Test
        @DisplayName("UTC-NTF-001: Đơn COD chờ xác nhận báo khách và báo OWNER, FAMILY_MEMBER")
        void ntf001() {
            when(orders.isCustomerAccount(20)).thenReturn(true);

            service.notifyOrderPlaced(20, 15, "ORD-15", "PENDING_CONFIRMATION");

            verify(notifications).toUser(20, ORDER_STATUS, "Đặt hàng thành công",
                    "Đơn ORD-15 đã được ghi nhận và đang chờ cửa hàng xác nhận.", "ORDER", 15);
            verify(notifications).toRole("OWNER", ORDER_STATUS, "Có đơn hàng online mới",
                    "Đơn ORD-15 đang chờ xác nhận.", "ORDER", 15);
            verify(notifications).toRole("FAMILY_MEMBER", ORDER_STATUS, "Có đơn hàng online mới",
                    "Đơn ORD-15 đang chờ xác nhận.", "ORDER", 15);
        }

        @Test
        @DisplayName("UTC-NTF-002: Đơn chờ thanh toán online chỉ báo khách, chưa báo cửa hàng")
        void ntf002() {
            when(orders.isCustomerAccount(20)).thenReturn(true);

            service.notifyOrderPlaced(20, 15, "ORD-15", "AWAITING_PAYMENT");

            verify(notifications).toUser(20, ORDER_STATUS, "Đặt hàng thành công",
                    "Đơn ORD-15 đã được tạo. Vui lòng thanh toán để cửa hàng xử lý đơn.", "ORDER", 15);
            verify(notifications, never()).toRole(any(), any(), any(), any(), any(), any());
        }

        @Test
        @DisplayName("UTC-NTF-003: Tài khoản không phải khách không nhận thông báo khách, cửa hàng vẫn được báo")
        void ntf003() {
            when(orders.isCustomerAccount(2)).thenReturn(false);

            service.notifyOrderPlaced(2, 15, "ORD-15", "PENDING_CONFIRMATION");

            verify(notifications, never()).toUser(anyInt(), any(), any(), any(), any(), any());
            verify(notifications).toRole(eq("OWNER"), eq(ORDER_STATUS), any(), any(), eq("ORDER"), eq(15));
            verify(notifications).toRole(eq("FAMILY_MEMBER"), eq(ORDER_STATUS), any(), any(), eq("ORDER"), eq(15));
        }
    }

    // ================================================================== OrderService.notifyFacebookOrderCreated

    @Nested
    @DisplayName("OrderService.notifyFacebookOrderCreated(Account creator, int orderId, String orderNumber)")
    class NotifyFacebookOrderCreatedTests {
        private OrderRepository orders;
        private NotificationPublisher notifications;
        private OrderService service;

        @BeforeEach
        void setUp() {
            orders = mock(OrderRepository.class);
            notifications = mock(NotificationPublisher.class);
            service = new OrderService(orders, notifications, mock(GhnShippingService.class),
                    mock(WarehouseStore.class), mock(OrderMailService.class));
        }

        @Test
        @DisplayName("UTC-NTF-004: Báo những người xử lý đơn còn lại, trừ người tạo đơn")
        void ntf004() {
            when(orders.storeUserIds()).thenReturn(List.of(2, 3, 4));

            service.notifyFacebookOrderCreated(account(2, "OWNER", "Chủ Shop"), 30, "FB-30");

            verify(notifications).toUsers(List.of(3, 4), ORDER_STATUS, "Có đơn hàng Facebook mới",
                    "Đơn FB-30 vừa được Chủ Shop tạo từ Facebook và đang chờ xác nhận.", "ORDER", 30);
        }

        @Test
        @DisplayName("UTC-NTF-005: Người tạo không có tên thì ghi 'người nhà', không còn ai để báo")
        void ntf005() {
            when(orders.storeUserIds()).thenReturn(List.of(3));

            service.notifyFacebookOrderCreated(account(3, "FAMILY_MEMBER", " "), 30, "FB-30");

            verify(notifications).toUsers(List.of(), ORDER_STATUS, "Có đơn hàng Facebook mới",
                    "Đơn FB-30 vừa được người nhà tạo từ Facebook và đang chờ xác nhận.", "ORDER", 30);
        }
    }

    // ================================================================== NotificationPublisher.toUser / toUsers

    @Nested
    @DisplayName("NotificationPublisher.toUser(...) / toUsers(Collection<Integer> userIds, String type, String title, String message, String entityType, Integer entityId)")
    class ToUsersTests {
        private NotificationRepository repository;
        private NotificationPublisher publisher;

        @BeforeEach
        void setUp() {
            repository = mock(NotificationRepository.class);
            publisher = new NotificationPublisher(repository);
        }

        @Test
        @DisplayName("UTC-NTF-006: Thông báo đơn hàng cho khách được lưu, không lọc người đã tắt")
        void ntf006() {
            when(repository.adminsAmong(List.of(20))).thenReturn(List.of());

            publisher.toUser(20, ORDER_STATUS, "Đơn hàng đã giao", "Đơn ORD-15 đã được giao thành công.", "ORDER", 15);

            verify(repository, never()).mutedAmong(any(), any());
            verify(repository).insertFor(List.of(20), ORDER_STATUS, "Đơn hàng đã giao",
                    "Đơn ORD-15 đã được giao thành công.", "ORDER", 15);
        }

        @Test
        @DisplayName("UTC-NTF-007: Thông báo bảo mật tài khoản không lọc Admin, không gắn thực thể")
        void ntf007() {
            publisher.toUser(5, "ACCOUNT_SECURITY", "Mật khẩu đã được đặt lại", "Mật khẩu của bạn vừa được đặt lại.");

            verify(repository, never()).adminsAmong(any());
            verify(repository).insertFor(List.of(5), "ACCOUNT_SECURITY", "Mật khẩu đã được đặt lại",
                    "Mật khẩu của bạn vừa được đặt lại.", null, null);
        }

        @Test
        @DisplayName("UTC-NTF-008: Bỏ Admin khỏi danh sách người nhận thông báo đơn hàng")
        void ntf008() {
            when(repository.adminsAmong(List.of(1, 3, 4))).thenReturn(List.of(1));

            publisher.toUsers(List.of(1, 3, 4), ORDER_STATUS, "Có đơn hàng Facebook mới", "m", "ORDER", 30);

            verify(repository).insertFor(Set.of(3, 4), ORDER_STATUS, "Có đơn hàng Facebook mới", "m", "ORDER", 30);
        }

        @Test
        @DisplayName("UTC-NTF-009: Chỉ còn Admin thì không lưu thông báo")
        void ntf009() {
            when(repository.adminsAmong(List.of(1))).thenReturn(List.of(1));

            publisher.toUsers(List.of(1), ORDER_STATUS, "t", "m", "ORDER", 30);

            verify(repository, never()).insertFor(any(), any(), any(), any(), any(), any());
        }

        @Test
        @DisplayName("UTC-NTF-010: Thông báo khuyến mãi bỏ người đã tắt")
        void ntf010() {
            when(repository.mutedAmong(PROMOTION, List.of(20, 21))).thenReturn(List.of(21));
            when(repository.adminsAmong(any())).thenReturn(List.of());

            publisher.toUsers(List.of(20, 21), PROMOTION, "Mã giảm giá mới", "m", "PROMOTION", 7);

            verify(repository).insertFor(Set.of(20), PROMOTION, "Mã giảm giá mới", "m", "PROMOTION", 7);
        }

        @Test
        @DisplayName("UTC-NTF-011: Mọi người nhận đều đã tắt khuyến mãi thì không lưu")
        void ntf011() {
            when(repository.mutedAmong(PROMOTION, List.of(20))).thenReturn(List.of(20));

            publisher.toUsers(List.of(20), PROMOTION, "Mã giảm giá mới", "m", "PROMOTION", 7);

            verify(repository, never()).insertFor(any(), any(), any(), any(), any(), any());
        }

        @Test
        @DisplayName("UTC-NTF-012: Danh sách người nhận null thì không gọi repository")
        void ntf012() {
            publisher.toUsers(null, ORDER_STATUS, "t", "m", null, null);

            verifyNoInteractions(repository);
        }

        @Test
        @DisplayName("UTC-NTF-013: Danh sách người nhận rỗng thì không gọi repository")
        void ntf013() {
            publisher.toUsers(List.of(), ORDER_STATUS, "t", "m", null, null);

            verifyNoInteractions(repository);
        }

        @Test
        @DisplayName("UTC-NTF-014: Lỗi khi lưu thông báo chỉ ghi log, không ném ra ngoài")
        void ntf014() {
            when(repository.adminsAmong(any())).thenReturn(List.of());
            when(repository.insertFor(any(), any(), any(), any(), any(), any()))
                    .thenThrow(new DataAccessResourceFailureException("db down"));

            assertDoesNotThrow(() -> publisher.toUser(20, ORDER_STATUS, "t", "m", "ORDER", 15));
        }

        @Test
        @DisplayName("UTC-NTF-015: Lỗi khi lọc Admin chỉ ghi log, không lưu thông báo")
        void ntf015() {
            when(repository.adminsAmong(any())).thenThrow(new DataAccessResourceFailureException("db down"));

            assertDoesNotThrow(() -> publisher.toUsers(List.of(3, 4), ORDER_STATUS, "t", "m", "ORDER", 15));
            verify(repository, never()).insertFor(any(), any(), any(), any(), any(), any());
        }
    }

    // ================================================================== NotificationPublisher.toRole

    @Nested
    @DisplayName("NotificationPublisher.toRole(String roleName, String type, String title, String message, String entityType, Integer entityId)")
    class ToRoleTests {
        private NotificationRepository repository;
        private NotificationPublisher publisher;

        @BeforeEach
        void setUp() {
            repository = mock(NotificationRepository.class);
            publisher = new NotificationPublisher(repository);
        }

        @Test
        @DisplayName("UTC-NTF-016: Khuyến mãi cho mọi khách, bỏ qua người đã tắt")
        void ntf016() {
            publisher.toRole("CUSTOMER", PROMOTION, "Mã giảm giá mới", "\"Sale 12/12\": giảm 10%", "PROMOTION", 7);

            verify(repository).insertForRole("CUSTOMER", PROMOTION, PROMOTION, "Mã giảm giá mới",
                    "\"Sale 12/12\": giảm 10%", "PROMOTION", 7);
        }

        @Test
        @DisplayName("UTC-NTF-017: Thông báo đơn hàng cho OWNER không lọc người đã tắt")
        void ntf017() {
            publisher.toRole("OWNER", ORDER_STATUS, "Có đơn hàng online mới", "Đơn ORD-15 đang chờ xác nhận.", "ORDER", 15);

            verify(repository).insertForRole("OWNER", null, ORDER_STATUS, "Có đơn hàng online mới",
                    "Đơn ORD-15 đang chờ xác nhận.", "ORDER", 15);
        }

        @Test
        @DisplayName("UTC-NTF-018: Yêu cầu đặt lại mật khẩu được gửi cho ADMIN")
        void ntf018() {
            publisher.toRole("ADMIN", "PASSWORD_RESET_REQUEST", "Yêu cầu đặt lại mật khẩu", "m", "USER", 5);

            verify(repository).insertForRole("ADMIN", null, "PASSWORD_RESET_REQUEST", "Yêu cầu đặt lại mật khẩu",
                    "m", "USER", 5);
        }

        @Test
        @DisplayName("UTC-NTF-019: Thông báo đơn hàng không gửi cho ADMIN")
        void ntf019() {
            publisher.toRole("ADMIN", ORDER_STATUS, "t", "m", "ORDER", 15);

            verify(repository, never()).insertForRole(any(), any(), any(), any(), any(), any(), any());
        }

        @Test
        @DisplayName("UTC-NTF-020: Lỗi khi lưu theo vai trò chỉ ghi log")
        void ntf020() {
            when(repository.insertForRole(any(), any(), any(), any(), any(), any(), any()))
                    .thenThrow(new DataAccessResourceFailureException("db down"));

            assertDoesNotThrow(() -> publisher.toRole("OWNER", ORDER_STATUS, "t", "m", "ORDER", 15));
        }
    }

    // ================================================================== NotificationRepository

    @Nested
    @DisplayName("NotificationRepository (JdbcTemplate giả lập)")
    class RepositoryTests {
        private JdbcTemplate db;
        private NotificationRepository repository;

        @BeforeEach
        void setUp() {
            db = mock(JdbcTemplate.class);
            repository = new NotificationRepository(db, mock(NotificationJpaRepository.class));
        }

        @Test
        @DisplayName("UTC-NTF-021: insertFor bỏ id trùng và cắt tiêu đề còn 200 ký tự")
        @SuppressWarnings("unchecked")
        void ntf021() {
            String title = "T".repeat(250);

            int inserted = repository.insertFor(List.of(3, 3, 4), ORDER_STATUS, title, "m", "ORDER", 15);

            assertEquals(2, inserted);
            Object[] args = lastCall(db, "batchUpdate");
            assertEquals("INSERT INTO notification (user_id, title, message, type, related_entity_type, related_entity_id)"
                    + " VALUES (?, ?, ?, ?, ?, ?)", args[0]);
            List<Object[]> rows = (List<Object[]>) args[1];
            assertEquals(2, rows.size());
            assertEquals(3, rows.get(0)[0]);
            assertEquals(4, rows.get(1)[0]);
            assertEquals(200, ((String) rows.get(0)[1]).length());
        }

        @Test
        @DisplayName("UTC-NTF-022: insertForRole có lọc người đã tắt khi skipMutedType khác null")
        void ntf022() {
            when(db.update(anyString(), any(Object[].class))).thenReturn(12);

            int n = repository.insertForRole("CUSTOMER", PROMOTION, PROMOTION, "Mã giảm giá mới", "m", "PROMOTION", 7);

            assertEquals(12, n);
            Object[] args = lastCall(db, "update");
            String sql = (String) args[0];
            assertTrue(sql.contains("u.role = ? AND u.account_status = 'ACTIVE'"), sql);
            assertTrue(sql.contains("AND FIND_IN_SET(?, COALESCE(u.muted_notification_types, '')) = 0"), sql);
            Object[] params = (Object[]) args[1];
            assertEquals(PROMOTION, params[params.length - 1]);
        }

        @Test
        @DisplayName("UTC-NTF-023: insertForRole không lọc khi skipMutedType = null")
        void ntf023() {
            when(db.update(anyString(), any(Object[].class))).thenReturn(2);

            int n = repository.insertForRole("OWNER", null, ORDER_STATUS, "t", "m", "ORDER", 15);

            assertEquals(2, n);
            assertFalse(((String) lastCall(db, "update")[0]).contains("FIND_IN_SET"));
        }

        @Test
        @DisplayName("UTC-NTF-024: mutedAmong với danh sách rỗng trả [] và không truy vấn DB")
        void ntf024() {
            assertEquals(List.of(), repository.mutedAmong(PROMOTION, List.of()));
            verifyNoInteractions(db);
        }

        private void mutedColumn(int userId, String value) {
            when(db.queryForList(anyString(), eq(String.class), eq(userId))).thenReturn(Arrays.asList(value));
        }

        @Test
        @DisplayName("UTC-NTF-025: Tắt khuyến mãi khi chưa tắt gì thì lưu 'PROMOTION'")
        void ntf025() {
            mutedColumn(20, null);

            repository.setMuted(20, PROMOTION, true);

            verify(db).update(contains("SET muted_notification_types = ? WHERE user_id = ?"), eq(PROMOTION), eq(20));
        }

        @Test
        @DisplayName("UTC-NTF-026: Bật lại khuyến mãi thì tập rỗng lưu NULL")
        void ntf026() {
            mutedColumn(20, PROMOTION);

            repository.setMuted(20, PROMOTION, false);

            verify(db).update(contains("SET muted_notification_types = ? WHERE user_id = ?"), isNull(), eq(20));
        }

        @Test
        @DisplayName("UTC-NTF-027: Đã tắt sẵn thì không UPDATE")
        void ntf027() {
            mutedColumn(20, PROMOTION);

            repository.setMuted(20, PROMOTION, true);

            assertEquals(0, calls(db, "update"));
        }

        @Test
        @DisplayName("UTC-NTF-028: Chưa tắt mà bật thì không UPDATE")
        void ntf028() {
            mutedColumn(20, null);

            repository.setMuted(20, PROMOTION, false);

            assertEquals(0, calls(db, "update"));
        }

        @Test
        @DisplayName("UTC-NTF-029: Bỏ PROMOTION, giữ các loại khác (đã bỏ khoảng trắng)")
        void ntf029() {
            mutedColumn(20, "ORDER_X, PROMOTION");

            repository.setMuted(20, PROMOTION, false);

            verify(db).update(contains("SET muted_notification_types = ?"), eq("ORDER_X"), eq(20));
        }

        @Test
        @DisplayName("UTC-NTF-030: Không có user thì không NullPointerException, vẫn UPDATE 'PROMOTION'")
        void ntf030() {
            when(db.queryForList(anyString(), eq(String.class), eq(99))).thenReturn(List.of());

            assertDoesNotThrow(() -> repository.setMuted(99, PROMOTION, true));

            verify(db).update(contains("SET muted_notification_types = ?"), eq(PROMOTION), eq(99));
        }

        @Test
        @DisplayName("UTC-NTF-031: isMuted trả true khi COUNT = 1")
        void ntf031() {
            when(db.queryForObject(anyString(), eq(Integer.class), eq(20), eq(PROMOTION))).thenReturn(1);

            assertTrue(repository.isMuted(20, PROMOTION));
        }

        @Test
        @DisplayName("UTC-NTF-032: isMuted trả false khi COUNT = null")
        void ntf032() {
            when(db.queryForObject(anyString(), eq(Integer.class), eq(20), eq(PROMOTION))).thenReturn(null);

            assertFalse(repository.isMuted(20, PROMOTION));
        }
    }

    // ================================================================== NotificationService

    @Nested
    @DisplayName("NotificationService")
    class ServiceTests {
        private NotificationRepository repository;
        private NotificationService service;
        private final Account actor = account(20);

        @BeforeEach
        void setUp() {
            repository = mock(NotificationRepository.class);
            service = new NotificationService(repository);
        }

        @Test
        @DisplayName("UTC-NTF-033: preferences - chưa tắt khuyến mãi")
        void ntf033() {
            when(repository.isMuted(20, PROMOTION)).thenReturn(false);

            assertEquals(new Preferences(true, true), service.preferences(actor));
        }

        @Test
        @DisplayName("UTC-NTF-034: preferences - đã tắt khuyến mãi")
        void ntf034() {
            when(repository.isMuted(20, PROMOTION)).thenReturn(true);

            assertEquals(new Preferences(true, false), service.preferences(actor));
        }

        @Test
        @DisplayName("UTC-NTF-035: updatePreferences tắt khuyến mãi")
        void ntf035() {
            when(repository.isMuted(20, PROMOTION)).thenReturn(true);

            Preferences result = service.updatePreferences(actor, new UpdatePreferences(false));

            verify(repository).setMuted(20, PROMOTION, true);
            assertEquals(new Preferences(true, false), result);
        }

        @Test
        @DisplayName("UTC-NTF-036: updatePreferences bật khuyến mãi")
        void ntf036() {
            when(repository.isMuted(20, PROMOTION)).thenReturn(false);

            Preferences result = service.updatePreferences(actor, new UpdatePreferences(true));

            verify(repository).setMuted(20, PROMOTION, false);
            assertEquals(new Preferences(true, true), result);
        }

        @Test
        @DisplayName("UTC-NTF-037: updatePreferences với request null")
        void ntf037() {
            api(400, "NOTIFICATION_PREFERENCES", "Vui lòng chọn bật hoặc tắt thông báo khuyến mãi.",
                    () -> service.updatePreferences(actor, null));
        }

        @Test
        @DisplayName("UTC-NTF-038: updatePreferences thiếu promotion")
        void ntf038() {
            api(400, "NOTIFICATION_PREFERENCES", "Vui lòng chọn bật hoặc tắt thông báo khuyến mãi.",
                    () -> service.updatePreferences(actor, new UpdatePreferences(null)));
            verify(repository, never()).setMuted(anyInt(), any(), anyBoolean());
        }

        @Test
        @DisplayName("UTC-NTF-039: list trang đầu, 45 thông báo thì 3 trang")
        void ntf039() {
            when(repository.findByUser(20, false, 0, 20)).thenReturn(new Slice(items(20), 45));

            Page page = service.list(actor, false, 0, 20);

            assertEquals(20, page.items().size());
            assertEquals(0, page.page());
            assertEquals(20, page.size());
            assertEquals(45, page.total());
            assertEquals(3, page.totalPages());
        }

        @Test
        @DisplayName("UTC-NTF-040: list chỉ thông báo chưa đọc")
        void ntf040() {
            when(repository.findByUser(20, true, 0, 20)).thenReturn(new Slice(items(3), 3));

            Page page = service.list(actor, true, 0, 20);

            verify(repository).findByUser(20, true, 0, 20);
            assertEquals(1, page.totalPages());
        }

        @Test
        @DisplayName("UTC-NTF-041: page âm và size 0 được đưa về 0 và 1")
        void ntf041() {
            when(repository.findByUser(anyInt(), anyBoolean(), anyInt(), anyInt())).thenReturn(new Slice(List.of(), 0));

            service.list(actor, false, -1, 0);

            verify(repository).findByUser(20, false, 0, 1);
        }

        @Test
        @DisplayName("UTC-NTF-042: size 51 được giới hạn còn 50")
        void ntf042() {
            when(repository.findByUser(anyInt(), anyBoolean(), anyInt(), anyInt())).thenReturn(new Slice(List.of(), 0));

            service.list(actor, false, 0, 51);

            verify(repository).findByUser(20, false, 0, 50);
        }

        @Test
        @DisplayName("UTC-NTF-043: Không có thông báo nào thì 0 trang")
        void ntf043() {
            when(repository.findByUser(20, false, 0, 20)).thenReturn(new Slice(List.of(), 0));

            Page page = service.list(actor, false, 0, 20);

            assertEquals(List.of(), page.items());
            assertEquals(0, page.total());
            assertEquals(0, page.totalPages());
        }

        @Test
        @DisplayName("UTC-NTF-044: detail trả thông báo của chính mình")
        void ntf044() {
            Item seven = item(7, "Đơn hàng đã giao", false);
            when(repository.findOne(20, 7)).thenReturn(Optional.of(seven));

            assertEquals(7, service.detail(actor, 7).id());
        }

        @Test
        @DisplayName("UTC-NTF-045: detail thông báo không tồn tại")
        void ntf045() {
            when(repository.findOne(20, 999)).thenReturn(Optional.empty());

            api(404, "NOTIFICATION_NOT_FOUND", "Không tìm thấy thông báo.", () -> service.detail(actor, 999));
        }

        @Test
        @DisplayName("UTC-NTF-046: detail thông báo của người khác coi như không tồn tại")
        void ntf046() {
            when(repository.findOne(20, 8)).thenReturn(Optional.empty());

            api(404, "NOTIFICATION_NOT_FOUND", "Không tìm thấy thông báo.", () -> service.detail(actor, 8));
        }

        @Test
        @DisplayName("UTC-NTF-047: unreadCount")
        void ntf047() {
            when(repository.countUnread(20)).thenReturn(3L);

            assertEquals(3, service.unreadCount(actor));
        }

        @Test
        @DisplayName("UTC-NTF-048: markRead thông báo của mình")
        void ntf048() {
            when(repository.exists(20, 7)).thenReturn(true);

            service.markRead(actor, 7);

            verify(repository).markRead(20, 7);
        }

        @Test
        @DisplayName("UTC-NTF-049: markRead thông báo không thuộc mình")
        void ntf049() {
            when(repository.exists(20, 8)).thenReturn(false);

            api(404, "NOTIFICATION_NOT_FOUND", "Không tìm thấy thông báo.", () -> service.markRead(actor, 8));
            verify(repository, never()).markRead(anyInt(), anyInt());
        }

        @Test
        @DisplayName("UTC-NTF-050: markAllRead trả số thông báo vừa đánh dấu")
        void ntf050() {
            when(repository.markAllRead(20)).thenReturn(5);

            assertEquals(5, service.markAllRead(actor));
        }

        @Test
        @DisplayName("UTC-NTF-051: markAllRead khi không còn thông báo chưa đọc")
        void ntf051() {
            when(repository.markAllRead(20)).thenReturn(0);

            assertEquals(0, service.markAllRead(actor));
        }
    }
}
