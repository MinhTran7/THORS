// System test (UI) of the Promotion screens against a mocked API (Vite dev server + Chromium).
// No backend and no database are used; the mock keeps a small promotion list in memory and records what the UI sends.
// Each ST-PROMO-xx scenario runs on a fresh page; the script prints one PASS/FAIL line per scenario and a JSON summary.
import assert from 'node:assert/strict';
import { spawn } from 'node:child_process';
import { mkdtemp, mkdir, writeFile } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { setTimeout as delay } from 'node:timers/promises';
import { chromium } from 'playwright';

const frontend = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const artifacts = process.env.PROMOTION_TEST_ARTIFACTS || (await mkdtemp(path.join(tmpdir(), 'thors-promotion-')));
await mkdir(artifacts, { recursive: true });
const PORT = 4181;
const baseURL = `http://127.0.0.1:${PORT}`;

// ---------------------------------------------------------------- time helpers (local time, like LocalDateTime)
const pad = (n) => String(n).padStart(2, '0');
const local = (d) => `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())}T${pad(d.getHours())}:${pad(d.getMinutes())}:00`;
const at = (days, hours = 0) => local(new Date(Date.now() + days * 86400000 + hours * 3600000));
const input = (days, hours = 0) => at(days, hours).slice(0, 16); // value for <input type="datetime-local">
const shown = (iso) => {
  const d = new Date(iso);
  return `${pad(d.getDate())}/${pad(d.getMonth() + 1)}/${d.getFullYear()} ${pad(d.getHours())}:${pad(d.getMinutes())}`;
};

// ---------------------------------------------------------------- mock data
const flags = (schedule, status) => {
  const active = status === 'ACTIVE';
  return {
    schedule,
    canEdit: schedule === 'UPCOMING',
    canAdjust: schedule === 'ONGOING',
    canEnable: !active && schedule !== 'ENDED',
    canDisable: active && schedule === 'UPCOMING',
    canEndEarly: active && schedule === 'ONGOING',
    canDelete: schedule === 'UPCOMING'
  };
};
const promo = (p) => ({
  description: null,
  minOrderValue: 0,
  maxDiscountAmount: null,
  usageLimit: null,
  usedCount: 0,
  applyScope: 'SELECTED',
  productIds: [],
  status: 'ACTIVE',
  ...p,
  ...flags(p.schedule, p.status || 'ACTIVE')
});
const seedPromotions = () => [
  promo({ promotionId: 11, type: 'PRODUCT_DISCOUNT', name: 'Sale hè rực rỡ', description: 'Giảm giá áo thun', discountType: 'PERCENT',
    discountValue: 20, productIds: [1], startDate: at(2), endDate: at(5), schedule: 'UPCOMING' }),
  promo({ promotionId: 12, type: 'PRODUCT_DISCOUNT', name: 'Flash sale cuối tuần', discountType: 'PERCENT', discountValue: 30,
    productIds: [2], startDate: at(-1), endDate: at(10), schedule: 'ONGOING' }),
  promo({ promotionId: 13, type: 'PRODUCT_DISCOUNT', name: 'Black Friday', discountType: 'FIXED', discountValue: 50000, applyScope: 'ALL',
    startDate: at(-10), endDate: at(-3), schedule: 'ENDED' }),
  promo({ promotionId: 14, type: 'PRODUCT_DISCOUNT', name: 'Sale tạm dừng', discountType: 'PERCENT', discountValue: 15, productIds: [3],
    startDate: at(3), endDate: at(6), schedule: 'UPCOMING', status: 'INACTIVE' }),
  promo({ promotionId: 21, type: 'ORDER_VOUCHER', name: 'Voucher 50K', discountType: 'FIXED', discountValue: 50000, minOrderValue: 300000,
    usageLimit: 100, usedCount: 12, applyScope: 'ALL', startDate: at(-1), endDate: at(2), schedule: 'ONGOING' }),
  promo({ promotionId: 22, type: 'ORDER_VOUCHER', name: 'Giảm 10% đơn đầu', discountType: 'PERCENT', discountValue: 10, minOrderValue: 200000,
    maxDiscountAmount: 30000, usageLimit: 50, applyScope: 'ALL', startDate: at(3), endDate: at(20), schedule: 'UPCOMING' })
];
const products = [
  { productId: 1, productName: 'Áo thun', sku: 'AT01', categoryId: 1, status: 'ACTIVE', minPrice: 199000, maxPrice: 199000, totalStock: 20 },
  { productId: 2, productName: 'Quần jean', sku: 'QJ01', categoryId: 1, status: 'ACTIVE', minPrice: 350000, maxPrice: 350000, totalStock: 5 },
  { productId: 3, productName: 'Áo khoác', sku: 'AK01', categoryId: 1, status: 'ACTIVE', minPrice: 500000, maxPrice: 500000, totalStock: 8 },
  { productId: 5, productName: 'Váy cũ', sku: 'VC01', categoryId: 1, status: 'INACTIVE', minPrice: 100000, maxPrice: 100000, totalStock: 0 }
];
// Customer side: vouchers in the wallet (VoucherView) and usable vouchers for checkout (PromotionView)
const wallet = [
  { promotionId: 21, name: 'Voucher 50K', description: 'Cho mọi đơn online', discountType: 'FIXED', discountValue: 50000, minOrderValue: 300000,
    maxDiscountAmount: null, startDate: at(-1), endDate: at(2, 2), remaining: 88 },
  { promotionId: 23, name: 'Giảm 10% tối đa 30K', description: null, discountType: 'PERCENT', discountValue: 10, minOrderValue: 300000,
    maxDiscountAmount: 30000, startDate: at(-1), endDate: at(20), remaining: 40 },
  { promotionId: 22, name: 'Giảm 10% đơn đầu', description: null, discountType: 'PERCENT', discountValue: 10, minOrderValue: 200000,
    maxDiscountAmount: 30000, startDate: at(3), endDate: at(20), remaining: 50 }
];
const checkoutVouchers = [
  promo({ promotionId: 23, type: 'ORDER_VOUCHER', name: 'Giảm 10% tối đa 30K', discountType: 'PERCENT', discountValue: 10, minOrderValue: 300000,
    maxDiscountAmount: 30000, usageLimit: 50, applyScope: 'ALL', startDate: at(-1), endDate: at(20), schedule: 'ONGOING' }),
  promo({ promotionId: 24, type: 'ORDER_VOUCHER', name: 'Giảm 100K đơn 1 triệu', discountType: 'FIXED', discountValue: 100000,
    minOrderValue: 1000000, usageLimit: 50, applyScope: 'ALL', startDate: at(-1), endDate: at(20), schedule: 'ONGOING' })
];

