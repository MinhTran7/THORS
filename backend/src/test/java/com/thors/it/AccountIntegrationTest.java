package com.thors.it;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;

import com.fasterxml.jackson.databind.JsonNode;
import com.thors.module.account.entity.Account;
import com.thors.module.promotion.service.ShopTime;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpMethod;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.mock.web.MockMultipartFile;

/**
 * Integration test tab "Account" (IT-ACC-01..30) của Report-5.2_Integration Test: AccountController /
 * AuthController / PasswordResetRequestController / AuditLogController ↔ AccountService / AvatarImageService /
 * AuthService / AuditLogService ↔ AccountRepository / AuditLogRepository ↔ DB, cùng SecurityConfig và phiên đăng nhập.
 * Cloudinary và MailServer là đồ giả (xem IntegrationTestBase).
 */
class AccountIntegrationTest extends IntegrationTestBase {

    Account admin;
    Account owner;
    Account family;
    Account customer;
    Account customerB;

    @BeforeEach
    void seed() {
        admin = account("ADMIN", "Quản trị viên", "admin@example.com");
        owner = account("OWNER", "Chủ shop Minh", "owner@example.com", "0901000001", admin.id());
        family = account("FAMILY_MEMBER", "Người nhà Lan", "family@example.com", "0901000002", owner.id());
        customer = account("CUSTOMER", "Khách A", "customer@example.com", "0901000003", null);
        customerB = account("CUSTOMER", "Khách B", "customer-b@example.com", "0987654321", null);
    }

    // ------------------------------------------------------------------ Hàm phụ

    MockHttpServletResponse avatar(MockHttpSession s, MockMultipartFile file) throws Exception {
        return send(multipart(HttpMethod.PUT, "/api/accounts/profile/avatar").file(file), s);
    }

    Map<String, Object> userRow(int id) {
        return db.queryForMap("SELECT full_name, phone, avatar_url, account_status, password_hash FROM `user` WHERE user_id = ?", id);
    }

    int audits(String action, int target) {
        return count("SELECT COUNT(*) FROM audit_log WHERE action_type = ? AND entity_id = ?", action, target);
    }

    int allAudits() {
        return count("SELECT COUNT(*) FROM audit_log");
    }

    Map<String, Object> newAccount(String role, String email, String password, String confirm) {
        Map<String, Object> b = new HashMap<>();
        b.put("fullName", "Trần Văn Mới");
        b.put("email", email);
        b.put("phone", "0905555666");
        b.put("role", role);
        b.put("password", password);
        b.put("confirmPassword", confirm);
        return b;
    }

    /** Ảnh đại diện cũ của tài khoản (đúng dạng đường dẫn AvatarImageService tạo ra). */
    String oldAvatar(Account a) {
        String url = CLOUD + "thors/avatars/u" + a.id() + "_old123.png";
        db.update("UPDATE `user` SET avatar_url = ? WHERE user_id = ?", url, a.id());
        return url;
    }

    // ------------------------------------------------------------------ Hồ sơ cá nhân

    @Test
    @DisplayName("IT-ACC-01: Xem hồ sơ trả đúng thông tin và tên người tạo")
    void itAcc01() throws Exception {
        db.update("UPDATE `user` SET avatar_url = ? WHERE user_id = ?", CLOUD + "thors/avatars/u1_a.png", family.id());
        var r = get("/api/accounts/profile", login(family));
        assertEquals(200, r.getStatus(), r.getContentAsString());
        JsonNode p = body(r);
        Map<String, Object> row = userRow(family.id());
        assertEquals(family.id(), p.path("id").asInt());
        assertEquals(row.get("full_name"), p.path("fullName").asText());
        assertEquals("family@example.com", p.path("email").asText());
        assertEquals(row.get("phone"), p.path("phone").asText());
        assertEquals("FAMILY_MEMBER", p.path("role").asText());
        assertEquals(row.get("avatar_url"), p.path("avatarUrl").asText());
        assertEquals("Chủ shop Minh", p.path("createdByName").asText());
    }

