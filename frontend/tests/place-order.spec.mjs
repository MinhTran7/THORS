// System Test – Place Order (ST-PO-01..64)
// Mỗi test khớp 1 dòng trong Report-5.3_System Test_FRs, tab "Place Order" (cùng mã, cùng tên tiếng Anh).
// Các nhóm test đi theo Scenario A..K giống các dòng nhóm trong sheet.
// Nhóm "Gửi request giả mạo bằng Postman / DevTools" đã bỏ khỏi sheet nên cũng đã bỏ ở đây (còn trong lịch sử git).
// Chạy: npx playwright test tests/place-order.spec.mjs   (hoặc thêm  -g "ST-PO-03"  để chạy 1 case)
import { test, expect } from '@playwright/test';
import { config } from './support/config.mjs';
import { newApi, pageApi } from './support/api.mjs';
import {
  addToCart,
  getCart,
  hasNotification,
  latestOrder,
  listAddresses,
  listOrders,
  orderCount,
  orderDetail,
  resetCustomer,
  saveAddress,
  validShipping,
  variantOf
} from './support/data.mjs';
import {
  addNewAddress,
  buyNow,
  choosePayment,
  chooseVoucher,
  fillAddress,
  loginAs,
  loginByForm,
  openNewAddress,
  openProduct,
  pickVariant,
  placeOrder,
  submitButton,
  trackDialogs
} from './support/ui.mjs';
import { finishEvidence, snap, startEvidence } from './support/evidence.mjs';

const { users, products, vouchers } = config;
const savedAddr = { name: 'Tran Thi B', phone: '0987654321', province: config.province, ward: config.ward, detail: '5 Kim Mã' };
const NEED_B = 'Cần tài khoản Khách B hợp lệ trong tests/.env (CUSTOMER_B_ID / CUSTOMER_B_PASSWORD)';
const NEED_GIAM50K = 'Chưa tạo mã GIAM50K / chưa điền VOUCHER_GIAM50K trong tests/.env';

let A, B, OWNER; // phiên API của Khách A, Khách B, Owner
let sandal, jacket, shoes; // { detailId, price, stock }

test.beforeAll(async () => {
  A = await newApi(users.A);
  // Khách B dùng cho các case 2 khách (37, 44, 49, 50): đăng nhập lỗi thì skip các case đó, không chặn cả bộ
  B = await newApi(users.B).catch((e) => { console.warn(`[ST-PO] Bỏ qua Khách B: ${e.message}`); return null; });
  OWNER = await newApi(users.OWNER);
  sandal = await variantOf(A, products.sandal);
  jacket = await variantOf(A, products.jacket);
  shoes = await variantOf(A, products.shoes);
});

test.beforeEach(async () => {
  startEvidence();
  // Mỗi test bắt đầu sạch: không đơn đang mở, giỏ trống, không địa chỉ đã lưu
  await resetCustomer(A);
  if (B) await resetCustomer(B);
  sandal = await variantOf(A, products.sandal);
});

// Bằng chứng: chụp màn hình cuối cùng của mỗi test có mở trình duyệt + lưu request/response API
test.afterEach(async ({ page }) => {
  if (page.url() !== 'about:blank') await snap(page, 'Kết quả cuối').catch(() => {});
  await finishEvidence();
});

test.afterAll(async () => {
  await resetCustomer(A).catch(() => {});
  if (B) await resetCustomer(B).catch(() => {});
});

/** Đăng nhập Khách A trên trình duyệt + (tuỳ chọn) có sẵn 1 địa chỉ đã lưu */
async function asCustomerA(page, { withAddress = false } = {}) {
  if (withAddress) await saveAddress(A, savedAddr);
  await loginAs(page, users.A);
}

const checkoutBody = (over = {}) => ({
  shippingAddress: validShipping(),
  paymentMethod: 'COD',
  items: [{ productVariantId: sandal.detailId, quantity: 1 }],
  ...over
});

async function expectNoNewOrder(before) {
  expect(await orderCount(A)).toBe(before);
}

/** Mở form "Thêm địa chỉ mới", điền (fields ghi đè giá trị hợp lệ), bấm Hoàn thành và kiểm lỗi hiện ra */
async function expectAddressError(page, fields, message) {
  await asCustomerA(page);
  const before = await orderCount(A);
  const addrBefore = (await listAddresses(A)).length; // địa chỉ mặc định không xóa được nên có thể còn 1
  await buyNow(page, products.sandal);
  const dialog = await openNewAddress(page);
  await fillAddress(page, dialog, fields);
  await dialog.getByRole('button', { name: 'Hoàn thành' }).click();
  await expect(dialog.getByText(message)).toBeVisible();
  expect(await listAddresses(A)).toHaveLength(addrBefore); // nhập sai → không lưu thêm địa chỉ
  await snap(page, `Lỗi: ${message}`);
  await expectNoNewOrder(before);
  return dialog;
}

async function expect400(body, message, api = A) {
  const before = await orderCount(A);
  const res = await api.post('/api/checkout', body);
  expect(res.status, JSON.stringify(res.body)).toBe(400);
  if (message) expect(res.body.message).toBe(message);
  await expectNoNewOrder(before);
  return res;
}

const promoName = async (id) => (await OWNER.get(`/api/promotions/${id}`)).body?.name;

async function placeByApi() {
  const res = await A.post('/api/checkout', checkoutBody());
  expect(res.status).toBe(201);
  return res.body; // { id, orderNumber, totalAmount }
}

