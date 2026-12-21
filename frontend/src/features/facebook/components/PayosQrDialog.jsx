import { Alert, Box, Button, CircularProgress, Dialog, IconButton, Stack, Typography } from '@mui/material';
import { CheckCircleFilled, CloseOutlined, CheckCircleOutlined } from '@ant-design/icons';
// Bố cục + kiểu nút theo hộp "Chuyển khoản" của Bán hàng tại quầy (sales/components/TransferDialog)
import { C as SC, outlineButtonSx, primaryButtonSx } from '../../sales/theme';
import { money } from '../constants';

/**
 * Hộp thoại mã QR VietQR / PayOS của đơn Facebook vừa chốt, bố cục giống hộp chuyển khoản của Phước:
 * nút "x" đóng hộp (mở lại bằng nút "Mở mã QR" cạnh nút chốt đơn khi đơn còn chờ trả tiền), QR lớn, số tiền, dòng chờ.
 */
export default function PayosQrDialog({ qrModal, setQrModal, handleConfirmPaid, askCancel, abortCancel, handleCancelOrder }) {
  const cancelled = qrModal.cancelState === 'done';
  const confirmingCancel = qrModal.cancelState === 'confirm' || qrModal.cancelState === 'working';
  const minimize = () => setQrModal((prev) => ({ ...prev, open: false }));
  const account = [qrModal.accountName, qrModal.accountNumber].filter(Boolean).join(' · ');

  return (
    <Dialog open={qrModal.open} onClose={minimize} fullWidth slotProps={{ paper: { sx: { maxWidth: 400, borderRadius: 3.5, m: 2 } } }}>
      <Box sx={{ p: 2.5 }}>
        <Box sx={{ display: 'flex', alignItems: 'center', mb: 1.5 }}>
          <Typography sx={{ fontSize: 16.5, fontWeight: 800, color: SC.text }}>
            {qrModal.orderNumber ? `${qrModal.orderNumber} · ` : ''}Chuyển khoản
          </Typography>
          <IconButton size="small" title="Đóng" aria-label="Đóng" onClick={minimize} sx={{ ml: 'auto', color: SC.muted }}>
            <CloseOutlined style={{ fontSize: 13 }} />
          </IconButton>
        </Box>

        {cancelled ? (
          // Đã từ chối đơn: link PayOS đã hủy, hàng giữ đã trả về kho
          <Box sx={{ textAlign: 'center', py: 3 }}>
            <Typography sx={{ fontSize: 18, fontWeight: 800, color: SC.text, mb: 0.5 }}>Đã hủy đơn {qrModal.orderNumber}</Typography>
            <Typography sx={{ fontSize: 13.5, color: SC.muted, maxWidth: 420, mx: 'auto', mb: 2 }}>
              Mã thanh toán đã bị hủy, hàng đang giữ đã trả lại kho. Khách chưa bị trừ tiền.
            </Typography>
            <Button variant="contained" onClick={minimize} sx={{ ...primaryButtonSx, height: 38, px: 3 }}>
              Đóng
            </Button>
          </Box>
        ) : qrModal.paid ? (
          // Đã nhận tiền: chỉ còn thông báo thành công (đơn đã tự xác nhận)
          <Box sx={{ textAlign: 'center', py: 3 }}>
            <CheckCircleFilled style={{ fontSize: 56, color: '#16A34A', marginBottom: 12 }} />
            <Typography sx={{ fontSize: 20, fontWeight: 800, color: '#16A34A', mb: 0.5 }}>Đã nhận tiền {money(qrModal.totalAmount)}</Typography>
            <Typography sx={{ fontSize: 13.5, color: SC.muted, maxWidth: 420, mx: 'auto' }}>
              {qrModal.checkNotice || 'Khách đã thanh toán thành công. Đơn hàng đã được cập nhật Đã thanh toán.'}
            </Typography>
          </Box>
        ) : (
          <>
            <Box sx={{ textAlign: 'center' }}>
              {qrModal.qrImageUrl ? (
                <Box
                  component="img"
                  alt="Mã QR chuyển khoản"
                  src={qrModal.qrImageUrl}
                  sx={{ width: 260, height: 260, objectFit: 'contain', border: `1px solid ${SC.border}`, borderRadius: 2.5 }}
                />
              ) : (
                <Box sx={{ width: 260, height: 260, mx: 'auto', display: 'flex', alignItems: 'center', justifyContent: 'center' }}>
                  <CircularProgress size={28} />
                </Box>
              )}
              {account && <Typography sx={{ fontSize: 12.5, color: SC.muted, mt: 1 }}>{account}</Typography>}
            </Box>

            <Box sx={{ textAlign: 'center', my: 2 }}>
              <Typography sx={{ fontSize: 24, fontWeight: 800, color: SC.text }}>{money(qrModal.totalAmount)}</Typography>
              <Box sx={{ display: 'inline-flex', alignItems: 'center', gap: 1, mt: 0.5, color: SC.muted, fontSize: 13 }}>
                <CircularProgress size={12} sx={{ color: SC.cyan }} />
                Đang chờ khách chuyển khoản
              </Box>
              {/* Chỉ báo "Đã gửi" khi tin nhắn + ảnh QR thật sự tới Messenger; Meta chặn (quá 24h) thì nhắc nhân viên gửi tay */}
              {qrModal.messengerSent === null ? null : qrModal.messengerSent ? (
                <Typography sx={{ fontSize: 12, color: SC.muted, mt: 0.75 }}>Đã gửi mã này vào Messenger cho khách</Typography>
              ) : (
                <Typography sx={{ fontSize: 12, color: '#B45309', fontWeight: 600, mt: 0.75 }}>
                  Chưa gửi được mã vào Messenger (khách quá 24h chưa nhắn Page). Nhờ khách nhắn 1 tin vào Page, hoặc gửi số tài khoản cho khách chuyển khoản.
                </Typography>
              )}
            </Box>

            {qrModal.checkNotice && (
              <Alert severity="warning" sx={{ mb: 1.25, fontSize: 12.5, borderRadius: '10px' }}>
                {qrModal.checkNotice}
              </Alert>
            )}

            {/* Đã bỏ nút "Mở link thanh toán" và "Kiểm tra thanh toán": hộp tự kiểm tra tiền mỗi 4 giây */}
            {/* Tiền đã về tài khoản mà hệ thống chưa tự đóng: Owner xác nhận tay */}
            {qrModal.orderId && handleConfirmPaid && (
              <Button
                fullWidth
                variant="contained"
                disabled={qrModal.checking}
                startIcon={<CheckCircleOutlined />}
                onClick={handleConfirmPaid}
                sx={{ ...primaryButtonSx, height: 38 }}
              >
                Xác nhận đã nhận tiền
              </Button>
            )}
            {/* Hủy thanh toán chuyển khoản: hủy mã PayOS rồi từ chối đơn (hàng trả về kho); hỏi lại trước khi hủy */}
            {qrModal.orderId && askCancel && (
              <Box sx={{ mt: 1 }}>
                {confirmingCancel ? (
                  <Box sx={{ textAlign: 'center' }}>
                    <Typography sx={{ fontSize: 12.5, color: '#DC2626', fontWeight: 600, mb: 1 }}>
                      {qrModal.cancelError || 'Hủy đơn này? Mã thanh toán sẽ bị hủy và hàng đang giữ được trả lại kho.'}
                    </Typography>
                    <Stack direction="row" spacing={1}>
                      <Button fullWidth disabled={qrModal.cancelState === 'working'} onClick={abortCancel} sx={{ ...outlineButtonSx, height: 38, borderRadius: 2.5 }}>
                        Không
                      </Button>
                      <Button
                        fullWidth
                        variant="contained"
                        disabled={qrModal.cancelState === 'working'}
                        onClick={handleCancelOrder}
                        sx={{ height: 38, borderRadius: 2.5, bgcolor: '#DC2626', textTransform: 'none', fontWeight: 700, boxShadow: 'none', '&:hover': { bgcolor: '#B91C1C', boxShadow: 'none' } }}
                      >
                        {qrModal.cancelState === 'working' ? 'Đang hủy…' : 'Hủy đơn'}
                      </Button>
                    </Stack>
                  </Box>
                ) : (
                  <Button fullWidth disabled={qrModal.checking} onClick={askCancel} sx={{ ...outlineButtonSx, height: 38, borderRadius: 2.5 }}>
                    Hủy thanh toán chuyển khoản
                  </Button>
                )}
              </Box>
            )}
          </>
        )}
      </Box>
    </Dialog>
  );
}
