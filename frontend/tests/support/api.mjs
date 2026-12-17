// Gọi REST API của THORS bằng APIRequestContext của Playwright (giữ cookie JSESSIONID + CSRF)
import { request } from '@playwright/test';
import { config } from './config.mjs';
import { logApi } from './evidence.mjs';

export class Api {
  constructor(ctx) {
    this.who = 'chưa đăng nhập';
    this.ctx = ctx; // APIRequestContext: context.request (dùng chung cookie với trình duyệt) hoặc request.newContext()
  }

  async csrfHeaders() {
    // Spring đổi CSRF token sau khi đăng nhập → lấy mới trước mỗi request ghi
    const res = await this.ctx.get('/api/auth/csrf');
    if (!res.ok()) return {};
    const { headerName, token } = await res.json();
    return headerName ? { [headerName]: token } : {};
  }

  /** Gửi request, trả về { status, body } – không ném lỗi để test tự kiểm tra mã HTTP */
  async send(method, url, data, { rawBody, params } = {}) {
    const headers = { ...(await this.csrfHeaders()) };
    const opts = { method, headers, params };
    if (rawBody !== undefined) {
      opts.data = rawBody;
      headers['Content-Type'] = 'application/json';
    } else if (data !== undefined) {
      opts.data = data;
    }
    const res = await this.ctx.fetch(url, opts);
    const text = await res.text();
    let body = text;
    try {
      body = text ? JSON.parse(text) : null;
    } catch {
      /* giữ dạng text */
    }
    // Ghi lại làm bằng chứng (chỉ request đặt hàng / xem chi tiết đơn)
    logApi({ who: this.who, method, url, params, request: rawBody ?? data, status: res.status(), response: body });
    return { status: res.status(), body };
  }

  get(url, params) {
    return this.send('GET', url, undefined, { params });
  }
  post(url, data, opts) {
    return this.send('POST', url, data, opts);
  }
  put(url, data) {
    return this.send('PUT', url, data);
  }
  patch(url, data) {
    return this.send('PATCH', url, data);
  }
  del(url) {
    return this.send('DELETE', url);
  }

  async login(user) {
    if (!user?.identifier) throw new Error('Thiếu tài khoản trong tests/.env');
    const res = await this.post('/api/auth/login', { identifier: user.identifier, password: user.password });
    if (res.status !== 200) throw new Error(`Đăng nhập ${user.identifier} thất bại: HTTP ${res.status} ${JSON.stringify(res.body)}`);
    this.who = user.identifier;
    return this;
  }

  async logout() {
    await this.post('/api/auth/logout');
  }
}

/** Tạo một phiên API riêng (không dính trình duyệt) và đăng nhập nếu có user */
export async function newApi(user) {
  const ctx = await request.newContext({ baseURL: config.baseURL });
  const api = new Api(ctx);
  if (user) await api.login(user);
  return api;
}

/** Phiên API dùng chung cookie với trang → đăng nhập ở đây là trình duyệt cũng đăng nhập luôn */
export function pageApi(page) {
  return new Api(page.context().request);
}
