// System test (end-to-end) tab "Promotion" của Report-5.3: giao diện thật + backend + database thật.
// Chạy: node tests/run-st-promotion.mjs   (chạy lại vài case: ST_ONLY=ST-PRM-03,ST-PRM-12)
// Tạo khuyến mãi sẽ gửi thông báo cho mọi khách hàng và mã đã "Kết thúc sớm" không xóa được (không đảo ngược được):
// chỉ chạy các case tạo dữ liệu khi có ST_PROMO_CREATE_OK=1, nếu không ghi Pending.
// Dữ liệu test đều tên "ST ...", khuyến mãi sắp diễn ra được xóa lại trong finally.
import { ACCOUNTS, BASE, api, check, launch, newPage, recorder, seeText, settle, uiLogin, waitFor } from './st-lib.mjs';

const CREATE_OK = process.env.ST_PROMO_CREATE_OK === '1';
const PENDING_REASON = 'Chờ đồng ý: tạo khuyến mãi gửi thông báo cho mọi khách hàng (đặt ST_PROMO_CREATE_OK=1 để chạy).';

const rec = recorder('promotion');
const browser = await launch();
const owner = rec.track(await newPage(browser));
const cust = rec.track(await newPage(browser));
const family = rec.track(await newPage(browser));
const guest = rec.track(await newPage(browser));

// Thêm số 0 phía trước
const pad = (n) => String(n).padStart(2, '0');
// Giá trị ô ngày giờ (giờ máy) của hôm nay + days, giờ hh:mm; không truyền time thì lấy giờ hiện tại
const at = (days, time) => {
  const d = new Date();
  d.setDate(d.getDate() + days);
  const hm = time ?? `${pad(d.getHours())}:${pad(d.getMinutes())}`;
  return `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())}T${hm}`;
};
// dd/mm/yyyy của hôm nay + days
const dmy = (days) => {
  const d = new Date();
  d.setDate(d.getDate() + days);
  return `${pad(d.getDate())}/${pad(d.getMonth() + 1)}/${d.getFullYear()}`;
};
const now = new Date();
const stamp = `${pad(now.getHours())}${pad(now.getMinutes())}${pad(now.getSeconds())} ${pad(now.getDate())}${pad(now.getMonth() + 1)}`;

// Danh sách khuyến mãi qua API của Owner (chuẩn bị / kiểm tra / dọn dẹp)
async function listPromotions() {
  const res = await api(owner, 'GET', '/promotions');
  const data = res.data;
  return Array.isArray(data) ? data : (data?.content ?? data?.data ?? []);
}
const findByName = async (name) => (await listPromotions()).find((p) => p.name === name);

// Các tên khuyến mãi test đã tạo, để dọn dẹp
const created = new Set();

// Bấm nút lưu (tên nút có thêm chữ của biểu tượng ở đầu nên so phần cuối) rồi chờ sang trang đích;
// nếu hiện thông báo lỗi góc trên (Snackbar, không phải ô thông tin trên form) thì báo lỗi đó
async function submitTo(page, label, urlPattern) {
  await page.getByRole('button', { name: new RegExp(`${label}$`) }).click();
  const toast = page.locator('.MuiSnackbar-root [role="alert"]');
  const result = await Promise.race([
    page.waitForURL(urlPattern, { timeout: 15000 }).then(() => 'ok'),
    toast.first().waitFor({ state: 'visible', timeout: 15000 }).then(async () => `Lỗi: ${await toast.first().innerText()}`)
  ]).catch((e) => `Không chuyển trang: ${e.message.split('\n')[0]}`);
  check(result === 'ok', `Bấm "${label}": ${result}`);
  await settle(page);
}

// Mở trang danh sách và chờ tải xong (hết chữ "Đang tải danh sách khuyến mãi...", có dòng hoặc câu "Không có ...")
async function openList(page, path) {
  await page.goto(`${BASE}${path}`);
  await settle(page);
  await page.getByText('Đang tải danh sách khuyến mãi...').waitFor({ state: 'hidden' });
  await page
    .getByRole('link', { name: /^Xem chi tiết / })
    .first()
    .or(page.getByText('Không có chương trình khuyến mãi nào phù hợp.'))
    .waitFor();
}

// Mở trang danh sách và lọc theo tên để dòng cần tìm ở trang 1
async function openRow(page, path, name) {
  await openList(page, path);
  await page.getByPlaceholder('Tìm theo tên khuyến mãi...').fill(name);
  const row = page.getByRole('link', { name: `Xem chi tiết ${name}`, exact: true });
  await row.waitFor();
  return row;
}

