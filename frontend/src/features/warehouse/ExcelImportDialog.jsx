/**
 * Hộp thoại NHẬP PHIẾU TỪ EXCEL: chọn file → chọn sheet, dòng tiêu đề, gán cột → xem từng dòng (sửa / bỏ dòng lỗi)
 * → điền vào phiếu đang lập. Phiếu đặt hàng còn tạo được hàng mới (kèm danh mục) ngay từ file.
 */
import { useEffect, useMemo, useRef, useState } from 'react';
import {
  Alert,
  Box,
  Button,
  Checkbox,
  Dialog,
  DialogActions,
  DialogContent,
  DialogTitle,
  FormControlLabel,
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
import { Pager } from 'features/account/components/Blocks';

import { Choice, DialogClose, useAutoHide, ERROR_MS } from './components';
import { number, variantLabel } from './model';

import {
  checkImport,
  IMPORT_FIELDS,
  inferMapping,
  mappedValue,
  matchText,
  ORDER_ONLY_FIELDS
} from './excelImport';

import {
  importRows,
  loadImportWorkbook,
  sheetDefaults
} from './excelWorkbook';

/**
 * @param type           loại phiếu đang lập
 * @param variants       các màu/size chọn được
 * @param sourceItems    dòng của phiếu nguồn (phiếu nhập / trả)
 * @param currentItems   dòng đang có trên phiếu
 * @param onApply        điền các dòng hợp lệ vào phiếu
 * @param onClose        đóng hộp thoại
 * @param onQuickCreate  mở hộp thoại tạo nhanh hàng mới
 * @param leafCategories danh mục con đang hoạt động
 * @param allCategories  mọi danh mục
 * @param onCreateNew    tạo hàng mới trong catalog (chỉ chủ cửa hàng)
 */
export default function ExcelImportDialog({
  type,
  variants,
  sourceItems,
  currentItems,
  onApply,
  onClose,
  onQuickCreate,
  // Phiếu đặt hàng: danh mục con đang hoạt động + hàm tạo hàng mới trong catalog (chỉ chủ cửa hàng)
  leafCategories = [],
  allCategories = [],
  onCreateNew
}) {
  const [creating, setCreating] = useState(false);
  // Tự chạy sau khi chọn file: tạo hàng mới (kèm danh mục) rồi điền vào phiếu; dừng lại khi có dòng cần người sửa
  const [auto, setAuto] = useState(false);
  const autoCreated = useRef(false);
  const [sheets, setSheets] = useState([]);
  const [sheetIndex, setSheetIndex] = useState(0);
  const [header, setHeader] = useState(0);
  const [mapping, setMapping] = useState(inferMapping([]));
  const [rows, setRows] = useState([]);
  const [mergeDuplicates, setMergeDuplicates] = useState(false);
  const [existingMode, setExistingMode] = useState('');
  const [priceMode, setPriceMode] = useState('');
  const [error, setError] = useState('');

  useAutoHide(error, () => setError(''), ERROR_MS); // báo lỗi tự ẩn sau 6 giây
  const [fileName, setFileName] = useState('');
  const [loading, setLoading] = useState(false);
  const [page, setPage] = useState(0);
  const [onlyErrors, setOnlyErrors] = useState(false);

  const sheet = sheets[sheetIndex];

  const report = useMemo(
    () =>
      checkImport(rows, mapping, {
        type,
        variants,
        sourceItems,
        currentItems,
        mergeDuplicates,
        existingMode,
        priceMode,
        leafCategories,
        allCategories
      }),
    [
      leafCategories,
      allCategories,
      existingMode,
      priceMode,
      rows,
      mapping,
      type,
      variants,
      sourceItems,
      currentItems,
      mergeDuplicates
    ]
  );

  const listed = report.rows.filter(
    (r) => !onlyErrors || r.errors.length
  );

  const currentPage = Math.min(
    page,
    Math.max(0, Math.ceil(listed.length / 20) - 1)
  );

  const selectable =
    type === 'RECEIPT'
      ? variants.filter((v) =>
          sourceItems.some(
            (s) => s.detail_id === v.detail_id
          )
        )
      : variants;

  /** Người dùng sửa một dòng: tắt chế độ tự chạy rồi sửa. */
  const updateRow = (rowNumber, patch) => {
    setAuto(false);
    editRows(rowNumber, patch);
  };
  /** Sửa một phần của dòng có số dòng {@code rowNumber}. */
  const editRows = (rowNumber, patch) =>
    setRows((old) =>
      old.map((r) =>
        r.rowNumber === rowNumber
          ? { ...r, ...patch }
          : r
      )
    );

  // Chọn danh mục cho hàng mới app chưa đoán được: áp cho mọi dòng cùng tên sản phẩm, rồi app chạy tiếp
  const chooseCategory = (row, categoryId) => {
    const name = matchText(mappedValue(row, mapping, 'productName'));
    setRows((old) => old.map((r) => (matchText(mappedValue(r, mapping, 'productName')) === name ? { ...r, categoryId } : r)));
    autoCreated.current = false;
    setAuto(Boolean(categoryId));
  };

  /** Chọn sheet: đặt lại trang, lỗi, dòng tiêu đề, cột và các dòng theo sheet mới. */
  const chooseSheet = (index, all = sheets) => {
    setAuto(false);
    setSheetIndex(index);
    setPage(0);
    setError('');
    setMergeDuplicates(false);

    try {
      const defaults = sheetDefaults(all[index]);
      setHeader(defaults.header);
      setMapping(defaults.mapping);
      setRows(defaults.rows);
    } catch (e) {
      setRows([]);
      setError(e.message);
    }
  };

  /** Đổi dòng tiêu đề: đoán lại cột và lấy lại các dòng dữ liệu. */
  const changeHeader = (index) => {
    setAuto(false);
    setHeader(index);
    setPage(0);
    setMapping(inferMapping(sheet.rows[index] || []));

    try {
      setRows(importRows(sheet, index));
      setError('');
    } catch (e) {
      setRows([]);
      setError(e.message);
    }
  };

  const fields = IMPORT_FIELDS.filter(
    ([key]) =>
      type === 'PURCHASE_ORDER' ||
      !ORDER_ONLY_FIELDS.includes(key)
  );

  // Tạo trong catalog các hàng mới (chưa có trong THORS) của file; xong thì các dòng tự khớp lại.
  const createNew = async () => {
    if (creating || !onCreateNew) return;
    setCreating(true);
    setError('');
    try {
      await onCreateNew(report.newItems);
    } catch (e) {
      setAuto(false);
      setError(e.message || 'Chưa tạo được hàng mới. Vui lòng thử lại.');
    } finally {
      setCreating(false);
    }
  };

  useEffect(() => {
    if (!auto || loading || creating || !sheet || sheet.error) return;
    if (report.valid) {
      setAuto(false);
      onApply(report);
      return;
    }
    const blocking = report.rows.some((r) => !r.skipped && r.errors.length && !r.newItem);
    if (!blocking && report.newItems.length && onCreateNew && !autoCreated.current) {
      autoCreated.current = true;
      createNew();
      return;
    }
    setAuto(false); // còn dòng cần sửa: người dùng xem bảng rồi bấm áp dụng
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [auto, loading, creating, sheet, report]);

  return (
    <Dialog
      open
      fullWidth
      maxWidth="xl"
      aria-label="Nhập dữ liệu từ Excel"
      onClose={() => !loading && onClose()}
    >
      <DialogTitle>Nhập dữ liệu từ Excel</DialogTitle>
      <DialogClose onClick={onClose} disabled={loading} />

      <DialogContent>
        <Stack spacing={2} sx={{ pt: 1 }}>
          <FlashAlert severity="info">
            {type === 'PURCHASE_ORDER'
              ? 'Đọc sản phẩm, màu/size, số lượng đặt và đơn giá từ file.'
              : 'Đối chiếu hàng thực nhận với phiếu đặt đã chọn. Đơn giá lấy từ phiếu đặt.'}
            {type === 'PURCHASE_ORDER'
              ? ' Chọn file là app tự điền vào phiếu: hàng mới được tự tạo và tự xếp vào đúng danh mục. App chỉ dừng lại khi có dòng cần bạn sửa.'
              : ' Kiểm tra bảng xem trước rồi bấm áp dụng.'}
          </FlashAlert>

          <Stack
            direction={{ xs: 'column', sm: 'row' }}
            spacing={2}
            sx={{ alignItems: { sm: 'center' } }}
          >
            <Button
              component="label"
              variant="outlined"
              disabled={loading}
            >
              {loading
                ? 'Đang đọc file…'
                : 'Chọn file Excel (.xlsx)'}

              <input
                hidden
                type="file"
                accept=".xlsx"
                aria-label="Chọn file Excel"
                onChange={async (e) => {
                  const file = e.target.files?.[0];
                  e.target.value = '';

                  if (!file) return;

                  setLoading(true);
                  setError('');
                  setFileName('');
                  setSheets([]);
                  setRows([]);

                  try {
                    const result = await loadImportWorkbook(file);
                    setSheets(result);
                    setFileName(file.name);
                    chooseSheet(0, result);
                    autoCreated.current = false;
                    setAuto(true);
                  } catch (failure) {
                    setError(failure.message);
                  } finally {
                    setLoading(false);
                  }
                }}
              />
            </Button>

            <Typography sx={{ overflowWrap: 'anywhere' }}>
              {fileName ||
                'File .xlsx, tối đa 5 MB. Có thể chọn sheet và ghép cột theo file của bạn.'}
            </Typography>
          </Stack>

          {sheets.length > 0 && (
            <>
              <Stack
                direction={{ xs: 'column', sm: 'row' }}
                spacing={2}
              >
                <Choice
                  label="Sheet dữ liệu"
                  value={sheetIndex}
                  onChange={(e) =>
                    chooseSheet(Number(e.target.value))
                  }
                >
                  {sheets.map((s, i) => (
                    <MenuItem key={i} value={i}>
                      {s.name}
                    </MenuItem>
                  ))}
                </Choice>

                {!sheet.error && (
                  <Choice
                    label="Dòng tiêu đề"
                    value={header}
                    onChange={(e) =>
                      changeHeader(Number(e.target.value))
                    }
                  >
                    {sheet.rows.slice(0, 30).map((_, i) => (
                      <MenuItem key={i} value={i}>
                        Dòng {i + 1}
                      </MenuItem>
                    ))}
                  </Choice>
                )}
              </Stack>

              {sheet.error ? (
                <Alert severity="error">
                  {sheet.error}
                </Alert>
              ) : (
                <>
                  <Typography variant="subtitle1">
                    Ghép cột Excel với dữ liệu trên phiếu
                  </Typography>

                  <Box
                    sx={{
                      display: 'grid',
                      gridTemplateColumns: {
                        xs: '1fr',
                        sm: 'repeat(2,minmax(0,1fr))',
                        lg: 'repeat(4,minmax(0,1fr))'
                      },
                      gap: 2
                    }}
                  >
                    {fields.map(([key, label]) => (
                      <Choice
                        key={key}
                        label={`Cột ${label}`}
                        value={mapping[key]}
                        onChange={(e) => {
                          setAuto(false);
                          setMapping((old) => ({
                            ...old,
                            [key]: e.target.value
                          }));

                          try {
                            setRows(importRows(sheet, header));
                            setError('');
                          } catch (failure) {
                            setRows([]);
                            setError(failure.message);
                          }

                          setPage(0);
                        }}
                      >
                        <MenuItem value="">
                          Không dùng cột này
                        </MenuItem>

                        {(sheet.rows[header] || []).map(
                          (title, index) => (
                            <MenuItem
                              key={index}
                              value={String(index)}
                            >
                              {index + 1}. {title || '(trống)'}
                            </MenuItem>
                          )
                        )}
                      </Choice>
                    ))}
                  </Box>

                  <Typography
                    variant="caption"
                    color="text.secondary"
                  >
                    Hàng được nhận ra bằng Tên sản phẩm + Màu + Size.
                    Đổi sheet, dòng tiêu đề hoặc ghép cột sẽ đặt lại
                    các chỉnh sửa ở bảng xem trước.
                  </Typography>

                  {type === 'PURCHASE_ORDER' && report.newItems.length > 0 && (
                    <Alert
                      severity="warning"
                      action={
                        onCreateNew ? (
                          <Button color="inherit" size="small" variant="outlined" disabled={creating} onClick={createNew}>
                            {creating ? 'Đang tạo…' : `Tạo ${number(report.newItems.length)} hàng mới`}
                          </Button>
                        ) : undefined
                      }
                    >
                      {creating
                        ? `Đang tạo ${number(report.newItems.length)} màu/size mới trong catalog…`
                        : `${number(report.newItems.length)} màu/size chưa có trong THORS. `}
                      {creating
                        ? ''
                        : onCreateNew
                          ? 'Sửa các dòng báo lỗi (nếu có) rồi bấm “Tạo hàng mới”: app tạo hàng (tồn 0, chưa bán online) và điền vào phiếu.'
                          : 'Chỉ chủ cửa hàng tạo được hàng mới.'}
                    </Alert>
                  )}

                  {report.issues.map((message) => (
                    <Alert key={message} severity="warning">
                      {message}
                    </Alert>
                  ))}

                  {report.conflicts > 0 && (
                    <Stack direction={{ xs: 'column', sm: 'row' }} spacing={2}>
                      <Box sx={{ minWidth: 280 }}>
                        <Choice
                          label={`${report.conflicts} biến thể đã có trên phiếu`}
                          value={existingMode}
                          onChange={(e) => {
                            setExistingMode(e.target.value);
                            setPriceMode('');
                          }}
                        >
                          <MenuItem value="">Chọn cách xử lý</MenuItem>
                          <MenuItem value="replace">Thay bằng số lượng/đơn giá trong file</MenuItem>
                          <MenuItem value="add">Cộng thêm số lượng trong file</MenuItem>
                          <MenuItem value="keep">Giữ dòng đang có, bỏ dòng trong file</MenuItem>
                        </Choice>
                      </Box>
                      {type === 'PURCHASE_ORDER' && existingMode === 'add' && report.priceConflicts > 0 && (
                        <Box sx={{ minWidth: 280 }}>
                          <Choice
                            label={`${report.priceConflicts} dòng khác đơn giá`}
                            value={priceMode}
                            onChange={(e) => setPriceMode(e.target.value)}
                          >
                            <MenuItem value="">Chọn đơn giá áp dụng</MenuItem>
                            <MenuItem value="current">Giữ đơn giá đang có trên phiếu</MenuItem>
                            <MenuItem value="file">Dùng đơn giá trong file</MenuItem>
                          </Choice>
                        </Box>
                      )}
                    </Stack>
                  )}

                  <Stack
                    direction={{ xs: 'column', sm: 'row' }}
                    sx={{
                      gap: 1,
                      alignItems: { sm: 'center' }
                    }}
                  >
                    <FormControlLabel
                      control={
                        <Checkbox
                          checked={mergeDuplicates}
                          onChange={(e) =>
                            setMergeDuplicates(e.target.checked)
                          }
                        />
                      }
                      label="Gộp các dòng trùng biến thể bằng cách cộng số lượng"
                    />

                    <FormControlLabel
                      control={
                        <Checkbox
                          checked={onlyErrors}
                          onChange={(e) => {
                            setOnlyErrors(e.target.checked);
                            setPage(0);
                          }}
                        />
                      }
                      label="Chỉ hiện dòng lỗi"
                    />
                  </Stack>

                  <Typography variant="subtitle1">
                    {number(rows.length)} dòng
                    {' '}· {number(report.errorCount)} dòng lỗi
                    {' '}· {number(report.imports.length)} biến thể hợp lệ
                    {' '}· Tổng số lượng {number(report.total)}
                  </Typography>

                  <Box
                    sx={{
                      overflowX: 'auto',
                      maxHeight: 440
                    }}
                  >
                    <Table size="small" stickyHeader>
                      <TableHead>
                        <TableRow>
                          <TableCell align="center" sx={{ width: 56 }}>
                            STT
                          </TableCell>
                          <TableCell>Dòng Excel</TableCell>
                          <TableCell>Dữ liệu gốc</TableCell>
                          <TableCell sx={{ minWidth: 240 }}>
                            Biến thể tương ứng
                          </TableCell>
                          <TableCell sx={{ minWidth: 130 }}>
                            Số lượng
                          </TableCell>
                          <TableCell sx={{ minWidth: 140 }}>
                            Đơn giá VNĐ
                          </TableCell>
                          <TableCell sx={{ minWidth: 230 }}>
                            Kiểm tra
                          </TableCell>
                          <TableCell>Bỏ qua</TableCell>
                        </TableRow>
                      </TableHead>

                      <TableBody>
                        {listed
                          .slice(
                            currentPage * 20,
                            currentPage * 20 + 20
                          )
                          .map((row, rowIndex) => (
                            <TableRow
                              key={row.rowNumber}
                              sx={{
                                opacity: row.skipped ? 0.5 : 1
                              }}
                            >
                              <TableCell align="center" sx={{ color: 'text.secondary' }}>
                                {currentPage * 20 + rowIndex + 1}
                              </TableCell>
                              <TableCell>
                                {row.rowNumber}
                              </TableCell>

                              <TableCell
                                sx={{
                                  maxWidth: 240,
                                  overflowWrap: 'anywhere'
                                }}
                              >
                                {[
                                  'detailId',
                                  'productId',
                                  'productName',
                                  'color',
                                  'size'
                                ]
                                  .map((key) =>
                                    mappedValue(row, mapping, key)
                                  )
                                  .filter(Boolean)
                                  .join(' · ') ||
                                  '(Không có định danh)'}
                              </TableCell>

                              <TableCell>
                                <Choice
                                  label={`Biến thể dòng ${row.rowNumber}`}
                                  value={row.variant?.detail_id || ''}
                                  disabled={row.skipped}
                                  onChange={(e) =>
                                    updateRow(row.rowNumber, {
                                      detailId: e.target.value
                                    })
                                  }
                                >
                                  <MenuItem value="">
                                    Chọn biến thể
                                  </MenuItem>

                                  {selectable.map((v) => (
                                    <MenuItem
                                      key={v.detail_id}
                                      value={v.detail_id}
                                    >
                                      {variantLabel(v)}
                                    </MenuItem>
                                  ))}
                                </Choice>
                                {onQuickCreate && !row.skipped && !row.variant && (
                                  <Button
                                    size="small"
                                    sx={{ mt: 0.5 }}
                                    onClick={() =>
                                      onQuickCreate(
                                        {
                                          productName: String(mappedValue(row, mapping, 'productName') || '').trim(),
                                          color: String(mappedValue(row, mapping, 'color') || '').trim(),
                                          size: String(mappedValue(row, mapping, 'size') || '').trim()
                                        },
                                        (detailId) => updateRow(row.rowNumber, { detailId })
                                      )
                                    }
                                  >
                                    Hàng mới? Tạo nhanh
                                  </Button>
                                )}
                              </TableCell>

                              <TableCell>
                                <TextField
                                  size="small"
                                  disabled={row.skipped}
                                  value={
                                    row.skipped
                                      ? ''
                                      : rows.find(
                                          (r) =>
                                            r.rowNumber === row.rowNumber
                                        )?.quantity ??
                                        mappedValue(
                                          row,
                                          mapping,
                                          'quantity'
                                        )
                                  }
                                  onChange={(e) =>
                                    updateRow(row.rowNumber, {
                                      quantity: e.target.value
                                    })
                                  }
                                  slotProps={{
                                    htmlInput: {
                                      'aria-label':
                                        `Số lượng dòng ${row.rowNumber}`
                                    }
                                  }}
                                />
                              </TableCell>

                              <TableCell>
                                {type === 'PURCHASE_ORDER' ? (
                                  <TextField
                                    size="small"
                                    disabled={row.skipped}
                                    value={
                                      rows.find(
                                        (r) =>
                                          r.rowNumber === row.rowNumber
                                      )?.unitPrice ??
                                      mappedValue(
                                        row,
                                        mapping,
                                        'unitPrice'
                                      )
                                    }
                                    onChange={(e) =>
                                      updateRow(row.rowNumber, {
                                        unitPrice: e.target.value
                                      })
                                    }
                                    slotProps={{
                                      htmlInput: {
                                        'aria-label':
                                          `Đơn giá dòng ${row.rowNumber}`
                                      }
                                    }}
                                  />
                                ) : (
                                  number(row.unitPrice || 0)
                                )}
                              </TableCell>

                              <TableCell>
                                {!row.skipped && row.needsCategory && (
                                  <Box sx={{ mb: 0.5, minWidth: 220 }}>
                                    <Choice
                                      label="Danh mục cho hàng mới"
                                      value={row.categoryId || ''}
                                      onChange={(e) => chooseCategory(row, e.target.value)}
                                    >
                                      <MenuItem value="">Chọn danh mục</MenuItem>
                                      {leafCategories.map((c) => (
                                        <MenuItem key={c.categoryId} value={c.categoryId}>
                                          {c.categoryName.replace(/ > /g, ' › ')}
                                        </MenuItem>
                                      ))}
                                    </Choice>
                                  </Box>
                                )}
                                {row.skipped
                                  ? 'Đã bỏ qua'
                                  : row.errors.length
                                    ? row.errors.map((message) => (
                                        <Typography
                                          key={message}
                                          color="error"
                                          variant="caption"
                                          component="div"
                                        >
                                          {message}
                                        </Typography>
                                      ))
                                    : row.source
                                      ? `Hợp lệ · còn được nhập ${number(
                                          row.source.quantity -
                                          row.source.handled_quantity
                                        )}`
                                      : 'Hợp lệ'}
                              </TableCell>

                              <TableCell>
                                <Checkbox
                                  checked={Boolean(row.skip)}
                                  onChange={(e) =>
                                    updateRow(row.rowNumber, {
                                      skip: e.target.checked
                                    })
                                  }
                                  slotProps={{
                                    input: {
                                      'aria-label':
                                        `Bỏ qua dòng ${row.rowNumber}`
                                    }
                                  }}
                                />
                              </TableCell>
                            </TableRow>
                          ))}
                      </TableBody>
                    </Table>
                  </Box>

                  <Pager page={currentPage} total={listed.length} size={20} noun="dòng" onPage={setPage} />

                  
                </>
              )}
            </>
          )}

          {error && (
            <Alert severity="error">{error}</Alert>
          )}
        </Stack>
      </DialogContent>

      <DialogActions>

        <Button
          variant="contained"
          disabled={
            loading ||
            !sheet ||
            Boolean(sheet.error) ||
            !report.valid
          }
          onClick={() => onApply(report)}
        >
          Áp dụng vào phiếu
        </Button>
      </DialogActions>
    </Dialog>
  );
}