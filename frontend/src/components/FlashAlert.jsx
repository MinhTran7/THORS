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

export default function FlashAlert({ children, duration = 2000, ...props }) {
  const key = textOf(children);
  const [show, setShow] = useState(() => !readSeen().includes(key));

  useEffect(() => {
    if (!show) return undefined;
    markSeen(key);
    const timer = setTimeout(() => setShow(false), duration);
    return () => clearTimeout(timer);
  }, [show, key, duration]);

  return (
    <Collapse in={show} unmountOnExit>
      <Alert {...props}>{children}</Alert>
    </Collapse>
  );
}
