package com.thors.module.auth.service;

import com.thors.common.*;
import com.thors.module.account.entity.Account;
import com.thors.module.account.repository.AccountRepository;
import com.thors.module.auth.entity.OtpChallenge;
import com.thors.security.SessionUser;
import java.io.Serializable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * NGHIỆP VỤ ĐĂNG NHẬP / LIÊN KẾT FACEBOOK. Gọi từ FacebookLoginHandler (Facebook vừa xác thực xong)
 * và FacebookController (trang nhập email + OTP).
 *
 * Quy tắc: Facebook xác thực xong CHƯA đủ để vào THORS. Phải có email THORS đã xác minh bằng OTP:
 *   - Facebook đã liên kết tài khoản đã xác minh email → đăng nhập luôn (login).
 *   - Chưa liên kết → nhập email, gửi OTP (send); đúng mã → liên kết + kích hoạt (finish).
 *     Email chưa có tài khoản thì tạo tài khoản CUSTOMER tạm (chờ xác minh) để giữ chỗ.
 *     Email đã có tài khoản thật thì từ chối: phải đăng nhập tài khoản đó rồi liên kết trong hồ sơ.
 *   - Liên kết từ hồ sơ (actor != null): luôn gửi OTP tới email của tài khoản đang đăng nhập.
 */
@Service
public class FacebookAccountService {
    /**
     * Thông tin Facebook đang chờ hoàn tất, cất trong phiên (FACEBOOK_PENDING).
     *
     * @param subject id Facebook của người dùng (chỉ gồm chữ số)
     * @param name    tên trên Facebook
     * @param email   email Facebook trả về (có thể không có)
     * @param actor   người đang đăng nhập nếu đang liên kết từ hồ sơ; null nếu đăng nhập bằng Facebook
     * @param expires hết hạn lúc nào (mili giây, 20 phút sau khi Facebook trả về)
     */
    public record Pending(String subject, String name, String email, SessionUser actor, long expires)
            implements Serializable {}

    /**
     * Kết quả kiểm tra mã ở finish().
     *
     * @param check   kết quả kiểm tra mã OTP
     * @param account tài khoản đã liên kết (null nếu mã sai)
     */
    public record Result(OtpService.Check check, Account account) {}
    private final AccountRepository users;
    private final OtpService otp;

    public FacebookAccountService(AccountRepository users, OtpService otp) {
        this.users = users;
        this.otp = otp;
    }

    /**
     * Kiểm tra thông tin Facebook trong phiên còn dùng được: có, chưa hết 20 phút, id Facebook hợp lệ.
     *
     * @param p thông tin Facebook trong phiên
     * @throws ApiException 400 FACEBOOK_EXPIRED hoặc FACEBOOK_FAILED
     */
    public void valid(Pending p) {
        if (p == null || p.expires() < System.currentTimeMillis())
            throw new ApiException(400, "FACEBOOK_EXPIRED", "Phiên Facebook đã hết hạn. Vui lòng bắt đầu lại.");
        if (p.subject() == null || !p.subject().matches("[0-9]{1,255}"))
            throw new ApiException(400, "FACEBOOK_FAILED", "Thông tin Facebook không hợp lệ.");
    }

    /**
     * Lấy tài khoản đang liên kết Facebook (từ hồ sơ) và kiểm tra phiên của họ còn hiệu lực
     * (không bị khóa, chưa đổi mật khẩu / vai trò kể từ lúc bấm liên kết).
     *
     * @param p thông tin Facebook có actor
     * @return tài khoản đang liên kết
     * @throws ApiException 401 LINK_EXPIRED nếu phiên liên kết không còn hiệu lực
     */
    private Account actor(Pending p) {
        var a = users.lock(p.actor().userId());
        if (!a.active() || a.authVersion() != p.actor().authVersion()
                || !a.passwordHash().equals(p.actor().passwordHash()) || !a.role().equals(p.actor().role()))
            throw new ApiException(401, "LINK_EXPIRED", "Phiên liên kết đã hết hiệu lực. Vui lòng đăng nhập lại.");
        return a;
    }

    /**
     * Facebook vừa xác thực xong: có được đăng nhập thẳng không?
     * Chỉ trả tài khoản khi Facebook này ĐÃ liên kết với tài khoản đang hoạt động và đã xác minh email.
     * Trả null khi phải qua bước nhập email + OTP (chưa liên kết, hoặc đang liên kết từ hồ sơ).
     *
     * @param p thông tin Facebook
     * @return tài khoản để đăng nhập, hoặc null
     * @throws ApiException 403 ACCOUNT_BLOCKED; 403 FACEBOOK_EMAIL_REQUIRED nếu tài khoản chưa xác minh email
     */
    @Transactional
    public Account login(Pending p) {
        valid(p);
        users.lockIdentityRegistry();
        if (p.actor() != null) {
            actor(p); // Explicit linking always verifies the THORS email with a fresh OTP.
            return null;
        }
        var linked = users.byFacebook(p.subject());
        if (linked.isEmpty()) return null;
        var a = users.lock(linked.get().id());
        if (!a.active()) throw new ApiException(403, "ACCOUNT_BLOCKED", "Tài khoản chưa kích hoạt hoặc đã bị khóa.");
        if (!a.verified("EMAIL")) throw new ApiException(403, "FACEBOOK_EMAIL_REQUIRED", "Hãy đăng nhập THORS và xác minh email trước.");
        return a;
    }

