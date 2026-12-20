/**
 * Trang DANH SÁCH PHIẾU KHO dùng chung cho Nhập hàng và Trả hàng NCC (type = RECEIPT / SUPPLIER_RETURN),
 * kèm hộp thoại xem chi tiết phiếu và hộp thoại thao tác (xác nhận, từ chối, hủy, đóng, xuất trả...).
 * Trang Nhập hàng tự hiện mỗi đơn đặt đã xác nhận còn hàng chờ về thành một dòng "Chờ nhập hàng".
 */
import { useEffect, useState } from 'react';
import { Link, useSearchParams } from 'react-router-dom';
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
  Link as MuiLink,
  MenuItem,
  Stack,
  Tab,
  Tabs,
  TextField,
  Tooltip,
  Typography
} from '@mui/material';
import FlashAlert, { TimedAlert } from 'components/FlashAlert';
import { CloseOutlined } from '@ant-design/icons';
import { brand, cardSx } from 'features/account/tokens';
import MainCard from 'components/MainCard';
import { api } from 'services/http';
import { useWarehouse } from './WarehouseContext';
import { ActionDialog, DataTable, Metrics, Status, Title } from './components';
import DocumentForm from './DocumentForm';
import OrderDetail from './OrderDetail';
import DocumentHistory from './DocumentHistory';
import ReceiptCheck from './ReceiptCheck';
import ReturnDispatchDialog, { saveReturnReason } from './ReturnDispatchDialog';
import SettlementPanel from './SettlementPanel';
import {
  docCode,
  handledQty,
  money,
  number,
  returnDraftLabel,
  returnStage,
  returnStages,
  reservedReturnQty,
  returnableQty,
  statusText,
  stockedQty,
  totalQty,
  typeLabel,
  variantLabel,
  when,
  draftLabel
} from './model';

// Trạng thái phiếu nhập còn chờ chủ cửa hàng xác nhận (chưa in tem / quét kiểm)
const REVIEW_STATUSES = ['DRAFT', 'PENDING_CONFIRMATION'];

/** Nút quay lại đơn đặt hàng đã mở trang này (chỉ hiện khi có ?back=). */
function BackToOrder({ to }) {
  if (!to) return null;
  return (
    <Button variant="outlined" component={Link} to={to} sx={{ mr: 'auto' }}>
      ← Quay lại đơn đặt hàng
    </Button>
  );
}

/**
 * Hộp thoại CHI TIẾT PHIẾU (đặt / nhập): thông tin phiếu, các dòng hàng, số thiếu / thừa so với đơn đặt,
 * lịch sử, và các nút thao tác theo vai trò và trạng thái. Phiếu trả dùng ReturnDetail.
 *
 * @param id       id phiếu
 * @param onClose  đóng hộp thoại
 * @param onEdit   mở form sửa phiếu
 * @param onAction mở hộp thoại thao tác (xác nhận, hủy...)
 * @param readOnly chỉ xem, ẩn nút thao tác
 * @param backTo   đường dẫn nút "Quay lại đơn đặt hàng"
 */
