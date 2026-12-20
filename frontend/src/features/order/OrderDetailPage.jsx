import { useRef, useState, useEffect } from 'react';
import { Navigate, useLocation, useNavigate, useParams, useSearchParams } from 'react-router-dom';
import useSWR, { useSWRConfig } from 'swr';
import {
  Alert,
  Box,
  Button,
  CircularProgress,
  Dialog,
  DialogActions,
  DialogContent,
  DialogTitle,
  FormControlLabel,
  Radio,
  RadioGroup,
  Step,
  StepLabel,
  Stepper,
  Table,
  TableBody,
  TableCell,
  TableHead,
  TableRow,
  TextField,
  Typography
} from '@mui/material';
import { CheckCircleOutlined, QrcodeOutlined, ReloadOutlined, RollbackOutlined, ShoppingOutlined } from '@ant-design/icons';
import { Stack } from 'features/account/components/Flex';
import { useCrumbs } from 'layouts/crumbs';
import { useAuth } from 'features/auth/AuthProvider';
import { STORE_NAME } from 'features/account/constants';
import { formatLogDate, formatTime } from 'features/account/format';
import { brand, cardSx } from 'features/account/tokens';
import { OutlineButton } from 'features/account/components/Brand';
import { StatusPill } from 'features/account/components/Chips';
import { bodyCellSx, headCellSx, NoticeBox, PageHeader } from 'features/account/components/Blocks';
import { PAGE_TYPE } from 'themes/pageType';
import { FINAL_STATUSES, LIVE_INTERVAL, LIVE_SWR, ordersApi, refreshAllOrders, submitOrderAction } from './api';
import { CUSTOMER_ACTIONS, OWNER_ACTIONS, actionDoneMessage, carrierLabel, ownerDetailActions } from './orderActions';
import { useToast } from 'features/account/components/Toast';
import AddressNotFoundDialog, { ADDRESS_NOT_FOUND, INVALID_ADDRESS_REASON } from './AddressNotFoundDialog';
import DeliveryChoice from './DeliveryChoice';
import { ghnReady } from './GhnAddressFields';
import { RETURN_STATUS, customerActionsFor, formatVnd, orderStatusMeta, orderPaymentMeta, paymentMethodLabel, shipmentStatusLabel, withinReturnWindow } from './constants';
import PayOSPaymentModal from './components/PayOSPaymentModal';
import RefundAccountForm, {
  initialRefundAccount,
  isLikelyIntermediaryAccount,
  isUsableRefundAccount,
  validateRefundAccount
} from './components/RefundAccountForm';
import { generateVietQrUrl } from 'utils/vietqr';
import { post } from 'services/http';
import ShippingReceiptPanel from 'features/returns/ShippingReceiptPanel';

// Giá trị radio "Lý do khác" trong hộp thoại thao tác có danh sách lý do
const OTHER_REASON = '__OTHER__';

// "Vietcombank · 0123456789 · NGUYEN VAN A"
const accountText = (a) => [a?.bankName || a?.bankBin, a?.accountNumber, a?.accountName].filter(Boolean).join(' · ');

/** Owner: nhập giúp / sửa tài khoản nhận hoàn của khách (khi khách báo qua điện thoại). */
function OwnerRefundAccount({ order, onSave }) {
  const [open, setOpen] = useState(false);
  const [form, setForm] = useState(() => initialRefundAccount(order.refundAccount || order.payerAccount));
  const [saving, setSaving] = useState(false);
  const [error, setError] = useState('');

  const save = async () => {
    const problem = validateRefundAccount(form);
    if (problem) {
      setError(problem);
      return;
    }
    setSaving(true);
    setError('');
    try {
      await onSave(form);
      setOpen(false);
    } catch (e) {
      setError(e.message || 'Không lưu được tài khoản nhận tiền hoàn.');
    } finally {
      setSaving(false);
    }
  };

  const usableRefund = isUsableRefundAccount(order.refundAccount);

  if (!open) {
    return (
      <Button size="small" onClick={() => setOpen(true)} sx={{ mt: 1, textTransform: 'none', fontWeight: 600 }}>
        {usableRefund ? 'Sửa tài khoản nhận hoàn' : 'Nhập tài khoản nhận hoàn của khách'}
      </Button>
    );
  }
  return (
    <Box sx={{ mt: 1.5, p: 2, border: `1px solid ${brand.line}`, borderRadius: 2 }}>
      <RefundAccountForm value={form} onChange={setForm} disabled={saving} />
      {error && (
        <Typography color="error" variant="body2" sx={{ mt: 1 }}>
          {error}
        </Typography>
      )}
      <Box sx={{ display: 'flex', justifyContent: 'flex-end', gap: 1, mt: 1.5 }}>
        <Button size="small" disabled={saving} onClick={() => setOpen(false)}>
          Hủy
        </Button>
        <Button size="small" variant="contained" disableElevation disabled={saving} onClick={save}>
          {saving ? 'Đang lưu…' : 'Lưu và tạo mã QR'}
        </Button>
      </Box>
    </Box>
  );
}

/**
 * Khách: tài khoản nhận tiền hoàn khi đơn đang "Chờ hoàn tiền". Trên trang chỉ một dòng + nút;
 * form nhập mở trong hộp thoại (cùng kiểu hộp "Hủy đơn") để trang gọn.
 */
function CustomerRefundBox({ order, onSave }) {
  const [open, setOpen] = useState(false);
  const [form, setForm] = useState(() => initialRefundAccount(order.refundAccount || order.payerAccount));
  const [saving, setSaving] = useState(false);
  const [error, setError] = useState('');

  const openDialog = () => {
    setForm(initialRefundAccount(order.refundAccount || order.payerAccount));
    setError('');
    setOpen(true);
  };

  const save = async () => {
    const problem = validateRefundAccount(form);
    if (problem) {
      setError(problem);
      return;
    }
    setSaving(true);
    setError('');
    try {
      await onSave(form);
      setOpen(false);
    } catch (e) {
      setError(e.message || 'Không lưu được tài khoản nhận tiền hoàn.');
    } finally {
      setSaving(false);
    }
  };

  const usableRefund = isUsableRefundAccount(order.refundAccount);
  const hasBlockedRefund = Boolean(order.refundAccount?.accountNumber) && !usableRefund;

  return (
    <>
      <Box sx={{ mt: 1, fontSize: 14, color: C.muted }}>
        {usableRefund ? (
          <>
            Nhận tiền hoàn vào: <strong>{accountText(order.refundAccount)}</strong>
          </>
        ) : hasBlockedRefund ? (
          'Tài khoản ghi nhận trước đó là tài khoản trung gian (không có tên người nhận). Vui lòng nhập STK ngân hàng cá nhân của bạn.'
        ) : (
          'Bạn chưa gửi tài khoản nhận tiền hoàn.'
        )}{' '}
        <Button size="small" onClick={openDialog} sx={{ textTransform: 'none', fontWeight: 700, color: C.accent }}>
          {usableRefund ? 'Sửa' : 'Nhập tài khoản'}
        </Button>
      </Box>

      <Dialog
        open={open}
        onClose={() => !saving && setOpen(false)}
        fullWidth
        maxWidth="xs"
        slotProps={{
          paper: {
            sx: {
              ...storeDialogPaperSx,
              ...storeInputsSx,
              '& .MuiButton-root': { borderRadius: '14px', fontFamily: SANS, textTransform: 'none', fontWeight: 700 }
            }
          }
        }}
      >
        <DialogTitle>Tài khoản nhận tiền hoàn</DialogTitle>
        <DialogContent>
          <Typography variant="body2" sx={{ color: C.muted, mb: 2 }}>
            Cửa hàng sẽ chuyển trả {formatVnd(order.totalAmount)} vào tài khoản này.
          </Typography>
          <RefundAccountForm
            value={form}
            onChange={setForm}
            disabled={saving}
            prefilled={!isUsableRefundAccount(order.refundAccount) && isUsableRefundAccount(order.payerAccount)}
          />
          {error && (
            <Typography color="error" variant="body2" sx={{ mt: 1 }}>
              {error}
            </Typography>
          )}
        </DialogContent>
        <DialogActions sx={{ px: 3, pb: 2 }}>
          <Button disabled={saving} onClick={() => setOpen(false)}>
            Quay lại
          </Button>
          <Button variant="contained" disableElevation disabled={saving} onClick={save}>
            {saving ? 'Đang lưu…' : 'Gửi tài khoản'}
          </Button>
        </DialogActions>
      </Dialog>
    </>
  );
}
import { DeliveryProofDialog, DeliveryProofView, useDeliveryProofRequired } from './components/DeliveryProof';
import {
  C,
  SANS,
  SERIF,
  StatusText,
  StoreThumb,
  dangerBtnSx,
  eyebrowSx as storeEyebrowSx,
  pageTitleSx,
  panelSx,
  panelTitleSx,
  storeBtnSx,
  storeDialogPaperSx,
  storeInputsSx
} from './storeStyle';
import { StoreCrumb } from 'features/account/components/StoreAccount';

