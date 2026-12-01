// System (UI) test of the customer "Địa chỉ giao hàng" screens against a mocked API (Vite dev server + Chromium).
// No backend and no database: the mock keeps an in-memory address book per customer that follows the backend rules
// (first address = default, max 5, default cannot be deleted, other customer's address -> 404) and records every request.
// Run: cd frontend && node tests/run-shippingaddress-ui.mjs   (scenario IDs ST-ADDR-01.. are printed as they pass)
import assert from 'node:assert/strict';
import { spawn } from 'node:child_process';
import { mkdtemp, mkdir } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { setTimeout as delay } from 'node:timers/promises';
import { chromium } from 'playwright';

const PORT = 4183;
const frontend = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const artifacts = process.env.ADDR_TEST_ARTIFACTS || (await mkdtemp(path.join(tmpdir(), 'thors-addr-')));
await mkdir(artifacts, { recursive: true });
const baseURL = `http://127.0.0.1:${PORT}`;

// ---- Mock data ----
const provinces = [
  { code: 1, name: 'Thành phố Hà Nội' },
  { code: 79, name: 'Thành phố Hồ Chí Minh' }
];
const wardsOf = {
  1: [
    { code: 9934, name: 'Xã Hưng Đạo' },
    { code: 9571, name: 'Phường Phú Lương' }
  ],
  79: [{ code: 26734, name: 'Phường Bến Nghé' }]
};
const accounts = {
  A: { id: 5, role: 'CUSTOMER', fullName: 'Noah Williams', email: 'customer@thors.shop', status: 'ACTIVE' },
  B: { id: 6, role: 'CUSTOMER', fullName: 'Lan Béo', email: 'lan@thors.shop', status: 'ACTIVE' },
  OWNER: { id: 4, role: 'OWNER', fullName: 'Maya Chen', email: 'owner@thors.shop', status: 'ACTIVE' }
};
// In-memory address books: userId -> [{ addressId, ... }]
const books = { 5: [], 6: [] };
let nextId = 100;
const requests = []; // { user, method, path, body }

const NOT_FOUND = { code: 'ADDRESS_NOT_FOUND', message: 'Không tìm thấy địa chỉ giao hàng.' };
const sorted = (list) => [...list].sort((a, b) => Number(b.isDefault) - Number(a.isDefault) || b.addressId - a.addressId);

function seed(userId, detail, isDefault, extra = {}) {
  const a = {
    addressId: nextId++, recipientName: 'Trần Thị Bình', phone: '0987654321', provinceCode: '79', provinceName: 'Thành phố Hồ Chí Minh',
    wardCode: '26734', wardName: 'Phường Bến Nghé', addressDetail: detail, isDefault, ...extra
  };
  books[userId].push(a);
  return a;
}

// Backend rules (ShippingAddressValidator) for the cases the UI lets through: name 4..30 letters
function backendValidate(body) {
  const name = String(body.recipientName || '').trim().replace(/\s+/g, ' ');
  if (!/^[\p{L}\p{M} ]+$/u.test(name)) return { code: 'ADDRESS_INVALID', message: 'Tên người nhận chỉ được gồm chữ cái và khoảng trắng.' };
  if (name.length < 4 || name.length > 30) return { code: 'ADDRESS_INVALID', message: 'Tên người nhận phải từ 4 đến 30 ký tự.' };
  return null;
}

function addressApi(user, method, endpoint, body) {
  const book = books[user.id];
  const match = endpoint.match(/^\/api\/customer\/addresses(?:\/(\d+))?(\/default)?$/);
  if (!match) return null;
  const id = match[1] && Number(match[1]);
  const found = id && book.find((a) => a.addressId === id);
  if (!id && method === 'GET') return [200, sorted(book)];
  if (!id && method === 'POST') {
    const err = backendValidate(body);
    if (err) return [400, err];
    if (book.length >= 5) return [409, { code: 'ADDRESS_LIMIT', message: 'Bạn chỉ được lưu tối đa 5 địa chỉ giao hàng.' }];
    const isDefault = book.length === 0 || body.isDefault === true;
    if (isDefault) book.forEach((a) => (a.isDefault = false));
    book.push({ ...body, addressId: nextId++, isDefault });
    return [201, null];
  }
  if (!found) return [404, NOT_FOUND];
  if (method === 'GET') return [200, found];
  if (method === 'PUT') {
    const err = backendValidate(body);
    if (err) return [400, err];
    Object.assign(found, { ...body, isDefault: found.isDefault });
    if (body.isDefault) {
      book.forEach((a) => (a.isDefault = false));
      found.isDefault = true;
    }
    return [204, null];
  }
  if (method === 'PATCH' && match[2]) {
    book.forEach((a) => (a.isDefault = false));
    found.isDefault = true;
    return [204, null];
  }
  if (method === 'DELETE') {
    if (found.isDefault)
      return [409, { code: 'DEFAULT_ADDRESS_CANNOT_DELETE', message: 'Không thể xóa địa chỉ mặc định. Vui lòng chọn địa chỉ khác làm mặc định trước.' }];
    book.splice(book.indexOf(found), 1);
    return [204, null];
  }
  return null;
}