export function DocumentDetail({ id, onClose, onEdit, onAction, readOnly = false, backTo = null }) {
  const { documents, owner, account, busy } = useWarehouse();
  const [nested, setNested] = useState(null);
  const [returnForm, setReturnForm] = useState(false);
  const d = documents.find((x) => x.receipt_id === id);
  if (!d) return null;
  if (d.receipt_type === 'SUPPLIER_RETURN')
    return <ReturnDetail d={d} onClose={onClose} onEdit={onEdit} onAction={onAction} readOnly={readOnly} backTo={backTo} />;
  if (d.receipt_type === 'PURCHASE_ORDER')
    return (
      <>
        <OrderDetail id={id} onClose={onClose} onEdit={onEdit} onAction={onAction} onOpenDocument={setNested} />
        {nested && <DocumentDetail id={nested} readOnly onClose={() => setNested(null)} />}
      </>
    );
  // readOnly: opened as a link from another document; actions belong to the document's own page.
  const canAct = !readOnly;
  const canEdit = canAct && d.status === 'DRAFT' && (owner || (d.receipt_type === 'RECEIPT' && d.created_by === account.id));
  const source = documents.find((x) => x.receipt_id === d.source_receipt_id);
  const canReturn = canAct && d.receipt_type === 'RECEIPT' && d.status === 'CONFIRMED' && d.items.some((i) => returnableQty(i) > 0);
  // Đã lập phiếu trả (chưa xuất) cho hết số còn được trả: làm mờ nút, không lập trùng
  const returnFull = canReturn && d.items.every((i) => returnableQty(i) - reservedReturnQty(documents, i.receipt_item_id) <= 0);
  // Confirmed receipt waiting for its labels to be scanned; stock is unchanged until the check is closed.
  const checking = d.receipt_type === 'RECEIPT' && d.status === 'APPROVED';
  // Phiếu nhập chưa xác nhận (người nhà đã kiểm và gửi): hiện giống hệt form "Nhận hàng" của chủ cửa hàng
  // (Số lượng đặt / Số lượng thực nhận kèm thiếu, thừa / Đơn giá / Thành tiền), không hiện cột trả NCC.
  const reviewing = d.receipt_type === 'RECEIPT' && REVIEW_STATUSES.includes(d.status);
  const exchange = source?.receipt_type === 'SUPPLIER_RETURN';
  /** Dòng của phiếu nguồn mà dòng này lấy làm nguồn. */
  const sourceLineOf = (i) => (source?.items || []).find((x) => x.receipt_item_id === i.source_receipt_item_id);
  // Số còn chờ nhận của dòng phiếu nguồn, tính như form nhận hàng
  const openOf = (line) => (exchange ? Number(line.exchanged_quantity) : Number(line.quantity)) - Number(line.handled_quantity);
  const [shortBy, overBy] = reviewing
    ? d.items.reduce(
        ([lack, extra], i) => {
          const line = sourceLineOf(i);
          if (!line || exchange) return [lack, extra];
          const diff = Number(i.quantity) - openOf(line);
          return [lack + Math.max(0, -diff), extra + Math.max(0, diff)];
        },
        [0, 0]
      )
    : [0, 0];
  const mismatch = [shortBy > 0 && `thiếu ${number(shortBy)}`, overBy > 0 && `thừa ${number(overBy)}`].filter(Boolean).join(', ');
  return (
    <Dialog open onClose={onClose} fullWidth maxWidth="lg">
      <DialogTitle sx={{ pr: 7 }}>
        {docCode(d)} · {typeLabel[d.receipt_type]} {/* Phiếu nhập đã nhập kho = Hoàn tất (kệ được chọn ngay lúc nhập kho) */}
        {d.receipt_type === 'RECEIPT' && d.status === 'CONFIRMED' ? (
          <Chip size="small" color="success" label="Hoàn tất" />
        ) : d.receipt_type === 'RECEIPT' && draftLabel(d) ? (
          <Chip
            size="small"
            variant="outlined"
            color={d.status === 'PENDING_CONFIRMATION' ? 'info' : 'default'}
            label={draftLabel(d, owner)}
          />
        ) : (
          <Status value={d.status} type={d.receipt_type} />
        )}
        <IconButton aria-label="Đóng" onClick={onClose} sx={{ position: 'absolute', right: 12, top: 12 }}>
          <CloseOutlined />
        </IconButton>
      </DialogTitle>
      <DialogContent>
        <Stack spacing={2}>
          <Typography>
            Nhà cung cấp: <b>{d.manufacturer_name}</b>
          </Typography>
          {source && (
            <Typography>
              Phiếu nguồn: <b>{docCode(source)}</b>
              {d.receipt_type === 'RECEIPT' &&
                (source.receipt_type === 'SUPPLIER_RETURN'
                  ? ' · Phiếu nhập hàng đổi: nhận lại hàng nhà cung cấp đổi cho phiếu trả.'
                  : ' · Đơn giá theo phiếu đặt; số lượng là số thực nhận được chấp nhận.')}
            </Typography>
          )}
          <Typography color="text.secondary">
            Người lập: {d.creator_name} · {when(d.receipt_date)}
          </Typography>
          {d.confirmed_at && (
            <Typography color="text.secondary">
              Xác nhận: {d.confirmer_name} · {when(d.confirmed_at)}
            </Typography>
          )}
          {d.note && (
            <Typography>
              {reviewing && mismatch
                ? `Lý do nhận ${shortBy && overBy ? 'thiếu/thừa' : shortBy ? 'thiếu' : 'thừa'} (${mismatch} sản phẩm)`
                : 'Ghi chú'}
              : {d.note}
            </Typography>
          )}
          {d.rejection_reason && <Alert severity="warning">Lý do: {d.rejection_reason}</Alert>}
          {d.close_reason && (
            <Alert severity="info">
              Đóng đơn: {d.close_reason} · {when(d.closed_at)}
            </Alert>
          )}
          {d.receive_note && <Alert severity="warning">Ghi nhận khi nhập kho: {d.receive_note}</Alert>}
          {checking ? (
            <ReceiptCheck doc={d} readOnly={!canAct} />
          ) : reviewing ? (
            <DataTable
              rows={d.items.map((i) => ({ ...i, _key: i.receipt_item_id }))}
              columns={[
                { key: 'product', label: 'Sản phẩm · màu · size', render: variantLabel },
                {
                  key: 'ordered',
                  label: 'Số lượng đặt',
                  align: 'right',
                  render: (i) => {
                    const line = sourceLineOf(i);
                    return line ? number(openOf(line)) : '—';
                  }
                },
                {
                  key: 'quantity',
                  label: 'Số lượng thực nhận',
                  align: 'right',
                  render: (i) => {
                    const line = sourceLineOf(i);
                    const diff = line && !exchange ? Number(i.quantity) - openOf(line) : 0;
                    return (
                      <>
                        {number(i.quantity)}
                        {diff !== 0 && (
                          <Typography variant="caption" color="warning.main" component="div">
                            {diff > 0 ? `Thừa ${number(diff)} sản phẩm.` : `Thiếu ${number(-diff)} sản phẩm.`}
                          </Typography>
                        )}
                      </>
                    );
                  }
                },
                { key: 'unit_price', label: 'Đơn giá nhập', align: 'right', render: (i) => money(i.unit_price) },
                { key: 'amount', label: 'Thành tiền', align: 'right', render: (i) => money(i.quantity * i.unit_price) }
              ]}
            />
          ) : (
            <DataTable
              rows={d.items.map((i) => ({ ...i, _key: i.receipt_item_id }))}
              columns={[
                {
                  key: 'product',
                  label: 'Sản phẩm · màu · size',
                  // Dòng NCC tặng (phần giao thừa không tính tiền): giá 0đ, không có trên phiếu.
                  render: (i) =>
                    d.receipt_type === 'RECEIPT' &&
                    Number(i.unit_price) === 0 &&
                    i.expected_quantity != null &&
                    Number(i.expected_quantity) === 0 ? (
                      <>
                        {variantLabel(i)} <Chip size="small" color="success" variant="outlined" label="NCC tặng" />
                      </>
                    ) : (
                      variantLabel(i)
                    )
                },
                // After a goods check with differences: what the receipt said vs what was scanned in.
                ...(d.receipt_type === 'RECEIPT' && d.items.some((i) => i.expected_quantity != null && i.expected_quantity !== i.quantity)
                  ? [{ key: 'expected', label: 'Trên phiếu', align: 'right', render: (i) => number(i.expected_quantity ?? i.quantity) }]
                  : []),
                {
                  key: 'quantity',
                  label: d.receipt_type === 'RECEIPT' ? 'Thực nhận' : 'Số lượng',
                  align: 'right',
                  render: (i) => number(i.quantity)
                },
                { key: 'unit_price', label: 'Đơn giá nhập', align: 'right', render: (i) => money(i.unit_price) },
                { key: 'amount', label: 'Thành tiền', align: 'right', render: (i) => money(i.quantity * i.unit_price) },
                // Phiếu nhập đã nhập kho: "Thực nhận" là số nhận với NCC (tính tiền, trả NCC); cột này là số thực vào kho
                // (đã đếm, đã dán tem). Khác nhau khi hàng mất trong cửa hàng lúc kiểm.
                ...(d.receipt_type === 'RECEIPT' && d.status === 'CONFIRMED'
                  ? [
                      {
                        key: 'stocked',
                        label: 'Thực nhập kho',
                        align: 'right',
                        render: (i) => number(stockedQty(i))
                      }
                    ]
                  : [])
              ]}
            />
          )}
          {reviewing ? (
            <Stack direction="row" sx={{ justifyContent: 'space-between' }}>
              <Typography variant="h5">Tổng số lượng: {number(totalQty(d))}</Typography>
              <Typography variant="h5">Tổng tiền: {money(d.total_amount)}</Typography>
            </Stack>
          ) : (
            <Typography variant="h5">
              Tổng: {number(totalQty(d))} sản phẩm · {money(d.total_amount)}
            </Typography>
          )}
          {d.receipt_type === 'RECEIPT' && ['APPROVED', 'CONFIRMED'].includes(d.status) && <SettlementPanel doc={d} readOnly={readOnly} />}
          {d.receipt_type === 'PURCHASE_ORDER' && <Typography variant="subtitle2">Các đợt nhập liên quan</Typography>}
          {d.receipt_type === 'PURCHASE_ORDER' &&
            documents
              .filter((x) => x.source_receipt_id === d.receipt_id)
              .map((x) => (
                <Typography key={x.receipt_id}>
                  {docCode(x)} · {number(totalQty(x))} sản phẩm · {statusText(x.status, x.receipt_type)}
                </Typography>
              ))}
        </Stack>
      </DialogContent>
      <DialogActions sx={{ flexWrap: 'wrap', gap: 1 }}>
        <BackToOrder to={backTo} />
        {/* Phiếu đang Nhập kho đã nhận hàng rồi nên không hủy được nữa; chỉ phiếu nháp mới hủy */}
        {canAct && owner && ['DRAFT', 'PENDING_CONFIRMATION'].includes(d.status) && (
          <Button color="error" disabled={busy} onClick={() => onAction(d, 'cancel')}>
            Hủy phiếu
          </Button>
        )}
        {canReturn &&
          (returnFull ? (
            <Tooltip title="Đã lập phiếu trả cho hết số còn được trả. Xem ở trang Trả hàng nhà cung cấp.">
              <span>
                <Button variant="outlined" disabled>
                  Trả hàng nhà cung cấp
                </Button>
              </span>
            </Tooltip>
          ) : (
            <Button variant="outlined" disabled={busy} onClick={() => setReturnForm(true)}>
              Trả hàng nhà cung cấp
            </Button>
          ))}
        {canEdit && (
          <>
            {/* Owner confirms drafts directly; only Family sends a draft for confirmation. */}
            {!owner && (
              <Button disabled={busy} onClick={() => onAction(d, 'submit')}>
                Gửi chủ cửa hàng
              </Button>
            )}
          </>
        )}
        {canAct && owner && ['DRAFT', 'PENDING_CONFIRMATION'].includes(d.status) && (
          <Button variant="contained" disabled={busy} onClick={() => onAction(d, 'confirm')}>
            {confirmLabel[d.receipt_type]}
          </Button>
        )}
        {/* Phiếu nhập không có "Từ chối": chủ cửa hàng không đồng ý thì Hủy phiếu */}
        {canAct && owner && d.status === 'PENDING_CONFIRMATION' && d.receipt_type !== 'RECEIPT' && (
          <Button color="warning" disabled={busy} onClick={() => onAction(d, 'reject')}>
            Từ chối
          </Button>
        )}
      </DialogActions>
      {returnForm && <DocumentForm type="SUPPLIER_RETURN" source={d} onClose={() => setReturnForm(false)} />}
    </Dialog>
  );
}

