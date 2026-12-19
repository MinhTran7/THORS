package com.thors.module.category;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.thors.common.ApiException;
import com.thors.module.category.dto.CreateCategoryRequest;
import com.thors.module.category.dto.TransferCategoryProductsRequest;
import com.thors.module.category.dto.UpdateCategoryRequest;
import com.thors.module.category.entity.Category;
import com.thors.module.category.repository.CategoryRepository;
import com.thors.module.category.service.CategoryService;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Các nhánh còn lại của CategoryService (bổ sung cho CategoryHierarchyTest):
 * kiểm tra dữ liệu đầu vào, không tìm thấy, đổi trạng thái, xem và chuyển sản phẩm sang danh mục lá.
 */
class CategoryServiceUnitTest {

    private CategoryRepository repo;
    private CategoryService service;

    @BeforeEach
    void setUp() {
        repo = mock(CategoryRepository.class);
        service = new CategoryService(repo);
        when(repo.supportsHierarchy()).thenReturn(true);
        // 1 "Giày" (gốc, có con 2) ; 2 "Giày nam" (lá) ; 3 "Áo" (ngưng) ; 4 "Thời trang" (lá) ; 5 "Áo nữ" (con của 3, ngưng)
        when(repo.findById(1)).thenReturn(Optional.of(category(1, "Giày", null, "ACTIVE")));
        when(repo.findById(2)).thenReturn(Optional.of(category(2, "Giày nam", 1, "ACTIVE")));
        when(repo.findById(3)).thenReturn(Optional.of(category(3, "Áo", null, "INACTIVE")));
        when(repo.findById(4)).thenReturn(Optional.of(category(4, "Thời trang", null, "ACTIVE")));
        when(repo.findById(5)).thenReturn(Optional.of(category(5, "Áo nữ", 3, "INACTIVE")));
        when(repo.findById(999)).thenReturn(Optional.empty());
        when(repo.countChildren(1)).thenReturn(1);
    }

    private static Category category(int id, String name, Integer parentId, String status) {
        Category c = new Category();
        c.setCategoryId(id);
        c.setCategoryName(name);
        c.setParentId(parentId);
        c.setStatus(status);
        return c;
    }

    private static CreateCategoryRequest create(String name, Integer parentId) {
        CreateCategoryRequest r = new CreateCategoryRequest();
        r.setCategoryName(name);
        r.setParentId(parentId);
        return r;
    }

    private static UpdateCategoryRequest update(String name, Integer parentId) {
        UpdateCategoryRequest r = new UpdateCategoryRequest();
        r.setCategoryName(name);
        r.setParentId(parentId);
        return r;
    }

    private static TransferCategoryProductsRequest transfer(Integer targetId, List<Integer> productIds) {
        TransferCategoryProductsRequest r = new TransferCategoryProductsRequest();
        r.setTargetCategoryId(targetId);
        r.setProductIds(productIds);
        return r;
    }

    private static void assertApi(ApiException e, int status, String code, String message) {
        assertEquals(status, e.status);
        assertEquals(code, e.code);
        assertEquals(message, e.getMessage());
    }

    // ------------------------------------------------------------------ getAllCategories

    @Test
    @DisplayName("UTC-CAT-001: Return every category in repository order")
    void getAllCategories_returnsRepositoryList() {
        List<Category> all = List.of(
                category(1, "Giày", null, "ACTIVE"),
                category(2, "Giày nam", 1, "ACTIVE"),
                category(3, "Áo", null, "INACTIVE"));
        when(repo.findAll()).thenReturn(all);

        List<Category> result = service.getAllCategories();

        assertSame(all, result);
        assertEquals(3, result.size());
    }

    // ------------------------------------------------------------------ createCategory

    @Test
    @DisplayName("UTC-CAT-014: Null request is rejected (CATEGORY_REQUIRED)")
    void createCategory_nullRequest_throwsCategoryRequired() {
        ApiException e = assertThrows(ApiException.class, () -> service.createCategory(null));

        assertApi(e, 400, "CATEGORY_REQUIRED", "Vui lòng nhập thông tin danh mục.");
    }

