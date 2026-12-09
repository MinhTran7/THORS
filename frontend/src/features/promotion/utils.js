import { KIND } from './constants';

export const kindOf = (p) => (p?.type === KIND.ORDER.type ? 'ORDER' : 'PRODUCT');

export const rowsOf = (res) => (Array.isArray(res) ? res : (res?.content ?? res?.data ?? []));
export const isActive = (item) => item.status === 'ACTIVE';
export const isRunning = (p) => p.schedule !== 'ENDED' && isActive(p);
export const productIdOf = (product) => Number(product.productId);
export const productNameOf = (product) => product.productName || 'Sản phẩm chưa có tên';

export const money = (value) => `${Number(value || 0).toLocaleString('vi-VN')} đ`;

export const discountText = (p) => (p.discountType === 'PERCENT' ? `${Number(p.discountValue)}%` : money(p.discountValue));

export const capText = (p) => (p.discountType === 'PERCENT' && p.maxDiscountAmount ? `Tối đa ${money(p.maxDiscountAmount)}` : '');

export const priceRange = ({ minPrice, maxPrice }) => {
  if (minPrice == null && maxPrice == null) return 'Chưa có giá';
  if (minPrice == null || maxPrice == null || Number(minPrice) === Number(maxPrice)) return money(minPrice ?? maxPrice);
  return `${Number(minPrice).toLocaleString('vi-VN')} – ${money(maxPrice)}`;
};

export const salePrice = (price, discountType, discountValue) => {
  const value = Number(price);
  const discount = discountType === 'PERCENT' ? Math.round((value * Number(discountValue)) / 100) : Number(discountValue);
  return Math.max(0, value - discount);
};

export const freeProducts = (products, form) =>
  Number(form.discountValue) > 0
    ? products.filter(
        (p) =>
          form.productIds.includes(productIdOf(p)) &&
          Number(p.minPrice) > 0 &&
          salePrice(p.minPrice, form.discountType, form.discountValue) <= 0
      )
    : [];

const pad = (n) => String(n).padStart(2, '0');
const toDate = (value) => {
  const d = value ? new Date(value) : null;
  return d && !Number.isNaN(d.getTime()) ? d : null;
};

export const formatDate = (value) => {
  const d = toDate(value);
  return d ? `${pad(d.getDate())}/${pad(d.getMonth() + 1)}/${d.getFullYear()}` : '—';
};

export const formatTime = (value) => {
  const d = toDate(value);
  return d ? `${pad(d.getHours())}:${pad(d.getMinutes())}` : '—';
};

export const formatDateTime = (value) => (toDate(value) ? `${formatDate(value)} ${formatTime(value)}` : '—');

export const toInputDateTime = (value = new Date()) => {
  const d = toDate(value);
  if (!d) return '';
  d.setMinutes(d.getMinutes() - d.getTimezoneOffset());
  return d.toISOString().slice(0, 16);
};

export const overlaps = (a, b) => new Date(a.startDate) < new Date(b.endDate) && new Date(a.endDate) > new Date(b.startDate);

export const editBlockedMessage = (p) =>
  p.schedule === 'ENDED' ? 'Khuyến mãi đã kết thúc nên không thể chỉnh sửa.' : 'Khuyến mãi này hiện không thể chỉnh sửa.';

export const toggleBlockedMessage = (p) => {
  if (p.schedule === 'ENDED') return 'Khuyến mãi đã kết thúc nên không thể bật hoặc tắt.';
  if (isActive(p)) return 'Khuyến mãi đang diễn ra nên không thể tắt. Dùng "Kết thúc sớm" nếu cần dừng ngay.';
  return 'Không thể thay đổi trạng thái khuyến mãi này.';
};

export const toForm = (p, productIds) => ({
  name: p.name || '',
  description: p.description || '',
  discountType: p.discountType,
  discountValue: String(Math.round(Number(p.discountValue))),
  minOrderValue: Number(p.minOrderValue) > 0 ? String(Math.round(p.minOrderValue)) : '',
  maxDiscountAmount: p.maxDiscountAmount ? String(Math.round(p.maxDiscountAmount)) : '',
  usageLimit: p.usageLimit ? String(p.usageLimit) : '',
  usedCount: p.usedCount || 0,
  startDate: toInputDateTime(p.startDate),
  endDate: toInputDateTime(p.endDate),
  productIds
});

