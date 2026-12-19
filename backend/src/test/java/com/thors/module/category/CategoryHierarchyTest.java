package com.thors.module.category;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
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
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Danh mục nhiều cấp (cha – con – cháu…) + đối tượng chuẩn hoặc tự nhập. */
class CategoryHierarchyTest {

    private CategoryRepository repo;
    private CategoryService service;

    @BeforeEach
    void setUp() {
        repo = mock(CategoryRepository.class);
        service = new CategoryService(repo);
        when(repo.supportsHierarchy()).thenReturn(true);
        when(repo.findById(1)).thenReturn(Optional.of(category(1, "Giày", null, "ACTIVE", 1)));
        when(repo.findById(2)).thenReturn(Optional.of(category(2, "Giày nam", 1, "ACTIVE", 0)));
        when(repo.findById(3)).thenReturn(Optional.of(category(3, "Áo", null, "INACTIVE", 0)));
    }

    private static Category category(int id, String name, Integer parentId, String status, int children) {
        Category c = new Category();
        c.setCategoryId(id);
        c.setCategoryName(name);
        c.setParentId(parentId);
        c.setStatus(status);
        c.setChildCount(children);
        return c;
    }

    private static void assertApi(ApiException e, int status, String code, String message) {
        assertEquals(status, e.status);
        assertEquals(code, e.code);
        assertEquals(message, e.getMessage());
    }

    private static CreateCategoryRequest create(String name, Integer parentId, String target) {
        CreateCategoryRequest r = new CreateCategoryRequest();
        r.setCategoryName(name);
        r.setParentId(parentId);
        r.setTargetGroup(target);
        return r;
    }

    @Test
    @DisplayName("UTC-CAT-002: Create a child category with a standard target group")
    void createsChildWithTargetGroup() {
        service.createCategory(create("Giày nữ", 1, "women"));

        verify(repo).insert("Giày nữ", null, 1, "WOMEN");
    }

    @Test
    @DisplayName("UTC-CAT-003: Root category without target group uses the 2-argument insert")
    void rootWithoutTargetUsesLegacyInsert() {
        service.createCategory(create("Phụ kiện", null, ""));

        verify(repo).insert("Phụ kiện", null);
        verify(repo, never()).insert(anyString(), any(), any(), any());
    }

    @Test
    @DisplayName("UTC-CAT-004: A child category can have children (level 3)")
    void childCanHaveChildren() {
        service.createCategory(create("Sneaker nam", 2, null));

        verify(repo).insert("Sneaker nam", null, 2, null);
    }

    @Test
    @DisplayName("UTC-CAT-005: Inactive parent is rejected (PARENT_CATEGORY_INACTIVE)")
    void parentMustBeActive() {
        ApiException e = assertThrows(ApiException.class,
                () -> service.createCategory(create("Áo nam", 3, "MEN")));

        assertApi(e, 400, "PARENT_CATEGORY_INACTIVE", "Danh mục cha \"Áo\" đang ngưng hoạt động.");
    }

    @Test
    @DisplayName("UTC-CAT-006: Custom target group is accepted and spaces collapsed")
    void acceptsCustomTargetGroup() {
        service.createCategory(create("Giày bé gái", 1, "  Bé   gái "));

        verify(repo).insert("Giày bé gái", null, 1, "Bé gái");
    }

    @Test
    @DisplayName("UTC-CAT-007: Vietnamese labels map to WOMEN / KIDS")
    void vietnameseLabelMapsToStandardTarget() {
        service.createCategory(create("Giày nữ", 1, "nữ"));
        service.createCategory(create("Giày trẻ em", 1, "Trẻ Em"));

        verify(repo).insert("Giày nữ", null, 1, "WOMEN");
        verify(repo).insert("Giày trẻ em", null, 1, "KIDS");
    }

    @Test
    @DisplayName("UTC-CAT-008: Target group of 31 characters (INVALID_TARGET_GROUP)")
    void rejectsTooLongTargetGroup() {
        ApiException e = assertThrows(ApiException.class,
                () -> service.createCategory(create("Giày nữ", 1, "x".repeat(31))));

        assertApi(e, 400, "INVALID_TARGET_GROUP", "Đối tượng tự nhập tối đa 30 ký tự.");
    }

    @Test
    @DisplayName("UTC-CAT-009: Old CHECK constraint blocks custom target (CUSTOM_TARGET_UNAVAILABLE)")
    void customTargetNeedsMigrationWhenCheckStillExists() {
        when(repo.insert(anyString(), any(), any(), any()))
                .thenThrow(new org.springframework.dao.DataIntegrityViolationException("ck_category_target_group"));

        ApiException e = assertThrows(ApiException.class,
                () -> service.createCategory(create("Giày bé gái", 1, "Bé gái")));

        assertApi(e, 409, "CUSTOM_TARGET_UNAVAILABLE", "Cơ sở dữ liệu chưa hỗ trợ đối tượng tự nhập. "
                + "Hãy chạy migration database/migrations/2026-11-11_category_free_target.sql.");
    }

