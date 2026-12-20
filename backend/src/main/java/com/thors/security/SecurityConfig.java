package com.thors.security;

import com.thors.config.PublicUrls;
import com.thors.config.Settings;
import com.thors.module.account.repository.AccountRepository;
import com.thors.module.account.repository.PasswordChangeRequirementRepository;
import com.thors.module.auth.controller.GoogleLoginHandler;
import com.thors.module.auth.controller.FacebookLoginHandler;
import org.springframework.security.oauth2.client.authentication.OAuth2AuthenticationToken;
import org.springframework.security.oauth2.client.web.DefaultOAuth2AuthorizationRequestResolver;
import org.springframework.security.oauth2.client.web.OAuth2AuthorizationRequestResolver;
import org.springframework.security.oauth2.core.endpoint.OAuth2AuthorizationRequest;
import org.springframework.security.oauth2.core.endpoint.OAuth2ParameterNames;
import org.springframework.beans.factory.ObjectProvider;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.security.oauth2.core.ClientAuthenticationMethod;
import java.util.ArrayList;
import org.springframework.context.annotation.*;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.*;
import org.springframework.security.oauth2.client.registration.*;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.csrf.*;

/**
 * CẤU HÌNH BẢO MẬT CHUNG của backend (Spring Security). Mọi request tới server đều đi qua đây
 * TRƯỚC khi vào controller.
 *
 * Thứ tự một request đi qua:
 *   1. Kiểm tra CSRF: POST/PUT/PATCH/DELETE phải kèm token lấy từ GET /api/auth/csrf, thiếu/sai → 403.
 *   2. Đọc phiên đăng nhập từ cookie JSESSIONID (SessionAccess.login đã lưu SessionUser vào phiên).
 *   3. AccountStateFilter: đối chiếu phiên với DB (tài khoản bị khóa / đổi mật khẩu → hủy phiên;
 *      đang bị bắt đổi mật khẩu → 403 PASSWORD_CHANGE_REQUIRED).
 *   4. Luật đường dẫn (authorizeHttpRequests): API công khai (permitAll), API theo vai trò (hasRole),
 *      còn lại chỉ cần đăng nhập (authenticated). Chưa đăng nhập → 401, sai vai trò → 403.
 *   5. Qua hết thì request mới tới controller.
 *
 * Các file cùng thư mục security/:
 *   - SessionAccess      : tạo / đọc / hủy phiên đăng nhập.
 *   - SessionUser        : "thẻ" cất trong phiên (id, vai trò, phiên bản mật khẩu).
 *   - AccountStateFilter : bộ lọc ở bước 3.
 *   - RequestLimitFilter : giới hạn số lần gọi /api/auth/** theo IP (CHƯA được đăng ký, chưa có tác dụng).
 *
 * Frontend chỉ ẩn trang (RequireAuth trong routes/index.jsx); chặn thật sự là ở file này.
 * Thêm API mới cần giới hạn vai trò thì thêm luật vào hàm security() bên dưới.
 */
@Configuration
public class SecurityConfig {
        /** Đường bấm "Đăng nhập bằng Google/Facebook" (Spring tạo sẵn). */
        private static final String OAUTH_AUTHORIZATION_BASE = "/oauth2/authorization";
        /** Google/Facebook trả người dùng về đây; phải khai báo ở Google Console / Facebook Developers. */
        private static final String OAUTH_CALLBACK_PATH = "/login/oauth2/code/";

