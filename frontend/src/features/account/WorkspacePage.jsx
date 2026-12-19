import { useCallback, useEffect, useMemo, useState } from 'react';
import { Link, useNavigate } from 'react-router-dom';
import StatusCard from 'components/StatusCard';

import {
  Alert,
  Box,
  Button,
  Card,
  CardContent,
  CircularProgress,
  Grid,
  LinearProgress,
  MenuItem,
  Pagination,
  Stack,
  Table,
  TableBody,
  TableCell,
  TableHead,
  TableRow,
  TextField,
  Tooltip,
  Typography
} from '@mui/material';

import { BarChart } from '@mui/x-charts/BarChart';

import {
  AppstoreOutlined,
  ClockCircleOutlined,
  DatabaseOutlined,
  DollarOutlined,
  FacebookOutlined,
  GlobalOutlined,
  PlusOutlined,
  RiseOutlined,
  ShopOutlined,
  ShoppingOutlined,
  TeamOutlined,
  WarningOutlined
} from '@ant-design/icons';

import { useAuth } from 'features/auth/AuthProvider';
import { getDashboardSummary } from '../../services/dashboardService';
import PaymentShareChart from 'features/sales/components/PaymentShareChart';
import { DATE_PRESETS, DateRangeFilter, filterInputSx, presetRange } from './components/Blocks';
import { C, cardSx, outlineButtonSx, primaryButtonSx } from '../shippingaddress/theme';
import { PAGE_TYPE, pageTitleSx } from 'themes/pageType';

// Màu bổ sung theo Design System (PromotionPage.jsx)
const T = {
  title: '#0F172A',
  subtle: '#94A3B8',
  cyanText: '#0E7490',
  cream: '#FFF7AE',
  creamText: '#713F12'
};

// Màu 3 kênh bán trên biểu đồ / thanh tỷ trọng
// color: cột biểu đồ / thanh tỷ trọng; tint + iconColor: ô icon và nhãn % trong khung "Tỷ trọng theo kênh"
const CHANNELS = [
  { key: 'IN_STORE', label: 'Tại quầy', color: '#8EECF5', tint: '#E6FAFC', iconColor: '#0E7490', icon: <ShopOutlined /> },
  { key: 'WEB', label: 'Website', color: '#A78BFA', tint: '#F5F3FF', iconColor: '#5B21B6', icon: <GlobalOutlined /> },
  { key: 'FACEBOOK', label: 'Facebook', color: '#FDE68A', tint: '#FFF7AE', iconColor: '#713F12', icon: <FacebookOutlined /> }
];

// Màu cột lợi nhuận trên biểu đồ doanh thu theo ngày
const PROFIT_COLOR = '#4ADE80';

// ==========================================
// HELPERS
// ==========================================


const toNumber = (v) => Number(v ?? 0) || 0;
const money = (v) => `${toNumber(v).toLocaleString('vi-VN')} ₫`;
const count = (v) => toNumber(v).toLocaleString('vi-VN');

// Rút gọn cho trục biểu đồ: 1,2 tr / 350 N
function compactMoney(v) {
  const n = toNumber(v);
  if (Math.abs(n) >= 1000000) return `${(n / 1000000).toLocaleString('vi-VN', { maximumFractionDigits: 1 })} tr`;
  if (Math.abs(n) >= 1000) return `${Math.round(n / 1000).toLocaleString('vi-VN')} N`;
  return n.toLocaleString('vi-VN');
}

// Mốc trên trục biểu đồ: ngày "dd/MM", hoặc tháng "T1".."T12" khi lọc theo năm (date = "yyyy-MM")
const shortDate = (iso) => {
  const [, m, d] = String(iso).split('-');
  return d ? `${d}/${m}` : `T${Number(m)}`;
};

const yearRange = (y) => ({ from: `${y}-01-01`, to: `${y}-12-31` });

// ==========================================
// BUILDING BLOCKS
// ==========================================

function DashboardCard({ title, subtitle, action, children }) {
  return (
    <Card sx={{ ...cardSx, height: '100%' }}>
      <CardContent sx={{ p: { xs: 2.5, sm: 3.5 }, '&:last-child': { pb: { xs: 2.5, sm: 3.5 } } }}>
        <Stack direction="row" spacing={2} sx={{ mb: 2.5, justifyContent: 'space-between', alignItems: 'flex-start' }}>
          <Box>
            <Typography sx={{ fontWeight: 800, fontSize: 16, color: T.title }}>{title}</Typography>
            {subtitle && <Typography sx={{ fontSize: 13, color: C.muted, mt: 0.5 }}>{subtitle}</Typography>}
          </Box>
          {action}
        </Stack>
        {children}
      </CardContent>
    </Card>
  );
}

function EmptyState({ message }) {
  return (
    <Box
      sx={{
        minHeight: 160,
        display: 'flex',
        alignItems: 'center',
        justifyContent: 'center',
        textAlign: 'center',
        bgcolor: '#F8FAFC',
        border: `1.5px dashed ${C.border}`,
        borderRadius: 3,
        p: 3
      }}
    >
      <Typography sx={{ fontSize: 13.5, color: C.muted, maxWidth: 420, lineHeight: 1.6 }}>{message}</Typography>
    </Box>
  );
}

// Thẻ tổng quan cùng kiểu thẻ trang Sản phẩm / Danh mục / Kho (components/StatusCard): biểu tượng bên trái, số lớn, dòng chữ nhỏ.
// highlight (doanh thu) = xanh ngọc; warn (có việc cần xử lý) = cam; còn lại = xám. Thẻ có "to" thì bấm để mở trang đó.
// Dòng chữ nhỏ dưới số lớn: các ý nối bằng " · " được tách ra, mỗi ý một dòng (xếp dọc)
const NOTE_SEPARATOR = ' · ';
function noteLines(note) {
  if (typeof note !== 'string' || !note) return note;
  return note.split(NOTE_SEPARATOR).map((part) => (
    <Box key={part} component="span" sx={{ display: 'block' }}>
      {part}
    </Box>
  ));
}

