import { useState } from 'react';
import { Box, Button, ButtonBase, CircularProgress, IconButton, Stack, Tooltip, Typography } from '@mui/material';
import { DollarOutlined, EditOutlined, QrcodeOutlined } from '@ant-design/icons';
// Kiểu nút chọn dùng chung với Bán hàng tại quầy
import { choiceSx } from '../../sales/theme';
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
  creatingOrder,
  selectedPsid,
  handleCreateOrderAndSendPayOS,
  pendingOrderNumber,
  onOpenQr
}) {
  const [discountOpen, setDiscountOpen] = useState(false);
  const distance = shipQuote?.distanceKm != null ? ` (~${shipQuote.distanceKm.toLocaleString('vi-VN')} km)` : '';
  // Phí ước tính shop sẽ chịu (tính theo địa chỉ, giống lúc khách trả)
  const estimate = shipQuote?.status === 'ready' && shipQuote.fee > 0 ? ` (~${money(shipQuote.fee)})` : '';
  // Phí ship tính ra 0 ₫ (gần shop) thì vẫn ghi "miễn ship" dù đang chọn "Shop chịu ship" (hệ thống tự chọn khi miễn ship)
  const freeShip = shipQuote?.status === 'ready' && shipQuote.fee === 0;
  let shipNote = freeShip ? `miễn ship${distance}` : `shop chịu ship${estimate}${distance}`;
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
      {/* Ai trả ship (lưu shipment.fee_payer): khách trả thì phí tính theo địa chỉ và cộng vào tổng hóa đơn.
          Nút chọn giống Bán hàng tại quầy (đang chọn = nền vàng) thay cho nút radio */}
      <Typography sx={{ fontSize: 11.5, fontWeight: 700, color: C.muted, mb: 0.5 }}>
        Phí ship{shipQuote?.status === 'ready' && shipQuote.fee > 0 ? ` ${money(shipQuote.fee)}` : ''}
      </Typography>
      <Box sx={{ display: 'grid', gridTemplateColumns: '1fr 1fr', gap: 1, mb: 1.25 }}>
        {[
          ['CUSTOMER', 'Khách trả'],
          ['SHOP', 'Shop chịu']
        ].map(([value, label]) => (
          <ButtonBase
            key={value}
            aria-pressed={shippingPayer === value}
            onClick={() => setShippingPayer(value)}
            sx={{ ...choiceSx(shippingPayer === value), height: 36 }}
          >
            {label}
          </ButtonBase>
        ))}
      </Box>
      <Typography sx={{ fontSize: 11.5, fontWeight: 700, color: C.muted, mb: 0.5 }}>Thanh toán</Typography>
      <Box sx={{ display: 'grid', gridTemplateColumns: '1fr 1fr', gap: 1, mb: 1.5 }}>
        {[
          ['ONLINE', 'Chuyển khoản', 'Gửi link PayOS', <QrcodeOutlined key="i" />],
          ['COD', 'COD', 'Thu khi giao', <DollarOutlined key="i" />]
        ].map(([value, label, sub, icon]) => (
          <ButtonBase
            key={value}
            aria-pressed={paymentMethod === value}
            onClick={() => setPaymentMethod(value)}
            sx={{ ...choiceSx(paymentMethod === value), height: 46, justifyContent: 'flex-start', px: 1.5, gap: 1.25 }}
          >
            <Box component="span" sx={{ fontSize: 16, display: 'inline-flex' }}>
              {icon}
            </Box>
            <Box component="span" sx={{ textAlign: 'left', lineHeight: 1.25 }}>
              <Box component="span" sx={{ display: 'block', fontSize: 13, fontWeight: 700 }}>
                {label}
              </Box>
              <Box component="span" sx={{ display: 'block', fontSize: 11, fontWeight: 500, opacity: 0.8 }}>
                {sub}
              </Box>
            </Box>
          </ButtonBase>
        ))}
      </Box>
      {/* Đơn mới nhất của khách đang xem còn chờ chuyển khoản: nút mở lại hộp mã QR (giống "Mở mã QR" của Bán hàng tại quầy) */}
      <Stack direction="row" spacing={1}>
        {pendingOrderNumber && (
          <Tooltip title={`Mở lại mã QR của đơn ${pendingOrderNumber} (chưa thanh toán)`}>
            <Button
              variant="outlined"
              onClick={onOpenQr}
              sx={{
                flexShrink: 0,
                py: 1.2,
                px: 1.75,
                borderRadius: '12px',
                border: '1px solid #E2E8F0',
                bgcolor: '#fff',
                color: '#0E7490',
                fontWeight: 700,
                fontSize: 14,
                textTransform: 'none',
                '&:hover': { bgcolor: '#F8FAFC', borderColor: '#CBD5E1' }
              }}
            >
              Mở mã QR
            </Button>
          </Tooltip>
        )}
        <Button
        fullWidth
        variant="contained"
        disabled={creatingOrder || !selectedPsid}
        onClick={handleCreateOrderAndSendPayOS}
        // Chỉ hiện vòng xoay khi đang chốt; bấm chốt là hệ thống tự gửi xác nhận + link / mã QR cho khách nên chỉ ghi "Chốt đơn"
        startIcon={creatingOrder ? <CircularProgress size={16} sx={{ color: '#0F172A' }} /> : null}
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
        {creatingOrder ? 'Đang chốt đơn...' : 'Chốt đơn'}
      </Button>
      </Stack>
    </Box>
  );
}