    @Test
    @DisplayName("UTC-CAT-015: Blank name is rejected (CATEGORY_NAME_REQUIRED)")
    void createCategory_blankName_throwsNameRequired() {
        ApiException e = assertThrows(ApiException.class, () -> service.createCategory(create("   ", null)));

        assertApi(e, 400, "CATEGORY_NAME_REQUIRED", "Vui lòng nhập tên danh mục.");
        verify(repo, never()).insert(anyString(), any());
    }

    @Test
    @DisplayName("UTC-CAT-016: Name of 101 characters is rejected (CATEGORY_NAME_LENGTH)")
    void createCategory_name101Chars_throwsNameLength() {
        ApiException e = assertThrows(ApiException.class,
                () -> service.createCategory(create("a".repeat(101), null)));

        assertApi(e, 400, "CATEGORY_NAME_LENGTH", "Tên danh mục không được vượt quá 100 ký tự.");
        verify(repo, never()).insert(anyString(), any());
    }

    @Test
    @DisplayName("UTC-CAT-017: Description of 256 characters is rejected (CATEGORY_DESCRIPTION_LENGTH)")
    void createCategory_description256Chars_throwsDescriptionLength() {
        CreateCategoryRequest r = create("Phụ kiện", null);
        r.setDescription("d".repeat(256));

        ApiException e = assertThrows(ApiException.class, () -> service.createCategory(r));

        assertApi(e, 400, "CATEGORY_DESCRIPTION_LENGTH", "Mô tả không được vượt quá 255 ký tự.");
        verify(repo, never()).insert(anyString(), any());
    }

    @Test
    @DisplayName("UTC-CAT-018: Existing name is rejected (CATEGORY_NAME_EXISTS)")
    void createCategory_existingName_throwsNameExists() {
        when(repo.existsByName("Giày")).thenReturn(true);

        ApiException e = assertThrows(ApiException.class, () -> service.createCategory(create(" Giày ", null)));

        assertApi(e, 409, "CATEGORY_NAME_EXISTS",
                "Danh mục \"Giày\" đã tồn tại. Muốn chia theo Nam / Nữ / Trẻ em, hãy chọn \"Giày\" "
                        + "làm danh mục cha và đặt tên riêng, ví dụ \"Giày trẻ em\".");
        verify(repo, never()).insert(anyString(), any());
        verify(repo, never()).insert(anyString(), any(), any(), any());
    }

    @Test
    @DisplayName("UTC-CAT-019: Unknown parent is rejected (PARENT_CATEGORY_NOT_FOUND)")
    void createCategory_parentNotFound_throwsParentNotFound() {
        ApiException e = assertThrows(ApiException.class, () -> service.createCategory(create("Giày nữ", 999)));

        assertApi(e, 400, "PARENT_CATEGORY_NOT_FOUND", "Danh mục cha không tồn tại.");
        verify(repo, never()).insert(anyString(), any(), any(), any());
    }

    // ------------------------------------------------------------------ updateCategory

    @Test
    @DisplayName("UTC-CAT-024: Update unknown category (CATEGORY_NOT_FOUND)")
    void updateCategory_notFound_throwsCategoryNotFound() {
        ApiException e = assertThrows(ApiException.class,
                () -> service.updateCategory(999, update("Giày", null)));

        assertApi(e, 404, "CATEGORY_NOT_FOUND", "Không tìm thấy danh mục.");
        verify(repo, never()).update(anyInt(), anyString(), any(), any(), any());
    }

    @Test
    @DisplayName("UTC-CAT-025: Name used by another category (CATEGORY_NAME_EXISTS)")
    void updateCategory_nameUsedByAnotherCategory_throwsNameExists() {
        when(repo.existsByNameExceptId("Giày nam", 4)).thenReturn(true);

        ApiException e = assertThrows(ApiException.class,
                () -> service.updateCategory(4, update("Giày nam", null)));

        assertApi(e, 409, "CATEGORY_NAME_EXISTS", "Tên danh mục đã tồn tại.");
        verify(repo, never()).update(anyInt(), anyString(), any(), any(), any());
    }

