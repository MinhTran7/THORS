/**
 * FORM LẬP / SỬA PHIẾU KHO. Đơn đặt hàng dùng PurchaseOrderForm; phiếu nhập và phiếu trả NCC dùng
 * SourceDocumentForm (luôn lập từ một phiếu nguồn: phiếu nhập từ đơn đặt / phiếu trả, phiếu trả từ phiếu nhập).
 */
import { useRef, useState } from 'react';
import { useFormik } from 'formik';
import * as Yup from 'yup';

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
import FlashAlert from 'components/FlashAlert';

import { CloseOutlined } from '@ant-design/icons';
import { api } from 'services/http';
import { useWarehouse } from './WarehouseContext';
import { Choice, Field, DialogClose, MoneyInput, useAutoHide, ERROR_MS, usePagedLines, LinePager } from './components';
import {
  docCode,
  money,
  number,
  plainText,
  reservedReturnQty,
  returnableQty,
  textMatches,
  typeLabel,
  variantLabel,
  when
} from './model';

import ExcelImportDialog from './ExcelImportDialog';
import { downloadImportTemplate } from './excelWorkbook';
import PurchaseOrderForm from './PurchaseOrderForm';

// Các cột số / ô nhập số trong bảng hàng: cùng độ rộng, canh phải, để các cột cách đều nhau
const NUM_COL = { width: 170, whiteSpace: 'nowrap' };

/** Chọn form theo loại phiếu. */
export default function DocumentForm(props) {
  return props.type === 'PURCHASE_ORDER' ? (
    <PurchaseOrderForm document={props.document} onClose={props.onClose} />
  ) : (
    <SourceDocumentForm {...props} />
  );
}

/**
 * Form PHIẾU NHẬP / PHIẾU TRẢ NCC: chọn nhà cung cấp → phiếu nguồn, các dòng lấy từ phiếu nguồn
 * (số mặc định = số còn chờ / còn trả được), nhập lý do khi nhận thiếu / thừa hoặc khi trả; lưu nháp / gửi / xác nhận.
 *
 * @param type     RECEIPT hoặc SUPPLIER_RETURN
 * @param document phiếu đang sửa (trống = lập mới)
 * @param source   phiếu nguồn chọn sẵn
 * @param onClose  đóng form
 */
