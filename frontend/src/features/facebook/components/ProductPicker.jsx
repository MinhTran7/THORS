import { useEffect, useState } from 'react';
import { Avatar, Box, Button, Chip, CircularProgress, IconButton, InputAdornment, Stack, TextField, Typography } from '@mui/material';
import { BulbOutlined, CheckOutlined, CloseOutlined, LeftOutlined, PictureOutlined, RightOutlined, ScanOutlined, SearchOutlined } from '@ant-design/icons';
import { C, getId, getPrice, getStock, money, variantArrowSx } from '../constants';

/** Cột 3 - mục 2: gợi ý sản phẩm từ chat, tìm / quét sản phẩm, chọn biến thể. */
export default function ProductPicker({
  cart,
  detectedProductSuggestions,
  sendProductSample,
  setSelectedProduct,
  selectedProduct,
  searchProd,
  setSearchProd,
  addByCode,
  setCameraOpen,
  codeMatch,
  pendingAddCode,
  showAllProducts,
  setShowAllProducts,
  filteredProducts,
  selectedPsid,
  sendingSampleId,
  setSelectedVariant,
  loadingVariants,
  variants,
  variantRowRef,
  addToCart,
  selectedVariant
}) {
  // Khung "Phát hiện trong hội thoại": 5 món / trang; đổi khách (hội thoại khác) thì quay về trang đầu
  const SUGGEST_PAGE_SIZE = 5;
  const [suggestPage, setSuggestPage] = useState(0);
  useEffect(() => setSuggestPage(0), [selectedPsid]);

  return (
    <>
      <Typography sx={{ fontSize: 12.5, fontWeight: 700, color: C.text, mb: 1 }}>2. Chọn sản phẩm từ kho THORS</Typography>

      {/* Gợi ý các sản phẩm khách nhắc trong chat (bỏ qua món đang mở / đã có trong giỏ) */}
      {(() => {
        const inCartIds = new Set(cart.map((c) => String(c.productId)));
        const suggestions = detectedProductSuggestions.filter(
          ({ product }) =>
            !inCartIds.has(String(getId(product))) && (!selectedProduct || getId(selectedProduct) !== getId(product))
        );
        if (!suggestions.length) return null;
        const suggestPageCount = Math.ceil(suggestions.length / SUGGEST_PAGE_SIZE);
        // Chọn / thêm vào giỏ làm danh sách ngắn lại thì lùi về trang cuối còn món
        const page = Math.min(suggestPage, suggestPageCount - 1);
        const pageSuggestions = suggestions.slice(page * SUGGEST_PAGE_SIZE, (page + 1) * SUGGEST_PAGE_SIZE);
        return (
        <Box
          sx={{
            mb: 1.5,
            p: 1.2,
            borderRadius: '8px',
            bgcolor: '#FEF9C3',
            border: '1px dashed #EAB308'
          }}
        >
          <Stack direction="row" spacing={0.5} sx={{ alignItems: 'center', mb: 0.5 }}>
            <BulbOutlined style={{ color: '#CA8A04', fontSize: 13 }} />
            <Typography sx={{ fontSize: 12, fontWeight: 700, color: '#854D0E', flex: 1 }}>
              Phát hiện trong hội thoại{suggestions.length > SUGGEST_PAGE_SIZE ? ` (${suggestions.length} món)` : ''}:
            </Typography>
            {suggestPageCount > 1 && (
              <Stack direction="row" sx={{ alignItems: 'center' }}>
                <IconButton
                  size="small"
                  aria-label="Trang gợi ý trước"
                  disabled={page === 0}
                  onClick={() => setSuggestPage(page - 1)}
                  sx={{ p: 0.4, color: '#854D0E' }}
                >
                  <LeftOutlined style={{ fontSize: 11 }} />
                </IconButton>
                <Typography sx={{ fontSize: 11.5, fontWeight: 700, color: '#854D0E', minWidth: 30, textAlign: 'center' }}>
                  {page + 1}/{suggestPageCount}
                </Typography>
                <IconButton
                  size="small"
                  aria-label="Trang gợi ý sau"
                  disabled={page >= suggestPageCount - 1}
                  onClick={() => setSuggestPage(page + 1)}
                  sx={{ p: 0.4, color: '#854D0E' }}
                >
                  <RightOutlined style={{ fontSize: 11 }} />
                </IconButton>
              </Stack>
            )}
          </Stack>
          {pageSuggestions.map(({ product }) => (
          // Mỗi dòng cao cố định, cách nhau rõ: trước đây nút vàng các dòng gần như chạm nhau, lướt qua trông như va vào nhau
          <Box key={getId(product)} sx={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between', gap: 1, minHeight: 34, py: 0.5 }}>
            <Typography sx={{ fontSize: 12, color: '#713F12', fontWeight: 600, minWidth: 0, flex: 1 }} noWrap>
              {product.productName}
            </Typography>
            <Button
              size="small"
              disabled={!selectedPsid || Boolean(sendingSampleId)}
              onClick={() => sendProductSample(product)}
              sx={{ fontSize: 12, fontWeight: 700, textTransform: 'none', color: '#854D0E', px: 0.75, py: 0, height: 26, minWidth: 'auto', whiteSpace: 'nowrap' }}
            >
              {sendingSampleId === getId(product) ? <CircularProgress size={12} color="inherit" /> : 'Gửi mẫu'}
            </Button>
          <Button
            size="small"
            variant="contained"
            onClick={() => setSelectedProduct(product)}
            sx={{
              bgcolor: '#EAB308',
              color: '#713F12',
              fontSize: 12,
              fontWeight: 700,
              textTransform: 'none',
              px: 1,
              py: 0,
              height: 26,
              minWidth: 'auto',
              boxShadow: 'none',
              whiteSpace: 'nowrap',
              // Rê chuột chỉ đậm màu nền nhẹ, không đổi màu chữ: lướt chuột qua danh sách không bị chớp từng nút
              '&:hover': { bgcolor: '#DCA907', boxShadow: 'none' }
            }}
          >
            Chọn
          </Button>
          </Box>
          ))}
        </Box>
        );
      })()}

      {/* Tìm kiếm nhanh & Chọn sản phẩm */}
      {!selectedProduct ? (
        <Stack spacing={1} sx={{ mb: 1.5 }}>
          <TextField
            fullWidth
            size="small"
            placeholder="Gõ tên, nhập hoặc quét mã (TH...)"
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
              input: {
                startAdornment: (
                  <InputAdornment position="start">
                    <SearchOutlined style={{ color: C.muted, fontSize: 13 }} />
                  </InputAdornment>
                ),
                endAdornment: (
                  <InputAdornment position="end">
                    {searchProd && (
                      <IconButton size="small" aria-label="Xóa ô tìm" onClick={() => setSearchProd('')} sx={{ p: 0.25 }}>
                        <CloseOutlined style={{ fontSize: 11.5 }} />
                      </IconButton>
                    )}
                    <IconButton
                      size="small"
                      aria-label="Quét mã bằng camera"
                      title="Có máy quét: cứ bóp cò là thêm vào hóa đơn. Không có máy quét: bấm để quét bằng camera."
                      onClick={() => setCameraOpen(true)}
                      sx={{ p: 0.25, ml: 0.25 }}
                    >
                      <ScanOutlined style={{ fontSize: 15, color: C.muted }} />
                    </IconButton>
                  </InputAdornment>
                )
              }
            }}
            sx={{ '& .MuiOutlinedInput-root': { borderRadius: '8px', fontSize: 12.5 } }}
          />

          {/* Đúng mã TH: hiện đúng màu/size (ảnh, mã · màu · size, tồn), Thêm hoặc Enter là vào giỏ */}
          {codeMatch && (
            <Box
              onClick={() => addByCode(codeMatch)}
              sx={{
                display: 'flex',
                alignItems: 'center',
                gap: 1.25,
                p: 1,
                borderRadius: '8px',
                border: '1.5px solid #8EECF5',
                bgcolor: '#F0FCFE',
                cursor: codeMatch.stock > 0 ? 'pointer' : 'not-allowed',
                opacity: codeMatch.stock > 0 ? 1 : 0.6
              }}
            >
              <Avatar src={codeMatch.image || undefined} variant="rounded" sx={{ width: 40, height: 40, bgcolor: '#E0F2FE', color: '#0284C7' }}>
                {(codeMatch.productName || 'P').charAt(0).toUpperCase()}
              </Avatar>
              <Box sx={{ flex: 1, minWidth: 0 }}>
                <Typography sx={{ fontSize: 12.5, fontWeight: 700, color: C.text }} noWrap>
                  {codeMatch.productName}
                </Typography>
                <Typography sx={{ fontSize: 11.5, color: C.muted }} noWrap>
                  <Box component="span" sx={{ fontFamily: 'monospace', fontWeight: 600, color: C.text }}>
                    {codeMatch.code}
                  </Box>
                  {[codeMatch.color, codeMatch.size].filter(Boolean).map((part) => ` · ${part}`)}
                  {codeMatch.stock > 0 ? ` · Tồn ${codeMatch.stock}` : ' · Hết hàng'}
                </Typography>
              </Box>
              <Chip
                size="small"
                label={pendingAddCode === codeMatch.code ? 'Đang thêm…' : 'Thêm ↵'}
                sx={{ fontSize: 11.5, height: 22, bgcolor: '#087F8C', color: '#fff', fontWeight: 700, cursor: 'pointer' }}
              />
            </Box>
          )}

          {!searchProd.trim() && !showAllProducts ? (
            <Button
              size="small"
              onClick={() => setShowAllProducts(true)}
              sx={{ alignSelf: 'flex-start', px: 0.5, fontSize: 12, fontWeight: 600, textTransform: 'none', color: '#087F8C' }}
            >
              Xem tất cả sản phẩm ▾
            </Button>
          ) : (
          <Box
            sx={{
              maxHeight: 210,
              overflowY: 'auto',
              overscrollBehavior: 'contain',
              border: `1px solid ${C.border}`,
              borderRadius: '8px',
              bgcolor: '#FAFAFA'
            }}
          >
            {filteredProducts.length === 0 ? (
              <Box sx={{ p: 2, textAlign: 'center' }}>
                <Typography sx={{ fontSize: 12.5, color: C.muted }}>Không tìm thấy sản phẩm nào</Typography>
              </Box>
            ) : (
              filteredProducts.map((p) => {
                const pId = getId(p);
                // API /products trả ảnh chính ở primaryImageUrl (giống trang Sản phẩm); imageUrl / images để dự phòng
                const pImg = p.primaryImageUrl || p.imageUrl || p.images?.[0]?.imageUrl;
                return (
                  <Box
                    key={pId}
                    onClick={() => setSelectedProduct(p)}
                    sx={{
                      p: 1,
                      display: 'flex',
                      alignItems: 'center',
                      gap: 1.2,
                      cursor: 'pointer',
                      borderBottom: `1px solid ${C.border}`,
                      '&:last-child': { borderBottom: 'none' },
                      '&:hover': { bgcolor: '#F0F9FF' },
                      transition: 'background-color 0.15s'
                    }}
                  >
                    {pImg ? (
                      <Avatar src={pImg} variant="rounded" sx={{ width: 32, height: 32 }} />
                    ) : (
                      <Avatar
                        variant="rounded"
                        sx={{ width: 32, height: 32, bgcolor: '#E0F2FE', color: '#0284C7', fontSize: 12.5, fontWeight: 700 }}
                      >
                        {(p.productName || 'P').charAt(0).toUpperCase()}
                      </Avatar>
                    )}
                    <Box sx={{ flex: 1, minWidth: 0 }}>
                      <Typography sx={{ fontSize: 12.5, fontWeight: 600, color: C.text }} noWrap>
                        {p.productName}
                      </Typography>
                      {/* Giá + mã SKU (vd AO-0002) để đối chiếu khi khách gửi mã */}
                      <Typography sx={{ fontSize: 12, color: '#087F8C', fontWeight: 600 }} noWrap>
                        {p.priceRange || (p.minPrice != null ? money(p.minPrice) : 'Liên hệ')}
                        {p.sku && (
                          <Box component="span" sx={{ color: C.muted, fontWeight: 500, ml: 0.75 }}>
                            · {p.sku}
                          </Box>
                        )}
                      </Typography>
                    </Box>
                    <Chip
                      size="small"
                      label="Chọn"
                      sx={{ fontSize: 11.5, height: 22, bgcolor: '#E0F2FE', color: '#0284C7', fontWeight: 700, cursor: 'pointer' }}
                    />
                  </Box>
                );
              })
            )}
          </Box>
          )}
          {showAllProducts && !searchProd.trim() && (
            <Button size="small" onClick={() => setShowAllProducts(false)} sx={{ alignSelf: 'flex-start', px: 0.5, fontSize: 12, textTransform: 'none', color: C.muted }}>
              Thu gọn ▴
            </Button>
          )}
        </Stack>
      ) : (
        /* Đã chọn sản phẩm -> Hiển thị thông tin & Các biến thể trực quan */
        <Box sx={{ mb: 1.5 }}>
          <Box
            sx={{
              p: 1.2,
              bgcolor: '#F0F9FF',
              borderRadius: '8px',
              border: '1px solid #BAE6FD',
              display: 'flex',
              alignItems: 'center',
              justifyContent: 'space-between',
              gap: 0.75,
              mb: 1
            }}
          >
            {/* flex: 1 để phần chữ chiếm chỗ trống, 2 nút "Gửi mẫu" + "Thêm mới" đứng sát nhau bên phải
                (trước đây space-between chia chỗ trống cả vào giữa 2 nút nên chúng cách xa nhau) */}
            <Box sx={{ minWidth: 0, flex: 1 }}>
              <Typography sx={{ fontSize: 11.5, color: '#0369A1', fontWeight: 700, textTransform: 'uppercase' }}>
                Sản phẩm đang chọn
              </Typography>
              <Typography sx={{ fontSize: 12.5, fontWeight: 700, color: C.text }} noWrap>
                {selectedProduct.productName}
              </Typography>
            </Box>
            {/* Gửi ảnh + giá + màu/size còn hàng của sản phẩm này cho khách */}
            <Button
              size="small"
              variant="contained"
              disableElevation
              disabled={!selectedPsid || Boolean(sendingSampleId)}
              startIcon={
                sendingSampleId === getId(selectedProduct) ? <CircularProgress size={12} color="inherit" /> : <PictureOutlined />
              }
              onClick={() => sendProductSample(selectedProduct)}
              sx={{
                fontSize: 12,
                textTransform: 'none',
                bgcolor: '#0284C7',
                py: 0.25,
                px: 1,
                borderRadius: '6px',
                whiteSpace: 'nowrap',
                flexShrink: 0,
                '&:hover': { bgcolor: '#0369A1' }
              }}
            >
              Gửi mẫu
            </Button>
            <Button
              size="small"
              variant="outlined"
              onClick={() => {
                setSelectedProduct(null);
                setSelectedVariant(null);
              }}
              sx={{
                fontSize: 12,
                textTransform: 'none',
                borderColor: '#0284C7',
                color: '#0284C7',
                py: 0.25,
                px: 1,
                borderRadius: '6px',
                whiteSpace: 'nowrap',
                '&:hover': { bgcolor: '#E0F2FE', borderColor: '#0284C7' }
              }}
            >
              Thêm mới
            </Button>
          </Box>

          <Typography sx={{ fontSize: 12, fontWeight: 700, color: C.muted, mb: 0.75 }}>Chọn biến thể (Size / Màu sắc):</Typography>

          {loadingVariants ? (
            <Box sx={{ textAlign: 'center', py: 1.5 }}>
              <CircularProgress size={16} />
            </Box>
          ) : variants.length === 0 ? (
            <Typography sx={{ fontSize: 12, color: C.danger, mb: 1 }}>Sản phẩm này chưa có biến thể trong kho</Typography>
          ) : (
            <Box sx={{ display: 'flex', flexDirection: 'column', gap: 1.25 }}>
              {/* Lưới biến thể: số "Còn bán" = tồn − hàng đang giữ cho đơn khác chờ xác nhận */}
              {/* Một hàng trượt ngang (2 ô mỗi lần nhìn), nhiều hơn thì bấm ‹ › hoặc vuốt ngang */}
              <Box sx={{ position: 'relative' }}>
              {variants.length > 2 && (
                <>
                  <IconButton
                    size="small"
                    aria-label="Xem biến thể trước"
                    onClick={() => variantRowRef.current?.scrollBy({ left: -variantRowRef.current.clientWidth, behavior: 'smooth' })}
                    sx={variantArrowSx('left')}
                  >
                    <LeftOutlined style={{ fontSize: 11 }} />
                  </IconButton>
                  <IconButton
                    size="small"
                    aria-label="Xem biến thể tiếp"
                    onClick={() => variantRowRef.current?.scrollBy({ left: variantRowRef.current.clientWidth, behavior: 'smooth' })}
                    sx={variantArrowSx('right')}
                  >
                    <RightOutlined style={{ fontSize: 11 }} />
                  </IconButton>
                </>
              )}
              <Box
                ref={variantRowRef}
                sx={{
                  display: 'flex',
                  gap: 0.75,
                  overflowX: 'auto',
                  scrollSnapType: 'x mandatory',
                  scrollbarWidth: 'none',
                  '&::-webkit-scrollbar': { display: 'none' },
                  // Mỗi ô rộng nửa khung (thấy 2 ô), không co lại
                  '& > [data-vid]': { flex: '0 0 calc(50% - 3px)', minWidth: 0, scrollSnapAlign: 'start' }
                }}
              >
                {variants.map((v) => {
                  const vId = v.detailId ?? v.variantId ?? v.id;
                  const stock = getStock(v);
                  const isSelected =
                    selectedVariant && (selectedVariant.detailId ?? selectedVariant.variantId ?? selectedVariant.id) === vId;
                  const outOfStock = stock <= 0;
                  const inCart = cart.find((item) => item.variantId === vId)?.quantity ?? 0;

                  return (
                    <Box
                      key={vId}
                      data-vid={vId}
                      role="button"
                      aria-pressed={Boolean(isSelected)}
                      onClick={() => {
                        // Bấm chọn màu/size là thêm luôn 1 chiếc vào hóa đơn (bấm tiếp = thêm 1 chiếc nữa)
                        if (outOfStock) return;
                        setSelectedVariant(v);
                        addToCart(undefined, v);
                      }}
                      sx={{
                        position: 'relative',
                        p: '8px 10px',
                        borderRadius: '10px',
                        border: isSelected ? '1.5px solid #0E7490' : `1px ${outOfStock ? 'dashed' : 'solid'} ${C.border}`,
                        bgcolor: isSelected ? '#F0FCFE' : outOfStock ? '#F8FAFC' : '#fff',
                        boxShadow: isSelected ? '0 0 0 3px rgba(142, 236, 245, 0.35)' : 'none',
                        cursor: outOfStock ? 'not-allowed' : 'pointer',
                        transition: 'all 0.15s ease',
                        '&:hover': !outOfStock && !isSelected ? { borderColor: '#8EECF5', bgcolor: '#FAFEFF' } : {}
                      }}
                    >
                      <Box sx={{ display: 'flex', alignItems: 'center', justifyContent: 'space-between', gap: 0.5 }}>
                        <Typography
                          sx={{ fontSize: 12.5, fontWeight: 700, color: outOfStock ? '#94A3B8' : isSelected ? '#0E7490' : '#0F172A' }}
                          noWrap
                        >
                          {v.size} / {v.color}
                        </Typography>
                        {isSelected && <CheckOutlined style={{ fontSize: 12, color: '#0E7490' }} />}
                      </Box>
                      {/* Mã TH (mã vạch) của màu/size này, để đối chiếu khi khách gửi mã */}
                      {v.code && (
                        <Typography sx={{ fontSize: 11, color: '#64748B', fontFamily: 'monospace', letterSpacing: 0.2 }} noWrap>
                          {v.code}
                        </Typography>
                      )}
                      <Box sx={{ display: 'flex', alignItems: 'baseline', gap: 0.5, mt: 0.25, flexWrap: 'wrap' }}>
                        <Typography
                          sx={{
                            fontSize: 12.5,
                            fontWeight: 700,
                            color: outOfStock ? '#94A3B8' : Number(v.originalPrice) > getPrice(v) ? '#B91C1C' : '#0F172A',
                            textDecoration: outOfStock ? 'line-through' : 'none'
                          }}
                        >
                          {money(getPrice(v))}
                        </Typography>
                        {!outOfStock && Number(v.originalPrice) > getPrice(v) && (
                          <Typography sx={{ fontSize: 11.5, color: '#94A3B8', textDecoration: 'line-through' }}>
                            {money(v.originalPrice)}
                          </Typography>
                        )}
                      </Box>
                      <Box sx={{ display: 'flex', alignItems: 'center', gap: 0.5, mt: 0.5, flexWrap: 'wrap' }}>
                        <Box
                          component="span"
                          sx={{
                            px: 0.75,
                            py: '1px',
                            borderRadius: '6px',
                            fontSize: 11.5,
                            fontWeight: 700,
                            bgcolor: outOfStock ? '#FEE2E2' : stock <= 3 ? '#FFF7AE' : '#E7F6F1',
                            color: outOfStock ? '#B91C1C' : stock <= 3 ? '#713F12' : '#168B70'
                          }}
                        >
                          {outOfStock ? 'Hết hàng' : `Còn bán ${stock}`}
                        </Box>
                        {inCart > 0 && (
                          <Box component="span" sx={{ fontSize: 11.5, fontWeight: 600, color: '#0E7490' }}>
                            · Trong đơn {inCart}
                          </Box>
                        )}
                      </Box>
                    </Box>
                  );
                })}
              </Box>
              </Box>
            </Box>
          )}
        </Box>
      )}
    </>
  );
}