    @Test
    @DisplayName("IT-ACC-02: Cập nhật hồ sơ lưu xuống DB, chuẩn hóa dữ liệu và ghi audit")
    void itAcc02() throws Exception {
        var s = login(customer);
        var r = patch("/api/accounts/profile", Map.of("fullName", "  Nguyễn Văn B ", "phone", "0912.345-678"), s);
        assertEquals(200, r.getStatus(), r.getContentAsString());
        JsonNode p = body(get("/api/accounts/profile", s));
        assertEquals("Nguyễn Văn B", p.path("fullName").asText());
        assertEquals("0912345678", p.path("phone").asText());
        assertEquals("0912345678", userRow(customer.id()).get("phone"));
        assertEquals(1, audits("PROFILE_UPDATE", customer.id()));
    }

    @Test
    @DisplayName("IT-ACC-03: Không cho dùng số điện thoại đã thuộc tài khoản khác")
    void itAcc03() throws Exception {
        var s = login(customer);
        Map<String, Object> before = userRow(customer.id());
        int auditsBefore = allAudits();
        error(patch("/api/accounts/profile", Map.of("fullName", "Khách A", "phone", "0987654321"), s), 409, "PHONE_IN_USE",
                "Số điện thoại đã được sử dụng.");
        assertEquals(before, userRow(customer.id()));
        assertEquals(auditsBefore, allAudits());
    }

    @Test
    @DisplayName("IT-ACC-04: Số điện thoại sai định dạng bị từ chối")
    void itAcc04() throws Exception {
        var s = login(customer);
        Map<String, Object> before = userRow(customer.id());
        var r = patch("/api/accounts/profile", Map.of("fullName", "Nguyễn Văn B", "phone", "12345"), s);
        assertEquals(400, r.getStatus(), r.getContentAsString());
        assertEquals("Số điện thoại gồm 10 chữ số, bắt đầu bằng 0.", body(r).path("message").asText());
        assertEquals(before, userRow(customer.id()));
    }

    @Test
    @DisplayName("IT-ACC-05: Đổi ảnh đại diện: tải lên Cloudinary, lưu URL, xóa ảnh cũ")
    void itAcc05() throws Exception {
        oldAvatar(customer);
        var s = login(customer);
        byte[] img = png(250);
        assertTrue(img.length > 150_000 && img.length < 250_000, "PNG ~200 KB: " + img.length);

        var r = avatar(s, new MockMultipartFile("file", "avatar.png", "image/png", img));
        assertEquals(200, r.getStatus(), r.getContentAsString());
        String url = body(r).path("avatarUrl").asText();
        assertTrue(url.matches("https://res\\.cloudinary\\.com/.+/thors/avatars/u" + customer.id() + "_[0-9a-f]{32}\\.png"), url);
        assertEquals(url, body(get("/api/accounts/profile", s)).path("avatarUrl").asText());

        ArgumentCaptor<Map> options = ArgumentCaptor.forClass(Map.class);
        verify(uploader).upload(any(), options.capture());
        assertEquals("thors/avatars", options.getValue().get("folder"));
        verify(uploader).destroy(eq("thors/avatars/u" + customer.id() + "_old123"), anyMap());
    }

    @Test
    @DisplayName("IT-ACC-06: Ảnh đại diện quá 5 MB bị từ chối, avatar giữ nguyên")
    void itAcc06() throws Exception {
        String old = oldAvatar(customer);
        var file = new MockMultipartFile("file", "big.jpg", "image/jpeg", new byte[6 * 1024 * 1024]);
        error(avatar(login(customer), file), 400, "AVATAR_SIZE", "Ảnh đại diện tối đa 5 MB.");
        verify(uploader, never()).upload(any(), anyMap());
        assertEquals(old, userRow(customer.id()).get("avatar_url"));
    }

