package com.thors.module.auth.controller;

import com.thors.common.ApiException;
import com.thors.config.Settings;
import com.thors.module.account.mapper.AccountMapper;
import com.thors.module.account.repository.AccountRepository;
import com.thors.module.auth.dto.AuthRequests.Code;
import com.thors.module.auth.entity.OtpChallenge;
import com.thors.module.auth.service.FacebookAccountService;
import com.thors.module.auth.service.FacebookAccountService.Pending;
import com.thors.security.*;
import jakarta.servlet.http.*;
import jakarta.validation.Valid;
import java.util.Map;
import org.springframework.web.bind.annotation.*;

/**
 * HOÀN TẤT ĐĂNG NHẬP / LIÊN KẾT FACEBOOK (frontend: FacebookComplete.jsx, trang hồ sơ).
 *
 * Vì sao cần bước này: Facebook có thể không trả email, hoặc email chưa chắc thuộc về người dùng.
 * Nên khi Facebook xác thực xong mà chưa có tài khoản THORS liên kết sẵn, FacebookLoginHandler cất
 * thông tin Facebook vào phiên (FACEBOOK_PENDING) và đưa người dùng tới trang nhập email + mã OTP.
 * Nhập đúng mã mới tạo / liên kết tài khoản và đăng nhập.
 *
 * Luồng: GET /context → POST /email (gửi mã) → [POST /resend] → POST /verify (đúng mã → đăng nhập).
 * Liên kết từ trang hồ sơ: GET /status (đã liên kết chưa), POST /link (bắt đầu liên kết).
 *
 * Dữ liệu trong phiên: FACEBOOK_PENDING (thông tin Facebook, hết hạn 20 phút),
 * FACEBOOK_CHALLENGE (mã OTP đã gửi), FACEBOOK_LINK_USER / FACEBOOK_LINK_AT (đang liên kết từ hồ sơ).
 */
@RestController
@RequestMapping("/api/auth/facebook")
public class FacebookController {
    private final FacebookAccountService facebook;
    private final SessionAccess sessions;
    private final Settings settings;
    private final AccountRepository users;
    public FacebookController(FacebookAccountService facebook, SessionAccess sessions, Settings settings, AccountRepository users) {
        this.facebook = facebook; this.sessions = sessions; this.settings = settings; this.users = users;
    }

    /**
     * Dữ liệu gửi lên ở POST /email.
     *
     * @param email email người dùng nhập để nhận mã
     */
    public record Email(String email) {}

