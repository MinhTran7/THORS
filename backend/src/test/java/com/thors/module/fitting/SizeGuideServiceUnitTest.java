package com.thors.module.fitting;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.thors.common.ApiException;
import com.thors.module.account.entity.Account;
import com.thors.module.fitting.dto.BodyProfileRequest;
import com.thors.module.fitting.dto.SizeGuide;
import com.thors.module.fitting.entity.BodyProfile;
import com.thors.module.fitting.entity.SizeChartRow;
import com.thors.module.fitting.repository.BodyProfileRepository;
import com.thors.module.fitting.repository.SizeChartRepository;
import com.thors.module.fitting.repository.SizeChartRepository.CategoryInfo;
import com.thors.module.fitting.service.SizeGuideService;
import com.thors.module.shop.repository.ShopRepository;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Gợi ý size trên trang sản phẩm: sản phẩm không có, bảng size chuẩn, số đo đã lưu, hàng không cần size. */
class SizeGuideServiceUnitTest {

    private SizeChartRepository charts;
    private BodyProfileRepository profiles;
    private ShopRepository shop;
    private SizeGuideService service;

    @BeforeEach
    void setUp() {
        charts = mock(SizeChartRepository.class);
        profiles = mock(BodyProfileRepository.class);
        shop = mock(ShopRepository.class);
        service = new SizeGuideService(charts, profiles, shop);
    }

    private static Account account(int id, String role) {
        return new Account(id, role, "User " + id, "hash", "u" + id + "@mail.com", null, null, null,
                "ACTIVE", LocalDateTime.now(), LocalDateTime.now(), null, 0, null);
    }

    private static BigDecimal d(double v) {
        return BigDecimal.valueOf(v);
    }

    private static Map<String, Object> variant(String size, int stock) {
        return Map.of("size", size, "stock", stock);
    }

    private static SizeChartRow shirt(String size, double c1, double c2, double w1, double w2, double h1, double h2) {
        return new SizeChartRow(size, d(h1), d(h2), null, null, d(c1), d(c2), d(w1), d(w2), null, null, null, null, 0);
    }

    private void productInShop(int productId, List<String> categoryNames, String target) {
        when(shop.findProduct(productId)).thenReturn(Map.of("id", productId));
        when(shop.findVariants(productId)).thenReturn(List.of(variant("S", 3), variant("M", 2), variant("L", 4)));
        when(charts.categoryInfo(productId)).thenReturn(new CategoryInfo(1, categoryNames, target));
    }

    @Test
    @DisplayName("UTC-FIT-032: Guide for an unknown product (PRODUCT_NOT_FOUND)")
    void guide_productMissing_throws404() {
        when(shop.findProduct(999)).thenReturn(null);
        ApiException e = assertThrows(ApiException.class, () -> service.guide(999, null, null));
        assertEquals(404, e.status);
        assertEquals("PRODUCT_NOT_FOUND", e.code);
        assertEquals("Không tìm thấy sản phẩm.", e.getMessage());
    }

    @Test
    @DisplayName("UTC-FIT-033: Guest custom body uses the standard chart")
    void guide_guestCustomBodyNoChart_usesStandardChart() {
        productInShop(10, List.of("Áo Phông Nữ", "Áo"), "WOMEN");
        when(charts.findByProduct(10)).thenReturn(List.of());
        // giới tính bỏ trống -> vẫn hợp lệ (mặc định FEMALE)
        var custom = new BodyProfileRequest(null, d(157), d(49), d(86), d(68), null, null, null);

        SizeGuide g = service.guide(10, null, custom);

        assertTrue(g.standard());
        assertEquals("TOP", g.kind());
        assertFalse(g.hasSavedProfile());
        assertEquals(List.of("S", "M", "L"), g.chart().stream().map(SizeChartRow::sizeLabel).toList());
        assertEquals("M", g.recommendation().recommendedSize());
        assertEquals("HIGH", g.recommendation().confidence());
        assertTrue(g.recommendation().inStock());
        assertFalse(g.recommendation().usedSavedProfile());
    }

    @Test
    @DisplayName("UTC-FIT-034: Customer with saved measurements gets M")
    void guide_customerWithProfile_recommendsM() {
        productInShop(10, List.of("Áo Phông Nữ", "Áo"), "WOMEN");
        when(charts.findByProduct(10)).thenReturn(List.of(
                shirt("S", 80, 86, 64, 70, 150, 158),
                shirt("M", 86, 92, 70, 76, 155, 163),
                shirt("L", 92, 98, 76, 82, 160, 168)));
        when(profiles.findByUserId(7)).thenReturn(Optional.of(new BodyProfile(7, "FEMALE", d(160), d(52), d(88), d(72),
                null, null, "REGULAR", LocalDateTime.now())));

        SizeGuide g = service.guide(10, account(7, "CUSTOMER"), null);

        assertFalse(g.standard());
        assertTrue(g.hasSavedProfile());
        assertEquals("M", g.recommendation().recommendedSize());
        assertEquals("HIGH", g.recommendation().confidence());
        assertTrue(g.recommendation().usedSavedProfile());
    }

    @Test
    @DisplayName("UTC-FIT-035: Product without sizes has no chart")
    void guide_productWithoutSizes_noChartNoRecommendation() {
        when(shop.findProduct(20)).thenReturn(Map.of("id", 20));
        when(shop.findVariants(20)).thenReturn(List.of(variant("Free", 5)));
        when(charts.categoryInfo(20)).thenReturn(new CategoryInfo(2, List.of("Balo Nữ", "Balo"), "WOMEN"));
        when(charts.findByProduct(20)).thenReturn(List.of());

        SizeGuide g = service.guide(20, null, null);

        assertTrue(g.chart().isEmpty());
        assertNull(g.recommendation());
        assertFalse(g.standard());
        assertFalse(g.hasSavedProfile());
        assertEquals("NONE", g.kind());
    }

    @Test
    @DisplayName("UTC-FIT-036: Invalid custom body (BODY_PROFILE_INVALID)")
    void guide_invalidCustomBody_throws400() {
        when(shop.findProduct(10)).thenReturn(Map.of("id", 10));
        var custom = new BodyProfileRequest("FEMALE", d(300), d(50), null, null, null, null, null);
        ApiException e = assertThrows(ApiException.class, () -> service.guide(10, null, custom));
        assertEquals(400, e.status);
        assertEquals("BODY_PROFILE_INVALID", e.code);
        assertEquals("Chiều cao phải từ 120 đến 220 cm.", e.getMessage());
    }
}