    @Test
    @DisplayName("IT-ACC-07: File không phải ảnh (đổi đuôi .png) bị từ chối")
    void itAcc07() throws Exception {
        String old = oldAvatar(customer);
        var file = new MockMultipartFile("file", "fake.png", "image/png", "đây là văn bản".getBytes(StandardCharsets.UTF_8));
        error(avatar(login(customer), file), 400, "AVATAR_INVALID", "Chỉ nhận ảnh JPG hoặc PNG hợp lệ.");
        verify(uploader, never()).upload(any(), anyMap());
        assertEquals(old, userRow(customer.id()).get("avatar_url"));
    }

    @Test
    @DisplayName("IT-ACC-08: Gỡ ảnh đại diện")
    void itAcc08() throws Exception {
        oldAvatar(customer);
        var s = login(customer);
        assertEquals(200, send(delete("/api/accounts/profile/avatar"), s).getStatus());
        assertTrue(body(get("/api/accounts/profile", s)).path("avatarUrl").isNull());
        verify(uploader).destroy(eq("thors/avatars/u" + customer.id() + "_old123"), anyMap());
    }

    // ------------------------------------------------------------------ Quản lý tài khoản

    @Test
    @DisplayName("IT-ACC-09: Xem danh sách tài khoản có lọc và phân trang")
    void itAcc09() throws Exception {
        for (int i = 0; i < 12; i++) account("CUSTOMER", "Khách " + i, "c" + i + "@example.com");
        account("CUSTOMER", "Khách khóa", "locked@example.com");
        db.update("UPDATE `user` SET account_status = 'LOCKED' WHERE email = 'locked@example.com'");

        var r = get("/api/accounts?role=CUSTOMER&status=ACTIVE&page=0&size=10", login(admin));
        assertEquals(200, r.getStatus(), r.getContentAsString());
        JsonNode page = body(r);
        int expected = count("SELECT COUNT(*) FROM `user` WHERE role = 'CUSTOMER' AND account_status = 'ACTIVE'");
        assertEquals(expected, page.path("total").asInt());
        assertEquals((expected + 9) / 10, page.path("totalPages").asInt());
        assertEquals(10, page.path("items").size());
        for (JsonNode a : page.path("items")) {
            assertEquals("CUSTOMER", a.path("role").asText());
            assertEquals("ACTIVE", a.path("status").asText());
        }
    }

    @Test
    @DisplayName("IT-ACC-10: Bộ lọc trạng thái không hợp lệ")
    void itAcc10() throws Exception {
        error(get("/api/accounts?status=ABC", login(admin)), 400, "STATUS_FILTER", "Trạng thái lọc không hợp lệ.");
    }

    @Test
    @DisplayName("IT-ACC-11: Thống kê tài khoản khớp DB")
    void itAcc11() throws Exception {
        db.update("UPDATE `user` SET account_status = 'LOCKED' WHERE user_id = ?", customerB.id());
        var r = get("/api/accounts/summary", login(admin));
        assertEquals(200, r.getStatus(), r.getContentAsString());
        JsonNode s = body(r);
        assertEquals(count("SELECT COUNT(*) FROM `user`"), s.path("total").asInt());
        for (String role : new String[] {"ADMIN", "OWNER", "FAMILY_MEMBER", "CUSTOMER"})
            assertEquals(count("SELECT COUNT(*) FROM `user` WHERE role = ?", role), s.path("byRole").path(role).asInt(), role);
        for (String status : new String[] {"ACTIVE", "LOCKED"})
            assertEquals(count("SELECT COUNT(*) FROM `user` WHERE account_status = ?", status),
                    s.path("byStatus").path(status).asInt(), status);
    }