// ---------------------------------------------------------------- mock API state
let promotions = seedPromotions();
const calls = [];
const bodies = [];
const pageErrors = [];
let rejectDelete = false;

function reset() {
  promotions = seedPromotions();
  calls.length = 0;
  bodies.length = 0;
  rejectDelete = false;
}
const sent = (method, endpoint) => bodies.filter((b) => b.method === method && b.endpoint === endpoint);
const called = (prefix) => calls.some((c) => c.startsWith(prefix));

async function handle(route, role) {
  const request = route.request();
  const url = new URL(request.url());
  const endpoint = url.pathname;
  const method = request.method();
  calls.push(`${method} ${endpoint}${url.search}`);
  let body;
  try {
    body = request.postDataJSON();
  } catch {
    body = undefined;
  }
  if (method !== 'GET') bodies.push({ method, endpoint, body });
  const json = (data, status = 200) => route.fulfill({ status, contentType: 'application/json', body: JSON.stringify(data) });
  const empty = (status = 204) => route.fulfill({ status, body: '' });
  const ids = { ...(role === 'OWNER' ? { id: 1 } : role === 'CUSTOMER' ? { id: 5 } : { id: 7 }) };

  if (endpoint === '/api/auth/me')
    return json({ ...ids, role, fullName: 'THORS Test', email: 'test@thors.vn', phone: '0901234567', status: 'ACTIVE' });
  if (endpoint === '/api/auth/csrf') return json({ headerName: 'X-CSRF-TOKEN', token: 't' });
  if (endpoint === '/api/products') return json(products);
  if (endpoint === '/api/categories') return json([{ categoryId: 1, categoryName: 'Thời trang', status: 'ACTIVE', parentId: null }]);
  if (endpoint === '/api/shop/vouchers') return json(wallet);

  if (endpoint === '/api/promotions' && method === 'GET') return json(role === 'CUSTOMER' ? checkoutVouchers : promotions);
  if (endpoint === '/api/promotions' && method === 'POST') {
    if (body.name.includes('Trùng'))
      return json({ code: 'PROMOTION_PRODUCT_OVERLAP', message: 'Có sản phẩm đang thuộc khuyến mãi “Sale ẩn” trong cùng thời gian.' }, 400);
    const id = 30 + promotions.length;
    promotions.unshift(promo({ ...body, promotionId: id, usedCount: 0, schedule: 'UPCOMING' }));
    return empty(201);
  }
  const m = endpoint.match(/^\/api\/promotions\/(\d+)(\/.*)?$/);
  if (m) {
    const id = Number(m[1]);
    const sub = m[2] || '';
    const p = promotions.find((x) => x.promotionId === id);
    if (sub === '/sales') return json({ orderCount: 0, quantity: 0, discountTotal: 0, revenue: 0, orders: [] });
    if (sub === '/orders') return json({ orderCount: 0, discountTotal: 0, revenue: 0, remaining: p?.usageLimit ?? null, orders: [] });
    if (!p) return json({ code: 'PROMOTION_NOT_FOUND', message: 'Không tìm thấy khuyến mãi.' }, 404);
    if (method === 'GET' && !sub) return json(p);
    if (method === 'PUT' && !sub) {
      Object.assign(p, body);
      return empty();
    }
    if (method === 'PATCH' && sub === '/adjust') {
      p.endDate = body.endDate;
      return empty();
    }
    if (method === 'PATCH' && sub === '/status') {
      Object.assign(p, { status: body.status }, flags(p.schedule, body.status));
      return empty();
    }
    if (method === 'POST' && sub === '/end') {
      Object.assign(p, { endDate: at(0) }, flags('ENDED', p.status));
      return empty();
    }
    if (method === 'DELETE' && !sub) {
      if (rejectDelete)
        return json({ code: 'PROMOTION_NOT_DELETABLE', message: 'Chỉ xóa được khuyến mãi sắp diễn ra và chưa có đơn nào sử dụng.' }, 400);
      promotions = promotions.filter((x) => x !== p);
      return empty();
    }
  }

  // Checkout (customer)
  if (endpoint === '/api/cart')
    return json({ items: [{ id: 41, productName: 'Áo khoác', size: 'L', color: 'Đen', unitPrice: 400000, quantity: 1 }] });
  if (endpoint === '/api/addresses')
    return json([{ id: 3, recipientName: 'Nguyễn Văn An', phone: '0901234567', provinceName: 'Hà Nội', wardName: 'Phường Ba Đình',
      addressDetail: '12 Kim Mã', isDefault: true }]);
  if (endpoint === '/api/checkout' && method === 'POST') return json({ id: 501, orderNumber: 'ORD-501', totalAmount: 370000 });

  if (method === 'GET') return json({});
  return empty();
}

