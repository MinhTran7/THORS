// Câu báo chung khi không gọi được server (giống câu của services/http.js)
export const CONNECTION_ERROR = 'Không kết nối được với hệ thống. Vui lòng thử lại.';

// Số tab tối đa, thời gian lưu tab, chu kỳ kiểm tra chuyển khoản
export const MAX_ORDERS = 8;
export const KEEP_MS = 24 * 3600 * 1000;
export const TRANSFER_POLL_MS = 3000;
// Hạn giữ hàng 20 phút (giống server), nhắc trước 5 phút (tức phút thứ 15)
export const HOLD_MS = 20 * 60 * 1000;
// Hỏi lại số còn bán được của các món trong giỏ mỗi 5 giây (khi trang đang hiện và giỏ có hàng)
export const STOCK_POLL_MS = 5 * 1000;
export const HOLD_WARN_MS = 5 * 60 * 1000;
export const FAMILY_DISCOUNT_PERCENT = 10;
export const HISTORY_PAGE_SIZE = 8;

// Mẫu mã vạch và giới hạn của ô tìm kiếm
export const BARCODE_PATTERN = /^TH\d{6,}(-\d+)?$/;
export const TYPING_CODE_PATTERN = /^TH\d*$/;
export const SEARCH_MAX_RESULTS = 50;
export const SEARCH_MIN_CHARS = 2;

// Lựa chọn bộ lọc phương thức thanh toán
export const PAYMENT_FILTERS = [
  ['CASH', 'Tiền mặt'],
  ['TRANSFER', 'Chuyển khoản']
];

// Kiểu giảm giá: theo VNĐ hoặc %
export const DISCOUNT_TYPES = [
  { value: 'amount', label: 'VNĐ' },
  { value: 'percent', label: '%' }
];

// Tên loại đơn hiển thị
export const ORDER_TYPE_LABEL = { 'In-Store': 'Tại quầy', Online: 'Online' };
