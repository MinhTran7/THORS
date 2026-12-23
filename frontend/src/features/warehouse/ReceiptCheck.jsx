import { useRef, useState } from 'react';
import { useNavigate } from 'react-router-dom';
import {
  Alert,
  Box,
  Button,
  FormControlLabel,
  IconButton,
  Radio,
  RadioGroup,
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
import { CameraOutlined, MinusOutlined, PrinterOutlined } from '@ant-design/icons';
import { api } from 'services/http';
import { useWarehouse } from './WarehouseContext';
import { ActionDialog, DataTable, useAutoHide } from './components';
import BarcodePrintDialog from './BarcodePrintDialog';
import CameraScanDialog from './CameraScanDialog';
import useBarcodeScanner from './useBarcodeScanner';
import { docCode, money, number, productCode, variantLabel } from './model';
import { pendingReceiveKey } from './ReceivePlacement';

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

/** Số đã đếm (đã quét) của một dòng phiếu nhập. */
const scannedOf = (i) => Number(i.scanned_quantity || 0);
// Báo hàng chưa có giá bán: nêu tên tối đa ngần này sản phẩm, còn lại ghi "và N sản phẩm khác"
const MAX_NAMED_PRODUCTS = 3;

/** Danh sách hàng đếm thiếu: nhóm theo sản phẩm, mỗi màu/size một dòng, cuộn riêng khi dài. */
function ShortList({ lines }) {
  const groups = [];
  lines.forEach((i) => {
    const g = groups.find((x) => x.name === i.product_name);
    if (g) g.items.push(i);
    else groups.push({ name: i.product_name, items: [i] });
  });
  const head = { position: 'sticky', top: 0, bgcolor: 'background.paper', zIndex: 1 };
  return (
    <Box sx={{ maxHeight: 320, overflow: 'auto', border: '1px solid', borderColor: 'divider', borderRadius: 1, mb: 2 }}>
      <Table size="small">
        <TableHead>
          <TableRow>
            <TableCell sx={head}>Màu · Size</TableCell>
            <TableCell align="right" sx={head}>Trên phiếu</TableCell>
            <TableCell align="right" sx={head}>Đã đếm</TableCell>
            <TableCell align="right" sx={head}>Thiếu</TableCell>
          </TableRow>
        </TableHead>
        <TableBody>
          {groups.map((g) => [
            <TableRow key={g.name}>
              <TableCell colSpan={4} sx={{ bgcolor: 'grey.50', fontWeight: 600 }}>
                {g.name} · thiếu {number(g.items.reduce((n, i) => n + Number(i.quantity) - scannedOf(i), 0))}
              </TableCell>
            </TableRow>,
            ...g.items.map((i) => (
              <TableRow key={i.receipt_item_id}>
                <TableCell sx={{ pl: 3 }}>
                  {i.color} · {i.size}
                </TableCell>
                <TableCell align="right">{number(i.quantity)}</TableCell>
                <TableCell align="right">{number(scannedOf(i))}</TableCell>
                <TableCell align="right" sx={{ color: 'error.main', fontWeight: 600 }}>
                  {number(Number(i.quantity) - scannedOf(i))}
                </TableCell>
              </TableRow>
            ))
          ])}
        </TableBody>
      </Table>
    </Box>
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
  /**
   * Lưu số gõ tay: không hợp lệ thì trả về số cũ; không cho vượt số trên phiếu; bằng số cũ thì không gửi.
   */
  const commit = () => {
    const n = Number.parseInt(value, 10);
    if (!Number.isFinite(n) || n < 0) return setValue(String(scannedOf(line)));
    // Không cho đếm quá số trên phiếu (số trên phiếu đã là số thực nhận)
    const capped = Math.min(n, Number(line.quantity));
    setValue(String(capped));
    if (capped !== scannedOf(line)) onSave(capped);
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
      slotProps={{ htmlInput: { min: 0, max: Number(line.quantity), step: 1, 'aria-label': `Số đã đếm ${variantLabel(line)}`, style: { textAlign: 'center' } } }}
      sx={{ width: 76 }}
    />
  );
}

/**
 * Goods check of a receipt waiting for it ("Nhập kho"). Each variant has one shared code: print as
 * many identical labels as pieces, stick them on, scan each one (+1), or type the counted number.
 * Stock increases only when the check is closed, by what was counted.
 * A USB/Bluetooth scanner works anywhere on the page; the code box is for typing a code by hand.
 */
export default function ReceiptCheck({ doc, readOnly }) {
  const { reload, owner } = useWarehouse();
  const navigate = useNavigate();
  const [code, setCode] = useState('');
  const [notice, setNotice] = useState(null);
  // Mọi thông báo (thành công lẫn lỗi) tự ẩn sau 3 giây
  useAutoHide(notice, () => setNotice(null));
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
  // Đếm thiếu (không dòng nào thừa): Owner vẫn nhập kho được, kho chỉ cộng số đã đếm, bắt buộc ghi lý do thiếu
  const shortLines = lines.filter((i) => scannedOf(i) < Number(i.quantity));
  const shortOnly = scanned > 0 && shortLines.length > 0 && !surplusLines.length;
  // Tiền hàng mất (số thiếu × đơn giá nhập): vẫn trả nhà cung cấp, trừ vào lợi nhuận
  const lostValue = shortLines.reduce((sum, i) => sum + (Number(i.quantity) - scannedOf(i)) * Number(i.unit_price || 0), 0);
  // Màu/size chưa lưu giá bán (lưu ở bước 1 của "In tem"): chưa cho nhập kho
  const noPrice = lines.filter((i) => !(Number(i.price) > 0));
  // Tên các sản phẩm còn màu/size chưa có giá bán (mỗi tên một lần), để báo gọn thay vì liệt kê từng màu/size
  const noPriceProducts = [...new Set(noPrice.map((i) => i.product_name))];
  const canConfirm = scanned > 0 && !noPrice.length && (differences.length === 0 || (owner && shortOnly));
  // Bước tiếp theo: sang sơ đồ kho chọn tầng cho từng màu/size, xác nhận ở đó mới nhập kho.
  // Lý do thiếu / cách xử lý thừa (nếu có) giữ tạm để gửi cùng lúc xác nhận trên sơ đồ.
  const goPlace = (pending) => {
    try {
      sessionStorage.setItem(pendingReceiveKey(doc.receipt_id), JSON.stringify(pending || {}));
    } catch {
      // không lưu được thì vẫn sang sơ đồ; lý do sẽ phải nhập lại
    }
    navigate(`/warehouse/locations?receive=${doc.receipt_id}`);
  };
  // Khớp phiếu, không có gì cần hỏi: sang thẳng sơ đồ. Có thiếu/thừa: hỏi lý do / cách xử lý trước.
  const openClosing = () => (shortOnly || surplusLines.length ? setClosing(true) : goPlace({}));
  const [surplus, setSurplus] = useState({});

  // Scans are sent one after another so fast scanning never loses a count.
  // Chỉ tải lại dữ liệu một lần khi hàng đợi gửi xong hết (không tải lại sau từng ô), rồi mới bỏ số tạm
  // đang hiện trên màn hình — nhờ vậy số không bị nháy về giá trị cũ trong lúc chờ.
  const inFlight = useRef(0);
  /**
   * Gửi một lần quét / đặt số (POST .../scan). Các lần gửi xếp hàng chạy lần lượt; hiện câu báo kết quả
   * (thừa thì nhắc chọn cách xử lý khi nhập kho). Gửi xong hết thì tải lại dữ liệu kho.
   *
   * @param body { code } hoặc { itemId, quantity }
   * @returns Promise kết quả { ok, message }
   */
  const send = (body) => {
    inFlight.current += 1;
    setSending(true);
    queue.current = queue.current.then(async () => {
      let result;
      try {
        const line = await api(`/warehouse/documents/${doc.receipt_id}/scan`, { method: 'POST', body });
        const extra = scannedOf(line) - Number(line.quantity);
        const text = `${variantLabel(line)}: đã đếm ${number(line.scanned_quantity)} / ${number(line.quantity)}${
          extra > 0 ? ` · thừa ${number(extra)}, chọn cách xử lý phần thừa khi bấm "Xác nhận nhập kho"` : ''
        }`;
        setNotice({ severity: scannedOf(line) > Number(line.quantity) ? 'warning' : 'success', text });
        result = { ok: true, message: text };
      } catch (e) {
        setNotice({ severity: 'error', text: e.message });
        result = { ok: false, message: e.message };
      }
      inFlight.current -= 1;
      if (inFlight.current === 0) {
        try {
          await reload();
        } catch {
          // tải lại lỗi: vẫn bỏ số tạm để màn hình về số máy chủ lần sau tải được
        }
        // Bỏ số tạm của các dòng không còn chờ gửi (dòng đang bấm − dở vẫn giữ)
        setDraft((d) => Object.fromEntries(Object.entries(d).filter(([id]) => timers.current[id])));
        setSending(false);
      }
      return result;
    });
    return queue.current;
  };
  /** Quét được một mã: gửi để cộng 1 vào dòng có mã đó. */
  const scan = (raw) => {
    const value = String(raw || '').trim();
    if (!value) return Promise.resolve({ ok: false, message: 'Chưa đọc được mã.' });
    return send({ code: value });
  };
  /** Đặt số đã đếm của một dòng. */
  const setCount = (line, quantity) =>
    send({ itemId: line.receipt_item_id, quantity, over: quantity > Number(line.quantity) || undefined });
  // Gõ số rồi Enter / rời ô: số, Chênh lệch và tổng "Đã đếm" đổi ngay, việc lưu chạy ngầm (không khóa ô nào).
  const save = (line, quantity) => {
    setDraft((d) => ({ ...d, [line.receipt_item_id]: quantity }));
    setCount(line, quantity);
  };
  // Bấm − liên tục: số giảm ngay, chỉ gửi số cuối cùng sau khi ngừng bấm 0,4 giây.
  const adjust = (line, quantity) => {
    const id = line.receipt_item_id;
    setDraft((d) => ({ ...d, [id]: quantity }));
    window.clearTimeout(timers.current[id]);
    timers.current[id] = window.setTimeout(() => {
      delete timers.current[id];
      setCount(line, quantity);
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
        <Alert severity={notice.severity} onClose={() => setNotice(null)}>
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
            sx: { width: 170 },
            render: (i) =>
              i.barcode || (
                <Typography color="error" variant="caption">
                  Chưa có mã
                </Typography>
              )
          },
          // Ba cột số canh giữa, cùng độ rộng: số trên phiếu, ô đếm và chênh lệch thẳng hàng với tiêu đề
          { key: 'quantity', label: 'Trên phiếu', align: 'center', sx: { width: 170 }, render: (i) => number(i.quantity) },
          {
            key: 'scanned',
            label: 'Đã đếm',
            align: 'center',
            sx: { width: 230 },
            render: (i) => (
              <Stack direction="row" spacing={0.5} sx={{ alignItems: 'center', justifyContent: 'center' }}>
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
                    <CountInput line={i} onSave={(n) => save(i, n)} />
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
          {
            // Chênh lệch = đã đếm − trên phiếu. Khớp thì 0 (xám); lệch thì số đỏ đậm để dễ thấy dòng chưa đếm đủ.
            key: 'diff',
            label: 'Chênh lệch',
            align: 'center',
            sx: { width: 170 },
            render: (i) => {
              const diff = scannedOf(i) - Number(i.quantity);
              return (
                <Typography
                  variant="body2"
                  sx={{ fontWeight: diff ? 700 : 400, color: diff ? 'error.main' : 'text.secondary' }}
                >
                  {diff > 0 ? `+${number(diff)}` : diff < 0 ? `-${number(-diff)}` : '0'}
                </Typography>
              );
            }
          }
        ]}
      />
      {lines.some((i) => !i.barcode) && (
        <Typography variant="caption" color="text.secondary">
          Sản phẩm chưa có mã tem: tạo mã ở trang Tồn kho trước khi in.
        </Typography>
      )}
      {!readOnly && (
        <Box sx={{ display: 'flex', justifyContent: 'flex-end', gap: 1 }}>
          <Button
            variant="contained"
            // Khớp phiếu thì ai cũng nhập kho được; đếm thiếu thì chỉ Owner, và phải ghi lý do thiếu
            disabled={sending || pending || !canConfirm}
            onClick={openClosing}
          >
            {/* Người nhà: xếp kệ giống chủ cửa hàng, xong thì gửi chủ cửa hàng (không tự xác nhận) */}
            {owner ? 'Xác nhận nhập kho' : 'Xếp hàng lên kệ'}
          </Button>
        </Box>
      )}
      {!readOnly && doc.receive_request && (
        <Alert severity="info">
          {owner
            ? `${doc.receive_request.requester_name || 'Người nhà'} đã kiểm hàng, xếp kệ và gửi bạn xác nhận. Bấm "Xác nhận nhập kho" để xem các kệ đã chọn và nhập kho.`
            : 'Đã gửi chủ cửa hàng xác nhận. Tồn kho và kệ chỉ thay đổi khi chủ cửa hàng xác nhận.'}
        </Alert>
      )}
      {!readOnly && noPrice.length > 0 && (
        <Alert severity="warning">
          {`${number(noPrice.length)} màu/size của ${noPriceProducts.length > MAX_NAMED_PRODUCTS
            ? `${noPriceProducts.slice(0, MAX_NAMED_PRODUCTS).join(', ')} và ${number(noPriceProducts.length - MAX_NAMED_PRODUCTS)} sản phẩm khác`
            : noPriceProducts.join(', ')} chưa có giá bán. `}
          {owner
            ? 'Bấm "In tem", nhập giá bán rồi bấm "Lưu giá bán" để xác nhận nhập kho.'
            : 'Báo chủ cửa hàng nhập giá bán rồi mới xác nhận nhập kho được.'}
        </Alert>
      )}
      {!readOnly && !noPrice.length && differences.length > 0 && scanned > 0 && (
        <Typography variant="caption" color="text.secondary" sx={{ textAlign: 'right' }}>
          {shortOnly
            ? owner
              ? `Đang thiếu ${number(expected - scanned)} sản phẩm so với phiếu. Bấm "Xác nhận nhập kho" để ghi là mất hàng: kho chỉ cộng số đã đếm, cần ghi lý do mất.`
              : `Đang thiếu ${number(expected - scanned)} sản phẩm so với phiếu. Báo chủ cửa hàng xác nhận nhập kho và ghi lý do thiếu.`
            : 'Quét đủ số trên phiếu (cột Chênh lệch về 0) rồi mới nhập kho.'}
        </Typography>
      )}
      {camera && <CameraScanDialog title={`Quét tem kiểm hàng ${docCode(doc)}`} onDetected={scan} onClose={() => setCamera(false)} />}
      {printing && (
        <BarcodePrintDialog
          variants={printing}
          onClose={() => {
            setPrinting(null);
            // Tải lại phiếu để giá bán vừa lưu trong "In tem" mở khóa nút Xác nhận nhập kho
            reload();
          }}
        />
      )}
      {closing && (
        <ActionDialog
          title={`${owner ? 'Xác nhận nhập kho' : 'Xếp hàng lên kệ'} ${docCode(doc)}`}
          blocked={surplusLines.some((i) => !surplus[i.receipt_item_id])}
          // Đếm thiếu: bắt buộc nhập lý do thiếu (lưu vào phiếu, xem lại ở trang Phiếu kho)
          reason={shortOnly}
          reasonLabel={shortOnly ? 'Lý do mất hàng' : 'Lý do'}
          suggestedReason={shortOnly ? '' : surplusReason(surplusLines, surplus)}
          text={
            shortOnly
              ? `Nhập kho ${number(scanned)} / ${number(expected)} sản phẩm đã đếm. ${number(expected - scanned)} sản phẩm ở ${number(
                  shortLines.length
                )} màu/size dưới đây được ghi là mất hàng: vẫn trả nhà cung cấp đủ tiền, tồn kho chỉ cộng số đã đếm, tiền hàng mất ${money(
                  lostValue
                )} bị trừ vào lợi nhuận. Sau này tìm thấy thì khi kiểm kê chọn "Tìm lại hàng đã báo mất".`
              : owner
                ? `Nhập kho ${number(scanned)} sản phẩm, khớp phiếu. Chọn chỗ để (kệ chính hoặc Khu tạm) cho từng màu/size rồi xác nhận, tồn kho tăng ngay.`
                : `Nhập kho ${number(scanned)} sản phẩm, khớp phiếu. Chọn chỗ để (kệ chính hoặc Khu tạm) rồi gửi chủ cửa hàng; tồn kho và kệ chỉ thay đổi khi chủ cửa hàng xác nhận.`
          }
          onClose={() => {
            setClosing(false);
            setSurplus({});
          }}
          onConfirm={async (reason) => {
            goPlace({ reason: reason || null, surplus: surplusLines.length ? surplus : null, lost: shortOnly });
          }}
        >
          {shortOnly && (
            <>
              <ShortList lines={shortLines} />
              <Typography variant="body2" sx={{ mb: 1 }}>
                Nhập lý do mất hàng (ví dụ: rơi mất khi dỡ hàng, không tìm thấy), rồi bấm Xác nhận để chọn kệ trên sơ đồ kho.
              </Typography>
            </>
          )}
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
