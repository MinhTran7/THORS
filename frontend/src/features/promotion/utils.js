import { KIND } from './constants';

// Loại của khuyến mãi: ORDER (mã giảm giá) hoặc PRODUCT
export const kindOf = (p) => (p?.type === KIND.ORDER.type ? 'ORDER' : 'PRODUCT');

// Lấy mảng dữ liệu từ các kiểu trả về khác nhau của API
export const rowsOf = (res) => (Array.isArray(res) ? res : (res?.content ?? res?.data ?? []));
// Đang bật
export const isActive = (item) => item.status === 'ACTIVE';
// Đang bật và chưa kết thúc
export const isRunning = (p) => p.schedule !== 'ENDED' && isActive(p);
// Id và tên của sản phẩm
export const productIdOf = (product) => Number(product.productId);
export const productNameOf = (product) => product.productName || 'Sản phẩm chưa có tên';

// Định dạng tiền: 120.000 đ
export const money = (value) => `${Number(value || 0).toLocaleString('vi-VN')} đ`;

// Mức giảm: 10% hoặc 20.000 đ
export const discountText = (p) =>
  p.discountType === 'PERCENT' ? `${Number(p.discountValue).toLocaleString('vi-VN')}%` : money(p.discountValue);

// Mức giảm tối đa của mã giảm theo %
export const capText = (p) => (p.discountType === 'PERCENT' && p.maxDiscountAmount ? `Tối đa ${money(p.maxDiscountAmount)}` : '');

// Khoảng giá: 100.000 – 200.000 đ
export const priceRange = ({ minPrice, maxPrice }) => {
  if (minPrice == null && maxPrice == null) return 'Chưa có giá';
  if (minPrice == null || maxPrice == null || Number(minPrice) === Number(maxPrice)) return money(minPrice ?? maxPrice);
  return `${Number(minPrice).toLocaleString('vi-VN')} – ${money(maxPrice)}`;
};

// Giá sau giảm, thấp nhất là 0
export const salePrice = (price, discountType, discountValue) => {
  const value = Number(price);
  const discount = discountType === 'PERCENT' ? Math.round((value * Number(discountValue)) / 100) : Number(discountValue);
  return Math.max(0, value - discount);
};

// Cảnh báo giá sau giảm của một sản phẩm (so từng biến thể): 0 đ > thấp hơn giá nhập > bằng giá nhập
export const priceWarning = (product, discountType, discountValue) => {
  if (!(Number(discountValue) > 0) || product.minPrice == null) return '';
  if (Number(product.minPrice) > 0 && salePrice(product.minPrice, discountType, discountValue) <= 0) return 'Giá bán 0đ';
  const gaps = (product.variantCosts || [])
    .filter((v) => v.price != null && v.cost != null)
    .map((v) => salePrice(v.price, discountType, discountValue) - Number(v.cost));
  if (gaps.some((gap) => gap < 0)) return 'Thấp hơn giá nhập';
  if (gaps.some((gap) => gap === 0)) return 'Bằng giá nhập';
  return '';
};
// Mã giảm giá 100% có thể làm đơn còn 0 đ: khi không có mức giảm tối đa hoặc mức giảm tối đa >= đơn tối thiểu
export const isFreeOrderVoucher = (form) =>
  form.discountType === 'PERCENT' &&
  Number(form.discountValue) >= 100 &&
  (!form.maxDiscountAmount || Number(form.maxDiscountAmount) >= Number(form.minOrderValue));

// Ô nhập %: chỉ giữ số và tối đa 2 chữ số thập phân (gõ dấu , hoặc .): "12,5" -> "12.5"
export const toPercentInput = (text) => {
  const [whole, ...rest] = text
    .replace(/,/g, '.')
    .replace(/[^\d.]/g, '')
    .split('.');
  return rest.length ? `${whole.slice(0, 3)}.${rest.join('').slice(0, 2)}` : whole.slice(0, 3);
};

// Các sản phẩm đã chọn bị giảm còn 0 đ (để hỏi lại trước khi lưu)
export const freeProducts = (products, form) =>
  Number(form.discountValue) > 0
    ? products.filter(
        (p) =>
          form.productIds.includes(productIdOf(p)) &&
          Number(p.minPrice) > 0 &&
          salePrice(p.minPrice, form.discountType, form.discountValue) <= 0
      )
    : [];

// Thêm số 0 phía trước: 5 -> 05
const pad = (n) => String(n).padStart(2, '0');
// Đổi sang Date, không hợp lệ thì null
const toDate = (value) => {
  const d = value ? new Date(value) : null;
  return d && !Number.isNaN(d.getTime()) ? d : null;
};

