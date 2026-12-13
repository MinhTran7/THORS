// Giới hạn số địa chỉ và độ dài các ô
export const MAX_ADDRESSES = 5;
export const NAME_MIN = 4;
export const NAME_MAX = 30;
export const DETAIL_MIN = 2;
export const DETAIL_MAX = 255;

// Form địa chỉ trống
export const EMPTY_ADDRESS = { recipientName: '', phone: '', provinceCode: '', wardCode: '', addressDetail: '', isDefault: false };

// Thông báo khi đã đủ 5 địa chỉ
export const LIMIT_NOTICE = {
  title: 'Đã đạt giới hạn địa chỉ',
  content: `Bạn đã lưu tối đa ${MAX_ADDRESSES} địa chỉ giao hàng. Vui lòng xóa bớt địa chỉ không còn sử dụng để thêm địa chỉ mới.`
};

// Thông báo khi xóa địa chỉ mặc định
export const DEFAULT_NOTICE = {
  title: 'Không thể xóa địa chỉ mặc định',
  content: 'Nếu muốn xóa địa chỉ này, hãy đặt một địa chỉ khác làm mặc định trước.'
};

// Nội dung popup xác nhận đặt mặc định / xóa
export const CONFIRMS = {
  default: {
    title: 'Đặt làm địa chỉ mặc định?',
    messageBefore: 'Địa chỉ ',
    messageAfter: ' sẽ được ưu tiên chọn khi thanh toán.',
    confirmLabel: 'Đặt mặc định',
    busyLabel: 'Đang lưu...',
    failText: 'Không thể đặt địa chỉ mặc định.'
  },
  delete: {
    title: 'Xóa địa chỉ giao hàng?',
    messageBefore: 'Bạn có chắc muốn xóa địa chỉ ',
    messageAfter: ' không?',
    confirmLabel: 'Xóa địa chỉ',
    busyLabel: 'Đang xóa...',
    failText: 'Không thể xóa địa chỉ giao hàng.',
    danger: true
  }
};
