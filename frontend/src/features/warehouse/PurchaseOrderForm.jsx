import { useEffect, useMemo, useRef, useState } from 'react';
import { TimedAlert } from 'components/FlashAlert';
import {
  Alert,
  Autocomplete,
  Box,
  Button,
  Dialog,
  DialogActions,
  DialogContent,
  DialogTitle,
  IconButton,
  Stack,
  Table,
  TableBody,
  TableCell,
  TableHead,
  TableRow,
  TextField,
  Typography
} from '@mui/material';
import { CloseOutlined } from '@ant-design/icons';
import { api } from 'services/http';
import { createCategory, getCategories } from 'services/categoryService';
import { useWarehouse } from './WarehouseContext';
import { Field, DialogClose, MoneyInput, useAutoHide, ERROR_MS, StoppedChip, usePagedLines, LinePager } from './components';
import { docCode, money, number, stoppedVariant, supplierKey, variantLabel } from './model';
import VariantPicker from './VariantPicker';
import QuickCreateDialog from './QuickCreateDialog';
import ExcelImportDialog from './ExcelImportDialog';
import { downloadImportTemplate } from './excelWorkbook';
import { MAX_DOCUMENT_LINES, leafCategoryList, matchText } from './excelImport';

// Quick-created rows carry order_quantity / order_unit_price (purchase price for the order line).
const lineFrom = (v) => ({
  detailId: v.detail_id,
  quantity: v.order_quantity ?? 1,
  unitPrice: v.order_unit_price ?? (v.last_order_price != null ? Number(v.last_order_price) : ''),
  info: v
});

/**
 * Purchase order form: supplier first, then goods (picker, Excel, quick create) in one table.
 * Nothing is written until "Lưu phiếu nháp"; quick-created catalogue items are kept in state so a
 * failed save can be retried without creating them again.
 */
// Các cột số / ô nhập số: cùng độ rộng, canh phải, để các cột cách đều nhau
const NUM_COL = { width: 170, whiteSpace: 'nowrap' };

/**
 * Form LẬP / SỬA ĐƠN ĐẶT HÀNG: chọn nhà cung cấp, thêm màu/size (chọn, quét, nhập Excel, tạo nhanh hàng mới),
 * nhập số lượng và đơn giá; lưu nháp / gửi chủ cửa hàng (người nhà) / xác nhận đặt (chủ cửa hàng).
 * Hàng ngừng kinh doanh lưu nháp được nhưng chưa gửi / xác nhận được.
 *
 * @param document đơn đang sửa (trống = lập mới)
 * @param onClose  đóng form
 */
