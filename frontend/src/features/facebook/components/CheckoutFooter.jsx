import { Alert, Box, Button, CircularProgress, FormControlLabel, Radio, RadioGroup, Stack, Typography } from '@mui/material';
import { CheckCircleOutlined, QrcodeOutlined } from '@ant-design/icons';
import { C, money } from '../constants';

/** Cột 3 - chân: tổng tiền, phí ship, phương thức thanh toán, nút chốt đơn. */
export default function CheckoutFooter({
  cartQty,
  voucherDiscount,
  shippingFee,
  shippingPayer,
  finalTotal,
  setShippingPayer,
  paymentMethod,
  setPaymentMethod,
  errorMsg,
  setErrorMsg,
  creatingOrder,
  selectedPsid,
  handleCreateOrderAndSendPayOS
}) {
  return (
    <Box sx={{ p: 1.75, flexShrink: 0, borderTop: `1px solid ${C.border}`, bgcolor: '#fff' }}>
      {/* Tổng tiền luôn thấy (đã trừ mã giảm giá; phí ship không cộng vào hóa đơn) */}
      <Stack direction="row" sx={{ justifyContent: 'space-between', alignItems: 'baseline', mb: 0.75 }}>
        <Typography sx={{ fontSize: 12.5, color: C.muted }}>
          Tổng {cartQty} món{voucherDiscount > 0 ? ` · giảm ${money(voucherDiscount)}` : ''} ·{' '}
          {shippingFee > 0 ? `ship ${money(shippingFee)}` : shippingPayer === 'SHOP' ? 'shop chịu ship' : 'khách trả ship'}
        </Typography>
        <Typography sx={{ fontSize: 17, fontWeight: 800, color: '#087F8C' }}>{money(finalTotal)}</Typography>
      </Stack>
      {/* Phí ship: chỉ ghi lại thỏa thuận ai trả ship (lưu shipment.fee_payer, nhắn trong tin chốt đơn), không cộng
          vào tổng hóa đơn; tiền ship shop tự tính với khách / đơn vị vận chuyển ở ngoài */}
      <Box sx={{ mb: 0.5 }}>
        <Typography sx={{ fontSize: 11.5, fontWeight: 700, color: C.muted, mb: 0.25 }}>
          Phí ship
        </Typography>
        <RadioGroup
          row
          value={shippingPayer}
          onChange={(e) => setShippingPayer(e.target.value)}
          sx={{ gap: 1 }}
        >
          <FormControlLabel
            value="CUSTOMER"
            control={<Radio size="small" />}
            label={<Typography sx={{ fontSize: 12.5, fontWeight: 600 }}>Khách trả ship</Typography>}
            sx={{ mr: 1 }}
          />
          <FormControlLabel
            value="SHOP"
            control={<Radio size="small" />}
            label={<Typography sx={{ fontSize: 12.5, fontWeight: 600 }}>Shop chịu ship</Typography>}
            sx={{ mr: 0 }}
          />
        </RadioGroup>
      </Box>
      <Box sx={{ mb: 1.25 }}>
        <Typography sx={{ fontSize: 11.5, fontWeight: 700, color: C.muted, mb: 0.25 }}>
          Hình thức thanh toán
        </Typography>
        <RadioGroup
          row
          value={paymentMethod}
          onChange={(e) => setPaymentMethod(e.target.value)}
          sx={{ gap: 1 }}
        >
          <FormControlLabel
            value="ONLINE"
            control={<Radio size="small" />}
            label={<Typography sx={{ fontSize: 12.5, fontWeight: 600 }}>Chuyển khoản PayOS</Typography>}
            sx={{ mr: 1 }}
          />
          <FormControlLabel
            value="COD"
            control={<Radio size="small" />}
            label={<Typography sx={{ fontSize: 12.5, fontWeight: 600 }}>Thu hộ (COD)</Typography>}
            sx={{ mr: 0 }}
          />
        </RadioGroup>
      </Box>
      {errorMsg && (
        <Alert severity="warning" onClose={() => setErrorMsg('')} sx={{ mb: 1.5, fontSize: 11.5, py: 0.5, borderRadius: '8px' }}>
          {errorMsg}
        </Alert>
      )}
      <Button
        fullWidth
        variant="contained"
        disabled={creatingOrder || !selectedPsid}
        onClick={handleCreateOrderAndSendPayOS}
        startIcon={
          creatingOrder ? (
            <CircularProgress size={16} sx={{ color: '#0F172A' }} />
          ) : paymentMethod === 'ONLINE' ? (
            <QrcodeOutlined />
          ) : (
            <CheckCircleOutlined />
          )
        }
        sx={{
          bgcolor: '#8EECF5',
          color: '#0F172A',
          py: 1.2,
          borderRadius: '12px',
          fontWeight: 700,
          fontSize: 14,
          textTransform: 'none',
          boxShadow: 'none',
          '&:hover': { bgcolor: '#76E5EF', boxShadow: 'none' },
          '&.Mui-disabled': { bgcolor: '#E5E7EB', color: '#9CA3AF' }
        }}
      >
        {creatingOrder
          ? paymentMethod === 'ONLINE'
            ? 'Đang tạo đơn & PayOS...'
            : 'Đang tạo đơn COD...'
          : paymentMethod === 'ONLINE'
            ? 'Chốt đơn & Gửi Link PayOS'
            : 'Chốt đơn COD & Nhắn khách'}
      </Button>
    </Box>
  );
}