    /**
     * Giá trị đặt tạm vào ô password_hash của tài khoản giữ chỗ (tạo bởi send()).
     * Bắt đầu bằng "!" nên không đăng nhập bằng mật khẩu được; gắn id Facebook để chỉ đúng
     * người Facebook đó mới hoàn tất được tài khoản này.
     *
     * @param p thông tin Facebook
     * @return chuỗi "!FACEBOOK_PENDING:<khóa Facebook>"
     */
    private String pendingHash(Pending p) { return "!FACEBOOK_PENDING:" + users.facebookKey(p.subject()); }

    /**
     * GỬI MÃ OTP để hoàn tất Facebook. Xác định tài khoản sẽ nhận mã:
     *   - Liên kết từ hồ sơ: tài khoản đang đăng nhập.
     *   - Email chưa có tài khoản: tạo tài khoản CUSTOMER giữ chỗ (PENDING_VERIFICATION).
     *   - Email là tài khoản giữ chỗ của chính Facebook này: dùng lại.
     *   - Email đã có tài khoản thật: từ chối.
     * Rồi kiểm tra Facebook / tài khoản chưa liên kết chỗ khác, và gửi mã.
     *
     * @param p            thông tin Facebook
     * @param enteredEmail email người dùng nhập (bỏ qua khi liên kết từ hồ sơ)
     * @return yêu cầu OTP để cất vào phiên
     * @throws ApiException 409 FACEBOOK_LINK_REQUIRED / FACEBOOK_IN_USE / FACEBOOK_ALREADY_LINKED; lỗi gửi mã
     */
    @Transactional
    public OtpChallenge send(Pending p, String enteredEmail) {
        valid(p);
        users.lockIdentityRegistry();
        Account a;
        if (p.actor() != null) {
            a = actor(p);
        } else {
            String email = ContactNormalizer.newEmail(enteredEmail);
            var found = users.byIdentifier(email);
            if (found.isPresent()) {
                a = users.lock(found.get().id());
                if (!a.pending() || !"CUSTOMER".equals(a.role()) || !pendingHash(p).equals(a.passwordHash()))
                    throw new ApiException(409, "FACEBOOK_LINK_REQUIRED",
                            "Email đã có tài khoản THORS. Hãy đăng nhập tài khoản đó rồi liên kết Facebook trong hồ sơ.");
            } else {
                String name = p.name() == null || p.name().isBlank() ? "Khách hàng Facebook" : p.name();
                a = users.create("CUSTOMER", ContactNormalizer.name(name), pendingHash(p), email,
                        null, "PENDING_VERIFICATION", null, null, false);
            }
        }
        var linked = users.byFacebook(p.subject());
        if (linked.isPresent() && linked.get().id() != a.id())
            throw new ApiException(409, "FACEBOOK_IN_USE", "Facebook đã liên kết tài khoản khác.");
        var current = users.facebookLink(a.id());
        if (current != null && !current.equals(users.facebookKey(p.subject())))
            throw new ApiException(409, "FACEBOOK_ALREADY_LINKED", "Tài khoản đã liên kết Facebook khác.");
        return otp.issue(a.id(), "FACEBOOK", "EMAIL", false);
    }

    /**
     * KIỂM TRA MÃ và HOÀN TẤT: đúng mã → gắn Facebook vào tài khoản, đánh dấu email đã xác minh,
     * ghi audit FACEBOOK_EMAIL_VERIFIED. Tài khoản giữ chỗ thì được kích hoạt và đổi password_hash
     * thành "!FACEBOOK_ONLY" (chỉ đăng nhập bằng Facebook).
     * Mã sai KHÔNG ném lỗi mà trả Result, để số lần sai vẫn được lưu vào DB.
     *
     * @param p    thông tin Facebook
     * @param c    yêu cầu OTP trong phiên
     * @param code mã người dùng nhập
     * @return kết quả kiểm tra + tài khoản (khi đúng)
     * @throws ApiException 400 OTP_CONTEXT chưa gửi mã / không khớp; 400 FACEBOOK_EXPIRED tài khoản giữ chỗ không còn
     */
    @Transactional
    public Result finish(Pending p, OtpChallenge c, String code) {
        valid(p);
        if (c == null || !"FACEBOOK".equals(c.context()))
            throw new ApiException(400, "OTP_CONTEXT", "Hãy gửi mã OTP trước.");
        users.lockIdentityRegistry();
        var a = users.lock(c.userId());
        if (p.actor() != null) {
            var owner = actor(p);
            if (owner.id() != a.id()) throw new ApiException(400, "OTP_CONTEXT", "Yêu cầu không hợp lệ.");
        } else if (!a.pending() || !"CUSTOMER".equals(a.role()) || !pendingHash(p).equals(a.passwordHash())) {
            throw new ApiException(400, "FACEBOOK_EXPIRED", "Yêu cầu đăng ký không còn hiệu lực.");
        }
        // Do not throw for wrong OTP here: its attempt count must commit.
        var check = otp.verify(c, code);
        if (!check.success()) return new Result(check, null);
        users.linkFacebook(a.id(), p.subject());
        users.verify(a.id(), "EMAIL", p.actor() == null);
        if (p.actor() == null) users.password(a.id(), "!FACEBOOK_ONLY", false);
        users.audit(a.id(), "FACEBOOK_EMAIL_VERIFIED", a.id(), "EMAIL");
        return new Result(check, users.byId(a.id()).orElseThrow());
    }
}
