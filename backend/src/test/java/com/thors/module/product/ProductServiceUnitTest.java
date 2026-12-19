package com.thors.module.product;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.thors.common.ApiException;
import com.thors.module.product.dto.BatchCreateProductRequest;
import com.thors.module.product.dto.CreateProductRequest;
import com.thors.module.product.dto.UpdateProductRequest;
import com.thors.module.product.entity.Product;
import com.thors.module.product.repository.ProductImageRepository;
import com.thors.module.product.repository.ProductRepository;
import com.thors.module.product.service.ProductCodes;
import com.thors.module.product.service.ProductImageService;
import com.thors.module.product.service.ProductService;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.multipart.MultipartFile;

/**
 * Các nhánh còn lại của ProductService / ProductCodes (bổ sung cho các test sản phẩm sẵn có):
 * SKU sai, tạo sản phẩm, giới hạn ảnh, dọn ảnh Cloudinary khi rollback, nhập Excel, sửa/bán online.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class ProductServiceUnitTest {

    @Mock
    private ProductRepository productRepository;

    @Mock
    private JdbcTemplate jdbcTemplate;

    @Mock
    private ProductImageService productImageService;

    @Mock
    private ProductImageRepository productImageRepository;

    private ProductService productService;

    @BeforeEach
    void setUp() {
        productService = new ProductService(productRepository, jdbcTemplate, productImageService, productImageRepository);
        // Danh mục 2 đang hoạt động và là danh mục lá
        when(jdbcTemplate.queryForObject(anyString(), eq(Integer.class), eq(2))).thenReturn(1);
        when(jdbcTemplate.queryForObject(contains("parent_id"), eq(Integer.class), eq(2))).thenReturn(0);
    }

    private static CreateProductRequest.VariantRequest variant(String size, String color, long price) {
        CreateProductRequest.VariantRequest v = new CreateProductRequest.VariantRequest();
        v.setSize(size);
        v.setColor(color);
        v.setPrice(BigDecimal.valueOf(price));
        return v;
    }

    private static CreateProductRequest create(String name, int categoryId, CreateProductRequest.VariantRequest... variants) {
        CreateProductRequest r = new CreateProductRequest();
        r.setCategoryId(categoryId);
        r.setProductName(name);
        r.setVariants(new ArrayList<>(List.of(variants)));
        return r;
    }

    private static List<MultipartFile> files(int count) {
        List<MultipartFile> list = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            list.add(mock(MultipartFile.class));
        }
        return list;
    }

    private Product givenProduct(int id, String status) {
        Product p = new Product();
        p.setProductId(id);
        p.setStatus(status);
        when(productRepository.findById(id)).thenReturn(p);
        return p;
    }

    private static void assertApi(ApiException e, int status, String code, String message) {
        assertEquals(status, e.status);
        assertEquals(code, e.code);
        assertEquals(message, e.getMessage());
    }

    // ------------------------------------------------------------------ ProductCodes.normalizeSku

    @Test
    @DisplayName("UTC-PRD-003: SKU of 2 characters (INVALID_SKU)")
    void normalizeSku_twoCharacters_throwsInvalidSku() {
        ApiException e = assertThrows(ApiException.class, () -> ProductCodes.normalizeSku("AB"));

        assertApi(e, 400, "INVALID_SKU",
                "Mã sản phẩm (SKU) \"AB\" không hợp lệ: chỉ gồm chữ in hoa, số và dấu \"-\", dài 3–30 ký tự, "
                        + "không bắt đầu/kết thúc bằng \"-\".");
    }

    // ------------------------------------------------------------------ createCatalogProduct

    @Test
    @DisplayName("UTC-PRD-009: Valid product is saved with its variants")
    void createCatalogProduct_validRequest_savesProductAndVariants() {
        when(productRepository.findAllNames()).thenReturn(List.of());
        when(productRepository.insertProduct(any())).thenReturn(30);

        int id = productService.createCatalogProduct(create("  Áo Polo Mới ", 2,
                variant("M", "Đen", 250000), variant("L", "Đen", 250000)));

        assertEquals(30, id);
        verify(productRepository).insertProduct(any());
        verify(productRepository, times(2)).insertVariant(eq(30), any());
        verify(productRepository, never()).updateProductOnline(anyInt(), anyBoolean());
    }

    @Test
    @DisplayName("UTC-PRD-010: Parent category is rejected (CATEGORY_HAS_CHILDREN)")
    void createCatalogProduct_parentCategory_throwsCategoryHasChildren() {
        // Danh mục 1 "Giày" đang hoạt động nhưng có 2 danh mục con
        when(jdbcTemplate.queryForObject(anyString(), eq(Integer.class), eq(1))).thenReturn(1);
        when(jdbcTemplate.queryForObject(contains("parent_id"), eq(Integer.class), eq(1))).thenReturn(2);

        ApiException e = assertThrows(ApiException.class,
                () -> productService.createCatalogProduct(create("Giày chạy bộ", 1, variant("42", "Trắng", 900000))));

        assertApi(e, 400, "CATEGORY_HAS_CHILDREN",
                "Danh mục này đang có danh mục con. Hãy chọn một danh mục con (ví dụ Giày nam, Giày nữ).");
        verify(productRepository, never()).insertProduct(any());
    }

    // ------------------------------------------------------------------ createProductWithImages

    @Test
    @DisplayName("UTC-PRD-012: No image is rejected")
    void createProductWithImages_noImages_throwsIllegalArgument() throws Exception {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> productService.createProductWithImages(
                        create("Áo Polo Mới", 2, variant("M", "Đen", 250000)), List.of()));

        assertEquals("Vui lòng tải lên ít nhất một hình ảnh cho sản phẩm.", e.getMessage());
        verify(productImageService, never()).uploadImage(any());
        verify(productRepository, never()).insertProduct(any());
    }

    @Test
    @DisplayName("UTC-PRD-013: 11 images are rejected")
    void createProductWithImages_elevenImages_throwsIllegalArgument() throws Exception {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> productService.createProductWithImages(
                        create("Áo Polo Mới", 2, variant("M", "Đen", 250000)), files(11)));

        assertEquals("Mỗi sản phẩm tối đa 10 hình ảnh.", e.getMessage());
        verify(productImageService, never()).uploadImage(any());
        verify(productRepository, never()).insertProduct(any());
    }

    @Test
    @DisplayName("UTC-PRD-014: Uploaded images are deleted when the transaction rolls back")
    void createProductWithImages_dbInsertFails_deletesUploadedImagesOnRollback() throws Exception {
        List<MultipartFile> images = files(2);
        when(productImageService.uploadImage(images.get(0)))
                .thenReturn(Map.of("imageUrl", "https://res.cloudinary.com/a.jpg", "publicId", "thors/products/a"));
        when(productImageService.uploadImage(images.get(1)))
                .thenReturn(Map.of("imageUrl", "https://res.cloudinary.com/b.jpg", "publicId", "thors/products/b"));
        when(productRepository.insertProduct(any())).thenThrow(new RuntimeException("DB down"));

        TransactionSynchronizationManager.initSynchronization();
        try {
            RuntimeException e = assertThrows(RuntimeException.class,
                    () -> productService.createProductWithImages(
                            create("Áo Polo Mới", 2, variant("M", "Đen", 250000)), images));
            assertEquals("DB down", e.getMessage());

            // Giả lập giao dịch bị rollback
            for (TransactionSynchronization sync : TransactionSynchronizationManager.getSynchronizations()) {
                sync.afterCompletion(TransactionSynchronization.STATUS_ROLLED_BACK);
            }
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
        }

        verify(productImageService).deleteImage("thors/products/a");
        verify(productImageService).deleteImage("thors/products/b");
        verify(productImageRepository, never()).insertImage(anyInt(), any(), any(), anyBoolean());
    }

    // ------------------------------------------------------------------ createProductsBatch

    @Test
    @DisplayName("UTC-PRD-016: 501 products in one import are rejected")
    void createProductsBatch_501Products_throwsIllegalArgument() {
        BatchCreateProductRequest batch = new BatchCreateProductRequest();
        batch.setProducts(new ArrayList<>(Collections.nCopies(501,
                create("Áo Polo Mới", 2, variant("M", "Đen", 250000)))));

        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> productService.createProductsBatch(batch));

        assertEquals("Mỗi lần nhập tối đa 500 sản phẩm.", e.getMessage());
        verify(productRepository, never()).insertProduct(any());
    }

    @Test
    @DisplayName("UTC-PRD-019: Row 2 without a name is rejected with its row label")
    void createProductsBatch_secondProductWithoutName_throwsWithProductLabel() {
        BatchCreateProductRequest batch = new BatchCreateProductRequest();
        batch.setProducts(new ArrayList<>(List.of(
                create("Áo Polo Mới", 2, variant("M", "Đen", 250000)),
                create(null, 2, variant("L", "Trắng", 250000)))));

        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> productService.createProductsBatch(batch));

        assertEquals("Sản phẩm [#2]: Vui lòng nhập tên sản phẩm.", e.getMessage());
        verify(productRepository, never()).insertProduct(any());
    }

    // ------------------------------------------------------------------ updateProduct

    private static UpdateProductRequest validUpdate() {
        UpdateProductRequest r = new UpdateProductRequest();
        r.setCategoryId(2);
        r.setProductName("Áo thun");
        UpdateProductRequest.VariantRequest v = new UpdateProductRequest.VariantRequest();
        v.setDetailId(1);
        v.setSize("M");
        v.setColor("Đen");
        v.setPrice(BigDecimal.valueOf(120000));
        r.setVariants(new ArrayList<>(List.of(v)));
        return r;
    }

    @Test
    @DisplayName("UTC-PRD-032: Product id 0 (PRODUCT_ID)")
    void updateProduct_productIdZero_throwsInvalidProductId() {
        ApiException e = assertThrows(ApiException.class, () -> productService.updateProduct(0, validUpdate()));

        assertApi(e, 400, "PRODUCT_ID", "Mã sản phẩm không hợp lệ.");
        verify(productRepository, never()).findById(anyInt());
    }

    @Test
    @DisplayName("UTC-PRD-033: Unknown product (PRODUCT_NOT_FOUND)")
    void updateProduct_productNotFound_throwsNotFound() {
        when(productRepository.findById(999)).thenReturn(null);

        ApiException e = assertThrows(ApiException.class, () -> productService.updateProduct(999, validUpdate()));

        assertApi(e, 404, "PRODUCT_NOT_FOUND", "Không tìm thấy sản phẩm.");
        verify(productRepository, never()).updateProduct(anyInt(), anyInt(), anyString(), any());
    }

    // ------------------------------------------------------------------ setVariantOnline

    @Test
    @DisplayName("UTC-PRD-041: Variant priced 0 cannot go online (VARIANT_NO_PRICE)")
    void setVariantOnline_zeroPrice_throwsVariantNoPrice() {
        givenProduct(5, "ACTIVE");
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("detailId", 11);
        row.put("status", "ACTIVE");
        row.put("price", BigDecimal.ZERO);
        when(productRepository.findVariantsByProductId(5)).thenReturn(List.of(row));

        ApiException e = assertThrows(ApiException.class, () -> productService.setVariantOnline(5, 11, true));

        assertApi(e, 400, "VARIANT_NO_PRICE",
                "Biến thể #11 chưa có giá bán (phải lớn hơn 0đ) nên chưa bật bán online được.");
        verify(productRepository, never()).updateVariantOnline(anyInt(), anyInt(), anyBoolean());
    }

    // ------------------------------------------------------------------ addProductImages

    @Test
    @DisplayName("UTC-PRD-045: 8 + 3 images exceed the limit (IMAGE_LIMIT)")
    void addProductImages_eightPlusThree_throwsImageLimit() throws Exception {
        givenProduct(5, "ACTIVE");
        when(productImageRepository.countActiveImages(5)).thenReturn(8);

        ApiException e = assertThrows(ApiException.class, () -> productService.addProductImages(5, files(3)));

        assertApi(e, 400, "IMAGE_LIMIT", "Mỗi sản phẩm tối đa 10 ảnh (hiện có 8 ảnh).");
        verify(productImageService, never()).uploadImage(any());
        verify(productImageRepository, never()).insertImage(anyInt(), any(), any(), anyBoolean());
    }
}
