package com.thors.module.fitting;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.thors.common.ApiException;
import com.thors.module.fitting.entity.SizeChartRow;
import com.thors.module.fitting.repository.SizeChartRepository;
import com.thors.module.fitting.repository.SizeChartRepository.CategoryInfo;
import com.thors.module.fitting.service.SizeChartService;
import java.math.BigDecimal;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.mockito.ArgumentCaptor;

/** Bảng size của sản phẩm: kiểm tra dữ liệu, sản phẩm không tồn tại, size giày, sao chép, áp dụng cả danh mục. */
class SizeChartServiceUnitTest {

    private SizeChartRepository charts;
    private SizeChartService service;

    @BeforeEach
    void setUp() {
        charts = mock(SizeChartRepository.class);
        service = new SizeChartService(charts);
    }

    private static BigDecimal d(double v) {
        return BigDecimal.valueOf(v);
    }

    private static SizeChartRow shirt(String size, double c1, double c2) {
        return new SizeChartRow(size, null, null, null, null, d(c1), d(c2), null, null, null, null, null, null, 0);
    }

    private static void assertApi(int status, String code, String message, Executable call) {
        ApiException e = assertThrows(ApiException.class, call);
        assertEquals(status, e.status);
        assertEquals(code, e.code);
        assertEquals(message, e.getMessage());
    }

    @Test
    @DisplayName("UTC-FIT-026: Size not in the product (SIZE_CHART_INVALID)")
    void validate_sizeNotInProduct_throwsSizeChartInvalid() {
        assertApi(400, "SIZE_CHART_INVALID", "Size \"XL\" không có trong sản phẩm này.",
                () -> SizeChartService.validate(List.of(shirt("XL", 98, 104)), Set.of("S", "M")));
    }

    @Test
    @DisplayName("UTC-FIT-027: Unknown product (PRODUCT_NOT_FOUND)")
    void get_productMissing_throws404() {
        when(charts.productExists(10)).thenReturn(false);
        assertApi(404, "PRODUCT_NOT_FOUND", "Không tìm thấy sản phẩm.", () -> service.get(10));
        verify(charts, never()).findByProduct(anyInt());
    }

    @Test
    @DisplayName("UTC-FIT-028: Foot length column missing (SIZE_CHART_UNAVAILABLE)")
    void save_footRowsWithoutFootColumn_throws503() {
        when(charts.productExists(10)).thenReturn(true);
        when(charts.sizesOf(10)).thenReturn(List.of("38"));
        when(charts.supportsFoot()).thenReturn(false);
        var shoe = new SizeChartRow("38", null, null, null, null, null, null, null, null, null, null, d(23.5), d(24.2), 0);
        assertApi(503, "SIZE_CHART_UNAVAILABLE",
                "Chưa lưu được size giày (chưa chạy migration thêm cột chiều dài bàn chân).",
                () -> service.save(10, List.of(shoe)));
        verify(charts, never()).replace(anyInt(), any());
    }

    @Test
    @DisplayName("UTC-FIT-029: Copy from the same product (SIZE_CHART_INVALID)")
    void copyFrom_sameProduct_throwsSizeChartInvalid() {
        assertApi(400, "SIZE_CHART_INVALID", "Hãy chọn một sản phẩm khác để sao chép.", () -> service.copyFrom(10, 10));
        verify(charts, never()).replace(anyInt(), any());
    }

    @Test
    @DisplayName("UTC-FIT-030: Source has no matching size (SIZE_CHART_INVALID)")
    void copyFrom_noMatchingSize_throwsSizeChartInvalid() {
        when(charts.productExists(anyInt())).thenReturn(true);
        when(charts.sizesOf(10)).thenReturn(List.of("S", "M"));
        when(charts.findByProduct(11)).thenReturn(List.of(shirt("L", 92, 98), shirt("XL", 98, 104)));
        assertApi(400, "SIZE_CHART_INVALID",
                "Sản phẩm nguồn không có bảng size, hoặc không có size nào trùng với sản phẩm này.",
                () -> service.copyFrom(10, 11));
        verify(charts, never()).replace(anyInt(), any());
    }

    @Test
    @SuppressWarnings("unchecked")
    @DisplayName("UTC-FIT-031: Apply to category updates only products with matching sizes")
    void applyToCategory_updatesOnlyProductsWithMatchingSizes() {
        when(charts.productExists(10)).thenReturn(true);
        when(charts.findByProduct(10)).thenReturn(List.of(shirt("S", 80, 86), shirt("M", 86, 92), shirt("L", 92, 98)));
        when(charts.categoryInfo(10)).thenReturn(new CategoryInfo(3, List.of("Áo Phông Nữ", "Áo"), "WOMEN"));
        when(charts.otherProductsInCategory(3, 10)).thenReturn(List.of(12, 13));
        when(charts.sizesOf(12)).thenReturn(List.of("M", "L"));
        when(charts.sizesOf(13)).thenReturn(List.of("XXL"));

        assertEquals(1, service.applyToCategory(10));

        ArgumentCaptor<List<SizeChartRow>> rows = ArgumentCaptor.forClass(List.class);
        verify(charts).replace(eq(12), rows.capture());
        assertEquals(List.of("M", "L"), rows.getValue().stream().map(SizeChartRow::sizeLabel).toList());
        verify(charts, never()).replace(eq(13), any());
    }
}
