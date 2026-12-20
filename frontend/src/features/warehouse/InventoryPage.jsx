import { useEffect, useState } from 'react';
import { Link, useLocation, useSearchParams } from 'react-router-dom';
import {
  Alert,
  Box,
  Button,
  Checkbox,
  Chip,
  CircularProgress,
  IconButton,
  InputAdornment,
  MenuItem,
  Stack,
  Tab,
  Tabs,
  TextField,
  Tooltip,
  Typography
} from '@mui/material';
import { CameraOutlined, CheckCircleOutlined, DatabaseOutlined, DownOutlined, RightOutlined, WalletOutlined } from '@ant-design/icons';
import useSWR from 'swr';
import MainCard from 'components/MainCard';
import CategoryTreeSelect from 'components/CategoryTreeSelect';
import StatusCard from 'components/StatusCard';
import { api } from 'services/http';
import { useWarehouse } from './WarehouseContext';
import { FilterResetButton } from 'features/account/components/Blocks';
import { brand, cardSx } from 'features/account/tokens';
import { ActionDialog, DataTable, Title, useAutoHide, ERROR_MS, lastScannedCode, selectOnEnter } from './components';
import { money, number, stockStateColor, stockStateLabel, tierName, variantLabel, warehouseCategories } from './model';
import { exportSheet } from './excelWorkbook';
import BarcodePrintDialog from './BarcodePrintDialog';
import BarcodeScannerDialog from './BarcodeScannerDialog';
import useBarcodeScanner from './useBarcodeScanner';
import InventoryDetail from './InventoryDetail';
import { PhotoDialog, Thumb } from './VariantPicker';

// Every filter, the page and the opened variant live in the URL, so opening a detail (or another
// page) and coming back keeps the list exactly where it was.
const FILTERS = ['q', 'color', 'size', 'categoryId', 'shelfId', 'state', 'slowDays', 'sort', 'page', 'pageSize'];

const stateOptions = [
  ['', 'Tất cả'],
  ['in', 'Còn hàng'],
  ['out', 'Hết hàng'],
  ['low', 'Sắp hết']
];

// Kiểu dáng 3 thẻ số liệu (components/StatusCard). bar = null: không có thanh tỷ lệ.
const METRIC_CARDS = {
  stock: { key: 'ALL', label: 'Tổng tồn thực tế', Icon: DatabaseOutlined, tint: '#EEF2F6', color: '#0F172A', bar: 'rgba(15,23,42,0.25)' },
  in: { key: 'in', label: 'Còn hàng', Icon: CheckCircleOutlined, tint: '#E7F6F1', color: '#168B70', bar: '#168B70' },
  value: { key: 'value', label: 'Tổng tiền hàng trong kho', Icon: WalletOutlined, tint: '#ECFEFF', color: '#0E7490', bar: null }
};

// File Excel tồn kho: mỗi dòng một màu/size. Các cột số liên quan với nhau:
// Có thể bán = Tồn kho − Đang giữ cho đơn; Tình trạng dựa trên Tồn kho, Có thể bán và Báo sắp hết khi còn;
// Tiền hàng tồn = Tồn kho × Giá nhập trung bình.
const QTY = { numFmt: '#,##0' };
/** Các cột của file Excel tồn kho; cột tiền chỉ có khi là chủ cửa hàng. */
function exportColumns(owner) {
  return [
    { header: 'Mã SP', key: 'product_code', width: 10 },
    { header: 'Sản phẩm', key: 'product_name', width: 32 },
    { header: 'Danh mục', key: 'category_name', width: 16 },
    { header: 'Màu', key: 'color', width: 12 },
    { header: 'Size', key: 'size', width: 8 },
    { header: 'Mã vạch', key: 'barcode', width: 15 },
    { header: 'Tồn kho', key: 'stock_quantity', width: 10, style: QTY },
    { header: 'Đang giữ cho đơn', key: 'held_quantity', width: 17, style: QTY },
    { header: 'Có thể bán', key: 'available_quantity', width: 12, style: QTY },
    { header: 'Đang đặt, chưa về', key: 'incoming_quantity', width: 17, style: QTY },
    { header: 'Báo sắp hết khi còn', key: 'threshold', width: 19, style: QTY },
    { header: 'Tình trạng', key: 'state', width: 12 },
    { header: 'Kệ', key: 'places', width: 24 },
    ...(owner
      ? [
          { header: 'Giá nhập trung bình', key: 'unit_cost', width: 19, style: QTY },
          { header: 'Tiền hàng tồn', key: 'stock_value', width: 15, style: QTY },
          { header: 'Vì sao chưa có giá nhập', key: 'cost_note', width: 40 }
        ]
      : [])
  ];
}

