import { api, post } from './http';

export async function getReturnableOrder(orderNumber) {
  if (!orderNumber || !orderNumber.trim()) {
    throw new Error('Vui lòng nhập mã đơn hàng.');
  }
  return api(`/returns/orders/${encodeURIComponent(orderNumber.trim())}`);
}

export async function getReturnRequests({ status = 'ALL', search = '', channel = '', dateFrom = '', dateTo = '', page = 1, pageSize = 10 } = {}) {
  const query = new URLSearchParams();
  if (status && status !== 'ALL') query.set('status', status);
  if (search && search.trim()) query.set('search', search.trim());
  // Kênh: IN_STORE / WEB / FACEBOOK; ngày gửi yêu cầu yyyy-MM-dd
  if (channel) query.set('channel', channel);
  if (dateFrom) query.set('dateFrom', dateFrom);
  if (dateTo) query.set('dateTo', dateTo);
  query.set('page', String(page));
  query.set('pageSize', String(pageSize));

  return api(`/returns?${query.toString()}`);
}

export async function getReturnRequestById(id) {
  return api(`/returns/${id}`);
}

export async function createReturnRequest(data) {
  return post('/returns', data);
}

// Nhân viên sửa thông tin nhận tiền hoàn khi khách nhập sai (backend ghi audit_log)
export async function updateRefundInfo(id, data) {
  return api(`/returns/${id}/refund-info`, { method: 'PUT', body: data });
}

// Khách: thông tin gửi hàng trả về của đơn mình ({} nếu đơn chưa có yêu cầu trả hàng)
export async function getMyShippingReceipt(orderId) {
  const data = await api(`/returns/mine/orders/${orderId}/shipping-receipt`);
  return data?.returnRequestId ? data : null;
}

// Khách báo đã gửi hàng trả về: { trackingCode, shippingFee, receiptUrl }
export async function submitShippingReceipt(orderId, data) {
  return api(`/returns/mine/orders/${orderId}/shipping-receipt`, { method: 'PUT', body: data });
}

export async function processReturnRequest(id, data) {
  return post(`/returns/${id}/process`, data);
}

export async function trackOrderPublic(orderNumber, phone = '') {
  if (!orderNumber || !orderNumber.trim()) {
    throw new Error('Vui lòng nhập mã đơn hàng.');
  }
  const query = phone && phone.trim() ? `?phone=${encodeURIComponent(phone.trim())}` : '';
  return api(`/returns/track/${encodeURIComponent(orderNumber.trim())}${query}`);
}

// Khách xác nhận "Đã nhận được hàng" trên trang tra cứu công khai (cần 4 số cuối SĐT người nhận).
// Trả về thông tin đơn mới nhất (trạng thái COMPLETED).
export async function confirmReceivedPublic(orderNumber, phone) {
  return api(`/returns/track/${encodeURIComponent(orderNumber.trim())}/received`, {
    method: 'POST',
    body: { phone }
  });
}

// Khách khai tài khoản nhận tiền hoàn trên trang tra cứu (đơn đã thanh toán bị hủy / từ chối, đang "Chờ hoàn tiền").
// account: { bankBin, accountNumber, accountName }; trả về thông tin đơn mới nhất.
export async function submitRefundAccountPublic(orderNumber, phone, account) {
  return api(`/returns/track/${encodeURIComponent(orderNumber.trim())}/refund-account`, {
    method: 'POST',
    body: { phone, bankBin: account.bankBin, accountNumber: account.accountNumber, accountName: account.accountName }
  });
}

export async function createPublicReturnRequest(data) {
  return post('/returns/public', data);
}

export async function uploadReturnEvidence(file) {
  const formData = new FormData();
  formData.append('file', file);
  return api('/returns/upload-evidence', {
    method: 'POST',
    form: formData
  });
}