function SourceDocumentForm({
  type,
  document,
  source,
  onClose
}) {
  const { data, documents, run, owner } = useWarehouse();
  // Receipts have no separate draft step: the owner records what arrived and it goes into stock at once;
  // a family member sends it to the owner for confirmation.
  const isReceipt = type === 'RECEIPT';

  const [error, setError] = useState('');
  useAutoHide(error, () => setError(''), ERROR_MS); // báo lỗi tự ẩn sau 6 giây
  const [variant, setVariant] = useState('');
  const [excelOpen, setExcelOpen] = useState(false);
  const [excelBusy, setExcelBusy] = useState(false);
  const [importMessage, setImportMessage] = useState('');
  useAutoHide(importMessage, () => setImportMessage(''));
  // Supplier return: which button was pressed. 'draft' only saves; 'confirm' (owner) saves and
  // dispatches at once (stock goes down); 'submit' (family) saves and sends to the owner.
  const returnIntent = useRef('draft');
  // Bấm gửi / xác nhận mà thiếu lý do: bôi đỏ ô lý do cho tới khi nhập
  const [noteMissing, setNoteMissing] = useState(false);
  // Đưa ô lý do / ghi chú vào tầm nhìn và đặt con trỏ vào đó
  const focusNote = () =>
    setTimeout(() => {
      const el = window.document.getElementById('note');
      el?.scrollIntoView({ behavior: 'smooth', block: 'center' });
      el?.focus();
    }, 0);

  const initialSource =
    document?.source_receipt_id ||
    source?.receipt_id ||
    '';

  const isReturn = type === 'SUPPLIER_RETURN';
  // Returns: received − already dispatched returns (approved but not dispatched returns do not count).
  // Receipts: what is still to receive. From a purchase order line: ordered − received; from a
  // supplier return line (exchange): replacement agreed − replacement already received.
  const exchangeLine = (i) =>
    documents.find((d) => d.receipt_id === i.receipt_id)?.receipt_type === 'SUPPLIER_RETURN';
  /**
   * Số còn làm được của một dòng nguồn: phiếu trả = số còn trả được (trừ số đã nằm trong phiếu trả khác chưa xuất);
   * phiếu nhập = số còn chờ nhận (hàng đổi theo số NCC đồng ý đổi).
   */
  const open = (i) =>
    isReturn
      ? // Trừ cả số đã nằm trong phiếu trả khác chưa xuất, để không lập trùng
        Math.max(0, returnableQty(i) - reservedReturnQty(documents, i.receipt_item_id, document?.receipt_id))
      : (exchangeLine(i) ? Number(i.exchanged_quantity) : i.quantity) - i.handled_quantity;

  const sources = documents.filter(
    (d) =>
      (type === 'RECEIPT'
        ? ['PURCHASE_ORDER', 'SUPPLIER_RETURN'].includes(d.receipt_type)
        : d.receipt_type === 'RECEIPT') &&
      d.status === 'CONFIRMED' &&
      ((d.items || []).some((i) => open(i) > 0) ||
        d.receipt_id === Number(initialSource))
  );

  // Only lines of the chosen receipt; a draft keeps its quantities on the lines it already had.
  const returnLines = (id, existing = []) =>
    (
      documents.find(
        (d) => d.receipt_id === Number(id)
      )?.items || []
    )
      .filter(
        (i) =>
          returnableQty(i) > 0 ||
          existing.some((e) => e.source_receipt_item_id === i.receipt_item_id)
      )
      .map((i) => ({
        detailId: i.detail_id,
        sourceItemId: i.receipt_item_id,
        quantity:
          existing.find((e) => e.source_receipt_item_id === i.receipt_item_id)?.quantity ?? 0,
        // Return price comes from the receipt line (receipts have no discount/tax fields).
        unitPrice: i.unit_price
      }));

  /**
   * Các dòng của phiếu nguồn còn làm được, đổi sẵn thành dòng phiếu mới (số = số còn lại, giá = giá dòng nguồn).
   */
  const available = (id) =>
    (
      documents.find(
        (d) => d.receipt_id === Number(id)
      )?.items || []
    )
      .filter((i) => open(i) > 0)
      .map((i) => ({
        detailId: i.detail_id,
        sourceItemId: i.receipt_item_id,
        // Receipts start with the outstanding quantity.
        quantity: open(i),
        unitPrice: i.unit_price,
        remaining: open(i)
      }));

  const f = useFormik({
    initialValues: {
      sourceId: initialSource,
      manufacturer: document?.manufacturer_name || '',
      note: document?.note || '',
      items: isReturn
        ? initialSource
          ? returnLines(initialSource, document?.items)
          : []
        : document
        ? document.items.map((i) => ({
            detailId: i.detail_id,
            sourceItemId: i.source_receipt_item_id,
            quantity: i.quantity,
            unitPrice: i.unit_price
          }))
        : initialSource
          ? available(initialSource)
          : []
    },

    validationSchema: Yup.object({
      manufacturer:
        type === 'PURCHASE_ORDER'
          ? Yup.string()
              .trim()
              .required(
                'Nhập tên nhà sản xuất/nhà cung cấp.'
              )
              .max(200)
          : Yup.string(),
      sourceId:
        type !== 'PURCHASE_ORDER'
          ? Yup.number()
              .typeError('Chọn phiếu nguồn.')
              .required('Chọn phiếu nguồn.')
          : Yup.mixed(),
      // The return reason is required before submitting/approving (checked there and in the
      // backend); a draft may be saved without it.
      note: Yup.string().max(255)
    }),

    onSubmit: async (values) => {
      setError('');
      // Phiếu trả: theo nút đã bấm (người nhà: 'draft' lưu nháp / 'submit' gửi duyệt; chủ cửa hàng: 'draft' / 'confirm')
      const intent = type === 'SUPPLIER_RETURN' ? returnIntent.current : 'draft';
      // Phiếu nhập của người nhà: không có lưu nháp, luôn lưu rồi gửi chủ cửa hàng xác nhận
      const receiptIntent = 'submit';
      if (mismatch && !values.note.trim()) {
        f.setFieldTouched('note', true, false);
        setError(`Số nhận thực tế khác đơn đặt (${mismatch} sản phẩm). Nhập lý do.`);
        focusNote();
        return;
      }
      if (intent !== 'draft' && !values.note.trim()) {
        f.setFieldTouched('note', true, false);
        setError(owner ? 'Nhập lý do trả hàng trước khi xác nhận phiếu.' : 'Nhập lý do trả hàng trước khi gửi chủ cửa hàng duyệt.');
        // Ô lý do ở đầu form: cuộn lên, bôi đỏ và đặt con trỏ vào đó, khỏi phải tự tìm
        setNoteMissing(true);
        focusNote();
        return;
      }

      const badQty = values.items.find(
        (i) =>
          !Number.isInteger(Number(i.quantity)) ||
          Number(i.quantity) < 0 ||
          Number(i.quantity) > 1000000 ||
          (
            type === 'PURCHASE_ORDER' &&
            Number(i.quantity) === 0
          )
      );
      if (badQty) {
        showLine(badQty);
        setError(
          `Số lượng dòng "${lineName(badQty)}" chưa đúng: phải là số nguyên từ 0 đến 1000000; dòng đặt hàng phải lớn hơn 0. Đã mở trang có dòng đó.`
        );
        return;
      }

      const over = values.items.find((i) => {
        const line = (sourceDocument?.items || []).find(
          (x) => x.receipt_item_id === i.sourceItemId
        );
        // Nhận theo đơn đặt được nhận nhiều hơn số đặt; chỉ hàng đổi và phiếu trả mới bị chặn vượt.
        return line && Number(i.quantity) > open(line) && (type !== 'RECEIPT' || exchangeLine(line));
      });

      if (over) {
        showLine(over);
        setError(
          type === 'RECEIPT'
            ? `Dòng "${lineName(over)}" nhận vượt số hàng đổi còn chờ nhận. Đã mở trang có dòng đó.`
            : `Dòng "${lineName(over)}" trả vượt số lượng còn được trả. Đã mở trang có dòng đó.`
        );
        return;
      }

      const items = values.items
        .filter(
          (i) => Number(i.quantity) > 0
        )
        .map((i) => ({
          detailId: i.detailId,
          sourceItemId: i.sourceItemId || null,
          quantity: Number(i.quantity),
          unitPrice: Number(i.unitPrice)
        }));

      if (
        !items.length ||
        items.some(
          (i) =>
            !Number.isInteger(i.quantity) ||
            i.quantity > 1000000 ||
            !Number.isInteger(i.unitPrice) ||
            i.unitPrice < 0 ||
            i.unitPrice > 999999999999
        )
      ) {
        setError(
          'Cần ít nhất một dòng có số lượng nguyên dương; đơn giá phải là số nguyên VNĐ hợp lệ.'
        );
        return;
      }

      // Remaining per order line as shown on this form; the backend refuses the confirm if another
      // receipt changed it in the meantime.
      const expectedRemaining = () =>
        Object.fromEntries(
          items
            .map((i) => (sourceDocument?.items || []).find((x) => x.receipt_item_id === i.sourceItemId))
            .filter(Boolean)
            .map((line) => [line.receipt_item_id, Math.max(0, line.quantity - line.handled_quantity)])
        );

      try {
        await run(
          async () => {
            const saved = await api(
              `/warehouse/documents${
                document
                  ? `/${document.receipt_id}`
                  : ''
              }`,
              {
                method: document ? 'PUT' : 'POST',
                body: {
                  type,
                  sourceId:
                    type === 'PURCHASE_ORDER'
                      ? null
                      : Number(values.sourceId),
                  manufacturer:
                    type === 'PURCHASE_ORDER'
                      ? values.manufacturer.trim()
                      : null,
                  note: values.note.trim(),
                  items
                }
              }
            );
            const id = document?.receipt_id ?? saved.receipt_id;
            if (!isReceipt) {
              if (intent === 'draft') return saved;
              try {
                return await api(`/warehouse/documents/${id}/${intent}`, { method: 'POST' });
              } catch (e) {
                // The draft itself is saved; say so, so the user does not create it a second time.
                throw new Error(`Đã lưu phiếu nháp nhưng chưa ${intent === 'confirm' ? 'xuất trả' : 'gửi duyệt'} được: ${e.message}`);
              }
            }
            if (!owner) {
              if (receiptIntent === 'draft') return saved;
              return api(`/warehouse/documents/${id}/submit`, { method: 'POST' });
            }
            return api(`/warehouse/documents/${id}/confirm`, {
              method: 'POST',
              ...(sourceDocument?.receipt_type === 'PURCHASE_ORDER' ? { body: { expectedRemaining: expectedRemaining() } } : {})
            });
          },
          !isReceipt
            ? intent === 'confirm'
              ? 'Đã xuất trả hàng cho nhà cung cấp.'
              : intent === 'submit'
                ? 'Đã gửi chủ cửa hàng duyệt.'
                : 'Đã lưu phiếu nháp.'
            : owner
              ? 'Đã xác nhận phiếu nhập, chờ in tem và quét kiểm hàng.'
              : receiptIntent === 'draft'
                ? 'Đã lưu phiếu nháp. Bấm "Gửi chủ cửa hàng" khi sẵn sàng.'
                : 'Đã gửi chủ cửa hàng xác nhận.'
        );

        onClose();
      } catch (e) {
        setError(e.message);
      }
    }
  });

  const sourceDocument = documents.find(
    (d) => d.receipt_id === Number(f.values.sourceId)
  );

  const canImport = type === 'PURCHASE_ORDER';
  // Nhận theo đơn đặt mà khác số còn chờ nhận (thiếu hoặc thừa): bắt buộc ghi lý do (kiểm hàng diễn ra ở bước này).
  // Nhận đủ đúng số thì không cần.
  const [shortBy, overBy] =
    type === 'RECEIPT' && sourceDocument?.receipt_type === 'PURCHASE_ORDER'
      ? (sourceDocument.items || []).reduce(
          ([lack, extra], line) => {
            const got = f.values.items
              .filter((i) => i.sourceItemId === line.receipt_item_id)
              .reduce((m, i) => m + Number(i.quantity || 0), 0);
            return [lack + Math.max(0, open(line) - got), extra + Math.max(0, got - open(line))];
          },
          [0, 0]
        )
      : [0, 0];
  const mismatch = [shortBy > 0 && `thiếu ${shortBy}`, overBy > 0 && `thừa ${overBy}`].filter(Boolean).join(', ');

  const total = f.values.items.reduce(
    (n, i) => n + Number(i.quantity || 0),
    0
  );
  // Bảng hàng trên phiếu chia trang
  const paged = usePagedLines(f.values.items);
  /** Mở trang của bảng có dòng {@code item} (dòng đang báo lỗi có thể ở trang khác). */
  const showLine = (item) => paged.pager.onPage(Math.floor(f.values.items.indexOf(item) / paged.pager.size));
  /** Tên dòng để báo lỗi: "Sản phẩm · màu · size". */
  const lineName = (item) => {
    const v = data.variants.find((x) => x.detail_id === item.detailId);
    return v ? variantLabel(v) : `#${item.detailId}`;
  };

  return (
    <>
      <Dialog
        open
        onClose={() => !f.isSubmitting && onClose()}
        fullWidth
        maxWidth="lg"
      >
        <Box component="form" onSubmit={f.handleSubmit} sx={{ display: 'flex', flexDirection: 'column', minHeight: 0 }}>
          <DialogTitle>
            {isReceipt
              ? `Nhận hàng${document ? ` · ${docCode(document)}` : ''}${
                  sourceDocument ? ` · ${docCode(sourceDocument)} · ${sourceDocument.manufacturer_name}` : ''
                }`
              : document
                ? `Sửa ${docCode(document)}`
                : isReturn
                  ? 'Tạo phiếu trả'
                  : `Tạo ${typeLabel[type].toLowerCase()}`}
          </DialogTitle>
          <DialogClose onClick={onClose} disabled={f.isSubmitting || excelBusy} />

          <DialogContent>
            <Stack spacing={2.5} sx={{ pt: 1 }}>
              {type !== 'PURCHASE_ORDER' && (
                <FlashAlert severity="info">
                  {type === 'RECEIPT'
                    ? `Đã điền sẵn số còn thiếu, sửa lại theo số hàng thực nhận đợt này.${owner ? '' : ' Phiếu sẽ gửi chủ cửa hàng duyệt.'}`
                    : 'Tồn kho chỉ giảm khi xác nhận xuất trả.'}
                </FlashAlert>
              )}

              {type === 'PURCHASE_ORDER' ? (
                <Field
                  id="manufacturer"
                  label="Nhà sản xuất / nhà cung cấp"
                  name="manufacturer"
                  value={f.values.manufacturer}
                  onChange={f.handleChange}
                  error={
                    f.touched.manufacturer &&
                    Boolean(f.errors.manufacturer)
                  }
                  helperText={
                    f.touched.manufacturer &&
                    f.errors.manufacturer
                  }
                  slotProps={{
                    htmlInput: { maxLength: 200 }
                  }}
                />
              ) : (
                <SourcePicker
                  label={
                    // Ghi rõ loại phiếu nguồn, không ghi chung chung
                    type === 'RECEIPT'
                      ? sourceDocument?.receipt_type === 'SUPPLIER_RETURN'
                        ? 'Phiếu trả chờ hàng đổi'
                        : 'Đơn đặt hàng'
                      : 'Phiếu nhập hàng nguồn'
                  }
                  placeholder={
                    isReturn
                      ? 'Gõ mã phiếu hoặc ngày nhập để tìm'
                      : 'Gõ mã phiếu hoặc ngày để tìm'
                  }
                  options={sources}
                  value={f.values.sourceId}
                  // Nhận hàng từ một đơn cụ thể: nhà cung cấp và phiếu nguồn đã cố định, chỉ hiện để xem
                  disabled={Boolean(document || source)}
                  onChange={(id) => {
                    setImportMessage('');
                    f.setFieldValue('sourceId', id);
                    f.setFieldValue(
                      'items',
                      isReturn ? returnLines(id) : available(id)
                    );
                  }}
                  error={
                    f.touched.sourceId &&
                    Boolean(f.errors.sourceId)
                  }
                  helperText={
                    f.touched.sourceId &&
                    f.errors.sourceId
                  }
                />
              )}

              {isReturn && sourceDocument && (
                <Box
                  sx={{
                    border: '1px solid',
                    borderColor: 'divider',
                    borderRadius: 1,
                    p: 2,
                    display: 'grid',
                    gridTemplateColumns: { xs: '1fr', sm: '1fr 1fr' },
                    gap: 1
                  }}
                >
                  <Typography>
                    Nhà cung cấp: <b>{sourceDocument.manufacturer_name}</b>
                  </Typography>
                  <Typography>
                    Mã phiếu nhập: <b>{docCode(sourceDocument)}</b>
                  </Typography>
                  <Typography>
                    Ngày nhập: <b>{when(sourceDocument.confirmed_at || sourceDocument.receipt_date)}</b>
                  </Typography>
                  <Typography>
                    Kho xuất trả: <b>Kho cửa hàng</b>
                  </Typography>
                </Box>
              )}

              <Field
                id="note"
                label={
                  type === 'SUPPLIER_RETURN'
                    ? 'Lý do trả hàng'
                    : mismatch
                      ? (
                          <Box component="span" sx={{ color: f.values.note.trim() ? 'inherit' : 'error.main' }}>
                            {`Lý do nhận ${shortBy && overBy ? 'thiếu/thừa' : shortBy ? 'thiếu' : 'thừa'} (${mismatch} sản phẩm)`}
                          </Box>
                        )
                      : 'Ghi chú'
                }
                name="note"
                value={f.values.note}
                onChange={f.handleChange}
                multiline
                minRows={2}
                // Thiếu/thừa mà chưa ghi lý do: ô bôi đỏ ngay
                error={
                  Boolean(mismatch && type === 'RECEIPT' && !f.values.note.trim()) ||
                  (noteMissing && !f.values.note.trim()) ||
                  (f.touched.note && Boolean(f.errors.note))
                }
                helperText={
                  noteMissing && !f.values.note.trim()
                    ? 'Nhập lý do trả hàng ở đây rồi bấm gửi lại.'
                    : f.touched.note && f.errors.note
                }
                slotProps={{
                  htmlInput: { maxLength: 255 }
                }}
              />

              {/* Phiếu nhập không dùng Excel: chỉ sửa số lượng nhận thực tế ngay trên bảng */}
              {type === 'PURCHASE_ORDER' && (
                <Box
                  sx={{
                    border: '1px solid',
                    borderColor: 'divider',
                    borderRadius: 1,
                    p: 2
                  }}
                >
                  <Stack
                    direction={{
                      xs: 'column',
                      sm: 'row'
                    }}
                    spacing={1}
                    sx={{ mb: 1 }}
                  >
                    <Button
                      variant="outlined"
                      disabled={
                        !canImport ||
                        f.isSubmitting ||
                        excelBusy
                      }
                      onClick={() => {
                        setError('');
                        setExcelOpen(true);
                      }}
                    >
                      Nhập từ Excel
                    </Button>

                    <Button
                      disabled={
                        !canImport ||
                        f.isSubmitting ||
                        excelBusy
                      }
                      onClick={async () => {
                        setExcelBusy(true);
                        setError('');

                        try {
                          await downloadImportTemplate({
                            type,
                            variants: data.variants,
                            sourceItems:
                              sourceDocument?.items || []
                          });
                        } catch (e) {
                          setError(
                            e.message ||
                            'Không tạo được file mẫu Excel.'
                          );
                        } finally {
                          setExcelBusy(false);
                        }
                      }}
                    >
                      {excelBusy
                        ? 'Đang tạo mẫu…'
                        : 'Tải mẫu Excel'}
                    </Button>
                  </Stack>

                  <Typography
                    variant="body2"
                    color="text.secondary"
                  >
                    {type === 'RECEIPT' && !canImport
                      ? 'Chọn phiếu đặt đã xác nhận trước khi tải Excel.'
                      : 'Bạn có thể nhập thủ công, đọc file Excel (.xlsx), rồi sửa tiếp ngay trên phiếu. File chỉ điền dữ liệu, chưa lưu phiếu hoặc tăng tồn.'}
                  </Typography>
                </Box>
              )}

              {importMessage && (
                <Alert
                  severity="success"
                  onClose={() => setImportMessage('')}
                >
                  {importMessage}
                </Alert>
              )}

              {type === 'PURCHASE_ORDER' && (
                <Stack
                  direction="row"
                  spacing={1}
                  sx={{ alignItems: 'end' }}
                >
                  <Box sx={{ flex: 1 }}>
                    <Choice
                      label="Thêm màu / size"
                      value={variant}
                      onChange={(e) =>
                        setVariant(e.target.value)
                      }
                    >
                      <MenuItem value="">
                        Chọn biến thể sản phẩm
                      </MenuItem>

                      {data.variants
                        .filter(
                          (v) =>
                            !f.values.items.some(
                              (i) =>
                                i.detailId === v.detail_id
                            )
                        )
                        .map((v) => (
                          <MenuItem
                            key={v.detail_id}
                            value={v.detail_id}
                          >
                            {variantLabel(v)}
                          </MenuItem>
                        ))}
                    </Choice>
                  </Box>

                  <Button
                    variant="outlined"
                    disabled={
                      !variant ||
                      f.values.items.length >= 200
                    }
                    onClick={() => {
                      f.setFieldValue(
                        'items',
                        [
                          ...f.values.items,
                          {
                            detailId: Number(variant),
                            quantity: 1,
                            unitPrice: 0
                          }
                        ]
                      );
                      setVariant('');
                    }}
                  >
                    Thêm dòng
                  </Button>
                </Stack>
              )}

              <Box sx={{ overflowX: 'auto' }}>
                <Table size="small">
                  <TableHead>
                    {isReturn ? (
                      <TableRow>
                        <TableCell align="center" sx={{ width: 56 }}>
                          STT
                        </TableCell>
                        <TableCell>Sản phẩm</TableCell>
                        <TableCell>Màu / size</TableCell>
                        <TableCell align="right" sx={NUM_COL}>Đã nhập</TableCell>
                        <TableCell align="right" sx={NUM_COL}>Đã trả</TableCell>
                        <TableCell align="right" sx={NUM_COL}>Còn được trả</TableCell>
                        <TableCell align="right" sx={NUM_COL}>Số lượng trả</TableCell>
                        <TableCell align="right" sx={NUM_COL}>Đơn giá trả</TableCell>
                        <TableCell align="right" sx={NUM_COL}>Thành tiền</TableCell>
                      </TableRow>
                    ) : (
                    <TableRow>
                      <TableCell align="center" sx={{ width: 56 }}>
                        STT
                      </TableCell>
                      <TableCell>
                        Sản phẩm · màu · size
                      </TableCell>

                      {type === 'RECEIPT' && (
                        <TableCell align="right" sx={NUM_COL}>
                          Số lượng đặt
                        </TableCell>
                      )}

                      <TableCell align="right" sx={NUM_COL}>
                        {type === 'RECEIPT' ? 'Số lượng thực nhận' : 'Số lượng'}
                      </TableCell>

                      <TableCell align="right" sx={NUM_COL}>
                        Đơn giá nhập
                      </TableCell>

                      <TableCell align="right" sx={NUM_COL}>
                        Thành tiền
                      </TableCell>

                      {type === 'PURCHASE_ORDER' && (
                        <TableCell />
                      )}
                    </TableRow>
                    )}
                  </TableHead>

                  <TableBody>
                    {paged.visible.map((item, offset) => {
                      const idx = paged.start + offset;
                      const v = data.variants.find(
                        (x) => x.detail_id === item.detailId
                      );

                      const sourceLine = documents
                        .find(
                          (d) =>
                            d.receipt_id ===
                            Number(f.values.sourceId)
                        )
                        ?.items.find(
                          (i) =>
                            i.receipt_item_id === item.sourceItemId
                        );

                      return (
                        <TableRow key={item.detailId}>
                          <TableCell align="center" sx={{ color: 'text.secondary' }}>
                            {idx + 1}
                          </TableCell>
                          {isReturn ? (
                            <>
                              <TableCell>
                                {sourceLine?.product_name || v?.product_name || 'Sản phẩm không còn trong danh sách'}
                              </TableCell>
                              <TableCell>
                                {sourceLine?.color || v?.color} / {sourceLine?.size || v?.size}
                              </TableCell>
                              <TableCell align="right">{number(sourceLine?.quantity)}</TableCell>
                              <TableCell align="right">{number(sourceLine?.handled_quantity)}</TableCell>
                              <TableCell align="right">{number(sourceLine ? open(sourceLine) : 0)}</TableCell>
                            </>
                          ) : (
                          <TableCell>
                            {v
                              ? variantLabel(v)
                              : 'Sản phẩm không còn trong danh sách'}
                          </TableCell>
                          )}

                          {type === 'RECEIPT' && (
                            <TableCell align="right">
                              {number(
                                sourceLine
                                  ? open(sourceLine)
                                  : item.remaining
                              )}
                            </TableCell>
                          )}

                          <TableCell align="right">
                            <TextField
                              size="small"
                              type="number"
                              value={item.quantity}
                              sx={{ width: 110 }}
                              onChange={(e) => {
                                // Phiếu trả: gõ quá số còn được trả thì tự giảm về đúng số đó
                                const limit = type === 'SUPPLIER_RETURN' && sourceLine ? open(sourceLine) : null;
                                const value =
                                  limit != null && e.target.value !== '' && Number(e.target.value) > limit
                                    ? String(limit)
                                    : e.target.value;
                                f.setFieldValue(`items.${idx}.quantity`, value);
                              }}
                              slotProps={{
                                htmlInput: {
                                  min:
                                    type === 'PURCHASE_ORDER'
                                      ? 1
                                      : 0,
                                  step: 1,
                                  max: type === 'SUPPLIER_RETURN' && sourceLine ? open(sourceLine) : 1000000,
                                  'aria-label':
                                    `Số lượng ${
                                      v
                                        ? variantLabel(v)
                                        : item.detailId
                                    }`
                                }
                              }}
                            />
                            {sourceLine &&
                              Number(item.quantity) > open(sourceLine) && (
                                <Typography
                                  variant="caption"
                                  color={type === 'RECEIPT' && !exchangeLine(sourceLine) ? 'warning.main' : 'error'}
                                  component="div"
                                  sx={{ maxWidth: 260 }}
                                >
                                  {type === 'RECEIPT' && exchangeLine(sourceLine)
                                    ? `Vượt số hàng đổi còn chờ nhận (${number(open(sourceLine))}).`
                                    : type === 'RECEIPT'
                                    ? `Thừa ${number(Number(item.quantity) - open(sourceLine))} sản phẩm.`
                                    : `Vượt số lượng còn được trả (${number(open(sourceLine))}).`}
                                </Typography>
                              )}
                            {/* Nhận thiếu so với đơn đặt: báo số thiếu giống dòng "Quá" */}
                            {sourceLine &&
                              type === 'RECEIPT' &&
                              !exchangeLine(sourceLine) &&
                              item.quantity !== '' &&
                              Number(item.quantity) < open(sourceLine) && (
                                <Typography variant="caption" color="warning.main" component="div" sx={{ maxWidth: 260 }}>
                                  {`Thiếu ${number(open(sourceLine) - Number(item.quantity))} sản phẩm.`}
                                </Typography>
                              )}
                          </TableCell>

                          <TableCell align="right">
                            {type === 'PURCHASE_ORDER' ? (
                              <MoneyInput
                                fullWidth={false}
                                sx={{ width: 150 }}
                                value={item.unitPrice}
                                onChange={(v) => f.setFieldValue(`items.${idx}.unitPrice`, v)}
                                slotProps={{
                                  htmlInput: {
                                    inputMode: 'numeric',
                                    maxLength: 15,
                                    'aria-label': isReturn ? 'Đơn giá trả' : 'Đơn giá nhập'
                                  }
                                }}
                              />
                            ) : (
                              money(Number(item.unitPrice))
                            )}
                          </TableCell>

                          <TableCell align="right">
                            {money(
                              Number(item.quantity) *
                              Number(item.unitPrice)
                            )}
                          </TableCell>

                          {type === 'PURCHASE_ORDER' && (
                            <TableCell>
                              <IconButton
                                aria-label="Xóa dòng"
                                onClick={() =>
                                  f.setFieldValue(
                                    'items',
                                    f.values.items.filter(
                                      (_, i) => i !== idx
                                    )
                                  )
                                }
                              >
                                <CloseOutlined />
                              </IconButton>
                            </TableCell>
                          )}
                        </TableRow>
                      );
                    })}

                    {!f.values.items.length && (
                      <TableRow>
                        <TableCell
                          colSpan={9}
                          sx={{ py: 3 }}
                        >
                          {isReturn
                            ? 'Chọn phiếu nhập để xem các sản phẩm có thể trả'
                            : 'Chọn phiếu nguồn hoặc thêm màu/size để lập phiếu. Sản phẩm cần có biến thể trong danh mục trước.'}
                        </TableCell>
                      </TableRow>
                    )}
                  </TableBody>
                </Table>
              </Box>
              <LinePager pager={paged.pager} />

              <Stack
                direction="row"
                sx={{ justifyContent: 'space-between' }}
              >
                <Typography variant="h5">
                  Tổng số lượng: {number(total)}
                </Typography>

                <Typography variant="h5">
                  Tổng tiền:{' '}
                  {money(
                    f.values.items.reduce(
                      (n, i) =>
                        n +
                        Number(i.quantity) *
                        Number(i.unitPrice),
                      0
                    )
                  )}
                </Typography>
              </Stack>

            </Stack>
          </DialogContent>

          {/* Báo lỗi ngay trên các nút (luôn nhìn thấy), không để dưới cuối danh sách dài */}
          {error && (
            <Alert severity="error" sx={{ mx: 3, mt: 1 }}>
              {error}
            </Alert>
          )}
          <DialogActions>
            {isReceipt && !owner ? (
              <>
                {/* Người nhà nhận hàng: không lưu nháp, chỉ gửi chủ cửa hàng xác nhận */}
                <Button
                  type="submit"
                  variant="contained"
                  disabled={f.isSubmitting || excelBusy}
                  onClick={() => (returnIntent.current = 'submit')}
                >
                  {f.isSubmitting ? 'Đang gửi…' : 'Gửi chủ cửa hàng'}
                </Button>
              </>
            ) : isReturn ? (
              <>
                {/* Phiếu trả: cả chủ cửa hàng và người nhà đều lưu nháp được (nháp chỉ bên lập thấy) */}
                <Button
                  type="submit"
                  variant="outlined"
                  disabled={f.isSubmitting || excelBusy}
                  onClick={() => (returnIntent.current = 'draft')}
                >
                  Lưu phiếu nháp
                </Button>
                {owner ? (
                  <Button
                    type="submit"
                    variant="contained"
                    disabled={f.isSubmitting || excelBusy}
                    // Xác nhận là xuất trả luôn (tồn giảm), không còn bước "Chờ xuất trả"
                    onClick={() => (returnIntent.current = 'confirm')}
                  >
                    {f.isSubmitting ? 'Đang lưu…' : 'Xác nhận và xuất trả'}
                  </Button>
                ) : (
                  <Button
                    type="submit"
                    variant="contained"
                    disabled={f.isSubmitting || excelBusy}
                    onClick={() => (returnIntent.current = 'submit')}
                  >
                    {f.isSubmitting ? 'Đang gửi…' : 'Gửi chủ cửa hàng duyệt'}
                  </Button>
                )}
              </>
            ) : (
              <Button
                type="submit"
                variant="contained"
                disabled={f.isSubmitting || excelBusy}
              >
                {f.isSubmitting
                  ? 'Đang lưu…'
                  : isReturn
                    ? 'Gửi chủ cửa hàng duyệt'
                    : !isReceipt
                      ? 'Lưu phiếu nháp'
                      : owner
                        ? 'Xác nhận phiếu nhập'
                        : 'Gửi chủ cửa hàng xác nhận'}
              </Button>
            )}
          </DialogActions>
        </Box>
      </Dialog>

      {excelOpen && canImport && (
        <ExcelImportDialog
          type={type}
          variants={data.variants}
          sourceItems={sourceDocument?.items || []}
          currentItems={f.values.items}
          onClose={() => setExcelOpen(false)}
          onApply={(report) => {
            f.setFieldValue('items', report.items);

            setImportMessage(
              `Đã điền ${report.imports.length} biến thể từ Excel. Hãy kiểm tra rồi lưu phiếu nháp.`
            );

            setExcelOpen(false);
          }}
        />
      )}
    </>
  );
}
// Two-step source picker: supplier first (short list with how many open receipts each has),
// then only that supplier's receipts, searchable by code or date. Newest first.
const plain = plainText;
/** Ngày của phiếu nguồn: ngày xác nhận, không có thì ngày lập. */
const sourceDate = (d) => d.confirmed_at || d.receipt_date;
/** Ngày dạng ngắn kiểu Việt Nam, vd 19/12/2026. */
const shortDate = (v) => (v ? new Date(v).toLocaleDateString('vi-VN') : '');
/** Tên nhà cung cấp của phiếu; trống thì "Chưa ghi nhà cung cấp". */
const supplierName = (d) => d.manufacturer_name || 'Chưa ghi nhà cung cấp';
const matches = textMatches;