// "dd/mm/yyyy · hh:mm:ss"; chưa có thời điểm thì null
const dateTime = (value) => (value ? `${formatLogDate(value)} · ${formatTime(value)}` : null);

// Các bước khách thấy trên thanh tiến trình, và số bước đã xong theo trạng thái đơn
const STEP_LABELS = ['Đặt hàng', 'Xác nhận', 'Vận chuyển', 'Đã giao', 'Hoàn thành'];
const COMPLETED_STEPS = { AWAITING_PAYMENT: 0, PENDING_CONFIRMATION: 1, AWAITING_PICKUP: 2, SHIPPING: 3, DELIVERED: 4, COMPLETED: 5 };
const CLOSED = ['CANCELLED', 'REJECTED', 'EXPIRED'];
// Đã trả tiền hoặc đã sang hoàn tiền (huỷ / trả hàng): không hiện nút thanh toán, không tự kiểm tra PayOS nữa
// (trước đây chỉ so với PAID nên đơn đã hoàn tiền bị PayOS ghi đè lại thành "Đã thanh toán")
const SETTLED_PAYMENT = ['PAID', 'REFUND_PENDING', 'PARTIALLY_REFUNDED', 'REFUNDED'];
const isSettledPayment = (status) => SETTLED_PAYMENT.includes(status);

// Nhãn của bước đang chờ, để khách không hiểu nhầm là bước đó đã xong
const CURRENT_STEP_LABEL = {
  AWAITING_PAYMENT: 'Chờ thanh toán',
  PENDING_CONFIRMATION: 'Chờ xác nhận',
  AWAITING_PICKUP: 'Chờ lấy hàng',
  SHIPPING: 'Đang giao',
  DELIVERED: 'Chờ hoàn tất'
};

// Câu hướng dẫn cho khách theo trạng thái đơn
function customerHint(order) {
  // Đơn đã có yêu cầu trả hàng: hướng dẫn theo trạng thái trả hàng (giống dòng trạng thái ở danh sách đơn)
  if (order.returnStatus && RETURN_STATUS[order.returnStatus]) return RETURN_STATUS[order.returnStatus].hint;
  const self = order.shipment?.carrier === 'SELF';
  switch (order.orderStatus) {
    case 'AWAITING_PAYMENT':
      return 'Vui lòng thanh toán để cửa hàng xử lý đơn hàng.';
    case 'PENDING_CONFIRMATION':
      return 'Cửa hàng đang xem xét đơn hàng của bạn.';
    case 'AWAITING_PICKUP':
      return order.shipment?.trackingNumber ? 'Cửa hàng đã gửi đơn cho đơn vị vận chuyển, đang chờ đến lấy hàng.' : 'Cửa hàng đang chuẩn bị hàng.';
    case 'SHIPPING':
      return self ? 'Cửa hàng đang giao hàng đến bạn.' : 'Đơn vị vận chuyển đang giao hàng đến bạn.';
    case 'DELIVERED':
      return 'Nếu đã nhận đủ hàng, hãy bấm "Đã nhận hàng". Đơn sẽ tự hoàn tất sau 3 ngày kể từ khi giao.';
    case 'COMPLETED':
      return `Cảm ơn bạn đã mua hàng tại ${STORE_NAME}.`;
    default:
      return null;
  }
}

// Các khối hiển thị nhỏ của giao diện quản trị: khung có tiêu đề, dòng thông tin, dòng tiền, hàng nút thao tác
function Section({ title, children }) {
  return (
    <Box sx={{ ...cardSx, p: 3 }}>
      <Typography variant="subtitle1" sx={{ fontWeight: 700, color: brand.ink, mb: 1.5 }}>
        {title}
      </Typography>
      {children}
    </Box>
  );
}

function Info({ label, children }) {
  return (
    <Stack direction="row" justifyContent="space-between" spacing={2} sx={{ py: 0.9 }}>
      <Typography variant="body1" sx={{ color: brand.muted, flexShrink: 0 }}>
        {label}
      </Typography>
      <Typography variant="body1" component="div" sx={{ color: brand.ink, textAlign: 'right', wordBreak: 'break-word' }}>
        {children ?? '—'}
      </Typography>
    </Stack>
  );
}

function Amount({ label, value, negative = false, strong = false }) {
  return (
    <Stack direction="row" justifyContent="space-between" alignItems="baseline" sx={{ py: 0.75 }}>
      <Typography variant="body1" sx={{ color: strong ? brand.ink : brand.muted, fontWeight: strong ? 700 : 400 }}>
        {label}
      </Typography>
      <Typography variant="body1" sx={{ color: brand.ink, fontWeight: strong ? 700 : 500, fontSize: strong ? 22 : undefined }}>
        {negative ? '− ' : ''}
        {formatVnd(value)}
      </Typography>
    </Stack>
  );
}

function ActionButtons({ actions, busy, onAction }) {
  return actions.map((action) =>
    action.primary ? (
      <Button key={action.to} variant="contained" disableElevation disabled={busy || action.disabled} title={action.hint} onClick={() => onAction(action)}>
        {action.label}
      </Button>
    ) : (
      <OutlineButton key={action.to} disabled={busy} onClick={() => onAction(action)}>
        {action.label}
      </OutlineButton>
    )
  );
}

/* ------------------------------------------------------------------ Khách hàng (giao diện cửa hàng) */

// Khung có tiêu đề và dòng thông tin theo giao diện cửa hàng
function StorePanel({ title, children, sx }) {
  return (
    <Box component="section" sx={{ ...panelSx, p: { xs: 2.5, sm: 3.5 }, ...sx }}>
      <Box component="h2" sx={panelTitleSx}>
        {title}
      </Box>
      {children}
    </Box>
  );
}

function StoreRow({ label, children, strong = false }) {
  return (
    <Box sx={{ display: 'flex', justifyContent: 'space-between', alignItems: 'baseline', gap: 2, py: 0.9, fontSize: 14 }}>
      <Box component="span" sx={{ color: strong ? C.ink : C.muted, fontWeight: strong ? 600 : 400, flexShrink: 0 }}>
        {label}
      </Box>
      <Box component="span" sx={{ textAlign: 'right', wordBreak: 'break-word', ...(strong ? { fontFamily: SERIF, fontSize: 26 } : {}) }}>
        {children ?? '—'}
      </Box>
    </Box>
  );
}

