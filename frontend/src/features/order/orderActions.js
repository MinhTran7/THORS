// Thao tác theo trạng thái hiện tại của đơn. Dùng chung cho danh sách và trang chi tiết.
// Backend vẫn kiểm tra lại quyền và luồng chuyển trạng thái, đây chỉ để quyết định hiện nút nào.

// Owner: xác nhận, từ chối, giao và xác nhận đã giao. "Hoàn thành" do khách bấm "Đã nhận hàng"
// (hoặc hệ thống tự hoàn tất sau một số ngày), không phải Owner.
export const OWNER_ACTIONS = {
  PENDING_CONFIRMATION: [
    { to: 'AWAITING_PICKUP', label: 'Xác nhận đơn', primary: true },
    { to: 'REJECTED', label: 'Từ chối đơn', askReason: true }
  ],
  AWAITING_PICKUP: [
    { to: 'SHIPPING', label: 'Giao hàng', primary: true, askCarrier: true },
    // Hàng chưa rời shop nên còn hủy được (khách đổi ý); backend cộng lại kho
    {
      to: 'CANCELLED',
      label: 'Hủy đơn',
      askReason: true,
      reasons: ['Khách đổi ý không mua nữa', 'Khách đặt nhầm sản phẩm', 'Không liên hệ được người mua', 'Hết hàng / hàng lỗi']
    }
  ],
  // askProof: phải chụp ảnh lúc giao làm minh chứng (khi database đã bật tính năng này)
  SHIPPING: [{ to: 'DELIVERED', label: 'Xác nhận đã giao', primary: true, askProof: true }]
};

// Hãng giao tự báo trạng thái về hệ thống: khi đã tạo vận đơn, đơn tự chuyển "Đang giao" lúc hãng lấy
// hàng và "Đã giao" lúc giao xong, Owner không bấm tay
export const CARRIER_MANAGED = ['GHN'];

/** Nút của Owner cho một đơn; carrier lấy từ order.shippingCarrier (danh sách) hoặc order.shipment.carrier (chi tiết). */
export const ownerActionsFor = (order) => {
  let actions = OWNER_ACTIONS[order?.orderStatus] ?? [];
  // Đơn chuyển khoản chưa trả tiền: chưa cho xác nhận / giao (backend cũng chặn)
  if (order?.paymentMethod === 'ONLINE' && order?.paymentStatus !== 'PAID') {
    actions = actions.filter((a) => a.to !== 'AWAITING_PICKUP' && a.to !== 'SHIPPING');
  }
  const carrier = order?.shippingCarrier ?? order?.shipment?.carrier;
  // Đã tạo vận đơn GHN thì không giao / hủy tay được
  return CARRIER_MANAGED.includes(carrier)
    ? actions.filter((a) => a.to !== 'SHIPPING' && a.to !== 'DELIVERED' && a.to !== 'CANCELLED')
    : actions;
};

// Giao không thành công (chỉ đơn cửa hàng tự giao; đơn GHN do GHN báo về). Các "to" này không phải trạng
// thái đơn: OrderListPage gọi API riêng (delivery-failed / redeliver / cancel-failed) thay cho changeStatus.
// reasons: lý do có sẵn để chọn (bắt buộc chọn hoặc nhập "Lý do khác"); dùng chung cho danh sách và trang chi tiết
export const DELIVERY_FAILED = {
  to: 'DELIVERY_FAILED',
  label: 'Giao không thành công',
  askReason: true,
  reasons: [
    'Không liên hệ được người mua',
    'Người mua hẹn giao lại',
    'Người mua từ chối nhận hàng',
    'Người mua không có mặt tại địa chỉ giao',
    'Sai địa chỉ / không tìm thấy địa chỉ'
  ]
};
export const REDELIVER = { to: 'REDELIVER', label: 'Giao lại', primary: true };
export const CANCEL_FAILED = {
  to: 'CANCEL_FAILED',
  label: 'Hủy đơn',
  askReason: true,
  reasons: [
    'Đã giao nhiều lần nhưng không thành công',
    'Người mua từ chối nhận hàng',
    'Không liên hệ được người mua',
    'Người mua yêu cầu hủy đơn'
  ]
};

// Danh sách chỉ có 2 chỗ nút cố định: nút bước tiếp theo (đổi chữ theo trạng thái) và nút từ chối.
// Nút không dùng được vẫn hiện nhưng bị làm mờ, để các dòng thẳng hàng và không nhảy layout.
const FIRST_STEP = OWNER_ACTIONS.PENDING_CONFIRMATION[0];
const REJECT = OWNER_ACTIONS.PENDING_CONFIRMATION[1];