/** Voucher không hợp lệ (hết hạn / chưa chạy / tạm dừng): thẻ hiện lý do và không chọn được */
async function expectVoucherBlocked(page, promoId, reason) {
  await asCustomerA(page, { withAddress: true });
  await buyNow(page, products.sandal, 2);
  const { dialog, card } = await chooseVoucher(page, await promoName(promoId));
  await expect(card).toContainText(reason);
  await snap(page, `Voucher bị chặn: ${reason}`);
  await card.click({ force: true });
  await expect(dialog).toBeVisible(); // không chọn được nên hộp thoại vẫn mở
  await expect(page.getByText('Giảm giá voucher')).toHaveCount(0);
}

/** Tick đúng các món muốn mua trong giỏ (bỏ tick các món còn lại) */
async function pickInCart(page, names) {
  await page.goto('/cart');
  for (const p of [products.sandal, products.jacket, products.shoes]) {
    const box = page.getByLabel(`Chọn ${p.name}`, { exact: true });
    if (!(await box.count())) continue;
    await box.setChecked(names.includes(p.name));
  }
}

// Phí vận chuyển: hỏi đúng API trang Đặt hàng dùng (POST /api/checkout/shipping-fee)
const farAddress = { provinceName: config.province, wardName: config.ward, addressDetail: '12 Lê Lợi' };
const nearAddress = {
  provinceName: config.nearAddress.province,
  wardName: config.nearAddress.ward,
  addressDetail: config.nearAddress.detail
};

/** { shippingFee, source: SELF | GHN | DEFAULT, distanceKm, freeRadiusKm } cho địa chỉ (mặc định: địa chỉ ở xa) */
async function quoteShipping(api, address = farAddress) {
  const res = await api.post('/api/checkout/shipping-fee', address);
  expect(res.status, JSON.stringify(res.body)).toBe(200);
  return res.body;
}

/** Địa chỉ giao trong body /api/checkout ứng với địa chỉ dùng để hỏi phí */
const shippingFor = (a) => validShipping({ provinceName: a.provinceName, wardName: a.wardName, addressDetail: a.addressDetail });

/** Định dạng tiền giống trang Đặt hàng: 150.000 ₫ */
const vnd = (n) => `${new Intl.NumberFormat('vi-VN').format(n || 0)} ₫`;

// ───────────── Scenario A ─────────────
test.describe('Scenario A: Buy Now', () => {
  test('ST-PO-01: Guest clicks Buy Now', async ({ page }) => {
    await openProduct(page, products.sandal);
    await pickVariant(page, products.sandal);
    await page.getByRole('button', { name: 'Mua ngay' }).click();
    await expect(page.getByText('Hãy đăng nhập hoặc đăng ký để đặt hàng', { exact: false })).toBeVisible();
    await snap(page, 'Bước 2 - yêu cầu đăng nhập');

    await page.getByRole('button', { name: 'Đăng nhập', exact: true }).last().click();
    await expect(page).toHaveURL(/\/login/);
    await loginByForm(page, users.A);

    await expect(page).toHaveURL(/\/checkout/);
    await expect(page.getByText(products.sandal.name).first()).toBeVisible();
    expect(await getCart(A)).toHaveLength(0); // Mua ngay không thêm vào giỏ
    await snap(page, 'Bước 3 - trang Đặt hàng sau khi đăng nhập');
  });

  test('ST-PO-02: Click Buy Now without choosing size and color', async ({ page }) => {
    await asCustomerA(page);
    await openProduct(page, products.sandal);
    await page.getByRole('button', { name: 'Mua ngay' }).click();
    await expect(page.getByText('Vui lòng chọn size và màu sắc trước.')).toBeVisible();
    await expect(page).toHaveURL(new RegExp(`/shop/products/${products.sandal.id}`));
  });

  test('ST-PO-03: Buy Now order with COD and a new address', async ({ page }) => {
    await asCustomerA(page);
    const before = await orderCount(A);
    await buyNow(page, products.sandal, 2);
    await addNewAddress(page);
    await choosePayment(page, 'COD');
    await placeOrder(page);

    await expect(page).toHaveURL(/\/order-success/);
    await expect(page.getByText('Đặt hàng thành công!')).toBeVisible();
    await expect(page.getByText('Mã đơn hàng')).toBeVisible();
    await snap(page, 'Đặt hàng thành công');

    expect(await orderCount(A)).toBe(before + 1);
    const o = await latestOrder(A);
    expect(o.orderStatus).toBe('PENDING_CONFIRMATION');
    expect(o.paymentMethod).toBe('COD');
    expect(o.shippingFee).toBe((await quoteShipping(A)).shippingFee);
    expect(o.totalAmount).toBe(sandal.price * 2 + o.shippingFee);
    await page.goto('/orders'); // Đơn hàng của tôi (afterEach chụp lại)
    await expect(page.getByText(o.orderNumber).first()).toBeVisible();
  });

  test('ST-PO-04: Save the address for next time', async ({ page }) => {
    await asCustomerA(page);
    await buyNow(page, products.jacket);
    const dialog = await openNewAddress(page);
    await fillAddress(page, dialog, { name: 'Le Van Cuong', phone: '0911222333', detail: '20 Hàng Bài' });
    await dialog.getByLabel('Lưu địa chỉ này cho lần mua sau').check();
    await dialog.getByRole('button', { name: 'Hoàn thành' }).click();
    await placeOrder(page);
    await expect(page).toHaveURL(/\/order-success/);

    // Địa chỉ đã vào sổ địa chỉ của khách
    const saved = await listAddresses(A);
    expect(saved.some((a) => (a.recipientName ?? a.name) === 'Le Van Cuong')).toBeTruthy();

    // Lần mua sau: địa chỉ hiện sẵn ở "Địa chỉ nhận hàng"
    await buyNow(page, products.sandal);
    await page.getByRole('button', { name: 'Thay đổi' }).click();
    await expect(page.getByRole('dialog').getByText('Le Van Cuong').first()).toBeVisible();
    await snap(page, 'Bước 3 - địa chỉ đã lưu hiện trong danh sách');
  });

  test('ST-PO-05: Buy Now then click Back', async ({ page }) => {
    await asCustomerA(page, { withAddress: true });
    const before = await orderCount(A);
    await buyNow(page, products.sandal);
    await page.getByRole('button', { name: 'Quay lại', exact: true }).click();
    await expect(page).toHaveURL(new RegExp(`/shop/products/${products.sandal.id}`));
    await expectNoNewOrder(before);
    expect(await getCart(A)).toHaveLength(0); // giỏ hàng không đổi
  });
});

