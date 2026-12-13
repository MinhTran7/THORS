import { useState, useEffect } from 'react';
import { useParams, Link as RouterLink, useNavigate } from 'react-router-dom';
import {
  Box,
  Container,
  Typography,
  Paper,
  Stack,
  Button,
  Chip,
  Divider,
  TextField,
  CircularProgress,
  Alert,
  Table,
  TableBody,
  TableCell,
  TableContainer,
  TableHead,
  TableRow,
  Stepper,
  Step,
  StepLabel,
  Card,
  CardContent,
  IconButton,
  Tooltip
} from '@mui/material';
import {
  CarOutlined,
  CheckCircleOutlined,
  ClockCircleOutlined,
  CopyOutlined,
  EyeInvisibleOutlined,
  LockOutlined,
  RollbackOutlined,
  SafetyCertificateOutlined,
  ShoppingOutlined,
  UnlockOutlined,
  ArrowLeftOutlined
} from '@ant-design/icons';
import { confirmReceivedPublic, submitRefundAccountPublic, trackOrderPublic } from '../../services/returnService';
import RefundAccountForm, { validateRefundAccount } from './components/RefundAccountForm';
import { VIETNAMESE_BANKS } from 'utils/vietqr';
import CustomerReturnDialog from '../returns/CustomerReturnDialog';
import { RETURN_STATUS, orderStatusMeta, shipmentStatusLabel, formatVnd } from './constants';
import { carrierLabel } from './orderActions';
import { useAuth } from 'features/auth/AuthProvider';
import PropTypes from 'prop-types';
import { C, CARD_SHADOW, FONT_URL, RADIUS, SANS } from 'features/shop/storeTheme';
import { StatusText, pageTitleSx } from './storeStyle';

// Màu theo giao diện cửa hàng (storeTheme): chữ đen, viền be, nhấn đỏ đô
const COLORS = {
  text: C.ink,
  muted: C.muted,
  border: C.line,
  primary: C.accent,
  primaryLight: '#F5ECEC',
  success: '#2F6B3F',
  warning: '#8A5A00',
  danger: '#C2185B'
};

/**
 * Khung trang tra cứu: nền kem + nạp font cửa hàng; mọi thẻ / nút / bảng / thanh tiến trình bên trong lấy kiểu cửa hàng
 * (thẻ trắng bo 24px có bóng nhẹ, nút đen bo 14px, chữ Be Vietnam Pro) cho giống trang chi tiết đơn của khách.
 */
function TrackingShell({ sx, children }) {
  useEffect(() => {
    if (document.querySelector(`link[href="${FONT_URL}"]`)) return;
    const link = document.createElement('link');
    link.rel = 'stylesheet';
    link.href = FONT_URL;
    document.head.appendChild(link);
  }, []);
  return (
    <Box sx={{ bgcolor: C.cream, minHeight: '100vh' }}>
      {/* Phải là Container của MUI (không phải TrackingShell), nếu không khung tự gọi lại chính nó vô hạn và treo trang */}
      <Container maxWidth="lg" sx={{ ...trackingSx, ...sx }}>
        {children}
      </Container>
    </Box>
  );
}

TrackingShell.propTypes = { sx: PropTypes.object, children: PropTypes.node };

const trackingSx = {
  color: C.ink,
  '&, & .MuiTypography-root, & .MuiButton-root, & .MuiChip-root, & .MuiTableCell-root, & .MuiStepLabel-label, & .MuiAlert-message': {
    fontFamily: SANS
  },
  '& .MuiPaper-root': { borderRadius: RADIUS.card, boxShadow: CARD_SHADOW, border: 'none' },
  '& .MuiButton-contained': {
    bgcolor: C.ink,
    color: '#fff',
    borderRadius: RADIUS.box,
    boxShadow: 'none',
    textTransform: 'none',
    fontWeight: 700,
    '&:hover': { bgcolor: '#333', boxShadow: 'none' },
    // Nút bị khóa phải nhìn ra là không bấm được
    '&.Mui-disabled': { bgcolor: '#E5E0D8', color: '#9A948B' }
  },
  '& .MuiButton-outlined': { borderColor: C.ink, color: C.ink, borderRadius: RADIUS.box, textTransform: 'none', fontWeight: 700 },
  '& .MuiButton-text': { color: C.ink },
  '& .MuiTableCell-root': { borderColor: C.line },
  '& .MuiTableHead-root .MuiTableCell-root': { color: C.muted, fontWeight: 700, bgcolor: C.cream },
  // Thanh tiến trình giống trang chi tiết đơn: xong = đen, đang chờ = đỏ đô, chưa tới = nhạt
  '& .MuiStepIcon-root': { color: '#D9D3CA' },
  '& .MuiStepIcon-root.Mui-completed': { color: C.ink },
  '& .MuiStepIcon-root.Mui-active': { color: C.accent },
  '& .MuiStepLabel-label.Mui-completed': { color: C.ink, fontWeight: 500 },
  '& .MuiStepLabel-label.Mui-active': { color: C.accent, fontWeight: 700 },
  '& .MuiStepConnector-line': { borderColor: '#CFC8BD' }
};

/**
 * Khối giới thiệu website cho khách mua qua Facebook / tại quầy mở link tra cứu đơn:
 * lợi ích đặt hàng trên web + nút vào cửa hàng / tạo tài khoản.
 */