    /**
     * Lấy thông tin Facebook đang chờ hoàn tất trong phiên và kiểm tra còn hợp lệ.
     *
     * @param req request hiện tại
     * @return thông tin Facebook (id Facebook, tên, email, người đang liên kết nếu có)
     * @throws ApiException 503 FACEBOOK_NOT_CONFIGURED chưa bật Facebook; 400 FACEBOOK_EXPIRED hết 20 phút / không có
     */
    private Pending pending(HttpServletRequest req) {
        if (settings.facebook() == null || !settings.facebook().enabled())
            throw new ApiException(503, "FACEBOOK_NOT_CONFIGURED", "Facebook chưa được cấu hình.");
        var s = req.getSession(false);
        var p = s == null ? null : (Pending) s.getAttribute("FACEBOOK_PENDING");
        facebook.valid(p);
        return p;
    }
    /**
     * GET /api/auth/facebook/context — trạng thái trang hoàn tất (FacebookComplete gọi khi mở / F5).
     *
     * @param req request hiện tại
     * @return { email (gợi ý từ Facebook, rỗng khi đang liên kết), linking (đang liên kết từ hồ sơ?),
     *           sent (đã gửi mã chưa), destination (email đã che), resendSeconds }
     */
    @GetMapping("/context")
    Object context(HttpServletRequest req) {
        var p = pending(req);
        var c = (OtpChallenge) req.getSession().getAttribute("FACEBOOK_CHALLENGE");
        return Map.of("email", p.actor() == null ? (p.email() == null ? "" : p.email()) : "",
                "linking", p.actor() != null, "sent", c != null,
                "destination", c == null ? "" : mask(c.destination()),
                "resendSeconds", settings.auth().resendSeconds());
    }
    /**
     * POST /api/auth/facebook/email — gửi mã OTP tới email người dùng nhập.
     * synchronized trên phiên: bấm 2 lần liên tiếp không gửi 2 mã chồng nhau.
     *
     * @param r   { email }
     * @param req request hiện tại (cất FACEBOOK_CHALLENGE)
     * @return { destination (email đã che), resendSeconds }
     * @throws ApiException 409 FACEBOOK_LINK_REQUIRED email đã có tài khoản THORS; 409 FACEBOOK_IN_USE;
     *                      lỗi gửi mã từ OtpService
     */
    @PostMapping("/email")
    Object email(@RequestBody Email r, HttpServletRequest req) {
        var p = pending(req);
        synchronized (req.getSession()) {
            var c = facebook.send(p, r.email());
            req.getSession().setAttribute("FACEBOOK_CHALLENGE", c);
            return Map.of("destination", mask(c.destination()), "resendSeconds", settings.auth().resendSeconds());
        }
    }
    /**
     * POST /api/auth/facebook/resend — gửi lại mã tới đúng email đã nhập lần trước.
     *
     * @param req request hiện tại
     * @return { destination (email đã che), resendSeconds }
     * @throws ApiException 400 OTP_CONTEXT nếu chưa nhập email lần nào; lỗi gửi mã từ OtpService
     */
    @PostMapping("/resend")
    Object resend(HttpServletRequest req) {
        var p = pending(req);
        synchronized (req.getSession()) {
            var old = (OtpChallenge) req.getSession().getAttribute("FACEBOOK_CHALLENGE");
            if (old == null) throw new ApiException(400, "OTP_CONTEXT", "Hãy nhập email trước.");
            var c = facebook.send(p, old.destination());
            req.getSession().setAttribute("FACEBOOK_CHALLENGE", c);
            return Map.of("destination", mask(c.destination()), "resendSeconds", settings.auth().resendSeconds());
        }
    }
    /**
     * POST /api/auth/facebook/verify — kiểm tra mã OTP. Đúng → liên kết Facebook vào tài khoản,
     * xóa dữ liệu tạm trong phiên và TẠO PHIÊN ĐĂNG NHẬP.
     *
     * @param r   { code } — mã 6 số
     * @param req request hiện tại
     * @param res response hiện tại (gửi cookie phiên)
     * @return { account } — tài khoản vừa đăng nhập (không có mật khẩu)
     * @throws ApiException 400 mã sai / hết hạn / bị khóa (mã lỗi từ OtpService.Check)
     */
    @PostMapping("/verify")
    Object verify(@Valid @RequestBody Code r, HttpServletRequest req, HttpServletResponse res) {
        var p = pending(req);
        synchronized (req.getSession()) {
            var c = (OtpChallenge) req.getSession().getAttribute("FACEBOOK_CHALLENGE");
            var result = facebook.finish(p, c, r.code());
            if (!result.check().success())
                throw new ApiException(400, result.check().code(), result.check().message());
            req.getSession().removeAttribute("FACEBOOK_PENDING");
            req.getSession().removeAttribute("FACEBOOK_CHALLENGE");
            sessions.login(result.account(), req, res);
            return Map.of("account", AccountMapper.view(result.account()));
        }
    }
    /**
     * GET /api/auth/facebook/status — tài khoản đang đăng nhập đã liên kết Facebook chưa (trang hồ sơ).
     *
     * @return { linked }
     * @throws ApiException 401 chưa đăng nhập
     */
    @GetMapping("/status")
    Object status() {
        return Map.of("linked", users.facebookLink(sessions.current().id()) != null);
    }
    /**
     * POST /api/auth/facebook/link — bắt đầu liên kết Facebook vào tài khoản đang đăng nhập.
     * Ghi trong phiên "ai đang liên kết, lúc nào" (hết hạn sau 10 phút), trả đường dẫn sang Facebook.
     *
     * @param req request hiện tại
     * @return { url: "/oauth2/authorization/facebook" }
     * @throws ApiException 503 FACEBOOK_NOT_CONFIGURED; 401 chưa đăng nhập
     */
    @PostMapping("/link")
    Object link(HttpServletRequest req) {
        if (settings.facebook() == null || !settings.facebook().enabled())
            throw new ApiException(503, "FACEBOOK_NOT_CONFIGURED", "Facebook chưa được cấu hình.");
        var a = sessions.current();
        req.getSession().setAttribute("FACEBOOK_LINK_USER", SessionUser.from(a));
        req.getSession().setAttribute("FACEBOOK_LINK_AT", System.currentTimeMillis());
        return Map.of("url", "/oauth2/authorization/facebook");
    }
    /**
     * Che email để hiện lên màn hình: "minh@gmail.com" → "m***@gmail.com".
     *
     * @param email email đầy đủ
     * @return email đã che
     */
    private String mask(String email) { return email.charAt(0) + "***" + email.substring(email.indexOf('@')); }
}
