import { useState } from 'react';
import { Alert, Box, Button, CircularProgress, Dialog, DialogActions, DialogContent, DialogTitle, IconButton, Stack, Tooltip, Typography } from '@mui/material';
import { CheckCircleFilled, CheckCircleOutlined, CloseOutlined, CopyOutlined, LinkOutlined, QrcodeOutlined, ReloadOutlined } from '@ant-design/icons';
import { C, money } from '../constants';

// Nút theo Design System THORS: cao 44, bo 10px, chữ thường; chính = nền xanh ngọc, phụ = viền mảnh nền trắng
const primaryBtnSx = {
  height: 44,
  px: 2.25,
  borderRadius: '10px',
  bgcolor: '#8EECF5',
  color: '#0F172A',
  fontWeight: 700,
  fontSize: 13.5,
  textTransform: 'none',
  boxShadow: 'none',
  '&:hover': { bgcolor: '#76E5EF', boxShadow: 'none' }
};
const outlineBtnSx = {
  height: 44,
  px: 2,
  borderRadius: '10px',
  border: '1px solid #E2E8F0',
  bgcolor: '#fff',
  color: '#1E293B',
  fontWeight: 600,
  fontSize: 13,
  textTransform: 'none',
  '&:hover': { bgcolor: '#F8FAFC', borderColor: '#CBD5E1' }
};

// Một dòng thông tin chuyển khoản: nhãn nhỏ phía trên, giá trị + nút sao chép (nếu có)
function InfoRow({ label, value, copyKey, copied, onCopy, valueSx }) {
  return (
    <Box>
      <Typography sx={{ fontSize: 12, color: '#64748B', fontWeight: 500 }}>{label}</Typography>
      <Stack direction="row" sx={{ alignItems: 'center', justifyContent: 'space-between', gap: 1 }}>
        <Typography sx={{ fontSize: 14, fontWeight: 700, color: '#0F172A', wordBreak: 'break-word', ...valueSx }}>{value || '—'}</Typography>
        {copyKey && value && (
          <Tooltip title={copied === copyKey ? 'Đã sao chép!' : `Sao chép ${label.toLowerCase()}`}>
            <IconButton size="small" aria-label={`Sao chép ${label.toLowerCase()}`} onClick={() => onCopy(String(value), copyKey)} sx={{ color: '#64748B' }}>
              {copied === copyKey ? <CheckCircleOutlined style={{ fontSize: 14, color: C.success }} /> : <CopyOutlined style={{ fontSize: 14 }} />}
            </IconButton>
          </Tooltip>
        )}
      </Stack>
    </Box>
  );
}