/** 2 nút của Owner cho một dòng đơn, kèm cờ enabled. */
export const ownerActionSlots = (order) => {
  const available = new Set(ownerActionsFor(order).map((a) => a.to));
  const next = (OWNER_ACTIONS[order?.orderStatus] ?? []).find((a) => a.primary) ?? FIRST_STEP;
  // Nút phụ: "Từ chối đơn" khi chờ xác nhận, "Hủy đơn" khi đã xác nhận mà chưa giao
  const second = (OWNER_ACTIONS[order?.orderStatus] ?? []).find((a) => a.to === 'CANCELLED') ?? REJECT;
  return [
    { ...next, enabled: available.has(next.to) },
    { ...second, enabled: available.has(second.to) }
  ];
};

/**
 * 2 nút của Owner trên một dòng bảng: như ownerActionSlots, riêng đơn cửa hàng tự giao đang giao thì nút
 * phụ là "Giao không thành công"; đã báo giao không thành công thì 2 nút là "Giao lại" và "Hủy đơn".
 */
export const ownerTableSlots = (order) => {
  const carrier = order?.shippingCarrier ?? order?.shipment?.carrier;
  const ship = order?.store?.shipmentStatus ?? order?.shipment?.status;
  if (order?.orderStatus === 'SHIPPING' && !CARRIER_MANAGED.includes(carrier)) {
    if (ship === 'FAILED') return [{ ...REDELIVER, enabled: true }, { ...CANCEL_FAILED, enabled: true }];
    return [{ ...OWNER_ACTIONS.SHIPPING[0], enabled: true }, { ...DELIVERY_FAILED, enabled: true }];
  }
  return ownerActionSlots(order);
};

/** Nút của Owner ở trang chi tiết đơn: cùng logic với bảng, chỉ giữ các nút dùng được. */
export const ownerDetailActions = (order) =>
  ownerTableSlots(order)
    .filter((a) => a.enabled)
    .map(({ enabled, ...action }) => action);

// Khách: hủy khi cửa hàng chưa xác nhận, xác nhận đã nhận hàng khi đơn đã giao
const CANCEL = { to: 'CANCELLED', label: 'Hủy đơn', askReason: true };
export const CUSTOMER_ACTIONS = {
  AWAITING_PAYMENT: [CANCEL],
  PENDING_CONFIRMATION: [CANCEL],
  DELIVERED: [{ to: 'COMPLETED', label: 'Đã nhận hàng', primary: true }]
};

/**
 * Câu báo thành công (toast) sau một thao tác trên đơn; dùng chung cho danh sách và trang chi tiết.
 * carrier: hình thức giao đã chọn khi chuyển sang đang giao (SELF / GHN).
 */
export const actionDoneMessage = (action, orderNumber, carrier) => {
  const n = orderNumber ? ` ${orderNumber}` : '';
  switch (action?.to) {
    case 'AWAITING_PICKUP':
      return `Đã xác nhận đơn${n}.`;
    case 'REJECTED':
      return `Đã từ chối đơn${n}.`;
    case 'SHIPPING':
      return carrier === 'GHN'
        ? `Đã tạo vận đơn GHN cho đơn${n}. Đơn tự chuyển sang Đang giao khi GHN lấy hàng.`
        : `Đơn${n} đã chuyển sang Đang giao.`;
    case 'DELIVERED':
      return `Đã xác nhận giao thành công đơn${n}.`;
    case 'DELIVERY_FAILED':
      return `Đã ghi nhận giao không thành công đơn${n}.`;
    case 'REDELIVER':
      return `Đơn${n} đã chuyển sang giao lại.`;
    case 'CANCELLED':
    case 'CANCEL_FAILED':
      return `Đã hủy đơn${n}.`;
    case 'COMPLETED':
      return `Cảm ơn bạn đã xác nhận đã nhận đơn${n}.`;
    default:
      return `Đã cập nhật đơn${n}.`;
  }
};

// Hình thức giao: địa chỉ gần thì cửa hàng tự giao, địa chỉ xa thì gửi GHN (hãng duy nhất đã kết nối API)
export const CARRIERS = [
  { value: 'SELF', label: 'Cửa hàng tự giao' },
  { value: 'GHN', label: 'Giao Hàng Nhanh' }
];

// Hãng không còn chọn được nhưng có thể đã nằm trong đơn cũ, giữ tên để vẫn hiển thị đúng
const OLD_CARRIER_LABELS = { GHTK: 'Giao Hàng Tiết Kiệm', VIETTEL_POST: 'Viettel Post', JT: 'J&T Express' };

export const carrierLabel = (code) => CARRIERS.find((c) => c.value === code)?.label ?? OLD_CARRIER_LABELS[code] ?? code;