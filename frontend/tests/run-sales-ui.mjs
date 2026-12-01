// System (UI) test of the In-Store Sales screens (Bán tại quầy / POS, Danh sách hóa đơn, Chi tiết hóa đơn)
// against a mocked API (Vite dev server + Chromium). No backend and no database are used; the mock only
// answers like the backend (InStoreSalesController, warehouse barcode lookup, PayOS) and records what the UI sends.
// Each ST-POS-xx case is one scenario below; a summary with Passed/Failed per case is printed at the end.
// Run: cd frontend && node tests/run-sales-ui.mjs
import assert from 'node:assert/strict';
import { spawn } from 'node:child_process';
import { mkdtemp, mkdir, writeFile } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { setTimeout as delay } from 'node:timers/promises';
import { chromium } from 'playwright';

const frontend = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const artifacts = process.env.SALES_TEST_ARTIFACTS || (await mkdtemp(path.join(tmpdir(), 'thors-sales-')));
await mkdir(artifacts, { recursive: true });
const PORT = 4182;
const baseURL = `http://127.0.0.1:${PORT}`;

// ---------- fixture data (shape of the real API responses) ----------
const products = [
  { productId: 10, productName: 'Áo thun', status: 'ACTIVE', description: '', primaryImageUrl: '' },
  { productId: 11, productName: 'Quần jean', status: 'ACTIVE', description: '', primaryImageUrl: '' }
];
const variants = {
  TH000001: { detail_id: 1, product_id: 10, product_name: 'Áo thun', color: 'Đen', size: 'M', price: 150000, stock_quantity: 5 },
  TH000002: { detail_id: 2, product_id: 10, product_name: 'Áo thun', color: 'Đen', size: 'L', price: 150000, stock_quantity: 2 },
  TH000003: { detail_id: 3, product_id: 11, product_name: 'Quần jean', color: 'Xanh', size: '30', price: 300000, stock_quantity: 3 }
};
const inventoryItems = Object.entries(variants).map(([barcode, v]) => ({
  ...v, barcode, available_quantity: v.detail_id === 2 ? 0 : v.stock_quantity, status: 'ACTIVE'
}));

function makeState(overrides = {}) {
  return {
    // giá sau khuyến mãi / số còn bán được theo biến thể (GET /api/sales/in-store/prices/{productId})
    price: { 1: 150000, 2: 150000, 3: 300000 },
    available: { 1: 5, 2: 0, 3: 3 },
    paid: false,
    createResponses: [], // lần lượt trả cho các lần POST /api/sales/in-store; hết thì trả hóa đơn hoàn tất
    cancelStatus: 'CANCELLED',
    ...overrides
  };
}

const saleOf = (body, extra = {}) => {
  const items = body.items.map((it, i) => {
    const v = Object.values(variants).find((x) => x.detail_id === it.detailId);
    return { orderItemId: 900 + i, productName: v.product_name, size: v.size, color: v.color, quantity: it.quantity,
      originalPrice: v.price, unitPrice: extra.unitPrice ?? v.price, totalPrice: (extra.unitPrice ?? v.price) * it.quantity, imageUrl: null };
  });
  const subtotal = body.expectedSubtotal;
  return {
    orderId: 501, orderNumber: 'POS-20261201-A1B2C3', invoiceNumber: 'INV-20261201-D4E5F6', orderDate: '2026-12-01T09:30:00',
    sellerName: 'THORS Test', subtotal, manualDiscount: body.discountAmount, totalAmount: subtotal - body.discountAmount,
    orderStatus: 'COMPLETED', paymentMethod: body.paymentMethod === 'TRANSFER' ? 'ONLINE' : 'CASH', paymentStatus: 'PAID', items, ...extra
  };
};

