package com.thors.it;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;

import com.cloudinary.Cloudinary;
import com.cloudinary.Uploader;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.thors.integration.otp.OtpSender;
import com.thors.module.account.entity.Account;
import com.thors.module.account.repository.AccountRepository;
import com.thors.module.order.client.GhnClient;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.imageio.ImageIO;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DelegatingDataSource;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;

/**
 * Nền chung cho các integration test của Report-5.2 (tab Account, Order, Notification, Chat): chạy cả ứng dụng
 * Spring trên H2 trong bộ nhớ với schema sinh từ database/SQL_v4.1.sql (it-v4-schema.sql), mọi dịch vụ ngoài đều
 * là đồ giả:
 *
 * <ul>
 *   <li>Mail server: {@link JavaMailSender} giả (MockitoBean).
 *   <li>OTP: {@link RecordingSender} ghi lại mã thay vì gửi email.
 *   <li>Cloudinary: {@link Uploader} giả, trả URL https://res.cloudinary.com/test-cloud/... theo folder/public_id.
 *   <li>GHN API: {@link GhnClient} giả (MockitoBean).
 * </ul>
 *
 * Mọi khóa bí mật trong local.properties đều bị ghi đè ở đây (ưu tiên cao nhất), nên test không bao giờ chạm DB
 * online chung, SMTP, Cloudinary, GHN, PayOS, Facebook hay Gemini thật.
 */
@SpringBootTest(
        properties = {
            "spring.datasource.url=jdbc:h2:mem:thors_it;MODE=MySQL;DB_CLOSE_DELAY=-1;DATABASE_TO_LOWER=TRUE;NON_KEYWORDS=USER,VALUE;LOCK_TIMEOUT=15000",
            "spring.datasource.username=sa",
            "spring.datasource.password=",
            "spring.datasource.hikari.connection-init-sql=SET TIME ZONE 'UTC'",
            "spring.sql.init.mode=always",
            "spring.sql.init.schema-locations=classpath:it-v4-schema.sql",
            "spring.mail.host=localhost",
            "spring.mail.username=",
            "spring.mail.password=",
            "thors.delivery.email-enabled=true",
            "thors.delivery.email-from=no-reply@thors.test",
            "thors.auth.otp-secret=test-only-key-at-least-32-characters-long",
            "thors.google.enabled=false",
            "thors.google.client-id=",
            "thors.google.client-secret=",
            "thors.facebook.enabled=false",
            "thors.facebook.page-token=",
            "FACEBOOK_ENABLED=false",
            "FACEBOOK_CLIENT_ID=",
            "FACEBOOK_CLIENT_SECRET=",
            "thors.bootstrap.enabled=false",
            "thors.payos.enabled=false",
            "thors.payos.client-id=",
            "thors.payos.api-key=",
            "thors.payos.checksum-key=",
            "thors.image-search.enabled=false",
            "thors.ai.gemini-api-key=",
            "cloudinary.cloud-name=test-cloud",
            "cloudinary.api-key=test-key",
            "cloudinary.api-secret=test-secret",
            "thors.ghn.base-url=http://127.0.0.1:9/ghn",
            "thors.ghn.token=test-token",
            "thors.ghn.shop-id=1",
            "thors.ghn.webhook-secret=" + IntegrationTestBase.GHN_WEBHOOK_KEY,
            "thors.ghn.poll-enabled=true",
            "thors.ghn.poll-interval-ms=3600000",
            "thors.warehouse.default-racks=false"
        })
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(IntegrationTestBase.Fakes.class)
abstract class IntegrationTestBase {
    static final String GHN_WEBHOOK_KEY = "it-ghn-webhook-key";
    static final String PASSWORD = "Strong-password-123";
    static final String CLOUD = "https://res.cloudinary.com/test-cloud/image/upload/v1700000000/";

