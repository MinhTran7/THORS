// Hóa đơn đã thanh toán xong chưa
export const isPaid = (sale) => sale.orderStatus === 'COMPLETED';
// Nội dung chuyển khoản theo mã hóa đơn (tối đa 25 ký tự)
export const transferMemo = (orderNumber) => `DH ${orderNumber.replace(/[^a-zA-Z0-9]/g, '')}`.slice(0, 25);

// Sản phẩm/biến thể còn kinh doanh không
export const isActive = (item) => String(item?.status ?? '').toUpperCase() === 'ACTIVE';
// Tên hiển thị của một dòng hàng: tên · màu · size
export const lineLabel = (line) => `${line.name} · ${line.color} · ${line.size}`;

// Chuẩn hóa mã vạch: bỏ khoảng trắng, viết hoa
export const normalizeCode = (value) =>
  String(value ?? '')
    .replace(/\s+/g, '')
    .toUpperCase();

// Chuẩn hóa chữ để tìm kiếm: chữ thường, bỏ dấu
export const searchText = (value) =>
  String(value ?? '')
    .toLowerCase()
    .normalize('NFD')
    .replace(/[̀-ͯ]/g, '')
    .replace(/đ/g, 'd');

// Phương thức có phải tiền mặt không
export const isCashMethod = (method) => method === 'CASH';

// Định dạng tiền: 120.000 đ
export const money = (value) => `${Number(value || 0).toLocaleString('vi-VN')} đ`;

// Định dạng ô nhập số tiền khi gõ: 120000 -> 120.000
export const formatNumberInput = (val) => {
  const digits = String(val ?? '')
    .replace(/\D/g, '')
    .slice(0, 12);
  return digits ? Number(digits).toLocaleString('vi-VN') : '';
};

// Lọc ô nhập %: chỉ giữ số, một dấu thập phân (gõ "," hay "." đều được), tối đa 3 chữ số nguyên và 2 chữ số lẻ;
// bỏ số 0 thừa ở đầu (099 -> 99, 00 -> 0, ,5 -> 0,5)
export const cleanPercentInput = (raw) => {
  const [whole, ...rest] = String(raw ?? '')
    .replace(/,/g, '.')
    .replace(/[^\d.]/g, '')
    .split('.');
  const trimmed = whole.replace(/^0+(?=\d)/, '');
  const digits = (trimmed || (rest.length ? '0' : '')).slice(0, 3);
  return rest.length ? `${digits}.${rest.join('').slice(0, 2)}` : digits;
};

// Hiện số % theo kiểu Việt Nam: 2.5 -> 2,5
export const percentText = (value) => String(value ?? '').replace('.', ',');

// Đọc lại số từ ô nhập đã định dạng
const parseNumberInput = (val) => Number(String(val || '').replace(/\D/g, '')) || 0;

// Số tiền giảm theo VNĐ hoặc %, không vượt tổng tiền hàng
export const discountAmount = (type, value, subtotal) => {
  const number = Math.max(0, Number(value) || 0);
  return type === 'percent' ? Math.round((subtotal * Math.min(100, number)) / 100) : Math.min(subtotal, Math.round(number));
};

// Lỗi của mức giảm so với tổng tiền hàng (rỗng nếu hợp lệ); maxPercent là mức giảm tối đa của thành viên gia đình
export const discountError = (type, value, subtotal, maxPercent = null) => {
  const number = Math.max(0, Number(value) || 0);
  if (!number) return '';
  if (type === 'percent' && number > 100) return 'Giảm giá theo % không được vượt quá 100%.';
  if (type === 'amount' && number > subtotal) return 'Giảm giá lớn hơn tổng tiền hàng, vui lòng sửa lại.';
  if (maxPercent != null && discountAmount(type, number, subtotal) * 100 > subtotal * maxPercent)
    return `Thành viên gia đình chỉ được giảm tối đa ${maxPercent}% tổng tiền hàng.`;
  return '';
};

// Tính tiền hàng, giảm giá, tổng phải trả, tiền khách đưa và tiền thối
export function saleTotals(order) {
  const subtotal = order.cart.reduce((sum, line) => sum + line.price * line.quantity, 0);
  const discount = discountAmount(order.discountType, order.discount, subtotal);
  const total = subtotal - discount;
  const paid = parseNumberInput(order.customerPaid);
  const change = order.customerPaid === '' ? 0 : Math.max(0, paid - total);
  return { subtotal, discount, total, paid, change };
}

// Thêm số 0 phía trước: 5 -> 05
const pad = (n) => String(n).padStart(2, '0');

// Tách thời gian thành ngày (dd/mm/yyyy) và giờ (hh:mm)
export function splitDateTime(value) {
  if (!value) return { date: '—', time: '' };
  const d = new Date(value);
  return {
    date: `${pad(d.getDate())}/${pad(d.getMonth() + 1)}/${d.getFullYear()}`,
    time: `${pad(d.getHours())}:${pad(d.getMinutes())}`
  };
}

// Thời gian dạng dd/mm/yyyy hh:mm
export const formatDateTime = (value) => {
  const { date, time } = splitDateTime(value);
  return time ? `${date} ${time}` : date;
};

// Sinh mã ngẫu nhiên cho yêu cầu thanh toán / hóa đơn chờ
export const newRequestId = () => Array.from(crypto.getRandomValues(new Uint8Array(16)), (b) => b.toString(16).padStart(2, '0')).join('');
