import { useState } from 'react';
import { Link, useLocation } from 'react-router-dom';
import {
  Alert,
  Box,
  Button,
  Chip,
  CircularProgress,
  Dialog,
  DialogActions,
  DialogContent,
  DialogTitle,
  MenuItem,
  Stack,
  Tab,
  Tabs,
  TextField,
  Typography
} from '@mui/material';
import FlashAlert from 'components/FlashAlert';
import useSWR from 'swr';
import { api } from 'services/http';
import { useWarehouse } from './WarehouseContext';
import { DateRangeFilter, FilterResetButton } from 'features/account/components/Blocks';
import { DataTable } from './components';
import BarcodePrintDialog from './BarcodePrintDialog';
import { docLink, money, movementLabel, number, orderCode, skuLabel, stockStateColor, stockStateLabel, when } from './model';

function Figure({ label, value, hint }) {
  return (
    <Box sx={{ p: 1.5, border: 1, borderColor: 'divider', borderRadius: 1 }}>
      <Typography variant="caption" color="text.secondary">
        {label}
      </Typography>
      <Typography variant="h5">{value}</Typography>
      {hint && (
        <Typography variant="caption" color="text.secondary">
          {hint}
        </Typography>
      )}
    </Box>
  );
}

function DocLink({ row }) {
  const to = docLink(row);
  if (!row.doc_code) return <Typography color="text.secondary">—</Typography>;
  return to ? (
    <Button component={Link} to={to} size="small" sx={{ p: 0, minWidth: 0 }}>
      {row.doc_code}
    </Button>
  ) : (
    row.doc_code
  );
}

function Threshold({ variant, onSaved }) {
  const { owner, run, busy } = useWarehouse();
  const [value, setValue] = useState(variant.min_stock_quantity ?? '');
  if (!owner)
    return (
      <Typography>
        Ngưỡng tối thiểu: {variant.min_stock_quantity == null ? 'Chưa thiết lập' : number(variant.min_stock_quantity)}
      </Typography>
    );
  const save = (min) =>
    run(() => api(`/warehouse/inventory/${variant.detail_id}/threshold`, { method: 'PUT', body: { min } }), 'Đã lưu ngưỡng tồn tối thiểu.')
      .then(onSaved)
      .catch(() => {});
  // Chỉ hiện 1 nút: chưa có ngưỡng hoặc đang sửa sang số khác → "Lưu ngưỡng"; đã lưu và không sửa → "Bỏ ngưỡng"
  const saved = variant.min_stock_quantity;
  const editing = saved == null || (value !== '' && Number(value) !== Number(saved));
  return (
    <Stack direction={{ xs: 'column', sm: 'row' }} spacing={1} sx={{ alignItems: { sm: 'center' } }}>
      <TextField
        size="small"
        type="number"
        label="Ngưỡng tồn tối thiểu"
        value={value}
        onChange={(e) => setValue(e.target.value)}
        slotProps={{ htmlInput: { min: 0, step: 1 } }}
        helperText="So với số có thể bán. Để trống = chưa thiết lập; 0 là một ngưỡng."
      />
      {editing ? (
        <Button
          variant="contained"
          disabled={busy || value === '' || Number(value) < 0 || !Number.isInteger(Number(value))}
          onClick={() => save(Number(value))}
        >
          Lưu ngưỡng
        </Button>
      ) : (
        <Button disabled={busy} onClick={() => (setValue(''), save(null))}>
          Bỏ ngưỡng
        </Button>
      )}
    </Stack>
  );
}