const PROMO_PERKS = [
  ['Xem đủ mẫu, size, màu', 'Ảnh thật và tồn kho cập nhật, không cần chờ nhắn tin hỏi hàng.'],
  ['Ưu đãi đơn online', 'Mã giảm giá và chương trình khuyến mãi áp dụng ngay khi thanh toán.'],
  ['Theo dõi & đổi trả dễ dàng', 'Mọi đơn hàng nằm trong tài khoản, gửi yêu cầu đổi trả trực tuyến.']
];

function ShopPromo() {
  const auth = useAuth();
  const loggedIn = Boolean(auth?.account);

  return (
    <Box sx={{ mb: 3 }}>
      <Box
        sx={{
          p: { xs: 3, sm: 4 },
          borderRadius: RADIUS.card,
          bgcolor: C.ink,
          color: '#fff',
          display: 'grid',
          gridTemplateColumns: { xs: '1fr', md: '1.1fr 1fr' },
          gap: { xs: 3, md: 4 },
          alignItems: 'center'
        }}
      >
        <Box>
          <Typography sx={{ fontFamily: SANS, fontSize: 12, fontWeight: 700, letterSpacing: '0.12em', color: '#E9C9C9' }}>
            MUA SẮM TRÊN WEBSITE THORS
          </Typography>
          <Typography sx={{ fontFamily: SANS, fontSize: { xs: 22, sm: 28 }, fontWeight: 800, lineHeight: 1.25, mt: 1, color: '#fff' }}>
            Lần sau đặt trực tiếp trên website, nhanh hơn nhắn tin
          </Typography>
          <Stack direction={{ xs: 'column', sm: 'row' }} spacing={1.5} sx={{ mt: 2.5 }}>
            <Button
              component={RouterLink}
              to="/"
              sx={{
                bgcolor: '#fff',
                color: C.ink,
                fontWeight: 700,
                textTransform: 'none',
                borderRadius: RADIUS.box,
                px: 3,
                py: 1.1,
                '&:hover': { bgcolor: '#F1EDE6' }
              }}
            >
              Khám phá cửa hàng
            </Button>
            {!loggedIn && (
              <Button
                component={RouterLink}
                to="/register"
                sx={{
                  color: '#fff !important',
                  border: '1px solid rgba(255,255,255,0.6)',
                  fontWeight: 700,
                  textTransform: 'none',
                  borderRadius: RADIUS.box,
                  px: 3,
                  py: 1.1,
                  '&:hover': { borderColor: '#fff', bgcolor: 'rgba(255,255,255,0.08)' }
                }}
              >
                Tạo tài khoản
              </Button>
            )}
          </Stack>
        </Box>
        <Stack spacing={1.75}>
          {PROMO_PERKS.map(([title, text]) => (
            <Box key={title} sx={{ display: 'flex', gap: 1.5 }}>
              <CheckCircleOutlined style={{ fontSize: 18, color: '#E9C9C9', marginTop: 2 }} />
              <Box>
                <Typography sx={{ fontFamily: SANS, fontSize: 14.5, fontWeight: 700, color: '#fff' }}>{title}</Typography>
                <Typography sx={{ fontFamily: SANS, fontSize: 13, color: 'rgba(255,255,255,0.72)' }}>{text}</Typography>
              </Box>
            </Box>
          ))}
        </Stack>
      </Box>
    </Box>
  );
}

/** Một dòng thông tin trong thẻ: nhãn nhạt bên trái, giá trị bên phải (giống trang chi tiết đơn của khách). */
function InfoRow({ label, children }) {
  return (
    <Box sx={{ display: 'flex', justifyContent: 'space-between', alignItems: 'flex-start', gap: 2, py: 0.75 }}>
      <Typography sx={{ fontSize: 14, color: COLORS.muted, flexShrink: 0 }}>{label}</Typography>
      <Box sx={{ fontSize: 14, fontWeight: 500, color: COLORS.text, textAlign: 'right', minWidth: 0, wordBreak: 'break-word' }}>{children}</Box>
    </Box>
  );
}

InfoRow.propTypes = { label: PropTypes.node, children: PropTypes.node };

// Tiêu đề thẻ thông tin
const cardTitleSx = { fontSize: 16, fontWeight: 700, color: COLORS.text };

const STEP_LABELS = ['Đặt hàng', 'Xác nhận đơn', 'Đang vận chuyển', 'Đã giao hàng', 'Hoàn tất'];

function getActiveStepIndex(orderStatus, shipmentStatus) {
  if (!orderStatus) return 0;
  if (['CANCELLED', 'REJECTED', 'EXPIRED'].includes(orderStatus)) return -1;
  // Hoàn tất: mọi bước (kể cả bước cuối) đều đã xong
  if (orderStatus === 'COMPLETED') return STEP_LABELS.length;
  if (orderStatus === 'DELIVERED' || shipmentStatus === 'DELIVERED') return 3;
  if (['SHIPPING', 'AWAITING_PICKUP'].includes(orderStatus) || ['IN_TRANSIT', 'AWAITING_PICKUP'].includes(shipmentStatus)) {
    return 2;
  }
  if (['PENDING_CONFIRMATION', 'PROCESSING', 'AWAITING_PAYMENT'].includes(orderStatus)) {
    return 1;
  }
  return 0;
}

