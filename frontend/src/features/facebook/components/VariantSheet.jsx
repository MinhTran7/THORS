import { useEffect, useRef, useState } from 'react';
import { Box, Button, CircularProgress, IconButton, Typography } from '@mui/material';
import { CloseOutlined, PictureOutlined } from '@ant-design/icons';
import { colorHex } from 'features/shop/ShopCommon';
import { C, choiceSx, primaryButtonSx } from '../../sales/theme';
import { getId, getPrice, getStock, money } from '../constants';
import ProductThumb from './ProductThumb';
import { colorImageOf } from '../colorImage';
import QtyStepper from './QtyStepper';

const idOf = (v) => v?.detailId ?? v?.variantId ?? v?.id;
// Ô size chỉ ghi số còn khi sắp hết (<= mức này) hoặc hết; số còn của size đang chọn hiện ở dòng tiêu đề "Size"
const LOW_STOCK = 5;

const labelSx = { fontSize: 12.5, fontWeight: 700, color: C.label };

/** Khung trượt lên từ đáy cột Tạo đơn: chọn màu, size, số lượng rồi thêm vào hóa đơn. */
export default function VariantSheet({
  product,
  variants,
  loading,
  selectedVariant,
  setSelectedVariant,
  cart,
  addToCart,
  sendProductSample,
  selectedPsid,
  sendingSampleId,
  onClose
}) {
  const [qty, setQty] = useState(1);
  const sheetRef = useRef(null);
  const productId = getId(product);
  const variantId = idOf(selectedVariant);
  useEffect(() => setQty(1), [variantId]);
  // Mở khung thì đưa tiêu điểm bàn phím vào trong, Esc để đóng
  useEffect(() => sheetRef.current?.focus(), [productId]);

  // Còn thêm được bao nhiêu: món đã có trong hóa đơn thì tính theo giới hạn của hóa đơn (số còn bán đã trừ phần đang giữ)
  const remainingOf = (v) => {
    const line = cart.find((item) => item.variantId === idOf(v));
    return Math.max(0, line ? Number(line.stock ?? 0) - line.quantity : getStock(v));
  };
  // Biến thể không ghi màu gom vào nhóm "Không màu" (trước đây bị bỏ, không chọn được size của nó khi sản phẩm có màu khác)
  const NO_COLOR = 'Không màu';
  const colorOf = (v) => (v?.color && String(v.color).trim()) || NO_COLOR;
  const allColors = [...new Set(variants.map(colorOf))];
  const colors = allColors.length === 1 && allColors[0] === NO_COLOR ? [] : allColors;
  const sizes = colors.length ? variants.filter((v) => colorOf(v) === colorOf(selectedVariant)) : variants;
  // Đổi màu: giữ size đang chọn nếu màu mới còn size đó, không thì lấy size còn hàng đầu tiên
  const pickColor = (color) => {
    const list = variants.filter((v) => colorOf(v) === color);
    setSelectedVariant(
      list.find((v) => v.size === selectedVariant?.size && remainingOf(v) > 0) || list.find((v) => remainingOf(v) > 0) || list[0]
    );
  };

  const remaining = selectedVariant ? remainingOf(selectedVariant) : 0;
  const quantity = Math.min(qty, Math.max(1, remaining));
  const inCart = cart.find((item) => item.variantId === variantId)?.quantity ?? 0;
  const price = getPrice(selectedVariant);
  const onSale = Number(selectedVariant?.originalPrice) > price;
  const sending = sendingSampleId === productId;

  return (
    <Box sx={{ position: 'absolute', inset: 0, zIndex: 5, display: 'flex', alignItems: 'flex-end' }}>
      <Box onClick={onClose} sx={{ position: 'absolute', inset: 0, bgcolor: 'rgba(15, 23, 42, 0.4)' }} />
      <Box
        ref={sheetRef}
        role="dialog"
        aria-label={`Chọn màu, size ${product.productName}`}
        tabIndex={-1}
        onKeyDown={(e) => e.key === 'Escape' && onClose()}
        sx={{
          position: 'relative',
          width: '100%',
          maxHeight: '94%',
          display: 'flex',
          flexDirection: 'column',
          bgcolor: C.surface,
          borderRadius: '20px 20px 0 0',
          outline: 'none',
          animation: 'fbSheetUp 0.2s ease-out',
          '@keyframes fbSheetUp': { from: { transform: 'translateY(40px)', opacity: 0 }, to: { transform: 'none', opacity: 1 } },
          '@media (prefers-reduced-motion: reduce)': { animation: 'none' }
        }}
      >
        <Box sx={{ overflowY: 'auto', overscrollBehavior: 'contain', px: 2.25, pt: 2.25, pb: 1 }}>
          <Box sx={{ display: 'flex', gap: 1.75 }}>
            {/* Ảnh đổi theo màu đang chọn (ảnh chủ shop gắn màu ở trang Sửa sản phẩm, giống trang sản phẩm trên web) */}
            <ProductThumb src={colorImageOf(product, selectedVariant?.color)} name={product.productName} size={96} />
            <Box sx={{ flex: 1, minWidth: 0 }}>
              <Typography sx={{ fontSize: 14.5, fontWeight: 700, lineHeight: 1.35, color: C.text }}>{product.productName}</Typography>
              {selectedVariant && (
                <Typography sx={{ fontSize: 18, fontWeight: 800, color: C.text }}>
                  {money(price)}
                  {onSale && (
                    <Box component="span" sx={{ ml: 0.75, fontSize: 12.5, fontWeight: 500, color: C.muted, textDecoration: 'line-through' }}>
                      {money(selectedVariant.originalPrice)}
                    </Box>
                  )}
                </Typography>
              )}
              {/* Gửi ảnh + giá + màu/size còn hàng của sản phẩm này cho khách */}
              <Button
                size="small"
                disabled={!selectedPsid || Boolean(sendingSampleId)}
                startIcon={sending ? <CircularProgress size={12} color="inherit" /> : <PictureOutlined />}
                onClick={() => sendProductSample(product)}
                sx={{ ml: -0.75, px: 0.75, fontSize: 12.5, fontWeight: 700, textTransform: 'none', color: C.cyanText }}
              >
                Gửi mẫu cho khách
              </Button>
            </Box>
            <IconButton size="small" aria-label="Đóng" onClick={onClose} sx={{ alignSelf: 'flex-start', mt: -0.5, mr: -0.75, color: C.muted }}>
              <CloseOutlined style={{ fontSize: 15 }} />
            </IconButton>
          </Box>

          {loading ? (
            <Box sx={{ py: 5, textAlign: 'center' }}>
              <CircularProgress size={22} />
            </Box>
          ) : variants.length === 0 ? (
            <Typography sx={{ py: 4, textAlign: 'center', fontSize: 13, color: C.errorText }}>Sản phẩm này chưa có màu / size trong kho</Typography>
          ) : (
            <>
              {colors.length > 0 && (
                <>
                  <Typography sx={{ ...labelSx, mt: 2, mb: 1 }}>Màu sắc</Typography>
                  <Box sx={{ display: 'flex', flexWrap: 'wrap', gap: 1 }}>
                    {colors.map((color) => {
                      const hex = colorHex(color);
                      const active = color === colorOf(selectedVariant);
                      return (
                        <Box
                          key={color}
                          component="button"
                          type="button"
                          aria-pressed={active}
                          onClick={() => pickColor(color)}
                          sx={{ ...choiceSx(active), borderRadius: '10px', height: 38, px: 1.5, fontWeight: 600 }}
                        >
                          {hex && <Box component="span" sx={{ width: 16, height: 16, borderRadius: '50%', bgcolor: hex, border: `1px solid ${C.faint}` }} />}
                          {color}
                        </Box>
                      );
                    })}
                  </Box>
                </>
              )}

              <Box sx={{ display: 'flex', justifyContent: 'space-between', alignItems: 'baseline', mt: 2, mb: 1 }}>
                <Typography sx={labelSx}>Size</Typography>
                {/* Số còn bán + mã TH (mã vạch) của màu/size đang chọn, để đối chiếu khi khách gửi mã */}
                {selectedVariant && (
                  <Typography sx={{ fontSize: 11.5, color: C.muted }}>
                    {[remaining > 0 ? `Có thể bán ${remaining}` : null, selectedVariant.code ? `Mã ${selectedVariant.code}` : null].filter(Boolean).join(' · ')}
                  </Typography>
                )}
              </Box>
              <Box sx={{ display: 'grid', gridTemplateColumns: 'repeat(4, minmax(0, 1fr))', gap: 1 }}>
                {sizes.map((v) => {
                  const left = remainingOf(v);
                  const active = idOf(v) === variantId;
                  const added = cart.some((item) => item.variantId === idOf(v));
                  return (
                    <Box
                      key={idOf(v)}
                      component="button"
                      type="button"
                      aria-pressed={active}
                      disabled={left <= 0}
                      onClick={() => setSelectedVariant(v)}
                      sx={{
                        ...choiceSx(active && left > 0),
                        flexDirection: 'column',
                        gap: 0,
                        borderRadius: '11px',
                        minHeight: 52,
                        px: 0.5,
                        '&:disabled': { cursor: 'not-allowed', borderStyle: 'dashed', bgcolor: C.bg, color: C.muted }
                      }}
                    >
                      <Box component="span" sx={{ fontSize: 14.5, fontWeight: 800, textDecoration: left <= 0 && !added ? 'line-through' : 'none' }}>
                        {v.size || 'Một cỡ'}
                      </Box>
                      {/* Còn nhiều thì không ghi số (gọn); sắp hết ghi "Còn 3" màu cam; hết thì ghi rõ */}
                      {left <= LOW_STOCK && (
                        <Box component="span" sx={{ fontSize: 11.5, fontWeight: left > 0 ? 700 : 500, color: left > 0 ? '#B45309' : 'inherit' }}>
                          {left > 0 ? `Còn ${left}` : added ? 'Đã lấy hết' : 'Hết hàng'}
                        </Box>
                      )}
                    </Box>
                  );
                })}
              </Box>
              {inCart > 0 && <Typography sx={{ mt: 1.25, fontSize: 12, color: C.cyanText, fontWeight: 600 }}>Trong đơn đã có {inCart} cái loại này</Typography>}
            </>
          )}
        </Box>

        {!loading && variants.length > 0 && (
          <Box sx={{ display: 'flex', gap: 1.25, px: 2.25, pt: 1.25, pb: 2.25, flexShrink: 0 }}>
            <QtyStepper
              height={46}
              value={quantity}
              minusDisabled={quantity <= 1}
              plusDisabled={quantity >= remaining}
              onMinus={() => setQty(quantity - 1)}
              onPlus={() => setQty(quantity + 1)}
            />
            <Button
              fullWidth
              variant="contained"
              disabled={remaining <= 0}
              onClick={() => {
                // Chỉ đóng khi thêm được; bị từ chối (hết hàng / vượt tồn) thì giữ khung để chọn lại
                if (addToCart(product, selectedVariant, quantity) !== false) onClose();
              }}
              sx={{ ...primaryButtonSx, height: 46, borderRadius: '12px', fontSize: 14, fontWeight: 800, '&.Mui-disabled': { bgcolor: C.border, color: C.muted } }}
            >
              {remaining > 0 ? `Thêm vào đơn · ${money(price * quantity)}` : 'Không còn hàng để thêm'}
            </Button>
          </Box>
        )}
      </Box>
    </Box>
  );
}
