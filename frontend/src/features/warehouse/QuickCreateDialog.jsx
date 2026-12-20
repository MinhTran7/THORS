import { useEffect, useMemo, useRef, useState } from 'react';
import {
  Alert,
  Autocomplete,
  Box,
  Button,
  Checkbox,
  Dialog,
  DialogActions,
  DialogContent,
  DialogTitle,
  FormControlLabel,
  IconButton,
  InputAdornment,
  MenuItem,
  Stack,
  Table,
  TableBody,
  TableCell,
  TableHead,
  TableRow,
  TextField,
  Typography
} from '@mui/material';
import FlashAlert, { TimedAlert } from 'components/FlashAlert';
import { CloseOutlined, MinusOutlined, PlusOutlined } from '@ant-design/icons';
import { api } from 'services/http';
import { createCategory, getCategories, isAssignableCategory } from 'services/categoryService';
import { Field, DialogClose, moneyDigits, useAutoHide, ERROR_MS } from './components';
import { money, number } from './model';

const MAX_MONEY = 999999999999;
const PRICE_STEP = 1000;
/** Một dòng màu/size trống của bảng tạo nhanh (số lượng mặc định 1). */
const emptyRow = (v = {}) => ({ color: v.color || '', size: v.size || '', quantity: '1', unitPrice: '', salePrice: '' });
// Whitespace is normalised; case is ignored only for duplicate checks; accents/wording are kept.
const clean = (v) =>
  String(v ?? '')
    .trim()
    .replace(/\s+/g, ' ');
/** Khóa so trùng màu + size (không phân biệt hoa thường). */
const key = (color, size) => `${clean(color).toLocaleLowerCase('vi')}\u0000${clean(size).toLocaleLowerCase('vi')}`;

/**
 * Strict VND parser for typed or pasted text: "80000", "80.000", "80,000 đ" → 80000.
 * Anything ambiguous ("1.5", "-3", "80.00") is invalid instead of being silently rewritten.
 */
export function parseMoney(text) {
  const s = String(text ?? '').replace(/\s|đ|₫|vnđ|vnd/gi, '');
  if (!s) return { empty: true };
  if (/^\d+$/.test(s) || /^\d{1,3}([.,]\d{3})+$/.test(s)) {
    const value = Number(s.replace(/[.,]/g, ''));
    if (value <= MAX_MONEY) return { value };
  }
  return { invalid: true };
}
/** Đọc số lượng: số nguyên 1–1.000.000; sai thì null. */
const parseQty = (text) => {
  const s = String(text ?? '').trim();
  return /^\d+$/.test(s) && Number(s) >= 1 && Number(s) <= 1000000 ? Number(s) : null;
};
/** Định dạng số tiền kiểu Việt Nam, vd 80000 → 80.000. */
const formatMoney = (v) => new Intl.NumberFormat('vi-VN').format(v);

/** Field-level checks; an empty purchase price is an error, never 0. Sale price is optional. */
function rowErrors(rows, withOrderFields, existingKeys) {
  const seen = new Map();
  rows.forEach((r) => {
    if (clean(r.color) && clean(r.size)) seen.set(key(r.color, r.size), (seen.get(key(r.color, r.size)) || 0) + 1);
  });
  return rows.map((r) => {
    const e = {};
    if (!clean(r.color)) e.color = 'Nhập màu.';
    else if (clean(r.color).length > 30) e.color = 'Tối đa 30 ký tự.';
    if (!clean(r.size)) e.size = 'Nhập size.';
    else if (clean(r.size).length > 10) e.size = 'Tối đa 10 ký tự.';
    if (!e.color && !e.size) {
      if (seen.get(key(r.color, r.size)) > 1) e.size = 'Trùng màu/size trong form.';
      else if (existingKeys.has(key(r.color, r.size))) e.size = 'Biến thể đã có — hãy chọn hàng có sẵn ở bảng chọn hàng.';
    }
    if (withOrderFields) {
      if (parseQty(r.quantity) == null) e.quantity = 'Số nguyên dương (1–1.000.000).';
      const p = parseMoney(r.unitPrice);
      if (p.empty) e.unitPrice = 'Nhập đơn giá nhập.';
      else if (p.invalid) e.unitPrice = 'Số tiền VNĐ không hợp lệ.';
    }
    if (parseMoney(r.salePrice).invalid) e.salePrice = 'Số tiền VNĐ không hợp lệ.';
    return e;
  });
}

