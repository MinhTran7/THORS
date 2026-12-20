// System test tab "Online Voucher" của Report-5.3 (ST-OV-01..12): giao diện + backend + database thật.
// Chạy: ST_PROMO_CREATE_OK=1 node tests/run-st-online-voucher.mjs
// Tạo 2 mã "ST ..." (gửi thông báo cho mọi khách hàng) và 1 đơn COD thật; cuối cùng khách tự hủy đơn để trả hàng.
import { ACCOUNTS, BASE, api, check, recorder, seeText, settle, uiLogin } from './st-lib.mjs';
import { buyNow, flat, launchLight, money, pickProduct, snap, newPage } from './st-workflow-lib.mjs';
import { at, chooseMenu, cleanPromotions, confirm, dmy, fillGeneral, findPromotion, listPromotions, openAddForm, openRow, stamp, submitTo } from './st-promotion-lib.mjs';

if (process.env.ST_PROMO_CREATE_OK !== '1') throw new Error('Script tạo mã giảm giá và đơn thật: đặt ST_PROMO_CREATE_OK=1 để chạy.');

const rec = recorder('online-voucher');
const browser = await launchLight();
const owner = rec.track(await newPage(browser));
const custA = rec.track(await newPage(browser));
const custB = rec.track(await newPage(browser));

const vnd = (v) => `${Number(v).toLocaleString('vi-VN')} ₫`; // tiền ở trang khách hàng
const running = { name: `ST Voucher ${stamp}`, start: at(0), end: at(1) };
const upcoming = { name: `ST Voucher sau ${stamp}`, start: at(30, '09:00'), end: at(31, '21:00') };
const names = new Set([running.name, upcoming.name]);
let p;
let min;
let order; // { id, number, total } của ST-OV-06

const openForm = () => openAddForm(owner, '/order-discounts', 'Thêm mã giảm giá');
async function fillVoucher(v, minOrder, uses) {
  await fillGeneral(owner, v);
  await owner.getByRole('button', { name: 'Số tiền', exact: true }).click();
  await owner.getByLabel('Giảm bao nhiêu tiền').fill('10000');
  await owner.getByLabel('Cho đơn hàng từ').fill(String(minOrder));
  if (uses) await owner.getByLabel('Số lượt').fill(String(uses));
}
async function wallet(page, tab, name) {
  await page.goto(`${BASE}/promotions`);
  await page.getByPlaceholder('Tìm theo tên ưu đãi...').waitFor();
  if (tab) await page.getByRole('tab', { name: new RegExp(`^${tab}`) }).click();
  await page.getByPlaceholder('Tìm theo tên ưu đãi...').fill(name);
  await settle(page);
  return page.locator('h3').filter({ hasText: new RegExp(`^${name}$`) }).locator('..');
}
const summary = (page) => page.getByText('Tóm tắt đơn hàng', { exact: true }).locator('xpath=..');
/** Mở popup chọn mã, chờ tải xong danh sách, trả về { dlg, card } */
async function vouchers(page, name) {
  const loaded = page.waitForResponse((r) => /\/promotions$/.test(new URL(r.url()).pathname) && r.request().method() === 'GET');
  await page.getByRole('button', { name: /Chọn mã|Đổi mã khác/ }).click();
  await loaded;
  const dlg = page.getByRole('dialog').filter({ hasText: 'Chọn mã giảm giá' });
  await dlg.waitFor();
  await settle(page, 400);
  return { dlg, card: dlg.locator('.MuiCard-root').filter({ has: page.getByText(name, { exact: true }) }) };
}
async function choose(page, name) {
  const { dlg, card } = await vouchers(page, name);
  await card.click();
  await dlg.waitFor({ state: 'hidden' });
  await summary(page).getByText('Giảm giá voucher').waitFor();
}
const placeButton = (page) => page.locator('button:not([disabled])').filter({ hasText: /^Đặt hàng$/ });
const stat = async (label) => flat(owner.getByText(label, { exact: true }).locator('xpath=..'));
const openDetail = async () => {
  await (await openRow(owner, '/order-discounts', running.name)).click();
  await owner.waitForURL(/\/order-discounts\/\d+$/);
  await owner.getByRole('heading', { name: 'Chi tiết mã giảm giá' }).waitFor();
  await seeText(owner, 'Số đơn đã dùng', { exact: true });
};