const historyRows = Array.from({ length: 9 }, (_, i) => ({
  orderId: 101 + i, orderNumber: `POS-20261201-00000${i}`, invoiceNumber: `INV-20261201-00000${i}`,
  orderDate: `2026-12-01T0${i}:15:00`, sellerName: i % 2 ? 'Người nhà' : 'Chủ cửa hàng', totalAmount: 100000 * (i + 1),
  paymentMethod: i % 3 === 0 ? 'ONLINE' : 'CASH'
}));
const saleDetail = {
  orderId: 101, orderNumber: 'POS-20261201-000000', invoiceNumber: 'INV-20261201-000000', orderDate: '2026-12-01T00:15:00',
  sellerName: 'Người nhà', subtotal: 240000, manualDiscount: 20000, totalAmount: 220000, orderStatus: 'COMPLETED',
  paymentMethod: 'ONLINE', paymentStatus: 'PAID',
  items: [{ orderItemId: 1, productName: 'Áo thun', size: 'M', color: 'Đen', quantity: 2, originalPrice: 150000, unitPrice: 120000,
    totalPrice: 240000, imageUrl: null }]
};

// ---------- server + browser ----------
const server = spawn(process.execPath, [path.join(frontend, 'node_modules/vite/bin/vite.js'), '--host', '127.0.0.1', '--port', String(PORT), '--strictPort'], {
  cwd: frontend,
  stdio: 'pipe'
});
let serverLog = '';
server.stdout.on('data', (d) => (serverLog += d));
server.stderr.on('data', (d) => (serverLog += d));

async function launch() {
  const base = { headless: true, args: ['--no-sandbox'] };
  if (process.env.PLAYWRIGHT_CHANNEL) return chromium.launch({ ...base, channel: process.env.PLAYWRIGHT_CHANNEL });
  if (process.env.PLAYWRIGHT_CHROMIUM_EXECUTABLE_PATH)
    return chromium.launch({ ...base, executablePath: process.env.PLAYWRIGHT_CHROMIUM_EXECUTABLE_PATH });
  let lastError;
  for (const channel of [undefined, 'chrome', 'msedge']) {
    try {
      return await chromium.launch({ ...base, ...(channel ? { channel } : {}) });
    } catch (e) {
      lastError = e;
    }
  }
  throw lastError;
}

let browser;
const results = [];
const contexts = [];

