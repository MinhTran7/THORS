import { C as STORE, focusRing } from 'features/shop/storeTheme';

// Bảng màu
export const C = {
  cyan: '#A8F1F8',
  teal: '#1BA3B3',
  text: '#1F2937',
  muted: '#6B7280',
  border: '#E7EBEE',
  borderLight: '#F1F3F5',
  surface: '#FFFFFF',
  error: '#D14343',
  heading: '#0F172A',
  label: '#374151',
  strong: '#111111',
  link: '#1E293B',
  icon: '#475569',
  iconMuted: '#64748B',
  iconOff: '#94A3B8',
  input: '#FAFDFD',
  hover: '#F8FAFC'
};

// Kiểu nút chính
export const primaryButtonSx = {
  bgcolor: STORE.accent,
  color: '#FFFFFF',
  fontWeight: 800,
  fontSize: 14.5,
  px: 3,
  height: 46,
  borderRadius: '14px',
  textTransform: 'none',
  boxShadow: 'none',
  '&:hover': { bgcolor: STORE.accent, color: '#FFFFFF', boxShadow: 'none' },
  '&::after': { display: 'none' },
  '&.Mui-disabled': { bgcolor: '#E5E7EB', color: '#9CA3AF' }
};

// Kiểu nút viền
export const outlineButtonSx = {
  textTransform: 'none',
  fontWeight: 700,
  fontSize: 14.5,
  color: '#374151',
  bgcolor: C.surface,
  px: 2.5,
  height: 46,
  borderRadius: '14px',
  border: `1.5px solid ${C.border}`,
  '&:hover': { bgcolor: C.surface, borderColor: STORE.ink, color: '#374151' }
};

// Kiểu khung thẻ
export const cardSx = {
  bgcolor: C.surface,
  borderRadius: '24px',
  border: 0,
  boxShadow: '0 24px 50px -30px rgba(31, 41, 55, 0.25), 0 0 0 1px #F2EBD3'
};

// Màu vàng cho địa chỉ mặc định
export const YELLOW = {
  bg: '#FEF9C3',
  border: '#FDE68A',
  borderStrong: '#FDE047',
  text: '#A16207',
  textStrong: '#854D0E',
  star: '#FACC15',
  starStrong: '#EAB308'
};

// Màu đỏ cho lỗi và nút xóa
export const RED = { bg: '#FEF2F2', border: '#FECACA', borderStrong: '#F2A3A3', text: '#B91C1C', strong: '#DC2626' };

// Kiểu nút thêm / chỉnh sửa ở đầu trang
export const addButtonSx = {
  display: 'inline-flex',
  alignItems: 'center',
  gap: 1,
  height: 46,
  px: 3,
  border: 0,
  borderRadius: 0,
  bgcolor: STORE.accent,
  color: '#FFFFFF',
  fontFamily: 'inherit',
  fontSize: 14.5,
  fontWeight: 800,
  cursor: 'pointer',
  transition: 'background-color 0.15s ease',
  '&:hover': { bgcolor: STORE.primaryDark },
  ...focusRing
};

// Kiểu ô nhập, viền đỏ khi có lỗi
export const inputSx = (hasError) => ({
  '& .MuiOutlinedInput-root': {
    borderRadius: '14px',
    minHeight: 46,
    bgcolor: C.input,
    '&.Mui-focused': { boxShadow: 'none' },
    '& fieldset, &:hover fieldset, &.Mui-focused fieldset': { borderWidth: '1.5px', borderColor: hasError ? C.error : C.border }
  }
});

// Kiểu khung popup
export const dialogPaper = { paper: { sx: { borderRadius: '24px', p: 1 } } };