function SummaryCard({ label, value, note, icon, highlight, warn, loading, to }) {
  const navigate = useNavigate();
  const tone = warn
    ? { tint: '#FFF7ED', color: '#B45309' }
    : highlight
      ? { tint: '#ECFEFF', color: '#0E7490' }
      : { tint: '#EEF2F6', color: '#0F172A' };
  return (
    <StatusCard
      tab={{ key: label, label, Icon: () => icon, bar: null, ...tone }}
      display={value ?? '—'}
      hint={loading ? '' : noteLines(note)}
      hintTitle={to ? `Bấm để mở: ${label}` : undefined}
      loading={loading}
      onClick={to ? () => navigate(to) : undefined}
      // Số tiền dài (7.754.000 đ): cỡ 20 để không rớt chữ đ xuống dòng
      valueSize={20}
    />
  );
}

function InfoRow({ label, value, loading }) {
  return (
    <Stack direction="row" sx={{ justifyContent: 'space-between', alignItems: 'center' }}>
      <Typography sx={{ fontSize: 13.5, color: C.muted }}>{label}</Typography>
      {loading ? (
        <CircularProgress size={16} sx={{ color: C.cyan }} />
      ) : (
        <Typography sx={{ fontSize: 14.5, fontWeight: 800, color: T.title }}>{value}</Typography>
      )}
    </Stack>
  );
}

// ==========================================
// THUẾ THEO NĂM (chỉ Owner)
// ==========================================

const TAX_BRACKETS = {
  EXEMPT: 'Doanh thu từ 1 tỷ trở xuống: miễn thuế TNCN và thuế GTGT',
  CHOICE: 'Doanh thu trên 1 tỷ đến 3 tỷ: thuế TNCN được chọn cách có lợi hơn, cộng thuế GTGT 1%',
  PROFIT: 'Doanh thu trên 3 tỷ: thuế TNCN bắt buộc tính theo lợi nhuận, cộng thuế GTGT 1%'
};

function TaxTile({ label, value, note, strong, children }) {
  return (
    <Box
      sx={{
        p: 2,
        borderRadius: 3,
        border: `1px solid ${strong ? C.cyan : C.border}`,
        bgcolor: strong ? '#E6FAFC' : C.surface,
        height: '100%'
      }}
    >
      <Typography sx={{ fontSize: 12.5, fontWeight: 600, color: C.muted }}>{label}</Typography>
      {children}
      <Typography sx={{ fontSize: 20, fontWeight: 800, color: T.title, mt: 0.75 }}>{value}</Typography>
      {note && <Typography sx={{ fontSize: 12, color: C.muted, mt: 0.5, lineHeight: 1.5 }}>{note}</Typography>}
    </Box>
  );
}

// Cách đóng thuế TNCN chủ cửa hàng đã chọn cho từng năm (chỉ lưu trên trình duyệt này)
const taxMethodKey = (year) => `thors:tax-method:${year}`;
const readTaxMethod = (year) => {
  try {
    return localStorage.getItem(taxMethodKey(year));
  } catch {
    return null;
  }
};

function TaxCard({ tax }) {
  const exempt = tax.bracket === 'EXEMPT';
  const choice = tax.bracket === 'CHOICE';
  // Trên 3 tỷ bắt buộc theo lợi nhuận; dưới 1 tỷ thì cách nào cũng 0 đ
  const [picked, setPicked] = useState(() => readTaxMethod(tax.year));
  useEffect(() => setPicked(readTaxMethod(tax.year)), [tax.year]);
  const method = tax.bracket === 'PROFIT' ? 'PROFIT' : picked === 'REVENUE' || picked === 'PROFIT' ? picked : tax.pitMethod || 'REVENUE';
  const pickMethod = (value) => {
    setPicked(value);
    try {
      localStorage.setItem(taxMethodKey(tax.year), value);
    } catch {
      // không lưu được thì chỉ áp dụng trong lần xem này
    }
  };
  const pit = exempt ? 0 : toNumber(method === 'REVENUE' ? tax.pitByRevenue : tax.pitByProfit);
  const total = pit + toNumber(tax.vat);
  const pitNote = exempt
    ? 'Doanh thu chưa quá 1 tỷ: không phải nộp'
    : method === 'REVENUE'
      ? '0,5% × (doanh thu − 1 tỷ)'
      : `${tax.pitProfitRate}% × lợi nhuận` + (tax.bracket === 'PROFIT' ? ' (bắt buộc khi doanh thu trên 3 tỷ)' : '');
  return (
    <DashboardCard
      title={`Thuế năm ${tax.year}${tax.finished ? '' : ' (tạm tính đến hôm nay)'}`}
      subtitle={TAX_BRACKETS[tax.bracket]}
    >
      <Grid container spacing={2}>
        <Grid size={{ xs: 12, sm: 6, lg: 2.4 }}>
          <TaxTile
            label="Doanh thu cả năm"
            value={money(tax.revenue)}
            note={exempt ? `Còn ${money(tax.remainingToLimit)} nữa thì phải đóng thuế` : 'Toàn cửa hàng, đã trừ hoàn tiền'}
          />
        </Grid>
        <Grid size={{ xs: 12, sm: 6, lg: 2.4 }}>
          <TaxTile
            label="Lợi nhuận (doanh thu − chi phí)"
            value={money(tax.profit)}
            note={
              `Chi phí = giá vốn ${money(tax.costOfGoods)}` +
              (toNumber(tax.shrinkage) > 0 ? ` + hao hụt ${money(tax.shrinkage)}` : '') +
              (toNumber(tax.shrinkage) < 0 ? ` − tìm lại hàng mất ${money(-toNumber(tax.shrinkage))}` : '') +
              (toNumber(tax.otherIncome) > 0 ? ` · Thu nhập khác (hàng thừa) ${money(tax.otherIncome)}` : '') +
              (toNumber(tax.costMissingItems) > 0 ? ` · ${count(tax.costMissingItems)} dòng chưa có giá vốn` : '')
            }
          />
        </Grid>
        <Grid size={{ xs: 12, sm: 6, lg: 2.4 }}>
          <TaxTile label="Thuế TNCN" value={money(pit)} note={pitNote}>
            <TextField
              select
              fullWidth
              size="small"
              value={method}
              onChange={(event) => pickMethod(event.target.value)}
              slotProps={{ htmlInput: { 'aria-label': 'Cách đóng thuế TNCN' } }}
              sx={{ ...filterInputSx(34), mt: 1, '& .MuiSelect-select': { fontSize: 13 } }}
            >
              <MenuItem value="REVENUE" disabled={tax.bracket === 'PROFIT'}>
                Đóng theo doanh thu
              </MenuItem>
              <MenuItem value="PROFIT">Đóng theo lợi nhuận</MenuItem>
            </TextField>
          </TaxTile>
        </Grid>
        <Grid size={{ xs: 12, sm: 6, lg: 2.4 }}>
          <TaxTile label="Thuế GTGT" value={money(tax.vat)} note={exempt ? 'Không phải nộp' : '1% × doanh thu'} />
        </Grid>
        <Grid size={{ xs: 12, lg: 2.4 }}>
          <TaxTile label="Tổng thuế phải nộp" value={money(total)} note="TNCN + GTGT" strong />
        </Grid>
      </Grid>

      {choice && (
        <Box sx={{ mt: 2, p: 2, borderRadius: 3, bgcolor: '#F8FAFC', border: `1px dashed ${C.border}` }}>
          <Typography sx={{ fontSize: 13, fontWeight: 700, color: T.title, mb: 0.75 }}>So sánh 2 cách tính thuế TNCN</Typography>
          {[
            { key: 'REVENUE', label: 'Cách 1: 0,5% × (doanh thu − 1 tỷ)', value: tax.pitByRevenue },
            { key: 'PROFIT', label: 'Cách 2: 15% × (doanh thu − chi phí)', value: tax.pitByProfit }
          ].map((o) => (
            <Stack key={o.key} direction="row" sx={{ justifyContent: 'space-between', py: 0.5 }}>
              <Typography sx={{ fontSize: 13, color: method === o.key ? T.title : C.muted, fontWeight: method === o.key ? 700 : 400 }}>
                {o.label}
                {method === o.key && ' — đang chọn'}
                {tax.pitMethod === o.key && ' (có lợi hơn)'}
              </Typography>
              <Typography sx={{ fontSize: 13, fontWeight: 700, color: method === o.key ? T.title : C.muted }}>{money(o.value)}</Typography>
            </Stack>
          ))}
        </Box>
      )}

      <Typography sx={{ fontSize: 12, color: T.subtle, mt: 1.5 }}>
        Số liệu tham khảo, tính theo doanh thu đã thu tiền trong năm dương lịch; chi phí lấy theo giá vốn hàng đã bán.
      </Typography>
    </DashboardCard>
  );
}

