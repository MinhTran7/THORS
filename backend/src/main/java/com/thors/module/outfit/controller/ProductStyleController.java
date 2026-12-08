package com.thors.module.outfit.controller;

import com.thors.module.outfit.dto.OutfitDtos.ProductStyle;
import com.thors.module.outfit.dto.OutfitDtos.ProductStyleRequest;
import com.thors.module.outfit.service.OutfitStyleService;
import org.springframework.web.bind.annotation.*;

/**
 * Quản trị: thẻ dịp mặc / phong cách của sản phẩm.
 * Quyền theo SecurityConfig có sẵn: GET /api/products/** Owner + Family Member, PUT chỉ Owner.
 */
@RestController
@RequestMapping("/api/products/{productId}/style")
public class ProductStyleController {
    private final OutfitStyleService service;

    public ProductStyleController(OutfitStyleService service) {
        this.service = service;
    }

    @GetMapping
    public ProductStyle get(@PathVariable int productId) {
        return service.productStyle(productId);
    }

    @PutMapping
    public ProductStyle save(@PathVariable int productId, @RequestBody ProductStyleRequest request) {
        return service.saveProductStyle(productId, request);
    }
}
