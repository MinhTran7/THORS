import { useEffect, useState } from 'react';
import { Alert, Box, CircularProgress, Dialog, IconButton, Typography } from '@mui/material';
import { CloseOutlined, EnvironmentOutlined, ShoppingCartOutlined } from '@ant-design/icons';
import { getProductById } from 'services/productService';
import { getImageColors, imagesForColor } from 'features/product/productDescription';
import { getVariantInventory } from 'services/salesService';
import { variantSalesOf } from '../hooks';
import { C, NO_EFFECTS } from '../theme';
import { isActive, money } from '../utils';

const num = (value) => Number(value || 0).toLocaleString('vi-VN');
const sectionTitle = { fontSize: 12, fontWeight: 700, color: C.subtle, textTransform: 'uppercase', letterSpacing: 0.5, mb: 1 };
const ORDER_TYPES = { 'In-Store': 'Tại quầy', Online: 'Online' };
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

function Stat({ title, value, color = C.text }) {
  return (
    <Box sx={{ p: 1.5, borderRadius: 2.5, bgcolor: C.bg, border: `1px solid ${C.border}` }}>
      <Typography sx={{ fontSize: 12, color: C.muted, fontWeight: 600 }}>{title}</Typography>
      <Typography sx={{ fontSize: 22, fontWeight: 800, mt: 0.25, color }}>{value}</Typography>
    </Box>
  );
}

// Thông tin món trong hóa đơn: chỗ để hàng, số lượng và đơn đang giữ của biến thể đang xem; bấm màu/size khác để xem biến thể đó
export default function ProductInfoDialog({ line, onClose }) {
  const [data, setData] = useState(null);
  const [salePrices, setSalePrices] = useState({});
  const [detailId, setDetailId] = useState(null);
  const [stock, setStock] = useState(null);
  const [imageIndex, setImageIndex] = useState(0);
  const [error, setError] = useState('');

  // Mở hộp: tải sản phẩm (mọi biến thể) và giá/số bán được (1 lần gọi mỗi thứ)
  useEffect(() => {
    if (!line) return undefined;
    let active = true;
    setData(null);
    setSalePrices({});
    setDetailId(line.variantId);
    setError('');
    getProductById(line.productId)
      .then((res) => active && setData(res))
      .catch((err) => active && setError(err.message || 'Không thể tải thông tin sản phẩm.'));
    variantSalesOf(line.productId).then((res) => active && setSalePrices(res));
    return () => {
      active = false;
    };
  }, [line]);

  // Chỗ để, tồn và đơn đang giữ: chỉ tải cho biến thể đang xem
  useEffect(() => {
    if (!detailId) return undefined;
    let active = true;
    setStock(null);
    setImageIndex(0);
    getVariantInventory(detailId)
      .then((res) => active && setStock(res))
      .catch(() => active && setStock({}));
    return () => {
      active = false;
    };
  }, [detailId]);

  const product = data?.product;
  const variants = (data?.variants || []).filter((v) => isActive(v) || v.detailId === detailId);
  const variant = variants.find((v) => v.detailId === detailId);
  const sellableOf = (v) => Number(salePrices[v.detailId]?.available ?? v.sellableQuantity ?? 0);
  const salePriceOf = (v) => Number(salePrices[v.detailId]?.price ?? v.price);

  // Ảnh đúng màu của biến thể đang xem (chủ shop gắn màu cho ảnh ở trang Sửa sản phẩm)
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
  const holds = stock?.holds || [];
  // Có thể bán ở quầy còn trừ hàng đang báo lỗi: phần chênh lệch là số chiếc lỗi
  const defective = stock?.stock_quantity != null ? stock.stock_quantity - (stock.held_quantity ?? 0) - sellableOf(variant ?? {}) : 0;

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
            {/* Ảnh, tên, màu · size, mã, giá */}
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
                  <Typography sx={{ fontSize: 20, fontWeight: 800, color: C.cyanText }}>
                    {variant.price == null ? 'Chưa có giá' : money(salePriceOf(variant))}
                  </Typography>
                  {variant.price != null && salePriceOf(variant) < Number(variant.price) && (
                    <Typography sx={{ fontSize: 13.5, color: C.subtle, textDecoration: 'line-through' }}>{money(variant.price)}</Typography>
                  )}
                </Box>
              </Box>
            </Box>

            {/* Chỗ để hàng */}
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
                      {l.label} · {num(l.quantity)}
                    </Tag>
                  ))}
                </Box>
              ) : (
                <Typography sx={{ fontSize: 13.5, color: C.muted }}>Không còn hàng trong kho.</Typography>
              )}
            </Box>

            {/* Số lượng */}
            <Box>
              <Typography sx={sectionTitle}>Số lượng</Typography>
              <Box sx={{ display: 'grid', gridTemplateColumns: 'repeat(3, 1fr)', gap: 1.25 }}>
                <Stat title="Tồn kho" value={num(stock?.stock_quantity ?? variant.stockQuantity)} />
                <Stat title="Đang giữ cho đơn khác" value={num(stock?.held_quantity ?? 0)} />
                <Stat title="Có thể bán" value={num(sellableOf(variant))} color={sellableOf(variant) > 0 ? C.green : C.error} />
              </Box>
              {(holds.length > 0 || defective > 0) && (
                <Box sx={{ mt: 1.25, display: 'flex', flexDirection: 'column', gap: 0.5 }}>
                  {holds.map((h) => (
                    <Typography key={h.order_item_id} sx={{ fontSize: 13, color: C.body }}>
                      • Đơn <b>{h.order_number}</b> ({ORDER_TYPES[h.order_type] || h.order_type}) đang giữ {num(h.reserved_quantity)}
                    </Typography>
                  ))}
                  {defective > 0 && (
                    <Typography sx={{ fontSize: 13, color: C.body }}>• {num(defective)} chiếc đang báo lỗi, chưa bán được</Typography>
                  )}
                </Box>
              )}
            </Box>

            {/* Bảng biến thể: bấm một dòng để xem chỗ để và số lượng của biến thể đó */}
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