/**
 * Hộp thoại CHI TIẾT PHIẾU TRẢ NCC: các dòng trả, lý do, tiền / hàng đổi NCC đã xử lý (SettlementPanel),
 * nút duyệt / xuất trả / hủy theo vai trò và trạng thái.
 */
function ReturnDetail({ d, onClose, onEdit, onAction, readOnly, backTo }) {
  const { documents, owner, account, busy } = useWarehouse();
  const [nested, setNested] = useState(null);
  const source = documents.find((x) => x.receipt_id === d.source_receipt_id);
  const canAct = !readOnly;
  const mine = d.created_by === account.id;
  const canEdit = canAct && d.status === 'DRAFT' && (owner || mine);
  const hasReason = Boolean(d.note?.trim());
  const pending = ['DRAFT', 'PENDING_CONFIRMATION'].includes(d.status);
  // Hai trang trong cùng phiếu: thông tin phiếu và lịch sử (thao tác + kho), cho dễ theo dõi
  const [view, setView] = useState('info');
  return (
    <Dialog open onClose={onClose} fullWidth maxWidth="lg">
      <DialogTitle sx={{ pr: 7 }}>
        {docCode(d)} · {typeLabel[d.receipt_type]} {/* Phiếu nhập đã nhập kho = Hoàn tất (kệ được chọn ngay lúc nhập kho) */}
        {d.receipt_type === 'RECEIPT' && d.status === 'CONFIRMED' ? (
          <Chip size="small" color="success" label="Hoàn tất" />
        ) : returnDraftLabel(d, owner) ? (
          // Phiếu trả người nhà (đã gửi / chưa gửi): cùng tên như ở danh sách
          <Chip
            size="small"
            variant="outlined"
            color={d.status === 'PENDING_CONFIRMATION' ? 'info' : 'default'}
            label={returnDraftLabel(d, owner)}
          />
        ) : (
          <Status value={d.status} type={d.receipt_type} />
        )}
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
              Nhà cung cấp: <b>{d.manufacturer_name}</b> · Kho xuất trả: <b>Kho cửa hàng</b>
            </Typography>
            {source && (
              <Typography>
                Phiếu nhập gốc:{' '}
                <MuiLink component="button" type="button" onClick={() => setNested(source.receipt_id)}>
                  {docCode(source)}
                </MuiLink>{' '}
                · Ngày nhập: {when(source.confirmed_at || source.receipt_date)}
              </Typography>
            )}
            <Typography>
              Lý do trả hàng:{' '}
              {hasReason ? (
                d.note
              ) : (
                <Typography component="span" color="error">
                  chưa nhập
                </Typography>
              )}
            </Typography>
            <Typography color="text.secondary">
              Người lập: {d.creator_name} · {when(d.receipt_date)}
            </Typography>
            {d.confirmed_at && (
              <Typography color="text.secondary">
                Người duyệt: {d.confirmer_name} · {when(d.confirmed_at)}
                {d.status === 'CONFIRMED' && ` · Xuất trả: ${when(d.dispatched_at)}`}
              </Typography>
            )}
            {d.rejection_reason && <Alert severity="warning">Lý do: {d.rejection_reason}</Alert>}
            <DataTable
              rows={d.items.map((i) => ({ ...i, _key: i.receipt_item_id }))}
              columns={[
                { key: 'product', label: 'Sản phẩm · màu · size', render: variantLabel },
                { key: 'quantity', label: 'Số lượng trả', align: 'right', render: (i) => number(i.quantity) },
                { key: 'unit_price', label: 'Đơn giá trả', align: 'right', render: (i) => money(i.unit_price) },
                { key: 'amount', label: 'Thành tiền', align: 'right', render: (i) => money(i.quantity * i.unit_price) }
              ]}
            />
            <Typography variant="h5">
              Tổng: {number(totalQty(d))} sản phẩm · {money(d.total_amount)}
            </Typography>
            <SettlementPanel doc={d} readOnly={readOnly} />
            {canAct && pending && !hasReason && (
              <TimedAlert severity="info">Phiếu chưa có lý do trả hàng: nhập lý do ngay khi bấm gửi duyệt hoặc xác nhận.</TimedAlert>
            )}
          </Stack>
        )}
      </DialogContent>
      <DialogActions sx={{ flexWrap: 'wrap', gap: 1 }}>
        <BackToOrder to={backTo} />
        {canAct && owner && (pending || d.status === 'APPROVED') && (
          <Button color="error" disabled={busy} onClick={() => onAction(d, 'cancel')}>
            Hủy phiếu
          </Button>
        )}
        {canEdit && (
          <Button disabled={busy} onClick={() => onEdit(d)}>
            Sửa phiếu
          </Button>
        )}
        {/* Family sends drafts for approval; the owner never has to send a draft to themselves. */}
        {canEdit && !owner && (
          <Button variant="contained" disabled={busy} onClick={() => onAction(d, 'submit')}>
            Gửi duyệt
          </Button>
        )}
        {/* Không còn bước "Chờ xuất trả": chủ cửa hàng xác nhận là xuất trả luôn (tồn giảm), sang Chờ NCC trả tiền */}
        {canAct && owner && pending && (
          <Button variant="contained" disabled={busy} onClick={() => onAction(d, 'dispatch')}>
            {d.status === 'DRAFT' ? 'Xác nhận và xuất trả' : 'Duyệt và xuất trả'}
          </Button>
        )}
        {canAct && owner && d.status === 'APPROVED' && (
          <Button variant="contained" disabled={busy} onClick={() => onAction(d, 'dispatch')}>
            Xác nhận xuất trả
          </Button>
        )}
        {/* Không có nút "Từ chối": phiếu người nhà gửi lên mà không dùng thì chủ cửa hàng bấm "Hủy phiếu" */}
      </DialogActions>
      {nested && <DocumentDetail id={nested} readOnly onClose={() => setNested(null)} />}
    </Dialog>
  );
}
export const confirmLabel = {
  PURCHASE_ORDER: 'Xác nhận đặt hàng',
  RECEIPT: 'Xác nhận phiếu nhập',
  SUPPLIER_RETURN: 'Xác nhận xuất trả'
};
const actionNames = {
  submit: 'Gửi xác nhận',
  cancel: 'Hủy phiếu',
  reject: 'Từ chối phiếu',
  close: 'Đóng đơn đặt',
  copy: 'Sao chép thành phiếu nháp'
};
// Remaining quantity of each source order line as displayed now; the backend refuses the
// confirmation if another receipt changed it meanwhile (WAREHOUSE_STALE).
const expectedRemaining = (doc, documents) => {
  const source = documents.find((x) => x.receipt_id === doc.source_receipt_id);
  const result = {};
  (doc.items || []).forEach((i) => {
    const line = source?.items?.find((s) => s.receipt_item_id === i.source_receipt_item_id);
    if (line) result[line.receipt_item_id] = Math.max(0, line.quantity - line.handled_quantity);
  });
  return result;
};
/**
 * Hộp thoại THAO TÁC trên một phiếu (gửi, xác nhận, duyệt, từ chối, hủy, đóng, sao chép...): hỏi xác nhận,
 * nhập lý do khi cần, rồi gọi API. Xuất trả phiếu trả NCC dùng hộp thoại riêng (ReturnDispatchDialog).
 *
 * @param action { doc, kind } phiếu và loại thao tác
 * @param onClose đóng hộp thoại
 * @param onDone  gọi khi xong
 */
