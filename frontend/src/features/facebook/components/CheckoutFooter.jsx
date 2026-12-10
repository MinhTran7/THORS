import {
  Alert,
  Box,
  Button,
  CircularProgress,
  FormControlLabel,
  InputAdornment,
  Radio,
  RadioGroup,
  Stack,
  TextField,
  Typography
} from '@mui/material';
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
  setShippingFeeInput,
  submitAttempted,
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
      {/* Tổng tiền luôn thấy (đã trừ mã giảm giá, đã cộng phí ship khách trả) */}
      <Stack direction="row" sx={{ justifyContent: 'space-between', alignItems: 'baseline', mb: 0.75 }}>
        <Typography sx={{ fontSize: 12.5, color: C.muted }}>
          Tổng {cartQty} món{voucherDiscount > 0 ? ` · giảm ${money(voucherDiscount)}` : ''} ·{' '}
          {shippingFee > 0 ? `ship ${money(shippingFee)}` : shippingPayer === 'SHOP' ? 'shop chịu ship' : 'khách trả ship'}
        </Typography>
        <Typography sx={{ fontSize: 17, fontWeight: 800, color: '#087F8C' }}>{money(finalTotal)}</Typography>
      </Stack>
      {/* Phí ship: khách trả thì CỘNG vào tổng hóa đơn (COD shipper thu cả ship, chuyển khoản khách chuyển cả ship);
          shop chịu ship thì 0 ₫ (shop tự trả đơn vị vận chuyển) */}
      <Box sx={{ mb: 0.5 }}>
        <Typography sx={{ fontSize: 11.5, fontWeight: 700, color: C.muted, mb: 0.25 }}>
          Phí ship
        </Typography>
        <RadioGroup
          row
          value={shippingPayer}
          onChange={(e) => {
            setShippingPayer(e.target.value);
            if (e.target.value === 'SHOP') setShippingFeeInput('');
          }}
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
        {shippingPayer === 'CUSTOMER' && (
          <TextField
            size="small"
            fullWidth
            placeholder="Nhập phí ship, VD: 30.000"
            value={shippingFee > 0 ? shippingFee.toLocaleString('vi-VN') : ''}
            onChange={(e) => setShippingFeeInput(e.target.value.replace(/[^0-9]/g, '').slice(0, 8))}
            error={submitAttempted && shippingFee <= 0}
            helperText={submitAttempted && shippingFee <= 0 ? 'Khách trả ship: nhập phí ship để cộng vào hóa đơn' : ''}
            slotProps={{
              htmlInput: { inputMode: 'numeric' },
              input: { endAdornment: <InputAdornment position="end">₫</InputAdornment> }
            }}
            sx={{ mt: 0.5, '& .MuiInputBase-input': { fontSize: 13, py: 0.75 } }}
          />
        )}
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