        /**
         * CHỌN ĐỊA CHỈ QUAY VỀ khi đăng nhập Google/Facebook.
         * Khi người dùng bấm "Đăng nhập bằng Google", Spring tạo yêu cầu gửi sang Google kèm redirect URI
         * (địa chỉ Google trả người dùng về sau khi xác thực). Hàm này thay redirect URI theo địa chỉ trang
         * người dùng đang mở (localhost hay tên miền VPS, xem thors.public-urls), để chạy được ở cả hai nơi.
         * Trang mở bằng địa chỉ không có trong danh sách thì giữ redirect-uri trong cấu hình.
         *
         * @param registrations danh sách nhà cung cấp đăng nhập đã bật (google, facebook)
         * @param publicUrls    các địa chỉ công khai hợp lệ của hệ thống
         * @return bộ tạo yêu cầu đăng nhập OAuth2 đã sửa redirect URI
         */
        static OAuth2AuthorizationRequestResolver redirectByHost(
                        ClientRegistrationRepository registrations, PublicUrls publicUrls) {
                var base = new DefaultOAuth2AuthorizationRequestResolver(registrations, OAUTH_AUTHORIZATION_BASE);
                return new OAuth2AuthorizationRequestResolver() {
                        @Override
                        public OAuth2AuthorizationRequest resolve(HttpServletRequest req) {
                                return withHost(req, base.resolve(req));
                        }

                        @Override
                        public OAuth2AuthorizationRequest resolve(HttpServletRequest req, String registrationId) {
                                return withHost(req, base.resolve(req, registrationId));
                        }

                        private OAuth2AuthorizationRequest withHost(HttpServletRequest req, OAuth2AuthorizationRequest r) {
                                if (r == null || !publicUrls.matches(req))
                                        return r;
                                String id = r.getAttribute(OAuth2ParameterNames.REGISTRATION_ID);
                                return OAuth2AuthorizationRequest.from(r)
                                                .redirectUri(publicUrls.baseFor(req, null) + OAUTH_CALLBACK_PATH + id)
                                                .build();
                        }
                };
        }

        /**
         * BỘ MÃ HÓA MẬT KHẨU BCrypt (độ khó 12). DB chỉ lưu password_hash, không lưu mật khẩu thật.
         * Dùng ở: AuthService.authenticate (so mật khẩu nhập vào với password_hash trong bảng user),
         * đăng ký / đổi / đặt lại mật khẩu (mã hóa mật khẩu mới trước khi lưu).
         */
        @Bean
        PasswordEncoder passwords() {
                return new BCryptPasswordEncoder(12);
        }

        /**
         * KHAI BÁO NHÀ CUNG CẤP ĐĂNG NHẬP NGOÀI (Google, Facebook).
         * Chỉ tạo khi application.yml bật ít nhất một trong hai (thors.google.enabled / thors.facebook.enabled).
         * Mỗi nhà cung cấp gồm: mã ứng dụng (client id/secret), quyền xin (scope) và các địa chỉ của
         * Google/Facebook để xin mã, đổi mã lấy token, đọc thông tin người dùng.
         * Bật Facebook mà thiếu client id / secret / phiên bản API thì báo lỗi ngay lúc khởi động server.
         *
         * @param settings cấu hình đọc từ application.yml
         * @return danh sách nhà cung cấp đăng nhập đã bật
         */
        @Bean
        @org.springframework.boot.autoconfigure.condition.ConditionalOnExpression("${thors.google.enabled:false} or ${thors.facebook.enabled:false}")
        ClientRegistrationRepository googleRegistration(Settings settings) {
                var registrations = new ArrayList<ClientRegistration>();
                if (settings.google().enabled()) {
                        var g = settings.google();
                        var registration = ClientRegistration.withRegistrationId("google")
                                        .clientId(g.clientId())
                                        .clientSecret(g.clientSecret())
                                        .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
                                        .redirectUri(g.redirectUri())
                                        .scope("openid", "profile", "email")
                                        .authorizationUri("https://accounts.google.com/o/oauth2/v2/auth")
                                        .tokenUri("https://oauth2.googleapis.com/token")
                                        .jwkSetUri("https://www.googleapis.com/oauth2/v3/certs")
                                        .issuerUri("https://accounts.google.com")
                                        .userInfoUri("https://openidconnect.googleapis.com/v1/userinfo")
                                        .userNameAttributeName("sub")
                                        .clientName("Google")
                                        .build();
                        registrations.add(registration);
                }
                var f = settings.facebook();
                if (f != null && f.enabled()) {
                        if (f.clientId() == null || f.clientId().isBlank() || f.clientSecret() == null
                                        || f.clientSecret().isBlank()
                                        || f.apiVersion() == null || !f.apiVersion().matches("v[0-9]+\\.[0-9]+"))
                                throw new IllegalStateException(
                                                "Cần cấu hình FACEBOOK_CLIENT_ID, FACEBOOK_CLIENT_SECRET và FACEBOOK_API_VERSION.");
                        registrations.add(ClientRegistration.withRegistrationId("facebook")
                                        .clientId(f.clientId()).clientSecret(f.clientSecret())
                                        .clientAuthenticationMethod(ClientAuthenticationMethod.CLIENT_SECRET_POST)
                                        .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
                                        .redirectUri(f.redirectUri()).scope("public_profile", "email")
                                        .authorizationUri(
                                                        "https://www.facebook.com/" + f.apiVersion() + "/dialog/oauth")
                                        .tokenUri("https://graph.facebook.com/" + f.apiVersion()
                                                        + "/oauth/access_token")
                                        .userInfoUri("https://graph.facebook.com/" + f.apiVersion()
                                                        + "/me?fields=id,name,email")
                                        .userNameAttributeName("id").clientName("Facebook").build());
                }
                return new InMemoryClientRegistrationRepository(registrations);
        }

