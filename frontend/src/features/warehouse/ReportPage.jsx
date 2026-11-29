import { useState } from 'react';
import { Link, useSearchParams } from 'react-router-dom';
import { Alert, Button, Checkbox, CircularProgress, FormControlLabel, MenuItem, Stack, TextField, Typography } from '@mui/material';
import useSWR from 'swr';
import MainCard from 'components/MainCard';
import { api } from 'services/http';
import { DateRangeFilter, FilterResetButton } from 'features/account/components/Blocks';
import { DataTable, Metrics, Title } from './components';
import { money, number } from './model';
import { exportSheet } from './excelWorkbook';

const today = () => new Date().toLocaleDateString('sv-SE');
const monthStart = () => `${today().slice(0, 8)}01`;

/**
 * Nhập–xuất–tồn theo kỳ, computed by the backend from the same stock ledger as the stock card:
 * closing = opening + increase − decrease; location moves are not increases/decreases.
 */
export default function ReportPage() {
  const [params, setParams] = useSearchParams();
  const from = params.get('from') || monthStart();
  const to = params.get('to') || today();
  const [q, setQ] = useState(params.get('q') || '');
  const categoryId = params.get('categoryId') || '';
  const onlyMoving = params.get('all') !== '1';
  const set = (patch) => {
    const next = new URLSearchParams(params);
    Object.entries(patch).forEach(([k, v]) => (v === '' || v == null ? next.delete(k) : next.set(k, v)));
    setParams(next, { replace: true });
  };
  const qs = new URLSearchParams({ from, to, onlyMoving });
  if (params.get('q')) qs.set('q', params.get('q'));
  if (categoryId) qs.set('categoryId', categoryId);
  const { data, error, isLoading } = useSWR(`/warehouse/inventory/report?${qs}`, api, { keepPreviousData: true });
  const { data: inv } = useSWR('/warehouse/inventory?pageSize=1', api);
  const [exportError, setExportError] = useState('');
  const t = data?.totals || {};
  const cost = data?.cost_visible;
  // Rows ticked for export, kept across search / category / page changes; a new period clears them
  // because the stored figures belong to the period they were read for.
  const period = `${from}|${to}`;
  const [pick, setPick] = useState({ period, rows: new Map() });
  const picked = pick.period === period ? pick.rows : new Map();
  const togglePick = (rows, on) => {
    const next = new Map(picked);
    rows.forEach((r) => (on ? next.set(r.detail_id, r) : next.delete(r.detail_id)));
    setPick({ period, rows: next });
  };
  const items = data?.items || [];
  const allPicked = items.length > 0 && items.every((r) => picked.has(r.detail_id));
  const somePicked = items.some((r) => picked.has(r.detail_id));

  const exportExcel = async () => {
    setExportError('');
    // Standard Nhập – Xuất – Tồn layout: one row per variant, totals only (no per-movement-type split).
    const rows = picked.size ? [...picked.values()] : data.items;
    const gaps = rows.filter((r) => Number(r.ledger_gap || 0) !== 0).length;
    try {
      await exportSheet({
        fileName: `THORS_Nhap_Xuat_Ton_${from}_${to}.xlsx`,
        sheetName: 'NhapXuatTon',
        columns: [
          { header: 'Mã SP', key: 'product_code', width: 10 },
          { header: 'Sản phẩm', key: 'product_name', width: 30 },
          { header: 'Màu', key: 'color', width: 12 },
          { header: 'Size', key: 'size', width: 8 },
          { header: 'Lúc đầu', key: 'opening', width: 11 },
          { header: 'Nhập vào', key: 'increase', width: 13 },
          { header: 'Xuất ra', key: 'decrease', width: 13 },
          { header: 'Còn lại', key: 'closing', width: 11 },
          ...(cost
            ? [
                { header: 'Giá nhập TB', key: 'unit_cost', width: 14 },
                { header: 'Tiền hàng còn lại', key: 'closing_value', width: 16 }
              ]
            : [])
        ],
        rows: rows.map((r) => ({
          ...r,
          ...(cost
            ? {
                unit_cost: r.closing_value == null ? 'Chưa rõ giá nhập' : r.unit_cost == null ? '' : Number(r.unit_cost),
                closing_value: r.closing_value == null ? 'Chưa rõ giá nhập' : Number(r.closing_value)
              }
            : {})
        })),
        notes: [
          `Kỳ ${from} → ${to}; ${rows.length} sản phẩm (${picked.size ? 'đã chọn' : 'theo bộ lọc'}).`,
          'Còn lại = Lúc đầu + Nhập vào − Xuất ra. Nhập vào gồm nhập hàng, khách trả, kiểm kê thừa; Xuất ra gồm bán, trả nhà cung cấp, kiểm kê thiếu.',
          ...(gaps ? [`${gaps} sản phẩm thiếu lịch sử cũ: số lúc đầu có thể chưa chính xác.`] : []),
          ...(cost ? ['Giá nhập TB = giá nhập trung bình. Hàng chưa rõ giá nhập không tính vào tiền hàng.'] : [])
        ]
      });
    } catch (e) {
      setExportError(e.message);
    }
  };

  return (
    <>
      <Title
        title="Báo cáo tồn kho"
        subtitle="Số hàng nhập, xuất và tồn trong khoảng thời gian bạn chọn."
        action={
          <Stack direction="row" spacing={1}>
            <Button variant="outlined" component={Link} to="/warehouse/inventory">
              Quay lại kho
            </Button>
            <Button variant="outlined" disabled={!picked.size && !items.length} onClick={exportExcel}>
              {picked.size ? `Xuất Excel (${picked.size} đã chọn)` : 'Xuất Excel'}
            </Button>
          </Stack>
        }
      />
      <MainCard sx={{ mb: 2 }}>
        <Stack direction={{ xs: 'column', md: 'row' }} spacing={1.5} useFlexGap flexWrap="wrap" sx={{ alignItems: { md: 'flex-end' } }}>
          {/* Ô lọc ngày dùng chung; để trống thì về mặc định đầu tháng → hôm nay */}
          <DateRangeFilter from={from} to={to} height={40} onChange={(range) => set(range)} />
          <TextField
            size="small"
            placeholder="Tìm tên, mã SP, mã vạch"
            value={q}
            onChange={(e) => setQ(e.target.value)}
            onBlur={() => set({ q: q.trim() })}
            onKeyDown={(e) => e.key === 'Enter' && set({ q: q.trim() })}
            sx={{ flex: { xs: 1, md: '1 1 220px' } }}
            slotProps={{ htmlInput: { 'aria-label': 'Tìm trong báo cáo' } }}
          />
          <TextField
            select
            size="small"
            value={categoryId}
            onChange={(e) => set({ categoryId: e.target.value })}
            sx={{ minWidth: 160 }}
            slotProps={{ select: { displayEmpty: true, inputProps: { 'aria-label': 'Danh mục' } } }}
          >
            <MenuItem value="">Tất cả danh mục</MenuItem>
            {(inv?.categories || []).map((c) => (
              <MenuItem key={c.category_id} value={String(c.category_id)}>
                {c.category_name}
              </MenuItem>
            ))}
          </TextField>
          <FormControlLabel
            control={<Checkbox checked={!onlyMoving} onChange={(e) => set({ all: e.target.checked ? '1' : '' })} />}
            label="Hiện cả sản phẩm không nhập / xuất"
          />
          <FilterResetButton
            height={40}
            disabled={[...params.keys()].length === 0 && !q}
            onClick={() => {
              setQ('');
              setParams(new URLSearchParams(), { replace: true });
            }}
          />
        </Stack>
      </MainCard>
      {error && <Alert severity="error">{error.message}</Alert>}
      {exportError && <Alert severity="error">{exportError}</Alert>}
      {!data && isLoading ? (
        <CircularProgress aria-label="Đang tải báo cáo" />
      ) : data ? (
        <>
          <Metrics
            items={[
              ['Lúc đầu', t.opening, `Đầu ngày ${new Date(from).toLocaleDateString('vi-VN')}`],
              ['Nhập vào', t.increase, 'Nhập hàng, khách trả, kiểm kê thừa'],
              ['Xuất ra', t.decrease, 'Bán, trả nhà cung cấp, kiểm kê thiếu'],
              ['Còn lại', t.closing, `Cuối ngày ${new Date(to).toLocaleDateString('vi-VN')}`],
              ...(cost
                ? [
                    [
                      'Tiền hàng còn lại',
                      0,
                      t.unvalued_quantity
                        ? `${number(t.unvalued_quantity)} sản phẩm chưa rõ giá nhập, không tính · lúc đầu ${money(t.opening_value)}`
                        : `Tính theo giá nhập trung bình · lúc đầu ${money(t.opening_value)}`,
                      null,
                      false,
                      money(t.closing_value)
                    ]
                  ]
                : [])
            ]}
          />
          {t.ledger_gaps > 0 && (
            <Alert severity="info" sx={{ mb: 2 }}>
              {number(t.ledger_gaps)} sản phẩm thiếu lịch sử cũ nên số lúc đầu có thể chưa chính xác.
            </Alert>
          )}
          {!cost && (
            <Typography color="text.secondary" sx={{ mb: 1 }}>
              Giá nhập và tiền hàng chỉ hiển thị cho chủ cửa hàng.
            </Typography>
          )}
          <MainCard>
            <Stack direction="row" spacing={1} sx={{ mb: 1, alignItems: 'center', minHeight: 32 }}>
              <Typography variant="body2" color="text.secondary">
                {picked.size
                  ? `Đã chọn ${number(picked.size)} sản phẩm để xuất Excel.`
                  : 'Tick chọn sản phẩm để chỉ xuất những dòng đó; không chọn thì xuất toàn bộ kết quả lọc.'}
              </Typography>
              {picked.size > 0 && (
                <Button size="small" onClick={() => setPick({ period, rows: new Map() })}>
                  Bỏ chọn
                </Button>
              )}
            </Stack>
            <DataTable
              rows={items.map((r) => ({ ...r, _key: r.detail_id }))}
              empty="Không có sản phẩm nào nhập hoặc xuất trong khoảng thời gian này."
              columns={[
                {
                  key: 'pick',
                  label: (
                    <Checkbox
                      size="small"
                      checked={allPicked}
                      indeterminate={somePicked && !allPicked}
                      disabled={!items.length}
                      onChange={(e) => togglePick(items, e.target.checked)}
                      slotProps={{ input: { 'aria-label': 'Chọn tất cả sản phẩm đang lọc' } }}
                    />
                  ),
                  render: (r) => (
                    <Checkbox
                      size="small"
                      checked={picked.has(r.detail_id)}
                      onChange={(e) => togglePick([r], e.target.checked)}
                      slotProps={{ input: { 'aria-label': `Chọn ${r.product_name} ${r.color} ${r.size}` } }}
                    />
                  )
                },
                {
                  key: 'name',
                  label: 'Sản phẩm',
                  render: (r) => (
                    <>
                      <Typography variant="subtitle2">{r.product_name}</Typography>
                      <Typography variant="caption" color="text.secondary">
                        {r.product_code} · #{r.detail_id} · {r.color} / {r.size}
                      </Typography>
                    </>
                  )
                },
                { key: 'opening', label: 'Lúc đầu', align: 'right', render: (r) => number(r.opening) },
                {
                  key: 'increase',
                  label: 'Nhập vào',
                  align: 'right',
                  render: (r) => (
                    <span title={`Nhập hàng ${r.in_RECEIPT} · Khách trả ${r.in_RESTOCK} · Kiểm kê thừa ${r.in_ADJUSTMENT}`}>
                      {number(r.increase)}
                    </span>
                  )
                },
                {
                  key: 'decrease',
                  label: 'Xuất ra',
                  align: 'right',
                  render: (r) => (
                    <span title={`Bán ${r.out_ORDER_OUT} · Trả nhà cung cấp ${r.out_SUPPLIER_RETURN} · Kiểm kê thiếu ${r.out_ADJUSTMENT}`}>
                      {number(r.decrease)}
                    </span>
                  )
                },
                { key: 'closing', label: 'Còn lại', align: 'right', render: (r) => <b>{number(r.closing)}</b> },
                ...(cost
                  ? [
                      {
                        key: 'opening_value',
                        label: 'Tiền hàng lúc đầu',
                        align: 'right',
                        render: (r) => (r.opening_value == null ? 'Chưa rõ giá nhập' : money(r.opening_value))
                      },
                      {
                        key: 'unit_cost',
                        label: 'Giá nhập TB',
                        align: 'right',
                        render: (r) => (r.closing_value == null ? 'Chưa rõ giá nhập' : r.unit_cost == null ? '—' : money(r.unit_cost))
                      },
                      {
                        key: 'closing_value',
                        label: 'Tiền hàng còn lại',
                        align: 'right',
                        render: (r) => (r.closing_value == null ? <span title={r.cost_note}>Chưa rõ giá nhập</span> : money(r.closing_value))
                      }
                    ]
                  : []),
                {
                  key: 'ledger_gap',
                  label: 'Ghi chú',
                  render: (r) => (r.ledger_gap ? <Typography color="warning.main">Thiếu lịch sử cũ ({number(r.ledger_gap)})</Typography> : '')
                }
              ]}
            />
          </MainCard>
        </>
      ) : null}
    </>
  );
}
