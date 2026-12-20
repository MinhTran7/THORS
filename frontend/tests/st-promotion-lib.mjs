// Hàm dùng chung cho system test khuyến mãi (Product Discount, Online Voucher).
import { BASE, api, check, settle } from './st-lib.mjs';

const pad = (n) => String(n).padStart(2, '0');
const day = (days) => {
  const d = new Date();
  d.setDate(d.getDate() + days);
  return d;
};
/** Giá trị ô ngày giờ (giờ máy) của hôm nay + days; không truyền time thì lấy giờ hiện tại. */
export const at = (days, time) => {
  const d = day(days);
  return `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())}T${time ?? `${pad(d.getHours())}:${pad(d.getMinutes())}`}`;
};
/** dd/mm/yyyy của giá trị ô ngày giờ */
export const dmy = (input) => input.slice(0, 10).split('-').reverse().join('/');
const now = new Date();
export const stamp = `${pad(now.getHours())}${pad(now.getMinutes())}${pad(now.getSeconds())} ${pad(now.getDate())}${pad(now.getMonth() + 1)}`;

export async function listPromotions(owner) {
  const { status, data } = await api(owner, 'GET', '/promotions');
  check(status === 200, `Không lấy được danh sách khuyến mãi: ${status}`);
  return Array.isArray(data) ? data : (data?.content ?? data?.data ?? []);
}
export const findPromotion = async (owner, name) => (await listPromotions(owner)).find((p) => p.name === name);

/** Bấm nút lưu rồi chờ sang trang đích; hiện thông báo lỗi góc trên thì báo lỗi đó. */
export async function submitTo(page, label, urlPattern) {
  await page.getByRole('button', { name: new RegExp(`${label}$`) }).click();
  const toast = page.locator('.MuiSnackbar-root [role="alert"]').first();
  const result = await Promise.race([
    page.waitForURL(urlPattern, { timeout: 30000 }).then(() => 'ok'),
    toast.waitFor({ timeout: 30000 }).then(async () => `Lỗi: ${await toast.innerText()}`)
  ]).catch((e) => `Không chuyển trang: ${e.message.split('\n')[0]}`);
  check(result === 'ok', `Bấm "${label}": ${result}`);
  await settle(page);
}

/** Mở trang danh sách, lọc theo tên, trả về dòng cần tìm. */
export async function openRow(page, path, name) {
  await page.goto(`${BASE}${path}`);
  await page.getByPlaceholder('Tìm theo tên khuyến mãi...').fill(name);
  const row = page.getByRole('link', { name: `Xem chi tiết ${name}`, exact: true });
  await row.waitFor();
  return row;
}

export async function chooseMenu(page, row, item) {
  await row.getByRole('button', { name: 'Tùy chọn khác' }).click();
  await page.getByRole('menuitem', { name: item }).click();
}
export const dialog = (page, title) => page.getByRole('dialog').filter({ hasText: title });
export async function confirm(page, title) {
  const d = dialog(page, title);
  await d.getByRole('button', { name: 'Xác nhận' }).click();
  await d.waitFor({ state: 'hidden', timeout: 30000 });
}

export async function openAddForm(page, path, button) {
  await page.goto(`${BASE}${path}`);
  await page.getByRole('button', { name: button }).click();
  await page.waitForURL(`**${path}/add`);
  await settle(page);
}
export async function fillGeneral(page, { name, start, end }) {
  if (name !== undefined) await page.getByLabel('Tên chương trình').fill(name);
  if (start !== undefined) await page.getByLabel('Bắt đầu', { exact: true }).fill(start);
  if (end !== undefined) await page.getByLabel('Kết thúc', { exact: true }).fill(end);
}

/** Dọn dẹp: xóa khuyến mãi test sắp diễn ra, kết thúc sớm khuyến mãi test còn chạy. */
export async function cleanPromotions(owner, names) {
  for (const p of (await listPromotions(owner)).filter((x) => names.has(x.name))) {
    if (p.canDelete) console.log(`Dọn dẹp: xóa "${p.name}" -> ${(await api(owner, 'DELETE', `/promotions/${p.promotionId}`)).status}`);
    else if (p.canEndEarly) console.log(`Dọn dẹp: kết thúc "${p.name}" -> ${(await api(owner, 'POST', `/promotions/${p.promotionId}/end`)).status}`);
  }
}
