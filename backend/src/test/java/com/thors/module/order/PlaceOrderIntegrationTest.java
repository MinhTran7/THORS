package com.thors.module.order;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.thors.common.ApiErrors;
import com.thors.common.ApiException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.thors.module.account.entity.Account;
import com.thors.module.address.repository.AddressRepository;
import com.thors.module.cart.repository.CartRepository;
import com.thors.module.notification.entity.NotificationEntity;
import com.thors.module.notification.repository.NotificationJpaRepository;
import com.thors.module.notification.repository.NotificationRepository;
import com.thors.module.notification.service.NotificationPublisher;
import com.thors.module.order.client.GhnClient;
import com.thors.module.order.client.OsmGeocoder;
import com.thors.module.order.client.OsrmRouter;
import com.thors.module.order.controller.CheckoutController;
import com.thors.module.order.controller.OrderController;
import com.thors.module.order.service.DeliveryProofService;
import com.thors.security.SessionAccess;
import com.thors.module.order.service.GhnShippingService;
import com.thors.module.order.dto.CreateOrderRequest;
import com.thors.module.order.repository.CheckoutRepository;
import com.thors.module.order.repository.OrderRepository;
import com.thors.module.order.service.CheckoutService;
import com.thors.module.order.service.OrderMailService;
import com.thors.module.order.service.OrderService;
import com.thors.module.order.service.ShippingFeeService;
import com.thors.module.promotion.entity.Promotion;
import com.thors.module.promotion.repository.PromotionRepository;
import com.thors.module.promotion.service.PricingService;
import com.thors.module.warehouse.repository.WarehouseStore;
import com.thors.security.SessionUser;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.UUID;
import java.util.function.Supplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import jakarta.persistence.EntityManagerFactory;
import org.springframework.data.jpa.repository.support.JpaRepositoryFactory;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.json.Jackson2ObjectMapperBuilder;
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.annotation.AnnotationTransactionAttributeSource;
import org.springframework.transaction.TransactionManager;
import org.springframework.transaction.interceptor.TransactionInterceptor;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.orm.jpa.JpaTransactionManager;
import org.springframework.orm.jpa.LocalContainerEntityManagerFactoryBean;
import org.springframework.orm.jpa.SharedEntityManagerCreator;
import org.springframework.orm.jpa.persistenceunit.PersistenceManagedTypes;
import org.springframework.orm.jpa.vendor.HibernateJpaVendorAdapter;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

/**
 * Integration test luồng Place Order theo sơ đồ "THORS_Order_PlaceOrder_v5": CheckoutController ->
 * CheckoutService -> AddressRepository / CartRepository / CheckoutRepository / PromotionRepository ->
 * Database, rồi OrderService / NotificationPublisher / NotificationRepository.
 *
 * <p>Khác với unit test: mọi class trong luồng đều là code THẬT và ghi / đọc một database H2 trong bộ nhớ
 * (MODE=MySQL), giống cách OrderSourceFilterTest đang làm. Mỗi test có database riêng, không đụng MySQL thật.
 * Repository JPA (PromotionRepository, NotificationJpaRepository) được Spring Data tạo thật qua Hibernate trên
 * cùng database đó; JdbcTemplate và JPA dùng chung một transaction (JpaTransactionManager) như khi chạy Spring.
 * Chỉ GhnShippingService, WarehouseStore, OrderMailService là mock vì luồng đặt hàng không dùng tới.
 *
 * <p>Mọi bước đặt hàng / xem đơn đều gửi request HTTP thật qua MockMvc: POST /api/checkout,
 * POST /api/checkout/shipping-fee, GET /api/orders, GET /api/orders/{id}. Request đi qua CheckoutController /
 * OrderController thật, chuyển JSON bằng Jackson, lỗi đổi thành mã HTTP bởi ApiErrors thật. CheckoutService được
 * bọc @Transactional như khi chạy Spring. Phiên đăng nhập là SecurityContext chứa SessionUser (như sau khi
 * đăng nhập); bộ lọc Spring Security (CSRF, phân quyền theo vai trò) không nằm trong test này.
 *
 * <p>Lưu ý H2: hai câu SQL dùng cú pháp riêng của MySQL {@code DATE_ADD(..., INTERVAL ... MINUTE)} là
 * CheckoutRepository.setPaymentDeadline và OrderRepository.expiredUnpaid. Test thay đúng hai câu này bằng câu
 * tương đương của H2 ({@code DATEADD}); mọi câu SQL khác chạy nguyên bản.
 */
@DisplayName("Place Order Integration Test (H2)")
class PlaceOrderIntegrationTest {
    private static final int OWNER_ID = 1;
    private static final int FAMILY_ID = 2;
    private static final int CUSTOMER_ID = 10;
    private static final int OTHER_CUSTOMER_ID = 11;

    private final Account owner = account(OWNER_ID, "OWNER");
    private final Account customer = account(CUSTOMER_ID, "CUSTOMER");
    private final Account otherCustomer = account(OTHER_CUSTOMER_ID, "CUSTOMER");

    private JdbcTemplate db;
    private EntityManagerFactory emf;
    private TransactionTemplate tx;
    private CheckoutService checkout;
    private OrderService orderService;
    private MockMvc mvc;
    private final ObjectMapper json = Jackson2ObjectMapperBuilder.json().build();

    // Phí ship: dịch vụ bên ngoài (mock) mà ShippingFeeService thật gọi tới
    private static final double STORE_LAT = 20.900063;
    private static final double STORE_LNG = 105.749828;
    private static final OsmGeocoder.Point NEAR_STORE = new OsmGeocoder.Point(20.905, 105.752);
    private GhnClient ghn;
    private OsmGeocoder geocoder;
    private OsrmRouter router;

