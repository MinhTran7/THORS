// Hàm điều hướng sang trang đặt hàng. Dùng ở trang giỏ hàng và trang chi tiết sản phẩm.

import { rememberReturn } from 'features/auth/returnTo';

// Phải trùng với STORAGE_KEY trong CheckoutPage.jsx
export const CHECKOUT_STORAGE_KEY = 'thors:checkout';
// Bản dự phòng của sản phẩm "Mua ngay" (localStorage, hạn 30 phút): sessionStorage có thể mất khi khách
// đăng nhập bằng Google / Facebook. CheckoutPage đọc bản này nếu sessionStorage trống, đọc xong thì xóa.
export const PENDING_BUY_NOW_KEY = 'thors:pending-buy-now';
const PENDING_TTL_MS = 30 * 60 * 1000;

// Mua các dòng đã chọn trong giỏ hàng
export function checkoutFromCart(navigate, itemIds) {
  navigate('/checkout', { state: { itemIds } });
}

// Mua ngay 1 sản phẩm (không qua giỏ hàng)
export function buyNow(navigate, { productId, variantId, productName, imageUrl, size, color, unitPrice, salePrice, quantity = 1 }) {
  navigate('/checkout', {
    state: { buyNow: { productId, variantId, productName, imageUrl, size, color, unitPrice, salePrice, quantity } }
  });
}

// Khách chưa đăng nhập bấm "Mua ngay": nhớ sản phẩm lại để sau khi đăng nhập
// trang /checkout tự đọc và hiển thị đúng sản phẩm này.
// Đăng nhập bằng cách nào (email, đăng ký + OTP, Google, sau khi Google lỗi, sau khi đặt lại mật khẩu)
// xong cũng quay về /checkout.
export function stashBuyNow({ productId, variantId, productName, imageUrl, size, color, unitPrice, salePrice, quantity = 1 }) {
  const state = { buyNow: { productId, variantId, productName, imageUrl, size, color, unitPrice, salePrice, quantity } };
  try {
    sessionStorage.setItem(CHECKOUT_STORAGE_KEY, JSON.stringify(state));
  } catch {}
  try {
    localStorage.setItem(PENDING_BUY_NOW_KEY, JSON.stringify({ ...state, at: Date.now() }));
  } catch {}
  rememberReturn('/checkout');
}

// Lấy bản dự phòng "Mua ngay" (chỉ dùng một lần, quá 30 phút thì bỏ)
export function takePendingBuyNow() {
  try {
    const raw = localStorage.getItem(PENDING_BUY_NOW_KEY);
    localStorage.removeItem(PENDING_BUY_NOW_KEY);
    const saved = raw && JSON.parse(raw);
    if (!saved?.buyNow || Date.now() - saved.at > PENDING_TTL_MS) return null;
    return { buyNow: saved.buyNow };
  } catch {
    return null;
  }
}