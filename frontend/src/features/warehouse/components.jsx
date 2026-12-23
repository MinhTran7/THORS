/**
 * CÁC THÀNH PHẦN GIAO DIỆN DÙNG CHUNG của các trang kho: nhãn trạng thái, ô nhập có nhãn, ô chọn,
 * ô tìm nhận mã từ máy quét, hộp thoại xác nhận...
 */
import { useEffect, useState } from 'react';
import { pageTitleSx } from 'themes/pageType';
import {
  Alert,
  Box,
  Button,
  Chip,
  Dialog,
  DialogActions,
  DialogContent,
  DialogTitle,
  IconButton,
  InputAdornment,
  Stack,
  Table,
  TableBody,
  TableCell,
  TableContainer,
  TableHead,
  TableRow,
  Tab,
  Tabs,
  TextField,
  Tooltip,
  Typography
} from '@mui/material';
import { Pager } from 'features/account/components/Blocks';
import { statusText, number, enableLink, productHidden } from './model';
import { api } from 'services/http';
import { useWarehouse } from './WarehouseContext';
import { Link, useSearchParams } from 'react-router-dom';
import {
  ArrowLeftOutlined,
  BarChartOutlined,
  CheckCircleOutlined,
  ClockCircleOutlined,
  CloseOutlined,
  FileTextOutlined,
  StopOutlined
} from '@ant-design/icons';
import StatusCard from 'components/StatusCard';
import { brand, cardSx } from 'features/account/tokens';
/** Cờ 0 / 1 (hoặc true / false) từ server thành true / false. */
export const active = (v) => Boolean(Number(v));
/**
 * Ô tìm nhận mã từ máy quét: máy quét "gõ" mã rồi bấm Enter. Nếu ô còn mã cũ thì hai mã bị nối
 * (TH000006TH000006) → chỉ giữ mã quét sau cùng. Chữ gõ tay bình thường giữ nguyên.
 */