// ---- Vite dev server ----
const server = spawn(process.execPath, [path.join(frontend, 'node_modules/vite/bin/vite.js'), '--host', '127.0.0.1', '--port', String(PORT), '--strictPort'], {
  cwd: frontend,
  stdio: 'pipe'
});
let serverLog = '';
server.stdout.on('data', (d) => (serverLog += d));
server.stderr.on('data', (d) => (serverLog += d));

let browser;
const pageErrors = [];
const results = [];
let lastPage;

async function scenario(id, title, fn) {
  try {
    await fn();
    results.push({ id, title, result: 'Passed' });
    console.log(`PASS ${id} ${title}`);
  } catch (e) {
    results.push({ id, title, result: 'Failed', error: e.message });
    console.log(`FAIL ${id} ${title}\n     ${e.message.split('\n').slice(0, 4).join('\n     ')}`);
    await lastPage?.screenshot({ path: path.join(artifacts, `${id}-failed.png`), fullPage: true }).catch(() => {});
    if (process.env.STOP_ON_FAIL) throw e;
  }
}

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

  async function open(who, firstPath = '/addresses') {
    const user = accounts[who];
    const context = await browser.newContext({ viewport: { width: 1280, height: 1000 } });
    // External services: Vietnamese province list (provinces.open-api.vn) and the Google map iframe
    await context.route('https://provinces.open-api.vn/**', (route) => {
      const url = new URL(route.request().url());
      const m = url.pathname.match(/\/p\/(\d+)/);
      const body = m ? { code: Number(m[1]), wards: wardsOf[m[1]] || [] } : provinces;
      return route.fulfill({ status: 200, contentType: 'application/json', headers: { 'access-control-allow-origin': '*' }, body: JSON.stringify(body) });
    });
    await context.route('https://maps.google.com/**', (route) => route.fulfill({ status: 200, contentType: 'text/html', body: '<html></html>' }));
    await context.route((u) => u.origin === baseURL && u.pathname.startsWith('/api/'), async (route) => {
      const request = route.request();
      const url = new URL(request.url());
      const endpoint = url.pathname;
      const method = request.method();
      let body;
      try {
        body = request.postDataJSON();
      } catch {
        body = undefined;
      }
      requests.push({ user: who, method, path: endpoint, body });
      const json = (data, status = 200) =>
        route.fulfill({ status, contentType: 'application/json', body: data === null ? '' : JSON.stringify(data) });
      if (endpoint === '/api/auth/me') return json(user);
      if (endpoint === '/api/auth/csrf') return json({ headerName: 'X-CSRF-TOKEN', token: 't' });
      const handled = addressApi(user, method, endpoint, body);
      if (handled) return json(handled[1], handled[0]);
      // Checkout page reads the address book through /api/addresses (module address)
      if (endpoint === '/api/addresses' && method === 'GET')
        return json(sorted(books[user.id]).map(({ addressId, ...a }) => ({ id: addressId, ...a })));
      if (endpoint === '/api/cart')
        return json({ items: [{ id: 1, productName: 'Áo thun THORS', unitPrice: 199000, quantity: 1, size: 'M', color: 'Đen' }] });
      if (method === 'GET') return json({});
      return json({}, 200);
    });
    context.setDefaultTimeout(Number(process.env.ADDR_TIMEOUT || 15000));
    context.setDefaultNavigationTimeout(90000);
    const page = await context.newPage();
    page.on('pageerror', (e) => pageErrors.push(e.message));
    if (process.env.ADDR_DEBUG) {
      page.on('console', (m) => console.log('[console]', m.type(), m.text()));
      page.on('request', (r) => !r.url().includes('/src/') && !r.url().includes('node_modules') && console.log('[req]', r.method(), r.url()));
    }
    lastPage = page;
    await page.goto(`${baseURL}${firstPath}`);
    return { context, page };
  }

  const addressCalls = (method) => requests.filter((r) => r.method === method && r.path.startsWith('/api/customer/addresses'));

  async function pick(page, placeholder, typed, option) {
    const input = page.getByPlaceholder(placeholder);
    await input.click();
    await input.fill(typed);
    await page.getByRole('option', { name: option, exact: true }).click();
  }

  async function fillForm(page, { name, phone, province = 'Thành phố Hà Nội', ward = 'Xã Hưng Đạo', detail }) {
    await page.getByPlaceholder('Nhập họ và tên người nhận').fill(name);
    await page.getByPlaceholder('Nhập số điện thoại (10 chữ số)').fill(phone);
    await pick(page, 'Chọn hoặc gõ tìm Tỉnh/Thành phố', province.split(' ').slice(-2).join(' '), province);
    await pick(page, 'Chọn hoặc gõ tìm Phường/Xã', ward.split(' ').slice(-2).join(' '), ward);
    await page.getByPlaceholder('Ví dụ: Số 186, đường 72').fill(detail);
  }

  const { context, page } = await open('A');
  const heading = () => page.getByText('Địa chỉ giao hàng', { exact: true }).first().waitFor();

  await scenario('ST-ADDR-01', 'Empty address book, add the first address (becomes default)', async () => {
    await page.getByText('Bạn chưa lưu địa chỉ giao hàng nào', { exact: true }).waitFor();
    await page.getByRole('button', { name: /Thêm địa chỉ giao hàng$/ }).click();
    await page.waitForURL('**/addresses/new');
    await page.getByText('Thông tin giao hàng', { exact: true }).waitFor();
    await fillForm(page, { name: 'Nguyễn Văn An', phone: '0912345678', detail: 'Số 186, đường 72' });
    await page.getByRole('button', { name: 'Thêm địa chỉ', exact: true }).click();
    await page.waitForURL(/\/addresses$/);
    const post = addressCalls('POST').at(-1);
    assert.deepEqual(post.body, {
      recipientName: 'Nguyễn Văn An', phone: '0912345678', provinceCode: '1', provinceName: 'Thành phố Hà Nội',
      wardCode: '9934', wardName: 'Xã Hưng Đạo', addressDetail: 'Số 186, đường 72', isDefault: false
    });
    await page.getByText('Số 186, đường 72', { exact: true }).waitFor();
    await page.getByText('Mặc định', { exact: true }).waitFor();
    await page.getByText('Ưu tiên khi thanh toán', { exact: true }).waitFor();
    assert.match(await page.getByText(/Đã lưu/).innerText(), /Đã lưu 1\/5 địa chỉ/);
    await page.screenshot({ path: path.join(artifacts, 'st01-first-address.png'), fullPage: true });
  });

  await scenario('ST-ADDR-02', 'Form validation messages; invalid data is not sent; backend name rule shown', async () => {
    await page.getByRole('button', { name: /Thêm địa chỉ mới$/ }).click();
    await page.waitForURL('**/addresses/new');
    const before = addressCalls('POST').length;
    await page.getByRole('button', { name: 'Thêm địa chỉ', exact: true }).click();
    for (const msg of ['Vui lòng nhập tên người nhận.', 'Vui lòng nhập số điện thoại.', 'Vui lòng chọn Tỉnh/Thành phố.',
      'Vui lòng chọn Phường/Xã.', 'Vui lòng nhập số nhà, tên đường.'])
      await page.getByText(msg, { exact: true }).waitFor();
    await fillForm(page, { name: 'Nguyen Van 2', phone: '091234567', detail: 'A' });
    await page.getByRole('button', { name: 'Thêm địa chỉ', exact: true }).click();
    await page.getByText('Tên người nhận chỉ được gồm chữ cái và khoảng trắng.', { exact: true }).waitFor();
    await page.getByText('Số điện thoại phải gồm 10 chữ số và bắt đầu bằng số 0.', { exact: true }).waitFor();
    await page.getByText('Số nhà, tên đường phải từ 2 đến 255 ký tự.', { exact: true }).waitFor();
    // Phone field keeps digits only (max 10)
    await page.getByPlaceholder('Nhập số điện thoại (10 chữ số)').fill('09a1-2345678999');
    assert.equal(await page.getByPlaceholder('Nhập số điện thoại (10 chữ số)').inputValue(), '0912345678');
    assert.equal(addressCalls('POST').length, before, 'no request while the form is invalid');
    // A 3-letter name passes the form check but the server rule (4..30) rejects it: the server message is shown
    await page.getByPlaceholder('Nhập họ và tên người nhận').fill('Anh');
    await page.getByPlaceholder('Ví dụ: Số 186, đường 72').fill('12 Lê Lợi');
    await page.getByRole('button', { name: 'Thêm địa chỉ', exact: true }).click();
    await page.getByText('Tên người nhận phải từ 4 đến 30 ký tự.', { exact: true }).waitFor();
    assert.equal(addressCalls('POST').length, before + 1);
    assert.equal(books[5].length, 1, 'nothing saved');
    await page.getByRole('button', { name: 'Hủy', exact: true }).click();
    await page.waitForURL(/\/addresses$/);
  });

  await scenario('ST-ADDR-03', 'Add a second address marked as default: it moves to the top with the "Mặc định" badge', async () => {
    await page.getByRole('button', { name: /Thêm địa chỉ mới$/ }).click();
    await page.waitForURL('**/addresses/new');
    await fillForm(page, { name: 'Trần Thị Bình', phone: '0987654321', province: 'Thành phố Hồ Chí Minh', ward: 'Phường Bến Nghé', detail: '12 Lê Lợi' });
    await page.getByText('Đặt làm địa chỉ mặc định', { exact: true }).locator('xpath=..').getByRole('button').click();
    await page.getByRole('button', { name: 'Thêm địa chỉ', exact: true }).click();
    await page.waitForURL(/\/addresses$/);
    assert.equal(addressCalls('POST').at(-1).body.isDefault, true);
    await page.getByText('12 Lê Lợi', { exact: true }).waitFor();
    const firstCard = page.getByText(/^(12 Lê Lợi|Số 186, đường 72)$/).first();
    assert.equal(await firstCard.innerText(), '12 Lê Lợi', 'default address is listed first');
    assert.equal(await page.getByText('Mặc định', { exact: true }).count(), 1, 'only one default');
    assert.equal(await page.getByRole('button', { name: 'Đặt làm mặc định' }).count(), 1, 'old default can be set default again');
  });

  await scenario('ST-ADDR-04', 'Address detail page shows recipient, phone, address and the default badge', async () => {
    await page.getByText('12 Lê Lợi', { exact: true }).click();
    await page.waitForURL(/\/addresses\/\d+$/);
    await page.getByText('Chi tiết địa chỉ', { exact: true }).first().waitFor();
    await page.getByText('Địa chỉ mặc định', { exact: true }).waitFor();
    for (const text of ['Trần Thị Bình', '0987654321', '12 Lê Lợi', 'Phường Bến Nghé', 'Thành phố Hồ Chí Minh'])
      await page.getByText(text, { exact: true }).waitFor();
    await page.goto(`${baseURL}/addresses`);
    await heading();
  });

  await scenario('ST-ADDR-05', 'Edit an address: form pre-filled, PUT sent, list updated; default switch locked on the default address', async () => {
    // Non-default card (Số 186) -> Chỉnh sửa
    const card = page.locator('div', { has: page.getByText('Số 186, đường 72', { exact: true }) }).filter({ has: page.getByRole('button', { name: 'Chỉnh sửa' }) }).last();
    await card.getByRole('button', { name: 'Chỉnh sửa' }).click();
    await page.waitForURL(/\/addresses\/\d+\/edit$/);
    await page.getByText('Sửa địa chỉ giao hàng', { exact: true }).waitFor();
    assert.equal(await page.getByPlaceholder('Nhập họ và tên người nhận').inputValue(), 'Nguyễn Văn An');
    assert.equal(await page.getByPlaceholder('Chọn hoặc gõ tìm Phường/Xã').inputValue(), 'Xã Hưng Đạo');
    await page.getByPlaceholder('Nhập số điện thoại (10 chữ số)').fill('0911222333');
    await page.getByPlaceholder('Ví dụ: Số 186, đường 72').fill('Số 190, đường 72');
    await page.getByRole('button', { name: 'Lưu thay đổi', exact: true }).click();
    await page.waitForURL(/\/addresses$/);
    const putCall = addressCalls('PUT').at(-1);
    assert.equal(putCall.body.phone, '0911222333');
    assert.equal(putCall.body.addressDetail, 'Số 190, đường 72');
    await page.getByText('Số 190, đường 72', { exact: true }).waitFor();
    await page.getByText('0911222333', { exact: true }).waitFor();
    // Default address: "Đặt làm địa chỉ mặc định" cannot be switched off
    const defaultId = books[5].find((a) => a.isDefault).addressId;
    await page.goto(`${baseURL}/addresses/${defaultId}/edit`);
    await page.getByText('Sửa địa chỉ giao hàng', { exact: true }).waitFor();
    assert.ok(await page.getByText('Đặt làm địa chỉ mặc định', { exact: true }).locator('xpath=..').getByRole('button').isDisabled());
    await page.getByRole('button', { name: 'Hủy', exact: true }).click();
    await page.waitForURL(/\/addresses$/);
  });

  await scenario('ST-ADDR-06', 'Set another address as default via the star + confirmation dialog', async () => {
    await page.getByRole('button', { name: 'Đặt làm mặc định' }).click();
    const dialog = page.getByRole('dialog');
    await dialog.getByText('Đặt làm địa chỉ mặc định?', { exact: true }).waitFor();
    await dialog.getByText('Số 190, đường 72', { exact: true }).waitFor();
    await dialog.getByRole('button', { name: 'Đặt mặc định', exact: true }).click();
    await dialog.waitFor({ state: 'hidden' });
    const patchCall = addressCalls('PATCH').at(-1);
    assert.match(patchCall.path, /^\/api\/customer\/addresses\/\d+\/default$/);
    await page.getByText('Số 190, đường 72', { exact: true }).waitFor();
    assert.equal(await page.getByText(/^(12 Lê Lợi|Số 190, đường 72)$/).first().innerText(), 'Số 190, đường 72');
    assert.equal(await page.getByText('Mặc định', { exact: true }).count(), 1);
  });

  await scenario('ST-ADDR-07', 'Delete: default address shows a notice (no request); non-default address is deleted after confirmation', async () => {
    const deletesBefore = addressCalls('DELETE').length;
    const cardOf = (detail) =>
      page.locator('div', { has: page.getByText(detail, { exact: true }) }).filter({ has: page.getByRole('button', { name: 'Xóa' }) }).last();
    await cardOf('Số 190, đường 72').getByRole('button', { name: 'Xóa' }).click();
    const notice = page.getByRole('dialog');
    await notice.getByText('Không thể xóa địa chỉ mặc định', { exact: true }).waitFor();
    await notice.getByText('Nếu muốn xóa địa chỉ này, hãy đặt một địa chỉ khác làm mặc định trước.', { exact: true }).waitFor();
    await notice.getByRole('button', { name: 'Đóng', exact: true }).click();
    await notice.waitFor({ state: 'hidden' });
    assert.equal(addressCalls('DELETE').length, deletesBefore, 'no DELETE for the default address');

    await cardOf('12 Lê Lợi').getByRole('button', { name: 'Xóa' }).click();
    const confirm = page.getByRole('dialog');
    await confirm.getByText('Xóa địa chỉ giao hàng?', { exact: true }).waitFor();
    await confirm.getByRole('button', { name: 'Hủy', exact: true }).click();
    await confirm.waitFor({ state: 'hidden' });
    assert.equal(addressCalls('DELETE').length, deletesBefore, 'cancel does not delete');
    await cardOf('12 Lê Lợi').getByRole('button', { name: 'Xóa' }).click();
    await page.getByRole('dialog').getByRole('button', { name: 'Xóa địa chỉ', exact: true }).click();
    await page.getByRole('dialog').waitFor({ state: 'hidden' });
    assert.equal(addressCalls('DELETE').length, deletesBefore + 1);
    await page.getByText('12 Lê Lợi', { exact: true }).waitFor({ state: 'detached' });
    assert.match(await page.getByText(/Đã lưu/).innerText(), /Đã lưu 1\/5 địa chỉ/);
  });

  await scenario('ST-ADDR-08', 'Limit of 5 addresses: notice dialog on "Thêm địa chỉ mới"; server 409 message shown if the form is opened directly', async () => {
    for (let i = 2; i <= 5; i++) seed(5, `Địa chỉ ${i}`, false);
    await page.reload();
    await page.getByText('Địa chỉ 5', { exact: true }).waitFor();
    assert.match(await page.getByText(/Đã lưu/).innerText(), /Đã lưu 5\/5 địa chỉ/);
    await page.getByRole('button', { name: /Thêm địa chỉ mới$/ }).click();
    const notice = page.getByRole('dialog');
    await notice.getByText('Đã đạt giới hạn địa chỉ', { exact: true }).waitFor();
    await notice.getByText('Bạn đã lưu tối đa 5 địa chỉ giao hàng. Vui lòng xóa bớt địa chỉ không còn sử dụng để thêm địa chỉ mới.', { exact: true }).waitFor();
    assert.ok(page.url().endsWith('/addresses'), 'stays on the list');
    await notice.getByRole('button', { name: 'Đóng', exact: true }).click();
    // Open the add form by URL: the backend still refuses the 6th address
    await page.goto(`${baseURL}/addresses/new`);
    await fillForm(page, { name: 'Nguyễn Văn Sáu', phone: '0912000006', detail: 'Số 6' });
    await page.getByRole('button', { name: 'Thêm địa chỉ', exact: true }).click();
    await page.getByText('Bạn chỉ được lưu tối đa 5 địa chỉ giao hàng.', { exact: true }).waitFor();
    assert.equal(books[5].length, 5);
    await page.screenshot({ path: path.join(artifacts, 'st08-limit.png'), fullPage: true });
  });

  await scenario('ST-ADDR-09', 'Checkout preselects the default address of the customer', async () => {
    await page.evaluate(() => sessionStorage.setItem('thors:checkout', JSON.stringify({ itemIds: [1] })));
    await page.goto(`${baseURL}/checkout`);
    await page.getByText('Địa chỉ nhận hàng', { exact: true }).first().waitFor();
    const def = books[5].find((a) => a.isDefault);
    await page.getByText(`${def.addressDetail}, ${def.wardName}, ${def.provinceName}`, { exact: true }).waitFor();
    await page.getByText(def.recipientName, { exact: true }).first().waitFor();
    await page.getByText('Mặc định', { exact: true }).first().waitFor();
    await page.screenshot({ path: path.join(artifacts, 'st09-checkout.png'), fullPage: true });
  });
  await context.close();

  await scenario('ST-ADDR-10', 'Address book is private: customer B sees an empty book and gets 404 on A\'s address; OWNER is redirected away', async () => {
    const b = await open('B');
    await b.page.getByText('Bạn chưa lưu địa chỉ giao hàng nào', { exact: true }).waitFor();
    assert.equal(await b.page.getByText('Số 190, đường 72', { exact: true }).count(), 0);
    const aId = books[5][0].addressId;
    await b.page.goto(`${baseURL}/addresses/${aId}`);
    await b.page.getByText('Không tìm thấy địa chỉ giao hàng.', { exact: true }).waitFor();
    await b.context.close();

    const owner = await open('OWNER');
    await owner.page.waitForURL((u) => !u.pathname.startsWith('/addresses'));
    assert.equal(new URL(owner.page.url()).pathname, '/workspace');
    assert.equal(requests.filter((r) => r.user === 'OWNER' && r.path.startsWith('/api/customer/addresses')).length, 0,
      'no address API call for a non-customer');
    await owner.context.close();
  });

  const failed = results.filter((r) => r.result !== 'Passed');
  console.log(JSON.stringify({ results, pageErrors }, null, 2));
  assert.equal(failed.length, 0, `${failed.length} scenario(s) failed`);
  console.log(`Shipping address UI test passed (${results.length} scenarios). Screenshots: ${artifacts}`);
} finally {
  await browser?.close();
  server.kill();
}