    @Test
    @DisplayName("UTC-CAT-020: Category with children moves under another category")
    void categoryWithChildrenCanMoveUnderAnotherCategory() {
        when(repo.findById(4)).thenReturn(Optional.of(category(4, "Thời trang", null, "ACTIVE", 0)));
        when(repo.update(anyInt(), anyString(), any(), any(), any())).thenReturn(1);
        UpdateCategoryRequest r = new UpdateCategoryRequest();
        r.setCategoryName("Giày");
        r.setParentId(4);

        service.updateCategory(1, r);

        verify(repo).update(1, "Giày", null, 4, null);
    }

    @Test
    @DisplayName("UTC-CAT-021: Own descendant as parent (CATEGORY_PARENT_CYCLE)")
    void cannotChooseOwnDescendantAsParent() {
        // 1 "Giày" -> 2 "Giày nam" -> 6 "Sneaker nam"; chọn 6 làm cha của 1 là vòng lặp
        when(repo.findById(6)).thenReturn(Optional.of(category(6, "Sneaker nam", 2, "ACTIVE", 0)));
        UpdateCategoryRequest r = new UpdateCategoryRequest();
        r.setCategoryName("Giày");
        r.setParentId(6);

        ApiException e = assertThrows(ApiException.class, () -> service.updateCategory(1, r));

        assertApi(e, 400, "CATEGORY_PARENT_CYCLE", "Không thể chọn danh mục con / cháu của \"Giày\" làm danh mục cha.");
        verify(repo, never()).update(anyInt(), anyString(), any(), any(), any());
    }

    @Test
    @DisplayName("UTC-CAT-022: Category as its own parent (CATEGORY_PARENT_SELF)")
    void categoryCannotBeItsOwnParent() {
        UpdateCategoryRequest r = new UpdateCategoryRequest();
        r.setCategoryName("Giày nam");
        r.setParentId(2);

        ApiException e = assertThrows(ApiException.class, () -> service.updateCategory(2, r));

        assertApi(e, 400, "CATEGORY_PARENT_SELF", "Danh mục không thể là danh mục cha của chính nó.");
    }

    @Test
    @DisplayName("UTC-CAT-027: Deactivate parent with active children (CATEGORY_HAS_ACTIVE_CHILDREN)")
    void cannotDeactivateParentWithActiveChildren() {
        when(repo.countActiveChildren(1)).thenReturn(1);

        ApiException e = assertThrows(ApiException.class, () -> service.changeCategoryStatus(1, "INACTIVE"));

        assertApi(e, 409, "CATEGORY_HAS_ACTIVE_CHILDREN",
                "Còn 1 danh mục con đang hoạt động. Hãy ngưng các danh mục con trước.");
        verify(repo, never()).updateStatus(anyInt(), anyString());
    }

    @Test
    @DisplayName("UTC-CAT-028: Activate child of inactive parent (PARENT_CATEGORY_INACTIVE)")
    void cannotActivateChildOfInactiveParent() {
        when(repo.findById(5)).thenReturn(Optional.of(category(5, "Áo nữ", 3, "INACTIVE", 0)));

        ApiException e = assertThrows(ApiException.class, () -> service.changeCategoryStatus(5, "ACTIVE"));

        assertApi(e, 409, "PARENT_CATEGORY_INACTIVE",
                "Danh mục cha \"Áo\" đang ngưng hoạt động. Hãy kích hoạt danh mục cha trước.");
    }

    @Test
    @DisplayName("UTC-CAT-010: Chosen icon is saved trimmed and lower-case")
    void savesChosenIconAfterCreate() {
        when(repo.supportsIcon()).thenReturn(true);

        service.createCategory(icon(create("Áo khoác", null, null), " Skin "));

        verify(repo).updateIconByName("Áo khoác", "skin");
    }

    @Test
    @DisplayName("UTC-CAT-011: Invalid icon key (INVALID_CATEGORY_ICON)")
    void rejectsInvalidIconKey() {
        when(repo.supportsIcon()).thenReturn(true);

        ApiException e = assertThrows(ApiException.class,
                () -> service.createCategory(icon(create("Áo khoác", null, null), "<svg>")));

        assertApi(e, 400, "INVALID_CATEGORY_ICON", "Icon danh mục không hợp lệ.");
        verify(repo, never()).insert(anyString(), any());
    }

