// Các thao tác giao diện dùng lại nhiều lần
import { expect } from '@playwright/test';
import { config } from './config.mjs';
import { pageApi } from './api.mjs';

/** Đăng nhập trình duyệt bằng API (nhanh hơn điền form) */
export async function loginAs(page, user) {
  await pageApi(page).login(user);
}

/** Đăng nhập qua form /login (dùng cho ST-PO-01) */
export async function loginByForm(page, user) {
  // Dùng role textbox + exact để không bấm nhầm nút con mắt "Hiện mật khẩu"
  await page.getByRole('textbox', { name: 'Email', exact: true }).fill(user.identifier);
  const password = page.getByRole('textbox', { name: 'Mật khẩu', exact: true });
  await password.fill(user.password);
  await password.press('Enter');
}

export async function openProduct(page, product) {
  await page.goto(`/shop/products/${product.id}`);
  await expect(page.getByRole('button', { name: 'Mua ngay' })).toBeVisible();
}

export async function pickVariant(page, product) {
  if (product.size) await page.getByRole('button', { name: product.size, exact: true }).click();
  if (product.color) await page.getByRole('radio', { name: product.color, exact: true }).click();
}

export async function setProductQty(page, qty) {
  for (let i = 1; i < qty; i++) await page.getByRole('button', { name: '+', exact: true }).click();
}

/** Trang sản phẩm → chọn size/màu → số lượng → Mua ngay → trang /checkout */
export async function buyNow(page, product, qty = 1) {
  await openProduct(page, product);
  await pickVariant(page, product);
  await setProductQty(page, qty);
  await page.getByRole('button', { name: 'Mua ngay' }).click();
  await expect(page).toHaveURL(/\/checkout/);
  await expect(submitButton(page)).toBeVisible();
}

export const submitButton = (page) => page.getByRole('button', { name: /^(Đặt hàng|Đặt hàng & thanh toán|Đang đặt hàng\.\.\.)$/ });

/** Mở hộp "Thêm địa chỉ mới" trên trang Đặt hàng */
export async function openNewAddress(page) {
  await page.getByRole('button', { name: 'Thay đổi' }).click();
  const dialog = page.getByRole('dialog');
  await dialog.getByRole('button', { name: 'Thêm địa chỉ mới' }).click();
  await expect(dialog.getByLabel('Họ tên người nhận')).toBeVisible();
  return dialog;
}

async function pickAutocomplete(page, scope, label, value) {
  const input = scope.getByLabel(label);
  await input.click();
  await input.fill(value);
  await page.getByRole('option', { name: value, exact: true }).first().click();
}

/** Điền form địa chỉ. Truyền null để bỏ qua (bỏ trống) một ô. */
export async function fillAddress(page, dialog, a = {}) {
  const v = {
    name: 'Nguyen Van A',
    phone: '0912345678',
    province: config.province,
    ward: config.ward,
    detail: '12 Lê Lợi',
    ...a
  };
  if (v.name !== null) await dialog.getByLabel('Họ tên người nhận').fill(v.name);
  if (v.phone !== null) await dialog.getByLabel('Số điện thoại').fill(v.phone);
  if (v.province !== null) await pickAutocomplete(page, dialog, 'Tỉnh / Thành phố', v.province);
  if (v.province !== null && v.ward !== null) await pickAutocomplete(page, dialog, 'Phường / Xã', v.ward);
  if (v.detail !== null) await dialog.getByLabel('Địa chỉ cụ thể (số nhà, đường)').fill(v.detail);
}

/** Thêm địa chỉ mới qua hộp thoại và bấm Hoàn thành */
export async function addNewAddress(page, a = {}) {
  const dialog = await openNewAddress(page);
  await fillAddress(page, dialog, a);
  await dialog.getByRole('button', { name: 'Hoàn thành' }).click();
  return dialog;
}

export async function choosePayment(page, method = 'COD') {
  const label = method === 'ONLINE' ? 'Thanh toán trực tuyến (PayOS / VietQR)' : 'Thanh toán khi nhận hàng (COD)';
  await page.getByLabel(label).check();
}

/** Bấm Đặt hàng và chờ trang thành công, trả về response của POST /api/checkout */
export async function placeOrder(page, { expectSuccess = true } = {}) {
  const wait = page.waitForResponse((r) => r.url().includes('/api/checkout') && r.request().method() === 'POST');
  await submitButton(page).click();
  const res = await wait;
  if (expectSuccess) {
    expect(res.status(), await res.text()).toBe(201);
  }
  return res;
}

export async function chooseVoucher(page, name) {
  await page.getByRole('button', { name: /Chọn mã|Đổi mã khác/ }).click();
  const dialog = page.getByRole('dialog').filter({ hasText: 'Chọn mã giảm giá' });
  await expect(dialog).toBeVisible();
  return { dialog, card: dialog.locator('.MuiCard-root').filter({ hasText: name }).first() };
}

/** Bắt mọi hộp alert/confirm (dùng cho test XSS) */
export function trackDialogs(page) {
  const seen = [];
  page.on('dialog', async (d) => {
    seen.push(d.message());
    await d.dismiss();
  });
  return seen;
}
