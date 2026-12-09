// Hằng số, style và hàm định dạng dùng chung cho trang Bán hàng qua Facebook và components/

export const EMPTY_ADDRESS = { province: null, ward: null, street: '' };

// Bảng màu chuẩn đồng nhất theo toàn bộ hệ thống THORS
export const C = {
  text: '#202D42',
  muted: '#75869F',
  border: '#E5EBF2',
  main: '#8DE9F2',
  selected: '#DDF7FA',
  bg: '#F8FAFC',
  disabled: '#F0F3F7',
  success: '#1B7A43',
  danger: '#B42318'
};

// Nhãn đặt phía trên ô nhập (Design System) cho form "Thông tin người nhận"
export const formLabelSx = { fontSize: 13, fontWeight: 600, color: '#1E293B', mb: 0.5 };
export const formInputSx = {
  '& .MuiOutlinedInput-root': {
    borderRadius: '8px',
    fontSize: 13,
    '& fieldset': { borderColor: '#E2E8F0' },
    '&:hover fieldset': { borderColor: '#8EECF5' },
    '&.Mui-focused fieldset': { borderColor: '#8EECF5' }
  },
  '& .MuiFormHelperText-root': { mx: 0.25, fontSize: 12 }
};

export const money = (value) => `${Number(value || 0).toLocaleString('vi-VN')} ₫`;
export const getId = (p) => p?.productId ?? p?.id;
// Có thể bán = tồn − hàng đang giữ cho đơn chờ xác nhận (backend trả sellableQuantity); thiếu thì dùng tồn
export const getStock = (v) => Number(v?.sellableQuantity ?? v?.stockQuantity ?? v?.stock ?? 0);
export const getPrice = (v) => Number(v?.price ?? v?.salePrice ?? 0);

// Nút ‹ › của hàng biến thể trượt ngang: tròn nhỏ, nằm đè mép trái / phải
export const variantArrowSx = (side) => ({
  position: 'absolute',
  top: '50%',
  [side]: -10,
  transform: 'translateY(-50%)',
  zIndex: 1,
  width: 24,
  height: 24,
  bgcolor: '#fff',
  border: '1px solid #E2E8F0',
  color: '#0F172A',
  '&:hover': { bgcolor: '#F0FCFE', borderColor: '#8EECF5' }
});

// Thông báo trên trang: cùng kiểu trang Danh mục
export const pageAlertSx = { mb: 1.5, borderRadius: 2.5, fontSize: 13.5, fontWeight: 600, flexShrink: 0 };
