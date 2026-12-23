/**
 * Hộp thoại CHI TIẾT ĐƠN ĐẶT HÀNG: số đặt / đã nhận / còn thiếu từng dòng, các phiếu nhập của đơn,
 * các nút thao tác (sửa nháp, gửi, xác nhận, đóng đơn, sao chép...) theo vai trò và trạng thái.
 */
import { useState } from 'react';
import useSWR from 'swr';
import {
  Alert,
  Box,
  Button,
  Chip,
  CircularProgress,
  Dialog,
  DialogActions,
  DialogContent,
  DialogTitle,
  IconButton,
  Link as MuiLink,
  Stack,
  Tab,
  Tabs,
  Table,
  TableBody,
  TableCell,
  TableHead,
  TableRow,
  Typography
} from '@mui/material';
import { CloseOutlined } from '@ant-design/icons';
import { api } from 'services/http';
import { useWarehouse } from './WarehouseContext';
import { Status, StoppedChip, usePagedLines, LinePager } from './components';
import DocumentHistory from './DocumentHistory';
import {
  docCode,
  money,
  number,
  orderCode,
  progressColor,
  progressLabel,
  statusText,
  stoppedVariant,
  typeLabel,
  variantLabel,
  when
} from './model';

/** Nhãn tiến độ nhận hàng của đơn (chưa nhận, một phần, đủ, đóng khi còn thiếu). */
export function Progress({ value }) {
  return <Chip size="small" label={progressLabel[value] || value} color={progressColor[value] || 'default'} />;
}

/** Hiện số; bằng 0 hoặc trống thì hiện dấu gạch. */
const dash = (v) => (Number(v) ? number(v) : '—');
// Độ rộng chung của các cột số trong bảng hàng đặt
const NUM_COL = { width: 170, whiteSpace: 'nowrap' };
// Trạng thái đơn đặt đã có thể nhận hàng: mới hiện cột "Số lượng thực nhận"
const RECEIVING_STATUSES = ['CONFIRMED', 'CLOSED'];
/** Số thực nhận của một dòng: nhận đúng mẫu + nhận thay thế (kể cả phần nhận vượt). */
const receivedOf = (i) => Number(i.received_exact || 0) + Number(i.received_substitute || 0);

