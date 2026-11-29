import { useRef, useState } from 'react';
import {
  Alert,
  Box,
  Button,
  Chip,
  FormControlLabel,
  IconButton,
  Radio,
  RadioGroup,
  Stack,
  TextField,
  Tooltip,
  Typography
} from '@mui/material';
import { CameraOutlined, MinusOutlined, PrinterOutlined } from '@ant-design/icons';
import { api } from 'services/http';
import { useWarehouse } from './WarehouseContext';
import { ActionDialog, DataTable } from './components';
import BarcodePrintDialog from './BarcodePrintDialog';
import CameraScanDialog from './CameraScanDialog';
import useBarcodeScanner from './useBarcodeScanner';
import { docCode, money, number, productCode, variantLabel } from './model';

/** Lý do ghi sẵn theo cách xử lý phần thừa đã chọn (người dùng sửa hoặc xóa được). */
const surplusReason = (lines, choice) =>
  lines
    .filter((i) => choice[i.receipt_item_id])
    .map((i) => {
      const extra = `${number(scannedOf(i) - Number(i.quantity))} sản phẩm ${variantLabel(i)}`;
      return {
        BUY: `NCC giao thừa ${extra}, đồng ý mua thêm theo đơn giá phiếu đặt.`,
        GIFT: `NCC tặng thêm ${extra}, hàng tặng không tính tiền.`,
        RETURN: `NCC giao thừa ${extra} so với phiếu, đã báo NCC và trả lại phần thừa.`
      }[choice[i.receipt_item_id]];
    })
    .join(' ')
    .slice(0, 255);

/** Cách xử lý phần quét thừa so với phiếu (Owner phải chọn cho từng dòng thừa). */
const SURPLUS_OPTIONS = [
  ['BUY', 'Mua thêm', 'tính tiền theo đơn giá phiếu đặt'],
  ['GIFT', 'NCC tặng', 'nhập kho, không tính tiền'],
  ['RETURN', 'Trả lại NCC', 'hệ thống tự lập phiếu trả, bạn chỉ cần báo nhà cung cấp']
];

const scannedOf = (i) => Number(i.scanned_quantity || 0);

/** Difference chip: what was scanned compared with the receipt line. */
function Difference({ line }) {
  const d = scannedOf(line) - Number(line.quantity);
  if (d === 0) return <Chip size="small" color="success" variant="outlined" label="Đủ" />;
  return (
    <Chip size="small" color={d < 0 ? 'warning' : 'error'} variant="outlined" label={d < 0 ? `Thiếu ${number(-d)}` : `Thừa ${number(d)}`} />
  );
}

/** Số đã đếm gõ tay: Enter hoặc rời ô thì lưu (bằng số đang có thì không gửi). */
function CountInput({ line, disabled, onSave }) {
  const [value, setValue] = useState(String(scannedOf(line)));
  const [last, setLast] = useState(scannedOf(line));
  if (scannedOf(line) !== last) {
    setLast(scannedOf(line));
    setValue(String(scannedOf(line)));
  }
  const commit = () => {
    const n = Number.parseInt(value, 10);
    if (!Number.isFinite(n) || n < 0) return setValue(String(scannedOf(line)));
    if (n !== scannedOf(line)) onSave(n);
  };
  return (
    <TextField
      size="small"
      type="number"
      value={value}
      disabled={disabled}
      onChange={(e) => setValue(e.target.value)}
      onFocus={(e) => e.target.select()}
      onBlur={commit}
      onKeyDown={(e) => e.key === 'Enter' && (e.preventDefault(), e.target.blur())}
      slotProps={{ htmlInput: { min: 0, step: 1, 'aria-label': `Số đã đếm ${variantLabel(line)}`, style: { textAlign: 'center' } } }}
      sx={{ width: 76 }}
    />
  );
}

/**
 * Goods check of a receipt waiting for it ("Chờ kiểm hàng"). Each variant has one shared code: print as
 * many identical labels as pieces, stick them on, scan each one (+1), or type the counted number.
 * Stock increases only when the check is closed, by what was counted.
 * A USB/Bluetooth scanner works anywhere on the page; the code box is for typing a code by hand.
 */
