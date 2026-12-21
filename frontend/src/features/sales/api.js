import { api } from 'services/http';

// Ghép tham số thành chuỗi ?a=1&b=2, bỏ các giá trị rỗng
const query = (params = {}) => {
  const search = new URLSearchParams();
  Object.entries(params).forEach(([key, value]) => {
    if (value !== undefined && value !== null && value !== '') search.set(key, value);
  });
  const text = search.toString();
  return text ? `?${text}` : '';
};

// Các API của bán hàng tại quầy (và vài API kho dùng chung)
export const salesApi = {
  create: (body) => api('/sales/in-store', { method: 'POST', body }),
  detail: (orderId) => api(`/sales/in-store/${orderId}`),
  list: (params) => api(`/sales/in-store${query(params)}`),
  sellers: () => api('/sales/in-store/sellers'),
  paymentSummary: ({ from, to }) => api(`/sales/in-store/payment-summary${query({ from, to })}`),
  variantSales: (productId) => api(`/sales/in-store/prices/${productId}`),
  available: (ids) => api(`/sales/in-store/available?ids=${ids.join(',')}`),
  salePrices: () => api('/sales/in-store/prices'),
  cancel: (orderId, draftKey) => api(`/sales/in-store/${orderId}/cancel`, { method: 'POST', body: { draftKey } }),
  keepTransfer: (orderId) => api(`/sales/in-store/${orderId}/hold`, { method: 'PUT' }),
  simulatePaid: (orderId) => api(`/sales/in-store/${orderId}/simulate-paid`, { method: 'POST' }),
  holdDraft: (draftKey, items, fit = false) => api(`/sales/in-store/drafts/${draftKey}`, { method: 'PUT', body: { items, fit } }),
  releaseDraft: (draftKey) => api(`/sales/in-store/drafts/${draftKey}`, { method: 'DELETE' }),
  variantBarcodes: () => api('/sales/in-store/barcodes'),
  variantInventory: (detailId) => api(`/warehouse/inventory/${detailId}`)
};
