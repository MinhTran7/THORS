package com.thors.module.account.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.cloudinary.Cloudinary;
import com.cloudinary.Uploader;
import com.thors.common.ApiException;
import com.thors.config.Settings;
import com.thors.module.account.dto.AccountDetail;
import com.thors.module.account.dto.AccountPage;
import com.thors.module.account.dto.AccountRequests.Create;
import com.thors.module.account.dto.AccountRequests.Edit;
import com.thors.module.account.dto.AccountRequests.Password;
import com.thors.module.account.dto.AccountRequests.UpdateProfile;
import com.thors.module.account.dto.AccountSummary;
import com.thors.module.account.dto.AuditLogViews.Filter;
import com.thors.module.account.dto.AuditLogViews.Page;
import com.thors.module.account.dto.AuditLogViews.Summary;
import com.thors.module.account.entity.Account;
import com.thors.module.account.repository.AccountRepository;
import com.thors.module.account.repository.AccountRepository.OpenResetRequest;
import com.thors.module.account.repository.AuditLogRepository;
import com.thors.module.account.repository.PasswordChangeRequirementRepository;
import com.thors.module.auth.dto.AuthRequests.ChangePassword;
import com.thors.module.auth.repository.OtpRepository;
import com.thors.module.auth.service.AuthService;
import com.thors.module.auth.service.OtpService;
import com.thors.module.notification.service.NotificationPublisher;
import com.thors.module.notification.service.NotificationTypes;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.stream.IntStream;
import java.util.zip.CRC32;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.mail.MailSendException;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.web.multipart.MultipartFile;

/**
 * Unit test cho chức năng "Tài khoản" (AccountService, AvatarImageService, AccountMailService, AuthService.change,
 * AuditLogService), viết theo sheet "Account" của Report-5.1_Unit Test (UTC-ACC-001..158). Mỗi test mang đúng mã
 * Test Case ID trong sheet.
 */
@DisplayName("Tài khoản - Unit Test")
class AccountUnitTest {

    static final LocalDateTime AT = LocalDateTime.of(2026, 12, 1, 8, 0);
    static final String NAME_RULE = "Họ tên cần 1–100 ký tự.";
    static final String PHONE_RULE = "Số điện thoại gồm 10 chữ số, bắt đầu bằng 0.";
    static final String NO_MANAGE = "Không có quyền quản lý tài khoản.";
    static final String OWNERSHIP = "Không được quản lý tài khoản này.";
    static final String ADMIN_ONLY = "Chỉ quản trị viên được thực hiện thao tác này.";
    static final String LOCKED_BY_ADMIN = "Tài khoản đang bị quản trị viên khóa, chỉ Admin mở khóa được.";

    static Account acc(int id, String role, String status, Integer createdBy) {
        return new Account(id, role, "User " + id, "$2a$10$hash", "user" + id + "@shop.com", null, null,
                status, AT, AT, null, 0, createdBy);
    }

    static Account acc(int id, String role) {
        return acc(id, role, "ACTIVE", null);
    }

    static Account with(Account a, String fullName, String hash, String phone, String avatar, String google, long version) {
        return new Account(a.id(), a.role(), fullName, hash, a.email(), phone, avatar, a.status(), a.createdAt(),
                a.emailVerifiedAt(), google, version, a.createdBy());
    }

    static void api(int status, String code, String message, Executable call) {
        ApiException e = assertThrows(ApiException.class, call);
        assertEquals(status, e.status);
        assertEquals(code, e.code);
        assertEquals(message, e.getMessage());
    }

    /** Mã hóa giả: encode(x) = "enc:" + x, matches so đúng chuỗi đó. */
    static final PasswordEncoder ENCODER = new PasswordEncoder() {
        @Override
        public String encode(CharSequence raw) {
            return "enc:" + raw;
        }

        @Override
        public boolean matches(CharSequence raw, String encoded) {
            return encoded != null && encoded.equals("enc:" + raw);
        }
    };

    abstract static class ServiceBase {
        AccountRepository users;
        OtpRepository codes;
        NotificationPublisher notices;
        PasswordChangeRequirementRepository passwordChanges;
        AccountService service;

        @BeforeEach
        void setUp() {
            users = mock(AccountRepository.class);
            codes = mock(OtpRepository.class);
            notices = mock(NotificationPublisher.class);
            passwordChanges = mock(PasswordChangeRequirementRepository.class);
            service = new AccountService(users, codes, ENCODER, notices, passwordChanges);
        }

        /** users.lock(id) và users.byId(id) cùng trả tài khoản a. */
        Account given(Account a) {
            when(users.lock(a.id())).thenReturn(a);
            when(users.byId(a.id())).thenReturn(Optional.of(a));
            return a;
        }

        void neverAudit() {
            verify(users, never()).audit(any(), anyString(), anyInt(), anyString());
        }
    }

    // ================================================================== profile / updateProfile / setAvatar

    @Nested
    @DisplayName("AccountService.profile / updateProfile / setAvatar")
    class Profile extends ServiceBase {
        @Test
        @DisplayName("UTC-ACC-001: Hồ sơ người nhà có Google, mật khẩu, người tạo")
        void acc001() {
            given(with(acc(10, "FAMILY_MEMBER", "ACTIVE", 2), "User 10", "$2a$10$hash", null, null, "google-sub", 0));
            when(users.byId(2)).thenReturn(Optional.of(with(acc(2, "OWNER"), "Tên Owner", "$2a$10$hash", null, null, null, 0)));
            AccountDetail d = service.profile(acc(10, "FAMILY_MEMBER"));
            assertEquals(10, d.id());
            assertEquals("FAMILY_MEMBER", d.role());
            assertTrue(d.googleLinked());
            assertTrue(d.passwordEnabled());
            assertEquals(2, d.createdById());
            assertEquals("Tên Owner", d.createdByName());
        }

        @Test
        @DisplayName("UTC-ACC-002: Khách tự đăng ký không có người tạo")
        void acc002() {
            given(acc(20, "CUSTOMER"));
            AccountDetail d = service.profile(acc(20, "CUSTOMER"));
            assertNull(d.createdById());
            assertNull(d.createdByName());
            verify(users, times(1)).byId(anyInt());
        }

        @Test
        @DisplayName("UTC-ACC-003: Tài khoản chỉ đăng nhập Google")
        void acc003() {
            given(with(acc(20, "CUSTOMER"), "User 20", "!google-only", null, null, null, 0));
            AccountDetail d = service.profile(acc(20, "CUSTOMER"));
            assertFalse(d.googleLinked());
            assertFalse(d.passwordEnabled());
        }

        @Test
        @DisplayName("UTC-ACC-004: Người tạo không còn")
        void acc004() {
            given(acc(10, "FAMILY_MEMBER", "ACTIVE", 2));
            when(users.byId(2)).thenReturn(Optional.empty());
            AccountDetail d = service.profile(acc(10, "FAMILY_MEMBER"));
            assertEquals(2, d.createdById());
            assertNull(d.createdByName());
        }

        @Test
        @DisplayName("UTC-ACC-005: Tài khoản không còn trong DB")
        void acc005() {
            when(users.byId(99)).thenReturn(Optional.empty());
            assertThrows(NoSuchElementException.class, () -> service.profile(acc(99, "CUSTOMER")));
        }

        Account user10() {
            return given(with(acc(10, "FAMILY_MEMBER", "ACTIVE", 2), "User 10", "$2a$10$hash", "0912345678", null, null, 0));
        }

        @Test
        @DisplayName("UTC-ACC-006: Đổi họ tên và số điện thoại")
        void acc006() {
            user10();
            AccountDetail d = service.updateProfile(acc(10, "FAMILY_MEMBER"), new UpdateProfile(" Nguyễn Văn B ", "0987 654 321"));
            verify(users).lockIdentityRegistry();
            verify(users).updateProfile(10, "Nguyễn Văn B", "0987654321");
            verify(users).audit(10, "PROFILE_UPDATE", 10, "Cập nhật thông tin hồ sơ");
            assertEquals(10, d.id());
        }

        @Test
        @DisplayName("UTC-ACC-007: Không gửi số điện thoại thì giữ số cũ")
        void acc007() {
            user10();
            service.updateProfile(acc(10, "FAMILY_MEMBER"), new UpdateProfile("User 10 mới", null));
            verify(users, never()).lockIdentityRegistry();
            verify(users).updateProfile(10, "User 10 mới", "0912345678");
        }

        @Test
        @DisplayName("UTC-ACC-008: Số điện thoại chỉ có khoảng trắng")
        void acc008() {
            user10();
            service.updateProfile(acc(10, "FAMILY_MEMBER"), new UpdateProfile("User 10", "   "));
            verify(users, never()).lockIdentityRegistry();
            verify(users).updateProfile(10, "User 10", "0912345678");
        }

        @Test
        @DisplayName("UTC-ACC-009: Bỏ dấu chấm, gạch ngang trong số điện thoại")
        void acc009() {
            user10();
            service.updateProfile(acc(10, "FAMILY_MEMBER"), new UpdateProfile("User 10", "0987.654-321"));
            verify(users).updateProfile(10, "User 10", "0987654321");
        }