// ==========================================
// DASHBOARD (OWNER = toàn cửa hàng, FAMILY_MEMBER = doanh số của mình)
// ==========================================

// Số sản phẩm mỗi trang trong bảng "Sản phẩm đã bán"
const SOLD_PAGE_SIZE = 5;
// Số biến thể mỗi trang trong bảng "Cảnh báo tồn kho"
const ALERT_PAGE_SIZE = 5;
const STOCK_OUT = 'OUT';
// Màu nhãn trạng thái tồn kho: hết hàng = đỏ, sắp hết = vàng
const OUT_TAG = { bg: '#FEE2E2', color: '#B91C1C' };
// Nút "Thêm sản phẩm mới": xanh ngọc nhạt (cùng màu thanh "Tại quầy"); nền nhạt nên chữ tối cho dễ đọc
const BRAND_BUTTON = { bg: '#8EECF5', hover: '#7DE3EE', text: '#0F172A' };
const brandButtonSx = {
  ...primaryButtonSx,
  bgcolor: BRAND_BUTTON.bg,
  color: BRAND_BUTTON.text,
  '&:hover': { ...primaryButtonSx['&:hover'], bgcolor: BRAND_BUTTON.hover, color: BRAND_BUTTON.text }
};
// Tiêu đề cột bảng (giống bảng "Sản phẩm đã bán")
const headCellSx = {
  bgcolor: C.surface,
  fontSize: PAGE_TYPE.th,
  fontWeight: 700,
  letterSpacing: 0.5,
  color: C.muted,
  textTransform: 'uppercase',
  py: 1.5
};