// Chi tiết đơn phía khách: thanh tiến trình, thanh toán, hủy đơn, đã nhận hàng, mua lại, trả hàng
function CustomerView({ order, status, actions, busy, onAction, actionError, onPayNow, payLoading, payError, onOpenReturn, back, onSaveRefund }) {
  const payment = orderPaymentMeta(order);
  const closed = CLOSED.includes(order.orderStatus);
  const completed = COMPLETED_STEPS[order.orderStatus] ?? 0;
  const shipment = order.shipment;
  const times = [order.orderDate, order.confirmedAt, shipment?.pickedUpAt, shipment?.deliveredAt, null];
  const hint = customerHint(order);
  const returnMeta = order.returnStatus ? RETURN_STATUS[order.returnStatus] ?? { label: order.returnStatus, tone: 'neutral' } : null;
  // Chỉ được yêu cầu trả hàng trong 3 ngày kể từ lúc giao thành công
  const canReturn = withinReturnWindow(order);
  const canPay = order.paymentMethod === 'ONLINE' && !isSettledPayment(order.paymentStatus) && !closed;

  // Mua lại: thêm lại các sản phẩm của đơn vào giỏ (đúng biến thể, số lượng) rồi mở giỏ (giống nút ở danh sách đơn)
  const navigate = useNavigate();
  const [rebuying, setRebuying] = useState(false);
  const [rebuyError, setRebuyError] = useState('');
  const rebuyLines = (order.lines ?? []).filter((line) => line.detailId);
  const canRebuy = rebuyLines.length > 0 && (order.orderStatus === 'COMPLETED' || closed);
  const rebuy = async () => {
    setRebuying(true);
    setRebuyError('');
    let added = 0;
    const failed = [];
    for (const line of rebuyLines) {
      try {
        await post('/cart/items', { detailId: line.detailId, quantity: line.quantity });
        added += 1;
      } catch (e) {
        failed.push(`${line.productName}: ${e.message || 'không thêm được'}`);
      }
    }
    setRebuying(false);
    if (added) window.dispatchEvent(new Event('thors:cart-changed'));
    // Có sản phẩm không thêm được (hết hàng, ngừng bán...): ở lại báo rõ cho khách đọc
    if (failed.length) {
      setRebuyError(`${added ? `Đã thêm ${added} sản phẩm vào giỏ, còn` : 'Không thêm được'} ${failed.length} sản phẩm. ${failed.join('; ')}`);
      return;
    }
    // Mở giỏ, đưa các sản phẩm vừa mua lại lên đầu danh sách và tick sẵn
    navigate('/cart', { state: { rebuy: rebuyLines.map((line) => line.detailId) } });
  };

  return (
    <Box>
      {/* Đầu trang: quay lại, mã đơn, trạng thái */}
      <StoreCrumb back={{ to: back.to, label: 'Đơn hàng của tôi', icon: <ShoppingOutlined /> }} current={`Đơn hàng #${order.orderNumber}`} />
      <Box sx={{ display: 'flex', justifyContent: 'space-between', alignItems: 'flex-end', flexWrap: 'wrap', gap: 2, mb: { xs: 4, sm: 5 } }}>
        <Box>
          <Box component="p" sx={{ ...storeEyebrowSx, mb: 1.5 }}>
            Đặt lúc {dateTime(order.orderDate) ?? '—'}
          </Box>
          <Box component="h1" sx={pageTitleSx}>
            Đơn hàng #{order.orderNumber}
          </Box>
        </Box>
        <Box sx={{ display: 'flex', flexDirection: 'column', alignItems: { xs: 'flex-start', sm: 'flex-end' }, gap: 0.75 }}>
          <StatusText tone={status.tone} label={status.label} sx={{ fontSize: 13 }} />
          {/* Trạng thái trả hàng (nếu có), cùng chữ với danh sách đơn */}
          {returnMeta && <StatusText tone={returnMeta.tone} label={returnMeta.label} sx={{ fontSize: 11, whiteSpace: 'normal', textAlign: { sm: 'right' } }} />}
        </Box>
      </Box>

      {/* Tiến trình đơn */}
      <Box sx={{ bgcolor: C.sand, px: { xs: 2, md: 6 }, py: { xs: 4, sm: 5 }, mb: 3 }}>
        {closed ? (
          <Box sx={{ textAlign: 'center' }}>
            <Box sx={{ fontFamily: SERIF, fontSize: { xs: 24, sm: 30 }, color: C.accent }}>
              {status.label}
              {order.cancelledAt ? ` · ${dateTime(order.cancelledAt)}` : ''}
            </Box>
            {order.cancelReason && (
              <Box component="p" sx={{ m: 0, mt: 1, fontSize: 15, color: C.muted }}>
                Lý do: {order.cancelReason}
              </Box>
            )}
            {/* Đơn đã thanh toán online rồi bị hủy: cửa hàng hoàn tiền thủ công */}
            {order.paymentStatus === 'REFUND_PENDING' && (
              <>
                <Box component="p" sx={{ m: 0, mt: 1.5, fontSize: 15, fontWeight: 600, color: C.ink }}>
                  Cửa hàng sẽ hoàn {formatVnd(order.totalAmount)} cho bạn.
                </Box>
                <CustomerRefundBox order={order} onSave={onSaveRefund} />
              </>
            )}
            {order.paymentStatus === 'REFUNDED' && (
              <Box component="p" sx={{ m: 0, mt: 1.5, fontSize: 15, fontWeight: 600, color: '#15803d' }}>
                Đã hoàn {formatVnd(order.totalAmount)} cho bạn.
              </Box>
            )}
          </Box>
        ) : (
          <>
            <Stepper
              alternativeLabel
              activeStep={completed}
              sx={{
                // Bước đã xong màu đen, bước đang chờ màu đỏ rượu, bước chưa tới màu nhạt
                '& .MuiStepIcon-root': { color: '#D9D3CA' },
                '& .MuiStepIcon-root.Mui-completed': { color: C.ink },
                '& .MuiStepIcon-root.Mui-active': { color: C.accent },
                '& .MuiStepLabel-label': { fontFamily: SANS, fontSize: 13, color: C.muted },
                '& .MuiStepLabel-label.Mui-completed': { color: C.ink, fontWeight: 500 },
                '& .MuiStepLabel-label.Mui-active': { color: C.accent, fontWeight: 600 },
                '& .MuiStepConnector-line': { borderColor: '#CFC8BD' }
              }}
            >
              {STEP_LABELS.map((label, index) => (
                <Step key={label} completed={index < completed}>
                  <StepLabel
                    optional={
                      times[index] ? (
                        <Box component="span" sx={{ display: 'block', fontSize: 12, color: C.muted, mt: 0.25 }}>
                          {dateTime(times[index])}
                        </Box>
                      ) : null
                    }
                  >
                    {index === completed && CURRENT_STEP_LABEL[order.orderStatus] ? CURRENT_STEP_LABEL[order.orderStatus] : label}
                  </StepLabel>
                </Step>
              ))}
            </Stepper>
            {hint && (
              <Box component="p" sx={{ m: 0, mt: 4, fontSize: 14, color: C.muted, textAlign: 'center' }}>
                {hint}
              </Box>
            )}
          </>
        )}
      </Box>

      {/* Trái: sản phẩm, địa chỉ + thanh toán, minh chứng giao hàng. Phải: tóm tắt tiền + các nút (dính khi cuộn) */}
      <Box sx={{ display: 'grid', gridTemplateColumns: { xs: '1fr', md: 'minmax(0, 7fr) minmax(0, 5fr)' }, gap: 3, alignItems: 'start' }}>
        <Box sx={{ display: 'grid', gap: 3, minWidth: 0 }}>
          {/* Sản phẩm trong đơn */}
          <StorePanel title={`Sản phẩm (${order.lines.length})`}>
            {order.lines.map((line, index) => (
              <Box key={line.orderItemId} sx={{ display: 'flex', gap: { xs: 1.5, sm: 2.5 }, pb: index === order.lines.length - 1 ? 0 : 2.5, borderTop: index > 0 ? `1px solid ${C.line}` : 'none', pt: index === 0 ? 0 : 2.5 }}>
                <StoreThumb src={line.imageUrl} name={line.productName} width={88} />
                <Box sx={{ flex: 1, minWidth: 0 }}>
                  <Box sx={{ fontSize: 15, fontWeight: 500, lineHeight: 1.4 }}>{line.productName}</Box>
                  <Box sx={{ fontSize: 13, color: C.muted, mt: 0.75 }}>{[line.size, line.color].filter(Boolean).join(' · ') || '—'}</Box>
                  <Box sx={{ fontSize: 13, color: C.muted, mt: 0.5 }}>Số lượng: {line.quantity}</Box>
                </Box>
                <Box sx={{ fontSize: 15, fontWeight: 600, whiteSpace: 'nowrap' }}>{formatVnd(line.lineTotal)}</Box>
              </Box>
            ))}
          </StorePanel>

          {/* Trả hàng đã được duyệt: khách báo mã vận đơn, tiền cước, ảnh biên lai cước */}
          <ShippingReceiptPanel order={order} />

          {/* Địa chỉ nhận hàng + Thanh toán: hai thẻ ngắn đặt cạnh nhau */}
          <Box sx={{ display: 'grid', gridTemplateColumns: { xs: '1fr', sm: 'repeat(2, minmax(0, 1fr))' }, gap: 3, alignItems: 'stretch' }}>
            <StorePanel title="Địa chỉ nhận hàng">
              <Box sx={{ fontSize: 15, fontWeight: 600 }}>{order.deliveryName || '—'}</Box>
              <Box sx={{ fontSize: 14, color: C.muted, mt: 0.5 }}>{order.deliveryPhone || '—'}</Box>
              <Box sx={{ fontSize: 14, mt: 1.25, lineHeight: 1.6, whiteSpace: 'pre-line' }}>{order.deliveryAddress || '—'}</Box>
            </StorePanel>

            <StorePanel title="Thanh toán">
              <StoreRow label="Phương thức">{paymentMethodLabel(order.paymentMethod)}</StoreRow>
              <StoreRow label="Trạng thái">
                <StatusText tone={payment.tone} label={payment.label} />
              </StoreRow>
              {order.orderStatus === 'AWAITING_PAYMENT' && order.paymentExpiresAt && <StoreRow label="Hạn thanh toán">{dateTime(order.paymentExpiresAt)}</StoreRow>}
              {canPay && (
                <Box sx={{ mt: 2 }}>
                  {payError && (
                    <Alert severity="error" sx={{ mb: 1.5, borderRadius: '14px', fontSize: 13 }}>
                      {payError}
                    </Alert>
                  )}
                  <Box component="button" type="button" disabled={payLoading} onClick={onPayNow} sx={{ ...storeBtnSx('dark'), width: '100%' }}>
                    {payLoading ? <CircularProgress size={14} color="inherit" /> : <QrcodeOutlined />}
                    {payLoading ? 'ĐANG TẠO MÃ…' : 'THANH TOÁN QUA VIETQR'}
                  </Box>
                </Box>
              )}
            </StorePanel>
          </Box>

          {/* Ảnh người giao chụp lúc giao hàng */}
          <DeliveryProofView order={order} render={(content) => <StorePanel title="Minh chứng giao hàng">{content}</StorePanel>} />
        </Box>

        <Box sx={{ display: 'grid', gap: 3, position: { md: 'sticky' }, top: { md: 128 } }}>
          {/* Tổng tiền */}
          <StorePanel title="Tóm tắt đơn hàng">
            <StoreRow label="Tổng tiền hàng">{formatVnd(order.itemsAmount)}</StoreRow>
            {order.discountAmount > 0 && (
              <StoreRow label={order.promotionName ? `Khuyến mãi · ${order.promotionName}` : 'Giảm giá'}>− {formatVnd(order.discountAmount)}</StoreRow>
            )}
            <StoreRow label="Phí vận chuyển">{formatVnd(order.shippingFee)}</StoreRow>
            <Box sx={{ borderTop: `1px solid ${C.line}`, mt: 1.5, pt: 1.5 }}>
              <StoreRow label="Thành tiền" strong>
                {formatVnd(order.totalAmount)}
              </StoreRow>
            </Box>

            {/* Thao tác của khách: nằm ngay dưới tổng tiền */}
            {(actions.length > 0 || canReturn || canRebuy) && (
              <Box sx={{ display: 'flex', flexDirection: 'column', gap: 1.25, mt: 3 }}>
                {actions
                  .filter((action) => action.primary)
                  .map((action) => (
                    <Box key={action.to} component="button" type="button" disabled={busy} onClick={() => onAction(action)} sx={{ ...storeBtnSx('dark'), width: '100%' }}>
                      {action.label.toUpperCase()}
                    </Box>
                  ))}
                {canReturn && (
                  <Box component="button" type="button" onClick={onOpenReturn} sx={{ ...storeBtnSx('outline'), width: '100%' }}>
                    <RollbackOutlined /> YÊU CẦU TRẢ HÀNG / HOÀN TIỀN
                  </Box>
                )}
                {/* Mua lại: đơn đã hoàn thành hoặc đã hủy / bị từ chối / hết hạn -> thêm lại vào giỏ */}
                {canRebuy && (
                  <Box
                    component="button"
                    type="button"
                    disabled={busy || rebuying}
                    onClick={rebuy}
                    sx={{ ...storeBtnSx(actions.some((action) => action.primary) ? 'outline' : 'dark'), width: '100%' }}
                  >
                    {rebuying ? <CircularProgress size={14} color="inherit" /> : <ReloadOutlined />}
                    {rebuying ? 'ĐANG THÊM VÀO GIỎ…' : 'MUA LẠI'}
                  </Box>
                )}
                {actions
                  .filter((action) => !action.primary)
                  .map((action) => (
                    <Box key={action.to} component="button" type="button" disabled={busy} onClick={() => onAction(action)} sx={{ ...dangerBtnSx, width: '100%' }}>
                      {action.label.toUpperCase()}
                    </Box>
                  ))}
              </Box>
            )}
            {(actionError || rebuyError) && (
              <Box component="p" role="alert" sx={{ m: 0, mt: 1.5, fontSize: 14, color: C.accent }}>
                {actionError || rebuyError}
              </Box>
            )}
          </StorePanel>
        </Box>
      </Box>
    </Box>
  );
}