/** Opens a page logged in as `role` with the mocked API driven by `state`. Returns { page, calls, posts, errors }. */
async function open(role, url, state = makeState()) {
  const context = await browser.newContext({ viewport: { width: 1440, height: 1000 } });
  contexts.push(context);
  const calls = [];
  const posts = []; // { endpoint, body }
  const errors = [];
  await context.route(/^https:\/\//, (route) => route.abort()); // ảnh VietQR, font ngoài
  await context.route('**/api/**', async (route) => {
    const request = route.request();
    const u = new URL(request.url());
    const endpoint = u.pathname;
    const method = request.method();
    calls.push(`${method} ${endpoint}${u.search}`);
    const json = (body, status = 200) => route.fulfill({ status, contentType: 'application/json', body: JSON.stringify(body) });
    if (method !== 'GET') posts.push({ endpoint, body: request.postData() ? request.postDataJSON() : null });
    if (endpoint === '/api/auth/me') return json({ id: role === 'OWNER' ? 1 : 2, role, fullName: 'THORS Test', status: 'ACTIVE' });
    if (endpoint === '/api/auth/csrf') return json({ headerName: 'X-CSRF-TOKEN', token: 't' });
    if (endpoint === '/api/products') return json(products);
    if (endpoint === '/api/warehouse/inventory') return json({ items: inventoryItems });
    if (endpoint === '/api/warehouse/barcodes/lookup') {
      const code = u.searchParams.get('code');
      const v = variants[code];
      if (!v) return json({ code: 'NOT_FOUND', message: 'Không tìm thấy' }, 404);
      return json({ variant: { ...v, status: 'ACTIVE', product_status: 'ACTIVE', defective_quantity: 0, image_url: '' } });
    }
    const priceMatch = endpoint.match(/^\/api\/sales\/in-store\/prices\/(\d+)$/);
    if (priceMatch) {
      const productId = Number(priceMatch[1]);
      const out = {};
      Object.values(variants).filter((v) => v.product_id === productId)
        .forEach((v) => (out[v.detail_id] = { price: state.price[v.detail_id], available: state.available[v.detail_id] }));
      return json(out);
    }
    if (endpoint === '/api/sales/in-store' && method === 'POST') {
      const body = request.postDataJSON();
      const next = state.createResponses.shift();
      if (typeof next === 'function') {
        const [status, res] = next(body);
        return json(res, status);
      }
      return json(saleOf(body), 201);
    }
    if (endpoint === '/api/payment/payos/create-link')
      return json({ bin: '970422', accountNumber: '0123456789', accountName: 'THORS SHOP' });
    if (endpoint.startsWith('/api/payment/payos/status/')) return json({ paid: state.paid });
    const cancelMatch = endpoint.match(/^\/api\/sales\/in-store\/(\d+)\/cancel$/);
    if (cancelMatch)
      return json({ ...saleOf(state.lastTransfer), orderStatus: state.cancelStatus, paymentStatus: 'UNPAID', invoiceNumber: null });
    if (endpoint === '/api/sales/in-store/sellers') return json([{ id: 1, name: 'Chủ cửa hàng' }, { id: 2, name: 'Người nhà' }]);
    if (endpoint === '/api/sales/in-store' && method === 'GET') {
      const pageNo = Number(u.searchParams.get('page') || 0);
      const size = Number(u.searchParams.get('size') || 10);
      let rows = historyRows;
      if (u.searchParams.get('paymentMethod') === 'TRANSFER') rows = rows.filter((r) => r.paymentMethod === 'ONLINE');
      if (u.searchParams.get('sellerId') === '2') rows = rows.filter((r) => r.sellerName === 'Người nhà');
      return json({ items: rows.slice(pageNo * size, pageNo * size + size), total: rows.length, totalPages: Math.ceil(rows.length / size) });
    }
    const saleMatch = endpoint.match(/^\/api\/sales\/in-store\/(\d+)$/);
    if (saleMatch) {
      const id = Number(saleMatch[1]);
      if (id === 101) return json(saleDetail);
      if (state.lastTransfer && id === 501) return json({ ...saleOf(state.lastTransfer), paymentMethod: 'ONLINE' });
      return json({ code: 'NOT_FOUND', message: 'Không tìm thấy hóa đơn bán hàng tại quầy.' }, 404);
    }
    if (method === 'GET') return json({});
    return json({});
  });
  const page = await context.newPage();
  page.on('pageerror', (e) => errors.push(e.message));
  await page.goto(`${baseURL}${url}`);
  return { page, calls, posts, errors };
}

async function scenario(id, name, fn) {
  try {
    await fn();
    results.push({ id, name, result: 'Passed' });
    console.log(`PASS ${id} ${name}`);
  } catch (e) {
    results.push({ id, name, result: 'Failed', error: e.message.split('\n').slice(0, 4).join(' ') });
    console.log(`FAIL ${id} ${name}\n     ${e.message.split('\n').slice(0, 6).join('\n     ')}`);
  } finally {
    while (contexts.length) {
      const c = contexts.pop();
      try {
        if (c.pages()[0]) await c.pages()[0].screenshot({ path: path.join(artifacts, `${id}.png`), fullPage: true });
      } catch {
        /* ignore */
      }
      await c.close();
    }
  }
}

// ---------- page helpers ----------
const POS = '/in-store-sales';
const searchBox = (page) => page.getByPlaceholder('Tìm theo tên hoặc quét mã sản phẩm');
const cartQty = (page) => page.locator('input[type="text"][inputmode="numeric"]').first();
const plusBtn = (page) => page.locator('button:has(.anticon-plus)').first();
const sales = (posts) => posts.filter((p) => p.endpoint === '/api/sales/in-store');

async function ready(page) {
  await searchBox(page).waitFor();
  await page.getByText('Chưa có sản phẩm nào', { exact: true }).waitFor();
  await delay(300); // danh sách mã (useSaleCodes) đã tải
}

/** Hardware scanner: types the code fast outside any input and presses Enter (useBarcodeScanner). */
async function scan(page, code) {
  await page.evaluate(() => document.activeElement?.blur()); // không đứng trong ô nhập nào
  await page.keyboard.type(code, { delay: 5 });
  await page.keyboard.press('Enter');
}

async function addByCode(page, code) {
  await searchBox(page).fill(code);
  await searchBox(page).press('Enter');
  await page.waitForFunction((c) => !document.querySelector('input[placeholder^="Tìm theo tên"]').value, code);
}

const notice = (page, text) => page.getByText(text, { exact: true }).waitFor({ timeout: 5000 });

try {
  let up = false;
  for (let i = 0; i < 120 && !up; i++) {
    try {
      up = (await fetch(baseURL)).ok;
    } catch {
      await delay(250);
    }
  }
  assert.ok(up, `Vite did not start: ${serverLog}`);
  browser = await launch();

  await scenario('ST-POS-01', 'Search by name and choose a variant', async () => {
    const { page, errors } = await open('OWNER', POS);
    await ready(page);
    await searchBox(page).fill('áo thun');
    await page.getByText('TH000001', { exact: true }).waitFor();
    await page.getByText('Tồn: 5', { exact: true }).waitFor();
    await page.getByText('Hết hàng', { exact: true }).waitFor(); // TH000002: còn bán được 0
    assert.equal(await page.getByText('TH000003', { exact: true }).count(), 0, 'Quần jean is not suggested for "áo thun"');
    await page.getByText('TH000001', { exact: true }).click();
    await page.getByText('M · Đen', { exact: true }).waitFor();
    assert.equal(await cartQty(page).inputValue(), '1');
    await page.getByText('Tổng phải trả', { exact: true }).waitFor();
    assert.ok((await page.getByText('150.000 đ', { exact: true }).count()) >= 2, 'line price and totals show 150.000 đ');
    assert.equal(await searchBox(page).inputValue(), '', 'search box is cleared after adding');
    assert.deepEqual(errors, []);
  });

  await scenario('ST-POS-02', 'Scan barcode with a scanner, same code adds +1, quantity limited to sellable stock', async () => {
    const { page } = await open('OWNER', POS);
    await ready(page);
    await scan(page, 'TH000001');
    await page.getByText('M · Đen', { exact: true }).waitFor();
    await scan(page, 'TH000001');
    await page.waitForFunction(() => document.querySelector('input[type="text"][inputmode="numeric"]')?.value === '2');
    await cartQty(page).fill('9');
    await cartQty(page).press('Enter');
    await notice(page, 'Áo thun · Đen · M: chỉ bán được tối đa 5.');
    assert.equal(await cartQty(page).inputValue(), '5');
    await page.getByText('750.000 đ', { exact: true }).first().waitFor();
    await scan(page, 'TH999999');
    await notice(page, 'Không tìm thấy hàng có mã vạch TH999999.');
  });

  await scenario('ST-POS-03', 'Variant whose stock is held by unpaid orders cannot be added', async () => {
    const { page } = await open('OWNER', POS);
    await ready(page);
    await searchBox(page).fill('TH000002');
    await searchBox(page).press('Enter');
    await notice(page, 'Áo thun · Đen · L: không thêm được. Số còn lại đang được giữ cho đơn chưa thanh toán.');
    assert.equal(await page.getByText('Chưa có sản phẩm nào', { exact: true }).count(), 1, 'cart stays empty');
  });

  await scenario('ST-POS-04', 'Several waiting invoices (tabs) keep separate carts and share the sellable stock', async () => {
    const { page } = await open('OWNER', POS);
    await ready(page);
    await addByCode(page, 'TH000003');
    await cartQty(page).fill('2');
    await cartQty(page).press('Enter');
    await page.getByTitle('Mở thêm hóa đơn cho khách tiếp theo').click();
    await page.getByText('Hóa đơn 2', { exact: true }).first().waitFor();
    await page.getByText('Chưa có sản phẩm nào', { exact: true }).waitFor();
    await addByCode(page, 'TH000003');
    await page.getByText('30 · Xanh', { exact: true }).waitFor();
    await plusBtn(page).click();
    await notice(page, 'Quần jean · Xanh · 30: chỉ bán được tối đa 1, 2 sản phẩm đang thuộc hóa đơn khác.');
    assert.equal(await cartQty(page).inputValue(), '1');
    await page.getByText('Hóa đơn 1', { exact: true }).first().click();
    await page.waitForFunction(() => document.querySelector('input[type="text"][inputmode="numeric"]')?.value === '2');
    await page.getByText('600.000 đ', { exact: true }).first().waitFor();
  });

  await scenario('ST-POS-05', 'Promotion price is shown and checked against the backend (expectedSubtotal)', async () => {
    const state = makeState({ price: { 1: 120000, 2: 120000, 3: 300000 } });
    const { page, posts } = await open('OWNER', POS, state);
    await ready(page);
    await addByCode(page, 'TH000001');
    const strike = page.getByText('150.000 đ', { exact: true }).first();
    await strike.waitFor();
    assert.equal(await strike.evaluate((el) => getComputedStyle(el).textDecorationLine), 'line-through');
    await page.getByText('120.000 đ', { exact: true }).first().waitFor();
    await page.getByRole('button', { name: 'Hoàn tất thanh toán' }).click();
    await page.getByText('HÓA ĐƠN BÁN HÀNG', { exact: true }).waitFor();
    assert.equal(sales(posts)[0].body.expectedSubtotal, 120000);
  });

  await scenario('ST-POS-06', 'Owner applies a manual discount in VND and in %', async () => {
    const { page, posts } = await open('OWNER', POS);
    await ready(page);
    await addByCode(page, 'TH000003');
    await page.locator('button:has(.anticon-edit)').click();
    await page.getByText('Tổng tiền hàng: 300.000 đ', { exact: true }).waitFor(); // không có giới hạn 10%
    await page.getByPlaceholder('Nhập số tiền giảm').fill('400000');
    await page.getByRole('button', { name: 'Áp dụng' }).click();
    await page.getByText('Giảm giá không được vượt quá tổng tiền hàng.', { exact: true }).waitFor();
    await page.getByPlaceholder('Nhập số tiền giảm').fill('50000');
    await page.getByRole('button', { name: 'Áp dụng' }).click();
    await page.getByText('-50.000 đ', { exact: true }).waitFor();
    await page.getByText('250.000 đ', { exact: true }).first().waitFor();
    await page.locator('button:has(.anticon-edit)').click();
    await page.getByRole('button', { name: '%', exact: true }).click();
    await page.getByPlaceholder('Nhập % giảm').fill('50');
    await page.getByText('= 150.000 đ', { exact: true }).waitFor();
    await page.getByRole('button', { name: 'Áp dụng' }).click();
    await page.getByText('Giảm giá (50%)', { exact: true }).waitFor();
    await page.getByRole('button', { name: 'Hoàn tất thanh toán' }).click();
    await page.getByText('HÓA ĐƠN BÁN HÀNG', { exact: true }).waitFor();
    assert.equal(sales(posts)[0].body.discountAmount, 150000);
  });

  await scenario('ST-POS-07', 'Family member discount is limited to 10% of the subtotal', async () => {
    const { page, posts } = await open('FAMILY_MEMBER', POS);
    await ready(page);
    await addByCode(page, 'TH000003');
    await page.locator('button:has(.anticon-edit)').click();
    await page.getByText('Tổng tiền hàng: 300.000 đ · Giảm tối đa 10%', { exact: true }).waitFor();
    await page.getByPlaceholder('Nhập số tiền giảm').fill('30001');
    await page.getByRole('button', { name: 'Áp dụng' }).click();
    await page.getByText('Thành viên gia đình chỉ được giảm tối đa 10% tổng tiền hàng.', { exact: true }).waitFor();
    await page.getByPlaceholder('Nhập số tiền giảm').fill('30000');
    await page.getByRole('button', { name: 'Áp dụng' }).click();
    await page.getByText('-30.000 đ', { exact: true }).waitFor();
    await page.getByRole('button', { name: 'Hoàn tất thanh toán' }).click();
    await page.getByText('HÓA ĐƠN BÁN HÀNG', { exact: true }).waitFor();
    assert.equal(sales(posts)[0].body.discountAmount, 30000);
  });

  await scenario('ST-POS-08', 'Cash payment with change, receipt and new sale', async () => {
    const { page, posts } = await open('OWNER', POS);
    await ready(page);
    await addByCode(page, 'TH000001');
    await page.getByPlaceholder('150.000', { exact: true }).fill('200000');
    await page.getByText('50.000 đ', { exact: true }).first().waitFor(); // Tiền trả lại khách
    await page.getByRole('button', { name: 'Hoàn tất thanh toán' }).click();
    const dialog = page.getByRole('dialog');
    await dialog.getByText('HÓA ĐƠN BÁN HÀNG', { exact: true }).waitFor();
    for (const text of ['INV-20261201-D4E5F6', 'Khách mua tại quầy', 'Tiền mặt', '200.000 đ', '50.000 đ', 'Đã thanh toán'])
      await dialog.getByText(text, { exact: true }).first().waitFor();
    const body = sales(posts)[0].body;
    assert.match(body.requestId, /^[0-9a-f]{32}$/);
    assert.deepEqual(body.items, [{ detailId: 1, quantity: 1 }]);
    assert.equal(body.paymentMethod, 'CASH');
    assert.equal(body.expectedSubtotal, 150000);
    assert.equal(body.discountAmount, 0);
    await dialog.getByRole('button', { name: 'Bán đơn mới' }).click();
    await page.getByText('Chưa có sản phẩm nào', { exact: true }).waitFor();
  });

  await scenario('ST-POS-09', 'Checkout validation: empty cart, customer paid too little, cancel invoice', async () => {
    const { page, posts } = await open('OWNER', POS);
    await ready(page);
    await page.getByRole('button', { name: 'Hoàn tất thanh toán' }).click();
    await notice(page, 'Vui lòng thêm sản phẩm vào hóa đơn.');
    await page.getByRole('button', { name: 'Hủy hóa đơn' }).click();
    await notice(page, 'Hóa đơn đang trống, không có gì để hủy.');
    await addByCode(page, 'TH000001');
    await page.getByPlaceholder('150.000', { exact: true }).fill('100000');
    await page.getByRole('button', { name: 'Hoàn tất thanh toán' }).click();
    await notice(page, 'Tiền khách trả chưa đủ.');
    assert.equal(sales(posts).length, 0, 'no sale is sent');
    await page.getByRole('button', { name: 'Hủy hóa đơn' }).click();
    await notice(page, 'Đã hủy hóa đơn.');
    await page.getByText('Chưa có sản phẩm nào', { exact: true }).waitFor();
  });

  await scenario('ST-POS-10', 'Price changed by a promotion (409 PRICE_CHANGED): message, prices reloaded, pay again', async () => {
    const state = makeState();
    state.createResponses.push(() => {
      state.price[1] = 135000;
      return [409, { code: 'PRICE_CHANGED',
        message: 'Giá sản phẩm vừa thay đổi do khuyến mãi. Đã cập nhật lại giá, vui lòng kiểm tra và thanh toán lại.' }];
    });
    const { page, posts, calls } = await open('OWNER', POS, state);
    await ready(page);
    await addByCode(page, 'TH000001');
    await page.getByRole('button', { name: 'Hoàn tất thanh toán' }).click();
    await notice(page, 'Giá sản phẩm vừa thay đổi do khuyến mãi. Đã cập nhật lại giá, vui lòng kiểm tra và thanh toán lại.');
    await page.getByText('135.000 đ', { exact: true }).first().waitFor();
    assert.ok(calls.filter((c) => c === 'GET /api/sales/in-store/prices/10').length >= 2, 'prices are reloaded');
    await page.getByRole('button', { name: 'Hoàn tất thanh toán' }).click();
    await page.getByText('HÓA ĐƠN BÁN HÀNG', { exact: true }).waitFor();
    const [first, second] = sales(posts).map((p) => p.body);
    assert.equal(first.expectedSubtotal, 150000);
    assert.equal(second.expectedSubtotal, 135000);
    assert.equal(first.requestId, second.requestId, 'same waiting invoice keeps its requestId');
  });

  await scenario('ST-POS-11', 'Bank transfer: QR dialog, waiting state, PayOS reports paid, receipt', async () => {
    const state = makeState();
    state.createResponses.push((body) => {
      state.lastTransfer = body;
      return [201, { ...saleOf(body), orderStatus: 'AWAITING_PAYMENT', paymentStatus: 'UNPAID', invoiceNumber: null, paymentMethod: 'ONLINE' }];
    });
    const { page, posts, calls } = await open('OWNER', POS, state);
    await ready(page);
    await addByCode(page, 'TH000003');
    await page.locator('button', { hasText: /^Chuyển khoản$/ }).click();
    const dialog = page.getByRole('dialog');
    await dialog.getByText('Hóa đơn 1 · Chuyển khoản', { exact: true }).waitFor();
    await dialog.getByText('Đang chờ khách chuyển khoản', { exact: true }).waitFor();
    await dialog.getByText('300.000 đ', { exact: true }).waitFor();
    await dialog.getByText('THORS SHOP · 0123456789', { exact: true }).waitFor();
    assert.equal(sales(posts)[0].body.paymentMethod, 'TRANSFER');
    assert.deepEqual(posts.find((p) => p.endpoint === '/api/payment/payos/create-link').body, { orderId: 501 });
    await dialog.getByTitle('Thu nhỏ').click();
    await page.getByText('Hóa đơn 1 · QR', { exact: true }).waitFor();
    await page.getByText('Chờ chuyển khoản', { exact: true }).waitFor();
    await page.getByRole('button', { name: 'Mở mã QR' }).waitFor();
    state.paid = true;
    await page.getByText('HÓA ĐƠN BÁN HÀNG', { exact: true }).waitFor({ timeout: 10000 });
    await page.getByRole('dialog').getByText('Chuyển khoản', { exact: true }).waitFor();
    assert.ok(calls.includes('GET /api/payment/payos/status/501'), 'payment status is polled');
    assert.ok(calls.includes('GET /api/sales/in-store/501'), 'paid sale is reloaded');
  });

  await scenario('ST-POS-12', 'Cancel a waiting bank transfer and pay again with a new request id', async () => {
    const state = makeState();
    state.createResponses.push((body) => {
      state.lastTransfer = body;
      return [201, { ...saleOf(body), orderStatus: 'AWAITING_PAYMENT', paymentStatus: 'UNPAID', invoiceNumber: null, paymentMethod: 'ONLINE' }];
    });
    const { page, posts } = await open('OWNER', POS, state);
    await ready(page);
    await addByCode(page, 'TH000001');
    await page.locator('button', { hasText: /^Chuyển khoản$/ }).click();
    await page.getByText('Đang chờ khách chuyển khoản', { exact: true }).waitFor();
    await page.getByRole('button', { name: 'Hủy thanh toán chuyển khoản' }).click();
    await notice(page, 'Đã hủy thanh toán chuyển khoản.');
    assert.ok(posts.some((p) => p.endpoint === '/api/sales/in-store/501/cancel'), 'cancel is sent to the backend');
    await page.getByText('Đang tạo', { exact: true }).waitFor();
    assert.equal(await cartQty(page).inputValue(), '1', 'cart is kept to sell again');
    await page.getByRole('button', { name: 'Hoàn tất thanh toán' }).click();
    await page.getByText('HÓA ĐƠN BÁN HÀNG', { exact: true }).waitFor();
    const [transfer, cash] = sales(posts).map((p) => p.body);
    assert.notEqual(transfer.requestId, cash.requestId, 'a new requestId is used after cancelling');
    assert.equal(cash.paymentMethod, 'CASH');
  });

  await scenario('ST-POS-13', 'Sales history: list, search, seller / method / date filters, paging, open detail', async () => {
    const { page, calls } = await open('OWNER', '/in-store-sales/history');
    await page.getByRole('heading', { name: 'Danh sách hóa đơn' }).waitFor();
    await page.getByText('INV-20261201-000000', { exact: true }).waitFor();
    await page.getByText('Hiển thị 1–8 trong 9 hóa đơn', { exact: true }).waitFor();
    assert.ok(calls.includes('GET /api/sales/in-store?page=0&size=8'));
    await page.getByRole('button', { name: 'Trang sau' }).click();
    await page.getByText('INV-20261201-000008', { exact: true }).waitFor();
    assert.ok(calls.includes('GET /api/sales/in-store?page=1&size=8'));
    await page.getByPlaceholder('Tìm theo mã hóa đơn...').fill('INV-2026');
    await delay(700);
    assert.ok(calls.some((c) => c === 'GET /api/sales/in-store?q=INV-2026&page=0&size=8'), 'search goes to the backend and resets page');
    await page.getByRole('button', { name: 'Bỏ lọc' }).click();
    await page.getByRole('combobox').nth(0).click();
    await page.getByRole('option', { name: 'Người nhà' }).click();
    await page.getByRole('combobox').nth(1).click();
    await page.getByRole('option', { name: 'Chuyển khoản' }).click();
    await page.getByText('Hiển thị 1–1 trong 1 hóa đơn', { exact: true }).waitFor();
    assert.ok(calls.includes('GET /api/sales/in-store?sellerId=2&paymentMethod=TRANSFER&page=0&size=8'));
    await page.getByLabel('Từ ngày').fill('2026-11-01');
    await page.getByLabel('Đến ngày').fill('2026-11-30');
    await delay(400);
    assert.ok(calls.some((c) => c.includes('fromDate=2026-11-01') && c.includes('toDate=2026-11-30')), 'date range is sent');
    await page.getByRole('button', { name: 'Bỏ lọc' }).click();
    await page.getByRole('link', { name: 'Xem chi tiết hóa đơn INV-20261201-000000' }).click();
    await page.waitForURL('**/in-store-sales/history/101');
    await page.getByRole('heading', { name: 'Chi tiết hóa đơn' }).waitFor();
  });

  await scenario('ST-POS-14', 'Sale detail: items with promotion price, discount, totals, print receipt; unknown sale', async () => {
    const { page } = await open('OWNER', '/in-store-sales/history/101');
    await page.getByRole('heading', { name: 'Chi tiết hóa đơn' }).waitFor();
    for (const text of ['INV-20261201-000000', 'Người nhà', 'Chuyển khoản', 'Sản phẩm đã mua', 'Áo thun', 'Đen · Size M', '150.000 đ',
      '120.000 đ', '240.000 đ', '-20.000 đ', '220.000 đ'])
      await page.getByText(text, { exact: true }).first().waitFor();
    await page.getByRole('button', { name: 'In hóa đơn' }).click();
    const dialog = page.getByRole('dialog');
    await dialog.getByText('HÓA ĐƠN BÁN HÀNG', { exact: true }).waitFor();
    await dialog.getByText('Giảm giá thêm', { exact: true }).waitFor();
    await dialog.getByRole('button', { name: 'Đóng' }).click();
    await dialog.waitFor({ state: 'hidden' });
    await page.goto(`${baseURL}/in-store-sales/history/999`);
    await page.getByText('Không tìm thấy hóa đơn bán hàng tại quầy.', { exact: true }).waitFor();
  });
} finally {
  await browser?.close();
  server.kill();
}

await writeFile(path.join(artifacts, 'results.json'), JSON.stringify(results, null, 2));
console.log('\n===== In-Store Sales UI summary =====');
for (const r of results) console.log(`${r.result.padEnd(6)} ${r.id} ${r.name}${r.error ? `\n       ${r.error}` : ''}`);
const failed = results.filter((r) => r.result !== 'Passed').length;
console.log(`${results.length - failed} passed, ${failed} failed. Screenshots: ${artifacts}`);
process.exitCode = failed ? 1 : 0;
