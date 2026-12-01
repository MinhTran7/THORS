import { useState, useEffect, useRef } from 'react';
import PropTypes from 'prop-types';
import {
  Dialog,
  DialogTitle,
  DialogContent,
  DialogActions,
  Button,
  Typography,
  Box,
  IconButton,
  Alert,
  CircularProgress,
  Table,
  TableBody,
  TableCell,
  TableContainer,
  TableHead,
  TableRow,
  Paper,
  Chip,
  Divider,
  MenuItem,
  TextField,
  Stepper,
  Step,
  StepLabel,
  Grid,
  Checkbox
} from '@mui/material';
import {
  CloseOutlined,
  BankOutlined,
  CopyOutlined,
  CheckCircleOutlined
} from '@ant-design/icons';
import {
  processReturnRequest,
  getReturnRequestById
} from '../../services/returnService';
import { generateVietQrUrl, getBankByCode, VIETNAMESE_BANKS } from '../../utils/vietqr';
import { updateRefundInfo } from '../../services/returnService';
// Stack bọc lại: MUI 9 bỏ qua alignItems/justifyContent truyền thẳng vào Stack
import { Stack } from '../account/components/Flex';
import { ordersApi } from '../order/api';
import { isLikelyIntermediaryAccount, payerBankOf } from '../order/components/RefundAccountForm';

// So khớp số tài khoản / tên chủ TK (bỏ khoảng trắng, dấu, hoa thường)
const accountKey = (value) =>
  String(value || '')
    .normalize('NFD')
    .replace(/[̀-ͯ]/g, '')
    .replace(/đ/gi, 'd')
    .replace(/\s+/g, '')
    .toUpperCase();

const COLORS = {
  text: '#202D42',
  muted: '#75869F',
  border: '#E5EBF2',
  cyan: '#8DE9F2',
  green: '#25856A',
  red: '#D04D4D',
  yellow: '#E59A00'
};

// Lý do từ chối hay gặp (bấm để điền nhanh, vẫn sửa được)
const REJECT_REASONS = [
  'Quá thời hạn 3 ngày trả hàng',
  'Sản phẩm đã qua sử dụng, giặt tẩy hoặc mất tem mác',
  'Ảnh / video không thấy lỗi như mô tả',
  'Không liên hệ được khách để xác nhận'
];

function formatPrice(val) {
  if (val == null) return '0 ₫';
  return `${Number(val).toLocaleString('vi-VN')} ₫`;
}

function getStatusChip(status) {
  switch (status) {
    case 'PENDING':
      return <Chip size="small" label="Chờ cửa hàng duyệt" sx={{ bgcolor: '#FFF7E6', color: COLORS.yellow, fontWeight: 700 }} />;
    case 'APPROVED':
      return <Chip size="small" label="Cửa hàng đã duyệt" sx={{ bgcolor: '#EAFBFD', color: '#0E7A88', fontWeight: 700 }} />;
    case 'RECEIVED':
      return <Chip size="small" label="Đã nhận hàng tại shop" sx={{ bgcolor: '#E8F6F0', color: COLORS.green, fontWeight: 700 }} />;
    case 'COMPLETED':
      return <Chip size="small" label="Đã hoàn tất & Nhập kho" sx={{ bgcolor: '#E8F6F0', color: COLORS.green, fontWeight: 700 }} />;
    case 'REJECTED':
      return <Chip size="small" label="Cửa hàng đã từ chối" sx={{ bgcolor: '#FCECEC', color: COLORS.red, fontWeight: 700 }} />;
    default:
      return <Chip size="small" label={status} />;
  }
}

const STEPS = [
  'Tiếp nhận yêu cầu',
  'Cửa hàng phê duyệt',
  'Đã nhận hàng về shop',
  'Kiểm định & Nhập kho'
];

function getActiveStep(status) {
  switch (status) {
    case 'PENDING':
      return 0;
    case 'APPROVED':
      return 1;
    case 'RECEIVED':
      return 2;
    case 'COMPLETED':
      return 4;
    case 'REJECTED':
      return 1;
    default:
      return 0;
  }
}

// Nút chính của từng bước: cùng một màu ở mọi bước
const primaryActionSx = {
  bgcolor: '#0E7A88',
  color: '#FFF',
  textTransform: 'none',
  fontWeight: 700,
  boxShadow: 'none',
  '&:hover': { bgcolor: '#095B66', boxShadow: 'none' }
};

// Tên chủ tài khoản như ngân hàng hiển thị: viết hoa, bỏ dấu
const toBankName = (value) =>
  String(value || '')
    .normalize('NFD')
    .replace(/[\u0300-\u036f]/g, '')
    .replace(/đ/g, 'd')
    .replace(/Đ/g, 'D')
    .toUpperCase();

/** Nhân viên sửa thông tin nhận tiền khi khách nhập sai (đã gọi điện xác nhận lại). Lưu xong gọi onSaved(phiếu mới). */
function RefundInfoEditor({ data, onSaved, onCancel }) {
  const [bankCode, setBankCode] = useState(data.bankCode || 'MB');
  const [accountNumber, setAccountNumber] = useState(data.bankAccountNumber || '');
  const [accountName, setAccountName] = useState(data.bankAccountName || '');
  const [saving, setSaving] = useState(false);
  const [err, setErr] = useState('');

  const save = async () => {
    const account = accountNumber.replace(/\s+/g, '');
    if (!/^\d{6,20}$/.test(account)) return setErr('Số tài khoản chỉ gồm chữ số, từ 6 đến 20 số.');
    if (!accountName.trim()) return setErr('Vui lòng nhập tên chủ tài khoản.');
    setSaving(true);
    setErr('');
    try {
      const updated = await updateRefundInfo(data.returnRequestId, {
        bankCode,
        bankAccountNumber: account,
        bankAccountName: toBankName(accountName).trim()
      });
      onSaved(updated);
    } catch (e) {
      setErr(e?.message || 'Không lưu được thông tin nhận tiền.');
    } finally {
      setSaving(false);
    }
  };

  return (
    <Box sx={{ mt: 2, p: 2, borderRadius: 2, bgcolor: '#FFFFFF', border: '1px dashed #F59E0B' }}>
      <Typography fontSize={13} fontWeight={700} color={COLORS.text}>
        Sửa thông tin nhận tiền
      </Typography>
      <Typography fontSize={12} color={COLORS.muted} sx={{ mb: 1.5 }}>
        Chỉ sửa sau khi đã gọi điện xác nhận lại với khách ({data.customerPhone || 'số điện thoại trên phiếu'}). Hệ thống ghi lại ai sửa và lúc nào.
      </Typography>
      <Grid container spacing={1.5}>
        <Grid item xs={12} sm={4}>
          <TextField select fullWidth size="small" label="Ngân hàng" value={bankCode} onChange={(e) => setBankCode(e.target.value)}>
            {VIETNAMESE_BANKS.map((b) => (
              <MenuItem key={b.code} value={b.code}>
                {b.name}
              </MenuItem>
            ))}
          </TextField>
        </Grid>
        <Grid item xs={12} sm={4}>
          <TextField
            fullWidth
            size="small"
            label="Số tài khoản"
            value={accountNumber}
            onChange={(e) => setAccountNumber(e.target.value.replace(/[^\d\s]/g, ''))}
            slotProps={{ htmlInput: { inputMode: 'numeric', maxLength: 24 } }}
          />
        </Grid>
        <Grid item xs={12} sm={4}>
          <TextField
            fullWidth
            size="small"
            label="Tên chủ tài khoản"
            value={accountName}
            onChange={(e) => setAccountName(toBankName(e.target.value))}
            helperText="Viết hoa, không dấu như trên app ngân hàng"
          />
        </Grid>
      </Grid>
      {err && (
        <Typography fontSize={12.5} color={COLORS.red} sx={{ mt: 1 }}>
          {err}
        </Typography>
      )}
      <Stack direction="row" spacing={1} sx={{ mt: 1.5, justifyContent: 'flex-end' }}>
        <Button size="small" onClick={onCancel} disabled={saving} sx={{ textTransform: 'none', color: COLORS.muted }}>
          Hủy
        </Button>
        <Button size="small" variant="contained" onClick={save} disabled={saving} sx={{ ...primaryActionSx, px: 2 }}>
          {saving ? 'Đang lưu…' : 'Lưu thông tin mới'}
        </Button>
      </Stack>
    </Box>
  );
}

