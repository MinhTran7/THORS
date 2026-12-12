import { useEffect, useMemo, useRef, useState } from 'react';

import {
  Alert,
  Box,
  Button,
  InputAdornment,
  MenuItem,
  Select,
  Snackbar,
  TextField,
  Typography
} from '@mui/material';
import { FilterResetButton } from 'features/account/components/Blocks';
import StatusCard from 'components/StatusCard';
import AutoDismissAlert from 'components/AutoDismissAlert';

import { PlusOutlined, SearchOutlined } from '@ant-design/icons';

import {
  getCategories,
  createCategory,
  updateCategory,
  changeCategoryStatus,
  transferProducts,
  getDirectCategoryProducts,
  isAssignableCategory,
  TARGET_GROUPS,
  isStandardTarget,
  sortCategoriesAsTree,
  descendantIds
} from 'services/categoryService';

import { C, primaryButtonSx } from '../shippingaddress/theme';
import { pageTitleSx } from 'themes/pageType';

// Hằng số / style và các phần giao diện đã tách ra (constants.js, components/)
import { PAGE_SIZE, STATUS_TABS, emptyForm, selectSx } from './constants';
import CategoryTable from './components/CategoryTable';
import CategoryActionMenu from './components/CategoryActionMenu';
import CategoryDetailDialog from './components/CategoryDetailDialog';
import CategoryFormDialog from './components/CategoryFormDialog';
import CategoryStatusDialog from './components/CategoryStatusDialog';
import TransferProductsDialog from './components/TransferProductsDialog';

// Gõ đúng nhãn chuẩn ("nữ", "Trẻ em") thì quy về mã chuẩn; còn lại giữ nguyên chữ đang gõ (kể cả khoảng trắng)
function toTargetValue(text) {
  if (!text) return '';
  const standard = TARGET_GROUPS.find(
    (item) => item.value === text || item.label.toLowerCase() === text.toLowerCase()
  );
  return standard ? standard.value : text;
}


