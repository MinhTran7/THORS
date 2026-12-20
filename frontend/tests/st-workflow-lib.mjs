// Hàm dùng chung cho system test theo workflow (In-Store Sales, Product Discount, Online Voucher, Delivery Address).
import { mkdirSync } from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import { chromium } from 'playwright';
import { BASE, OUT, api, check, newPage as openPage, settle } from './st-lib.mjs';

const EVIDENCE = path.join(OUT, process.env.ST_EVIDENCE_DIR || 'evidence');

/** Một trình duyệt, ít tiến trình để nhẹ máy. Dừng sớm nếu máy gần hết RAM. */
export async function launchLight() {
  const freeMb = Math.round(os.freemem() / 1048576);
  check(freeMb > 250, `Máy chỉ còn ${freeMb} MB RAM trống, không mở trình duyệt để tránh treo máy`);
  return chromium.launch({
    channel: 'chrome',
    headless: !process.env.ST_HEADED,
    args: ['--disable-gpu', '--disable-extensions', '--renderer-process-limit=3']
  });
}

/** Phiên trình duyệt riêng; chờ tối đa 45 giây vì máy ít RAM và database ở xa nên có lúc chậm. */
export async function newPage(browser) {
  const page = await openPage(browser);
  page.context().setDefaultTimeout(45000);
  return page;
}

const counts = {};
/** Ảnh bằng chứng giữa case (ảnh cuối case do st-lib tự chụp). */
export async function snap(page, id) {
  mkdirSync(EVIDENCE, { recursive: true });
  counts[id] = (counts[id] ?? 0) + 1;
  await page.waitForTimeout(400); // chờ popup / thông báo hiện rõ
  await page.screenshot({ path: path.join(EVIDENCE, `${id}-0${counts[id]}.png`) });
}

/** Tiền ở trang quản trị: 120.000 đ */
export const money = (v) => `${Number(v || 0).toLocaleString('vi-VN')} đ`;
export const flat = async (locator) => (await locator.innerText()).replace(/\s+/g, ' ').trim();
export const pathOf = (page) => new URL(page.url()).pathname;

/** Chọn biến thể đang bán online, giá từ 100.000, còn min–50 cái, không thuộc khuyến mãi nào đang bật. ownerPage đã đăng nhập Owner. */
export async function pickProduct(ownerPage, min = 4) {
  const inv = await api(ownerPage, 'GET', '/warehouse/inventory?all=true');
  const items = inv.data.items ?? inv.data;
  const promos = (await api(ownerPage, 'GET', '/promotions')).data;
  const busy = new Set(promos.filter((p) => p.status === 'ACTIVE' && p.schedule !== 'ENDED').flatMap((p) => (p.productIds ?? []).map(Number)));
  const ok = items.filter(
    (v) =>
      v.status === 'ACTIVE' && v.product_status === 'ACTIVE' && Number(v.price) >= 100000 && Number(v.price) <= 1000000 &&
      v.available_quantity >= min && v.available_quantity <= 50 && /^TH\d{6,}$/.test(v.barcode || '') && !busy.has(Number(v.product_id))
  );
  for (const v of ok) {
    const shop = (await api(ownerPage, 'GET', `/shop/products/${v.product_id}`)).data;
    const s = (shop?.variants ?? []).find((x) => Number(x.detailId) === Number(v.detail_id));
    if (!s || Number(s.stock) < min) continue;
    return {
      id: Number(v.product_id), variantId: Number(v.detail_id), name: v.product_name, color: v.color, size: v.size,
      code: v.barcode, price: Number(v.price), available: Number(v.available_quantity)
    };
  }
  throw new Error('Không có sản phẩm phù hợp để test');
}

/** Trang sản phẩm -> chọn size, màu, số lượng -> "Mua ngay" -> trang đặt hàng. */
export async function buyNow(page, p, qty = 1) {
  await page.goto(`${BASE}/shop/products/${p.id}`);
  await page.getByRole('button', { name: 'Mua ngay' }).waitFor();
  if (p.size) await page.getByRole('button', { name: p.size, exact: true }).first().click();
  if (p.color) await page.getByRole('radio', { name: p.color, exact: true }).click();
  for (let i = 1; i < qty; i++) await page.getByRole('button', { name: '+', exact: true }).click();
  await page.getByRole('button', { name: 'Mua ngay' }).click();
  await page.waitForURL((u) => u.pathname === '/checkout');
  await page.getByRole('button', { name: 'Thay đổi' }).waitFor();
  await settle(page);
}

/** Khung "Địa chỉ nhận hàng" ở trang đặt hàng. */
export const deliveryBox = (page) => page.getByText('Địa chỉ nhận hàng', { exact: true }).first().locator('xpath=ancestor::div[contains(@class,"MuiCard-root")][1]');
