package com.thors.module.product;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.thors.common.ApiException;
import com.thors.module.product.service.ProductCodes;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

/** Mã sản phẩm (SKU) và mã biến thể tự tạo. */
class ProductCodesTest {

    @Test
    @DisplayName("UTC-PRD-001: Variant key ignores case, accents and spaces")
    void foldTreatsAccentsLikeDatabase() {
        assertEquals(ProductCodes.variantKey("M", "Đen"), ProductCodes.variantKey("m", "den"));
        assertEquals(ProductCodes.variantKey("XL", "Xanh lá"), ProductCodes.variantKey("xl", " XANH LA "));
    }

    @Test
    @DisplayName("UTC-PRD-002: SKU is trimmed and upper-cased, blank becomes null")
    void skuIsUppercasedAndValidated() {
        assertEquals("GN-0001", ProductCodes.normalizeSku(" gn-0001 "));
        assertNull(ProductCodes.normalizeSku("   "));
    }

    @Test
    @DisplayName("UTC-PRD-007: SKU with a space or trailing dash (INVALID_SKU)")
    void skuWithSpaceOrTrailingDashIsRejected() {
        ApiException space = assertThrows(ApiException.class, () -> ProductCodes.normalizeSku("GN 01"));
        assertEquals(400, space.status);
        assertEquals("INVALID_SKU", space.code);
        assertEquals("Mã sản phẩm (SKU) \"GN 01\" không hợp lệ: chỉ gồm chữ in hoa, số và dấu \"-\", dài 3–30 ký tự, "
                + "không bắt đầu/kết thúc bằng \"-\".", space.getMessage());

        ApiException dash = assertThrows(ApiException.class, () -> ProductCodes.normalizeSku("GN-"));
        assertEquals("INVALID_SKU", dash.code);
        assertEquals("Mã sản phẩm (SKU) \"GN-\" không hợp lệ: chỉ gồm chữ in hoa, số và dấu \"-\", dài 3–30 ký tự, "
                + "không bắt đầu/kết thúc bằng \"-\".", dash.getMessage());
    }

    @Test
    @DisplayName("UTC-PRD-004: Missing variant codes become TH + variant id (suffix -1 when taken)")
    void fillsMissingVariantCodesWithThVariantIdLikeWarehouse() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.queryForList(anyString(), eq(Integer.class), eq(29))).thenReturn(List.of(58, 59));
        // TH000059 đã bị biến thể khác dùng -> TH000059-1
        when(jdbc.queryForObject(anyString(), eq(Integer.class), eq("TH000058"))).thenReturn(0);
        when(jdbc.queryForObject(anyString(), eq(Integer.class), eq("TH000059"))).thenReturn(1);
        when(jdbc.queryForObject(anyString(), eq(Integer.class), eq("TH000059-1"))).thenReturn(0);
        when(jdbc.update(anyString(), anyString(), org.mockito.ArgumentMatchers.anyInt())).thenReturn(1);

        assertEquals(2, new ProductCodes(jdbc).fillMissingVariantCodes(29));
        org.mockito.Mockito.verify(jdbc).update(anyString(), eq("TH000058"), eq(58));
        org.mockito.Mockito.verify(jdbc).update(anyString(), eq("TH000059-1"), eq(59));
    }

    @Test
    @DisplayName("UTC-PRD-005: Suggest the next TH SKU, skipping other formats")
    void suggestsNextThSku() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.queryForList(anyString(), eq(String.class), eq("TH%")))
                .thenReturn(List.of("TH000001", "TH000029", "THAO-01", "TH12"));

        assertEquals("TH000030", new ProductCodes(jdbc).suggestSku(6));
    }

    @Test
    @DisplayName("UTC-PRD-006: First suggested SKU is TH000001")
    void firstThSkuWhenNoneUsed() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);

        assertEquals("TH000001", new ProductCodes(jdbc).suggestSku(null));
    }
}