    @Test
    @DisplayName("UTC-CAT-012: Icon column missing (CATEGORY_ICON_UNAVAILABLE)")
    void iconNeedsMigration() {
        ApiException e = assertThrows(ApiException.class,
                () -> service.createCategory(icon(create("Áo khoác", null, null), "skin")));

        assertApi(e, 409, "CATEGORY_ICON_UNAVAILABLE", "Cơ sở dữ liệu chưa hỗ trợ icon danh mục. "
                + "Hãy chạy migration database/migrations/2026-11-11_category_icon.sql.");
    }

    @Test
    @DisplayName("UTC-CAT-023: Update without icon works before the icon migration")
    void updateWithoutIconKeepsWorkingBeforeMigration() {
        when(repo.update(anyInt(), anyString(), any(), any(), any())).thenReturn(1);
        UpdateCategoryRequest r = new UpdateCategoryRequest();
        r.setCategoryName("Giày");

        service.updateCategory(1, r);

        verify(repo, never()).updateIcon(anyInt(), any());
    }

    private static CreateCategoryRequest icon(CreateCategoryRequest r, String icon) {
        r.setIcon(icon);
        return r;
    }

    @Test
    @DisplayName("UTC-CAT-013: Hierarchy columns missing (CATEGORY_HIERARCHY_UNAVAILABLE)")
    void parentOrTargetNeedsMigration() {
        when(repo.supportsHierarchy()).thenReturn(false);

        ApiException e = assertThrows(ApiException.class,
                () -> service.createCategory(create("Giày nữ", null, "WOMEN")));

        assertApi(e, 409, "CATEGORY_HIERARCHY_UNAVAILABLE", "Cơ sở dữ liệu chưa hỗ trợ danh mục cha / đối tượng. "
                + "Hãy chạy migration database/migrations/2026-11-10_category_hierarchy.sql.");
        verify(repo, never()).insert(anyString(), any());
    }

    @Test
    @DisplayName("UTC-CAT-034: Parent source to a target outside its branch (TARGET_NOT_DESCENDANT)")
    void parentTransferRejectsTargetOutsideBranchUnlessAllowed() {
        when(repo.countChildren(1)).thenReturn(1);
        when(repo.countChildren(4)).thenReturn(0);
        when(repo.findById(4)).thenReturn(Optional.of(category(4, "Thời trang", null, "ACTIVE", 0)));

        TransferCategoryProductsRequest r = new TransferCategoryProductsRequest();
        r.setTargetCategoryId(4);

        ApiException e = assertThrows(ApiException.class, () -> service.transferProducts(1, r));
        assertApi(e, 400, "TARGET_NOT_DESCENDANT", "Hãy chọn một danh mục con thuộc nhánh của danh mục nguồn.");
        verify(repo, never()).transferProducts(anyInt(), anyInt());
    }

    @Test
    @DisplayName("UTC-CAT-035: Parent source moves selected products to a descendant leaf")
    void parentTransferMovesSelectedProductsToDescendantLeaf() {
        when(repo.countChildren(1)).thenReturn(1);
        when(repo.countChildren(2)).thenReturn(0);
        when(repo.transferProducts(1, 2, List.of(10, 11))).thenReturn(2);
        when(repo.findDirectProducts(1)).thenReturn(List.of(Map.of("productId", 12)));

        TransferCategoryProductsRequest r = new TransferCategoryProductsRequest();
        r.setTargetCategoryId(2);
        r.setProductIds(List.of(10, 11));

        Map<String, Object> result = service.transferProducts(1, r);
        assertEquals(2, result.get("movedCount"));
        assertEquals(1, result.get("remainingCount"));
        verify(repo).transferProducts(1, 2, List.of(10, 11));
    }

    @Test
    @DisplayName("UTC-CAT-036: Leaf source moves to a leaf outside the branch when allowed")
    void leafTransferAllowsOutsideBranchWhenFlagged() {
        when(repo.countChildren(2)).thenReturn(0);
        when(repo.countChildren(4)).thenReturn(0);
        when(repo.findById(4)).thenReturn(Optional.of(category(4, "Thời trang", null, "ACTIVE", 0)));
        when(repo.transferProducts(2, 4, List.of(20))).thenReturn(1);
        when(repo.findDirectProducts(2)).thenReturn(List.of());

        TransferCategoryProductsRequest r = new TransferCategoryProductsRequest();
        r.setTargetCategoryId(4);
        r.setAllowOutsideBranch(true);
        r.setProductIds(List.of(20));

        Map<String, Object> result = service.transferProducts(2, r);
        assertEquals(1, result.get("movedCount"));
        assertEquals(0, result.get("remainingCount"));
    }
}
