// Thư viện dùng chung cho system test (run-st-*.mjs): chạy trên giao diện thật (Vite dev server đang chạy)
// với backend và database thật. Tài khoản đọc từ tests/.env.system (không commit).
import { readFileSync, mkdirSync, writeFileSync } from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { chromium } from 'playwright';

const here = path.dirname(fileURLToPath(import.meta.url));

function loadEnv() {
  const file = path.join(here, '.env.system');
  let text;
  try {
    text = readFileSync(file, 'utf8');
  } catch {
    throw new Error(`Thiếu ${file}: tạo file này với các biến ST_* (xem đầu st-lib.mjs).`);
  }
  for (const line of text.split(/\r?\n/)) {
    const m = line.match(/^\s*([A-Z0-9_]+)\s*=\s*(.*)\s*$/);
    if (m && process.env[m[1]] === undefined) process.env[m[1]] = m[2];
  }
}
loadEnv();

const need = (key) => {
  const value = process.env[key];
  if (!value) throw new Error(`Thiếu biến ${key} trong tests/.env.system`);
  return value;
};

export const BASE = process.env.ST_BASE_URL || 'http://localhost:3000';
export const ACCOUNTS = {
  admin: { email: need('ST_ADMIN_EMAIL'), password: need('ST_ADMIN_PASSWORD') },
  owner: { email: need('ST_OWNER_EMAIL'), password: need('ST_OWNER_PASSWORD') },
  family: { email: need('ST_FAMILY_EMAIL'), password: need('ST_FAMILY_PASSWORD') },
  customerA: { email: need('ST_CUSTOMER_A_EMAIL'), password: need('ST_CUSTOMER_A_PASSWORD') },
  customerB: { email: need('ST_CUSTOMER_B_EMAIL'), password: need('ST_CUSTOMER_B_PASSWORD') }
};
export const VARIANT_ID = Number(process.env.ST_VARIANT_ID || 44);
export const PRODUCT_ID = Number(process.env.ST_PRODUCT_ID || 11);
export const OUT = path.join(here, 'st-output');
mkdirSync(OUT, { recursive: true });
// ST_EVIDENCE_DIR: thư mục ảnh bằng chứng của lần chạy (mặc định st-output/evidence)
const EVIDENCE = path.join(OUT, process.env.ST_EVIDENCE_DIR || 'evidence');

export const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
export const today = () => {
  const d = new Date();
  return `${String(d.getDate()).padStart(2, '0')}/${String(d.getMonth() + 1).padStart(2, '0')}/${d.getFullYear()}`;
};

export async function launch() {
  return chromium.launch({ channel: 'chrome', headless: !process.env.ST_HEADED });
}

// ---------------------------------------------------------------- Ảnh bằng chứng
// Mọi trang mở bằng newPage được ghi lại thời điểm dùng gần nhất. Khi một test case chạy, ảnh bằng chứng
// được chụp: (1) ngay trước khi một phiên bị đóng giữa chừng, (2) các trang còn mở đã dùng trong case lúc case xong.
const allPages = new Set();
let running = null; // { id, started, shots: [] }

async function evidenceShot(page) {
  if (!running || page.isClosed() || (page.__lastUsed ?? 0) < running.started) return;
  if (running.shots.some((s) => s.page === page && s.at >= (page.__lastUsed ?? 0))) return;
  mkdirSync(EVIDENCE, { recursive: true });
  const file = path.join(EVIDENCE, `${running.id}-${running.shots.length + 1}.png`);
  await page.screenshot({ path: file }).catch(() => {});
  running.shots.push({ page, file, at: Date.now() });
}

/** Một phiên trình duyệt riêng (cookie riêng) cho một người dùng. */
export async function newPage(browser) {
  const context = await browser.newContext({ viewport: { width: 1440, height: 900 }, locale: 'vi-VN' });
  context.setDefaultTimeout(15000);
  const page = await context.newPage();
  // "Đã dùng" = có điều hướng, có click/gõ phím, hoặc gửi request ghi dữ liệu. Không tính các request GET
  // định kỳ (chuông thông báo, chat...) để trang chỉ mở nền không bị chụp nhầm vào bằng chứng của case khác.
  const touch = () => (page.__lastUsed = Date.now());
  touch();
  page.on('framenavigated', (f) => f === page.mainFrame() && touch());
  page.on('request', (r) => r.method() !== 'GET' && touch());
  await page.exposeFunction('__stTouch', touch);
  await page.addInitScript(() => {
    for (const ev of ['click', 'keydown', 'change']) document.addEventListener(ev, () => window.__stTouch?.(), true);
  });
  allPages.add(page);
  const close = context.close.bind(context);
  context.close = async (...args) => {
    await settle(page, 300).catch(() => {});
    await evidenceShot(page);
    allPages.delete(page);
    return close(...args);
  };
  return page;
}

