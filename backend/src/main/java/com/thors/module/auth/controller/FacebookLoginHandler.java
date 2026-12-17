package com.thors.module.auth.controller;

import com.thors.config.PublicUrls;
import com.thors.config.Settings;
import com.thors.module.auth.service.*;
import com.thors.security.*;
import jakarta.servlet.http.*;
import java.io.IOException;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.core.user.OAuth2User;
import org.springframework.security.web.authentication.AuthenticationSuccessHandler;
import org.springframework.stereotype.Component;

@Component
public class FacebookLoginHandler implements AuthenticationSuccessHandler {
    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(FacebookLoginHandler.class);
    private final FacebookAccountService facebook;
    private final SessionAccess sessions;
    private final Settings settings;
    private final PublicUrls publicUrls;
    public FacebookLoginHandler(FacebookAccountService facebook, SessionAccess sessions, Settings settings,
            PublicUrls publicUrls) {
        this.facebook = facebook; this.sessions = sessions; this.settings = settings; this.publicUrls = publicUrls;
    }
    @Override
    public void onAuthenticationSuccess(HttpServletRequest req, HttpServletResponse res, Authentication auth)
            throws IOException {
        var old = req.getSession();
        var actor = (SessionUser) old.getAttribute("FACEBOOK_LINK_USER");
        var at = (Long) old.getAttribute("FACEBOOK_LINK_AT");
        try {
            if (actor != null && (at == null || System.currentTimeMillis() - at > 600000))
                throw new IllegalArgumentException("Expired link intent");
            var profile = (OAuth2User) auth.getPrincipal();
            var pending = new FacebookAccountService.Pending(profile.getName(), profile.getAttribute("name"),
                    profile.getAttribute("email"), actor, System.currentTimeMillis() + 20 * 60000);
            var account = facebook.login(pending);
            // OAuth success alone must NEVER grant access to THORS before email verification.
            sessions.clear(req, res);
            if (account != null) {
                sessions.login(account, req, res);
                res.sendRedirect(publicUrls.baseFor(req, settings.frontendUrl()) + "/auth/facebook/callback");
            } else {
                req.getSession(true).setAttribute("FACEBOOK_PENDING", pending);
                res.sendRedirect(publicUrls.baseFor(req, settings.frontendUrl()) + "/auth/facebook/complete");
            }
        } catch (Exception e) {
            sessions.clear(req, res);
            String code = e instanceof com.thors.common.ApiException x ? x.code : "FACEBOOK_FAILED";
            if (e instanceof com.thors.common.ApiException) log.info("Facebook login refused: {}", code);
            else log.warn("Facebook login failed after OAuth success", e);
            res.sendRedirect(publicUrls.baseFor(req, settings.frontendUrl()) + "/login?error=" + code.toLowerCase(java.util.Locale.ROOT));
        }
    }
}
