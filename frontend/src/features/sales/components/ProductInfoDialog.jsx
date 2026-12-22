import { useEffect, useState } from 'react';
import { Alert, Box, CircularProgress, Dialog, IconButton, Typography } from '@mui/material';
import { CloseOutlined, EnvironmentOutlined, ShoppingCartOutlined } from '@ant-design/icons';
import { getImageColors, imagesForColor } from 'features/product/productDescription';
import { useProductInfo, useVariantStock } from '../hooks';
import { C, NO_EFFECTS } from '../theme';
import { isActive, money } from '../utils';

// Định dạng số
const num = (value) => Number(value || 0).toLocaleString('vi-VN');
const sectionTitle = { fontSize: 12, fontWeight: 700, color: C.subtle, textTransform: 'uppercase', letterSpacing: 0.5, mb: 1 };
const tableRow = {
  display: 'grid',
  gridTemplateColumns: { xs: '36px 1.4fr 1fr 1fr 64px', sm: '44px 2fr 1.2fr 1.2fr 72px' },
  gap: 1.5,
  alignItems: 'center',
  px: 1.5,
  py: 1
};
const headCell = { fontSize: 11.5, fontWeight: 700, color: C.subtle, textTransform: 'uppercase', letterSpacing: 0.3 };
const cell = { fontSize: 13, color: C.text, minWidth: 0 };

// Nhãn nhỏ
function Tag({ children, bg = C.borderLight, color = C.body, sx }) {
  return (
    <Box
      component="span"
      sx={{ px: 1.25, py: 0.5, borderRadius: 1.5, bgcolor: bg, color, fontSize: 13, fontWeight: 700, whiteSpace: 'nowrap', ...sx }}
    >
      {children}
    </Box>
  );
}

// Ô số liệu
function Stat({ title, value, color = C.text }) {
  return (
    <Box sx={{ flex: '1 1 110px', p: 1.5, borderRadius: 2.5, bgcolor: C.bg, border: `1px solid ${C.border}` }}>
      <Typography sx={{ fontSize: 12, color: C.muted, fontWeight: 600 }}>{title}</Typography>
      <Typography sx={{ fontSize: 22, fontWeight: 800, mt: 0.25, color }}>{value}</Typography>
    </Box>
  );
}

// Dấu phép tính giữa các ô số liệu
function Operator({ children }) {
  return <Typography sx={{ fontSize: 20, fontWeight: 800, color: C.subtle }}>{children}</Typography>;
}

