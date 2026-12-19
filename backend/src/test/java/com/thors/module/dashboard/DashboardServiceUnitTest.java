package com.thors.module.dashboard;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.thors.common.ApiException;
import com.thors.module.account.entity.Account;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;

/**
 * Bổ sung cho DashboardServiceTest: quyền, biên khoảng ngày, ngày mặc định, khoảng không có đơn,
 * giá trị đơn trung bình và thứ tự cảnh báo kho. Cùng dữ liệu mẫu dashboard-schema.sql trên H2 (MODE=MySQL).
 */
class DashboardServiceUnitTest {

    private static final LocalDate FROM = LocalDate.of(2026, 11, 2);
    private static final LocalDate TO = LocalDate.of(2026, 11, 4);

    private DashboardService service;

    private static Account account(int id, String role) {
        return new Account(id, role, "U" + id, "", "u" + id + "@example.com", null, null, null, "ACTIVE", null, null, null, 0, null);
    }

    @BeforeEach
    void setUp() {
        var dataSource = new DriverManagerDataSource(
                "jdbc:h2:mem:dashu_" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1;DATABASE_TO_LOWER=TRUE;NON_KEYWORDS=USER", "sa", "");
        new ResourceDatabasePopulator(new ClassPathResource("dashboard-schema.sql")).execute(dataSource);
        service = new DashboardService(new H2JdbcTemplate(dataSource), emptyWarehouse());
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> map(Map<String, Object> parent, String key) {
        return (Map<String, Object>) parent.get(key);
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> list(Map<String, Object> parent, String key) {
        return (List<Map<String, Object>>) parent.get(key);
    }

    private static long amount(Object value) {
        return ((BigDecimal) value).longValueExact();
    }

    @Test
    @DisplayName("UTC-DSH-011: Customer cannot view the dashboard (FORBIDDEN)")
    void customerIsForbidden() {
        ApiException ex = assertThrows(ApiException.class, () -> service.summary(account(9, "CUSTOMER"), FROM, TO));
        assertEquals(403, ex.status);
        assertEquals("FORBIDDEN", ex.code);
        assertEquals("Bạn không có quyền xem bảng điều khiển.", ex.getMessage());
    }

    @Test
    @DisplayName("UTC-DSH-012: Admin and the removed STAFF role cannot view the dashboard (FORBIDDEN)")
    void staffAndAdminAreForbidden() {
        for (String role : List.of("STAFF", "ADMIN")) {
            ApiException ex = assertThrows(ApiException.class, () -> service.summary(account(4, role), FROM, TO));
            assertEquals(403, ex.status);
            assertEquals("FORBIDDEN", ex.code);
            assertEquals("Bạn không có quyền xem bảng điều khiển.", ex.getMessage());
        }
    }

    @Test
    @DisplayName("UTC-DSH-013: From date after to date is rejected (DATE_RANGE)")
    void fromAfterToRejected() {
        ApiException ex = assertThrows(ApiException.class,
                () -> service.summary(account(1, "OWNER"), LocalDate.of(2026, 11, 5), TO));
        assertEquals(400, ex.status);
        assertEquals("DATE_RANGE", ex.code);
        assertEquals("Ngày bắt đầu phải trước hoặc bằng ngày kết thúc.", ex.getMessage());
    }

    @Test
    @DisplayName("UTC-DSH-014: A 367-day range is rejected (DATE_RANGE)")
    void rangeOf367DaysRejected() {
        ApiException ex = assertThrows(ApiException.class,
                () -> service.summary(account(1, "OWNER"), LocalDate.of(2025, 11, 3), TO));
        assertEquals(400, ex.status);
        assertEquals("DATE_RANGE", ex.code);
        assertEquals("Chỉ xem được tối đa 366 ngày mỗi lần.", ex.getMessage());
    }

    @Test
    @DisplayName("UTC-DSH-015: A range of exactly 366 days is allowed")
    void rangeOfExactly366DaysAllowed() {
        var result = service.summary(account(1, "OWNER"), LocalDate.of(2025, 11, 4), TO);

        assertEquals("2025-11-04", result.get("from"));
        assertEquals("2026-11-04", result.get("to"));
        assertEquals(366, list(result, "daily").size());
        // Gồm cả 2 đơn tháng 10 đã thu: 1.100.000 + 777.000 + 100.000 − hoàn 100.000
        assertEquals(1_877_000, amount(map(result, "sales").get("netRevenue")));
    }

    @Test
    @DisplayName("UTC-DSH-016: From = to gives a single-day range")
    void singleDayRange() {
        var result = service.summary(account(1, "OWNER"), LocalDate.of(2026, 11, 3), LocalDate.of(2026, 11, 3));
        var daily = list(result, "daily");

        assertEquals(1, daily.size());
        assertEquals("2026-11-03", daily.get(0).get("date"));
        assertEquals(300_000, amount(daily.get(0).get("WEB")));
        assertEquals(300_000, amount(daily.get(0).get("total")));
        assertEquals(2L, map(result, "sales").get("ordersCreated"));
    }

    @Test
    @DisplayName("UTC-DSH-017: Empty dates default to the last 7 days")
    void nullDatesDefaultToLast7Days() {
        LocalDate today = LocalDate.now();
        var result = service.summary(account(1, "OWNER"), null, null);

        assertEquals(today.minusDays(6).toString(), result.get("from"));
        assertEquals(today.toString(), result.get("to"));
        var daily = list(result, "daily");
        assertEquals(7, daily.size());
        assertEquals(today.minusDays(6).toString(), daily.get(0).get("date"));
        assertEquals(today.toString(), daily.get(6).get("date"));
    }

    @Test
    @DisplayName("UTC-DSH-018: Empty from date defaults to 6 days before to")
    void nullFromDefaultsToSixDaysBeforeTo() {
        var result = service.summary(account(1, "OWNER"), null, TO);

        assertEquals("2026-10-29", result.get("from"));
        assertEquals("2026-11-04", result.get("to"));
        assertEquals(7, list(result, "daily").size());
    }

    @Test
    @DisplayName("UTC-DSH-019: A range without orders returns zeros")
    void rangeWithoutOrdersReturnsZeros() {
        var result = service.summary(account(1, "OWNER"), LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 3));
        var sales = map(result, "sales");

        assertEquals(0, amount(sales.get("netRevenue")));
        assertEquals(0, amount(sales.get("grossRevenue")));
        assertEquals(0L, sales.get("ordersCreated"));
        assertEquals(0L, sales.get("paidOrders"));
        assertEquals(0, amount(sales.get("averageOrderValue")));
        for (String channel : List.of("IN_STORE", "WEB", "FACEBOOK")) {
            assertEquals(0L, map(map(sales, "byChannel"), channel).get("ordersCreated"));
        }
        var daily = list(result, "daily");
        assertEquals(3, daily.size());
        daily.forEach(d -> assertEquals(0, amount(d.get("total"))));
        assertTrue(list(result, "topProducts").isEmpty());
    }

    @Test
    @DisplayName("UTC-DSH-007: Average order value is rounded HALF_UP")
    void averageOrderValueRoundsHalfUp() {
        var sales = map(service.summary(account(1, "OWNER"), FROM, TO), "sales");

        // 1.100.000 / 3 đơn đã thu = 366.666,67 -> 366.667
        assertEquals(366_667, amount(sales.get("averageOrderValue")));
    }

    @Test
    @DisplayName("UTC-DSH-005: Stock alerts list out-of-stock before low-stock")
    void stockAlertsListOutOfStockBeforeLowStock() {
        var alerts = list(map(service.summary(account(1, "OWNER"), FROM, TO), "stock"), "alerts");

        assertEquals(2, alerts.size());
        assertEquals(101, ((Number) alerts.get(0).get("detailId")).intValue());
        assertEquals("OUT", alerts.get(0).get("state"));
        assertEquals(102, ((Number) alerts.get(1).get("detailId")).intValue());
        assertEquals("LOW", alerts.get(1).get("state"));
        assertEquals(2, ((Number) alerts.get(1).get("sellable")).intValue());
        assertEquals(3, ((Number) alerts.get(1).get("minStock")).intValue());
    }

    @Test
    @DisplayName("UTC-DSH-010: Family member without orders sees zero sales but still sees stock")
    void familyMemberWithoutOwnOrdersSeesZeroSales() {
        var result = service.summary(account(3, "FAMILY_MEMBER"), FROM, TO);
        var sales = map(result, "sales");

        assertEquals("MINE", result.get("scope"));
        assertEquals(0, amount(sales.get("netRevenue")));
        assertEquals(0L, sales.get("ordersCreated"));
        assertTrue(list(result, "topProducts").isEmpty());
        // Cảnh báo kho vẫn hiển thị cho Family Member
        assertEquals(4L, map(result, "stock").get("variants"));
    }

    @Test
    @DisplayName("UTC-DSH-009: Family member top products only from own orders")
    void familyMemberTopProductsOnlyFromOwnOrders() {
        var top = list(service.summary(account(2, "FAMILY_MEMBER"), FROM, TO), "topProducts");

        assertEquals(1, top.size());
        assertEquals("Áo thun", top.get(0).get("productName"));
        assertEquals(2L, ((Number) top.get(0).get("quantity")).longValue());
    }
    @Test
    @DisplayName("UTC-DSH-031: Account without a role cannot view the dashboard (FORBIDDEN)")
    void accountWithoutRoleIsForbidden() {
        ApiException ex = assertThrows(ApiException.class, () -> service.summary(account(9, null), FROM, TO));
        assertEquals(403, ex.status);
        assertEquals("FORBIDDEN", ex.code);
        assertEquals("Bạn không có quyền xem bảng điều khiển.", ex.getMessage());
    }

    @Test
    @DisplayName("UTC-DSH-032: Monthly view with from after to is rejected (DATE_RANGE)")
    void monthlyViewFromAfterToRejected() {
        ApiException ex = assertThrows(ApiException.class,
                () -> service.summary(account(1, "OWNER"), LocalDate.of(2026, 12, 1), LocalDate.of(2026, 10, 1), true));
        assertEquals(400, ex.status);
        assertEquals("DATE_RANGE", ex.code);
        assertEquals("Ngày bắt đầu phải trước hoặc bằng ngày kết thúc.", ex.getMessage());
    }

    /** Kho giả: không có giá vốn xuất kho riêng và không có hao hụt -> giá vốn lấy theo giá nhập trung bình. */
    private static com.thors.module.warehouse.service.WarehouseInventory emptyWarehouse() {
        com.thors.module.warehouse.service.WarehouseInventory inventory =
                org.mockito.Mockito.mock(com.thors.module.warehouse.service.WarehouseInventory.class);
        org.mockito.Mockito.when(inventory.profitCosts()).thenReturn(
                new com.thors.module.warehouse.service.WarehouseInventory.ProfitCosts(
                        java.util.Map.of(), java.util.List.of()));
        return inventory;
    }
}