/** Hộp thoại mã QR VietQR / PayOS của đơn vừa chốt (bố cục theo hộp thanh toán PayOS của web). */
export default function PayosQrDialog({
  qrModal,
  setQrModal,
  handleManualPayCheck,
  handleConfirmPaid
}) {
  const [copied, setCopied] = useState(null);
  const close = () => setQrModal((prev) => ({ ...prev, open: false }));
  const copy = (text, key) => {
    navigator.clipboard.writeText(text);
    setCopied(key);
    setTimeout(() => setCopied(null), 2000);
  };

  return (
    <Dialog open={qrModal.open} onClose={close} maxWidth="sm" fullWidth slotProps={{ paper: { sx: { borderRadius: '16px' } } }}>
      {/* Tiêu đề nền trắng + đường kẻ dưới; X ở góc là nút đóng duy nhất */}
      <DialogTitle sx={{ p: 2, display: 'flex', alignItems: 'center', justifyContent: 'space-between', borderBottom: '1px solid #E2E8F0' }}>
        <Stack direction="row" spacing={1} sx={{ alignItems: 'center', minWidth: 0 }}>
          <QrcodeOutlined style={{ fontSize: 20, color: '#0E7490' }} />
          <Typography sx={{ fontWeight: 800, fontSize: 16, color: '#0F172A' }}>Thanh toán VietQR / PayOS</Typography>
          {qrModal.orderNumber && (
            <Typography sx={{ fontSize: 13, color: '#64748B', fontWeight: 600, whiteSpace: 'nowrap' }}>· {qrModal.orderNumber}</Typography>
          )}
        </Stack>
        <IconButton size="small" aria-label="Đóng" onClick={close}>
          <CloseOutlined />
        </IconButton>
      </DialogTitle>

      <DialogContent sx={{ p: 3, pt: '24px !important' }}>
        {qrModal.paid ? (
          // Đã nhận tiền: chỉ còn thông báo thành công (đơn đã tự xác nhận)
          <Box sx={{ textAlign: 'center', py: 3 }}>
            <CheckCircleFilled style={{ fontSize: 56, color: '#16A34A', marginBottom: 12 }} />
            <Typography sx={{ fontSize: 20, fontWeight: 800, color: '#16A34A', mb: 0.5 }}>Đã nhận tiền {money(qrModal.totalAmount)}</Typography>
            <Typography sx={{ fontSize: 13.5, color: '#64748B', maxWidth: 420, mx: 'auto' }}>
              {qrModal.checkNotice || 'Khách đã thanh toán thành công. Đơn hàng đã được cập nhật Đã thanh toán.'}
            </Typography>
          </Box>
        ) : (
          <Box sx={{ display: 'flex', flexDirection: { xs: 'column', sm: 'row' }, gap: 3, alignItems: { xs: 'center', sm: 'flex-start' } }}>
            {/* Cột trái: ảnh QR */}
            <Box sx={{ textAlign: 'center', flexShrink: 0 }}>
              <Box sx={{ p: 1.25, bgcolor: '#fff', border: '1px solid #E2E8F0', borderRadius: '12px', display: 'inline-block' }}>
                {qrModal.qrImageUrl ? (
                  <Box
                    component="img"
                    src={qrModal.qrImageUrl}
                    alt="VietQR PayOS"
                    sx={{ width: 200, height: 200, objectFit: 'contain', display: 'block' }}
                  />
                ) : (
                  <Box sx={{ width: 200, height: 200, display: 'flex', alignItems: 'center', justifyContent: 'center' }}>
                    <CircularProgress size={28} />
                  </Box>
                )}
              </Box>
              {/* Chỉ báo "Đã gửi" khi tin nhắn + ảnh QR thật sự tới Messenger; Meta chặn (quá 24h) thì nhắc nhân viên gửi tay */}
              {qrModal.messengerSent ? (
                <Typography sx={{ fontSize: 12, color: '#64748B', mt: 1 }}>Đã gửi mã này vào Messenger cho khách</Typography>
              ) : (
                <Typography sx={{ fontSize: 12, color: '#B45309', fontWeight: 600, mt: 1, maxWidth: 222, mx: 'auto' }}>
                  Chưa gửi được mã vào Messenger (khách quá 24h chưa nhắn Page). Nhờ khách nhắn 1 tin vào Page, hoặc mở link thanh toán và gửi tay cho khách.
                </Typography>
              )}
            </Box>

            {/* Cột phải: thông tin chuyển khoản, mỗi dòng có nút sao chép */}
            <Box sx={{ flex: 1, width: '100%', minWidth: 0 }}>
              <Stack spacing={1.5} sx={{ bgcolor: '#F8FAFC', p: 2, borderRadius: '12px', border: '1px solid #E2E8F0' }}>
                <InfoRow label="Số tiền" value={money(qrModal.totalAmount)} copyKey="amount" copied={copied} onCopy={(_, k) => copy(String(qrModal.totalAmount ?? ''), k)} valueSx={{ fontSize: 20, fontWeight: 800, color: '#0E7490' }} />
                {qrModal.accountNumber && (
                  <InfoRow label="Số tài khoản" value={qrModal.accountNumber} copyKey="acc" copied={copied} onCopy={copy} valueSx={{ letterSpacing: 0.3 }} />
                )}
                {qrModal.accountName && <InfoRow label="Chủ tài khoản" value={qrModal.accountName} />}
                {qrModal.bankName && <InfoRow label="Ngân hàng" value={qrModal.bankName} valueSx={{ fontWeight: 600 }} />}
              </Stack>

              {/* Trạng thái chờ: hệ thống tự kiểm tra, nhận tiền là tự chuyển sang thành công */}
              <Stack direction="row" spacing={1} sx={{ alignItems: 'center', mt: 1.5, color: '#64748B' }}>
                <CircularProgress size={14} color="inherit" />
                <Typography sx={{ fontSize: 12.5 }}>Đang chờ khách chuyển khoản… tự cập nhật khi nhận được tiền</Typography>
              </Stack>
              {qrModal.checkNotice && (
                <Alert severity="warning" sx={{ mt: 1.25, fontSize: 12.5, borderRadius: '10px' }}>
                  {qrModal.checkNotice}
                </Alert>
              )}
            </Box>
          </Box>
        )}
      </DialogContent>

      {/* Hàng nút: trái = mở link thanh toán (phụ), phải = kiểm tra (viền) + đã nhận tiền (chính). Không còn nút "Đóng" (đã có X) */}
      {!qrModal.paid && (qrModal.payUrl || qrModal.orderId) && (
        <DialogActions sx={{ px: 3, py: 2, borderTop: '1px solid #E2E8F0', justifyContent: 'space-between', flexWrap: 'wrap', gap: 1 }}>
          {qrModal.payUrl ? (
            <Button
              startIcon={<LinkOutlined />}
              onClick={() => window.open(qrModal.payUrl, '_blank', 'noopener')}
              sx={{ textTransform: 'none', fontWeight: 600, fontSize: 13, color: '#0E7490', px: 1 }}
            >
              Mở link thanh toán
            </Button>
          ) : (
            <span />
          )}
          {qrModal.orderId && (
            <Stack direction="row" spacing={1} sx={{ ml: 'auto !important' }}>
              <Button
                disabled={qrModal.checking}
                startIcon={qrModal.checking ? <CircularProgress size={14} /> : <ReloadOutlined />}
                onClick={handleManualPayCheck}
                sx={outlineBtnSx}
              >
                {qrModal.checking ? 'Đang kiểm tra...' : 'Kiểm tra thanh toán'}
              </Button>
              {/* Tiền đã về tài khoản mà hệ thống chưa tự đóng: Owner xác nhận tay */}
              {handleConfirmPaid && (
                <Button disabled={qrModal.checking} startIcon={<CheckCircleOutlined />} onClick={handleConfirmPaid} sx={primaryBtnSx}>
                  Đã nhận tiền
                </Button>
              )}
            </Stack>
          )}
        </DialogActions>
      )}
    </Dialog>
  );
}
