import { useCallback, useEffect, useMemo, useState } from 'react';

import { useNavigate, useSearchParams } from 'react-router-dom';

import {
  Alert,
  Avatar,
  Box,
  Button,
  CircularProgress,
  Dialog,
  DialogActions,
  DialogContent,
  DialogContentText,
  DialogTitle,
  IconButton,
  InputAdornment,
  ListItemIcon,
  Menu,
  Snackbar,
  Stack,
  Table,
  TableBody,
  TableCell,
  TableContainer,
  TableHead,
  TableRow,
  TextField,
  Tooltip,
  Typography,
  MenuItem
} from '@mui/material';
import { Pager } from 'features/account/components/Blocks';

import {
  AppstoreOutlined,
  EditOutlined,
  EllipsisOutlined,
  InboxOutlined,
  EyeInvisibleOutlined,
  EyeOutlined,
  GlobalOutlined,
  FileExcelOutlined,
  PlusOutlined,
  SearchOutlined,
  ShopOutlined
} from '@ant-design/icons';

import { getProducts, changeProductStatus, setProductOnline } from '../../services/productService';

import { getCategories, sortCategoriesAsTree } from '../../services/categoryService';
import CategoryTreeSelect from 'components/CategoryTreeSelect';
import StatusCard from 'components/StatusCard';
import { PAGE_TYPE, pageSubtitleSx, pageTitleSx } from 'themes/pageType';
import { primaryButtonSx, outlineButtonSx } from '../shippingaddress/theme';
import ProductExcelDialog from './ProductExcelDialog';
import { useAuth } from 'features/auth/AuthProvider';

// Vai trò được vào màn Kho (khớp RequireAuth roles={['OWNER', 'FAMILY_MEMBER']} của /warehouse trong routes/index.jsx)
const WAREHOUSE_ROLES = ['OWNER', 'FAMILY_MEMBER'];
const INVENTORY_PATH = '/warehouse/inventory';

const C = {
  text: '#1E293B',
  muted: '#64748B',
  subtle: '#94A3B8',
  border: '#E2E8F0',
  borderLight: '#F1F5F9',
  surface: '#FFFFFF',
  cyan: '#8EECF5',
  cyanHover: '#76E5EF',
  cyanText: '#0E7490',
  cream: '#FFF7AE',
  creamHover: '#FFF294',
  creamText: '#713F12'
};

const PAGE_SIZE = 8;

const chipSx = (bg, color) => ({
  display: 'inline-flex',
  alignItems: 'center',
  px: 1.5,
  py: 0.35,
  borderRadius: 1.75,
  fontSize: 13,
  fontWeight: 600,
  bgcolor: bg,
  color
});

// Thẻ trạng thái kiêm tab lọc (components/StatusCard): icon + nhãn + số lớn + thanh tỷ lệ.
// Màu khớp chip trạng thái trong bảng (Đang bán xanh, Đã ẩn xám) để người dùng nối thẻ với dòng.
const STATUS_TABS = [
  { key: 'ALL', label: 'Tất cả sản phẩm', Icon: AppstoreOutlined, tint: '#EEF2F6', color: '#0F172A', bar: 'rgba(15,23,42,0.25)' },
  { key: 'ACTIVE', label: 'Đang bán', Icon: ShopOutlined, tint: '#E7F6F1', color: '#168B70', bar: '#168B70' },
  // Hết hàng = sản phẩm đang bán không còn biến thể nào có hàng (tồn = 0): gồm đã bán hết (OUT) và chưa nhập lần nào (NEW)
  { key: 'OUT_OF_STOCK', label: 'Hết hàng', Icon: InboxOutlined, tint: '#FEF2F2', color: '#DC2626', bar: '#DC2626' },
  { key: 'INACTIVE', label: 'Đã ẩn', Icon: EyeInvisibleOutlined, tint: '#F0F2F4', color: '#75869F', bar: '#75869F' }
];

// Số hàng đang giữ cho đơn chưa giao = tồn − có thể bán (chặn ≥ 0)
function heldQuantity(product) {
  const total = Number(product.totalStock ?? 0);
  const sellable = Number(product.sellableStock ?? total);
  return Math.max(total - sellable, 0);
}

function formatPrice(price) {
  if (price === null || price === undefined) {
    return '—';
  }

  const value = Number(price);

  if (!Number.isFinite(value)) {
    return '—';
  }

  return `${value.toLocaleString('vi-VN')} ₫`;
}

function displayPrice(product) {
  const { minPrice, maxPrice } = product;

  if (minPrice == null) {
    return '—';
  }

  if (maxPrice == null || Number(minPrice) === Number(maxPrice)) {
    return formatPrice(minPrice);
  }

  return `${formatPrice(minPrice)} - ${formatPrice(maxPrice)}`;
}

function isOnlineProduct(product) {
  return product.status === 'ACTIVE' && Number(product.onlineVariantCount || 0) > 0;
}

// Trạng thái tồn theo từng biến thể đang hoạt động (backend tính):
// - hết hàng   = tồn 0 và đã từng có hàng (có dòng thẻ kho)
// - chưa nhập  = tồn 0 và chưa từng có biến động kho nào
// - sắp hết    = có thể bán (tồn − đang giữ) ≤ ngưỡng tối thiểu (chưa đặt ngưỡng thì mặc định 5)
// Sản phẩm lấy mức nặng nhất: OUT (mọi biến thể đều không còn hàng) > LOW > INFO (chỉ có biến thể chưa nhập);
// NEW = mọi biến thể đều chưa nhập hàng.
function stockAlert(product) {
  const active = Number(product.activeVariantCount || 0);
  const out = Number(product.outOfStockVariantCount || 0);
  const low = Number(product.lowStockVariantCount || 0);
  const never = Number(product.neverStockedVariantCount || 0);

  if (product.status !== 'ACTIVE' || active === 0) return null;
  if (never === active) return { level: 'NEW', label: 'Chưa nhập hàng lần nào' };

  const parts = [];
  if (out > 0) parts.push(`${out} hết`);
  if (low > 0) parts.push(`${low} sắp hết`);
  if (never > 0) parts.push(`${never} chưa nhập`);
  const detail = active > 1 ? ` (${active} biến thể: ${parts.join(' · ')})` : '';

  if (out + never === active) return { level: 'OUT', label: `Hết hàng${detail}` };
  if (out > 0 || low > 0) return { level: 'LOW', label: `Sắp hết${detail}` };
  if (never > 0) return { level: 'INFO', label: `${never}/${active} biến thể chưa nhập hàng` };
  return null;
}

