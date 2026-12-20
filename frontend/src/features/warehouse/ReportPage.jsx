import { useState } from 'react';
import { useSearchParams } from 'react-router-dom';
import { Alert, Box, Button, CircularProgress, Stack, TextField, Typography } from '@mui/material';
import { DownOutlined, RightOutlined } from '@ant-design/icons';
import useSWR from 'swr';
import MainCard from 'components/MainCard';
import { api } from 'services/http';
import { DateRangeFilter, FilterResetButton } from 'features/account/components/Blocks';
import { DataTable, Metrics, Title, useAutoHide, ERROR_MS, lastScannedCode, selectOnEnter } from './components';
import { money, number } from './model';
import { exportSheet } from './excelWorkbook';

/** Ngày hôm nay dạng yyyy-mm-dd. */
const today = () => new Date().toLocaleDateString('sv-SE');
/** Ngày đầu tháng này dạng yyyy-mm-dd. */
const monthStart = () => `${today().slice(0, 8)}01`;
/** Ngày dạng Việt Nam, vd 19/12/2026. */
const dayLabel = (d) => new Date(d).toLocaleDateString('vi-VN');

// Cộng tiền; một dòng thiếu giá thì tổng cũng là "chưa có giá" (null)
const addMoney = (a, b) => (a == null || b == null ? null : Number(a) + Number(b));
/** Số tiền, hoặc "Chưa có giá nhập" nếu không tính được. */
const moneyOrMissing = (v) => (v == null ? 'Chưa có giá nhập' : money(v));

/** Gộp các màu/size của cùng một sản phẩm thành một dòng; giữ danh sách màu/size để bấm mở ra. */
function byProduct(items) {
  const groups = new Map();
  items.forEach((r) => {
    const g = groups.get(r.product_code);
    if (!g) {
      groups.set(r.product_code, { ...r, variants: [r] });
      return;
    }
    g.variants.push(r);
    ['increase', 'decrease', 'closing'].forEach((k) => (g[k] = Number(g[k] || 0) + Number(r[k] || 0)));
    g.closing_value = addMoney(g.closing_value, r.closing_value);
  });
  return [...groups.values()];
}

/**
 * Báo cáo tồn kho gọn cho hộ kinh doanh: tháng này nhập bao nhiêu, bán / xuất bao nhiêu, kho còn bao nhiêu và đáng
 * bao nhiêu tiền. Mỗi dòng là một sản phẩm, bấm để xem từng màu/size. File Excel vẫn đủ chi tiết (đầu kỳ, nhập, xuất,
 * cuối kỳ theo màu/size, kèm tiền) để làm sổ sách. Số liệu tính ở backend từ thẻ kho.
 */