export function DocumentAction({ action, onClose, onDone }) {
  const { run, documents } = useWarehouse();
  const { doc, kind } = action;
  const isReturn = doc.receipt_type === 'SUPPLIER_RETURN';
  // Dispatching a supplier return needs the pick locations, so it has its own dialog.
  if (kind === 'dispatch') return <ReturnDispatchDialog doc={doc} onClose={onClose} onDone={onDone} />;
  // Gửi duyệt phiếu trả chưa có lý do: nhập lý do ngay trong hộp thoại này, không bắt mở "Sửa phiếu"
  const askReturnReason = isReturn && kind === 'submit' && !doc.note?.trim();
  return (
    <ActionDialog
      title={`${
        kind === 'confirm'
          ? confirmLabel[doc.receipt_type]
          : kind === 'approve'
            ? doc.status === 'DRAFT'
              ? 'Xác nhận phiếu'
              : 'Duyệt phiếu'
            : isReturn && kind === 'submit'
              ? 'Gửi duyệt'
              : actionNames[kind]
      } ${docCode(doc)}`}
      // Hủy phiếu trả NCC không cần lý do
      reason={(['cancel', 'reject', 'close'].includes(kind) && !(isReturn && kind === 'cancel')) || askReturnReason}
      text={
        kind === 'approve'
          ? 'Hàng chưa bị trừ khỏi kho. Kho chỉ trừ khi bạn xác nhận đã xuất trả.'
          : isReturn && kind === 'submit'
            ? 'Gửi phiếu cho chủ cửa hàng duyệt.'
            : kind === 'confirm'
              ? doc.receipt_type === 'PURCHASE_ORDER'
                ? 'Sau khi xác nhận, bạn có thể nhận hàng theo đơn này.'
                : doc.receipt_type === 'RECEIPT'
                  ? 'Hàng chưa được cộng vào kho. Tiếp theo: in tem, dán lên từng chiếc rồi quét tem.'
                  : 'Hàng sẽ bị trừ khỏi kho và không sửa được phiếu nữa.'
              : kind === 'close'
                ? 'Phần hàng chưa giao sẽ không nhận nữa.'
                : kind === 'copy'
                  ? 'Tạo phiếu đặt mới giống phiếu này.'
                  : kind === 'cancel'
                    ? 'Phiếu bị hủy sẽ không dùng được nữa.'
                    : kind === 'reject'
                      ? 'Phiếu sẽ được trả lại cho người lập.'
                      : kind === 'submit' && doc.receipt_type === 'PURCHASE_ORDER'
                        ? 'Gửi phiếu cho chủ cửa hàng xác nhận. Sau khi gửi bạn không sửa được nữa.'
                        : ''
      }
      onClose={onClose}
      onConfirm={async (reason) => {
        const result = await run(
          async () => {
            if (askReturnReason) await saveReturnReason(doc, reason);
            return api(`/warehouse/documents/${doc.receipt_id}/${kind}`, {
              method: 'POST',
              ...(['cancel', 'reject', 'close'].includes(kind)
                ? { body: { reason } }
                : kind === 'confirm' && doc.receipt_type === 'RECEIPT' && doc.source_type === 'PURCHASE_ORDER'
                  ? { body: { expectedRemaining: expectedRemaining(doc, documents) } }
                  : {})
            });
          },
          kind === 'copy' ? 'Đã tạo phiếu đặt nháp mới.' : 'Đã cập nhật trạng thái phiếu.'
        );
        onDone?.(result);
      }}
    />
  );
}
// Nhãn trạng thái ở trang Nhập hàng: cùng một độ rộng, chữ canh giữa, nhìn thẳng hàng
const STATUS_CHIP_SX = { width: 124, justifyContent: 'center' };

