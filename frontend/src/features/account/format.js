const LOCALE = 'vi-VN';

// Backend trả LocalDateTime theo UTC, không kèm múi giờ ("2026-10-12T09:42:18").
export function parseUtc(value) {
  if (!value) return null;
  const text = String(value);
  const date = new Date(/([zZ]|[+-]\d\d:?\d\d)$/.test(text) ? text : `${text}Z`);
  return Number.isNaN(date.getTime()) ? null : date;
}

// Chữ cái đầu của hai từ đầu trong tên, hiện khi chưa có ảnh đại diện
export const initials = (name = '') =>
  name
    .trim()
    .split(/\s+/)
    .filter(Boolean)
    .slice(0, 2)
    .map((w) => w[0].toUpperCase())
    .join('') || '?';

export const formatDate = (value) =>
  parseUtc(value)?.toLocaleDateString(LOCALE, { day: '2-digit', month: '2-digit', year: 'numeric' }) ?? '—'; // ngày/tháng/năm: 30/11/2026

export const formatMonthYear = (value) => parseUtc(value)?.toLocaleDateString(LOCALE, { month: 'long', year: 'numeric' }) ?? '—';

export const formatLogDate = (value) =>
  parseUtc(value)?.toLocaleDateString(LOCALE, { day: '2-digit', month: '2-digit', year: 'numeric' }) ?? '—'; // ngày/tháng/năm

// Giờ:phút:giây theo múi giờ của người xem
export const formatTime = (value) =>
  parseUtc(value)?.toLocaleTimeString(LOCALE, { hour: '2-digit', minute: '2-digit', second: '2-digit', hour12: false }) ?? '';

// "Thứ Hai, 30 tháng 11, 2026"
export function formatToday(date = new Date()) {
  const weekday = date.toLocaleDateString(LOCALE, { weekday: 'long' });
  const rest = date.toLocaleDateString(LOCALE, { day: 'numeric', month: 'long', year: 'numeric' });
  return `${weekday}, ${rest}`;
}

// Múi giờ của người xem: số phút lệch về phía đông UTC (Việt Nam = 420)
export const tzOffsetMinutes = () => -new Date().getTimezoneOffset();

// Nhãn múi giờ của người xem, ví dụ "UTC+7"
export function tzLabel() {
  const minutes = tzOffsetMinutes();
  const sign = minutes >= 0 ? '+' : '-';
  const abs = Math.abs(minutes);
  const hours = Math.floor(abs / 60);
  const rest = abs % 60;
  return `UTC${sign}${hours}${rest ? `:${String(rest).padStart(2, '0')}` : ''}`;
}

// Ngày dạng yyyy-MM-dd để gửi cho API
export const toYmd = (date) =>
  `${date.getFullYear()}-${String(date.getMonth() + 1).padStart(2, '0')}-${String(date.getDate()).padStart(2, '0')}`;

// Dự phòng cho mã hành động chưa có nhãn tiếng Việt: "ACCOUNT_LOCK" -> "Account lock".
export const humanize = (code = '') => {
  const text = code.toLowerCase().replace(/_/g, ' ');
  return text.charAt(0).toUpperCase() + text.slice(1);
};