    /** Mọi bảng của SQL_v4.1 (schema test không có khóa ngoại nên xóa theo thứ tự nào cũng được). */
    static final List<String> TABLES = List.of(
            "audit_log", "cart_item", "category", "chat_knowledge", "chat_message", "media", "notification",
            "order_item", "orders", "payment", "product", "product_detail", "product_location", "product_unit",
            "promotion", "promotion_product", "rack", "return_request", "return_request_item", "shelf_level",
            "shipment", "shipping_address", "stock_adjustment", "stock_count", "stock_count_item", "stock_receipt",
            "stock_receipt_item", "supplier_settlement", "`user`", "website_setting");

    @TestConfiguration
    static class Fakes {
        @Bean
        @Primary
        RecordingSender itOtpSender() {
            return new RecordingSender();
        }

        @Bean
        Uploader itCloudinaryUploader() {
            return Mockito.mock(Uploader.class);
        }

        /** Cloudinary thật về cấu hình (cloud test-cloud) nhưng uploader() là đồ giả, không gọi mạng. */
        @Bean
        @Primary
        Cloudinary itCloudinary(Uploader uploader) {
            return new Cloudinary(
                    Map.of("cloud_name", "test-cloud", "api_key", "test-key", "api_secret", "test-secret", "secure", true)) {
                @Override
                public Uploader uploader() {
                    return uploader;
                }
            };
        }

        /** Đổi vài câu SQL riêng của MySQL sang cú pháp H2 trước khi gửi xuống (không sửa src/main). */
        @Bean
        static BeanPostProcessor mysqlOnH2() {
            return new BeanPostProcessor() {
                @Override
                public Object postProcessAfterInitialization(Object bean, String name) {
                    return bean instanceof DataSource ds && !(bean instanceof MysqlOnH2DataSource)
                            ? new MysqlOnH2DataSource(ds)
                            : bean;
                }
            };
        }
    }

    /**
     * DataSource đổi cú pháp MySQL sang H2 trong mọi câu SQL:
     *
     * <ul>
     *   <li>IF(a, b, c) → CASEWHEN(a, b, c)
     *   <li>DATE_ADD(x, INTERVAL n UNIT) / DATE_SUB(...) → DATEADD(UNIT, ±n, x)
     *   <li>UTC_TIMESTAMP() → LOCALTIMESTAMP (phiên H2 đặt múi giờ UTC)
     * </ul>
     */
    static class MysqlOnH2DataSource extends DelegatingDataSource {
        private static final Pattern MYSQL_IF = Pattern.compile("(?<![A-Za-z0-9_])IF\\(");
        private static final Pattern DATE_MATH = Pattern.compile(
                "DATE_(ADD|SUB)\\(\\s*([^,]+?)\\s*,\\s*INTERVAL\\s+(\\?|-?\\d+)\\s+(\\w+)\\s*\\)", Pattern.CASE_INSENSITIVE);

        MysqlOnH2DataSource(DataSource target) {
            super(target);
        }

        static String rewrite(String sql) {
            String out = MYSQL_IF.matcher(sql).replaceAll("CASEWHEN(");
            Matcher m = DATE_MATH.matcher(out);
            StringBuilder sb = new StringBuilder();
            while (m.find()) {
                String amount = m.group(3).equals("?") ? "CAST(? AS INT)" : m.group(3);
                if (m.group(1).equalsIgnoreCase("SUB")) amount = "-1 * " + amount;
                m.appendReplacement(sb, Matcher.quoteReplacement(
                        "DATEADD(" + m.group(4) + ", " + amount + ", " + m.group(2) + ")"));
            }
            m.appendTail(sb);
            return sb.toString().replace("UTC_TIMESTAMP()", "LOCALTIMESTAMP");
        }

        static Object[] rewrite(Object[] args) {
            if (args != null && args.length > 0 && args[0] instanceof String sql) args[0] = rewrite(sql);
            return args;
        }

        static Object invoke(Object target, Method m, Object[] args) throws Throwable {
            try {
                return m.invoke(target, args);
            } catch (InvocationTargetException e) {
                throw e.getCause();
            }
        }