// ───────────── Scenario B ─────────────
test.describe('Scenario B: Checkout from the cart', () => {
  test('ST-PO-06: Only the selected cart items are ordered', async ({ page }) => {
    await asCustomerA(page, { withAddress: true });
    await addToCart(A, sandal.detailId, 1);
    await addToCart(A, jacket.detailId, 1);
    await addToCart(A, shoes.detailId, 1);

    await pickInCart(page, [products.sandal.name, products.jacket.name]);
    await page.getByRole('button', { name: 'Mua hàng (2)' }).click();
    await expect(submitButton(page)).toBeVisible();
    await expect(page.getByText(products.sandal.name).first()).toBeVisible();
    await expect(page.getByText(products.jacket.name).first()).toBeVisible();
    await expect(page.getByText(products.shoes.name)).toHaveCount(0);
    await snap(page, 'Bước 3 - trang Đặt hàng chỉ có 2 món đã chọn');

    await placeOrder(page);
    const cart = await getCart(A);
    expect(cart).toHaveLength(1);
    expect(Number(cart[0].detailId ?? cart[0].productVariantId)).toBe(shoes.detailId);
  });

  test('ST-PO-07: Click Mua hàng with no item selected', async ({ page }) => {
    await asCustomerA(page);
    await addToCart(A, sandal.detailId, 1);
    await pickInCart(page, []);
    const buy = page.getByRole('button', { name: /^Mua hàng/ });
    await expect(buy).toBeDisabled();
    await expect(page.getByText('Chọn ít nhất một sản phẩm để thanh toán.')).toBeVisible();
    await expect(page).toHaveURL(/\/cart/);
  });

  test('ST-PO-08: Item removed from the cart in another tab before ordering', async ({ page }) => {
    await asCustomerA(page, { withAddress: true });
    const id = await addToCart(A, sandal.detailId, 1);
    await pickInCart(page, [products.sandal.name]);
    await page.getByRole('button', { name: 'Mua hàng (1)' }).click();
    await expect(submitButton(page)).toBeVisible();

    const before = await orderCount(A);
    await A.del(`/api/cart/items/${id}`); // "tab khác" xóa món
    const res = await placeOrder(page, { expectSuccess: false });
    expect(res.status()).toBe(400);
    await expect(page.getByText('Có sản phẩm không còn trong giỏ hàng.')).toBeVisible();
    await expectNoNewOrder(before);
  });

  test('ST-PO-09: Open /checkout directly with nothing selected', async ({ page }) => {
    await asCustomerA(page, { withAddress: true });
    const before = await orderCount(A);
    await page.goto('/');
    await page.evaluate(() => sessionStorage.clear());
    await page.goto('/checkout');
    await page.waitForLoadState('networkidle');

    const onCart = /\/cart/.test(page.url());
    const warned = await page.getByText(/không còn trong giỏ hàng|chưa có sản phẩm/i).isVisible();
    expect(onCart || warned).toBeTruthy();
    if (await submitButton(page).isVisible()) await expect(submitButton(page)).toBeDisabled();
    await expectNoNewOrder(before);
  });
});