    @BeforeEach
    void setUp() {
        var h2 = new DriverManagerDataSource(
                "jdbc:h2:mem:place_order_" + UUID.randomUUID()
                        + ";MODE=MySQL;DB_CLOSE_DELAY=-1;DATABASE_TO_LOWER=TRUE;NON_KEYWORDS=USER", "sa", "");
        var dataSource = new org.springframework.jdbc.datasource.DelegatingDataSource(h2) {
            @Override
            public java.sql.Connection getConnection() throws java.sql.SQLException {
                return h2Compatible(super.getConnection());
            }
        };
        db = new JdbcTemplate(dataSource);
        createSchema();
        seed();

        // JPA (Hibernate) trên cùng database cho các repository Spring Data
        var emfBean = new LocalContainerEntityManagerFactoryBean();
        emfBean.setDataSource(dataSource);
        emfBean.setManagedTypes(PersistenceManagedTypes.of(Promotion.class.getName(), NotificationEntity.class.getName()));
        emfBean.setJpaVendorAdapter(new HibernateJpaVendorAdapter());
        emfBean.setJpaPropertyMap(Map.of("hibernate.hbm2ddl.auto", "none"));
        emfBean.afterPropertiesSet();
        emf = emfBean.getObject();
        var repositories = new JpaRepositoryFactory(SharedEntityManagerCreator.createSharedEntityManager(emf));
        PromotionRepository promotions = repositories.getRepository(PromotionRepository.class);
        NotificationJpaRepository notices = repositories.getRepository(NotificationJpaRepository.class);

        // Giống @Transactional của CheckoutService / OrderService khi chạy trong Spring: một transaction cho cả
        // JdbcTemplate lẫn JPA
        tx = new TransactionTemplate(new JpaTransactionManager(emf));

        var checkoutRepository = new CheckoutRepository(db) {
            @Override
            public int setPaymentDeadline(int orderId, int minutes) {
                // H2 thay cho: DATE_ADD(NOW(), INTERVAL ? MINUTE)
                return db.update("UPDATE orders SET payment_expires_at = DATEADD(MINUTE, ?, LOCALTIMESTAMP)"
                        + " WHERE order_id = ? AND order_status = 'AWAITING_PAYMENT'", minutes, orderId);
            }
        };
        var orderRepository = new OrderRepository(db) {
            @Override
            public List<Due> expiredUnpaid() {
                // H2 thay cho: COALESCE(payment_expires_at, DATE_ADD(order_date, INTERVAL 10 MINUTE)) < NOW()
                return db.query("SELECT order_id, user_id, order_number FROM orders"
                                + " WHERE order_status = 'AWAITING_PAYMENT'"
                                + " AND COALESCE(payment_expires_at, DATEADD(MINUTE, 10, order_date)) < LOCALTIMESTAMP",
                        (rs, i) -> new Due(rs.getInt("order_id"), rs.getInt("user_id"), rs.getString("order_number")));
            }
        };
        var notifications = new NotificationPublisher(new NotificationRepository(db, notices));
        orderService = new OrderService(orderRepository, notifications, mock(GhnShippingService.class),
                mock(WarehouseStore.class), mock(OrderMailService.class));
        checkout = transactional(new CheckoutService(checkoutRepository, new CartRepository(db),
                new AddressRepository(db), promotions, new PricingService(promotions), orderService, shippingFees()));

        // Controller thật nhận request HTTP qua MockMvc; ApiErrors thật đổi lỗi nghiệp vụ thành JSON + mã HTTP
        SessionAccess sessions = mock(SessionAccess.class);
        when(sessions.current()).thenAnswer(call -> currentAccount());
        mvc = MockMvcBuilders
                .standaloneSetup(new CheckoutController(checkout),
                        new OrderController(orderService, mock(DeliveryProofService.class), sessions))
                .setControllerAdvice(new NoSessionAnswer(), new ApiErrors())
                .setMessageConverters(new MappingJackson2HttpMessageConverter(json))
                .build();
    }

    /** Giống @Transactional khi chạy trong Spring: bọc service bằng TransactionInterceptor trên cùng transaction manager. */
    @SuppressWarnings("unchecked")
    private <T> T transactional(T target) {
        var proxy = new ProxyFactory(target);
        proxy.setProxyTargetClass(true);
        proxy.addAdvice(new TransactionInterceptor((TransactionManager) new JpaTransactionManager(emf),
                new AnnotationTransactionAttributeSource()));
        return (T) proxy.getProxy();
    }

    /**
     * Khi chạy thật, request không có phiên bị bộ lọc Spring Security trả 401 {"message":"Vui lòng đăng nhập."}
     * trước khi tới controller. Test không có bộ lọc đó nên trả đúng câu trả lời này từ lỗi 401 của controller
     * (ApiErrors sẽ đổi mọi lỗi lạ thành 500).
     */
    @RestControllerAdvice
    @Order(Ordered.HIGHEST_PRECEDENCE)
    static class NoSessionAnswer {
        @ExceptionHandler(ResponseStatusException.class)
        ResponseEntity<Map<String, String>> answer(ResponseStatusException e) {
            return ResponseEntity.status(e.getStatusCode()).body(Map.of("message", String.valueOf(e.getReason())));
        }
    }

