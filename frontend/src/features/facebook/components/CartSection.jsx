import { useEffect, useRef, useState } from 'react';
import { Alert, Avatar, Box, IconButton, Pagination, Stack, Typography } from '@mui/material';
import { DeleteOutlined, MinusOutlined, PlusOutlined } from '@ant-design/icons';
import { C, money } from '../constants';

// Mỗi trang hóa đơn hiện tối đa 5 món, nhiều hơn thì sang trang (cột tạo đơn không bị dài ra)
const PAGE_SIZE = 5;

/** Cột 3 - mục 3: giỏ hàng chốt đơn. */
export default function CartSection({
  cartQty,
  submitAttempted,
  cartValid,
  cart,
  removeFromCart,
  updateQuantity,
  shortageText,
  holding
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
    <>
      <Typography sx={{ fontSize: 12.5, fontWeight: 700, color: C.text, mb: holding && cart.length > 0 ? 0.25 : 1 }}>
        Hóa đơn ({cartQty} món)
      </Typography>
      {/* Hóa đơn của khách đã chọn được giữ hàng ở server, không sửa gì 30 phút thì tự nhả */}
      {holding && cart.length > 0 && (
        <Typography sx={{ fontSize: 11.5, color: C.muted, mb: 1 }}>Đang giữ hàng cho khách · tự nhả sau 30 phút không sửa</Typography>
      )}

      {submitAttempted && !cartValid && (
        <Alert severity="error" sx={{ mb: 1, py: 0.5, fontSize: 12 }}>
          Bấm chọn size / màu để thêm sản phẩm vào hóa đơn.
        </Alert>
      )}
      {cart.length === 0 ? (
        <Typography sx={{ fontSize: 12.5, color: C.muted, fontStyle: 'italic', py: 1 }}>Chưa có món nào được chọn</Typography>
      ) : (
        <Stack spacing={1} sx={{ mb: 2 }}>
          {pageItems.map((item) => (
            <Box
              key={item.variantId}
              sx={{
                display: 'flex',
                gap: 1.25,
                p: 1,
                borderRadius: '10px',
                // Bị mua mất trong lúc soạn đơn: viền đỏ để nhân viên thấy ngay
                border: `1px solid ${item.quantity > Number(item.stock ?? 0) ? '#FCA5A5' : C.border}`,
                bgcolor: item.quantity > Number(item.stock ?? 0) ? '#FEF2F2' : '#fff'
              }}
            >
              <Avatar src={item.image || undefined} variant="rounded" sx={{ width: 44, height: 44, bgcolor: '#E0F2FE', color: '#0284C7', fontSize: 13, fontWeight: 700 }}>
                {(item.productName || 'P').charAt(0).toUpperCase()}
              </Avatar>
              <Box sx={{ flex: 1, minWidth: 0 }}>
                <Stack direction="row" sx={{ justifyContent: 'space-between', alignItems: 'flex-start', gap: 1 }}>
                  <Typography sx={{ fontSize: 12.5, fontWeight: 700, lineHeight: 1.25, color: C.text }}>{item.productName}</Typography>
                  <IconButton size="small" aria-label="Bỏ khỏi hóa đơn" onClick={() => removeFromCart(item.variantId)} sx={{ p: 0.25, color: '#94A3B8', '&:hover': { color: C.danger } }}>
                    <DeleteOutlined style={{ fontSize: 12 }} />
                  </IconButton>
                </Stack>
                <Typography sx={{ fontSize: 11.5, color: C.muted }}>
                  {item.size} / {item.color} · {money(item.price)}
                  {Number(item.originalPrice) > item.price && (
                    <Box component="span" sx={{ ml: 0.5, textDecoration: 'line-through', color: '#94A3B8' }}>
                      {money(item.originalPrice)}
                    </Box>
                  )}
                </Typography>
                <Stack direction="row" sx={{ justifyContent: 'space-between', alignItems: 'center', mt: 0.5 }}>
                  <Stack direction="row" sx={{ alignItems: 'center', border: `1px solid ${C.border}`, borderRadius: '8px' }}>
                    <IconButton size="small" aria-label="Bớt 1" onClick={() => updateQuantity(item.variantId, -1)} sx={{ p: 0.4 }}>
                      <MinusOutlined style={{ fontSize: 10.5 }} />
                    </IconButton>
                    <Typography sx={{ fontSize: 12.5, fontWeight: 700, minWidth: 22, textAlign: 'center' }}>{item.quantity}</Typography>
                    <IconButton size="small" aria-label="Thêm 1" onClick={() => updateQuantity(item.variantId, 1)} sx={{ p: 0.4 }}>
                      <PlusOutlined style={{ fontSize: 10.5 }} />
                    </IconButton>
                  </Stack>
                  <Typography sx={{ fontSize: 13, fontWeight: 700, color: C.text }}>{money(item.price * item.quantity)}</Typography>
                </Stack>
                {item.quantity > Number(item.stock ?? 0) && (
                  <Typography sx={{ fontSize: 11.5, fontWeight: 700, color: '#B91C1C', mt: 0.5 }}>
                    Không đủ hàng: {shortageText(item)}
                  </Typography>
                )}
              </Box>
            </Box>
          ))}

          {shortElsewhere && (
            <Typography sx={{ fontSize: 11.5, fontWeight: 700, color: '#B91C1C' }}>Có món không đủ hàng ở trang khác</Typography>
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
    </>
  );
}
