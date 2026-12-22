// Nhớ trang cần quay lại sau khi đăng nhập (vd. /checkout khi khách bấm "Mua ngay" lúc chưa đăng nhập).
// Lưu ở localStorage, có hạn 30 phút, vì:
//  - đi qua trang Google / Facebook rồi quay về, sessionStorage có thể bị trình duyệt xóa;
//  - rẽ sang "Quên mật khẩu" hoặc Google báo lỗi thì URL quay về /login không còn ?returnTo.
const KEY = 'thors:return-to';
const TTL_MS = 30 * 60 * 1000;

export function rememberReturn(path) {
  try {
    localStorage.setItem(KEY, JSON.stringify({ path, at: Date.now() }));
  } catch {
    /* trình duyệt chặn lưu trữ: bỏ qua */
  }
}

export function recallReturn() {
  try {
    const saved = JSON.parse(localStorage.getItem(KEY));
    if (!saved || Date.now() - saved.at > TTL_MS) {
      localStorage.removeItem(KEY);
      return null;
    }
    return saved.path;
  } catch {
    return null;
  }
}

export function forgetReturn() {
  try {
    localStorage.removeItem(KEY);
  } catch {
    /* bỏ qua */
  }
}
