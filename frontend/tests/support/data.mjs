// Chuẩn bị / dọn dữ liệu và lấy kết quả để kiểm tra (assert) qua API
import { config } from './config.mjs';
const itemsOf = (body) => (Array.isArray(body) ? body : body?.items || body?.content || []);

export async function listOrders(api, params = {}) {
  const res = await api.get('/api/orders', { size: 50, page: 0, ...params });
  return itemsOf(res.body);
}

export async function orderCount(api) {
  const res = await api.get('/api/orders', { size: 1, page: 0 });
  return res.body?.total ?? itemsOf(res.body).length;
}

export async function latestOrder(api) {
  const [first] = await listOrders(api, { size: 1 });
  if (!first) return null;
  return (await api.get(`/api/orders/${first.id}`)).body;
}

export async function orderDetail(api, id) {
  return api.get(`/api/orders/${id}`);
}

export async function cancelOrder(api, id, reason = 'E2E dọn dữ liệu') {
  return api.post(`/api/orders/${id}/status`, undefined, { params: { status: 'CANCELLED', reason } });
}

export async function getCart(api) {
  return itemsOf((await api.get('/api/cart')).body);
}

export async function clearCart(api) {
  for (const it of await getCart(api)) await api.del(`/api/cart/items/${it.cartItemId ?? it.id}`);
}

export async function addToCart(api, detailId, quantity = 1) {
  const res = await api.post('/api/cart/items', { detailId, quantity });
  if (res.status >= 300) throw new Error(`Thêm giỏ thất bại: ${JSON.stringify(res.body)}`);
  const item = (await getCart(api)).find((i) => Number(i.detailId ?? i.productVariantId) === Number(detailId));
  return item?.cartItemId ?? item?.id;
}

export async function listAddresses(api) {
  return itemsOf((await api.get('/api/addresses')).body);
}

// Backend không cho xóa địa chỉ mặc định (409 DEFAULT_ADDRESS_CANNOT_DELETE) → xóa các địa chỉ còn lại, giữ địa chỉ mặc định
export async function clearAddresses(api) {
  for (const a of await listAddresses(api)) {
    if (a.isDefault === 1 || a.isDefault === true) continue;
    await api.del(`/api/customer/addresses/${a.id ?? a.addressId}`);
  }
}

export async function saveAddress(api, a) {
  const res = await api.post('/api/addresses', {
    recipientName: a.name,
    phone: a.phone,
    provinceCode: a.provinceCode ?? config.provinceCode,
    provinceName: a.province,
    wardCode: a.wardCode ?? config.wardCode,
    wardName: a.ward,
    addressDetail: a.detail,
    isDefault: a.isDefault ?? true
  });
  if (res.status >= 300) throw new Error(`Lưu địa chỉ thất bại: ${JSON.stringify(res.body)}`);
  return res.body.id;
}

/** Dọn sạch tài khoản khách trước mỗi test: hủy đơn đang mở (trả hàng về kho), xóa giỏ, xóa địa chỉ */
export async function resetCustomer(api) {
  for (const status of ['AWAITING_PAYMENT', 'PENDING_CONFIRMATION']) {
    for (const o of await listOrders(api, { status })) await cancelOrder(api, o.id);
  }
  await clearCart(api);
  await clearAddresses(api);
}

export async function productInfo(api, productId) {
  return (await api.get(`/api/shop/products/${productId}`)).body;
}

/** Tìm biến thể (detailId, price, stock) theo size + màu đã khai báo trong .env */
export async function variantOf(api, product) {
  const info = await productInfo(api, product.id);
  const list = info?.variants || [];
  const v =
    list.find((x) => (!product.size || x.size === product.size) && (!product.color || x.color === product.color)) || list[0];
  if (!v) throw new Error(`Sản phẩm ${product.id} không có biến thể bán online`);
  return { detailId: Number(v.detailId), price: Number(v.price), stock: Number(v.stock), size: v.size, color: v.color };
}

export async function notifications(api) {
  return itemsOf((await api.get('/api/notifications', { size: 20, page: 0 })).body);
}

export async function hasNotification(api, title, orderId) {
  const list = await notifications(api);
  return list.some((n) => n.title === title && (orderId == null || Number(n.relatedEntityId) === Number(orderId)));
}

/** Địa chỉ giao hàng hợp lệ (gửi thẳng trong body /api/checkout) */
export const validShipping = (over = {}) => ({
  recipientName: 'Nguyen Van A',
  phone: '0912345678',
  provinceCode: config.provinceCode,
  provinceName: config.province,
  wardCode: config.wardCode,
  wardName: config.ward,
  addressDetail: '12 Lê Lợi',
  ...over
});
