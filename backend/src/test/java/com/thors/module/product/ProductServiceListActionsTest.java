package com.thors.module.product;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.thors.common.ApiException;
import com.thors.module.product.entity.Product;
import com.thors.module.product.repository.ProductImageRepository;
import com.thors.module.product.repository.ProductRepository;
import com.thors.module.product.service.ProductImageService;
import com.thors.module.product.service.ProductService;
import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.jdbc.core.JdbcTemplate;

/** Thao tác trên danh sách sản phẩm: bật/tắt bán online, ẩn/hiện, xóa an toàn. */
@ExtendWith(MockitoExtension.class)
class ProductServiceListActionsTest {

    private static final int PRODUCT_ID = 5;

    @Mock
    private ProductRepository productRepository;

    @Mock
    private JdbcTemplate jdbcTemplate;

    @Mock
    private ProductImageService productImageService;

    @Mock
    private ProductImageRepository productImageRepository;

    private ProductService productService;
    private Product product;

    @BeforeEach
    void setUp() {
        productService = new ProductService(productRepository, jdbcTemplate, productImageService, productImageRepository);
        product = new Product();
        product.setProductId(PRODUCT_ID);
        product.setStatus("ACTIVE");
        product.setVariantCount(2);
        product.setOnlineVariantCount(2);
        when(productRepository.findById(PRODUCT_ID)).thenReturn(product);
    }

    // ---------- Bán online ----------

    @Test
    @DisplayName("UTC-PRD-036: Turn on online sales")
    void enablingOnlineTurnsOnActivePricedVariants() {
        when(productRepository.countSellableVariants(PRODUCT_ID)).thenReturn(2);

        Map<String, Object> result = productService.setProductOnline(PRODUCT_ID, true);

        verify(productRepository).updateProductOnline(PRODUCT_ID, true);
        assertEquals(2, result.get("onlineVariantCount"));
    }

    @Test
    @DisplayName("UTC-PRD-037: Hidden product cannot go online (PRODUCT_INACTIVE)")
    void cannotEnableOnlineForHiddenProduct() {
        product.setStatus("INACTIVE");

        ApiException e = assertThrows(ApiException.class, () -> productService.setProductOnline(PRODUCT_ID, true));

        assertEquals(400, e.status);
        assertEquals("PRODUCT_INACTIVE", e.code);
        assertEquals("Sản phẩm đang ẩn. Hãy kích hoạt sản phẩm trước khi bật bán online.", e.getMessage());
        verify(productRepository, never()).updateProductOnline(anyInt(), anyBoolean());
    }

    @Test
    @DisplayName("UTC-PRD-038: No sellable variant (NO_SELLABLE_VARIANT)")
    void cannotEnableOnlineWithoutSellableVariant() {
        when(productRepository.countSellableVariants(PRODUCT_ID)).thenReturn(0);

        ApiException e = assertThrows(ApiException.class, () -> productService.setProductOnline(PRODUCT_ID, true));

        assertEquals(400, e.status);
        assertEquals("NO_SELLABLE_VARIANT", e.code);
        assertEquals("Sản phẩm chưa có biến thể đang hoạt động và có giá bán (lớn hơn 0đ) để bật bán online.", e.getMessage());
    }

    @Test
    @DisplayName("UTC-PRD-039: Turning off online sales is always allowed")
    void disablingOnlineIsAlwaysAllowed() {
        product.setStatus("INACTIVE");

        productService.setProductOnline(PRODUCT_ID, false);

        verify(productRepository).updateProductOnline(PRODUCT_ID, false);
    }