function StockCard({ id, kind, variant }) {
  const [page, setPage] = useState(0);
  const [size, setSize] = useState(20);
  const [type, setType] = useState('');
  const [from, setFrom] = useState('');
  const [to, setTo] = useState('');
  const qs = new URLSearchParams({ kind, page, size });
  if (type) qs.set('type', type);
  if (from) qs.set('from', from);
  if (to) qs.set('to', to);
  const { data, error, isLoading } = useSWR(`/warehouse/history/${id}?${qs}`, api, { keepPreviousData: true });
  const moves = kind === 'move';
  return (
    <Stack spacing={1.5}>
      <Stack direction={{ xs: 'column', sm: 'row' }} spacing={1} sx={{ alignItems: { sm: 'flex-end' } }}>
        {!moves && (
          <TextField
            select
            size="small"
            label="Nghiệp vụ"
            value={type}
            onChange={(e) => (setType(e.target.value), setPage(0))}
            sx={{ minWidth: 180 }}
          >
            <MenuItem value="">Tất cả</MenuItem>
            {['RECEIPT', 'ORDER_OUT', 'SUPPLIER_RETURN', 'ADJUSTMENT', 'RESTOCK'].map((t) => (
              <MenuItem key={t} value={t}>
                {movementLabel[t]}
              </MenuItem>
            ))}
          </TextField>
        )}
        {/* Ô lọc ngày và nút Bỏ lọc dùng chung */}
        <DateRangeFilter
          from={from}
          to={to}
          height={40}
          onChange={(range) => {
            setFrom(range.from);
            setTo(range.to);
            setPage(0);
          }}
        />
        <FilterResetButton
          height={40}
          disabled={!type && !from && !to}
          onClick={() => {
            setType('');
            setFrom('');
            setTo('');
            setPage(0);
          }}
        />
      </Stack>
      <Typography variant="caption" color="text.secondary">
        {moves
          ? 'Chuyển vị trí không làm thay đổi tổng tồn.'
          : 'Chỉ các nghiệp vụ làm thay đổi tổng tồn. “Tồn sau” tính ngược từ tồn hiện tại theo các biến động đã ghi. Cột “Vị trí lúc ghi” là nơi hàng vào/ra tại thời điểm đó; xếp hoặc chuyển kệ sau này xem ở tab “Lịch sử chuyển vị trí”.'}
      </Typography>
      {!moves && variant && (
        // Vị trí HIỆN TẠI của biến thể, để không nhầm với cột "Vị trí lúc ghi" của từng dòng lịch sử
        <Alert severity="info" icon={false}>
          Hiện tại: tồn {number(variant.stock_quantity)} ·{' '}
          {[
            ...variant.location_rows.filter((l) => l.quantity > 0).map((l) => `${l.label}: ${number(l.quantity)}`),
            ...(variant.unassigned_quantity > 0 ? [`Chưa xếp: ${number(variant.unassigned_quantity)}`] : [])
          ].join(' · ') || 'chưa có hàng'}
        </Alert>
      )}
      {data?.ledger_gap ? (
        <FlashAlert severity="info">
          Có {number(data.ledger_gap)} sản phẩm có từ trước khi hệ thống ghi lịch sử nên không có phiếu đi kèm.
        </FlashAlert>
      ) : null}
      {error ? (
        <Alert severity="error">{error.message}</Alert>
      ) : isLoading && !data ? (
        <CircularProgress size={24} aria-label="Đang tải lịch sử" />
      ) : (
        <DataTable
          rows={(data?.items || []).map((m) => ({ ...m, _key: m.adjustment_id }))}
          empty="Chưa có biến động trong phạm vi lọc."
          server={{ total: data?.total || 0, page, size, onPage: setPage, onSize: (s) => (setSize(s), setPage(0)) }}
          columns={
            moves
              ? [
                  { key: 'adjusted_at', label: 'Thời gian', render: (m) => when(m.adjusted_at) },
                  { key: 'from', label: 'Từ', render: (m) => m.source_label || 'Chưa xếp vị trí' },
                  { key: 'to', label: 'Đến', render: (m) => m.destination_label || 'Chưa xếp vị trí' },
                  { key: 'movement_quantity', label: 'Số lượng', align: 'right', render: (m) => number(m.movement_quantity) },
                  { key: 'actor_name', label: 'Người thực hiện' }
                ]
              : [
                  { key: 'adjusted_at', label: 'Thời gian', render: (m) => when(m.adjusted_at) },
                  { key: 'movement_type', label: 'Nghiệp vụ', render: (m) => movementLabel[m.movement_type] || m.movement_type },
                  { key: 'doc', label: 'Phiếu', render: (m) => <DocLink row={m} /> },
                  {
                    key: 'quantity_change',
                    label: 'Tăng / giảm',
                    align: 'right',
                    render: (m) => (
                      <Typography color={m.quantity_change > 0 ? 'success.main' : 'error.main'}>
                        {m.quantity_change > 0 ? '+' : ''}
                        {number(m.quantity_change)}
                      </Typography>
                    )
                  },
                  { key: 'balance_after', label: 'Tồn sau', align: 'right', render: (m) => number(m.balance_after) },
                  { key: 'place', label: 'Vị trí lúc ghi', render: (m) => m.source_label || m.destination_label || 'Chưa xếp' },
                  { key: 'actor_name', label: 'Người thực hiện' },
                  { key: 'reason', label: 'Ghi chú' }
                ]
          }
        />
      )}
    </Stack>
  );
}