    @Test
    @DisplayName("IT-ACC-12: Owner tạo tài khoản Family Member, gửi mail thông tin đăng nhập")
    void itAcc12() throws Exception {
        var r = post("/api/accounts", newAccount("FAMILY_MEMBER", "new.member@example.com", "Thors2026", "Thors2026"), login(owner));
        assertTrue(r.getStatus() == 200 || r.getStatus() == 201, r.getContentAsString());
        JsonNode a = body(r);
        assertEquals("FAMILY_MEMBER", a.path("role").asText());
        int id = a.path("id").asInt();
        String hash = (String) userRow(id).get("password_hash");
        assertNotEquals("Thors2026", hash);
        assertTrue(passwords.matches("Thors2026", hash), "Mật khẩu lưu dạng hash");
        assertEquals(1, count("SELECT COUNT(*) FROM audit_log WHERE action_type = 'ACCOUNT_CREATE' AND entity_id = ? AND user_id = ?",
                id, owner.id()), "user.created_by = Owner (ghi trong audit ACCOUNT_CREATE)");
        ArgumentCaptor<SimpleMailMessage> mail = ArgumentCaptor.forClass(SimpleMailMessage.class);
        verify(mailSender).send(mail.capture());
        assertArrayEquals(new String[] {"new.member@example.com"}, mail.getValue().getTo());
        assertEquals("THORS - Tài khoản của bạn đã được tạo", mail.getValue().getSubject());
        assertEquals("PENDING_VERIFICATION", a.path("status").asText(), "Tài khoản mới phải xác minh trước khi ACTIVE");
    }

    @Test
    @DisplayName("IT-ACC-13: Owner không được tạo tài khoản Admin")
    void itAcc13() throws Exception {
        int users = count("SELECT COUNT(*) FROM `user`");
        error(post("/api/accounts", newAccount("ADMIN", "x@example.com", "Thors2026", "Thors2026"), login(owner)), 403, "ROLE",
                "Không được tạo vai trò này.");
        assertEquals(users, count("SELECT COUNT(*) FROM `user`"));
        verify(mailSender, never()).send(any(SimpleMailMessage.class));
    }

    @Test
    @DisplayName("IT-ACC-14: Mật khẩu xác nhận không khớp khi tạo tài khoản")
    void itAcc14() throws Exception {
        error(post("/api/accounts", newAccount("FAMILY_MEMBER", "x@example.com", "Thors2026", "Thors2027"), login(owner)), 400,
                "PASSWORD_CONFIRM", "Mật khẩu xác nhận không khớp.");
        assertEquals(0, count("SELECT COUNT(*) FROM `user` WHERE email = 'x@example.com'"));
    }

    @Test
    @DisplayName("IT-ACC-15: Email đã được dùng")
    void itAcc15() throws Exception {
        error(post("/api/accounts", newAccount("FAMILY_MEMBER", "customer@example.com", "Thors2026", "Thors2026"), login(owner)),
                409, "EMAIL_IN_USE", "Email đã được sử dụng.");
        verify(mailSender, never()).send(any(SimpleMailMessage.class));
    }

    @Test
    @DisplayName("IT-ACC-16: Owner không xem được tài khoản ngoài quyền quản lý")
    void itAcc16() throws Exception {
        error(get("/api/accounts/" + admin.id(), login(owner)), 403, "OWNERSHIP", "Không được quản lý tài khoản này.");
    }

    @Test
    @DisplayName("IT-ACC-17: Admin sửa họ tên tài khoản Family Member, Owner chỉ được xem")
    void itAcc17() throws Exception {
        var a = login(admin);
        var r = patch("/api/accounts/" + family.id(), Map.of("fullName", "Trần Thị C"), a);
        assertEquals(200, r.getStatus(), r.getContentAsString());
        JsonNode d = body(get("/api/accounts/" + family.id(), a));
        assertEquals("Trần Thị C", d.path("fullName").asText());
        assertEquals(1, audits("ACCOUNT_EDIT", family.id()));

        error(patch("/api/accounts/" + family.id(), Map.of("fullName", "Tên khác"), login(owner)), 403, "ROLE",
                "Chủ cửa hàng chỉ được xem thông tin thành viên, không được sửa.");
        assertEquals("Trần Thị C", userRow(family.id()).get("full_name"));
        assertEquals(1, audits("ACCOUNT_EDIT", family.id()));
    }