export default function ReportPage() {
  const [params, setParams] = useSearchParams();
  const from = params.get('from') || monthStart();
  const to = params.get('to') || today();
  const [q, setQ] = useState(params.get('q') || '');
  const [open, setOpen] = useState(() => new Set());
  /** Đổi bộ lọc trên URL (giá trị trống thì bỏ khỏi URL). */
  const set = (patch) => {
    const next = new URLSearchParams(params);
    Object.entries(patch).forEach(([k, v]) => (v === '' || v == null ? next.delete(k) : next.set(k, v)));
    setParams(next, { replace: true });
  };
  // Chỉ hiện sản phẩm có nhập / xuất hoặc còn hàng trong kỳ
  const qs = new URLSearchParams({ from, to, onlyMoving: true });
  if (params.get('q')) qs.set('q', params.get('q'));
  const { data, error, isLoading } = useSWR(`/warehouse/inventory/report?${qs}`, api, { keepPreviousData: true });
  const [exportError, setExportError] = useState('');
  useAutoHide(exportError, () => setExportError(''), ERROR_MS); // báo lỗi tự ẩn sau 6 giây

  const t = data?.totals || {};
  const cost = data?.cost_visible;
  const items = data?.items || [];
  const products = byProduct(items);
  /** Mở / đóng danh sách màu/size của một sản phẩm. */
  const toggle = (code) =>
    setOpen((prev) => {
      const next = new Set(prev);
      if (next.has(code)) next.delete(code);
      else next.add(code);
      return next;
    });
  // Dòng sản phẩm, và ngay dưới là các màu/size của nó khi đang mở
  const rows = products.flatMap((p) => [
    { ...p, _kind: 'product', _key: `p${p.product_code}`, _expanded: open.has(p.product_code) },
    ...(open.has(p.product_code)
      ? p.variants.map((v) => ({ ...v, _kind: 'variant', _key: `v${v.detail_id}`, _sx: { bgcolor: 'action.hover' }, _noIndex: true }))
      : [])
  ]);

  // Excel giống hệt màn hình: cùng cột; mỗi sản phẩm một dòng, các màu/size của nó ngay bên dưới; cuối có dòng tổng
  const excelMoney = (v) => (v == null ? 'Chưa có giá nhập' : Number(v));
  /** Xuất báo cáo nhập - xuất - tồn của khoảng ngày đang chọn ra file Excel. */
  const exportExcel = async () => {
    setExportError('');
    /** Một dòng của file Excel: số đầu kỳ, nhập, xuất, cuối kỳ (và tiền nếu có). */
    const line = (r, extra) => ({
      increase: Number(r.increase || 0),
      decrease: Number(r.decrease || 0),
      closing: Number(r.closing || 0),
      ...(cost ? { closing_value: excelMoney(r.closing_value) } : {}),
      ...extra
    });
    try {
      await exportSheet({
        fileName: `THORS_Bao_cao_ton_kho_${from}_${to}.xlsx`,
        sheetName: 'BaoCaoTonKho',
        columns: [
          { header: 'STT', key: 'no', width: 6 },
          { header: 'Sản phẩm', key: 'name', width: 34 },
          { header: 'Màu / Size', key: 'variant', width: 18 },
          { header: 'Nhập vào', key: 'increase', width: 11 },
          { header: 'Bán / xuất', key: 'decrease', width: 11 },
          { header: 'Còn lại', key: 'closing', width: 11 },
          ...(cost ? [{ header: 'Tiền hàng còn', key: 'closing_value', width: 18 }] : [])
        ],
        rows: products.flatMap((p, i) => [
          line(p, { no: i + 1, name: `${p.product_name} (${p.product_code})`, variant: `${number(p.variants.length)} màu/size` }),
          ...p.variants.map((v) => line(v, { variant: `${v.color} / ${v.size}` }))
        ]),
        total: line(t, { name: 'Tổng' }),
        notes: [`Từ ngày ${dayLabel(from)} đến hết ngày ${dayLabel(to)}. Còn lại = số còn trong kho cuối ngày ${dayLabel(to)}.`]
      });
    } catch (e) {
      setExportError(e.message);
    }
  };

  return (
    <>
      <Title
        title="Báo cáo tồn kho"
        back={{ to: '/warehouse/inventory', label: 'Quay lại Tồn kho' }}
        action={
          <Button variant="outlined" disabled={!products.length} onClick={exportExcel}>
            Xuất Excel
          </Button>
        }
      />
      <MainCard sx={{ mb: 2 }}>
        <Stack direction={{ xs: 'column', md: 'row' }} spacing={1.5} useFlexGap flexWrap="wrap" sx={{ alignItems: { md: 'flex-end' } }}>
          {/* Ô lọc ngày dùng chung (Tháng này / Tháng trước / tự chọn); để trống thì về đầu tháng → hôm nay */}
          <DateRangeFilter from={from} to={to} height={40} allowAll={false} onChange={(range) => set(range)} />
          <TextField
            size="small"
            placeholder="Tìm sản phẩm"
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
          <FilterResetButton
            height={40}
            disabled={[...params.keys()].filter((k) => k !== 'back').length === 0 && !q}
            onClick={() => {
              setQ('');
              // Giữ ?back= để nút "Quay lại Tồn kho" vẫn về đúng chỗ cũ
              const keep = new URLSearchParams();
              if (params.get('back')) keep.set('back', params.get('back'));
              setParams(keep, { replace: true });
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
          {/* 3 câu hỏi của chủ cửa hàng: nhập bao nhiêu, bán / xuất bao nhiêu, kho còn bao nhiêu (tiền chỉ chủ cửa hàng thấy) */}
          <Metrics
            items={[
              ['Nhập vào', t.increase, cost ? money(t.increase_value) : 'cái'],
              ['Bán / xuất đi', t.decrease, cost ? money(t.decrease_value) : 'cái'],
              ['Còn trong kho', t.closing, cost ? money(t.closing_value) : `cái · cuối ngày ${dayLabel(to)}`]
            ]}
          />
          <MainCard>
            <DataTable
              rows={rows}
              empty="Không có sản phẩm nào nhập hoặc xuất trong khoảng thời gian này."
              onRow={(r) => r._kind === 'product' && toggle(r.product_code)}
              columns={[
                {
                  key: 'name',
                  label: 'Sản phẩm',
                  render: (r) =>
                    r._kind === 'product' ? (
                      <Stack direction="row" spacing={1} sx={{ alignItems: 'center' }}>
                        <Box component="span" sx={{ color: 'text.secondary', fontSize: 12, width: 12 }} aria-hidden>
                          {r._expanded ? <DownOutlined /> : <RightOutlined />}
                        </Box>
                        <Box>
                          <Typography variant="subtitle2">{r.product_name}</Typography>
                          <Typography variant="caption" color="text.secondary">
                            {r.product_code} · {number(r.variants.length)} màu/size
                          </Typography>
                        </Box>
                      </Stack>
                    ) : (
                      <Typography variant="body2" sx={{ pl: 3.5 }}>
                        {r.color} / {r.size}
                      </Typography>
                    )
                },
                { key: 'increase', label: 'Nhập vào', align: 'right', render: (r) => number(r.increase) },
                { key: 'decrease', label: 'Bán / xuất', align: 'right', render: (r) => number(r.decrease) },
                { key: 'closing', label: 'Còn lại', align: 'right', render: (r) => <b>{number(r.closing)}</b> },
                ...(cost
                  ? [{ key: 'closing_value', label: 'Tiền hàng còn', align: 'right', render: (r) => moneyOrMissing(r.closing_value) }]
                  : [])
              ]}
            />
          </MainCard>
        </>
      ) : null}
    </>
  );
}
