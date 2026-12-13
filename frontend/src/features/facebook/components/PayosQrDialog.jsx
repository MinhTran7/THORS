import { Alert, Box, Button, Chip, CircularProgress, Dialog, DialogActions, DialogContent, DialogTitle, IconButton, Stack, Typography } from '@mui/material';
import { CheckCircleOutlined, CloseOutlined, CopyOutlined, LinkOutlined, QrcodeOutlined, ReloadOutlined } from '@ant-design/icons';
import { C, money } from '../constants';

/** Hộp thoại mã QR VietQR / PayOS của đơn vừa chốt. */
export default function PayosQrDialog({
  qrModal,
  setQrModal,
  handleManualPayCheck,
  handleConfirmPaid
}) {
  return (
    <Dialog
      open={qrModal.open}
      onClose={() => setQrModal((prev) => ({ ...prev, open: false }))}
      maxWidth="xs"
      fullWidth
      PaperProps={{
        sx: { borderRadius: '16px', overflow: 'hidden' }
      }}
    >
      <DialogTitle
        sx={{ p: 2, bgcolor: '#087F8C', color: '#fff', display: 'flex', alignItems: 'center', justifyContent: 'space-between' }}
      >
        <Stack direction="row" spacing={1} sx={{ alignItems: 'center' }}>
          <QrcodeOutlined style={{ fontSize: 20 }} />
          <Typography sx={{ fontWeight: 700, fontSize: 15, color: '#fff' }}>Mã VietQR Thanh Toán Đơn Hàng</Typography>
        </Stack>
        <IconButton size="small" onClick={() => setQrModal((prev) => ({ ...prev, open: false }))} sx={{ color: '#fff' }}>
          <CloseOutlined />
        </IconButton>
      </DialogTitle>

      <DialogContent sx={{ p: 2.5, textAlign: 'center' }}>
        <Box sx={{ mb: 1 }}>
          <Chip label={`Đơn hàng ${qrModal.orderNumber}`} color="success" size="small" sx={{ fontWeight: 700, fontSize: 12.5, mb: 1 }} />
          <Typography sx={{ fontSize: 20, fontWeight: 900, color: '#087F8C' }}>{money(qrModal.totalAmount)}</Typography>
        </Box>

        {/* Ảnh QR VietQR */}
        <Box
          sx={{
            p: 1.5,
            bgcolor: '#fff',
            border: '2px solid #E5EBF2',
            borderRadius: '12px',
            display: 'inline-block',
            boxShadow: '0 4px 12px rgba(0,0,0,0.06)',
            my: 1
          }}
        >
          {qrModal.qrImageUrl ? (
            <Box
              component="img"
              src={qrModal.qrImageUrl}
              alt="VietQR PayOS"
              sx={{ width: 220, height: 220, objectFit: 'contain', display: 'block', mx: 'auto' }}
            />
          ) : (
            <Box sx={{ width: 220, height: 220, display: 'flex', alignItems: 'center', justifyContent: 'center' }}>
              <CircularProgress size={30} />
            </Box>
          )}
        </Box>

        <Alert severity={qrModal.paid ? 'success' : 'info'} icon={qrModal.paid ? <CheckCircleOutlined /> : undefined} sx={{ mt: 1.5, textAlign: 'left', fontSize: 12.5 }}>
          {qrModal.paid
            ? qrModal.checkNotice ||
              'Khách đã thanh toán thành công! Đơn hàng đã được cập nhật Đã thanh toán và tính vào doanh thu Dashboard.'
            : 'Ảnh mã QR này đã được gửi trực tiếp vào Messenger cho khách. Hệ thống đang tự động kiểm tra thanh toán PayOS...'}
        </Alert>
        {qrModal.checkNotice && !qrModal.paid && (
          <Alert severity="warning" sx={{ mt: 1, textAlign: 'left', fontSize: 11.5 }}>
            {qrModal.checkNotice}
          </Alert>
        )}

        {/* Thông tin chuyển khoản */}
        {qrModal.accountNumber && (
          <Box sx={{ mt: 2, p: 1.5, bgcolor: '#F8FAFC', borderRadius: '10px', border: `1px solid ${C.border}`, textAlign: 'left' }}>
            <Typography sx={{ fontSize: 12, color: C.muted, fontWeight: 600 }}>TÀI KHOẢN THỤ HƯỞNG</Typography>
            <Typography sx={{ fontSize: 12.5, fontWeight: 700, color: C.text, mt: 0.25 }}>
              {qrModal.bankName} - {qrModal.accountName}
            </Typography>
            <Stack direction="row" sx={{ alignItems: 'center', justifyContent: 'space-between', mt: 0.5 }}>
              <Typography sx={{ fontSize: 13, fontWeight: 700, color: '#087F8C', letterSpacing: 0.5 }}>
                STK: {qrModal.accountNumber}
              </Typography>
              <Button
                size="small"
                startIcon={<CopyOutlined />}
                onClick={() => {
                  navigator.clipboard.writeText(qrModal.accountNumber);
                  setQrModal((prev) => ({ ...prev, copied: true }));
                  setTimeout(() => setQrModal((prev) => ({ ...prev, copied: false })), 2000);
                }}
                sx={{ fontSize: 12, textTransform: 'none', py: 0.2, px: 1 }}
              >
                {qrModal.copied ? 'Đã chép!' : 'Sao chép STK'}
              </Button>
            </Stack>
          </Box>
        )}
      </DialogContent>

      <DialogActions sx={{ p: 2, pt: 0, justifyContent: 'space-between', flexWrap: 'wrap', gap: 1 }}>
        <Stack direction="row" spacing={1}>
          {qrModal.payUrl && (
            <Button
              variant="outlined"
              size="small"
              startIcon={<LinkOutlined />}
              onClick={() => window.open(qrModal.payUrl, '_blank')}
              sx={{ textTransform: 'none', borderRadius: '8px', fontSize: 12.5 }}
            >
              Mở link thanh toán
            </Button>
          )}
          {qrModal.orderId && !qrModal.paid && (
            <Button
              variant="outlined"
              size="small"
              disabled={qrModal.checking}
              startIcon={qrModal.checking ? <CircularProgress size={13} /> : <ReloadOutlined />}
              onClick={handleManualPayCheck}
              sx={{ textTransform: 'none', borderRadius: '8px', fontSize: 12.5 }}
            >
              {qrModal.checking ? 'Đang kiểm tra...' : 'Kiểm tra thanh toán'}
            </Button>
          )}
          {/* Tiền đã về tài khoản mà hệ thống chưa tự đóng: Owner xác nhận tay */}
          {qrModal.orderId && !qrModal.paid && handleConfirmPaid && (
            <Button
              variant="outlined"
              size="small"
              color="success"
              disabled={qrModal.checking}
              startIcon={<CheckCircleOutlined />}
              onClick={handleConfirmPaid}
              sx={{ textTransform: 'none', borderRadius: '8px', fontSize: 12.5 }}
            >
              Đã nhận tiền
            </Button>
          )}
        </Stack>
        <Button
          variant="contained"
          size="small"
          onClick={() => setQrModal((prev) => ({ ...prev, open: false }))}
          sx={{
            bgcolor: '#087F8C',
            color: '#fff',
            textTransform: 'none',
            borderRadius: '8px',
            fontWeight: 700,
            fontSize: 12.5,
            '&:hover': { bgcolor: '#066670' }
          }}
        >
          Đóng
        </Button>
      </DialogActions>
    </Dialog>
  );
}