        static Statement statement(Statement target) {
            return (Statement) Proxy.newProxyInstance(
                    MysqlOnH2DataSource.class.getClassLoader(),
                    new Class<?>[] {Statement.class},
                    (p, m, args) -> invoke(target, m,
                            m.getName().startsWith("execute") || m.getName().equals("addBatch") ? rewrite(args) : args));
        }

        /** Cột tự tăng của từng bảng (tên bảng chữ thường). */
        private static volatile Map<String, String> identity;

        private static final Pattern INSERT_INTO = Pattern.compile("^\\s*INSERT\\s+(?:IGNORE\\s+)?INTO\\s+`?(\\w+)`?",
                Pattern.CASE_INSENSITIVE);

        static Map<String, String> identity(Connection c) throws SQLException {
            if (identity == null) {
                Map<String, String> map = new ConcurrentHashMap<>();
                try (var st = c.createStatement();
                        var rs = st.executeQuery("SELECT table_name, column_name FROM information_schema.columns"
                                + " WHERE is_identity = 'YES'")) {
                    while (rs.next()) map.put(rs.getString(1).toLowerCase(), rs.getString(2));
                }
                identity = map;
            }
            return identity;
        }

        /**
         * H2 trả cả các cột có DEFAULT (order_date, created_at...) trong getGeneratedKeys(), làm KeyHolder.getKey()
         * lỗi "multiple keys". MySQL chỉ trả cột AUTO_INCREMENT: xin đúng cột tự tăng của bảng.
         */
        static Object prepare(Connection target, Method m, Object[] args) throws Throwable {
            if (MultiTableUpdate.matches((String) args[0])) return MultiTableUpdate.statement(target, (String) args[0]);
            if (args.length == 2 && args[1] instanceof Integer flag && flag == Statement.RETURN_GENERATED_KEYS) {
                Matcher t = INSERT_INTO.matcher((String) args[0]);
                String column = t.find() ? identity(target).get(t.group(1).toLowerCase()) : null;
                if (column != null) return target.prepareStatement((String) args[0], new String[] {column});
            }
            return invoke(target, m, args);
        }

        static Connection connection(Connection target) {
            return (Connection) Proxy.newProxyInstance(
                    MysqlOnH2DataSource.class.getClassLoader(),
                    new Class<?>[] {Connection.class},
                    (p, m, args) -> {
                        String n = m.getName();
                        if (n.equals("prepareStatement")) return prepare(target, m, rewrite(args));
                        if (n.equals("prepareCall") || n.equals("nativeSQL"))
                            return invoke(target, m, rewrite(args));
                        Object result = invoke(target, m, args);
                        return n.equals("createStatement") ? statement((Statement) result) : result;
                    });
        }

        @Override
        public Connection getConnection() throws SQLException {
            return connection(utc(super.getConnection()));
        }

        @Override
        public Connection getConnection(String username, String password) throws SQLException {
            return connection(utc(super.getConnection(username, password)));
        }

        /** Phiên DB theo giờ UTC như MySQL thật (SET time_zone = '+00:00'): NOW() / UTC_TIMESTAMP() là giờ UTC. */
        static Connection utc(Connection c) throws SQLException {
            try (Statement st = c.createStatement()) {
                st.execute("SET TIME ZONE 'UTC'");
            }
            return c;
        }
    }

