// System Test – Place Order (ST-PO-01..75)
// Mỗi test khớp 1 dòng trong Report-5.3_System Test_FRs, tab "Place Order".
// Các nhóm test đi theo 6 bước của workflow Place Order (giống các dòng nhóm trong sheet).
// Chạy: npx playwright test tests/place-order.spec.mjs   (hoặc thêm  -g "ST-PO-03"  để chạy 1 case)
import { test, expect } from '@playwright/test';
import { config } from './support/config.mjs';
import { newApi, pageApi } from './support/api.mjs';
import {
  addToCart,
  cancelOrder,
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

let A, B, OWNER; // phiên API của Khách A, Khách B, Owner
let sandal, jacket, shoes; // { detailId, price, stock }

test.beforeAll(async () => {
  A = await newApi(users.A);
  // Khách B dùng cho các case 2 khách (30, 42, 43, 49, 50): đăng nhập lỗi thì skip các case đó, không chặn cả bộ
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

// Các hàm dùng chung cho nhiều nhóm test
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

const setPromoStatus = (id, status) => OWNER.patch(`/api/promotions/${id}/status`, { status });

async function placeByApi() {
  const res = await A.post('/api/checkout', checkoutBody());
  expect(res.status).toBe(201);
  return res.body; // { id, orderNumber, totalAmount }
}

// ───────────── Bước 1 ─────────────
test.describe('Bước 1: Chọn sản phẩm (Mua ngay, giỏ hàng, số lượng)', () => {
  test('ST-PO-01: Khách chưa đăng nhập bấm Mua ngay', async ({ page }) => {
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

  test('ST-PO-02: Bấm Mua ngay khi chưa chọn size, màu', async ({ page }) => {
    await asCustomerA(page);
    await openProduct(page, products.sandal);
    await page.getByRole('button', { name: 'Mua ngay' }).click();
    await expect(page.getByText('Vui lòng chọn size và màu sắc trước.')).toBeVisible();
    await expect(page).toHaveURL(new RegExp(`/shop/products/${products.sandal.id}`));
  });

  test('ST-PO-03: Món bị xóa khỏi giỏ ở tab khác rồi mới đặt', async ({ page }) => {
    await asCustomerA(page, { withAddress: true });
    const id = await addToCart(A, sandal.detailId, 1);
    await page.goto('/cart');
    await page.getByLabel(`Chọn ${products.sandal.name}`, { exact: false }).first().check();
    await page.getByRole('button', { name: 'Mua hàng (1)' }).click();
    await expect(submitButton(page)).toBeVisible();

    const before = await orderCount(A);
    await A.del(`/api/cart/items/${id}`); // "tab khác" xóa món
    const res = await placeOrder(page, { expectSuccess: false });
    expect(res.status()).toBe(400);
    await expect(page.getByText('Có sản phẩm không còn trong giỏ hàng.')).toBeVisible();
    await expectNoNewOrder(before);
  });

  test('ST-PO-04: Mở thẳng trang /checkout khi không chọn gì', async ({ page }) => {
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

  test('ST-PO-05: Số lượng bằng đúng tồn kho', async ({ page }) => {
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

// ───────────── Bước 2 ─────────────
test.describe('Bước 2: Nhập địa chỉ nhận hàng (địa chỉ đã lưu, địa chỉ mới, nhập sai, ký tự đặc biệt)', () => {
  test('ST-PO-06: Đặt hàng bằng địa chỉ đã lưu', async ({ page }) => {
    await asCustomerA(page, { withAddress: true });
    await buyNow(page, products.sandal);
    await expect(page.getByText(savedAddr.name).first()).toBeVisible();
    await placeOrder(page);
    const o = await latestOrder(A);
    expect(o.deliveryName).toBe(savedAddr.name);
    expect(o.deliveryPhone).toBe(savedAddr.phone);
    expect(o.deliveryAddress).toContain(savedAddr.detail);
  });

  test('ST-PO-07: Họ tên người nhận chỉ có khoảng trắng', async ({ page }) => {
    await expectAddressError(page, { name: '   ' }, 'Vui lòng nhập họ tên người nhận');
  });

  // Ô số điện thoại chỉ nhận chữ số, tối đa 10 số (chữ cái bị bỏ, số thứ 11 bị cắt)
  for (const [id, title, phone] of [
    ['08', 'Số điện thoại quá ngắn', '12345'],
    ['09', 'Số điện thoại 9 chữ số', '091234567'],
    ['11', 'Số điện thoại có chữ cái', '09123abcde'] // còn lại "09123"
  ]) {
    test(`ST-PO-${id}: ${title}`, async ({ page }) => {
      await expectAddressError(page, { phone }, 'Số điện thoại phải gồm 10 chữ số và bắt đầu bằng số 0.');
    });
  }

  test('ST-PO-10: Số điện thoại 11 chữ số', async ({ page }) => {
    await asCustomerA(page);
    await buyNow(page, products.sandal);
    const dialog = await openNewAddress(page);
    await dialog.getByLabel('Số điện thoại').fill('09123456789');
    // Ô nhập tự cắt còn 10 chữ số đầu
    await expect(dialog.getByLabel('Số điện thoại')).toHaveValue('0912345678');
    await snap(page, 'Số điện thoại bị cắt còn 10 chữ số');
  });

  test('ST-PO-12: Không chọn Tỉnh / Thành phố', async ({ page }) => {
    const dialog = await expectAddressError(page, { province: null }, 'Vui lòng chọn tỉnh / thành phố');
    await expect(dialog.getByText('Chọn tỉnh / thành phố trước')).toBeVisible();
  });

  test('ST-PO-13: Chọn Tỉnh nhưng không chọn Phường / Xã', async ({ page }) => {
    await expectAddressError(page, { ward: null }, 'Vui lòng chọn phường / xã');
  });

  test('ST-PO-14: Bỏ trống địa chỉ cụ thể', async ({ page }) => {
    await expectAddressError(page, { detail: null }, 'Vui lòng nhập địa chỉ cụ thể');
  });

  test('ST-PO-15: Địa chỉ cụ thể 1 ký tự', async ({ page }) => {
    await expectAddressError(page, { detail: '5' }, 'Địa chỉ cụ thể cần ít nhất 2 ký tự (số nhà, tên đường)');
  });

  test('ST-PO-16: Họ tên có dấu tiếng Việt và emoji', async ({ page }) => {
    // Họ tên chỉ được gồm chữ cái (có dấu) và khoảng trắng: có emoji thì báo lỗi
    await expectAddressError(page, { name: 'Nguyễn Thị Ánh 😊' },
      'Họ tên chỉ được gồm chữ cái và khoảng trắng (không số, ký tự đặc biệt, emoji)');
  });

  test('ST-PO-17: Họ tên rất dài (150 ký tự)', async ({ page }) => {
    // Họ tên tối đa 30 ký tự: ô nhập tự cắt phần thừa, đơn lưu đúng 30 ký tự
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

// ───────────── Bước 3 ─────────────
test.describe('Bước 3: Áp dụng voucher', () => {
  test('ST-PO-18: Áp dụng voucher hợp lệ', async ({ page }) => {
    test.skip(!vouchers.GIAM50K, 'Chưa tạo mã GIAM50K / chưa điền VOUCHER_GIAM50K trong tests/.env');
    await asCustomerA(page, { withAddress: true });
    await buyNow(page, products.shoes); // 500.000 ₫ ≥ tối thiểu 350.000 ₫
    const { card } = await chooseVoucher(page, await promoName(vouchers.GIAM50K));
    await card.click();
    await expect(page.getByText('Giảm giá voucher')).toBeVisible();
    await snap(page, 'Bước 3 - dòng Giảm giá voucher');
    await placeOrder(page);
    const o = await latestOrder(A);
    expect(o.totalAmount).toBe(shoes.price - 50000);
    await page.goto(`/orders/${o.id}`);
    await expect(page.getByText(o.orderNumber).first()).toBeVisible();
  });

  test('ST-PO-19: Đơn bằng đúng giá trị tối thiểu', async ({ page }) => {
    test.skip(!vouchers.GIAM50K, 'Chưa tạo mã GIAM50K / chưa điền VOUCHER_GIAM50K trong tests/.env');
    await asCustomerA(page, { withAddress: true });
    await buyNow(page, products.jacket);
    const { card } = await chooseVoucher(page, await promoName(vouchers.GIAM50K));
    await card.click();
    await expect(page.getByText('Giảm giá voucher')).toBeVisible();
    await placeOrder(page);
    expect((await latestOrder(A)).totalAmount).toBe(jacket.price - 50000);
  });

  test('ST-PO-20: Đơn chưa đạt giá trị tối thiểu', async ({ page }) => {
    test.skip(!vouchers.GIAM50K, 'Chưa tạo mã GIAM50K / chưa điền VOUCHER_GIAM50K trong tests/.env');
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

  test('ST-PO-21: Voucher đã hết lượt sử dụng', async () => {
    test.skip(!vouchers.MOTLUOT, 'Chưa khai báo VOUCHER_MOTLUOT trong tests/.env');
    const before = await orderCount(A);
    const res = await A.post('/api/checkout', checkoutBody({ items: [{ productVariantId: shoes.detailId, quantity: 1 }], promotionId: vouchers.MOTLUOT }));
    expect(res.status).toBe(400);
    expect(res.body.message).toMatch(/hết lượt|không còn khả dụng/);
    await expectNoNewOrder(before);
  });

  test('ST-PO-22: Sản phẩm đang giảm giá theo sản phẩm', async ({ page }) => {
    test.skip(!vouchers.SALE, 'Chưa khai báo PROMO_SALE_DEP trong tests/.env');
    await asCustomerA(page, { withAddress: true });
    const salePrice = Math.round(sandal.price * 0.8);
    await buyNow(page, products.sandal);
    await placeOrder(page);
    const o = await latestOrder(A);
    expect(o.totalAmount).toBe(salePrice);
  });
});

// ───────────── Bước 4 ─────────────
test.describe('Bước 4: Chọn thanh toán (COD)', () => {
  test('ST-PO-23: Đặt hàng Mua ngay, COD, địa chỉ mới', async ({ page }) => {
    await asCustomerA(page);
    const before = await orderCount(A);
    await buyNow(page, products.sandal, 2);
    await addNewAddress(page);
    await choosePayment(page, 'COD');
    await placeOrder(page);

    await expect(page).toHaveURL(/\/order-success/);
    await expect(page.getByText('Đặt hàng thành công!')).toBeVisible();
    await expect(page.getByText('Mã đơn hàng')).toBeVisible();
    await snap(page, 'Bước 4 - Đặt hàng thành công');

    expect(await orderCount(A)).toBe(before + 1);
    const o = await latestOrder(A);
    expect(o.orderStatus).toBe('PENDING_CONFIRMATION');
    expect(o.paymentMethod).toBe('COD');
    expect(o.totalAmount).toBe(sandal.price * 2);
    await page.goto('/orders'); // Bước 5: Đơn hàng của tôi (afterEach chụp lại)
    await expect(page.getByText(o.orderNumber).first()).toBeVisible();
  });
});

// ───────────── Bước 4 (workflow con) ─────────────
test.describe('Bước 4 (workflow con): Thanh toán trực tuyến PayOS và hết hạn giữ đơn', () => {
  test.beforeEach(() => test.skip(!config.payosEnabled, 'Đặt PAYOS_ENABLED=true trong tests/.env khi PayOS đã cấu hình'));

  test('ST-PO-24: Đặt hàng thanh toán trực tuyến', async ({ page }) => {
    await asCustomerA(page, { withAddress: true });
    await buyNow(page, products.sandal);
    await choosePayment(page, 'ONLINE');
    await placeOrder(page);
    await expect(page.getByText(/Đã tạo đơn/)).toBeVisible();
    await snap(page, 'Bước 3 - cửa sổ mã QR');
    const o = await latestOrder(A);
    expect(o.orderStatus).toBe('AWAITING_PAYMENT');
    expect(await hasNotification(OWNER, 'Có đơn hàng online mới', o.id)).toBeFalsy();
  });

  test('ST-PO-25: Thanh toán thành công qua mã QR', async () => {
    test.fixme(true, 'Kiểm thủ công: cần quét QR và chuyển khoản thật qua PayOS.');
  });

  test('ST-PO-26: Đóng cửa sổ QR rồi thanh toán lại trong hạn', async () => {
    test.fixme(true, 'Kiểm thủ công: cần chuyển khoản thật qua PayOS.');
  });

  test('ST-PO-27: Không thanh toán trong 10 phút', async () => {
    test.skip(!config.runSlow, 'Test chờ 11 phút – đặt RUN_SLOW=true để chạy');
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

  test('ST-PO-28: Thanh toán sau khi đơn đã hết hạn', async () => {
    test.fixme(true, 'Kiểm thủ công: cần chuyển khoản thật vào đơn đã hết hạn.');
  });

  test('ST-PO-29: Khách hủy đơn ngay trong cửa sổ thanh toán', async ({ page }) => {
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

// ───────────── Bước 5 ─────────────
test.describe('Bước 5: Xác nhận đặt hàng (tồn kho, giữ hàng, phiên đăng nhập, mạng, bấm lặp)', () => {
  test('ST-PO-30: Hai khách cùng đặt món cuối cùng', async ({ page }) => {
    test.skip(!B, 'Cần tài khoản Khách B hợp lệ trong tests/.env (CUSTOMER_B_ID / CUSTOMER_B_PASSWORD)');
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

  test('ST-PO-31: Sản phẩm bị tắt bán online khi khách đang đặt', async ({ page }) => {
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

  test('ST-PO-32: Owner đổi giá khi khách đang đặt', async () => {
    test.fixme(true, 'Kiểm thủ công: cần Owner sửa giá biến thể trong màn hình Sản phẩm giữa lúc khách đang ở trang Đặt hàng.');
  });

  test('ST-PO-33: Cùng một khách đặt món cuối ở 2 tab', async ({ page, context }) => {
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

  test('ST-PO-34: Hết phiên đăng nhập khi đang đặt hàng', async ({ page }) => {
    await asCustomerA(page, { withAddress: true });
    await buyNow(page, products.sandal);
    const before = await orderCount(A);
    await pageApi(page).logout();
    const res = await placeOrder(page, { expectSuccess: false });
    expect([401, 403]).toContain(res.status());
    await expect(page.getByText(/đăng nhập/i).first()).toBeVisible();
    await expectNoNewOrder(before);
  });

  test('ST-PO-35: Tài khoản bị khóa khi đang đặt hàng', async ({ page }) => {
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

  test('ST-PO-36: Bấm Đặt hàng nhiều lần liên tiếp', async ({ page }) => {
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

  test('ST-PO-37: Mất mạng khi bấm Đặt hàng', async ({ page, context }) => {
    await asCustomerA(page, { withAddress: true });
    await buyNow(page, products.sandal);
    const before = await orderCount(A);
    await context.setOffline(true);
    await submitButton(page).click();
        await expect(page.getByText('Không kết nối được với hệ thống. Vui lòng thử lại.')).toBeVisible();
    await snap(page, 'Bước 2 - lỗi khi mất mạng');
    await expectNoNewOrder(before);
    await context.setOffline(false);
    await placeOrder(page);
    expect(await orderCount(A)).toBe(before + 1);
  });

  test('ST-PO-38: Tải lại trang Đặt hàng thành công', async ({ page }) => {
    await asCustomerA(page, { withAddress: true });
    await buyNow(page, products.sandal);
    await placeOrder(page);
    await expect(page).toHaveURL(/\/order-success/);
    const after = await orderCount(A);
    await page.reload();
    await expect(page).toHaveURL(/\/orders/);
    expect(await orderCount(A)).toBe(after);
  });

  test('ST-PO-39: Bấm Back sau khi đặt thành công', async ({ page }) => {
    await asCustomerA(page, { withAddress: true });
    await buyNow(page, products.sandal);
    await placeOrder(page);
    await expect(page).toHaveURL(/\/order-success/);
    const after = await orderCount(A);
    await page.goBack();
    await page.waitForTimeout(1500);
    expect(await orderCount(A)).toBe(after);
  });
});

// ───────────── Bước 6 ─────────────
test.describe('Bước 6: Thông báo và xem đơn sau khi đặt', () => {
  test('ST-PO-40: Owner và Family Member thấy đơn mới', async () => {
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

  test('ST-PO-41: Khách nhận thông báo đặt hàng thành công', async ({ page }) => {
    const o = await placeByApi();
    await expect.poll(() => hasNotification(A, 'Đặt hàng thành công', o.id)).toBeTruthy();
    await asCustomerA(page);
    await page.goto(`/orders/${o.id}`);
    await expect(page.getByText(o.orderNumber).first()).toBeVisible();
  });

  test('ST-PO-42: Khách khác mở đường dẫn đơn của Khách A', async ({ page }) => {
    test.skip(!B, 'Cần tài khoản Khách B hợp lệ trong tests/.env (CUSTOMER_B_ID / CUSTOMER_B_PASSWORD)');
    const o = await placeByApi();
    await loginAs(page, users.B);
    await page.goto(`/orders/${o.id}`);
    await expect(page.getByText('Không xem được đơn hàng')).toBeVisible();
    await expect(page.getByText(o.orderNumber)).toHaveCount(0);
  });

  test('ST-PO-43: Khách sửa id trên đường dẫn để dò đơn người khác', async () => {
    test.skip(!B, 'Cần tài khoản Khách B hợp lệ trong tests/.env (CUSTOMER_B_ID / CUSTOMER_B_PASSWORD)');
    const o = await placeByApi();
    const bOwn = await B.post('/api/checkout', checkoutBody());
    expect(bOwn.status).toBe(201);
    expect((await orderDetail(B, bOwn.body.id)).status).toBe(200);
    for (const id of [o.id, o.id - 1, o.id + 1].filter((x) => x > 0 && x !== bOwn.body.id)) {
      expect((await orderDetail(B, id)).status, `B mở được đơn ${id}`).toBeGreaterThanOrEqual(400);
    }
  });
});

// ───────────── Kiểm tra xuyên suốt ─────────────
test.describe('Kiểm tra xuyên suốt: gửi request giả mạo vào POST /api/checkout (Postman / DevTools)', () => {
  test('ST-PO-44: Không có cookie đăng nhập', async () => {
    const guest = await newApi();
    const before = await orderCount(A);
    const res = await guest.post('/api/checkout', checkoutBody());
    expect(res.status).toBe(401);
    await expectNoNewOrder(before);
  });

  test('ST-PO-45: Số lượng âm', async () => {
    await expect400(checkoutBody({ items: [{ productVariantId: sandal.detailId, quantity: -1 }] }), 'Số lượng phải lớn hơn 0.');
  });

  test('ST-PO-46: Số lượng = 0', async () => {
    await expect400(checkoutBody({ items: [{ productVariantId: sandal.detailId, quantity: 0 }] }), 'Số lượng phải lớn hơn 0.');
  });

  test('ST-PO-47: Mã biến thể không tồn tại', async () => {
    await expect400(checkoutBody({ items: [{ productVariantId: 999999, quantity: 1 }] }), 'Không tìm thấy sản phẩm.');
  });

  test('ST-PO-48: Mã biến thể bị bỏ trống', async () => {
    await expect400(checkoutBody({ items: [{ productVariantId: null, quantity: 1 }] }), 'Biến thể sản phẩm không hợp lệ.');
  });

  test('ST-PO-49: Đặt món trong giỏ của Khách B', async () => {
    test.skip(!B, 'Cần tài khoản Khách B hợp lệ trong tests/.env (CUSTOMER_B_ID / CUSTOMER_B_PASSWORD)');
    const bItem = await addToCart(B, sandal.detailId, 1);
    await expect400(checkoutBody({ items: undefined, cartItemIds: [bItem] }), 'Có sản phẩm không còn trong giỏ hàng.');
    expect(await getCart(B)).toHaveLength(1);
  });

  test('ST-PO-50: Dùng địa chỉ đã lưu của Khách B', async () => {
    test.skip(!B, 'Cần tài khoản Khách B hợp lệ trong tests/.env (CUSTOMER_B_ID / CUSTOMER_B_PASSWORD)');
    const bAddr = await saveAddress(B, savedAddr);
    await expect400(checkoutBody({ shippingAddress: undefined, shippingAddressId: bAddr }), 'Địa chỉ nhận hàng không hợp lệ.');
  });

  test('ST-PO-51: Gửi cả items lẫn cartItemIds', async () => {
    const aItem = await addToCart(A, jacket.detailId, 1);
    await expect400(checkoutBody({ cartItemIds: [aItem] }), 'Đơn hàng chưa có sản phẩm nào.');
  });

  test('ST-PO-52: Body rỗng', async () => {
    await expect400({}, 'Vui lòng chọn địa chỉ nhận hàng.');
  });

  test('ST-PO-53: JSON sai cú pháp', async () => {
    const before = await orderCount(A);
    const res = await A.post('/api/checkout', undefined, { rawBody: '{"items": [ {"productVariantId": 1,' });
    expect(res.status).toBe(400);
    await expectNoNewOrder(before);
  });

  test('ST-PO-54: Tự ghi giá và tổng tiền thấp', async () => {
    const body = checkoutBody({
      items: [{ productVariantId: sandal.detailId, quantity: 1, unitPrice: 1000 }],
      totalAmount: 1000
    });
    const res = await A.post('/api/checkout', body);
    expect(res.status).toBe(201);
    const o = (await orderDetail(A, res.body.id)).body;
    expect(o.totalAmount).toBe(sandal.price);
  });

  test('ST-PO-55: Mã khuyến mãi không tồn tại', async () => {
    await expect400(checkoutBody({ promotionId: 99999 }), 'Khuyến mãi không tồn tại.');
  });

  test('ST-PO-56: Dùng mã giảm theo sản phẩm như voucher', async () => {
    test.skip(!vouchers.SALE, 'Chưa khai báo PROMO_SALE_DEP trong tests/.env');
    await expect400(checkoutBody({ promotionId: vouchers.SALE }), 'Giảm giá sản phẩm được áp dụng tự động, không cần chọn mã.');
  });

  test('ST-PO-57: Tài khoản Owner gọi API đặt hàng', async () => {
    const res = await OWNER.post('/api/checkout', checkoutBody());
    if (res.status === 201) await cancelOrder(OWNER, res.body.id); // dọn nếu hệ thống lỡ cho phép
    expect(res.status, 'Owner không được đặt hàng online').toBe(403);
  });
});
