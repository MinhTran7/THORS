// System test tab "Product Discount" của Report-5.3 (ST-PD-01..12): giao diện + backend + database thật.
// Chạy: ST_PROMO_CREATE_OK=1 node tests/run-st-product-discount.mjs
// Tạo 2 khuyến mãi "ST ..." (gửi thông báo cho mọi khách hàng) và 1 đơn bán tại quầy thật.
import { ACCOUNTS, BASE, check, recorder, seeText, settle, uiLogin } from './st-lib.mjs';
import { flat, launchLight, money, pathOf, pickProduct, snap, newPage } from './st-workflow-lib.mjs';
import { at, chooseMenu, cleanPromotions, confirm, dialog, dmy, fillGeneral, findPromotion, listPromotions, openAddForm, openRow, stamp, submitTo } from './st-promotion-lib.mjs';

if (process.env.ST_PROMO_CREATE_OK !== '1') throw new Error('Script tạo khuyến mãi và đơn thật: đặt ST_PROMO_CREATE_OK=1 để chạy.');

const rec = recorder('product-discount');
const browser = await launchLight();
const owner = rec.track(await newPage(browser));
const cust = rec.track(await newPage(browser));

const vnd = (v) => `${Number(v).toLocaleString('vi-VN')} ₫`; // tiền ở trang khách hàng
const running = { name: `ST Giảm giá ${stamp}`, start: at(0), end: at(1) };
const upcoming = { name: `ST Sắp giảm ${stamp}`, start: at(30, '09:00'), end: at(31, '21:00') };
const names = new Set([running.name, upcoming.name]);
let p;
let sale; // số tiền sau giảm của sản phẩm
let receipt; // hóa đơn của ST-PD-04

const rows = (text) => owner.locator('div:has(> .MuiCheckbox-root)').filter({ hasNotText: 'Chọn tất cả' }).filter({ hasText: text });
const openForm = () => openAddForm(owner, '/promotions', 'Thêm khuyến mãi sản phẩm');
async function tickProduct() {
  await owner.getByPlaceholder('Tìm sản phẩm...').fill(p.name);
  await rows(p.name).first().click();
  await seeText(owner, 'Đã chọn 1 sản phẩm');
}
const search = () => owner.getByPlaceholder('Tìm theo tên hoặc quét mã sản phẩm');
async function openProduct() {
  await cust.goto(`${BASE}/shop/products/${p.id}`);
  await cust.getByRole('button', { name: 'Mua ngay' }).waitFor();
  if (p.size) await cust.getByRole('button', { name: p.size, exact: true }).first().click();
  if (p.color) await cust.getByRole('radio', { name: p.color, exact: true }).click();
  await settle(cust);
}
const struck = (page, text) =>
  page.getByText(text, { exact: true }).evaluateAll((els) => els.some((e) => getComputedStyle(e).textDecorationLine.includes('line-through')));
const openDetail = async (name) => {
  await (await openRow(owner, '/promotions', name)).click();
  await owner.waitForURL(/\/promotions\/\d+$/);
  await owner.getByRole('heading', { name: 'Chi tiết khuyến mãi sản phẩm' }).waitFor();
};
const stat = async (label) => flat(owner.getByText(label, { exact: true }).locator('xpath=..'));

