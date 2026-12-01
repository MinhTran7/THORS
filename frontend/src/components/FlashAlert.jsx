import { useEffect, useState } from 'react';
import { Alert, Collapse } from '@mui/material';

// Thông báo nhắc (dấu !) chỉ hiện ~2 giây rồi ẩn. Đã hiện một lần thì tải lại trang cũng không hiện lại
// (nhớ theo nội dung chữ trong phiên trình duyệt này).
const STORE = 'thors.seenNotices';

const textOf = (node) => {
  if (node == null || typeof node === 'boolean') return '';
  if (Array.isArray(node)) return node.map(textOf).join('');
  if (typeof node === 'object') return textOf(node.props?.children);
  return String(node);
};

const readSeen = () => {
  try {
    return JSON.parse(sessionStorage.getItem(STORE) || '[]');
  } catch {
    return [];
  }
};

const markSeen = (key) => {
  try {
    const seen = readSeen();
    if (!seen.includes(key)) sessionStorage.setItem(STORE, JSON.stringify([...seen, key].slice(-200)));
  } catch {
    // trình duyệt chặn lưu trữ: vẫn ẩn sau 2 giây, chỉ là tải lại sẽ hiện lại
  }
};

/**
 * Thời gian hiện thông báo theo độ dài chữ: ngắn 3 giây, dài hơn thì thêm, tối đa 5 giây.
 * Khoảng 60 ký tự đầu = 3 giây, mỗi 60 ký tự tiếp theo thêm 1 giây.
 */
export const readingTime = (node) => {
  const length = textOf(node).length;
  return Math.min(5000, 3000 + Math.ceil(Math.max(0, length - 60) / 60) * 1000);
};

// Thông báo nhắc (dấu !) chỉ hiện 3–5 giây (theo độ dài) rồi ẩn. Đã hiện một lần thì tải lại trang cũng không hiện lại.
export default function FlashAlert({ children, duration, ...props }) {
  const key = textOf(children);
  const [show, setShow] = useState(() => !readSeen().includes(key));
  const time = duration ?? readingTime(children);

  useEffect(() => {
    if (!show) return undefined;
    markSeen(key);
    const timer = setTimeout(() => setShow(false), time);
    return () => clearTimeout(timer);
  }, [show, key, time]);

  return (
    <Collapse in={show} unmountOnExit>
      <Alert {...props}>{children}</Alert>
    </Collapse>
  );
}

/**
 * Thông báo hiện 3–5 giây (theo độ dài) rồi tự ẩn. Khác FlashAlert: nội dung đổi hoặc mở lại màn hình
 * thì hiện lại (dùng cho cảnh báo / nhắc việc gắn với dữ liệu đang xem).
 */
export function TimedAlert({ children, duration, ...props }) {
  const key = textOf(children);
  const [shownKey, setShownKey] = useState(key);
  const [show, setShow] = useState(true);
  const time = duration ?? readingTime(children);

  // Nội dung đổi thì hiện lại từ đầu
  if (shownKey !== key) {
    setShownKey(key);
    setShow(true);
  }

  useEffect(() => {
    if (!show) return undefined;
    const timer = setTimeout(() => setShow(false), time);
    return () => clearTimeout(timer);
  }, [show, key, time]);

  return (
    <Collapse in={show} unmountOnExit>
      <Alert {...props}>{children}</Alert>
    </Collapse>
  );
}