/** Purchase order detail; every number comes from GET /warehouse/orders/{id}. */
export default function OrderDetail({ id, onClose, onEdit, onAction, onOpenDocument }) {
  const { owner, busy, documents, account } = useWarehouse();
  const { data: d, error } = useSWR(`/warehouse/orders/${id}`, api, { revalidateOnFocus: true });
  const raw = documents.find((x) => x.receipt_id === id);
  // Hai trang trong cùng phiếu như phiếu nhập / trả NCC: thông tin phiếu và lịch sử
  const [view, setView] = useState('info');
  // Bảng hàng của phiếu chia trang (gọi trước các lệnh return sớm bên dưới)
  const paged = usePagedLines(d?.items || []);

  if (error)
    return (
      <Dialog open onClose={onClose}>
        <DialogContent>
          <Alert severity="error">{error.message}</Alert>
        </DialogContent>
      </Dialog>
    );
  if (!d)
    return (
      <Dialog open onClose={onClose}>
        <DialogContent>
          <CircularProgress aria-label="Đang tải phiếu đặt" />
        </DialogContent>
      </Dialog>
    );

  const hasOver = d.items.some((i) => i.over_quantity > 0);
  const hasSub = d.items.some((i) => i.received_substitute > 0);
  const showReceived = RECEIVING_STATUSES.includes(d.status);
  const totalReceived = d.items.reduce((sum, i) => sum + receivedOf(i), 0);
  const mine = raw?.created_by === account?.id;
  // "Nháp - chưa gửi" / "Nháp - đã gửi"; phiếu "từ chối" cũ hiện là Đã hủy
  const shownStatus = { REJECTED: 'CANCELLED' }[d.status] || d.status;
  /** Mở hộp thoại thao tác {@code kind} cho đơn này. */
  const act = (kind) => onAction({ ...(raw || {}), ...d, receipt_type: 'PURCHASE_ORDER' }, kind);
  // Phiếu chưa đặt có hàng ngừng kinh doanh: chưa gửi / xác nhận đặt được (bật lại hoặc xóa dòng qua "Sửa nháp").
  // Bật lại ở tab khác rồi quay về: phiếu tự tải lại (revalidateOnFocus) nên nút mở khóa ngay.
  const open = ['DRAFT', 'PENDING_CONFIRMATION'].includes(d.status);
  const stoppedLines = open ? d.items.filter(stoppedVariant) : [];
  const hasStopped = stoppedLines.length > 0;

  return (
    <Dialog open onClose={onClose} fullWidth maxWidth="xl">
      <DialogTitle sx={{ pr: 7 }}>
        {orderCode(d.receipt_id)} · Phiếu đặt hàng{' '}
        <Status value={shownStatus} type={d.status === 'DRAFT' && d.creator_role === 'OWNER' ? undefined : 'PURCHASE_ORDER'} />{' '}
        {/* "Chưa áp dụng" không cho thêm thông tin gì (Nháp, Chờ xác nhận, Đã hủy…) nên không hiện */}
        {d.progress !== 'NOT_APPLICABLE' && <Progress value={d.progress} />}
        <IconButton aria-label="Đóng" onClick={onClose} sx={{ position: 'absolute', right: 12, top: 12 }}>
          <CloseOutlined />
        </IconButton>
      </DialogTitle>
      <Tabs value={view} onChange={(e, v) => setView(v)} sx={{ px: 3, borderBottom: 1, borderColor: 'divider' }}>
        <Tab value="info" label="Thông tin phiếu" />
        <Tab value="history" label="Lịch sử" />
      </Tabs>
      <DialogContent>
        {view === 'history' ? (
          <Box sx={{ pt: 1 }}>
            <DocumentHistory id={d.receipt_id} />
          </Box>
        ) : (
          <Stack spacing={2} sx={{ pt: 1 }}>
            <Typography>
              Nhà cung cấp: <b>{d.manufacturer_name}</b>
            </Typography>
            <Typography>
              Người lập: {d.creator_name} · {when(d.receipt_date)}
            </Typography>
            {d.confirmed_at && (
              <Typography>
                Xác nhận: {d.confirmer_name} · {when(d.confirmed_at)}
              </Typography>
            )}
            {d.note && <Typography>Ghi chú: {d.note}</Typography>}
            {d.rejection_reason && (
              <Alert severity="warning">
                {shownStatus === 'CANCELLED' ? 'Lý do hủy' : 'Lý do từ chối'}: {d.rejection_reason}
              </Alert>
            )}
            {d.close_reason && (
              <Alert severity="info">
                Đã đóng đơn{d.closed_short_quantity > 0 ? `, nhận thiếu ${number(d.closed_short_quantity)} sản phẩm` : ''}: {d.close_reason}{' '}
                · {when(d.closed_at)}
              </Alert>
            )}

            <Box sx={{ overflowX: 'auto' }}>
              <Table size="small">
                <TableHead>
                  <TableRow>
                    <TableCell align="center" sx={{ width: 56 }}>
                      STT
                    </TableCell>
                    <TableCell>Sản phẩm · màu · size</TableCell>
                    {/* Các cột số cùng một độ rộng, cột sản phẩm chiếm phần còn lại: các cột cách đều nhau */}
                    <TableCell align="right" sx={NUM_COL}>
                      Đơn giá đặt
                    </TableCell>
                    <TableCell align="right" sx={NUM_COL}>
                      Số lượng đặt
                    </TableCell>
                    {showReceived && (
                      <TableCell align="right" sx={NUM_COL}>
                        Số lượng thực nhận
                      </TableCell>
                    )}
                    {hasSub && (
                      <TableCell align="right" sx={NUM_COL}>
                        Nhận thay thế
                      </TableCell>
                    )}
                    {hasOver && (
                      <TableCell align="right" sx={NUM_COL}>
                        Nhận vượt
                      </TableCell>
                    )}
                    <TableCell align="right" sx={NUM_COL}>
                      Thành tiền đặt
                    </TableCell>
                  </TableRow>
                </TableHead>
                <TableBody>
                  {paged.visible.map((i, offset) => (
                    <TableRow key={i.receipt_item_id}>
                      <TableCell align="center" sx={{ color: 'text.secondary' }}>
                        {paged.start + offset + 1}
                      </TableCell>
                      <TableCell>
                        {variantLabel(i)}{' '}
                        {open && stoppedVariant(i) && <StoppedChip row={i} then="quay lại đây, hoặc bấm Sửa nháp để xóa dòng này" />}
                      </TableCell>
                      <TableCell align="right">{money(i.unit_price)}</TableCell>
                      <TableCell align="right">{number(i.ordered_quantity)}</TableCell>
                      {showReceived && <TableCell align="right">{number(receivedOf(i))}</TableCell>}
                      {hasSub && <TableCell align="right">{dash(i.received_substitute)}</TableCell>}
                      {hasOver && <TableCell align="right">{dash(i.over_quantity)}</TableCell>}
                      <TableCell align="right">{money(i.ordered_quantity * i.unit_price)}</TableCell>
                    </TableRow>
                  ))}
                </TableBody>
              </Table>
            </Box>
            <LinePager pager={paged.pager} />
            <Typography variant="h5">
              Đặt {number(d.ordered_quantity)}
              {showReceived && ` · Thực nhận ${number(totalReceived)}`} · Tổng tiền đặt {money(d.total_amount)}
            </Typography>
            {hasStopped && (
              <Alert severity="warning">
                {`Phiếu có ${number(stoppedLines.length)} màu/size đang ngừng kinh doanh: ${stoppedLines
                  .map(variantLabel)
                  .join('; ')}. Bấm "Ngừng kinh doanh · bật lại" để bật lại, hoặc bấm "Sửa nháp" để xóa dòng đó, rồi mới ${
                  owner ? 'xác nhận đặt hàng' : 'gửi chủ cửa hàng'
                } được.`}
              </Alert>
            )}

            {!d.related.length && <Typography color="text.secondary">Chưa có phiếu nhập nào.</Typography>}
            {d.related.map((r) => (
              <Typography key={r.receipt_id}>
                <MuiLink component="button" type="button" onClick={() => onOpenDocument(r.receipt_id)}>
                  {docCode(r)}
                </MuiLink>{' '}
                · {typeLabel[r.receipt_type]} · {number(r.quantity)} sản phẩm · {money(r.amount)} · {statusText(r.status, r.receipt_type)} ·{' '}
                {r.creator_name} · {when(r.confirmed_at || r.receipt_date)}
              </Typography>
            ))}
          </Stack>
        )}
      </DialogContent>
      <DialogActions sx={{ flexWrap: 'wrap', gap: 1 }}>
        {(owner || mine) && d.status === 'DRAFT' && raw && (
          <Button disabled={busy} onClick={() => onEdit(raw)}>
            Sửa nháp
          </Button>
        )}
        {/* Family drafts the order and sends it; the owner confirms. */}
        {!owner && mine && d.status === 'DRAFT' && (
          <Button variant="contained" disabled={busy || hasStopped} onClick={() => act('submit')}>
            Gửi chủ cửa hàng
          </Button>
        )}
        {owner && d.status === 'PENDING_CONFIRMATION' && raw && (
          <Button disabled={busy} onClick={() => onEdit(raw)}>
            Sửa nháp
          </Button>
        )}
        {owner && ['DRAFT', 'PENDING_CONFIRMATION'].includes(d.status) && (
          <Button variant="contained" disabled={busy || hasStopped} onClick={() => act('confirm')}>
            Xác nhận đặt hàng
          </Button>
        )}
        {owner && (['DRAFT', 'PENDING_CONFIRMATION'].includes(d.status) || d.can_cancel_confirmed) && (
          <Button color="error" disabled={busy} onClick={() => act('cancel')}>
            {d.status === 'CONFIRMED' ? 'Hủy đơn' : 'Hủy phiếu'}
          </Button>
        )}
        {/* Không có nút đóng đơn: nhận thiếu thì đơn tự đóng; nhận đủ thì đơn đã hiện "Đã nhận đủ", đóng thêm không có tác dụng. */}
        {/* Chủ cửa hàng và người nhà đều sao chép được; phiếu mới là nháp riêng của người bấm */}
        {
          <Button disabled={busy} onClick={() => act('copy')}>
            Sao chép thành phiếu nháp
          </Button>
        }
      </DialogActions>
    </Dialog>
  );
}