export default function ReceiptCheck({ doc, readOnly }) {
  const { owner, reload } = useWarehouse();
  const [code, setCode] = useState('');
  const [notice, setNotice] = useState(null);
  const [overCode, setOverCode] = useState('');
  // null | danh sách biến thể cần in tem (kèm số tem mặc định)
  const [printing, setPrinting] = useState(null);
  const [closing, setClosing] = useState(false);
  const [sending, setSending] = useState(false);
  const [camera, setCamera] = useState(false);
  const queue = useRef(Promise.resolve());
  // Số đếm vừa bấm −, hiện ngay trên màn hình; gửi lên máy chủ một lần khi ngừng bấm (receipt_item_id -> số).
  const [draft, setDraft] = useState({});
  const timers = useRef({});
  const lines = (doc.items || []).map((i) =>
    draft[i.receipt_item_id] != null ? { ...i, scanned_quantity: draft[i.receipt_item_id] } : i
  );
  const expected = lines.reduce((n, i) => n + Number(i.quantity), 0);
  const scanned = lines.reduce((n, i) => n + scannedOf(i), 0);
  const differences = lines.filter((i) => scannedOf(i) !== Number(i.quantity));
  const surplusLines = lines.filter((i) => scannedOf(i) > Number(i.quantity));
  const [surplus, setSurplus] = useState({});

  // Scans are sent one after another so fast scanning never loses a count.
  const send = (body) => {
    queue.current = queue.current.then(async () => {
      setSending(true);
      try {
        const line = await api(`/warehouse/documents/${doc.receipt_id}/scan`, { method: 'POST', body });
        const extra = scannedOf(line) - Number(line.quantity);
        const text = `${variantLabel(line)}: đã đếm ${number(line.scanned_quantity)} / ${number(line.quantity)}${
          extra > 0 ? ` · thừa ${number(extra)}, chọn cách xử lý phần thừa khi bấm "Xác nhận nhập kho"` : ''
        }`;
        setNotice({ severity: scannedOf(line) > Number(line.quantity) ? 'warning' : 'success', text });
        setOverCode('');
        await reload();
        return { ok: true, message: text };
      } catch (e) {
        setNotice({ severity: 'error', text: e.message });
        // Over the receipt line: only the owner may accept the extra goods.
        setOverCode(e.code === 'SCAN_OVER' && owner && body.code ? body.code : '');
        return { ok: false, message: e.message };
      } finally {
        setSending(false);
      }
    });
    return queue.current;
  };
  const scan = (raw) => {
    const value = String(raw || '').trim();
    if (!value) return Promise.resolve({ ok: false, message: 'Chưa đọc được mã.' });
    return send({ code: value });
  };
  const setCount = (line, quantity) =>
    send({ itemId: line.receipt_item_id, quantity, over: quantity > Number(line.quantity) || undefined });
  // Bấm − liên tục: số giảm ngay, chỉ gửi số cuối cùng sau khi ngừng bấm 0,4 giây.
  const adjust = (line, quantity) => {
    const id = line.receipt_item_id;
    setDraft((d) => ({ ...d, [id]: quantity }));
    window.clearTimeout(timers.current[id]);
    timers.current[id] = window.setTimeout(async () => {
      delete timers.current[id];
      await setCount(line, quantity);
      setDraft((d) => {
        if (d[id] !== quantity) return d;
        const rest = { ...d };
        delete rest[id];
        return rest;
      });
    }, 400);
  };
  const pending = Object.keys(draft).length > 0;

  useBarcodeScanner(scan, !readOnly && !printing && !closing && !camera);

  // Mỗi biến thể một mã chung: N chiếc = N tem giống nhau. Mặc định in theo số trên phiếu.
  const printable = (i, labels) => ({
    ...i,
    product_code: productCode(i.product_id),
    unassigned_quantity: i.quantity,
    stock_quantity: i.quantity,
    labels
  });

  return (
    <Stack spacing={2}>
      <Alert severity="info">
        <b>In tem → dán lên từng chiếc → quét từng tem</b> (mỗi lần quét +1). Các chiếc cùng màu, cùng size dùng chung một mã. Có thể gõ
        thẳng số đã đếm. Chỉ số đã đếm mới được nhập kho.
      </Alert>
      {!readOnly && (
        <Stack direction={{ xs: 'column', sm: 'row' }} spacing={1.5} sx={{ alignItems: { sm: 'center' } }}>
          <Button variant="outlined" onClick={() => setPrinting(lines.map((i) => printable(i, Number(i.quantity))))}>
            In tem
          </Button>
          <TextField
            size="small"
            value={code}
            onChange={(e) => setCode(e.target.value)}
            onKeyDown={(e) => {
              if (e.key === 'Enter') {
                e.preventDefault();
                scan(code);
                setCode('');
              }
            }}
            placeholder="Máy quét: quét ở bất kỳ đâu trên trang · hoặc gõ mã hàng (ví dụ TH000052) rồi Enter"
            sx={{ flex: 1, minWidth: 240 }}
            slotProps={{ htmlInput: { 'aria-label': 'Mã tem kiểm hàng', maxLength: 64 } }}
          />
          <Button variant="outlined" startIcon={<CameraOutlined />} onClick={() => setCamera(true)} sx={{ whiteSpace: 'nowrap' }}>
            Quét bằng camera
          </Button>
          <Typography variant="h6" sx={{ whiteSpace: 'nowrap' }}>
            Đã đếm {number(scanned)} / {number(expected)}
          </Typography>
        </Stack>
      )}
      {notice && (
        <Alert
          severity={notice.severity}
          onClose={() => setNotice(null)}
          action={
            overCode && (
              <Button color="inherit" size="small" disabled={sending} onClick={() => send({ code: overCode, over: true })}>
                Vẫn nhận thừa
              </Button>
            )
          }
        >
          {notice.text}
        </Alert>
      )}
      <DataTable
        rows={lines.map((i) => ({ ...i, _key: i.receipt_item_id }))}
        columns={[
          { key: 'product', label: 'Sản phẩm · màu · size', render: variantLabel },
          {
            key: 'barcode',
            label: 'Mã biến thể',
            render: (i) =>
              i.barcode || (
                <Typography color="error" variant="caption">
                  Chưa có mã
                </Typography>
              )
          },
          { key: 'quantity', label: 'Trên phiếu', align: 'right', render: (i) => number(i.quantity) },
          {
            key: 'scanned',
            label: 'Đã đếm',
            align: 'right',
            render: (i) => (
              <Stack direction="row" spacing={0.5} sx={{ alignItems: 'center', justifyContent: 'flex-end' }}>
                {readOnly ? (
                  <b>{number(scannedOf(i))}</b>
                ) : (
                  <>
                    <Tooltip title="Bớt 1 (lỡ quét nhầm / quét trùng)">
                      <span>
                        <IconButton
                          size="small"
                          aria-label={`Bớt 1 ${variantLabel(i)}`}
                          disabled={scannedOf(i) === 0}
                          onClick={() => adjust(i, scannedOf(i) - 1)}
                        >
                          <MinusOutlined />
                        </IconButton>
                      </span>
                    </Tooltip>
                    <CountInput line={i} disabled={sending} onSave={(n) => setCount(i, n)} />
                    <Tooltip title="In tem cho số còn thiếu của dòng này (tem hỏng, chưa dán)">
                      <span>
                        <IconButton
                          size="small"
                          aria-label={`In tem ${variantLabel(i)}`}
                          onClick={() => setPrinting([printable(i, Math.max(1, Number(i.quantity) - scannedOf(i)))])}
                        >
                          <PrinterOutlined />
                        </IconButton>
                      </span>
                    </Tooltip>
                  </>
                )}
              </Stack>
            )
          },
          { key: 'diff', label: 'Chênh lệch', render: (i) => <Difference line={i} /> }
        ]}
      />
      {lines.some((i) => !i.barcode) && (
        <Typography variant="caption" color="text.secondary">
          Sản phẩm chưa có mã tem: tạo mã ở trang Tồn kho trước khi in.
        </Typography>
      )}
      {!readOnly && (
        <Box sx={{ display: 'flex', justifyContent: 'flex-end' }}>
          <Button
            variant="contained"
            disabled={sending || pending || scanned === 0 || (differences.length > 0 && !owner)}
            onClick={() => setClosing(true)}
          >
            Xác nhận nhập kho
          </Button>
        </Box>
      )}
      {!readOnly && differences.length > 0 && !owner && scanned > 0 && (
        <Alert severity="warning">Số quét khác số trên phiếu. Báo chủ cửa hàng kiểm tra và chốt phần chênh lệch.</Alert>
      )}
      {camera && <CameraScanDialog title={`Quét tem kiểm hàng ${docCode(doc)}`} onDetected={scan} onClose={() => setCamera(false)} />}
      {printing && <BarcodePrintDialog variants={printing} onClose={() => setPrinting(null)} />}
      {closing && (
        <ActionDialog
          title={`Xác nhận nhập kho ${docCode(doc)}`}
          reason={differences.length > 0}
          blocked={surplusLines.some((i) => !surplus[i.receipt_item_id])}
          suggestedReason={surplusReason(surplusLines, surplus)}
          text={
            differences.length
              ? `Nhập kho ${number(scanned)} sản phẩm đã đếm (trên phiếu ${number(expected)}). Chênh lệch: ${differences
                  .map((i) => `${variantLabel(i)} ${scannedOf(i) - Number(i.quantity) > 0 ? '+' : ''}${scannedOf(i) - Number(i.quantity)}`)
                  .join('; ')}. Phần thiếu vẫn chờ nhận ở đơn đặt (hoặc đóng phần còn thiếu).`
              : `Nhập kho ${number(scanned)} sản phẩm, khớp phiếu. Tồn kho tăng ngay (phần chưa xếp vị trí).`
          }
          onClose={() => {
            setClosing(false);
            setSurplus({});
          }}
          onConfirm={async (reason) => {
            const result = await api(`/warehouse/documents/${doc.receipt_id}/receive`, {
              method: 'POST',
              body: { reason: reason || null, surplus: surplusLines.length ? surplus : null }
            });
            setClosing(false);
            const returnId = result?.surplus_return_id;
            setNotice({
              severity: 'success',
              text: returnId
                ? `Đã xác nhận nhập kho. Đã tự lập phiếu trả ${docCode({ receipt_type: 'SUPPLIER_RETURN', receipt_id: returnId })} cho phần thừa (Chờ xuất trả): báo nhà cung cấp, rồi vào trang Trả hàng nhà cung cấp bấm "Xác nhận xuất trả" khi giao hàng đi.`
                : 'Đã xác nhận nhập kho, tồn kho đã cập nhật.'
            });
            await reload();
          }}
        >
          {surplusLines.map((i) => {
            const extra = scannedOf(i) - Number(i.quantity);
            return (
              <Box key={i.receipt_item_id} sx={{ mb: 2, p: 1.5, border: '1px solid', borderColor: 'warning.light', borderRadius: 1 }}>
                <Typography variant="subtitle2">
                  {variantLabel(i)}: thừa {number(extra)} sản phẩm (đơn giá {money(i.unit_price)}). Phần thừa xử lý thế nào?
                </Typography>
                <RadioGroup
                  value={surplus[i.receipt_item_id] || ''}
                  onChange={(e) => setSurplus((m) => ({ ...m, [i.receipt_item_id]: e.target.value }))}
                >
                  {SURPLUS_OPTIONS.map(([value, label, hint]) => (
                    <FormControlLabel
                      key={value}
                      value={value}
                      control={<Radio size="small" />}
                      label={
                        value === 'BUY'
                          ? `${label} — ${hint} (+${money(extra * Number(i.unit_price || 0))})`
                          : `${label} — ${hint}`
                      }
                    />
                  ))}
                </RadioGroup>
              </Box>
            );
          })}
        </ActionDialog>
      )}
    </Stack>
  );
}
