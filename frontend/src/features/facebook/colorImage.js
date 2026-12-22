import { getImageColors, imagesForColor } from 'features/product/productDescription';

/**
 * Ảnh sản phẩm đúng với màu biến thể (giống trang sản phẩm trên web): chủ shop gắn màu cho ảnh ở trang Sửa sản phẩm,
 * thông tin đó nằm trong mô tả sản phẩm. Màu chưa có ảnh riêng / chưa chọn màu -> ảnh chính.
 */
export function colorImageOf(product, color) {
  if (!product) return '';
  const primary = product.primaryImageUrl || product.imageUrl || product.images?.[0]?.imageUrl || '';
  if (!color) return primary;
  const imageColors = getImageColors(product.description);
  return imagesForColor([primary, ...Object.keys(imageColors)].filter(Boolean), imageColors, color)[0] || primary;
}
