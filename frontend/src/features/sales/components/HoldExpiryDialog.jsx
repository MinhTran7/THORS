import { useState } from 'react';
import { Box, Button, Dialog, Typography } from '@mui/material';
import { C, NO_EFFECTS, outlineButtonSx, primaryButtonSx } from '../theme';

// Popup hỏi tiếp tục giữ hàng khi hóa đơn quá 15 phút không thao tác
export default function HoldExpiryDialog({ order, onCancelOrder, onKeep }) {
  const [working, setWorking] = useState(false);

  // Chạy thao tác của nút, khóa nút trong lúc chạy
  const run = async (action) => {
    setWorking(true);
    try {
      await action(order.id);
    } finally {
      setWorking(false);
    }
  };

  return (
    <Dialog
      className={NO_EFFECTS}
      open={Boolean(order)}
      fullWidth
      slotProps={{ paper: { sx: { maxWidth: 400, borderRadius: 3.5, m: 2 } } }}
    >
      <Box sx={{ p: 2.5 }}>
        <Typography sx={{ fontSize: 14, color: C.text, lineHeight: 1.6 }}>
          <strong>{order?.label}</strong> sắp hết thời gian giữ hàng. Bạn có muốn tiếp tục giữ hàng cho hóa đơn này không?
        </Typography>
        <Box sx={{ display: 'flex', justifyContent: 'flex-end', gap: 1, mt: 2.5 }}>
          <Button
            type="button"
            disabled={working}
            onClick={() => run(onCancelOrder)}
            sx={{ ...outlineButtonSx, fontSize: 12.5, height: 34, px: 2 }}
          >
            Hủy hóa đơn
          </Button>
          <Button
            type="button"
            variant="contained"
            disabled={working}
            onClick={() => run(onKeep)}
            sx={{ ...primaryButtonSx, fontSize: 12.5, height: 34, px: 2, borderRadius: 1.5 }}
          >
            Tiếp tục giữ
          </Button>
        </Box>
      </Box>
    </Dialog>
  );
}
