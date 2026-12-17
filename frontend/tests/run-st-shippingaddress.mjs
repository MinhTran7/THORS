// System test (end-to-end) tab "Shipping Address" của Report-5.3: giao diện thật + backend + database thật.
// Chạy: node tests/run-st-shippingaddress.mjs   (chạy lại vài case: ST_ONLY=ST-ADR-02,ST-ADR-09)
// Dùng sổ địa chỉ của Customer A: địa chỉ test đều bắt đầu bằng "ST ", cuối cùng xóa hết và trả lại địa chỉ mặc định ban đầu.
import { ACCOUNTS, BASE, api, check, launch, newPage, recorder, seeText, settle, uiLogin } from './st-lib.mjs';

const rec = recorder('shippingaddress');
const browser = await launch();
const cust = rec.track(await newPage(browser));
const custB = rec.track(await newPage(browser));
const owner = rec.track(await newPage(browser));
const guest = rec.track(await newPage(browser));

const ADDED = { name: 'ST Nguyễn Văn An', phone: '0912345678', province: 'Thành phố Hà Nội', detail: 'ST Số 186, đường 72' };
const EDITED = { phone: '0911222333', detail: 'ST Số 190, đường 72' };

// Danh sách địa chỉ của khách đang đăng nhập ở trang page
async function listAddresses(page) {
  const res = await api(page, 'GET', '/customer/addresses');
  return Array.isArray(res.data) ? res.data : (res.data?.items ?? []);
}

// Mở trang Địa chỉ giao hàng và chờ tải xong
async function openList(page) {
  await page.goto(`${BASE}/addresses`);
  await settle(page);
  await page.getByText(/^Đã lưu \d+\/5 địa chỉ$|Bạn chưa lưu địa chỉ giao hàng nào/).first().waitFor();
}