    @Test
    @DisplayName("IT-ACC-18: Admin khóa tài khoản, người bị khóa bị đăng xuất và không đăng nhập lại được")
    void itAcc18() throws Exception {
        var browser2 = login(customer);
        assertEquals(200, get("/api/auth/me", browser2).getStatus());

        var r = post("/api/accounts/" + customer.id() + "/lock", null, login(admin));
        assertEquals(200, r.getStatus(), r.getContentAsString());
        assertEquals("LOCKED", userRow(customer.id()).get("account_status"));
        assertEquals(1, audits("ACCOUNT_LOCK", customer.id()));

        assertEquals(401, get("/api/auth/me", browser2).getStatus(), "Phiên cũ không còn hiệu lực");
        var again = loginResponse(customer.email(), PASSWORD, new MockHttpSession());
        assertNotEquals(200, again.getStatus(), again.getContentAsString());
    }

    @Test
    @DisplayName("IT-ACC-19: Owner không được khóa tài khoản")
    void itAcc19() throws Exception {
        error(patch("/api/accounts/" + family.id() + "/status", Map.of("status", "LOCKED"), login(owner)), 403,
                "LOCK_ADMIN_ONLY", "Chỉ quản trị viên được khóa tài khoản.");
        assertEquals("ACTIVE", userRow(family.id()).get("account_status"));
    }

    @Test
    @DisplayName("IT-ACC-20: Không tự đổi trạng thái tài khoản của chính mình")
    void itAcc20() throws Exception {
        error(patch("/api/accounts/" + admin.id() + "/status", Map.of("status", "DISABLED"), login(admin)), 400, "SELF_LOCK",
                "Không thể thay trạng thái tài khoản của chính mình.");
    }

    @Test
    @DisplayName("IT-ACC-21: Mở khóa tài khoản không bị khóa")
    void itAcc21() throws Exception {
        error(post("/api/accounts/" + customer.id() + "/unlock", null, login(admin)), 400, "NOT_LOCKED",
                "Tài khoản không ở trạng thái khóa.");
    }

    // ------------------------------------------------------------------ Đặt lại / đổi mật khẩu

    void ownerRequestsReset() throws Exception {
        var r = post("/api/auth/password-reset-requests", Map.of("identifier", owner.email()), null);
        assertEquals(200, r.getStatus(), r.getContentAsString());
    }

    @Test
    @DisplayName("IT-ACC-22: Owner gửi yêu cầu đặt lại mật khẩu, Admin nhận thông báo")
    void itAcc22() throws Exception {
        ownerRequestsReset();
        var a = login(admin);
        var requests = get("/api/accounts/password-reset-requests", a);
        assertEquals(200, requests.getStatus(), requests.getContentAsString());
        assertTrue(body(requests).toString().contains("\"" + owner.id() + "\"") || body(requests).toString().contains(":" + owner.id()),
                body(requests).toString());

        JsonNode items = body(get("/api/notifications", a)).path("items");
        assertEquals(1, items.size(), items.toString());
        assertEquals("PASSWORD_RESET_REQUEST", items.get(0).path("type").asText());
        assertEquals("USER", items.get(0).path("relatedEntityType").asText());
        assertEquals(owner.id(), items.get(0).path("relatedEntityId").asInt());
    }

    @Test
    @DisplayName("IT-ACC-23: Admin không đặt lại mật khẩu Owner khi chưa có yêu cầu")
    void itAcc23() throws Exception {
        error(post("/api/accounts/" + owner.id() + "/reset-password",
                        Map.of("password", "Owner2026x", "confirmPassword", "Owner2026x"), login(admin)),
                400, "NO_RESET_REQUEST", "Chủ cửa hàng chưa gửi yêu cầu đặt lại mật khẩu.");
    }