        @Test
        @DisplayName("UTC-ACC-010: Họ tên chỉ có khoảng trắng")
        void acc010() {
            user10();
            api(400, "NAME", NAME_RULE, () -> service.updateProfile(acc(10, "FAMILY_MEMBER"), new UpdateProfile("   ", null)));
            verify(users, never()).updateProfile(anyInt(), any(), any());
            neverAudit();
        }

        @Test
        @DisplayName("UTC-ACC-011: Họ tên null")
        void acc011() {
            user10();
            api(400, "NAME", NAME_RULE, () -> service.updateProfile(acc(10, "FAMILY_MEMBER"), new UpdateProfile(null, null)));
        }

        @Test
        @DisplayName("UTC-ACC-012: Họ tên 101 ký tự")
        void acc012() {
            user10();
            api(400, "NAME", NAME_RULE,
                    () -> service.updateProfile(acc(10, "FAMILY_MEMBER"), new UpdateProfile("a".repeat(101), null)));
        }

        @Test
        @DisplayName("UTC-ACC-013: Họ tên 100 ký tự")
        void acc013() {
            user10();
            service.updateProfile(acc(10, "FAMILY_MEMBER"), new UpdateProfile("a".repeat(100), null));
            verify(users).updateProfile(10, "a".repeat(100), "0912345678");
        }

        @Test
        @DisplayName("UTC-ACC-014: Họ tên 1 ký tự sau khi bỏ khoảng trắng")
        void acc014() {
            user10();
            service.updateProfile(acc(10, "FAMILY_MEMBER"), new UpdateProfile(" a ", null));
            verify(users).updateProfile(eq(10), eq("a"), any());
        }

        void badPhone(String phone) {
            user10();
            api(400, "PHONE", PHONE_RULE, () -> service.updateProfile(acc(10, "FAMILY_MEMBER"), new UpdateProfile("User 10", phone)));
        }

        @Test
        @DisplayName("UTC-ACC-015: Số dạng +84")
        void acc015() {
            badPhone("+84987654321");
        }

        @Test
        @DisplayName("UTC-ACC-016: Số 9 chữ số")
        void acc016() {
            badPhone("098765432");
        }

        @Test
        @DisplayName("UTC-ACC-017: Số 11 chữ số")
        void acc017() {
            badPhone("09876543210");
        }

        @Test
        @DisplayName("UTC-ACC-018: Số không bắt đầu bằng 0")
        void acc018() {
            badPhone("1987654321");
        }

        @Test
        @DisplayName("UTC-ACC-019: Số điện thoại đã thuộc tài khoản khác")
        void acc019() {
            user10();
            doThrow(new ApiException(409, "PHONE_IN_USE", "Số điện thoại đã được sử dụng."))
                    .when(users).updateProfile(10, "User 10", "0987654321");
            api(409, "PHONE_IN_USE", "Số điện thoại đã được sử dụng.",
                    () -> service.updateProfile(acc(10, "FAMILY_MEMBER"), new UpdateProfile("User 10", "0987654321")));
            neverAudit();
        }

        static final String OLD = "https://res.cloudinary.com/testcloud/image/upload/v1/thors/avatars/u10_old.png";
        static final String NEW = "https://res.cloudinary.com/testcloud/image/upload/v1/thors/avatars/u10_new.png";

        @Test
        @DisplayName("UTC-ACC-039: Đổi ảnh đại diện, trả về ảnh cũ")
        void acc039() {
            given(with(acc(10, "FAMILY_MEMBER"), "User 10", "$2a$10$hash", null, OLD, null, 0));
            assertEquals(OLD, service.setAvatar(acc(10, "FAMILY_MEMBER"), NEW));
            verify(users).lock(10);
            verify(users).avatar(10, NEW);
            verify(users).audit(10, "PROFILE_UPDATE", 10, "Đổi ảnh đại diện");
        }

        @Test
        @DisplayName("UTC-ACC-040: Gỡ ảnh đại diện")
        void acc040() {
            given(with(acc(10, "FAMILY_MEMBER"), "User 10", "$2a$10$hash", null, OLD, null, 0));
            assertEquals(OLD, service.setAvatar(acc(10, "FAMILY_MEMBER"), null));
            verify(users).avatar(10, null);
            verify(users).audit(10, "PROFILE_UPDATE", 10, "Xóa ảnh đại diện");
        }
    }

    // ================================================================== AvatarImageService

    static byte[] image(String format, int w, int h) {
        try {
            BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            assertTrue(ImageIO.write(img, format, out));
            return out.toByteArray();
        } catch (IOException e) {
            throw new AssertionError(e);
        }
    }