    @Test
    @DisplayName("UTC-CAT-026: Keeping an inactive parent still saves")
    void updateCategory_keepingInactiveParent_stillSaves() {
        when(repo.update(anyInt(), anyString(), any(), any(), any())).thenReturn(1);

        // "Áo nữ" (5) giữ nguyên cha "Áo" (3) dù cha đang ngưng
        service.updateCategory(5, update("Áo nữ", 3));

        verify(repo).update(5, "Áo nữ", null, 3, null);
    }

    // ------------------------------------------------------------------ changeCategoryStatus

    @Test
    @DisplayName("UTC-CAT-029: Invalid status is rejected (INVALID_CATEGORY_STATUS)")
    void changeCategoryStatus_invalidStatus_throwsInvalidStatus() {
        ApiException e = assertThrows(ApiException.class, () -> service.changeCategoryStatus(2, "DELETED"));

        assertApi(e, 400, "INVALID_CATEGORY_STATUS", "Trạng thái danh mục không hợp lệ.");
        verify(repo, never()).updateStatus(anyInt(), anyString());
    }

    @Test
    @DisplayName("UTC-CAT-030: Leaf category is deactivated")
    void changeCategoryStatus_leafToInactive_updatesStatus() {
        when(repo.countActiveChildren(2)).thenReturn(0);
        when(repo.updateStatus(2, "INACTIVE")).thenReturn(1);

        service.changeCategoryStatus(2, "INACTIVE");

        verify(repo).updateStatus(2, "INACTIVE");
    }

    @Test
    @DisplayName("UTC-CAT-031: Change status of unknown category (CATEGORY_NOT_FOUND)")
    void changeCategoryStatus_notFound_throwsCategoryNotFound() {
        ApiException e = assertThrows(ApiException.class, () -> service.changeCategoryStatus(999, "ACTIVE"));

        assertApi(e, 404, "CATEGORY_NOT_FOUND", "Không tìm thấy danh mục.");
        verify(repo, never()).updateStatus(anyInt(), anyString());
    }

    // ------------------------------------------------------------------ getDirectProducts

    @Test
    @DisplayName("UTC-CAT-032: Return the products directly in the category")
    void getDirectProducts_existingCategory_returnsProducts() {
        List<Map<String, Object>> rows = List.of(
                Map.of("productId", 10, "productName", "Giày chạy bộ"),
                Map.of("productId", 11, "productName", "Giày lười"));
        when(repo.findDirectProducts(2)).thenReturn(rows);

        assertSame(rows, service.getDirectProducts(2));
    }

    @Test
    @DisplayName("UTC-CAT-033: Direct products of unknown category (CATEGORY_NOT_FOUND)")
    void getDirectProducts_notFound_throwsCategoryNotFound() {
        ApiException e = assertThrows(ApiException.class, () -> service.getDirectProducts(999));

        assertApi(e, 404, "CATEGORY_NOT_FOUND", "Không tìm thấy danh mục.");
        verify(repo, never()).findDirectProducts(anyInt());
    }

    // ------------------------------------------------------------------ transferProducts

    @Test
    @DisplayName("UTC-CAT-039: Missing target category (TARGET_CATEGORY_REQUIRED)")
    void transferProducts_missingTarget_throwsTargetRequired() {
        ApiException e = assertThrows(ApiException.class,
                () -> service.transferProducts(2, transfer(null, List.of(10))));

        assertApi(e, 400, "TARGET_CATEGORY_REQUIRED", "Vui lòng chọn danh mục đích.");
    }

    @Test
    @DisplayName("UTC-CAT-040: Target equals source (CANNOT_TRANSFER_TO_SAME_CATEGORY)")
    void transferProducts_sameCategory_throwsCannotTransfer() {
        ApiException e = assertThrows(ApiException.class,
                () -> service.transferProducts(1, transfer(1, List.of(10))));

        assertApi(e, 400, "CANNOT_TRANSFER_TO_SAME_CATEGORY", "Danh mục đích phải khác danh mục hiện tại.");
        verify(repo, never()).transferProducts(anyInt(), anyInt(), anyList());
    }