function StoreDashboard({ account }) {
  const owner = account?.role === 'OWNER';
  const [range, setRange] = useState(() => presetRange('7d'));
  // Xóa trống một ô ngày thì lấy lại khoảng 7 ngày (bảng điều khiển luôn cần một khoảng)
  // year: đang lọc theo năm (biểu đồ theo tháng); đổi ô ngày thì bỏ lọc năm
  const [year, setYear] = useState('');
  const changeRange = ({ from, to }) => {
    setYear('');
    setRange(from && to ? { from, to } : presetRange('7d'));
  };
  const changeYear = (value) => {
    setYear(value);
    setRange(value ? yearRange(value) : presetRange('7d'));
  };
  const monthly = Boolean(year);
  // Ô "Năm" chỉ liệt kê các năm có doanh thu (backend trả về data.years)
  const [years, setYears] = useState([]);
  const [data, setData] = useState(null);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState('');
  // Trang đang xem của bảng "Sản phẩm đã bán" (5 sản phẩm / trang); đổi khoảng lọc thì về trang 1
  const [soldPage, setSoldPage] = useState(1);
  useEffect(() => setSoldPage(1), [range.from, range.to, monthly]);
  // Trang đang xem của bảng "Cảnh báo tồn kho"
  const [alertPage, setAlertPage] = useState(1);

  // silent = tải lại nền (định kỳ / quay lại tab): không hiện thanh tải, lỗi mạng thoáng qua thì bỏ qua
  const load = useCallback(async (dates, isActive = () => true, silent = false) => {
    try {
      if (!silent) {
        setLoading(true);
        setError('');
      }
      const result = await getDashboardSummary(dates);
      if (!isActive()) return;
      setData(result);
      if (Array.isArray(result?.years)) setYears(result.years);
    } catch (err) {
      if (isActive() && !silent) setError(err?.message || 'Không thể tải số liệu bảng điều khiển.');
    } finally {
      if (isActive() && !silent) setLoading(false);
    }
  }, []);

  useEffect(() => {
    let active = true;
    const dates = { from: range.from, to: range.to, groupBy: monthly ? 'month' : 'day' };
    load(dates, () => active);
    // Không còn nút "Làm mới": số liệu tự cập nhật khi quay lại tab và mỗi phút khi tab đang mở
    const refresh = () => document.visibilityState === 'visible' && load(dates, () => active, true);
    const timer = setInterval(refresh, 60000);
    window.addEventListener('focus', refresh);
    document.addEventListener('visibilitychange', refresh);
    return () => {
      active = false;
      clearInterval(timer);
      window.removeEventListener('focus', refresh);
      document.removeEventListener('visibilitychange', refresh);
    };
  }, [range.from, range.to, monthly, load]);

  // "7 ngày", "tháng này"… hoặc "khoảng 01/11/2026 – 15/11/2026" khi chọn tay
  const presetHit = DATE_PRESETS.find((p) => {
    const r = presetRange(p.key);
    return r.from === range.from && r.to === range.to;
  });
  const viDate = (iso) => iso.split('-').reverse().join('/');
  const rangeLabel = year
    ? `năm ${year}`
    : presetHit
    ? presetHit.label.toLowerCase()
    : range.from === range.to
      ? `ngày ${viDate(range.from)}`
      : `khoảng ${viDate(range.from)} – ${viDate(range.to)}`;

  const soldProducts = data?.topProducts ?? [];
  const soldPages = Math.max(1, Math.ceil(soldProducts.length / SOLD_PAGE_SIZE));
  // Tải lại nền có thể làm danh sách ngắn đi: không để trang hiện tại vượt quá số trang
  const soldPageNow = Math.min(soldPage, soldPages);
  const soldOffset = (soldPageNow - 1) * SOLD_PAGE_SIZE;
  const soldRows = soldProducts.slice(soldOffset, soldOffset + SOLD_PAGE_SIZE);

  const sales = data?.sales;
  const stock = data?.stock;
  // Bảng "Cảnh báo tồn kho": phân trang giống "Sản phẩm đã bán"
  const alertItems = stock?.alerts ?? [];
  const alertPages = Math.max(1, Math.ceil(alertItems.length / ALERT_PAGE_SIZE));
  const alertPageNow = Math.min(alertPage, alertPages);
  const alertOffset = (alertPageNow - 1) * ALERT_PAGE_SIZE;
  const alertRows = alertItems.slice(alertOffset, alertOffset + ALERT_PAGE_SIZE);
  const pending = data?.pending;
  const shop = data?.shop;
  // Lọc theo năm: mỗi mốc là một tháng. Nếu backend còn trả theo ngày (chưa khởi động lại) thì gộp tại đây
  const daily = useMemo(() => {
    const rows = data?.daily ?? [];
    if (!monthly || !rows.some((d) => String(d.date).length > 7)) return rows;
    const months = new Map();
    rows.forEach((d) => {
      const key = String(d.date).slice(0, 7);
      const m = months.get(key) ?? { date: key };
      ['IN_STORE', 'WEB', 'FACEBOOK', 'total', 'cost', 'shrinkage', 'profit'].forEach((k) => {
        if (d[k] != null) m[k] = toNumber(m[k]) + toNumber(d[k]);
      });
      months.set(key, m);
    });
    return [...months.values()];
  }, [data, monthly]);
  const hasRevenue = daily.some((d) => toNumber(d.total) > 0);
  const stockAlerts = stock ? toNumber(stock.outOfStock) + toNumber(stock.lowStock) : null;
  const pendingTotal = pending ? toNumber(pending.pendingConfirmation) + toNumber(pending.awaitingPickup) : null;

  // ==========================================
  // SUMMARY CARDS
  // ==========================================

  const stockCard = {
    label: 'Cảnh báo kho',
    value: stock ? count(stockAlerts) : null,
    note: stock
      ? stock.thresholdSupported
        ? `${count(stock.outOfStock)} hết hàng · ${count(stock.lowStock)} sắp hết`
        : `${count(stock.outOfStock)} biến thể hết hàng`
      : '',
    icon: <WarningOutlined />,
    warn: stockAlerts > 0,
    to: '/warehouse/inventory?state=' + (stock && toNumber(stock.outOfStock) === 0 ? 'low' : 'out')
  };

  const summaryStats = owner
    ? [
        {
          label: 'Doanh thu thuần',
          value: sales ? money(sales.netRevenue) : null,
          note: sales ? `Đã thu ${money(sales.grossRevenue)} · Hoàn ${money(sales.refunded)}` : '',
          icon: <DollarOutlined />,
          highlight: true
        },
        {
          label: 'Lợi nhuận',
          value: sales ? money(sales.profit) : null,
          note: sales
            ? `Giá vốn ${money(sales.costOfGoods)}` +
              (toNumber(sales.shrinkage) > 0 ? ` · Hao hụt ${money(sales.shrinkage)}` : '') +
              (toNumber(sales.shrinkage) < 0 ? ` · Tìm lại hàng mất bù ${money(-toNumber(sales.shrinkage))}` : '') +
              (toNumber(sales.otherIncome) > 0 ? ` · Thu nhập khác (hàng thừa) ${money(sales.otherIncome)}` : '') +
              (toNumber(sales.costMissingItems) > 0 ? ` · ${count(sales.costMissingItems)} dòng chưa có giá vốn` : '')
            : '',
          icon: <RiseOutlined />,
          warn: sales ? toNumber(sales.profit) < 0 : false
        },
        {
          label: 'Đơn hàng mới',
          value: sales ? count(sales.ordersCreated) : null,
          note: sales ? `${count(sales.paidOrders)} đã thu tiền · ${count(sales.ordersCancelled)} hủy/từ chối` : '',
          icon: <ShoppingOutlined />
        },
        {
          label: 'Đơn online cần xử lý',
          value: pending ? count(pendingTotal) : null,
          note: pending ? `${count(pending.pendingConfirmation)} chờ xác nhận · ${count(pending.awaitingPickup)} chờ lấy hàng` : '',
          icon: <ClockCircleOutlined />,
          warn: pendingTotal > 0,
          to: '/orders'
        },
        stockCard
      ]
    : [
        {
          label: 'Doanh số của bạn',
          value: sales ? money(sales.netRevenue) : null,
          note: sales ? `Từ ${count(sales.paidOrders)} đơn đã thu tiền` : '',
          icon: <DollarOutlined />,
          highlight: true
        },
        {
          label: 'Đơn bạn đã tạo',
          value: sales ? count(sales.ordersCreated) : null,
          note: sales ? `${count(sales.ordersCancelled)} đơn hủy/từ chối` : '',
          icon: <ShoppingOutlined />
        },
        {
          label: 'Giá trị đơn trung bình',
          value: sales ? money(sales.averageOrderValue) : null,
          note: 'Trên các đơn đã thu tiền',
          icon: <AppstoreOutlined />
        },
        stockCard
      ];

  // ==========================================
  // CHART + CHANNEL SHARE
  // ==========================================

  const chartSeries = CHANNELS.map((c) => ({
    id: c.key,
    label: c.label,
    color: c.color,
    stack: 'revenue',
    data: daily.map((d) => toNumber(d[c.key])),
    valueFormatter: (v) => money(v)
  }));
  // Cột lợi nhuận đứng riêng cạnh cột doanh thu (không chồng lên) ở mỗi mốc ngày — chỉ Owner
  if (owner && daily.some((d) => d.profit != null)) {
    chartSeries.push({
      id: 'PROFIT',
      label: 'Lợi nhuận',
      color: PROFIT_COLOR,
      stack: 'profit',
      data: daily.map((d) => toNumber(d.profit)),
      valueFormatter: (v) => money(v)
    });
  }

  const channelRows = CHANNELS.map((c) => {
    const row = sales?.byChannel?.[c.key] ?? {};
    const net = toNumber(row.netRevenue);
    const totalNet = toNumber(sales?.netRevenue);
    return { ...c, net, orders: toNumber(row.ordersCreated), share: totalNet > 0 ? Math.round((net / totalNet) * 100) : 0 };
  });

  // ==========================================
  // QUICK ACTIONS
  // ==========================================

  const quickActions = owner
    ? [
        { to: '/in-store-sales', label: 'Bán tại quầy', icon: <ShopOutlined /> },
        { to: '/facebook', label: 'Facebook', icon: <FacebookOutlined /> },
        { to: '/warehouse/inventory', label: 'Tồn kho', icon: <DatabaseOutlined /> },
        { to: '/categories', label: 'Danh mục', icon: <AppstoreOutlined /> },
        { to: '/family', label: 'Thành viên', icon: <TeamOutlined /> }
      ]
    : [
        { to: '/facebook', label: 'Facebook', icon: <FacebookOutlined /> },
        { to: '/warehouse/inventory', label: 'Tồn kho', icon: <DatabaseOutlined /> },
        { to: '/in-store-sales/history', label: 'Đơn tại quầy', icon: <ShoppingOutlined /> }
      ];

  return (
    <Box sx={{ maxWidth: 1440, mx: 'auto', pb: 6, color: C.text }}>
      {/* PAGE HEADER */}
      <Box sx={{ display: 'flex', justifyContent: 'space-between', alignItems: 'flex-end', flexWrap: 'wrap', gap: 2, mb: 3 }}>
        <Box>
          <Typography sx={{ fontSize: 11.5, fontWeight: 800, color: T.cyanText, letterSpacing: 1, mb: 0.5, textTransform: 'uppercase' }}>
            Hệ thống quản lý THORS
          </Typography>
          <Typography variant="h3" sx={{ ...pageTitleSx, color: T.title }}>
            Bảng điều khiển tổng quan
          </Typography>
          {/* Bỏ dòng mô tả nhỏ dưới tiêu đề trang cho gọn */}
        </Box>

        {/* Ô lọc ngày dùng chung: Hôm nay / 7 ngày / 30 ngày / Tháng này hoặc Từ ngày – Đến ngày */}
        <Box sx={{ display: 'flex', flexWrap: 'wrap', alignItems: 'flex-end', gap: 1.5, width: { xs: '100%', md: 'auto' } }}>
          <DateRangeFilter from={range.from} to={range.to} height={40} width={140} presetWidth={140} allowAll={false} onChange={changeRange} />
          <Box sx={{ minWidth: 0, width: { xs: '100%', md: 130 }, flexShrink: 0 }}>
            <Typography sx={{ fontSize: 13, fontWeight: 600, color: T.title, mb: 0.75 }}>Năm</Typography>
            <TextField
              select
              fullWidth
              size="small"
              value={year}
              onChange={(event) => changeYear(event.target.value)}
              slotProps={{ select: { displayEmpty: true }, htmlInput: { 'aria-label': 'Lọc theo năm' } }}
              sx={filterInputSx(40)}
            >
              <MenuItem value="">Không chọn</MenuItem>
              {/* Năm đang chọn luôn có trong danh sách để ô không bị trống */}
              {(year && !years.includes(year) ? [year, ...years] : years).map((y) => (
                <MenuItem key={y} value={y}>
                  {y}
                </MenuItem>
              ))}
            </TextField>
          </Box>
        </Box>
      </Box>

      {error && (
        <Alert
          severity="error"
          sx={{ mb: 2.5, borderRadius: 2.5, fontSize: 13.5, fontWeight: 600 }}
          action={
            <Button color="inherit" size="small" onClick={() => load(range)} sx={{ textTransform: 'none', fontWeight: 700 }}>
              Thử lại
            </Button>
          }
        >
          {error}
        </Alert>
      )}

      {/* SUMMARY CARDS */}
      {/* Số cột theo số thẻ (main đã thêm thẻ doanh thu / thuế theo năm), khung CSS grid như trước */}
      <Box sx={{ display: 'grid', gridTemplateColumns: { xs: '1fr', sm: 'repeat(2, minmax(0, 1fr))', lg: `repeat(${summaryStats.length}, minmax(0, 1fr))` }, gap: 1.5 }}>
        {summaryStats.map((stat) => (
          <SummaryCard key={stat.label} {...stat} loading={loading && !data} />
        ))}
      </Box>

      {loading && data && (
        <LinearProgress sx={{ mt: 2, borderRadius: 1, bgcolor: C.borderLight, '& .MuiLinearProgress-bar': { bgcolor: C.cyan } }} />
      )}

      {/* REVENUE CHART + CHANNEL SHARE — các khối cách nhau đều 20px (bằng khoảng cách giữa các thẻ) */}
      <Grid container spacing={2.5} sx={{ mt: 2.5 }}>
        <Grid size={{ xs: 12, lg: 8 }}>
          <DashboardCard
            title={
              owner
                ? `Doanh thu theo ${monthly ? `tháng năm ${year}` : 'ngày'}`
                : `Doanh số của bạn theo ${monthly ? `tháng năm ${year}` : 'ngày'}`
            }
            subtitle={
              `Doanh thu thuần (đã thu tiền, trừ hoàn tiền) theo ${monthly ? 'tháng' : 'ngày'} đặt đơn, chia theo kênh bán` +
              (owner ? '; cột xanh lá là lợi nhuận (đã trừ giá vốn, hao hụt; cộng hàng thừa)' : '')
            }
          >
            {!data && loading ? (
              <Box sx={{ height: 300, display: 'flex', alignItems: 'center', justifyContent: 'center' }}>
                <CircularProgress sx={{ color: C.cyan }} />
              </Box>
            ) : hasRevenue ? (
              <BarChart
                height={300}
                xAxis={[{ scaleType: 'band', data: daily.map((d) => shortDate(d.date)) }]}
                yAxis={[{ valueFormatter: compactMoney, width: 56 }]}
                series={chartSeries}
                slotProps={{ legend: { position: { vertical: 'top', horizontal: 'end' } } }}
                margin={{ top: 40, right: 10, bottom: 10, left: 10 }}
              />
            ) : (
              <EmptyState message={`Chưa có doanh thu trong ${rangeLabel}. Biểu đồ sẽ hiển thị khi có đơn hàng đã thu tiền.`} />
            )}
          </DashboardCard>
        </Grid>

        <Grid size={{ xs: 12, lg: 4 }}>
          <DashboardCard title="Tỷ trọng theo kênh" subtitle="Doanh thu thuần và số đơn mới của từng kênh">
            {/* Tổng + thanh tỷ trọng ghép 3 kênh */}
            <Box sx={{ mb: 2.5 }}>
              <Typography sx={{ fontSize: 12, fontWeight: 700, color: C.muted, textTransform: 'uppercase', letterSpacing: 0.5 }}>
                Tổng doanh thu thuần
              </Typography>
              <Typography sx={{ fontSize: 24, fontWeight: 800, color: T.title, letterSpacing: -0.5, mt: 0.25 }}>
                {sales ? money(sales.netRevenue) : '—'}
              </Typography>

              <Box
                sx={{
                  display: 'flex',
                  gap: '3px',
                  height: 10,
                  mt: 1.5,
                  borderRadius: 5,
                  overflow: 'hidden',
                  bgcolor: C.borderLight
                }}
              >
                {channelRows
                  .filter((c) => c.share > 0)
                  .map((c) => (
                    <Tooltip key={c.key} title={`${c.label}: ${c.share}%`}>
                      <Box sx={{ width: `${c.share}%`, minWidth: 6, bgcolor: c.color, transition: 'width 0.4s ease' }} />
                    </Tooltip>
                  ))}
              </Box>
            </Box>

            {/* Từng kênh */}
            <Box sx={{ display: 'flex', flexDirection: 'column', gap: 1.25 }}>
              {channelRows.map((c) => {
                const empty = c.net === 0;
                return (
                  <Box
                    key={c.key}
                    sx={{
                      display: 'flex',
                      alignItems: 'center',
                      gap: 1.5,
                      p: 1.5,
                      borderRadius: 2.5,
                      border: `1px solid ${C.borderLight}`,
                      bgcolor: empty ? C.surface : '#FAFCFE',
                      transition: 'border-color 0.2s ease',
                      '&:hover': { borderColor: C.border }
                    }}
                  >
                    {/* Icon kênh trên nền màu nhạt */}
                    <Box
                      sx={{
                        width: 38,
                        height: 38,
                        flexShrink: 0,
                        borderRadius: 2.5,
                        display: 'flex',
                        alignItems: 'center',
                        justifyContent: 'center',
                        fontSize: 17,
                        bgcolor: c.tint,
                        color: c.iconColor
                      }}
                    >
                      {c.icon}
                    </Box>

                    {/* Tên kênh + số đơn */}
                    <Box sx={{ flex: 1, minWidth: 0 }}>
                      <Typography sx={{ fontSize: 13.5, fontWeight: 700, color: C.text, lineHeight: 1.3 }} noWrap>
                        {c.label}
                      </Typography>
                      <Typography sx={{ fontSize: 12, color: C.muted, mt: 0.25 }} noWrap>
                        {sales ? `${count(c.orders)} đơn mới` : '—'}
                      </Typography>
                    </Box>

                    {/* Doanh thu + % */}
                    <Box sx={{ textAlign: 'right', flexShrink: 0 }}>
                      <Typography
                        sx={{ fontSize: 14, fontWeight: 800, color: empty ? T.subtle : T.title, lineHeight: 1.3, whiteSpace: 'nowrap' }}
                      >
                        {sales ? money(c.net) : '—'}
                      </Typography>
                      <Box
                        sx={{
                          display: 'inline-block',
                          mt: 0.4,
                          px: 0.9,
                          py: 0.1,
                          borderRadius: 1.5,
                          fontSize: 11.5,
                          fontWeight: 700,
                          bgcolor: empty ? C.borderLight : c.tint,
                          color: empty ? T.subtle : c.iconColor
                        }}
                      >
                        {sales ? `${c.share}%` : '—'}
                      </Box>
                    </Box>
                  </Box>
                );
              })}
            </Box>
          </DashboardCard>
        </Grid>
      </Grid>

      {/* THUẾ THEO NĂM (Owner) */}
      {owner && data?.tax && (
        <Box sx={{ mt: 2.5 }}>
          <TaxCard tax={data.tax} />
        </Box>
      )}

      {/* TOP PRODUCTS + STOCK ALERTS + QUICK ACTIONS — cách bảng thuế bằng khoảng cách phía trên bảng thuế */}
      <Grid container spacing={2.5} sx={{ mt: 2.5 }}>
        <Grid size={{ xs: 12, lg: 8 }}>
          <Stack spacing={2.5}>
            <DashboardCard
              title="Sản phẩm đã bán"
              subtitle={`Tất cả sản phẩm bán được trên đơn đã thu tiền trong ${rangeLabel}, xếp từ bán nhiều nhất đến bán ít nhất${
                data?.topProducts?.length ? ` (${count(data.topProducts.length)} sản phẩm)` : ''
              }`}
            >
              {data?.topProducts?.length ? (
                <>
                <Box sx={{ border: `1px solid ${C.border}`, borderRadius: 3, overflow: 'hidden' }}>
                  <Table size="small">
                    <TableHead>
                      <TableRow>
                        {['STT', 'Sản phẩm', 'Số lượng', 'Doanh thu'].map((h, i) => (
                          <TableCell
                            key={h}
                            align={i >= 2 ? 'right' : i === 0 ? 'center' : 'left'}
                            sx={{
                              bgcolor: C.surface,
                              fontSize: PAGE_TYPE.th,
                              fontWeight: 700,
                              letterSpacing: 0.5,
                              color: C.muted,
                              textTransform: 'uppercase',
                              py: 1.5
                            }}
                          >
                            {h}
                          </TableCell>
                        ))}
                      </TableRow>
                    </TableHead>
                    <TableBody>
                      {soldRows.map((p, index) => (
                        <TableRow key={p.productId} hover sx={{ '&:hover': { bgcolor: '#FAFCFE' } }}>
                          <TableCell
                            align="center"
                            sx={{ py: 1.75, width: 56, fontWeight: 800, color: soldOffset + index === 0 ? T.cyanText : C.muted }}
                          >
                            {soldOffset + index + 1}
                          </TableCell>
                          <TableCell sx={{ py: 1.25, fontSize: 13.5, fontWeight: 600, color: C.text }}>
                            <Box sx={{ display: 'flex', alignItems: 'center', gap: 1.5 }}>
                              <Box
                                component={p.imageUrl ? 'img' : 'span'}
                                src={p.imageUrl || undefined}
                                alt={p.imageUrl ? p.productName : undefined}
                                sx={{ width: 40, height: 40, flexShrink: 0, borderRadius: 2, objectFit: 'cover', bgcolor: C.borderLight, border: `1px solid ${C.border}` }}
                              />
                              {p.productName}
                            </Box>
                          </TableCell>
                          <TableCell align="right" sx={{ py: 1.75, fontSize: 13.5, fontWeight: 700 }}>
                            {count(p.quantity)}
                          </TableCell>
                          <TableCell align="right" sx={{ py: 1.75, fontSize: 13.5, color: C.muted }}>
                            {money(p.revenue ?? p.itemsAmount)}
                          </TableCell>
                        </TableRow>
                      ))}
                    </TableBody>
                  </Table>
                </Box>
                {soldPages > 1 && (
                  <Box sx={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between', mt: 1.5, gap: 1, flexWrap: 'wrap' }}>
                    <Typography sx={{ fontSize: 12.5, color: C.muted }}>
                      {`Hiển thị ${soldOffset + 1}–${soldOffset + soldRows.length} / ${count(soldProducts.length)} sản phẩm`}
                    </Typography>
                    <Pagination
                      size="small"
                      shape="rounded"
                      count={soldPages}
                      page={soldPageNow}
                      onChange={(_, value) => setSoldPage(value)}
                    />
                  </Box>
                )}
                </>
              ) : (
                <EmptyState message={loading ? 'Đang tải...' : `Chưa có sản phẩm nào được bán trong ${rangeLabel}.`} />
              )}
            </DashboardCard>

            {/* STOCK ALERTS — cùng công thức với màn Tồn kho, cùng kiểu bảng với "Sản phẩm đã bán" */}
            <DashboardCard
              title="Cảnh báo tồn kho"
              subtitle={`Theo từng biến thể: hết hàng, hoặc có thể bán ≤ ngưỡng tối thiểu${
                alertItems.length ? ` (${count(alertItems.length)} biến thể)` : ''
              }`}
            >
              {alertItems.length ? (
                <>
                  <Box sx={{ border: `1px solid ${C.border}`, borderRadius: 3, overflow: 'hidden' }}>
                    <Table size="small">
                      <TableHead>
                        <TableRow>
                          {['STT', 'Sản phẩm', 'Có thể bán', 'Ngưỡng tối thiểu', 'Trạng thái'].map((h, i) => (
                            <TableCell key={h} align={i === 0 || i === 4 ? 'center' : i >= 2 ? 'right' : 'left'} sx={headCellSx}>
                              {h}
                            </TableCell>
                          ))}
                        </TableRow>
                      </TableHead>
                      <TableBody>
                        {alertRows.map((a, index) => {
                          const out = a.state === STOCK_OUT;
                          return (
                            <TableRow key={a.detailId} hover sx={{ '&:hover': { bgcolor: '#FAFCFE' } }}>
                              <TableCell align="center" sx={{ py: 1.75, width: 56, fontWeight: 800, color: C.muted }}>
                                {alertOffset + index + 1}
                              </TableCell>
                              <TableCell sx={{ py: 1.25, fontSize: 13.5, fontWeight: 600, color: C.text }}>
                                <Box sx={{ display: 'flex', alignItems: 'center', gap: 1.5 }}>
                                  <Box
                                    component={a.imageUrl ? 'img' : 'span'}
                                    src={a.imageUrl || undefined}
                                    alt={a.imageUrl ? a.productName : undefined}
                                    sx={{ width: 40, height: 40, flexShrink: 0, borderRadius: 2, objectFit: 'cover', bgcolor: C.borderLight, border: `1px solid ${C.border}` }}
                                  />
                                  <Box sx={{ minWidth: 0 }}>
                                    {a.productName}
                                    <Typography sx={{ fontSize: 12, color: C.muted }}>
                                      {a.size} / {a.color}
                                    </Typography>
                                  </Box>
                                </Box>
                              </TableCell>
                              <TableCell align="right" sx={{ py: 1.75, fontSize: 13.5, fontWeight: 700 }}>
                                {count(a.sellable)}
                              </TableCell>
                              <TableCell align="right" sx={{ py: 1.75, fontSize: 13.5, color: C.muted }}>
                                {a.minStock == null ? 'Chưa đặt' : count(a.minStock)}
                              </TableCell>
                              <TableCell align="center" sx={{ py: 1.75 }}>
                                <Box
                                  component="span"
                                  sx={{
                                    display: 'inline-block',
                                    whiteSpace: 'nowrap',
                                    borderRadius: 1.75,
                                    fontSize: 12,
                                    fontWeight: 600,
                                    px: 1.25,
                                    py: 0.35,
                                    bgcolor: out ? OUT_TAG.bg : T.cream,
                                    color: out ? OUT_TAG.color : T.creamText
                                  }}
                                >
                                  {out ? 'Hết hàng' : 'Sắp hết'}
                                </Box>
                              </TableCell>
                            </TableRow>
                          );
                        })}
                      </TableBody>
                    </Table>
                  </Box>
                  {alertPages > 1 && (
                    <Box sx={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between', mt: 1.5, gap: 1, flexWrap: 'wrap' }}>
                      <Typography sx={{ fontSize: 12.5, color: C.muted }}>
                        {`Hiển thị ${alertOffset + 1}–${alertOffset + alertRows.length} / ${count(alertItems.length)} biến thể`}
                      </Typography>
                      <Pagination
                        size="small"
                        shape="rounded"
                        count={alertPages}
                        page={alertPageNow}
                        onChange={(_, value) => setAlertPage(value)}
                      />
                    </Box>
                  )}
                </>
              ) : (
                <EmptyState message={loading && !data ? 'Đang kiểm tra tồn kho...' : 'Không có biến thể nào hết hoặc sắp hết hàng.'} />
              )}
              {stock && !stock.thresholdSupported && (
                <Typography sx={{ fontSize: 12.5, color: T.creamText, mt: 1.25 }}>
                  Database chưa có ngưỡng tồn tối thiểu (cần chạy migration 2026-11-06_inventory.sql) nên chưa báo được "sắp hết".
                </Typography>
              )}
            </DashboardCard>
          </Stack>
        </Grid>

        <Grid size={{ xs: 12, lg: 4 }}>
          <Stack spacing={2.5}>
            {/* TIỀN MẶT / CHUYỂN KHOẢN TẠI QUẦY — cùng khoảng ngày đang lọc */}
            <DashboardCard
              title={owner ? 'Thu tiền tại quầy' : 'Thu tiền tại quầy của bạn'}
              subtitle={`Tiền mặt và chuyển khoản trong ${rangeLabel}`}
            >
              <PaymentShareChart from={range.from} to={range.to} />
            </DashboardCard>

            {/* QUICK ACTIONS */}
            <DashboardCard title="Thao tác nhanh">
              <Stack spacing={1.5}>
                {owner ? (
                  <Button component={Link} to="/products/add" fullWidth startIcon={<PlusOutlined />} sx={brandButtonSx}>
                    Thêm sản phẩm mới
                  </Button>
                ) : (
                  <Button component={Link} to="/in-store-sales" fullWidth startIcon={<ShopOutlined />} sx={primaryButtonSx}>
                    Bán tại quầy
                  </Button>
                )}
                <Grid container spacing={1.5}>
                  {quickActions.map((a) => (
                    <Grid key={a.to} size={{ xs: 6 }}>
                      <Button
                        component={Link}
                        to={a.to}
                        fullWidth
                        startIcon={a.icon}
                        sx={{ ...outlineButtonSx, fontSize: 13, height: 42, px: 1.5 }}
                      >
                        {a.label}
                      </Button>
                    </Grid>
                  ))}
                </Grid>
              </Stack>
            </DashboardCard>

            {owner && (
              <DashboardCard title="Thông tin cửa hàng" subtitle="Đếm trực tiếp từ dữ liệu hiện tại">
                <Stack spacing={1.75}>
                  <InfoRow
                    label="Sản phẩm đang bán"
                    value={shop ? `${count(shop.activeProducts)} sản phẩm` : '—'}
                    loading={loading && !data}
                  />
                  <InfoRow
                    label="Danh mục đang hoạt động"
                    value={shop ? `${count(shop.activeCategories)} danh mục` : '—'}
                    loading={loading && !data}
                  />
                  <InfoRow
                    label="Biến thể bán online"
                    value={shop ? `${count(shop.onlineVariants)} biến thể` : '—'}
                    loading={loading && !data}
                  />
                  <InfoRow
                    label="Thành viên đang hoạt động"
                    value={shop ? `${count(shop.activeMembers)} người` : '—'}
                    loading={loading && !data}
                  />
                </Stack>
              </DashboardCard>
            )}
          </Stack>
        </Grid>
      </Grid>
    </Box>
  );
}

// ==========================================
// WORKSPACE PAGE
// ==========================================

export default function WorkspacePage() {
  const { account } = useAuth();

  if (account?.role === 'OWNER' || account?.role === 'FAMILY_MEMBER') {
    return <StoreDashboard account={account} />;
  }

  return (
    <Box sx={{ maxWidth: 1000, mx: 'auto', py: 4, color: C.text }}>
      <Typography variant="h3" sx={{ ...pageTitleSx, color: T.title, mb: 1 }}>
        Xin chào, {account?.fullName || 'Người dùng'}
      </Typography>
      {/* Bỏ dòng mô tả nhỏ dưới tiêu đề trang cho gọn */}

      <Card sx={cardSx}>
        <CardContent sx={{ p: { xs: 2.5, sm: 4 } }}>
          <Typography sx={{ fontSize: 14.5, color: '#334155', fontWeight: 500, mb: 3 }}>
            Lựa chọn nghiệp vụ quản trị phù hợp với vai trò của bạn bên dưới:
          </Typography>

          <Stack direction={{ xs: 'column', sm: 'row' }} spacing={1.5}>
            <Button component={Link} to="/profile" sx={primaryButtonSx}>
              Hồ sơ cá nhân
            </Button>
            {account?.role === 'ADMIN' && (
              <Button component={Link} to="/accounts" sx={outlineButtonSx}>
                Quản lý tài khoản
              </Button>
            )}
          </Stack>
        </CardContent>
      </Card>
    </Box>
  );
}
