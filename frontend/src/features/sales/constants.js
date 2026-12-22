// Câu báo chung khi không gọi được server (giống câu của services/http.js)
export const CONNECTION_ERROR = 'Không kết nối được với hệ thống. Vui lòng thử lại.';
// Câu báo khi sửa hóa đơn đang chờ chuyển khoản / đang thanh toán
export const LOCKED = 'Hóa đơn đang chờ chuyển khoản. Mở mã QR để hủy thanh toán chuyển khoản nếu cần sửa hóa đơn.';
export const CHECKING_OUT = 'Hóa đơn đang thanh toán, vui lòng chờ một chút.';

// Số tab tối đa, thời gian lưu tab, chu kỳ kiểm tra chuyển khoản
export const MAX_ORDERS = 8;
export const KEEP_MS = 24 * 3600 * 1000;
export const TRANSFER_POLL_MS = 3000;
// Hạn giữ hàng 20 phút (giống server), nhắc trước 5 phút (tức phút thứ 15)
export const HOLD_MS = 20 * 60 * 1000;
export const HOLD_WARN_MS = 5 * 60 * 1000;
// Hỏi lại số còn bán được của các món trong giỏ mỗi 5 giây (khi trang đang hiện và giỏ có hàng)
export const STOCK_POLL_MS = 5 * 1000;
// Tải lại cả danh sách mã vạch mỗi phút (bắt hàng mới nhập / quầy khác vừa bán)
export const STOCK_REFRESH_MS = 60 * 1000;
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