export default function PurchaseOrderForm({ document, onClose }) {
  const { data, run, reload, owner } = useWarehouse();
  // Owner reviewing an order a family member sent: edits keep it waiting for confirmation.
  const reviewing = document?.status === 'PENDING_CONFIRMATION';
  const [suppliers, setSuppliers] = useState([]);
  const [categories, setCategories] = useState([]);
  const [supplierInput, setSupplierInput] = useState(document?.manufacturer_name || '');
  const [supplier, setSupplier] = useState(document?.manufacturer_name || '');
  const [pendingSupplier, setPendingSupplier] = useState(null);
  const [note, setNote] = useState(document?.note || '');
  const [items, setItems] = useState(
    document
      ? document.items.map((i) => ({ detailId: i.detail_id, quantity: i.quantity, unitPrice: Number(i.unit_price), info: i }))
      : []
  );
  const [created, setCreated] = useState([]);
  const [quick, setQuick] = useState(null);
  const [excelOpen, setExcelOpen] = useState(false);
  const [excelBusy, setExcelBusy] = useState(false);
  const [leaving, setLeaving] = useState(false);
  const [message, setMessage] = useState('');
  useAutoHide(message, () => setMessage(''));
  const [error, setError] = useState('');
  useAutoHide(error, () => setError(''), ERROR_MS); // báo lỗi tự ẩn sau 6 giây
  const [saving, setSaving] = useState(false);
  const [checked, setChecked] = useState(false); // đã bấm lưu/gửi: tô đỏ ngay ô số lượng / giá còn sai
  const savingRef = useRef(false);

  useEffect(() => {
    api('/warehouse/suppliers')
      .then(setSuppliers)
      .catch(() => setSuppliers([]));
    getCategories()
      .then((list) => setCategories(list || []))
      .catch(() => setCategories([]));
  }, []);

  // Variants known to the form: snapshot + quick-created ones not yet in the snapshot.
  const variants = useMemo(() => {
    const known = new Map(data.variants.map((v) => [v.detail_id, v]));
    created.forEach((v) => !known.has(v.detail_id) && known.set(v.detail_id, v));
    return [...known.values()];
  }, [data.variants, created]);
  const variantById = useMemo(() => new Map(variants.map((v) => [v.detail_id, v])), [variants]);
  // Danh mục con đang hoạt động: ô chọn Danh mục trong file Excel mẫu + nhận cột Danh mục của hàng mới
  const leafCategories = useMemo(() => leafCategoryList(categories), [categories]);

  /**
   * Tạo trong catalog các hàng mới đọc từ Excel (chủ cửa hàng). Gom theo sản phẩm:
   *  - tên đã có trong THORS → thêm màu/size vào sản phẩm đó;
   *  - tên mới → tạo sản phẩm mới trong danh mục đã chọn.
   * Giá bán (nếu có) chỉ ghi cho hàng mới tạo. Hàng mới: tồn 0, chưa bán online.
   */
  const createFromExcel = async (rawItems) => {
    // Tạo trước các danh mục còn thiếu (từ danh mục lớn tới danh mục con); các dòng chung nhánh dùng chung danh mục vừa tạo
    const madeCategories = new Map(); // "parentId>tên" -> categoryId
    const newItems = [];
    const addedPaths = []; // danh mục vừa tạo, để báo lại cho chủ cửa hàng
    let addedCategories = 0;
    try {
      for (const item of rawItems) {
        if (!item.newCategory) {
          newItems.push(item);
          continue;
        }
        let parentId = item.newCategory.parentId ?? null;
        const { names, path } = item.newCategory;
        const existing = path.split(' > ').slice(0, path.split(' > ').length - names.length); // phần đường dẫn đã có
        for (let j = 0; j < names.length; j++) {
          const name = names[j];
          const key = `${parentId ?? ''}>${matchText(name)}`;
          if (!madeCategories.has(key)) {
            const made = await createCategory({ categoryName: name, parentId });
            madeCategories.set(key, made.categoryId);
            addedCategories++;
            addedPaths.push([...existing, ...names.slice(0, j + 1)].join(' › '));
          }
          parentId = madeCategories.get(key);
        }
        newItems.push({ ...item, categoryId: parentId, newCategory: null });
      }
    } finally {
      if (addedCategories)
        getCategories()
          .then((list) => setCategories(list || []))
          .catch(() => {});
    }
    const groups = new Map();
    for (const item of newItems) {
      const key = item.productId ? `p${item.productId}` : `n${matchText(item.productName)}\u0000${item.categoryId}`;
      if (!groups.has(key)) groups.set(key, { ...item, variants: [] });
      groups.get(key).variants.push({ color: item.color, size: item.size, salePrice: item.salePrice ?? null });
    }
    const made = [];
    try {
      for (const g of groups.values()) {
        let productId = g.productId;
        // API nhận tối đa 50 màu/size mỗi lần
        for (let i = 0; i < g.variants.length; i += 50) {
          const chunk = g.variants.slice(i, i + 50);
          const result = productId
            ? await api(`/warehouse/catalog/products/${productId}/variants`, { method: 'POST', body: { variants: chunk } })
            : await api('/warehouse/catalog/products', {
                method: 'POST',
                body: { categoryId: Number(g.categoryId), productName: g.productName, variants: chunk, allowSimilar: false }
              });
          productId = result.product_id;
          const rows = (result.variants || []).map((v) => ({ ...v, product_id: v.product_id ?? productId, product_name: v.product_name ?? result.product_name }));
          made.push(...rows.filter((r) => !r.already_existed));
          // Ghi nhận ngay từng lần tạo: lần sau bị lỗi thì phần đã tạo vẫn khớp được và vẫn được cảnh báo khi bỏ phiếu
          setCreated((old) => [...old, ...rows.filter((r) => !old.some((o) => o.detail_id === r.detail_id))]);
        }
      }
    } finally {
      reload().catch(() => {});
      // Sản phẩm mới và danh mục app đã xếp vào, để chủ cửa hàng biết hàng nằm ở đâu
      const placed = [...groups.values()]
        .filter((g) => !g.productId && g.categoryPath)
        .map((g) => `${g.productName} → ${g.categoryPath.replace(/ > /g, ' › ')}`);
      createdNote.current =
        made.length || addedPaths.length
          ? (addedPaths.length ? `Đã tạo ${addedPaths.length} danh mục mới: ${addedPaths.join('; ')}. ` : '') +
            `Đã tạo trong catalog ${made.length} màu/size mới (tồn 0, chưa bán online)` +
            (placed.length ? `, xếp vào danh mục: ${placed.join('; ')}. ` : '. ')
          : '';
      if (createdNote.current) setMessage(createdNote.current);
    }
  };
  const createdNote = useRef('');
  const existingIds = useMemo(() => new Set(items.map((i) => i.detailId)), [items]);

  // Returns an error message, or '' when the rows were added.
  const addLines = (rows) => {
    const fresh = rows.filter((r) => !existingIds.has(r.detail_id));
    if (items.length + fresh.length > MAX_DOCUMENT_LINES)
      return `Một phiếu tối đa ${MAX_DOCUMENT_LINES} biến thể. Hãy tách thành nhiều phiếu.`;
    setItems((old) => [...old, ...fresh.filter((r) => !old.some((o) => o.detailId === r.detail_id)).map(lineFrom)]);
    return '';
  };

  /** Chọn nhà cung cấp; đã có dòng hàng thì hỏi lại trước khi đổi. */
  const chooseSupplier = (value) => {
    const name = String(value || '').trim();
    if (!name || supplierKey(name) === supplierKey(supplier)) return;
    if (items.length) setPendingSupplier(name);
    else setSupplier(name);
  };

  // Ticking a row in the picker puts it straight on the order; unticking takes it off.
  const toggleLines = (rows, add) => {
    if (add) {
      const problem = addLines(rows);
      if (problem) setError(problem);
      return;
    }
    const ids = new Set(rows.map((r) => r.detail_id));
    setItems((old) => old.filter((i) => !ids.has(i.detailId)));
  };

  /** Sửa một phần của dòng hàng thứ idx. */
  const update = (idx, patch) => setItems(items.map((x, i) => (i === idx ? { ...x, ...patch } : x)));
  // Ô số lượng / đơn giá sai thì tô đỏ ngay tại ô (không báo chung ở cuối form)
  const qtyBad = (i) => !/^\d+$/.test(String(i.quantity)) || Number(i.quantity) < 1 || Number(i.quantity) > 1000000;
  /** Đơn giá sai (không phải số nguyên tối đa 12 chữ số). */
  const priceBad = (i) => !/^\d{1,12}$/.test(String(i.unitPrice));
  const amount = items.reduce((n, i) => n + Number(i.quantity || 0) * Number(i.unitPrice || 0), 0);
  // Bảng "Hàng trên phiếu" chia trang
  const lines = usePagedLines(items);
  // Hàng ngừng kinh doanh trên phiếu (vd. phiếu sao chép từ đơn cũ): lưu nháp được, nhưng chưa gửi / xác nhận đặt được
  // cho tới khi bật lại bên Sản phẩm hoặc xóa dòng đó.
  const infoOf = (item) => variantById.get(item.detailId) || item.info;
  const stoppedLines = items.filter((i) => stoppedVariant(infoOf(i)));
  const hasStopped = stoppedLines.length > 0;
  // Bật lại ở tab khác rồi quay về: tải lại danh sách hàng để nhãn và nút cập nhật theo
  useEffect(() => {
    if (!hasStopped) return undefined;
    /** Quay lại tab này thì tải lại dữ liệu kho (có thể đã bật bán lại hàng ở tab khác). */
    const refresh = () => reload().catch(() => {});
    window.addEventListener('focus', refresh);
    return () => window.removeEventListener('focus', refresh);
  }, [hasStopped, reload]);

  // confirmNow: chủ cửa hàng lưu rồi xác nhận đặt hàng luôn (không cần mở lại phiếu nháp).
  // sendNow: người nhà lưu rồi gửi chủ cửa hàng luôn (phiếu thành "Nháp - đã gửi", chủ cửa hàng nhận thông báo).
  const save = async (confirmNow = false, sendNow = false) => {
    if (savingRef.current) return; // double-click guard
    setError('');
    if (!supplier.trim()) return setError('Chọn nhà cung cấp trước.');
    if (!items.length) return setError('Phiếu chưa có hàng.');
    setChecked(true);
    // Ô sai đã tô đỏ kèm chữ hướng dẫn; dòng sai có thể ở trang khác của bảng nên mở trang đó và báo số dòng
    const bad = items.filter((i) => qtyBad(i) || priceBad(i));
    if (bad.length) {
      lines.pager.onPage(Math.floor(items.indexOf(bad[0]) / lines.pager.size));
      return setError(`${number(bad.length)} dòng chưa nhập đúng số lượng hoặc giá nhập. Đã mở trang có dòng đó, ô sai tô đỏ.`);
    }
    savingRef.current = true;
    setSaving(true);
    try {
      let saved = null;
      await run(
        async () => {
          saved = await api(`/warehouse/documents${document ? `/${document.receipt_id}` : ''}`, {
            method: document ? 'PUT' : 'POST',
            body: {
              type: 'PURCHASE_ORDER',
              sourceId: null,
              manufacturer: supplier.trim(),
              note: note.trim(),
              items: items.map((i) => ({ detailId: i.detailId, sourceItemId: null, quantity: Number(i.quantity), unitPrice: Number(i.unitPrice) }))
            }
          });
          if (confirmNow) {
            try {
              await api(`/warehouse/documents/${saved?.receipt_id ?? document.receipt_id}/confirm`, { method: 'POST' });
            } catch (e) {
              // Phiếu đã lưu: lần bấm sau phải sửa đúng phiếu đó, không tạo phiếu mới
              throw new Error(`Đã lưu phiếu nháp nhưng chưa xác nhận được: ${e.message} Mở phiếu trong danh sách để xác nhận lại.`);
            }
          }
          if (sendNow) {
            try {
              await api(`/warehouse/documents/${saved?.receipt_id ?? document.receipt_id}/submit`, { method: 'POST' });
            } catch (e) {
              throw new Error(`Đã lưu phiếu nháp nhưng chưa gửi được cho chủ cửa hàng: ${e.message} Mở phiếu trong danh sách để gửi lại.`);
            }
          }
          return saved;
        },
        confirmNow
          ? 'Đã lưu và xác nhận phiếu đặt hàng. Khi hàng về, lập phiếu nhập từ phiếu đặt này.'
          : sendNow
            ? 'Đã gửi phiếu đặt hàng cho chủ cửa hàng xác nhận.'
            : reviewing
            ? 'Đã lưu thay đổi. Phiếu vẫn chờ xác nhận.'
            : 'Đã lưu phiếu đặt nháp.'
      );
      onClose();
    } catch (e) {
      if (e.message.startsWith('Đã lưu phiếu nháp nhưng')) {
        onClose();
        return;
      }
      setError(
        `${e.message}${created.length ? ' Hàng vừa tạo nhanh vẫn được giữ trên phiếu; bấm lưu lại sẽ không tạo lại sản phẩm.' : ''}`
      );
    } finally {
      savingRef.current = false;
      setSaving(false);
    }
  };

  /** Đóng form; đã tạo hàng mới trong catalog thì hỏi lại trước khi bỏ phiếu. */
  const tryClose = () => {
    if (saving) return;
    if (created.length) setLeaving(true);
    else onClose();
  };

  // Called by QuickCreateDialog after the catalogue call succeeded; returns '' or an error message.
  const onQuickCreated = (rows, assign, initial = {}) => {
    const fresh = rows.filter((r) => !r.already_existed);
    // Record created items first so "bỏ phiếu" can warn even if adding to the form fails.
    setCreated((old) => [...old, ...fresh.filter((r) => !old.some((o) => o.detail_id === r.detail_id))]);
    reload().catch(() => {});
    if (assign) {
      const same = (a, b) => supplierKey(a) === supplierKey(b);
      const match = rows.find((r) => same(r.color, initial.color) && same(r.size, initial.size)) || rows[0];
      assign(match?.detail_id);
    } else {
      const problem = addLines(rows);
      if (problem) return problem;
    }
    setQuick(null);
    /** Danh sách tên màu/size, cách nhau dấu chấm phẩy. */
    const label = (list) => list.map((r) => `${r.product_name} · ${r.color} · ${r.size}`).join('; ');
    const existed = rows.filter((r) => r.already_existed);
    setMessage(
      `${fresh.length ? `Đã tạo trong catalog: ${label(fresh)} (tồn 0, chưa bán online).` : ''}${
        existed.length ? ` Đã có sẵn trong catalog, không tạo mới: ${label(existed)}.` : ''
      } ${assign ? 'Đã gán cho dòng Excel.' : 'Đã thêm vào phiếu với số lượng và đơn giá nhập vừa khai báo; phiếu chưa được lưu.'}`.trim()
    );
    return '';
  };

  return (
    <>
      <Dialog open onClose={tryClose} fullWidth maxWidth="xl">
        <DialogTitle>{document ? `Sửa ${docCode(document)}` : 'Tạo phiếu đặt hàng'}</DialogTitle>
        <DialogClose onClick={tryClose} disabled={saving} />
        <DialogContent>
          <Stack spacing={2.5} sx={{ pt: 1 }}>
            
            <Box>
              <Typography component="label" variant="subtitle2" htmlFor="po-supplier">
                1. Nhà cung cấp
              </Typography>
              <Autocomplete
                freeSolo
                options={suppliers}
                getOptionLabel={(o) => (typeof o === 'string' ? o : o.name)}
                renderOption={(props, o) => (
                  <li {...props} key={o.name}>
                    {o.name}
                    <Typography variant="caption" color="text.secondary" sx={{ ml: 1 }}>
                      {o.confirmed_orders ? `${o.confirmed_orders} phiếu đặt đã xác nhận` : 'chưa có phiếu đã xác nhận'}
                    </Typography>
                  </li>
                )}
                inputValue={supplierInput}
                onInputChange={(_, v) => setSupplierInput(v)}
                // Typed a new name and clicked away: use it, no extra button needed.
                onBlur={() => chooseSupplier(supplierInput)}
                onChange={(_, v) => {
                  const name = typeof v === 'string' ? v : v?.name;
                  if (name) {
                    setSupplierInput(name);
                    chooseSupplier(name);
                  }
                }}
                renderInput={(params) => (
                  <TextField
                    {...params}
                    id="po-supplier"
                    size="small"
                    placeholder="Gõ tên để chọn nhà cung cấp đã có, hoặc nhập tên mới"
                    slotProps={{ ...params.slotProps, htmlInput: { ...params.slotProps?.htmlInput, maxLength: 200 } }}
                  />
                )}
              />
            </Box>
            {supplier && (
              <Typography>
                Nhà cung cấp trên phiếu: <b>{supplier}</b>
                {!suppliers.some((s) => supplierKey(s.name) === supplierKey(supplier)) && ' (mới, chưa có lịch sử)'}
              </Typography>
            )}

            {supplier ? (
              <>
                <Typography variant="subtitle2">2. Chọn hàng</Typography>
                <VariantPicker
                  supplier={supplier}
                  excludeOrderId={document?.receipt_id}
                  categories={categories}
                  existingIds={existingIds}
                  onToggle={toggleLines}
                  // Only the owner creates new products; a family member asks in the note.
                  onQuickCreate={owner ? () => setQuick({}) : undefined}
                />
                <Stack direction={{ xs: 'column', sm: 'row' }} spacing={1} sx={{ alignItems: { sm: 'center' } }}>
                  <Button variant="outlined" disabled={saving || excelBusy} onClick={() => setExcelOpen(true)}>
                    Nhập từ Excel
                  </Button>
                  <Button
                    disabled={saving || excelBusy}
                    onClick={async () => {
                      setExcelBusy(true);
                      try {
                        await downloadImportTemplate({ type: 'PURCHASE_ORDER', variants, sourceItems: [], categories: leafCategories });
                      } catch (e) {
                        setError(e.message || 'Không tạo được file mẫu Excel.');
                      } finally {
                        setExcelBusy(false);
                      }
                    }}
                  >
                    {excelBusy ? 'Đang tạo mẫu…' : 'Tải mẫu Excel'}
                  </Button>
                  
                </Stack>
              </>
            ) : (
              <TimedAlert severity="warning">Chọn nhà cung cấp để bắt đầu thêm hàng.</TimedAlert>
            )}

            {message && (
              <Alert severity="success" onClose={() => setMessage('')}>
                {message}
              </Alert>
            )}

            <Typography variant="subtitle2">3. Hàng trên phiếu ({items.length}/{MAX_DOCUMENT_LINES} biến thể)</Typography>
            <Box sx={{ overflowX: 'auto' }}>
              <Table size="small">
                <TableHead>
                  <TableRow>
                    <TableCell align="center" sx={{ width: 56 }}>
                      STT
                    </TableCell>
                    <TableCell>Sản phẩm · màu · size</TableCell>
                    <TableCell align="right" sx={NUM_COL}>Tồn hiện tại</TableCell>
                    <TableCell align="right" sx={NUM_COL}>Đang đặt từ NCC này</TableCell>
                    <TableCell align="right" sx={NUM_COL}>Số lượng đặt</TableCell>
                    <TableCell align="right" sx={NUM_COL}>Đơn giá nhập</TableCell>
                    <TableCell align="right" sx={NUM_COL}>Thành tiền</TableCell>
                    <TableCell />
                  </TableRow>
                </TableHead>
                <TableBody>
                  {lines.visible.map((item, offset) => {
                    const idx = lines.start + offset;
                    const v = infoOf(item);
                    const label = v ? variantLabel(v) : 'Sản phẩm không còn trong danh sách';
                    const isNew = created.some((c) => c.detail_id === item.detailId);
                    return (
                      <TableRow key={item.detailId}>
                        <TableCell align="center" sx={{ color: 'text.secondary' }}>
                          {idx + 1}
                        </TableCell>
                        <TableCell>
                          {label} {stoppedVariant(v) && <StoppedChip row={v} then="quay lại đây, hoặc xóa dòng này khỏi phiếu" />}
                          {isNew && (
                            <Typography variant="caption" color="success.main" component="div">
                              Mới tạo trong catalog
                            </Typography>
                          )}
                        </TableCell>
                        <TableCell align="right">{v?.stock_quantity != null ? number(v.stock_quantity) : '—'}</TableCell>
                        <TableCell align="right">{item.info?.on_order_supplier != null ? number(item.info.on_order_supplier) : '—'}</TableCell>
                        <TableCell align="right">
                          <TextField
                            size="small"
                            sx={{ width: 110 }}
                            value={item.quantity}
                            error={checked && qtyBad(item)}
                            helperText={checked && qtyBad(item) ? 'Nhập số lượng' : ''}
                            onChange={(e) => update(idx, { quantity: e.target.value.replace(/[^\d]/g, '') })}
                            slotProps={{ htmlInput: { inputMode: 'numeric', 'aria-label': `Số lượng ${label}` } }}
                          />
                        </TableCell>
                        <TableCell align="right">
                          <MoneyInput
                            fullWidth={false}
                            sx={{ width: 150 }}
                            value={item.unitPrice}
                            placeholder="Nhập giá"
                            error={checked && priceBad(item)}
                            helperText={checked && priceBad(item) ? 'Nhập giá nhập' : ''}
                            onChange={(v) => update(idx, { unitPrice: v })}
                            slotProps={{
                              htmlInput: {
                                inputMode: 'numeric',
                                maxLength: 15,
                                'aria-label': `Đơn giá nhập ${label}`
                              }
                            }}
                          />
                        </TableCell>
                        <TableCell align="right">{money(Number(item.quantity || 0) * Number(item.unitPrice || 0))}</TableCell>
                        <TableCell>
                          <IconButton aria-label={`Xóa dòng ${label}`} onClick={() => setItems(items.filter((_, i) => i !== idx))}>
                            <CloseOutlined />
                          </IconButton>
                        </TableCell>
                      </TableRow>
                    );
                  })}
                  {!items.length && (
                    <TableRow>
                      <TableCell colSpan={8} sx={{ py: 3, color: 'text.secondary' }}>
                        {owner
                          ? 'Chưa có hàng. Tích chọn ở bảng trên, nhập Excel hoặc tạo nhanh hàng mới.'
                          : 'Chưa có hàng. Tích chọn ở bảng trên hoặc nhập Excel. Hàng chưa có trong hệ thống: ghi vào ghi chú.'}
                      </TableCell>
                    </TableRow>
                  )}
                </TableBody>
              </Table>
            </Box>
            <LinePager pager={lines.pager} />
            <Stack direction="row" sx={{ justifyContent: 'space-between', flexWrap: 'wrap', gap: 1 }}>
              <Typography variant="h5">Tổng số lượng: {number(items.reduce((n, i) => n + Number(i.quantity || 0), 0))}</Typography>
              <Typography variant="h5">Tổng tiền đặt: {money(amount)}</Typography>
            </Stack>
            <Field
              id="po-note"
              label="Ghi chú"
              value={note}
              onChange={(e) => setNote(e.target.value)}
              multiline
              minRows={2}
              slotProps={{ htmlInput: { maxLength: 255 } }}
            />
            {hasStopped && (
              <Alert severity="warning">
                {`Phiếu có ${number(stoppedLines.length)} màu/size đang ngừng kinh doanh: ${stoppedLines
                  .map((i) => variantLabel(infoOf(i)))
                  .join('; ')}. Bấm "Ngừng kinh doanh · bật lại" để bật lại, hoặc xóa dòng đó khỏi phiếu, rồi mới ${
                  owner ? 'xác nhận đặt hàng' : 'gửi chủ cửa hàng'
                } được. Vẫn lưu nháp được.`}
              </Alert>
            )}
            {error && <Alert severity="error">{error}</Alert>}
          </Stack>
        </DialogContent>
        <DialogActions>
          <Button
            variant={owner || !reviewing ? 'outlined' : 'contained'}
            onClick={() => save(false)}
            disabled={saving || !supplier || !items.length}
          >
            {saving ? 'Đang lưu…' : reviewing ? 'Lưu thay đổi' : 'Lưu phiếu nháp'}
          </Button>
          {owner && (
            <Button variant="contained" onClick={() => save(true)} disabled={saving || !supplier || !items.length || hasStopped}>
              {saving ? 'Đang lưu…' : 'Lưu và xác nhận đặt hàng'}
            </Button>
          )}
          {!owner && !reviewing && (
            <Button variant="contained" onClick={() => save(false, true)} disabled={saving || !supplier || !items.length || hasStopped}>
              {saving ? 'Đang gửi…' : 'Gửi chủ cửa hàng'}
            </Button>
          )}
        </DialogActions>
      </Dialog>

      {pendingSupplier && (
        <Dialog open maxWidth="sm" fullWidth onClose={() => setPendingSupplier(null)}>
          <DialogTitle>Đổi nhà cung cấp?</DialogTitle>
          <DialogContent>
            <Typography>
              Phiếu đang có {items.length} dòng hàng chọn cho <b>{supplier}</b>. Đổi sang <b>{pendingSupplier}</b>: đơn giá và lượng
              “đang đặt” đang hiển thị là theo nhà cung cấp cũ. Chọn cách xử lý các dòng hàng.
            </Typography>
          </DialogContent>
          <DialogActions sx={{ flexWrap: 'wrap', gap: 1 }}>
            <Button
              onClick={() => {
                setSupplierInput(supplier);
                setPendingSupplier(null);
              }}
            >
              Giữ nhà cung cấp cũ
            </Button>
            <Button
              color="error"
              onClick={() => {
                setSupplier(pendingSupplier);
                setItems([]);
                setPendingSupplier(null);
              }}
            >
              Đổi và xóa các dòng
            </Button>
            <Button
              variant="contained"
              onClick={() => {
                setSupplier(pendingSupplier);
                setItems(items.map((i) => ({ ...i, info: { ...i.info, on_order_supplier: undefined } })));
                setPendingSupplier(null);
              }}
            >
              Đổi và giữ các dòng
            </Button>
          </DialogActions>
        </Dialog>
      )}

      {leaving && (
        <Dialog open maxWidth="sm" fullWidth onClose={() => setLeaving(false)}>
          <DialogTitle>Bỏ phiếu đặt?</DialogTitle>
          <DialogContent>
            <Alert severity="warning">
              Các hàng sau đã được tạo trong catalog và sẽ vẫn còn đó dù bạn bỏ phiếu (tồn 0, chưa bán online):
              <ul>
                {created.map((c) => (
                  <li key={c.detail_id}>
                    {c.product_name} · {c.color} · {c.size}
                  </li>
                ))}
              </ul>
            </Alert>
          </DialogContent>
          <DialogActions>
            <Button onClick={() => setLeaving(false)}>Ở lại phiếu</Button>
            <Button color="warning" variant="contained" onClick={onClose}>
              Bỏ phiếu
            </Button>
          </DialogActions>
        </Dialog>
      )}

      {quick && (
        <QuickCreateDialog
          initial={quick.initial}
          variants={variants}
          withOrderFields={!quick.assign}
          onClose={() => setQuick(null)}
          onCreated={(rows) => onQuickCreated(rows, quick.assign, quick.initial)}
        />
      )}

      {excelOpen && (
        <ExcelImportDialog
          type="PURCHASE_ORDER"
          variants={variants}
          sourceItems={[]}
          currentItems={items}
          onClose={() => setExcelOpen(false)}
          onQuickCreate={owner ? (initial, assign) => setQuick({ initial, assign }) : undefined}
          leafCategories={leafCategories}
          allCategories={categories}
          onCreateNew={owner ? createFromExcel : undefined}
          onApply={(report) => {
            setItems(report.items.map((i) => ({ ...i, info: i.info || variantById.get(i.detailId) })));
            setMessage(`${createdNote.current}Đã điền ${report.imports.length} biến thể từ Excel. Kiểm tra rồi lưu phiếu nháp.`);
            createdNote.current = '';
            setExcelOpen(false);
          }}
        />
      )}
    </>
  );
}