/** Nút nhỏ − hoặc + cạnh ô số lượng. */
const stepper = (label, onClick, disabled, icon) => (
  <IconButton size="small" aria-label={label} disabled={disabled} onClick={onClick} edge={icon === 'minus' ? 'start' : 'end'}>
    {icon === 'minus' ? <MinusOutlined /> : <PlusOutlined />}
  </IconButton>
);

/** Integer quantity with always-visible −/+ (step 1, never below 1); typing allowed. */
function QuantityField({ value, onChange, label, error, disabled }) {
  const n = parseQty(value);
  return (
    <TextField
      size="small"
      fullWidth
      value={value}
      disabled={disabled}
      onChange={(e) => onChange(e.target.value)}
      error={Boolean(error)}
      helperText={error || ' '}
      slotProps={{
        htmlInput: { inputMode: 'numeric', 'aria-label': label, style: { textAlign: 'center' } },
        input: {
          startAdornment: (
            <InputAdornment position="start">
              {stepper(`Giảm ${label}`, () => onChange(String(Math.max(1, (n ?? 2) - 1))), disabled || (n != null && n <= 1), 'minus')}
            </InputAdornment>
          ),
          endAdornment: (
            <InputAdornment position="end">
              {stepper(`Tăng ${label}`, () => onChange(String(Math.min(1000000, (n ?? 0) + 1))), disabled || n >= 1000000, 'plus')}
            </InputAdornment>
          )
        }
      }}
    />
  );
}

/**
 * VND input (chuẩn chung của module Kho): chỉ nhận chữ số, dấu chấm hàng nghìn hiện ngay khi gõ, có "đ" ở cuối;
 * −/+ step 1.000đ, never negative. When empty and allowEmpty (sale price), −/+ are disabled so nothing is filled in.
 */
function MoneyField({ value, onChange, label, error, disabled, allowEmpty, emptyHint }) {
  const parsed = parseMoney(value);
  const digits = moneyDigits(value);
  const shown = digits === '' ? '' : formatMoney(Number(digits));
  const stepDisabled = disabled || parsed.invalid || (parsed.empty && allowEmpty);
  const base = parsed.value ?? 0;
  return (
    <TextField
      size="small"
      fullWidth
      value={shown}
      disabled={disabled}
      onChange={(e) => onChange(moneyDigits(e.target.value))}
      error={Boolean(error)}
      helperText={error || (parsed.empty ? emptyHint || ' ' : ' ')}
      slotProps={{
        htmlInput: { inputMode: 'numeric', maxLength: 15, 'aria-label': label, style: { textAlign: 'right' } },
        input: {
          startAdornment: (
            <InputAdornment position="start">
              {stepper(`Giảm ${label}`, () => onChange(String(Math.max(0, base - PRICE_STEP))), stepDisabled || base <= 0, 'minus')}
            </InputAdornment>
          ),
          endAdornment: (
            <InputAdornment position="end">
              đ{stepper(`Tăng ${label}`, () => onChange(String(Math.min(MAX_MONEY, base + PRICE_STEP))), stepDisabled, 'plus')}
            </InputAdornment>
          )
        }
      }}
    />
  );
}