    /**
     * H2 không có UPDATE nhiều bảng của MySQL ({@code UPDATE a x JOIN b y ON ... SET x.c = ..., y.d = ... WHERE ...}).
     * PreparedStatement giả ghi lại tham số, khi chạy thì: (1) SELECT các dòng khớp kèm giá trị mới của từng cột
     * (tính trên dữ liệu trước khi sửa, như MySQL), (2) UPDATE từng bảng theo khóa chính. Trả số dòng khớp.
     */
    static class MultiTableUpdate {
        private static final Pattern SQL = Pattern.compile(
                "^\\s*UPDATE\\s+(\\w+)\\s+(\\w+)\\s+JOIN\\s+(\\((?:[^()]|\\([^()]*\\))*\\)|\\w+)\\s+(\\w+)\\s+ON\\s+(.+?)"
                        + "\\s+SET\\s+(.+?)(?:\\s+WHERE\\s+(.+?))?\\s*$",
                Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
        private static final Pattern ASSIGN = Pattern.compile("^\\s*(\\w+)\\.(\\w+)\\s*=\\s*(.+?)\\s*$", Pattern.DOTALL);

        record Assign(String alias, String column, String expr) {}

        static boolean matches(String sql) {
            return SQL.matcher(sql).matches();
        }

        static int marks(String s) {
            int n = 0;
            boolean quoted = false;
            for (char c : s.toCharArray()) {
                if (c == '\'') quoted = !quoted;
                else if (c == '?' && !quoted) n++;
            }
            return n;
        }

        static List<String> splitTopLevel(String s) {
            List<String> parts = new java.util.ArrayList<>();
            int depth = 0, start = 0;
            boolean quoted = false;
            for (int i = 0; i < s.length(); i++) {
                char c = s.charAt(i);
                if (c == '\'') quoted = !quoted;
                else if (!quoted && c == '(') depth++;
                else if (!quoted && c == ')') depth--;
                else if (!quoted && depth == 0 && c == ',') {
                    parts.add(s.substring(start, i));
                    start = i + 1;
                }
            }
            parts.add(s.substring(start));
            return parts;
        }

        /** Một lệnh set*(index, ...) đã ghi lại, phát lại lên statement thật ở vị trí mới. */
        record Param(Method method, Object[] args) {
            void apply(java.sql.PreparedStatement ps, int index) throws Throwable {
                Object[] copy = args.clone();
                copy[0] = index;
                MysqlOnH2DataSource.invoke(ps, method, copy);
            }
        }

        static int execute(Connection c, String sql, Map<Integer, Param> params) throws Throwable {
            Matcher m = SQL.matcher(sql);
            if (!m.matches()) throw new SQLException("Not a multi-table UPDATE: " + sql);
            String t1 = m.group(1), a = m.group(2), t2 = m.group(3), b = m.group(4), on = m.group(5);
            String where = m.group(7);
            List<Assign> assigns = new java.util.ArrayList<>();
            for (String part : splitTopLevel(m.group(6))) {
                Matcher x = ASSIGN.matcher(part);
                if (!x.matches()) throw new SQLException("Unsupported SET item: " + part);
                assigns.add(new Assign(x.group(1), x.group(2), x.group(3)));
            }
            boolean derived = t2.startsWith("(");
            String pkA = MysqlOnH2DataSource.identity(c).get(t1.toLowerCase());
            String pkB = derived ? null : MysqlOnH2DataSource.identity(c).get(t2.toLowerCase());

            // Vị trí tham số trong câu gốc: bảng 2 (subquery), ON, từng giá trị SET, WHERE
            int next = 1;
            List<Integer> joinParams = range(next, marks(derived ? t2 : "") + marks(on));
            next += joinParams.size();
            List<List<Integer>> setParams = new java.util.ArrayList<>();
            for (Assign s : assigns) {
                setParams.add(range(next, marks(s.expr())));
                next += marks(s.expr());
            }
            List<Integer> whereParams = range(next, where == null ? 0 : marks(where));

            StringBuilder select = new StringBuilder("SELECT " + a + "." + pkA + ", " + (pkB == null ? "NULL" : b + "." + pkB));
            for (Assign s : assigns) select.append(", (").append(s.expr()).append(")");
            select.append(" FROM ").append(t1).append(' ').append(a).append(" JOIN ").append(t2).append(' ').append(b)
                    .append(" ON ").append(on);
            if (where != null) select.append(" WHERE ").append(where);

            List<Object[]> rows = new java.util.ArrayList<>();
            try (var ps = c.prepareStatement(select.toString())) {
                int i = 1;
                for (List<Integer> group : setParams) for (int p : group) params.get(p).apply(ps, i++);
                for (int p : joinParams) params.get(p).apply(ps, i++);
                for (int p : whereParams) params.get(p).apply(ps, i++);
                try (var rs = ps.executeQuery()) {
                    while (rs.next()) {
                        Object[] row = new Object[assigns.size() + 2];
                        for (int k = 0; k < row.length; k++) row[k] = rs.getObject(k + 1);
                        rows.add(row);
                    }
                }
            }
            for (Object[] row : rows) {
                update(c, t1, pkA, row[0], assigns, a, row);
                if (pkB != null) update(c, t2, pkB, row[1], assigns, b, row);
            }
            return rows.size();
        }

        static void update(Connection c, String table, String pk, Object key, List<Assign> assigns, String alias, Object[] row)
                throws SQLException {
            StringBuilder sql = new StringBuilder();
            List<Object> values = new java.util.ArrayList<>();
            for (int k = 0; k < assigns.size(); k++) {
                if (!assigns.get(k).alias().equalsIgnoreCase(alias)) continue;
                sql.append(sql.length() == 0 ? "" : ", ").append(assigns.get(k).column()).append(" = ?");
                values.add(row[k + 2]);
            }
            if (sql.length() == 0) return;
            try (var ps = c.prepareStatement("UPDATE " + table + " SET " + sql + " WHERE " + pk + " = ?")) {
                for (int i = 0; i < values.size(); i++) ps.setObject(i + 1, values.get(i));
                ps.setObject(values.size() + 1, key);
                ps.executeUpdate();
            }
        }

        static List<Integer> range(int from, int count) {
            List<Integer> out = new java.util.ArrayList<>();
            for (int i = 0; i < count; i++) out.add(from + i);
            return out;
        }

        static java.sql.PreparedStatement statement(Connection c, String sql) {
            Map<Integer, Param> params = new java.util.HashMap<>();
            int[] lastCount = {-1};
            boolean[] closed = {false};
            return (java.sql.PreparedStatement) Proxy.newProxyInstance(
                    MultiTableUpdate.class.getClassLoader(),
                    new Class<?>[] {java.sql.PreparedStatement.class},
                    (p, m, args) -> {
                        String n = m.getName();
                        if (n.startsWith("set") && args != null && args.length >= 2 && args[0] instanceof Integer i) {
                            params.put(i, new Param(m, args));
                            return null;
                        }
                        switch (n) {
                            case "clearParameters" -> params.clear();
                            case "executeUpdate", "executeLargeUpdate" -> {
                                lastCount[0] = execute(c, sql, params);
                                return n.equals("executeUpdate") ? (Object) lastCount[0] : (Object) (long) lastCount[0];
                            }
                            case "execute" -> {
                                lastCount[0] = execute(c, sql, params);
                                return false;
                            }
                            case "getUpdateCount" -> {
                                return lastCount[0];
                            }
                            case "getLargeUpdateCount" -> {
                                return (long) lastCount[0];
                            }
                            case "close" -> closed[0] = true;
                            case "isClosed" -> {
                                return closed[0];
                            }
                            case "getConnection" -> {
                                return c;
                            }
                            case "unwrap" -> throw new SQLException("unwrap not supported");
                            case "isWrapperFor", "getMoreResults", "isPoolable", "isCloseOnCompletion" -> {
                                return false;
                            }
                            case "toString" -> {
                                return "MultiTableUpdate[" + sql + "]";
                            }
                            case "hashCode" -> {
                                return System.identityHashCode(p);
                            }
                            case "equals" -> {
                                return p == args[0];
                            }
                            default -> {
                                if (n.startsWith("execute") || n.equals("addBatch"))
                                    throw new SQLException("Not supported on multi-table UPDATE: " + n);
                            }
                        }
                        Class<?> r = m.getReturnType();
                        if (r == int.class) return 0;
                        if (r == long.class) return 0L;
                        if (r == boolean.class) return false;
                        return null;
                    });
        }
    }