// Ngày dd/mm/yyyy
export const formatDate = (value) => {
  const d = toDate(value);
  return d ? `${pad(d.getDate())}/${pad(d.getMonth() + 1)}/${d.getFullYear()}` : '—';
};

// Giờ hh:mm
export const formatTime = (value) => {
  const d = toDate(value);
  return d ? `${pad(d.getHours())}:${pad(d.getMinutes())}` : '—';
};

// Ngày giờ dd/mm/yyyy hh:mm
export const formatDateTime = (value) => (toDate(value) ? `${formatDate(value)} ${formatTime(value)}` : '—');

// Giá trị cho ô chọn ngày giờ (giờ máy người dùng)
export const toInputDateTime = (value = new Date()) => {
  const d = toDate(value);
  if (!d) return '';
  d.setMinutes(d.getMinutes() - d.getTimezoneOffset());
  return d.toISOString().slice(0, 16);
};

// Hai khuyến mãi có giao nhau về thời gian không
export const overlaps = (a, b) => new Date(a.startDate) < new Date(b.endDate) && new Date(a.endDate) > new Date(b.startDate);

// Lý do không sửa được khuyến mãi
export const editBlockedMessage = (p) =>
  p.schedule === 'ENDED' ? 'Khuyến mãi đã kết thúc nên không thể chỉnh sửa.' : 'Khuyến mãi này hiện không thể chỉnh sửa.';

// Lý do không bật / tắt được khuyến mãi
export const toggleBlockedMessage = (p) => {
  if (p.schedule === 'ENDED') return 'Khuyến mãi đã kết thúc nên không thể bật hoặc tắt.';
  if (isActive(p)) return 'Khuyến mãi đang diễn ra nên không thể tắt. Dùng "Kết thúc sớm" nếu cần dừng ngay.';
  return 'Không thể thay đổi trạng thái khuyến mãi này.';
};

// Khuyến mãi đã lưu -> giá trị form sửa
export const toForm = (p, productIds) => ({
  name: p.name || '',
  description: p.description || '',
  discountType: p.discountType,
  discountValue: String(p.discountType === 'PERCENT' ? Number(p.discountValue) : Math.round(Number(p.discountValue))),
  minOrderValue: Number(p.minOrderValue) > 0 ? String(Math.round(p.minOrderValue)) : '',
  maxDiscountAmount: p.maxDiscountAmount ? String(Math.round(p.maxDiscountAmount)) : '',
  usageLimit: p.usageLimit ? String(p.usageLimit) : '',
  usedCount: p.usedCount || 0,
  startDate: toInputDateTime(p.startDate),
  endDate: toInputDateTime(p.endDate),
  productIds
});

// Giá trị form -> dữ liệu gửi lên server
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

// Giá trị form -> dữ liệu gia hạn khuyến mãi đang chạy
export const toAdjustRequest = (form) => ({ endDate: form.endDate, usageLimit: form.usageLimit ? Number(form.usageLimit) : null });

// Giới hạn lượt dùng bắt buộc và không nhỏ hơn số lượt đã dùng
function checkUsage(form, errors) {
  if (!form.usageLimit) errors.usageLimit = 'Vui lòng nhập giới hạn lượt dùng.';
  else if (Number(form.usageLimit) < Math.max(1, form.usedCount))
    errors.usageLimit =
      form.usedCount > 0 ? `Không được nhỏ hơn số lượt đã dùng (${form.usedCount}).` : 'Giới hạn lượt dùng phải từ 1 trở lên.';
}

// Kiểm tra form gia hạn
export function validateAdjust(form, kind, initial) {
  const errors = {};
  if (!form.endDate) errors.endDate = 'Vui lòng chọn thời gian kết thúc.';
  else if (form.endDate < initial.endDate) errors.endDate = 'Chỉ được gia hạn, thời gian kết thúc mới phải sau thời gian cũ.';
  if (kind === 'ORDER') checkUsage(form, errors);
  return errors;
}

// Kiểm tra form khuyến mãi, trả về lỗi theo từng ô (giống kiểm tra ở server)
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

// Sản phẩm đang thuộc khuyến mãi khác trùng thời gian: id sản phẩm -> khuyến mãi đó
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

// Mô tả khuyến mãi đang chiếm sản phẩm
export const busyLabel = (p) => `“${p.name}” (${formatDateTime(p.startDate)} – ${formatDateTime(p.endDate)})`;
