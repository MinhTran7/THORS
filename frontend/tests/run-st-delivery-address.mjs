// System test tab "Delivery Address" của Report-5.3 (ST-ADR-01..11): giao diện + backend + database thật.
// Chạy: node tests/run-st-delivery-address.mjs   (chạy lại vài case: ST_ONLY=ST-ADR-01,ST-ADR-11)
// Địa chỉ test bắt đầu bằng "ST "; cuối bài xóa hết và trả lại địa chỉ mặc định ban đầu của Customer A.
import { ACCOUNTS, BASE, api, check, recorder, seeText, settle, uiLogin } from './st-lib.mjs';
import { buyNow, deliveryBox, flat, launchLight, pathOf, pickProduct, snap, newPage } from './st-workflow-lib.mjs';

const rec = recorder('delivery-address');
const browser = await launchLight();
const cust = rec.track(await newPage(browser));
const ADDED = { name: 'ST Nguyễn Văn An', phone: '0912345678', province: 'Thành phố Hà Nội', detail: 'ST Số 186, đường 72' };
const EDITED = { phone: '0911222333', detail: 'ST Số 190, đường 72' };

const listAddresses = async (page) => {
  const res = await api(page, 'GET', '/customer/addresses');
  check(res.status === 200 && Array.isArray(res.data), `Không đọc được sổ địa chỉ: ${res.status}`);
  return res.data;
};
async function openList(page) {
  await page.goto(`${BASE}/addresses`);
  await page.getByText(/^Đã lưu \d+\/5 địa chỉ$/).waitFor();
}
const savedCount = async (page) => Number((await page.getByText(/^Đã lưu \d+\/5 địa chỉ$/).innerText()).match(/(\d+)\//)[1]);
const card = (detail) =>
  cust.locator('div').filter({ has: cust.getByText(detail, { exact: true }) }).filter({ has: cust.getByRole('button', { name: /Chỉnh sửa$/ }) }).last();
async function pick(placeholder, name) {
  const input = cust.getByPlaceholder(placeholder);
  await input.click();
  if (name) await input.fill(name);
  const option = name ? cust.getByRole('option', { name, exact: true }) : cust.getByRole('option').first();
  await option.waitFor();
  const text = (await option.innerText()).trim();
  await option.click();
  return text;
}
async function fillForm({ name, phone, detail }) {
  if (name !== undefined) await cust.getByPlaceholder('Nhập họ và tên người nhận').fill(name);
  if (phone !== undefined) await cust.getByPlaceholder('Nhập số điện thoại (10 chữ số)').fill(phone);
  if (detail !== undefined) await cust.getByPlaceholder('Ví dụ: Số 186, đường 72').fill(detail);
}
async function makeDefault(detail) {
  await card(detail).getByRole('button', { name: 'Đặt làm mặc định' }).click();
  const dlg = cust.getByRole('dialog').filter({ hasText: 'Đặt làm địa chỉ mặc định?' });
  await dlg.getByRole('button', { name: 'Đặt mặc định' }).click();
  await dlg.waitFor({ state: 'hidden' });
  await card(detail).filter({ hasText: 'Ưu tiên khi thanh toán' }).waitFor();
}

let original = null;
let product;
let ward = '';
try {
  const setup = await newPage(browser);
  await uiLogin(setup, ACCOUNTS.owner);
  product = await pickProduct(setup, 2);
  await setup.context().close();
  await uiLogin(cust, ACCOUNTS.customerA);
  const before = await listAddresses(cust);
  const def = before.find((a) => a.isDefault);
  check(def, 'Customer A chưa có địa chỉ mặc định');
  check(before.length <= 4, `Customer A đã có ${before.length} địa chỉ, không còn chỗ để test thêm`);
  check(!before.some((a) => a.addressDetail.startsWith('ST ')), 'Còn địa chỉ "ST ..." của lần chạy trước, cần dọn trước');
  original = before;
  console.log(`Customer A: ${before.length} địa chỉ. SP: ${product.name} · ${product.color} · ${product.size}`);

  await rec.tc('ST-ADR-01', async () => {
    await openList(cust);
    await cust.getByRole('button', { name: /Thêm địa chỉ mới$/ }).click();
    await cust.waitForURL('**/addresses/new');
    const submit = cust.getByRole('button', { name: /Thêm địa chỉ$/ });
    await cust.waitForFunction(() => ![...document.querySelectorAll('button[type=submit]')].some((b) => b.disabled));
    await submit.click();
    for (const m of ['Tên người nhận là bắt buộc.', 'Số điện thoại là bắt buộc.', 'Vui lòng chọn Tỉnh/Thành phố.', 'Vui lòng chọn Phường/Xã.', 'Số nhà, tên đường là bắt buộc.']) await seeText(cust, m);
    await snap(cust, 'ST-ADR-01');
    await fillForm({ name: 'Nguyen Van 2', phone: '091234567', detail: 'A' });
    await submit.click();
    for (const m of ['Tên người nhận chỉ được gồm chữ cái và khoảng trắng.', 'Số điện thoại gồm 10 chữ số, bắt đầu bằng 0 (ví dụ 0912345678).', 'Số nhà, tên đường phải từ 2 đến 255 ký tự.']) await seeText(cust, m);
    await snap(cust, 'ST-ADR-01');
    await cust.getByRole('button', { name: 'Hủy', exact: true }).click();
    await cust.waitForURL((u) => u.pathname === '/addresses');
    check((await listAddresses(cust)).length === original.length, 'Số địa chỉ đã thay đổi');
  });

  await rec.tc('ST-ADR-02', async () => {
    await openList(cust);
    await cust.getByRole('button', { name: /Thêm địa chỉ mới$/ }).click();
    await cust.waitForURL('**/addresses/new');
    await fillForm(ADDED);
    await pick('Chọn hoặc gõ tìm Tỉnh/Thành phố', ADDED.province);
    ward = await pick('Chọn hoặc gõ tìm Phường/Xã');
    await cust.getByRole('button', { name: /Thêm địa chỉ$/ }).click();
    await cust.waitForURL((u) => u.pathname === '/addresses');
    const c = card(ADDED.detail);
    await c.waitFor();
    const text = await flat(c);
    for (const t of [ADDED.name, ADDED.phone, ward, ADDED.province]) check(text.includes(t), `Thẻ mới thiếu "${t}": ${text}`);
    check(!text.includes('Ưu tiên khi thanh toán'), 'Địa chỉ mới lại là mặc định');
    check((await savedCount(cust)) === original.length + 1, `Đã lưu ${await savedCount(cust)}, mong đợi ${original.length + 1}`);
    await c.scrollIntoViewIfNeeded();
  });

  await rec.tc('ST-ADR-03', async () => {
    await buyNow(cust, product);
    const box = deliveryBox(cust);
    check((await flat(box)).includes(def.addressDetail), `Không chọn sẵn địa chỉ mặc định: ${await flat(box)}`);
    await cust.getByRole('button', { name: 'Thay đổi' }).click();
    const dlg = cust.getByRole('dialog').filter({ hasText: 'Địa chỉ nhận hàng' });
    const option = dlg.locator('.MuiCard-root').filter({ hasText: ADDED.detail });
    await option.waitFor();
    await snap(cust, 'ST-ADR-03');
    await option.click();
    await dlg.waitFor({ state: 'hidden' });
    const text = await flat(box);
    for (const t of [ADDED.name, ADDED.phone, ADDED.detail]) check(text.includes(t), `Khung địa chỉ thiếu "${t}": ${text}`);
    // Tính xong phí vận chuyển thì nút Đặt hàng mới bấm được
    await cust.locator('button:not([disabled])').filter({ hasText: /^Đặt hàng$/ }).waitFor({ timeout: 30000 });
    check(/Phí vận chuyển (Miễn phí|[\d.]+)/.test(await flat(cust.locator('body'))), 'Không hiện phí vận chuyển');
  });

  await rec.tc('ST-ADR-04', async () => {
    await openList(cust);
    await card(ADDED.detail).getByText(ADDED.detail, { exact: true }).click();
    await cust.waitForURL(/\/addresses\/\d+$/);
    for (const t of ['Chi tiết địa chỉ', ADDED.name, ADDED.phone, ADDED.detail, ward, ADDED.province, 'Vị trí trên bản đồ']) await seeText(cust, t);
    await settle(cust);
  });

  await rec.tc('ST-ADR-05', async () => {
    await openList(cust);
    await card(ADDED.detail).getByRole('button', { name: /Chỉnh sửa$/ }).click();
    await cust.waitForURL(/\/addresses\/\d+\/edit$/);
    await cust.waitForFunction(() => document.querySelector('input[placeholder="Nhập họ và tên người nhận"]')?.value);
    check((await cust.getByPlaceholder('Nhập họ và tên người nhận').inputValue()) === ADDED.name, 'Tên điền sẵn không đúng');
    check((await cust.getByPlaceholder('Nhập số điện thoại (10 chữ số)').inputValue()) === ADDED.phone, 'Số điện thoại điền sẵn không đúng');
    check((await cust.getByPlaceholder('Ví dụ: Số 186, đường 72').inputValue()) === ADDED.detail, 'Địa chỉ điền sẵn không đúng');
    await fillForm(EDITED);
    await cust.getByRole('button', { name: /Lưu thay đổi$/ }).click();
    await cust.waitForURL((u) => u.pathname === '/addresses');
    await card(EDITED.detail).waitFor();
    check((await flat(card(EDITED.detail))).includes(EDITED.phone), 'Thẻ chưa có số điện thoại mới');
    check(!(await cust.getByText(ADDED.detail, { exact: true }).count()), 'Địa chỉ cũ vẫn còn');
    await card(EDITED.detail).scrollIntoViewIfNeeded();
  });

  await rec.tc('ST-ADR-06', async () => {
    await openList(cust);
    await makeDefault(EDITED.detail);
    await openList(cust);
    check((await cust.getByText('Ưu tiên khi thanh toán', { exact: true }).count()) === 1, 'Không phải đúng 1 địa chỉ mặc định');
    const first = await flat(cust.getByRole('button', { name: /Chỉnh sửa$/ }).first().locator('xpath=ancestor::div[3]'));
    check(first.includes(EDITED.detail), `Thẻ đầu tiên không phải địa chỉ ST: ${first}`);
    await snap(cust, 'ST-ADR-06');
    await buyNow(cust, product);
    check((await flat(deliveryBox(cust))).includes(EDITED.detail), 'Trang đặt hàng không chọn sẵn địa chỉ mặc định mới');
  });

  await rec.tc('ST-ADR-07', async () => {
    await openList(cust);
    const n = await savedCount(cust);
    await card(EDITED.detail).getByRole('button', { name: /Xóa$/ }).click();
    const notice = cust.getByRole('dialog').filter({ hasText: 'Không thể xóa địa chỉ mặc định' });
    await notice.getByText('Nếu muốn xóa địa chỉ này, hãy đặt một địa chỉ khác làm mặc định trước.').waitFor();
    await snap(cust, 'ST-ADR-07');
    await notice.getByRole('button', { name: 'Đóng' }).click();
    await notice.waitFor({ state: 'hidden' });
    check((await listAddresses(cust)).length === n, 'Số địa chỉ đã thay đổi');
  });

  await rec.tc('ST-ADR-08', async () => {
    await openList(cust);
    await makeDefault(def.addressDetail);
    const n = await savedCount(cust);
    await card(EDITED.detail).getByRole('button', { name: /Xóa$/ }).click();
    const del = cust.getByRole('dialog').filter({ hasText: 'Xóa địa chỉ giao hàng?' });
    await del.waitFor();
    await snap(cust, 'ST-ADR-08');
    await del.getByRole('button', { name: 'Hủy', exact: true }).click();
    await del.waitFor({ state: 'hidden' });
    check((await savedCount(cust)) === n, 'Bấm Hủy nhưng địa chỉ bị xóa');
    await card(EDITED.detail).getByRole('button', { name: /Xóa$/ }).click();
    await del.getByRole('button', { name: 'Xóa địa chỉ' }).click();
    await del.waitFor({ state: 'hidden' });
    await cust.getByText(`Đã lưu ${n - 1}/5 địa chỉ`).waitFor();
    check(!(await cust.getByText(EDITED.detail, { exact: true }).count()), 'Địa chỉ vẫn còn');
  });

  await rec.tc('ST-ADR-09', async () => {
    for (let i = (await listAddresses(cust)).length; i < 5; i++) {
      const res = await api(cust, 'POST', '/customer/addresses', {
        recipientName: 'ST Giới hạn', phone: '0912345678', provinceCode: def.provinceCode, provinceName: def.provinceName,
        wardCode: def.wardCode, wardName: def.wardName, addressDetail: `ST Giới hạn ${i}`, isDefault: false
      });
      check(res.status < 300, `Không thêm được địa chỉ chuẩn bị: ${res.status} ${JSON.stringify(res.data)}`);
    }
    await openList(cust);
    check((await savedCount(cust)) === 5, `Đã lưu ${await savedCount(cust)}/5`);
    await cust.getByRole('button', { name: /Thêm địa chỉ mới$/ }).click();
    const notice = cust.getByRole('dialog').filter({ hasText: 'Đã đạt giới hạn địa chỉ' });
    await notice.getByText('Bạn đã lưu tối đa 5 địa chỉ giao hàng. Vui lòng xóa bớt địa chỉ không còn sử dụng để thêm địa chỉ mới.').waitFor();
    await snap(cust, 'ST-ADR-09');
    await notice.getByRole('button', { name: 'Đóng' }).click();
    await notice.waitFor({ state: 'hidden' });
    check(pathOf(cust) === '/addresses' && (await savedCount(cust)) === 5, 'Danh sách không còn đúng 5 địa chỉ');
  });

  await rec.tc('ST-ADR-10', async () => {
    const b = await newPage(browser);
    try {
      await uiLogin(b, ACCOUNTS.customerB);
      await b.goto(`${BASE}/addresses/${def.addressId}`);
      await seeText(b, 'Không tìm thấy địa chỉ giao hàng.');
      const body = await b.locator('body').innerText();
      check(!body.includes(`${def.addressDetail}, ${def.wardName}`), 'Lộ địa chỉ của Customer A');
      check((await api(b, 'GET', `/customer/addresses/${def.addressId}`)).status === 404, 'API không trả 404');
    } finally {
      await b.context().close();
    }
  });

  await rec.tc('ST-ADR-11', async () => {
    const o = await newPage(browser);
    try {
      await uiLogin(o, ACCOUNTS.owner);
      await o.goto(`${BASE}/addresses`, { waitUntil: 'commit' });
      await o.waitForURL((u) => u.pathname === '/workspace', { waitUntil: 'commit' });
    } finally {
      await o.context().close();
    }
    const g = await newPage(browser);
    try {
      await g.goto(`${BASE}/addresses`, { waitUntil: 'commit' });
      await g.waitForURL((u) => u.pathname === '/login', { waitUntil: 'commit' });
      await g.getByLabel('Email').waitFor();
    } finally {
      await g.context().close();
    }
  });
} finally {
  if (original) {
    const keep = new Set(original.map((a) => a.addressId));
    const def = original.find((a) => a.isDefault);
    if (!(await listAddresses(cust)).find((a) => a.addressId === def.addressId)?.isDefault) await api(cust, 'PATCH', `/customer/addresses/${def.addressId}/default`);
    for (const a of await listAddresses(cust)) if (!keep.has(a.addressId) && a.addressDetail.startsWith('ST ')) await api(cust, 'DELETE', `/customer/addresses/${a.addressId}`);
    const after = await listAddresses(cust);
    const same = after.length === original.length && after.find((a) => a.isDefault)?.addressId === def.addressId;
    console.log(same ? 'Dọn dẹp: sổ địa chỉ đã về như ban đầu.' : `DỌN DẸP CHƯA ĐỦ: còn ${after.length}, ban đầu ${original.length}`);
  }
  rec.save();
  await browser.close();
}