/** Free text with suggestions from existing variants; whitespace normalised on blur. */
function SuggestField({ value, onChange, options, label, error, disabled, maxLength }) {
  return (
    <Autocomplete
      freeSolo
      disableClearable
      options={options}
      inputValue={value}
      disabled={disabled}
      onInputChange={(_, v, reason) => reason !== 'reset' && onChange(v)}
      onChange={(_, v) => onChange(clean(v))}
      renderInput={(params) => (
        <TextField
          {...params}
          size="small"
          error={Boolean(error)}
          helperText={error || ' '}
          onBlur={() => clean(value) !== value && onChange(clean(value))}
          slotProps={{ ...params.slotProps, htmlInput: { ...params.slotProps?.htmlInput, 'aria-label': label, maxLength } }}
        />
      )}
    />
  );
}

const NEW_HERE = '__new__';
/** So sánh hai danh mục theo tên (thứ tự tiếng Việt). */
const byName = (a, b) => a.categoryName.localeCompare(b.categoryName, 'vi');

/**
 * Chọn danh mục bằng các ô nối nhau: ô đầu là danh mục lớn, chọn xong thì ô tiếp theo hiện danh mục con của nó,
 * cứ thế đến khi gặp danh mục không còn con (số tầng theo cây danh mục, không cố định).
 * Ô nào cũng có "+ Thêm mới ở đây" để tạo danh mục ngay trong danh mục cha của ô đó (gọi API của module Danh mục).
 * Luật gắn sản phẩm (chỉ danh mục không có con) do máy chủ kiểm tra lại.
 */
