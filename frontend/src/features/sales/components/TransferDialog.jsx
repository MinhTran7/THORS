import { Box, Button, CircularProgress, Dialog, IconButton, Typography } from '@mui/material';
import { MinusOutlined, ReloadOutlined } from '@ant-design/icons';
import { generateVietQrUrl } from 'utils/vietqr';
import { C, NO_EFFECTS, outlineButtonSx, primaryButtonSx } from '../theme';
import { money, transferMemo } from '../utils';

// Mã QR chuyển khoản; đang tạo thì hiện vòng chờ, chưa tạo được thì hiện nút tạo lại
function QrBox({ transfer, creating, onRetry, working }) {
  if (creating)
    return (
      <Box
        sx={{
          height: 287,
          display: 'flex',
          flexDirection: 'column',
          alignItems: 'center',
          justifyContent: 'center',
          gap: 1.5,
          color: C.muted
        }}
      >
        <CircularProgress size={32} sx={{ color: C.cyan }} />
        <Typography sx={{ fontSize: 13.5 }}>Đang tạo mã QR...</Typography>
      </Box>
    );
  if (!transfer.link)
    return (
      <Box sx={{ py: 4, textAlign: 'center' }}>
        <Typography sx={{ fontSize: 13.5, color: C.error, mb: 1.5 }}>{transfer.error || 'Không tạo được mã QR.'}</Typography>
        <Button variant="contained" startIcon={<ReloadOutlined />} disabled={working} onClick={onRetry} sx={{ ...primaryButtonSx, px: 2 }}>
          Tạo mã QR
        </Button>
      </Box>
    );
  const { bin, accountNumber, accountName } = transfer.link;
  return (
    <Box sx={{ textAlign: 'center' }}>
      <Box
        component="img"
        alt="Mã QR chuyển khoản"
        src={generateVietQrUrl({
          bankCode: bin,
          accountNumber,
          accountName,
          amount: transfer.amount,
          memo: transferMemo(transfer.orderNumber)
        })}
        sx={{ width: 260, height: 260, objectFit: 'contain', border: `1px solid ${C.border}`, borderRadius: 2.5 }}
      />
      <Typography sx={{ fontSize: 12.5, color: C.muted, mt: 1 }}>
        {accountName} · {accountNumber}
      </Typography>
    </Box>
  );
}

// Popup chờ khách chuyển khoản: nút - để thu nhỏ, nút hủy để hủy QR nhưng vẫn giữ hàng, nút giả lập để chạy thử.
// creating = true: đang tạo đơn và mã QR, chỉ hiện số tiền và vòng chờ
export default function TransferDialog({ order, creating = false, amount, working, onRetry, onCancel, onSimulate, onClose }) {
  const { transfer } = order;

  return (
    <Dialog
      className={NO_EFFECTS}
      open
      onClose={onClose}
      fullWidth
      slotProps={{ paper: { sx: { maxWidth: 400, borderRadius: 3.5, m: 2 } } }}
    >
      <Box sx={{ p: 2.5 }}>
        <Box sx={{ display: 'flex', alignItems: 'center', mb: 1.5 }}>
          <Typography sx={{ fontSize: 16.5, fontWeight: 800, color: C.text }}>{order.label} · Chuyển khoản</Typography>
          {!creating && (
            <IconButton size="small" title="Thu nhỏ" onClick={onClose} sx={{ ml: 'auto', color: C.muted }}>
              <MinusOutlined style={{ fontSize: 13 }} />
            </IconButton>
          )}
        </Box>

        <QrBox transfer={transfer} creating={creating} onRetry={onRetry} working={working} />

        <Box sx={{ textAlign: 'center', my: 2 }}>
          <Typography sx={{ fontSize: 24, fontWeight: 800, color: C.text }}>{money(creating ? amount : transfer.amount)}</Typography>
          {!creating && (
            <Box sx={{ display: 'inline-flex', alignItems: 'center', gap: 1, mt: 0.5, color: C.muted, fontSize: 13 }}>
              <CircularProgress size={12} sx={{ color: C.cyan }} />
              Đang chờ khách chuyển khoản
            </Box>
          )}
        </Box>

        {onSimulate && (
          <Button
            fullWidth
            disabled={working}
            onClick={onSimulate}
            title="Dùng để chạy thử: chốt đơn như khi khách đã chuyển khoản, không có tiền thật"
            sx={{ ...outlineButtonSx, height: 38, borderRadius: 2.5, mb: 1, color: C.green, borderColor: C.green }}
          >
            Giả lập thanh toán thành công
          </Button>
        )}
        {!creating && (
          <Button fullWidth disabled={working} onClick={onCancel} sx={{ ...outlineButtonSx, height: 38, borderRadius: 2.5 }}>
            Hủy thanh toán chuyển khoản
          </Button>
        )}
      </Box>
    </Dialog>
  );
}