    /** Tài khoản của phiên hiện tại (SessionAccess.current() khi chạy thật đọc lại từ bảng user). */
    private Account currentAccount() {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null || !(auth.getPrincipal() instanceof SessionUser user))
            throw new ApiException(401, "UNAUTHENTICATED", "Vui lòng đăng nhập.");
        return switch (user.userId()) {
            case OWNER_ID -> owner;
            case CUSTOMER_ID -> customer;
            case OTHER_CUSTOMER_ID -> otherCustomer;
            default -> throw new ApiException(401, "UNAUTHENTICATED", "Phiên đăng nhập không hợp lệ.");
        };
    }

    /**
     * ShippingFeeService THẬT (quy tắc 5 km miễn phí, GHN, phí mặc định 30.000đ, bộ nhớ tạm). Chỉ 3 dịch vụ bên
     * ngoài là mock: GHN, OpenStreetMap (OsmGeocoder) và OSRM (OsrmRouter), để test không gọi Internet.
     * Mặc định: mọi địa chỉ cách cửa hàng 2 km theo đường đi -> cửa hàng tự giao, miễn phí (các test cũ giữ tổng tiền).
     */
    private ShippingFeeService shippingFees() {
        ghn = mock(GhnClient.class);
        geocoder = mock(OsmGeocoder.class);
        router = mock(OsrmRouter.class);
        when(geocoder.locateNear(any(), any(), any(), anyDouble())).thenReturn(Optional.of(NEAR_STORE));
        when(geocoder.locateWard(any(), any())).thenReturn(Optional.empty());
        when(router.drivingKm(anyDouble(), anyDouble(), anyDouble(), anyDouble())).thenReturn(OptionalDouble.of(2.0));
        when(ghn.isConfigured()).thenReturn(false);
        return new ShippingFeeService(ghn, geocoder, router, 30_000, 500, STORE_LAT, STORE_LNG, 5);
    }

    /**
     * H2 không hiểu "FOR SHARE" (khóa đọc của MySQL 8, PromotionRepository dùng khi đếm lượt dùng mã) nên
     * bỏ đi trước khi gửi câu lệnh (H2 cũng không cho FOR UPDATE trên COUNT). Test chỉ có một luồng nên không cần khóa.
     */
    private static java.sql.Connection h2Compatible(java.sql.Connection connection) {
        return (java.sql.Connection) java.lang.reflect.Proxy.newProxyInstance(
                java.sql.Connection.class.getClassLoader(), new Class<?>[] {java.sql.Connection.class},
                (proxy, method, args) -> {
                    if (method.getName().startsWith("prepare") && args != null && args[0] instanceof String sql)
                        args[0] = sql.replace(" FOR SHARE", "");
                    try {
                        return method.invoke(connection, args);
                    } catch (java.lang.reflect.InvocationTargetException e) {
                        throw e.getCause();
                    }
                });
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
        emf.close();
        db.execute("SHUTDOWN");
    }

    // ------------------------------------------------------------------ database

    /** Bảng H2 rút gọn theo database/SQL_v4.sql: chỉ giữ các cột luồng đặt hàng đọc / ghi. */
    private void createSchema() {
        db.execute("""
                CREATE TABLE `user` (user_id INT AUTO_INCREMENT PRIMARY KEY, role VARCHAR(20) NOT NULL,
                  full_name VARCHAR(100) NOT NULL, email VARCHAR(100) NOT NULL, phone VARCHAR(15),
                  avatar_url VARCHAR(500), account_status VARCHAR(20) NOT NULL,
                  muted_notification_types VARCHAR(200))""");
        db.execute("""
                CREATE TABLE product (product_id INT AUTO_INCREMENT PRIMARY KEY, product_name VARCHAR(200) NOT NULL,
                  status VARCHAR(20) NOT NULL)""");
        db.execute("""
                CREATE TABLE product_detail (detail_id INT AUTO_INCREMENT PRIMARY KEY, product_id INT NOT NULL,
                  size VARCHAR(10) NOT NULL, color VARCHAR(30) NOT NULL, price DECIMAL(12,0),
                  stock_quantity INT NOT NULL, online_sales_enabled INT NOT NULL, status VARCHAR(20) NOT NULL)""");
        db.execute("""
                CREATE TABLE media (media_id INT AUTO_INCREMENT PRIMARY KEY, owner_type VARCHAR(20) NOT NULL,
                  owner_id INT NOT NULL, url VARCHAR(500) NOT NULL, is_primary INT NOT NULL DEFAULT 0,
                  deleted_at TIMESTAMP)""");
        // v4: không còn bảng cart, cart_item gắn thẳng user_id
        db.execute("""
                CREATE TABLE cart_item (cart_item_id INT AUTO_INCREMENT PRIMARY KEY, user_id INT NOT NULL,
                  detail_id INT NOT NULL, quantity INT NOT NULL)""");
        db.execute("""
                CREATE TABLE shipping_address (address_id INT AUTO_INCREMENT PRIMARY KEY, user_id INT NOT NULL,
                  recipient_name VARCHAR(100) NOT NULL, phone VARCHAR(15) NOT NULL, province_code VARCHAR(20) NOT NULL,
                  province_name VARCHAR(100) NOT NULL, ward_code VARCHAR(20) NOT NULL, ward_name VARCHAR(100) NOT NULL,
                  address_detail VARCHAR(255) NOT NULL, is_default INT NOT NULL, is_deleted INT NOT NULL)""");
        db.execute("""
                CREATE TABLE promotion (promotion_id INT AUTO_INCREMENT PRIMARY KEY, name VARCHAR(100) NOT NULL,
                  description VARCHAR(255), discount_type VARCHAR(20) NOT NULL, discount_value DECIMAL(12,2) NOT NULL,
                  min_order_value DECIMAL(12,0) NOT NULL DEFAULT 0, max_discount_amount DECIMAL(12,0), usage_limit INT,
                  apply_scope VARCHAR(20) NOT NULL DEFAULT 'ALL', start_date TIMESTAMP NOT NULL,
                  end_date TIMESTAMP NOT NULL, status VARCHAR(20) NOT NULL, created_by INT NOT NULL)""");
        db.execute("""
                CREATE TABLE promotion_product (promotion_id INT NOT NULL, product_id INT NOT NULL,
                  PRIMARY KEY (promotion_id, product_id))""");
        // Không đặt DEFAULT cho cột ngày giờ để getGeneratedKeys() chỉ trả về khóa chính order_id
        db.execute("""
                CREATE TABLE orders (order_id INT AUTO_INCREMENT PRIMARY KEY, order_number VARCHAR(30) NOT NULL UNIQUE,
                  order_type VARCHAR(20) NOT NULL, user_id INT NOT NULL, confirmed_by INT, promotion_id INT,
                  delivery_name VARCHAR(100), delivery_phone VARCHAR(15), delivery_address VARCHAR(255),
                  facebook_psid VARCHAR(64), order_date TIMESTAMP, order_status VARCHAR(30) NOT NULL,
                  confirmed_at TIMESTAMP, cancelled_at TIMESTAMP, cancel_reason VARCHAR(255),
                  payment_expires_at TIMESTAMP, stock_deducted_at TIMESTAMP,
                  payment_method VARCHAR(30) NOT NULL, payment_status VARCHAR(30) NOT NULL,
                  items_amount DECIMAL(12,0) NOT NULL, discount_amount DECIMAL(12,0) NOT NULL DEFAULT 0,
                  shipping_fee DECIMAL(12,0) NOT NULL DEFAULT 0, total_amount DECIMAL(12,0) NOT NULL,
                  promotion_name_snapshot VARCHAR(100), request_key VARCHAR(100) UNIQUE)""");
        db.execute("""
                CREATE TABLE order_item (order_item_id INT AUTO_INCREMENT PRIMARY KEY, order_id INT NOT NULL,
                  detail_id INT NOT NULL, quantity INT NOT NULL, unit_price DECIMAL(12,0) NOT NULL,
                  original_price DECIMAL(12,0), promotion_id INT,
                  product_name_snapshot VARCHAR(200) NOT NULL, size_snapshot VARCHAR(10) NOT NULL,
                  color_snapshot VARCHAR(30) NOT NULL, reserved_quantity INT NOT NULL DEFAULT 0)""");
        db.execute("""
                CREATE TABLE shipment (shipment_id INT AUTO_INCREMENT PRIMARY KEY, order_id INT NOT NULL,
                  return_request_id INT, direction VARCHAR(10) NOT NULL DEFAULT 'OUTBOUND', carrier VARCHAR(50),
                  tracking_number VARCHAR(100), status VARCHAR(30), fee DECIMAL(12,0), fee_payer VARCHAR(10),
                  package_weight_g INT, created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP, picked_up_at TIMESTAMP,
                  delivered_at TIMESTAMP, updated_at TIMESTAMP, last_event_id VARCHAR(100), fail_reason VARCHAR(255),
                  note VARCHAR(255), delivered_by INT)""");
        db.execute("""
                CREATE TABLE payment (payment_id INT AUTO_INCREMENT PRIMARY KEY, order_id INT NOT NULL,
                  provider VARCHAR(50), transaction_ref VARCHAR(100), payment_status VARCHAR(20) NOT NULL,
                  amount DECIMAL(12,0) NOT NULL, attempted_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
                  paid_at TIMESTAMP, failure_reason VARCHAR(255), link_checkout_url VARCHAR(255),
                  link_qr_code VARCHAR(512), link_account_number VARCHAR(50), link_account_name VARCHAR(100),
                  link_bank_bin VARCHAR(20), payer_bank_bin VARCHAR(20), payer_account_number VARCHAR(50),
                  payer_account_name VARCHAR(100), refunded_amount DECIMAL(12,0) NOT NULL DEFAULT 0,
                  refund_bank_bin VARCHAR(20), refund_account_number VARCHAR(50), refund_account_name VARCHAR(100))""");
        db.execute("""
                CREATE TABLE return_request (return_request_id INT AUTO_INCREMENT PRIMARY KEY, order_id INT NOT NULL,
                  request_type VARCHAR(20) NOT NULL, reason CLOB NOT NULL, status VARCHAR(20) NOT NULL,
                  created_by INT NOT NULL, requested_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
                  processed_by INT, processed_at TIMESTAMP)""");
        // v4: mỗi người nhận một dòng notification (không còn bảng user_notification), read_at NULL = chưa đọc
        db.execute("""
                CREATE TABLE notification (notification_id INT AUTO_INCREMENT PRIMARY KEY, user_id INT NOT NULL,
                  title VARCHAR(200) NOT NULL, message CLOB NOT NULL, type VARCHAR(30) NOT NULL,
                  related_entity_type VARCHAR(50), related_entity_id INT, read_at TIMESTAMP,
                  created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP)""");
    }

    private void seed() {
        db.update("""
                INSERT INTO `user` (user_id, role, full_name, email, phone, account_status) VALUES
                  (1, 'OWNER', 'Chủ shop', 'owner@thors.shop', '0900000001', 'ACTIVE'),
                  (2, 'FAMILY_MEMBER', 'Người nhà', 'family@thors.shop', '0900000002', 'ACTIVE'),
                  (10, 'CUSTOMER', 'Nguyen Van A', 'a@thors.shop', '0912345678', 'ACTIVE'),
                  (11, 'CUSTOMER', 'Tran Thi B', 'b@thors.shop', '0987654321', 'ACTIVE')""");
        db.update("INSERT INTO product VALUES (1, 'Áo thun', 'ACTIVE'), (2, 'Quần jean', 'ACTIVE')");
        // Biến thể 7: tồn 2. Biến thể 8: tồn 5. Biến thể 9: tắt bán online.
        db.update("""
                INSERT INTO product_detail VALUES
                  (7, 1, 'M', 'Đen', 150000, 2, 1, 'ACTIVE'),
                  (8, 2, '30', 'Xanh', 300000, 5, 1, 'ACTIVE'),
                  (9, 1, 'L', 'Đen', 150000, 5, 0, 'ACTIVE')""");
    }

    // ------------------------------------------------------------------ helpers

    private static Account account(int id, String role) {
        return new Account(id, role, "User " + id, "", "u" + id + "@thors.shop", null, null, null, "ACTIVE",
                null, null, null, 0, null);
    }

    private static CreateOrderRequest.ShippingAddressInput newAddress() {
        return new CreateOrderRequest.ShippingAddressInput(
                "Nguyen Van A", "0912345678", "Hà Nội", "Phường Láng", "12 Chùa Láng");
    }

    private static CreateOrderRequest.Item item(int variantId, int qty) {
        return new CreateOrderRequest.Item(variantId, qty);
    }

    private static CreateOrderRequest buyNow(String payment, Integer promotionId, CreateOrderRequest.Item... items) {
        return new CreateOrderRequest(null, newAddress(), payment, null, null, List.of(items), promotionId);
    }

    private static CreateOrderRequest fromCart(Integer... cartItemIds) {
        return new CreateOrderRequest(null, newAddress(), "COD", null, List.of(cartItemIds), null, null);
    }

    private <T> T inTx(Supplier<T> action) {
        return tx.execute(status -> action.get());
    }

    /** Đăng nhập: đặt SessionUser vào SecurityContext, giống sau khi đăng nhập thành công. */
    private void loginAs(int userId) {
        String role = userId == OWNER_ID ? "OWNER" : userId == FAMILY_ID ? "FAMILY_MEMBER" : "CUSTOMER";
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                new SessionUser(userId, 0, "hash", role), null, List.of(new SimpleGrantedAuthority("ROLE_" + role))));
    }

    private void noSession() {
        SecurityContextHolder.clearContext();
    }

    private MvcResult post(String url, Object body) {
        try {
            return mvc.perform(MockMvcRequestBuilders.post(url)
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(json.writeValueAsBytes(body))).andReturn();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private MvcResult get(String url) {
        try {
            return mvc.perform(MockMvcRequestBuilders.get(url)).andReturn();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static int status(MvcResult result) {
        return result.getResponse().getStatus();
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> body(MvcResult result) {
        try {
            return json.readValue(result.getResponse().getContentAsString(StandardCharsets.UTF_8), Map.class);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /** Khách userId gọi POST /api/checkout; mong đợi HTTP 201, trả body (id, orderNumber, shippingFee...). */
    private Map<String, Object> place(int userId, CreateOrderRequest request) {
        loginAs(userId);
        MvcResult result = post("/api/checkout", request);
        assertEquals(201, status(result), () -> "POST /api/checkout: " + body(result));
        return body(result);
    }

    /** Owner / khách userId gọi GET url; mong đợi HTTP 200. */
    private Map<String, Object> getOk(int userId, String url) {
        loginAs(userId);
        MvcResult result = get(url);
        assertEquals(200, status(result), () -> "GET " + url + ": " + body(result));
        return body(result);
    }

    /** Số tiền trong JSON trả về (Jackson đọc thành Integer / Long / Double). */
    private static void num(long expected, Object actual) {
        assertEquals(expected, ((Number) actual).longValue(), "mong đợi " + expected + " nhưng là " + actual);
    }

    private int orderId(Map<String, Object> result) {
        return ((Number) result.get("id")).intValue();
    }

    private Map<String, Object> orderRow(int orderId) {
        return db.queryForMap("SELECT * FROM orders WHERE order_id = ?", orderId);
    }

    private int count(String sql, Object... args) {
        return db.queryForObject(sql, Integer.class, args);
    }

    private static void money(long expected, Object actual) {
        assertEquals(0, BigDecimal.valueOf(expected).compareTo((BigDecimal) actual),
                "mong đợi " + expected + " nhưng là " + actual);
    }

    /** Tiêu đề các thông báo mà userId nhận được cho đơn orderId. */
    private List<String> noticesOf(int userId, int orderId) {
        return db.queryForList("""
                SELECT title FROM notification
                WHERE user_id = ? AND related_entity_type = 'ORDER' AND related_entity_id = ?
                ORDER BY notification_id""", String.class, userId, orderId);
    }

    private void insertPromotion(int id, String name, String type, String value, long minOrder, String scope) {
        LocalDateTime now = LocalDateTime.now();
        // scope: PRODUCT = giảm giá theo sản phẩm (tự áp dụng), ORDER = mã giảm giá cho cả đơn
        db.update("INSERT INTO promotion (promotion_id, name, discount_value, start_date, end_date,"
                        + " status, created_by, discount_type, min_order_value, usage_limit, apply_scope)"
                        + " VALUES (?, ?, ?, ?, ?, 'ACTIVE', 1, ?, ?, NULL, ?)",
                id, name, new BigDecimal(value), Timestamp.valueOf(now.minusDays(1)), Timestamp.valueOf(now.plusDays(1)),
                type, minOrder, scope);
    }

    /** Khách userId gọi POST /api/checkout bị từ chối: mong đợi HTTP 400, trả câu lỗi trong body. */
    private String rejected(int userId, CreateOrderRequest request) {
        loginAs(userId);
        MvcResult result = post("/api/checkout", request);
        assertEquals(400, status(result), () -> "POST /api/checkout: " + body(result));
        return (String) body(result).get("message");
    }

    // ================================================================== Buy Now / Checkout from Cart

    @Nested
    @DisplayName("Đặt hàng: Buy Now / Checkout from Cart (bước 15-31, 39-45, 67-70)")
    class PlaceOrder {
        @Test
        @DisplayName("IT-PO-01: Buy Now 2 áo, COD -> ghi 1 dòng orders và 1 dòng order_item, giữ 2 sản phẩm")
        void itc001() {
            Map<String, Object> result = place(CUSTOMER_ID, buyNow("COD", null, item(7, 2)));
            int id = orderId(result);

            Map<String, Object> o = orderRow(id);
            assertEquals(result.get("orderNumber"), o.get("order_number"));
            assertEquals("Online", o.get("order_type"));
            assertEquals(CUSTOMER_ID, ((Number) o.get("user_id")).intValue());
            assertEquals("PENDING_CONFIRMATION", o.get("order_status"));
            assertEquals("COD", o.get("payment_method"));
            assertEquals("UNPAID", o.get("payment_status"));
            assertEquals("Nguyen Van A", o.get("delivery_name"));
            assertEquals("0912345678", o.get("delivery_phone"));
            assertEquals("12 Chùa Láng, Phường Láng, Hà Nội", o.get("delivery_address"));
            money(300_000, o.get("items_amount"));
            money(300_000, o.get("total_amount"));
            assertNull(o.get("payment_expires_at"));

            Map<String, Object> line = db.queryForMap("SELECT * FROM order_item WHERE order_id = ?", id);
            assertEquals(7, ((Number) line.get("detail_id")).intValue());
            assertEquals(2, ((Number) line.get("quantity")).intValue());
            assertEquals(2, ((Number) line.get("reserved_quantity")).intValue());
            money(150_000, line.get("unit_price"));
            assertEquals("Áo thun", line.get("product_name_snapshot"));
            assertEquals("M", line.get("size_snapshot"));
            assertEquals("Đen", line.get("color_snapshot"));
            // Tồn vật lý chưa bị trừ: chỉ trừ khi Owner xác nhận đơn
            assertEquals(2, count("SELECT stock_quantity FROM product_detail WHERE detail_id = 7"));
        }

        @Test
        @DisplayName("IT-PO-02: hàng đã được giữ cho đơn trước -> khách khác đặt cùng biến thể bị báo hết hàng")
        void itc002() {
            place(CUSTOMER_ID, buyNow("COD", null, item(7, 2)));

            String error = rejected(OTHER_CUSTOMER_ID, buyNow("COD", null, item(7, 1)));

            assertEquals("\"Áo thun\" chỉ còn 0 sản phẩm trong kho.", error);
            assertEquals(1, count("SELECT COUNT(*) FROM orders"));
        }

        @Test
        @DisplayName("IT-PO-03: Checkout from Cart 2 món -> đơn có 2 dòng, giỏ của khách trống, giỏ người khác giữ nguyên")
        void itc003() {
            db.update("INSERT INTO cart_item VALUES (5, 10, 7, 1), (6, 10, 8, 2), (7, 11, 8, 1)");

            int id = orderId(place(CUSTOMER_ID, fromCart(5, 6)));

            assertEquals(2, count("SELECT COUNT(*) FROM order_item WHERE order_id = ?", id));
            money(750_000, orderRow(id).get("total_amount"));
            assertEquals(0, count("SELECT COUNT(*) FROM cart_item WHERE user_id = 10"));
            assertEquals(1, count("SELECT COUNT(*) FROM cart_item WHERE user_id = 11"));
        }

        @Test
        @DisplayName("IT-PO-04: đặt món nằm trong giỏ của khách khác -> lỗi, không ghi đơn, giỏ không đổi")
        void itc004() {
            db.update("INSERT INTO cart_item VALUES (7, 11, 8, 1)");

            String error = rejected(CUSTOMER_ID, fromCart(7));

            assertEquals("Có sản phẩm không còn trong giỏ hàng.", error);
            assertEquals(0, count("SELECT COUNT(*) FROM orders"));
            assertEquals(1, count("SELECT COUNT(*) FROM cart_item WHERE cart_item_id = 7"));
        }

        @Test
        @DisplayName("IT-PO-05: sản phẩm tắt bán online -> lỗi, không ghi đơn")
        void itc005() {
            String error = rejected(CUSTOMER_ID, buyNow("COD", null, item(9, 1)));

            assertEquals("\"Áo thun\" hiện không được bán online.", error);
            assertEquals(0, count("SELECT COUNT(*) FROM orders"));
            assertEquals(0, count("SELECT COUNT(*) FROM notification"));
        }
    }

    // ================================================================== opt [shippingAddressId is given]

    @Nested
    @DisplayName("Địa chỉ đã lưu - opt [shippingAddressId is given] (bước 16-19)")
    class SavedAddress {
        @Test
        @DisplayName("IT-PO-06: chọn địa chỉ đã lưu -> người nhận trong đơn lấy từ bảng shipping_address")
        void itc006() {
            db.update("INSERT INTO shipping_address VALUES"
                    + " (3, 10, 'Tran Thi B', '0987654321', '01', 'Hà Nội', '00001', 'Phường Kim Mã', '5 Kim Mã', 1, 0)");
            var request = new CreateOrderRequest(3, null, "COD", null, null, List.of(item(8, 1)), null);

            Map<String, Object> o = orderRow(orderId(place(CUSTOMER_ID, request)));

            assertEquals("Tran Thi B", o.get("delivery_name"));
            assertEquals("0987654321", o.get("delivery_phone"));
            assertEquals("5 Kim Mã, Phường Kim Mã, Hà Nội", o.get("delivery_address"));
        }

        @Test
        @DisplayName("IT-PO-07: địa chỉ đã bị xóa (is_deleted = 1) -> lỗi, không ghi đơn")
        void itc007() {
            db.update("INSERT INTO shipping_address VALUES"
                    + " (3, 10, 'Tran Thi B', '0987654321', '01', 'Hà Nội', '00001', 'Phường Kim Mã', '5 Kim Mã', 0, 1)");

            String error = rejected(CUSTOMER_ID,
                    new CreateOrderRequest(3, null, "COD", null, null, List.of(item(8, 1)), null));

            assertEquals("Địa chỉ nhận hàng không hợp lệ.", error);
            assertEquals(0, count("SELECT COUNT(*) FROM orders"));
        }
    }

    // ================================================================== khuyến mãi

    @Nested
    @DisplayName("Khuyến mãi - opt [promotionId is given] (bước 32-35, 39)")
    class Promotions {
        @Test
        @DisplayName("IT-PO-08: áo thun đang giảm 20% theo sản phẩm -> dòng đơn lưu giá 120.000")
        void itc008() {
            insertPromotion(1, "Sale áo", "PERCENT", "20", 0, "PRODUCT");
            db.update("INSERT INTO promotion_product VALUES (1, 1)");

            int id = orderId(place(CUSTOMER_ID, buyNow("COD", null, item(7, 1), item(8, 1))));

            money(120_000, db.queryForObject(
                    "SELECT unit_price FROM order_item WHERE order_id = ? AND detail_id = 7", BigDecimal.class, id));
            money(300_000, db.queryForObject(
                    "SELECT unit_price FROM order_item WHERE order_id = ? AND detail_id = 8", BigDecimal.class, id));
            money(420_000, orderRow(id).get("total_amount"));
        }

        @Test
        @DisplayName("IT-PO-09: voucher giảm 50.000 cho đơn từ 200.000 -> lưu khuyến mãi vào đơn, tổng 250.000")
        void itc009() {
            insertPromotion(5, "Giảm 50K", "FIXED", "50000", 200_000, "ORDER");

            Map<String, Object> o = orderRow(orderId(place(CUSTOMER_ID, buyNow("COD", 5, item(7, 2)))));

            assertEquals(5, ((Number) o.get("promotion_id")).intValue());
            assertEquals("Giảm 50K", o.get("promotion_name_snapshot"));
            money(50_000, o.get("discount_amount"));
            money(300_000, o.get("items_amount"));
            money(250_000, o.get("total_amount"));
        }

        @Test
        @DisplayName("IT-PO-10: đơn 150.000 chưa đạt tối thiểu 200.000 -> lỗi, không ghi đơn")
        void itc010() {
            insertPromotion(5, "Giảm 50K", "FIXED", "50000", 200_000, "ORDER");

            String error = rejected(CUSTOMER_ID, buyNow("COD", 5, item(7, 1)));

            assertEquals("Đơn hàng chưa đạt giá trị tối thiểu để áp dụng khuyến mãi.", error);
            assertEquals(0, count("SELECT COUNT(*) FROM orders"));
        }
    }

    // ================================================================== thông báo và Owner thấy đơn

    @Nested
    @DisplayName("Sau khi tạo đơn: thông báo và Owner thấy đơn")
    class AfterPlaced {
        @Test
        @DisplayName("IT-PO-11: đơn COD -> khách nhận 'Đặt hàng thành công', OWNER và FAMILY_MEMBER nhận 'Có đơn hàng online mới'")
        void itc011() {
            int id = orderId(place(CUSTOMER_ID, buyNow("COD", null, item(7, 1))));

            assertEquals(List.of("Đặt hàng thành công"), noticesOf(CUSTOMER_ID, id));
            assertEquals(List.of("Có đơn hàng online mới"), noticesOf(OWNER_ID, id));
            assertEquals(List.of("Có đơn hàng online mới"), noticesOf(FAMILY_ID, id));
            assertEquals(List.of(), noticesOf(OTHER_CUSTOMER_ID, id));
        }

        @Test
        @DisplayName("IT-PO-12: OWNER mở tab 'Chờ xác nhận' và chi tiết -> thấy đúng đơn vừa đặt")
        void itc012() {
            Map<String, Object> result = place(CUSTOMER_ID, buyNow("COD", null, item(7, 2)));
            int id = orderId(result);

            Map<String, Object> page = getOk(OWNER_ID, "/api/orders?status=PENDING_CONFIRMATION&page=0&size=20");
            num(1, page.get("total"));
            Map<?, ?> first = (Map<?, ?>) ((List<?>) page.get("items")).get(0);
            assertEquals(result.get("orderNumber"), first.get("orderNumber"));
            num(2, first.get("itemCount"));

            Map<String, Object> d = getOk(OWNER_ID, "/api/orders/" + id);
            assertEquals("Nguyen Van A", ((Map<?, ?>) d.get("customer")).get("fullName"));
            List<?> lines = (List<?>) d.get("lines");
            assertEquals(1, lines.size());
            num(300_000, ((Map<?, ?>) lines.get(0)).get("lineTotal"));
        }

        @Test
        @DisplayName("IT-PO-13: khách khác không thấy đơn trong danh sách, mở chi tiết bị 404")
        void itc013() {
            int id = orderId(place(CUSTOMER_ID, buyNow("COD", null, item(7, 1))));

            num(0, getOk(OTHER_CUSTOMER_ID, "/api/orders?page=0&size=20").get("total"));
            loginAs(OTHER_CUSTOMER_ID);
            assertEquals(404, status(get("/api/orders/" + id)));
            // Chính khách đặt thì thấy
            num(1, getOk(CUSTOMER_ID, "/api/orders?page=0&size=20").get("total"));
        }
    }

    // ================================================================== ONLINE và hết hạn thanh toán

    @Nested
    @DisplayName("Thanh toán ONLINE và hết hạn - opt [paymentMethod = ONLINE] (bước 46-66)")
    class OnlinePayment {
        @Test
        @DisplayName("IT-PO-14: đơn ONLINE -> AWAITING_PAYMENT, hạn thanh toán sau 10 phút, Owner chưa được báo")
        void itc014() {
            int id = orderId(place(CUSTOMER_ID, buyNow("ONLINE", null, item(7, 1))));

            assertEquals("AWAITING_PAYMENT", orderRow(id).get("order_status"));
            LocalDateTime deadline = db.queryForObject(
                    "SELECT payment_expires_at FROM orders WHERE order_id = ?", LocalDateTime.class, id);
            LocalDateTime now = LocalDateTime.now();
            assertTrue(deadline.isAfter(now.plusMinutes(9)) && deadline.isBefore(now.plusMinutes(11)),
                    "hạn thanh toán " + deadline);
            assertEquals(List.of("Đặt hàng thành công"), noticesOf(CUSTOMER_ID, id));
            assertEquals(List.of(), noticesOf(OWNER_ID, id));
        }

        @Test
        @DisplayName("IT-PO-15: quá hạn thanh toán -> EXPIRED, trả hàng đang giữ, báo khách, khách khác mua được")
        void itc015() {
            int id = orderId(place(CUSTOMER_ID, buyNow("ONLINE", null, item(7, 2))));
            db.update("UPDATE orders SET payment_expires_at = DATEADD(MINUTE, -1, LOCALTIMESTAMP) WHERE order_id = ?", id);

            assertEquals(1, (int) inTx(() -> orderService.expireUnpaidOrders()));

            Map<String, Object> o = orderRow(id);
            assertEquals("EXPIRED", o.get("order_status"));
            assertEquals("Hết hạn thanh toán", o.get("cancel_reason"));
            assertNotNull(o.get("cancelled_at"));
            assertEquals(0, count("SELECT SUM(reserved_quantity) FROM order_item WHERE order_id = ?", id));
            assertEquals(List.of("Đặt hàng thành công", "Đơn hàng đã hết hạn"), noticesOf(CUSTOMER_ID, id));
            // Hàng đã được trả lại nên khách khác đặt được
            assertDoesNotThrow(() -> place(OTHER_CUSTOMER_ID, buyNow("COD", null, item(7, 2))));
        }

        @Test
        @DisplayName("IT-PO-16: chưa tới hạn thanh toán -> không hủy đơn")
        void itc016() {
            int id = orderId(place(CUSTOMER_ID, buyNow("ONLINE", null, item(7, 1))));

            assertEquals(0, (int) inTx(() -> orderService.expireUnpaidOrders()));

            assertEquals("AWAITING_PAYMENT", orderRow(id).get("order_status"));
            assertEquals(1, count("SELECT SUM(reserved_quantity) FROM order_item WHERE order_id = ?", id));
        }
    }

    // ================================================================== CheckoutController

    @Nested
    @DisplayName("CheckoutController - alt [no session] / [logged in] (bước 11-15, 70)")
    class Controller {
        @Test
        @DisplayName("IT-PO-17: khách đã đăng nhập gọi POST /api/checkout -> 201 và đơn có trong DB")
        void itc017() {
            loginAs(CUSTOMER_ID);

            MvcResult response = post("/api/checkout", buyNow("COD", null, item(8, 1)));

            assertEquals(201, status(response));
            int id = orderId(body(response));
            assertEquals(CUSTOMER_ID, ((Number) orderRow(id).get("user_id")).intValue());
        }

        @Test
        @DisplayName("IT-PO-18: chưa đăng nhập -> 401, không ghi đơn")
        void itc018() {
            noSession();

            MvcResult response = post("/api/checkout", buyNow("COD", null, item(8, 1)));

            assertEquals(401, status(response));
            assertEquals("Vui lòng đăng nhập.", body(response).get("message"));
            assertEquals(0, count("SELECT COUNT(*) FROM orders"));
        }
    }

    // ================================================================== phí vận chuyển

    /** Địa chỉ cách cửa hàng 12 km (quá 5 km), GHN nhận ra "ward, Hà Nội" và báo phí fee. */
    private void farWithGhn(String ward, long fee) {
        when(router.drivingKm(anyDouble(), anyDouble(), anyDouble(), anyDouble())).thenReturn(OptionalDouble.of(12.0));
        when(ghn.isConfigured()).thenReturn(true);
        when(ghn.suggest(ward + ", Hà Nội")).thenReturn(new GhnClient.Suggestion("201", "1001"));
        when(ghn.provinces()).thenReturn(List.of(new GhnClient.Area("201", "Hà Nội", List.of())));
        when(ghn.wards(201)).thenReturn(List.of(new GhnClient.Area("1001", ward, List.of())));
        when(ghn.previewFee(any())).thenReturn(fee);
    }

    /** Địa chỉ cách cửa hàng 12 km, GHN chưa cấu hình / không trả lời được. */
    private void farGhnDown() {
        when(router.drivingKm(anyDouble(), anyDouble(), anyDouble(), anyDouble())).thenReturn(OptionalDouble.of(12.0));
        when(ghn.isConfigured()).thenReturn(false);
    }

    private static CreateOrderRequest buyNowSeeingFee(long seenFee, CreateOrderRequest.Item... items) {
        return new CreateOrderRequest(null, newAddress(), "COD", null, null, List.of(items), null, null,
                BigDecimal.valueOf(seenFee));
    }

    @Nested
    @DisplayName("Phí vận chuyển: ShippingFeeService thật -> CheckoutService -> bảng orders")
    class ShippingFee {
        @Test
        @DisplayName("IT-PO-19: địa chỉ cách cửa hàng 2 km -> shipping_fee = 0, total_amount = tiền hàng, không hỏi GHN")
        void itc019() {
            Map<String, Object> result = place(CUSTOMER_ID, buyNow("COD", null, item(7, 2)));

            Map<String, Object> o = orderRow(orderId(result));
            money(0, o.get("shipping_fee"));
            money(300_000, o.get("total_amount"));
            num(0, result.get("shippingFee"));
            verify(ghn, org.mockito.Mockito.never()).previewFee(any());
        }

        @Test
        @DisplayName("IT-PO-20: địa chỉ cách 12 km, GHN báo 35.000 -> shipping_fee = 35.000, total_amount = 335.000")
        void itc020() {
            farWithGhn("Phường Láng", 35_000);

            Map<String, Object> result = place(CUSTOMER_ID, buyNow("COD", null, item(7, 2)));

            Map<String, Object> o = orderRow(orderId(result));
            money(300_000, o.get("items_amount"));
            money(35_000, o.get("shipping_fee"));
            money(335_000, o.get("total_amount"));
            num(35_000, result.get("shippingFee"));
            num(335_000, result.get("totalAmount"));
        }

        @Test
        @DisplayName("IT-PO-21: địa chỉ xa, GHN không trả lời được -> lưu phí mặc định 30.000, total_amount = 180.000")
        void itc021() {
            farGhnDown();

            Map<String, Object> o = orderRow(orderId(place(CUSTOMER_ID, buyNow("COD", null, item(7, 1)))));

            money(30_000, o.get("shipping_fee"));
            money(180_000, o.get("total_amount"));
        }

        @Test
        @DisplayName("IT-PO-22: voucher giảm 50.000 + phí GHN 35.000 -> discount 50.000, ship 35.000, tổng 285.000")
        void itc022() {
            insertPromotion(5, "Giảm 50K", "FIXED", "50000", 200_000, "ORDER");
            farWithGhn("Phường Láng", 35_000);

            Map<String, Object> o = orderRow(orderId(place(CUSTOMER_ID, buyNow("COD", 5, item(7, 2)))));

            money(300_000, o.get("items_amount"));
            money(50_000, o.get("discount_amount"));
            money(35_000, o.get("shipping_fee"));
            money(285_000, o.get("total_amount"));
        }

        @Test
        @DisplayName("IT-PO-23: trang gửi phí cũ 0đ nhưng phí thật 35.000 -> lỗi, không ghi đơn, không báo, giỏ giữ nguyên")
        void itc023() {
            farWithGhn("Phường Láng", 35_000);
            db.update("INSERT INTO cart_item VALUES (5, 10, 7, 1)");
            var request = new CreateOrderRequest(null, newAddress(), "COD", null, List.of(5), null, null, null,
                    BigDecimal.ZERO);

            String error = rejected(CUSTOMER_ID, request);

            assertEquals("Phí vận chuyển vừa thay đổi thành 35.000đ, vui lòng kiểm tra lại tổng tiền rồi đặt hàng.",
                    error);
            assertEquals(0, count("SELECT COUNT(*) FROM orders"));
            assertEquals(0, count("SELECT COUNT(*) FROM order_item"));
            assertEquals(0, count("SELECT COUNT(*) FROM notification"));
            assertEquals(1, count("SELECT COUNT(*) FROM cart_item WHERE cart_item_id = 5"));
        }

        @Test
        @DisplayName("IT-PO-24: chọn địa chỉ đã lưu (5 Kim Mã, Phường Kim Mã) -> tính phí theo địa chỉ đó, lưu phí GHN 28.000")
        void itc024() {
            db.update("INSERT INTO shipping_address VALUES"
                    + " (3, 10, 'Tran Thi B', '0987654321', '01', 'Hà Nội', '00001', 'Phường Kim Mã', '5 Kim Mã', 1, 0)");
            farWithGhn("Phường Kim Mã", 28_000);
            var request = new CreateOrderRequest(3, null, "COD", null, null, List.of(item(8, 1)), null);

            Map<String, Object> o = orderRow(orderId(place(CUSTOMER_ID, request)));

            verify(geocoder).locateNear(eq("5 Kim Mã"), eq("Phường Kim Mã"), any(), eq(5.0));
            verify(ghn).suggest("Phường Kim Mã, Hà Nội");
            money(28_000, o.get("shipping_fee"));
            money(328_000, o.get("total_amount"));
        }

        @Test
        @DisplayName("IT-PO-25: trang Đặt hàng lấy phí 35.000 qua /shipping-fee rồi gửi lại khi đặt -> đặt được, đơn lưu đúng 35.000")
        void itc025() {
            farWithGhn("Phường Láng", 35_000);
            loginAs(CUSTOMER_ID);

            MvcResult quoted = post("/api/checkout/shipping-fee",
                    new CheckoutController.ShippingFeeRequest("Hà Nội", "Phường Láng", "12 Chùa Láng"));
            assertEquals(200, status(quoted));
            Map<String, Object> quote = body(quoted);
            long seen = ((Number) quote.get("shippingFee")).longValue();
            Map<String, Object> result = place(CUSTOMER_ID, buyNowSeeingFee(seen, item(7, 1)));

            assertEquals(35_000, seen);
            assertEquals("GHN", quote.get("source"));
            assertEquals(12.0, ((Number) quote.get("distanceKm")).doubleValue());
            money(35_000, orderRow(orderId(result)).get("shipping_fee"));
            // Trang Đặt hàng và lúc tạo đơn dùng chung bộ nhớ tạm: chỉ hỏi GHN 1 lần
            verify(ghn, times(1)).previewFee(any());
        }

        @Test
        @DisplayName("IT-PO-26: 2 đơn liên tiếp cùng Phường -> chỉ hỏi GHN 1 lần, cả 2 đơn cùng phí 35.000")
        void itc026() {
            farWithGhn("Phường Láng", 35_000);

            int first = orderId(place(CUSTOMER_ID, buyNow("COD", null, item(8, 1))));
            int second = orderId(place(CUSTOMER_ID, buyNow("COD", null, item(8, 1))));

            verify(ghn, times(1)).previewFee(any());
            money(35_000, orderRow(first).get("shipping_fee"));
            money(35_000, orderRow(second).get("shipping_fee"));
        }

        @Test
        @DisplayName("IT-PO-27: OWNER mở chi tiết đơn -> thấy phí vận chuyển 35.000 và tổng 335.000 đúng như trong DB")
        void itc027() {
            farWithGhn("Phường Láng", 35_000);
            int id = orderId(place(CUSTOMER_ID, buyNow("COD", null, item(7, 2))));

            Map<String, Object> d = getOk(OWNER_ID, "/api/orders/" + id);

            num(300_000, d.get("itemsAmount"));
            num(35_000, d.get("shippingFee"));
            num(335_000, d.get("totalAmount"));
        }

        @Test
        @DisplayName("IT-PO-28: đơn ONLINE có phí ship -> AWAITING_PAYMENT, total_amount (số tiền phải trả) đã gồm phí ship")
        void itc028() {
            farGhnDown();

            Map<String, Object> result = place(CUSTOMER_ID, buyNow("ONLINE", null, item(7, 1)));

            Map<String, Object> o = orderRow(orderId(result));
            assertEquals("AWAITING_PAYMENT", o.get("order_status"));
            money(30_000, o.get("shipping_fee"));
            money(180_000, o.get("total_amount"));
            num(10, result.get("paymentHoldMinutes"));
        }

        @Test
        @DisplayName("IT-PO-29: chưa đăng nhập gọi /shipping-fee -> 401, không gọi GHN / bản đồ")
        void itc029() {
            noSession();

            MvcResult response = post("/api/checkout/shipping-fee",
                    new CheckoutController.ShippingFeeRequest("Hà Nội", "Phường Láng", "12 Chùa Láng"));

            assertEquals(401, status(response));
            org.mockito.Mockito.verifyNoInteractions(ghn, geocoder, router);
        }
    }
}