function CategoryCascade({ categories, path, onPath, disabled, error, onCreate }) {
  const [adding, setAdding] = useState(null); // số thứ tự ô đang thêm danh mục mới
  const [text, setText] = useState('');
  const [addError, setAddError] = useState('');
  const [saving, setSaving] = useState(false);
  const byId = useMemo(() => new Map(categories.map((c) => [String(c.categoryId), c])), [categories]);
  /** Các danh mục con trực tiếp của một danh mục (null = danh mục gốc), sắp theo tên. */
  const childrenOf = (parentId) =>
    categories
      .filter((c) => (parentId == null ? !c.parentId || !byId.has(String(c.parentId)) : String(c.parentId) === String(parentId)))
      .sort(byName);
  /** Danh mục còn danh mục con không. */
  const hasChildren = (id) => byId.get(String(id))?.childCount > 0 || childrenOf(id).length > 0;
  /** Tên danh mục theo id. */
  const nameOf = (id) => byId.get(String(id))?.categoryName || '';
  /** Đường dẫn danh mục dạng chữ, vd Áo › Áo thun. */
  const pathText = (ids) => ids.map(nameOf).join(' › ');

  // Ô i hiện khi: là ô đầu, hoặc danh mục chọn ở ô trước còn con, hoặc đang thêm con vào danh mục đó
  const boxes = [];
  for (let i = 0; i <= path.length; i += 1) {
    const parentId = i === 0 ? null : path[i - 1];
    if (i === 0 || hasChildren(parentId) || adding === i) boxes.push({ i, parentId });
  }
  const last = path.at(-1);
  const lastIsLeaf = last && !hasChildren(last);

  /** Mở ô nhập tên để thêm danh mục mới ở ô thứ i. */
  const startAdd = (i) => {
    setAdding(i);
    setText('');
    setAddError('');
  };
  /** Chọn danh mục ở ô thứ i (bỏ các ô sau); chọn "+ Thêm mới ở đây" thì mở ô nhập tên. */
  const choose = (i, value) => {
    if (value === NEW_HERE) return startAdd(i);
    setAdding(null);
    onPath([...path.slice(0, i), value]);
    return undefined;
  };
  /**
   * Lưu danh mục mới (tên 1–100 ký tự) vào danh mục cha của ô đang thêm, rồi chọn luôn danh mục vừa tạo.
   */
  const save = async () => {
    const name = clean(text);
    if (!name) return setAddError('Nhập tên danh mục.');
    if (name.length > 100) return setAddError('Tên danh mục tối đa 100 ký tự.');
    const parentId = adding === 0 ? null : path[adding - 1];
    setSaving(true);
    setAddError('');
    try {
      const created = await onCreate(name, parentId);
      onPath([...path.slice(0, adding), String(created.categoryId)]);
      setAdding(null);
    } catch (e) {
      setAddError(e.message);
    } finally {
      setSaving(false);
    }
    return undefined;
  };

  const addingParent = adding == null || adding === 0 ? null : path[adding - 1];
  return (
    <Box>
      <Stack direction="row" spacing={1} useFlexGap sx={{ flexWrap: 'wrap', alignItems: 'flex-start' }}>
        {boxes.map(({ i, parentId }) => (
          <Stack key={i} direction="row" spacing={1} sx={{ alignItems: 'center' }}>
            {i > 0 && <Typography color="text.secondary">›</Typography>}
            <TextField
              select
              size="small"
              sx={{ width: 220 }}
              label={i === 0 ? 'Danh mục lớn' : `Trong “${nameOf(parentId)}”`}
              value={adding === i ? NEW_HERE : path[i] || ''}
              disabled={disabled}
              error={error && i === boxes.length - 1}
              onChange={(e) => choose(i, e.target.value)}
            >
              {childrenOf(parentId).map((c) => (
                <MenuItem key={c.categoryId} value={String(c.categoryId)}>
                  {c.categoryName}
                  {hasChildren(c.categoryId) ? ' ›' : ''}
                </MenuItem>
              ))}
              <MenuItem value={NEW_HERE} sx={{ color: 'primary.main', fontWeight: 600 }}>
                + Thêm mới ở đây
              </MenuItem>
            </TextField>
          </Stack>
        ))}
        {lastIsLeaf && adding == null && !disabled && (
          <Button size="small" sx={{ mt: 0.5 }} onClick={() => startAdd(path.length)}>
            + Thêm danh mục con trong “{nameOf(last)}”
          </Button>
        )}
      </Stack>

      {adding != null && (
        <Box sx={{ mt: 1, p: 1.5, borderRadius: 1, border: '1px dashed', borderColor: 'primary.main', bgcolor: 'primary.lighter' }}>
          <Typography variant="body2" sx={{ mb: 1 }}>
            Thêm danh mục mới {addingParent ? <>trong <b>{pathText(path.slice(0, adding))}</b></> : <>ở <b>danh mục lớn</b></>}
          </Typography>
          <Stack direction={{ xs: 'column', sm: 'row' }} spacing={1} sx={{ alignItems: { sm: 'flex-start' } }}>
            <TextField
              size="small"
              autoFocus
              sx={{ flex: 1 }}
              placeholder="Ví dụ: Áo polo"
              value={text}
              onChange={(e) => setText(e.target.value)}
              onKeyDown={(e) => e.key === 'Enter' && (e.preventDefault(), save())}
              error={Boolean(addError)}
              helperText={addError || ' '}
              slotProps={{ htmlInput: { maxLength: 100, 'aria-label': 'Tên danh mục mới' } }}
            />
            <Button disabled={saving} onClick={() => setAdding(null)}>
              Hủy
            </Button>
            <Button variant="contained" disabled={saving} onClick={save}>
              {saving ? 'Đang lưu…' : 'Lưu và chọn'}
            </Button>
          </Stack>
        </Box>
      )}

      <Typography variant="caption" sx={{ display: 'block', mt: 0.5 }} color={lastIsLeaf ? 'success.main' : 'text.secondary'}>
        {!last
          ? 'Chọn danh mục lớn, ô danh mục con sẽ hiện tiếp. Chưa có thì chọn “+ Thêm mới ở đây”.'
          : lastIsLeaf
            ? `Sản phẩm sẽ nằm trong: ${pathText(path)}`
            : `“${nameOf(last)}” còn danh mục con — chọn tiếp ở ô bên cạnh.`}
      </Typography>
    </Box>
  );
}