/* ------------------------------------------------------------------ Chủ shop và người xử lý đơn */

// Chi tiết đơn phía cửa hàng: thông tin khách, xử lý đơn, kiểm tra thanh toán, hoàn tiền
function StaffView({
  order,
  status,
  actions,
  busy,
  onAction,
  actionError,
  back,
  payLoading,
  payError,
  onCheckPayOS,
  payChecking,
  payCheckMsg,
  onConfirmPaid,
  confirmPaidBusy,
  onMarkRefunded,
  refundBusy,
  canRefund,
  onSaveRefund
}) {
  const payment = orderPaymentMeta(order);
  const staffView = Boolean(order.customer);
  const shipment = order.shipment;

  return (
    <>
      <PageHeader
        title={`Đơn hàng ${order.orderNumber}`}
        subtitle={`Đặt lúc ${dateTime(order.orderDate) ?? '—'}`}
        action={
          <Stack direction="row" spacing={1.5} alignItems="center" sx={{ flexWrap: 'wrap', justifyContent: 'flex-end' }}>
            <StatusPill tone={status.tone} label={status.label} />
            <ActionButtons actions={actions} busy={busy} onAction={onAction} />
          </Stack>
        }
      />

      {actionError && (
        <Typography color="error" variant="body2" sx={{ mb: 1.5, textAlign: 'right' }}>
          {actionError}
        </Typography>
      )}

      <Box sx={{ display: 'grid', gap: 3 }}>
        {/* Hàng trên: giao hàng, thanh toán và xử lý, vận chuyển */}
        <Box
          sx={{
            display: 'grid',
            gap: 3,
            alignItems: 'stretch',
            gridTemplateColumns: { xs: '1fr', md: 'repeat(2, minmax(0, 1fr))', lg: shipment ? 'repeat(3, minmax(0, 1fr))' : 'repeat(2, minmax(0, 1fr))' }
          }}
        >
          <Section title="Giao hàng">
            <Info label="Người nhận">{order.deliveryName}</Info>
            <Info label="Điện thoại">{order.deliveryPhone}</Info>
            <Info label="Địa chỉ">{order.deliveryAddress}</Info>
            {staffView && (
              <Info label="Tài khoản">
                {order.customer.fullName} · {order.customer.email}
              </Info>
            )}
          </Section>

          <Section title="Thanh toán và xử lý">
            <Info label="Phương thức">{paymentMethodLabel(order.paymentMethod)}</Info>
            <Info label="Trạng thái">
              <StatusPill tone={payment.tone} label={payment.label} />
            </Info>
            {order.orderStatus === 'AWAITING_PAYMENT' && order.paymentExpiresAt && <Info label="Hạn thanh toán">{dateTime(order.paymentExpiresAt)}</Info>}
            {/* Đã thanh toán online nhưng bị hủy / từ chối: chủ shop chuyển khoản trả lại rồi xác nhận */}
            {order.paymentStatus === 'REFUND_PENDING' && (() => {
              const refundReady = isUsableRefundAccount(order.refundAccount);
              const blockedIntermediary = Boolean(order.refundAccount?.accountNumber) && !refundReady;
              const intermediaryPayer = !order.refundAccount && isLikelyIntermediaryAccount(order.payerAccount);
              return (
                <Alert
                  severity={blockedIntermediary ? 'error' : 'warning'}
                  sx={{ mt: 1.5, fontSize: 13 }}
                  action={
                    canRefund &&
                    refundReady && (
                      <Button
                        color="inherit"
                        size="small"
                        disabled={refundBusy}
                        onClick={onMarkRefunded}
                        sx={{ fontWeight: 700, textTransform: 'none', whiteSpace: 'nowrap' }}
                      >
                        {refundBusy ? 'Đang lưu…' : 'Đã hoàn tiền'}
                      </Button>
                    )
                  }
                >
                  Cần hoàn <strong>{formatVnd(order.totalAmount)}</strong> cho khách.{' '}
                  {refundReady
                    ? 'Quét mã VietQR bên dưới bằng app ngân hàng để chuyển trả, rồi bấm "Đã hoàn tiền".'
                    : blockedIntermediary || intermediaryPayer
                      ? `Khách thanh toán qua ví điện tử (như MoMo/ZaloPay) nên STK PayOS trả về chỉ là tài khoản trung gian, không dùng để hoàn tiền trực tiếp được. Hãy gọi/nhắn khách (${order.deliveryPhone || 'SĐT trong đơn'}) xin STK ngân hàng cá nhân rồi nhập bên dưới.`
                      : `Chưa có tài khoản nhận hoàn: chờ khách nhập trong chi tiết đơn, hoặc gọi khách (${order.deliveryPhone || 'SĐT trong đơn'}) rồi nhập giúp bên dưới.`}
                </Alert>
              );
            })()}
            {/* Owner nhập / sửa tài khoản nhận hoàn của khách -> ra mã VietQR */}
            {order.paymentStatus === 'REFUND_PENDING' && canRefund && (
              <OwnerRefundAccount order={order} onSave={onSaveRefund} />
            )}
            {order.paymentStatus === 'REFUND_PENDING' && isUsableRefundAccount(order.refundAccount) && (
              <Box sx={{ mt: 1.5, display: 'flex', gap: 2, alignItems: 'center', flexWrap: 'wrap' }}>
                {/* Mã VietQR có sẵn số tiền + nội dung "Hoan tien DH..." */}
                <Box
                  component="img"
                  alt="Mã VietQR hoàn tiền"
                  src={generateVietQrUrl({
                    bankCode: order.refundAccount.bankBin,
                    accountNumber: order.refundAccount.accountNumber,
                    accountName: order.refundAccount.accountName,
                    amount: order.totalAmount,
                    memo: `Hoan tien ${String(order.orderNumber || '').replace(/[^a-zA-Z0-9]/g, '')}`.slice(0, 25),
                    template: 'compact2'
                  })}
                  sx={{ width: 180, height: 230, objectFit: 'contain', border: `1px solid ${brand.line}`, borderRadius: 1.5, bgcolor: '#fff' }}
                />
                <Box sx={{ fontSize: 13, display: 'grid', gap: 0.5 }}>
                  <Box>Ngân hàng: <strong>{order.refundAccount.bankName || order.refundAccount.bankBin}</strong></Box>
                  <Box>Số tài khoản: <strong>{order.refundAccount.accountNumber}</strong></Box>
                  <Box>Chủ tài khoản: <strong>{order.refundAccount.accountName}</strong></Box>
                  <Box>Số tiền: <strong>{formatVnd(order.totalAmount)}</strong></Box>
                </Box>
              </Box>
            )}
            {/* Không có nút tạo mã thanh toán ở đây: đơn online do khách tự thanh toán trong trang đơn của khách.
                Cửa hàng chỉ kiểm tra trạng thái PayOS hoặc xác nhận đã thu tiền. */}
            {order.paymentMethod === 'ONLINE' && !isSettledPayment(order.paymentStatus) && !CLOSED.includes(order.orderStatus) && (
              <Box sx={{ mt: 1.5, pt: 1, borderTop: `1px dashed ${brand.line}`, display: 'grid', gap: 1 }}>
                {payError && (
                  <Alert severity="error" sx={{ fontSize: 13 }}>
                    {payError}
                  </Alert>
                )}
                {payCheckMsg && (
                  <Alert severity={payCheckMsg.tone} sx={{ fontSize: 12.5 }}>
                    {payCheckMsg.text}
                  </Alert>
                )}
                <Button
                  fullWidth
                  variant="outlined"
                  startIcon={payChecking ? <CircularProgress size={15} color="inherit" /> : <ReloadOutlined />}
                  disabled={payLoading || payChecking || confirmPaidBusy}
                  onClick={onCheckPayOS}
                  sx={{
                    textTransform: 'none',
                    fontWeight: 600,
                    py: 0.65,
                    borderColor: brand.line,
                    color: brand.ink
                  }}
                >
                  {payChecking ? 'Đang kiểm tra PayOS…' : 'Kiểm tra thanh toán PayOS'}
                </Button>
                {canRefund && (
                  <Button
                    fullWidth
                    variant="outlined"
                    startIcon={confirmPaidBusy ? <CircularProgress size={15} color="inherit" /> : <CheckCircleOutlined />}
                    disabled={payLoading || payChecking || confirmPaidBusy}
                    onClick={onConfirmPaid}
                    sx={{
                      textTransform: 'none',
                      fontWeight: 600,
                      py: 0.65,
                      borderColor: '#86EFAC',
                      color: '#15803D',
                      '&:hover': { bgcolor: '#F0FDF4', borderColor: '#22C55E' }
                    }}
                  >
                    {confirmPaidBusy ? 'Đang xác nhận…' : 'Xác nhận đã thu tiền'}
                  </Button>
                )}
              </Box>
            )}
            {order.confirmedAt && (
              <Info label="Xác nhận lúc">
                {dateTime(order.confirmedAt)}
                {staffView && order.confirmedByName ? ` · ${order.confirmedByName}` : ''}
              </Info>
            )}
            {order.cancelledAt && <Info label="Đã hủy lúc">{dateTime(order.cancelledAt)}</Info>}
            {order.cancelReason && <Info label="Lý do">{order.cancelReason}</Info>}
          </Section>

          {shipment && (
            <Section title="Vận chuyển">
              <Info label="Hình thức">{shipment.carrier ? carrierLabel(shipment.carrier) : null}</Info>
              {shipment.trackingNumber && <Info label="Mã vận đơn">{shipment.trackingNumber}</Info>}
              <Info label="Trạng thái">{shipment.status ? shipmentStatusLabel(shipment.status) : null}</Info>
              {/* Lý do chủ shop chọn khi báo giao không thành công (cửa hàng tự giao) */}
              {shipment.failReason && ['FAILED', 'RETURNING', 'RETURNED'].includes(shipment.status) && (
                <Info label="Lý do giao không thành công">{shipment.failReason}</Info>
              )}
              {shipment.pickedUpAt && <Info label="Đã lấy hàng">{dateTime(shipment.pickedUpAt)}</Info>}
              {shipment.deliveredAt && <Info label="Đã giao">{dateTime(shipment.deliveredAt)}</Info>}
            </Section>
          )}
        </Box>

        {/* Chờ lấy hàng: quét mã từng chiếc sẽ đem đi giao */}

        {/* Ảnh người giao chụp lúc giao hàng */}
        <DeliveryProofView order={order} render={(content) => <Section title="Minh chứng giao hàng">{content}</Section>} />

        {/* Hàng dưới: bảng sản phẩm và tổng tiền */}
        <Box sx={{ display: 'grid', gridTemplateColumns: { xs: '1fr', lg: 'minmax(0, 2fr) minmax(0, 1fr)' }, gap: 3, alignItems: 'start' }}>
          <Box sx={{ ...cardSx, overflow: 'hidden' }}>
            <Typography variant="h6" sx={{ fontWeight: 700, color: brand.ink, p: 3, pb: 2 }}>
              Sản phẩm đã đặt
            </Typography>
            <Box sx={{ overflowX: 'auto' }}>
              <Table size="small" sx={{ minWidth: 540 }}>
                <TableHead>
                  <TableRow>
                    <TableCell sx={{ ...headCellSx, textAlign: 'center', width: 56 }}>STT</TableCell>
                    <TableCell sx={headCellSx}>Sản phẩm</TableCell>
                    <TableCell sx={{ ...headCellSx, textAlign: 'right' }}>Đơn giá</TableCell>
                    <TableCell sx={{ ...headCellSx, textAlign: 'right' }}>SL</TableCell>
                    <TableCell sx={{ ...headCellSx, textAlign: 'right' }}>Thành tiền</TableCell>
                  </TableRow>
                </TableHead>
                <TableBody>
                  {order.lines.map((line, index) => (
                    <TableRow key={line.orderItemId}>
                      <TableCell sx={{ ...bodyCellSx, textAlign: 'center', color: brand.muted }}>{index + 1}</TableCell>
                      <TableCell sx={bodyCellSx}>
                        <Stack direction="row" spacing={2} alignItems="center">
                          <Box
                            component={line.imageUrl ? 'img' : 'div'}
                            src={line.imageUrl || undefined}
                            alt={line.productName}
                            sx={{ width: 64, height: 64, borderRadius: '10px', objectFit: 'cover', bgcolor: brand.neutralBg, flexShrink: 0 }}
                          />
                          <Box sx={{ minWidth: 0 }}>
                            <Typography variant="body1" sx={{ fontWeight: 600, color: brand.ink, fontSize: PAGE_TYPE.td }}>
                              {line.productName}
                            </Typography>
                            <Typography variant="body2" sx={{ color: brand.muted, fontSize: PAGE_TYPE.tdSub }}>
                              {[line.size, line.color].filter(Boolean).join(' · ') || '—'}
                            </Typography>
                          </Box>
                        </Stack>
                      </TableCell>
                      <TableCell sx={{ ...bodyCellSx, textAlign: 'right', whiteSpace: 'nowrap' }}>{formatVnd(line.unitPrice)}</TableCell>
                      <TableCell sx={{ ...bodyCellSx, textAlign: 'right' }}>{line.quantity}</TableCell>
                      <TableCell sx={{ ...bodyCellSx, textAlign: 'right', whiteSpace: 'nowrap', fontWeight: 600 }}>{formatVnd(line.lineTotal)}</TableCell>
                    </TableRow>
                  ))}
                </TableBody>
              </Table>
            </Box>
          </Box>

          <Section title="Tổng kết thanh toán">
            <Amount label="Tiền hàng" value={order.itemsAmount} />
            {order.discountAmount > 0 && (
              <Amount label={order.promotionName ? `Khuyến mãi · ${order.promotionName}` : 'Giảm giá'} value={order.discountAmount} negative />
            )}
            <Amount label="Phí vận chuyển" value={order.shippingFee} />
            <Box sx={{ borderTop: `1px solid ${brand.line}`, mt: 1, pt: 1 }}>
              <Amount label="Tổng cộng" value={order.totalAmount} strong />
            </Box>
          </Section>
        </Box>
      </Box>
    </>
  );
}

