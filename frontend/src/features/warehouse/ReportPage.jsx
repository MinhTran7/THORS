import { useState } from 'react';
import { useSearchParams } from 'react-router-dom';
import { Alert, Button, Checkbox, CircularProgress, Stack, TextField, Typography } from '@mui/material';
import useSWR from 'swr';
import MainCard from 'components/MainCard';
import CategoryTreeSelect from 'components/CategoryTreeSelect';
import { api } from 'services/http';
import { DateRangeFilter, FilterResetButton } from 'features/account/components/Blocks';
import { DataTable, Metrics, Title, useAutoHide, ERROR_MS, lastScannedCode, selectOnEnter } from './components';
import { money, number, warehouseCategories } from './model';
import { exportSheet } from './excelWorkbook';

const today = () => new Date().toLocaleDateString('sv-SE');
const monthStart = () => `${today().slice(0, 8)}01`;
const dayLabel = (d) => new Date(d).toLocaleDateString('vi-VN');

// Hàng tăng / giảm từ đâu: tên dễ hiểu cho người không làm kho (khớp movement_type ở backend)
const IN_PARTS = [
  ['in_RECEIPT', 'Nhập từ nhà cung cấp'],
  ['in_RESTOCK', 'Khách trả lại'],
  ['in_ADJUSTMENT', 'Kiểm kê thấy dư']
];
const OUT_PARTS = [
  ['out_ORDER_OUT', 'Bán cho khách'],
  ['out_SUPPLIER_RETURN', 'Trả nhà cung cấp'],
  ['out_ADJUSTMENT', 'Kiểm kê thấy thiếu / hỏng']
];
const sumOf = (rows, key) => rows.reduce((n, r) => n + Number(r[key] || 0), 0);
// "Bán cho khách 12 · Khách trả lại 1": chỉ ghi phần khác 0
const partsText = (source, parts) =>
  parts
    .filter(([k]) => Number(source[k] || 0) > 0)
    .map(([k, label]) => `${label} ${number(source[k])}`)
    .join(' · ');

