package com.thors.module.outfit.controller;

import com.thors.common.ApiException;
import com.thors.module.account.entity.Account;
import com.thors.module.outfit.dto.OutfitDtos.Alternative;
import com.thors.module.outfit.dto.OutfitDtos.AlternativesRequest;
import com.thors.module.outfit.dto.OutfitDtos.OutfitOptions;
import com.thors.module.outfit.dto.OutfitDtos.OutfitRequest;
import com.thors.module.outfit.dto.OutfitDtos.OutfitResponse;
import com.thors.module.outfit.service.OutfitService;
import com.thors.module.outfit.service.OutfitTags;
import com.thors.security.SessionAccess;
import java.util.List;
import org.springframework.web.bind.annotation.*;

/**
 * API phối đồ. Quyền theo SecurityConfig có sẵn:
 * /api/shop/** công khai; GET /api/products/** Owner + Family Member, PUT chỉ Owner; /api/body-profile/** cần đăng nhập.
 *
 * Cửa hàng: phối đồ (khách vãng lai cũng dùng được; đã đăng nhập thì dùng số đo + phong cách đã lưu).
 */
@RestController
@RequestMapping("/api/shop/outfits")
public class ShopOutfitController {
    private final OutfitService service;
    private final SessionAccess sessions;

    public ShopOutfitController(OutfitService service, SessionAccess sessions) {
        this.service = service;
        this.sessions = sessions;
    }

    @GetMapping("/options")
    public OutfitOptions options() {
        return new OutfitOptions(OutfitTags.OCCASIONS, OutfitTags.STYLES);
    }

    @PostMapping("/suggest")
    public OutfitResponse suggest(@RequestBody OutfitRequest request) {
        Account actor;
        try {
            actor = sessions.current();
        } catch (ApiException e) {
            actor = null;
        }
        return service.suggest(request, actor);
    }

    /** "Đổi món": danh sách món thay thế cho một vai trò để khách tự chọn. */
    @PostMapping("/alternatives")
    public List<Alternative> alternatives(@RequestBody AlternativesRequest request) {
        Account actor;
        try {
            actor = sessions.current();
        } catch (ApiException e) {
            actor = null;
        }
        return service.alternatives(request.outfit(), request.role(), request.currentProductId(), actor);
    }
}
