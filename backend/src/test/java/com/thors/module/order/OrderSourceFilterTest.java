package com.thors.module.order;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.thors.module.order.repository.OrderRepository;
import com.thors.module.order.repository.OrderRepository.Slice;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;

/**
 * Lọc nguồn đơn trên danh sách đơn online: đơn gắn tài khoản CUSTOMER là đơn web, đơn gắn tài khoản
 * cửa hàng (Social POS tạo hộ khách Facebook) là đơn Facebook.
 */
class OrderSourceFilterTest {

    private OrderRepository orders;

    @BeforeEach
    void setUp() {
        var dataSource = new DriverManagerDataSource(
                "jdbc:h2:mem:source_" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1;DATABASE_TO_LOWER=TRUE", "sa", "");
        // Dùng chung schema v4 với test tích hợp để không lệch khi bảng thay đổi
        new ResourceDatabasePopulator(new ClassPathResource("it-v4-schema.sql")).execute(dataSource);
        JdbcTemplate db = new JdbcTemplate(dataSource);

        db.update("""
                INSERT INTO `user` (user_id, role, full_name, email, password_hash)
                VALUES (10, 'CUSTOMER', 'Khach', 'khach@thors.vn', 'x'),
                       (20, 'OWNER', 'Chu shop', 'owner@thors.vn', 'x'),
                       (30, 'FAMILY_MEMBER', 'Nguoi nha', 'family@thors.vn', 'x')""");
        // 2 đơn web của khách, 2 đơn Facebook do chủ shop / người nhà tạo, 1 đơn tại quầy không thuộc danh sách online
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

    private Slice search(String source) {
        return orders.search(null, "Online", null, null, null, null, null, source, 0, 20);
    }

    @Test
    @DisplayName("UTC-ORD-189: Không lọc nguồn: trả về mọi đơn online, không tính đơn tại quầy")
    void noSourceFilterReturnsEveryOnlineOrder() {
        assertEquals(4, search(null).total());
    }

    @Test
    @DisplayName("UTC-ORD-190: Nguồn WEB: chỉ đơn do tài khoản khách đặt")
    void webOnlyKeepsOrdersPlacedByCustomers() {
        Slice web = search("WEB");
        assertEquals(2, web.total());
        assertEquals(java.util.Set.of("ORD-W1", "ORD-W2"),
                web.items().stream().map(it -> it.orderNumber()).collect(java.util.stream.Collectors.toSet()));
    }

    @Test
    @DisplayName("UTC-ORD-191: Nguồn FACEBOOK: chỉ đơn do tài khoản cửa hàng tạo")
    void facebookOnlyKeepsOrdersCreatedByStoreAccounts() {
        Slice fb = search("FACEBOOK");
        assertEquals(2, fb.total());
        assertEquals(java.util.Set.of("ORD-FB1", "ORD-FB2"),
                fb.items().stream().map(it -> it.orderNumber()).collect(java.util.stream.Collectors.toSet()));
    }

    @Test
    @DisplayName("UTC-ORD-192: Lọc nguồn kết hợp lọc trạng thái")
    void sourceFilterCombinesWithStatusFilter() {
        assertEquals(1, orders.search(null, "Online", java.util.List.of("PENDING_CONFIRMATION"), null, null, null, null,
                "FACEBOOK", 0, 20).total());
    }

    @Test
    @DisplayName("UTC-ORD-193: Đếm đơn theo trạng thái có áp dụng lọc nguồn")
    void countByStatusRespectsSourceFilter() {
        assertEquals(java.util.Map.of("PENDING_CONFIRMATION", 1L, "COMPLETED", 1L),
                orders.countByStatus(null, "Online", "WEB"));
        assertEquals(java.util.Map.of("PENDING_CONFIRMATION", 1L, "SHIPPING", 1L),
                orders.countByStatus(null, "Online", "FACEBOOK"));
        assertEquals(java.util.Map.of("PENDING_CONFIRMATION", 2L, "COMPLETED", 1L, "SHIPPING", 1L),
                orders.countByStatus(null, "Online", null));
    }
}
