import { useState } from 'react';
import { Alert, Box, Button, CircularProgress, FormControlLabel, IconButton, Radio, RadioGroup, Stack, Typography } from '@mui/material';
import { CheckCircleOutlined, EditOutlined, QrcodeOutlined } from '@ant-design/icons';
// Hộp thoại nhập giảm giá dùng chung với Bán hàng tại quầy
import DiscountDialog from '../../sales/components/DiscountDialog';
import { percentText } from '../../sales/utils';
import { C, money } from '../constants';

/** Cột 3 - chân: tổng tiền, phí ship, phương thức thanh toán, nút chốt đơn. */
export default function CheckoutFooter({
  cartQty,
  voucherDiscount,
  cartTotal,
  discount,
  setDiscount,
  manualDiscount,
  discountProblem,
  maxPercent,
  shippingFee,
  shippingPayer,
  shipQuote,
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
  const [discountOpen, setDiscountOpen] = useState(false);
  // Chỉ biết phường/xã thì ghi khoảng cách ước tính tới trung tâm phường/xã
  let distance = '';
  if (shipQuote?.distanceKm != null) distance = ` (${shipQuote.distanceKm.toLocaleString('vi-VN')} km${shipQuote.byStreet ? ', theo tên đường' : ''})`;
  else if (shipQuote?.areaDistanceKm != null) distance = ` · khoảng ${shipQuote.areaDistanceKm.toLocaleString('vi-VN')} km`;
  // Phí ước tính shop sẽ chịu (tính theo địa chỉ, giống lúc khách trả)
  const estimate = shipQuote?.status === 'ready' && shipQuote.fee > 0 ? ` (~${money(shipQuote.fee)})` : '';
  let shipNote = `shop chịu ship${estimate}${distance}`;
  if (shippingPayer === 'CUSTOMER') {
    if (!shipQuote) shipNote = 'nhập địa chỉ để tính ship';
    else if (shipQuote.status === 'loading') shipNote = 'đang tính ship…';
    else if (shipQuote.status === 'error') shipNote = 'chưa tính được ship';
    else shipNote = shippingFee > 0 ? `ship ${money(shippingFee)}${distance}` : `miễn ship${distance}`;
  }

  return (
    <Box sx={{ p: 1.75, flexShrink: 0, borderTop: `1px solid ${C.border}`, bgcolor: '#fff' }}>
      {/* Tổng tiền luôn thấy (đã trừ mã giảm giá, đã cộng phí ship khách trả) */}
      <Stack direction="row" sx={{ justifyContent: 'space-between', alignItems: 'baseline', mb: 0.75 }}>
        <Typography sx={{ fontSize: 12.5, color: C.muted }}>
          Tổng {cartQty} món{voucherDiscount > 0 ? ` · giảm ${money(voucherDiscount)}` : ''} ·{' '}
          {shipNote}
        </Typography>
        <Typography sx={{ fontSize: 17, fontWeight: 800, color: '#087F8C', whiteSpace: 'nowrap', ml: 1 }}>{money(finalTotal)}</Typography>
      </Stack>
      <Stack direction="row" sx={{ justifyContent: 'space-between', alignItems: 'center', mb: 0.75 }}>
        <Stack direction="row" spacing={0.75} sx={{ alignItems: 'center' }}>
          <Typography sx={{ fontSize: 12.5, color: C.muted }}>
            Giảm giá{discount.type === 'percent' && Number(discount.value) > 0 ? ` (${percentText(discount.value)}%)` : ''}
          </Typography>
          <IconButton size="small" aria-label="Sửa giảm giá" disabled={!cartQty} onClick={() => setDiscountOpen(true)} sx={{ p: 0.25, color: C.muted }}>
            <EditOutlined style={{ fontSize: 12 }} />
          </IconButton>
        </Stack>
        <Typography sx={{ fontSize: 13, fontWeight: 700, color: discountProblem ? C.danger : manualDiscount > 0 ? C.success : C.text }}>
          {manualDiscount > 0 ? `-${money(manualDiscount)}` : '-0 ₫'}
        </Typography>
      </Stack>
      {discountProblem && <Typography sx={{ fontSize: 12, color: C.danger, mt: -0.5, mb: 0.75 }}>{discountProblem}</Typography>}
      <DiscountDialog
        open={discountOpen}
        type={discount.type}
        value={discount.value}
        subtotal={cartTotal}
        maxPercent={maxPercent}
        onApply={(type, value) => {
          setDiscount({ type, value });
          setDiscountOpen(false);
        }}
        onClose={() => setDiscountOpen(false)}
      />
      {/* Ai trả ship (lưu shipment.fee_payer): khách trả thì phí tính theo địa chỉ và cộng vào tổng hóa đơn */}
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
