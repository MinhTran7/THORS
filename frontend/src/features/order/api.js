import { api, post } from 'services/http';

// Ghép tham số thành "?a=1&b=2", bỏ các tham số rỗng
function query(params = {}) {
  const search = new URLSearchParams();
  Object.entries(params).forEach(([key, value]) => {
    if (value !== undefined && value !== null && value !== '') search.set(key, value);
  });
  const text = search.toString();
  return text ? `?${text}` : '';
}

export const ordersApi = {
  list: (params) => api(`/orders${query(params)}`),
  detail: (id) => api(`/orders/${id}`),
  // Số đơn theo từng trạng thái, để hiện số trên các tab
  counts: (params) => api(`/orders/counts${query(params)}`),
  // Cửa hàng: số đơn cho từng tab / tab con ("TO_SHIP", "TO_SHIP.UNPROCESSED"...), xem SellerBoard
  boardCounts: (params) => api(`/orders/board-counts${query(params)}`),
  // Owner: xác nhận / từ chối / giao / hoàn tất. Customer: hủy đơn.
  // carrier chỉ dùng khi chuyển sang SHIPPING: SELF (tự giao) hoặc mã đơn vị vận chuyển
  // ghn (chỉ khi carrier = GHN): { provinceId, wardId, weightG } theo danh mục mới (2 cấp) của GHN
  // refund (khách hủy đơn đã thanh toán online): { bankBin, bankName, accountNumber, accountName }
  changeStatus: (id, status, reason, carrier, ghn, refund) =>
    api(
      `/orders/${id}/status${query({
        status,
        reason,
        carrier,
        ...(carrier === 'GHN' && ghn ? { ghnProvinceId: ghn.provinceId, ghnWardId: ghn.wardId, weightG: ghn.weightG } : {}),
        ...(refund
          ? {
              refundBankBin: refund.bankBin,
              refundBankName: refund.bankName,
              refundAccountNumber: refund.accountNumber,
              refundAccountName: refund.accountName
            }
          : {})
      })}`,
      { method: 'POST' }
    ),
  // Khách nhập / sửa tài khoản nhận tiền hoàn (đơn đang "Chờ hoàn tiền")
  saveRefundAccount: (id, account) => api(`/orders/${id}/refund-account`, { method: 'PUT', body: account }),
  // Minh chứng giao hàng: có bắt buộc ảnh khi xác nhận đã giao không (database đã chạy migration chưa)
  deliveryProofRequired: () => api('/orders/delivery-proof/required'),
  // { required, proof: { imageUrls, note, createdAt, createdByName } | null }
  deliveryProof: (id) => api(`/orders/${id}/delivery-proof`),
  // Owner xác nhận đã giao kèm 1–3 ảnh lúc giao và ghi chú tùy chọn
  confirmDelivered: (id, files, note) => {
    const form = new FormData();
    files.forEach((file) => form.append('images', file));
    if (note) form.append('note', note);
    return api(`/orders/${id}/delivered`, { method: 'POST', form });
  },
  // Khoảng cách từ cửa hàng tới địa chỉ giao và hình thức giao gợi ý (chỉ cửa hàng)
  deliverySuggestion: (id) => api(`/orders/${id}/delivery-suggestion`),
  // Owner: đã chuyển khoản trả lại khách cho đơn "Chờ hoàn tiền" (đơn đã thanh toán online nhưng bị hủy / từ chối)
  markRefunded: (id) => post(`/orders/${id}/refunded`, {}),
  // Owner, đơn cửa hàng tự giao: báo giao không thành công, giao lại, hoặc hủy sau khi giao không thành công
  deliveryFailed: (id, reason) => api(`/orders/${id}/delivery-failed${query({ reason })}`, { method: 'POST' }),
  redeliver: (id) => api(`/orders/${id}/redeliver`, { method: 'POST' }),
  cancelFailed: (id, reason) => api(`/orders/${id}/cancel-failed${query({ reason })}`, { method: 'POST' }),
  confirmPaid: (id) => post(`/orders/${id}/paid`, {}),
  createPayOSLink: (orderId) => post('/payment/payos/create-link', { orderId }),
  checkPayOSStatus: (orderId) => api(`/payment/payos/status/${orderId}`)
};

/**
 * Gửi một thao tác trên đơn (orderActions). Giao không thành công / giao lại / hủy sau khi giao không thành công
 * có API riêng; các thao tác khác là đổi trạng thái. Dùng chung cho danh sách và trang chi tiết.
 */
export const submitOrderAction = (id, action, reason, carrier, ghn, refund) => {
  if (action.to === 'DELIVERY_FAILED') return ordersApi.deliveryFailed(id, reason);
  if (action.to === 'REDELIVER') return ordersApi.redeliver(id);
  if (action.to === 'CANCEL_FAILED') return ordersApi.cancelFailed(id, reason);
  return ordersApi.changeStatus(id, action.to, reason, carrier, ghn, refund);
};

// Danh mục địa chỉ của GHN theo địa giới mới 2 cấp (Tỉnh > Phường/Xã), mỗi mục { id, name }
export const ghnApi = {
  provinces: () => api('/ghn/provinces'),
  wards: (provinceId) => api(`/ghn/wards${query({ provinceId })}`),
  // Gợi ý Tỉnh / Phường theo GHN cho địa chỉ của đơn: { provinceId, wardId } (có thể null)
  suggest: (orderId) => api(`/ghn/suggest${query({ orderId })}`)
};

/* ------------------------------------------------------------------ Tự cập nhật đơn hàng không cần reload trang */

export const LIVE_INTERVAL = 5000; // 5 giây; khi lên production có thể tăng lên 10–15 giây

// Đơn ở các trạng thái này sẽ không thay đổi nữa, không cần hỏi lại
export const FINAL_STATUSES = ['COMPLETED', 'CANCELLED', 'REJECTED', 'EXPIRED'];

// Tải lại khi quay lại tab, khi có mạng lại, và hỏi định kỳ (chỉ khi tab đang mở)
export const LIVE_SWR = {
  refreshInterval: LIVE_INTERVAL,
  revalidateOnFocus: true,
  revalidateOnReconnect: true,
  refreshWhenHidden: false
};

// Làm mới mọi dữ liệu đơn hàng trong cache SWR: danh sách, chi tiết, số đếm trên tab
export const refreshAllOrders = (globalMutate) =>
  globalMutate((key) => Array.isArray(key) && ['orders', 'order', 'order-counts', 'order-proof'].includes(key[0]));
