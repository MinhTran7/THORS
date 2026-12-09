export const MAX_ORDERS = 8;
export const KEEP_MS = 24 * 3600 * 1000;
export const PREFETCH_MS = 15 * 1000;
export const TRANSFER_POLL_MS = 3000;
export const HOLD_IDLE_MS = 15 * 60 * 1000;
export const FAMILY_DISCOUNT_PERCENT = 10;
export const HISTORY_PAGE_SIZE = 8;

export const BARCODE_PATTERN = /^TH\d{6,}(-\d+)?$/;
export const TYPING_CODE_PATTERN = /^TH\d*$/;
export const SEARCH_MAX_RESULTS = 50;
export const SEARCH_MIN_CHARS = 2;

export const PAYMENT_FILTERS = [
  ['CASH', 'Tiền mặt'],
  ['TRANSFER', 'Chuyển khoản']
];

export const DISCOUNT_TYPES = [
  { value: 'amount', label: 'VNĐ' },
  { value: 'percent', label: '%' }
];

export const ORDER_TYPE_LABEL = { 'In-Store': 'Tại quầy', Online: 'Online' };
