package com.thors.module.outfit.controller;

import com.thors.module.outfit.dto.OutfitDtos.StyleProfile;
import com.thors.module.outfit.service.OutfitStyleService;
import com.thors.security.SessionAccess;
import org.springframework.web.bind.annotation.*;

/**
 * Khách: hồ sơ phong cách (năm sinh, nghề nghiệp, phong cách thích, màu tránh).
 * Quyền theo SecurityConfig có sẵn: /api/body-profile/** cần đăng nhập.
 */
@RestController
@RequestMapping("/api/body-profile/me/style")
public class StyleProfileController {
    private final OutfitStyleService service;
    private final SessionAccess sessions;

    public StyleProfileController(OutfitStyleService service, SessionAccess sessions) {
        this.service = service;
        this.sessions = sessions;
    }

    @GetMapping
    public StyleProfile get() {
        return service.styleProfile(sessions.current());
    }

    @PutMapping
    public StyleProfile save(@RequestBody StyleProfile profile) {
        return service.saveStyleProfile(sessions.current(), profile);
    }
}