export async function openLogin(page) {
  await page.goto(`${BASE}/login`);
  await page.getByLabel('Email').waitFor();
}

export async function fillLogin(page, acc) {
  await page.getByLabel('Email').fill(acc.email);
  await page.getByLabel('Mật khẩu', { exact: true }).fill(acc.password);
  await page.getByRole('button', { name: 'Đăng nhập', exact: true }).click();
}

/** Đăng nhập qua giao diện, chờ rời trang /login và trang đích ổn định. */
export async function uiLogin(page, acc) {
  await openLogin(page);
  await fillLogin(page, acc);
  await page.waitForURL((u) => !u.pathname.startsWith('/login'), { timeout: 20000 });
  await settle(page);
}

export async function settle(page, ms = 800) {
  await page.waitForLoadState('networkidle', { timeout: 15000 }).catch(() => {});
  await page.waitForTimeout(ms);
}

/** Gọi API trong phiên của trang (dùng cookie + CSRF của phiên đó). Trả { status, data }. */
export async function api(page, method, url, body) {
  if (!page.url().startsWith(BASE)) await page.goto(`${BASE}/login`);
  return page.evaluate(
    async ({ method, url, body }) => {
      const headers = { Accept: 'application/json' };
      if (!['GET', 'HEAD'].includes(method)) {
        const csrf = await fetch('/api/auth/csrf', { credentials: 'same-origin' }).then((r) => r.json());
        headers[csrf.headerName] = csrf.token;
      }
      if (body !== undefined) headers['Content-Type'] = 'application/json';
      const res = await fetch('/api' + url, {
        method,
        credentials: 'same-origin',
        headers,
        body: body === undefined ? undefined : JSON.stringify(body)
      });
      const text = await res.text();
      let data = text;
      try {
        data = JSON.parse(text);
      } catch {}
      return { status: res.status, data };
    },
    { method, url, body }
  );
}

/** Đăng nhập bằng API (dùng cho bước chuẩn bị / dọn dẹp, không phải bước đang kiểm thử). */
export async function apiLogin(page, acc) {
  const res = await api(page, 'POST', '/auth/login', { identifier: acc.email, password: acc.password });
  if (res.status >= 300) throw new Error(`Đăng nhập API thất bại (${acc.email}): ${res.status} ${JSON.stringify(res.data)}`);
  return res.data;
}

export function check(condition, message) {
  if (!condition) throw new Error(message);
}

/** Chờ một đoạn chữ xuất hiện trên trang. */
export async function seeText(page, text, opts = {}) {
  await page.getByText(text, { exact: false, ...opts }).first().waitFor({ state: 'visible', timeout: opts.timeout ?? 15000 });
}

/** Tồn kho hiện tại của một biến thể (API cửa hàng công khai). */
export async function variantStock(page, productId = PRODUCT_ID, variantId = VARIANT_ID) {
  const res = await api(page, 'GET', `/shop/products/${productId}`);
  const v = (res.data.variants || res.data.details || []).find((x) => (x.id ?? x.detailId) === variantId);
  return v ? (v.stock ?? v.stockQuantity ?? v.availableQuantity) : null;
}

/**
 * Tạo đơn của khách (bước chuẩn bị) qua API checkout, mua ngay 1 sản phẩm, địa chỉ mặc định của khách.
 * page phải đang đăng nhập bằng khách.
 */
export async function createOrder(page, paymentMethod = 'COD') {
  const addresses = await api(page, 'GET', '/addresses');
  const list = Array.isArray(addresses.data) ? addresses.data : addresses.data?.items || [];
  const address = list.find((a) => a.isDefault) ?? list[0];
  if (!address) throw new Error('Khách chưa có địa chỉ giao hàng để tạo đơn test.');
  const res = await api(page, 'POST', '/checkout', {
    shippingAddressId: address.id ?? address.addressId,
    paymentMethod,
    requestId: `st-${Date.now()}-${Math.random().toString(36).slice(2)}`,
    items: [{ productVariantId: VARIANT_ID, quantity: 1 }]
  });
  if (res.status >= 300) throw new Error(`Tạo đơn test thất bại: ${res.status} ${JSON.stringify(res.data)}`);
  return res.data; // { id, orderNumber, totalAmount, ... }
}