export default function OrderTrackingPage() {
  const { orderNumber } = useParams();
  const navigate = useNavigate();

  const [order, setOrder] = useState(null);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState('');

  // Security 4-digit PIN unlock
  const [phonePin, setPhonePin] = useState('');
  const [verifyingPin, setVerifyingPin] = useState(false);
  const [pinError, setPinError] = useState('');
  const [copiedCode, setCopiedCode] = useState(false);

  // Return Dialog
  const [returnDialogOpen, setReturnDialogOpen] = useState(false);
  const [successBanner, setSuccessBanner] = useState('');

  const loadTracking = async (pin = '') => {
    if (!orderNumber) return;
    try {
      setLoading(true);
      setError('');
      setPinError('');
      const data = await trackOrderPublic(orderNumber, pin);
      setOrder(data);
    } catch (err) {
      console.error('Track order error:', err);
      setError(err?.message || 'Không tìm thấy thông tin đơn hàng hoặc mã tra cứu không hợp lệ.');
    } finally {
      setLoading(false);
      setVerifyingPin(false);
    }
  };

  useEffect(() => {
    loadTracking();
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [orderNumber]);

  const handleVerifyPin = async (e) => {
    e.preventDefault();
    // Kiểm tra trước khi gửi: đúng 4 chữ số (gõ sai định dạng không bị tính vào 5 lần sai của server)
    const pin = phonePin.trim();
    if (!pin) {
      setPinError('Vui lòng nhập 4 số cuối số điện thoại người nhận.');
      return;
    }
    if (!/^\d{4}$/.test(pin)) {
      setPinError('Vui lòng nhập đúng 4 chữ số cuối của số điện thoại.');
      return;
    }
    setVerifyingPin(true);
    try {
      const data = await trackOrderPublic(orderNumber, phonePin.trim());
      setOrder(data);
      if (!data.verified) {
        setPinError('Số điện thoại không khớp với người nhận của đơn hàng này.');
      } else {
        setPinError('');
      }
    } catch (err) {
      setPinError(err?.message || 'Xác minh thất bại.');
    } finally {
      setVerifyingPin(false);
    }
  };

  // Đơn đã thanh toán bị hủy / từ chối ("Chờ hoàn tiền"): khách tự khai tài khoản nhận hoàn, lưu thẳng vào đơn
  // (chủ shop thấy ngay ở chi tiết đơn để quét VietQR chuyển trả). Dùng lại 4 số cuối SĐT vừa xác thực.
  const EMPTY_REFUND = { bankBin: '', bankName: '', accountNumber: '', accountName: '' };
  const [refundForm, setRefundForm] = useState(EMPTY_REFUND);
  const [refundEditing, setRefundEditing] = useState(false);
  const [refundSaving, setRefundSaving] = useState(false);
  const [refundError, setRefundError] = useState('');

  const handleSubmitRefund = async () => {
    const invalid = validateRefundAccount(refundForm);
    if (invalid) {
      setRefundError(invalid);
      return;
    }
    setRefundSaving(true);
    setRefundError('');
    try {
      const data = await submitRefundAccountPublic(orderNumber, phonePin.trim(), refundForm);
      setOrder(data);
      setRefundEditing(false);
      setRefundForm(EMPTY_REFUND);
      setSuccessBanner('Đã gửi tài khoản nhận hoàn tiền. Shop sẽ chuyển khoản hoàn cho bạn sớm nhất.');
    } catch (err) {
      setRefundError(err?.message || 'Không gửi được tài khoản, vui lòng thử lại.');
    } finally {
      setRefundSaving(false);
    }
  };

  // Khách xác nhận đã nhận hàng (đơn "Đã giao" => "Hoàn tất"); dùng lại 4 số cuối SĐT vừa xác thực
  const [confirmingReceived, setConfirmingReceived] = useState(false);
  const [receivedError, setReceivedError] = useState('');

  const handleConfirmReceived = async () => {
    if (!window.confirm('Xác nhận bạn đã nhận đủ hàng và hoàn tất đơn hàng này?')) return;
    setConfirmingReceived(true);
    setReceivedError('');
    try {
      const data = await confirmReceivedPublic(orderNumber, phonePin.trim());
      setOrder(data);
      setSuccessBanner('Cảm ơn bạn! Đơn hàng đã được xác nhận hoàn tất.');
    } catch (err) {
      setReceivedError(err?.message || 'Không xác nhận được, vui lòng thử lại.');
    } finally {
      setConfirmingReceived(false);
    }
  };

  const handleCopyTrackingNumber = () => {
    if (!order?.trackingNumber) return;
    navigator.clipboard?.writeText(order.trackingNumber);
    setCopiedCode(true);
    setTimeout(() => setCopiedCode(false), 2000);
  };

  const activeStep = getActiveStepIndex(order?.orderStatus, order?.shipmentStatus);
  const isCanceled = ['CANCELLED', 'REJECTED', 'EXPIRED'].includes(order?.orderStatus);

  // Can request return if delivered/completed and not having active return
  // Còn sản phẩm trả được (đã trả hết thì thôi) và chưa có phiếu trả hàng
  const canRequestReturn =
    ['DELIVERED', 'COMPLETED'].includes(order?.orderStatus) &&
    !order?.activeReturnId &&
    (order?.items || []).some((item) => Number(item.quantityReturnable) > 0);

  if (loading) {
    return (
      <TrackingShell sx={{ py: 8, textAlign: 'center' }}>
        <CircularProgress size={40} sx={{ color: COLORS.primary, mb: 2 }} />
        <Typography color={COLORS.muted}>Đang tra cứu hành trình đơn hàng...</Typography>
      </TrackingShell>
    );
  }

  if (error || !order) {
    return (
      <TrackingShell sx={{ py: 6 }}>
        <Paper elevation={0} sx={{ p: 4, textAlign: 'center', border: `1px solid ${COLORS.border}`, borderRadius: 3 }}>
          <ShoppingOutlined style={{ fontSize: 50, color: COLORS.muted, marginBottom: 16 }} />
          <Typography variant="h6" fontWeight={700} color={COLORS.text} gutterBottom>
            Không tìm thấy thông tin đơn hàng
          </Typography>
          <Typography variant="body2" color={COLORS.muted} sx={{ maxWidth: 480, mx: 'auto', mb: 3 }}>
            {error || 'Mã đơn hàng bạn vừa truy cập không tồn tại hoặc đã bị xóa khỏi hệ thống.'}
          </Typography>
          <Button
            variant="contained"
            component={RouterLink}
            to="/"
            startIcon={<ArrowLeftOutlined />}
            sx={{ bgcolor: COLORS.primary, textTransform: 'none', fontWeight: 600 }}
          >
            Quay về Cửa hàng
          </Button>
        </Paper>
      </TrackingShell>
    );
  }

  const statusMeta = orderStatusMeta(order.orderStatus);

  return (
    <TrackingShell sx={{ py: 4 }}>
      {/* Bỏ thanh trên cùng ("Trang chủ Cửa hàng"): băng giới thiệu bên dưới đã có nút "Khám phá cửa hàng" */}
      {/* GIỚI THIỆU WEBSITE (đầu trang): kéo khách Facebook / tại quầy sang mua online */}
      <ShopPromo />

      {successBanner && (
        <Alert severity="success" sx={{ mb: 3 }} onClose={() => setSuccessBanner('')}>
          {successBanner}
        </Alert>
      )}

      {/* HEADER CARD */}
      <Paper
        elevation={0}
        sx={{
          p: 3,
          mb: 3,
          borderRadius: 3,
          border: `1px solid ${COLORS.border}`,
          bgcolor: '#fff'
        }}
      >
        <Stack direction={{ xs: 'column', sm: 'row' }} spacing={2} sx={{ justifyContent: 'space-between', alignItems: { sm: 'center' } }}>
          <Box>
            <Typography fontSize={12} fontWeight={700} color={COLORS.primary} sx={{ textTransform: 'uppercase', letterSpacing: 0.8 }}>
              Mã đơn hàng
            </Typography>
            <Typography sx={{ ...pageTitleSx, fontSize: { xs: 24, sm: 30 }, mt: 0.5 }}>{order.orderNumber}</Typography>
            <Typography fontSize={12} color={COLORS.muted} sx={{ mt: 0.5 }}>
              {/* API trả về orderDate (trước đây đọc nhầm createdAt nên luôn hiện "—") */}
              Thời gian đặt:{' '}
              {order.orderDate || order.createdAt ? new Date(order.orderDate || order.createdAt).toLocaleString('vi-VN') : '—'}
            </Typography>
          </Box>
          <Box sx={{ textAlign: { sm: 'right' } }}>
            <StatusText tone={statusMeta.tone} label={statusMeta.label} sx={{ fontSize: 13 }} />
            <Typography fontSize={13} fontWeight={600} color={COLORS.text} sx={{ mt: 0.8 }}>
              Tổng tiền: {formatVnd(order.totalAmount)}
            </Typography>
          </Box>
        </Stack>

        {/* STEPPER PROGRESS */}
        <Box sx={{ mt: 4, mb: 1 }}>
          {isCanceled ? (
            <>
              <Alert severity="error" sx={{ borderRadius: 2 }}>
                Đơn hàng này đã bị hủy hoặc từ chối xử lý.
              </Alert>
              {order.paymentStatus === 'REFUNDED' && (
                <Alert severity="success" sx={{ borderRadius: 2, mt: 1.5 }}>
                  Shop đã chuyển khoản hoàn {formatVnd(order.totalAmount)} cho đơn này. Bạn kiểm tra tài khoản giúp shop nhé!
                </Alert>
              )}
              {/* Đã thanh toán mà đơn bị hủy: khai tài khoản nhận hoàn tiền ngay tại đây */}
              {order.paymentStatus === 'REFUND_PENDING' && (
                <Box sx={{ mt: 1.5, p: 2, border: `1px solid ${COLORS.border}`, borderRadius: 2, bgcolor: '#FFFDF7' }}>
                  <Typography fontSize={14} fontWeight={700} color={COLORS.text}>
                    Hoàn tiền {formatVnd(order.totalAmount)}
                  </Typography>
                  {!order.verified ? (
                    <Typography fontSize={13} color={COLORS.muted} sx={{ mt: 0.5 }}>
                      Đơn đã được thanh toán nên shop sẽ hoàn tiền cho bạn. Nhập 4 số cuối SĐT người nhận ở mục &quot;Người nhận&quot;
                      bên dưới để khai tài khoản nhận tiền hoàn.
                    </Typography>
                  ) : order.refundAccountLast4 && !refundEditing ? (
                    <Stack
                      direction={{ xs: 'column', sm: 'row' }}
                      spacing={1}
                      sx={{ mt: 0.75, alignItems: { sm: 'center' }, justifyContent: 'space-between' }}
                    >
                      <Typography fontSize={13} color={COLORS.text}>
                        Shop sẽ chuyển khoản hoàn vào tài khoản{' '}
                        <b>
                          {VIETNAMESE_BANKS.find((b) => b.bin === order.refundBankBin)?.shortName || order.refundBankBin} ••••
                          {order.refundAccountLast4}
                        </b>
                        {order.refundAccountName ? ` · ${order.refundAccountName}` : ''}.
                      </Typography>
                      <Button
                        variant="outlined"
                        size="small"
                        onClick={() => {
                          setRefundEditing(true);
                          setRefundError('');
                        }}
                        sx={{ textTransform: 'none', fontWeight: 700, flexShrink: 0 }}
                      >
                        Đổi tài khoản
                      </Button>
                    </Stack>
                  ) : (
                    <Box sx={{ mt: 1.25 }}>
                      <Typography fontSize={13} color={COLORS.muted} sx={{ mb: 1.5 }}>
                        Nhập tài khoản ngân hàng cá nhân để nhận lại tiền. Shop nhận được ngay và chuyển khoản hoàn cho bạn.
                      </Typography>
                      <RefundAccountForm
                        value={refundForm}
                        onChange={(v) => {
                          setRefundForm(v);
                          if (refundError) setRefundError('');
                        }}
                        disabled={refundSaving}
                      />
                      {refundError && (
                        <Typography role="alert" fontSize={12} color={COLORS.danger} sx={{ mt: 1 }}>
                          {refundError}
                        </Typography>
                      )}
                      <Stack direction="row" spacing={1} sx={{ mt: 1.5, justifyContent: 'flex-end' }}>
                        {order.refundAccountLast4 && (
                          <Button
                            disabled={refundSaving}
                            onClick={() => {
                              setRefundEditing(false);
                              setRefundForm(EMPTY_REFUND);
                              setRefundError('');
                            }}
                            sx={{ textTransform: 'none', fontWeight: 600, color: COLORS.muted }}
                          >
                            Hủy
                          </Button>
                        )}
                        <Button
                          variant="contained"
                          disableElevation
                          disabled={refundSaving}
                          onClick={handleSubmitRefund}
                          startIcon={refundSaving ? <CircularProgress size={14} color="inherit" /> : null}
                          sx={{ bgcolor: COLORS.primary, textTransform: 'none', fontWeight: 700 }}
                        >
                          {refundSaving ? 'Đang gửi...' : 'Gửi tài khoản nhận hoàn'}
                        </Button>
                      </Stack>
                    </Box>
                  )}
                </Box>
              )}
            </>
          ) : (
            <Stepper activeStep={activeStep} alternativeLabel>
              {STEP_LABELS.map((label, index) => (
                <Step key={label} completed={activeStep > index}>
                  <StepLabel
                    slotProps={{
                      stepIcon: {
                        sx: {
                          '&.Mui-completed': { color: COLORS.success },
                          '&.Mui-active': { color: COLORS.primary }
                        }
                      }
                    }}
                  >
                    <Typography fontSize={12} fontWeight={activeStep === index ? 700 : 500}>
                      {label}
                    </Typography>
                  </StepLabel>
                </Step>
              ))}
            </Stepper>
          )}
        </Box>

        {/* XÁC NHẬN ĐÃ NHẬN HÀNG: đơn "Đã giao" => khách bấm để hoàn tất ngay (không bấm thì tự hoàn tất sau 3 ngày) */}
        {order.orderStatus === 'DELIVERED' && (
          <Box
            sx={{
              mt: 2.5,
              p: 2,
              borderRadius: 2.5,
              bgcolor: order.verified ? '#F0FCFE' : '#F8FAFC',
              border: `1px solid ${order.verified ? '#8EECF5' : COLORS.border}`,
              display: 'flex',
              flexDirection: { xs: 'column', sm: 'row' },
              alignItems: { sm: 'center' },
              justifyContent: 'space-between',
              gap: 1.5
            }}
          >
            <Box>
              <Typography fontSize={14} fontWeight={800} color={COLORS.text}>
                Bạn đã nhận được hàng?
              </Typography>
              <Typography fontSize={12.5} color={COLORS.muted} sx={{ mt: 0.25 }}>
                {order.verified
                  ? 'Bấm xác nhận để hoàn tất đơn hàng. Nếu không xác nhận, đơn sẽ tự hoàn tất sau 3 ngày kể từ khi giao.'
                  : 'Nhập 4 số cuối số điện thoại người nhận ở mục "Người nhận hàng" bên dưới để xác nhận đã nhận hàng.'}
              </Typography>
              {receivedError && (
                <Typography fontSize={12.5} color="#B91C1C" fontWeight={600} sx={{ mt: 0.5 }}>
                  {receivedError}
                </Typography>
              )}
            </Box>
            <Button
              variant="contained"
              disabled={!order.verified || confirmingReceived}
              onClick={handleConfirmReceived}
              startIcon={confirmingReceived ? <CircularProgress size={14} color="inherit" /> : null}
              sx={{
                flexShrink: 0,
                height: 42,
                px: 2.5,
                borderRadius: 2.5,
                bgcolor: '#8EECF5',
                color: '#0F172A',
                fontWeight: 700,
                fontSize: 13.5,
                textTransform: 'none',
                boxShadow: 'none',
                '&:hover': { bgcolor: '#76E5EF', boxShadow: 'none' },
                '&.Mui-disabled': { bgcolor: '#E2E8F0', color: '#94A3B8' }
              }}
            >
              {confirmingReceived ? 'Đang xác nhận...' : 'Tôi đã nhận được hàng'}
            </Button>
          </Box>
        )}
      </Paper>

      {/* ACTIVE RETURN BANNER (IF ALREADY REQUESTED) */}
      {order.activeReturnId && (
        <Paper
          elevation={0}
          sx={{
            p: 2.5,
            mb: 3,
            bgcolor: order.activeReturnStatus === 'COMPLETED' ? '#F6FFED' : order.activeReturnStatus === 'REJECTED' ? '#FFF1F0' : '#FFFBE6',
            border: `1px solid ${
              order.activeReturnStatus === 'COMPLETED' ? '#B7EB8F' : order.activeReturnStatus === 'REJECTED' ? '#FFA39E' : '#FFE58F'
            }`,
            borderRadius: 3
          }}
        >
          <Stack
            direction={{ xs: 'column', sm: 'row' }}
            spacing={1.5}
            sx={{ justifyContent: 'space-between', alignItems: { sm: 'center' } }}
          >
            <Box>
              <Stack direction="row" spacing={1} sx={{ alignItems: 'center' }}>
                <RollbackOutlined style={{ fontSize: 18, color: '#D48806' }} />
                <Typography fontSize={14} fontWeight={700} color={COLORS.text}>
                  Yêu cầu trả hàng: {RETURN_STATUS[order.activeReturnStatus]?.label || order.activeReturnStatus}
                </Typography>
              </Stack>
              <Typography fontSize={12} color={COLORS.muted} sx={{ mt: 0.5 }}>
                Lý do: <strong>{order.activeReturnReason || 'Không có mô tả'}</strong>
              </Typography>
              {order.activeReturnStatus === 'PENDING' && (
                <Typography fontSize={12} color="#D48806" sx={{ mt: 0.5 }}>
                  ⏳ Cửa hàng đang tiếp nhận và xem xét yêu cầu trong vòng 24 giờ.
                </Typography>
              )}
              {order.activeReturnStatus === 'APPROVED' && (
                <Box sx={{ mt: 1.5, p: 1.5, bgcolor: '#FFF', border: '1px solid #B7EB8F', borderRadius: 2 }}>
                  <Typography fontSize={13} fontWeight={700} color="#389E0D" sx={{ mb: 0.5 }}>
                    ✓ Cửa hàng đã chấp thuận yêu cầu đổi trả!
                  </Typography>
                  <Typography fontSize={12} color={COLORS.text} sx={{ mb: 0.5 }}>
                    Quý khách vui lòng đóng gói hàng và gửi qua đơn vị vận chuyển (GHTK, Viettel Post, GHN, VNPost...): gọi nhân viên đến lấy hàng tận nơi hoặc mang ra bưu cục gần nhất, gửi về địa chỉ:
                  </Typography>
                  <Typography fontSize={12} fontWeight={700} color={COLORS.text}>
                    📍 Kho THORS: Số 123 Đường Cầu Giấy, P. Quan Hoa, Q. Cầu Giấy, Hà Nội
                  </Typography>
                  <Typography fontSize={12} color={COLORS.text}>
                    📞 Người nhận: Bộ phận Đổi trả THORS — SĐT: 038.686.8686
                  </Typography>
                  <Typography fontSize={11} color={COLORS.muted} sx={{ mt: 0.5 }}>
                    {/* Đơn Facebook: phí ship thỏa thuận với nhân viên qua Messenger, không áp quy định cước của đơn web */}
                    {order.facebookOrder
                      ? '* Cách gửi hàng và phí vận chuyển nhân viên sẽ trao đổi với quý khách qua Messenger. Shop kiểm nhận kiện hàng xong sẽ chuyển khoản hoàn tiền vào tài khoản ngân hàng của quý khách.'
                      : '* Quý khách thanh toán cước trực tiếp cho bên vận chuyển. Shop sẽ kiểm nhận kiện hàng và chuyển khoản hoàn tiền ngay vào tài khoản ngân hàng của quý khách.'}
                  </Typography>
                </Box>
              )}
              {order.activeReturnStatus === 'RECEIVED' && (
                <Typography fontSize={12} color="#0958D9" sx={{ mt: 0.5 }}>
                  📦 Shop đã nhận được kiện hàng hoàn về và đang kiểm tra chất lượng sản phẩm để chuyển khoản hoàn tiền.
                </Typography>
              )}
              {order.activeReturnStatus === 'COMPLETED' && (
                <Typography fontSize={12} color="#389E0D" sx={{ mt: 0.5, fontWeight: 600 }}>
                  🎉 Đã hoàn tất đổi trả & chuyển tiền thành công vào tài khoản ngân hàng của quý khách!
                </Typography>
              )}
              {order.activeReturnStatus === 'REJECTED' && (
                <Typography fontSize={12} color="#CF1322" sx={{ mt: 0.5 }}>
                  ✕ Rất tiếc, yêu cầu hoàn hàng không được chấp thuận (vui lòng liên hệ shop để được giải đáp).
                </Typography>
              )}
            </Box>
            <Chip label={`Mã phiếu: #${order.activeReturnId}`} size="small" sx={{ bgcolor: '#FFF', fontWeight: 600 }} />
          </Stack>
        </Paper>
      )}

      {/* MAIN DETAILS GRID */}
      {/* 2 thẻ chia đôi bằng CSS grid (MUI 9 bỏ Grid item xs nên Grid cũ làm thẻ co hẹp) */}
      <Box sx={{ display: 'grid', gridTemplateColumns: { xs: '1fr', sm: '1fr 1fr' }, gap: 3, mb: 3 }}>
        {/* SHIPPING / CARRIER CARD */}
        <Box>
          <Paper elevation={0} sx={{ p: 3, height: '100%', border: `1px solid ${COLORS.border}`, borderRadius: 3 }}>
            <Stack direction="row" spacing={1} sx={{ alignItems: 'center', mb: 1.5 }}>
              <CarOutlined style={{ fontSize: 18, color: COLORS.text }} />
              <Typography sx={cardTitleSx}>Vận chuyển</Typography>
            </Stack>

            {/* SELF / GHN... -> tên tiếng Việt */}
            <InfoRow label="Đơn vị">{order.shippingCarrier ? carrierLabel(order.shippingCarrier) : 'Chờ cập nhật'}</InfoRow>
            <InfoRow label="Mã vận đơn">
              {order.trackingNumber ? (
                <Box component="span" sx={{ display: 'inline-flex', alignItems: 'center', gap: 0.5, fontWeight: 700 }}>
                  {order.trackingNumber}
                  <Tooltip title={copiedCode ? 'Đã sao chép!' : 'Sao chép mã vận đơn'}>
                    <IconButton size="small" onClick={handleCopyTrackingNumber}>
                      {copiedCode ? <CheckCircleOutlined style={{ color: COLORS.success }} /> : <CopyOutlined />}
                    </IconButton>
                  </Tooltip>
                </Box>
              ) : (
                <Box component="span" sx={{ color: COLORS.muted }}>
                  Chưa có
                </Box>
              )}
            </InfoRow>
            <InfoRow label="Trạng thái">{shipmentStatusLabel(order.shipmentStatus)}</InfoRow>
          </Paper>
        </Box>

        {/* RECIPIENT & PRIVACY CARD */}
        <Box>
          <Paper elevation={0} sx={{ p: 3, height: '100%', border: `1px solid ${COLORS.border}`, borderRadius: 3 }}>
            <Stack direction="row" sx={{ justifyContent: 'space-between', alignItems: 'center', mb: 1.5 }}>
              <Stack direction="row" spacing={1} sx={{ alignItems: 'center' }}>
                {order.verified ? (
                  <SafetyCertificateOutlined style={{ fontSize: 18, color: COLORS.success }} />
                ) : (
                  <LockOutlined style={{ fontSize: 18, color: COLORS.warning }} />
                )}
                <Typography sx={cardTitleSx}>Người nhận</Typography>
              </Stack>
              <Chip
                label={order.verified ? 'Đã xác thực' : 'Bảo mật thông tin'}
                size="small"
                color={order.verified ? 'success' : 'default'}
                sx={{ fontSize: 11, fontWeight: 600 }}
              />
            </Stack>

            <InfoRow label="Họ tên">{order.customerName || 'Khách hàng'}</InfoRow>
            <InfoRow label="Điện thoại">{order.customerPhone || '—'}</InfoRow>
            <InfoRow label="Địa chỉ">{order.deliveryAddress || '—'}</InfoRow>

            {/* UNLOCK PROMPT FOR GUEST USERS */}
            {!order.verified && (
              <Box sx={{ mt: 2, pt: 1.5, borderTop: `1px dashed ${COLORS.border}` }}>
                <Typography fontSize={13} color={COLORS.muted} sx={{ mb: 1 }}>
                  Nhập 4 số cuối SĐT người nhận để xem đầy đủ địa chỉ và gửi yêu cầu đổi trả
                </Typography>
                <Box component="form" onSubmit={handleVerifyPin}>
                  <Stack direction="row" spacing={1}>
                    <TextField
                      size="small"
                      value={phonePin}
                      // Chỉ nhận chữ số, tối đa 4 ký tự; sửa ô thì ẩn lỗi cũ
                      onChange={(e) => {
                        setPhonePin(e.target.value.replace(/\D/g, '').slice(0, 4));
                        if (pinError) setPinError('');
                      }}
                      error={Boolean(pinError)}
                      slotProps={{
                        htmlInput: {
                          maxLength: 4,
                          inputMode: 'numeric',
                          pattern: '[0-9]*',
                          autoComplete: 'off',
                          'aria-label': '4 số cuối số điện thoại người nhận',
                          'aria-invalid': Boolean(pinError),
                          style: { fontSize: 13.5, padding: '8px 12px' }
                        }
                      }}
                      sx={{ flex: 1, '& .MuiOutlinedInput-root': { borderRadius: RADIUS.box } }}
                    />
                    <Button
                      variant="outlined"
                      size="small"
                      type="submit"
                      disabled={verifyingPin || phonePin.length !== 4}
                      startIcon={verifyingPin ? <CircularProgress size={12} /> : <UnlockOutlined />}
                      sx={{ textTransform: 'none', fontWeight: 700, px: 2.5, flexShrink: 0 }}
                    >
                      Mở khóa
                    </Button>
                  </Stack>
                  {pinError && (
                    <Typography role="alert" fontSize={12} color={COLORS.danger} sx={{ mt: 0.75 }}>
                      {pinError}
                    </Typography>
                  )}
                </Box>
              </Box>
            )}
          </Paper>
        </Box>
      </Box>

      {/* ITEMS IN ORDER */}
      <Paper elevation={0} sx={{ p: 3, mb: 3, border: `1px solid ${COLORS.border}`, borderRadius: 3 }}>
        <Typography sx={{ ...cardTitleSx, mb: 2 }}>Sản phẩm ({order.items?.length || 0})</Typography>

        <TableContainer>
          <Table size="small">
            <TableHead sx={{ bgcolor: '#F8FAFC' }}>
              <TableRow>
                <TableCell align="center" sx={{ fontSize: 12, fontWeight: 700, color: COLORS.muted, width: 56 }}>
                  STT
                </TableCell>
                <TableCell sx={{ fontSize: 12, fontWeight: 700, color: COLORS.muted }}>SẢN PHẨM</TableCell>
                <TableCell align="right" sx={{ fontSize: 12, fontWeight: 700, color: COLORS.muted }}>
                  ĐƠN GIÁ
                </TableCell>
                <TableCell align="center" sx={{ fontSize: 12, fontWeight: 700, color: COLORS.muted }}>
                  SỐ LƯỢNG
                </TableCell>
                <TableCell align="right" sx={{ fontSize: 12, fontWeight: 700, color: COLORS.muted }}>
                  THÀNH TIỀN
                </TableCell>
              </TableRow>
            </TableHead>
            <TableBody>
              {order.items?.map((item, index) => (
                <TableRow key={item.orderItemId} hover>
                  <TableCell align="center">
                    <Typography fontSize={12} color={COLORS.muted}>
                      {index + 1}
                    </Typography>
                  </TableCell>
                  <TableCell>
                    <Typography fontSize={13} fontWeight={600} color={COLORS.text}>
                      {item.productName}
                    </Typography>
                    <Typography fontSize={11} color={COLORS.muted}>
                      Size: {item.size} • Màu: {item.color}
                    </Typography>
                  </TableCell>
                  <TableCell align="right">
                    <Typography fontSize={12} color={COLORS.text}>
                      {formatVnd(item.unitPrice)}
                    </Typography>
                  </TableCell>
                  <TableCell align="center">
                    <Typography fontSize={12} color={COLORS.text}>
                      {item.quantityPurchased}
                    </Typography>
                  </TableCell>
                  <TableCell align="right">
                    <Typography fontSize={13} fontWeight={600} color={COLORS.text}>
                      {formatVnd(Number(item.unitPrice || 0) * (item.quantityPurchased || 1))}
                    </Typography>
                  </TableCell>
                </TableRow>
              ))}
            </TableBody>
          </Table>
        </TableContainer>
      </Paper>

      {/* CUSTOMER RETURN CALL-TO-ACTION */}
      {canRequestReturn && (
        <Paper
          elevation={0}
          sx={{
            p: 3,
            mb: 3,
            display: 'flex',
            flexDirection: { xs: 'column', sm: 'row' },
            alignItems: { sm: 'center' },
            justifyContent: 'space-between',
            gap: 2
          }}
        >
          <Box>
            <Typography sx={cardTitleSx}>Sản phẩm chưa vừa ý?</Typography>
            <Typography fontSize={13.5} color={COLORS.muted} sx={{ mt: 0.5 }}>
              {/* Chưa mở khóa (chưa nhập đúng 4 số cuối SĐT) thì chưa cho gửi yêu cầu */}
              {order.verified
                ? 'Gửi yêu cầu trả hàng và hoàn tiền trực tuyến, cửa hàng phản hồi trong 24 giờ.'
                : 'Nhập 4 số cuối SĐT người nhận ở mục "Người nhận" và bấm Mở khóa để gửi yêu cầu trả hàng.'}
            </Typography>
          </Box>
          <Button
            variant="contained"
            disabled={!order.verified}
            onClick={() => setReturnDialogOpen(true)}
            startIcon={<RollbackOutlined />}
            sx={{ px: 3, py: 1.1, flexShrink: 0 }}
          >
            Yêu cầu trả hàng
          </Button>
        </Paper>
      )}

      {/* SHOP CONTACT FOOTER */}
      <Box sx={{ textAlign: 'center', py: 2 }}>
        <Typography fontSize={13} color={COLORS.muted}>
          Cần hỗ trợ thêm về đơn hàng? Vui lòng liên hệ Hotline: <strong>038.686.8686</strong> hoặc nhắn tin trực tiếp qua Fanpage.
        </Typography>
      </Box>

      {/* CUSTOMER RETURN DIALOG */}
      {returnDialogOpen && (
        <CustomerReturnDialog
          open={returnDialogOpen}
          onClose={() => setReturnDialogOpen(false)}
          orderData={order}
          isPublic={true}
          verifiedPhone={phonePin}
          onSuccess={(msg) => {
            setSuccessBanner(msg);
            loadTracking(phonePin);
          }}
        />
      )}
    </TrackingShell>
  );
}