export const toRequest = (form, kind, openedAt) => {
  const voucher = kind === 'ORDER';
  const percent = form.discountType === 'PERCENT';
  return {
    type: KIND[kind].type,
    name: form.name.trim(),
    description: form.description.trim() || null,
    discountType: form.discountType,
    discountValue: Number(form.discountValue),
    minOrderValue: voucher ? Number(form.minOrderValue) : 0,
    maxDiscountAmount: voucher && percent && form.maxDiscountAmount ? Number(form.maxDiscountAmount) : null,
    usageLimit: voucher ? Number(form.usageLimit) : null,
    productIds: voucher ? [] : form.productIds.map(Number),
    startDate: form.startDate,
    endDate: form.endDate,
    openedAt
  };
};

export const toAdjustRequest = (form) => ({ endDate: form.endDate, usageLimit: form.usageLimit ? Number(form.usageLimit) : null });

function checkUsage(form, errors) {
  if (!form.usageLimit) errors.usageLimit = 'Vui lòng nhập giới hạn lượt dùng.';
  else if (Number(form.usageLimit) < Math.max(1, form.usedCount))
    errors.usageLimit =
      form.usedCount > 0 ? `Không được nhỏ hơn số lượt đã dùng (${form.usedCount}).` : 'Giới hạn lượt dùng phải từ 1 trở lên.';
}

export function validateAdjust(form, kind, initial) {
  const errors = {};
  if (!form.endDate) errors.endDate = 'Vui lòng chọn thời gian kết thúc.';
  else if (form.endDate < initial.endDate) errors.endDate = 'Chỉ được gia hạn, thời gian kết thúc mới phải sau thời gian cũ.';
  if (kind === 'ORDER') checkUsage(form, errors);
  return errors;
}

export function validatePromotion(form, kind, minStart, initialStart) {
  const errors = {};
  const value = Number(form.discountValue);
  const minOrder = Number(form.minOrderValue);
  if (!form.name.trim()) errors.name = 'Vui lòng nhập tên chương trình.';
  if (!form.startDate) errors.startDate = 'Vui lòng chọn thời gian bắt đầu.';
  else if (form.startDate !== initialStart && form.startDate < minStart)
    errors.startDate = 'Bạn không thể đặt thời gian bắt đầu trước thời gian tạo mã.';
  if (!form.endDate) errors.endDate = 'Vui lòng chọn thời gian kết thúc.';
  else if (form.startDate && new Date(form.endDate) <= new Date(form.startDate))
    errors.endDate = 'Thời gian kết thúc phải sau thời gian bắt đầu.';
  else if (form.endDate <= toInputDateTime()) errors.endDate = 'Thời gian kết thúc đã qua, vui lòng chọn lại.';
  if (!form.discountValue) errors.discountValue = 'Vui lòng nhập mức giảm.';
  else if (!(value > 0)) errors.discountValue = 'Mức giảm phải lớn hơn 0.';
  else if (form.discountType === 'PERCENT' && value > 100) errors.discountValue = 'Mức giảm theo phần trăm tối đa là 100%.';
  if (kind === 'ORDER') {
    if (!(minOrder > 0)) errors.minOrderValue = 'Vui lòng nhập giá trị đơn tối thiểu.';
    else if (form.discountType === 'FIXED' && value >= minOrder) errors.discountValue = 'Số tiền giảm phải nhỏ hơn giá trị đơn tối thiểu.';
    if (form.discountType === 'PERCENT' && form.maxDiscountAmount && !(Number(form.maxDiscountAmount) > 0))
      errors.maxDiscountAmount = 'Mức giảm tối đa phải lớn hơn 0.';
    checkUsage(form, errors);
  }
  if (kind === 'PRODUCT' && !form.productIds.length) errors.productIds = 'Vui lòng chọn ít nhất một sản phẩm.';
  return errors;
}

export function busyProducts(others, form) {
  if (!form.startDate || !form.endDate) return {};
  return others
    .filter((p) => overlaps(p, form))
    .reduce((map, p) => {
      p.productIds.map(Number).forEach((id) => {
        map[id] = map[id] || p;
      });
      return map;
    }, {});
}

export const busyLabel = (p) => `“${p.name}” (${formatDateTime(p.startDate)} – ${formatDateTime(p.endDate)})`;