/**
 * Trang TỒN KHO (/warehouse/inventory): 3 thẻ số liệu, bộ lọc, bảng sản phẩm (bấm để xổ màu/size,
 * bấm màu/size để mở chi tiết), chọn nhiều dòng để in tem, xuất Excel. Bộ lọc nằm trên URL.
 */
export default function InventoryPage() {
  const { owner, data: snapshot, reload: reloadWarehouse } = useWarehouse();
  const [params, setParams] = useSearchParams();
  const [query, setQuery] = useState(params.get('q') || '');
  const [selected, setSelected] = useState({});
  // Variants open in the print dialog: the selected rows, or the one row whose "In tem" was clicked.
  const [printing, setPrinting] = useState(null);
  const [photoOf, setPhotoOf] = useState(null); // ảnh sản phẩm đang xem to
  const [deleting, setDeleting] = useState(null); // variant row waiting for "Xóa" confirmation
  const [scanning, setScanning] = useState(false);
  // A code read by a USB/Bluetooth scanner anywhere on this page: opens the lookup with that code.
  const [scanRequest, setScanRequest] = useState(null);
  const [exporting, setExporting] = useState(false);
  const [exportError, setExportError] = useState('');
  useAutoHide(exportError, () => setExportError(''), ERROR_MS); // báo lỗi tự ẩn sau 6 giây

  /** Giá trị một bộ lọc trên URL (trống nếu chưa có). */
  const value = (key) => params.get(key) || '';
  /** Đổi bộ lọc trên URL; đổi bộ lọc khác trang thì về trang đầu. */
  const update = (patch) => {
    const next = new URLSearchParams(params);
    Object.entries(patch).forEach(([k, v]) => (v === '' || v == null ? next.delete(k) : next.set(k, String(v))));
    if (!('page' in patch)) next.delete('page');
    setParams(next, { replace: true });
  };
  useEffect(() => {
    const t = setTimeout(() => {
      if (query.trim() !== (params.get('q') || '')) update({ q: query.trim() });
    }, 300);
    return () => clearTimeout(t);
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [query]);

  const qs = new URLSearchParams();
  FILTERS.forEach((k) => value(k) && qs.set(k, value(k)));
  // Tầng 1: mỗi sản phẩm một dòng (server gom và phân trang theo sản phẩm); tầng 2: bấm để xổ các biến thể;
  // tầng 3: bấm một biến thể để mở chi tiết.
  const { data, error, isLoading, mutate } = useSWR(`/warehouse/inventory?${qs}&group=true`, api, { keepPreviousData: true });
  const products = data?.items || [];
  const rows = products.flatMap((p) => p.variants || []);
  const m = data?.metrics || {};
  const state = value('state');
  const filtered = FILTERS.some((k) => !['page', 'pageSize', 'sort'].includes(k) && value(k));
  // Mặc định thu gọn mọi sản phẩm (kể cả khi đang lọc); flip = các sản phẩm người dùng bấm mở ra.
  const [flip, setFlip] = useState(() => new Set());
  const filterKey = FILTERS.filter((k) => !['page', 'pageSize', 'sort'].includes(k))
    .map((k) => value(k))
    .join('|');
  useEffect(() => setFlip(new Set()), [filterKey]);
  /** Sản phẩm có đang được mở ra (hiện các màu/size) không. */
  const isOpen = (id) => flip.has(id);
  /** Mở / thu gọn một sản phẩm. */
  const toggleOpen = (id) =>
    setFlip((prev) => {
      const next = new Set(prev);
      if (next.has(id)) next.delete(id);
      else next.add(id);
      return next;
    });
  // Sản phẩm chỉ có 1 biến thể (khớp bộ lọc): hiện thẳng biến thể đó trên một dòng, không xổ xuống, bấm là mở chi tiết.
  const lines = products.flatMap((p) =>
    p.variants.length === 1
      ? [{ ...p.variants[0], _kind: 'single', _key: `p${p.product_id}` }]
      : [
          { ...p, _kind: 'product', _key: `p${p.product_id}`, _expanded: isOpen(p.product_id) },
          ...(isOpen(p.product_id)
            ? p.variants.map((v) => ({ ...v, _kind: 'variant', _key: `v${v.detail_id}`, _sx: { bgcolor: 'action.hover' }, _noIndex: true }))
            : [])
        ]
  );
  /** Đánh dấu / bỏ đánh dấu các màu/size (để in tem). */
  const setChecked = (variants, checked) =>
    setSelected((prev) => {
      const next = { ...prev };
      variants.forEach((r) => (checked ? (next[r.detail_id] = r) : delete next[r.detail_id]));
      return next;
    });
  const detail = Number(value('detail')) || null;
  useBarcodeScanner((code) => {
    setScanRequest({ code, n: Date.now() });
    setScanning(true);
  }, !printing && !detail);
  const selectedRows = Object.values(selected);
  const shelves = snapshot.tiers
    .map((t) => ({
      id: t.shelf_level_id,
      label: tierName(
        snapshot.racks.find((r) => r.rack_id === t.rack_id),
        t
      )
    }))
    .sort((a, b) => a.label.localeCompare(b.label, 'vi'));

  /** Xuất mọi dòng khớp bộ lọc (không chỉ trang đang xem) ra file Excel tồn kho. */
  const exportExcel = async () => {
    setExportError('');
    setExporting(true);
    try {
      const all = new URLSearchParams(qs);
      all.delete('page');
      all.set('all', 'true');
      const result = await api(`/warehouse/inventory?${all}`);
      const rows = result.items.map((r) => {
        const stock = Number(r.stock_quantity);
        const held = Number(r.held_quantity);
        const priced = r.stock_value != null;
        return {
          product_code: r.product_code,
          product_name: r.product_name,
          category_name: r.category_name,
          color: r.color,
          size: r.size,
          barcode: r.barcode || '',
          stock_quantity: stock,
          held_quantity: held,
          available_quantity: Math.max(0, stock - held),
          incoming_quantity: Number(r.incoming_quantity),
          threshold: r.min_stock_quantity ?? '',
          state: stockStateLabel[r.stock_state],
          places: r.locations.map((l) => l.label).join(', ') || 'Chưa xếp kệ',
          ...(owner
            ? {
                // Giá trung bình = Tiền hàng tồn ÷ Tồn kho (không làm tròn trong ô, chỉ hiển thị số nguyên),
                // nên Tồn kho × Giá nhập trung bình luôn ra đúng Tiền hàng tồn.
                unit_cost: !priced ? 'Chưa có giá nhập' : stock > 0 ? Number(r.stock_value) / stock : '',
                stock_value: priced ? Number(r.stock_value) : '',
                cost_note: priced ? '' : r.cost_note || ''
              }
            : {})
        };
      });
      const sum = (key) => rows.reduce((s, r) => s + (typeof r[key] === 'number' ? r[key] : 0), 0);
      await exportSheet({
        fileName: `THORS_Ton_Kho_${new Date().toISOString().slice(0, 10)}.xlsx`,
        sheetName: 'TonKho',
        columns: exportColumns(owner),
        rows,
        total: {
          product_name: 'Tổng cộng',
          stock_quantity: sum('stock_quantity'),
          held_quantity: sum('held_quantity'),
          available_quantity: sum('available_quantity'),
          incoming_quantity: sum('incoming_quantity'),
          ...(owner ? { stock_value: sum('stock_value') } : {})
        },
        notes: [
          `Xuất lúc ${new Date().toLocaleString('vi-VN')}: ${result.total} dòng theo bộ lọc đang chọn (mỗi dòng là một màu/size, đủ mọi trang).`,
          'Có thể bán = Tồn kho − Đang giữ cho đơn.',
          'Đang đặt, chưa về: hàng đã đặt nhà cung cấp nhưng chưa nhập kho, chưa cộng vào Tồn kho.',
          'Tình trạng: Hết hàng khi Tồn kho = 0; Sắp hết khi Có thể bán bằng hoặc thấp hơn "Báo sắp hết khi còn"; còn lại là Còn hàng. Ô "Báo sắp hết khi còn" trống là chưa đặt mức.',
          ...(owner
            ? [
                'Tiền hàng tồn = Tồn kho × Giá nhập trung bình. Giá nhập trung bình tự tính lại sau mỗi lần nhập hàng.',
                'Dòng ghi "Chưa có giá nhập" không được cộng vào Tiền hàng tồn ở dòng Tổng cộng; cột cuối ghi lý do.'
              ]
            : [])
        ]
      });
    } catch (e) {
      setExportError(e.message);
    } finally {
      setExporting(false);
    }
  };

  // Kiểm kê / Báo cáo quay về đúng danh sách này (bộ lọc, trang đang xem nằm trên URL)
  const here = useLocation();
  const backHere = encodeURIComponent(here.pathname + here.search);
  const allOnPage = rows.length > 0 && rows.every((r) => selected[r.detail_id]);
  return (
    <>
      <Title
        title="Tồn kho"
        subtitle="Số lượng hàng đang có trong kho cửa hàng."
        action={
          <Stack direction="row" spacing={1} sx={{ flexWrap: 'wrap', gap: 1 }}>
            <Button component={Link} to={`/warehouse/counts?back=${backHere}`}>
              Kiểm kê
            </Button>
            <Button component={Link} to={`/warehouse/report?back=${backHere}`}>
              Báo cáo tồn kho
            </Button>
          </Stack>
        }
      />
      {/* Thẻ số liệu (giữ nguyên nội dung cũ, đổi sang kiểu thẻ của trang Sản phẩm / Danh mục):
          Tổng tồn thực tế (bấm = bỏ lọc trạng thái), Còn hàng (bấm để lọc / bấm lại để bỏ), Tổng tiền hàng (chỉ chủ cửa hàng, chỉ để xem) */}
      <Box
        sx={{
          display: 'grid',
          gridTemplateColumns: { xs: '1fr', sm: 'repeat(2, minmax(0, 1fr))', lg: `repeat(${owner ? 3 : 2}, minmax(0, 1fr))` },
          gap: 1.5,
          mb: 3
        }}
      >
        <StatusCard
          tab={METRIC_CARDS.stock}
          count={Number(m.stock ?? 0)}
          display={number(m.stock)}
          total={Number(m.stock ?? 0)}
          selected={!state}
          loading={!data}
          noun="sản phẩm"
          hint="Tổng số sản phẩm trong kho"
          onClick={() => update({ state: '' })}
        />
        <StatusCard
          tab={METRIC_CARDS.in}
          count={Number(m.count_in ?? 0)}
          display={number(m.count_in)}
          total={Number(m.variants ?? 0)}
          selected={state === 'in'}
          loading={!data}
          noun="mẫu (màu/size)"
          hint="Số mẫu (màu/size) còn hàng · bấm để lọc"
          onClick={() => update({ state: state === 'in' ? '' : 'in' })}
        />
        {owner && (
          <StatusCard
            tab={METRIC_CARDS.value}
            display={money(m.stock_value)}
            loading={!data}
            hint={m.unvalued_quantity ? `Chưa tính ${number(m.unvalued_quantity)} sản phẩm chưa có giá nhập` : 'Tính theo giá nhập'}
          />
        )}
      </Box>
      {/* Trạng thái tồn dạng tab phía trên (giống trang Đặt hàng nhập) */}
      <Box sx={{ ...cardSx, p: 0.5, mb: 2, bgcolor: brand.surface, borderRadius: '12px' }}>
        <Tabs
          value={stateOptions.some(([v]) => v === state) && state ? state : 'ALL'}
          onChange={(_, v) => update({ state: v === 'ALL' ? '' : v })}
          variant="scrollable"
          scrollButtons="auto"
          allowScrollButtonsMobile
          sx={{
            minHeight: 44,
            '& .MuiTabs-indicator': { bgcolor: brand.cyan, height: 3, borderRadius: '3px 3px 0 0' },
            '& .MuiTab-root': {
              minHeight: 44,
              py: 1.25,
              px: { xs: 1.5, sm: 2 },
              textTransform: 'none',
              fontWeight: 600,
              fontSize: 14,
              color: brand.muted,
              '&.Mui-selected': { color: brand.ink, fontWeight: 700 },
              '&:hover': { color: brand.ink }
            }
          }}
        >
          {stateOptions.map(([v, l]) => (
            <Tab key={v || 'ALL'} value={v || 'ALL'} label={l} sx={{ flex: 1, minWidth: { xs: 100, sm: 110 } }} />
          ))}
        </Tabs>
      </Box>
      <MainCard>
        <Stack direction={{ xs: 'column', sm: 'row' }} spacing={1} sx={{ mb: 2, flexWrap: 'wrap', gap: 1, alignItems: { sm: 'center' } }}>
          <Tooltip title={selectedRows.length ? '' : 'Tick chọn các dòng cần in, hoặc bấm “In tem” trên từng dòng'}>
            <span>
              <Button variant="outlined" disabled={!selectedRows.length} onClick={() => setPrinting(selectedRows)}>
                In tem các dòng đã chọn ({number(selectedRows.length)})
              </Button>
            </span>
          </Tooltip>
          {selectedRows.length > 0 && <Button onClick={() => setSelected({})}>Bỏ chọn</Button>}
          <Box sx={{ flex: 1 }} />
          <Button variant="outlined" disabled={exporting || !data} onClick={exportExcel}>
            {exporting ? 'Đang xuất…' : 'Xuất Excel'}
          </Button>
        </Stack>
        {exportError && (
          <Alert severity="error" sx={{ mb: 2 }} onClose={() => setExportError('')}>
            {exportError}
          </Alert>
        )}
        <Stack direction={{ xs: 'column', md: 'row' }} spacing={1.5} useFlexGap sx={{ mb: 2, flexWrap: 'wrap' }}>
          <TextField
            size="small"
            placeholder="Tìm tên sản phẩm, mã SP, mã biến thể hoặc mã vạch"
            value={query}
            onChange={(e) => setQuery(lastScannedCode(e.target.value))}
            onKeyDown={selectOnEnter}
            sx={{ flex: 1, minWidth: 240 }}
            slotProps={{
              htmlInput: { 'aria-label': 'Tìm tồn kho' },
              // Máy quét USB/Bluetooth: bóp cò ở đâu trên trang cũng được. Không có máy quét thì quét bằng camera.
              input: {
                endAdornment: (
                  <InputAdornment position="end">
                    <Tooltip title="Quét mã vạch bằng camera">
                      <IconButton size="small" edge="end" aria-label="Quét mã vạch bằng camera" onClick={() => setScanning(true)}>
                        <CameraOutlined />
                      </IconButton>
                    </Tooltip>
                  </InputAdornment>
                )
              }
            }}
          />
          <CategoryTreeSelect
            categories={warehouseCategories(data?.categories)}
            value={value('categoryId')}
            onChange={(id) => update({ categoryId: id })}
            sx={{ minWidth: 170 }}
          />
          {[
            ['color', 'Màu', (data?.colors || []).map((c) => [c, c])],
            ['size', 'Size', (data?.sizes || []).map((c) => [c, c])],
            ['shelfId', 'Vị trí', shelves.map((t) => [String(t.id), t.label])]
          ].map(([key, label, options]) => (
            <TextField
              key={key}
              select
              size="small"
              value={value(key)}
              onChange={(e) => update({ [key]: e.target.value })}
              sx={{ minWidth: 130 }}
              slotProps={{ select: { displayEmpty: true, inputProps: { 'aria-label': label } } }}
            >
              <MenuItem value="">{`Tất cả ${label.toLowerCase()}`}</MenuItem>
              {options.map(([v, l]) => (
                <MenuItem key={v} value={v}>
                  {l}
                </MenuItem>
              ))}
            </TextField>
          ))}
          <TextField
            select
            size="small"
            value={value('sort')}
            onChange={(e) => update({ sort: e.target.value })}
            sx={{ minWidth: 170 }}
            slotProps={{ select: { displayEmpty: true, inputProps: { 'aria-label': 'Sắp xếp' } } }}
          >
            <MenuItem value="">Tên A → Z</MenuItem>
            <MenuItem value="name_desc">Tên Z → A</MenuItem>
            <MenuItem value="stock_asc">Tồn tăng dần</MenuItem>
            <MenuItem value="stock_desc">Tồn giảm dần</MenuItem>
          </TextField>
          <FilterResetButton
            height={40}
            disabled={!filtered && !value('sort')}
            onClick={() => {
              setQuery('');
              setParams(new URLSearchParams(), { replace: true });
            }}
          />
        </Stack>
        <Stack direction="row" spacing={1} sx={{ mb: 1, alignItems: 'center' }}>
          <Typography color="text.secondary">
            {data ? `${number(data.total)} sản phẩm · ${number(data.total_variants ?? rows.length)} biến thể (màu/size)` : ''}
          </Typography>
          {isLoading && <CircularProgress size={16} aria-label="Đang tải tồn kho" />}
        </Stack>
        {error ? (
          <Alert severity="error" action={<Button onClick={() => mutate()}>Thử lại</Button>}>
            Không tải được tồn kho: {error.message}
          </Alert>
        ) : !data ? (
          <Stack sx={{ p: 6, alignItems: 'center' }}>
            <CircularProgress aria-label="Đang tải tồn kho" />
          </Stack>
        ) : (
          <DataTable
            rows={lines}
            empty={filtered ? 'Không có sản phẩm nào khớp bộ lọc.' : 'Chưa có sản phẩm nào.'}
            onRow={(r) => (r._kind === 'product' ? toggleOpen(r.product_id) : update({ detail: r.detail_id, page: value('page') }))}
            server={{
              total: data.total,
              page: data.page,
              size: data.size,
              onPage: (p) => update({ page: p || '' }),
              onSize: (s) => update({ pageSize: s, page: '' })
            }}
            columns={[
              {
                key: 'select',
                label: (
                  <Checkbox
                    checked={allOnPage}
                    indeterminate={!allOnPage && rows.some((r) => selected[r.detail_id])}
                    disabled={!rows.length}
                    slotProps={{ input: { 'aria-label': 'Chọn tất cả dòng trên trang' } }}
                    onChange={(e) =>
                      setSelected((prev) => {
                        const next = { ...prev };
                        rows.forEach((r) => (e.target.checked ? (next[r.detail_id] = r) : delete next[r.detail_id]));
                        return next;
                      })
                    }
                  />
                ),
                render: (r) => {
                  if (r._kind === 'product') {
                    const all = r.variants.every((v) => selected[v.detail_id]);
                    return (
                      <Checkbox
                        checked={all}
                        indeterminate={!all && r.variants.some((v) => selected[v.detail_id])}
                        onClick={(e) => e.stopPropagation()}
                        slotProps={{ input: { 'aria-label': `Chọn mọi biến thể của ${r.product_name}` } }}
                        onChange={(e) => setChecked(r.variants, e.target.checked)}
                      />
                    );
                  }
                  return (
                    <Checkbox
                      checked={Boolean(selected[r.detail_id])}
                      onClick={(e) => e.stopPropagation()}
                      slotProps={{ input: { 'aria-label': `Chọn ${variantLabel(r)}` } }}
                      onChange={(e) => setChecked([r], e.target.checked)}
                    />
                  );
                }
              },
              {
                key: 'name',
                label: 'Sản phẩm',
                render: (r) =>
                  r._kind === 'product' ? (
                    <Stack direction="row" spacing={1} sx={{ alignItems: 'center' }}>
                      <Box component="span" sx={{ color: 'text.secondary', fontSize: 12, width: 12 }} aria-hidden>
                        {r._expanded ? <DownOutlined /> : <RightOutlined />}
                      </Box>
                      {/* Ảnh của dòng sản phẩm là ảnh biến thể đầu, xem to thì ghi đúng màu/size đó */}
                      <Thumb row={r} onOpen={() => setPhotoOf(r.variants[0])} />
                      <Box>
                        <Typography variant="subtitle2">{r.product_name}</Typography>
                        <Typography variant="caption" color="text.secondary">
                          {r.product_code}
                          {r.category_name ? ` · ${r.category_name}` : ''}
                        </Typography>
                      </Box>
                    </Stack>
                  ) : r._kind === 'single' ? (
                    <Stack direction="row" spacing={1} sx={{ alignItems: 'center' }}>
                      <Box component="span" sx={{ width: 12 }} aria-hidden />
                      <Thumb row={r} onOpen={setPhotoOf} />
                      <Box>
                        <Typography variant="subtitle2">{r.product_name}</Typography>
                        <Typography variant="caption" color="text.secondary">
                          {r.product_code} · {r.barcode || 'Chưa có mã vạch'}
                        </Typography>
                      </Box>
                    </Stack>
                  ) : (
                    <Stack direction="row" spacing={1} sx={{ alignItems: 'center', pl: 2.5 }}>
                      <Thumb row={r} onOpen={setPhotoOf} />
                      <Box>
                        <Typography variant="body2">{r.barcode || 'Chưa có mã vạch'}</Typography>
                        <Typography variant="caption" color="text.secondary">
                          Bấm để xem chi tiết
                        </Typography>
                      </Box>
                    </Stack>
                  )
              },
              {
                key: 'variant',
                label: 'Màu / Size',
                render: (r) =>
                  r._kind === 'product' ? (
                    <Typography variant="body2" color="text.secondary">
                      {number(r.variant_count)} biến thể
                    </Typography>
                  ) : (
                    <Typography variant="body2">
                      {r.color} / {r.size}
                    </Typography>
                  )
              },
              { key: 'stock_quantity', label: 'Tổng tồn', align: 'right', render: (r) => <b>{number(r.stock_quantity)}</b> },
              { key: 'held_quantity', label: 'Đang giữ', align: 'right', render: (r) => number(r.held_quantity) },
              { key: 'incoming_quantity', label: 'Đang đặt', align: 'right', render: (r) => number(r.incoming_quantity) },
              {
                key: 'state',
                label: 'Trạng thái',
                sx: { pl: 6 }, // cách xa cột Đang đặt cho dễ nhìn
                // Luôn một chip trên một dòng để các dòng cao bằng nhau; ngưỡng tồn xem khi rê chuột hoặc trong chi tiết.
                render: (r) => {
                  if (r._kind === 'product') {
                    const all = r.count_out === r.variant_count;
                    const parts = [
                      r.count_out > 0 && `${number(r.count_out)} hết hàng`,
                      r.count_low > 0 && `${number(r.count_low)} sắp hết`
                    ].filter(Boolean);
                    const color = all || r.count_out > 0 ? stockStateColor.OUT : r.count_low > 0 ? stockStateColor.LOW : stockStateColor.IN;
                    const label = all ? stockStateLabel.OUT : parts.length ? parts.join(' · ') : stockStateLabel.IN;
                    return <Chip size="small" variant="outlined" color={color} label={label} />;
                  }
                  return (
                    <Tooltip
                      title={
                        r.min_stock_quantity == null
                          ? 'Chưa đặt ngưỡng tồn tối thiểu'
                          : `Ngưỡng tồn tối thiểu: ${number(r.min_stock_quantity)}`
                      }
                    >
                      <Chip size="small" variant="outlined" color={stockStateColor[r.stock_state]} label={stockStateLabel[r.stock_state]} />
                    </Tooltip>
                  );
                }
              },
              {
                key: 'locations',
                label: 'Vị trí',
                // Ghi tên vị trí (kho không đếm số theo kệ). Hiện 2 vị trí đầu; còn nữa thì ghi "và N vị trí khác", di chuột vào để xem đủ.
                render: (r) => {
                  if (!r.locations.length) return '—';
                  const text = (l) => l.label;
                  const shown = r.locations.slice(0, 2).map(text).join(', ');
                  if (r.locations.length <= 2) return shown;
                  return (
                    <Tooltip title={r.locations.map(text).join(', ')}>
                      <span>
                        {shown}{' '}
                        <Typography component="span" variant="caption" color="primary" sx={{ whiteSpace: 'nowrap' }}>
                          và {r.locations.length - 2} vị trí khác
                        </Typography>
                      </span>
                    </Tooltip>
                  );
                }
              },
              {
                key: 'open',
                label: '',
                render: (r) => {
                  if (r._kind === 'product') {
                    // Mỗi biến thể một mã chung: in N tem giống nhau cho N chiếc.
                    const printable = r.variants.filter((v) => v.barcode);
                    return (
                      <Stack direction="row" spacing={0.5} sx={{ justifyContent: 'flex-end' }}>
                        <Tooltip
                          title={
                            printable.length
                              ? `In tem ${number(printable.length)} biến thể của sản phẩm này`
                              : 'Chưa biến thể nào có mã vạch'
                          }
                        >
                          <span>
                            <Button
                              size="small"
                              variant="outlined"
                              disabled={!printable.length}
                              onClick={(e) => (e.stopPropagation(), setPrinting(printable))}
                              sx={{ whiteSpace: 'nowrap' }}
                            >
                              In tem
                            </Button>
                          </span>
                        </Tooltip>
                        {/* Giữ chỗ nút Xóa (ẩn) để nút In tem thẳng cột với các dòng biến thể */}
                        {owner && (
                          <Button size="small" tabIndex={-1} aria-hidden sx={{ visibility: 'hidden' }}>
                            Xóa
                          </Button>
                        )}
                      </Stack>
                    );
                  }
                  return (
                    <Stack direction="row" spacing={0.5} sx={{ justifyContent: 'flex-end' }}>
                      <Tooltip
                        title={r.barcode ? `In tem ${r.barcode}` : 'Chưa có mã vạch — mở Sửa sản phẩm và lưu lại để hệ thống tự gán mã'}
                      >
                        <span>
                          <Button
                            size="small"
                            variant="outlined"
                            disabled={!r.barcode}
                            onClick={(e) => (e.stopPropagation(), setPrinting([r]))}
                            sx={{ whiteSpace: 'nowrap' }}
                          >
                            In tem
                          </Button>
                        </span>
                      </Tooltip>
                      {/* Chỉ hiện Xóa khi xóa được: hết tồn và không giữ cho đơn nào; không thì giữ chỗ (ẩn) cho thẳng cột */}
                      {owner &&
                        (Number(r.stock_quantity) === 0 && Number(r.held_quantity) === 0 ? (
                          <Button size="small" color="error" onClick={(e) => (e.stopPropagation(), setDeleting(r))}>
                            Xóa
                          </Button>
                        ) : (
                          <Button size="small" tabIndex={-1} aria-hidden sx={{ visibility: 'hidden' }}>
                            Xóa
                          </Button>
                        ))}
                    </Stack>
                  );
                }
              }
            ]}
          />
        )}
      </MainCard>
      {detail && <InventoryDetail id={detail} onClose={() => update({ detail: '', page: value('page') })} onChanged={() => mutate()} />}
      {photoOf && <PhotoDialog row={photoOf} onClose={() => setPhotoOf(null)} />}
      {deleting && (
        <ActionDialog
          title={`Xóa ${variantLabel(deleting)}?`}
          text={
            Number(deleting.stock_quantity) > 0
              ? `Màu/size này còn ${number(deleting.stock_quantity)} sản phẩm trong kho nên chưa xóa được.`
              : 'Màu/size này sẽ bị ẩn khỏi tồn kho và danh sách chọn hàng. Các phiếu cũ vẫn giữ nguyên. Thêm lại đúng màu/size này thì sẽ hiện lại.'
          }
          onClose={() => setDeleting(null)}
          onConfirm={async () => {
            await api(`/warehouse/inventory/${deleting.detail_id}/delete`, { method: 'POST' });
            await mutate();
            reloadWarehouse();
          }}
        />
      )}
      {printing && <BarcodePrintDialog variants={printing} onClose={() => setPrinting(null)} />}
      {scanning && (
        <BarcodeScannerDialog
          scanRequest={scanRequest}
          onClose={() => {
            setScanning(false);
            setScanRequest(null);
          }}
        />
      )}
    </>
  );
}