    static class RecordingSender implements OtpSender {
        final Map<String, String> codes = new ConcurrentHashMap<>();

        public void send(String channel, String destination, String code, int seconds) {
            codes.put(destination, code);
        }

        public boolean available(String channel) {
            return "EMAIL".equals(channel);
        }
    }

    @MockitoBean JavaMailSender mailSender;
    @MockitoBean GhnClient ghn;

    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired JdbcTemplate db;
    @Autowired AccountRepository users;
    @Autowired PasswordEncoder passwords;
    @Autowired RecordingSender otpSender;
    @Autowired Uploader uploader;

    @BeforeEach
    void resetDatabaseAndFakes() throws Exception {
        for (String table : TABLES) db.update("DELETE FROM " + table);
        otpSender.codes.clear();
        Mockito.reset(uploader);
        // Cloudinary giả: trả secure_url theo đúng folder/public_id backend yêu cầu
        Mockito.when(uploader.upload(Mockito.any(), Mockito.anyMap())).thenAnswer(inv -> {
            Map<?, ?> o = inv.getArgument(1);
            Object publicId = o.get("public_id") == null ? java.util.UUID.randomUUID() : o.get("public_id");
            String id = o.get("folder") + "/" + publicId;
            return Map.of("secure_url", CLOUD + id + ".png", "public_id", id);
        });
        Mockito.when(uploader.destroy(Mockito.anyString(), Mockito.anyMap())).thenReturn(Map.of("result", "ok"));
        Mockito.when(ghn.isConfigured()).thenReturn(true);
    }

