/**
 * Hộp thoại IN TEM MÃ VẠCH: chọn mẫu tem (cuộn / A4), số tem mỗi màu/size, nội dung in trên tem;
 * nhập giá bán cho màu/size chưa có giá (bắt buộc trước khi in); rồi in thẳng hoặc tải PDF.
 * Tùy chọn tem được nhớ trong trình duyệt (localStorage).
 */
import { useMemo, useState } from 'react';
import { TimedAlert } from 'components/FlashAlert';
import {
  Alert,
  Box,
  Button,
  ButtonGroup,
  Checkbox,
  Dialog,
  DialogActions,
  DialogContent,
  DialogTitle,
  FormControlLabel,
  FormGroup,
  IconButton,
  MenuItem,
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
import { CloseOutlined, MinusOutlined, PlusOutlined } from '@ant-design/icons';
import {
  DEFAULT_LABEL_OPTIONS,
  downloadLabelsPdf,
  labelKey,
  LABEL_TEMPLATES,
  MAX_LABELS,
  previewDocument,
  printLabels,
  templateOf,
  validateLabelQuantities
} from './barcodeLabels';
import { number } from './model';
import { MoneyInput, moneyDigits, useAutoHide, ERROR_MS, usePagedLines, LinePager } from './components';
import { useWarehouse } from './WarehouseContext';
import { parseMoney } from './QuickCreateDialog';
import { api } from 'services/http';

const STORAGE_KEY = 'thors.labelOptions';

/** Đọc tùy chọn tem đã lưu trong trình duyệt; lỗi hoặc mẫu tem không còn thì dùng mặc định. */
function loadOptions() {
  try {
    const saved = JSON.parse(window.localStorage.getItem(STORAGE_KEY) || '{}');
    const merged = { ...DEFAULT_LABEL_OPTIONS, ...saved };
    if (!LABEL_TEMPLATES[merged.template]) merged.template = DEFAULT_LABEL_OPTIONS.template;
    return merged;
  } catch {
    return { ...DEFAULT_LABEL_OPTIONS };
  }
}

/** Lưu tùy chọn tem vào trình duyệt (bị chặn thì thôi, chỉ là không nhớ được). */
function saveOptions(options) {
  try {
    window.localStorage.setItem(STORAGE_KEY, JSON.stringify(options));
  } catch {
    /* Private mode / blocked storage: settings just are not remembered. */
  }
}

/** Mọi mẫu phải có giá bán (khác trống và lớn hơn 0) trước khi in tem, dù tem có in giá hay không. */
const hasPrice = (v) => Number(v.price) > 0;
// Giá nhập để so với giá bán: mở từ phiếu nhập thì là đơn giá nhập của dòng phiếu, mở từ Tồn kho thì là giá nhập trung bình.
const importPrice = (v) => (v.unit_price != null ? Number(v.unit_price) : v.unit_cost != null ? Number(v.unit_cost) : null);
/** Định dạng số tiền kiểu Việt Nam, vd 120000 → 120.000. */
const formatPrice = (value) => new Intl.NumberFormat('vi-VN').format(value);

/** Số chưa xếp kệ của màu/size (không âm). */
const unassigned = (v) => Math.max(0, Number(v.unassigned_quantity) || 0);
/** Tổng tồn của màu/size (không âm). */
const stock = (v) => Math.max(0, Number(v.stock_quantity) || 0);

/** Goods just received sit in "chưa xếp vị trí" until labelled and shelved, so that is the natural default. */
const defaultQuantity = (v) => unassigned(v) || 1;

const FILL_MODES = [
  ['one', 'Mỗi mã 1 tem', () => 1],
  ['stock', 'Theo tổng tồn', (v) => stock(v)]
];

const SHOW_FIELDS = [
  ['showName', 'Tên sản phẩm'],
  ['showVariant', 'Màu / Size'],
  ['showPrice', 'Giá bán'],
  ['showCode', 'Mã số dưới vạch'],
  ['showShop', 'Tên cửa hàng']
];

/**
 * Print barcode labels for one or more variants. Each variant has one shared code: N pieces = N identical
 * labels (spare labels are fine). Variants without a code are listed but not printed (the owner creates
 * codes on the Tồn kho page first). Template and display options are remembered per browser.
 * `labels` (optional) = starting number of labels per variant, instead of the unplaced stock.
 */
export default function BarcodePrintDialog({ variants, onClose, header }) {
  const { owner } = useWarehouse();
  const [items, setItems] = useState(() => variants.filter((v) => v.barcode));
  // Giá Owner đang sửa ở bước 1 (detail_id -> chữ đã gõ); dòng chưa sửa thì hiện giá đang lưu
  const [priceDrafts, setPriceDrafts] = useState({});
  const [savingPrices, setSavingPrices] = useState(false);
  const [showPriceErrors, setShowPriceErrors] = useState(false);
  // Kết quả bấm Lưu giá bán ({severity, text}), hiện ngay cạnh nút Lưu, tự ẩn sau 6 giây
  const [priceNotice, setPriceNotice] = useState(null);
  useAutoHide(priceNotice, () => setPriceNotice(null), ERROR_MS);
  const missing = useMemo(() => variants.filter((v) => !v.barcode), [variants]);
  const [quantities, setQuantities] = useState(() =>
    Object.fromEntries(variants.map((v) => [labelKey(v), v.labels ?? defaultQuantity(v)]))
  );
  const [options, setOptionsState] = useState(loadOptions);
  const [error, setError] = useState('');
  useAutoHide(error, () => setError(''), ERROR_MS); // báo lỗi tự ẩn sau 6 giây
  // Báo lỗi giá bán (đỏ dưới ô) cũng chỉ hiện 3 giây rồi ẩn
  useAutoHide(showPriceErrors, () => setShowPriceErrors(false));
  // Ô vừa gõ giá thấp hơn / bằng giá nhập: báo ngay, ẩn sau 3 giây (gõ tiếp thì đếm lại)
  const [costHint, setCostHint] = useState(null);
  useAutoHide(costHint, () => setCostHint(null));
  // Cảnh báo vàng "N mẫu chưa có giá bán": hiện 3 giây khi mở rồi ẩn
  const [noPriceNotice, setNoPriceNotice] = useState(true);
  useAutoHide(noPriceNotice, () => setNoPriceNotice(false));
  // '' | 'print' | 'pdf' — which action is running.
  const [busyAction, setBusyAction] = useState('');
  const printing = Boolean(busyAction);
  const noPrice = items.filter((v) => !hasPrice(v));
  // Chuỗi chữ số của giá (ô MoneyInput tự hiện dấu chấm hàng nghìn)
  const priceText = (v) => priceDrafts[v.detail_id] ?? (hasPrice(v) ? moneyDigits(Number(v.price)) : '');
  /**
   * Câu lỗi giá bán của một dòng: trống, không phải số > 0, hoặc không lớn hơn giá nhập; hợp lệ thì chuỗi rỗng.
   */
  const priceError = (v) => {
    const parsed = parseMoney(priceText(v));
    if (parsed.empty) return 'Nhập giá bán.';
    if (parsed.invalid || parsed.value <= 0) return 'Giá bán phải là số tiền lớn hơn 0.';
    // Giá bán phải lớn hơn giá nhập (khi biết giá nhập)
    if (importPrice(v) != null && parsed.value <= importPrice(v))
      return `Giá bán phải lớn hơn giá nhập ${formatPrice(importPrice(v))} đ.`;
    return '';
  };
  // Đang gõ giá mà thấp hơn hoặc bằng giá nhập thì báo ngay, không đợi bấm Lưu (chỉ trong 3 giây sau khi gõ)
  const belowCost = (v) => {
    if (costHint?.id !== v.detail_id) return false;
    if (!(v.detail_id in priceDrafts) || importPrice(v) == null) return false;
    const parsed = parseMoney(priceDrafts[v.detail_id]);
    return !parsed.empty && !parsed.invalid && parsed.value <= importPrice(v);
  };
  // Dòng đã gõ giá khác với giá đang lưu (hoặc mẫu chưa có giá mà đã gõ)
  const changed = (v) => v.detail_id in priceDrafts && parseMoney(priceDrafts[v.detail_id]).value !== Number(v.price);
  const unsaved = items.filter(changed);
  // Mẫu đã lưu giá từ trước mà giá bán không lớn hơn giá nhập (chưa sửa lại): tô đỏ ngay và chặn in tem
  const lowPrice = items.filter(
    (v) => hasPrice(v) && !(v.detail_id in priceDrafts) && importPrice(v) != null && Number(v.price) <= importPrice(v)
  );

  /**
   * Lưu giá bán cho các dòng chưa có giá hoặc vừa sửa giá. Dòng nhập đúng thì lưu ngay; dòng còn trống / sai
   * (có thể nằm ở trang khác của bảng) thì giữ lại, mở trang có dòng sai đầu tiên và báo ngay cạnh nút Lưu.
   */
  const savePrices = async () => {
    setShowPriceErrors(true);
    setNoPriceNotice(true); // bấm Lưu thì hiện lại cảnh báo vàng thêm 3 giây
    const toSave = items.filter((v) => !hasPrice(v) || changed(v));
    if (!toSave.length) return;
    const bad = toSave.filter(priceError);
    const good = toSave.filter((v) => !priceError(v));
    if (bad.length) pricePaged.pager.onPage(Math.floor(items.indexOf(bad[0]) / pricePaged.pager.size));
    const badText = `${number(bad.length)} mẫu chưa nhập giá bán hợp lệ (trống, hoặc không lớn hơn giá nhập). Đã mở trang có mẫu đó, ô lỗi tô đỏ.`;
    if (!good.length) {
      setPriceNotice({ severity: 'error', text: `Chưa lưu được: ${badText}` });
      return;
    }
    const prices = good.map((v) => ({ detailId: v.detail_id, price: parseMoney(priceText(v)).value }));
    setSavingPrices(true);
    setError('');
    try {
      const saved = await api('/warehouse/catalog/prices', { method: 'PATCH', body: { prices } });
      const byId = new Map(saved.map((row) => [row.detail_id, row.price]));
      setItems((previous) => previous.map((v) => (byId.has(v.detail_id) ? { ...v, price: byId.get(v.detail_id) } : v)));
      // Giữ lại chữ đã gõ ở các dòng chưa lưu được để sửa tiếp
      setPriceDrafts((previous) => Object.fromEntries(Object.entries(previous).filter(([id]) => !byId.has(Number(id)))));
      setShowPriceErrors(bad.length > 0);
      setPriceNotice(
        bad.length
          ? { severity: 'warning', text: `Đã lưu giá bán cho ${number(good.length)} mẫu. Còn ${badText}` }
          : { severity: 'success', text: `Đã lưu giá bán cho ${number(good.length)} mẫu.` }
      );
    } catch (err) {
      setPriceNotice({ severity: 'error', text: err.message || 'Không lưu được giá bán. Vui lòng thử lại.' });
    } finally {
      setSavingPrices(false);
    }
  };

  /** Đổi một phần tùy chọn tem và lưu lại vào trình duyệt. */
  const setOptions = (patch) =>
    setOptionsState((previous) => {
      const next = { ...previous, ...patch };
      saveOptions(next);
      return next;
    });
  /** Đặt số tem của một màu/size. */
  const setQuantity = (id, value) => setQuantities((previous) => ({ ...previous, [id]: value }));
  /** Tăng / giảm số tem của một màu/size (ít nhất 1). */
  const step = (id, delta) => setQuantity(id, Math.max(1, (Number.parseInt(quantities[id], 10) || 0) + delta));
  /**
   * Điền số tem cho mọi dòng theo một cách (mỗi mã 1 tem, theo tổng tồn...); dòng ra 0 thì đặt 1 và báo.
   */
  const fill = (fn) => {
    const zero = items.filter((v) => fn(v) < 1);
    setQuantities((previous) => ({ ...previous, ...Object.fromEntries(items.map((v) => [labelKey(v), Math.max(1, fn(v))])) }));
    setError(zero.length ? `${number(zero.length)} biến thể có số lượng 0 nên được đặt 1 tem. Bỏ dòng đó nếu không cần in.` : '');
  };

  let validation = '';
  let total = 0;
  try {
    total = validateLabelQuantities(items, quantities);
  } catch (err) {
    validation = err.message;
  }
  if (!validation && noPrice.length)
    validation = owner
      ? `Còn ${number(noPrice.length)} mẫu chưa có giá bán. Nhập giá ở bước 1 rồi bấm Lưu giá bán trước khi in tem.`
      : `Còn ${number(noPrice.length)} mẫu chưa có giá bán. Báo chủ cửa hàng nhập giá trước khi in tem.`;
  if (!validation && lowPrice.length) {
    const first = `${lowPrice[0].product_name} · ${lowPrice[0].color} · ${lowPrice[0].size}`;
    validation = owner
      ? `${number(lowPrice.length)} mẫu có giá bán không lớn hơn giá nhập (vd: ${first}). Sửa giá ở bước 1 (ô tô đỏ) rồi bấm Lưu giá bán trước khi in tem.`
      : `${number(lowPrice.length)} mẫu có giá bán chưa hợp lệ (vd: ${first}). Báo chủ cửa hàng sửa giá bán trước khi in tem.`;
  }
  if (!validation && unsaved.length) validation = 'Giá bán vừa sửa chưa được lưu. Bấm Lưu giá bán trước khi in tem.';
  const template = templateOf(options.template);
  const sheets = template.kind === 'roll' ? Math.ceil(total / template.cols) : 0;
  const preview = useMemo(() => previewDocument(items, options), [items, options]);
  const previewHeight = Math.min(
    260,
    28 + Math.ceil(items.length / Math.max(1, Math.floor(700 / (template.w * 3.8 + 12)))) * (template.h * 3.8 + 12)
  );

  /** Chạy thao tác in / tải PDF, hiện trạng thái đang chạy và câu lỗi nếu hỏng. */
  const runAction = async (action, fn) => {
    setError('');
    setBusyAction(action);
    try {
      await fn(items, quantities, options);
    } catch (err) {
      setError(err.message || 'Không tạo được bản in. Vui lòng thử lại.');
    } finally {
      setBusyAction('');
    }
  };
  // Bảng giá bán và bảng số tem chia trang riêng
  const pricePaged = usePagedLines(items);
  const labelPaged = usePagedLines(items);

  return (
    <Dialog open onClose={() => !printing && onClose()} fullWidth maxWidth="md">
      <DialogTitle>In tem mã vạch</DialogTitle>
      <DialogContent dividers>
        <Stack spacing={2.5}>
          {header}
          {missing.length > 0 && (
            <TimedAlert severity="warning">
              {number(missing.length)} biến thể chưa có mã vạch nên sẽ không được in:{' '}
              {missing.map((v) => `${v.product_name} · ${v.color} · ${v.size}`).join('; ')}. Mở Sửa sản phẩm và lưu lại để hệ thống tự gán
              mã.
            </TimedAlert>
          )}

          {items.length > 0 && (
            <Box>
              <Typography variant="subtitle1" sx={{ mb: 1 }}>
                1. Giá bán (bắt buộc trước khi in tem)
              </Typography>
              {noPrice.length > 0 && noPriceNotice && (
                <Alert severity="warning" sx={{ mb: 1 }}>
                  {owner
                    ? `${number(noPrice.length)} mẫu chưa có giá bán. Nhập giá rồi bấm Lưu giá bán, sau đó mới in được tem.`
                    : `${number(noPrice.length)} mẫu chưa có giá bán nên chưa in được tem. Báo chủ cửa hàng nhập giá bán trước, hoặc bỏ các mẫu này khỏi lần in.`}
                </Alert>
              )}
              <Box sx={{ overflowX: 'auto', border: 1, borderColor: 'divider', borderRadius: 1 }}>
                <Table size="small">
                  <TableHead>
                    <TableRow>
                      <TableCell>Hàng hóa</TableCell>
                      {owner && (
                        <TableCell align="right" sx={{ width: 160 }}>
                          Giá nhập (đ)
                        </TableCell>
                      )}
                      <TableCell sx={{ width: 220 }}>Giá bán (đ)</TableCell>
                    </TableRow>
                  </TableHead>
                  <TableBody>
                    {pricePaged.visible.map((v) => {
                      const text = priceText(v);
                      const err = showPriceErrors || belowCost(v) || lowPrice.includes(v) ? priceError(v) : '';
                      return (
                        <TableRow key={v.detail_id}>
                          <TableCell>
                            <Typography variant="subtitle2">{v.product_name}</Typography>
                            <Typography variant="caption" color="text.secondary">
                              {v.color} · Size {v.size} · {v.product_code}
                            </Typography>
                          </TableCell>
                          {owner && (
                            <TableCell align="right" sx={{ verticalAlign: 'top', pt: 2 }}>
                              {importPrice(v) == null ? 'Chưa có' : `${formatPrice(importPrice(v))} đ`}
                            </TableCell>
                          )}
                          <TableCell>
                            {!owner ? (
                              <Typography color={hasPrice(v) ? 'text.primary' : 'error'}>
                                {hasPrice(v) ? `${formatPrice(Number(v.price))} đ` : 'Chưa có giá bán'}
                              </Typography>
                            ) : (
                              <MoneyInput
                                value={text}
                                disabled={savingPrices}
                                placeholder="Ví dụ: 250.000"
                                onChange={(digits) => {
                                  setPriceDrafts((previous) => ({ ...previous, [v.detail_id]: digits }));
                                  // Mỗi lần gõ tạo mốc mới để báo lỗi hiện lại 3 giây
                                  setCostHint({ id: v.detail_id, at: Date.now() });
                                }}
                                error={Boolean(err)}
                                helperText={err || ' '}
                                slotProps={{
                                  htmlInput: {
                                    maxLength: 15,
                                    inputMode: 'numeric',
                                    'aria-label': `Giá bán ${v.product_name} ${v.color} ${v.size}`
                                  }
                                }}
                              />
                            )}
                          </TableCell>
                        </TableRow>
                      );
                    })}
                  </TableBody>
                </Table>
              </Box>
              <LinePager pager={pricePaged.pager} noun="mẫu" />
              {priceNotice && (
                <Alert severity={priceNotice.severity} sx={{ mt: 1 }}>
                  {priceNotice.text}
                </Alert>
              )}
              {owner && (
                <Stack direction="row" sx={{ mt: 1, justifyContent: 'flex-end' }}>
                  <Button
                    variant="contained"
                    disabled={savingPrices || printing || (!noPrice.length && !unsaved.length)}
                    onClick={savePrices}
                  >
                    {savingPrices ? 'Đang lưu giá…' : 'Lưu giá bán'}
                  </Button>
                </Stack>
              )}
            </Box>
          )}

          <Box>
            <Stack
              direction={{ xs: 'column', sm: 'row' }}
              spacing={1}
              sx={{ mb: 1, alignItems: { sm: 'center' }, justifyContent: 'space-between' }}
            >
              <Typography variant="subtitle1">2. Số lượng tem (mỗi chiếc một tem, các tem cùng mã giống nhau)</Typography>
              <ButtonGroup size="small" variant="outlined" disabled={!items.length}>
                {FILL_MODES.map(([key, label, fn]) => (
                  <Button key={key} onClick={() => fill(fn)}>
                    {label}
                  </Button>
                ))}
              </ButtonGroup>
            </Stack>
            {items.length ? (
              <>
              <Box sx={{ overflowX: 'auto', border: 1, borderColor: 'divider', borderRadius: 1 }}>
                <Table size="small">
                  <TableHead>
                    <TableRow>
                      <TableCell align="center" sx={{ width: 56 }}>
                        STT
                      </TableCell>
                      <TableCell>Hàng hóa</TableCell>
                      <TableCell>Mã vạch</TableCell>
                      <TableCell align="right">Tồn</TableCell>
                      <TableCell align="center" sx={{ width: 170 }}>
                        Số tem
                      </TableCell>
                      <TableCell sx={{ width: 40 }} />
                    </TableRow>
                  </TableHead>
                  <TableBody>
                    {labelPaged.visible.map((v, offset) => (
                      <TableRow key={v.detail_id}>
                        <TableCell align="center" sx={{ color: 'text.secondary' }}>
                          {labelPaged.start + offset + 1}
                        </TableCell>
                        <TableCell>
                          <Typography variant="subtitle2">{v.product_name}</Typography>
                          <Typography variant="caption" color="text.secondary">
                            {v.color} · Size {v.size} · {v.product_code}
                          </Typography>
                        </TableCell>
                        <TableCell sx={{ fontFamily: 'monospace' }}>{v.barcode}</TableCell>
                        <TableCell align="right">{number(stock(v))}</TableCell>
                        <TableCell align="center">
                          <Stack direction="row" spacing={0.5} sx={{ alignItems: 'center', justifyContent: 'center' }}>
                            <IconButton size="small" aria-label={`Bớt 1 tem ${v.barcode}`} onClick={() => step(labelKey(v), -1)}>
                              <MinusOutlined />
                            </IconButton>
                            <TextField
                              size="small"
                              type="number"
                              value={quantities[labelKey(v)]}
                              onChange={(e) => setQuantity(labelKey(v), e.target.value)}
                              onFocus={(e) => e.target.select()}
                              slotProps={{
                                htmlInput: {
                                  min: 1,
                                  max: MAX_LABELS,
                                  step: 1,
                                  'aria-label': `Số tem ${v.barcode}`,
                                  style: { textAlign: 'center' }
                                }
                              }}
                              sx={{ width: 80 }}
                            />
                            <IconButton size="small" aria-label={`Thêm 1 tem ${v.barcode}`} onClick={() => step(labelKey(v), 1)}>
                              <PlusOutlined />
                            </IconButton>
                          </Stack>
                        </TableCell>
                        <TableCell>
                          {items.length > 1 && (
                            <Tooltip title="Bỏ khỏi lần in này">
                              <IconButton
                                size="small"
                                aria-label={`Bỏ ${v.barcode}`}
                                onClick={() => setItems((previous) => previous.filter((x) => x.detail_id !== v.detail_id))}
                              >
                                <CloseOutlined />
                              </IconButton>
                            </Tooltip>
                          )}
                        </TableCell>
                      </TableRow>
                    ))}
                  </TableBody>
                </Table>
              </Box>
              <LinePager pager={labelPaged.pager} noun="mẫu" />
              </>
            ) : (
              <Alert severity="info">Không có biến thể nào có mã vạch để in.</Alert>
            )}
          </Box>

          <Stack direction={{ xs: 'column', md: 'row' }} spacing={3}>
            <Box sx={{ flex: 1 }}>
              <Typography variant="subtitle1" sx={{ mb: 1 }}>
                3. Khổ giấy / mẫu tem
              </Typography>
              <TextField
                select
                fullWidth
                size="small"
                label="Mẫu tem"
                value={options.template}
                onChange={(e) => setOptions({ template: e.target.value })}
              >
                {Object.entries(LABEL_TEMPLATES).map(([key, t]) => (
                  <MenuItem key={key} value={key}>
                    {t.name}
                  </MenuItem>
                ))}
              </TextField>
              {template.kind === 'a4' && (
                <FormControlLabel
                  sx={{ mt: 0.5 }}
                  control={
                    <Checkbox
                      size="small"
                      checked={Boolean(options.cutLines)}
                      onChange={(e) => setOptions({ cutLines: e.target.checked })}
                    />
                  }
                  label="Kẻ khung cắt quanh từng tem (file PDF)"
                />
              )}
              <TimedAlert severity="info" icon={false} sx={{ mt: 1, '& .MuiAlert-message': { fontSize: 13 } }}>
                In ở tỷ lệ 100%, lề “Không”. Chưa có máy in thì tải file PDF mang ra tiệm in decal.
              </TimedAlert>
            </Box>
            <Box sx={{ flex: 1 }}>
              <Typography variant="subtitle1" sx={{ mb: 0.5 }}>
                4. Thông tin trên tem
              </Typography>
              <FormGroup row>
                {SHOW_FIELDS.map(([key, label]) => (
                  <FormControlLabel
                    key={key}
                    sx={{ width: { sm: '50%' }, mr: 0 }}
                    control={
                      <Checkbox size="small" checked={Boolean(options[key])} onChange={(e) => setOptions({ [key]: e.target.checked })} />
                    }
                    label={label}
                  />
                ))}
              </FormGroup>
              {options.showShop && (
                <TextField
                  size="small"
                  fullWidth
                  label="Tên cửa hàng in trên tem"
                  value={options.shopName}
                  onChange={(e) => setOptions({ shopName: e.target.value.slice(0, 40) })}
                  sx={{ mt: 1 }}
                />
              )}
            </Box>
          </Stack>

          {items.length > 0 && (
            <Box>
              <Typography variant="subtitle1" sx={{ mb: 1 }}>
                Xem trước (kích thước thật, mỗi biến thể một mẫu)
              </Typography>
              <Box
                component="iframe"
                title="Xem trước tem"
                srcDoc={preview}
                sx={{ width: '100%', height: previewHeight, border: 1, borderColor: 'divider', borderRadius: 1, display: 'block' }}
              />
            </Box>
          )}
          {(validation || error) && <Alert severity={validation ? 'error' : 'info'}>{validation || error}</Alert>}
        </Stack>
      </DialogContent>
      <DialogActions sx={{ px: 3, py: 1.5 }}>
        <Typography sx={{ mr: 'auto' }}>
          Tổng: <b>{number(total)}</b> tem
          {sheets > 0 && template.cols > 1 && (
            <Typography component="span" color="text.secondary">
              {' '}
              · {number(sheets)} hàng tem
            </Typography>
          )}
          {template.kind === 'a4' && total > 0 && (
            <Typography component="span" color="text.secondary">
              {' '}
              · khoảng {number(Math.ceil(total / (template.cols * Math.floor((297 - 20) / (template.h + template.gap)))))} trang A4
            </Typography>
          )}
        </Typography>
        <Button disabled={printing} onClick={onClose}>
          Đóng
        </Button>
        <Button variant="outlined" disabled={Boolean(validation) || printing} onClick={() => runAction('pdf', downloadLabelsPdf)}>
          {busyAction === 'pdf' ? 'Đang tạo file…' : 'Tải file PDF'}
        </Button>
        <Button variant="contained" disabled={Boolean(validation) || printing} onClick={() => runAction('print', printLabels)}>
          {busyAction === 'print' ? 'Đang mở bản in…' : `In ngay ${number(total)} tem`}
        </Button>
      </DialogActions>
    </Dialog>
  );
}