/**
 * Ô CHỌN PHIẾU NGUỒN 2 bước: chọn nhà cung cấp → chọn phiếu của nhà cung cấp đó (chỉ có 1 phiếu thì chọn luôn).
 */
function SourcePicker({ label, placeholder, options, value, onChange, disabled, error, helperText }) {
  const sorted = [...options].sort((a, b) => b.receipt_id - a.receipt_id);
  const selected = sorted.find((d) => d.receipt_id === Number(value)) || null;

  const suppliers = Object.values(
    sorted.reduce((acc, d) => {
      const name = supplierName(d);
      const key = plain(name);
      acc[key] = acc[key] || { key, name, count: 0, latest: sourceDate(d) };
      acc[key].count += 1;
      return acc;
    }, {})
  ).sort((a, b) => a.name.localeCompare(b.name, 'vi'));

  const [supplierKey, setSupplierKey] = useState(selected ? plain(supplierName(selected)) : '');
  const supplier = suppliers.find((s) => s.key === supplierKey) || null;
  const receipts = supplier ? sorted.filter((d) => plain(supplierName(d)) === supplier.key) : [];

  // Đã cố định (nhận hàng từ một đơn, hoặc sửa phiếu): mỗi ô chỉ hiện đúng thông tin của nó, không xổ danh sách.
  if (disabled && selected)
    return (
      <Stack direction={{ xs: 'column', sm: 'row' }} spacing={2}>
        <Box sx={{ flex: 1, minWidth: 0 }}>
          <Field label="1. Nhà cung cấp">
            <Typography aria-label="Nhà cung cấp">{supplierName(selected)}</Typography>
          </Field>
        </Box>
        <Box sx={{ flex: 1, minWidth: 0 }}>
          <Field label={`2. ${label}`}>
            <Typography aria-label={label}>
              {`${docCode(selected)} · ${shortDate(sourceDate(selected))}`}
            </Typography>
          </Field>
        </Box>
      </Stack>
    );

  /** Chọn nhà cung cấp; nhà cung cấp chỉ có một phiếu thì chọn luôn phiếu đó. */
  const chooseSupplier = (s) => {
    setSupplierKey(s ? s.key : '');
    if (!s) return onChange('');
    // Only one open receipt from this supplier: pick it straight away.
    const own = sorted.filter((d) => plain(supplierName(d)) === s.key);
    if (own.length === 1) onChange(own[0].receipt_id);
    else if (selected && plain(supplierName(selected)) !== s.key) onChange('');
  };

  return (
    <Stack direction={{ xs: 'column', sm: 'row' }} spacing={2}>
      <Box sx={{ flex: 1, minWidth: 0 }}>
        <Field label="1. Nhà cung cấp">
          <Autocomplete
            size="small"
            options={suppliers}
            value={supplier}
            disabled={disabled}
            onChange={(_, s) => chooseSupplier(s)}
            getOptionLabel={(s) => s.name}
            isOptionEqualToValue={(o, v) => o.key === v.key}
            filterOptions={(list, { inputValue }) => list.filter((s) => matches(s.name, inputValue))}
            noOptionsText="Không có nhà cung cấp nào còn phiếu có thể chọn"
            slotProps={{ listbox: { style: { maxHeight: 320 } } }}
            renderOption={(props, s) => {
              const { key, ...rest } = props;
              return (
                <li key={key} {...rest}>
                  <Stack direction="row" spacing={1} sx={{ width: '100%', alignItems: 'baseline' }}>
                    <Typography variant="body2" sx={{ flex: 1 }} noWrap>
                      {s.name}
                    </Typography>
                    <Typography variant="caption" color="text.secondary">
                      {s.count} phiếu
                    </Typography>
                  </Stack>
                </li>
              );
            }}
            renderInput={(params) => (
              <TextField
                {...params}
                placeholder="Gõ tên nhà cung cấp"
                error={error && !supplier}
                slotProps={{ ...params.slotProps, htmlInput: { ...params.slotProps?.htmlInput, 'aria-label': 'Nhà cung cấp' } }}
              />
            )}
          />
        </Field>
      </Box>
      <Box sx={{ flex: 1, minWidth: 0 }}>
        <Field label={`2. ${label}`}>
          <Autocomplete
            size="small"
            options={receipts}
            value={selected}
            disabled={disabled || !supplier}
            onChange={(_, d) => onChange(d ? d.receipt_id : '')}
            getOptionLabel={(d) => `${docCode(d)} · ${shortDate(sourceDate(d))}`}
            isOptionEqualToValue={(o, v) => o.receipt_id === v.receipt_id}
            filterOptions={(list, { inputValue }) =>
              list.filter((d) => matches(`${docCode(d)} ${d.receipt_id} ${shortDate(sourceDate(d))}`, inputValue))
            }
            noOptionsText="Không tìm thấy phiếu phù hợp"
            slotProps={{ listbox: { style: { maxHeight: 320 } } }}
            renderOption={(props, d) => {
              const { key, ...rest } = props;
              const qty = (d.items || []).reduce((n, i) => n + Number(i.quantity || 0), 0);
              return (
                <li key={key} {...rest}>
                  <Stack direction="row" spacing={1} sx={{ width: '100%', alignItems: 'baseline' }}>
                    <Typography variant="body2" sx={{ fontWeight: 600, minWidth: 72 }}>
                      {docCode(d)}
                    </Typography>
                    <Typography variant="body2" sx={{ flex: 1 }}>
                      {shortDate(sourceDate(d))}
                    </Typography>
                    <Typography variant="caption" color="text.secondary">
                      {(d.items || []).length} dòng · {qty} sp
                    </Typography>
                  </Stack>
                </li>
              );
            }}
            renderInput={(params) => (
              <TextField
                {...params}
                placeholder={supplier ? placeholder : 'Chọn nhà cung cấp trước'}
                error={error && Boolean(supplier)}
                helperText={helperText}
                slotProps={{ ...params.slotProps, htmlInput: { ...params.slotProps?.htmlInput, 'aria-label': label } }}
              />
            )}
          />
        </Field>
      </Box>
    </Stack>
  );
}