// ---------------------------------------------------------------- runner
const server = spawn(process.execPath, [path.join(frontend, 'node_modules/vite/bin/vite.js'), '--host', '127.0.0.1', '--port', String(PORT), '--strictPort'], {
  cwd: frontend,
  stdio: 'pipe'
});
let serverLog = '';
server.stdout.on('data', (d) => (serverLog += d));
server.stderr.on('data', (d) => (serverLog += d));

const results = [];
let browser;

async function open(role, startPath, init) {
  const context = await browser.newContext({ viewport: { width: 1440, height: 1000 }, locale: 'vi-VN' });
  if (init) await context.addInitScript(init);
  await context.route('**/api/**', (route) => handle(route, role));
  await context.route('https://provinces.open-api.vn/**', (route) =>
    route.fulfill({ status: 200, contentType: 'application/json', body: '[]' })
  );
  const page = await context.newPage();
  page.on('pageerror', (e) => pageErrors.push(`${role} ${startPath}: ${e.message}`));
  await page.goto(`${baseURL}${startPath}`);
  return { context, page };
}

async function scenario(id, name, role, startPath, fn, init) {
  reset();
  let ctx;
  try {
    ctx = await open(role, startPath, init);
    await fn(ctx.page);
    results.push({ id, name, result: 'Passed' });
    console.log(`PASS ${id} ${name}`);
  } catch (e) {
    results.push({ id, name, result: 'Failed', error: String(e.message).split('\n')[0] });
    console.log(`FAIL ${id} ${name}\n     ${e.message}`);
    await ctx?.page.screenshot({ path: path.join(artifacts, `${id}.png`), fullPage: true }).catch(() => {});
  } finally {
    await ctx?.context.close();
  }
}

const row = (page, name) => page.getByRole('link', { name: `Xem chi tiết ${name}`, exact: true });
const openMenu = async (page, name) => {
  await row(page, name).getByRole('button', { name: 'Tùy chọn khác' }).click();
};
const heading = (page, name) => page.getByRole('heading', { name, exact: true }).waitFor();
const visible = (page, text) => page.getByText(text, { exact: true }).first().waitFor();