    // ------------------------------------------------------------------ tài khoản

    /** Tài khoản đã xác minh email, mật khẩu {@link #PASSWORD}. creator = người tạo (null = tự đăng ký). */
    Account account(String role, String name, String email, String phone, Integer creator) {
        return users.create(role, name, passwords.encode(PASSWORD), email, phone, "ACTIVE", creator, null, true);
    }

    Account account(String role, String name, String email) {
        return account(role, name, email, null, null);
    }

    // ------------------------------------------------------------------ HTTP

    MockHttpServletResponse send(MockHttpServletRequestBuilder request, MockHttpSession session) throws Exception {
        if (session != null) request.session(session);
        var r = mvc.perform(request.with(csrf())).andReturn().getResponse();
        r.setCharacterEncoding(StandardCharsets.UTF_8.name());
        return r;
    }

    MockHttpServletResponse sendJson(MockHttpServletRequestBuilder request, Object body, MockHttpSession session)
            throws Exception {
        return send(request.contentType(MediaType.APPLICATION_JSON).content(json.writeValueAsString(body)), session);
    }

    MockHttpServletResponse get(String path, MockHttpSession session) throws Exception {
        return send(MockMvcRequestBuilders.get(path), session);
    }

    MockHttpServletResponse post(String path, Object body, MockHttpSession session) throws Exception {
        return body == null
                ? send(MockMvcRequestBuilders.post(path), session)
                : sendJson(MockMvcRequestBuilders.post(path), body, session);
    }

    MockHttpServletResponse put(String path, Object body, MockHttpSession session) throws Exception {
        return sendJson(MockMvcRequestBuilders.put(path), body, session);
    }

    MockHttpServletResponse patch(String path, Object body, MockHttpSession session) throws Exception {
        return body == null
                ? send(MockMvcRequestBuilders.patch(path), session)
                : sendJson(MockMvcRequestBuilders.patch(path), body, session);
    }

    MockHttpServletResponse loginResponse(String email, String password, MockHttpSession session) throws Exception {
        return sendJson(MockMvcRequestBuilders.post("/api/auth/login"),
                Map.of("identifier", email, "password", password), session);
    }

    MockHttpSession login(Account a) throws Exception {
        return login(a.email(), PASSWORD);
    }

    MockHttpSession login(String email) throws Exception {
        return login(email, PASSWORD);
    }

    MockHttpSession login(String email, String password) throws Exception {
        var s = new MockHttpSession();
        var r = loginResponse(email, password, s);
        assertEquals(200, r.getStatus(), "Đăng nhập " + email + ": " + r.getContentAsString());
        return s;
    }

    JsonNode body(MockHttpServletResponse r) throws Exception {
        return json.readTree(r.getContentAsString(StandardCharsets.UTF_8));
    }

