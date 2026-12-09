export const isPaid = (sale) => sale.orderStatus === 'COMPLETED';
export const transferMemo = (orderNumber) => `DH ${orderNumber.replace(/[^a-zA-Z0-9]/g, '')}`.slice(0, 25);

export const isActive = (item) => String(item?.status ?? '').toUpperCase() === 'ACTIVE';
export const lineLabel = (line) => `${line.name} · ${line.color} · ${line.size}`;

export const normalizeCode = (value) =>
  String(value ?? '')
    .replace(/\s+/g, '')
    .toUpperCase();

export const searchText = (value) =>
  String(value ?? '')
    .toLowerCase()
    .normalize('NFD')
    .replace(/[̀-ͯ]/g, '')
    .replace(/đ/g, 'd');

export const isCashMethod = (method) => method === 'CASH';

export const money = (value) => `${Number(value || 0).toLocaleString('vi-VN')} đ`;

export const formatNumberInput = (val) => {
  const digits = String(val ?? '')
    .replace(/\D/g, '')
    .slice(0, 12);
  return digits ? Number(digits).toLocaleString('vi-VN') : '';
};

const parseNumberInput = (val) => Number(String(val || '').replace(/\D/g, '')) || 0;

export const discountAmount = (type, value, subtotal) => {
  const number = Math.max(0, Number(value) || 0);
  return type === 'percent' ? Math.round((subtotal * Math.min(100, number)) / 100) : Math.min(subtotal, Math.round(number));
};

export function saleTotals(order) {
  const subtotal = order.cart.reduce((sum, line) => sum + line.price * line.quantity, 0);
  const discount = discountAmount(order.discountType, order.discount, subtotal);
  const total = subtotal - discount;
  const paid = parseNumberInput(order.customerPaid);
  const change = order.customerPaid === '' ? 0 : Math.max(0, paid - total);
  return { subtotal, discount, total, paid, change };
}

const pad = (n) => String(n).padStart(2, '0');

export function splitDateTime(value) {
  if (!value) return { date: '—', time: '' };
  const d = new Date(value);
  return {
    date: `${pad(d.getDate())}/${pad(d.getMonth() + 1)}/${d.getFullYear()}`,
    time: `${pad(d.getHours())}:${pad(d.getMinutes())}`
  };
}

export const formatDateTime = (value) => {
  const { date, time } = splitDateTime(value);
  return time ? `${date} ${time}` : date;
};

export const newRequestId = () => Array.from(crypto.getRandomValues(new Uint8Array(16)), (b) => b.toString(16).padStart(2, '0')).join('');