    @Test
    @DisplayName("IT-ACC-24: Admin đặt lại mật khẩu Owner theo yêu cầu")
    void itAcc24() throws Exception {
        ownerRequestsReset();
        var a = login(admin);
        var r = post("/api/accounts/" + owner.id() + "/reset-password",
                Map.of("password", "Owner2026x", "confirmPassword", "Owner2026x"), a);
        assertEquals(200, r.getStatus(), r.getContentAsString());
        assertEquals("[]", body(get("/api/accounts/password-reset-requests", a)).toString(), "Yêu cầu được đóng");
        assertEquals(1, audits("PASSWORD_RESET_ADMIN", owner.id()));
        assertEquals(1, count("SELECT COUNT(*) FROM notification WHERE user_id = ? AND type = 'ACCOUNT_SECURITY'", owner.id()));

        var fresh = loginResponse(owner.email(), "Owner2026x", new MockHttpSession());
        assertEquals(200, fresh.getStatus(), fresh.getContentAsString());
        var old = loginResponse(owner.email(), PASSWORD, new MockHttpSession());
        assertNotEquals(200, old.getStatus(), "Mật khẩu cũ không còn dùng được");
    }

    @Test
    @DisplayName("IT-ACC-25: Đổi mật khẩu thành công, các phiên khác bị đăng xuất")
    void itAcc25() throws Exception {
        var browser1 = login(customer);
        var browser2 = login(customer);
        var r = post("/api/auth/change-password",
                Map.of("currentPassword", PASSWORD, "password", "NewPass2026", "confirmPassword", "NewPass2026"), browser1);
        assertEquals(200, r.getStatus(), r.getContentAsString());
        assertEquals(1, count("SELECT COUNT(*) FROM audit_log WHERE action_type = 'PASSWORD_CHANGE' AND entity_id = ?"
                + " AND new_value = 'Password replaced; sessions revoked'", customer.id()));
        assertEquals(401, get("/api/auth/me", browser2).getStatus());
    }

    @Test
    @DisplayName("IT-ACC-26: Mật khẩu hiện tại sai")
    void itAcc26() throws Exception {
        String hash = (String) userRow(customer.id()).get("password_hash");
        error(post("/api/auth/change-password",
                        Map.of("currentPassword", "Sai-mat-khau-1", "password", "NewPass2026", "confirmPassword", "NewPass2026"),
                        login(customer)),
                400, "PASSWORD_CURRENT", "Mật khẩu hiện tại không đúng.");
        assertEquals(hash, userRow(customer.id()).get("password_hash"));
    }

    @Test
    @DisplayName("IT-ACC-27: Mật khẩu mới trùng mật khẩu cũ")
    void itAcc27() throws Exception {
        error(post("/api/auth/change-password",
                        Map.of("currentPassword", PASSWORD, "password", PASSWORD, "confirmPassword", PASSWORD), login(customer)),
                400, "PASSWORD_SAME", "Mật khẩu mới phải khác mật khẩu hiện tại.");
    }

    // ------------------------------------------------------------------ Nhật ký hệ thống