/** Số trong ô kèm dòng nhỏ ghi rõ từ đâu ra (vd 9 — Nhập từ nhà cung cấp 8 · Khách trả lại 1). */
function FlowCell({ row, total, parts }) {
  const detail = partsText(row, parts);
  return (
    <>
      <Typography>{number(total)}</Typography>
      {detail && (
        <Typography variant="caption" color="text.secondary" sx={{ display: 'block', whiteSpace: 'normal', maxWidth: 180, ml: 'auto' }}>
          {detail}
        </Typography>
      )}
    </>
  );
}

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
  // Chỉ hiện sản phẩm có nhập / xuất hoặc còn hàng trong kỳ (bỏ ô "hiện cả sản phẩm không nhập / bán")
  const onlyMoving = true;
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

  useAutoHide(exportError, () => setExportError(''), ERROR_MS); // báo lỗi tự ẩn sau 6 giây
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
  // Tổng từng nguồn tăng / giảm trên các dòng đang lọc
  const flowTotals = Object.fromEntries([...IN_PARTS, ...OUT_PARTS].map(([k]) => [k, sumOf(items, k)]));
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
          { header: 'Có lúc đầu', key: 'opening', width: 11 },
          ...IN_PARTS.map(([key, header]) => ({ header, key, width: 14 })),
          { header: 'Tổng nhập thêm', key: 'increase', width: 13 },
          ...OUT_PARTS.map(([key, header]) => ({ header, key, width: 14 })),
          { header: 'Tổng xuất đi', key: 'decrease', width: 13 },
          { header: 'Còn lại cuối kỳ', key: 'closing', width: 13 },
          ...(cost
            ? [
                { header: 'Tiền hàng lúc đầu', key: 'opening_value', width: 16 },
                { header: 'Giá nhập trung bình / cái', key: 'unit_cost', width: 16 },
                { header: 'Tiền hàng còn lại', key: 'closing_value', width: 16 }
              ]
            : [])
        ],
        rows: rows.map((r) => ({
          ...r,
          ...(cost
            ? {
                opening_value: r.opening_value == null ? 'Chưa có giá nhập' : Number(r.opening_value),
                unit_cost: r.closing_value == null ? 'Chưa có giá nhập' : r.unit_cost == null ? '' : Number(r.unit_cost),
                closing_value: r.closing_value == null ? 'Chưa có giá nhập' : Number(r.closing_value)
              }
            : {})
        })),
        notes: [
          `Từ ngày ${dayLabel(from)} đến hết ngày ${dayLabel(to)}; ${rows.length} sản phẩm (${picked.size ? 'đã chọn' : 'theo bộ lọc'}).`,
          'Còn lại cuối kỳ = Có lúc đầu + Nhập thêm − Xuất đi.',
          ...(gaps ? [`${gaps} sản phẩm có hàng từ trước khi dùng hệ thống, chưa rõ nguồn: số "Có lúc đầu" của các dòng này có thể chưa đúng.`] : []),
          ...(cost ? ['Tiền hàng = số cái × giá nhập trung bình. Hàng chưa có giá nhập không được tính tiền.'] : [])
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
        subtitle="Trong khoảng ngày bạn chọn: lúc đầu có bao nhiêu hàng, nhập thêm bao nhiêu, bán / xuất đi bao nhiêu và cuối cùng còn lại bao nhiêu."
        action={
          <Stack direction="row" spacing={1}>
            <Button variant="outlined" disabled={!picked.size && !items.length} onClick={exportExcel}>
              {picked.size ? `Xuất Excel (${picked.size} đã chọn)` : 'Xuất Excel'}
            </Button>
          </Stack>
        }
      />
      <MainCard sx={{ mb: 2 }}>
        <Stack direction={{ xs: 'column', md: 'row' }} spacing={1.5} useFlexGap flexWrap="wrap" sx={{ alignItems: { md: 'flex-end' } }}>
          {/* Ô lọc ngày dùng chung; để trống thì về mặc định đầu tháng → hôm nay */}
          <DateRangeFilter from={from} to={to} height={40} allowAll={false} onChange={(range) => set(range)} />
          <TextField
            size="small"
            placeholder="Tìm tên, mã SP, mã vạch"
            value={q}
            onChange={(e) => setQ(lastScannedCode(e.target.value))}
            onBlur={() => set({ q: q.trim() })}
            onKeyDown={(e) => {
              if (e.key !== 'Enter') return;
              set({ q: q.trim() });
              selectOnEnter(e);
            }}
            sx={{ flex: { xs: 1, md: '1 1 220px' } }}
            slotProps={{ htmlInput: { 'aria-label': 'Tìm trong báo cáo' } }}
          />
          <CategoryTreeSelect categories={warehouseCategories(inv?.categories)} value={categoryId} onChange={(id) => set({ categoryId: id })} />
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
              ['Có lúc đầu', t.opening, `cái · đầu ngày ${dayLabel(from)}`],
              ['Nhập thêm', t.increase, partsText(flowTotals, IN_PARTS) || 'Không có hàng nhập thêm'],
              ['Xuất đi', t.decrease, partsText(flowTotals, OUT_PARTS) || 'Không có hàng xuất đi'],
              ['Còn lại cuối kỳ', t.closing, `cái · cuối ngày ${dayLabel(to)}`],
              ...(cost
                ? [
                    [
                      'Tiền hàng còn lại',
                      0,
                      `Lúc đầu ${money(t.opening_value)}${
                        t.unvalued_quantity ? ` · chưa tính ${number(t.unvalued_quantity)} cái chưa có giá nhập` : ''
                      }`,
                      null,
                      false,
                      money(t.closing_value)
                    ]
                  ]
                : [])
            ]}
          />
          {/* Cách ra con số cuối: đọc một dòng là hiểu */}
          <Alert severity="info" icon={false} sx={{ mb: 2 }}>
            Có lúc đầu <b>{number(t.opening)}</b> + nhập thêm <b>{number(t.increase)}</b> − xuất đi <b>{number(t.decrease)}</b> = còn
            lại <b>{number(t.closing)}</b> cái.
            {t.ledger_gaps > 0 &&
              ` ${number(t.ledger_gaps)} sản phẩm có hàng từ trước khi dùng hệ thống nên số "có lúc đầu" của chúng có thể chưa đúng.`}
          </Alert>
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
                  : 'Muốn xuất Excel chỉ vài sản phẩm thì tick ô đầu dòng; không tick thì xuất cả danh sách.'}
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
                        {r.product_code} · {r.color} / {r.size}
                      </Typography>
                    </>
                  )
                },
                { key: 'opening', label: 'Có lúc đầu', align: 'right', render: (r) => number(r.opening) },
                {
                  key: 'increase',
                  label: 'Nhập thêm',
                  align: 'right',
                  render: (r) => <FlowCell row={r} total={r.increase} parts={IN_PARTS} />
                },
                {
                  key: 'decrease',
                  label: 'Xuất đi',
                  align: 'right',
                  render: (r) => <FlowCell row={r} total={r.decrease} parts={OUT_PARTS} />
                },
                { key: 'closing', label: 'Còn lại cuối kỳ', align: 'right', render: (r) => <b>{number(r.closing)}</b> },
                ...(cost
                  ? [
                      {
                        key: 'opening_value',
                        label: 'Tiền hàng lúc đầu',
                        align: 'right',
                        render: (r) => (r.opening_value == null ? 'Chưa có giá nhập' : money(r.opening_value))
                      },
                      {
                        key: 'unit_cost',
                        label: 'Giá nhập trung bình / cái',
                        align: 'right',
                        render: (r) => (r.closing_value == null ? 'Chưa có giá nhập' : r.unit_cost == null ? '—' : money(r.unit_cost))
                      },
                      {
                        key: 'closing_value',
                        label: 'Tiền hàng còn lại',
                        align: 'right',
                        render: (r) => (r.closing_value == null ? <span title={r.cost_note}>Chưa có giá nhập</span> : money(r.closing_value))
                      }
                    ]
                  : []),
                {
                  key: 'ledger_gap',
                  label: 'Ghi chú',
                  render: (r) =>
                    r.ledger_gap ? (
                      <Typography variant="body2" color="warning.main">
                        {number(Math.abs(r.ledger_gap))} cái có từ trước khi dùng hệ thống, chưa rõ nguồn
                      </Typography>
                    ) : (
                      ''
                    )
                }
              ]}
            />
          </MainCard>
        </>
      ) : null}
    </>
  );
}