    @Test
    @DisplayName("UTC-PRD-040: Inactive variant cannot go online (VARIANT_INACTIVE)")
    void variantOnlineRequiresActiveVariantWithPrice() {
        Map<String, Object> inactive = new LinkedHashMap<>();
        inactive.put("detailId", 11);
        inactive.put("status", "INACTIVE");
        inactive.put("price", BigDecimal.TEN);
        when(productRepository.findVariantsByProductId(PRODUCT_ID)).thenReturn(List.of(inactive));

        ApiException e = assertThrows(ApiException.class, () -> productService.setVariantOnline(PRODUCT_ID, 11, true));

        assertEquals(400, e.status);
        assertEquals("VARIANT_INACTIVE", e.code);
        assertEquals("Biến thể #11 đang ngưng, không bật bán online được.", e.getMessage());
        verify(productRepository, never()).updateVariantOnline(anyInt(), anyInt(), anyBoolean());
    }

    @Test
    @DisplayName("UTC-PRD-042: Unknown variant (VARIANT_NOT_FOUND)")
    void unknownVariantIsNotFound() {
        when(productRepository.findVariantsByProductId(PRODUCT_ID)).thenReturn(List.of());

        ApiException e = assertThrows(ApiException.class, () -> productService.setVariantOnline(PRODUCT_ID, 99, false));

        assertEquals(404, e.status);
        assertEquals("VARIANT_NOT_FOUND", e.code);
        assertEquals("Không tìm thấy biến thể #99 của sản phẩm.", e.getMessage());
    }

    // ---------- Ẩn / hiện ----------

    @Test
    @DisplayName("UTC-PRD-034: Setting the same status does nothing")
    void settingTheSameStatusIsANoOp() {
        productService.changeProductStatus(PRODUCT_ID, "ACTIVE");

        verify(productRepository, never()).updateProductStatus(anyInt(), anyString());
    }

    @Test
    @DisplayName("UTC-PRD-035: Invalid status (PRODUCT_STATUS)")
    void invalidStatusIsRejectedInVietnamese() {
        // Trạng thái sai bị chặn trước khi đọc sản phẩm
        org.mockito.Mockito.reset(productRepository);

        ApiException e = assertThrows(ApiException.class, () -> productService.changeProductStatus(PRODUCT_ID, "DELETED"));

        assertEquals(400, e.status);
        assertEquals("PRODUCT_STATUS", e.code);
        assertEquals("Trạng thái sản phẩm chỉ được là Hoạt động hoặc Đã ẩn.", e.getMessage());
    }

    // ---------- Xóa ----------

    @Test
    @DisplayName("UTC-PRD-043: Product in use cannot be deleted (PRODUCT_IN_USE)")
    void productInUseCannotBeDeletedAndKeepsImages() throws Exception {
        when(productRepository.findDeleteBlockers(PRODUCT_ID)).thenReturn(List.of("đơn hàng", "phiếu kiểm kê"));

        ApiException e = assertThrows(ApiException.class, () -> productService.deleteProduct(PRODUCT_ID));

        assertEquals(409, e.status);
        assertEquals("PRODUCT_IN_USE", e.code);
        assertEquals("Sản phẩm đã có đơn hàng, phiếu kiểm kê nên không thể xóa vĩnh viễn. "
                + "Hãy chuyển sang Ẩn để ngừng bán và giữ lịch sử.", e.getMessage());
        verify(productRepository, never()).deleteProductCascaded(anyInt());
        verify(productImageService, never()).deleteImage(anyString());
    }

    @Test
    @DisplayName("UTC-PRD-044: Images are removed only after the database delete")
    void imagesAreRemovedOnlyAfterDatabaseDelete() throws Exception {
        when(productRepository.findDeleteBlockers(PRODUCT_ID)).thenReturn(List.of());
        when(productRepository.findCloudinaryPublicIds(PRODUCT_ID)).thenReturn(List.of("thors/products/a"));

        productService.deleteProduct(PRODUCT_ID);

        InOrder order = inOrder(productRepository, productImageService);
        order.verify(productRepository).deleteProductCascaded(PRODUCT_ID);
        order.verify(productImageService).deleteImage("thors/products/a");
    }
}
