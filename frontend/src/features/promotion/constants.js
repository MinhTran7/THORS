export const KIND = {
  PRODUCT: { type: 'PRODUCT_DISCOUNT', base: '/promotions', title: 'Khuyến mãi sản phẩm', name: 'khuyến mãi sản phẩm' },
  ORDER: { type: 'ORDER_VOUCHER', base: '/order-discounts', title: 'Mã giảm giá online', name: 'mã giảm giá' }
};

export const SCHEDULE_LABEL = { UPCOMING: 'Sắp diễn ra', ONGOING: 'Đang diễn ra', ENDED: 'Đã kết thúc' };

export const EMPTY_PROMOTION = {
  name: '',
  description: '',
  discountType: 'PERCENT',
  discountValue: '',
  minOrderValue: '',
  maxDiscountAmount: '',
  usageLimit: '',
  usedCount: 0,
  startDate: '',
  endDate: '',
  productIds: []
};

export const PAGE_SIZE = 8;

export const SCHEDULE_FILTERS = [
  ['ALL', 'Tất cả'],
  ['ONGOING', 'Đang diễn ra'],
  ['UPCOMING', 'Sắp diễn ra'],
  ['ENDED', 'Đã kết thúc']
];

export const STATUS_FILTERS = [
  ['ALL', 'Tất cả'],
  ['ACTIVE', 'Đang bật'],
  ['INACTIVE', 'Đang tắt']
];

export const NO_FILTER = { search: '', schedule: 'ALL', status: 'ALL' };

export const WALLET_TABS = [
  ['ALL', 'Tất cả'],
  ['ONGOING', 'Đang diễn ra'],
  ['EXPIRING', 'Sắp hết hạn'],
  ['UPCOMING', 'Sắp diễn ra']
];

export const CHANNEL_FILTERS = [
  ['', 'Tất cả'],
  ['In-Store', 'Tại quầy'],
  ['Online', 'Online']
];

export const EMPTY_VOUCHER_REPORT = { orderCount: 0, discountTotal: 0, revenue: 0, remaining: null, orders: [] };

export const EMPTY_PRODUCT_REPORT = { orderCount: 0, quantity: 0, discountTotal: 0, revenue: 0, orders: [] };

export const REPORT_NOTE = 'Số liệu tổng không tính đơn đã hủy, bị từ chối hoặc hết hạn thanh toán';