    @Test
    @DisplayName("UTC-CAT-041: Inactive target (TARGET_CATEGORY_INACTIVE)")
    void transferProducts_targetInactive_throwsTargetInactive() {
        ApiException e = assertThrows(ApiException.class,
                () -> service.transferProducts(2, transfer(3, List.of(20))));

        assertApi(e, 400, "TARGET_CATEGORY_INACTIVE", "Danh mục đích \"Áo\" đang ngưng hoạt động.");
        verify(repo, never()).transferProducts(anyInt(), anyInt(), anyList());
    }

    @Test
    @DisplayName("UTC-CAT-042: Target is a parent category (TARGET_CATEGORY_HAS_CHILDREN)")
    void transferProducts_targetHasChildren_throwsTargetHasChildren() {
        ApiException e = assertThrows(ApiException.class,
                () -> service.transferProducts(4, transfer(1, List.of(30))));

        assertApi(e, 400, "TARGET_CATEGORY_HAS_CHILDREN",
                "Danh mục \"Giày\" là danh mục cha. Hãy chọn một danh mục con (danh mục lá).");
        verify(repo, never()).transferProducts(anyInt(), anyInt(), anyList());
    }

    @Test
    @DisplayName("UTC-CAT-043: Only invalid product ids (PRODUCTS_REQUIRED)")
    void transferProducts_onlyInvalidProductIds_throwsProductsRequired() {
        ApiException e = assertThrows(ApiException.class,
                () -> service.transferProducts(2, transfer(4, Arrays.asList(0, null, -1))));

        assertApi(e, 400, "PRODUCTS_REQUIRED", "Vui lòng chọn ít nhất một sản phẩm để chuyển.");
        verify(repo, never()).transferProducts(anyInt(), anyInt(), anyList());
        verify(repo, never()).transferProducts(anyInt(), anyInt());
    }

    @Test
    @DisplayName("UTC-CAT-038: No product ids moves every direct product")
    void transferProducts_withoutProductIds_movesAllDirectProducts() {
        when(repo.transferProducts(2, 4)).thenReturn(3);
        when(repo.findDirectProducts(2)).thenReturn(List.of());

        Map<String, Object> result = service.transferProducts(2, transfer(4, null));

        assertEquals(3, result.get("movedCount"));
        assertEquals(0, result.get("remainingCount"));
        assertEquals("Thời trang", result.get("targetCategoryName"));
        verify(repo).transferProducts(2, 4);
        verify(repo, never()).transferProducts(anyInt(), anyInt(), anyList());
    }

    @Test
    @DisplayName("UTC-CAT-045: Unknown target category (TARGET_CATEGORY_NOT_FOUND)")
    void transferProducts_targetNotFound_throwsTargetNotFound() {
        ApiException e = assertThrows(ApiException.class,
                () -> service.transferProducts(2, transfer(999, List.of(10))));

        assertApi(e, 404, "TARGET_CATEGORY_NOT_FOUND", "Không tìm thấy danh mục đích.");
        verify(repo, never()).transferProducts(anyInt(), anyInt(), anyList());
    }

    @Test
    @DisplayName("UTC-CAT-046: Selected products already moved away (NO_PRODUCTS_TO_TRANSFER)")
    void transferProducts_selectedAlreadyMovedAway_throwsNoProductsToTransfer() {
        when(repo.transferProducts(2, 4, List.of(10, 11))).thenReturn(0);

        ApiException e = assertThrows(ApiException.class,
                () -> service.transferProducts(2, transfer(4, List.of(10, 11))));

        assertApi(e, 409, "NO_PRODUCTS_TO_TRANSFER", "Các sản phẩm đã chọn không còn nằm ở danh mục nguồn.");
    }

    @Test
    @DisplayName("UTC-CAT-044: Some selected products already moved (PRODUCTS_CHANGED)")
    void transferProducts_someSelectedAlreadyMoved_throwsProductsChanged() {
        when(repo.transferProducts(2, 4, List.of(10, 11))).thenReturn(1);

        ApiException e = assertThrows(ApiException.class,
                () -> service.transferProducts(2, transfer(4, List.of(10, 11))));

        assertApi(e, 409, "PRODUCTS_CHANGED",
                "Một số sản phẩm đã chọn không thuộc danh mục nguồn hoặc vừa được chuyển trước đó.");
    }