export const lastScannedCode = (text) => {
  const m = String(text).match(/TH\d{6}(?:-\d{4})?$/i);
  if (!m || m.index === 0) return text;
  return /TH\d{6}/i.test(text.slice(0, m.index)) ? m[0] : text;
};
/** Bấm Enter (máy quét luôn gửi Enter sau mã) → bôi đen chữ trong ô để lần quét sau ghi đè, không nối. */
export const selectOnEnter = (e) => {
  if (e.key === 'Enter') e.target.select();
};
/** Báo lỗi (màu đỏ) hiện lâu hơn để kịp đọc: 6 giây. */
export const ERROR_MS = 6000;
/** Thông báo thành công (màu xanh) tự ẩn sau 3 giây. value: nội dung đang hiện; clear: hàm xóa nó. */
export function useAutoHide(value, clear, ms = 3000) {
  useEffect(() => {
    if (!value) return undefined;
    const timer = setTimeout(clear, ms);
    return () => clearTimeout(timer);
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [value, ms]);
}
/** Nút X góc trên bên phải hộp thoại (thay cho nút "Quay lại"). Đặt ngay sau DialogTitle. */
export function DialogClose({ onClick, disabled }) {
  return (
    <IconButton aria-label="Đóng" onClick={onClick} disabled={disabled} sx={{ position: 'absolute', right: 12, top: 12 }}>
      <CloseOutlined />
    </IconButton>
  );
}
/**
 * Thanh trạng thái dạng tab ngang (giống trang Nhập hàng), kèm số phiếu mỗi trạng thái.
 * tabs: [[giá trị, nhãn, số phiếu], ...]; giá trị 'ALL' = tất cả (onChange nhận '').
 */
export function StatusTabs({ tabs, value, onChange }) {
  return (
    <Box sx={{ ...cardSx, p: 0.5, mb: 2, bgcolor: brand.surface, borderRadius: '12px' }}>
      <Tabs
        value={value || 'ALL'}
        onChange={(_, v) => onChange(v === 'ALL' ? '' : v)}
        variant="scrollable"
        scrollButtons="auto"
        allowScrollButtonsMobile
        sx={{
          minHeight: 44,
          '& .MuiTabs-indicator': { bgcolor: brand.cyan, height: 3, borderRadius: '3px 3px 0 0' },
          '& .MuiTab-root': {
            minHeight: 44,
            py: 1.25,
            px: { xs: 1.5, sm: 2.25 },
            textTransform: 'none',
            fontWeight: 600,
            fontSize: 14,
            color: brand.muted,
            '&.Mui-selected': { color: brand.ink, fontWeight: 700 },
            '&:hover': { color: brand.ink }
          }
        }}
      >
        {tabs.map(([v, label, count]) => (
          <Tab
            key={v}
            value={v}
            sx={{ flex: 1, minWidth: { xs: 100, sm: 120 } }}
            label={
              <Box component="span" sx={{ display: 'inline-flex', alignItems: 'center', gap: 1 }}>
                <span>{label}</span>
                {count > 0 && (
                  <Box
                    component="span"
                    sx={{
                      minWidth: 20,
                      height: 20,
                      px: 0.75,
                      borderRadius: '10px',
                      fontSize: 12,
                      fontWeight: 700,
                      display: 'inline-flex',
                      alignItems: 'center',
                      justifyContent: 'center',
                      color: brand.ink,
                      bgcolor: brand.neutralBg
                    }}
                  >
                    {count}
                  </Box>
                )}
              </Box>
            }
          />
        ))}
      </Tabs>
    </Box>
  );
}
// label: tên trạng thái đã tính sẵn (vd. docStatusLabel theo người xem); không có thì lấy theo trạng thái + loại phiếu
/**
 * Nhãn "Ngừng kinh doanh · bật lại" (bảng chọn hàng, phiếu đặt): bấm mở trang Sản phẩm ở tab mới để bật lại.
 * then: việc cần làm sau khi bật lại, ghi ở cuối gợi ý.
 */
export function StoppedChip({ row, then }) {
  return (
    <Tooltip
      title={`${
        productHidden(row)
          ? 'Sản phẩm đang ẩn. Bấm để mở Danh sách sản phẩm, bật Trạng thái sang Hoạt động'
          : 'Biến thể này đang tắt. Bấm để mở trang sửa sản phẩm, bật lại biến thể'
      } rồi ${then}.`}
    >
      <Chip
        size="small"
        color="warning"
        variant="outlined"
        label="Ngừng kinh doanh · bật lại"
        component="a"
        href={enableLink(row)}
        target="_blank"
        rel="noopener"
        clickable
      />
    </Tooltip>
  );
}

/**
 * Nhãn trạng thái phiếu có màu.
 *
 * @param value trạng thái
 * @param type  loại phiếu (để lấy đúng tên trạng thái)
 * @param label tên tự đặt (thay tên mặc định)
 */
export function Status({ value, type, label }) {
  return (
    <Chip
      size="small"
      label={label || statusText(value, type)}
      color={
        ['CONFIRMED', 'AVAILABLE'].includes(value)
          ? 'success'
          : ['REJECTED', 'FULL'].includes(value)
            ? 'error'
            : ['PENDING_CONFIRMATION', 'MAINTENANCE'].includes(value)
              ? 'warning'
              : value === 'APPROVED'
                ? 'info'
                : 'default'
      }
      variant="outlined"
    />
  );
}

// back: { to, label } → nút quay lại phía trên tiêu đề, cho trang mở từ trang khác (vd. Kiểm kê, Báo cáo mở từ Tồn kho).
// Có ?back=... (đường dẫn nội bộ kho, như Vị trí kho) thì quay về đúng chỗ đó, giữ bộ lọc / trang đang xem.
export function Title({ title, subtitle, action, back }) {
  const [params] = useSearchParams();
  const backParam = params.get('back');
  const backTo = backParam && backParam.startsWith('/warehouse/') ? backParam : back?.to;
  return (
    <Stack direction={{ xs: 'column', sm: 'row' }} sx={{ justifyContent: 'space-between', gap: 2, mb: 3 }}>
      <Box>
        {back && (
          <Button component={Link} to={backTo} size="small" startIcon={<ArrowLeftOutlined />} sx={{ mb: 1, ml: -1 }}>
            {back.label}
          </Button>
        )}
        <Typography variant="h3" sx={pageTitleSx}>
          {title}
        </Typography>
        {/* Không hiện dòng mô tả nhỏ dưới tiêu đề (thừa); prop subtitle giữ lại để các trang đang truyền không lỗi */}
      </Box>
      {action && <Box>{action}</Box>}
    </Stack>
  );
}
// Biểu tượng + màu theo nội dung thẻ (để các trang kho không phải khai báo riêng):
// chờ / chưa → cam (việc cần xử lý), đầy / bảo trì / hết → đỏ, đã … → xanh lá, tổng → xám, còn lại → xanh ngọc.
function metricStyle(title) {
  const t = String(title).toLowerCase();
  if (/chờ|chưa|cần/.test(t)) return { Icon: ClockCircleOutlined, tint: '#FFF7ED', color: '#B45309' };
  if (/đầy|bảo trì|hết|lệch|lỗi/.test(t)) return { Icon: StopOutlined, tint: '#FEF2F2', color: '#DC2626' };
  if (/^đã|đã nhận|đã xác nhận|đã xuất|còn hàng/.test(t)) return { Icon: CheckCircleOutlined, tint: '#E7F6F1', color: '#168B70' };
  if (/tổng|tất cả/.test(t)) return { Icon: FileTextOutlined, tint: '#EEF2F6', color: '#0F172A' };
  return { Icon: BarChartOutlined, tint: '#ECFEFF', color: '#0E7490' };
}

// items: [title, value, hint, onClick?, active?, display?]; onClick makes the card a filter toggle.
// loading: data not arrived yet → show a placeholder instead of a misleading 0.
// Vẽ bằng components/StatusCard (cùng kiểu thẻ trang Sản phẩm / Danh mục / Tồn kho); không có thanh tỷ lệ vì các số khác đơn vị.
export function Metrics({ items, columns, loading = false }) {
  return (
    <Box
      sx={{
        display: 'grid',
        gridTemplateColumns: { xs: '1fr', sm: 'repeat(2, minmax(0, 1fr))', lg: `repeat(${columns || items.length}, minmax(0, 1fr))` },
        gap: 1.5,
        mb: 3
      }}
    >
      {items.map(([title, val, hint, onClick, activeCard, display]) => (
        <StatusCard
          key={title}
          tab={{ key: title, label: title, bar: null, ...metricStyle(title) }}
          count={Number(val) || 0}
          display={display ?? number(val)}
          hint={hint}
          loading={loading}
          selected={Boolean(onClick && activeCard)}
          onClick={onClick || undefined}
        />
      ))}
    </Box>
  );
}
/** Chuỗi chữ số của số tiền VNĐ (tối đa 12 chữ số, bỏ số 0 thừa ở đầu): "1.500.000 đ" → "1500000", 120000 → "120000". */
export function moneyDigits(value) {
  if (typeof value === 'number') return Number.isFinite(value) ? String(Math.max(0, Math.trunc(value))) : '';
  return String(value ?? '')
    .replace(/\D/g, '')
    .slice(0, 12)
    .replace(/^0+(?=\d)/, '');
}

/**
 * Ô nhập tiền VNĐ dùng chung cho cả module Kho: chỉ nhận chữ số, tự thêm dấu chấm hàng nghìn ngay khi gõ,
 * có chữ "đ" ở cuối. value / onChange là chuỗi chữ số thuần ("1500000"), hiển thị "1.500.000 đ".
 */
export function MoneyInput({ value, onChange, slotProps, ...props }) {
  const digits = moneyDigits(value);
  return (
    <TextField
      size="small"
      fullWidth
      {...props}
      value={digits === '' ? '' : Number(digits).toLocaleString('vi-VN')}
      onChange={(e) => onChange(moneyDigits(e.target.value))}
      slotProps={{
        ...slotProps,
        input: { endAdornment: <InputAdornment position="end">đ</InputAdornment>, ...slotProps?.input },
        htmlInput: { inputMode: 'numeric', maxLength: 15, ...slotProps?.htmlInput }
      }}
    />
  );
}

/** Ô nhập có nhãn phía trên (nhãn gắn với ô qua id). */
export function Field({ label, children, ...props }) {
  return (
    <Stack spacing={0.75}>
      <Typography component="label" htmlFor={props.id} variant="subtitle2">
        {label}
      </Typography>
      {children || <TextField size="small" fullWidth {...props} />}
    </Stack>
  );
}
/** Ô chọn (sổ xuống) có nhãn phía trên. */
export function Choice({ label, children, ...props }) {
  return (
    <Field label={label}>
      <TextField
        select
        size="small"
        fullWidth
        {...props}
        slotProps={{ select: { displayEmpty: true, inputProps: { 'aria-label': label } } }}
      >
        {children}
      </TextField>
    </Field>
  );
}
// Số dòng mỗi trang của các bảng hàng trên phiếu (mặc định 10)
export const LINE_PAGE_SIZES = [10, 20, 50];

/**
 * Chia trang một danh sách dòng hàng ở phía trình duyệt.
 * start = vị trí dòng đầu trang trong danh sách gốc, để tính đúng STT và sửa/xóa đúng dòng.
 * Xóa dòng làm số trang giảm thì tự lùi về trang cuối còn lại.
 */
export function usePagedLines(list) {
  const [page, setPage] = useState(0);
  const [size, setSize] = useState(LINE_PAGE_SIZES[0]);
  const shown = Math.min(page, Math.max(0, Math.ceil(list.length / size) - 1));
  const start = shown * size;
  return {
    start,
    visible: list.slice(start, start + size),
    pager: {
      page: shown,
      total: list.length,
      size,
      onPage: setPage,
      onSize: (value) => {
        setSize(value);
        setPage(0);
      }
    }
  };
}

/** Thanh phân trang dưới bảng hàng; ẩn khi danh sách vừa một trang nhỏ nhất. */
export function LinePager({ pager, noun = 'dòng' }) {
  if (pager.total <= LINE_PAGE_SIZES[0]) return null;
  return <Pager {...pager} noun={noun} sizeOptions={LINE_PAGE_SIZES} sx={{ px: 0, py: 1 }} />;
}

// server = {total, page, size, onPage, onSize}: rows are already one page from the backend.
export function DataTable({ columns, rows, empty = 'Chưa có dữ liệu.', onRow, server }) {
  const [localPage, setPage] = useState(0);
  const [localSize, setSize] = useState(20);
  const size = server ? server.size : localSize;
  const page = server ? server.page : localPage;
  // Chia trang theo dòng chính: dòng con (_noIndex, vd màu/size xổ ra dưới sản phẩm) đi kèm dòng cha, không tính vào số dòng mỗi trang.
  // Nhờ vậy mở rộng một sản phẩm không làm nảy ra "trang 2" trống.
  const blocks = rows.reduce((acc, row) => {
    if (row._noIndex && acc.length) acc[acc.length - 1].push(row);
    else acc.push([row]);
    return acc;
  }, []);
  const current = server ? page : Math.min(page, Math.max(0, Math.ceil(blocks.length / size) - 1));
  const visible = server ? rows : blocks.slice(current * size, (current + 1) * size).flat();
  // Cột STT (mọi bảng đều có): đếm tiếp theo trang; dòng con (_noIndex, vd biến thể xổ ra dưới sản phẩm) không đánh số
  let counter = current * size;
  const numbers = visible.map((row) => (row._noIndex ? '' : ++counter));
  // Cột chữ đứng ngay sau cột số canh phải (vd Tổng tiền → Trạng thái): tự cách ra một khoảng cho dễ nhìn
  const cellSx = (c, i) => ({ ...(i > 0 && columns[i - 1].align === 'right' && c.align !== 'right' ? { pl: 6 } : {}), ...c.sx });
  return (
    <>
      <TableContainer>
        <Table size="small">
          <TableHead>
            <TableRow>
              <TableCell align="center" sx={{ width: 56 }}>
                STT
              </TableCell>
              {columns.map((c, i) => (
                <TableCell key={c.key} align={c.align} sx={cellSx(c, i)}>
                  {c.label}
                </TableCell>
              ))}
            </TableRow>
          </TableHead>
          <TableBody>
            {!rows.length ? (
              <TableRow>
                <TableCell colSpan={columns.length + 1} sx={{ py: 5, textAlign: 'center', color: 'text.secondary' }}>
                  {empty}
                </TableCell>
              </TableRow>
            ) : (
              visible.map((row, index) => (
                <TableRow
                  hover
                  key={row._key ?? row.detail_id ?? row.receipt_id ?? index}
                  aria-expanded={row._expanded}
                  onClick={onRow ? () => onRow(row) : undefined}
                  sx={{ cursor: onRow ? 'pointer' : 'default', ...row._sx }}
                >
                  <TableCell align="center" sx={{ color: 'text.secondary' }}>
                    {numbers[index]}
                  </TableCell>
                  {columns.map((c, i) => (
                    <TableCell key={c.key} align={c.align} sx={cellSx(c, i)}>
                      {c.render ? c.render(row) : row[c.key]}
                    </TableCell>
                  ))}
                </TableRow>
              ))
            )}
          </TableBody>
        </Table>
      </TableContainer>
      <Pager
        page={current}
        total={server ? server.total : blocks.length}
        size={size}
        noun="dòng"
        onPage={(p) => (server ? server.onPage(p) : setPage(p))}
        onSize={(value) => {
          if (server) return server.onSize(value);
          setSize(value);
          setPage(0);
        }}
        sizeOptions={[20, 50, 100]}
      />
    </>
  );
}
// anyone: mọi người dùng kho đều tải ảnh được (ảnh bằng chứng hàng lỗi), không chỉ chủ cửa hàng.
export function PhotoPicker({ keys, onChange, anyone = false, title = 'Ảnh thực tế tại vị trí (JPG/PNG, tối đa 5 MB/ảnh)' }) {
  const [uploading, setUploading] = useState(false);
  const [error, setError] = useState('');
  useAutoHide(error, () => setError(''), ERROR_MS); // báo lỗi tự ẩn sau 6 giây
  const { owner } = useWarehouse();
  return (
    <Stack spacing={1}>
      <Typography variant="subtitle2">{title}</Typography>
      <Stack direction="row" sx={{ flexWrap: 'wrap', gap: 1 }}>
        {keys.map((key) => (
          <Stack key={key}>
            <Box
              component="img"
              src={`/api/warehouse/photos/${key}`}
              alt="Ảnh vừa tải"
              sx={{ width: 100, height: 80, objectFit: 'cover', borderRadius: 1 }}
            />
            <Button
              size="small"
              onClick={() => {
                onChange(keys.filter((k) => k !== key));
                // Xóa luôn trên Cloudinary nếu ảnh chưa dùng ở đâu (máy chủ tự kiểm tra); lỗi thì bỏ qua
                api(`/warehouse/photos/${key}`, { method: 'DELETE' }).catch(() => {});
              }}
            >
              Bỏ ảnh
            </Button>
          </Stack>
        ))}
      </Stack>
      <Button component="label" variant="outlined" disabled={(!owner && !anyone) || uploading || keys.length >= 8}>
        {uploading ? 'Đang tải ảnh…' : 'Chọn ảnh'}
        <input
          hidden
          type="file"
          accept="image/jpeg,image/png"
          onChange={async (e) => {
            const file = e.target.files?.[0];
            e.target.value = '';
            if (!file) return;
            setError('');
            if (file.size > 5 * 1024 * 1024) {
              setError('Ảnh tối đa 5 MB.');
              return;
            }
            setUploading(true);
            try {
              const form = new FormData();
              form.append('file', file);
              const result = await api('/warehouse/photos', { method: 'POST', form });
              onChange([...keys, result.key]);
            } catch (err) {
              setError(err.message);
            } finally {
              setUploading(false);
            }
          }}
        />
      </Button>
      {error && <Alert severity="error">{error}</Alert>}
    </Stack>
  );
}
/**
 * children: nội dung thêm dưới câu mô tả; blocked: chưa cho bấm Xác nhận (vd còn mục chưa chọn).
 * suggestedReason: lý do ghi sẵn (sửa/xóa được); đổi gợi ý thì ô lý do đổi theo nếu người dùng chưa tự sửa.
 */
export function ActionDialog({
  title,
  text,
  reason = false,
  reasonLabel = 'Lý do',
  onConfirm,
  onClose,
  children = null,
  blocked = false,
  suggestedReason = ''
}) {
  const [value, setValue] = useState(suggestedReason);
  const [lastSuggestion, setLastSuggestion] = useState(suggestedReason);
  if (suggestedReason !== lastSuggestion) {
    setLastSuggestion(suggestedReason);
    if (!value.trim() || value === lastSuggestion) setValue(suggestedReason);
  }
  const [error, setError] = useState('');
  useAutoHide(error, () => setError(''), ERROR_MS); // báo lỗi tự ẩn sau 6 giây
  const [waiting, setWaiting] = useState(false);
  return (
    <Dialog open onClose={() => !waiting && onClose()} maxWidth="sm" fullWidth>
      <DialogTitle>{title}</DialogTitle>
      <DialogClose onClick={onClose} disabled={waiting} />
      <DialogContent>
        <Typography sx={{ mb: 2 }}>{text}</Typography>
        {children}
        {reason && (
          <Field
            id="warehouse-reason"
            label={reasonLabel}
            value={value}
            onChange={(e) => setValue(e.target.value)}
            multiline
            minRows={2}
            slotProps={{ htmlInput: { maxLength: 255 } }}
          />
        )}
        {error && (
          <Alert severity="error" sx={{ mt: 2 }}>
            {error}
          </Alert>
        )}
      </DialogContent>
      <DialogActions>
        <Button
          variant="contained"
          disabled={waiting || blocked || (reason && !value.trim())}
          onClick={async () => {
            setWaiting(true);
            try {
              await onConfirm(value);
              onClose();
            } catch (e) {
              setError(e.message);
            } finally {
              setWaiting(false);
            }
          }}
        >
          {waiting ? 'Đang xử lý…' : 'Xác nhận'}
        </Button>
      </DialogActions>
    </Dialog>
  );
}