/* ------------------------------------------------------------------ Trang */

// Trang chi tiết đơn dùng chung một địa chỉ /orders/:id. Component này tải dữ liệu, giữ trạng thái các hộp thoại và gọi
// API; phần hiển thị giao cho CustomerView hoặc StaffView. Đơn chưa kết thúc thì tự hỏi lại backend để cập nhật trạng thái.
export default function OrderDetailPage() {
  const { id } = useParams();
  const location = useLocation();
  const [searchParams] = useSearchParams();
  const { account } = useAuth();
  const isFacebookPath = location.pathname.startsWith('/facebook-orders/');
  const backTo = location.state?.backTo || (isFacebookPath ? '/facebook-orders' : '/orders');
  const backLabel = location.state?.backLabel || 'Quay lại danh sách đơn';
  useCrumbs(
    account.role === 'CUSTOMER'
      ? ['Đơn hàng', 'Chi tiết đơn hàng']
      : ['Bán hàng', isFacebookPath ? 'Đơn hàng Facebook' : 'Đơn hàng online', 'Chi tiết đơn hàng']
  );
  const { mutate: globalMutate } = useSWRConfig();
  const { data: order, error, isLoading, mutate } = useSWR(['order', id], () => ordersApi.detail(id), {
    ...LIVE_SWR,
    // Đơn đã kết thúc thì không cần hỏi lại nữa
    refreshInterval: (latest) => (latest && FINAL_STATUSES.includes(latest.orderStatus) ? 0 : LIVE_INTERVAL)
  });

  const [busy, setBusy] = useState(false);
  const [actionError, setActionError] = useState('');
  const [dialog, setDialog] = useState(null); // thao tác đang chờ nhập lý do hoặc chọn hình thức giao
  const [reason, setReason] = useState('');
  // Thao tác có danh sách lý do (giao không thành công, hủy sau khi giao không thành công): lý do đã chọn
  const [reasonChoice, setReasonChoice] = useState('');
  const [carrier, setCarrier] = useState('SELF');
  const [ghn, setGhn] = useState(null); // { provinceId, wardId, weightG } khi gửi GHN
  const [addressAlert, setAddressAlert] = useState(null); // { order, message } khi backend báo không tìm thấy địa chỉ

  const [payModalOpen, setPayModalOpen] = useState(false);
  const [paymentData, setPaymentData] = useState(null);
  const [payLoading, setPayLoading] = useState(false);
  const [payError, setPayError] = useState('');
  const [payChecking, setPayChecking] = useState(false);
  const [payCheckMsg, setPayCheckMsg] = useState(null);
  const [confirmPaidOpen, setConfirmPaidOpen] = useState(false);
  const [confirmPaidBusy, setConfirmPaidBusy] = useState(false);

  const [proofOpen, setProofOpen] = useState(false); // hộp thoại chụp ảnh minh chứng giao hàng
  // Người nhà xử lý đơn như chủ shop
  const isStore = ['OWNER', 'FAMILY_MEMBER'].includes(account.role);
  const proofRequired = useDeliveryProofRequired(isStore);

  // Yêu cầu trả hàng là trang riêng (/orders/:id/return); gửi xong quay về đây kèm thông báo trong location.state
  const navigate = useNavigate();
  const [refundBusy, setRefundBusy] = useState(false);
  // Tài khoản nhận hoàn khi khách hủy đơn đã thanh toán (null = không cần)
  const [refundForm, setRefundForm] = useState(null);
  // Thông báo nổi khi thao tác thành công (cùng kiểu trang Hồ sơ / Tài khoản)
  const [toast, showToast] = useToast();
  // Gửi yêu cầu trả hàng xong quay về đây: báo bằng thông báo nổi, rồi bỏ khỏi history state để F5 không hiện
  // lại (giữ nguyên backTo / backLabel)
  useEffect(() => {
    if (!location.state?.returnSuccess) return;
    showToast(location.state.returnSuccess);
    const rest = { ...location.state };
    delete rest.returnSuccess;
    navigate(location.pathname + location.search, { replace: true, state: Object.keys(rest).length ? rest : null });
  }, [location, navigate, showToast]);

  // Tự động kiểm tra trạng thái thanh toán PayOS (khi quay lại ?payment=success hoặc khi mở đơn chuyển khoản chưa trả tiền)
  const orderIdVal = order?.id || Number(id);
  const autoPayCheckKey = useRef('');

  useEffect(() => {
    const paymentSuccess = searchParams.get('payment') === 'success';
    const shouldCheck =
      Boolean(orderIdVal) &&
      order?.paymentMethod === 'ONLINE' &&
      !isSettledPayment(order?.paymentStatus) &&
      !CLOSED.includes(order?.orderStatus);
    if (!shouldCheck && !(paymentSuccess && orderIdVal && !isSettledPayment(order?.paymentStatus))) return;
    const key = `${orderIdVal}:${paymentSuccess}`;
    if (autoPayCheckKey.current === key) return;
    autoPayCheckKey.current = key;
    ordersApi
      .checkPayOSStatus(orderIdVal)
      .then(async (res) => {
        if (res?.paid) {
          await mutate();
          refreshAllOrders(globalMutate);
        }
      })
      .catch(() => {});
  }, [searchParams, orderIdVal, order?.paymentMethod, order?.paymentStatus, order?.orderStatus, mutate, globalMutate]);

  const handleCheckPayOS = async () => {
    if (!orderIdVal) return;
    setPayChecking(true);
    setPayCheckMsg(null);
    setPayError('');
    try {
      const res = await ordersApi.checkPayOSStatus(orderIdVal);
      if (res?.paid) {
        await mutate();
        refreshAllOrders(globalMutate);
        showToast('Đã đồng bộ thanh toán thành công từ PayOS.');
      } else {
        setPayCheckMsg({ tone: 'info', text: 'PayOS chưa ghi nhận giao dịch thanh toán cho đơn này.' });
      }
    } catch (err) {
      setPayError(err.message || 'Không kiểm tra được trạng thái PayOS.');
    } finally {
      setPayChecking(false);
    }
  };

  const handleConfirmPaid = async () => {
    if (!orderIdVal) return;
    setConfirmPaidBusy(true);
    setPayError('');
    setPayCheckMsg(null);
    try {
      await ordersApi.confirmPaid(orderIdVal);
      setConfirmPaidOpen(false);
      await mutate();
      refreshAllOrders(globalMutate);
      showToast('Đã xác nhận thu tiền đơn hàng.');
    } catch (err) {
      setPayError(err.message || 'Không xác nhận được thanh toán.');
      setConfirmPaidOpen(false);
    } finally {
      setConfirmPaidBusy(false);
    }
  };

  const handlePayNow = async () => {
    if (!orderIdVal) return;
    setPayLoading(true);
    setPayError('');
    setPayCheckMsg(null);
    try {
      const res = await ordersApi.createPayOSLink(orderIdVal);
      setPaymentData(res);
      setPayModalOpen(true);
    } catch (err) {
      setPayError(err.message || 'Không thể tạo liên kết thanh toán PayOS.');
    } finally {
      setPayLoading(false);
    }
  };

  const back = { to: backTo, label: backLabel };

  // Chỉ hiện màn hình lỗi khi chưa có dữ liệu; nếu lần tải lại ngầm bị lỗi thì vẫn giữ dữ liệu cũ
  if (error && !order) {
    return (
      <Box>
        <PageHeader title="Chi tiết đơn hàng" />
        <NoticeBox title="Không xem được đơn hàng">{error.message}</NoticeBox>
      </Box>
    );
  }
  if (isLoading || !order) {
    return (
      <Box>
        <PageHeader title="Chi tiết đơn hàng" />
        <Typography sx={{ color: brand.muted }}>Đang tải đơn hàng…</Typography>
      </Box>
    );
  }

  const isCustomer = account.role === 'CUSTOMER';
  // Đơn Facebook mở từ thông báo / chat / kho vẫn trỏ /orders/:id: chủ shop được chuyển sang đường dẫn Facebook
  if (!isCustomer && !isFacebookPath && order.orderNumber?.startsWith('FB-')) {
    return <Navigate to={`/facebook-orders/${order.id}${location.search}`} replace state={{ ...location.state, backTo: '/facebook-orders', backLabel: 'Quay lại đơn hàng Facebook' }} />;
  }
  const status = orderStatusMeta(order.orderStatus);
  const actions = isCustomer
    ? customerActionsFor(order, CUSTOMER_ACTIONS)
    : isStore
      ? ownerDetailActions(order)
      : [];

  const run = async (action, why, carrierValue) => {
    const refund = action.to === 'CANCELLED' ? refundForm : null;
    if (refund) {
      const problem = validateRefundAccount(refund);
      if (problem) {
        setActionError(problem);
        return;
      }
    }
    setBusy(true);
    setActionError('');
    try {
      await submitOrderAction(id, action, why, carrierValue, ghn, refund);
      setDialog(null);
      setReason('');
      setReasonChoice('');
      showToast(actionDoneMessage(action, order.orderNumber, carrierValue));
      await mutate();
      refreshAllOrders(globalMutate); // để danh sách và số đếm trên tab cũng cập nhật theo
    } catch (e) {
      if (e.code === ADDRESS_NOT_FOUND) {
        // Hiện hộp thoại giữa màn hình để chủ shop không bỏ sót, thay cho dòng báo lỗi nhỏ
        setDialog(null);
        setAddressAlert({ order, message: e.message });
      } else {
        setActionError(e.message || 'Không đổi được trạng thái đơn.');
      }
    } finally {
      setBusy(false);
    }
  };

  // Lý do gửi đi khi thao tác có danh sách lý do: lý do đã chọn, hoặc nội dung tự nhập nếu chọn "Lý do khác"
  const chosenReason = reasonChoice === OTHER_REASON ? reason : reasonChoice;

  // Đóng hộp thoại thao tác: lỗi hiện trong hộp thoại cũng xoá luôn, không hiện lại trên trang
  const closeDialog = () => {
    if (busy) return;
    setDialog(null);
    setActionError('');
  };

  // Từ hộp thoại "Không tìm thấy địa chỉ": mở luồng từ chối đơn, điền sẵn lý do địa chỉ không hợp lệ
  const rejectForInvalidAddress = () => {
    const reject = (OWNER_ACTIONS[order.orderStatus] ?? []).find((a) => a.to === 'REJECTED');
    setAddressAlert(null);
    if (!reject) return;
    setActionError('');
    setReason(INVALID_ADDRESS_REASON);
    setDialog(reject);
  };

  const start = (action) => {
    setActionError('');
    setRefundForm(
      isCustomer && action.to === 'CANCELLED' && order.paymentMethod === 'ONLINE' && order.paymentStatus === 'PAID'
        ? initialRefundAccount(order.payerAccount)
        : null
    );
    if (action.askProof && proofRequired) {
      setProofOpen(true);
    } else if (action.askReason || action.askCarrier) {
      setReason('');
      setReasonChoice('');
      setCarrier('SELF');
      setGhn(null);
      setDialog(action);
    } else {
      run(action);
    }
  };

  // Owner xác nhận đã chuyển khoản hoàn tiền cho khách
  const markRefunded = async () => {
    if (!window.confirm(`Xác nhận đã chuyển khoản trả lại ${formatVnd(order.totalAmount)} cho khách?`)) return;
    setRefundBusy(true);
    setActionError('');
    try {
      await ordersApi.markRefunded(order.id);
      showToast('Đã xác nhận hoàn tiền cho khách.');
      await mutate();
      refreshAllOrders(globalMutate);
    } catch (e) {
      setActionError(e.message || 'Không lưu được trạng thái hoàn tiền.');
    } finally {
      setRefundBusy(false);
    }
  };

  const viewProps = {
    order,
    status,
    actions,
    busy,
    onAction: start,
    actionError: dialog ? '' : actionError,
    onPayNow: handlePayNow,
    payLoading,
    payError,
    onOpenReturn: () => navigate(`/orders/${order.id}/return`)
  };

  return (
    <Box>
      {isCustomer ? (
        <CustomerView
          {...viewProps}
          back={back}
          onSaveRefund={async (account) => {
            await ordersApi.saveRefundAccount(order.id, account);
            showToast('Đã lưu tài khoản nhận tiền hoàn.');
            await mutate();
          }}
        />
      ) : (
        <StaffView
          {...viewProps}
          back={back}
          onCheckPayOS={handleCheckPayOS}
          payChecking={payChecking}
          payCheckMsg={payCheckMsg}
          onConfirmPaid={() => setConfirmPaidOpen(true)}
          confirmPaidBusy={confirmPaidBusy}
          onMarkRefunded={markRefunded}
          refundBusy={refundBusy}
          canRefund={account.role === 'OWNER'}
          onSaveRefund={async (refund) => {
            await ordersApi.saveRefundAccount(order.id, refund);
            showToast('Đã lưu tài khoản nhận tiền hoàn.');
            await mutate();
          }}
        />
      )}

      <Dialog
        open={Boolean(dialog)}
        onClose={closeDialog}
        fullWidth
        maxWidth="xs"
        slotProps={isCustomer ? { paper: { sx: { ...storeDialogPaperSx, ...storeInputsSx, '& .MuiButton-root': { borderRadius: '14px', fontFamily: SANS, textTransform: 'none', fontWeight: 700 } } } } : undefined}
      >
        <DialogTitle>{dialog?.label}</DialogTitle>
        <DialogContent>
          {dialog?.askCarrier ? (
            <DeliveryChoice
              orderId={order.id}
              address={order.deliveryAddress}
              carrier={carrier}
              onChange={setCarrier}
              ghn={ghn}
              onGhnChange={setGhn}
            />
          ) : (
            <>
            {['CANCELLED', 'REJECTED', 'CANCEL_FAILED'].includes(dialog?.to) && order.paymentMethod === 'ONLINE' && order.paymentStatus === 'PAID' && (
              <Alert severity="info" sx={{ mb: 1, fontSize: 13 }}>
                {isCustomer
                  ? `Đơn đã thanh toán ${formatVnd(order.totalAmount)}. Sau khi hủy, cửa hàng sẽ hoàn tiền vào tài khoản bạn đã dùng để thanh toán.`
                  : `Khách đã thanh toán ${formatVnd(order.totalAmount)}. ${dialog?.to === 'REJECTED' ? 'Từ chối' : 'Hủy'} xong, đơn sẽ ở trạng thái "Chờ hoàn tiền" để bạn hoàn lại cho khách.`}
              </Alert>
            )}
            {refundForm && (
              <Box sx={{ mb: 2 }}>
                <RefundAccountForm
                  value={refundForm}
                  onChange={setRefundForm}
                  disabled={busy}
                  prefilled={isUsableRefundAccount(order.payerAccount)}
                />
              </Box>
            )}
            {/* Thao tác có lý do có sẵn: bắt buộc chọn một lý do hoặc "Lý do khác" rồi nhập */}
            {dialog?.reasons && (
              <RadioGroup value={reasonChoice} onChange={(e) => setReasonChoice(e.target.value)}>
                {[...dialog.reasons, OTHER_REASON].map((item) => (
                  <FormControlLabel
                    key={item}
                    value={item}
                    control={<Radio size="small" />}
                    label={<Typography variant="body2">{item === OTHER_REASON ? 'Lý do khác' : item}</Typography>}
                    sx={{ mr: 0 }}
                  />
                ))}
              </RadioGroup>
            )}
            {(!dialog?.reasons || reasonChoice === OTHER_REASON) && (
              <TextField
                autoFocus={!refundForm}
                fullWidth
                multiline
                minRows={2}
                margin="dense"
                label={dialog?.reasons ? 'Nhập lý do' : 'Lý do (không bắt buộc)'}
                value={reason}
                onChange={(e) => setReason(e.target.value)}
                inputProps={{ maxLength: 255 }}
              />
            )}
            </>
          )}
          {actionError && (
            <Typography color="error" variant="body2" sx={{ mt: 1 }}>
              {actionError}
            </Typography>
          )}
        </DialogContent>
        <DialogActions sx={{ px: 3, pb: 2 }}>
          <Button disabled={busy} onClick={closeDialog}>
            Quay lại
          </Button>
          <Button
            variant="contained"
            color={dialog?.askCarrier ? 'primary' : 'error'}
            disableElevation
            disabled={busy || (dialog?.askCarrier && carrier === 'GHN' && !ghnReady(ghn)) || (dialog?.reasons && !chosenReason.trim())}
            onClick={() => run(dialog, dialog?.reasons ? chosenReason.trim() : reason, carrier)}
          >
            {busy ? 'Đang xử lý...' : 'Xác nhận'}
          </Button>
        </DialogActions>
      </Dialog>

      <AddressNotFoundDialog
        value={addressAlert}
        onClose={() => setAddressAlert(null)}
        onReject={order.orderStatus === 'PENDING_CONFIRMATION' ? rejectForInvalidAddress : undefined}
      />

      <DeliveryProofDialog
        order={proofOpen ? order : null}
        onClose={() => setProofOpen(false)}
        onDone={async () => {
          showToast(actionDoneMessage({ to: 'DELIVERED' }, order.orderNumber));
          await mutate();
          refreshAllOrders(globalMutate);
        }}
      />

      {/* Hộp thoại xác nhận đã thu tiền thủ công (Owner) */}
      <Dialog open={confirmPaidOpen} onClose={() => !confirmPaidBusy && setConfirmPaidOpen(false)} fullWidth maxWidth="xs">
        <DialogTitle>Xác nhận đã thu tiền</DialogTitle>
        <DialogContent>
          <Typography variant="body2" sx={{ color: brand.muted, mb: 1.5 }}>
            Chỉ xác nhận khi bạn chắc chắn đã nhận đủ <strong>{formatVnd(order.totalAmount)}</strong> từ khách (ví dụ khách chuyển khoản trực tiếp ngoài link PayOS hoặc thanh toán khi nhận hàng).
          </Typography>
          <Typography variant="body2" sx={{ color: brand.ink }}>
            Sau khi xác nhận, đơn <strong>{order.orderNumber}</strong> sẽ chuyển sang trạng thái <strong>Đã thanh toán</strong> và được cộng vào doanh thu Dashboard.
          </Typography>
        </DialogContent>
        <DialogActions sx={{ px: 3, pb: 2 }}>
          <Button disabled={confirmPaidBusy} onClick={() => setConfirmPaidOpen(false)}>
            Hủy
          </Button>
          <Button variant="contained" color="success" disableElevation disabled={confirmPaidBusy} onClick={handleConfirmPaid}>
            {confirmPaidBusy ? 'Đang lưu…' : 'Xác nhận đã thu tiền'}
          </Button>
        </DialogActions>
      </Dialog>

      {/* Modal thanh toán PayOS / VietQR */}
      <PayOSPaymentModal
        open={payModalOpen}
        onClose={() => setPayModalOpen(false)}
        paymentData={paymentData}
        onSuccess={async () => {
          showToast('Thanh toán thành công.');
          await mutate();
          refreshAllOrders(globalMutate);
        }}
        onCancelled={async () => {
          await mutate();
          refreshAllOrders(globalMutate);
        }}
      />
      {toast}
    </Box>
  );
}