// Mở menu "Tùy chọn khác" của một dòng
async function openMenu(page, row) {
  await row.getByRole('button', { name: 'Tùy chọn khác' }).click();
  await page.getByRole('menu').waitFor();
}

// Hộp thoại đang mở có tiêu đề title
const dialog = (page, title) => page.getByRole('dialog').filter({ hasText: title });

// Điền thông tin chung của form
async function fillGeneral(page, { name, start, end }) {
  if (name !== undefined) await page.getByLabel('Tên chương trình').fill(name);
  if (start !== undefined) await page.getByLabel('Bắt đầu', { exact: true }).fill(start);
  if (end !== undefined) await page.getByLabel('Kết thúc', { exact: true }).fill(end);
}

// Dòng sản phẩm trong bảng chọn (div có ô chọn ở ngay trong), trừ dòng "Chọn tất cả"
const productRows = (page) =>
  page.locator('div:has(> .MuiCheckbox-root)').filter({ hasNotText: 'Chọn tất cả' });

// Dọn dẹp qua API: xóa khuyến mãi test sắp diễn ra; mã test "kết thúc sớm" còn đang chạy (lần chạy trước dừng giữa chừng) thì kết thúc ngay
async function cleanup() {
  for (const p of await listPromotions()) {
    if (p.name.startsWith('ST Voucher kết thúc sớm ') && p.canEndEarly) {
      const res = await api(owner, 'POST', `/promotions/${p.promotionId}/end`);
      console.log(`Dọn dẹp: kết thúc sớm "${p.name}" -> ${res.status}`);
    }
  }
  for (const name of created) {
    const p = await findByName(name).catch(() => null);
    if (p?.canDelete) {
      const res = await api(owner, 'DELETE', `/promotions/${p.promotionId}`);
      console.log(`Dọn dẹp: xóa "${name}" -> ${res.status}`);
    } else if (p) {
      console.log(`Dọn dẹp: "${name}" không xóa được (${p.schedule}), để lại trong dữ liệu.`);
    }
  }
}

const productPromo = { name: `ST KM sản phẩm ${stamp}`, start: at(30, '09:00'), end: at(31, '21:00'), product: null };
const voucher = { name: `ST Voucher ${stamp}`, start: at(30, '09:00'), end: at(31, '21:00') };