    @Test
    @DisplayName("UTC-CAT-037: Parent source with allowOutsideBranch moves to another leaf")
    void transferProducts_parentSourceWithAllowOutsideBranch_movesToOtherLeaf() {
        when(repo.transferProducts(1, 4, List.of(10))).thenReturn(1);
        when(repo.findDirectProducts(1)).thenReturn(List.of());
        TransferCategoryProductsRequest r = transfer(4, List.of(10));
        r.setAllowOutsideBranch(true);

        Map<String, Object> result = service.transferProducts(1, r);

        assertEquals(1, result.get("movedCount"));
        assertEquals(0, result.get("remainingCount"));
        verify(repo).transferProducts(1, 4, List.of(10));
    }

    // ------------------------------------------------------------------ transferProducts: trùng tên ở danh mục đích

    @Test
    @DisplayName("UTC-CAT-047: Selected product name exists in target (PRODUCT_NAME_EXISTS_IN_TARGET)")
    void transferProducts_selectedNameExistsInTarget_throwsNameExistsAndMovesNothing() {
        // Khác hoa/thường, dấu, khoảng trắng vẫn tính là trùng (cùng cách so với Sửa sản phẩm)
        when(repo.findDirectProducts(2)).thenReturn(List.of(
                Map.of("productId", 10, "productName", "Áo Polo  Classic"),
                Map.of("productId", 11, "productName", "Quần kaki")));
        when(repo.findDirectProducts(4)).thenReturn(List.of(Map.of("productId", 50, "productName", "ao polo classic")));

        ApiException e = assertThrows(ApiException.class,
                () -> service.transferProducts(2, transfer(4, List.of(10, 11))));

        assertApi(e, 409, "PRODUCT_NAME_EXISTS_IN_TARGET",
                "Danh mục \"Thời trang\" đã có sản phẩm cùng tên: \"Áo Polo  Classic\". Hãy đổi tên sản phẩm trước khi chuyển.");
        verify(repo, never()).transferProducts(anyInt(), anyInt(), anyList());
        verify(repo, never()).transferProducts(anyInt(), anyInt());
    }

    @Test
    @DisplayName("UTC-CAT-048: Move all with a name clash in target (PRODUCT_NAME_EXISTS_IN_TARGET)")
    void transferProducts_moveAllWithNameInTarget_throwsNameExists() {
        when(repo.findDirectProducts(2)).thenReturn(List.of(Map.of("productId", 10, "productName", "Giày lười")));
        when(repo.findDirectProducts(4)).thenReturn(List.of(Map.of("productId", 50, "productName", "Giay luoi")));

        ApiException e = assertThrows(ApiException.class, () -> service.transferProducts(2, transfer(4, null)));

        assertApi(e, 409, "PRODUCT_NAME_EXISTS_IN_TARGET",
                "Danh mục \"Thời trang\" đã có sản phẩm cùng tên: \"Giày lười\". Hãy đổi tên sản phẩm trước khi chuyển.");
        verify(repo, never()).transferProducts(anyInt(), anyInt());
    }

    @Test
    @DisplayName("UTC-CAT-049: Name clash only in an unselected product still moves the selection")
    void transferProducts_clashOnlyInUnselectedProduct_stillMovesSelected() {
        // Sản phẩm 10 trùng tên ở đích nhưng không được chọn -> vẫn chuyển sản phẩm 11
        when(repo.findDirectProducts(2)).thenReturn(List.of(
                Map.of("productId", 10, "productName", "Áo Polo Classic"),
                Map.of("productId", 11, "productName", "Quần kaki")));
        when(repo.findDirectProducts(4)).thenReturn(List.of(Map.of("productId", 50, "productName", "Áo Polo Classic")));
        when(repo.transferProducts(2, 4, List.of(11))).thenReturn(1);

        Map<String, Object> result = service.transferProducts(2, transfer(4, List.of(11)));

        assertEquals(1, result.get("movedCount"));
        verify(repo).transferProducts(2, 4, List.of(11));
    }
}