// ───────────── Scenario C ─────────────
test.describe('Scenario C: Invalid recipient information', () => {
  test('ST-PO-10: Place an order without an address', async ({ page }) => {
    await asCustomerA(page);
    test.skip((await listAddresses(A)).length > 0,
      'Khách A còn địa chỉ mặc định (không xóa được qua API) – cần tài khoản chưa có địa chỉ nào');
    const before = await orderCount(A);
    await buyNow(page, products.sandal);
    await submitButton(page).click();
    await expect(page.getByText(/Vui lòng (chọn|thêm) địa chỉ nhận hàng/).first()).toBeVisible();
    await expectNoNewOrder(before);
  });

  test('ST-PO-11: Recipient name is only spaces', async ({ page }) => {
    await expectAddressError(page, { name: '   ' }, 'Vui lòng nhập họ tên người nhận');
  });

  test('ST-PO-12: Recipient name has 1 character', async ({ page }) => {
    // Trang Đặt hàng yêu cầu họ tên ít nhất 4 ký tự
    await expectAddressError(page, { name: 'A' }, 'Họ tên cần ít nhất 4 ký tự');
  });

  // Ô số điện thoại chỉ nhận chữ số, tối đa 10 số (chữ cái bị bỏ, số thứ 11 bị cắt)
  for (const [id, title, phone] of [
    ['13', 'Phone number too short', '12345'],
    ['14', 'Phone number with 9 digits', '091234567'],
    ['16', 'Phone number with letters', '09123abcde'], // còn lại "09123"
    ['17', 'Phone number in +84 format', '+84912345678'] // còn lại "8491234567" (không bắt đầu bằng 0)
  ]) {
    test(`ST-PO-${id}: ${title}`, async ({ page }) => {
      await expectAddressError(page, { phone }, 'Số điện thoại phải gồm 10 chữ số và bắt đầu bằng số 0.');
    });
  }

  test('ST-PO-15: Phone number with 11 digits', async ({ page }) => {
    await asCustomerA(page);
    await buyNow(page, products.sandal);
    const dialog = await openNewAddress(page);
    await dialog.getByLabel('Số điện thoại').fill('09123456789');
    // Ô nhập tự cắt còn 10 chữ số đầu, không nhập được số thứ 11
    await expect(dialog.getByLabel('Số điện thoại')).toHaveValue('0912345678');
    await snap(page, 'Số điện thoại bị cắt còn 10 chữ số');
  });

  test('ST-PO-18: Province / City not selected', async ({ page }) => {
    const dialog = await expectAddressError(page, { province: null }, 'Vui lòng chọn tỉnh / thành phố');
    await expect(dialog.getByText('Vui lòng chọn phường / xã')).toBeVisible();
  });

  test('ST-PO-19: Province selected but no Ward / Commune', async ({ page }) => {
    await expectAddressError(page, { ward: null }, 'Vui lòng chọn phường / xã');
  });

  test('ST-PO-20: Street address left empty', async ({ page }) => {
    await expectAddressError(page, { detail: null }, 'Vui lòng nhập địa chỉ cụ thể');
  });

  test('ST-PO-21: Street address with 1 character', async ({ page }) => {
    await expectAddressError(page, { detail: '5' }, 'Địa chỉ cụ thể cần ít nhất 2 ký tự (số nhà, tên đường)');
  });

  test('ST-PO-22: Place an order with a saved address', async ({ page }) => {
    await asCustomerA(page, { withAddress: true });
    await buyNow(page, products.sandal);
    await expect(page.getByText(savedAddr.name).first()).toBeVisible();
    await placeOrder(page);
    const o = await latestOrder(A);
    expect(o.deliveryName).toBe(savedAddr.name);
    expect(o.deliveryPhone).toBe(savedAddr.phone);
    expect(o.deliveryAddress).toContain(savedAddr.detail);
  });
});

// ───────────── Scenario D ─────────────
test.describe('Scenario D: Special characters and dangerous input', () => {
  test('ST-PO-23: Recipient name contains a script (XSS)', async ({ page }) => {
    // Họ tên chỉ nhận chữ cái và khoảng trắng nên đoạn script bị chặn ngay ở form; không có alert nào bật lên
    const dialogs = trackDialogs(page);
    await expectAddressError(page, { name: '<script>alert(1)</script>' },
      'Họ tên chỉ được gồm chữ cái và khoảng trắng (không số, ký tự đặc biệt, emoji)');
    expect(dialogs).toEqual([]);
  });

  test('ST-PO-24: Address contains an SQL injection string', async ({ page }) => {
    const injected = "12'; DROP TABLE orders;--";
    await asCustomerA(page);
    const before = await orderCount(A);
    await buyNow(page, products.sandal);
    await addNewAddress(page, { detail: injected });
    await placeOrder(page);
    expect(await orderCount(A)).toBe(before + 1); // các đơn cũ vẫn còn, có thêm 1 đơn mới
    expect((await latestOrder(A)).deliveryAddress).toContain(injected);
    await page.goto('/orders');
    await expect(page.getByText((await latestOrder(A)).orderNumber).first()).toBeVisible();
  });

  test('ST-PO-25: Recipient name with Vietnamese accents and emoji', async ({ page }) => {
    // Họ tên chỉ được gồm chữ cái (có dấu) và khoảng trắng: có emoji thì báo lỗi
    await expectAddressError(page, { name: 'Nguyễn Thị Ánh 😊' },
      'Họ tên chỉ được gồm chữ cái và khoảng trắng (không số, ký tự đặc biệt, emoji)');
  });

  test('ST-PO-26: Very long recipient name (150 characters)', async ({ page }) => {
    // Form giới hạn họ tên tối đa 30 ký tự: ô nhập tự cắt phần thừa, đơn lưu đúng 30 ký tự, không lỗi 500
    const errors5xx = [];
    page.on('response', (r) => r.status() >= 500 && errors5xx.push(`${r.status()} ${r.url()}`));
    await asCustomerA(page);
    await buyNow(page, products.sandal);
    const dialog = await openNewAddress(page);
    await fillAddress(page, dialog, { name: 'A'.repeat(150) });
    await expect(dialog.getByLabel('Họ tên người nhận')).toHaveValue('A'.repeat(30));
    await dialog.getByRole('button', { name: 'Hoàn thành' }).click();
    await placeOrder(page);
    expect(errors5xx).toEqual([]);
    expect((await latestOrder(A)).deliveryName).toBe('A'.repeat(30));
  });
});

// ───────────── Scenario E ─────────────
test.describe('Scenario E: Quantity and stock', () => {
  test('ST-PO-27: Quantity equal to stock', async ({ page }) => {
    test.skip(sandal.stock > 30, `Tồn kho ${sandal.stock} quá lớn để bấm "+" – hãy để biến thể test còn ít hàng`);
    await asCustomerA(page, { withAddress: true });
    await buyNow(page, products.sandal, sandal.stock);
    await placeOrder(page);
    const after = await variantOf(A, products.sandal);
    expect(after.stock).toBe(0);
    await openProduct(page, products.sandal);
    await expect(page.getByRole('radio', { name: `${products.sandal.color} (hết hàng)` })).toBeVisible();
  });
});