// Bỏ dấu tiếng Việt để tìm "ao thun" ra "Áo thun"
function normalizeText(value) {
  return String(value ?? '')
    .normalize('NFD')
    .replace(/[̀-ͯ]/g, '')
    .replace(/đ/g, 'd')
    .replace(/Đ/g, 'D')
    .toLowerCase()
    .trim();
}

function normalizeCategories(response) {
  if (Array.isArray(response)) {
    return response;
  }

  if (Array.isArray(response?.content)) {
    return response.content;
  }

  if (Array.isArray(response?.data)) {
    return response.data;
  }

  return [];
}

// Nhớ trạng thái danh sách sản phẩm trong phiên làm việc (đóng tab thì mất)
const LIST_STATE_KEY = 'thors:product-list';
function readListState() {
  try {
    const value = JSON.parse(sessionStorage.getItem(LIST_STATE_KEY));
    return value && typeof value === 'object' ? value : {};
  } catch {
    return {};
  }
}

export default function ProductPage() {
  const navigate = useNavigate();

  // ==========================================
  // STATES - DATA
  // ==========================================

  const [products, setProducts] = useState([]);
  const [categories, setCategories] = useState([]);

  const [loading, setLoading] = useState(true);
  const [error, setError] = useState('');
  // Lỗi của hộp thoại ẩn/hiện sản phẩm hoặc bật/tắt bán online: chỉ hiện trong hộp thoại, đóng là xoá
  const [dialogError, setDialogError] = useState('');
  const [success, setSuccess] = useState('');
  const [loadedAt, setLoadedAt] = useState(null);

  // ==========================================
  // STATES - SEARCH AND FILTER
  // ==========================================

  // Link từ trang khác có thể mở sẵn tab và ô tìm kiếm, ví dụ /products?tab=INACTIVE&q=%2393 (Kho → phiếu đặt hàng).
  // Không có link thì tab, ô tìm, danh mục và trang đang xem được nhớ lại (sessionStorage) để khi vào chi tiết / sửa
  // sản phẩm rồi bấm "Quay lại danh sách sản phẩm" thì về đúng trang chứa sản phẩm đó.
  const [searchParams, setSearchParams] = useSearchParams();
  const { account } = useAuth() ?? {};
  const canSeeWarehouse = WAREHOUSE_ROLES.includes(account?.role);
  const legacyLowStockLink = searchParams.get('tab') === 'LOW_STOCK';
  const [saved] = useState(() => {
    const tab = searchParams.get('tab');
    const q = searchParams.get('q');
    const validTab = ['ACTIVE', 'INACTIVE', 'ONLINE', 'OUT_OF_STOCK', 'ALL'].includes(tab);
    if (validTab || q) return { activeTab: validTab ? tab : 'ACTIVE', search: q || '' };
    const stored = readListState();
    // Tab "Cần nhập hàng" đã bỏ (theo dõi sắp hết ở Kho › Tồn kho): trạng thái cũ còn lưu thì về "Đang bán"
    return stored.activeTab === 'LOW_STOCK' ? { ...stored, activeTab: 'ACTIVE' } : stored;
  });

  // Link cũ /products?tab=LOW_STOCK -> sang Kho › Tồn kho, lọc sắp hết
  useEffect(() => {
    if (legacyLowStockLink) navigate(`${INVENTORY_PATH}?state=low`, { replace: true });
  }, [legacyLowStockLink, navigate]);

  const [activeTab, setActiveTab] = useState(saved.activeTab ?? 'ACTIVE');
  const [search, setSearch] = useState(saved.search ?? '');
  const [categoryFilter, setCategoryFilter] = useState(saved.categoryFilter ?? 'ALL');

  // ==========================================
  // STATES - PAGINATION
  // ==========================================

  const [page, setPage] = useState(saved.page ?? 1);

  useEffect(() => {
    try {
      sessionStorage.setItem(LIST_STATE_KEY, JSON.stringify({ activeTab, search, categoryFilter, page }));
    } catch {
      // trình duyệt chặn sessionStorage thì thôi, không nhớ trang
    }
  }, [activeTab, search, categoryFilter, page]);

  // Menu "⋯" của từng dòng (ẩn/hiện sản phẩm, bật/tắt bán online)
  const [menuAnchor, setMenuAnchor] = useState(null);
  const [menuProduct, setMenuProduct] = useState(null);

  // ==========================================
  // STATES - CHANGE PRODUCT STATUS / ONLINE
  // ==========================================

  const [statusDialogProduct, setStatusDialogProduct] = useState(null);
  const [statusSaving, setStatusSaving] = useState(false);
  const [onlineDialogProduct, setOnlineDialogProduct] = useState(null);
  const [onlineSaving, setOnlineSaving] = useState(false);
  const [excelDialogOpen, setExcelDialogOpen] = useState(false);

  // Không xóa sản phẩm từ danh sách: sản phẩm ngừng bán thì chuyển sang "Đã ẩn" để giữ lịch sử
  const busy = statusSaving || onlineSaving;

  // ==========================================
  // LOAD PRODUCTS
  // ==========================================

  const loadProducts = useCallback(async ({ silent = false } = {}) => {
    try {
      if (!silent) setLoading(true);
      setError('');

      const data = await getProducts();

      if (!Array.isArray(data)) {
        throw new Error('Dữ liệu sản phẩm trả về không hợp lệ.');
      }

      setProducts(data);
      setLoadedAt(new Date());
    } catch (err) {
      setError(err?.message || 'Không thể tải danh sách sản phẩm. Vui lòng thử lại.');
    } finally {
      if (!silent) setLoading(false);
    }
  }, []);

  // ==========================================
  // LOAD CATEGORIES
  // ==========================================

  const loadCategories = useCallback(async () => {
    try {
      const response = await getCategories();
      setCategories(sortCategoriesAsTree(normalizeCategories(response)));
    } catch (err) {
      setError(err?.message || 'Không thể tải danh mục sản phẩm.');
    }
  }, []);

  useEffect(() => {
    loadProducts();
    loadCategories();
  }, [loadProducts, loadCategories]);

  // ==========================================
  // STATISTICS
  // ==========================================

  const tabMatchers = useMemo(
    () => ({
      ACTIVE: (product) => product.status === 'ACTIVE',
      INACTIVE: (product) => product.status === 'INACTIVE',
      ONLINE: isOnlineProduct,
      OUT_OF_STOCK: (product) => ['OUT', 'NEW'].includes(stockAlert(product)?.level),
      ALL: () => true
    }),
    []
  );

  const tabCounts = useMemo(() => {
    const counts = {};
    Object.entries(tabMatchers).forEach(([key, match]) => {
      counts[key] = products.filter(match).length;
    });
    return counts;
  }, [products, tabMatchers]);

  // ==========================================
  // SEARCH AND FILTER
  // ==========================================

  // categoryId (chuỗi) -> id danh mục cha (để lọc theo nhánh nhiều cấp)
  const categoryParentMap = useMemo(
    () => new Map(categories.filter((c) => c.parentId).map((c) => [String(c.categoryId), c.parentId])),
    [categories]
  );

  // Sản phẩm thuộc danh mục đang lọc hoặc bất kỳ danh mục con / cháu nào của nó
  const inCategoryBranch = (categoryId, branchId) => {
    let cursor = String(categoryId ?? '');
    for (let depth = 0; cursor && depth < 50; depth++) {
      if (cursor === branchId) return true;
      cursor = String(categoryParentMap.get(cursor) ?? '');
    }
    return false;
  };

  const filteredProducts = useMemo(() => {
    const keyword = normalizeText(search);
    // "#12" hoặc "12": khớp đúng mã sản phẩm (không khớp 112, 120...)
    const idMatch = keyword.match(/^#?(\d+)$/);
    const matchTab = tabMatchers[activeTab] ?? tabMatchers.ALL;

    const matched = products.filter((product) => {
      const matchesSearch =
        !keyword ||
        (idMatch && String(product.productId) === idMatch[1]) ||
        normalizeText(product.productName).includes(keyword) ||
        normalizeText(product.sku).includes(keyword) ||
        normalizeText(product.searchText).includes(keyword);

      // Lọc theo danh mục cha thì lấy cả sản phẩm của các danh mục con, cháu…
      const matchesCategory = categoryFilter === 'ALL' || inCategoryBranch(product.categoryId, categoryFilter);

      return matchesSearch && matchesCategory && matchTab(product);
    });

    // Thẻ "Đang bán": sản phẩm có hàng đang giữ cho đơn chưa giao lên đầu (giữ nhiều trước) để dễ nhận ra;
    // sản phẩm không bị giữ giữ nguyên thứ tự cũ (sort ổn định)
    if (activeTab === 'ACTIVE') {
      const held = (product) => heldQuantity(product);
      return [...matched].sort((a, b) => held(b) - held(a));
    }
    return matched;
  }, [products, search, categoryFilter, activeTab, tabMatchers, categoryParentMap]);

  // ==========================================
  // PAGINATION
  // ==========================================

  const pageCount = Math.max(1, Math.ceil(filteredProducts.length / PAGE_SIZE));
  const currentPage = Math.min(page, pageCount);

  const paginatedProducts = useMemo(() => {
    const start = (currentPage - 1) * PAGE_SIZE;
    return filteredProducts.slice(start, start + PAGE_SIZE);
  }, [filteredProducts, currentPage]);

  function resetPage() {
    setPage(1);
  }

  function changeTab(value) {
    if (busy) return;
    setActiveTab(value);
    resetPage();
  }

  // Bỏ lọc: xoá từ khoá / danh mục; giữ nguyên tab trạng thái, về trang 1 (sessionStorage tự cập nhật theo state)
  const hasFilters = Boolean(search.trim()) || categoryFilter !== 'ALL';
  // Vào trang bằng link có ?q= thì bỏ luôn tham số trên URL, để tải lại trang không áp lại từ khoá cũ
  function dropUrlQuery() {
    if (searchParams.has('q')) setSearchParams({}, { replace: true });
  }
  // Nút "Bỏ lọc" cạnh ô danh mục: xoá cả từ khoá lẫn danh mục, giữ nguyên thẻ trạng thái đang chọn
  function clearAllFilters() {
    setSearch('');
    setCategoryFilter('ALL');
    dropUrlQuery();
    resetPage();
  }


  // ==========================================
  // NAVIGATION
  // ==========================================

  function viewProduct(productId) {
    if (busy) return;
    navigate(`/products/${productId}`);
  }

  // ==========================================
  // CHANGE PRODUCT STATUS
  // ==========================================

  function openStatusDialog(product) {
    if (busy || !product) return;

    setError('');
    setSuccess('');
    setStatusDialogProduct(product);
  }

  function closeStatusDialog() {
    if (statusSaving) return;
    setStatusDialogProduct(null);
    setDialogError('');
  }

  async function confirmChangeProductStatus() {
    if (!statusDialogProduct || statusSaving) return;

    const productId = statusDialogProduct.productId;
    const currentStatus = statusDialogProduct.status;
    const newStatus = currentStatus === 'ACTIVE' ? 'INACTIVE' : 'ACTIVE';

    try {
      setStatusSaving(true);
      setError('');
      setSuccess('');

      await changeProductStatus(productId, newStatus);

      setProducts((previous) => previous.map((product) => (product.productId === productId ? { ...product, status: newStatus } : product)));

      setStatusDialogProduct(null);
      setSuccess(newStatus === 'ACTIVE' ? 'Đã kích hoạt sản phẩm thành công.' : 'Đã ẩn sản phẩm thành công.');

      await loadProducts({ silent: true });
    } catch (err) {
      // Giữ hộp thoại mở và báo lỗi ngay trong đó (biết rõ là sản phẩm nào), không đẩy lên đầu trang
      setDialogError(err?.message || 'Không thể đổi trạng thái sản phẩm. Vui lòng thử lại.');
    } finally {
      setStatusSaving(false);
    }
  }

  // ==========================================
  // BÁN ONLINE (bật/tắt cho mọi biến thể đang hoạt động)
  // ==========================================

  function openOnlineDialog(product) {
    if (busy || !product) return;

    setError('');
    setSuccess('');
    setOnlineDialogProduct(product);
  }

  function closeOnlineDialog() {
    if (onlineSaving) return;
    setOnlineDialogProduct(null);
    setDialogError('');
  }

  async function confirmToggleOnline() {
    if (!onlineDialogProduct || onlineSaving) return;

    const product = onlineDialogProduct;
    const enable = !isOnlineProduct(product);

    try {
      setOnlineSaving(true);
      setError('');
      setSuccess('');

      const result = await setProductOnline(product.productId, enable);

      setProducts((previous) =>
        previous.map((item) =>
          item.productId === product.productId ? { ...item, onlineVariantCount: Number(result?.onlineVariantCount ?? 0) } : item
        )
      );

      setOnlineDialogProduct(null);
      setSuccess(
        enable
          ? `Đã bật bán online cho "${product.productName}" (${result?.onlineVariantCount ?? 0}/${result?.variantCount ?? 0} biến thể).`
          : `Đã tắt bán online cho "${product.productName}".`
      );
    } catch (err) {
      setDialogError(err?.message || 'Không thể đổi trạng thái bán online. Vui lòng thử lại.');
    } finally {
      setOnlineSaving(false);
    }
  }

  // ==========================================
  // RENDER
  // ==========================================

  const onlineTarget = onlineDialogProduct;
  const enablingOnline = onlineTarget ? !isOnlineProduct(onlineTarget) : false;

  return (
    <Box sx={{ maxWidth: 1440, mx: 'auto', pb: 6, color: C.text }}>
      {/* HEADER */}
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
            Danh sách sản phẩm
          </Typography>
          <Typography sx={{ ...pageSubtitleSx, color: C.muted, mt: 0.5 }}>
            Quản lý tồn kho, giá bán và trạng thái mở bán online cho các sản phẩm
          </Typography>
        </Box>

        <Stack direction="row" spacing={1.5} alignItems="center">

          <Button startIcon={<FileExcelOutlined />} disabled={busy} onClick={() => setExcelDialogOpen(true)} sx={outlineButtonSx}>
            Nhập từ Excel
          </Button>

          <Button startIcon={<PlusOutlined />} disabled={busy} onClick={() => navigate('/products/add')} sx={primaryButtonSx}>
            Thêm sản phẩm
          </Button>
        </Stack>
      </Box>

      {/* ERROR MESSAGE */}
      {error && (
        <Alert severity="error" sx={{ mb: 2.5, borderRadius: 2.5, fontSize: 13.5, fontWeight: 600 }} onClose={() => setError('')}>
          {error}
        </Alert>
      )}

      {/* SUCCESS MESSAGE — nổi ở góc dưới, tự ẩn, không làm bảng bị đẩy xuống */}
      <Snackbar
        open={Boolean(success)}
        autoHideDuration={3500}
        onClose={(_, reason) => {
          if (reason !== 'clickaway') setSuccess('');
        }}
        anchorOrigin={{ vertical: 'bottom', horizontal: 'right' }}
      >
        <Alert
          severity="success"
          variant="filled"
          onClose={() => setSuccess('')}
          sx={{ borderRadius: 2.5, fontSize: 13.5, fontWeight: 600, bgcolor: '#168B70', boxShadow: '0 8px 24px rgba(15,23,42,0.18)' }}
        >
          {success}
        </Alert>
      </Snackbar>

      {/* QUICK FILTER TABS (chỉ trạng thái kinh doanh; theo dõi sắp hết / nhập hàng ở Kho › Tồn kho)
          Dạng thẻ trạng thái: Tất cả → Đang bán → Đã ẩn, mỗi thẻ có số, % so với tổng và thanh tỷ lệ */}
      <Box
        role="group"
        aria-label="Lọc theo trạng thái kinh doanh"
        sx={{ display: 'grid', gridTemplateColumns: { xs: '1fr', sm: 'repeat(2, minmax(0, 1fr))', md: 'repeat(4, minmax(0, 1fr))' }, gap: 1.5, mb: 2.5 }}
      >
        {STATUS_TABS.map((tab) => (
          <StatusCard
            key={tab.key}
            tab={tab}
            count={tabCounts[tab.key] ?? 0}
            total={tabCounts.ALL ?? 0}
            selected={activeTab === tab.key}
            loading={loading}
            disabled={busy}
            noun="sản phẩm"
            onClick={() => changeTab(tab.key)}
          />
        ))}
      </Box>

      {/* TÌM KIẾM + DANH MỤC trên một hàng (trạng thái lọc bằng các tab phía trên) */}
      <Box
        sx={{
          mb: 2.5,
          display: 'grid',
          gridTemplateColumns: { xs: '1fr', md: 'minmax(240px, 1fr) 260px auto' },
          gap: 1.5,
          alignItems: 'center'
        }}
      >
        <TextField
          fullWidth
          size="small"
          disabled={busy}
          // Vẫn tìm được theo mã #ID, mã vạch, size, màu — chỉ gợi ý 2 cách hay dùng nhất
          placeholder="Tìm theo tên sản phẩm hoặc mã vạch..."
          value={search}
          onChange={(event) => {
            setSearch(event.target.value);
            resetPage();
          }}
          slotProps={{
            input: {
              startAdornment: (
                <InputAdornment position="start">
                  <SearchOutlined style={{ color: '#94A3B8', fontSize: 16 }} />
                </InputAdornment>
              )
            }
          }}
          sx={{
            '& .MuiOutlinedInput-root': {
              bgcolor: C.surface,
              borderRadius: 2.5,
              height: 42,
              fontSize: 13.5,
              '& fieldset': { borderColor: C.border },
              '&:hover fieldset': { borderColor: C.cyan },
              '&.Mui-focused fieldset': { borderColor: C.cyan }
            }
          }}
        />

        {/* Cây danh mục giống ô danh mục ở trang khách: bấm tên để lọc, bấm mũi tên để xem danh mục con */}
        <CategoryTreeSelect
          categories={categories}
          disabled={busy}
          value={categoryFilter === 'ALL' ? '' : categoryFilter}
          onChange={(id) => {
            setCategoryFilter(id || 'ALL');
            resetPage();
          }}
          height={42}
          sx={{ width: '100%', minWidth: 0, bgcolor: C.surface, borderColor: C.border, borderRadius: 2.5, '&:hover': { borderColor: C.cyan } }}
        />

        {/* Bỏ lọc: luôn ở cạnh ô danh mục (không làm hàng xê dịch), mờ đi khi chưa lọc gì */}
        <Button
          disabled={busy || !hasFilters}
          onClick={clearAllFilters}
          sx={{
            height: 42,
            px: 2,
            borderRadius: 2.5,
            textTransform: 'none',
            fontSize: 13.5,
            fontWeight: 700,
            whiteSpace: 'nowrap',
            color: C.text,
            bgcolor: C.surface,
            border: `1px solid ${C.border}`,
            '&:hover': { bgcolor: C.borderLight, borderColor: '#CBD5E1' },
            '&.Mui-disabled': { color: C.subtle, bgcolor: C.surface, borderColor: C.border }
          }}
        >
          Bỏ lọc
        </Button>
      </Box>

      {/* ─── KHỐI BẢNG DANH SÁCH SẢN PHẨM ─── */}
      <Box
        sx={{
          bgcolor: C.surface,
          borderRadius: 3.5,
          border: `1px solid ${C.border}`,
          boxShadow: '0 1px 3px rgba(0,0,0,0.02)',
          overflow: 'hidden'
        }}
      >
        <TableContainer sx={{ overflowX: 'auto' }}>
          <Table
            sx={{
              minWidth: 990,
              // Cố định độ rộng cột: đổi tab / ẩn / bật online không làm bảng xê dịch
              tableLayout: 'fixed',
              '& th': {
                bgcolor: C.surface,
                color: C.muted,
                fontSize: PAGE_TYPE.th,
                fontWeight: 700,
                textTransform: 'uppercase',
                letterSpacing: 0.5,
                py: 1.75,
                borderBottom: `1px solid ${C.borderLight}`
              },
              '& td': {
                borderColor: C.borderLight,
                py: 2,
                fontSize: PAGE_TYPE.td,
                color: C.text
              }
            }}
          >
            {/* TABLE HEADER */}
            <TableHead>
              <TableRow>
                <TableCell align="center" sx={{ width: 64, pl: 2 }}>
                  STT
                </TableCell>
                <TableCell sx={{ pl: 3 }}>SẢN PHẨM</TableCell>
                <TableCell align="center" sx={{ width: 110 }}>
                  BIẾN THỂ
                </TableCell>
                {/* Cột số căn giữa (giống cột Biến thể) */}
                <TableCell align="center" sx={{ width: 200 }}>
                  GIÁ BÁN
                </TableCell>
                <TableCell align="center" sx={{ width: 120 }}>
                  TỒN KHO
                </TableCell>
                <TableCell align="center" sx={{ width: 130 }}>
                  CÓ THỂ BÁN
                </TableCell>
                <TableCell sx={{ width: 190 }}>TRẠNG THÁI</TableCell>
                <TableCell align="right" sx={{ pr: 3, width: 110 }}>
                  THAO TÁC
                </TableCell>
              </TableRow>
            </TableHead>

            {/* TABLE BODY */}
            <TableBody>
              {loading && (
                <TableRow>
                  <TableCell colSpan={8} align="center" sx={{ py: 6 }}>
                    <Stack alignItems="center" spacing={1.5}>
                      <CircularProgress size={32} sx={{ color: C.cyan }} />
                      <Typography fontSize={13.5} color={C.muted}>
                        Đang tải danh sách sản phẩm...
                      </Typography>
                    </Stack>
                  </TableCell>
                </TableRow>
              )}

              {!loading &&
                paginatedProducts.map((product, index) => {
                  const isActive = product.status === 'ACTIVE';
                  const isOnline = isOnlineProduct(product);
                  const alert = stockAlert(product);
                  const totalStock = Number(product.totalStock ?? 0);
                  const sellable = Number(product.sellableStock ?? totalStock);
                  const onlineCount = Number(product.onlineVariantCount ?? 0);
                  const activeVariants = Number(product.activeVariantCount ?? product.variantCount ?? 0);

                  return (
                    <TableRow
                      key={product.productId}
                      hover={!busy}
                      // Bấm vào dòng là xem chi tiết (không còn mục "Xem chi tiết" trong menu ⋯)
                      tabIndex={busy ? -1 : 0}
                      aria-label={`Xem chi tiết sản phẩm ${product.productName}`}
                      onClick={() => {
                        if (!busy) viewProduct(product.productId);
                      }}
                      onKeyDown={(e) => {
                        if (e.key === 'Enter' && e.target === e.currentTarget && !busy) viewProduct(product.productId);
                      }}
                      sx={{
                        cursor: busy ? 'default' : 'pointer',
                        bgcolor: C.surface,
                        '&:hover': { bgcolor: '#FAFCFE' }
                      }}
                    >
                      <TableCell align="center" sx={{ pl: 2, color: `${C.muted} !important` }}>
                        {(currentPage - 1) * PAGE_SIZE + index + 1}
                      </TableCell>

                      {/* PRODUCT NAME */}
                      <TableCell sx={{ pl: 3, py: 2 }}>
                        <Stack direction="row" spacing={1.75} alignItems="center">
                          <Avatar
                            src={product.primaryImageUrl || undefined}
                            variant="rounded"
                            sx={{
                              width: 44,
                              height: 44,
                              borderRadius: 2,
                              bgcolor: '#F0FCFE',
                              color: '#0F172A',
                              fontWeight: 800,
                              border: `1px solid ${C.border}`,
                              flexShrink: 0
                            }}
                          >
                            {product.productName?.charAt(0)?.toUpperCase() || 'P'}
                          </Avatar>

                          {/* Chỉ tên sản phẩm (bỏ dòng phụ danh mục · mã · số biến thể; số biến thể có cột riêng) */}
                          <Box sx={{ minWidth: 0 }}>
                            <Typography sx={{ fontSize: PAGE_TYPE.td, fontWeight: 800, color: '#0F172A' }} noWrap>
                              {product.productName}
                            </Typography>
                          </Box>
                        </Stack>
                      </TableCell>

                      {/* VARIANTS: số biến thể (màu/size) đang hoạt động */}
                      <TableCell align="center">
                        <Typography sx={{ fontSize: PAGE_TYPE.td, fontWeight: 700, color: C.text, fontVariantNumeric: 'tabular-nums' }}>
                          {activeVariants}
                        </Typography>
                      </TableCell>

                      {/* SELLING PRICE */}
                      <TableCell align="center">
                        <Typography sx={{ fontSize: PAGE_TYPE.td, fontWeight: 800, color: '#0F172A' }}>{displayPrice(product)}</Typography>
                      </TableCell>

                      {/* STOCK — tồn của biến thể đang hoạt động; có thể bán = tồn − đang giữ cho đơn */}
                      <TableCell align="center">
                        {/* Một dòng: đỏ CHỈ khi mọi biến thể hết hàng (ảnh hưởng bán), sắp hết vẫn màu thường;
                            "Chưa nhập" xám = chưa nhập hàng lần nào. Theo dõi sắp hết / nhập hàng ở Kho › Tồn kho */}
                        <Tooltip
                          title={
                            <>
                              {[
                                alert?.label,
                                sellable !== totalStock
                                  ? `Tồn ${totalStock}, đang giữ cho đơn ${totalStock - sellable}, có thể bán ${sellable}`
                                  : 'Tổng tồn của các biến thể đang hoạt động'
                              ]
                                .filter(Boolean)
                                .join(' · ')}
                              <br />
                              Xem chi tiết từng biến thể ở Kho › Tồn kho
                            </>
                          }
                        >
                          <Typography
                            component="span"
                            sx={
                              alert?.level === 'NEW'
                                ? { fontSize: PAGE_TYPE.td, fontWeight: 600, color: C.subtle }
                                : {
                                    fontSize: PAGE_TYPE.td,
                                    fontWeight: 700,
                                    color: alert?.level === 'OUT' ? '#DC2626' : C.text
                                  }
                            }
                          >
                            {alert?.level === 'NEW' ? 'Chưa nhập' : totalStock}
                          </Typography>
                        </Tooltip>
                      </TableCell>

                      {/* CÓ THỂ BÁN = tồn − đang giữ cho đơn chưa giao (cột riêng như Sapo / KiotViet);
                          đỏ khi = 0 mà vẫn còn tồn (toàn bộ đang giữ cho đơn), 0 xám khi chưa nhập hàng lần nào */}
                      <TableCell align="center">
                        {alert?.level === 'NEW' ? (
                          <Typography component="span" sx={{ fontSize: PAGE_TYPE.td, fontWeight: 600, color: C.subtle }}>
                            0
                          </Typography>
                        ) : (
                          <Tooltip
                            title={
                              sellable !== totalStock
                                ? `Tồn ${totalStock}, đang giữ cho đơn chưa giao ${totalStock - sellable}, còn bán được ${sellable}`
                                : 'Không có hàng đang giữ cho đơn, bán được toàn bộ tồn kho'
                            }
                          >
                            <Typography
                              component="span"
                              sx={{
                                fontSize: PAGE_TYPE.td,
                                fontWeight: 700,
                                fontVariantNumeric: 'tabular-nums',
                                // Đỏ: bị giữ hết; cam: có một phần đang giữ cho đơn (chi tiết ở tooltip); thường: không bị giữ
                                color: sellable === 0 ? '#DC2626' : sellable < totalStock ? '#B45309' : C.text
                              }}
                            >
                              {sellable}
                            </Typography>
                          </Tooltip>
                        )}
                      </TableCell>

                      {/* TRẠNG THÁI: đang bán / đã ẩn + online (đổi ở menu ⋯) */}
                      <TableCell>
                        <Stack direction="row" spacing={0.75} alignItems="center" flexWrap="wrap" useFlexGap>
                          <Box sx={chipSx(isActive ? '#E7F6F1' : '#F0F2F4', isActive ? '#168B70' : '#75869F')}>
                            {isActive ? 'Đang bán' : 'Đã ẩn'}
                          </Box>
                          {isOnline && (
                            <Tooltip title={`${onlineCount}/${activeVariants} biến thể đang bán online`}>
                              <Box sx={chipSx('#F0FCFE', C.cyanText)}>
                                Online{onlineCount < activeVariants ? ` ${onlineCount}/${activeVariants}` : ''}
                              </Box>
                            </Tooltip>
                          )}
                        </Stack>
                      </TableCell>

                      {/* ACTIONS */}
                      <TableCell align="right" sx={{ pr: 3 }} onClick={(e) => e.stopPropagation()} onKeyDown={(e) => e.stopPropagation()}>
                        <Stack direction="row" alignItems="center" justifyContent="flex-end" spacing={0.5}>
                          <Tooltip title="Chỉnh sửa">
                            <IconButton
                              size="small"
                              disabled={busy}
                              onClick={(event) => {
                                event.stopPropagation();
                                navigate(`/products/${product.productId}/edit`);
                              }}
                              sx={{
                                color: '#64748B',
                                p: 0.75,
                                '&:hover': {
                                  color: '#0F172A',
                                  bgcolor: 'transparent'
                                }
                              }}
                            >
                              <EditOutlined style={{ fontSize: 17 }} />
                            </IconButton>
                          </Tooltip>

                          <Tooltip title="Tùy chọn khác">
                            <IconButton
                              size="small"
                              disabled={busy}
                              onClick={(event) => {
                                event.stopPropagation();
                                setMenuAnchor(event.currentTarget);
                                setMenuProduct(product);
                              }}
                              sx={{ color: '#64748B', p: 0.75, '&:hover': { color: '#0F172A', bgcolor: 'transparent' } }}
                            >
                              <EllipsisOutlined style={{ fontSize: 17 }} />
                            </IconButton>
                          </Tooltip>
                        </Stack>
                      </TableCell>
                    </TableRow>
                  );
                })}

              {!loading && filteredProducts.length === 0 && (
                <TableRow>
                  <TableCell colSpan={8} align="center" sx={{ py: 6 }}>
                    <Typography sx={{ fontSize: 14, fontWeight: 800, color: '#0F172A' }}>
                      {products.length === 0 ? 'Chưa có sản phẩm nào trong kho' : 'Không tìm thấy sản phẩm phù hợp'}
                    </Typography>
                    <Typography sx={{ fontSize: 13, color: C.muted, mt: 0.5 }}>
                      {products.length === 0
                        ? 'Hãy thêm sản phẩm mới hoặc nhập tệp danh sách từ file Excel.'
                        : 'Hãy thử từ khóa khác, danh mục khác hoặc chọn tab khác.'}
                    </Typography>
                  </TableCell>
                </TableRow>
              )}
            </TableBody>
          </Table>
        </TableContainer>

        {/* Phân trang phía dưới (component chung của nhóm) */}
        <Pager
          page={currentPage - 1}
          totalPages={pageCount}
          total={filteredProducts.length}
          size={PAGE_SIZE}
          noun="sản phẩm"
          onPage={(p) => !busy && setPage(p + 1)}
          sx={{ borderTop: `1px solid ${C.borderLight}` }}
        />
      </Box>

      <Box sx={{ display: 'flex', justifyContent: 'space-between', flexWrap: 'wrap', gap: 1, mt: 2.5 }}>
        <Typography sx={{ fontSize: 12.5, color: C.muted }}>
          Tồn kho và giá chỉ tính biến thể đang hoạt động. "Hết / sắp hết" dùng ngưỡng tối thiểu đặt ở màn hình Tồn kho.
        </Typography>
        <Typography sx={{ fontSize: 12.5, color: C.muted }}>
          {loadedAt ? `Dữ liệu tải lúc ${loadedAt.toLocaleTimeString('vi-VN')}` : ''}
        </Typography>
      </Box>

      {/* MENU ⋯: ẩn/hiện, bật/tắt bán online (mở hộp thoại xác nhận như trước); xem chi tiết = bấm vào dòng */}
      <Menu
        anchorEl={menuAnchor}
        open={Boolean(menuAnchor)}
        onClose={() => setMenuAnchor(null)}
        anchorOrigin={{ vertical: 'bottom', horizontal: 'right' }}
        transformOrigin={{ vertical: 'top', horizontal: 'right' }}
        slotProps={{ paper: { sx: { borderRadius: 2.5, minWidth: 220, mt: 0.5 } } }}
      >
        {menuProduct && [
          // Xem tồn từng biến thể ở Kho › Tồn kho (tìm theo tên sản phẩm)
          canSeeWarehouse && (
            <MenuItem
              key="inventory"
              onClick={() => {
                setMenuAnchor(null);
                navigate(`${INVENTORY_PATH}?q=${encodeURIComponent(menuProduct.productName ?? '')}`);
              }}
              sx={{ fontSize: 13.5, fontWeight: 600 }}
            >
              <ListItemIcon>
                <InboxOutlined />
              </ListItemIcon>
              Xem tồn kho
            </MenuItem>
          ),
          <MenuItem
            key="online"
            disabled={menuProduct.status !== 'ACTIVE'}
            onClick={() => {
              setMenuAnchor(null);
              openOnlineDialog(menuProduct);
            }}
            sx={{ fontSize: 13.5, fontWeight: 600 }}
          >
            <ListItemIcon>
              <GlobalOutlined />
            </ListItemIcon>
            {isOnlineProduct(menuProduct) ? 'Tắt bán online' : 'Bật bán online'}
          </MenuItem>,
          <MenuItem
            key="status"
            onClick={() => {
              setMenuAnchor(null);
              openStatusDialog(menuProduct);
            }}
            sx={{ fontSize: 13.5, fontWeight: 600, color: menuProduct.status === 'ACTIVE' ? '#B45309' : '#168B70' }}
          >
            <ListItemIcon sx={{ color: 'inherit' }}>
              {menuProduct.status === 'ACTIVE' ? <EyeInvisibleOutlined /> : <EyeOutlined />}
            </ListItemIcon>
            {menuProduct.status === 'ACTIVE' ? 'Ẩn sản phẩm' : 'Hiện lại sản phẩm'}
          </MenuItem>
        ]}
      </Menu>

      {/* CHANGE PRODUCT STATUS DIALOG */}
      <Dialog
        open={Boolean(statusDialogProduct)}
        onClose={closeStatusDialog}
        maxWidth="xs"
        fullWidth
        PaperProps={{ sx: { borderRadius: 3.5, p: 1 } }}
      >
        <DialogTitle sx={{ fontWeight: 800, color: '#0F172A', fontSize: 18 }}>
          {statusDialogProduct?.status === 'ACTIVE' ? 'Ẩn sản phẩm' : 'Kích hoạt sản phẩm'}
        </DialogTitle>

        <DialogContent>
          <DialogContentText sx={{ fontSize: 14, color: C.text, lineHeight: 1.6 }}>
            Bạn có chắc chắn muốn {statusDialogProduct?.status === 'ACTIVE' ? 'ẩn' : 'kích hoạt lại'}{' '}
            <strong>{statusDialogProduct?.productName}</strong>?
          </DialogContentText>

          {statusDialogProduct?.status === 'ACTIVE' && (
            <Box sx={{ bgcolor: C.cream, borderRadius: 2.5, p: 2, mt: 2 }}>
              <Typography sx={{ fontSize: 12.5, color: C.creamText, lineHeight: 1.6 }}>
                Sản phẩm này sẽ không còn hiển thị để khách hàng mua online. Dữ liệu kho và thông tin sản phẩm vẫn được bảo lưu an toàn.
              </Typography>
            </Box>
          )}

          {statusDialogProduct?.status === 'INACTIVE' && (
            <Box sx={{ bgcolor: '#F0FCFE', border: `1px solid ${C.cyan}`, borderRadius: 2.5, p: 2, mt: 2 }}>
              <Typography sx={{ fontSize: 12.5, color: C.cyanText, lineHeight: 1.6 }}>
                Sản phẩm sẽ hoạt động trở lại trong hệ thống quản lý. Trạng thái bán online vẫn phụ thuộc vào cấu hình biến thể của sản
                phẩm.
              </Typography>
            </Box>
          )}
          {dialogError && (
            <Alert severity="error" sx={{ mt: 2, borderRadius: 2.5, fontSize: 13 }}>
              {dialogError}
            </Alert>
          )}
        </DialogContent>

        <DialogActions sx={{ px: 3, pb: 2, gap: 1 }}>
          <Button onClick={closeStatusDialog} disabled={statusSaving} sx={outlineButtonSx}>
            Hủy
          </Button>

          <Button
            disabled={statusSaving}
            onClick={confirmChangeProductStatus}
            sx={{
              ...outlineButtonSx,
              border: 'none',
              bgcolor: statusDialogProduct?.status === 'ACTIVE' ? C.cream : C.cyan,
              color: statusDialogProduct?.status === 'ACTIVE' ? C.creamText : '#0F172A',
              fontWeight: 800,
              '&:hover': {
                bgcolor: statusDialogProduct?.status === 'ACTIVE' ? C.creamHover : C.cyanHover
              }
            }}
          >
            {statusSaving ? 'Đang lưu...' : statusDialogProduct?.status === 'ACTIVE' ? 'Ẩn sản phẩm' : 'Kích hoạt'}
          </Button>
        </DialogActions>
      </Dialog>

      {/* ONLINE SALE DIALOG */}
      <Dialog
        open={Boolean(onlineTarget)}
        onClose={closeOnlineDialog}
        maxWidth="xs"
        fullWidth
        PaperProps={{ sx: { borderRadius: 3.5, p: 1 } }}
      >
        <DialogTitle sx={{ fontWeight: 800, color: '#0F172A', fontSize: 18 }}>
          {enablingOnline ? 'Bật bán online' : 'Tắt bán online'}
        </DialogTitle>

        <DialogContent>
          <DialogContentText sx={{ fontSize: 14, color: C.text, lineHeight: 1.6 }}>
            {enablingOnline ? 'Mở bán' : 'Ngừng bán'} <strong>{onlineTarget?.productName}</strong> trên website?
          </DialogContentText>

          <Box
            sx={{
              bgcolor: enablingOnline ? '#F0FCFE' : C.cream,
              border: enablingOnline ? `1px solid ${C.cyan}` : 'none',
              borderRadius: 2.5,
              p: 2,
              mt: 2
            }}
          >
            <Typography sx={{ fontSize: 12.5, color: enablingOnline ? C.cyanText : C.creamText, lineHeight: 1.6 }}>
              {enablingOnline
                ? 'Mọi biến thể đang hoạt động và đã có giá sẽ hiển thị trên cửa hàng online. Muốn bật/tắt từng size, màu hãy vào trang chi tiết sản phẩm.'
                : 'Mọi biến thể sẽ bị ẩn khỏi cửa hàng online; khách không thể thêm vào giỏ hay đặt mới. Bán tại quầy và Facebook không bị ảnh hưởng.'}
            </Typography>
          </Box>
          {dialogError && (
            <Alert severity="error" sx={{ mt: 2, borderRadius: 2.5, fontSize: 13 }}>
              {dialogError}
            </Alert>
          )}
        </DialogContent>

        <DialogActions sx={{ px: 3, pb: 2, gap: 1 }}>
          <Button onClick={closeOnlineDialog} disabled={onlineSaving} sx={outlineButtonSx}>
            Hủy
          </Button>

          <Button
            disabled={onlineSaving}
            onClick={confirmToggleOnline}
            sx={{
              ...outlineButtonSx,
              border: 'none',
              bgcolor: enablingOnline ? C.cyan : C.cream,
              color: enablingOnline ? '#0F172A' : C.creamText,
              fontWeight: 800,
              '&:hover': { bgcolor: enablingOnline ? C.cyanHover : C.creamHover }
            }}
          >
            {onlineSaving ? 'Đang lưu...' : enablingOnline ? 'Bật bán online' : 'Tắt bán online'}
          </Button>
        </DialogActions>
      </Dialog>

      {/* EXCEL BATCH IMPORT DIALOG */}
      <ProductExcelDialog
        open={excelDialogOpen}
        onClose={() => setExcelDialogOpen(false)}
        categories={categories}
        existingProducts={products}
        onSuccess={(msg) => {
          setSuccess(msg);
          loadProducts();
        }}
      />
    </Box>
  );
}
