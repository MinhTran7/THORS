import { AppstoreOutlined, CheckCircleOutlined, StopOutlined } from '@ant-design/icons';

import { C } from '../shippingaddress/theme';

// Hằng số + style dùng chung cho trang Danh mục và các component trong components/

export const PAGE_SIZE = 5;

export const emptyForm = {
  categoryName: '',
  description: '',
  parentId: '',
  targetGroup: '',
  icon: ''
};

// Ô Đối tượng: mục "Khác…" để nhập tên đối tượng mới
export const OTHER_TARGET = '__other__';

// Màu nhãn đối tượng (Nam / Nữ / Trẻ em / Nam & Nữ)
export const TARGET_BADGE = {
  MEN: { bg: '#EFF6FF', color: '#1D4ED8', border: '#BFDBFE' },
  WOMEN: { bg: '#FDF2F8', color: '#BE185D', border: '#FBCFE8' },
  KIDS: { bg: '#FFF7AE', color: '#713F12', border: '#FDE047' },
  UNISEX: { bg: '#F0FCFE', color: '#0E7490', border: '#8EECF5' }
};

export const selectSx = {
  bgcolor: C.surface,
  borderRadius: 2.5,
  height: 44,
  fontSize: 13.5,
  '& .MuiOutlinedInput-notchedOutline': { borderColor: C.border },
  '&:hover .MuiOutlinedInput-notchedOutline': { borderColor: C.cyan },
  '&.Mui-focused .MuiOutlinedInput-notchedOutline': { borderColor: C.cyan }
};

export const inputSx = (hasError) => ({
  '& .MuiOutlinedInput-root': {
    borderRadius: 2.5,
    minHeight: 44,
    fontSize: 13.5,
    '& fieldset': { borderColor: hasError ? C.error : C.border },
    '&:hover fieldset, &.Mui-focused fieldset': { borderColor: hasError ? C.error : C.cyan }
  }
});

export const badgeSx = (bg, color, border) => ({
  display: 'inline-flex',
  alignItems: 'center',
  gap: 0.6,
  bgcolor: bg,
  color: color,
  border: `1px solid ${border}`,
  borderRadius: 99,
  px: 1.4,
  py: 0.35,
  fontSize: 12,
  fontWeight: 700,
  flexShrink: 0
});

// (Bỏ icon danh mục - ô icon trong bảng, ô "Icon danh mục" trong form, CategoryIconPicker - 24/11/2026.
//  Cột category.icon ở DB / API vẫn giữ, giao diện không dùng nữa.)

// Đối tượng tự nhập (vd "Bé gái"): nhãn màu trung tính
export const CUSTOM_TARGET_TONE = { bg: '#F8FAFC', color: '#475569', border: '#E2E8F0' };
// Thẻ trạng thái kiêm bộ lọc (components/StatusCard), màu khớp trạng thái trong bảng
export const STATUS_TABS = [
  { key: 'ALL', label: 'Tất cả danh mục', Icon: AppstoreOutlined, tint: '#EEF2F6', color: '#0F172A', bar: 'rgba(15,23,42,0.25)' },
  { key: 'ACTIVE', label: 'Đang hoạt động', Icon: CheckCircleOutlined, tint: '#E7F6F1', color: '#168B70', bar: '#168B70' },
  { key: 'INACTIVE', label: 'Đã ngưng', Icon: StopOutlined, tint: '#F0F2F4', color: '#75869F', bar: '#75869F' }
];
