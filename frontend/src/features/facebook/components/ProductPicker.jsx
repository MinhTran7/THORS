import { useEffect, useState } from 'react';
import { Box, Button, CircularProgress, IconButton, InputAdornment, TextField, Typography } from '@mui/material';
import { BulbOutlined, CloseOutlined, LeftOutlined, PlusOutlined, RightOutlined, ScanOutlined, SearchOutlined } from '@ant-design/icons';
import { C, primaryButtonSx } from '../../sales/theme';
import { getId, money } from '../constants';
import ProductThumb from './ProductThumb';

// Khung "Khách vừa nhắc": 3 món / trang; lưới sản phẩm: hiện dần 12 món một lần
const SUGGEST_PAGE_SIZE = 3;
const GRID_PAGE_SIZE = 12;

// Giá trên thẻ: các màu/size khác giá thì ghi khoảng "min – max"; chưa có giá thì ghi rõ cho người lên đơn
const priceText = (p) => {
  const min = p.minPrice != null ? Number(p.minPrice) : null;
  const max = p.maxPrice != null ? Number(p.maxPrice) : null;
  if (min == null) return 'Chưa có giá';
  return max != null && max > min ? `${money(min)} – ${money(max)}` : money(min);
};

const suggestButtonSx = { minWidth: 0, px: 0.75, py: 0.25, fontSize: 12, fontWeight: 700, textTransform: 'none', color: C.yellowText, whiteSpace: 'nowrap' };