    @Test
    @DisplayName("IT-ACC-28: Admin xem nhật ký theo khoảng ngày")
    void itAcc28() throws Exception {
        // Bước 1: các bản ghi của IT-ACC-02, 12, 18, 24
        assertEquals(200, patch("/api/accounts/profile", Map.of("fullName", "Nguyễn Văn B"), login(customer)).getStatus());
        int created = body(post("/api/accounts", newAccount("FAMILY_MEMBER", "n@example.com", "Thors2026", "Thors2026"),
                login(owner))).path("id").asInt();
        var a = login(admin);
        assertEquals(200, post("/api/accounts/" + customerB.id() + "/lock", null, a).getStatus());
        ownerRequestsReset();
        assertEquals(200, post("/api/accounts/" + owner.id() + "/reset-password",
                Map.of("password", "Owner2026x", "confirmPassword", "Owner2026x"), a).getStatus());
        // Bản ghi ngoài khoảng ngày
        db.update("UPDATE audit_log SET performed_at = ? WHERE action_type = 'ACCOUNT_CREATE' AND entity_id = ?",
                java.time.LocalDateTime.now(java.time.ZoneOffset.UTC).minusDays(10), admin.id());

        String day = ShopTime.today().toString();
        var r = get("/api/audit-logs?from=" + day + "&to=" + day + "&offset=420&page=0&size=20", a);
        assertEquals(200, r.getStatus(), r.getContentAsString());
        JsonNode page = body(r);
        JsonNode items = page.path("items");
        String text = items.toString();
        for (String action : new String[] {"PROFILE_UPDATE", "ACCOUNT_CREATE", "ACCOUNT_LOCK", "PASSWORD_RESET_ADMIN"})
            assertTrue(text.contains("\"" + action + "\""), action + " có trong nhật ký");
        for (int i = 1; i < items.size(); i++)
            assertFalse(items.get(i).path("performedAt").asText().compareTo(items.get(i - 1).path("performedAt").asText()) > 0,
                    "Mới nhất trước");
        for (JsonNode item : items)
            assertFalse("ACCOUNT_CREATE".equals(item.path("action").asText()) && item.path("entityId").asInt() == admin.id(),
                    "Bản ghi ngoài khoảng ngày không xuất hiện");
        assertTrue(created > 0);

        var summary = get("/api/audit-logs/summary?from=" + day + "&to=" + day + "&offset=420", a);
        assertEquals(200, summary.getStatus(), summary.getContentAsString());
        assertEquals(page.path("total").asLong(), body(summary).path("events").asLong(), "summary khớp số dòng");
    }

    @Test
    @DisplayName("IT-ACC-29: Owner không xem được nhật ký hệ thống")
    void itAcc29() throws Exception {
        error(get("/api/audit-logs", login(owner)), 403, "FORBIDDEN", "Yêu cầu không hợp lệ hoặc không có quyền truy cập.");
    }

    @Test
    @DisplayName("IT-ACC-30: Ngày kết thúc trước ngày bắt đầu")
    void itAcc30() throws Exception {
        error(get("/api/audit-logs?from=2026-12-12&to=2026-12-01", login(admin)), 400, "DATE_RANGE",
                "Ngày kết thúc phải sau hoặc bằng ngày bắt đầu.");
    }

    // ------------------------------------------------------------------ Tab SecurityTest (TC-SEC)

    static final String WRONG_LOGIN =
            "Email hoặc mật khẩu không đúng. Nếu đã sai 5 lần liên tiếp, vui lòng đợi 15 phút.";
    static final String FORBIDDEN = "Yêu cầu không hợp lệ hoặc không có quyền truy cập.";

    @Test
    @DisplayName("TC-SEC-003: Chưa đăng nhập gọi API được bảo vệ trả 401 JSON, không chuyển hướng")
    void tcSec003() throws Exception {
        var r = get("/api/accounts/profile", null);
        error(r, 401, "UNAUTHENTICATED", "Vui lòng đăng nhập.");
        assertNull(r.getRedirectedUrl(), "Không chuyển hướng sang trang đăng nhập");
    }