// ───────────── Scenario F ─────────────
test.describe('Scenario F: Promotions', () => {
  test('ST-PO-28: Apply a valid voucher', async ({ page }) => {
    test.skip(!vouchers.GIAM50K, NEED_GIAM50K);
    await asCustomerA(page, { withAddress: true });
    await buyNow(page, products.shoes); // 500.000 ₫ ≥ tối thiểu 350.000 ₫
    const { card } = await chooseVoucher(page, await promoName(vouchers.GIAM50K));
    await card.click();
    await expect(page.getByText('Giảm giá voucher')).toBeVisible();
    await snap(page, 'Dòng Giảm giá voucher');
    await placeOrder(page);
    const o = await latestOrder(A);
    // Tổng = tiền hàng - voucher + phí vận chuyển (địa chỉ ở xa cửa hàng nên có phí ship)
    expect(o.totalAmount).toBe(shoes.price - 50000 + o.shippingFee);
    await page.goto(`/orders/${o.id}`);
    await expect(page.getByText(o.orderNumber).first()).toBeVisible();
  });

  test('ST-PO-29: Order exactly at the minimum value', async ({ page }) => {
    test.skip(!vouchers.GIAM50K, NEED_GIAM50K);
    await asCustomerA(page, { withAddress: true });
    await buyNow(page, products.jacket);
    const { card } = await chooseVoucher(page, await promoName(vouchers.GIAM50K));
    await card.click();
    await expect(page.getByText('Giảm giá voucher')).toBeVisible();
    await placeOrder(page);
    const o = await latestOrder(A);
    expect(o.totalAmount).toBe(jacket.price - 50000 + o.shippingFee);
  });

  test('ST-PO-30: Order below the minimum value', async ({ page }) => {
    test.skip(!vouchers.GIAM50K, NEED_GIAM50K);
    await asCustomerA(page, { withAddress: true });
    await buyNow(page, products.sandal, 1);
    const { dialog, card } = await chooseVoucher(page, await promoName(vouchers.GIAM50K));
    await card.click();
    await expect(dialog).toBeVisible(); // không chọn được
    await expect(page.getByText('Giảm giá voucher')).toHaveCount(0);
    const res = await A.post('/api/checkout', checkoutBody({ promotionId: vouchers.GIAM50K }));
    expect(res.status).toBe(400);
    expect(res.body.message).toBe('Đơn hàng chưa đạt giá trị tối thiểu để áp dụng khuyến mãi.');
  });

  test('ST-PO-31: Expired voucher', async ({ page }) => {
    test.skip(!vouchers.HETHAN, 'Chưa khai báo VOUCHER_HETHAN trong tests/.env');
    await expectVoucherBlocked(page, vouchers.HETHAN, 'Mã đã hết hạn sử dụng');
  });

  test('ST-PO-32: Voucher not started yet', async ({ page }) => {
    test.skip(!vouchers.SAPCHAY, 'Chưa khai báo VOUCHER_SAPCHAY trong tests/.env');
    await expectVoucherBlocked(page, vouchers.SAPCHAY, 'Chưa đến thời gian áp dụng');
  });

  test('ST-PO-33: Voucher paused by the Owner', async ({ page }) => {
    test.skip(!vouchers.TAMDUNG, 'Chưa khai báo VOUCHER_TAMDUNG trong tests/.env');
    await expectVoucherBlocked(page, vouchers.TAMDUNG, 'Chương trình hiện không khả dụng');
  });

  test('ST-PO-34: Voucher has no uses left', async () => {
    test.skip(!vouchers.MOTLUOT, 'Chưa khai báo VOUCHER_MOTLUOT trong tests/.env');
    const before = await orderCount(A);
    const res = await A.post('/api/checkout', checkoutBody({ items: [{ productVariantId: shoes.detailId, quantity: 1 }], promotionId: vouchers.MOTLUOT }));
    expect(res.status).toBe(400);
    expect(res.body.message).toMatch(/hết lượt|không còn khả dụng/);
    await expectNoNewOrder(before);
  });

  test('ST-PO-35: Owner pauses the voucher while the customer is on the checkout page', async () => {
    // Voucher đang chạy không tắt được (PATCH /status trả PROMOTION_RUNNING), Owner chỉ có "Kết thúc sớm" – không hoàn tác được.
    // Tự động hóa sẽ làm hỏng GIAM50K cho các case khác nên kiểm thủ công bằng 1 voucher dùng một lần.
    test.fixme(true, 'Kiểm thủ công: Owner bấm "Kết thúc sớm" một voucher dùng thử trong lúc khách đang ở trang Đặt hàng.');
  });

  test('ST-PO-36: Product with a product discount', async ({ page }) => {
    test.skip(!vouchers.SALE, 'Chưa khai báo PROMO_SALE_DEP trong tests/.env');
    await asCustomerA(page, { withAddress: true });
    const salePrice = Math.round(sandal.price * 0.8);
    await buyNow(page, products.sandal);
    await placeOrder(page);
    const o = await latestOrder(A);
    expect(o.totalAmount).toBe(salePrice + o.shippingFee);
  });
});