        /**
         * CHUỖI BỘ LỌC BẢO MẬT: luật chặn áp cho MỌI request (xem thứ tự ở đầu lớp).
         * Hàm này lần lượt cấu hình:
         *   1. CSRF (bỏ qua cho các webhook do hệ thống ngoài gọi).
         *   2. Luật đường dẫn: công khai → theo vai trò → còn lại phải đăng nhập.
         *   3. Tắt các cơ chế mặc định của Spring không dùng (form đăng nhập, Basic auth, logout, lưu request).
         *   4. Câu trả lời JSON khi bị chặn: 401 UNAUTHENTICATED (chưa đăng nhập), 403 FORBIDDEN (sai quyền).
         *   5. Gắn AccountStateFilter ngay sau bước đọc phiên.
         *   6. Đăng nhập Google/Facebook (nếu bật): thành công → GoogleLoginHandler / FacebookLoginHandler,
         *      thất bại → về /login?error=google_failed hoặc facebook_failed.
         *
         * @param http            bộ dựng cấu hình của Spring Security
         * @param settings        cấu hình đọc từ application.yml
         * @param users           đọc tài khoản (cho AccountStateFilter)
         * @param handler         xử lý khi đăng nhập Google thành công
         * @param facebookHandler xử lý khi đăng nhập Facebook thành công
         * @param passwordChanges biết tài khoản nào đang bị bắt đổi mật khẩu
         * @param publicUrls      địa chỉ công khai, để chuyển hướng về đúng frontend
         * @param oauthClients    nhà cung cấp đăng nhập ngoài (có thể không có nếu chưa bật)
         * @return chuỗi bộ lọc đã cấu hình
         */
        @Bean
        SecurityFilterChain security(
                        HttpSecurity http, Settings settings, AccountRepository users, GoogleLoginHandler handler,
                        FacebookLoginHandler facebookHandler, PasswordChangeRequirementRepository passwordChanges,
                        PublicUrls publicUrls, ObjectProvider<ClientRegistrationRepository> oauthClients)
                        throws Exception {
                // CSRF: mọi POST/PUT/DELETE phải gửi kèm token lấy từ GET /api/auth/csrf (frontend: http.js
                // refreshCsrf). Token lưu trong session; thiếu hoặc sai → 403, request không tới controller.
                // Các đường dẫn ignoringRequestMatchers bên dưới là webhook do hệ thống ngoài gọi nên được bỏ qua.
                http.csrf(
                                c -> c.csrfTokenRepository(new HttpSessionCsrfTokenRepository())
                                                .csrfTokenRequestHandler(new CsrfTokenRequestAttributeHandler())
                                                .ignoringRequestMatchers("/api/payment/payos/webhook",
                                                                // Chỉ endpoint gốc do Meta gọi (không có cookie/CSRF); các
                                                                // endpoint con của màn hình POS vẫn phải gửi CSRF
                                                                "/api/facebook/webhook",
                                                                "/api/returns/public",
                                                                "/api/returns/upload-evidence",
                                                                // GHN gọi webhook từ máy chủ của họ, không có cookie/CSRF; được bảo vệ
                                                                // bằng chuỗi bí mật trong đường dẫn (thors.ghn.webhook-secret)
                                                                "/api/ghn/webhook/**"));
                // Các đường dẫn liệt kê dưới đây gọi được khi CHƯA đăng nhập (permitAll),
                // trong đó có /api/auth/login (đăng nhập bằng email + mật khẩu).
                http.authorizeHttpRequests(
                                a -> a.requestMatchers(
                                                "/api/auth/csrf",
                                                "/api/auth/capabilities",
                                                "/api/auth/facebook/context",
                                                "/api/auth/facebook/email",
                                                "/api/auth/facebook/resend",
                                                "/api/auth/facebook/verify",
                                                "/api/auth/register",
                                                "/api/auth/login",
                                                "/api/auth/activation",
                                                "/api/auth/forgot-password",
                                                "/api/auth/password-reset-requests",
                                                "/api/auth/otp/**",
                                                "/api/auth/reset-password",
                                                "/api/shop/**",
                                                "/oauth2/**",
                                                "/login/oauth2/**",
                                                "/api/payment/payos/webhook",
                                                // Meta xác thực (GET) và đẩy sự kiện (POST) vào đúng đường dẫn gốc này
                                                "/api/facebook/webhook",
                                                "/api/returns/track/**",
                                                "/api/returns/public",
                                                "/api/returns/upload-evidence",
                                                "/api/ghn/webhook/**",
                                                "/error")
                                                .permitAll()
                                                // ── Chặn theo vai trò ngay ở đường dẫn: sai vai trò là 403, không vào tới code
                                                // (các service vẫn tự kiểm tra; đây là lớp chặn thứ hai). Luật cụ thể đặt
                                                // TRƯỚC luật "/**" cùng nhánh vì Spring dừng ở luật khớp đầu tiên.
                                                // Đổi trả: khách chỉ được gửi yêu cầu cho đơn của mình (POST); còn lại là
                                                // màn quản lý của chủ shop. track/public/upload-evidence đã permitAll ở trên.
                                                .requestMatchers(HttpMethod.POST, "/api/returns")
                                                .hasAnyRole("CUSTOMER", "OWNER")
                                                // Khách báo biên lai cước gửi hàng trả về cho đơn của mình
                                                .requestMatchers("/api/returns/mine/**")
                                                .hasRole("CUSTOMER")
                                                .requestMatchers("/api/returns", "/api/returns/**")
                                                .hasRole("OWNER")
                                                // Danh mục bản quản trị (cửa hàng dùng /api/shop/categories)
                                                .requestMatchers(HttpMethod.GET, "/api/categories/*/direct-products")
                                                .hasRole("OWNER")
                                                .requestMatchers(HttpMethod.GET, "/api/categories", "/api/categories/**")
                                                .hasAnyRole("OWNER", "FAMILY_MEMBER")
                                                // Khuyến mãi: khách chỉ xem voucher của mình lúc thanh toán (GET danh sách)
                                                .requestMatchers(HttpMethod.GET, "/api/promotions")
                                                .hasAnyRole("OWNER", "CUSTOMER")
                                                .requestMatchers("/api/promotions", "/api/promotions/**")
                                                .hasRole("OWNER")
                                                // Bán tại quầy, cài đặt website, nhật ký hệ thống
                                                .requestMatchers("/api/sales/**")
                                                .hasAnyRole("OWNER", "FAMILY_MEMBER")
                                                .requestMatchers("/api/website-settings")
                                                .hasRole("OWNER")
                                                .requestMatchers("/api/audit-logs", "/api/audit-logs/**")
                                                .hasRole("ADMIN")
                                                // Tài khoản: hồ sơ của chính mình thì ai cũng dùng; quản lý tài khoản là Admin/Owner
                                                .requestMatchers("/api/accounts/profile", "/api/accounts/profile/**")
                                                .authenticated()
                                                .requestMatchers("/api/accounts", "/api/accounts/**")
                                                .hasAnyRole("ADMIN", "OWNER")
                                                // Chat: hộp thư cửa hàng / cài đặt / khung chat của khách
                                                .requestMatchers("/api/chat/settings")
                                                .hasRole("OWNER")
                                                .requestMatchers("/api/chat/conversations", "/api/chat/conversations/**", "/api/chat/quick-replies")
                                                .hasAnyRole("OWNER", "FAMILY_MEMBER")
                                                .requestMatchers("/api/chat/me", "/api/chat/me/**")
                                                .hasRole("CUSTOMER")
                                                // Đơn online: các thao tác chỉ phía cửa hàng (khách vẫn xem / hủy đơn của mình)
                                                .requestMatchers("/api/ghn/suggest")
                                                .hasAnyRole("OWNER", "FAMILY_MEMBER")
                                                .requestMatchers("/api/orders/counts", "/api/orders/delivery-proof/required", "/api/orders/*/delivery-suggestion")
                                                .hasAnyRole("OWNER", "FAMILY_MEMBER")
                                                .requestMatchers(HttpMethod.POST, "/api/orders/*/delivered")
                                                .hasAnyRole("OWNER", "FAMILY_MEMBER")
                                                .requestMatchers(HttpMethod.POST, "/api/orders/*/refunded")
                                                .hasRole("OWNER")
                                                // Chức năng của khách: chỉ tài khoản khách hàng (quản trị không dùng giỏ hàng,
                                                // đặt hàng, sổ địa chỉ, số đo, phối đồ theo số đo, mặc thử)
                                                .requestMatchers(HttpMethod.POST, "/api/checkout")
                                                .hasRole("CUSTOMER")
                                                // Tính phí ship ở trang Đặt hàng
                                                .requestMatchers("/api/checkout/shipping-fee")
                                                .hasRole("CUSTOMER")
                                                .requestMatchers("/api/cart", "/api/cart/**", "/api/addresses", "/api/addresses/**",
                                                                "/api/customer/addresses", "/api/customer/addresses/**",
                                                                "/api/body-profile/**", "/api/try-on/**")
                                                .hasRole("CUSTOMER")
                                                .requestMatchers("/api/warehouse", "/api/warehouse/**")
                                                .hasAnyRole("OWNER", "FAMILY_MEMBER")
                                                // Màn hình Social POS: đọc chat, gửi tin, tạo đơn — cùng quyền với route /facebook
                                                .requestMatchers("/api/facebook/webhook/**")
                                                .hasAnyRole("OWNER", "FAMILY_MEMBER")
                                                // Thêm/sửa/xóa sản phẩm và danh mục: chỉ Owner (cùng quyền với route
                                                // /products, /categories). Đọc (GET) vẫn mở cho POS, Facebook, kho...
                                                // Bảng điều khiển: Owner (toàn cửa hàng), Family Member (doanh số của mình)
                                                .requestMatchers("/api/dashboard/**")
                                                .hasAnyRole("OWNER", "FAMILY_MEMBER")
                                                // Xem danh sách/chi tiết sản phẩm quản trị (gồm sản phẩm ẩn, tồn thật):
                                                // Owner, Family Member (POS, Facebook, khuyến mãi, tra cứu kho). Khách dùng /api/shop/**
                                                .requestMatchers(HttpMethod.GET, "/api/products", "/api/products/**")
                                                .hasAnyRole("OWNER", "FAMILY_MEMBER")
                                                // Tạo danh mục: cả Family Member (hộp thoại tạo nhanh khi lập phiếu kho)
                                                .requestMatchers(HttpMethod.POST, "/api/categories")
                                                .hasAnyRole("OWNER", "FAMILY_MEMBER")
                                                .requestMatchers(HttpMethod.POST, "/api/products", "/api/products/**",
                                                                "/api/categories/**")
                                                .hasRole("OWNER")
                                                .requestMatchers(HttpMethod.PUT, "/api/products/**", "/api/categories/**")
                                                .hasRole("OWNER")
                                                .requestMatchers(HttpMethod.PATCH, "/api/products/**", "/api/categories/**")
                                                .hasRole("OWNER")
                                                .requestMatchers(HttpMethod.DELETE, "/api/products/**", "/api/categories/**")
                                                .hasRole("OWNER")
                                                // (Khuyến mãi, sổ địa chỉ khách, bán tại quầy: đã chặn theo vai trò ở nhóm luật phía trên)
                                                // Mọi API còn lại: chỉ cần đã đăng nhập (vai trò nào cũng được)
                                                .anyRequest()
                                                .authenticated());
                // Tắt cơ chế mặc định của Spring: frontend React tự làm trang đăng nhập (POST /api/auth/login)
                // và đăng xuất (POST /api/auth/logout); không dùng Basic auth; không nhớ request cũ để chuyển lại.
                http.requestCache(c -> c.disable())
                                .formLogin(c -> c.disable())
                                .httpBasic(c -> c.disable())
                                .logout(c -> c.disable());
                // Câu trả lời khi bị chặn, dạng JSON { code, message } giống ApiErrors để frontend (http.js) đọc được:
                //   - authenticationEntryPoint: chưa đăng nhập / phiên hết hạn → 401 UNAUTHENTICATED
                //     (http.js phát 'thors:unauthorized' → AuthProvider xóa tài khoản → về /login)
                //   - accessDeniedHandler: sai vai trò hoặc thiếu/sai CSRF token → 403 FORBIDDEN
                http.exceptionHandling(
                                c -> c.authenticationEntryPoint(
                                                (req, res, e) -> {
                                                        res.setStatus(401);
                                                        res.setContentType("application/json;charset=UTF-8");
                                                        res.getWriter()
                                                                        .write(
                                                                                        "{\"code\":\"UNAUTHENTICATED\",\"message\":\"Vui lòng đăng nhập.\"}");
                                                })
                                                .accessDeniedHandler(
                                                                (req, res, e) -> {
                                                                        res.setStatus(403);
                                                                        res.setContentType(
                                                                                        "application/json;charset=UTF-8");
                                                                        res.getWriter()
                                                                                        .write(
                                                                                                        "{\"code\":\"FORBIDDEN\",\"message\":\"Yêu cầu không hợp lệ hoặc"
                                                                                                                        + " không có quyền truy cập.\"}");
                                                                }));
                // Gắn AccountStateFilter NGAY SAU bước Spring đọc phiên từ cookie (SecurityContextHolderFilter):
                // lúc đó đã biết ai đang gọi, đối chiếu với DB trước khi xét luật đường dẫn.
                http.addFilterAfter(
                                new AccountStateFilter(users, passwordChanges),
                                org.springframework.security.web.context.SecurityContextHolderFilter.class);
                // Đăng nhập Google/Facebook (chỉ khi bật trong cấu hình). Đường bắt đầu: /oauth2/authorization/{google|facebook}.
                //   - successHandler: tách theo nhà cung cấp → FacebookLoginHandler hoặc GoogleLoginHandler
                //     (tìm/tạo tài khoản, tạo phiên, chuyển về /auth/google/callback của frontend).
                //   - failureHandler: ghi log nguyên nhân thật, xóa dữ liệu liên kết tạm trong phiên,
                //     chuyển về /login?error=google_failed hoặc facebook_failed.
                if (settings.google().enabled() || (settings.facebook() != null && settings.facebook().enabled()))
                        http.oauth2Login(
                                        c -> c.authorizationEndpoint(a -> a.authorizationRequestResolver(
                                                        redirectByHost(oauthClients.getObject(), publicUrls)))
                                                        .successHandler((req, res, auth) -> {
                                                                           if (auth instanceof OAuth2AuthenticationToken token && "facebook"
                                                                .equals(token.getAuthorizedClientRegistrationId()))
                                                        facebookHandler.onAuthenticationSuccess(req, res, auth);
                                                else
                                                        handler.onAuthenticationSuccess(req, res, auth);
                                        })
                                                        .failureHandler(
                                                                        (req, res, e) -> {
                                                                                // Log the real cause (e.g. invalid_token_response, redirect_uri mismatch);
                                                                                // the user only sees a generic "failed" message.
                                                                                org.slf4j.LoggerFactory.getLogger(SecurityConfig.class)
                                                                                                .warn("OAuth2 login failed at {}: {}", req.getRequestURI(),
                                                                                                                e.getMessage(), e);
                                                                                var session = req.getSession(false);
                                                                                if (session != null) {
                                                                                        session.removeAttribute(
                                                                                                        "GOOGLE_LINK_USER");
                                                                                        session.removeAttribute(
                                                                                                        "GOOGLE_LINK_AT");
                                                                                        session.removeAttribute(
                                                                                                        "FACEBOOK_LINK_USER");
                                                                                        session.removeAttribute(
                                                                                                        "FACEBOOK_LINK_AT");
                                                                                        session.removeAttribute(
                                                                                                        "FACEBOOK_PENDING");
                                                                                        session.removeAttribute(
                                                                                                        "FACEBOOK_CHALLENGE");
                                                                                }
                                                                                res.sendRedirect(publicUrls.baseFor(req, settings.frontendUrl())
                                                                                                + "/login?error="
                                                                                                + (req.getRequestURI()
                                                                                                                .endsWith("/facebook")
                                                                                                                                ? "facebook_failed"
                                                                                                                                : "google_failed"));
                                                                        }));
                return http.build();
        }
}
