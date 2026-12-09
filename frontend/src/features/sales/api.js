import { api } from 'services/http';

const query = (params = {}) => {
  const search = new URLSearchParams();
  Object.entries(params).forEach(([key, value]) => {
    if (value !== undefined && value !== null && value !== '') search.set(key, value);
  });
  const text = search.toString();
  return text ? `?${text}` : '';
};

export const salesApi = {
  create: (body) => api('/sales/in-store', { method: 'POST', body }),
  detail: (orderId) => api(`/sales/in-store/${orderId}`),
  list: (params) => api(`/sales/in-store${query(params)}`),
  sellers: () => api('/sales/in-store/sellers'),
  paymentSummary: ({ from, to }) => api(`/sales/in-store/payment-summary${query({ from, to })}`),
  variantSales: (productId) => api(`/sales/in-store/prices/${productId}`),
  cancel: (orderId, draftKey) => api(`/sales/in-store/${orderId}/cancel`, { method: 'POST', body: { draftKey } }),
  keepTransfer: (orderId) => api(`/sales/in-store/${orderId}/hold`, { method: 'PUT' }),
  holdDraft: (draftKey, items) => api(`/sales/in-store/drafts/${draftKey}`, { method: 'PUT', body: { items } }),
  releaseDraft: (draftKey) => api(`/sales/in-store/drafts/${draftKey}`, { method: 'DELETE' }),
  variantBarcodes: () => api('/warehouse/inventory?all=true').then((res) => res.items ?? []),
  variantInventory: (detailId) => api(`/warehouse/inventory/${detailId}`)
};
