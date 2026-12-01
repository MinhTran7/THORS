import { useEffect, useRef, useState } from 'react';
import { useNavigate, useParams } from 'react-router-dom';

import {
  Alert,
  Box,
  Button,
  Card,
  CircularProgress,
  Grid,
  IconButton,
  Stack,
  Table,
  TableBody,
  TableCell,
  TableContainer,
  TableHead,
  TableRow,
  Switch,
  Tooltip,
  Typography
} from '@mui/material';

import {
  EditOutlined,
  LeftOutlined,
  PictureOutlined,
  RightOutlined
} from '@ant-design/icons';

import { getProductById, setVariantOnline } from '../../services/productService';
import { PAGE_TYPE, pageTitleSx } from 'themes/pageType';
import { useAuth } from 'features/auth/AuthProvider';
import SizeChartEditor from 'features/fitting/SizeChartEditor';
import { C, cardSx, primaryButtonSx } from '../shippingaddress/theme';
import { descriptionToText } from './productDescription';

// Switch thu nhỏ theo Design System
const switchSx = {
  width: 34,
  height: 18,
  p: 0,
  '& .MuiSwitch-switchBase': {
    p: '2px',
    '&.Mui-checked': {
      transform: 'translateX(16px)',
      color: '#67E8F9',
      '& + .MuiSwitch-track': { bgcolor: '#BAF2F8', opacity: 1, border: 0 }
    }
  },
  '& .MuiSwitch-thumb': { boxShadow: '0 1px 2px rgba(0,0,0,0.15)', width: 14, height: 14 },
  '& .MuiSwitch-track': { borderRadius: 9, bgcolor: '#CBD5E1', opacity: 1 }
};

const badgeSx = (bg, color, border) => ({
  display: 'inline-flex',
  alignItems: 'center',
  gap: 0.6,
  bgcolor: bg,
  color: color,
  border: `1px solid ${border}`,
  borderRadius: 99,
  px: 1.4,
  py: 0.35,
  fontSize: 12,
  fontWeight: 700,
  flexShrink: 0
});

function formatPrice(value) {
  if (value == null) return '—';
  const number = Number(value);
  if (!Number.isFinite(number)) return '—';
  return `${number.toLocaleString('vi-VN')} ₫`;
}

function InfoCard({ label, value, highlight = false }) {
  return (
    <Box
      sx={{
        flex: 1,
        minWidth: 0,
        bgcolor: highlight ? '#F0FDFA' : '#F8FAFC',
        border: `1.5px solid ${highlight ? '#99F6E4' : C.border}`,
        borderRadius: 3,
        p: 2.5
      }}
    >
      <Typography
        sx={{
          fontSize: 13,
          fontWeight: 700,
          color: highlight ? '#0F766E' : C.muted
        }}
      >
        {label}
      </Typography>

      <Typography
        sx={{
          fontSize: { xs: 20, md: 24 },
          fontWeight: 800,
          color: '#0F172A',
          mt: 0.75,
          overflowWrap: 'anywhere'
        }}
      >
        {value}
      </Typography>
    </Box>
  );
}

// Nút ‹ › hai bên hàng ảnh nhỏ
const thumbArrowSx = {
  flexShrink: 0,
  width: 30,
  height: 30,
  border: `1px solid ${C.border}`,
  bgcolor: C.surface,
  color: C.text,
  '&:hover': { bgcolor: C.borderLight },
  '&.Mui-disabled': { opacity: 0.4 }
};