/**
 * Trang danh sách phiếu: ô tìm, tab trạng thái, bảng phiếu; bấm một dòng thì mở form (dòng chờ nhập / nháp
 * sửa được) hoặc mở chi tiết. Mở sẵn chi tiết khi URL có ?id=.
 *
 * @param type RECEIPT hoặc SUPPLIER_RETURN
 */
export default function DocumentsPage({ type }) {
  const { documents, owner, account } = useWarehouse();
  const [params] = useSearchParams();
  // ?back=... : mở từ chi tiết đơn đặt hàng; chỉ nhận đường dẫn nội bộ của kho.
  const back = params.get('back');
  const backTo = back && back.startsWith('/warehouse/') ? back : null;
  const [search, setSearch] = useState('');
  const [status, setStatus] = useState('');
  // ?id= opens a document directly (links from the stock card).
  const [detail, setDetail] = useState(() => (params.get('id') ? Number(params.get('id')) : null));
  // A new ?id= (e.g. clicking a notification while already on this page) opens that document.
  const linkedId = params.get('id');
  useEffect(() => {
    if (linkedId) setDetail(Number(linkedId));
  }, [linkedId]);
  const [form, setForm] = useState(null);
  const [action, setAction] = useState(null);
  const [sourceView, setSourceView] = useState(null);
  const isReturn = type === 'SUPPLIER_RETURN';
  const isReceipt = type === 'RECEIPT';
  const docs = documents.filter((d) => d.receipt_type === type);
  /** Phiếu nguồn của phiếu. */
  const sourceOf = (d) => documents.find((x) => x.receipt_id === d.source_receipt_id);
  // Receipts page: every confirmed purchase order (or exchange return) with goods still to come shows up
  // as a "Chờ nhập hàng" row, so no separate "create receipt" step is needed. A source that already has a
  // draft/pending receipt is skipped: that receipt row is shown instead.
  const waiting = isReceipt
    ? documents
        .filter(
          (d) =>
            ['PURCHASE_ORDER', 'SUPPLIER_RETURN'].includes(d.receipt_type) &&
            d.status === 'CONFIRMED' &&
            !docs.some((r) => r.source_receipt_id === d.receipt_id && ['DRAFT', 'PENDING_CONFIRMATION', 'APPROVED'].includes(r.status))
        )
        .map((d) => {
          const lines = (d.items || []).map((i) => ({
            i,
            open:
              (d.receipt_type === 'SUPPLIER_RETURN' ? Number(i.exchanged_quantity || 0) : Number(i.quantity)) -
              Number(i.handled_quantity || 0)
          }));
          const open = lines.reduce((n, l) => n + Math.max(0, l.open), 0);
          const value = lines.reduce((n, l) => n + Math.max(0, l.open) * Number(l.i.unit_price || 0), 0);
          // Đơn đặt đã nhận một đợt thì coi như xong (nhận thiếu → đơn tự đóng, cần thêm thì lập đơn đặt mới),
          // không còn chờ giao bù nữa. Đơn cũ nhận thiếu trước khi đổi luồng cũng không hiện ở đây.
          const received =
            d.receipt_type === 'PURCHASE_ORDER' && docs.some((r) => r.source_receipt_id === d.receipt_id && r.status === 'CONFIRMED');
          return { ...d, _key: `waiting-${d.receipt_id}`, _waiting: true, _received: received, _open: open, _value: value };
        })
        .filter((d) => d._open > 0 && !d._received)
    : [];
  /** Phiếu có khớp ô tìm không (mã phiếu, mã phiếu nguồn, nhà cung cấp, người lập). */
  const matches = (d) =>
    `${docCode(d)} ${(isReturn || isReceipt) && sourceOf(d) ? docCode(sourceOf(d)) : ''} ${d.manufacturer_name || ''} ${d.creator_name}`
      .toLocaleLowerCase('vi')
      .includes(search.toLocaleLowerCase('vi'));
  // Receipts page groups document statuses into the three that matter: waiting, received, cancelled.
  // Family: chủ cửa hàng xác nhận phiếu nhập là Family thấy "Đã nhận" luôn (bước kiểm hàng do chủ cửa hàng lo).
  // Nhóm trạng thái phiếu nhập. Đã nhập kho là Hoàn tất (kệ được chọn ngay lúc nhập kho).
  const receiptGroup = (d) =>
    d.status === 'CONFIRMED'
      ? 'DONE'
      : d.status === 'APPROVED'
        ? 'CHECKING'
        : ['CANCELLED', 'REJECTED'].includes(d.status)
          ? 'CANCELLED'
          : 'WAITING';
  /** Phiếu có thuộc tab trạng thái đang chọn không. */
  const statusMatches = (d) =>
    !status || (isReceipt ? receiptGroup(d) === status : isReturn ? returnStage(d) === status : d.status === status);
  const filtered = [
    ...waiting.filter((d) => (!status || status === 'WAITING') && matches(d)),
    ...docs.filter((d) => statusMatches(d) && matches(d))
  ];
  // Family members draft receipts and supplier returns; the backend enforces the same rule.
  const canCreate = owner || type === 'RECEIPT' || isReturn;
  // Phiếu nhập đang nhập dở: mở thẳng form để sửa số lượng rồi xác nhận, không qua màn chi tiết.
  const editableDraft = (d) => isReceipt && d.status === 'DRAFT' && (owner || d.created_by === account?.id);
  /**
   * Bấm một dòng: dòng "Chờ nhập hàng" → mở form lập phiếu nhập; nháp sửa được → mở form sửa; còn lại → mở chi tiết.
   */
  const openRow = (d) => (d._waiting ? setForm({ source: d }) : editableDraft(d) ? setForm({ document: d }) : setDetail(d.receipt_id));
  // Phiếu nhập chưa nhận gì vào kho (nháp, chờ xác nhận, chờ kiểm hàng chưa quét tem nào): hủy ngay ở danh sách.
  // Phiếu đang "Nhập kho" không còn nút Hủy phiếu ở danh sách.
  const closeForm = () => setForm(null);
  // Tab trạng thái (giá trị, nhãn, số phiếu) cho trang Nhập hàng và Trả hàng NCC; trang khác dùng ô chọn
  const statusTabs = isReceipt
    ? [
        ['ALL', 'Tất cả', waiting.length + docs.length],
        ['WAITING', 'Chờ nhập hàng', waiting.length + docs.filter((d) => receiptGroup(d) === 'WAITING').length],
        ['CHECKING', 'Nhập kho', docs.filter((d) => receiptGroup(d) === 'CHECKING').length],
        ['DONE', 'Hoàn tất', docs.filter((d) => receiptGroup(d) === 'DONE').length],
        ['CANCELLED', 'Đã hủy', docs.filter((d) => receiptGroup(d) === 'CANCELLED').length]
      ]
    : isReturn
      ? [
          ['ALL', 'Tất cả', docs.length],
          // Không có tab "Chờ duyệt" và "Từ chối"
          ...returnStages
            .filter(([value]) => !['PENDING_CONFIRMATION', 'REJECTED'].includes(value))
            .map(([value, label]) => [value, label, docs.filter((d) => returnStage(d) === value).length])
        ]
      : null;
  return (
    <>
      <Title
        title={type === 'PURCHASE_ORDER' ? 'Đơn đặt hàng' : type === 'RECEIPT' ? 'Nhập hàng' : 'Trả hàng nhà cung cấp'}
        subtitle={
          type === 'PURCHASE_ORDER'
            ? 'Đặt theo từng màu/size, theo dõi số đã giao và còn thiếu qua từng đợt.'
            : type === 'RECEIPT'
              ? undefined
              : 'Trả hàng cho nhà cung cấp theo phiếu nhập đã xác nhận: lập phiếu, xác nhận xuất trả (tồn giảm ngay), rồi theo dõi tiền nhà cung cấp trả.'
        }
        action={
          <Stack direction="row" spacing={1}>
            <BackToOrder to={backTo} />
            {canCreate && !isReceipt && (
              <Button variant="contained" onClick={() => setForm({})}>
                {isReturn ? 'Tạo phiếu trả' : `Tạo ${typeLabel[type].toLowerCase()}`}
              </Button>
            )}
          </Stack>
        }
      />
      <Metrics
        items={
          isReturn
            ? [
                ['Tổng số phiếu', docs.length, 'Phiếu trả hàng nhà cung cấp'],
                ['Chờ duyệt', docs.filter((d) => d.status === 'PENDING_CONFIRMATION').length, 'Cần chủ cửa hàng duyệt'],
                [
                  'Số lượng đã xuất trả',
                  docs.filter((d) => d.status === 'CONFIRMED').reduce((n, d) => n + totalQty(d), 0),
                  'Tổng số sản phẩm đã trả nhà cung cấp'
                ]
              ]
            : [
                ['Tổng số phiếu', docs.length, ''],
                isReceipt
                  ? [
                      'Chờ nhận / kiểm hàng',
                      waiting.length + docs.filter((d) => ['WAITING', 'CHECKING'].includes(receiptGroup(d))).length,
                      `${number(docs.filter((d) => d.status === 'APPROVED').length)} phiếu đang chờ quét tem`
                    ]
                  : ['Chờ xác nhận', docs.filter((d) => d.status === 'PENDING_CONFIRMATION').length, 'Cần chủ cửa hàng xử lý'],
                [
                  type === 'PURCHASE_ORDER' ? 'Còn thiếu' : 'Số lượng đã nhận',
                  docs
                    .filter((d) => d.status === 'CONFIRMED')
                    .reduce((n, d) => n + (type === 'PURCHASE_ORDER' ? totalQty(d) - handledQty(d) : totalQty(d)), 0),
                  type === 'PURCHASE_ORDER' ? 'Trên các đơn đặt đang mở' : 'Tính theo số thực nhận'
                ],
                ...(type === 'RECEIPT'
                  ? [
                      [
                        'Số lượng đã xác nhận trả',
                        docs.filter((d) => d.status === 'CONFIRMED').reduce((n, d) => n + handledQty(d), 0),
                        'Đã xác nhận xuất trả nhà cung cấp'
                      ]
                    ]
                  : [])
              ]
        }
      />
      {/* Nhập hàng / Trả hàng NCC: thanh trạng thái dạng tab phía trên (giống trang Đơn hàng online), kèm số phiếu mỗi trạng thái */}
      {statusTabs && (
        <Box sx={{ ...cardSx, p: 0.5, mb: 2, bgcolor: brand.surface, borderRadius: '12px' }}>
          <Tabs
            value={status || 'ALL'}
            onChange={(_, v) => setStatus(v === 'ALL' ? '' : v)}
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
            {statusTabs.map(([value, label, count]) => (
              <Tab
                key={value}
                value={value}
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
      )}
      <MainCard>
        <Stack direction={{ xs: 'column', sm: 'row' }} spacing={2} sx={{ mb: 2 }}>
          <TextField
            size="small"
            placeholder={isReturn ? 'Tìm mã phiếu trả, mã phiếu nhập, nhà cung cấp, người lập' : 'Tìm mã phiếu, nhà cung cấp, người lập'}
            value={search}
            onChange={(e) => setSearch(e.target.value)}
            sx={{ minWidth: 280, flex: 1 }}
            slotProps={{ htmlInput: { 'aria-label': 'Tìm phiếu' } }}
          />
          {/* Nhập hàng / Trả hàng NCC đã có thanh tab trạng thái phía trên nên không cần ô chọn này */}
          {!statusTabs && (
            <TextField
              size="small"
              select
              value={status}
              onChange={(e) => setStatus(e.target.value)}
              sx={{ minWidth: 180 }}
              slotProps={{ select: { displayEmpty: true, inputProps: { 'aria-label': 'Lọc trạng thái' } } }}
            >
              <MenuItem value="">Tất cả trạng thái</MenuItem>
              {isReceipt &&
                [
                  ['WAITING', 'Chờ nhập hàng'],
                  ['CHECKING', 'Nhập kho'],
                  ['RECEIVED', 'Đã nhận'],
                  ['CANCELLED', 'Đã hủy']
                ].map(([value, label]) => (
                  <MenuItem key={value} value={value}>
                    {label}
                  </MenuItem>
                ))}
              {isReturn &&
                returnStages.map(([value, label]) => (
                  <MenuItem key={value} value={value}>
                    {label}
                  </MenuItem>
                ))}
              {!isReceipt &&
                !isReturn &&
                [
                  'DRAFT',
                  'PENDING_CONFIRMATION',
                  ...(isReturn ? ['APPROVED'] : []),
                  'CONFIRMED',
                  'REJECTED',
                  'CANCELLED',
                  ...(type === 'PURCHASE_ORDER' ? ['CLOSED'] : [])
                ].map((s) => (
                  <MenuItem key={s} value={s}>
                    {statusText(s, type)}
                  </MenuItem>
                ))}
            </TextField>
          )}
        </Stack>
        <DataTable
          rows={filtered}
          onRow={openRow}
          columns={
            isReturn
              ? [
                  {
                    key: 'code',
                    label: 'Mã phiếu trả',
                    render: (d) => (
                      <Typography color="primary" variant="subtitle2">
                        {docCode(d)}
                      </Typography>
                    )
                  },
                  {
                    key: 'source',
                    label: 'Phiếu nhập gốc',
                    render: (d) =>
                      sourceOf(d) ? (
                        <MuiLink
                          component="button"
                          type="button"
                          onClick={(e) => {
                            e.stopPropagation();
                            setSourceView(d.source_receipt_id);
                          }}
                        >
                          {docCode(sourceOf(d))}
                        </MuiLink>
                      ) : (
                        '—'
                      )
                  },
                  { key: 'manufacturer_name', label: 'Nhà cung cấp' },
                  { key: 'receipt_date', label: 'Ngày lập', render: (d) => when(d.receipt_date) },
                  { key: 'quantity', label: 'Số lượng trả', align: 'right', render: (d) => number(totalQty(d)) },
                  { key: 'total', label: 'Tổng giá trị trả', align: 'right', render: (d) => money(d.total_amount) },
                  {
                    key: 'status',
                    label: 'Trạng thái',
                    render: (d) => {
                      const stage = returnStage(d);
                      const [, stageLabel, stageColor] = returnStages.find(([v]) => v === stage) || [stage, stage, 'default'];
                      // Tab Nháp: tên riêng cho phiếu người nhà (đã gửi / chưa gửi), như Đặt hàng và Nhập hàng
                      const label = returnDraftLabel(d, owner) || stageLabel;
                      const color = d.status === 'PENDING_CONFIRMATION' ? 'info' : stageColor;
                      return (
                        <>
                          {/* Cùng một độ rộng cho mọi trạng thái để các ô thẳng hàng; nhãn dài thì giãn theo chữ */}
                          <Chip size="small" color={color} label={label} sx={{ minWidth: 160 }} />
                          {['UNPAID', 'PARTIAL'].includes(stage) && (
                            <Typography variant="caption" color="text.secondary" component="div">
                              Còn nợ {money(d.unsettled_amount)}
                            </Typography>
                          )}
                        </>
                      );
                    }
                  }
                ]
              : [
                  {
                    key: 'code',
                    label: 'Mã phiếu',
                    render: (d) => (
                      <>
                        <Typography color="primary" variant="subtitle2">
                          {d._waiting ? 'Chưa lập phiếu' : docCode(d)}
                        </Typography>
                        {isReceipt && (d._waiting || sourceOf(d)) && (
                          <Typography variant="caption" color="text.secondary" component="div">
                            Từ {docCode(d._waiting ? d : sourceOf(d))}
                          </Typography>
                        )}
                      </>
                    )
                  },
                  { key: 'manufacturer_name', label: 'Nhà cung cấp' },
                  { key: 'receipt_date', label: 'Ngày lập', render: (d) => when(d.receipt_date) },
                  {
                    key: 'quantity',
                    label: 'Số lượng',
                    align: 'right',
                    render: (d) => number(d._waiting ? d._open : totalQty(d))
                  },
                  ...(type === 'PURCHASE_ORDER'
                    ? [
                        {
                          key: 'handled',
                          label: 'Đã nhận / Còn thiếu',
                          render: (d) => `${number(handledQty(d))} / ${number(totalQty(d) - handledQty(d))}`
                        }
                      ]
                    : []),
                  { key: 'total', label: 'Tổng tiền', align: 'right', render: (d) => money(d._waiting ? d._value : d.total_amount) },
                  {
                    key: 'status',
                    label: 'Trạng thái',
                    // Cách cột Tổng tiền ra một khoảng, nhãn trạng thái không dính vào số tiền
                    sx: { pl: 6 },
                    render: (d) =>
                      d._waiting ? (
                        <Stack direction="row" spacing={1} sx={{ alignItems: 'center', flexWrap: 'wrap' }}>
                          <Chip size="small" color="warning" label="Chờ nhập hàng" sx={STATUS_CHIP_SX} />
                          {/* Nút "Hủy đơn" nằm trong màn nhận hàng (bấm vào dòng), không để ngoài danh sách */}
                        </Stack>
                      ) : isReceipt ? (
                        <>
                          <Stack direction="row" spacing={1} sx={{ alignItems: 'center', flexWrap: 'wrap' }}>
                            <Chip
                              size="small"
                              // Nhãn "Xác nhận nhập hàng - family gửi" dài hơn: cho chip rộng theo chữ
                              sx={
                                (owner && d.status === 'APPROVED' && d.receive_request) || d.status === 'PENDING_CONFIRMATION'
                                  ? { ...STATUS_CHIP_SX, width: 'auto' }
                                  : STATUS_CHIP_SX
                              }
                              color={
                                d.status === 'PENDING_CONFIRMATION'
                                  ? 'info'
                                  : d.status === 'DRAFT'
                                    ? 'default'
                                    : owner && d.status === 'APPROVED' && d.receive_request
                                      ? 'warning'
                                      : { WAITING: 'warning', CHECKING: 'info', DONE: 'success', CANCELLED: 'default' }[receiptGroup(d)]
                              }
                              // Nháp - chưa gửi / Nháp - đã gửi (người nhà), Nháp (chủ cửa hàng tự lập);
                              // chủ cửa hàng: phiếu người nhà đã xếp kệ và gửi = "Xác nhận nhập hàng - family gửi"
                              label={
                                owner && d.status === 'APPROVED' && d.receive_request
                                  ? 'Xác nhận nhập hàng - family gửi'
                                  : draftLabel(d)
                                    ? draftLabel(d, owner)
                                    : { WAITING: 'Chờ nhập hàng', CHECKING: 'Nhập kho', DONE: 'Hoàn tất', CANCELLED: 'Đã hủy' }[
                                        receiptGroup(d)
                                      ]
                              }
                            />
                            {/* Nút "Hủy phiếu" chỉ để trong chi tiết phiếu, không để ngoài danh sách */}
                          </Stack>
                          {d.status === 'APPROVED' && (
                            <Typography variant="caption" color="text.secondary" component="div">
                              Đã quét {number(d.items.reduce((n, i) => n + Number(i.scanned_quantity || 0), 0))} / {number(totalQty(d))}
                            </Typography>
                          )}
                        </>
                      ) : (
                        <Status value={d.status} type={type} />
                      )
                  }
                ]
          }
        />
      </MainCard>
      {!owner && (
        <FlashAlert severity="info" sx={{ mt: 2 }}>
          Bạn lập phiếu rồi gửi chủ cửa hàng duyệt.
        </FlashAlert>
      )}
      {sourceView && <DocumentDetail id={sourceView} readOnly onClose={() => setSourceView(null)} />}
      {detail && (
        <DocumentDetail
          id={detail}
          backTo={backTo}
          onClose={() => setDetail(null)}
          onEdit={(d) => {
            setDetail(null);
            setForm({ document: d });
          }}
          onAction={(doc, kind) => setAction({ doc, kind })}
        />
      )}
      {form && canCreate && (
        <DocumentForm
          key={`${type}-${form.document?.receipt_id || (form.source ? `from-${form.source.receipt_id}` : 'new')}`}
          type={type}
          document={form.document}
          source={form.source}
          // Màn nhận hàng chỉ nhận / xác nhận; muốn hủy đơn đặt thì vào trang Đặt hàng
          onClose={closeForm}
        />
      )}
      {action && <DocumentAction action={action} onClose={() => setAction(null)} />}
    </>
  );
}