// ───────────── Scenario G ─────────────
test.describe('Scenario G: Stock and data changing during checkout', () => {
  test('ST-PO-37: Two customers order the last items at the same time', async ({ page }) => {
    test.skip(!B, NEED_B);
    await asCustomerA(page, { withAddress: true });
    await buyNow(page, products.sandal);
    const before = await orderCount(A);
    // Khách B mua hết hàng trước
    const b = await B.post('/api/checkout', checkoutBody({ items: [{ productVariantId: sandal.detailId, quantity: sandal.stock }] }));
    expect(b.status).toBe(201);
    const res = await placeOrder(page, { expectSuccess: false });
    expect(res.status()).toBe(400);
    await expect(page.getByText(`"${products.sandal.name}" chỉ còn 0 sản phẩm trong kho.`, { exact: false })).toBeVisible();
    await expectNoNewOrder(before);
  });

  test('ST-PO-38: Product stops being sold online while the customer is ordering', async ({ page }) => {
    await asCustomerA(page, { withAddress: true });
    await buyNow(page, products.jacket);
    const before = await orderCount(A);
    const url = `/api/products/${products.jacket.id}/variants/${jacket.detailId}/online`;
    try {
      await OWNER.patch(url, { enabled: false });
      const res = await placeOrder(page, { expectSuccess: false });
      expect(res.status()).toBe(400);
      await expect(page.getByText('hiện không được bán online', { exact: false })).toBeVisible();
      await expectNoNewOrder(before);
    } finally {
      await OWNER.patch(url, { enabled: true });
    }
  });

  test('ST-PO-39: Owner changes the price while the customer is ordering', async () => {
    test.fixme(true, 'Kiểm thủ công: cần Owner sửa giá biến thể trong màn hình Sản phẩm giữa lúc khách đang ở trang Đặt hàng.');
  });

  test('ST-PO-40: Same customer orders the last items in 2 tabs', async ({ page, context }) => {
    test.skip(sandal.stock > 30, `Tồn kho ${sandal.stock} quá lớn để bấm "+"`);
    await asCustomerA(page, { withAddress: true });
    const tab2 = await context.newPage();
    await buyNow(page, products.sandal, sandal.stock);
    await buyNow(tab2, products.sandal, sandal.stock);
    const before = await orderCount(A);
    await placeOrder(page);
    const res2 = await placeOrder(tab2, { expectSuccess: false });
    expect(res2.status()).toBe(400);
    await expect(tab2.getByText('chỉ còn 0 sản phẩm trong kho', { exact: false })).toBeVisible();
    expect(await orderCount(A)).toBe(before + 1);
  });
});

// ───────────── Scenario H ─────────────
test.describe('Scenario H: PayOS online payment and order hold expiry', () => {
  test.beforeEach(() => test.skip(!config.payosEnabled, 'Đặt PAYOS_ENABLED=true trong tests/.env khi PayOS đã cấu hình'));

  test('ST-PO-41: Place an order with online payment', async ({ page }) => {
    await asCustomerA(page, { withAddress: true });
    await buyNow(page, products.sandal);
    await choosePayment(page, 'ONLINE');
    await placeOrder(page);
    await expect(page.getByText(/Đã tạo đơn/)).toBeVisible();
    await snap(page, 'Cửa sổ mã QR');
    const o = await latestOrder(A);
    expect(o.orderStatus).toBe('AWAITING_PAYMENT');
    expect(await hasNotification(OWNER, 'Có đơn hàng online mới', o.id)).toBeFalsy();
  });

  test('ST-PO-42: Successful payment by QR code', async () => {
    test.fixme(true, 'Kiểm thủ công: cần quét QR và chuyển khoản thật qua PayOS.');
  });

  test('ST-PO-43: Close the QR window, then pay again in time', async () => {
    test.fixme(true, 'Kiểm thủ công: cần chuyển khoản thật qua PayOS.');
  });

  test('ST-PO-44: No payment within 10 minutes', async () => {
    test.skip(!config.runSlow, 'Test chờ 11 phút – đặt RUN_SLOW=true để chạy');
    test.skip(!B, NEED_B);
    test.setTimeout(15 * 60_000);
    const res = await A.post('/api/checkout', checkoutBody({ paymentMethod: 'ONLINE' }));
    expect(res.status).toBe(201);
    await expect
      .poll(async () => (await orderDetail(A, res.body.id)).body.orderStatus, { timeout: 12 * 60_000, intervals: [30_000] })
      .toBe('EXPIRED');
    expect(await hasNotification(A, 'Đơn hàng đã hết hạn', res.body.id)).toBeTruthy();
    const b = await B.post('/api/checkout', checkoutBody());
    expect(b.status).toBe(201);
  });

  test('ST-PO-45: Payment after the order has expired', async () => {
    test.fixme(true, 'Kiểm thủ công: cần chuyển khoản thật vào đơn đã hết hạn.');
  });

  test('ST-PO-46: Customer cancels the order in the payment window', async ({ page }) => {
    await asCustomerA(page, { withAddress: true });
    await buyNow(page, products.sandal);
    await choosePayment(page, 'ONLINE');
    await placeOrder(page);
    const modal = page.getByRole('dialog');
    await modal.getByRole('button', { name: 'Hủy đơn' }).click();
    await modal.getByRole('button', { name: 'Hủy đơn' }).last().click(); // xác nhận
    const o = await latestOrder(A);
    await expect.poll(async () => (await orderDetail(A, o.id)).body.orderStatus).toBe('CANCELLED');
    expect((await orderDetail(A, o.id)).body.cancelReason).toContain('Khách hủy khi đang thanh toán');
    expect((await variantOf(A, products.sandal)).stock).toBe(sandal.stock);
  });
});