// Popup thông tin sản phẩm: biến thể, giá, tồn kho, vị trí kệ, hàng đang giữ.
// cart: giỏ đang hiện (gồm các thay đổi chờ server); heldCart: giỏ server đã giữ xong;
// settled: giỏ không còn thay đổi chờ server giữ; holdActive: hạn giữ hàng còn không
export default function ProductInfoDialog({ line, draftNumber, cart = [], heldCart = [], settled = true, holdActive = false, onClose }) {
  const { data, error } = useProductInfo(line);
  const [detailId, setDetailId] = useState(null);
  const [imageIndex, setImageIndex] = useState(0);
  // Số lượng của biến thể đang xem trong một giỏ
  const quantityIn = (lines) => lines.filter((l) => l.variantId === detailId).reduce((sum, l) => sum + l.quantity, 0);
  const cartQuantity = quantityIn(cart);
  const heldQuantity = quantityIn(heldCart);
  // Đóng popup thì bỏ mã biến thể, để lần mở sau luôn tải lại số liệu kho mới nhất;
  // chỉ tải khi giỏ đã giữ xong; giữ xong lần mới (vd quét thêm khi popup đang mở) thì tải lại
  const snap = useVariantStock(line ? detailId : null, line?.productId, heldQuantity, draftNumber, settled);
  const stock = snap?.stock;

  useEffect(() => {
    if (line) setDetailId(line.variantId);
  }, [line]);

  useEffect(() => {
    setImageIndex(0);
  }, [detailId]);

  const product = data?.product;
  const variants = (data?.variants || []).filter((v) => isActive(v) || v.detailId === detailId);
  const variant = variants.find((v) => v.detailId === detailId);
  // Giá bán hiện tại của một biến thể
  const salePriceOf = (v) => Number(snap?.sales?.[v.detailId]?.price ?? v.price);

  const images = data?.images?.length
    ? imagesForColor(
        data.images.map((i) => i.imageUrl),
        getImageColors(product?.description),
        variant?.color
      )
    : [line?.image].filter(Boolean);

  const locations = [
    ...(stock?.location_rows || []).filter((l) => l.quantity > 0),
    ...(stock?.unassigned_quantity > 0 ? [{ label: 'Chưa xếp lên kệ', quantity: stock.unassigned_quantity, pending: true }] : [])
  ];
  // Mọi số dưới đây tính từ cùng một lần tải (snap) nên khớp nhau, không nhảy trong lúc server đang giữ hàng dở
  const holds = stock?.holds || [];
  const heldTotal = Number(stock?.held_quantity ?? 0);
  const base = snap?.base ?? 0;
  // Phần server đang giữ cho chính hóa đơn này lúc tải: tìm theo mã hóa đơn. Không thấy mã nào khớp (mã hóa đơn chờ vừa đổi,
  // tab chưa kịp nhận mã mới) mà hạn giữ còn thì lấy theo giỏ đã giữ xong lúc tải; hết hạn thì server đã trả hàng
  const ownHolds = holds.filter((h) => Boolean(draftNumber) && h.order_number === draftNumber);
  const serverOwnHeld = ownHolds.length
    ? ownHolds.reduce((sum, h) => sum + Number(h.reserved_quantity || 0), 0)
    : holdActive
      ? Math.min(base, heldTotal)
      : 0;
  // Đơn khác đang giữ = tổng đang giữ trừ phần của hóa đơn này (không bao giờ đếm phần của hóa đơn này 2 lần)
  const otherHeld = Math.max(0, heldTotal - serverOwnHeld);
  const total = Number(stock?.stock_quantity ?? variant?.stockQuantity ?? 0);
  // Hàng lỗi = phần tồn không bị giữ mà cũng không bán được (số còn bán được lấy cùng lần tải với số kho)
  const snapSellable = Number(snap?.sales?.[detailId]?.available ?? 0);
  const defective = stock?.stock_quantity != null ? Math.max(0, total - serverOwnHeld - otherHeld - snapSellable) : 0;
  // Hóa đơn này giữ = phần server giữ lúc tải + phần giỏ đổi sau lần tải đó (server chưa giữ xong / chưa tải lại)
  const ownHeld = Math.max(0, serverOwnHeld + cartQuantity - base);
  const sellable = Math.max(0, total - ownHeld - otherHeld - defective);

  return (
    <Dialog
      className={NO_EFFECTS}
      open={Boolean(line)}
      onClose={onClose}
      fullWidth
      maxWidth="md"
      slotProps={{ paper: { sx: { borderRadius: 4, m: 2, overflow: 'hidden', display: 'flex', flexDirection: 'column' } } }}
    >
      <Box sx={{ display: 'flex', alignItems: 'center', px: { xs: 2.25, sm: 3 }, py: 1.75, borderBottom: `1px solid ${C.border}` }}>
        <Typography sx={{ fontSize: 15.5, fontWeight: 800, color: C.text }}>Thông tin sản phẩm</Typography>
        <IconButton onClick={onClose} size="small" sx={{ ml: 'auto', color: C.muted }}>
          <CloseOutlined />
        </IconButton>
      </Box>

      <Box sx={{ p: { xs: 2.25, sm: 3 }, overflowY: 'auto', color: C.text, display: 'flex', flexDirection: 'column', gap: 2.5 }}>
        {error ? (
          <Alert severity="error">{error}</Alert>
        ) : !product || !variant ? (
          <Box sx={{ py: 8, textAlign: 'center' }}>
            <CircularProgress size={28} sx={{ color: C.cyan }} />
          </Box>
        ) : (
          <>
            <Box sx={{ display: 'flex', gap: 2 }}>
              <Box sx={{ width: 140, flexShrink: 0 }}>
                <Box
                  sx={{
                    aspectRatio: '1',
                    borderRadius: 3,
                    bgcolor: C.bg,
                    border: `1px solid ${C.border}`,
                    overflow: 'hidden',
                    display: 'flex',
                    alignItems: 'center',
                    justifyContent: 'center'
                  }}
                >
                  {images.length ? (
                    <Box
                      component="img"
                      src={images[imageIndex] ?? images[0]}
                      alt={product.productName}
                      sx={{ width: '100%', height: '100%', objectFit: 'cover' }}
                    />
                  ) : (
                    <ShoppingCartOutlined style={{ fontSize: 32, color: C.faint }} />
                  )}
                </Box>
                {images.length > 1 && (
                  <Box sx={{ display: 'flex', flexWrap: 'wrap', gap: 1.25, mt: 1.5 }}>
                    {images.map((src, i) => (
                      <Box
                        key={src}
                        component="img"
                        src={src}
                        alt=""
                        onClick={() => setImageIndex(i)}
                        sx={{
                          width: 38,
                          height: 38,
                          p: 0.25,
                          boxSizing: 'border-box',
                          borderRadius: 1.5,
                          objectFit: 'cover',
                          cursor: 'pointer',
                          bgcolor: C.surface,
                          border: `2px solid ${i === imageIndex ? C.cyan : C.border}`,
                          opacity: i === imageIndex ? 1 : 0.7
                        }}
                      />
                    ))}
                  </Box>
                )}
              </Box>

              <Box sx={{ minWidth: 0 }}>
                <Typography sx={{ fontSize: 19, fontWeight: 800, lineHeight: 1.3 }}>{product.productName}</Typography>
                <Typography sx={{ fontSize: 15, fontWeight: 700, color: C.body, mt: 0.5 }}>
                  {[variant.color, variant.size].filter(Boolean).join(' · ') || '—'}
                </Typography>
                <Typography sx={{ fontSize: 13, color: C.muted, fontFamily: 'monospace', mt: 0.25 }}>{variant.code || '—'}</Typography>
                <Box sx={{ display: 'flex', alignItems: 'baseline', gap: 1, mt: 1.25, flexWrap: 'wrap' }}>
                  {/* Giá sau khuyến mãi tải cùng số liệu kho; chưa có thì chờ, không hiện giá gốc rồi đổi */}
                  {variant.price != null && !snap ? (
                    <CircularProgress size={16} sx={{ color: C.cyan }} />
                  ) : (
                    <Typography sx={{ fontSize: 20, fontWeight: 800, color: C.cyanText }}>
                      {variant.price == null ? 'Chưa có giá' : money(salePriceOf(variant))}
                    </Typography>
                  )}
                  {variant.price != null && snap && salePriceOf(variant) < Number(variant.price) && (
                    <Typography sx={{ fontSize: 13.5, color: C.subtle, textDecoration: 'line-through' }}>{money(variant.price)}</Typography>
                  )}
                </Box>
              </Box>
            </Box>

            <Box>
              <Typography sx={sectionTitle}>
                <EnvironmentOutlined style={{ marginRight: 6 }} />
                Chỗ để hàng
              </Typography>
              {!stock ? (
                <CircularProgress size={18} sx={{ color: C.cyan }} />
              ) : locations.length ? (
                <Box sx={{ display: 'flex', gap: 1, flexWrap: 'wrap' }}>
                  {locations.map((l) => (
                    <Tag key={l.label} bg={l.pending ? C.yellow : '#E0F7FA'} color={l.pending ? C.yellowText : C.cyanText}>
                      {l.label}
                    </Tag>
                  ))}
                </Box>
              ) : (
                <Typography sx={{ fontSize: 13.5, color: C.muted }}>Không còn hàng trong kho.</Typography>
              )}
            </Box>

            <Box>
              <Typography sx={sectionTitle}>Số lượng</Typography>
              {/* Chưa tải xong số liệu kho thì chờ, không hiện số tạm rồi đổi (nhìn như số bị nhảy) */}
              {!snap ? (
                <CircularProgress size={18} sx={{ color: C.cyan }} />
              ) : (
                <Box sx={{ display: 'flex', alignItems: 'center', flexWrap: 'wrap', gap: 1 }}>
                  <Stat title="Tồn kho" value={num(total)} />
                  <Operator>−</Operator>
                  <Stat title="Hóa đơn này giữ" value={num(ownHeld)} />
                  <Operator>−</Operator>
                  <Stat title="Đơn khác đang giữ" value={num(otherHeld)} />
                  {defective > 0 && (
                    <>
                      <Operator>−</Operator>
                      <Stat title="Hàng lỗi" value={num(defective)} />
                    </>
                  )}
                  <Operator>=</Operator>
                  <Stat title="Còn có thể bán" value={num(sellable)} color={sellable > 0 ? C.green : C.error} />
                </Box>
              )}
            </Box>

            <Box>
              <Typography sx={sectionTitle}>Các biến thể</Typography>
              <Box sx={{ border: `1px solid ${C.border}`, borderRadius: 2.5, overflow: 'hidden' }}>
                <Box sx={{ ...tableRow, bgcolor: C.bg }}>
                  <Typography sx={headCell}>STT</Typography>
                  <Typography sx={headCell}>Tên</Typography>
                  <Typography sx={headCell}>Mã biến thể</Typography>
                  <Typography sx={headCell}>Thông tin</Typography>
                  <Typography sx={{ ...headCell, textAlign: 'right' }}>Tồn kho</Typography>
                </Box>
                {variants.map((v, i) => {
                  const selected = v.detailId === detailId;
                  return (
                    <Box
                      key={v.detailId}
                      onClick={() => setDetailId(v.detailId)}
                      sx={{
                        ...tableRow,
                        cursor: 'pointer',
                        borderTop: `1px solid ${C.border}`,
                        bgcolor: selected ? C.yellow : 'transparent',
                        '&:hover': { bgcolor: selected ? C.yellow : C.bg }
                      }}
                    >
                      <Typography sx={{ ...cell, color: C.muted }}>{i + 1}</Typography>
                      <Typography sx={{ ...cell, fontWeight: 600, overflow: 'hidden', textOverflow: 'ellipsis', whiteSpace: 'nowrap' }}>
                        {product.productName}
                      </Typography>
                      <Typography sx={{ ...cell, fontFamily: 'monospace' }}>{v.code || '—'}</Typography>
                      <Typography sx={cell}>{[v.color, v.size].filter(Boolean).join(' · ') || '—'}</Typography>
                      <Typography
                        sx={{ ...cell, fontWeight: 700, textAlign: 'right', color: Number(v.stockQuantity) > 0 ? C.text : C.error }}
                      >
                        {num(v.stockQuantity)}
                      </Typography>
                    </Box>
                  );
                })}
              </Box>
            </Box>
          </>
        )}
      </Box>
    </Dialog>
  );
}
