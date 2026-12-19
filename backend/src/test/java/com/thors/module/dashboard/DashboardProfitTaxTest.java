package com.thors.module.dashboard;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.mockito.Mockito.mock;

import com.thors.module.account.entity.Account;
import com.thors.module.warehouse.service.WarehouseInventory;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;

/** Lợi nhuận, thuế hộ kinh doanh, gộp theo tháng, giờ Việt Nam và đơn hủy. Cùng dữ liệu mẫu dashboard-schema.sql. */
class DashboardProfitTaxTest {

    private static final LocalDate FROM = LocalDate.of(2026, 11, 2);
    private static final LocalDate TO = LocalDate.of(2026, 11, 4);

    private JdbcTemplate db;
    private DashboardService service;

    private static Account account(int id, String role) {
        return new Account(id, role, "U" + id, "", "u" + id + "@example.com", null, null, null, "ACTIVE", null, null, null, 0, null);
    }

    @BeforeEach
    void setUp() {
        var dataSource = new DriverManagerDataSource(
                "jdbc:h2:mem:dashp_" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1;DATABASE_TO_LOWER=TRUE;NON_KEYWORDS=USER", "sa", "");
        new ResourceDatabasePopulator(new ClassPathResource("dashboard-schema.sql")).execute(dataSource);
        db = new H2JdbcTemplate(dataSource);
        service = new DashboardService(db, emptyWarehouse());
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

    private void paidOrder(int id, String utcTime, String status, String payment, long total) {
        db.update("INSERT INTO orders (order_id, order_number, order_type, user_id, created_by, order_date, order_status,"
                + " payment_status, total_amount) VALUES (?, ?, 'In-Store', 1, 1, CAST(? AS TIMESTAMP), ?, ?, ?)",
                id, "X-" + id, utcTime, status, payment, total);
    }

    private Map<String, Object> owner() {
        return service.summary(account(1, "OWNER"), FROM, TO);
    }

    @Test
    void monthlyGroupsByMonth() {
        var result = service.summary(account(1, "OWNER"), LocalDate.of(2026, 10, 1), LocalDate.of(2026, 11, 30), true);
        var buckets = list(result, "daily");

        assertEquals("MONTH", result.get("groupBy"));
        assertEquals(2, buckets.size());
        assertEquals("2026-10", buckets.get(0).get("date"));
        assertEquals(877_000, amount(buckets.get(0).get("total")));
        assertEquals("2026-11", buckets.get(1).get("date"));
        assertEquals(1_000_000, amount(buckets.get(1).get("total")));
    }

    @Test
    void orderBeforeSevenAmBelongsToVietnamDay() {
        paidOrder(20, "2026-11-04 18:00:00", "COMPLETED", "PAID", 50_000); // 01:00 ngày 05/11 giờ VN

        assertEquals(1_000_000, amount(map(owner(), "sales").get("netRevenue")));
        var nextDay = service.summary(account(1, "OWNER"), LocalDate.of(2026, 11, 5), LocalDate.of(2026, 11, 5));
        assertEquals(50_000, amount(map(nextDay, "sales").get("netRevenue")));
    }

    @Test
    void cancelledPaidOrderIsNotRevenue() {
        paidOrder(20, "2026-11-03 09:00:00", "CANCELLED", "REFUND_PENDING", 500_000);

        assertEquals(1_000_000, amount(map(owner(), "sales").get("netRevenue")));
    }

    @Test
    void yearsListsYearsWithRevenue() {
        paidOrder(20, "2025-03-03 09:00:00", "COMPLETED", "PAID", 50_000);

        assertEquals(List.of(2026, 2025), owner().get("years"));
    }

    @Test
    void profitWithoutCostBasisCountsMissingItems() {
        var sales = map(owner(), "sales");

        assertEquals(0, amount(sales.get("costOfGoods")));
        assertEquals(1_000_000, amount(sales.get("profit")));
        assertEquals(3L, sales.get("costMissingItems"));
    }

    @Test
    void profitUsesReceiptAverageCost() {
        db.update("INSERT INTO stock_receipt_item VALUES (100, 10, 60000), (102, 10, 200000)");

        var sales = map(owner(), "sales");

        assertEquals(720_000, amount(sales.get("costOfGoods")));
        assertEquals(280_000, amount(sales.get("profit")));
        assertEquals(new BigDecimal("28.0"), sales.get("profitMargin"));
        assertEquals(0L, sales.get("costMissingItems"));
    }

    @Test
    void familyMemberHasNoProfitNorTax() {
        var result = service.summary(account(2, "FAMILY_MEMBER"), FROM, TO);

        assertFalse(result.containsKey("tax"));
        assertFalse(map(result, "sales").containsKey("profit"));
    }

    @Test
    void taxExemptUpToOneBillion() {
        var tax = map(owner(), "tax");

        assertEquals("EXEMPT", tax.get("bracket"));
        assertEquals(1_877_000, amount(tax.get("revenue")));
        assertEquals(0, amount(tax.get("total")));
        assertEquals(998_123_000, amount(tax.get("remainingToLimit")));
    }

    @Test
    void taxBetweenOneAndThreeBillionPicksCheaperMethod() {
        paidOrder(20, "2026-05-05 09:00:00", "COMPLETED", "PAID", 2_000_000_000L);

        var tax = map(owner(), "tax");

        assertEquals("CHOICE", tax.get("bracket"));
        assertEquals("REVENUE", tax.get("pitMethod"));
        assertEquals(5_009_385, amount(tax.get("pit")));
        assertEquals(20_018_770, amount(tax.get("vat")));
        assertEquals(25_028_155, amount(tax.get("total")));
    }

    @Test
    void taxAboveThreeBillionUsesProfit() {
        paidOrder(20, "2026-05-05 09:00:00", "COMPLETED", "PAID", 4_000_000_000L);

        var tax = map(owner(), "tax");

        assertEquals("PROFIT", tax.get("bracket"));
        assertEquals("15", tax.get("pitProfitRate"));
        assertEquals(600_281_550, amount(tax.get("pit")));
        assertEquals(640_300_320, amount(tax.get("total")));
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