try {
  await uiLogin(owner, ACCOUNTS.owner);
  await uiLogin(cust, ACCOUNTS.customerA);
  p = await pickProduct(owner, 2);
  sale = p.price - Math.round(p.price * 0.1);
  console.log(`SP: ${p.name} · ${p.color} · ${p.size} · ${p.price} -> ${sale}`);

  await rec.tc('ST-PD-01', async () => {
    const before = (await listPromotions(owner)).length;
    await openForm();
    const save = owner.getByRole('button', { name: /Tạo khuyến mãi sản phẩm$/ });
    await save.click();
    for (const m of [
      'Vui lòng nhập tên chương trình.',
      'Vui lòng chọn thời gian bắt đầu.',
      'Vui lòng chọn thời gian kết thúc.',
      'Vui lòng nhập mức giảm.',
      'Vui lòng chọn ít nhất một sản phẩm.'
    ])
      await seeText(owner, m);
    await snap(owner, 'ST-PD-01');
    await owner.getByLabel('Giảm bao nhiêu phần trăm').fill('150');
    await fillGeneral(owner, { start: at(1, '10:00'), end: at(1, '09:00') });
    await save.click();
    await seeText(owner, 'Mức giảm theo phần trăm tối đa là 100%.');
    await seeText(owner, 'Thời gian kết thúc phải sau thời gian bắt đầu.');
    await snap(owner, 'ST-PD-01');
    await owner.getByRole('button', { name: 'Hủy', exact: true }).click();
    await owner.waitForURL((u) => u.pathname === '/promotions');
    check((await listPromotions(owner)).length === before, 'Số khuyến mãi đã thay đổi');
  });

  await rec.tc('ST-PD-02', async () => {
    await openForm();
    Object.assign(running, { start: at(0), end: at(1) });
    await fillGeneral(owner, running);
    await owner.getByRole('button', { name: '10%', exact: true }).click();
    await tickProduct();
    await snap(owner, 'ST-PD-02');
    await submitTo(owner, 'Tạo khuyến mãi sản phẩm', (u) => u.pathname === '/promotions');
    const text = await flat(await openRow(owner, '/promotions', running.name));
    for (const t of ['10%', 'Đang diễn ra', 'Đang bật']) check(text.includes(t), `Dòng thiếu "${t}": ${text}`);
  });

  await rec.tc('ST-PD-03', async () => {
    check(await findPromotion(owner, running.name), 'Thiếu khuyến mãi của ST-PD-02');
    await openProduct();
    await cust.getByText(vnd(sale), { exact: true }).first().waitFor();
    check(await struck(cust, vnd(p.price)), 'Giá gốc không bị gạch');
    await snap(cust, 'ST-PD-03');
    await cust.goto(`${BASE}/notifications`);
    await seeText(cust, 'Sản phẩm đang giảm giá');
    await seeText(cust, running.name);
  });

  await rec.tc('ST-PD-04', async () => {
    await owner.goto(`${BASE}/in-store-sales`);
    await search().waitFor();
    await settle(owner);
    await search().fill(p.code);
    await search().press('Enter');
    await owner.getByText(money(sale), { exact: true }).first().waitFor();
    check(await struck(owner, money(p.price)), 'Giá gốc không bị gạch');
    await snap(owner, 'ST-PD-04');
    await owner.getByRole('button', { name: /Hoàn tất thanh toán$/ }).click();
    const dlg = dialog(owner, 'HÓA ĐƠN BÁN HÀNG');
    await dlg.waitFor({ timeout: 30000 });
    const text = await flat(dlg);
    receipt = text.match(/Số hóa đơn (\S+)/)?.[1];
    check(receipt, 'Không đọc được số hóa đơn');
    check(text.includes(`TỔNG THANH TOÁN ${money(sale)}`), `Hóa đơn: ${text}`);
  });

  await rec.tc('ST-PD-05', async () => {
    const before = (await listPromotions(owner)).length;
    check(await findPromotion(owner, running.name), 'Thiếu khuyến mãi của ST-PD-02');
    await openForm();
    await fillGeneral(owner, { start: at(0), end: at(1) });
    await owner.getByPlaceholder('Tìm sản phẩm...').fill(p.name);
    const row = rows(running.name).first();
    await row.waitFor();
    const text = await flat(row);
    check(text.includes(`Đang thuộc KM “${running.name}” (`), `Dòng sản phẩm: ${text}`);
    check(await row.locator('.MuiCheckbox-root.Mui-disabled').count(), 'Ô chọn không bị khóa');
    await row.click({ force: true });
    await seeText(owner, 'Đã chọn 0 sản phẩm');
    await row.scrollIntoViewIfNeeded();
    await snap(owner, 'ST-PD-05');
    await owner.getByRole('button', { name: 'Hủy', exact: true }).click();
    await owner.waitForURL((u) => u.pathname === '/promotions');
    check((await listPromotions(owner)).length === before, 'Đã tạo thêm khuyến mãi');
  });

  await rec.tc('ST-PD-06', async () => {
    await openForm();
    await fillGeneral(owner, upcoming);
    await owner.getByRole('button', { name: '10%', exact: true }).click();
    await tickProduct();
    await submitTo(owner, 'Tạo khuyến mãi sản phẩm', (u) => u.pathname === '/promotions');
    const row = await openRow(owner, '/promotions', upcoming.name);
    check((await flat(row)).includes('Sắp diễn ra'), `Dòng: ${await flat(row)}`);
    await snap(owner, 'ST-PD-06');
    await row.getByRole('button', { name: 'Chỉnh sửa' }).click();
    await owner.waitForURL(/\/promotions\/\d+\/edit$/);
    await settle(owner);
    const renamed = `${upcoming.name} (sửa)`;
    names.add(renamed);
    await fillGeneral(owner, { name: renamed });
    await owner.getByLabel('Giảm bao nhiêu phần trăm').fill('20');
    await submitTo(owner, 'Lưu thay đổi', /\/promotions\/\d+$/);
    upcoming.name = renamed;
    await seeText(owner, renamed, { exact: true });
    await seeText(owner, '20%', { exact: true });
  });

  await rec.tc('ST-PD-07', async () => {
    const row = await openRow(owner, '/promotions', upcoming.name);
    await chooseMenu(owner, row, 'Tắt khuyến mãi');
    await confirm(owner, 'Tắt khuyến mãi?');
    await row.filter({ hasText: 'Đang tắt' }).waitFor();
    await snap(owner, 'ST-PD-07');
    await chooseMenu(owner, row, 'Bật khuyến mãi');
    await confirm(owner, 'Bật khuyến mãi?');
    await row.filter({ hasText: 'Đang bật' }).waitFor();
  });

  await rec.tc('ST-PD-08', async () => {
    const row = await openRow(owner, '/promotions', upcoming.name);
    await chooseMenu(owner, row, 'Xóa');
    check((await flat(dialog(owner, 'Xóa khuyến mãi?'))).includes(`Xóa vĩnh viễn chương trình ${upcoming.name}?`), 'Câu hỏi xác nhận xóa không đúng');
    await snap(owner, 'ST-PD-08');
    await confirm(owner, 'Xóa khuyến mãi?');
    await row.waitFor({ state: 'detached' });
    await seeText(owner, 'Không có chương trình khuyến mãi nào phù hợp.');
    check(!(await findPromotion(owner, upcoming.name)), 'Khuyến mãi vẫn còn');
  });

  await rec.tc('ST-PD-09', async () => {
    let row = await openRow(owner, '/promotions', running.name);
    await row.getByRole('button', { name: 'Chỉnh sửa' }).click();
    await owner.waitForURL(/\/promotions\/\d+\/edit$/);
    await seeText(owner, 'Khuyến mãi sản phẩm đang diễn ra nên chỉ được gia hạn thời gian kết thúc.');
    for (const l of ['Tên chương trình', 'Bắt đầu', 'Giảm bao nhiêu phần trăm']) check(await owner.getByLabel(l).first().isDisabled(), `Ô "${l}" không bị khóa`);
    await snap(owner, 'ST-PD-09');
    const end = at(2);
    await fillGeneral(owner, { end });
    await submitTo(owner, 'Lưu thay đổi', /\/promotions\/\d+$/);
    await seeText(owner, dmy(end), { exact: true });
    await snap(owner, 'ST-PD-09');
    row = await openRow(owner, '/promotions', running.name);
    await chooseMenu(owner, row, 'Tắt khuyến mãi');
    await dialog(owner, 'Không thể thực hiện').getByText('Khuyến mãi đang diễn ra nên không thể tắt. Dùng "Kết thúc sớm" nếu cần dừng ngay.').waitFor();
  });

  await rec.tc('ST-PD-10', async () => {
    check(receipt, 'Thiếu đơn của ST-PD-04');
    await openDetail(running.name);
    const match = async () => {
      await seeText(owner, 'Số đơn đã áp dụng', { exact: true });
      for (const [l, v] of [
        ['Số đơn đã áp dụng', '1'],
        ['Số sản phẩm được giảm', '1'],
        ['Tổng tiền đã giảm', money(p.price - sale)],
        ['Doanh thu sau giảm', money(sale)]
      ])
        check((await stat(l)) === `${l} ${v}`, `${await stat(l)}, mong đợi ${v}`);
      await owner.getByText(receipt, { exact: true }).waitFor();
    };
    await match();
    await owner.getByRole('button', { name: 'Tại quầy', exact: true }).click();
    await settle(owner);
    await match();
    await snap(owner, 'ST-PD-10');
    await owner.getByRole('button', { name: 'Online', exact: true }).click();
    await seeText(owner, 'Chưa có đơn hàng nào được áp dụng khuyến mãi này.');
  });

  await rec.tc('ST-PD-11', async () => {
    check(receipt, 'Thiếu đơn của ST-PD-04');
    await openDetail(running.name);
    await owner.getByRole('button', { name: /Kết thúc sớm$/ }).click();
    await confirm(owner, 'Kết thúc sớm?');
    await seeText(owner, 'Đã kết thúc', { exact: true });
    await snap(owner, 'ST-PD-11');
    await openProduct();
    await cust.getByText(vnd(p.price), { exact: true }).first().waitFor();
    check(!(await struck(cust, vnd(p.price))), 'Giá gốc vẫn bị gạch');
    await owner.goto(`${BASE}/in-store-sales/history`);
    await owner.getByPlaceholder('Tìm theo mã hóa đơn...').fill(receipt);
    await owner.getByRole('link', { name: `Xem chi tiết hóa đơn ${receipt}` }).click();
    await seeText(owner, 'Tổng kết hóa đơn');
    check((await flat(owner.locator('body'))).includes(`Tổng thanh toán ${money(sale)}`), 'Hóa đơn không giữ giá đã giảm');
  });

  await rec.tc('ST-PD-12', async () => {
    const family = await newPage(browser);
    try {
      await uiLogin(family, ACCOUNTS.family);
      check(!(await family.getByText('Khuyến mãi sản phẩm', { exact: true }).count()), 'Menu có "Khuyến mãi sản phẩm"');
      await family.goto(`${BASE}/promotions/add`, { waitUntil: 'commit' });
      await family.waitForURL((u) => u.pathname === '/in-store-sales', { waitUntil: 'commit' });
    } finally {
      await family.context().close();
    }
    const guest = await newPage(browser);
    try {
      await guest.goto(`${BASE}/promotions`, { waitUntil: 'commit' });
      await guest.waitForURL((u) => u.pathname === '/login', { waitUntil: 'commit' });
      await guest.getByLabel('Email').waitFor();
      check(pathOf(guest) === '/login', pathOf(guest));
    } finally {
      await guest.context().close();
    }
  });
} finally {
  await cleanPromotions(owner, names).catch((e) => console.log(`DỌN DẸP LỖI: ${e.message}`));
  rec.save();
  await browser.close();
}
