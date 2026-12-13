import { api, post } from 'services/http';

const BASE = '/promotions';

// Các API khuyến mãi, báo cáo và ví mã giảm giá
export const promotionApi = {
  list: () => api(BASE),
  detail: (id) => api(`${BASE}/${id}`),
  create: (body) => post(BASE, body),
  update: (id, body) => api(`${BASE}/${id}`, { method: 'PUT', body }),
  adjust: (id, body) => api(`${BASE}/${id}/adjust`, { method: 'PATCH', body }),
  changeStatus: (id, status) => api(`${BASE}/${id}/status`, { method: 'PATCH', body: { status } }),
  endEarly: (id) => api(`${BASE}/${id}/end`, { method: 'POST' }),
  remove: (id) => api(`${BASE}/${id}`, { method: 'DELETE' }),
  voucherReport: (id) => api(`${BASE}/${id}/orders`),
  productDiscountReport: (id, channel) => api(`${BASE}/${id}/sales${channel ? `?channel=${encodeURIComponent(channel)}` : ''}`),
  order: (id, orderId) => api(`${BASE}/${id}/orders/${orderId}`),
  productCosts: () => api(`${BASE}/product-costs`),
  vouchers: () => api('/shop/vouchers')
};