try {
  await uiLogin(owner, ACCOUNTS.owner);
  await uiLogin(custA, ACCOUNTS.customerA);
  await uiLogin(custB, ACCOUNTS.customerB);
  for (const [who, page] of [['A', custA], ['B', custB]]) {
    const list = (await api(page, 'GET', '/customer/addresses')).data;
    console.log(`Customer ${who}: ${(Array.isArray(list) ? list : (list?.data ?? [])).length} địa chỉ`);
  }
  p = await pickProduct(owner, 4);
  min = p.price * 2;
  console.log(`SP: ${p.name} · ${p.color} · ${p.size} · ${p.price}; đơn tối thiểu ${min}`);

  await rec.tc('ST-OV-01', async () => {
    const before = (await listPromotions(owner)).length;
    await openForm();
    await fillVoucher(running, 5000);
    await owner.getByRole('button', { name: /Tạo mã giảm giá$/ }).click();
    await seeText(owner, 'Số tiền giảm phải nhỏ hơn giá trị đơn tối thiểu.');
    await seeText(owner, 'Vui lòng nhập giới hạn lượt dùng.');
    await snap(owner, 'ST-OV-01');
    await owner.getByRole('button', { name: 'Hủy', exact: true }).click();
    await owner.waitForURL((u) => u.pathname === '/order-discounts');
    check((await listPromotions(owner)).length === before, 'Số mã đã thay đổi');
  });

  await rec.tc('ST-OV-02', async () => {
    await openForm();
    Object.assign(running, { start: at(0), end: at(1) });
    await fillVoucher(running, min, 1);
    await snap(owner, 'ST-OV-02');
    await submitTo(owner, 'Tạo mã giảm giá', (u) => u.pathname === '/order-discounts');
    const text = await flat(await openRow(owner, '/order-discounts', running.name));
    for (const t of ['10.000 đ', `Đơn từ ${money(min)}`, '0/1 lượt', 'Đang diễn ra', 'Đang bật']) check(text.includes(t), `Dòng thiếu "${t}": ${text}`);
  });

  await rec.tc('ST-OV-03', async () => {
    check(await findPromotion(owner, running.name), 'Thiếu mã của ST-OV-02');
    await custA.goto(`${BASE}/notifications`);
    await seeText(custA, 'Mã giảm giá mới');
    await seeText(custA, running.name);
    await snap(custA, 'ST-OV-03');
    const ticket = await wallet(custA, 'Đang diễn ra', running.name);
    await ticket.waitFor();
    check((await flat(ticket)).includes(`Cho đơn từ ${money(min)}`), await flat(ticket));
    check((await flat(ticket.locator('xpath=..'))).includes('10K'), 'Thẻ không hiện 10K');
    await snap(custA, 'ST-OV-03');
    await ticket.getByRole('button', { name: 'Điều kiện' }).click();
    const text = await flat(custA.getByRole('dialog').filter({ hasText: 'Đơn tối thiểu' }));
    for (const t of [`Đơn tối thiểu ${money(min)}`, `Bắt đầu ${dmy(running.start)}`, `Kết thúc ${dmy(running.end)}`, 'Lượt còn lại 1'])
      check(text.includes(t), `Điều kiện thiếu "${t}": ${text}`);
  });

  await rec.tc('ST-OV-04', async () => {
    await openForm();
    await fillVoucher(upcoming, min, 1);
    await submitTo(owner, 'Tạo mã giảm giá', (u) => u.pathname === '/order-discounts');
    const ticket = await wallet(custA, 'Sắp diễn ra', upcoming.name);
    await ticket.waitFor();
    check((await flat(ticket)).includes(`Bắt đầu ${dmy(upcoming.start)} 09:00`), await flat(ticket));
    await snap(custA, 'ST-OV-04');
    await buyNow(custA, p, 2);
    const { dlg, card } = await vouchers(custA, upcoming.name);
    await card.getByText('Chưa đến thời gian áp dụng').waitFor();
    await card.click();
    await settle(custA, 400);
    check(await dlg.isVisible(), 'Chọn được mã chưa đến thời gian');
    check(!(await custA.getByText('Giảm giá voucher', { exact: true }).count()), 'Đơn đã được giảm');
    await card.scrollIntoViewIfNeeded();
  });

  await rec.tc('ST-OV-05', async () => {
    await buyNow(custA, p, 1);
    const { dlg, card } = await vouchers(custA, running.name);
    await card.click();
    await settle(custA, 400);
    check(await dlg.isVisible(), 'Chọn được mã khi đơn chưa đủ');
    check(Number(await card.evaluate((e) => getComputedStyle(e).opacity)) < 1, 'Mã không bị mờ');
    check(!(await custA.getByText('Giảm giá voucher', { exact: true }).count()), 'Đơn đã được giảm');
    await card.scrollIntoViewIfNeeded();
  });

  await rec.tc('ST-OV-06', async () => {
    await buyNow(custA, p, 2);
    await choose(custA, running.name);
    await placeButton(custA).waitFor({ timeout: 30000 });
    const text = await flat(summary(custA));
    check(text.includes(`Tạm tính ${vnd(min)}`) && text.includes(`Giảm giá voucher -${vnd(10000)}`), text);
    const fee = /Phí vận chuyển Miễn phí/.test(text) ? 0 : Number(text.match(/Phí vận chuyển ([\d.]+)/)[1].replace(/\./g, ''));
    const total = min - 10000 + fee;
    check(text.includes(`Tổng thanh toán ${vnd(total)}`), `Tổng không đúng (${vnd(total)}): ${text}`);
    await summary(custA).scrollIntoViewIfNeeded();
    await snap(custA, 'ST-OV-06');
    await custA.getByText('Thanh toán khi nhận hàng (COD)').click();
    const created = custA.waitForResponse((r) => /^\/api\/(checkout|orders)$/.test(new URL(r.url()).pathname) && r.request().method() === 'POST', { timeout: 30000 });
    await placeButton(custA).click();
    const data = await (await created).json();
    check(data.id, `Đặt hàng lỗi: ${JSON.stringify(data)}`);
    order = { id: data.id, total };
    await custA.waitForURL((u) => u.pathname === '/order-success');
    await snap(custA, 'ST-OV-06');
    await custA.goto(`${BASE}/orders/${order.id}`);
    await seeText(custA, `Khuyến mãi · ${running.name}`);
    const detail = (await api(custA, 'GET', `/orders/${order.id}`)).data;
    order.number = detail.orderNumber;
    check(Number(detail.totalAmount) === total, `Tổng đơn ${detail.totalAmount}, mong đợi ${total}`);
    check((await flat(custA.locator('body'))).includes(total.toLocaleString('vi-VN')), 'Trang đơn hàng không hiện đúng tổng tiền');
  });

  await rec.tc('ST-OV-07', async () => {
    check(order, 'Thiếu đơn của ST-OV-06');
    const ticket = await wallet(custB, null, running.name);
    await seeText(custB, 'Không tìm thấy ưu đãi nào');
    check(!(await ticket.count()), 'Mã vẫn còn trong kho');
    await snap(custB, 'ST-OV-07');
    await buyNow(custB, p, 2);
    const { card } = await vouchers(custB, running.name);
    check(!(await card.count()), 'Mã vẫn còn trong danh sách chọn');
  });

  await rec.tc('ST-OV-08', async () => {
    check(order, 'Thiếu đơn của ST-OV-06');
    await openDetail();
    for (const [l, v] of [['Số đơn đã dùng', '1'], ['Tổng tiền đã giảm', '10.000 đ'], ['Lượt còn lại', '0']])
      check((await stat(l)) === `${l} ${v}`, `${await stat(l)}, mong đợi ${v}`);
    await owner.getByText(order.number, { exact: true }).waitFor();
  });

  await rec.tc('ST-OV-09', async () => {
    check(order, 'Thiếu đơn của ST-OV-06');
    const row = await openRow(owner, '/order-discounts', running.name);
    await row.getByRole('button', { name: 'Chỉnh sửa' }).click();
    await owner.waitForURL(/\/order-discounts\/\d+\/edit$/);
    await seeText(owner, 'Mã giảm giá đang diễn ra nên chỉ được gia hạn thời gian kết thúc và điều chỉnh số lượt dùng.');
    for (const l of ['Tên chương trình', 'Giảm bao nhiêu tiền']) check(await owner.getByLabel(l).isDisabled(), `Ô "${l}" không bị khóa`);
    await snap(owner, 'ST-OV-09');
    const end = at(2);
    await fillGeneral(owner, { end });
    await owner.getByLabel('Số lượt').fill('2');
    await submitTo(owner, 'Lưu thay đổi', /\/order-discounts\/\d+$/);
    await seeText(owner, '1/2 lượt', { exact: true });
    await seeText(owner, dmy(end), { exact: true });
    await (await wallet(custB, null, running.name)).waitFor();
  });

  await rec.tc('ST-OV-10', async () => {
    const orders = async () => {
      const res = await api(custB, 'GET', '/orders?page=0&size=1');
      check(res.status === 200, `Không lấy được đơn của Customer B: ${res.status}`);
      return JSON.stringify(res.data);
    };
    const before = await orders();
    await buyNow(custB, p, 2);
    await choose(custB, running.name);
    await placeButton(custB).waitFor({ timeout: 30000 });
    await snap(custB, 'ST-OV-10');
    await openDetail();
    await owner.getByRole('button', { name: /Kết thúc sớm$/ }).click();
    await confirm(owner, 'Kết thúc sớm?');
    await seeText(owner, 'Đã kết thúc', { exact: true });
    await placeButton(custB).click();
    await seeText(custB, `Mã "${running.name}" đã hết lượt hoặc không còn khả dụng. Vui lòng chọn mã khác.`);
    await custB.getByText('Giảm giá voucher', { exact: true }).waitFor({ state: 'detached' });
    check(new URL(custB.url()).pathname === '/checkout', 'Đã rời trang đặt hàng');
    check((await orders()) === before, 'Đã có đơn mới được tạo');
    await custB.getByRole('alert').filter({ hasText: running.name }).scrollIntoViewIfNeeded();
  });

  await rec.tc('ST-OV-11', async () => {
    const row = await openRow(owner, '/order-discounts', upcoming.name);
    await chooseMenu(owner, row, 'Xóa');
    await confirm(owner, 'Xóa khuyến mãi?');
    await row.waitFor({ state: 'detached' });
    check(!(await findPromotion(owner, upcoming.name)), 'Mã vẫn còn');
    await wallet(custA, null, upcoming.name);
    await seeText(custA, 'Không tìm thấy ưu đãi nào');
  });

  await rec.tc('ST-OV-12', async () => {
    for (const [acc, path, home] of [
      [ACCOUNTS.family, '/order-discounts', '/in-store-sales'],
      [ACCOUNTS.customerA, '/order-discounts/add', '/']
    ]) {
      const page = await newPage(browser);
      try {
        await uiLogin(page, acc);
        await page.goto(`${BASE}${path}`, { waitUntil: 'commit' });
        await page.waitForURL((u) => u.pathname === home, { waitUntil: 'commit' });
      } finally {
        await page.context().close();
      }
    }
  });
} finally {
  if (order) {
    const reason = encodeURIComponent('ST: dọn dữ liệu test');
    const res = await api(custA, 'POST', `/orders/${order.id}/status?status=CANCELLED&reason=${reason}`).catch((e) => ({ status: e.message }));
    console.log(`Dọn dẹp: hủy đơn ${order.number ?? order.id} -> ${res.status}`);
  }
  await cleanPromotions(owner, names).catch((e) => console.log(`DỌN DẸP LỖI: ${e.message}`));
  rec.save();
  await browser.close();
}
