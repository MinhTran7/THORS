import { useEffect, useRef, useState } from 'react';
import { Box, Button, IconButton, Pagination, Stack, Typography } from '@mui/material';
import { DeleteOutlined, PlusOutlined, ShoppingCartOutlined } from '@ant-design/icons';
import { C } from '../../sales/theme';
import { money } from '../constants';
import ProductThumb from './ProductThumb';
import QtyStepper from './QtyStepper';

// Mỗi trang hóa đơn hiện tối đa 5 món, nhiều hơn thì sang trang (cột tạo đơn không bị dài ra)
const PAGE_SIZE = 5;

/** Bước 2 - Hóa đơn: các sản phẩm trong đơn. */
export default function CartSection({
  cartQty,
  productCount,
  cart,
  removeFromCart,
  updateQuantity,
  shortageText,
  onAddMore
}) {
  const [page, setPage] = useState(1);
  const pageCount = Math.max(1, Math.ceil(cart.length / PAGE_SIZE));
  const prevLenRef = useRef(cart.length);
  // Vừa thêm món mới (món mới nằm cuối) -> nhảy tới trang cuối để thấy ngay; xóa bớt làm hết trang -> lùi về trang cuối còn lại
  useEffect(() => {
    if (cart.length > prevLenRef.current) setPage(pageCount);
    else if (page > pageCount) setPage(pageCount);
    prevLenRef.current = cart.length;
  }, [cart.length, pageCount, page]);
  const pageItems = cart.slice((page - 1) * PAGE_SIZE, page * PAGE_SIZE);
  // Món thiếu hàng nằm ở trang khác -> nhắc để nhân viên không bỏ sót
  const shortElsewhere = cart.some((it, idx) => it.quantity > Number(it.stock ?? 0) && Math.floor(idx / PAGE_SIZE) + 1 !== page);

  return (
    <Box sx={{ p: 1.5, bgcolor: C.surface, border: `1px solid ${C.border}`, borderRadius: '14px' }}>
      <Box sx={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center' }}>
        <Typography sx={{ fontSize: 13, fontWeight: 700, color: C.text }}>
          {/* Đếm số sản phẩm khác nhau, giống dòng "Tiền hàng (… sản phẩm)" ở chân */}
          Sản phẩm trong đơn ({productCount ?? cartQty})
        </Typography>
        <Button
          size="small"
          startIcon={<PlusOutlined style={{ fontSize: 11 }} />}
          onClick={onAddMore}
          sx={{ px: 0.75, fontSize: 12.5, fontWeight: 700, textTransform: 'none', color: C.cyanText }}
        >
          Thêm sản phẩm
        </Button>
      </Box>

      {cart.length === 0 ? (
        <Box sx={{ mt: 1, py: 2.5, textAlign: 'center', bgcolor: C.bg, borderRadius: '10px' }}>
          <ShoppingCartOutlined style={{ fontSize: 26, color: C.faint }} />
          <Typography sx={{ mt: 0.5, fontSize: 12.5, color: C.muted }}>Chưa có sản phẩm nào trong đơn</Typography>
        </Box>
      ) : (
        <Stack sx={{ mt: 0.5 }}>
          {pageItems.map((item) => {
            // Bị mua mất trong lúc soạn đơn: nền đỏ để nhân viên thấy ngay
            const short = item.quantity > Number(item.stock ?? 0);
            return (
              <Box
                key={item.variantId}
                sx={{
                  display: 'flex',
                  alignItems: 'center',
                  gap: 1.25,
                  py: 1.25,
                  borderTop: `1px solid ${C.borderLight}`,
                  '&:first-of-type': { borderTop: 0 },
                  ...(short && { mx: -0.75, px: 0.75, borderRadius: '10px', bgcolor: C.errorLight })
                }}
              >
                <ProductThumb src={item.image} name={item.productName} size={46} />
                <Box sx={{ flex: 1, minWidth: 0 }}>
                  <Typography sx={{ fontSize: 13, fontWeight: 700, lineHeight: 1.3, color: C.text }}>{item.productName}</Typography>
                  <Typography sx={{ fontSize: 11.5, color: C.muted }}>
                    {[item.size, item.color].filter(Boolean).join(' · ')} · {money(item.price)}
                    {Number(item.originalPrice) > item.price && (
                      <Box component="span" sx={{ ml: 0.5, textDecoration: 'line-through' }}>
                        {money(item.originalPrice)}
                      </Box>
                    )}
                  </Typography>
                  {short && <Typography sx={{ fontSize: 11.5, fontWeight: 700, color: C.errorText }}>Không đủ hàng: {shortageText(item)}</Typography>}
                </Box>
                <QtyStepper value={item.quantity} onMinus={() => updateQuantity(item.variantId, -1)} onPlus={() => updateQuantity(item.variantId, 1)} />
                <IconButton
                  size="small"
                  aria-label="Bỏ khỏi hóa đơn"
                  onClick={() => removeFromCart(item.variantId)}
                  sx={{ mx: -0.5, color: C.muted, '&:hover': { color: C.errorText } }}
                >
                  <DeleteOutlined style={{ fontSize: 14 }} />
                </IconButton>
              </Box>
            );
          })}

          {shortElsewhere && (
            <Typography sx={{ fontSize: 11.5, fontWeight: 700, color: '#B91C1C' }}>Có sản phẩm không đủ hàng ở trang khác</Typography>
          )}
          {pageCount > 1 && (
            <Stack direction="row" sx={{ alignItems: 'center', justifyContent: 'space-between', gap: 1 }}>
              <Typography sx={{ fontSize: 12, color: C.muted }}>
                Hiển thị {(page - 1) * PAGE_SIZE + 1}–{Math.min(page * PAGE_SIZE, cart.length)} / {cart.length}
              </Typography>
              <Pagination
                size="small"
                shape="rounded"
                count={pageCount}
                page={page}
                onChange={(_, v) => setPage(v)}
                sx={{
                  '& .MuiPaginationItem-root': { fontSize: 12.5, minWidth: 26, height: 26 },
                  '& .MuiPaginationItem-root.Mui-selected': { bgcolor: '#8EECF5', color: C.text, fontWeight: 700 },
                  '& .MuiPaginationItem-root.Mui-selected:hover': { bgcolor: '#76E5EF' }
                }}
              />
            </Stack>
          )}
        </Stack>
      )}
    </Box>
  );
}
