import { Button, Dialog, DialogActions, DialogContent, DialogTitle, Typography } from '@mui/material';
import { C, RED, dialogPaper, outlineButtonSx, primaryButtonSx } from '../theme';

// Popup thông báo chỉ có nút Đóng
export function NoticeDialog({ notice, onClose }) {
  return (
    <Dialog open={Boolean(notice)} onClose={onClose} maxWidth="xs" fullWidth slotProps={dialogPaper}>
      <DialogTitle sx={{ fontWeight: 800, fontSize: 17 }}>{notice?.title}</DialogTitle>
      <DialogContent>
        <Typography sx={{ fontSize: 14, color: C.muted, lineHeight: 1.6 }}>{notice?.content}</Typography>
      </DialogContent>
      <DialogActions sx={{ px: 3, pb: 2 }}>
        <Button color="inherit" onClick={onClose} sx={primaryButtonSx}>
          Đóng
        </Button>
      </DialogActions>
    </Dialog>
  );
}

// Kiểu nút Hủy và nút xác nhận nguy hiểm (xóa)
const cancelSx = { ...outlineButtonSx, '&:hover': { bgcolor: C.surface, borderColor: C.border, color: C.label } };
const dangerSx = {
  ...outlineButtonSx,
  borderColor: RED.borderStrong,
  color: C.error,
  '&:hover': { bgcolor: C.surface, borderColor: RED.borderStrong, color: C.error }
};

// Popup xác nhận thao tác, hiện lỗi nếu thao tác thất bại
export function ConfirmDialog({ open, title, message, confirmLabel, busyLabel, danger = false, busy, error, onCancel, onConfirm }) {
  return (
    <Dialog open={open} onClose={onCancel} maxWidth="xs" fullWidth slotProps={dialogPaper}>
      <DialogTitle sx={{ fontWeight: 800, fontSize: 17 }}>{title}</DialogTitle>
      <DialogContent>
        <Typography sx={{ fontSize: 14, color: C.muted, lineHeight: 1.6 }}>{message}</Typography>
        {error && <Typography sx={{ color: C.error, fontSize: 13.5, fontWeight: 600, mt: 1.5 }}>{error}</Typography>}
      </DialogContent>
      <DialogActions sx={{ px: 3, pb: 2, gap: 1 }}>
        <Button color="inherit" onClick={onCancel} disabled={busy} sx={cancelSx}>
          Hủy
        </Button>
        <Button color="inherit" onClick={onConfirm} disabled={busy} sx={danger ? dangerSx : primaryButtonSx}>
          {busy ? busyLabel : confirmLabel}
        </Button>
      </DialogActions>
    </Dialog>
  );
}
