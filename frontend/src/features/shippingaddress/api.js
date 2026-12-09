import { api, post } from 'services/http';

const BASE = '/customer/addresses';

export const shippingAddressApi = {
  list: () => api(BASE),
  detail: (id) => api(`${BASE}/${id}`),
  create: (body) => post(BASE, body),
  update: (id, body) => api(`${BASE}/${id}`, { method: 'PUT', body }),
  setDefault: (id) => api(`${BASE}/${id}/default`, { method: 'PATCH' }),
  remove: (id) => api(`${BASE}/${id}`, { method: 'DELETE' })
};