    /** Kiểm tra lỗi API: đúng HTTP status, code và message. */
    void error(MockHttpServletResponse r, int status, String code, String message) throws Exception {
        assertEquals(status, r.getStatus(), r.getContentAsString());
        JsonNode b = body(r);
        assertEquals(code, b.path("code").asText(), b.toString());
        assertEquals(message, b.path("message").asText(), b.toString());
    }

    // ------------------------------------------------------------------ DB

    int count(String sql, Object... args) {
        Integer n = db.queryForObject(sql, Integer.class, args);
        return n == null ? 0 : n;
    }

    String string(String sql, Object... args) {
        return db.queryForObject(sql, String.class, args);
    }

    int insert(String sql, Object... args) {
        var keys = new GeneratedKeyHolder();
        db.update(c -> {
            var ps = c.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS);
            for (int i = 0; i < args.length; i++) ps.setObject(i + 1, args[i]);
            return ps;
        }, keys);
        return ((Number) keys.getKeyList().get(0).values().iterator().next()).intValue();
    }

    /** Tiêu đề các thông báo của một người, cũ trước mới sau. */
    List<String> notificationTitles(int userId) {
        return db.queryForList(
                "SELECT title FROM notification WHERE user_id = ? ORDER BY notification_id", String.class, userId);
    }

    List<String> notificationMessages(int userId) {
        return db.queryForList(
                "SELECT message FROM notification WHERE user_id = ? ORDER BY notification_id", String.class, userId);
    }

    /** Thêm thẳng 1 thông báo vào DB test; trả notification_id. */
    int notification(int userId, String type, String title, boolean read) {
        return insert("INSERT INTO notification (user_id, title, message, type, read_at, created_at)"
                        + " VALUES (?, ?, 'Nội dung', ?, ?, ?)",
                userId, title, type, read ? LocalDateTime.now() : null, LocalDateTime.now());
    }

    // ------------------------------------------------------------------ sản phẩm

    int category(String name, Integer parentId) {
        return insert("INSERT INTO category (category_name, parent_id, status) VALUES (?, ?, 'ACTIVE')", name, parentId);
    }

    int product(int categoryId, String name) {
        return insert("INSERT INTO product (category_id, product_name, description, status) VALUES (?, ?, ?, 'ACTIVE')",
                categoryId, name, name + " chất cotton");
    }

    int variant(int productId, String size, String color, long price, int stock) {
        return insert("INSERT INTO product_detail (product_id, size, color, price, stock_quantity, online_sales_enabled,"
                        + " status) VALUES (?, ?, ?, ?, ?, 1, 'ACTIVE')",
                productId, size, color, price, stock);
    }

    int productImage(int productId, String url) {
        return insert("INSERT INTO media (owner_type, owner_id, url, is_primary) VALUES ('PRODUCT', ?, ?, 1)",
                productId, url);
    }

    int stock(int detailId) {
        return count("SELECT stock_quantity FROM product_detail WHERE detail_id = ?", detailId);
    }

    // ------------------------------------------------------------------ ảnh

    /** Ảnh PNG nhiễu ngẫu nhiên (khó nén), side x side pixel. */
    static byte[] png(int side) throws Exception {
        var img = new BufferedImage(side, side, BufferedImage.TYPE_INT_RGB);
        var random = new Random(42);
        for (int y = 0; y < side; y++) for (int x = 0; x < side; x++) img.setRGB(x, y, random.nextInt(0xFFFFFF));
        var out = new ByteArrayOutputStream();
        ImageIO.write(img, "png", out);
        return out.toByteArray();
    }

    static byte[] jpg(int side) throws Exception {
        var img = new BufferedImage(side, side, BufferedImage.TYPE_INT_RGB);
        for (int y = 0; y < side; y++) for (int x = 0; x < side; x++) img.setRGB(x, y, (x * 7 + y * 13) & 0xFFFFFF);
        var out = new ByteArrayOutputStream();
        ImageIO.write(img, "jpg", out);
        return out.toByteArray();
    }
}