export default function ProductDetailPage() {
  const { productId } = useParams();
  const navigate = useNavigate();
  // Sửa bảng size: chỉ Owner (Family Member chỉ xem) - khớp quyền PUT /api/products/** ở backend
  const canEditSizeChart = useAuth()?.account?.role === 'OWNER';

  const [data, setData] = useState(null);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState('');
  const [selectedImage, setSelectedImage] = useState(0);
  // Hàng ảnh nhỏ: ảnh đang chọn (bấm ảnh hoặc nút ‹ ›) tự cuộn vào giữa
  const thumbRowRef = useRef(null);
  useEffect(() => {
    thumbRowRef.current
      ?.querySelector(`[data-thumb="${selectedImage}"]`)
      ?.scrollIntoView({ behavior: 'smooth', block: 'nearest', inline: 'center' });
  }, [selectedImage]);

  // Bật/tắt bán online từng biến thể
  const [togglingVariantId, setTogglingVariantId] = useState(null);
  const [variantError, setVariantError] = useState('');

  async function toggleVariantOnline(variant) {
    if (togglingVariantId) return;
    const enable = !Number(variant.onlineSalesEnabled);
    try {
      setVariantError('');
      setTogglingVariantId(variant.detailId);
      const result = await setVariantOnline(productId, variant.detailId, enable);
      setData((previous) =>
        previous
          ? {
              ...previous,
              product: { ...previous.product, onlineVariantCount: result?.onlineVariantCount ?? previous.product.onlineVariantCount },
              variants: previous.variants.map((v) =>
                v.detailId === variant.detailId ? { ...v, onlineSalesEnabled: enable ? 1 : 0 } : v
              )
            }
          : previous
      );
    } catch (err) {
      setVariantError(err?.message || 'Không thể đổi trạng thái bán online của biến thể.');
    } finally {
      setTogglingVariantId(null);
    }
  }

  // Bật/tắt bán online TẤT CẢ biến thể một lần (gửi đồng thời các yêu cầu cho những biến thể cần đổi)
  const [bulkOnline, setBulkOnline] = useState(false);

  async function toggleAllOnline(enable) {
    if (bulkOnline || togglingVariantId || !data) return;
    const productActive = data.product.status === 'ACTIVE';
    const targets = data.variants.filter((v) => {
      const on = Boolean(Number(v.onlineSalesEnabled));
      const canEnable = productActive && v.status === 'ACTIVE' && v.price != null;
      return enable ? !on && canEnable : on;
    });
    if (targets.length === 0) return;
    setBulkOnline(true);
    setVariantError('');
    // Gửi tất cả yêu cầu cùng lúc rồi cập nhật bảng một lần
    const results = await Promise.allSettled(targets.map((v) => setVariantOnline(productId, v.detailId, enable)));
    const doneIds = new Set(targets.filter((_, i) => results[i].status === 'fulfilled').map((v) => v.detailId));
    const failed = targets.length - doneIds.size;
    setData((previous) => {
      if (!previous) return previous;
      const nextVariants = previous.variants.map((v) => (doneIds.has(v.detailId) ? { ...v, onlineSalesEnabled: enable ? 1 : 0 } : v));
      const onlineCount = nextVariants.filter((v) => Boolean(Number(v.onlineSalesEnabled))).length;
      return { ...previous, product: { ...previous.product, onlineVariantCount: onlineCount }, variants: nextVariants };
    });
    if (failed) setVariantError(`Có ${failed} biến thể không đổi được trạng thái bán online. Vui lòng thử lại.`);
    setBulkOnline(false);
  }

  // ==========================================
  // LOAD PRODUCT DETAIL
  // ==========================================

  useEffect(() => {
    let active = true;

    async function loadProduct() {
      try {
        setLoading(true);
        setError('');
        setData(null);
        setSelectedImage(0);

        const result = await getProductById(productId);

        if (
          !result?.product ||
          !Array.isArray(result.variants) ||
          !Array.isArray(result.images)
        ) {
          throw new Error('Dữ liệu chi tiết sản phẩm không hợp lệ.');
        }

        if (active) {
          setData(result);
        }
      } catch (err) {
        if (active) {
          setError(
            err?.message || 'Không thể tải thông tin chi tiết sản phẩm.'
          );
        }
      } finally {
        if (active) {
          setLoading(false);
        }
      }
    }

    loadProduct();

    return () => {
      active = false;
    };
  }, [productId]);

  // ==========================================
  // LOADING
  // ==========================================

  if (loading) {
    return (
      <Box
        sx={{
          minHeight: 400,
          display: 'flex',
          justifyContent: 'center',
          alignItems: 'center'
        }}
      >
        <CircularProgress sx={{ color: C.cyan }} />
      </Box>
    );
  }

  // ==========================================
  // ERROR
  // ==========================================

  if (error || !data) {
    return (
      <Box sx={{ maxWidth: 1440, mx: 'auto', p: 3, color: C.text }}>
        <Alert severity="error" sx={{ mb: 2.5, borderRadius: 2.5, fontSize: 13.5, fontWeight: 600 }}>
          {error || 'Không tìm thấy thông tin sản phẩm.'}
        </Alert>
      </Box>
    );
  }

  // ==========================================
  // PRODUCT DATA
  // ==========================================

  const { product, variants, images } = data;

  const activeProduct = product.status === 'ACTIVE';
  const totalStock = Number(product.totalStock ?? 0);
  const onlineVariantCount = Number(product.onlineVariantCount ?? 0);
  const variantCount = Number(product.variantCount ?? variants.length);
  const onlineEnabled = activeProduct && onlineVariantCount > 0;
  // Công tắc "Bật tất cả": các biến thể bật được (đang hoạt động, có giá) đều đã bật thì coi là đang bật
  const enableableVariants = variants.filter((v) => activeProduct && v.status === 'ACTIVE' && v.price != null);
  const allOnline = enableableVariants.length > 0 && enableableVariants.every((v) => Boolean(Number(v.onlineSalesEnabled)));
  const anyOnline = variants.some((v) => Boolean(Number(v.onlineSalesEnabled)));
  const bulkDisabled = bulkOnline || Boolean(togglingVariantId) || (!anyOnline && enableableVariants.length === 0);
  const bulkSwitch = (
    <Tooltip title={allOnline ? 'Tắt bán online tất cả biến thể' : 'Bật bán online tất cả biến thể'}>
      <span>
        {bulkOnline ? (
          <CircularProgress size={16} sx={{ color: C.cyan }} />
        ) : (
          <Switch
            checked={allOnline}
            size="small"
            disabled={bulkDisabled}
            onChange={() => toggleAllOnline(!allOnline)}
            sx={switchSx}
            slotProps={{ input: { 'aria-label': 'Bật/tắt bán online tất cả biến thể' } }}
          />
        )}
      </span>
    </Tooltip>
  );

  const priceRange =
    product.minPrice == null
      ? '—'
      : product.maxPrice == null ||
          Number(product.minPrice) === Number(product.maxPrice)
        ? formatPrice(product.minPrice)
        : `${formatPrice(product.minPrice)} – ${formatPrice(product.maxPrice)}`;

  // ==========================================
  // RENDER
  // ==========================================

  return (
    <Box
      sx={{
        maxWidth: 1440,
        mx: 'auto',
        pb: 6,
        color: C.text
      }}
    >
      {/* PAGE HEADER */}
      <Box sx={{ mb: 3.5 }}>
        <Box sx={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', flexWrap: 'wrap', gap: 2 }}>
          <Box>
            <Typography
              variant="h3"
              sx={{
                ...pageTitleSx,
                color: '#0F172A'
              }}
            >
              Chi tiết sản phẩm
            </Typography>

            {/* Bỏ dòng mô tả nhỏ dưới tiêu đề trang cho gọn */}
          </Box>

          <Button
            startIcon={<EditOutlined />}
            onClick={() => navigate(`/products/${productId}/edit`)}
            sx={primaryButtonSx}
          >
            Chỉnh sửa sản phẩm
          </Button>
        </Box>
      </Box>

      {/* PRODUCT OVERVIEW */}
      <Grid container spacing={2.5}>
        {/* IMAGE GALLERY */}
        <Grid size={{ xs: 12, md: 4 }}>
          <Box
            sx={{
              width: '100%',
              aspectRatio: '1 / 1',
              borderRadius: 3.5,
              overflow: 'hidden',
              bgcolor: '#F8FAFC',
              border: `1px solid ${C.border}`,
              display: 'flex',
              alignItems: 'center',
              justifyContent: 'center'
            }}
          >
            {images.length > 0 ? (
              <Box
                component="img"
                src={images[selectedImage]?.imageUrl}
                alt={product.productName}
                sx={{
                  width: '100%',
                  height: '100%',
                  objectFit: 'cover'
                }}
              />
            ) : (
              <Stack
                alignItems="center"
                spacing={1}
                sx={{ color: C.muted }}
              >
                <PictureOutlined style={{ fontSize: 36 }} />
                <Typography sx={{ fontSize: 13.5, fontWeight: 700 }}>
                  Chưa có ảnh sản phẩm
                </Typography>
              </Stack>
            )}
          </Box>

          {/* IMAGE THUMBNAILS: một hàng (4 ảnh mỗi lượt), nút ‹ › chuyển ảnh trước / sau, ảnh đang chọn tự cuộn vào giữa */}
          {images.length > 1 && (
            <Box sx={{ display: 'flex', alignItems: 'center', gap: 0.75, mt: 1 }}>
              <IconButton
                size="small"
                aria-label="Ảnh trước"
                disabled={selectedImage === 0}
                onClick={() => setSelectedImage((i) => Math.max(i - 1, 0))}
                sx={thumbArrowSx}
              >
                <LeftOutlined style={{ fontSize: 12 }} />
              </IconButton>
              <Box
                ref={thumbRowRef}
                sx={{
                  flex: 1,
                  minWidth: 0,
                  display: 'flex',
                  gap: 1.25,
                  overflowX: 'auto',
                  scrollBehavior: 'smooth',
                  scrollbarWidth: 'none',
                  '&::-webkit-scrollbar': { display: 'none' }
                }}
              >
                {images.map((image, index) => (
                  <Box
                    key={image.imageId}
                    component="img"
                    data-thumb={index}
                    src={image.imageUrl}
                    alt={`Ảnh sản phẩm ${index + 1}`}
                    onClick={() => setSelectedImage(index)}
                    sx={{
                      // 4 ảnh vừa một hàng (3 khoảng cách 10px). Đặt width + minWidth: 0 để ảnh không tự giãn
                      // theo kích thước gốc của file (img trong flex mặc định min-width: auto)
                      flex: '0 0 auto',
                      width: 'calc((100% - 30px) / 4)',
                      minWidth: 0,
                      height: 'auto',
                      display: 'block',
                      aspectRatio: '1 / 1',
                      objectFit: 'cover',
                      borderRadius: 2.5,
                      cursor: 'pointer',
                      border: '2px solid',
                      borderColor: selectedImage === index ? C.cyan : 'transparent',
                      transition: 'all 0.2s',
                      '&:hover': { opacity: 0.85 }
                    }}
                  />
                ))}
              </Box>
              <IconButton
                size="small"
                aria-label="Ảnh sau"
                disabled={selectedImage >= images.length - 1}
                onClick={() => setSelectedImage((i) => Math.min(i + 1, images.length - 1))}
                sx={thumbArrowSx}
              >
                <RightOutlined style={{ fontSize: 12 }} />
              </IconButton>
            </Box>
          )}

          <Typography
            sx={{
              fontSize: 12.5,
              color: C.muted,
              mt: 1.5
            }}
          >
            Tổng cộng: <strong>{images.length}</strong> hình ảnh · Ảnh chính được hiển thị đầu tiên
          </Typography>
        </Grid>

        {/* PRODUCT INFORMATION */}
        <Grid size={{ xs: 12, md: 8 }}>
          <Card sx={{ ...cardSx, height: '100%' }}>
            <Box sx={{ p: { xs: 2.5, sm: 3.5 } }}>
              <Box sx={{ mb: 1.5, ...badgeSx('#F0FDFA', '#0F766E', '#99F6E4') }}>
                {product.categoryName || 'Chưa phân loại'}
              </Box>

              <Typography
                sx={{
                  fontSize: { xs: 20, md: 25 },
                  fontWeight: 800,
                  color: '#0F172A'
                }}
              >
                {product.productName}
              </Typography>

              <Typography
                sx={{
                  fontSize: 12.5,
                  color: C.muted,
                  mt: 0.5
                }}
              >
                Mã sản phẩm: #{product.productId}
              </Typography>

              <Typography
                sx={{
                  fontSize: 14,
                  color: '#334155',
                  mt: 2,
                  mb: 3,
                  whiteSpace: 'pre-wrap',
                  lineHeight: 1.7
                }}
              >
                {descriptionToText(product.description) || 'Chưa có thông tin mô tả cho sản phẩm này.'}
              </Typography>

              {/* PRICE INFORMATION */}
              <Stack
                direction={{ xs: 'column', sm: 'row' }}
                spacing={2}
              >
                <InfoCard
                  label="Khoảng giá bán"
                  value={priceRange}
                  highlight
                />

                <InfoCard
                  label="Tổng số lượng tồn kho"
                  value={`${totalStock} sản phẩm`}
                />
              </Stack>

              {/* TRẠNG THÁI & HIỂN THỊ (trước ở cột phải, chuyển lên đây cho đỡ trống; thay dòng tóm tắt trùng với bảng biến thể) */}
              <Box sx={{ mt: 3, pt: 2.5, borderTop: `1px solid ${C.borderLight}` }}>
                  <Box sx={{ display: 'grid', gridTemplateColumns: { xs: '1fr', sm: '1fr 1fr' }, gap: 3 }}>
                  <Box>
                    <Box
                      sx={{
                        display: 'flex',
                        justifyContent: 'space-between',
                        alignItems: 'center'
                      }}
                    >
                      <Typography
                        sx={{
                          fontSize: 13.5,
                          fontWeight: 600,
                          color: C.text
                        }}
                      >
                        Trạng thái sản phẩm
                      </Typography>

                      <Box
                        sx={
                          activeProduct
                            ? badgeSx('#F0FDF4', '#166534', '#BBF7D0')
                            : badgeSx('#F1F5F9', '#475569', '#E2E8F0')
                        }
                      >
                        {activeProduct ? 'Đang bán' : 'Đã ẩn'}
                      </Box>
                    </Box>

                    <Typography
                      sx={{
                        fontSize: 12.5,
                        color: C.muted,
                        mt: 1,
                        lineHeight: 1.5
                      }}
                    >
                      Sản phẩm hoạt động sẽ xuất hiện trong danh sách bán hàng tại quầy và online.
                    </Typography>
                  </Box>

                  <Box>
                    <Box
                      sx={{
                        display: 'flex',
                        justifyContent: 'space-between',
                        alignItems: 'center'
                      }}
                    >
                      <Typography
                        sx={{
                          fontSize: 13.5,
                          fontWeight: 600,
                          color: C.text
                        }}
                      >
                        Mở bán online
                      </Typography>

                      <Box sx={{ display: 'flex', alignItems: 'center', gap: 1.25 }}>
                        <Box
                          sx={
                            onlineEnabled
                              ? badgeSx('#F0FDF4', '#166534', '#BBF7D0')
                              : badgeSx('#F1F5F9', '#475569', '#E2E8F0')
                          }
                        >
                          {onlineEnabled ? 'Đang bật' : 'Đang tắt'}
                        </Box>
                        {/* Bật/tắt bán online tất cả biến thể cùng lúc */}
                        {variants.length > 0 && bulkSwitch}
                      </Box>
                    </Box>

                    <Typography
                      sx={{
                        fontSize: 12.5,
                        color: C.muted,
                        mt: 1,
                        lineHeight: 1.5
                      }}
                    >
                      {onlineVariantCount} trên tổng số {variantCount} biến thể được bật bán trên website. Gạt công tắc để bật/tắt tất cả cùng lúc.
                    </Typography>
                  </Box>
                  </Box>
              </Box>
            </Box>
          </Card>
        </Grid>
      </Grid>

      {/* VARIANT MATRIX AND STATUS */}
      <Grid
        container
        spacing={2.5}
        sx={{ mt: 1 }}
      >
        {/* VARIANT TABLE: trải hết chiều ngang (khung Trạng thái & Hiển thị đã chuyển lên thẻ thông tin) */}
        <Grid size={{ xs: 12 }}>
          <Box
            sx={{
              display: 'flex',
              justifyContent: 'space-between',
              alignItems: 'center',
              mb: 2
            }}
          >
            <Typography
              sx={{
                fontSize: 16,
                fontWeight: 800,
                color: '#0F172A'
              }}
            >
              Ma trận biến thể &amp; tồn kho
            </Typography>
          </Box>

          <Box
            sx={{
              bgcolor: C.surface,
              borderRadius: 3.5,
              border: `1px solid ${C.border}`,
              boxShadow: '0 1px 3px rgba(0,0,0,0.02)',
              overflow: 'hidden'
            }}
          >
            {variantError && (
              <Alert
                severity="error"
                onClose={() => setVariantError('')}
                sx={{ mx: 3, mt: 2, borderRadius: 2.5, fontSize: 13, fontWeight: 600 }}
              >
                {variantError}
              </Alert>
            )}

            <TableContainer>
              <Table
                sx={{
                  minWidth: 600,
                  '& th': {
                    bgcolor: C.surface,
                    color: C.muted,
                    fontSize: PAGE_TYPE.th,
                    fontWeight: 700,
                    textTransform: 'uppercase',
                    letterSpacing: 0.5,
                    py: 1.75,
                    whiteSpace: 'nowrap',
                    borderBottom: `1px solid ${C.borderLight}`
                  },
                  '& td': {
                    borderColor: C.borderLight,
                    py: 2,
                    fontSize: PAGE_TYPE.td,
                    color: C.text
                  },
                  // Căn giữa mọi cột và đệm hai bên gọn lại để bảng vừa khung, không phải cuộn ngang
                  // (!important để thắng align / pl riêng đặt trên từng ô)
                  '& th, & td': { textAlign: 'center !important', px: '12px !important' },
                  '& td > .MuiBox-root, & td > .MuiStack-root': { justifyContent: 'center' }
                }}
              >
                <TableHead>
                  <TableRow>
                    <TableCell align="center" sx={{ width: 64, pl: 2 }}>
                      STT
                    </TableCell>
                    <TableCell sx={{ pl: 3 }}>SIZE</TableCell>
                    <TableCell>MÀU</TableCell>
                    <TableCell>MÃ BIẾN THỂ</TableCell>
                    {/* Giá nhập của lần nhập hàng gần nhất: chỉ Chủ cửa hàng thấy (backend cũng chỉ trả cho OWNER) */}
                    {canEditSizeChart && <TableCell>GIÁ NHẬP</TableCell>}
                    <TableCell>GIÁ BÁN</TableCell>
                    <TableCell>TỒN KHO</TableCell>
                    <TableCell>CÓ THỂ BÁN</TableCell>
                    <TableCell>VỊ TRÍ KỆ</TableCell>
                    <TableCell align="center">TRẠNG THÁI</TableCell>
                    <TableCell align="center" sx={{ pr: 3 }}>
                      {/* Bật / tắt tất cả nằm ở khung "Trạng thái & Hiển thị" bên phải, không lặp lại ở đây */}
                      BÁN ONLINE
                    </TableCell>
                  </TableRow>
                </TableHead>

                <TableBody>
                  {variants.map((variant, index) => {
                    const stock = Number(variant.stockQuantity ?? 0);
                    const sellable = Number(variant.sellableQuantity ?? stock);
                    // Ngưỡng tối thiểu đặt ở màn hình Tồn kho (null = chưa đặt => không báo "sắp hết")
                    const minStock = variant.minStockQuantity == null ? null : Number(variant.minStockQuantity);
                    const activeVariant = variant.status === 'ACTIVE';
                    const online = Boolean(Number(variant.onlineSalesEnabled));
                    const canEnableOnline = activeVariant && product.status === 'ACTIVE' && variant.price != null;
                    // Vị trí kệ (module Kho): "A1:30,A2:4" -> [{ label: 'A1', quantity: 30 }, ...]
                    const shelves = String(variant.locations || '')
                      .split(',')
                      .filter(Boolean)
                      .map((item) => {
                        const cut = item.lastIndexOf(':');
                        return { label: item.slice(0, cut), quantity: Number(item.slice(cut + 1)) || 0 };
                      });

                    let availability = 'Còn hàng';
                    let badgeProps = { bg: '#E7F6F1', color: '#168B70' };

                    if (!activeVariant) {
                      availability = 'Đã ẩn';
                      badgeProps = { bg: '#F0F2F4', color: '#75869F' };
                    } else if (stock <= 0) {
                      availability = 'Hết hàng';
                      badgeProps = { bg: '#FEE2E2', color: '#DC2626' };
                    } else if (minStock != null && sellable <= minStock) {
                      availability = 'Sắp hết';
                      badgeProps = { bg: '#FEF3C7', color: '#B45309' };
                    }

                    return (
                      <TableRow
                        key={variant.detailId}
                        hover
                        sx={{ '&:hover': { bgcolor: '#FAFCFE' } }}
                      >
                        <TableCell align="center" sx={{ pl: 2, color: `${C.muted} !important` }}>
                          {index + 1}
                        </TableCell>
                        <TableCell sx={{ pl: 3, fontWeight: 700, color: '#0F172A' }}>
                          {variant.size || '—'}
                        </TableCell>

                        <TableCell sx={{ color: '#334155', whiteSpace: 'nowrap' }}>
                          {variant.color || '—'}
                        </TableCell>

                        <TableCell
                          sx={{
                            color: C.muted
                          }}
                        >
                          {variant.code ? (
                            <Box component="span" sx={{ fontFamily: 'monospace', color: C.text, fontWeight: 600 }}>
                              {variant.code}
                            </Box>
                          ) : (
                            'Chưa có mã'
                          )}
                        </TableCell>

                        {canEditSizeChart && (
                          <TableCell sx={{ color: '#475569', whiteSpace: 'nowrap' }}>
                            {variant.latestCost != null ? (
                              formatPrice(variant.latestCost)
                            ) : (
                              // Chưa có phiếu nhập kèm đơn giá: lợi nhuận trên Bảng điều khiển sẽ thiếu giá vốn của biến thể này
                              <Tooltip title="Chưa có phiếu nhập kèm đơn giá. Nhập hàng có đơn giá ở Kho › Nhập hàng để tính được giá vốn.">
                                <Box component="span" sx={{ color: '#94A3B8' }}>
                                  —
                                </Box>
                              </Tooltip>
                            )}
                          </TableCell>
                        )}

                        <TableCell sx={{ fontWeight: 800, color: '#0F172A', whiteSpace: 'nowrap' }}>
                          {formatPrice(variant.price)}
                        </TableCell>

                        <TableCell sx={{ fontWeight: 800, color: stock <= 0 ? '#DC2626' : '#0F172A' }}>
                          {stock}
                          {/* Ngưỡng tối thiểu không hiện ở đây (đặt / xem ở Kho › Tồn kho); lý do "Sắp hết" xem ở tooltip nhãn Trạng thái */}
                        </TableCell>

                        {/* CÓ THỂ BÁN = tồn − đang giữ cho đơn chưa giao (cùng màu với trang danh sách: cam = có hàng đang giữ, đỏ = 0) */}
                        <TableCell
                          sx={{
                            fontWeight: 800,
                            color: sellable <= 0 ? '#DC2626' : sellable < stock ? '#B45309' : '#0F172A'
                          }}
                        >
                          <Tooltip
                            title={
                              sellable < stock
                                ? `Tồn ${stock}, đang giữ cho đơn chưa giao ${stock - sellable}, còn bán được ${sellable}`
                                : 'Không có hàng đang giữ cho đơn'
                            }
                          >
                            <span>{sellable}</span>
                          </Tooltip>
                        </TableCell>

                        {/* VỊ TRÍ KỆ: chỉ hiện kệ + tầng đang chứa hàng (xếp kệ ở module Kho); số chưa xếp kệ xem ở Kho › Tồn kho */}
                        <TableCell>
                          {shelves.length === 0 ? (
                            <Typography sx={{ fontSize: PAGE_TYPE.td, color: '#94A3B8' }}>—</Typography>
                          ) : (
                            <Box sx={{ display: 'flex', flexWrap: 'wrap', gap: 0.5, alignItems: 'center' }}>
                              {shelves.map((item) => (
                                <Tooltip key={item.label} title={`Kệ ${item.label}: ${item.quantity} cái`}>
                                  <Box
                                    component="span"
                                    sx={{
                                      display: 'inline-flex',
                                      alignItems: 'center',
                                      gap: 0.5,
                                      px: 1,
                                      py: 0.25,
                                      borderRadius: 1.5,
                                      fontSize: 12,
                                      fontWeight: 700,
                                      bgcolor: '#F0FCFE',
                                      color: '#0E7490',
                                      border: '1px solid #BAF2F8',
                                      whiteSpace: 'nowrap'
                                    }}
                                  >
                                    {item.label}
                                    <Box component="span" sx={{ fontWeight: 600, color: C.muted }}>
                                      · {item.quantity}
                                    </Box>
                                  </Box>
                                </Tooltip>
                              ))}
                            </Box>
                          )}
                        </TableCell>

                        <TableCell align="center">
                          {/* "Sắp hết": tooltip nói rõ so với ngưỡng tối thiểu nào (ngưỡng đặt ở Kho › Tồn kho) */}
                          <Tooltip
                            title={
                              availability === 'Sắp hết' && minStock != null
                                ? `Có thể bán ${sellable} ≤ ngưỡng tối thiểu ${minStock}. Đổi ngưỡng ở Kho › Tồn kho.`
                                : ''
                            }
                          >
                            <Box
                              sx={{
                                display: 'inline-flex',
                                alignItems: 'center',
                                height: 26,
                                px: 1.25,
                                borderRadius: '999px',
                                fontSize: 13,
                                fontWeight: 600,
                                whiteSpace: 'nowrap',
                                bgcolor: badgeProps.bg,
                                color: badgeProps.color
                              }}
                            >
                              {availability}
                            </Box>
                          </Tooltip>
                        </TableCell>

                        <TableCell align="center" sx={{ pr: 3 }}>
                          <Tooltip
                            title={
                              online
                                ? 'Đang bán trên website · Nhấn để tắt'
                                : canEnableOnline
                                  ? 'Nhấn để bật bán trên website'
                                  : product.status !== 'ACTIVE'
                                    ? 'Sản phẩm đang ẩn'
                                    : !activeVariant
                                      ? 'Biến thể đang ngưng'
                                      : 'Biến thể chưa có giá bán'
                            }
                          >
                            <span>
                              {togglingVariantId === variant.detailId ? (
                                <CircularProgress size={16} sx={{ color: C.cyan }} />
                              ) : (
                                <Switch
                                  checked={online}
                                  size="small"
                                  disabled={bulkOnline || Boolean(togglingVariantId) || (!online && !canEnableOnline)}
                                  onChange={() => toggleVariantOnline(variant)}
                                  sx={switchSx}
                                />
                              )}
                            </span>
                          </Tooltip>
                        </TableCell>
                      </TableRow>
                    );
                  })}

                  {variants.length === 0 && (
                    <TableRow>
                      <TableCell
                        colSpan={canEditSizeChart ? 11 : 10}
                        align="center"
                        sx={{ py: 5 }}
                      >
                        <Typography
                          sx={{
                            fontSize: 13.5,
                            color: C.muted
                          }}
                        >
                          Chưa có biến thể nào được tạo.
                        </Typography>
                      </TableCell>
                    </TableRow>
                  )}
                </TableBody>
              </Table>
            </TableContainer>

            <Box
              sx={{
                px: 3,
                py: 2,
                borderTop: `1px solid ${C.borderLight}`
              }}
            >
              <Typography
                sx={{
                  fontSize: 12.5,
                  color: C.muted
                }}
              >
                Tổng số: <strong>{variants.length}</strong> biến thể · <strong>{totalStock}</strong> đơn vị trong kho
                {/* Thay cho khung vàng "Đồng bộ tồn kho thời gian thực" */}
                {' · '}Tồn kho cập nhật qua phiếu nhập / xuất kho
              </Typography>
            </Box>
          </Box>

          {/* Bảng size: số đo cơ thể theo từng size -> gợi ý size cho khách trên cửa hàng (module fitting) */}
          <SizeChartEditor productId={productId} sizes={[...new Set(variants.map((v) => v.size))]} canEdit={canEditSizeChart} />
        </Grid>
      </Grid>
    </Box>
  );
}