    @Test
    @DisplayName("TC-SEC-004: Request ghi dữ liệu thiếu CSRF token bị chặn")
    void tcSec004() throws Exception {
        var s = login(customer);
        Map<String, Object> before = userRow(customer.id());
        // Gửi thẳng qua MockMvc, KHÔNG kèm csrf() như hàm send()
        var r = mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch("/api/accounts/profile")
                        .session(s)
                        .contentType(org.springframework.http.MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("fullName", "Tên mới", "phone", "0911222333"))))
                .andReturn().getResponse();
        r.setCharacterEncoding(StandardCharsets.UTF_8.name());
        error(r, 403, "FORBIDDEN", FORBIDDEN);
        assertEquals(before, userRow(customer.id()));
    }

    @Test
    @DisplayName("TC-SEC-005: Sai email hoặc sai mật khẩu trả cùng một thông báo")
    void tcSec005() throws Exception {
        error(loginResponse("x@y.com", PASSWORD, new MockHttpSession()), 401, "CREDENTIALS", WRONG_LOGIN);
        error(loginResponse(customer.email(), "Wrong-password-1", new MockHttpSession()), 401, "CREDENTIALS", WRONG_LOGIN);
    }

    @Test
    @DisplayName("TC-SEC-006: Sai mật khẩu 5 lần liên tiếp thì tạm khóa đăng nhập 15 phút")
    void tcSec006() throws Exception {
        for (int i = 1; i <= 5; i++)
            error(loginResponse(customer.email(), "Wrong-password-" + i, new MockHttpSession()), 401, "CREDENTIALS",
                    WRONG_LOGIN);
        error(loginResponse(customer.email(), PASSWORD, new MockHttpSession()), 429, "LOGIN_COOLDOWN",
                "Đã nhập sai mật khẩu 5 lần. Vui lòng đợi hết 15 phút kể từ lần sai thứ 5.");
        assertEquals(1, count("SELECT COUNT(*) FROM audit_log WHERE action_type = 'LOGIN_LOCK' AND entity_id = ?",
                customer.id()));
    }

    @Test
    @DisplayName("TC-SEC-007: Phiên đăng nhập bị hủy khi tài khoản bị khóa")
    void tcSec007() throws Exception {
        var ownerSession = login(owner);
        assertEquals(200, get("/api/orders", ownerSession).getStatus());
        var r = post("/api/accounts/" + owner.id() + "/lock", null, login(admin));
        assertEquals(200, r.getStatus(), r.getContentAsString());
        error(get("/api/orders", ownerSession), 401, "UNAUTHENTICATED", "Vui lòng đăng nhập.");
    }

    @Test
    @DisplayName("TC-SEC-008: Owner không xem được thành viên của Owner khác")
    void tcSec008() throws Exception {
        Account ownerB = account("OWNER", "Chủ shop B", "owner-b@example.com", "0901000009", admin.id());
        Account familyB = account("FAMILY_MEMBER", "Người nhà B", "family-b@example.com", "0901000010", ownerB.id());
        error(get("/api/accounts/" + familyB.id(), login(owner)), 403, "OWNERSHIP", "Không được quản lý tài khoản này.");
        assertEquals(200, get("/api/accounts/" + familyB.id(), login(ownerB)).getStatus());
    }

    @Test
    @DisplayName("TC-SEC-009: Admin không tự vô hiệu hóa chính mình")
    void tcSec009() throws Exception {
        error(patch("/api/accounts/" + admin.id() + "/status", Map.of("status", "DISABLED"), login(admin)), 400,
                "SELF_LOCK", "Không thể thay trạng thái tài khoản của chính mình.");
        assertEquals("ACTIVE", userRow(admin.id()).get("account_status"));
    }

    @Test
    @DisplayName("TC-SEC-010: File văn bản đổi đuôi .png bị chặn, không tải lên Cloudinary")
    void tcSec010() throws Exception {
        var fake = new MockMultipartFile("file", "avatar.png", "image/png",
                "day la file van ban".getBytes(StandardCharsets.UTF_8));
        error(avatar(login(customer), fake), 400, "AVATAR_INVALID", "Chỉ nhận ảnh JPG hoặc PNG hợp lệ.");
        verify(uploader, never()).upload(any(), anyMap());
        assertNull(userRow(customer.id()).get("avatar_url"));
    }

    @Test
    @DisplayName("TC-SEC-012: Chỉ Admin xem được nhật ký hệ thống")
    void tcSec012() throws Exception {
        error(get("/api/audit-logs", login(owner)), 403, "FORBIDDEN", FORBIDDEN);
        error(get("/api/audit-logs", login(customer)), 403, "FORBIDDEN", FORBIDDEN);
        assertEquals(200, get("/api/audit-logs", login(admin)).getStatus());
    }
}
