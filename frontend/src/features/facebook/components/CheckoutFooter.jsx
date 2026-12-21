import { useState } from 'react';
import { Box, Button, CircularProgress, IconButton, Tooltip, Typography } from '@mui/material';
import { EditOutlined, RightOutlined } from '@ant-design/icons';
// Hộp thoại nhập giảm giá dùng chung với Bán hàng tại quầy
import DiscountDialog from '../../sales/components/DiscountDialog';
import { C, primaryButtonSx } from '../../sales/theme';
import { percentText } from '../../sales/utils';
import { money } from '../constants';

const barSx = { px: 2, py: 1.5, flexShrink: 0, borderTop: `1px solid ${C.border}`, bgcolor: C.surface };
const mainButtonSx = { ...primaryButtonSx, height: 46, borderRadius: '12px', fontSize: 14, fontWeight: 800, '&.Mui-disabled': { bgcolor: C.border, color: C.muted } };

// Chỉ ghi số sản phẩm khác nhau (nhiều màu/size của cùng sản phẩm tính là 1); chi tiết màu/size, số lượng xem ở hóa đơn
const countText = (products) => `${products} sản phẩm`;

/** Nút mở lại hộp mã QR của đơn chuyển khoản còn chờ (server kiểm tra lại trước khi mở). */
function OpenQrButton({ orderNumber, onClick }) {
  return (
    <Tooltip title={`Mở lại mã QR của đơn ${orderNumber} (chưa thanh toán)`}>
      <Button
        variant="outlined"
        onClick={onClick}
        sx={{
          flexShrink: 0,
          height: 46,
          px: 1.75,
          borderRadius: '12px',
          border: `1px solid ${C.border}`,
          bgcolor: C.surface,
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
  );
}

/** Chân bước 1: tổng tiền hàng và nút sang bước Hóa đơn (nút "Chốt đơn" thật nằm ở bước 2). */
export function CartBar({ cartQty, productCount, cartTotal, onNext, pendingOrderNumber, onOpenQr }) {
  return (
    <Box sx={{ ...barSx, display: 'flex', alignItems: 'center', justifyContent: 'space-between', gap: 2 }}>
      <Box>
        <Typography sx={{ fontSize: 11.5, color: C.muted }}>{cartQty > 0 ? countText(productCount) : 'Chưa có sản phẩm nào'}</Typography>
        <Typography sx={{ fontSize: 19, fontWeight: 800, lineHeight: 1.3, color: C.text }}>{money(cartTotal)}</Typography>
      </Box>
      <Box sx={{ display: 'flex', gap: 1, flexShrink: 0 }}>
        {/* Sau khi chốt đơn chuyển khoản trang quay về bước 1: vẫn mở lại được mã QR của đơn đó */}
        {pendingOrderNumber && <OpenQrButton orderNumber={pendingOrderNumber} onClick={onOpenQr} />}
        <Button variant="contained" disabled={!cartQty} onClick={onNext} endIcon={<RightOutlined style={{ fontSize: 12 }} />} sx={{ ...mainButtonSx, px: 2.5 }}>
          Xem hóa đơn
        </Button>
      </Box>
    </Box>
  );
}

/** Một dòng tiền: nhãn bên trái, số bên phải. */
function Row({ label, children, color = C.text }) {
  return (
    <Box sx={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', minHeight: 25 }}>
      <Box sx={{ display: 'flex', alignItems: 'center', gap: 0.5, fontSize: 13, color: C.muted }}>{label}</Box>
      <Typography sx={{ fontSize: 13, fontWeight: 700, color }}>{children}</Typography>
    </Box>
  );
}

/** Chân bước 2: tiền hàng, ship, giảm giá, số khách cần trả và nút chốt đơn. */
export default function CheckoutFooter({
  cartQty,
  productCount,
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
  creatingOrder,
  selectedPsid,
  handleCreateOrderAndSendPayOS,
  pendingOrderNumber,
  onOpenQr
}) {
  const [discountOpen, setDiscountOpen] = useState(false);
  const shipPending = shippingPayer === 'CUSTOMER' && shipQuote?.status !== 'ready';
  // Bấm chốt là hệ thống tự gửi xác nhận (+ link / mã QR nếu chuyển khoản) cho khách nên chỉ ghi "Chốt đơn"
  let buttonText = 'Chốt đơn';
  if (creatingOrder) buttonText = 'Đang chốt đơn...';
  else if (!cartQty) buttonText = 'Chọn sản phẩm để chốt đơn';
  // Phí ship tính ra 0 ₫ (gần shop) thì ghi "Miễn phí" dù đang là "Shop chịu" (hệ thống tự chọn khi miễn ship)
  const freeShip = shipQuote?.status === 'ready' && shipQuote.fee === 0;

  return (
    <Box sx={barSx}>
      <Row label={`Tiền hàng (${countText(productCount)})`}>{money(cartTotal)}</Row>
      <Row label="Phí ship">{freeShip ? 'Miễn phí' : shippingPayer === 'SHOP' ? 'Shop chịu' : shipPending ? 'Chưa tính' : money(shippingFee)}</Row>
      {voucherDiscount > 0 && (
        <Row label="Mã giảm giá" color={C.greenText}>
          -{money(voucherDiscount)}
        </Row>
      )}
      <Row
        color={discountProblem ? C.errorText : manualDiscount > 0 ? C.greenText : C.text}
        label={
          <>
            Giảm giá{discount.type === 'percent' && Number(discount.value) > 0 ? ` (${percentText(discount.value)}%)` : ''}
            <IconButton size="small" aria-label="Sửa giảm giá" disabled={!cartQty} onClick={() => setDiscountOpen(true)} sx={{ p: 0.5, color: C.muted }}>
              <EditOutlined style={{ fontSize: 13 }} />
            </IconButton>
          </>
        }
      >
        {manualDiscount > 0 ? `-${money(manualDiscount)}` : money(0)}
      </Row>
      {discountProblem && <Typography sx={{ fontSize: 12, color: C.errorText }}>{discountProblem}</Typography>}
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
      <Box sx={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', mt: 0.75, pt: 0.75, mb: 1, borderTop: `1px dashed ${C.faint}` }}>
        <Typography sx={{ fontSize: 14.5, fontWeight: 800, color: C.text }}>Khách cần trả</Typography>
        {/* Chưa có món thì không hiện tổng (nếu không sẽ thành "tổng" chỉ có tiền ship) */}
        <Typography sx={{ fontSize: 22, fontWeight: 800, lineHeight: 1.3, color: C.text }}>{cartQty ? money(finalTotal) : '—'}</Typography>
      </Box>
      <Box sx={{ display: 'flex', gap: 1 }}>
        {/* Đơn mới nhất của khách đang xem còn chờ chuyển khoản: mở lại hộp mã QR (server kiểm tra lại trước khi mở) */}
        {pendingOrderNumber && <OpenQrButton orderNumber={pendingOrderNumber} onClick={onOpenQr} />}
        <Button
          fullWidth
          variant="contained"
          disabled={creatingOrder || !selectedPsid || !cartQty}
          onClick={handleCreateOrderAndSendPayOS}
          startIcon={creatingOrder ? <CircularProgress size={16} color="inherit" /> : null}
          sx={mainButtonSx}
        >
          {buttonText}
        </Button>
      </Box>
    </Box>
  );
}