// Số địa chỉ ở dòng "Đã lưu N/5 địa chỉ"
const savedCount = async (page) => Number((await page.getByText(/^Đã lưu \d+\/5 địa chỉ$/).innerText()).match(/(\d+)\//)[1]);

// Thẻ địa chỉ có số nhà, tên đường = detail
const card = (page, detail) =>
  page
    .locator('div')
    .filter({ has: page.getByText(detail, { exact: true }) })
    .filter({ has: page.getByRole('button', { name: /Chỉnh sửa$/ }) })
    .last();

// Chọn một mục trong ô chọn (Autocomplete): name = tên mục, không có thì chọn mục đầu tiên
async function pick(page, placeholder, name) {
  const input = page.getByPlaceholder(placeholder);
  await input.click();
  if (name) await input.fill(name);
  const option = name ? page.getByRole('option', { name, exact: true }) : page.getByRole('option').first();
  await option.waitFor();
  const text = (await option.innerText()).trim();
  await option.click();
  return text;
}

// Điền form địa chỉ
async function fillForm(page, { name, phone, detail }) {
  if (name !== undefined) await page.getByPlaceholder('Nhập họ và tên người nhận').fill(name);
  if (phone !== undefined) await page.getByPlaceholder('Nhập số điện thoại (10 chữ số)').fill(phone);
  if (detail !== undefined) await page.getByPlaceholder('Ví dụ: Số 186, đường 72').fill(detail);
}

let original = [];
let ward = '';
try {
  await uiLogin(cust, ACCOUNTS.customerA);
  original = await listAddresses(cust);
  const originalDefault = original.find((a) => a.isDefault);
  check(originalDefault, 'Customer A chưa có địa chỉ mặc định');
  console.log(`Customer A có ${original.length} địa chỉ, mặc định: "${originalDefault.addressDetail}"`);

  await rec.tc('ST-ADR-01', async () => {
    await openList(cust);
    await seeText(cust, 'Địa chỉ giao hàng');
    await cust.getByRole('button', { name: /Thêm địa chỉ mới$/ }).waitFor();
    check((await savedCount(cust)) === original.length, `Đã lưu ${await savedCount(cust)}, thực tế ${original.length}`);
    for (const a of original) {
      const text = (await card(cust, a.addressDetail).innerText()).replace(/\s+/g, ' ');
      for (const t of [a.wardName, a.provinceName, a.recipientName, 'Chỉnh sửa', 'Xóa']) check(text.includes(t), `Thẻ "${a.addressDetail}" thiếu "${t}"`);
      if (a.isDefault) for (const t of ['Mặc định', 'Ưu tiên khi thanh toán']) check(text.includes(t), `Thẻ mặc định thiếu "${t}"`);
    }
  });

  await rec.tc('ST-ADR-02', async () => {
    await openList(cust);
    const before = await savedCount(cust);
    // Bước 1
    await cust.getByRole('button', { name: /Thêm địa chỉ mới$/ }).click();
    await cust.waitForURL('**/addresses/new');
    await settle(cust);
    const submit = cust.getByRole('button', { name: /Thêm địa chỉ$/ });
    await submit.click();
    for (const msg of [
      'Tên người nhận là bắt buộc.',
      'Số điện thoại là bắt buộc.',
      'Vui lòng chọn Tỉnh/Thành phố.',
      'Vui lòng chọn Phường/Xã.',
      'Số nhà, tên đường là bắt buộc.'
    ])
      await seeText(cust, msg);
    // Bước 2
    await fillForm(cust, { name: 'Nguyen Van 2', phone: '091234567', detail: 'A' });
    await submit.click();
    for (const msg of [
      'Tên người nhận chỉ được gồm chữ cái và khoảng trắng.',
      'Số điện thoại gồm 10 chữ số, bắt đầu bằng 0 (ví dụ 0912345678).',
      'Số nhà, tên đường phải từ 2 đến 255 ký tự.'
    ])
      await seeText(cust, msg);
    // Bước 3
    const phone = cust.getByPlaceholder('Nhập số điện thoại (10 chữ số)');
    await phone.fill('');
    await phone.pressSequentially('09a1-2345678999');
    check((await phone.inputValue()) === '0912345678', `Ô số điện thoại: "${await phone.inputValue()}"`);
    // Bước 4
    await cust.getByRole('button', { name: 'Hủy', exact: true }).click();
    await cust.waitForURL((u) => u.pathname === '/addresses');
    check((await listAddresses(cust)).length === before, 'Số địa chỉ đã thay đổi');
  });

  await rec.tc('ST-ADR-03', async () => {
    await openList(cust);
    const before = await savedCount(cust);
    // Bước 1
    await cust.getByRole('button', { name: /Thêm địa chỉ mới$/ }).click();
    await cust.waitForURL('**/addresses/new');
    await settle(cust);
    await seeText(cust, 'Thêm địa chỉ giao hàng');
    // Bước 2
    await fillForm(cust, ADDED);
    await pick(cust, 'Chọn hoặc gõ tìm Tỉnh/Thành phố', ADDED.province);
    ward = await pick(cust, 'Chọn hoặc gõ tìm Phường/Xã');
    // Bước 3
    await cust.getByRole('button', { name: /Thêm địa chỉ$/ }).click();
    await cust.waitForURL((u) => u.pathname === '/addresses');
    await openList(cust);
    const text = (await card(cust, ADDED.detail).innerText()).replace(/\s+/g, ' ');
    for (const t of [ADDED.name, ADDED.phone, ward, ADDED.province]) check(text.includes(t), `Thẻ mới thiếu "${t}": ${text}`);
    check(!text.includes('Mặc định'), 'Địa chỉ mới lại là mặc định');
    check((await savedCount(cust)) === before + 1, `Đã lưu ${await savedCount(cust)}, mong đợi ${before + 1}`);
  });

  await rec.tc('ST-ADR-04', async () => {
    await openList(cust);
    await card(cust, ADDED.detail).getByText(ADDED.detail, { exact: true }).click();
    await cust.waitForURL(/\/addresses\/\d+$/);
    await settle(cust);
    await seeText(cust, 'Chi tiết địa chỉ');
    await cust.getByRole('button', { name: /Chỉnh sửa$/ }).waitFor();
    for (const t of ['Tên người nhận', ADDED.name, 'Số điện thoại', ADDED.phone, 'Số nhà, tên đường', ADDED.detail, 'Phường/Xã', ward, 'Tỉnh/Thành phố', ADDED.province, 'Vị trí trên bản đồ'])
      await seeText(cust, t);
  });

  await rec.tc('ST-ADR-05', async () => {
    await openList(cust);
    // Bước 1
    await card(cust, ADDED.detail).getByRole('button', { name: /Chỉnh sửa$/ }).click();
    await cust.waitForURL(/\/addresses\/\d+\/edit$/);
    await settle(cust);
    await seeText(cust, 'Sửa địa chỉ giao hàng');
    const nameBox = cust.getByPlaceholder('Nhập họ và tên người nhận');
    await cust.waitForFunction(() => document.querySelector('input[placeholder="Nhập họ và tên người nhận"]')?.value);
    check((await nameBox.inputValue()) === ADDED.name, `Tên: ${await nameBox.inputValue()}`);
    check((await cust.getByPlaceholder('Nhập số điện thoại (10 chữ số)').inputValue()) === ADDED.phone, 'Số điện thoại không đúng');
    check((await cust.getByPlaceholder('Ví dụ: Số 186, đường 72').inputValue()) === ADDED.detail, 'Số nhà, tên đường không đúng');
    // Bước 2
    await fillForm(cust, EDITED);
    await cust.getByRole('button', { name: /Lưu thay đổi$/ }).click();
    await cust.waitForURL((u) => u.pathname === '/addresses');
    await openList(cust);
    const text = (await card(cust, EDITED.detail).innerText()).replace(/\s+/g, ' ');
    check(text.includes(EDITED.phone), `Thẻ thiếu "${EDITED.phone}": ${text}`);
    // Bước 3
    await card(cust, originalDefault.addressDetail).getByRole('button', { name: /Chỉnh sửa$/ }).click();
    await cust.waitForURL(/\/addresses\/\d+\/edit$/);
    await settle(cust);
    await seeText(cust, 'Đặt làm địa chỉ mặc định');
    const star = cust.getByText('Đặt làm địa chỉ mặc định', { exact: true }).locator('xpath=ancestor::div[2]').getByRole('button');
    check(await star.isDisabled(), 'Nút ngôi sao của địa chỉ mặc định không bị khóa');
    await cust.getByRole('button', { name: 'Hủy', exact: true }).click();
    await cust.waitForURL((u) => u.pathname === '/addresses');
  });

  // Bấm ngôi sao "Đặt làm mặc định" của một thẻ rồi xác nhận; trả về câu trong hộp thoại
  async function makeDefault(detail) {
    await card(cust, detail).getByRole('button', { name: 'Đặt làm mặc định' }).click();
    const dlg = cust.getByRole('dialog').filter({ hasText: 'Đặt làm địa chỉ mặc định?' });
    await dlg.waitFor();
    const text = (await dlg.innerText()).replace(/\s+/g, ' ');
    await dlg.getByRole('button', { name: 'Đặt mặc định' }).click();
    await dlg.waitFor({ state: 'hidden' });
    await card(cust, detail).filter({ hasText: 'Mặc định' }).waitFor();
    return text;
  }

  await rec.tc('ST-ADR-06', async () => {
    await openList(cust);
    // Bước 1, 2
    const text = await makeDefault(EDITED.detail);
    check(text.includes(`Địa chỉ ${EDITED.detail} sẽ được ưu tiên chọn khi thanh toán.`), `Câu xác nhận: ${text}`);
    await openList(cust);
    const first = (await cust.getByRole('button', { name: /Chỉnh sửa$/ }).first().locator('xpath=ancestor::div[3]').innerText()).replace(/\s+/g, ' ');
    check(first.includes(EDITED.detail), `Thẻ đầu tiên không phải "${EDITED.detail}": ${first}`);
    check((await cust.getByText('Mặc định', { exact: true }).count()) === 1, 'Không phải đúng 1 nhãn "Mặc định"');
    // Bước 3: trả lại mặc định ban đầu
    await makeDefault(originalDefault.addressDetail);
    check((await listAddresses(cust)).find((a) => a.isDefault)?.addressId === originalDefault.addressId, 'Chưa trả lại địa chỉ mặc định ban đầu');
  });

  await rec.tc('ST-ADR-07', async () => {
    await openList(cust);
    const before = await savedCount(cust);
    // Bước 1
    await card(cust, originalDefault.addressDetail).getByRole('button', { name: /Xóa$/ }).click();
    const notice = cust.getByRole('dialog').filter({ hasText: 'Không thể xóa địa chỉ mặc định' });
    await notice.getByText('Nếu muốn xóa địa chỉ này, hãy đặt một địa chỉ khác làm mặc định trước.').waitFor();
    await notice.getByRole('button', { name: 'Đóng' }).click();
    await notice.waitFor({ state: 'hidden' });
    // Bước 2
    await card(cust, EDITED.detail).getByRole('button', { name: /Xóa$/ }).click();
    const del = cust.getByRole('dialog').filter({ hasText: 'Xóa địa chỉ giao hàng?' });
    await del.waitFor();
    const text = (await del.innerText()).replace(/\s+/g, ' ');
    check(text.includes(`Bạn có chắc muốn xóa địa chỉ ${EDITED.detail} không?`), `Câu xác nhận: ${text}`);
    await del.getByRole('button', { name: 'Hủy', exact: true }).click();
    await del.waitFor({ state: 'hidden' });
    check((await savedCount(cust)) === before, 'Hủy nhưng địa chỉ bị xóa');
    // Bước 3
    await card(cust, EDITED.detail).getByRole('button', { name: /Xóa$/ }).click();
    await del.getByRole('button', { name: 'Xóa địa chỉ' }).click();
    await del.waitFor({ state: 'hidden' });
    await card(cust, EDITED.detail).waitFor({ state: 'detached' });
    check((await savedCount(cust)) === before - 1, `Đã lưu ${await savedCount(cust)}, mong đợi ${before - 1}`);
  });

  await rec.tc('ST-ADR-08', async () => {
    // Bước 1 (chuẩn bị): thêm qua API cho đủ 5 địa chỉ, dùng lại tỉnh / phường của một địa chỉ đang có
    const base = (await listAddresses(cust))[0];
    for (let i = 1; (await listAddresses(cust)).length < 5; i++) {
      const res = await api(cust, 'POST', '/customer/addresses', {
        recipientName: 'ST Giới hạn',
        phone: '0912345678',
        provinceCode: base.provinceCode,
        provinceName: base.provinceName,
        wardCode: base.wardCode,
        wardName: base.wardName,
        addressDetail: `ST Giới hạn ${i}`,
        isDefault: false
      });
      check(res.status < 300, `Không thêm được địa chỉ chuẩn bị: ${res.status} ${JSON.stringify(res.data)}`);
    }
    await openList(cust);
    check((await savedCount(cust)) === 5, `Đã lưu ${await savedCount(cust)}/5`);
    // Bước 2
    await cust.getByRole('button', { name: /Thêm địa chỉ mới$/ }).click();
    const notice = cust.getByRole('dialog').filter({ hasText: 'Đã đạt giới hạn địa chỉ' });
    await notice
      .getByText('Bạn đã lưu tối đa 5 địa chỉ giao hàng. Vui lòng xóa bớt địa chỉ không còn sử dụng để thêm địa chỉ mới.')
      .waitFor();
    check(new URL(cust.url()).pathname === '/addresses', `Đã rời /addresses: ${cust.url()}`);
    // Bước 3
    await notice.getByRole('button', { name: 'Đóng' }).click();
    await notice.waitFor({ state: 'hidden' });
    // Bước 4: dọn dữ liệu ở finally
  });

  await rec.tc('ST-ADR-09', async () => {
    // Bước 1
    await uiLogin(custB, ACCOUNTS.customerB);
    await openList(custB);
    for (const a of original) check(!(await custB.getByText(a.addressDetail, { exact: true }).count()) || a.addressDetail.length < 4, `B thấy địa chỉ "${a.addressDetail}" của A`);
    const mine = await listAddresses(custB);
    check(!mine.some((a) => original.some((o) => o.addressId === a.addressId)), 'API trả địa chỉ của A cho B');
    // Bước 2
    await custB.goto(`${BASE}/addresses/${original[0].addressId}`);
    await settle(custB);
    await seeText(custB, 'Không tìm thấy địa chỉ giao hàng.');
    // Bước 3
    await uiLogin(owner, ACCOUNTS.owner);
    await owner.goto(`${BASE}/addresses`, { waitUntil: 'commit' });
    await owner.waitForURL((u) => u.pathname === '/workspace', { timeout: 15000, waitUntil: 'commit' });
    // Bước 4
    await guest.goto(`${BASE}/addresses`, { waitUntil: 'commit', timeout: 30000 });
    await guest.waitForURL((u) => u.pathname === '/login', { timeout: 15000, waitUntil: 'commit' });
  });
} finally {
  // Trả sổ địa chỉ của Customer A về như cũ: mặc định ban đầu, xóa các địa chỉ "ST ..."
  try {
    const def = original.find((a) => a.isDefault);
    let now = await listAddresses(cust);
    if (def && !now.find((a) => a.addressId === def.addressId)?.isDefault) await api(cust, 'PATCH', `/customer/addresses/${def.addressId}/default`);
    now = await listAddresses(cust);
    for (const a of now)
      if (!original.some((o) => o.addressId === a.addressId) && a.addressDetail.startsWith('ST ')) {
        const res = await api(cust, 'DELETE', `/customer/addresses/${a.addressId}`);
        console.log(`Dọn dẹp: xóa "${a.addressDetail}" -> ${res.status}`);
      }
    const after = await listAddresses(cust);
    console.log(`Customer A còn ${after.length} địa chỉ (ban đầu ${original.length}), mặc định: "${after.find((a) => a.isDefault)?.addressDetail}"`);
  } catch (e) {
    console.log(`Dọn dẹp lỗi: ${e.message}`);
  }
  rec.save();
  await browser.close();
}