export default function CategoryPage() {
  const [categories, setCategories] = useState([]);

  const [loading, setLoading] = useState(true);

  const [error, setError] = useState('');
  const [success, setSuccess] = useState('');

  const [search, setSearch] = useState('');
  const [statusFilter, setStatusFilter] = useState('ALL');
  const [targetFilter, setTargetFilter] = useState('ALL');
  const [page, setPage] = useState(1);
  // Danh mục cha đang mở (xổ danh mục con)
  const [expanded, setExpanded] = useState(() => new Set());

  const [dialog, setDialog] = useState(null);
  const [form, setForm] = useState(emptyForm);
  // Đang nhập đối tượng mới (đã chọn "Khác…")
  const [targetOther, setTargetOther] = useState(false);
  const [formError, setFormError] = useState('');
  const [saving, setSaving] = useState(false);

  const [statusDialog, setStatusDialog] = useState(null);
  const [changingStatus, setChangingStatus] = useState(false);

  // Chuyển nhanh sản phẩm gắn trực tiếp sang danh mục lá: { category, targetCategoryId, error }
  const [transferDialog, setTransferDialog] = useState(null);
  const [transferring, setTransferring] = useState(false);
  const [highlightedCategoryId, setHighlightedCategoryId] = useState(null);
  const [toast, setToast] = useState({ open: false, message: '' });
  const highlightTimerRef = useRef(null);

  const [viewCategory, setViewCategory] = useState(null);

  const [menuAnchor, setMenuAnchor] = useState(null);
  const [menuCategory, setMenuCategory] = useState(null);

  // ==========================================
  // LOAD DATA
  // ==========================================

  async function loadCategories() {
    try {
      const data = await getCategories();
      setCategories(Array.isArray(data) ? data : []);
      setError('');
      return true;
    } catch (e) {
      setError(e?.message || 'Không thể tải danh sách danh mục.');
      return false;
    } finally {
      setLoading(false);
    }
  }

  // Số sản phẩm của từng danh mục do backend đếm sẵn (category.productCount),
  // không còn tải toàn bộ sản phẩm về máy để đếm.
  useEffect(() => {
    loadCategories();
  }, []);

  // ==========================================
  // REAL STATISTICS
  // ==========================================

  const activeCategories = useMemo(
    () => categories.filter((item) => item.status === 'ACTIVE').length,
    [categories]
  );
  // Số trên các thẻ trạng thái
  const statusCounts = {
    ALL: categories.length,
    ACTIVE: activeCategories,
    INACTIVE: categories.length - activeCategories
  };

  // categoryId -> số sản phẩm gắn trực tiếp (backend đếm bằng SQL)
  const productCountMap = useMemo(() => {
    const counts = new Map();
    for (const item of categories) {
      counts.set(Number(item.categoryId), Number(item.productCount) || 0);
    }
    return counts;
  }, [categories]);

  // Danh mục gốc / danh mục con
  const rootCategories = useMemo(() => categories.filter((item) => !item.parentId), [categories]);
  const childrenOf = useMemo(() => {
    const map = new Map();
    for (const item of categories) {
      if (!item.parentId) continue;
      const list = map.get(item.parentId) || [];
      list.push(item);
      map.set(item.parentId, list);
    }
    return map;
  }, [categories]);

  // Số sản phẩm gắn trực tiếp vào danh mục
  function getDirectProductCount(categoryId) {
    if (loading) return null;
    return productCountMap.get(Number(categoryId)) || 0;
  }

  // Danh mục cha: cộng cả sản phẩm của các danh mục con, cháu…
  function getProductCount(categoryId) {
    if (loading) return null;
    return (childrenOf.get(categoryId) || []).reduce(
      (sum, child) => sum + (getProductCount(child.categoryId) || 0),
      getDirectProductCount(categoryId)
    );
  }

  // Cây đã sắp xếp (có depth + pathName "Giày › Giày nữ › Cao gót") cho ô chọn danh mục cha / xem chi tiết
  const treeCategories = useMemo(() => sortCategoriesAsTree(categories), [categories]);
  const pathNameOf = (categoryId) =>
    treeCategories.find((item) => item.categoryId === categoryId)?.pathName || '';

  // Đối tượng tự nhập đã lưu (lấy từ các danh mục): số danh mục đang dùng, dùng nhiều nhất trước
  const customTargetCount = useMemo(() => {
    const counts = new Map();
    for (const item of categories) {
      if (item.targetGroup && !isStandardTarget(item.targetGroup)) {
        counts.set(item.targetGroup, (counts.get(item.targetGroup) || 0) + 1);
      }
    }
    return counts;
  }, [categories]);
  const customTargets = useMemo(
    () =>
      [...customTargetCount.keys()].sort(
        (a, b) => customTargetCount.get(b) - customTargetCount.get(a) || a.localeCompare(b, 'vi')
      ),
    [customTargetCount]
  );

  // ==========================================
  // SEARCH / FILTER / PAGINATION
  // ==========================================

  // Hiển thị dạng cây: danh mục con nằm ngay dưới danh mục cha.
  // Danh mục cha luôn hiện khi có danh mục con khớp bộ lọc (để biết con thuộc cha nào).
  const filteredCategories = useMemo(() => {
    const keyword = search.trim().toLowerCase();

    const matches = (category) => {
      const name = (category.categoryName || '').toLowerCase();
      const description = (category.description || '').toLowerCase();

      const matchesSearch =
        name.includes(keyword) || description.includes(keyword);

      const matchesStatus =
        statusFilter === 'ALL' || category.status === statusFilter;

      const matchesTarget =
        targetFilter === 'ALL' ||
        (targetFilter === 'NONE' ? !category.targetGroup : category.targetGroup === targetFilter);

      return matchesSearch && matchesStatus && matchesTarget;
    };

    // Một nút hiện khi chính nó khớp hoặc có con / cháu khớp (để biết con thuộc nhánh nào)
    const seen = new Set();
    const build = (category, depth) => {
      if (seen.has(category.categoryId)) return null;
      seen.add(category.categoryId);
      const children = (childrenOf.get(category.categoryId) || [])
        .map((child) => build(child, depth + 1))
        .filter(Boolean);
      const self = matches(category);
      if (!self && children.length === 0) return null;
      return { category: { ...category, depth, isChild: depth > 0, contextOnly: !self }, children };
    };

    const ids = new Set(categories.map((item) => item.categoryId));
    const groups = [];
    for (const root of categories) {
      // Danh mục con mất cha (không có trong danh sách) được coi như danh mục gốc
      if (root.parentId && ids.has(root.parentId)) continue;
      const node = build(root, 0);
      if (node) groups.push(node);
    }
    return groups;
  }, [categories, childrenOf, search, statusFilter, targetFilter]);

  // Đang tìm kiếm / lọc thì tự mở các nhóm có danh mục con khớp
  const isFiltering = Boolean(search.trim()) || statusFilter !== 'ALL' || targetFilter !== 'ALL';

  function isExpanded(categoryId) {
    return isFiltering || expanded.has(categoryId);
  }

  function toggleExpanded(categoryId) {
    setExpanded((prev) => {
      const next = new Set(prev);
      if (next.has(categoryId)) next.delete(categoryId);
      else next.add(categoryId);
      return next;
    });
  }

  const pageCount = Math.max(
    1,
    Math.ceil(filteredCategories.length / PAGE_SIZE)
  );

  const currentPage = Math.min(page, pageCount);

  // Các dòng hiển thị: duyệt cây, chỉ đi xuống nhánh đang mở (đang lọc thì mở hết)
  const paginatedCategories = useMemo(() => {
    const start = (currentPage - 1) * PAGE_SIZE;
    const rows = [];
    // STT theo cây: danh mục gốc 1, 2, 3… (đếm tiếp qua các trang), danh mục con 1.1, 1.2… (bảng chỉ hiện số của danh mục gốc)
    const walk = (node, stt) => {
      rows.push({ ...node.category, visibleChildren: node.children.length, stt });
      if (isFiltering || expanded.has(node.category.categoryId)) node.children.forEach((child, i) => walk(child, `${stt}.${i + 1}`));
    };
    filteredCategories.slice(start, start + PAGE_SIZE).forEach((node, i) => walk(node, String(start + i + 1)));
    return rows;
  }, [filteredCategories, currentPage, expanded, isFiltering]);

  function handleSearchChange(value) {
    setSearch(value);
    setPage(1);
  }

  function handleFilterChange(value) {
    setStatusFilter(value);
    setPage(1);
  }

  function handleTargetFilterChange(value) {
    setTargetFilter(value);
    setPage(1);
  }

  // ==========================================
  // CREATE / EDIT DIALOG
  // ==========================================

  // parent: mở từ "Thêm danh mục con" -> chọn sẵn danh mục cha
  function openCreateDialog(parent) {
    if (parent?.categoryId) {
      setExpanded((prev) => new Set(prev).add(parent.categoryId));
    }
    setForm({ ...emptyForm, parentId: parent?.categoryId ? String(parent.categoryId) : '' });
    setTargetOther(false);
    setFormError('');
    setSuccess('');
    setDialog({ mode: 'create' });
  }

  function openEditDialog(category) {
    setForm({
      categoryName: category.categoryName,
      description: category.description || '',
      parentId: category.parentId ? String(category.parentId) : '',
      targetGroup: category.targetGroup || '',
      icon: category.icon || ''
    });
    setTargetOther(false);

    setFormError('');
    setSuccess('');

    setDialog({
      mode: 'edit',
      item: category
    });
  }

  // Danh mục cha hợp lệ: mọi cấp, trừ chính nó và con / cháu của nó (tránh vòng lặp);
  // đang hoạt động (giữ lại cha hiện tại dù đã ngưng)
  const editingId = dialog?.mode === 'edit' ? dialog.item.categoryId : null;
  const blockedParentIds = useMemo(
    () => (editingId ? new Set([editingId, ...descendantIds(categories, editingId)]) : new Set()),
    [categories, editingId]
  );
  const parentOptions = treeCategories.filter(
    (item) =>
      !blockedParentIds.has(item.categoryId) &&
      (item.status === 'ACTIVE' || String(item.categoryId) === form.parentId)
  );

  // Đổi danh mục cha / đối tượng khi thêm mới: tự gợi ý tên danh mục con (vd "Giày" + Trẻ em -> "Giày trẻ em").
  // Gõ tên trùng một danh mục gốc (vd "Giày") rồi chọn đối tượng -> tự chọn "Giày" làm danh mục cha.
  const TARGET_SUFFIX = { MEN: 'nam', WOMEN: 'nữ', KIDS: 'trẻ em', UNISEX: 'unisex' };
  const lastSuggestion = useRef('');

  function changeHierarchy(patch) {
    const next = { ...form, ...patch };
    if (dialog?.mode === 'create') {
      const typed = form.categoryName.trim();
      if (!next.parentId && next.targetGroup) {
        const sameRoot = rootCategories.find(
          (item) => item.status === 'ACTIVE' && item.categoryName.trim().toLowerCase() === typed.toLowerCase()
        );
        if (sameRoot) next.parentId = String(sameRoot.categoryId);
      }
      const parent = categories.find((item) => String(item.categoryId) === next.parentId);
      const canReplace =
        !typed ||
        typed === lastSuggestion.current ||
        rootCategories.some((item) => item.categoryName.trim().toLowerCase() === typed.toLowerCase());
      if (parent && canReplace) {
        const suffix = TARGET_SUFFIX[next.targetGroup] || next.targetGroup.trim().toLowerCase();
        const suggestion = suffix ? `${parent.categoryName} ${suffix}` : '';
        next.categoryName = suggestion || (typed === lastSuggestion.current ? '' : form.categoryName);
        lastSuggestion.current = suggestion;
      }
    }
    setForm(next);
  }

  function closeDialog() {
    if (saving) return;
    setDialog(null);
    setFormError('');
  }

  async function handleSubmit(event) {
    event.preventDefault();
    if (!dialog || saving) return;

    const categoryName = form.categoryName.trim();
    const description = form.description.trim();

    if (!categoryName) {
      setFormError('Vui lòng nhập tên danh mục.');
      return;
    }

    if (categoryName.length > 100) {
      setFormError('Tên danh mục không được vượt quá 100 ký tự.');
      return;
    }

    if (description.length > 255) {
      setFormError('Mô tả không được vượt quá 255 ký tự.');
      return;
    }

    const targetGroup = toTargetValue(form.targetGroup.trim().replace(/\s+/g, ' '));
    if (targetGroup.length > 30) {
      setFormError('Đối tượng tự nhập tối đa 30 ký tự.');
      return;
    }

    const isCreate = dialog.mode === 'create';
    setSaving(true);
    setFormError('');
    setError('');

    try {
      const data = {
        categoryName,
        description,
        parentId: form.parentId,
        targetGroup,
        // Giữ icon cũ (nếu có) khi sửa, để API không xóa mất
        icon: form.icon
      };

      if (isCreate) {
        await createCategory(data);
      } else {
        await updateCategory(dialog.item.categoryId, data);
      }

      setDialog(null);
      const parentName = form.parentId
        ? categories.find((item) => String(item.categoryId) === form.parentId)?.categoryName
        : '';
      setSuccess(
        isCreate
          ? parentName
            ? `Đã thêm danh mục con "${categoryName}" vào "${parentName}".`
            : 'Tạo danh mục mới thành công.'
          : 'Cập nhật danh mục thành công.'
      );
      await loadCategories();
    } catch (e) {
      setFormError(e?.message || 'Không thể lưu danh mục.');
    } finally {
      setSaving(false);
    }
  }

  // ==========================================
  // CHANGE CATEGORY STATUS
  // ==========================================

  function openStatusDialog(category) {
    setSuccess('');
    setStatusDialog({ ...category, error: '' });
  }

  async function handleChangeStatus() {
    if (!statusDialog || changingStatus) return;

    const category = statusDialog;
    const newStatus = category.status === 'ACTIVE' ? 'INACTIVE' : 'ACTIVE';

    setChangingStatus(true);
    setError('');
    setSuccess('');

    try {
      await changeCategoryStatus(category.categoryId, newStatus);
      setStatusDialog(null);
      setSuccess(
        newStatus === 'ACTIVE'
          ? `Đã kích hoạt danh mục "${category.categoryName}".`
          : `Đã ngưng hoạt động danh mục "${category.categoryName}".`
      );
      await loadCategories();
    } catch (e) {
      // Báo lỗi ngay trong hộp thoại (thông báo đầu trang bị hộp thoại che)
      setStatusDialog((current) =>
        current ? { ...current, error: e?.message || 'Không thể thay đổi trạng thái danh mục.' } : current
      );
    } finally {
      setChangingStatus(false);
    }
  }

  // Ràng buộc của danh mục đang mở trong hộp thoại đổi trạng thái (kiểm tra trước, khỏi đợi API báo 409)
  const isDeactivating = statusDialog?.status === 'ACTIVE';
  // Sản phẩm của danh mục + các danh mục con, cháu (sẽ bị ẩn khỏi gian hàng Online - ShopRepository chỉ lấy danh mục ACTIVE)
  const affectedProductCount = statusDialog ? getProductCount(statusDialog.categoryId) || 0 : 0;
  const statusDirectCount = statusDialog ? getDirectProductCount(statusDialog.categoryId) || 0 : 0;
  const activeChildrenCount = statusDialog
    ? (childrenOf.get(statusDialog.categoryId) || []).filter((c) => c.status === 'ACTIVE').length
    : 0;
  const statusParent = statusDialog?.parentId ? categories.find((c) => c.categoryId === statusDialog.parentId) : null;
  const isParentInactive = Boolean(statusDialog && !isDeactivating && statusParent && statusParent.status !== 'ACTIVE');
  const blockedByChildren = isDeactivating && activeChildrenCount > 0;
  const cannotConfirmStatus = blockedByChildren || isParentInactive;

  // ==========================================
  // TRANSFER PRODUCTS
  // ==========================================

  function showToast(message) {
    setToast({ open: true, message });
  }

  function expandAncestorsOf(categoryId) {
    const byId = new Map(categories.map((c) => [c.categoryId, c]));
    const ancestors = [];
    let cursor = byId.get(Number(categoryId))?.parentId;
    for (let i = 0; cursor && i < 100; i++) {
      ancestors.push(cursor);
      cursor = byId.get(cursor)?.parentId;
    }
    if (ancestors.length > 0) {
      setExpanded((prev) => {
        const next = new Set(prev);
        ancestors.forEach((id) => next.add(id));
        return next;
      });
    }
  }

  function highlightCategory(categoryId) {
    if (highlightTimerRef.current) clearTimeout(highlightTimerRef.current);
    setHighlightedCategoryId(Number(categoryId));
    highlightTimerRef.current = setTimeout(() => setHighlightedCategoryId(null), 3500);
  }

  async function loadDirectProductsForTransfer(categoryId, autoSelectAll) {
    try {
      const list = await getDirectCategoryProducts(categoryId);
      const products = Array.isArray(list) ? list : [];
      setTransferDialog((current) => {
        if (!current || current.category.categoryId !== categoryId) return current;
        return {
          ...current,
          products,
          selectedProductIds: autoSelectAll || products.length <= 1 ? products.map((p) => p.productId) : [],
          loadingProducts: false
        };
      });
    } catch (e) {
      setTransferDialog((current) =>
        current && current.category.categoryId === categoryId
          ? { ...current, loadingProducts: false, error: e?.message || 'Không thể tải danh sách sản phẩm.' }
          : current
      );
    }
  }

  function openTransferDialog(category, options = {}) {
    const allowOutsideBranch = Boolean(options.allowOutsideBranch);
    // Gợi ý sẵn danh mục con trực tiếp đầu tiên nhận được sản phẩm (đang hoạt động, không có con)
    const firstLeafChild = (childrenOf.get(category.categoryId) || []).find(isAssignableCategory);
    setTransferDialog({
      category,
      targetCategoryId: firstLeafChild ? String(firstLeafChild.categoryId) : '',
      allowOutsideBranch,
      products: [],
      selectedProductIds: [],
      loadingProducts: true,
      error: ''
    });
    loadDirectProductsForTransfer(category.categoryId, allowOutsideBranch);
  }

  function toggleTransferProduct(productId) {
    setTransferDialog((current) => {
      if (!current) return current;
      const exists = current.selectedProductIds.includes(productId);
      const next = exists
        ? current.selectedProductIds.filter((id) => id !== productId)
        : [...current.selectedProductIds, productId];
      return { ...current, selectedProductIds: next, error: '' };
    });
  }

  function toggleAllTransferProducts() {
    setTransferDialog((current) => {
      if (!current) return current;
      const allIds = current.products.map((p) => p.productId);
      const allSelected = allIds.length > 0 && current.selectedProductIds.length === allIds.length;
      return { ...current, selectedProductIds: allSelected ? [] : allIds, error: '' };
    });
  }

  async function handleTransferProducts() {
    if (
      !transferDialog?.category ||
      !transferDialog.targetCategoryId ||
      transferDialog.selectedProductIds.length === 0 ||
      transferring
    ) {
      return;
    }

    const sourceId = transferDialog.category.categoryId;
    const targetId = Number(transferDialog.targetCategoryId);
    const allowOutsideBranch = transferDialog.allowOutsideBranch;

    setTransferring(true);
    setError('');
    setSuccess('');

    try {
      const res = await transferProducts(sourceId, targetId, {
        productIds: transferDialog.selectedProductIds,
        allowOutsideBranch
      });
      const targetName =
        res?.targetCategoryName ||
        categories.find((c) => c.categoryId === targetId)?.categoryName ||
        '';
      const movedCount = res?.movedCount ?? transferDialog.selectedProductIds.length;
      const msg = `Đã chuyển ${movedCount} sản phẩm sang danh mục "${targetName}".`;

      setSuccess(msg);
      showToast(msg);
      expandAncestorsOf(targetId);
      highlightCategory(targetId);

      await loadCategories();

      if ((res?.remainingCount ?? 0) > 0) {
        setTransferDialog((current) =>
          current ? { ...current, loadingProducts: true, selectedProductIds: [], error: '' } : current
        );
        await loadDirectProductsForTransfer(sourceId, false);
      } else {
        setTransferDialog(null);
      }
    } catch (e) {
      // Báo lỗi ngay trong hộp thoại để người dùng chọn lại
      setTransferDialog((current) =>
        current ? { ...current, error: e?.message || 'Không thể chuyển sản phẩm sang danh mục khác.' } : current
      );
    } finally {
      setTransferring(false);
    }
  }

  const transferDescendants = transferDialog ? descendantIds(categories, transferDialog.category.categoryId) : new Set();
  const transferIsParent = Boolean(
    transferDialog && (childrenOf.get(transferDialog.category.categoryId) || []).length > 0
  );
  // Chuyển SP kẹt ở danh mục cha -> chỉ cho chọn danh mục con/cháu trong nhánh đó.
  // Chuyển trước khi ngưng hoạt động -> cho chọn mọi danh mục lá đang hoạt động khác.
  const transferTargets = transferDialog
    ? treeCategories.filter((c) => {
        if (!isAssignableCategory(c) || c.categoryId === transferDialog.category.categoryId) return false;
        if (!transferDialog.allowOutsideBranch && transferIsParent) {
          return transferDescendants.has(c.categoryId);
        }
        return true;
      })
    : [];

  const transferTargetIds = new Set(transferTargets.map((c) => String(c.categoryId)));
  const transferTreeCategories = (() => {
    const byId = new Map(categories.map((c) => [String(c.categoryId), c]));
    const keep = new Map();
    transferTargets.forEach((c) => {
      let cursor = c;
      for (let depth = 0; cursor && depth < 50 && !keep.has(String(cursor.categoryId)); depth++) {
        keep.set(String(cursor.categoryId), cursor);
        cursor = cursor.parentId ? byId.get(String(cursor.parentId)) : null;
      }
    });
    return [...keep.values()];
  })();

  // ==========================================
  // ACTION MENU
  // ==========================================

  function openActionMenu(event, category) {
    setMenuAnchor(event.currentTarget);
    setMenuCategory(category);
  }

  function closeActionMenu() {
    setMenuAnchor(null);
    setMenuCategory(null);
  }

  // ==========================================
  // RENDER
  // ==========================================

  return (
    <Box sx={{ maxWidth: 1440, mx: 'auto', pb: 6, color: C.text }}>
      {/* PAGE HEADER */}
      <Box
        sx={{
          display: 'flex',
          justifyContent: 'space-between',
          alignItems: 'center',
          flexWrap: 'wrap',
          gap: 2,
          mb: 3.5
        }}
      >
        <Box>
          <Typography
            variant="h3"
            sx={{
              ...pageTitleSx,
              color: '#0F172A'
            }}
          >
            Danh mục sản phẩm
          </Typography>
          {/* Bỏ dòng mô tả nhỏ dưới tiêu đề trang cho gọn */}
        </Box>

        <Button
          startIcon={<PlusOutlined />}
          onClick={() => openCreateDialog()}
          sx={primaryButtonSx}
        >
          Thêm danh mục
        </Button>
      </Box>

      {/* MESSAGES */}
      {error && (
        <Alert
          severity="error"
          onClose={() => setError('')}
          sx={{ mb: 2.5, borderRadius: 2.5, fontSize: 13.5, fontWeight: 600 }}
        >
          {error}
        </Alert>
      )}

      {/* Thông báo thành công tự tắt sau 4 giây (thanh thời gian ở đáy, rê chuột để tạm dừng) */}
      {success && (
        <AutoDismissAlert severity="success" onClose={() => setSuccess('')} sx={{ mb: 2.5, borderRadius: 2.5, fontSize: 13.5, fontWeight: 600 }}>
          {success}
        </AutoDismissAlert>
      )}

      {/* THẺ TRẠNG THÁI kiêm bộ lọc trạng thái (giống trang Danh sách sản phẩm): Tất cả → Đang hoạt động → Đã ngưng */}
      <Box
        role="group"
        aria-label="Lọc theo trạng thái danh mục"
        sx={{ display: 'grid', gridTemplateColumns: { xs: '1fr', md: 'repeat(3, minmax(0, 1fr))' }, gap: 1.5, mb: 2.5 }}
      >
        {STATUS_TABS.map((tab) => (
          <StatusCard
            key={tab.key}
            tab={tab}
            count={statusCounts[tab.key]}
            total={statusCounts.ALL}
            selected={statusFilter === tab.key}
            loading={loading}
            noun="danh mục"
            onClick={() => handleFilterChange(tab.key)}
          />
        ))}
      </Box>

      {/* SEARCH AND FILTER */}
      <Box
        sx={{
          mb: 3,
          display: 'grid',
          gridTemplateColumns: {
            xs: '1fr',
            sm: 'minmax(200px, 1.8fr) 220px auto'
          },
          gap: { xs: 1.5, lg: 2 },
          alignItems: 'flex-end'
        }}
      >
        <Box sx={{ minWidth: 0 }}>
          <Typography sx={{ fontSize: 13, fontWeight: 600, color: C.text, mb: 0.75 }}>
            Tìm kiếm danh mục
          </Typography>
          <TextField
            fullWidth
            size="small"
            value={search}
            onChange={(event) => handleSearchChange(event.target.value)}
            placeholder="Tìm theo tên danh mục hoặc mô tả..."
            InputProps={{
              startAdornment: (
                <InputAdornment position="start">
                  <SearchOutlined style={{ color: '#94A3B8', fontSize: 16 }} />
                </InputAdornment>
              )
            }}
            sx={{
              '& .MuiOutlinedInput-root': {
                bgcolor: C.surface,
                borderRadius: 2.5,
                height: 44,
                fontSize: 13.5,
                '& fieldset': { borderColor: C.border },
                '&:hover fieldset': { borderColor: C.cyan },
                '&.Mui-focused fieldset': { borderColor: C.cyan }
              }
            }}
          />
        </Box>

        <Box sx={{ minWidth: 0 }}>
          <Typography sx={{ fontSize: 13, fontWeight: 600, color: C.text, mb: 0.75 }}>
            Đối tượng
          </Typography>
          <Select
            fullWidth
            size="small"
            value={targetFilter}
            onChange={(event) => handleTargetFilterChange(event.target.value)}
            sx={selectSx}
          >
            <MenuItem value="ALL">Tất cả đối tượng</MenuItem>
            {TARGET_GROUPS.map((item) => (
              <MenuItem key={item.value} value={item.value}>
                {item.label}
              </MenuItem>
            ))}
            {customTargets.map((value) => (
              <MenuItem key={value} value={value}>
                {value}
              </MenuItem>
            ))}
            <MenuItem value="NONE">Không áp dụng</MenuItem>
          </Select>
        </Box>

        <FilterResetButton
          onClick={() => {
            setSearch('');
            setTargetFilter('ALL');
            setPage(1);
          }}
        />
      </Box>

      {/* ─── KHỐI BẢNG DANH MỤC ─── */}
      <CategoryTable
        loading={loading}
        categories={categories}
        filteredCategories={filteredCategories}
        paginatedCategories={paginatedCategories}
        getProductCount={getProductCount}
        isExpanded={isExpanded}
        isFiltering={isFiltering}
        toggleExpanded={toggleExpanded}
        highlightedCategoryId={highlightedCategoryId}
        setViewCategory={setViewCategory}
        openEditDialog={openEditDialog}
        openActionMenu={openActionMenu}
        currentPage={currentPage}
        pageCount={pageCount}
        setPage={setPage}
      />

      {/* ACTION MENU */}
      <CategoryActionMenu
        menuAnchor={menuAnchor}
        menuCategory={menuCategory}
        closeActionMenu={closeActionMenu}
        getDirectProductCount={getDirectProductCount}
        openCreateDialog={openCreateDialog}
        openTransferDialog={openTransferDialog}
        openStatusDialog={openStatusDialog}
      />

      {/* VIEW CATEGORY DIALOG */}
      <CategoryDetailDialog
        viewCategory={viewCategory}
        setViewCategory={setViewCategory}
        childrenOf={childrenOf}
        pathNameOf={pathNameOf}
        getProductCount={getProductCount}
        openEditDialog={openEditDialog}
      />

      {/* ADD / EDIT CATEGORY DIALOG */}
      <CategoryFormDialog
        dialog={dialog}
        closeDialog={closeDialog}
        handleSubmit={handleSubmit}
        form={form}
        setForm={setForm}
        formError={formError}
        saving={saving}
        parentOptions={parentOptions}
        changeHierarchy={changeHierarchy}
        targetOther={targetOther}
        setTargetOther={setTargetOther}
        customTargets={customTargets}
        customTargetCount={customTargetCount}
      />

      {/* CHANGE STATUS CONFIRMATION */}
      <CategoryStatusDialog
        statusDialog={statusDialog}
        setStatusDialog={setStatusDialog}
        changingStatus={changingStatus}
        handleChangeStatus={handleChangeStatus}
        isDeactivating={isDeactivating}
        blockedByChildren={blockedByChildren}
        activeChildrenCount={activeChildrenCount}
        affectedProductCount={affectedProductCount}
        statusDirectCount={statusDirectCount}
        isParentInactive={isParentInactive}
        statusParent={statusParent}
        cannotConfirmStatus={cannotConfirmStatus}
        openTransferDialog={openTransferDialog}
      />

      {/* TRANSFER PRODUCTS DIALOG */}
      <TransferProductsDialog
        transferDialog={transferDialog}
        setTransferDialog={setTransferDialog}
        transferring={transferring}
        handleTransferProducts={handleTransferProducts}
        toggleTransferProduct={toggleTransferProduct}
        toggleAllTransferProducts={toggleAllTransferProducts}
        transferTargets={transferTargets}
        transferTargetIds={transferTargetIds}
        transferTreeCategories={transferTreeCategories}
        transferIsParent={transferIsParent}
        pathNameOf={pathNameOf}
      />

      <Snackbar
        open={toast.open}
        autoHideDuration={4500}
        onClose={() => setToast((prev) => ({ ...prev, open: false }))}
        anchorOrigin={{ vertical: 'bottom', horizontal: 'right' }}
      >
        <Alert
          severity="success"
          variant="filled"
          onClose={() => setToast((prev) => ({ ...prev, open: false }))}
          sx={{ borderRadius: 2.5, fontWeight: 600, fontSize: 13.5 }}
        >
          {toast.message}
        </Alert>
      </Snackbar>
    </Box>
  );
}
