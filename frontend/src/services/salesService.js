import { api } from './http';

const query = (params = {}) => {
  const search = new URLSearchParams();
  Object.entries(params).forEach(([key, value]) => {
    if (value !== undefined && value !== null && value !== '') search.set(key, value);
  });
  const text = search.toString();
  return text ? `?${text}` : '';
};

export const createSale = (body) => api('/sales/in-store', { method: 'POST', body });

export const getSale = (orderId) => api(`/sales/in-store/${orderId}`);

export const getSales = (params) => api(`/sales/in-store${query(params)}`);

export const getSellers = () => api('/sales/in-store/sellers');

// { cash, cashOrders, transfer, transferOrders }: tiền thu tại quầy theo cách thanh toán, from/to 'YYYY-MM-DD'
export const getPaymentSummary = ({ from, to }) => api(`/sales/in-store/payment-summary${query({ from, to })}`);

// { [detailId]: { price, available } }: giá sau khuyến mãi và số còn bán được
export const getVariantSales = (productId) => api(`/sales/in-store/prices/${productId}`);

// Mọi biến thể kèm mã vạch, màu, size, số có thể bán (API tồn kho)
export const getVariantBarcodes = () => api('/warehouse/inventory?all=true').then((res) => res.items ?? []);

// Tồn kho và vị trí lưu kho của một biến thể (API kho)
export const getVariantInventory = (detailId) => api(`/warehouse/inventory/${detailId}`);

// draftKey: tab vẫn mở sau khi hủy, hàng chuyển sang giữ cho hóa đơn chờ đó
export const cancelTransfer = (orderId, draftKey) => api(`/sales/in-store/${orderId}/cancel`, { method: 'POST', body: { draftKey } });

// Giữ đúng giỏ hàng này cho hóa đơn chờ (kênh khác không mua được phần đang giữ).
// Trả { lines: [{ detailId, quantity, max }] }, max = số tối đa hóa đơn này giữ được; không đủ hàng thì ném lỗi
export const holdDraft = (draftKey, items) => api(`/sales/in-store/drafts/${draftKey}`, { method: 'PUT', body: { items } });

// Nhả hết hàng đang giữ của hóa đơn chờ (đóng tab / hủy hóa đơn)
export const releaseDraft = (draftKey) => api(`/sales/in-store/drafts/${draftKey}`, { method: 'DELETE' });
