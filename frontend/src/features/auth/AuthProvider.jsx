import { createContext, useContext, useEffect, useState } from 'react';
import { api, post, clearCsrf } from 'services/http';
/**
 * NƠI LƯU "AI ĐANG ĐĂNG NHẬP" cho cả app (React Context).
 * App.jsx bọc toàn bộ ứng dụng trong <AuthProvider>; màn hình nào cần thì gọi useAuth().
 * Đăng nhập thành công, LoginPage gọi setAccount(...) để lưu tài khoản vào đây.
 */
const Context = createContext();
/**
 * Bọc toàn bộ app, giữ "ai đang đăng nhập" cho mọi trang (đọc bằng useAuth()).
 * Lúc mở app hỏi server GET /api/auth/me; nghe sự kiện từ http.js để tự đăng xuất khi hết phiên (401)
 * hoặc bắt đổi mật khẩu.
 *
 * @param children các trang bên trong
 */
export function AuthProvider({ children }) {
  // account: tài khoản đang đăng nhập (null = chưa đăng nhập)
  const [account, setAccountState] = useState(null);
  // signedOut: vừa bấm "Đăng xuất" (khác với hết phiên). Trang cần đăng nhập thấy cờ này thì về trang chủ,
  // không mở trang đăng nhập kèm returnTo = trang đang xem -> đăng nhập lại sẽ vào trang chủ, không quay lại trang cũ.
  const [signedOut, setSignedOut] = useState(false);
  /** Đặt tài khoản đang đăng nhập; có tài khoản mới thì bỏ cờ "vừa đăng xuất". */
  const setAccount = (value) => {
    // Đăng nhập lại (có tài khoản mới) thì bỏ cờ vừa đăng xuất
    if (value && typeof value !== 'function') setSignedOut(false);
    setAccountState(value);
  };
  // loading: đang hỏi server lúc mở app; failure: câu lỗi nếu không hỏi được (không tính 401)
  const [loading, setLoading] = useState(true);
  const [failure, setFailure] = useState('');
  // Hỏi server "phiên hiện tại là ai": GET /api/auth/me (dựa vào cookie JSESSIONID)
  async function reload() {
    try {
      setAccount(await api('/auth/me'));
      setFailure('');
    } catch (e) {
      setAccount(null);
      if (e.status !== 401) setFailure(e.message);
    }
  }
  // Mở app (hoặc F5): hỏi server một lần để biết còn đăng nhập không
  useEffect(() => {
    reload().finally(() => setLoading(false));
  }, []);
  // http.js phát sự kiện 'thors:unauthorized' khi gặp lỗi 401 → xóa tài khoản đang lưu
  useEffect(() => {
    /** Hết phiên (http.js báo thors:unauthorized): xóa tài khoản, coi như chưa đăng nhập. */
    const clear = () => setAccount(null);
    /** Server báo phải đổi mật khẩu (thors:password-change-required): bật cờ passwordChangeRequired. */
    const mustChange = () => setAccount((a) => (a ? { ...a, passwordChangeRequired: true } : a));
    window.addEventListener('thors:unauthorized', clear);
    window.addEventListener('thors:password-change-required', mustChange);
    return () => {
      window.removeEventListener('thors:unauthorized', clear);
      window.removeEventListener('thors:password-change-required', mustChange);
    };
  }, []);
  // Đăng xuất: POST /api/auth/logout, xóa tài khoản và CSRF token đang giữ
  async function logout() {
    await post('/auth/logout');
    setSignedOut(true);
    setAccountState(null);
    clearCsrf();
    // Cờ chỉ dùng cho lần chuyển trang ngay sau khi đăng xuất; sau đó khách mở trang cần đăng nhập thì vẫn
    // được đưa tới trang đăng nhập (và quay lại đúng trang đó) như bình thường
    setTimeout(() => setSignedOut(false), 1500);
  }
  return <Context.Provider value={{ account, setAccount, loading, failure, reload, logout, signedOut }}>{children}</Context.Provider>;
}
// Màn hình gọi useAuth() để lấy { account, setAccount, loading, failure, reload, logout }
export const useAuth = () => useContext(Context);