/** Variant detail (Tồn kho → Chi tiết): figures, locations, holds/orders, stock card and moves. */
export default function InventoryDetail({ id, onClose, onChanged }) {
  const { owner } = useWarehouse();
  const [rawTab, setTab] = useState(0);
  const [printing, setPrinting] = useState(false);
  const { data: v, error, mutate } = useSWR(`/warehouse/inventory/${id}`, api);
  const hasOrders = Boolean(v && (v.holds.length || v.incoming.length || v.unheld_pending.length));
  // Đang ở tab "Đơn giữ & đang đặt" mà tab bị làm mờ (hết đơn) thì quay về Tổng quan
  const tab = rawTab === 2 && !hasOrders ? 0 : rawTab;
  // Đường dẫn trang hiện tại (đang mở chi tiết) để trang Vị trí kho có nút "Quay lại chi tiết"
  const here = useLocation();
  const backQs = `&back=${encodeURIComponent(here.pathname + here.search)}`;
  return (
    <>
    <Dialog open onClose={onClose} fullWidth maxWidth="lg">
      <DialogTitle>
        {v ? `${v.product_name} · ${v.color} · ${v.size}` : 'Chi tiết biến thể'}
        {v && (
          <Stack direction="row" spacing={1} sx={{ alignItems: 'center', flexWrap: 'wrap' }}>
            <Typography variant="body2" color="text.secondary">
              {skuLabel(v)} · Mã vạch {v.barcode || 'chưa có'} · {v.category_name || 'Chưa có danh mục'}
            </Typography>
            <Button
              size="small"
              variant="outlined"
              disabled={!v.barcode}
              title={v.barcode ? undefined : 'Biến thể chưa có mã vạch. Mở Sửa sản phẩm và lưu lại để hệ thống tự gán mã.'}
              onClick={() => setPrinting(true)}
            >
              In tem
            </Button>
          </Stack>
        )}
      </DialogTitle>
      <DialogContent>
        {error ? (
          <Alert severity="error">{error.message}</Alert>
        ) : !v ? (
          <CircularProgress aria-label="Đang tải chi tiết" />
        ) : (
          <>
            <Tabs value={tab} onChange={(_, t) => setTab(t)} variant="scrollable" sx={{ mb: 2 }}>
              <Tab value={0} label="Tổng quan" />
              <Tab value={1} label={`Vị trí (${v.location_rows.filter((l) => l.quantity > 0).length})`} />
              {/* Không có đơn giữ / phiếu đặt nào thì làm mờ tab này, không bấm vào được */}
              <Tab value={2} disabled={!hasOrders} label={`Đơn giữ & đang đặt (${v.holds.length + v.incoming.length})`} />
              <Tab value={3} label="Lịch sử biến động tồn kho" />
              <Tab value={4} label="Lịch sử chuyển vị trí" />
            </Tabs>
            {tab === 0 && (
              <Stack spacing={2}>
                <Box sx={{ display: 'grid', gridTemplateColumns: { xs: 'repeat(2, minmax(0, 1fr))', sm: 'repeat(3, minmax(0, 1fr))' }, gap: 1 }}>
                  <Figure label="Tổng tồn" value={number(v.stock_quantity)} />
                  <Figure label="Đã xếp vị trí" value={number(v.assigned_quantity)} />
                  <Figure label="Chưa xếp vị trí" value={number(v.unassigned_quantity)} />
                </Box>
                <Stack direction="row" spacing={1} sx={{ alignItems: 'center' }}>
                  <Chip color={stockStateColor[v.stock_state]} variant="outlined" label={stockStateLabel[v.stock_state]} />
                  <Typography variant="body2" color="text.secondary">
                    {v.stock_state === 'OUT'
                      ? 'Căn cứ: tổng tồn = 0.'
                      : v.min_stock_quantity == null
                        ? 'Chưa thiết lập ngưỡng — không đánh giá sắp hết.'
                        : `Căn cứ: có thể bán ${number(v.available_quantity)} so với ngưỡng ${number(v.min_stock_quantity)}.`}
                  </Typography>
                </Stack>
                <Threshold variant={v} onSaved={() => (mutate(), onChanged())} />
                {v.unassigned_quantity > 0 && (
                  <Alert
                    severity="warning"
                    action={
                      owner && (
                        <Button color="inherit" size="small" component={Link} to={`/warehouse/locations?variant=${v.detail_id}&place=1${backQs}`}>
                          Xếp lên kệ
                        </Button>
                      )
                    }
                  >
                    Còn {number(v.unassigned_quantity)} sản phẩm chưa xếp vị trí.
                  </Alert>
                )}
                {v.hold_shortage > 0 && <Alert severity="error">Đơn đang giữ nhiều hơn tồn {number(v.hold_shortage)} sản phẩm.</Alert>}
                <Typography variant="body2">
                  {v.days_without_sale == null
                    ? 'Tồn lâu: chưa đủ dữ liệu (chưa có lịch sử nhập/bán).'
                    : v.never_sold
                      ? `Chưa bán lần nào; ${number(v.days_without_sale)} ngày kể từ lần nhập đầu tiên được ghi.`
                      : `${number(v.days_without_sale)} ngày kể từ lần xuất bán gần nhất (${when(v.last_sale_at)}).`}
                </Typography>
                {owner && (
                  <Alert severity={v.stock_value == null ? 'warning' : 'info'} icon={false}>
                    {v.stock_value == null ? (
                      <>Chưa rõ giá nhập: {v.cost_note}. Chưa tính được giá trị tồn.</>
                    ) : (
                      <>
                        Giá nhập trung bình {v.unit_cost == null ? '—' : money(v.unit_cost)} · Giá trị tồn{' '}
                        {money(v.stock_value)}
                      </>
                    )}
                  </Alert>
                )}
                <Stack direction="row" spacing={1} sx={{ flexWrap: 'wrap', gap: 1 }}>
                  {owner && (
                    <Button variant="contained" component={Link} to={`/warehouse/locations?variant=${v.detail_id}&move=1${backQs}`}>
                      Xếp / chuyển vị trí
                    </Button>
                  )}
                  <Button variant="outlined" component={Link} to={`/warehouse/locations?variant=${v.detail_id}${backQs}`}>
                    Xem trên sơ đồ kho
                  </Button>
                  <Button variant="outlined" component={Link} to={`/warehouse/counts?variant=${v.detail_id}&new=1`}>
                    Lập phiếu kiểm kê
                  </Button>
                </Stack>
              </Stack>
            )}
            {tab === 1 && (
              <DataTable
                rows={[
                  ...v.location_rows.map((l) => ({ ...l, _key: l.product_location_id })),
                  { _key: 'unplaced', label: 'Chưa xếp vị trí', quantity: v.unassigned_quantity }
                ]}
                columns={[
                  { key: 'label', label: 'Vị trí' },
                  { key: 'quantity', label: 'Số lượng', align: 'right', render: (l) => number(l.quantity) },
                  { key: 'description', label: 'Mô tả tại vị trí', render: (l) => l.description || '—' },
                  { key: 'updated_at', label: 'Cập nhật', render: (l) => (l.updated_at ? when(l.updated_at) : '—') },
                  ...(owner
                    ? [
                        {
                          key: 'action',
                          label: '',
                          align: 'right',
                          render: (l) =>
                            l._key === 'unplaced' && l.quantity > 0 ? (
                              <Button size="small" component={Link} to={`/warehouse/locations?variant=${v.detail_id}&place=1${backQs}`}>
                                Xếp lên kệ
                              </Button>
                            ) : null
                        }
                      ]
                    : [])
                ]}
              />
            )}
            {tab === 2 && (
              <Stack spacing={2}>
                <Typography variant="subtitle1">Đơn đang giữ hàng</Typography>
                <DataTable
                  rows={v.holds.map((h) => ({ ...h, _key: h.order_item_id }))}
                  empty="Không có đơn nào đang giữ biến thể này."
                  columns={[
                    {
                      key: 'order_number',
                      label: 'Đơn',
                      render: (h) => (
                        <Button
                          component={Link}
                          to={h.order_type === 'Online' ? `/orders/${h.order_id}` : `/in-store-sales/history/${h.order_id}`}
                          size="small"
                        >
                          {h.order_number}
                        </Button>
                      )
                    },
                    { key: 'order_status', label: 'Trạng thái đơn' },
                    { key: 'reserved_quantity', label: 'Đang giữ', align: 'right', render: (h) => number(h.reserved_quantity) },
                    { key: 'since', label: 'Giữ từ', render: (h) => when(h.stock_hold_created_at || h.order_date) }
                  ]}
                />
                {v.unheld_pending.length > 0 && (
                  <Alert severity="info">
                    Đơn online chờ xác nhận nhưng chưa giữ hàng: {v.unheld_pending.map((o) => o.order_number).join(', ')}.
                  </Alert>
                )}
                <Typography variant="subtitle1">Đang đặt chưa nhận</Typography>
                <DataTable
                  rows={v.incoming.map((o) => ({ ...o, _key: `${o.order_id}-${o.ordered}` }))}
                  empty="Không có phiếu đặt đã xác nhận nào còn chờ nhận."
                  columns={[
                    {
                      key: 'order_code',
                      label: 'Phiếu đặt',
                      render: (o) => (
                        <Button component={Link} to={`/warehouse/orders?id=${o.order_id}`} size="small">
                          {orderCode(o.order_id)}
                        </Button>
                      )
                    },
                    { key: 'supplier', label: 'Nhà cung cấp' },
                    { key: 'order_date', label: 'Ngày đặt', render: (o) => when(o.order_date) },
                    { key: 'ordered', label: 'Đặt', align: 'right', render: (o) => number(o.ordered) },
                    { key: 'received', label: 'Đã nhận', align: 'right', render: (o) => number(o.received) },
                    { key: 'remaining', label: 'Còn chờ', align: 'right', render: (o) => number(o.remaining) }
                  ]}
                />
              </Stack>
            )}
            {tab === 3 && <StockCard id={id} kind="stock" variant={v} />}
            {tab === 4 && <StockCard id={id} kind="move" />}
          </>
        )}
      </DialogContent>
      <DialogActions>
        <Button onClick={onClose}>Đóng</Button>
      </DialogActions>
    </Dialog>
    {/* Rendered after the detail dialog so it opens on top of it. */}
    {printing && v && <BarcodePrintDialog variants={[v]} onClose={() => setPrinting(false)} />}
    </>
  );
}
