import { Box, CircularProgress, Typography } from '@mui/material';
import { PieChart } from '@mui/x-charts/PieChart';
import { usePaymentSummary } from '../hooks';
import { CONNECTION_ERROR } from '../constants';
import { C } from '../theme';
import { money } from '../utils';

const SIZE = 180;
const CASH_COLOR = '#A5F3FC';
const TRANSFER_COLOR = '#DDD6FE';

// Biểu đồ tỷ lệ tiền mặt / chuyển khoản trong khoảng ngày
export default function PaymentShareChart({ from, to }) {
  const { data, error } = usePaymentSummary(from, to);

  if (error) return <Typography sx={{ fontSize: 13, color: C.error }}>{error.message || CONNECTION_ERROR}</Typography>;
  if (!data) {
    return (
      <Box sx={{ height: SIZE, display: 'flex', alignItems: 'center', justifyContent: 'center' }}>
        <CircularProgress size={28} sx={{ color: C.cyan }} />
      </Box>
    );
  }

  const rows = [
    { id: 'cash', label: 'Tiền mặt', value: Number(data.cash), orders: data.cashOrders, color: CASH_COLOR },
    { id: 'transfer', label: 'Chuyển khoản', value: Number(data.transfer), orders: data.transferOrders, color: TRANSFER_COLOR }
  ];
  const total = rows[0].value + rows[1].value;
  if (total <= 0) {
    return (
      <Typography sx={{ fontSize: 13, color: C.muted, py: 2 }}>Chưa có đơn bán tại quầy đã thu tiền trong khoảng thời gian này.</Typography>
    );
  }

  return (
    <Box sx={{ display: 'flex', alignItems: 'center', gap: 2.5, flexWrap: 'wrap' }}>
      <Box sx={{ position: 'relative', width: SIZE, height: SIZE, flexShrink: 0, mx: 'auto' }}>
        <PieChart
          width={SIZE}
          height={SIZE}
          hideLegend
          margin={{ top: 0, right: 0, bottom: 0, left: 0 }}
          series={[
            {
              data: rows.filter((r) => r.value > 0),
              innerRadius: 58,
              outerRadius: 88,
              paddingAngle: 2,
              cornerRadius: 4,
              valueFormatter: (item) => money(item.value)
            }
          ]}
        />
        <Box
          sx={{
            position: 'absolute',
            inset: 0,
            display: 'flex',
            flexDirection: 'column',
            alignItems: 'center',
            justifyContent: 'center',
            pointerEvents: 'none'
          }}
        >
          <Typography sx={{ fontSize: 11.5, color: C.muted }}>Tổng thu</Typography>
          <Typography sx={{ fontSize: 15, fontWeight: 800, color: C.text }}>{money(total)}</Typography>
        </Box>
      </Box>

      <Box sx={{ flex: 1, minWidth: 180, display: 'flex', flexDirection: 'column', gap: 1.5 }}>
        {rows.map((r) => (
          <Box key={r.id} sx={{ display: 'flex', alignItems: 'flex-start', gap: 1 }}>
            <Box sx={{ width: 10, height: 10, borderRadius: 99, bgcolor: r.color, mt: 0.6, flexShrink: 0 }} />
            <Box sx={{ flex: 1 }}>
              <Box sx={{ display: 'flex', justifyContent: 'space-between', gap: 1 }}>
                <Typography sx={{ fontSize: 13.5, fontWeight: 700, color: C.text }}>{r.label}</Typography>
                <Typography sx={{ fontSize: 13.5, fontWeight: 700, color: C.text }}>{Math.round((r.value / total) * 100)}%</Typography>
              </Box>
              <Typography sx={{ fontSize: 13, color: C.body }}>{money(r.value)}</Typography>
              <Typography sx={{ fontSize: 12, color: C.muted }}>{r.orders} hóa đơn</Typography>
            </Box>
          </Box>
        ))}
      </Box>
    </Box>
  );
}