// ───────────── Scenario I ─────────────
test.describe('Scenario I: Notifications and the store side after ordering', () => {
  test('ST-PO-47: Owner and Family Member see the new order', async () => {
    const o = await placeByApi();
    await expect.poll(() => hasNotification(OWNER, 'Có đơn hàng online mới', o.id)).toBeTruthy();
    const pending = await listOrders(OWNER, { status: 'PENDING_CONFIRMATION' });
    const row = pending.find((x) => x.id === o.id);
    expect(row).toBeTruthy();
    expect(row.orderNumber).toBe(o.orderNumber);
    expect(row.totalAmount).toBe(o.totalAmount);
    if (!users.FAMILY.identifier) return; // chưa khai báo FAMILY_ID → chỉ kiểm Owner
    const family = await newApi(users.FAMILY);
    await expect.poll(() => hasNotification(family, 'Có đơn hàng online mới', o.id)).toBeTruthy();
  });

  test('ST-PO-48: Customer gets the order success notification', async ({ page }) => {
    const o = await placeByApi();
    await expect.poll(() => hasNotification(A, 'Đặt hàng thành công', o.id)).toBeTruthy();
    await asCustomerA(page);
    await page.goto(`/orders/${o.id}`);
    await expect(page.getByText(o.orderNumber).first()).toBeVisible();
  });

  test("ST-PO-49: Another customer opens Customer A's order link", async ({ page }) => {
    test.skip(!B, NEED_B);
    const o = await placeByApi();
    await loginAs(page, users.B);
    await page.goto(`/orders/${o.id}`);
    await expect(page.getByText('Không xem được đơn hàng')).toBeVisible();
    await expect(page.getByText(o.orderNumber)).toHaveCount(0);
  });

  test("ST-PO-50: Customer changes the id in the URL to find other people's orders", async () => {
    test.skip(!B, NEED_B);
    const o = await placeByApi();
    const bOwn = await B.post('/api/checkout', checkoutBody());
    expect(bOwn.status).toBe(201);
    expect((await orderDetail(B, bOwn.body.id)).status).toBe(200);
    for (const id of [o.id, o.id - 1, o.id + 1].filter((x) => x > 0 && x !== bOwn.body.id)) {
      expect((await orderDetail(B, id)).status, `B mở được đơn ${id}`).toBeGreaterThanOrEqual(400);
    }
  });
});

// ───────────── Scenario J ─────────────
test.describe('Scenario J: Login session, network and repeated actions', () => {
  test('ST-PO-51: Session expires while ordering', async ({ page }) => {
    await asCustomerA(page, { withAddress: true });
    await buyNow(page, products.sandal);
    const before = await orderCount(A);
    await pageApi(page).logout();
    const res = await placeOrder(page, { expectSuccess: false });
    expect([401, 403]).toContain(res.status());
    await expect(page.getByText(/đăng nhập/i).first()).toBeVisible();
    await expectNoNewOrder(before);
  });

  test('ST-PO-52: Account is locked while ordering', async ({ page }) => {
    test.skip(!config.hasAdmin || !users.A.accountId, 'Cần ADMIN_ID và CUSTOMER_A_ACCOUNT_ID trong tests/.env');
    const admin = await newApi(users.ADMIN);
    await asCustomerA(page, { withAddress: true });
    await buyNow(page, products.sandal);
    const before = await orderCount(A);
    try {
      expect((await admin.post(`/api/accounts/${users.A.accountId}/lock`)).status).toBe(200);
      const res = await placeOrder(page, { expectSuccess: false });
      expect([401, 403]).toContain(res.status());
    } finally {
      await admin.post(`/api/accounts/${users.A.accountId}/unlock`);
      await A.login(users.A);
    }
    await expectNoNewOrder(before);
  });

  test('ST-PO-53: Click Đặt hàng many times in a row', async ({ page }) => {
    await asCustomerA(page, { withAddress: true });
    await buyNow(page, products.sandal);
    const before = await orderCount(A);
    const btn = submitButton(page);
    await btn.click();
    await btn.click({ force: true, timeout: 1000 }).catch(() => {});
    await btn.click({ force: true, timeout: 1000 }).catch(() => {});
    await expect(page).toHaveURL(/\/order-success/);
    await page.waitForTimeout(1500);
    expect(await orderCount(A)).toBe(before + 1);
  });

  test('ST-PO-54: Network lost when clicking Đặt hàng', async ({ page, context }) => {
    await asCustomerA(page, { withAddress: true });
    await buyNow(page, products.sandal);
    const before = await orderCount(A);
    await context.setOffline(true);
    await submitButton(page).click();
    await expect(page.getByText('Không kết nối được với hệ thống. Vui lòng thử lại.')).toBeVisible();
    await snap(page, 'Lỗi khi mất mạng');
    await expectNoNewOrder(before);
    await context.setOffline(false);
    await placeOrder(page);
    expect(await orderCount(A)).toBe(before + 1);
  });

  test('ST-PO-55: Reload the order success page', async ({ page }) => {
    await asCustomerA(page, { withAddress: true });
    await buyNow(page, products.sandal);
    await placeOrder(page);
    await expect(page).toHaveURL(/\/order-success/);
    const after = await orderCount(A);
    await page.reload();
    // Trình duyệt giữ lại state của trang nên có thể vẫn ở trang thành công; mất state thì chuyển về /orders
    await expect(page).toHaveURL(/\/(order-success|orders)/);
    await page.waitForTimeout(1500);
    expect(await orderCount(A)).toBe(after); // không tạo thêm đơn
  });

  test('ST-PO-56: Click Back after a successful order', async ({ page }) => {
    await asCustomerA(page, { withAddress: true });
    await buyNow(page, products.sandal);
    await placeOrder(page);
    await expect(page).toHaveURL(/\/order-success/);
    const after = await orderCount(A);
    // Trang thành công thay thế trang Đặt hàng trong lịch sử nên Back về trang sản phẩm; không chờ load đầy đủ
    await page.goBack({ waitUntil: 'commit' }).catch(() => {});
    await page.waitForTimeout(1500);
    expect(await orderCount(A)).toBe(after);
  });
});