/** Bước 1 - Chọn hàng: tìm / quét mã, món khách vừa nhắc trong chat, lưới sản phẩm bằng ảnh. */
export default function ProductPicker({
  cart,
  detectedProductSuggestions,
  sendProductSample,
  onOpenProduct,
  searchProd,
  setSearchProd,
  addByCode,
  setCameraOpen,
  codeMatch,
  pendingAddCode,
  filteredProducts,
  selectedPsid,
  sendingSampleId
}) {
  const [suggestPage, setSuggestPage] = useState(0);
  const [visibleCount, setVisibleCount] = useState(GRID_PAGE_SIZE);
  // Đổi khách (hội thoại khác) thì quay về trang gợi ý đầu; đổi từ khóa thì lưới về lại nhóm đầu
  useEffect(() => setSuggestPage(0), [selectedPsid]);
  useEffect(() => setVisibleCount(GRID_PAGE_SIZE), [searchProd]);

  // Số lượng mỗi sản phẩm đang có trong hóa đơn (cộng mọi màu / size)
  const qtyByProduct = {};
  cart.forEach((item) => {
    qtyByProduct[item.productId] = (qtyByProduct[item.productId] || 0) + item.quantity;
  });

  // Gợi ý các sản phẩm khách nhắc trong chat. Món đã có trong hóa đơn VẪN giữ lại (khách hay lấy thêm màu / size khác
  // của cùng sản phẩm), chỉ ghi kèm số đang có trong đơn
  const suggestions = detectedProductSuggestions;
  const suggestPageCount = Math.ceil(suggestions.length / SUGGEST_PAGE_SIZE);
  // Danh sách gợi ý ngắn lại (tin nhắn mới) thì lùi về trang cuối còn món
  const page = Math.max(0, Math.min(suggestPage, suggestPageCount - 1));

  return (
    <>
      <TextField
        fullWidth
        size="small"
        placeholder="Tìm tên hoặc quét mã TH..."
        value={searchProd}
        onChange={(e) => setSearchProd(e.target.value)}
        onKeyDown={(e) => {
          if (e.key === 'Enter' && codeMatch) {
            e.preventDefault();
            addByCode(codeMatch);
          }
        }}
        // MUI 9 bỏ InputProps (biểu tượng trong ô bị bỏ qua) -> dùng slotProps.input
        slotProps={{
          htmlInput: { 'aria-label': 'Tìm sản phẩm' },
          input: {
            startAdornment: (
              <InputAdornment position="start">
                <SearchOutlined style={{ color: C.muted, fontSize: 15 }} />
              </InputAdornment>
            ),
            endAdornment: (
              <InputAdornment position="end">
                {searchProd && (
                  <IconButton size="small" aria-label="Xóa ô tìm" onClick={() => setSearchProd('')}>
                    <CloseOutlined style={{ fontSize: 12 }} />
                  </IconButton>
                )}
                <IconButton
                  size="small"
                  aria-label="Quét mã bằng camera"
                  title="Có máy quét: cứ bóp cò là thêm vào hóa đơn. Không có máy quét: bấm để quét bằng camera."
                  onClick={() => setCameraOpen(true)}
                >
                  <ScanOutlined style={{ fontSize: 17, color: C.muted }} />
                </IconButton>
              </InputAdornment>
            )
          }
        }}
        sx={{
          '& .MuiOutlinedInput-root': {
            height: 42,
            borderRadius: '12px',
            fontSize: 13,
            bgcolor: C.surface,
            '& fieldset': { borderColor: C.border },
            '&:hover fieldset, &.Mui-focused fieldset': { borderColor: C.cyan }
          }
        }}
      />

      {/* Đúng mã TH: hiện đúng màu/size (ảnh, mã · màu · size, tồn), Thêm hoặc Enter là vào giỏ */}
      {codeMatch && (
        <Box
          sx={{
            display: 'flex',
            alignItems: 'center',
            gap: 1.25,
            p: 1,
            mt: 1.25,
            borderRadius: '12px',
            border: `1.5px solid ${C.cyan}`,
            bgcolor: C.surface
          }}
        >
          <ProductThumb src={codeMatch.image} name={codeMatch.productName} size={44} />
          <Box sx={{ flex: 1, minWidth: 0 }}>
            <Typography sx={{ fontSize: 13, fontWeight: 700, color: C.text }} noWrap>
              {codeMatch.productName}
            </Typography>
            <Typography sx={{ fontSize: 11.5, color: C.muted }} noWrap>
              {[codeMatch.code, codeMatch.color, codeMatch.size, codeMatch.stock > 0 ? `Còn ${codeMatch.stock}` : 'Hết hàng']
                .filter(Boolean)
                .join(' · ')}
            </Typography>
          </Box>
          <Button
            size="small"
            variant="contained"
            disabled={codeMatch.stock <= 0 || pendingAddCode === codeMatch.code}
            onClick={() => addByCode(codeMatch)}
            sx={{ ...primaryButtonSx, borderRadius: '9px', fontSize: 12, whiteSpace: 'nowrap' }}
          >
            {pendingAddCode === codeMatch.code ? 'Đang thêm…' : 'Thêm ↵'}
          </Button>
        </Box>
      )}

      {suggestions.length > 0 && (
        <Box sx={{ mt: 1.25, px: 1.5, py: 0.75, borderRadius: '12px', bgcolor: C.yellow, color: C.yellowText }}>
          <Box sx={{ display: 'flex', alignItems: 'center', gap: 0.75, minHeight: 26 }}>
            <BulbOutlined style={{ fontSize: 13 }} />
            <Typography sx={{ flex: 1, fontSize: 12, fontWeight: 700 }}>
              Khách vừa nhắc{suggestions.length > 1 ? ` (${suggestions.length})` : ''}
            </Typography>
            {suggestPageCount > 1 && (
              <>
                <IconButton size="small" aria-label="Trang gợi ý trước" disabled={page === 0} onClick={() => setSuggestPage(page - 1)} sx={{ p: 0.5, color: 'inherit' }}>
                  <LeftOutlined style={{ fontSize: 11 }} />
                </IconButton>
                <Typography sx={{ fontSize: 11.5, fontWeight: 700 }}>
                  {page + 1}/{suggestPageCount}
                </Typography>
                <IconButton size="small" aria-label="Trang gợi ý sau" disabled={page >= suggestPageCount - 1} onClick={() => setSuggestPage(page + 1)} sx={{ p: 0.5, color: 'inherit' }}>
                  <RightOutlined style={{ fontSize: 11 }} />
                </IconButton>
              </>
            )}
          </Box>
          {suggestions.slice(page * SUGGEST_PAGE_SIZE, (page + 1) * SUGGEST_PAGE_SIZE).map(({ product }) => (
            <Box key={getId(product)} sx={{ display: 'flex', alignItems: 'center', gap: 0.5 }}>
              <Typography sx={{ flex: 1, minWidth: 0, fontSize: 12.5 }} noWrap>
                {product.productName}
                {qtyByProduct[getId(product)] ? (
                  <Box component="span" sx={{ ml: 0.75, fontSize: 11.5, fontWeight: 700, opacity: 0.85 }}>
                    · Trong đơn {qtyByProduct[getId(product)]}
                  </Box>
                ) : null}
              </Typography>
              <Button size="small" disabled={!selectedPsid || Boolean(sendingSampleId)} onClick={() => sendProductSample(product)} sx={{ ...suggestButtonSx, fontWeight: 600 }}>
                {sendingSampleId === getId(product) ? <CircularProgress size={12} color="inherit" /> : 'Gửi mẫu'}
              </Button>
              <Button size="small" onClick={() => onOpenProduct(product)} sx={suggestButtonSx}>
                Chọn
              </Button>
            </Box>
          ))}
        </Box>
      )}

      {filteredProducts.length === 0 ? (
        <Typography sx={{ py: 5, textAlign: 'center', fontSize: 13, color: C.muted }}>Không tìm thấy sản phẩm nào</Typography>
      ) : (
        <Box sx={{ display: 'grid', gridTemplateColumns: 'repeat(2, minmax(0, 1fr))', gap: 1.25, mt: 1.5 }}>
          {filteredProducts.slice(0, visibleCount).map((p) => {
            const qty = qtyByProduct[getId(p)] || 0;
            // Còn bán = tồn − hàng đang giữ cho đơn khác (sellableStock); không có thì dùng tồn kho
            const stock = p.sellableStock ?? p.totalStock;
            const soldOut = stock != null && Number(stock) <= 0;
            // Số biến thể (tổ hợp màu + size) đang bán; variantCount của API đếm cả biến thể đã ẩn nên chỉ dùng khi thiếu
            const variantCount = p.activeVariantCount ?? p.variantCount;
            const info = [soldOut ? 'Hết hàng' : stock != null ? `Còn ${stock}` : null, variantCount > 1 ? `${variantCount} biến thể` : null]
              .filter(Boolean)
              .join(' · ');
            return (
              <Box
                key={getId(p)}
                component="button"
                type="button"
                aria-label={`Chọn ${p.productName}${qty ? `, đang có ${qty} trong đơn` : ''}${soldOut ? ', hết hàng' : ''}`}
                title={qty ? `Đang có ${qty} trong đơn` : undefined}
                // Hết hàng: thẻ mờ, không bấm mở được (không thêm được vào hóa đơn)
                disabled={soldOut}
                onClick={() => onOpenProduct(p)}
                sx={{
                  opacity: soldOut ? 0.55 : 1,
                  '&:disabled': { cursor: 'not-allowed' },
                  p: 0.75,
                  textAlign: 'left',
                  fontFamily: 'inherit',
                  bgcolor: C.surface,
                  border: `1.5px solid ${qty ? C.yellowBorder : C.border}`,
                  borderRadius: '14px',
                  cursor: 'pointer',
                  '&:hover': { borderColor: qty ? C.yellowBorder : C.cyan },
                  '&:focus-visible': { outline: `2px solid ${C.cyanText}`, outlineOffset: 1 }
                }}
              >
                <Box sx={{ position: 'relative' }}>
                  {/* API /products trả ảnh chính ở primaryImageUrl (giống trang Sản phẩm); imageUrl / images để dự phòng */}
                  <ProductThumb src={p.primaryImageUrl || p.imageUrl || p.images?.[0]?.imageUrl} name={p.productName} size="100%" height={112} selected={qty > 0} />
                  <Box
                    component="span"
                    sx={{
                      position: 'absolute',
                      right: 7,
                      bottom: 7,
                      minWidth: 26,
                      height: 26,
                      px: 0.5,
                      borderRadius: 99,
                      display: 'grid',
                      placeItems: 'center',
                      fontSize: 13,
                      fontWeight: 800,
                      bgcolor: qty ? C.yellowBorder : C.surface,
                      color: qty ? C.creamText : C.cyanText
                    }}
                  >
                    {qty || <PlusOutlined style={{ fontSize: 12 }} />}
                  </Box>
                </Box>
                <Typography sx={{ mt: 0.75, px: 0.5, fontSize: 12.5, fontWeight: 700, color: C.text }} noWrap title={p.productName}>
                  {p.productName}
                </Typography>
                {/* Giá + mã SKU để đối chiếu khi khách gửi mã */}
                <Typography sx={{ px: 0.5, pb: 0.25, fontSize: 12.5, fontWeight: 600, color: C.body }} noWrap>
                  {priceText(p)}
                </Typography>
                {/* Còn bán / hết hàng và số biến thể */}
                {info && (
                  <Typography sx={{ px: 0.5, pb: 0.25, fontSize: 11.5, fontWeight: soldOut ? 700 : 500, color: soldOut ? C.errorText : C.muted }} noWrap>
                    {info}
                  </Typography>
                )}
                {p.sku && (
                  <Typography sx={{ px: 0.5, pb: 0.25, fontSize: 11.5, color: C.muted }} noWrap>
                    {p.sku}
                  </Typography>
                )}
              </Box>
            );
          })}
        </Box>
      )}
      {filteredProducts.length > visibleCount && (
        <Button
          fullWidth
          onClick={() => setVisibleCount(visibleCount + GRID_PAGE_SIZE)}
          sx={{ mt: 1.25, fontSize: 12.5, fontWeight: 700, textTransform: 'none', color: C.cyanText }}
        >
          Xem thêm {filteredProducts.length - visibleCount} sản phẩm
        </Button>
      )}
    </>
  );
}