try {
  let ready = false;
  for (let i = 0; i < 120 && !ready; i++) {
    try {
      ready = (await fetch(baseURL)).ok;
    } catch {
      await delay(250);
    }
  }
  assert.ok(ready, `Vite did not start: ${serverLog}`);
  browser = await chromium.launch({
    headless: true,
    args: ['--no-sandbox'],
    ...(process.env.PLAYWRIGHT_CHANNEL ? { channel: process.env.PLAYWRIGHT_CHANNEL } : {}),
    ...(process.env.PLAYWRIGHT_CHROMIUM_EXECUTABLE_PATH ? { executablePath: process.env.PLAYWRIGHT_CHROMIUM_EXECUTABLE_PATH } : {})
  });

  // ST-PROMO-01 ---------------------------------------------------------------------------------------------------
  await scenario('ST-PROMO-01', 'Owner sees the product promotion list', 'OWNER', '/promotions', async (page) => {
    await heading(page, 'Khuyến mãi sản phẩm');
    for (const name of ['Sale hè rực rỡ', 'Flash sale cuối tuần', 'Black Friday', 'Sale tạm dừng']) await row(page, name).waitFor();
    assert.equal(await row(page, 'Voucher 50K').count(), 0, 'online vouchers are not in the product list');
    const summer = row(page, 'Sale hè rực rỡ');
    for (const text of ['20%', 'Sắp diễn ra', 'Đang bật', 'Giảm giá áo thun', `đến ${shown(promotions[0].endDate)}`])
      await summer.getByText(text, { exact: true }).waitFor();
    await row(page, 'Flash sale cuối tuần').getByText('Đang diễn ra', { exact: true }).waitFor();
    await row(page, 'Black Friday').getByText('50.000 đ', { exact: true }).waitFor();
    assert.equal(await row(page, 'Black Friday').getByText('Đã kết thúc', { exact: true }).count(), 2, 'schedule badge + status');
    await row(page, 'Sale tạm dừng').getByText('Đang tắt', { exact: true }).waitFor();
    await page.getByRole('button', { name: 'Thêm khuyến mãi sản phẩm' }).waitFor();
    assert.ok(called('GET /api/promotions'), 'list comes from GET /api/promotions');
    await page.screenshot({ path: path.join(artifacts, 'promotion-list.png'), fullPage: true });
  });

  // ST-PROMO-02 ---------------------------------------------------------------------------------------------------
  await scenario('ST-PROMO-02', 'Search and filter the promotion list', 'OWNER', '/promotions', async (page) => {
    await row(page, 'Sale hè rực rỡ').waitFor();
    const search = page.getByPlaceholder('Tìm theo tên khuyến mãi...');
    await search.fill('FLASH');
    await row(page, 'Flash sale cuối tuần').waitFor();
    assert.equal(await page.getByRole('link', { name: /^Xem chi tiết/ }).count(), 1, 'search is case-insensitive and filters rows');
    await search.fill('không có');
    await visible(page, 'Không có chương trình khuyến mãi nào phù hợp.');
    await page.getByRole('button', { name: 'Bỏ lọc', exact: true }).click();
    assert.equal(await page.getByRole('link', { name: /^Xem chi tiết/ }).count(), 4);
    await page.locator('.MuiSelect-select').nth(0).click();
    await page.getByRole('option', { name: 'Đã kết thúc', exact: true }).click();
    await row(page, 'Black Friday').waitFor();
    assert.equal(await page.getByRole('link', { name: /^Xem chi tiết/ }).count(), 1, 'schedule filter');
    await page.getByRole('button', { name: 'Bỏ lọc', exact: true }).click();
    await page.locator('.MuiSelect-select').nth(1).click();
    await page.getByRole('option', { name: 'Đang tắt', exact: true }).click();
    await row(page, 'Sale tạm dừng').waitFor();
    assert.equal(await page.getByRole('link', { name: /^Xem chi tiết/ }).count(), 2, 'status filter: inactive + ended');
    await row(page, 'Black Friday').waitFor();
    assert.equal(calls.filter((c) => c === 'GET /api/promotions').length, 1, 'filtering is done in the browser');
  });

  // ST-PROMO-03 ---------------------------------------------------------------------------------------------------
  await scenario('ST-PROMO-03', 'Add a product discount', 'OWNER', '/promotions/add', async (page) => {
    await heading(page, 'Thêm khuyến mãi sản phẩm');
    await page.getByLabel('Tên chương trình', { exact: true }).fill('Sale áo thun cuối năm');
    await page.getByLabel('Mô tả (không bắt buộc)', { exact: true }).fill('Giảm sâu áo thun');
    await page.getByLabel('Bắt đầu', { exact: true }).fill(input(20));
    await page.getByLabel('Kết thúc', { exact: true }).fill(input(25));
    await page.getByRole('button', { name: '20%', exact: true }).click();
    assert.equal(await page.getByLabel('Giảm bao nhiêu phần trăm', { exact: true }).inputValue(), '20');
    await page.getByText('Áo thun', { exact: true }).click();
    await visible(page, 'Đã chọn 1 sản phẩm');
    await visible(page, '159.200 đ'); // giá sau giảm 199.000 - 20%
    assert.equal(await page.getByText('Váy cũ', { exact: true }).count(), 0, 'inactive products are not offered');
    await page.getByRole('button', { name: 'Tạo khuyến mãi sản phẩm' }).click();
    await heading(page, 'Khuyến mãi sản phẩm');
    await row(page, 'Sale áo thun cuối năm').waitFor();
    const [post] = sent('POST', '/api/promotions');
    assert.ok(post, 'POST /api/promotions was sent');
    const { openedAt, ...rest } = post.body;
    assert.deepEqual(rest, {
      type: 'PRODUCT_DISCOUNT', name: 'Sale áo thun cuối năm', description: 'Giảm sâu áo thun', discountType: 'PERCENT', discountValue: 20,
      minOrderValue: 0, maxDiscountAmount: null, usageLimit: null, applyScope: 'SELECTED', productIds: [1], startDate: input(20), endDate: input(25)
    });
    assert.match(openedAt, /^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}$/, 'form sends the time it was opened');
  });

  // ST-PROMO-04 ---------------------------------------------------------------------------------------------------
  await scenario('ST-PROMO-04', 'Form shows the value rules before sending', 'OWNER', '/promotions/add', async (page) => {
    await heading(page, 'Thêm khuyến mãi sản phẩm');
    await page.getByRole('button', { name: 'Tạo khuyến mãi sản phẩm' }).click();
    for (const text of ['Vui lòng nhập tên chương trình.', 'Vui lòng chọn thời gian bắt đầu.', 'Vui lòng chọn thời gian kết thúc.',
      'Vui lòng nhập mức giảm.', 'Vui lòng chọn ít nhất một sản phẩm.'])
      await visible(page, text);
    const value = page.getByLabel('Giảm bao nhiêu phần trăm', { exact: true });
    await value.fill('150');
    await visible(page, 'Mức giảm theo phần trăm tối đa là 100%.');
    await value.fill('abc');
    assert.equal(await value.inputValue(), '', 'only digits are accepted');
    await page.getByLabel('Bắt đầu', { exact: true }).fill(input(-1));
    await visible(page, 'Bạn không thể đặt thời gian bắt đầu trước thời gian tạo mã.');
    await page.getByLabel('Bắt đầu', { exact: true }).fill(input(5));
    await page.getByLabel('Kết thúc', { exact: true }).fill(input(4));
    await visible(page, 'Thời gian kết thúc phải sau thời gian bắt đầu.');
    await page.getByRole('button', { name: 'Số tiền', exact: true }).click();
    const money = page.getByLabel('Giảm bao nhiêu tiền', { exact: true });
    await money.fill('25000');
    assert.equal(await money.inputValue(), '25.000', 'money is shown with thousand separators');
    assert.equal(await page.getByRole('button', { name: '20%', exact: true }).count(), 0, 'percent presets hidden for fixed amount');
    assert.equal(sent('POST', '/api/promotions').length, 0, 'nothing is sent while the form has errors');
  });

  // ST-PROMO-05 ---------------------------------------------------------------------------------------------------
  await scenario('ST-PROMO-05', 'Overlapping product promotion is blocked', 'OWNER', '/promotions/add', async (page) => {
    await heading(page, 'Thêm khuyến mãi sản phẩm');
    await page.getByLabel('Tên chương trình', { exact: true }).fill('Sale Trùng lịch');
    await page.getByLabel('Bắt đầu', { exact: true }).fill(input(1));
    await page.getByLabel('Kết thúc', { exact: true }).fill(input(3));
    await page.getByRole('button', { name: '10%', exact: true }).click();
    await visible(page, `Đang thuộc KM “Flash sale cuối tuần” (${shown(promotions[1].startDate)} – ${shown(promotions[1].endDate)})`);
    await visible(page, `Đang thuộc KM “Sale hè rực rỡ” (${shown(promotions[0].startDate)} – ${shown(promotions[0].endDate)})`);
    await page.getByText('Quần jean', { exact: true }).click();
    await visible(page, 'Đã chọn 0 sản phẩm'); // busy product cannot be ticked
    await page.getByText('Áo khoác', { exact: true }).click();
    await visible(page, 'Đã chọn 1 sản phẩm');
    await page.getByRole('button', { name: 'Tạo khuyến mãi sản phẩm' }).click();
    await visible(page, 'Có sản phẩm đang thuộc khuyến mãi “Sale ẩn” trong cùng thời gian.');
    assert.equal(new URL(page.url()).pathname, '/promotions/add', 'stays on the form');
    assert.deepEqual(sent('POST', '/api/promotions')[0].body.productIds, [3]);
  });

  // ST-PROMO-06 ---------------------------------------------------------------------------------------------------
  await scenario('ST-PROMO-06', 'Edit depends on the schedule (full edit / extend only / blocked)', 'OWNER', '/promotions', async (page) => {
    // Upcoming: full edit -> PUT
    await row(page, 'Sale hè rực rỡ').getByRole('button', { name: 'Chỉnh sửa' }).click();
    await heading(page, 'Chỉnh sửa khuyến mãi sản phẩm');
    const name = page.getByLabel('Tên chương trình', { exact: true });
    assert.equal(await name.inputValue(), 'Sale hè rực rỡ');
    await name.fill('Sale hè rực rỡ 2');
    await page.getByRole('button', { name: 'Lưu thay đổi' }).click();
    await heading(page, 'Chi tiết khuyến mãi sản phẩm');
    const [put] = sent('PUT', '/api/promotions/11');
    assert.ok(put, 'PUT /api/promotions/11 sent');
    assert.equal(put.body.name, 'Sale hè rực rỡ 2');
    assert.deepEqual(put.body.productIds, [1]);
    // Ongoing: only the end date -> PATCH /adjust
    await page.goto(`${baseURL}/promotions`);
    await row(page, 'Flash sale cuối tuần').getByRole('button', { name: 'Chỉnh sửa' }).click();
    await visible(page, 'Khuyến mãi sản phẩm đang diễn ra nên chỉ được gia hạn thời gian kết thúc.');
    assert.ok(await page.getByLabel('Tên chương trình', { exact: true }).isDisabled(), 'name locked while running');
    assert.ok(await page.getByLabel('Bắt đầu', { exact: true }).isDisabled(), 'start locked while running');
    await page.getByLabel('Kết thúc', { exact: true }).fill(input(15));
    await page.getByRole('button', { name: 'Lưu thay đổi' }).click();
    await heading(page, 'Chi tiết khuyến mãi sản phẩm');
    assert.deepEqual(sent('PATCH', '/api/promotions/12/adjust')[0]?.body, { endDate: input(15), usageLimit: null });
    assert.equal(sent('PUT', '/api/promotions/12').length, 0);
    // Ended: blocked with a reason
    await page.goto(`${baseURL}/promotions`);
    await row(page, 'Black Friday').getByRole('button', { name: 'Chỉnh sửa' }).click();
    await visible(page, 'Không thể thực hiện');
    await visible(page, 'Khuyến mãi đã kết thúc nên không thể chỉnh sửa.');
    assert.equal(new URL(page.url()).pathname, '/promotions');
  });

  // ST-PROMO-07 ---------------------------------------------------------------------------------------------------
  await scenario('ST-PROMO-07', 'Turn a promotion off and on', 'OWNER', '/promotions', async (page) => {
    await openMenu(page, 'Sale hè rực rỡ');
    await page.getByRole('menuitem', { name: 'Tắt khuyến mãi' }).click();
    const dialog = page.getByRole('dialog');
    await dialog.getByText('Tắt khuyến mãi?', { exact: true }).waitFor();
    await dialog.getByRole('button', { name: 'Xác nhận', exact: true }).click();
    await row(page, 'Sale hè rực rỡ').getByText('Đang tắt', { exact: true }).waitFor();
    assert.deepEqual(sent('PATCH', '/api/promotions/11/status')[0]?.body, { status: 'INACTIVE' });
    await openMenu(page, 'Sale tạm dừng');
    await page.getByRole('menuitem', { name: 'Bật khuyến mãi' }).click();
    await page.getByRole('dialog').getByText('Bật khuyến mãi?', { exact: true }).waitFor();
    await page.getByRole('dialog').getByRole('button', { name: 'Xác nhận', exact: true }).click();
    await row(page, 'Sale tạm dừng').getByText('Đang bật', { exact: true }).waitFor();
    assert.deepEqual(sent('PATCH', '/api/promotions/14/status')[0]?.body, { status: 'ACTIVE' });
    // Running: cannot be turned off, the UI explains why and sends nothing
    await openMenu(page, 'Flash sale cuối tuần');
    await page.getByRole('menuitem', { name: 'Tắt khuyến mãi' }).click();
    await visible(page, 'Khuyến mãi đang diễn ra nên không thể tắt. Dùng "Kết thúc sớm" nếu cần dừng ngay.');
    assert.equal(sent('PATCH', '/api/promotions/12/status').length, 0);
  });

  // ST-PROMO-08 ---------------------------------------------------------------------------------------------------
  await scenario('ST-PROMO-08', 'End a running promotion early', 'OWNER', '/promotions', async (page) => {
    await openMenu(page, 'Sale hè rực rỡ');
    assert.equal(await page.getByRole('menuitem', { name: 'Kết thúc sớm' }).count(), 0, 'not offered for upcoming promotions');
    await page.keyboard.press('Escape');
    await openMenu(page, 'Flash sale cuối tuần');
    await page.getByRole('menuitem', { name: 'Kết thúc sớm' }).click();
    const dialog = page.getByRole('dialog');
    await dialog.getByText('Kết thúc sớm?', { exact: true }).waitFor();
    await dialog.getByText('Giá sản phẩm trở về giá gốc ngay. Các đơn đã đặt vẫn giữ mức giảm. Chỉ dùng khi nhập sai.', { exact: true }).waitFor();
    await dialog.getByRole('button', { name: 'Xác nhận', exact: true }).click();
    await row(page, 'Flash sale cuối tuần').getByText('Đã kết thúc', { exact: true }).first().waitFor();
    assert.equal(sent('POST', '/api/promotions/12/end').length, 1);
  });

  // ST-PROMO-09 ---------------------------------------------------------------------------------------------------
  await scenario('ST-PROMO-09', 'Delete an upcoming promotion', 'OWNER', '/promotions', async (page) => {
    await openMenu(page, 'Flash sale cuối tuần');
    assert.equal(await page.getByRole('menuitem', { name: 'Xóa' }).count(), 0, 'running promotions cannot be deleted');
    await page.keyboard.press('Escape');
    await openMenu(page, 'Sale hè rực rỡ');
    await page.getByRole('menuitem', { name: 'Xóa' }).click();
    await page.getByRole('dialog').getByText('Xóa khuyến mãi?', { exact: true }).waitFor();
    await page.getByRole('dialog').getByRole('button', { name: 'Xác nhận', exact: true }).click();
    await page.getByRole('link', { name: 'Xem chi tiết Sale hè rực rỡ', exact: true }).waitFor({ state: 'detached' });
    assert.equal(sent('DELETE', '/api/promotions/11').length, 1);
    // Backend refuses (promotion already used by an order): message shown, row kept
    rejectDelete = true;
    await openMenu(page, 'Sale tạm dừng');
    await page.getByRole('menuitem', { name: 'Xóa' }).click();
    await page.getByRole('dialog').getByRole('button', { name: 'Xác nhận', exact: true }).click();
    await visible(page, 'Chỉ xóa được khuyến mãi sắp diễn ra và chưa có đơn nào sử dụng.');
    await page.getByRole('button', { name: 'Đã hiểu', exact: true }).click();
    await row(page, 'Sale tạm dừng').waitFor();
    assert.equal(sent('DELETE', '/api/promotions/14').length, 1);
  });

  // ST-PROMO-10 ---------------------------------------------------------------------------------------------------
  await scenario('ST-PROMO-10', 'Add an online voucher', 'OWNER', '/order-discounts', async (page) => {
    await heading(page, 'Mã giảm giá online');
    await row(page, 'Voucher 50K').getByText('12/100 lượt', { exact: true }).waitFor();
    await row(page, 'Voucher 50K').getByText('Đơn từ 300.000 đ', { exact: true }).waitFor();
    assert.equal(await row(page, 'Sale hè rực rỡ').count(), 0, 'product promotions are not in the voucher list');
    await page.getByRole('button', { name: 'Thêm mã giảm giá' }).click();
    await heading(page, 'Thêm mã giảm giá');
    await page.getByLabel('Giảm tối đa (không bắt buộc)', { exact: true }).waitFor();
    await page.getByRole('button', { name: 'Số tiền', exact: true }).click();
    assert.equal(await page.getByLabel('Giảm tối đa (không bắt buộc)', { exact: true }).count(), 0, 'cap only for percent vouchers');
    await page.getByLabel('Tên chương trình', { exact: true }).fill('Voucher Tết 50K');
    await page.getByLabel('Bắt đầu', { exact: true }).fill(input(1));
    await page.getByLabel('Kết thúc', { exact: true }).fill(input(8));
    await page.getByLabel('Giảm bao nhiêu tiền', { exact: true }).fill('300000');
    await page.getByLabel('Cho đơn hàng từ', { exact: true }).fill('300000');
    await page.getByRole('button', { name: 'Tạo mã giảm giá' }).click();
    await visible(page, 'Số tiền giảm phải nhỏ hơn giá trị đơn tối thiểu.');
    await visible(page, 'Vui lòng nhập giới hạn lượt dùng.');
    assert.equal(sent('POST', '/api/promotions').length, 0);
    await page.getByLabel('Giảm bao nhiêu tiền', { exact: true }).fill('50000');
    await page.getByLabel('Số lượt', { exact: true }).fill('100');
    await page.getByRole('button', { name: 'Tạo mã giảm giá' }).click();
    await heading(page, 'Mã giảm giá online');
    await row(page, 'Voucher Tết 50K').waitFor();
    const { openedAt, ...rest } = sent('POST', '/api/promotions')[0].body;
    assert.deepEqual(rest, {
      type: 'ORDER_VOUCHER', name: 'Voucher Tết 50K', description: null, discountType: 'FIXED', discountValue: 50000, minOrderValue: 300000,
      maxDiscountAmount: null, usageLimit: 100, applyScope: 'ALL', productIds: [], startDate: input(1), endDate: input(8)
    });
    assert.ok(openedAt);
  });

  // ST-PROMO-11 ---------------------------------------------------------------------------------------------------
  await scenario('ST-PROMO-11', 'Customer voucher wallet', 'CUSTOMER', '/promotions', async (page) => {
    await visible(page, 'Kho voucher');
    for (const name of ['Voucher 50K', 'Giảm 10% tối đa 30K', 'Giảm 10% đơn đầu']) await page.getByRole('heading', { name, exact: true }).waitFor();
    assert.ok(called('GET /api/shop/vouchers'), 'wallet loads /api/shop/vouchers');
    assert.ok(!called('GET /api/promotions'), 'customer does not load the owner list');
    await visible(page, 'Còn 2 ngày');
    await visible(page, `Bắt đầu ${shown(wallet[2].startDate)}`);
    await page.getByRole('tab', { name: /Sắp diễn ra/ }).click();
    await page.getByRole('heading', { name: 'Giảm 10% đơn đầu', exact: true }).waitFor();
    assert.equal(await page.getByRole('heading', { name: 'Voucher 50K', exact: true }).count(), 0);
    await page.getByRole('tab', { name: /Tất cả/ }).click();
    await page.getByPlaceholder('Tìm theo tên ưu đãi...').fill('50k');
    await page.getByRole('heading', { name: 'Voucher 50K', exact: true }).waitFor();
    assert.equal(await page.getByRole('heading', { level: 3 }).count(), 1, 'search filters the wallet');
    await page.getByRole('button', { name: 'Điều kiện', exact: true }).click();
    const dialog = page.getByRole('dialog');
    for (const text of ['Đơn tối thiểu', '300.000 đ', 'Toàn bộ đơn hàng', 'Lượt còn lại', '88']) await dialog.getByText(text, { exact: true }).waitFor();
  });

  // ST-PROMO-12 ---------------------------------------------------------------------------------------------------
  await scenario('ST-PROMO-12', 'Customer applies a voucher at checkout', 'CUSTOMER', '/checkout', async (page) => {
    await visible(page, 'Mã giảm giá');
    await page.getByText('Tạm tính', { exact: true }).waitFor();
    assert.match(await page.locator('body').innerText(), /Tạm tính\s*400\.000\s₫/, 'subtotal before voucher');
    await page.getByRole('button', { name: 'Chọn mã', exact: true }).click();
    const dialog = page.getByRole('dialog');
    await dialog.getByText('Chọn mã giảm giá', { exact: true }).waitFor();
    await dialog.getByText('Giảm 100K đơn 1 triệu', { exact: true }).click(); // not eligible: order below 1.000.000
    await dialog.getByText('Giảm 100K đơn 1 triệu', { exact: true }).waitFor();
    await dialog.getByText('Giảm 10% tối đa 30K', { exact: true }).click();
    await dialog.waitFor({ state: 'hidden' });
    await visible(page, 'Giảm giá voucher');
    const summary = await page.locator('body').innerText();
    assert.match(summary, /-30\.000\s₫/, 'discount capped at 30.000 (10% of 400.000 = 40.000)');
    assert.match(summary, /Tổng thanh toán\s*370\.000\s₫/, 'total after voucher');
    await page.getByRole('button', { name: /Đặt hàng/ }).first().click();
    await page.waitForURL(/order-success/);
    const [order] = sent('POST', '/api/checkout');
    assert.equal(order?.body.promotionId, 23, 'voucher id is sent with the order');
    assert.deepEqual(order.body.cartItemIds, [41]);
    assert.equal(order.body.shippingAddressId, 3);
  }, () => sessionStorage.setItem('thors:checkout', JSON.stringify({ itemIds: [41] })));

  // ST-PROMO-13 ---------------------------------------------------------------------------------------------------
  await scenario('ST-PROMO-13', 'Only the Owner can manage promotions', 'FAMILY_MEMBER', '/promotions/add', async (page) => {
    await page.waitForURL((u) => u.pathname === '/in-store-sales');
    for (const target of ['/promotions', '/order-discounts', '/promotions/11/edit']) {
      await page.goto(`${baseURL}${target}`);
      await page.waitForURL((u) => u.pathname === '/in-store-sales');
    }
    assert.equal(await page.getByRole('heading', { name: 'Thêm khuyến mãi sản phẩm' }).count(), 0);
    assert.ok(!called('GET /api/promotions'), 'no promotion data requested for a family member');
    const customer = await open('CUSTOMER', '/order-discounts');
    try {
      await customer.page.waitForURL((u) => u.pathname === '/');
      await customer.page.goto(`${baseURL}/promotions/add`);
      await customer.page.waitForURL((u) => u.pathname === '/');
    } finally {
      await customer.context.close();
    }
    assert.equal(sent('POST', '/api/promotions').length, 0);
  });
} finally {
  await browser?.close();
  server.kill();
}

const passed = results.filter((r) => r.result === 'Passed').length;
const summary = { passed, failed: results.length - passed, results, pageErrors };
await writeFile(path.join(artifacts, 'promotion-ui-results.json'), JSON.stringify(summary, null, 2));
console.log(JSON.stringify(summary, null, 2));
console.log(`Promotion UI: ${passed}/${results.length} passed. Artifacts: ${artifacts}`);
if (passed !== results.length) process.exitCode = 1;