RefundInfoEditor.propTypes = {
  data: PropTypes.object.isRequired,
  onSaved: PropTypes.func.isRequired,
  onCancel: PropTypes.func.isRequired
};

export default function ReturnDetailDialog({ open, onClose, returnData, onProcessed }) {
  const [processing, setProcessing] = useState(false);
  const [loadingDetail, setLoadingDetail] = useState(false);
  const [error, setError] = useState('');
  const [showCompleteForm, setShowCompleteForm] = useState(false);
  const [completeItems, setCompleteItems] = useState({}); // { [itemId]: { quantityReceived, quantityRestocked, refundAmount } }
  const [shippingReimbursement, setShippingReimbursement] = useState(0);
  const [transferConfirmed, setTransferConfirmed] = useState(false); // nhân viên đã tích "đã chuyển khoản cho khách"
  const [receiptPreview, setReceiptPreview] = useState(false); // xem to ảnh biên lai cước khách gửi
  // Hộp nhập lý do từ chối
  const [rejectOpen, setRejectOpen] = useState(false);
  const [rejectReason, setRejectReason] = useState('');
  const [currentData, setCurrentData] = useState(returnData);
  const [copied, setCopied] = useState(false);
  const [phoneCopied, setPhoneCopied] = useState(false); // nút Sao chép SĐT khách ở dòng nhắc đối chiếu tên
  // Đang sửa thông tin nhận tiền (khách nhập sai) + vị trí khung để cuộn tới khi bấm từ khu chuyển khoản
  const [editingRefundInfo, setEditingRefundInfo] = useState(false);
  const refundInfoRef = useRef(null);
  // Tài khoản khách đã chuyển khoản lúc thanh toán QR (lấy từ chi tiết đơn) để đối chiếu với tài khoản khách nhập
  const [payerAccount, setPayerAccount] = useState(null);

  const initCompleteItems = (items) => {
    const initial = {};
    (items || []).forEach((item) => {
      const qtyRecv = item.quantityReceived > 0 ? item.quantityReceived : item.quantityReturned;
      const qtyRestock = item.quantityRestocked > 0 ? item.quantityRestocked : qtyRecv;
      const refund = item.refundAmount && Number(item.refundAmount) > 0
        ? Number(item.refundAmount)
        : Number(item.unitPrice) * qtyRecv;

      initial[item.returnRequestItemId] = {
        quantityReceived: qtyRecv,
        quantityRestocked: qtyRestock,
        refundAmount: refund
      };
    });
    setCompleteItems(initial);
  };

  useEffect(() => {
    if (!open || !returnData) {
      setCurrentData(null);
      return;
    }

    setCurrentData(returnData);
    setShowCompleteForm(false);
    setRejectOpen(false);
    setError('');

    if (returnData.items && returnData.items.length > 0) {
      initCompleteItems(returnData.items);
    } else if (returnData.returnRequestId) {
      setLoadingDetail(true);
      getReturnRequestById(returnData.returnRequestId)
        .then((fullData) => {
          setCurrentData(fullData);
          initCompleteItems(fullData.items || []);
        })
        .catch((err) => {
          console.error('Failed to load return details:', err);
        })
        .finally(() => {
          setLoadingDetail(false);
        });
    }
  }, [open, returnData]);

  // Chỉ đơn ONLINE thanh toán QR mới có payerAccount; lỗi thì bỏ qua (dòng đối chiếu không hiện)
  const orderIdForPayer = open ? returnData?.orderId : null;
  useEffect(() => {
    setPayerAccount(null);
    if (!orderIdForPayer) return undefined;
    let alive = true;
    ordersApi
      .detail(orderIdForPayer)
      .then((order) => {
        if (alive) setPayerAccount(order?.payerAccount || null);
      })
      .catch(() => {});
    return () => {
      alive = false;
    };
  }, [orderIdForPayer]);

  if (!open || (!returnData && !currentData)) return null;

  const data = currentData || returnData;
  // Sửa thông tin nhận tiền: chỉ khi phiếu chưa hoàn tất / chưa bị từ chối
  const canEditRefundInfo = ['PENDING', 'APPROVED', 'RECEIVED'].includes(data?.status);
  // Đơn có tài khoản khách mà khách chưa báo gửi hàng (chưa có mã vận đơn): chưa được bấm "Đã nhận hàng"
  const notShippedYet = data?.status === 'APPROVED' && Boolean(data?.orderHasAccount) && !data?.returnTrackingCode;

  // extra: thêm trường vào payload (vd ảnh giao dịch khi hoàn tất)
  const handleAction = async (action, itemsPayload = null, shippingFee = null, extra = null) => {
    try {
      setProcessing(true);
      setError('');

      const payload = { action };
      if (itemsPayload) {
        payload.items = itemsPayload;
      }
      if (shippingFee != null) {
        payload.returnShippingFee = shippingFee;
      }
      if (extra) Object.assign(payload, extra);

      await processReturnRequest(data.returnRequestId, payload);
      if (onProcessed) {
        const doneText = {
          APPROVE: 'Đã duyệt yêu cầu',
          REJECT: 'Đã từ chối yêu cầu',
          RECEIVE: 'Đã ghi nhận nhận hàng về shop',
          COMPLETE: 'Đã kiểm hàng, nhập kho và hoàn tiền'
        };
        onProcessed(`${doneText[action] || 'Đã cập nhật'} cho phiếu #${data.returnRequestId}.`);
      }
      onClose();
    } catch (err) {
      console.error('Process return failed:', err);
      setError(err?.message || 'Không thể xử lý yêu cầu. Vui lòng kiểm tra lại quyền hạn hoặc trạng thái.');
    } finally {
      setProcessing(false);
    }
  };

  const handleConfirmComplete = () => {
    const payload = Object.entries(completeItems).map(([id, val]) => ({
      returnRequestItemId: Number(id),
      quantityReceived: Number(val.quantityReceived),
      quantityRestocked: Number(val.quantityRestocked),
      refundAmount: Number(val.refundAmount)
    }));
    handleAction('COMPLETE', payload, Number(shippingReimbursement || 0));
  };

  const status = data.status;
  const activeStep = getActiveStep(status);
  // Hoàn tiền chuyển khoản (có tài khoản khách) với tổng > 0: phải xác nhận đã chuyển xong mới được hoàn tất
  const pendingTransferTotal =
    Object.values(completeItems).reduce((sum, item) => sum + (Number(item.refundAmount) || 0), 0) + Number(shippingReimbursement || 0);
  const needsTransferConfirm = showCompleteForm && Boolean(data.bankAccountNumber) && pendingTransferTotal > 0;

  return (
    <Dialog open={open} onClose={() => !processing && onClose()} maxWidth="md" fullWidth>
      <DialogTitle sx={{ fontWeight: 700, color: COLORS.text, pb: 1, pr: 7, position: 'relative' }}>
        <Box sx={{ display: 'flex', alignItems: 'center', gap: 1.5, flexWrap: 'wrap' }}>
          <Box>
            <Typography fontSize={18} fontWeight={700}>
              Xác nhận & Xử lý hoàn hàng #{data.returnRequestId}
            </Typography>
            <Typography fontSize={12} color={COLORS.muted}>
              Khu vực thao tác nghiệp vụ dành cho Chủ cửa hàng / Nhân viên
            </Typography>
          </Box>
          {getStatusChip(status)}
        </Box>
        {/* Đóng hộp thoại: ✕ ở góc phải (thay cho nút chữ "Đóng" ở thanh nút) */}
        <IconButton
          aria-label="Đóng"
          onClick={onClose}
          disabled={processing}
          sx={{ position: 'absolute', top: 12, right: 12, color: COLORS.muted }}
        >
          <CloseOutlined style={{ fontSize: 16 }} />
        </IconButton>
      </DialogTitle>

      <DialogContent dividers>
        {/* STORE WORKFLOW STEPPER */}
        <Box sx={{ mb: 3, mt: 1 }}>
          <Stepper activeStep={activeStep} alternativeLabel>
            {STEPS.map((label, index) => {
              const isError = status === 'REJECTED' && index === 1;
              return (
                <Step key={label}>
                  <StepLabel error={isError}>
                    <Typography fontSize={12} fontWeight={activeStep === index ? 700 : 500}>
                      {isError ? 'Cửa hàng từ chối' : label}
                    </Typography>
                  </StepLabel>
                </Step>
              );
            })}
          </Stepper>
        </Box>

        {/* ORDER & CUSTOMER INFORMATION */}
        <Paper sx={{ p: 2, mb: 2.5, bgcolor: '#F7F9FC', border: `1px solid ${COLORS.border}`, borderRadius: 2 }}>
          <Stack direction={{ xs: 'column', sm: 'row' }} justifyContent="space-between" spacing={2}>
            <Box>
              <Typography fontSize={13} color={COLORS.muted}>
                Mã đơn hàng: <strong style={{ color: '#0E7A88' }}>{data.orderNumber}</strong>
              </Typography>
              {/* Đơn Facebook: không có biên lai cước, phí ship thỏa thuận với khách qua Messenger */}
              {data.facebookOrder && (
                <Box
                  sx={{
                    display: 'inline-block',
                    mt: 0.75,
                    px: 1.25,
                    py: 0.4,
                    borderRadius: '999px',
                    bgcolor: '#E7F0FF',
                    color: '#1D4ED8',
                    fontSize: 12,
                    fontWeight: 700
                  }}
                >
                  Đơn Facebook – phí ship thỏa thuận qua Messenger
                </Box>
              )}
              <Typography fontSize={13} color={COLORS.muted} sx={{ mt: 0.5 }}>
                Khách hàng: <strong>{data.customerName || 'Khách vãng lai'}</strong> — SĐT: {data.customerPhone || '—'}
              </Typography>
              <Typography fontSize={13} color={COLORS.muted} sx={{ mt: 0.5 }}>
                Lý do hoàn trả: <strong style={{ color: COLORS.text }}>{data.reason}</strong>
              </Typography>
              {/* Phiếu bị từ chối: lý do cửa hàng đã ghi (khách cũng thấy) */}
              {status === 'REJECTED' && data.rejectReason && (
                <Typography fontSize={13} color={COLORS.red} sx={{ mt: 0.5 }}>
                  Lý do từ chối: <strong>{data.rejectReason}</strong>
                </Typography>
              )}
            </Box>
            <Box sx={{ textAlign: { sm: 'right' } }}>
              <Typography fontSize={12} color={COLORS.muted}>
                Ngày yêu cầu: {data.requestedAt ? new Date(data.requestedAt).toLocaleString('vi-VN') : '—'}
              </Typography>
              <Typography fontSize={13} color={COLORS.muted} sx={{ mt: 0.5 }}>
                Tổng tiền hoàn dự kiến: <strong style={{ color: COLORS.green, fontSize: 15 }}>{formatPrice(data.totalRefundAmount)}</strong>
              </Typography>
              {data.processedByName && (
                <Typography fontSize={11} color={COLORS.muted} sx={{ mt: 0.5 }}>
                  Người xử lý: <strong>{data.processedByName}</strong> ({data.processedAt ? new Date(data.processedAt).toLocaleString('vi-VN') : ''})
                </Typography>
              )}
            </Box>
          </Stack>
        </Paper>

        {/* ONLINE REFUND & SHIPPING INFO */}
        {(data.bankAccountNumber || data.returnTrackingCode || data.evidenceUrls) && (
          <Paper ref={refundInfoRef} sx={{ p: 2, mb: 2.5, bgcolor: '#FAFCFF', border: `1px solid ${COLORS.cyan}`, borderRadius: 2 }}>
            <Box sx={{ display: 'flex', alignItems: 'center', gap: 1, mb: 1.5, flexWrap: 'wrap' }}>
              <BankOutlined style={{ color: '#0E7A88', fontSize: 16 }} />
              <Typography fontSize={13} fontWeight={700} color={COLORS.text}>
                Thông tin hoàn tiền & Vận chuyển bưu cục (Online)
              </Typography>
              {/* Khách nhập sai tài khoản: nhân viên sửa (chỉ khi phiếu chưa xong) */}
              {canEditRefundInfo && !editingRefundInfo && (
                <Button
                  size="small"
                  onClick={() => setEditingRefundInfo(true)}
                  sx={{ ml: 'auto', textTransform: 'none', fontWeight: 700, color: '#B45309' }}
                >
                  Sửa thông tin nhận tiền
                </Button>
              )}
            </Box>

            <Grid container spacing={2}>
              {data.bankAccountNumber && (
                <>
                  <Grid item xs={12} sm={4}>
                    <Typography fontSize={11} color={COLORS.muted}>Ngân hàng thụ hưởng</Typography>
                    <Typography fontSize={13} fontWeight={700} color={COLORS.text}>
                      {getBankByCode(data.bankCode)?.name || data.bankCode || '—'}
                    </Typography>
                  </Grid>

                  <Grid item xs={12} sm={4}>
                    <Typography fontSize={11} color={COLORS.muted}>Số tài khoản nhận tiền</Typography>
                    <Typography fontSize={13} fontWeight={700} color="#0E7A88">
                      {data.bankAccountNumber}
                    </Typography>
                  </Grid>

                  <Grid item xs={12} sm={4}>
                    <Typography fontSize={11} color={COLORS.muted}>Chủ tài khoản</Typography>
                    <Typography fontSize={13} fontWeight={700} color={COLORS.text}>
                      {data.bankAccountName || data.customerName || '—'}
                    </Typography>
                  </Grid>
                </>
              )}

              {/* ĐỐI CHIẾU: tài khoản khách đã dùng để thanh toán QR (PayOS gửi về) */}
              {payerAccount?.accountNumber && (() => {
                const payerFound = payerBankOf(payerAccount);
                const payerBank = payerFound?.bank;
                const intermediary = isLikelyIntermediaryAccount(payerAccount);
                // PayOS đôi khi chỉ gửi mã liên ngân hàng (vd 01358001) + số tài khoản nội bộ, không phải TK cá nhân:
                // khi mã ngân hàng không phải BIN trong danh sách thì không so số tài khoản, chỉ so tên chủ TK
                const internalOnly = !payerBank || payerFound.viaCitad;
                const sameName =
                  Boolean(payerAccount.accountName) && accountKey(payerAccount.accountName) === accountKey(data.bankAccountName);
                const same =
                  accountKey(payerAccount.accountNumber) === accountKey(data.bankAccountNumber) && payerBank?.code === data.bankCode;
                return (
                  <Grid item xs={12}>
                    <Box sx={{ p: 1.25, borderRadius: 1.5, bgcolor: '#F7F9FC', border: `1px dashed ${COLORS.border}` }}>
                      <Typography fontSize={12} color={COLORS.muted}>
                        Tài khoản khách đã dùng để thanh toán đơn:{' '}
                        <strong style={{ color: COLORS.text }}>
                          {payerBank?.shortName || payerAccount.bankName || payerAccount.bankBin} · {payerAccount.accountNumber}
                          {payerAccount.accountName ? ` · ${payerAccount.accountName}` : ''}
                        </strong>
                      </Typography>
                      {data.bankAccountNumber && (
                        <Typography
                          fontSize={12}
                          fontWeight={600}
                          sx={{ mt: 0.5 }}
                          color={
                            intermediary ? COLORS.muted : internalOnly ? (sameName ? COLORS.green : COLORS.muted) : same ? COLORS.green : COLORS.yellow
                          }
                        >
                          {intermediary
                            ? 'Đây có thể là tài khoản trung gian (ví điện tử / cổng thanh toán), không dùng để đối chiếu.'
                            : internalOnly
                              ? sameName
                                ? '✓ Tên chủ tài khoản trùng với tên khách nhập. (Ngân hàng chỉ gửi mã và số tài khoản nội bộ liên ngân hàng nên không so được số tài khoản.)'
                                : 'Ngân hàng chỉ gửi mã và số tài khoản nội bộ liên ngân hàng, không phải số tài khoản cá nhân, chỉ để tham khảo. Không chuyển tiền vào số này.'
                              : same
                                ? '✓ Trùng với tài khoản khách nhập để nhận tiền hoàn.'
                                : 'Khác tài khoản khách nhập để nhận tiền hoàn. Nên gọi khách xác nhận lại trước khi chuyển.'}
                        </Typography>
                      )}
                    </Box>
                  </Grid>
                );
              })()}

              {editingRefundInfo && (
                <Grid item xs={12}>
                  <RefundInfoEditor
                    data={data}
                    onCancel={() => setEditingRefundInfo(false)}
                    onSaved={(updated) => {
                      setCurrentData(updated);
                      setEditingRefundInfo(false);
                    }}
                  />
                </Grid>
              )}

              {/* KHÁCH BÁO ĐÃ GỬI HÀNG: mã vận đơn, tiền cước khách khai, ảnh biên lai cước (bấm xem to) */}
              {(data.returnTrackingCode || data.shippingReceiptUrl) && (
                <Grid item xs={12}>
                  <Box sx={{ display: 'flex', gap: 3, flexWrap: 'wrap', alignItems: 'flex-start' }}>
                    {data.returnTrackingCode && (
                      <Box>
                        <Typography fontSize={11} color={COLORS.muted}>Mã vận đơn gửi hoàn</Typography>
                        <Typography fontSize={13} fontWeight={700} color={COLORS.text}>
                          {data.returnTrackingCode}
                        </Typography>
                      </Box>
                    )}
                    {data.customerShippingFee != null && (
                      <Box>
                        <Typography fontSize={11} color={COLORS.muted}>Cước khách khai đã trả</Typography>
                        <Typography fontSize={13} fontWeight={700} color={COLORS.text}>
                          {formatPrice(data.customerShippingFee)}
                        </Typography>
                      </Box>
                    )}
                    {data.shippingReceiptUrl && (
                      <Box>
                        <Typography fontSize={11} color={COLORS.muted} sx={{ mb: 0.5 }}>Biên lai cước</Typography>
                        <Box
                          component="button"
                          type="button"
                          title="Bấm để xem to"
                          onClick={() => setReceiptPreview(true)}
                          sx={{ p: 0, width: 64, height: 64, borderRadius: 1.5, overflow: 'hidden', border: `1px solid ${COLORS.border}`, cursor: 'zoom-in', bgcolor: '#FFF' }}
                        >
                          <img src={data.shippingReceiptUrl} alt="Biên lai cước" style={{ width: '100%', height: '100%', objectFit: 'cover' }} />
                        </Box>
                      </Box>
                    )}
                  </Box>
                  <Dialog open={receiptPreview} onClose={() => setReceiptPreview(false)} maxWidth="md">
                    <Box sx={{ position: 'relative', bgcolor: '#000', lineHeight: 0 }}>
                      <img src={data.shippingReceiptUrl} alt="Biên lai cước" style={{ maxWidth: '100%', maxHeight: '85vh', display: 'block' }} />
                      <IconButton
                        aria-label="Đóng"
                        onClick={() => setReceiptPreview(false)}
                        sx={{ position: 'absolute', top: 8, right: 8, bgcolor: 'rgba(0,0,0,0.6)', color: '#FFF', '&:hover': { bgcolor: 'rgba(0,0,0,0.8)' } }}
                      >
                        <CloseOutlined style={{ fontSize: 14 }} />
                      </IconButton>
                    </Box>
                  </Dialog>
                </Grid>
              )}

              {data.evidenceUrls && (
                <Grid item xs={12}>
                  <Typography fontSize={11} color={COLORS.muted} sx={{ mb: 1 }}>
                    Bằng chứng ảnh / video khách hàng đã tải lên:
                  </Typography>
                  <Stack direction="row" spacing={1.5} flexWrap="wrap" useFlexGap>
                    {data.evidenceUrls.split(',').map((url, idx) => {
                      const trimmed = url.trim();
                      if (!trimmed) return null;
                      const isVideo = trimmed.match(/\.(mp4|mov|webm|m4v)(\?.*)?$/i) || trimmed.includes('/video/');

                      return (
                        <Box
                          key={idx}
                          sx={{
                            borderRadius: 2,
                            overflow: 'hidden',
                            border: `1px solid ${COLORS.border}`,
                            bgcolor: '#F8FAFC',
                            p: 0.5
                          }}
                        >
                          {isVideo ? (
                            <Box sx={{ maxWidth: 240 }}>
                              <video
                                controls
                                src={trimmed}
                                style={{ width: '100%', maxHeight: 150, borderRadius: 6, display: 'block' }}
                              />
                              <Box sx={{ mt: 0.5, textAlign: 'center' }}>
                                <a href={trimmed} target="_blank" rel="noreferrer" style={{ fontSize: 11, color: '#0E7A88', fontWeight: 600 }}>
                                  Mở video tab mới ↗
                                </a>
                              </Box>
                            </Box>
                          ) : (
                            <Box sx={{ textAlign: 'center' }}>
                              <img
                                src={trimmed}
                                alt={`Minh chứng ${idx + 1}`}
                                style={{ width: 100, height: 100, objectFit: 'cover', borderRadius: 6, display: 'block', cursor: 'pointer' }}
                                onClick={() => window.open(trimmed, '_blank')}
                              />
                              <Box sx={{ mt: 0.5 }}>
                                <a href={trimmed} target="_blank" rel="noreferrer" style={{ fontSize: 11, color: '#0E7A88', fontWeight: 600 }}>
                                  Xem ảnh gốc ↗
                                </a>
                              </Box>
                            </Box>
                          )}
                        </Box>
                      );
                    })}
                  </Stack>
                </Grid>
              )}
            </Grid>
          </Paper>
        )}

        {error && (
          <Alert severity="error" sx={{ mb: 2 }}>
            {error}
          </Alert>
        )}

        {/* ITEMS INSPECTION TABLE */}
        <Typography fontSize={13} fontWeight={700} color={COLORS.text} sx={{ mb: 1 }}>
          Chi tiết kiểm định hàng trả
        </Typography>

        <TableContainer component={Paper} sx={{ border: `1px solid ${COLORS.border}`, borderRadius: 2, mb: 2 }}>
          <Table size="small">
            <TableHead sx={{ bgcolor: '#F7F9FC' }}>
              <TableRow>
                <TableCell align="center" sx={{ fontSize: 11, fontWeight: 600, color: COLORS.muted, width: 48 }}>
                  STT
                </TableCell>
                <TableCell sx={{ fontSize: 11, fontWeight: 600, color: COLORS.muted }}>SẢN PHẨM</TableCell>
                <TableCell sx={{ fontSize: 11, fontWeight: 600, color: COLORS.muted }}>ĐƠN GIÁ</TableCell>
                <TableCell align="center" sx={{ fontSize: 11, fontWeight: 600, color: COLORS.muted }}>SL KHÁCH TRẢ</TableCell>
                <TableCell align="center" sx={{ fontSize: 11, fontWeight: 600, color: COLORS.muted }}>SL THỰC NHẬN</TableCell>
                <TableCell align="center" sx={{ fontSize: 11, fontWeight: 600, color: COLORS.muted }}>SL NHẬP LẠI KHO</TableCell>
                <TableCell align="right" sx={{ fontSize: 11, fontWeight: 600, color: COLORS.muted }}>TIỀN HOÀN</TableCell>
              </TableRow>
            </TableHead>
            <TableBody>
              {loadingDetail && (
                <TableRow>
                  <TableCell colSpan={7} align="center" sx={{ py: 3 }}>
                    <CircularProgress size={20} />
                    <Typography fontSize={12} color={COLORS.muted} sx={{ mt: 1 }}>
                      Đang tải danh sách sản phẩm hoàn...
                    </Typography>
                  </TableCell>
                </TableRow>
              )}
              {!loadingDetail && (!data.items || data.items.length === 0) && (
                <TableRow>
                  <TableCell colSpan={7} align="center" sx={{ py: 3, color: COLORS.muted, fontSize: 13 }}>
                    Không tìm thấy thông tin mặt hàng trong yêu cầu hoàn.
                  </TableCell>
                </TableRow>
              )}
              {!loadingDetail && data.items?.map((item, index) => {
                const cState = completeItems[item.returnRequestItemId] || {};

                return (
                  <TableRow key={item.returnRequestItemId} hover>
                    <TableCell align="center">
                      <Typography fontSize={12} color={COLORS.muted}>
                        {index + 1}
                      </Typography>
                    </TableCell>
                    <TableCell>
                      <Typography fontSize={12} fontWeight={600} color={COLORS.text}>
                        {item.productName}
                      </Typography>
                      <Typography fontSize={11} color={COLORS.muted}>
                        Size: {item.size} | Màu: {item.color}
                      </Typography>
                    </TableCell>
                    <TableCell>
                      <Typography fontSize={12} color={COLORS.text}>
                        {formatPrice(item.unitPrice)}
                      </Typography>
                    </TableCell>
                    <TableCell align="center">
                      <Typography fontSize={12} fontWeight={700} color={COLORS.text}>
                        {item.quantityReturned}
                      </Typography>
                    </TableCell>

                    {/* QUANTITY RECEIVED */}
                    <TableCell align="center">
                      {showCompleteForm ? (
                        <TextField
                          size="small"
                          type="number"
                          value={cState.quantityReceived ?? item.quantityReturned}
                          slotProps={{ htmlInput: { min: 0, max: item.quantityReturned, style: { textAlign: 'center', fontSize: 12, padding: '4px' } } }}
                          onChange={(e) => {
                            const val = Number(e.target.value);
                            setCompleteItems((prev) => ({
                              ...prev,
                              [item.returnRequestItemId]: {
                                ...prev[item.returnRequestItemId],
                                quantityReceived: val,
                                quantityRestocked: Math.min(prev[item.returnRequestItemId]?.quantityRestocked ?? val, val),
                                // Theo tiền hoàn / 1 chiếc đã tính lúc tạo phiếu (đã chia voucher của đơn), không theo đơn giá gốc
                                refundAmount:
                                  item.quantityReturned > 0 && Number(item.refundAmount) > 0
                                    ? Math.floor((Number(item.refundAmount) / item.quantityReturned) * val)
                                    : Number(item.unitPrice) * val
                              }
                            }));
                          }}
                          sx={{ width: 75 }}
                        />
                      ) : (
                        <Typography fontSize={12} color={COLORS.text}>
                          {item.quantityReceived}
                        </Typography>
                      )}
                    </TableCell>

                    {/* QUANTITY RESTOCKED */}
                    <TableCell align="center">
                      {showCompleteForm ? (
                        <TextField
                          size="small"
                          type="number"
                          value={cState.quantityRestocked ?? item.quantityReturned}
                          slotProps={{ htmlInput: { min: 0, max: cState.quantityReceived ?? item.quantityReturned, style: { textAlign: 'center', fontSize: 12, padding: '4px' } } }}
                          onChange={(e) => {
                            const val = Number(e.target.value);
                            setCompleteItems((prev) => ({
                              ...prev,
                              [item.returnRequestItemId]: {
                                ...prev[item.returnRequestItemId],
                                quantityRestocked: val
                              }
                            }));
                          }}
                          sx={{ width: 75 }}
                        />
                      ) : (
                        <Typography fontSize={12} fontWeight={item.quantityRestocked > 0 ? 700 : 400} color={item.quantityRestocked > 0 ? COLORS.green : COLORS.muted}>
                          {item.quantityRestocked}
                        </Typography>
                      )}
                    </TableCell>

                    {/* REFUND AMOUNT */}
                    <TableCell align="right">
                      {showCompleteForm ? (
                        <TextField
                          size="small"
                          type="number"
                          value={cState.refundAmount ?? item.refundAmount}
                          slotProps={{ htmlInput: { min: 0, style: { textAlign: 'right', fontSize: 12, padding: '4px' } } }}
                          onChange={(e) => {
                            const val = Number(e.target.value);
                            setCompleteItems((prev) => ({
                              ...prev,
                              [item.returnRequestItemId]: {
                                ...prev[item.returnRequestItemId],
                                refundAmount: val
                              }
                            }));
                          }}
                          sx={{ width: 110 }}
                        />
                      ) : (
                        <Typography fontSize={12} fontWeight={700} color={COLORS.text}>
                          {formatPrice(item.refundAmount)}
                        </Typography>
                      )}
                    </TableCell>
                  </TableRow>
                );
              })}
            </TableBody>
          </Table>
        </TableContainer>

        {showCompleteForm && data.bankAccountNumber && (() => {
          const itemsTotalRefund = Object.values(completeItems).reduce((sum, item) => sum + (Number(item.refundAmount) || 0), 0);
          const finalTotalRefund = itemsTotalRefund + Number(shippingReimbursement || 0);

          // Khối hoàn tiền chia 3 bước rõ ràng: (1) chốt số tiền, (2) quét mã chuyển khoản, (3) xác nhận đã chuyển.
          // Dùng Box + CSS grid (MUI 9 không còn nhận <Grid item xs> nên bố cục cũ bị lệch).
          const stepHead = (n, title, done = false) => (
            <Box sx={{ display: 'flex', alignItems: 'center', gap: 1, mb: 1.25 }}>
              <Box
                sx={{
                  width: 22,
                  height: 22,
                  borderRadius: '50%',
                  display: 'grid',
                  placeItems: 'center',
                  fontSize: 12,
                  fontWeight: 700,
                  color: '#FFF',
                  bgcolor: done ? COLORS.green : '#0E7A88',
                  flexShrink: 0
                }}
              >
                {done ? '✓' : n}
              </Box>
              <Typography fontSize={14} fontWeight={700} color={COLORS.text}>
                {title}
              </Typography>
            </Box>
          );
          const cardSx = { p: 2, bgcolor: '#FFF', borderRadius: 2, border: `1px solid ${COLORS.border}` };
          const accountName = data.bankAccountName || data.customerName || '—';

          return (
            <Box sx={{ my: 2, p: { xs: 1.5, sm: 2 }, bgcolor: '#F0FCFE', border: `1px solid ${COLORS.cyan}`, borderRadius: 2.5 }}>
              <Stack direction="row" spacing={1} alignItems="center" sx={{ mb: 1.5 }}>
                <BankOutlined style={{ color: '#0E7A88', fontSize: 18 }} />
                <Typography fontSize={16} fontWeight={700} color={COLORS.text}>
                  Hoàn tiền cho khách
                </Typography>
              </Stack>

              <Box sx={{ display: 'grid', gap: 1.5 }}>
                {/* BƯỚC 1: CHỐT SỐ TIỀN */}
                <Box sx={cardSx}>
                  {stepHead(1, 'Chốt số tiền hoàn')}
                  <Box sx={{ display: 'grid', gridTemplateColumns: { xs: '1fr', sm: 'minmax(0, 1fr) minmax(0, 1.3fr)' }, gap: 2, alignItems: 'start' }}>
                    <Box sx={{ display: 'grid', gap: 0.75 }}>
                      <Stack direction="row" justifyContent="space-between">
                        <Typography fontSize={13} color={COLORS.muted}>Tiền hàng hoàn</Typography>
                        <Typography fontSize={13} fontWeight={700} color={COLORS.text}>{formatPrice(itemsTotalRefund)}</Typography>
                      </Stack>
                      <Stack direction="row" justifyContent="space-between">
                        <Typography fontSize={13} color={COLORS.muted}>Bồi hoàn cước gửi hàng</Typography>
                        <Typography fontSize={13} fontWeight={700} color={COLORS.text}>{formatPrice(shippingReimbursement)}</Typography>
                      </Stack>
                      <Divider sx={{ my: 0.5 }} />
                      <Stack direction="row" justifyContent="space-between" alignItems="baseline">
                        <Typography fontSize={13} fontWeight={700} color={COLORS.text}>Tổng chuyển khoản</Typography>
                        <Typography fontSize={20} fontWeight={800} color={COLORS.green}>{formatPrice(finalTotalRefund)}</Typography>
                      </Stack>
                    </Box>

                    <Box>
                      <Typography component="label" htmlFor="shipping-reimbursement" fontSize={12} fontWeight={600} color={COLORS.text} sx={{ display: 'block', mb: 0.5 }}>
                        Bồi hoàn tiền cước gửi hàng
                      </Typography>
                      {/* Ô tiền có dấu chấm ngăn cách hàng nghìn (20.000); chỉ nhận chữ số */}
                      <TextField
                        id="shipping-reimbursement"
                        size="small"
                        fullWidth
                        placeholder="0"
                        disabled={transferConfirmed}
                        value={Number(shippingReimbursement) ? Number(shippingReimbursement).toLocaleString('vi-VN') : ''}
                        onChange={(e) => setShippingReimbursement(Number(e.target.value.replace(/\D/g, '').slice(0, 9)) || 0)}
                        helperText={
                          data.facebookOrder
                            ? 'Đơn Facebook: nhập tiền ship đã hứa hoàn cho khách khi nhắn tin (nếu có), không thì để trống.'
                            : data.returnShippingPayer === 'SHOP'
                            ? data.customerShippingFee != null
                              ? `Lỗi do Shop: đã điền sẵn cước khách khai (${formatPrice(data.customerShippingFee)}). Đối chiếu biên lai, sai thì sửa.`
                              : 'Lỗi do Shop: nhập tiền cước khách đã trả để bồi hoàn (nếu có).'
                            : 'Khách đổi ý: khách tự trả cước, để trống nếu không bồi hoàn.'
                        }
                        slotProps={{
                          htmlInput: { inputMode: 'numeric', 'aria-label': 'Bồi hoàn tiền cước gửi hàng' },
                          input: { endAdornment: <Typography fontSize={13} color={COLORS.muted}>₫</Typography> },
                          formHelperText: { sx: { mx: 0 } }
                        }}
                      />
                    </Box>
                  </Box>
                </Box>

                {/* BƯỚC 2: QUÉT MÃ CHUYỂN KHOẢN */}
                <Box sx={cardSx}>
                  {stepHead(2, 'Mở app ngân hàng, quét mã để chuyển khoản')}
                  <Box sx={{ display: 'grid', gridTemplateColumns: { xs: '1fr', sm: '190px minmax(0, 1fr)' }, gap: 2, alignItems: 'start' }}>
                    <Box sx={{ textAlign: 'center', p: 1, borderRadius: 2, border: `1px solid ${COLORS.border}`, justifySelf: { xs: 'center', sm: 'stretch' } }}>
                      <img
                        src={generateVietQrUrl({
                          bankCode: data.bankCode || 'MB',
                          accountNumber: data.bankAccountNumber,
                          accountName,
                          amount: finalTotalRefund,
                          memo: `THORS HOAN TIEN DON ${data.orderNumber}`
                        })}
                        alt="VietQR chuyển khoản hoàn tiền"
                        style={{ width: 170, height: 170, display: 'block', objectFit: 'contain', margin: '0 auto' }}
                      />
                      <Typography fontSize={11} color={COLORS.muted} sx={{ mt: 0.5 }}>
                        Mã đã có sẵn số tiền và nội dung
                      </Typography>
                    </Box>

                    <Box sx={{ display: 'grid', gap: 1.25 }}>
                      <Box>
                        <Typography fontSize={11} color={COLORS.muted}>Ngân hàng</Typography>
                        <Typography fontSize={14} fontWeight={700} color={COLORS.text}>
                          {getBankByCode(data.bankCode)?.name || data.bankCode || '—'}
                        </Typography>
                      </Box>
                      <Box>
                        <Typography fontSize={11} color={COLORS.muted}>Số tài khoản</Typography>
                        <Stack direction="row" spacing={1} alignItems="center">
                          <Typography fontSize={16} fontWeight={800} color="#0E7A88" sx={{ letterSpacing: 0.5 }}>
                            {data.bankAccountNumber}
                          </Typography>
                          <Button
                            size="small"
                            startIcon={copied ? <CheckCircleOutlined /> : <CopyOutlined />}
                            onClick={() => {
                              navigator.clipboard.writeText(data.bankAccountNumber);
                              setCopied(true);
                              setTimeout(() => setCopied(false), 2000);
                            }}
                            sx={{ minWidth: 'auto', p: '2px 8px', fontSize: 12, textTransform: 'none' }}
                          >
                            {copied ? 'Đã chép' : 'Sao chép'}
                          </Button>
                        </Stack>
                      </Box>
                      <Box>
                        <Typography fontSize={11} color={COLORS.muted}>Chủ tài khoản</Typography>
                        <Typography fontSize={14} fontWeight={700} color={COLORS.text}>{accountName}</Typography>
                      </Box>

                      {/* Nhắc đối chiếu tên người nhận trước khi chuyển (khách có thể nhập sai số tài khoản) */}
                      <Box sx={{ p: 1.25, borderRadius: 1.5, bgcolor: '#FFFBEB', border: '1px solid #FDE68A' }}>
                        <Typography fontSize={12.5} color="#92400E">
                          App ngân hàng phải hiện đúng tên <strong>{accountName}</strong>. Sai tên thì đừng chuyển: gọi khách rồi{' '}
                          <Box
                            component="button"
                            type="button"
                            onClick={() => {
                              setEditingRefundInfo(true);
                              refundInfoRef.current?.scrollIntoView({ behavior: 'smooth', block: 'center' });
                            }}
                            sx={{ p: 0, border: 0, bgcolor: 'transparent', color: '#B45309', fontWeight: 700, textDecoration: 'underline', cursor: 'pointer', font: 'inherit' }}
                          >
                            sửa thông tin nhận tiền
                          </Box>
                          .
                        </Typography>
                        {/* Số điện thoại khách ngay tại đây để gọi xác nhận lại (không phải cuộn lên tìm) */}
                        {data.customerPhone && (
                          <Box sx={{ display: 'flex', alignItems: 'center', gap: 0.5, mt: 0.5, flexWrap: 'wrap' }}>
                            <Typography fontSize={12.5} color="#92400E">
                              SĐT khách: <strong>{data.customerPhone}</strong>
                            </Typography>
                            <Button
                              size="small"
                              onClick={() => {
                                navigator.clipboard?.writeText(String(data.customerPhone)).catch(() => {});
                                setPhoneCopied(true);
                                setTimeout(() => setPhoneCopied(false), 1500);
                              }}
                              sx={{ minWidth: 0, px: 1, py: 0, textTransform: 'none', fontWeight: 700, color: '#B45309' }}
                            >
                              {phoneCopied ? 'Đã chép' : 'Sao chép'}
                            </Button>
                          </Box>
                        )}
                      </Box>
                    </Box>
                  </Box>
                </Box>

                {/* BƯỚC 3: XÁC NHẬN ĐÃ CHUYỂN — bắt buộc mới cho bấm "Xác nhận hoàn tất" (tránh hoàn tất khi chưa trả tiền khách) */}
                {finalTotalRefund > 0 && (
                  <Box
                    component="label"
                    sx={{
                      ...cardSx,
                      display: 'block',
                      cursor: processing ? 'default' : 'pointer',
                      bgcolor: transferConfirmed ? '#F0FDF4' : '#FFF',
                      borderColor: transferConfirmed ? '#86EFAC' : COLORS.border,
                      transition: 'all .15s'
                    }}
                  >
                    {stepHead(3, 'Xác nhận đã chuyển khoản', transferConfirmed)}
                    <Box sx={{ display: 'flex', alignItems: 'flex-start', gap: 1 }}>
                      <Checkbox
                        size="small"
                        checked={transferConfirmed}
                        disabled={processing}
                        onChange={(e) => setTransferConfirmed(e.target.checked)}
                        sx={{ p: 0.25 }}
                      />
                      <Typography fontSize={13} color={COLORS.text} sx={{ pt: 0.25 }}>
                        Tôi đã chuyển <strong>{formatPrice(finalTotalRefund)}</strong> cho <strong>{accountName}</strong> và app ngân hàng báo
                        giao dịch <strong>thành công</strong>.
                      </Typography>
                    </Box>
                    {!transferConfirmed && (
                      <Typography fontSize={12} color={COLORS.muted} sx={{ mt: 0.75, pl: 4 }}>
                        Tích ô này rồi bấm “Xác nhận hoàn tất & nhập kho” bên dưới. Đã tích thì không sửa được số tiền nữa (bỏ tích để sửa).
                      </Typography>
                    )}
                  </Box>
                )}
              </Box>
            </Box>
          );
        })()}

        {/* Bỏ khung giải thích "Quy trình Cửa hàng xác nhận" (tên bảng / cột kỹ thuật, không cần cho người dùng) */}
      </DialogContent>

      {/* Nút theo đúng bước (khớp backend: Duyệt -> Nhận hàng -> Kiểm hàng & hoàn tiền), mỗi bước một nút chính.
          Từ chối (bước Chờ duyệt / Đã duyệt) nằm bên trái, xa nút chính để khó bấm nhầm. Xong / từ chối rồi thì chỉ còn Đóng. */}
      <DialogActions sx={{ px: 3, py: 2, gap: 1, display: status === 'COMPLETED' || status === 'REJECTED' ? 'none' : 'flex' }}>
        {(status === 'PENDING' || status === 'APPROVED') && (
          <Button
            variant="outlined"
            color="error"
            disabled={processing}
            onClick={() => {
              // Mở hộp nhập lý do từ chối (bắt buộc, khách sẽ xem được)
              setRejectReason('');
              setRejectOpen(true);
            }}
            sx={{ textTransform: 'none', fontWeight: 600 }}
          >
            Từ chối
          </Button>
        )}

        <Box sx={{ flex: 1 }} />

        {status === 'PENDING' && (
          <Button
            variant="contained"
            disabled={processing}
            onClick={() => handleAction('APPROVE')}
            sx={primaryActionSx}
          >
            Duyệt yêu cầu
          </Button>
        )}

        {status === 'APPROVED' && notShippedYet && (
          <Typography fontSize={12} color={COLORS.muted} sx={{ mr: 1 }}>
            Chờ khách báo đã gửi hàng (mã vận đơn)
          </Typography>
        )}

        {status === 'APPROVED' && (
          <Button
            variant="contained"
            // Đơn có tài khoản khách: chỉ bấm được khi khách đã báo gửi hàng (khớp backend RECEIVE)
            disabled={processing || notShippedYet}
            title={notShippedYet ? 'Khách chưa báo đã gửi hàng, chưa thể ghi nhận nhận hàng' : undefined}
            onClick={() => handleAction('RECEIVE')}
            sx={primaryActionSx}
          >
            Đã nhận hàng
          </Button>
        )}

        {status === 'RECEIVED' &&
          (!showCompleteForm ? (
            <Button
              variant="contained"
              disabled={processing}
              onClick={() => {
                setTransferConfirmed(false);
                // Lỗi do Shop: điền sẵn cước khách khai theo biên lai (nhân viên đối chiếu ảnh rồi sửa nếu sai); khách đổi ý: 0
                setShippingReimbursement(
                  data.returnShippingPayer === 'SHOP' && data.customerShippingFee != null ? Number(data.customerShippingFee) : 0
                );
                setShowCompleteForm(true);
              }}
              sx={primaryActionSx}
            >
              Kiểm hàng & hoàn tiền
            </Button>
          ) : (
            <Button
              variant="contained"
              // Hoàn tiền online (có tài khoản khách, tổng > 0): phải tích "đã chuyển khoản" trước
              disabled={processing || (needsTransferConfirm && !transferConfirmed)}
              title={needsTransferConfirm && !transferConfirmed ? 'Chuyển khoản cho khách xong rồi tích xác nhận để hoàn tất' : undefined}
              startIcon={processing ? <CircularProgress size={16} color="inherit" /> : undefined}
              onClick={handleConfirmComplete}
              sx={primaryActionSx}
            >
              {processing ? 'Đang hoàn tất...' : 'Xác nhận hoàn tất & nhập kho'}
            </Button>
          ))}
      </DialogActions>

      {/* Hộp nhập lý do từ chối (bắt buộc, ≥ 5 ký tự): chọn nhanh lý do hay gặp hoặc tự gõ */}
      <Dialog open={rejectOpen} onClose={() => !processing && setRejectOpen(false)} maxWidth="sm" fullWidth>
        <DialogTitle sx={{ fontWeight: 700, color: COLORS.text }}>Từ chối yêu cầu #{data.returnRequestId}</DialogTitle>
        <DialogContent>
          <Typography fontSize={13} color={COLORS.muted} sx={{ mb: 1.25 }}>
            Lý do sẽ được gửi cho khách qua thông báo và hiện trong đơn hàng của khách.
          </Typography>
          <Box sx={{ display: 'flex', flexWrap: 'wrap', gap: 1, mb: 1.5 }}>
            {REJECT_REASONS.map((text) => (
              <Chip
                key={text}
                label={text}
                size="small"
                clickable
                color={rejectReason === text ? 'error' : 'default'}
                variant={rejectReason === text ? 'filled' : 'outlined'}
                onClick={() => setRejectReason(text)}
              />
            ))}
          </Box>
          <Typography component="label" htmlFor="reject-reason" fontSize={12} fontWeight={600} color={COLORS.text} sx={{ display: 'block', mb: 0.5 }}>
            Lý do từ chối <span style={{ color: COLORS.red }}>*</span>
          </Typography>
          <TextField
            id="reject-reason"
            autoFocus
            fullWidth
            multiline
            minRows={3}
            placeholder="Chọn ở trên hoặc tự nhập lý do..."
            value={rejectReason}
            onChange={(e) => setRejectReason(e.target.value.slice(0, 500))}
            helperText={`${rejectReason.trim().length}/500 · tối thiểu 5 ký tự`}
            slotProps={{ formHelperText: { sx: { mx: 0 } } }}
          />
          {error && rejectOpen && (
            <Alert severity="error" sx={{ mt: 1.5, fontSize: 13 }}>
              {error}
            </Alert>
          )}
        </DialogContent>
        <DialogActions sx={{ px: 3, pb: 2 }}>
          <Button onClick={() => setRejectOpen(false)} disabled={processing} sx={{ textTransform: 'none', color: COLORS.muted }}>
            Hủy
          </Button>
          <Button
            variant="contained"
            color="error"
            disableElevation
            disabled={processing || rejectReason.trim().length < 5}
            onClick={() => handleAction('REJECT', null, null, { note: rejectReason.trim() })}
            sx={{ textTransform: 'none', fontWeight: 700 }}
          >
            {processing ? 'Đang từ chối...' : 'Xác nhận từ chối'}
          </Button>
        </DialogActions>
      </Dialog>

    </Dialog>
  );
}