export async function changeStatus(page, orderId, status, extra = {}) {
  const q = new URLSearchParams({ status, ...extra }).toString();
  const res = await api(page, 'POST', `/orders/${orderId}/status?${q}`);
  if (res.status >= 300) throw new Error(`Đổi trạng thái ${status} thất bại: ${res.status} ${JSON.stringify(res.data)}`);
  return res.data;
}

export async function orderDetail(page, orderId) {
  return (await api(page, 'GET', `/orders/${orderId}`)).data;
}

export async function notifications(page, size = 20) {
  const res = await api(page, 'GET', `/notifications?page=0&size=${size}`);
  return res.data?.items ?? [];
}

export async function unreadCount(page) {
  return (await api(page, 'GET', '/notifications/unread-count')).data?.count ?? 0;
}

/** Chờ tới khi điều kiện (async) đúng, tối đa timeout ms. */
export async function waitFor(fn, timeout = 15000, every = 1000) {
  const end = Date.now() + timeout;
  let last;
  while (Date.now() < end) {
    last = await fn();
    if (last) return last;
    await sleep(every);
  }
  return last;
}

/** Ảnh PNG thật (chụp một vùng của trang) để upload: backend kiểm tra nội dung ảnh. */
export async function pngFile(page, name = 'st-image.png') {
  return { name, mimeType: 'image/png', buffer: await page.screenshot({ clip: { x: 0, y: 0, width: 240, height: 240 } }) };
}

/**
 * Bộ ghi kết quả. tc(id, fn): chạy một test case, ghi Passed / Failed (kèm lỗi + ảnh chụp lúc lỗi).
 * skip(id, reason): ghi N/A hoặc Pending có lý do.
 */
export function recorder(suite) {
  const results = [];
  const pages = new Set();
  return {
    track(page) {
      pages.add(page);
      return page;
    },
    async tc(id, fn) {
      // ST_ONLY=ST-ACC-03,ST-ACC-04: chỉ chạy lại các case này
      const only = process.env.ST_ONLY?.split(',').map((s) => s.trim()).filter(Boolean);
      if (only?.length && !only.includes(id)) return;
      const started = Date.now();
      running = { id, started, shots: [] };
      const evidence = async () => {
        for (const p of allPages) await evidenceShot(p);
        const files = running.shots.map((s) => s.file);
        running = null;
        return files;
      };
      try {
        await fn();
        results.push({ id, result: 'Passed', ms: Date.now() - started, evidence: await evidence() });
        console.log(`PASS ${id}`);
      } catch (e) {
        // Test chỉ chạy được một phần (bước sau cần cho phép riêng): ghi Pending kèm lý do
        if (String(e?.message).startsWith('PARTIAL:')) {
          results.push({ id, result: 'Pending', reason: e.message.slice(8).trim(), evidence: await evidence() });
          console.log(`PENDING ${id}: ${e.message}`);
          return;
        }
        await evidence();
        const shot = [];
        let i = 0;
        for (const p of pages) {
          if (p.isClosed()) continue;
          const file = path.join(OUT, `${id}-${i++}.png`);
          await p.screenshot({ path: file, fullPage: true }).catch(() => {});
          shot.push(file);
        }
        results.push({ id, result: 'Failed', error: String(e?.message ?? e).split('\n').slice(0, 6).join(' | '), shots: shot });
        console.log(`FAIL ${id}: ${String(e?.message ?? e).split('\n')[0]}`);
      }
    },
    skip(id, result, reason) {
      results.push({ id, result, reason });
      console.log(`${result.toUpperCase()} ${id}: ${reason}`);
    },
    save(extra = {}) {
      const file = path.join(OUT, `${suite}.json`);
      writeFileSync(file, JSON.stringify({ suite, date: today(), at: new Date().toISOString(), results, ...extra }, null, 2));
      const count = (r) => results.filter((x) => x.result === r).length;
      console.log(`\n${suite}: Passed ${count('Passed')}, Failed ${count('Failed')}, other ${results.length - count('Passed') - count('Failed')} -> ${file}`);
      return results;
    }
  };
}
