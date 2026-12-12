import { useEffect } from 'react';

/** Mỗi thông báo lỗi ở các màn hình đăng nhập / đăng ký / xác minh chỉ hiện 5 giây rồi tự ẩn. */
export const ERROR_MS = 5000;

/** Có `value` (câu lỗi) thì sau `ms` mili giây gọi `clear()` để ẩn nó. Lỗi mới thay lỗi cũ thì đếm lại từ đầu. */
export function useAutoClear(value, clear, ms = ERROR_MS) {
  useEffect(() => {
    if (!value) return undefined;
    const timer = setTimeout(clear, ms);
    return () => clearTimeout(timer);
    // chỉ đếm lại khi câu lỗi đổi
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [value, ms]);
}