    /** PNG chỉ có chữ ký + IHDR (khai báo kích thước), không có dữ liệu ảnh. */
    static byte[] pngHeader(int w, int h) {
        ByteBuffer ihdr = ByteBuffer.allocate(17);
        ihdr.put("IHDR".getBytes()).putInt(w).putInt(h).put((byte) 8).put((byte) 2).put((byte) 0).put((byte) 0).put((byte) 0);
        CRC32 crc = new CRC32();
        crc.update(ihdr.array());
        ByteBuffer out = ByteBuffer.allocate(8 + 4 + 17 + 4);
        out.put(new byte[] {(byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1a, '\n'}).putInt(13).put(ihdr.array()).putInt((int) crc.getValue());
        return out.array();
    }

    @Nested
    @DisplayName("AvatarImageService")
    class Avatar {
        static final String BASE = "https://res.cloudinary.com/testcloud/image/upload/v1/thors/avatars/";
        static final String NEW = BASE + "u10_new.png";
        static final String OLD = BASE + "u10_old.png";
        AccountService accounts;
        Uploader uploader;
        AvatarImageService avatars;
        final Account actor = acc(10, "FAMILY_MEMBER");
        final AccountDetail detail = new AccountDetail(10, "FAMILY_MEMBER", "User 10", "user10@shop.com", null, NEW,
                "ACTIVE", false, true, AT, 2, "Chủ Shop");

        @BeforeEach
        void setUp() throws IOException {
            Cloudinary cloudinary = spy(new Cloudinary(Map.of("cloud_name", "testcloud", "api_key", "k", "api_secret", "s")));
            uploader = mock(Uploader.class);
            doReturn(uploader).when(cloudinary).uploader();
            when(uploader.upload(any(), anyMap())).thenReturn(Map.of("secure_url", NEW));
            accounts = mock(AccountService.class);
            when(accounts.setAvatar(eq(actor), any())).thenReturn(OLD);
            when(accounts.profile(actor)).thenReturn(detail);
            avatars = new AvatarImageService(cloudinary, accounts);
        }

        MockMultipartFile png() {
            return new MockMultipartFile("file", "a.png", "image/png", image("png", 8, 8));
        }

        void neverDestroy() throws IOException {
            verify(uploader, never()).destroy(any(), anyMap());
        }

        void invalid(String message, MultipartFile file) throws IOException {
            api(400, "AVATAR_INVALID", message, () -> avatars.replace(actor, file));
            verify(uploader, never()).upload(any(), anyMap());
        }

        @Test
        @DisplayName("UTC-ACC-020: Đổi ảnh PNG, xóa ảnh cũ của chính mình")
        @SuppressWarnings("unchecked")
        void acc020() throws IOException {
            assertSame(detail, avatars.replace(actor, png()));
            ArgumentCaptor<Map<String, Object>> options = ArgumentCaptor.forClass(Map.class);
            verify(uploader, times(1)).upload(any(), options.capture());
            assertEquals("thors/avatars", options.getValue().get("folder"));
            assertTrue(String.valueOf(options.getValue().get("public_id")).startsWith("u10_"));
            verify(accounts).setAvatar(actor, NEW);
            verify(uploader).destroy(eq("thors/avatars/u10_old"), anyMap());
        }

        @Test
        @DisplayName("UTC-ACC-021: Chưa có ảnh cũ")
        void acc021() throws IOException {
            when(accounts.setAvatar(eq(actor), any())).thenReturn(null);
            assertSame(detail, avatars.replace(actor, new MockMultipartFile("file", "a.jpg", "image/jpeg", image("jpg", 8, 8))));
            neverDestroy();
        }

        @Test
        @DisplayName("UTC-ACC-022: Ảnh cũ là ảnh Google")
        void acc022() throws IOException {
            when(accounts.setAvatar(eq(actor), any())).thenReturn("https://lh3.googleusercontent.com/a/abc");
            avatars.replace(actor, png());
            neverDestroy();
        }

        @Test
        @DisplayName("UTC-ACC-023: Ảnh cũ là avatar của tài khoản khác")
        void acc023() throws IOException {
            when(accounts.setAvatar(eq(actor), any())).thenReturn(BASE + "u11_old.png");
            avatars.replace(actor, png());
            neverDestroy();
        }

        @Test
        @DisplayName("UTC-ACC-024: Ảnh cũ nằm trên cloud khác")
        void acc024() throws IOException {
            when(accounts.setAvatar(eq(actor), any()))
                    .thenReturn("https://res.cloudinary.com/othercloud/image/upload/v1/thors/avatars/u10_old.png");
            avatars.replace(actor, png());
            neverDestroy();
        }

        @Test
        @DisplayName("UTC-ACC-025: Không chọn ảnh")
        void acc025() throws IOException {
            api(400, "AVATAR_EMPTY", "Vui lòng chọn ảnh.", () -> avatars.replace(actor, null));
            verify(uploader, never()).upload(any(), anyMap());
        }

        @Test
        @DisplayName("UTC-ACC-026: Tệp rỗng")
        void acc026() {
            api(400, "AVATAR_EMPTY", "Vui lòng chọn ảnh.",
                    () -> avatars.replace(actor, new MockMultipartFile("file", "a.png", "image/png", new byte[0])));
        }

        @Test
        @DisplayName("UTC-ACC-027: Tệp 5 MB + 1 byte")
        void acc027() {
            api(400, "AVATAR_SIZE", "Ảnh đại diện tối đa 5 MB.",
                    () -> avatars.replace(actor, new MockMultipartFile("file", "a.png", "image/png", new byte[5 * 1024 * 1024 + 1])));
        }

        @Test
        @DisplayName("UTC-ACC-028: Ảnh PNG đúng 5 MB")
        void acc028() throws IOException {
            byte[] bytes = Arrays.copyOf(image("png", 8, 8), 5 * 1024 * 1024); // thêm byte 0 sau IEND
            assertEquals(5242880, bytes.length);
            assertDoesNotThrow(() -> avatars.replace(actor, new MockMultipartFile("file", "a.png", "image/png", bytes)));
            verify(uploader, times(1)).upload(any(), anyMap());
        }

        @Test
        @DisplayName("UTC-ACC-029: Không đọc được tệp")
        void acc029() throws IOException {
            MultipartFile broken = mock(MultipartFile.class);
            when(broken.isEmpty()).thenReturn(false);
            when(broken.getSize()).thenReturn(10L);
            when(broken.getBytes()).thenThrow(new IOException("disk"));
            api(400, "AVATAR_INVALID", "Không đọc được ảnh. Vui lòng chọn ảnh JPG hoặc PNG.", () -> avatars.replace(actor, broken));
        }

        @Test
        @DisplayName("UTC-ACC-030: Tệp .png nhưng nội dung là văn bản")
        void acc030() throws IOException {
            invalid("Chỉ nhận ảnh JPG hoặc PNG hợp lệ.", new MockMultipartFile("file", "a.png", "image/png", "xin chào".getBytes()));
        }

        @Test
        @DisplayName("UTC-ACC-031: Ảnh GIF")
        void acc031() throws IOException {
            invalid("Chỉ nhận ảnh JPG hoặc PNG hợp lệ.", new MockMultipartFile("file", "a.gif", "image/gif", image("gif", 8, 8)));
        }

        @Test
        @DisplayName("UTC-ACC-032: PNG khai báo 5000 x 4001 (trên 20 triệu điểm ảnh)")
        void acc032() throws IOException {
            invalid("Chỉ nhận ảnh JPG hoặc PNG hợp lệ.", new MockMultipartFile("file", "a.png", "image/png", pngHeader(5000, 4001)));
        }

        @Test
        @DisplayName("UTC-ACC-033: Cloudinary lỗi mạng")
        void acc033() throws IOException {
            when(uploader.upload(any(), anyMap())).thenThrow(new IOException("network"));
            api(502, "AVATAR_UPLOAD", "Không tải được ảnh lên. Vui lòng thử lại.", () -> avatars.replace(actor, png()));
            verify(accounts, never()).setAvatar(any(), any());
        }

        @Test
        @DisplayName("UTC-ACC-034: Kết quả không có secure_url")
        void acc034() throws IOException {
            when(uploader.upload(any(), anyMap())).thenReturn(Map.of());
            api(502, "AVATAR_UPLOAD", "Không tải được ảnh lên. Vui lòng thử lại.", () -> avatars.replace(actor, png()));
        }

        @Test
        @DisplayName("UTC-ACC-035: secure_url không phải https")
        void acc035() throws IOException {
            when(uploader.upload(any(), anyMap()))
                    .thenReturn(Map.of("secure_url", "http://res.cloudinary.com/testcloud/image/upload/v1/thors/avatars/u10_new.png"));
            api(502, "AVATAR_UPLOAD", "Không tải được ảnh lên. Vui lòng thử lại.", () -> avatars.replace(actor, png()));
        }

        @Test
        @DisplayName("UTC-ACC-036: Lưu vào hồ sơ lỗi thì xóa ảnh vừa tải lên")
        void acc036() throws IOException {
            when(accounts.setAvatar(eq(actor), any())).thenThrow(new ApiException(404, "ACCOUNT_NOT_FOUND", "Không tìm thấy tài khoản."));
            api(404, "ACCOUNT_NOT_FOUND", "Không tìm thấy tài khoản.", () -> avatars.replace(actor, png()));
            verify(uploader).destroy(eq("thors/avatars/u10_new"), anyMap());
        }

        @Test
        @DisplayName("UTC-ACC-037: Xóa ảnh cũ lỗi vẫn lưu thành công")
        void acc037() throws IOException {
            when(uploader.destroy(any(), anyMap())).thenThrow(new IOException("network"));
            assertSame(detail, assertDoesNotThrow(() -> avatars.replace(actor, png())));
        }

        @Test
        @DisplayName("UTC-ACC-038: Ảnh cũ trùng ảnh mới")
        void acc038() throws IOException {
            when(accounts.setAvatar(eq(actor), any())).thenReturn(NEW);
            assertSame(detail, avatars.replace(actor, png()));
            neverDestroy();
        }

        @Test
        @DisplayName("UTC-ACC-041: Gỡ ảnh, xóa ảnh cũ trên Cloudinary")
        void acc041() throws IOException {
            assertSame(detail, avatars.remove(actor));
            verify(accounts).setAvatar(actor, null);
            verify(uploader).destroy(eq("thors/avatars/u10_old"), anyMap());
        }

        @Test
        @DisplayName("UTC-ACC-042: Gỡ ảnh khi chưa có ảnh")
        void acc042() throws IOException {
            when(accounts.setAvatar(eq(actor), any())).thenReturn(null);
            assertSame(detail, avatars.remove(actor));
            neverDestroy();
        }

        @Test
        @DisplayName("UTC-ACC-043: Gỡ ảnh, xóa trên Cloudinary lỗi")
        void acc043() throws IOException {
            when(uploader.destroy(any(), anyMap())).thenThrow(new IOException("network"));
            assertSame(detail, assertDoesNotThrow(() -> avatars.remove(actor)));
        }
    }

    // ================================================================== list / summary / detail

    @Nested
    @DisplayName("AccountService.list / summary / detail")
    class Lists extends ServiceBase {
        final Account owner = acc(2, "OWNER");
        final Account admin = acc(1, "ADMIN");

        List<Account> accounts(int n) {
            return IntStream.rangeClosed(1, n).mapToObj(i -> acc(100 + i, "FAMILY_MEMBER", "ACTIVE", 2)).toList();
        }

        @Test
        @DisplayName("UTC-ACC-044: Owner tìm kiếm, bỏ bộ lọc rỗng")
        void acc044() {
            when(users.search(owner, "an", null, null, 0, 20)).thenReturn(new AccountRepository.Page(accounts(20), 45));
            AccountPage p = service.list(owner, " an ", "", " ", 0, 20);
            verify(users).search(owner, "an", null, null, 0, 20);
            assertEquals(20, p.items().size());
            assertEquals(0, p.page());
            assertEquals(20, p.size());
            assertEquals(45, p.total());
            assertEquals(3, p.totalPages());
        }

        @Test
        @DisplayName("UTC-ACC-045: Admin lọc Owner đang hoạt động")
        void acc045() {
            when(users.search(admin, null, "OWNER", "ACTIVE", 0, 20)).thenReturn(new AccountRepository.Page(accounts(3), 3));
            assertEquals(1, service.list(admin, null, "OWNER", "ACTIVE", 0, 20).totalPages());
            verify(users).search(admin, null, "OWNER", "ACTIVE", 0, 20);
        }

        @Test
        @DisplayName("UTC-ACC-046: Không có kết quả")
        void acc046() {
            when(users.search(any(), any(), any(), any(), anyInt(), anyInt())).thenReturn(new AccountRepository.Page(List.of(), 0));
            AccountPage p = service.list(owner, null, null, null, 0, 20);
            assertEquals(List.of(), p.items());
            assertEquals(0, p.total());
            assertEquals(0, p.totalPages());
        }

        @Test
        @DisplayName("UTC-ACC-047: Số trang chia vừa đủ")
        void acc047() {
            when(users.search(any(), any(), any(), any(), anyInt(), anyInt())).thenReturn(new AccountRepository.Page(accounts(20), 40));
            assertEquals(2, service.list(owner, null, null, null, 1, 20).totalPages());
        }

        @Test
        @DisplayName("UTC-ACC-048: Người nhà không quản lý tài khoản")
        void acc048() {
            api(403, "ROLE", NO_MANAGE, () -> service.list(acc(20, "FAMILY_MEMBER"), null, null, null, 0, 20));
            verify(users, never()).search(any(), any(), any(), any(), anyInt(), anyInt());
        }

        @Test
        @DisplayName("UTC-ACC-049: Khách hàng không quản lý tài khoản")
        void acc049() {
            api(403, "ROLE", NO_MANAGE, () -> service.list(acc(30, "CUSTOMER"), null, null, null, 0, 20));
        }

        @Test
        @DisplayName("UTC-ACC-050: Trang âm")
        void acc050() {
            api(400, "PAGE", "Trang không hợp lệ.", () -> service.list(owner, null, null, null, -1, 20));
        }

        @Test
        @DisplayName("UTC-ACC-051: Kích thước trang 0")
        void acc051() {
            api(400, "PAGE_SIZE", "Kích thước trang phải từ 1 đến 100.", () -> service.list(owner, null, null, null, 0, 0));
        }

        @Test
        @DisplayName("UTC-ACC-052: Kích thước trang 101")
        void acc052() {
            api(400, "PAGE_SIZE", "Kích thước trang phải từ 1 đến 100.", () -> service.list(owner, null, null, null, 0, 101));
        }

        @Test
        @DisplayName("UTC-ACC-053: Kích thước trang 1 và 100")
        void acc053() {
            when(users.search(any(), any(), any(), any(), anyInt(), anyInt())).thenReturn(new AccountRepository.Page(accounts(1), 1));
            assertDoesNotThrow(() -> service.list(owner, null, null, null, 0, 1));
            assertDoesNotThrow(() -> service.list(owner, null, null, null, 0, 100));
        }

        @Test
        @DisplayName("UTC-ACC-054: Vai trò lọc không hợp lệ")
        void acc054() {
            api(400, "ROLE_FILTER", "Vai trò lọc không hợp lệ.", () -> service.list(admin, null, "MANAGER", null, 0, 20));
        }

        @Test
        @DisplayName("UTC-ACC-055: Trạng thái lọc không hợp lệ")
        void acc055() {
            api(400, "STATUS_FILTER", "Trạng thái lọc không hợp lệ.", () -> service.list(admin, null, null, "BANNED", 0, 20));
        }

        @Test
        @DisplayName("UTC-ACC-056: Từ khóa 101 ký tự")
        void acc056() {
            api(400, "QUERY", "Từ khóa tìm kiếm quá dài.", () -> service.list(admin, "a".repeat(101), null, null, 0, 20));
        }

        @Test
        @DisplayName("UTC-ACC-057: Từ khóa 100 ký tự")
        void acc057() {
            String q = "a".repeat(100);
            when(users.search(admin, q, null, null, 0, 20)).thenReturn(new AccountRepository.Page(List.of(), 0));
            assertDoesNotThrow(() -> service.list(admin, q, null, null, 0, 20));
            verify(users).search(admin, q, null, null, 0, 20);
        }

        @Test
        @DisplayName("UTC-ACC-058: Thống kê tài khoản")
        void acc058() {
            AccountSummary s = new AccountSummary(5, Map.of("ACTIVE", 4L, "DISABLED", 1L), Map.of());
            when(users.summary(owner)).thenReturn(s);
            assertSame(s, service.summary(owner));
            verify(users).summary(owner);
        }

        @Test
        @DisplayName("UTC-ACC-059: Người nhà không xem thống kê")
        void acc059() {
            api(403, "ROLE", NO_MANAGE, () -> service.summary(acc(10, "FAMILY_MEMBER")));
        }

        @Test
        @DisplayName("UTC-ACC-060: Admin xem Owner")
        void acc060() {
            given(acc(5, "OWNER", "ACTIVE", 1));
            given(admin);
            AccountDetail d = service.detail(admin, 5);
            assertEquals(5, d.id());
            assertEquals("OWNER", d.role());
        }

        @Test
        @DisplayName("UTC-ACC-061: Owner xem người nhà do mình tạo")
        void acc061() {
            given(acc(10, "FAMILY_MEMBER", "ACTIVE", 2));
            given(owner);
            assertEquals(10, service.detail(owner, 10).id());
        }

        @Test
        @DisplayName("UTC-ACC-062: Tài khoản không tồn tại")
        void acc062() {
            when(users.byId(99)).thenReturn(Optional.empty());
            api(404, "ACCOUNT_NOT_FOUND", "Không tìm thấy tài khoản.", () -> service.detail(admin, 99));
        }

        @Test
        @DisplayName("UTC-ACC-063: Người nhà của Owner khác")
        void acc063() {
            given(acc(11, "FAMILY_MEMBER", "ACTIVE", 3));
            api(403, "OWNERSHIP", OWNERSHIP, () -> service.detail(owner, 11));
        }

        @Test
        @DisplayName("UTC-ACC-064: Owner xem Owner khác")
        void acc064() {
            given(acc(5, "OWNER", "ACTIVE", 1));
            api(403, "OWNERSHIP", OWNERSHIP, () -> service.detail(owner, 5));
        }

        @Test
        @DisplayName("UTC-ACC-065: Người nhà xem chi tiết tài khoản")
        void acc065() {
            api(403, "ROLE", NO_MANAGE, () -> service.detail(acc(20, "FAMILY_MEMBER"), 10));
        }
    }

    // ================================================================== create

    @Nested
    @DisplayName("AccountService.create")
    class CreateTests extends ServiceBase {
        final Account owner = acc(2, "OWNER");
        final Account admin = acc(1, "ADMIN");

        Create family(String password, String confirm) {
            return new Create("FAMILY_MEMBER", "Trần Văn C", "family@shop.com", "0911222333", password, confirm);
        }

        @BeforeEach
        void created() {
            when(users.create(anyString(), anyString(), anyString(), anyString(), any(), anyString(), any(), any(), anyBoolean()))
                    .thenReturn(acc(30, "FAMILY_MEMBER", "PENDING_VERIFICATION", 2));
        }

        void neverCreate() {
            verify(users, never()).create(any(), any(), any(), any(), any(), any(), any(), any(), anyBoolean());
        }

        void badPassword(String message, String password) {
            api(400, "PASSWORD", message, () -> service.create(owner, family(password, password)));
            neverCreate();
        }

        @Test
        @DisplayName("UTC-ACC-066: Owner tạo người nhà, chuẩn hóa dữ liệu nhập")
        void acc066() {
            Account a = service.create(owner, new Create("FAMILY_MEMBER", " Trần Văn C ", "Family@Shop.com", "0911 222 333", "Matkhau123", "Matkhau123"));
            verify(users).create("FAMILY_MEMBER", "Trần Văn C", "enc:Matkhau123", "family@shop.com", "0911222333", "PENDING_VERIFICATION", 2, null, false);
            verify(passwordChanges).require(30);
            assertEquals(30, a.id());
        }

        @Test
        @DisplayName("UTC-ACC-067: Owner tạo người nhà, số điện thoại có dấu chấm và gạch ngang")
        void acc067() {
            when(users.create(eq("FAMILY_MEMBER"), anyString(), anyString(), anyString(), any(), anyString(), any(), any(), anyBoolean()))
                    .thenReturn(acc(31, "FAMILY_MEMBER", "PENDING_VERIFICATION", 2));
            service.create(owner, new Create("FAMILY_MEMBER", "Lê Thị D", "d@shop.com", "0911.222-333", "Matkhau123", "Matkhau123"));
            verify(users).create("FAMILY_MEMBER", "Lê Thị D", "enc:Matkhau123", "d@shop.com", "0911222333", "PENDING_VERIFICATION", 2, null, false);
            verify(passwordChanges).require(31);
        }

        @Test
        @DisplayName("UTC-ACC-068: Admin tạo Owner")
        void acc068() {
            when(users.create(eq("OWNER"), anyString(), anyString(), anyString(), any(), anyString(), any(), any(), anyBoolean()))
                    .thenReturn(acc(32, "OWNER", "PENDING_VERIFICATION", 1));
            service.create(admin, new Create("OWNER", "Chủ Mới", "owner2@shop.com", null, "Matkhau123", "Matkhau123"));
            verify(users).create(eq("OWNER"), anyString(), anyString(), anyString(), any(), anyString(), eq(1), any(), anyBoolean());
            verify(passwordChanges).require(32);
        }

        @Test
        @DisplayName("UTC-ACC-069: Admin không tạo người nhà")
        void acc069() {
            api(403, "ROLE", "Không được tạo vai trò này.", () -> service.create(admin, family("Matkhau123", "Matkhau123")));
        }

        @Test
        @DisplayName("UTC-ACC-070: Owner không tạo Owner")
        void acc070() {
            api(403, "ROLE", "Không được tạo vai trò này.",
                    () -> service.create(owner, new Create("OWNER", "A", "a@shop.com", null, "Matkhau123", "Matkhau123")));
        }

        @Test
        @DisplayName("UTC-ACC-071: Owner không tạo khách hàng")
        void acc071() {
            api(403, "ROLE", "Không được tạo vai trò này.",
                    () -> service.create(owner, new Create("CUSTOMER", "A", "a@shop.com", null, "Matkhau123", "Matkhau123")));
        }

        @Test
        @DisplayName("UTC-ACC-072: Người nhà không tạo tài khoản")
        void acc072() {
            api(403, "ROLE", NO_MANAGE, () -> service.create(acc(20, "FAMILY_MEMBER"), family("Matkhau123", "Matkhau123")));
        }

        @Test
        @DisplayName("UTC-ACC-073: Mật khẩu xác nhận không khớp")
        void acc073() {
            api(400, "PASSWORD_CONFIRM", "Mật khẩu xác nhận không khớp.", () -> service.create(owner, family("Matkhau123", "Matkhau124")));
            neverCreate();
        }

        @Test
        @DisplayName("UTC-ACC-074: Mật khẩu 7 ký tự")
        void acc074() {
            badPassword("Mật khẩu cần ít nhất 8 ký tự.", "Abc1234");
        }

        @Test
        @DisplayName("UTC-ACC-075: Mật khẩu 8 ký tự")
        void acc075() {
            assertEquals(30, service.create(owner, family("Abcd1234", "Abcd1234")).id());
        }

        @Test
        @DisplayName("UTC-ACC-076: Mật khẩu 64 ký tự")
        void acc076() {
            String p = "a".repeat(63) + "1";
            assertEquals(30, service.create(owner, family(p, p)).id());
        }

        @Test
        @DisplayName("UTC-ACC-077: Mật khẩu 65 ký tự")
        void acc077() {
            badPassword("Mật khẩu tối đa 64 ký tự.", "a".repeat(64) + "1");
        }

        @Test
        @DisplayName("UTC-ACC-078: Mật khẩu có khoảng trắng")
        void acc078() {
            badPassword("Mật khẩu không được có khoảng trắng.", "Matkhau 123");
        }

        @Test
        @DisplayName("UTC-ACC-079: Mật khẩu chỉ có chữ")
        void acc079() {
            badPassword("Mật khẩu phải có cả chữ và số.", "abcdefgh");
        }

        @Test
        @DisplayName("UTC-ACC-080: Mật khẩu chỉ có số")
        void acc080() {
            badPassword("Mật khẩu phải có cả chữ và số.", "12345678");
        }

        @Test
        @DisplayName("UTC-ACC-081: Mật khẩu rỗng")
        void acc081() {
            badPassword("Nhập mật khẩu.", "");
        }

        @Test
        @DisplayName("UTC-ACC-082: Mật khẩu nhiều chữ có dấu vượt 72 byte")
        void acc082() {
            String p = "ằ".repeat(30) + "1";
            assertEquals(31, p.length());
            badPassword("Mật khẩu có nhiều chữ có dấu nên bị quá dài. Hãy bớt chữ có dấu hoặc rút ngắn mật khẩu.", p);
        }

        @Test
        @DisplayName("UTC-ACC-083: Email sai định dạng")
        void acc083() {
            api(400, "EMAIL", "Email không hợp lệ.",
                    () -> service.create(owner, new Create("FAMILY_MEMBER", "Trần Văn C", "family-at-shop", null, "Matkhau123", "Matkhau123")));
            neverCreate();
        }

        @Test
        @DisplayName("UTC-ACC-084: Email 101 ký tự")
        void acc084() {
            String email = "a".repeat(96) + "@a.vn";
            assertEquals(101, email.length());
            api(400, "EMAIL", "Email quá dài.",
                    () -> service.create(owner, new Create("FAMILY_MEMBER", "Trần Văn C", email, null, "Matkhau123", "Matkhau123")));
        }

        @Test
        @DisplayName("UTC-ACC-085: Không có số điện thoại")
        void acc085() {
            service.create(owner, new Create("FAMILY_MEMBER", "Trần Văn C", "family@shop.com", null, "Matkhau123", "Matkhau123"));
            verify(users).create(anyString(), anyString(), anyString(), anyString(), isNull(), anyString(), any(), any(), anyBoolean());
        }

        @Test
        @DisplayName("UTC-ACC-086: Số điện thoại sai")
        void acc086() {
            api(400, "PHONE", PHONE_RULE,
                    () -> service.create(owner, new Create("FAMILY_MEMBER", "Trần Văn C", "family@shop.com", "12345", "Matkhau123", "Matkhau123")));
        }

        @Test
        @DisplayName("UTC-ACC-087: Họ tên trống")
        void acc087() {
            api(400, "NAME", NAME_RULE,
                    () -> service.create(owner, new Create("FAMILY_MEMBER", "  ", "family@shop.com", null, "Matkhau123", "Matkhau123")));
        }

        @Test
        @DisplayName("UTC-ACC-088: Email đã được sử dụng")
        void acc088() {
            when(users.create(anyString(), anyString(), anyString(), anyString(), any(), anyString(), any(), any(), anyBoolean()))
                    .thenThrow(new ApiException(409, "EMAIL_IN_USE", "Email đã được sử dụng."));
            api(409, "EMAIL_IN_USE", "Email đã được sử dụng.", () -> service.create(owner, family("Matkhau123", "Matkhau123")));
            verify(passwordChanges, never()).require(anyInt());
        }

        @Test
        @DisplayName("UTC-ACC-089: Số điện thoại đã được sử dụng")
        void acc089() {
            when(users.create(anyString(), anyString(), anyString(), anyString(), any(), anyString(), any(), any(), anyBoolean()))
                    .thenThrow(new ApiException(409, "PHONE_IN_USE", "Số điện thoại đã được sử dụng."));
            api(409, "PHONE_IN_USE", "Số điện thoại đã được sử dụng.", () -> service.create(owner, family("Matkhau123", "Matkhau123")));
            verify(passwordChanges, never()).require(anyInt());
        }
    }

    // ================================================================== AccountMailService

    @Nested
    @DisplayName("AccountMailService")
    class Mail {
        JavaMailSender sender;
        ObjectProvider<JavaMailSender> provider;
        final Account family = new Account(30, "FAMILY_MEMBER", "Trần Văn C", "enc:x", "family@shop.com", null, null,
                "PENDING_VERIFICATION", AT, null, null, 0, 2);

        @BeforeEach
        @SuppressWarnings("unchecked")
        void setUp() {
            sender = mock(JavaMailSender.class);
            provider = mock(ObjectProvider.class);
            when(provider.getIfAvailable()).thenReturn(sender);
        }

        AccountMailService mail(boolean enabled, String from) {
            Settings settings = new Settings("http://localhost:3000/", null,
                    new Settings.Delivery(enabled, from, false, null, null, null), null, null, null);
            return new AccountMailService(settings, provider);
        }

        @Test
        @DisplayName("UTC-ACC-090: Gửi email tài khoản mới")
        void acc090() {
            assertTrue(mail(true, "no-reply@thors.vn").sendAccountCreated(family, "Matkhau123"));
            ArgumentCaptor<SimpleMailMessage> m = ArgumentCaptor.forClass(SimpleMailMessage.class);
            verify(sender, times(1)).send(m.capture());
            assertEquals("no-reply@thors.vn", m.getValue().getFrom());
            assertArrayEquals(new String[] {"family@shop.com"}, m.getValue().getTo());
            assertEquals("THORS - Tài khoản của bạn đã được tạo", m.getValue().getSubject());
            String text = m.getValue().getText();
            assertTrue(text.contains("family@shop.com"));
            assertTrue(text.contains("Matkhau123"));
            assertTrue(text.contains("Thành viên gia đình"));
        }

        @Test
        @DisplayName("UTC-ACC-091: Tắt gửi email")
        void acc091() {
            assertFalse(mail(false, "no-reply@thors.vn").sendAccountCreated(family, "Matkhau123"));
            verify(sender, never()).send(any(SimpleMailMessage.class));
        }

        @Test
        @DisplayName("UTC-ACC-092: Không có JavaMailSender")
        void acc092() {
            when(provider.getIfAvailable()).thenReturn(null);
            assertFalse(mail(true, "no-reply@thors.vn").sendAccountCreated(family, "Matkhau123"));
        }

        @Test
        @DisplayName("UTC-ACC-093: Địa chỉ gửi trống")
        void acc093() {
            assertFalse(mail(true, "  ").sendAccountCreated(family, "Matkhau123"));
            verify(sender, never()).send(any(SimpleMailMessage.class));
        }

        @Test
        @DisplayName("UTC-ACC-094: Gửi lỗi chỉ ghi log")
        void acc094() {
            doThrow(new MailSendException("smtp down")).when(sender).send(any(SimpleMailMessage.class));
            assertFalse(assertDoesNotThrow(() -> mail(true, "no-reply@thors.vn").sendAccountCreated(family, "Matkhau123")));
        }

        @Test
        @DisplayName("UTC-ACC-095: Nội dung email")
        void acc095() {
            Account d = new Account(31, "FAMILY_MEMBER", "Lê Thị D", "enc:x", "d@shop.com", null, null,
                    "PENDING_VERIFICATION", AT, null, null, 0, 2);
            String body = mail(true, "no-reply@thors.vn").body(d, "Matkhau123");
            assertTrue(body.contains("Xin chào Lê Thị D,"), body);
            assertTrue(body.contains("vai trò Thành viên gia đình"), body);
            assertTrue(body.contains("  - Mật khẩu tạm: Matkhau123"), body);
            assertTrue(body.contains("Mở http://localhost:3000/login"), body);
        }
    }

    // ================================================================== edit / changeStatus / lock / unlock

    @Nested
    @DisplayName("AccountService.edit / changeStatus / lock / unlock")
    class Status extends ServiceBase {
        final Account owner = acc(2, "OWNER");
        final Account admin = acc(1, "ADMIN");

        @Test
        @DisplayName("UTC-ACC-096: Admin đổi họ tên")
        void acc096() {
            given(acc(10, "FAMILY_MEMBER", "ACTIVE", 2));
            assertEquals(10, service.edit(admin, 10, new Edit(" Lê Thị D ", null)).id());
            verify(users).name(10, "Lê Thị D");
            verify(users, never()).status(anyInt(), anyString());
            verify(users).audit(1, "ACCOUNT_EDIT", 10, "Cập nhật thông tin / trạng thái tài khoản");
        }

        @Test
        @DisplayName("UTC-ACC-097: Admin đổi họ tên và vô hiệu hóa")
        void acc097() {
            given(acc(10, "FAMILY_MEMBER", "ACTIVE", 2));
            service.edit(admin, 10, new Edit("Lê Thị D", "DISABLED"));
            verify(users).name(10, "Lê Thị D");
            verify(users).status(10, "DISABLED");
            verify(codes).invalidateAll(10);
            verify(users).audit(1, "ACCOUNT_DEACTIVATE", 10, "ACTIVE -> DISABLED");
            verify(users).audit(eq(1), eq("ACCOUNT_EDIT"), eq(10), anyString());
        }

        @Test
        @DisplayName("UTC-ACC-098: Admin sửa, trạng thái không đổi")
        void acc098() {
            given(acc(10, "FAMILY_MEMBER", "ACTIVE", 2));
            service.edit(admin, 10, new Edit("Lê Thị D", "ACTIVE"));
            verify(users, never()).status(anyInt(), anyString());
            verify(codes, never()).invalidateAll(anyInt());
            verify(users, times(1)).audit(any(), anyString(), anyInt(), anyString());
            verify(users).audit(eq(1), eq("ACCOUNT_EDIT"), eq(10), anyString());
        }

        @Test
        @DisplayName("UTC-ACC-099: Owner không được sửa thành viên của mình")
        void acc099() {
            given(acc(10, "FAMILY_MEMBER", "ACTIVE", 2));
            api(403, "ROLE", "Chủ cửa hàng chỉ được xem thông tin thành viên, không được sửa.",
                    () -> service.edit(owner, 10, new Edit("Lê Thị D", null)));
            verify(users, never()).lock(anyInt());
            verify(users, never()).name(anyInt(), anyString());
            neverAudit();
        }

        @Test
        @DisplayName("UTC-ACC-100: Trạng thái không hợp lệ")
        void acc100() {
            given(acc(10, "FAMILY_MEMBER", "ACTIVE", 2));
            api(400, "STATUS", "Trạng thái không hợp lệ.", () -> service.edit(admin, 10, new Edit("Lê Thị D", "BANNED")));
            verify(users, never()).name(anyInt(), anyString());
        }

        @Test
        @DisplayName("UTC-ACC-101: Họ tên trống")
        void acc101() {
            given(acc(10, "FAMILY_MEMBER", "ACTIVE", 2));
            api(400, "NAME", NAME_RULE, () -> service.edit(admin, 10, new Edit("   ", null)));
            neverAudit();
        }

        @Test
        @DisplayName("UTC-ACC-102: Admin đổi trạng thái của chính mình")
        void acc102() {
            given(acc(1, "ADMIN", "ACTIVE", null));
            api(400, "SELF_LOCK", "Không thể thay trạng thái tài khoản của chính mình.",
                    () -> service.edit(admin, 1, new Edit("Quản trị", "DISABLED")));
            verify(users, never()).name(anyInt(), anyString());
            verify(users, never()).status(anyInt(), anyString());
        }

        @Test
        @DisplayName("UTC-ACC-103: Kích hoạt lại tài khoản đã vô hiệu hóa")
        void acc103() {
            given(acc(10, "FAMILY_MEMBER", "DISABLED", 2));
            assertEquals(10, service.changeStatus(owner, 10, "ACTIVE").id());
            verify(users).status(10, "ACTIVE");
            verify(codes).invalidateAll(10);
            verify(users).audit(2, "ACCOUNT_ACTIVATE", 10, "DISABLED -> ACTIVE");
        }

        @Test
        @DisplayName("UTC-ACC-104: Vô hiệu hóa tài khoản")
        void acc104() {
            given(acc(10, "FAMILY_MEMBER", "ACTIVE", 2));
            service.changeStatus(owner, 10, "DISABLED");
            verify(users).status(10, "DISABLED");
            verify(users).audit(2, "ACCOUNT_DEACTIVATE", 10, "ACTIVE -> DISABLED");
        }

        @Test
        @DisplayName("UTC-ACC-105: Trạng thái giữ nguyên")
        void acc105() {
            given(acc(10, "FAMILY_MEMBER", "DISABLED", 2));
            assertEquals(10, service.changeStatus(owner, 10, "DISABLED").id());
            verify(users, never()).status(anyInt(), anyString());
            verify(codes, never()).invalidateAll(anyInt());
            neverAudit();
        }

        @Test
        @DisplayName("UTC-ACC-106: Không đổi trạng thái của chính mình")
        void acc106() {
            given(admin);
            api(400, "SELF_LOCK", "Không thể thay trạng thái tài khoản của chính mình.", () -> service.changeStatus(admin, 1, "DISABLED"));
        }

        @Test
        @DisplayName("UTC-ACC-107: Không chuyển thủ công sang chờ xác minh")
        void acc107() {
            given(acc(10, "FAMILY_MEMBER", "ACTIVE", 2));
            api(400, "STATUS", "Trạng thái không hợp lệ.", () -> service.changeStatus(owner, 10, "PENDING_VERIFICATION"));
        }

        @Test
        @DisplayName("UTC-ACC-108: Tài khoản chưa xác minh")
        void acc108() {
            given(acc(10, "FAMILY_MEMBER", "PENDING_VERIFICATION", 2));
            api(400, "ACCOUNT_UNVERIFIED", "Tài khoản chưa xác minh, không thể kích hoạt thủ công.",
                    () -> service.changeStatus(owner, 10, "ACTIVE"));
        }

        @Test
        @DisplayName("UTC-ACC-109: Owner mở tài khoản bị Admin khóa")
        void acc109() {
            given(acc(10, "FAMILY_MEMBER", "LOCKED", 2));
            api(403, "LOCKED_BY_ADMIN", LOCKED_BY_ADMIN, () -> service.changeStatus(owner, 10, "ACTIVE"));
        }

        @Test
        @DisplayName("UTC-ACC-110: Owner vô hiệu hóa tài khoản bị Admin khóa")
        void acc110() {
            given(acc(10, "FAMILY_MEMBER", "LOCKED", 2));
            api(403, "LOCKED_BY_ADMIN", LOCKED_BY_ADMIN, () -> service.changeStatus(owner, 10, "DISABLED"));
        }

        @Test
        @DisplayName("UTC-ACC-111: Tài khoản không tồn tại")
        void acc111() {
            when(users.lock(99)).thenThrow(new ApiException(404, "ACCOUNT_NOT_FOUND", "Không tìm thấy tài khoản."));
            api(404, "ACCOUNT_NOT_FOUND", "Không tìm thấy tài khoản.", () -> service.changeStatus(admin, 99, "DISABLED"));
        }

        @Test
        @DisplayName("UTC-ACC-158: Owner tự chuyển tài khoản sang LOCKED")
        void acc158() {
            given(acc(10, "FAMILY_MEMBER", "ACTIVE", 2));
            api(403, "LOCK_ADMIN_ONLY", "Chỉ quản trị viên được khóa tài khoản.",
                    () -> service.changeStatus(owner, 10, "LOCKED"));
            verify(users, never()).status(anyInt(), anyString());
            verify(codes, never()).invalidateAll(anyInt());
            neverAudit();
        }

        @Test
        @DisplayName("UTC-ACC-112: Admin khóa Owner đang hoạt động")
        void acc112() {
            when(users.lock(5)).thenReturn(acc(5, "OWNER", "ACTIVE", 1));
            when(users.byId(5)).thenReturn(Optional.of(acc(5, "OWNER", "LOCKED", 1)));
            assertEquals("LOCKED", service.lock(admin, 5).status());
            verify(users).status(5, "LOCKED");
            verify(codes).invalidateAll(5);
            verify(users).audit(1, "ACCOUNT_LOCK", 5, "ACTIVE -> LOCKED");
        }

        @Test
        @DisplayName("UTC-ACC-113: Admin khóa Owner đã vô hiệu hóa")
        void acc113() {
            when(users.lock(5)).thenReturn(acc(5, "OWNER", "DISABLED", 1));
            when(users.byId(5)).thenReturn(Optional.of(acc(5, "OWNER", "LOCKED", 1)));
            service.lock(admin, 5);
            verify(users).audit(1, "ACCOUNT_LOCK", 5, "DISABLED -> LOCKED");
        }

        @Test
        @DisplayName("UTC-ACC-114: Đã khóa rồi")
        void acc114() {
            given(acc(5, "OWNER", "LOCKED", 1));
            assertEquals("LOCKED", service.lock(admin, 5).status());
            verify(users, never()).status(anyInt(), anyString());
            verify(codes, never()).invalidateAll(anyInt());
            neverAudit();
        }

        @Test
        @DisplayName("UTC-ACC-115: Owner không dùng chức năng khóa")
        void acc115() {
            api(403, "ROLE", ADMIN_ONLY, () -> service.lock(owner, 10));
            verify(users, never()).lock(anyInt());
        }

        @Test
        @DisplayName("UTC-ACC-116: Admin tự khóa mình")
        void acc116() {
            given(admin);
            api(400, "SELF_LOCK", "Không thể thay trạng thái tài khoản của chính mình.", () -> service.lock(admin, 1));
        }

        @Test
        @DisplayName("UTC-ACC-117: Mở khóa Owner")
        void acc117() {
            when(users.lock(5)).thenReturn(acc(5, "OWNER", "LOCKED", 1));
            when(users.byId(5)).thenReturn(Optional.of(acc(5, "OWNER", "ACTIVE", 1)));
            assertEquals("ACTIVE", service.unlock(admin, 5).status());
            verify(users).status(5, "ACTIVE");
            verify(codes).invalidateAll(5);
            verify(users).audit(1, "ACCOUNT_UNLOCK", 5, "LOCKED -> ACTIVE");
        }

        @Test
        @DisplayName("UTC-ACC-118: Tài khoản không ở trạng thái khóa")
        void acc118() {
            given(acc(5, "OWNER", "ACTIVE", 1));
            api(400, "NOT_LOCKED", "Tài khoản không ở trạng thái khóa.", () -> service.unlock(admin, 5));
        }

        @Test
        @DisplayName("UTC-ACC-119: Owner không mở khóa")
        void acc119() {
            api(403, "ROLE", ADMIN_ONLY, () -> service.unlock(owner, 10));
        }
    }

    // ================================================================== Đặt lại mật khẩu

    @Nested
    @DisplayName("AccountService.requestOwnerReset / resetRequests / resetByManager")
    class Reset extends ServiceBase {
        final Account owner = acc(2, "OWNER");
        final Account admin = acc(1, "ADMIN");

        Account shopOwner(String status) {
            return new Account(5, "OWNER", "Chủ Shop", "enc:x", "owner@shop.com", null, null, status, AT, AT, null, 0, 1);
        }

        void silent() {
            neverAudit();
            verifyNoInteractions(notices);
        }

        @Test
        @DisplayName("UTC-ACC-120: Owner gửi yêu cầu, báo cho Admin")
        void acc120() {
            when(users.byIdentifier("owner@shop.com")).thenReturn(Optional.of(shopOwner("ACTIVE")));
            service.requestOwnerReset("Owner@Shop.com");
            verify(users).audit(null, "PASSWORD_RESET_REQUEST", 5, "Chủ cửa hàng gửi yêu cầu đặt lại mật khẩu");
            verify(notices).toRole("ADMIN", NotificationTypes.PASSWORD_RESET_REQUEST, "Yêu cầu đặt lại mật khẩu",
                    "Chủ Shop (Chủ cửa hàng) vừa gửi yêu cầu đặt lại mật khẩu. Hãy mở trang Tài khoản để xem yêu cầu và đặt mật khẩu mới.",
                    NotificationTypes.ENTITY_USER, 5);
        }

        @Test
        @DisplayName("UTC-ACC-121: Đã có yêu cầu đang mở")
        void acc121() {
            when(users.byIdentifier("owner@shop.com")).thenReturn(Optional.of(shopOwner("ACTIVE")));
            when(users.hasOpenResetRequest(5)).thenReturn(true);
            service.requestOwnerReset("owner@shop.com");
            silent();
        }

        @Test
        @DisplayName("UTC-ACC-122: Email không có tài khoản")
        void acc122() {
            when(users.byIdentifier("none@shop.com")).thenReturn(Optional.empty());
            assertDoesNotThrow(() -> service.requestOwnerReset("none@shop.com"));
            silent();
        }

        @Test
        @DisplayName("UTC-ACC-123: Email của khách hàng")
        void acc123() {
            when(users.byIdentifier("kh@shop.com")).thenReturn(Optional.of(acc(20, "CUSTOMER")));
            assertDoesNotThrow(() -> service.requestOwnerReset("kh@shop.com"));
            silent();
        }

        @Test
        @DisplayName("UTC-ACC-124: Owner đang bị khóa")
        void acc124() {
            when(users.byIdentifier("owner@shop.com")).thenReturn(Optional.of(shopOwner("LOCKED")));
            assertDoesNotThrow(() -> service.requestOwnerReset("owner@shop.com"));
            silent();
        }

        @Test
        @DisplayName("UTC-ACC-125: Không nhập gì")
        void acc125() {
            assertDoesNotThrow(() -> service.requestOwnerReset("   "));
            verify(users, never()).byIdentifier(any());
            silent();
        }

        @Test
        @DisplayName("UTC-ACC-126: Không phải email hay số điện thoại")
        void acc126() {
            assertDoesNotThrow(() -> service.requestOwnerReset("abc"));
            silent();
        }

        @Test
        @DisplayName("UTC-ACC-127: Admin xem yêu cầu đang mở")
        void acc127() {
            List<OpenResetRequest> open = List.of(new OpenResetRequest(5, "Chủ Shop", "owner@shop.com", AT));
            when(users.openResetRequests()).thenReturn(open);
            assertEquals(open, service.resetRequests(admin));
        }

        @Test
        @DisplayName("UTC-ACC-128: Owner không xem yêu cầu")
        void acc128() {
            api(403, "ROLE", ADMIN_ONLY, () -> service.resetRequests(owner));
        }

        @Test
        @DisplayName("UTC-ACC-129: Admin đặt lại mật khẩu Owner có yêu cầu")
        void acc129() {
            given(shopOwner("ACTIVE"));
            when(users.hasOpenResetRequest(5)).thenReturn(true);
            service.resetByManager(admin, 5, new Password("Moi12345", "Moi12345"));
            verify(users).password(5, "enc:Moi12345", false);
            verify(users).status(5, "PENDING_VERIFICATION");
            verify(codes).invalidateAll(5);
            verify(users).audit(1, "PASSWORD_RESET_ADMIN", 5,
                    "Mật khẩu được đặt lại bởi ADMIN; cần kích hoạt lại; đã đăng xuất mọi phiên");
            verify(notices).toUser(eq(5), eq(NotificationTypes.ACCOUNT_SECURITY), eq("Mật khẩu đã được đặt lại"),
                    contains("vừa được quản trị viên đặt lại"));
        }

        @Test
        @DisplayName("UTC-ACC-130: Owner đặt lại mật khẩu người nhà")
        void acc130() {
            given(acc(10, "FAMILY_MEMBER", "ACTIVE", 2));
            service.resetByManager(owner, 10, new Password("Moi12345", "Moi12345"));
            verify(users, never()).hasOpenResetRequest(anyInt());
            verify(users).password(10, "enc:Moi12345", false);
            verify(users).status(10, "PENDING_VERIFICATION");
            verify(codes).invalidateAll(10);
            verify(users).audit(eq(2), eq("PASSWORD_RESET_ADMIN"), eq(10), startsWith("Mật khẩu được đặt lại bởi OWNER; "));
            verify(notices).toUser(eq(10), anyString(), anyString(), contains("vừa được chủ cửa hàng đặt lại"));
        }

        @Test
        @DisplayName("UTC-ACC-131: Tài khoản đã vô hiệu hóa giữ nguyên trạng thái")
        void acc131() {
            given(acc(10, "FAMILY_MEMBER", "DISABLED", 2));
            service.resetByManager(owner, 10, new Password("Moi12345", "Moi12345"));
            verify(users).password(10, "enc:Moi12345", false);
            verify(users, never()).status(anyInt(), anyString());
        }

        @Test
        @DisplayName("UTC-ACC-132: Owner chưa gửi yêu cầu")
        void acc132() {
            given(shopOwner("ACTIVE"));
            when(users.hasOpenResetRequest(5)).thenReturn(false);
            api(400, "NO_RESET_REQUEST", "Chủ cửa hàng chưa gửi yêu cầu đặt lại mật khẩu.",
                    () -> service.resetByManager(admin, 5, new Password("Moi12345", "Moi12345")));
            verify(users, never()).password(anyInt(), anyString(), anyBoolean());
        }

        @Test
        @DisplayName("UTC-ACC-133: Admin không đặt lại mật khẩu khách hàng")
        void acc133() {
            given(acc(20, "CUSTOMER"));
            api(403, "RESET_ROLE", "Vai trò này cần khôi phục mật khẩu theo luồng riêng.",
                    () -> service.resetByManager(admin, 20, new Password("Moi12345", "Moi12345")));
        }

        @Test
        @DisplayName("UTC-ACC-134: Admin không đặt lại mật khẩu người nhà")
        void acc134() {
            given(acc(11, "FAMILY_MEMBER", "ACTIVE", 2));
            api(403, "RESET_ROLE", "Vai trò này cần khôi phục mật khẩu theo luồng riêng.",
                    () -> service.resetByManager(admin, 11, new Password("Moi12345", "Moi12345")));
        }

        @Test
        @DisplayName("UTC-ACC-135: Mật khẩu xác nhận không khớp")
        void acc135() {
            given(acc(10, "FAMILY_MEMBER", "ACTIVE", 2));
            api(400, "PASSWORD_CONFIRM", "Mật khẩu xác nhận không khớp.",
                    () -> service.resetByManager(owner, 10, new Password("Moi12345", "Moi12346")));
            verify(users, never()).password(anyInt(), anyString(), anyBoolean());
        }

        @Test
        @DisplayName("UTC-ACC-136: Người nhà của Owner khác")
        void acc136() {
            given(acc(11, "FAMILY_MEMBER", "ACTIVE", 3));
            api(403, "OWNERSHIP", OWNERSHIP, () -> service.resetByManager(owner, 11, new Password("Moi12345", "Moi12345")));
        }
    }

    // ================================================================== AuthService.change

    @Nested
    @DisplayName("AuthService.change")
    class ChangePasswordTests {
        AccountRepository users;
        OtpRepository codes;
        NotificationPublisher notices;
        PasswordChangeRequirementRepository passwordChanges;
        AuthService auth;

        @BeforeEach
        void setUp() {
            users = mock(AccountRepository.class);
            codes = mock(OtpRepository.class);
            notices = mock(NotificationPublisher.class);
            passwordChanges = mock(PasswordChangeRequirementRepository.class);
            auth = new AuthService(users, ENCODER, codes, mock(OtpService.class), notices, passwordChanges);
        }

        Account actor(int id, long version) {
            return new Account(id, "FAMILY_MEMBER", "User " + id, "x", "u@shop.com", null, null, "ACTIVE", AT, AT, null, version, 2);
        }

        void inDb(int id, String status, long version, String hash) {
            when(users.lock(id)).thenReturn(new Account(id, "FAMILY_MEMBER", "User " + id, hash, "u@shop.com", null, null,
                    status, AT, AT, null, version, 2));
        }

        void wrongCurrent(ChangePassword r, Account actor) {
            api(400, "PASSWORD_CURRENT", "Mật khẩu hiện tại không đúng.", () -> auth.change(actor, r));
        }

        @Test
        @DisplayName("UTC-ACC-137: Đổi mật khẩu thành công")
        void acc137() {
            inDb(10, "ACTIVE", 3, "enc:Tam12345");
            auth.change(actor(10, 3), new ChangePassword("Tam12345", "Moi12345", "Moi12345"));
            verify(users).password(10, "enc:Moi12345", false);
            verify(passwordChanges).clear(10);
            verify(codes).invalidateAll(10);
            verify(users).audit(10, "PASSWORD_CHANGE", 10, "Password replaced; sessions revoked");
            verify(notices).toUser(eq(10), eq(NotificationTypes.ACCOUNT_SECURITY), eq("Mật khẩu đã được thay đổi"), anyString());
        }

        @Test
        @DisplayName("UTC-ACC-138: Sai mật khẩu hiện tại")
        void acc138() {
            inDb(10, "ACTIVE", 3, "enc:Tam12345");
            wrongCurrent(new ChangePassword("Sai12345", "Moi12345", "Moi12345"), actor(10, 3));
            verify(users, never()).password(anyInt(), anyString(), anyBoolean());
            verify(passwordChanges, never()).clear(anyInt());
        }

        @Test
        @DisplayName("UTC-ACC-139: Đã đổi mật khẩu ở phiên khác")
        void acc139() {
            inDb(10, "ACTIVE", 4, "enc:Tam12345");
            wrongCurrent(new ChangePassword("Tam12345", "Moi12345", "Moi12345"), actor(10, 3));
        }

        @Test
        @DisplayName("UTC-ACC-140: Tài khoản đã vô hiệu hóa")
        void acc140() {
            inDb(10, "DISABLED", 3, "enc:Tam12345");
            wrongCurrent(new ChangePassword("Tam12345", "Moi12345", "Moi12345"), actor(10, 3));
        }

        @Test
        @DisplayName("UTC-ACC-141: Tài khoản chỉ đăng nhập Google")
        void acc141() {
            inDb(20, "ACTIVE", 1, "!google-only");
            wrongCurrent(new ChangePassword("bat-ky", "Moi12345", "Moi12345"), actor(20, 1));
        }

        @Test
        @DisplayName("UTC-ACC-142: Mật khẩu mới trùng mật khẩu cũ")
        void acc142() {
            inDb(10, "ACTIVE", 3, "enc:Tam12345");
            api(400, "PASSWORD_SAME", "Mật khẩu mới phải khác mật khẩu hiện tại.",
                    () -> auth.change(actor(10, 3), new ChangePassword("Tam12345", "Tam12345", "Tam12345")));
        }

        @Test
        @DisplayName("UTC-ACC-143: Mật khẩu xác nhận không khớp")
        void acc143() {
            api(400, "PASSWORD_CONFIRM", "Mật khẩu xác nhận không khớp.",
                    () -> auth.change(actor(10, 3), new ChangePassword("Tam12345", "Moi12345", "Moi12346")));
            verify(users, never()).lock(anyInt());
        }

        @Test
        @DisplayName("UTC-ACC-144: Mật khẩu mới 7 ký tự")
        void acc144() {
            api(400, "PASSWORD", "Mật khẩu cần ít nhất 8 ký tự.",
                    () -> auth.change(actor(10, 3), new ChangePassword("Tam12345", "Moi1234", "Moi1234")));
        }
    }

    // ================================================================== AuditLogService

    @Nested
    @DisplayName("AuditLogService")
    class AuditLog {
        static final LocalDate D1 = LocalDate.of(2026, 12, 1);
        static final LocalDate D9 = LocalDate.of(2026, 12, 9);
        static final LocalDate D10 = LocalDate.of(2026, 12, 10);
        AuditLogRepository logs;
        AuditLogService service;
        final Account admin = acc(1, "ADMIN");
        final Page page = new Page(List.of(), 0, 20, 3, 1);

        @BeforeEach
        void setUp() {
            logs = mock(AuditLogRepository.class);
            when(logs.search(any(), anyInt(), anyInt())).thenReturn(page);
            service = new AuditLogService(logs);
        }

        Filter filter(LocalDate from, LocalDate to, String q, String status, int offset) {
            return new Filter(null, null, null, from, to, q, status, offset);
        }

        @Test
        @DisplayName("UTC-ACC-145: Lọc nhật ký, bỏ khoảng trắng")
        void acc145() {
            Page p = service.list(admin, new Filter(" ", null, null, D1, D10, " lock ", "FAILED", 420), 0, 20);
            verify(logs).search(new Filter(null, null, null, D1, D10, "lock", "FAILED", 420), 0, 20);
            assertSame(page, p);
        }

        @Test
        @DisplayName("UTC-ACC-146: Ngày bắt đầu = ngày kết thúc")
        void acc146() {
            assertDoesNotThrow(() -> service.list(admin, filter(D10, D10, null, null, 0), 0, 20));
            verify(logs).search(any(), eq(0), eq(20));
        }

        @Test
        @DisplayName("UTC-ACC-147: Owner không xem nhật ký")
        void acc147() {
            api(403, "ROLE", "Chỉ quản trị viên được xem nhật ký hệ thống.",
                    () -> service.list(acc(2, "OWNER"), filter(null, null, null, null, 0), 0, 20));
        }

        @Test
        @DisplayName("UTC-ACC-148: Trang âm")
        void acc148() {
            api(400, "PAGE", "Trang không hợp lệ.", () -> service.list(admin, filter(null, null, null, null, 0), -1, 20));
        }

        @Test
        @DisplayName("UTC-ACC-149: Kích thước trang 0")
        void acc149() {
            api(400, "PAGE_SIZE", "Kích thước trang phải từ 1 đến 100.", () -> service.list(admin, filter(null, null, null, null, 0), 0, 0));
        }

        @Test
        @DisplayName("UTC-ACC-150: Kích thước trang 101")
        void acc150() {
            api(400, "PAGE_SIZE", "Kích thước trang phải từ 1 đến 100.", () -> service.list(admin, filter(null, null, null, null, 0), 0, 101));
        }

        @Test
        @DisplayName("UTC-ACC-151: Ngày kết thúc trước ngày bắt đầu")
        void acc151() {
            api(400, "DATE_RANGE", "Ngày kết thúc phải sau hoặc bằng ngày bắt đầu.",
                    () -> service.list(admin, filter(D10, D9, null, null, 0), 0, 20));
        }

        @Test
        @DisplayName("UTC-ACC-152: Từ khóa 101 ký tự")
        void acc152() {
            api(400, "QUERY", "Từ khóa tìm kiếm quá dài.", () -> service.list(admin, filter(null, null, "a".repeat(101), null, 0), 0, 20));
        }

        @Test
        @DisplayName("UTC-ACC-153: Trạng thái lọc không hợp lệ")
        void acc153() {
            api(400, "STATUS_FILTER", "Trạng thái lọc không hợp lệ.", () -> service.list(admin, filter(null, null, null, "OK", 0), 0, 20));
        }

        @Test
        @DisplayName("UTC-ACC-154: Múi giờ 841 phút")
        void acc154() {
            api(400, "OFFSET", "Múi giờ không hợp lệ.", () -> service.list(admin, filter(null, null, null, null, 841), 0, 20));
        }

        @Test
        @DisplayName("UTC-ACC-155: Múi giờ -840 phút")
        void acc155() {
            assertDoesNotThrow(() -> service.list(admin, filter(null, null, null, null, -840), 0, 20));
            verify(logs).search(any(), eq(0), eq(20));
        }

        @Test
        @DisplayName("UTC-ACC-156: Thống kê nhật ký")
        void acc156() {
            Summary s = new Summary(7, 5, 2, 0, 0);
            when(logs.summary(D1, D10, 420)).thenReturn(s);
            assertSame(s, service.summary(admin, D1, D10, 420));
            verify(logs).summary(D1, D10, 420);
        }

        @Test
        @DisplayName("UTC-ACC-157: Thống kê với ngày kết thúc trước ngày bắt đầu")
        void acc157() {
            api(400, "DATE_RANGE", "Ngày kết thúc phải sau hoặc bằng ngày bắt đầu.", () -> service.summary(admin, D10, D1, 420));
            verify(logs, never()).summary(any(), any(), anyInt());
        }
    }
}