/**
 * Quick catalogue creation inside a purchase order. Per variant: order quantity and purchase price
 * (go to the order line, stock_receipt_item.unit_price) and an optional sale price
 * (product_detail.price, written through the product module's normal create).
 * New variants have stock 0 and online sales off; nothing is created until "Tạo và thêm vào phiếu".
 *
 * onCreated(rows) adds the rows to the order and returns an error message ('' when done). After a
 * successful create the result is kept, so retrying never calls the catalogue API twice.
 */
export default function QuickCreateDialog({ initial = {}, variants = [], withOrderFields = true, onCreated, onClose }) {
  const [categories, setCategories] = useState([]);
  // Danh mục chọn theo từng ô, từ danh mục lớn đến danh mục con; sản phẩm gắn vào ô cuối cùng.
  // Luật của module Danh mục: chỉ gắn được danh mục đang hoạt động và không có con (isAssignableCategory).
  const [categoryPath, setCategoryPath] = useState([]);
  const [name, setName] = useState(initial.productName || '');
  const [rows, setRows] = useState([emptyRow(initial)]);
  const [similar, setSimilar] = useState([]);
  const [allowSimilar, setAllowSimilar] = useState(false);
  const [showErrors, setShowErrors] = useState(false);
  const [error, setError] = useState('');
  useAutoHide(error, () => setError(''), ERROR_MS); // báo lỗi tự ẩn sau 6 giây
  const [busy, setBusy] = useState(false);
  const sending = useRef(false);
  const created = useRef(null);

  const categoryId = categoryPath.at(-1) || '';
  const chosenCategory = categories.find((c) => String(c.categoryId) === categoryId);

  /** Tải danh mục đang hoạt động (API module Danh mục). */
  const loadCategories = () =>
    getCategories().then((list) => {
      const active = (list || []).filter((c) => c.status === 'ACTIVE');
      setCategories(active);
      return active;
    });

  useEffect(() => {
    loadCategories().catch((e) => setError(e.message));
  }, []);

  useEffect(() => {
    if (name.trim().length < 2) {
      setSimilar([]);
      return undefined;
    }
    const timer = setTimeout(() => {
      api(`/warehouse/catalog/similar?name=${encodeURIComponent(name.trim())}`)
        .then(setSimilar)
        .catch(() => setSimilar([]));
    }, 350);
    return () => clearTimeout(timer);
  }, [name]);

  // Suggestions come from existing variants; no colour/size table is added.
  const suggestions = useMemo(() => {
    /** Các giá trị màu (hoặc size) khác nhau đã có của sản phẩm, để gợi ý khi nhập. */
    const pick = (field) =>
      [...new Map(variants.map((v) => [clean(v[field]).toLocaleLowerCase('vi'), clean(v[field])])).values()].filter(Boolean);
    return { color: pick('color').sort((a, b) => a.localeCompare(b, 'vi')), size: pick('size') };
  }, [variants]);

  const errors = rowErrors(rows, withOrderFields, new Set());
  const headerError = !name.trim()
    ? 'Nhập tên sản phẩm.'
    : name.trim().length > 200
      ? 'Tên tối đa 200 ký tự.'
      : !categoryId
        ? 'Chọn danh mục.'
        : !isAssignableCategory(chosenCategory)
          ? 'Danh mục đã chọn còn danh mục con — chọn tiếp ở ô bên cạnh.'
          : '';
  const exact = similar.filter((p) => p.exact);
  /** Thành tiền một dòng = số lượng × giá nhập; thiếu số thì null. */
  const lineAmount = (r) => {
    const q = parseQty(r.quantity);
    const p = parseMoney(r.unitPrice).value;
    return q != null && p != null ? q * p : null;
  };
  const totalQty = rows.reduce((n, r) => n + (parseQty(r.quantity) ?? 0), 0);
  const totalAmount = rows.reduce((n, r) => n + (lineAmount(r) ?? 0), 0);
  const locked = Boolean(created.current);
  /** Sửa một phần của dòng thứ idx. */
  const setRow = (idx, patch) => setRows((old) => old.map((x, i) => (i === idx ? { ...x, ...patch } : x)));

  // Tạo danh mục qua API của module Danh mục (tên danh mục không được trùng trong toàn hệ thống), rồi tải lại cây.
  const createCategoryIn = async (categoryName, parentId) => {
    const lower = categoryName.toLocaleLowerCase('vi');
    const same = categories.find((c) => clean(c.categoryName).toLocaleLowerCase('vi') === lower);
    if (same) throw new Error(`Danh mục “${same.categoryName}” đã có — hãy chọn trong ô danh mục.`);
    try {
      await createCategory({ categoryName, parentId: parentId ? Number(parentId) : null });
    } catch (e) {
      throw new Error(e.code === 'CATEGORY_NAME_EXISTS' ? 'Tên danh mục đã tồn tại (có thể đang ngừng hoạt động).' : e.message);
    }
    const list = await loadCategories();
    const createdCategory = list.find((c) => clean(c.categoryName).toLocaleLowerCase('vi') === lower);
    if (!createdCategory) throw new Error('Đã tạo danh mục nhưng chưa thấy trong danh sách. Hãy mở lại hộp này.');
    return createdCategory;
  };

  // Order data travels with the created variants; the catalogue API only receives the sale price.
  const withOrder = (result) =>
    result.variants.map((v) => {
      const row = rows.find((r) => key(r.color, r.size) === key(v.color, v.size)) || {};
      return {
        ...v,
        product_id: result.product_id,
        product_name: result.product_name,
        ...(withOrderFields ? { order_quantity: parseQty(row.quantity), order_unit_price: parseMoney(row.unitPrice).value } : {})
      };
    });

  /**
   * Tạo xong: gửi các màu/size vừa tạo (kèm số lượng, giá nhập nếu đang lập phiếu) cho nơi mở hộp thoại;
   * nơi đó báo lỗi thì hiện lỗi, bấm lại sẽ không tạo trùng.
   */
  const finish = (result) => {
    const message = onCreated(withOrder(result));
    if (message) setError(`${message} Hàng đã tạo trong catalog được giữ lại; bấm lại sẽ không tạo lần nữa.`);
  };

  /**
   * Bấm Tạo: kiểm tra các ô, gọi POST /api/warehouse/catalog/products tạo sản phẩm + màu/size.
   * Chặn bấm 2 lần; đã tạo rồi thì chỉ chạy lại bước finish. Trùng tên sản phẩm thì hỏi xác nhận.
   */
  const submit = async () => {
    if (sending.current) return; // double-click guard
    setError('');
    if (created.current) return finish(created.current); // retry adding without re-creating
    setShowErrors(true);
    if (headerError || errors.some((e) => Object.keys(e).length)) return;
    const payload = rows.map((r) => ({ color: clean(r.color), size: clean(r.size), salePrice: parseMoney(r.salePrice).value ?? null }));
    sending.current = true;
    setBusy(true);
    try {
      const result = await api('/warehouse/catalog/products', {
        method: 'POST',
        body: { categoryId: Number(categoryId), productName: clean(name), variants: payload, allowSimilar }
      });
      created.current = result;
      finish(result);
    } catch (e) {
      setError(e.code === 'SIMILAR_PRODUCT' ? `${e.message} Nếu chắc chắn là sản phẩm khác, đánh dấu xác nhận rồi bấm lại.` : e.message);
    } finally {
      sending.current = false;
      setBusy(false);
    }
  };

  /** Câu lỗi của một ô (chỉ hiện sau khi đã bấm Tạo). */
  const err = (idx, field) => (showErrors ? errors[idx][field] : '');

  return (
    <Dialog open onClose={() => !busy && onClose()} fullWidth maxWidth="xl">
      <DialogTitle>Tạo nhanh hàng mới</DialogTitle>
      <DialogClose onClick={onClose} disabled={busy} />
      <DialogContent dividers>
        <Stack spacing={2}>
          <FlashAlert severity="info">
            Hàng mới tạo chưa có tồn kho và chưa bán online.
          </FlashAlert>
          <>
            <Field
              id="quick-name"
              label="Tên sản phẩm"
              value={name}
              disabled={locked}
              onChange={(e) => setName(e.target.value)}
              error={showErrors && headerError.startsWith('Nhập tên')}
              slotProps={{ htmlInput: { maxLength: 200 } }}
            />
            <Field label="Danh mục">
              <CategoryCascade
                categories={categories}
                path={categoryPath}
                onPath={setCategoryPath}
                disabled={locked}
                error={showErrors && Boolean(headerError) && !headerError.startsWith('Nhập tên') && !headerError.startsWith('Tên')}
                onCreate={createCategoryIn}
              />
            </Field>
            {similar.length > 0 && !locked && (
              <Alert severity={exact.length ? 'warning' : 'info'}>
                <Typography variant="subtitle2">
                  Có sản phẩm tên gần giống trong catalog. Tên giống nhau chưa chắc là cùng sản phẩm — hãy kiểm tra. Nếu là hàng có sẵn,
                  chọn ở bảng chọn hàng; thiếu màu/size thì thêm ở trang Sửa sản phẩm.
                </Typography>
                {similar.map((p) => (
                  <Stack key={p.product_id} direction="row" spacing={1} sx={{ alignItems: 'center', mt: 0.5, flexWrap: 'wrap' }}>
                    <Typography variant="body2">
                      {p.product_name} · {p.category_name || 'Không danh mục'}
                      {p.variants.length ? ` (${p.variants.map((v) => `${v.color}/${v.size}`).join(', ')})` : ''}
                    </Typography>
                  </Stack>
                ))}
              </Alert>
            )}
            {exact.length > 0 && !locked && (
              <FormControlLabel
                control={<Checkbox checked={allowSimilar} onChange={(e) => setAllowSimilar(e.target.checked)} />}
                label="Tôi xác nhận đây là sản phẩm khác, vẫn tạo mới"
              />
            )}
          </>
          {showErrors && headerError && <TimedAlert severity="warning">{headerError}</TimedAlert>}

          <Typography variant="subtitle2">Biến thể cần tạo</Typography>
          <Box sx={{ overflowX: 'auto', maxHeight: 380, overflowY: 'auto' }}>
            <Table size="small" stickyHeader sx={{ minWidth: withOrderFields ? 1180 : 720, '& td': { verticalAlign: 'top', px: 1 } }}>
              <TableHead>
                <TableRow>
                  <TableCell align="center" sx={{ width: 56 }}>
                    STT
                  </TableCell>
                  <TableCell sx={{ minWidth: 170 }}>Màu</TableCell>
                  <TableCell sx={{ minWidth: 120 }}>Size</TableCell>
                  {withOrderFields && <TableCell sx={{ minWidth: 160 }}>Số lượng đặt</TableCell>}
                  {withOrderFields && <TableCell sx={{ minWidth: 210 }}>Đơn giá nhập (VNĐ)</TableCell>}
                  <TableCell sx={{ minWidth: 210 }}>Giá bán (VNĐ, tùy chọn)</TableCell>
                  {withOrderFields && (
                    <TableCell align="right" sx={{ minWidth: 140 }}>
                      Thành tiền nhập
                    </TableCell>
                  )}
                  <TableCell />
                </TableRow>
              </TableHead>
              <TableBody>
                {rows.map((r, idx) => (
                  <TableRow key={idx}>
                    <TableCell align="center" sx={{ color: 'text.secondary', pt: 2 }}>
                      {idx + 1}
                    </TableCell>
                    <TableCell>
                      <SuggestField
                        label={`Màu dòng ${idx + 1}`}
                        value={r.color}
                        options={suggestions.color}
                        disabled={locked}
                        maxLength={30}
                        error={err(idx, 'color')}
                        onChange={(v) => setRow(idx, { color: v })}
                      />
                    </TableCell>
                    <TableCell>
                      <SuggestField
                        label={`Size dòng ${idx + 1}`}
                        value={r.size}
                        options={suggestions.size}
                        disabled={locked}
                        maxLength={10}
                        error={err(idx, 'size')}
                        onChange={(v) => setRow(idx, { size: v })}
                      />
                    </TableCell>
                    {withOrderFields && (
                      <TableCell>
                        <QuantityField
                          label={`Số lượng đặt dòng ${idx + 1}`}
                          value={r.quantity}
                          disabled={locked}
                          error={
                            err(idx, 'quantity') ||
                            (r.quantity !== '' && parseQty(r.quantity) == null ? 'Số nguyên dương (1–1.000.000).' : '')
                          }
                          onChange={(v) => setRow(idx, { quantity: v })}
                        />
                      </TableCell>
                    )}
                    {withOrderFields && (
                      <TableCell>
                        <MoneyField
                          label={`Đơn giá nhập dòng ${idx + 1}`}
                          value={r.unitPrice}
                          disabled={locked}
                          error={err(idx, 'unitPrice') || (parseMoney(r.unitPrice).invalid ? 'Số tiền VNĐ không hợp lệ.' : '')}
                          onChange={(v) => setRow(idx, { unitPrice: v })}
                        />
                      </TableCell>
                    )}
                    <TableCell>
                      <MoneyField
                        label={`Giá bán dòng ${idx + 1}`}
                        value={r.salePrice}
                        disabled={locked}
                        allowEmpty
                        emptyHint="Không bắt buộc"
                        error={err(idx, 'salePrice') || (parseMoney(r.salePrice).invalid ? 'Số tiền VNĐ không hợp lệ.' : '')}
                        onChange={(v) => setRow(idx, { salePrice: v })}
                      />
                    </TableCell>
                    {withOrderFields && (
                      <TableCell align="right" sx={{ pt: 2.25, whiteSpace: 'nowrap', fontWeight: 600 }}>
                        {lineAmount(r) != null ? money(lineAmount(r)) : '—'}
                      </TableCell>
                    )}
                    <TableCell>
                      <IconButton
                        aria-label={`Xóa dòng ${idx + 1}`}
                        disabled={rows.length === 1 || locked}
                        onClick={() => setRows(rows.filter((_, i) => i !== idx))}
                      >
                        <CloseOutlined />
                      </IconButton>
                    </TableCell>
                  </TableRow>
                ))}
              </TableBody>
            </Table>
          </Box>
          <Stack direction={{ xs: 'column', sm: 'row' }} sx={{ justifyContent: 'space-between', alignItems: { sm: 'center' }, gap: 1 }}>
            <Button disabled={rows.length >= 50 || locked} onClick={() => setRows([...rows, emptyRow({ color: rows.at(-1)?.color })])}>
              Thêm màu/size
            </Button>
            {withOrderFields && (
              <Typography variant="subtitle1">
                Tổng số lượng: <b>{number(totalQty)}</b> · Tổng tiền nhập: <b>{money(totalAmount)}</b>
              </Typography>
            )}
          </Stack>
          {error && <Alert severity="error">{error}</Alert>}
        </Stack>
      </DialogContent>
      <DialogActions>
        <Button variant="contained" disabled={busy} onClick={submit}>
          {busy ? 'Đang tạo…' : withOrderFields ? 'Tạo và thêm vào phiếu' : 'Tạo và dùng cho dòng Excel'}
        </Button>
      </DialogActions>
    </Dialog>
  );
}