// ───────────── Scenario K ─────────────
// Quy tắc: quãng đường đi từ cửa hàng ≤ 5 km → cửa hàng tự giao, miễn phí (SELF); xa hơn → giá GHN (GHN);
// GHN không trả lời được → phí mặc định 30.000 ₫ (DEFAULT). Tổng = tiền hàng - voucher + phí ship.
test.describe('Scenario K: Shipping fee', () => {
  test('ST-PO-57: Checkout page shows the shipping fee and the total includes it', async ({ page }) => {
    await asCustomerA(page);
    const quote = await quoteShipping(A);
    await buyNow(page, products.sandal, 1);
    await addNewAddress(page); // địa chỉ ở xa cửa hàng (PROVINCE / WARD trong tests/.env), 12 Lê Lợi

    const feeRow = page.getByText('Phí vận chuyển', { exact: true }).locator('..');
    await expect(feeRow).not.toContainText('Đang tính...');
    await expect(feeRow).toContainText(quote.source === 'SELF' ? 'Miễn phí' : vnd(quote.shippingFee));
    if (quote.source === 'DEFAULT') {
      await expect(page.getByText('Chưa lấy được giá từ GHN nên áp dụng phí vận chuyển mặc định.')).toBeVisible();
    }
    const expectedTotal = sandal.price + quote.shippingFee;
    await expect(page.getByText('Tổng thanh toán').locator('..')).toContainText(vnd(expectedTotal));
    await snap(page, 'Phí vận chuyển và tổng thanh toán');

    await placeOrder(page);
    const o = await latestOrder(A);
    expect(o.shippingFee).toBe(quote.shippingFee);
    expect(o.totalAmount).toBe(expectedTotal);
    await page.goto(`/orders/${o.id}`);
    await expect(page.getByText('Phí vận chuyển').first()).toBeVisible();
  });

  test('ST-PO-58: Address near the store (≤ 5 km) gets free shipping', async () => {
    const quote = await quoteShipping(A, nearAddress);
    test.skip(quote.distanceKm == null,
      'Không định vị được địa chỉ gần cửa hàng (dịch vụ bản đồ OSM / OSRM không trả lời) – kiểm tra NEAR_* trong tests/.env');
    expect(quote.source).toBe('SELF');
    expect(quote.shippingFee).toBe(0);
    expect(quote.distanceKm).toBeLessThanOrEqual(quote.freeRadiusKm);

    const res = await A.post('/api/checkout', checkoutBody({ shippingAddress: shippingFor(nearAddress), shippingFee: 0 }));
    expect(res.status, JSON.stringify(res.body)).toBe(201);
    expect(res.body.shippingFee).toBe(0);
    expect(res.body.totalAmount).toBe(sandal.price);
  });

  test('ST-PO-59: Address far from the store (> 5 km) uses the GHN fee or the default fee', async () => {
    const quote = await quoteShipping(A);
    expect(['GHN', 'DEFAULT']).toContain(quote.source);
    expect(quote.shippingFee).toBeGreaterThan(0);
    if (quote.source === 'DEFAULT') expect(quote.shippingFee).toBe(30000);
    if (quote.distanceKm != null) expect(quote.distanceKm).toBeGreaterThan(quote.freeRadiusKm);

    const res = await A.post('/api/checkout', checkoutBody({ shippingFee: quote.shippingFee }));
    expect(res.status, JSON.stringify(res.body)).toBe(201);
    const o = (await orderDetail(A, res.body.id)).body;
    expect(o.shippingFee).toBe(quote.shippingFee);
    expect(o.totalAmount).toBe(sandal.price + quote.shippingFee);
  });

  test('ST-PO-60: Send an old shipping fee that differs from the current fee', async () => {
    const quote = await quoteShipping(A);
    const fee = new Intl.NumberFormat('de-DE').format(quote.shippingFee); // 30000 → 30.000
    await expect400(
      checkoutBody({ shippingFee: quote.shippingFee + 1000 }),
      `Phí vận chuyển vừa thay đổi thành ${fee}đ, vui lòng kiểm tra lại tổng tiền rồi đặt hàng.`
    );
  });

  test('ST-PO-61: Set the shipping fee to 0 for a far address', async () => {
    const quote = await quoteShipping(A);
    test.skip(quote.shippingFee === 0, 'Địa chỉ PROVINCE / WARD đang được miễn phí ship, cần địa chỉ ở xa cửa hàng');
    await expect400(checkoutBody({ shippingFee: 0 }));
  });

  test('ST-PO-62: Voucher and shipping fee together', async () => {
    test.skip(!vouchers.GIAM50K, NEED_GIAM50K);
    const quote = await quoteShipping(A);
    const res = await A.post('/api/checkout', checkoutBody({
      items: [{ productVariantId: shoes.detailId, quantity: 1 }],
      promotionId: vouchers.GIAM50K,
      shippingFee: quote.shippingFee
    }));
    expect(res.status, JSON.stringify(res.body)).toBe(201);
    const o = (await orderDetail(A, res.body.id)).body;
    // Voucher chỉ giảm tiền hàng, không giảm phí ship
    expect(o.discountAmount).toBe(50000);
    expect(o.shippingFee).toBe(quote.shippingFee);
    expect(o.totalAmount).toBe(shoes.price - 50000 + quote.shippingFee);
  });

  test('ST-PO-63: Call the shipping fee API without logging in', async () => {
    const guest = await newApi();
    const res = await guest.post('/api/checkout/shipping-fee', farAddress);
    expect(res.status).toBe(401);
  });

  test('ST-PO-64: Calculate the shipping fee without a Ward / Commune', async () => {
    const res = await A.post('/api/checkout/shipping-fee', { ...farAddress, wardName: '' });
    expect(res.status).toBe(400);
    expect(res.body.message).toBe('Vui lòng chọn địa chỉ nhận hàng để tính phí vận chuyển.');
  });
});
