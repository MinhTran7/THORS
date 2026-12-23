import { useState } from 'react';
import {
  Alert,
  Button,
  Dialog,
  DialogActions,
  DialogContent,
  DialogTitle,
  Stack,
  Table,
  TableBody,
  TableCell,
  TableHead,
  TableRow
} from '@mui/material';
import FlashAlert, { TimedAlert } from 'components/FlashAlert';
import { DialogClose, Field, useAutoHide, ERROR_MS, usePagedLines, LinePager } from './components';
import { api } from 'services/http';
import { useWarehouse } from './WarehouseContext';
import { docCode, number, variantLabel } from './model';

/**
 * Lưu lý do trả hàng vào phiếu nháp (giữ nguyên các dòng hàng), để xác nhận / gửi duyệt ngay
 * mà không phải mở "Sửa phiếu".
 */
export const saveReturnReason = (doc, reason) =>
  api(`/warehouse/documents/${doc.receipt_id}`, {
    method: 'PUT',
    body: {
      type: 'SUPPLIER_RETURN',
      sourceId: doc.source_receipt_id,
      manufacturer: null,
      note: reason.trim(),
      items: doc.items.map((i) => ({
        detailId: i.detail_id,
        quantity: Number(i.quantity),
        unitPrice: i.unit_price,
        sourceItemId: i.source_receipt_item_id
      }))
    }
  });

// Các cột số: cùng độ rộng, canh phải, để các cột cách đều nhau
const NUM_COL = { width: 170, whiteSpace: 'nowrap' };

/**
 * Xuất trả hàng cho nhà cung cấp. Không cần chọn lấy ở kệ nào: xác nhận thì hệ thống chỉ trừ tổng tồn
 * (kho không đếm số lượng theo kệ).
 */
export default function ReturnDispatchDialog({ doc, onClose, onDone }) {
  const { data, run } = useWarehouse();
  const lines = doc.items.map((line) => ({
    line,
    stock: Number(data.variants.find((v) => v.detail_id === line.detail_id)?.stock_quantity || 0)
  }));
  const [error, setError] = useState('');
  // Bảng hàng trả chia trang
  const paged = usePagedLines(lines);

  useAutoHide(error, () => setError(''), ERROR_MS); // báo lỗi tự ẩn sau 6 giây
  const [waiting, setWaiting] = useState(false);

  const short = lines.filter(({ line, stock }) => stock < Number(line.quantity));
  const approved = doc.status === 'APPROVED';
  // Phiếu nháp chưa có lý do: nhập ngay ở đây (lưu vào phiếu rồi xuất trả), không bắt mở "Sửa phiếu"
  const needReason = !doc.note?.trim();
  const [reason, setReason] = useState('');

  return (
    <Dialog open onClose={() => !waiting && onClose()} fullWidth maxWidth="md">
      <DialogTitle>
        {approved ? 'Xác nhận xuất trả' : 'Xác nhận và xuất trả'} {docCode(doc)}
      </DialogTitle>
      <DialogClose onClick={onClose} disabled={waiting} />
      <DialogContent>
        <Stack spacing={2}>
          <FlashAlert severity="info">
            Kiểm tra lại số lượng trả. Xác nhận xong tồn kho giảm ngay và không sửa được phiếu.
          </FlashAlert>
          <Table size="small">
            <TableHead>
              <TableRow>
                <TableCell align="center" sx={{ width: 56 }}>
                  STT
                </TableCell>
                <TableCell>Sản phẩm · màu · size</TableCell>
                <TableCell align="right" sx={NUM_COL}>Tồn hiện có</TableCell>
                <TableCell align="right" sx={NUM_COL}>Số lượng trả</TableCell>
              </TableRow>
            </TableHead>
            <TableBody>
              {paged.visible.map(({ line, stock }, offset) => (
                <TableRow key={line.receipt_item_id}>
                  <TableCell align="center" sx={{ color: 'text.secondary' }}>
                    {paged.start + offset + 1}
                  </TableCell>
                  <TableCell>{variantLabel(line)}</TableCell>
                  <TableCell align="right" sx={{ color: stock < Number(line.quantity) ? 'error.main' : undefined }}>
                    {number(stock)}
                  </TableCell>
                  <TableCell align="right">{number(line.quantity)}</TableCell>
                </TableRow>
              ))}
            </TableBody>
          </Table>
          <LinePager pager={paged.pager} />
          {short.length > 0 && (
            <Alert severity="error">
              Không đủ hàng để trả: {short.map(({ line }) => variantLabel(line)).join(', ')}.
            </Alert>
          )}
          <TimedAlert severity="warning">
            Xuất trả hàng không đồng nghĩa đã nhận hoàn tiền. Sau khi xuất trả, ghi nhận hoàn tiền, giảm công nợ, giữ tiền đối trừ hoặc nhận
            hàng đổi trong chi tiết phiếu.
          </TimedAlert>
          {needReason && (
            <Field
              id="return-dispatch-reason"
              label="Lý do trả hàng"
              value={reason}
              onChange={(e) => setReason(e.target.value)}
              multiline
              minRows={2}
              slotProps={{ htmlInput: { maxLength: 255 } }}
            />
          )}
          {error && <Alert severity="error">{error}</Alert>}
        </Stack>
      </DialogContent>
      <DialogActions>
        <Button
          variant="contained"
          disabled={waiting || short.length > 0 || (needReason && !reason.trim())}
          onClick={async () => {
            setWaiting(true);
            setError('');
            try {
              const result = await run(
                async () => {
                  if (needReason) await saveReturnReason(doc, reason);
                  return api(`/warehouse/documents/${doc.receipt_id}/confirm`, { method: 'POST' });
                },
                'Đã xuất trả hàng cho nhà cung cấp.'
              );
              onDone?.(result);
              onClose();
            } catch (e) {
              setError(e.message);
            } finally {
              setWaiting(false);
            }
          }}
        >
          {waiting ? 'Đang xử lý…' : approved ? 'Xác nhận xuất trả' : 'Xác nhận và xuất trả'}
        </Button>
      </DialogActions>
    </Dialog>
  );
}