try {
  await uiLogin(owner, ACCOUNTS.owner);

  await rec.tc('ST-PRM-01', async () => {
    await openList(owner, '/promotions');
    await owner.getByRole('heading', { name: 'Khuyến mãi sản phẩm', exact: true }).waitFor();
    await owner.getByRole('button', { name: 'Thêm khuyến mãi sản phẩm' }).waitFor();
    await owner.getByPlaceholder('Tìm theo tên khuyến mãi...').waitFor();
    await seeText(owner, 'Thời gian', { exact: true });
    await seeText(owner, 'Trạng thái', { exact: true });
    await owner.getByRole('button', { name: 'Bỏ lọc' }).waitFor();
    for (const col of ['STT', 'Tên khuyến mãi', 'Mức giảm', 'Thời gian', 'Trạng thái', 'Thao tác'])
      await owner.getByRole('columnheader', { name: col, exact: true }).waitFor();
    const rows = owner.getByRole('link', { name: /^Xem chi tiết / });
    const n = await rows.count();
    for (let i = 0; i < n; i++) {
      const text = await rows.nth(i).innerText();
      check(/Sắp diễn ra|Đang diễn ra|Đã kết thúc/.test(text), `Dòng ${i + 1} thiếu trạng thái thời gian: ${text}`);
      check(/Đang bật|Đang tắt|Đã kết thúc/.test(text), `Dòng ${i + 1} thiếu trạng thái bật/tắt: ${text}`);
    }
  });

  await rec.tc('ST-PRM-02', async () => {
    await openList(owner, '/promotions');
    const rows = owner.getByRole('link', { name: /^Xem chi tiết / });
    const before = await rows.count();
    const search = owner.getByPlaceholder('Tìm theo tên khuyến mãi...');
    // Bước 1
    await search.fill('ST không tồn tại');
    await seeText(owner, 'Không có chương trình khuyến mãi nào phù hợp.');
    // Bước 2
    await owner.getByRole('button', { name: 'Bỏ lọc' }).click();
    check((await search.inputValue()) === '', 'Ô tìm kiếm chưa được xóa');
    check((await rows.count()) === before, `Bỏ lọc: ${await rows.count()} dòng, ban đầu ${before}`);
    // Bước 3: ô chọn thứ nhất là "Thời gian"
    await owner.getByRole('combobox').nth(0).click();
    await owner.getByRole('option', { name: 'Đã kết thúc', exact: true }).click();
    await settle(owner, 300);
    const n = await rows.count();
    if (n === 0) await seeText(owner, 'Không có chương trình khuyến mãi nào phù hợp.');
    for (let i = 0; i < n; i++) check((await rows.nth(i).innerText()).includes('Đã kết thúc'), `Dòng ${i + 1} không phải "Đã kết thúc"`);
    // Bước 4
    await owner.getByRole('button', { name: 'Bỏ lọc' }).click();
    check((await rows.count()) === before, `Bỏ lọc lần 2: ${await rows.count()} dòng, ban đầu ${before}`);
  });

  await rec.tc('ST-PRM-03', async () => {
    const countBefore = (await listPromotions()).length;
    await owner.goto(`${BASE}/promotions`);
    await settle(owner);
    await owner.getByRole('button', { name: 'Thêm khuyến mãi sản phẩm' }).click();
    await owner.waitForURL('**/promotions/add');
    await settle(owner);
    const submit = owner.getByRole('button', { name: /Tạo khuyến mãi sản phẩm$/ });
    // Bước 1
    await submit.click();
    for (const msg of [
      'Vui lòng nhập tên chương trình.',
      'Vui lòng chọn thời gian bắt đầu.',
      'Vui lòng chọn thời gian kết thúc.',
      'Vui lòng nhập mức giảm.',
      'Vui lòng chọn ít nhất một sản phẩm.'
    ])
      await seeText(owner, msg);
    // Bước 2
    await owner.getByLabel('Giảm bao nhiêu phần trăm').fill('150');
    await submit.click();
    await seeText(owner, 'Mức giảm theo phần trăm tối đa là 100%.');
    // Bước 3
    await fillGeneral(owner, { start: at(1, '10:00'), end: at(1, '09:00') });
    await submit.click();
    await seeText(owner, 'Thời gian kết thúc phải sau thời gian bắt đầu.');
    // Bước 4
    await owner.getByRole('button', { name: 'Hủy', exact: true }).click();
    await owner.waitForURL((u) => u.pathname === '/promotions');
    check((await listPromotions()).length === countBefore, 'Số khuyến mãi thay đổi sau khi Hủy');
  });

  if (!CREATE_OK) {
    for (const id of ['ST-PRM-04', 'ST-PRM-05', 'ST-PRM-06', 'ST-PRM-07', 'ST-PRM-08', 'ST-PRM-09', 'ST-PRM-10', 'ST-PRM-11'])
      if (!process.env.ST_ONLY || process.env.ST_ONLY.split(',').includes(id)) rec.skip(id, 'Pending', PENDING_REASON);
  } else {
    await rec.tc('ST-PRM-04', async () => {
      await owner.goto(`${BASE}/promotions`);
      await settle(owner);
      await owner.getByRole('button', { name: 'Thêm khuyến mãi sản phẩm' }).click();
      await owner.waitForURL('**/promotions/add');
      await settle(owner);
      // Bước 2
      await fillGeneral(owner, productPromo);
      await owner.getByRole('button', { name: '10%', exact: true }).click();
      // Bước 3: sản phẩm đầu tiên chưa thuộc khuyến mãi nào (ô chọn không bị khóa)
      await seeText(owner, 'Đã chọn 0 sản phẩm');
      const free = productRows(owner).filter({ hasNot: owner.locator('.Mui-disabled') }).first();
      await free.waitFor();
      productPromo.product = (await free.locator('p').first().innerText()).trim();
      await free.click();
      await seeText(owner, 'Đã chọn 1 sản phẩm');
      // Bước 4
      created.add(productPromo.name);
      await submitTo(owner, 'Tạo khuyến mãi sản phẩm', (u) => u.pathname === '/promotions');
      const row = await openRow(owner, '/promotions', productPromo.name);
      const text = await row.innerText();
      for (const t of ['10%', 'Sắp diễn ra', 'Đang bật']) check(text.includes(t), `Dòng mới thiếu "${t}": ${text}`);
    });

    await rec.tc('ST-PRM-05', async () => {
      check(productPromo.product, 'Thiếu sản phẩm của ST-PRM-04');
      const countBefore = (await listPromotions()).length;
      await owner.goto(`${BASE}/promotions`);
      await settle(owner);
      await owner.getByRole('button', { name: 'Thêm khuyến mãi sản phẩm' }).click();
      await owner.waitForURL('**/promotions/add');
      await settle(owner);
      // Bước 2
      await fillGeneral(owner, { start: productPromo.start, end: productPromo.end });
      // Bước 3
      await owner.getByPlaceholder('Tìm sản phẩm...').fill(productPromo.product);
      const row = productRows(owner).filter({ hasText: productPromo.product }).first();
      await row.waitFor();
      const text = await row.innerText();
      check(text.includes(`Đang thuộc KM “${productPromo.name}” (`), `Dòng sản phẩm không báo đang thuộc KM: ${text}`);
      check(await row.locator('.MuiCheckbox-root.Mui-disabled').count(), 'Ô chọn sản phẩm không bị khóa');
      await row.click({ force: true });
      await seeText(owner, 'Đã chọn 0 sản phẩm');
      // Bước 4
      await owner.getByRole('button', { name: 'Hủy', exact: true }).click();
      await owner.waitForURL((u) => u.pathname === '/promotions');
      check((await listPromotions()).length === countBefore, 'Đã tạo thêm khuyến mãi');
    });

    await rec.tc('ST-PRM-06', async () => {
      check(await findByName(productPromo.name), 'Thiếu khuyến mãi của ST-PRM-04');
      const row = await openRow(owner, '/promotions', productPromo.name);
      // Bước 1
      await row.getByRole('button', { name: 'Chỉnh sửa' }).click();
      await owner.waitForURL(/\/promotions\/\d+\/edit$/);
      await settle(owner);
      await owner.getByRole('heading', { name: 'Chỉnh sửa khuyến mãi sản phẩm' }).waitFor();
      check((await owner.getByLabel('Tên chương trình').inputValue()) === productPromo.name, 'Tên trong form sửa không đúng');
      check((await owner.getByLabel('Bắt đầu', { exact: true }).inputValue()) === productPromo.start, 'Thời gian bắt đầu không đúng');
      check((await owner.getByLabel('Kết thúc', { exact: true }).inputValue()) === productPromo.end, 'Thời gian kết thúc không đúng');
      check((await owner.getByLabel('Giảm bao nhiêu phần trăm').inputValue()) === '10', 'Mức giảm không phải 10');
      await seeText(owner, 'Đã chọn 1 sản phẩm');
      // Bước 2
      const newName = `${productPromo.name} (sửa)`;
      await owner.getByLabel('Tên chương trình').fill(newName);
      created.add(newName);
      await submitTo(owner, 'Lưu thay đổi', /\/promotions\/\d+$/);
      await owner.getByRole('heading', { name: 'Chi tiết khuyến mãi sản phẩm' }).waitFor();
      await seeText(owner, newName);
      created.delete(productPromo.name);
      productPromo.name = newName;
    });

    await rec.tc('ST-PRM-07', async () => {
      check(await findByName(productPromo.name), 'Thiếu khuyến mãi của ST-PRM-04');
      const row = await openRow(owner, '/promotions', productPromo.name);
      // Bước 1
      await openMenu(owner, row);
      await owner.getByRole('menuitem', { name: 'Tắt khuyến mãi' }).click();
      const off = dialog(owner, 'Tắt khuyến mãi?');
      await off.waitFor();
      check((await off.innerText()).includes(`Bạn có chắc muốn tắt chương trình ${productPromo.name}?`), 'Câu xác nhận tắt không đúng');
      // Bước 2
      await off.getByRole('button', { name: 'Xác nhận' }).click();
      await off.waitFor({ state: 'hidden' });
      await row.filter({ hasText: 'Đang tắt' }).waitFor();
      // Bước 3
      await openMenu(owner, row);
      await owner.getByRole('menuitem', { name: 'Bật khuyến mãi' }).click();
      const on = dialog(owner, 'Bật khuyến mãi?');
      await on.waitFor();
      await on.getByRole('button', { name: 'Xác nhận' }).click();
      await on.waitFor({ state: 'hidden' });
      await row.filter({ hasText: 'Đang bật' }).waitFor();
    });

    await rec.tc('ST-PRM-08', async () => {
      check(await findByName(productPromo.name), 'Thiếu khuyến mãi của ST-PRM-04');
      const row = await openRow(owner, '/promotions', productPromo.name);
      // Bước 1
      await openMenu(owner, row);
      await owner.getByRole('menuitem', { name: 'Xóa' }).click();
      const del = dialog(owner, 'Xóa khuyến mãi?');
      await del.waitFor();
      check((await del.innerText()).includes(`Xóa vĩnh viễn chương trình ${productPromo.name}?`), 'Câu xác nhận xóa không đúng');
      // Bước 2
      await del.getByRole('button', { name: 'Xác nhận' }).click();
      await del.waitFor({ state: 'hidden' });
      await row.waitFor({ state: 'detached' });
      await seeText(owner, 'Không có chương trình khuyến mãi nào phù hợp.');
      check(!(await findByName(productPromo.name)), 'Khuyến mãi vẫn còn sau khi xóa');
      created.delete(productPromo.name);
    });

    await rec.tc('ST-PRM-09', async () => {
      // Bước 1
      await owner.goto(`${BASE}/order-discounts`);
      await settle(owner);
      await owner.getByRole('button', { name: 'Thêm mã giảm giá' }).click();
      await owner.waitForURL('**/order-discounts/add');
      await settle(owner);
      await owner.getByRole('heading', { name: 'Thêm mã giảm giá' }).waitFor();
      // Bước 2
      await fillGeneral(owner, voucher);
      await owner.getByRole('button', { name: 'Số tiền', exact: true }).click();
      await owner.getByLabel('Giảm bao nhiêu tiền').fill('10000');
      await owner.getByLabel('Cho đơn hàng từ').fill('5000');
      const submit = owner.getByRole('button', { name: /Tạo mã giảm giá$/ });
      await submit.click();
      await seeText(owner, 'Số tiền giảm phải nhỏ hơn giá trị đơn tối thiểu.');
      await seeText(owner, 'Vui lòng nhập giới hạn lượt dùng.');
      check(owner.url().endsWith('/order-discounts/add'), 'Đã rời trang thêm mã dù form lỗi');
      check(!(await findByName(voucher.name)), 'Đã tạo mã dù form lỗi');
      // Bước 3
      await owner.getByLabel('Cho đơn hàng từ').fill('2000000');
      await owner.getByLabel('Số lượt').fill('1');
      created.add(voucher.name);
      await submitTo(owner, 'Tạo mã giảm giá', (u) => u.pathname === '/order-discounts');
      const row = await openRow(owner, '/order-discounts', voucher.name);
      const text = await row.innerText();
      for (const t of ['10.000 đ', 'Đơn hàng online', 'Đơn từ 2.000.000 đ', '0/1 lượt', 'Sắp diễn ra', 'Đang bật'])
        check(text.includes(t), `Dòng mã thiếu "${t}": ${text}`);
    });

    await rec.tc('ST-PRM-10', async () => {
      check(await findByName(voucher.name), 'Thiếu mã của ST-PRM-09');
      await uiLogin(cust, ACCOUNTS.customerA);
      // Bước 1
      await cust.goto(`${BASE}/promotions`);
      await settle(cust);
      await seeText(cust, 'Kho voucher');
      for (const tab of ['Tất cả', 'Đang diễn ra', 'Sắp hết hạn', 'Sắp diễn ra'])
        await cust.getByRole('tab', { name: new RegExp(`^${tab}`) }).waitFor();
      // Bước 2, 3
      await cust.getByRole('tab', { name: /^Sắp diễn ra/ }).click();
      await cust.getByPlaceholder('Tìm theo tên ưu đãi...').fill('ST Voucher');
      const ticket = cust.locator('h3', { hasText: voucher.name }).locator('..');
      await ticket.waitFor();
      const text = (await ticket.innerText()).replace(/\s+/g, ' ');
      check(text.includes('Cho đơn từ 2.000.000 đ'), `Thẻ thiếu "Cho đơn từ 2.000.000 đ": ${text}`);
      check(text.includes(`Bắt đầu ${dmy(30)} 09:00`), `Thẻ thiếu "Bắt đầu ${dmy(30)} 09:00": ${text}`);
      // Bước 4: Owner xóa mã
      const row = await openRow(owner, '/order-discounts', voucher.name);
      await openMenu(owner, row);
      await owner.getByRole('menuitem', { name: 'Xóa' }).click();
      const del = dialog(owner, 'Xóa khuyến mãi?');
      await del.getByRole('button', { name: 'Xác nhận' }).click();
      await row.waitFor({ state: 'detached' });
      check(await waitFor(async () => !(await findByName(voucher.name)), 10000, 500), 'Mã vẫn còn sau khi xóa');
      created.delete(voucher.name);
    });

    await rec.tc('ST-PRM-11', async () => {
      const name = `ST Voucher kết thúc sớm ${stamp}`;
      // Bước 1
      await owner.goto(`${BASE}/order-discounts`);
      await settle(owner);
      await owner.getByRole('button', { name: 'Thêm mã giảm giá' }).click();
      await owner.waitForURL('**/order-discounts/add');
      await settle(owner);
      await fillGeneral(owner, { name, start: at(0), end: at(1) });
      await owner.getByRole('button', { name: 'Số tiền', exact: true }).click();
      await owner.getByLabel('Giảm bao nhiêu tiền').fill('10000');
      await owner.getByLabel('Cho đơn hàng từ').fill('2000000');
      await owner.getByLabel('Số lượt').fill('1');
      created.add(name);
      await submitTo(owner, 'Tạo mã giảm giá', (u) => u.pathname === '/order-discounts');
      let row = await openRow(owner, '/order-discounts', name);
      let text = await row.innerText();
      for (const t of ['Đang diễn ra', 'Đang bật']) check(text.includes(t), `Mã mới thiếu "${t}": ${text}`);
      // Bước 2
      await row.getByRole('button', { name: 'Chỉnh sửa' }).click();
      await owner.waitForURL(/\/order-discounts\/\d+\/edit$/);
      await settle(owner);
      await seeText(owner, 'Mã giảm giá đang diễn ra nên chỉ được gia hạn thời gian kết thúc và điều chỉnh số lượt dùng.');
      check(await owner.getByLabel('Tên chương trình').isDisabled(), 'Ô tên không bị khóa');
      check(await owner.getByLabel('Bắt đầu', { exact: true }).isDisabled(), 'Ô bắt đầu không bị khóa');
      await fillGeneral(owner, { end: at(2) });
      await submitTo(owner, 'Lưu thay đổi', /\/order-discounts\/\d+$/);
      await owner.getByRole('heading', { name: 'Chi tiết mã giảm giá' }).waitFor();
      // Bước 3
      row = await openRow(owner, '/order-discounts', name);
      await openMenu(owner, row);
      await owner.getByRole('menuitem', { name: 'Tắt khuyến mãi' }).click();
      const notice = dialog(owner, 'Không thể thực hiện');
      await notice.waitFor();
      check(
        (await notice.innerText()).includes('Khuyến mãi đang diễn ra nên không thể tắt. Dùng "Kết thúc sớm" nếu cần dừng ngay.'),
        `Câu thông báo không đúng: ${await notice.innerText()}`
      );
      // Bước 4
      await notice.getByRole('button', { name: 'Đã hiểu' }).click();
      await notice.waitFor({ state: 'hidden' });
      await openMenu(owner, row);
      await owner.getByRole('menuitem', { name: 'Kết thúc sớm' }).click();
      const end = dialog(owner, 'Kết thúc sớm?');
      await end.waitFor();
      await end.getByRole('button', { name: 'Xác nhận' }).click();
      await end.waitFor({ state: 'hidden' });
      await row.filter({ hasText: 'Đã kết thúc' }).waitFor();
      await openMenu(owner, row);
      check(!(await owner.getByRole('menuitem', { name: 'Kết thúc sớm' }).count()), 'Menu vẫn còn "Kết thúc sớm"');
      check(!(await owner.getByRole('menuitem', { name: 'Xóa' }).count()), 'Menu vẫn còn "Xóa"');
      await owner.keyboard.press('Escape');
    });
  }

  await rec.tc('ST-PRM-12', async () => {
    // Bước 1
    await uiLogin(family, ACCOUNTS.family);
    await family.goto(`${BASE}/in-store-sales`);
    await settle(family);
    for (const t of ['Khuyến mãi sản phẩm', 'Mã giảm giá online'])
      check(!(await family.getByRole('link', { name: t }).count()) && !(await family.getByText(t, { exact: true }).count()), `Menu có "${t}"`);
    // Bước 2
    for (const path of ['/promotions/add', '/order-discounts']) {
      await family.goto(`${BASE}${path}`);
      await family.waitForURL((u) => u.pathname === '/in-store-sales', { timeout: 15000 });
    }
    // Bước 3: phiên chưa đăng nhập
    await guest.goto(`${BASE}/promotions`, { waitUntil: 'commit', timeout: 30000 });
    await guest.waitForURL((u) => u.pathname === '/login', { timeout: 15000, waitUntil: 'commit' });
  });
} finally {
  await cleanup().catch((e) => console.log(`Dọn dẹp lỗi: ${e.message}`));
  rec.save();
  await browser.close();
}
