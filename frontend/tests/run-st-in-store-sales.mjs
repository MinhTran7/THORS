// System test tab "In-Store Sales new" của Report-5.3 (ST-POS-01..23, theo SRS "Create In-Store Sales Invoice"): giao diện + backend + database thật.
// Chạy: ST_SALES_COMPLETE_OK=1 ST_EVIDENCE_DIR=pos-r1 node tests/run-st-in-store-sales.mjs   (khoảng 30 phút vì chờ giữ hàng 20 phút thật)
// Tạo đơn bán thật (trừ tồn kho, tính doanh thu, không hoàn tác được); ẩn rồi hiện lại 1 sản phẩm (ST-POS-03);
// tạo 1 khuyến mãi 20% rồi kết thúc sớm (ST-POS-09). ST-POS-13 (camera) làm tay nên ghi Pending.
// ST-POS-17..21 bắt đầu giữ hàng ngay từ đầu; các case ngắn chạy trong lúc chờ 15–25 phút.
import { ACCOUNTS, BASE, api, check, recorder, seeText, settle, sleep, uiLogin } from './st-lib.mjs';
import { flat, launchLight, money, pickProduct, snap, newPage } from './st-workflow-lib.mjs';
import { at, cleanPromotions, fillGeneral, findPromotion, openAddForm, stamp, submitTo } from './st-promotion-lib.mjs';

if (process.env.ST_SALES_COMPLETE_OK !== '1') throw new Error('Script tạo đơn bán thật: đặt ST_SALES_COMPLETE_OK=1 để chạy.');

const rec = recorder('in-store-sales');
const browser = await launchLight();
const owner = rec.track(await newPage(browser));
const family = rec.track(await newPage(browser));
const MIN = 60000;

const search = (page) => page.getByPlaceholder('Tìm theo tên hoặc quét mã sản phẩm');
const QTY = 'input[type="text"][inputmode="numeric"]:not([placeholder])';
const qty = (page) => page.locator(QTY);
const paid = (page) => page.getByText('Tiền khách trả', { exact: true }).locator('xpath=..').locator('input');
const row = async (page, label) => flat(page.getByText(label, { exact: true }).first().locator('xpath=ancestor::div[1]'));
const cancelButton = (page) => page.getByRole('button', { name: /Hủy hóa đơn$/ });
const payButton = (page) => page.getByRole('button', { name: /Hoàn tất thanh toán$/ });
const payCash = (page) => payButton(page).click();
const receiptOf = (page) => page.getByRole('dialog').filter({ hasText: 'HÓA ĐƠN BÁN HÀNG' });
const holdDialog = (page) => page.getByRole('dialog').filter({ hasText: 'sắp hết thời gian giữ hàng' });
const tab = (page, n) => page.locator('span', { hasText: new RegExp(`^Hóa đơn ${n}$`) });
const label = (p) => [p.name, p.color, p.size].filter(Boolean).join(' · ');
const promoName = `ST POS giá đổi ${stamp}`;

async function openPos(page) {
  await page.goto(`${BASE}/in-store-sales`);
  await search(page).waitFor();
  await settle(page);
}
/** Mở trang bán tại quầy với hóa đơn trống (case trước dừng giữa chừng thì dọn giỏ / mã QR còn lại). */
async function fresh(page) {
  await openPos(page);
  const qr = page.getByRole('dialog').filter({ hasText: 'Chuyển khoản' });
  if (await page.getByRole('button', { name: /Mở mã QR$/ }).count()) await page.getByRole('button', { name: /Mở mã QR$/ }).click();
  if (await qr.getByRole('button', { name: 'Hủy thanh toán chuyển khoản' }).count()) {
    await qr.getByRole('button', { name: 'Hủy thanh toán chuyển khoản' }).click();
    await page.getByText('Đã hủy thanh toán chuyển khoản.').first().waitFor({ timeout: 30000 });
  }
  if (await qty(page).count()) await clear(page);
}
async function scan(page, code) {
  await search(page).fill(code);
  await search(page).press('Enter');
}
const waitQty = (page, n) => page.waitForFunction(([sel, v]) => document.querySelector(sel)?.value === v, [QTY, String(n)]);
async function add(page, p) {
  await scan(page, p.code);
  await page.getByText(p.name).first().waitFor();
  await waitQty(page, 1);
}
async function setQty(page, n) {
  await qty(page).first().fill(String(n));
  await qty(page).first().press('Enter');
}
async function clear(page) {
  await cancelButton(page).click();
  await seeText(page, 'Đã hủy hóa đơn.');
  await seeText(page, 'Chưa có sản phẩm nào');
}
async function discount(page, type, value) {
  await page.getByRole('button', { name: 'edit' }).first().click();
  const dlg = page.getByRole('dialog').filter({ hasText: 'Áp dụng' });
  await dlg.getByRole('button', { name: type, exact: true }).click();
  await dlg.getByPlaceholder(type === '%' ? 'Nhập % giảm' : 'Nhập số tiền giảm').fill(String(value));
  await dlg.getByRole('button', { name: 'Áp dụng' }).click();
  return dlg;
}
/** Hóa đơn vừa thanh toán: trả về chữ trên hóa đơn và số hóa đơn. */
async function readReceipt(page) {
  await receiptOf(page).waitFor({ timeout: 30000 });
  const text = await flat(receiptOf(page));
  const number = text.match(/Số hóa đơn (\S+)/)?.[1];
  check(number, `Không đọc được số hóa đơn: ${text}`);
  return { text, number };
}
let sold = 0; // số đơn đã bán xong trong lượt chạy này
const newSale = async (page) => {
  sold++;
  await receiptOf(page).getByRole('button', { name: /Bán đơn mới$/ }).click();
  await receiptOf(page).waitFor({ state: 'hidden' });
};
const sales = async (q = '') => (await api(owner, 'GET', `/sales/in-store?q=${encodeURIComponent(q)}&page=0&size=8`)).data;
const inventory = async () => {
  const d = (await api(owner, 'GET', '/warehouse/inventory?all=true')).data;
  return d.items ?? d;
};
const stockOf = async (p) => Number((await inventory()).find((v) => Number(v.detail_id) === p.variantId).available_quantity);
const historyRow = (page, number) => page.getByRole('link', { name: `Xem chi tiết hóa đơn ${number}` });
async function openHistory(page, number) {
  await page.goto(`${BASE}/in-store-sales/history`);
  await page.getByPlaceholder('Tìm theo mã hóa đơn...').fill(number);
  await historyRow(page, number).waitFor();
}
async function openTransfer(page, total, retry = false) {
  await settle(page, 1500); // chờ lượt giữ hàng vừa gửi xong
  await page.getByRole('button', { name: /Chuyển khoản$/ }).click();
  const qr = page.getByRole('dialog').filter({ hasText: 'Hóa đơn 1 · Chuyển khoản' });
  const shown = await qr.getByText('Đang chờ khách chuyển khoản').waitFor({ timeout: 30000 }).then(() => true, () => false);
  if (!shown) {
    const alert = await page.locator('[role="alert"]').allInnerTexts().catch(() => []);
    console.log(`Mã QR không hiện sau 30 giây. Thông báo trên trang: ${JSON.stringify(alert)}`);
    check(retry, 'Mã QR không hiện sau 2 lần bấm Chuyển khoản');
    if (await qr.count()) await page.keyboard.press('Escape');
    return openTransfer(page, total, false);
  }
  await qr.getByRole('img', { name: 'Mã QR chuyển khoản' }).waitFor({ timeout: 30000 });
  await qr.getByText(money(total), { exact: true }).waitFor();
  return qr;
}
/** Hộp thông tin sản phẩm: số "Còn có thể bán". */
async function sellable(page) {
  const box = page.getByRole('dialog').filter({ hasText: 'Còn có thể bán' });
  await box.waitFor();
  await settle(page);
  const n = Number((await flat(box.getByText('Còn có thể bán', { exact: true }).locator('xpath=..'))).replace(/\D/g, ''));
  return { box, n };
}
async function logout(page) {
  await page.getByRole('button', { name: /Menu tài khoản|Tài khoản/ }).first().click();
  await page.getByRole('menuitem', { name: 'Đăng xuất' }).click();
  await page.waitForURL((u) => !u.pathname.startsWith('/in-store-sales'));
}
/** Trang Sản phẩm: mở menu "Tùy chọn khác" của sản phẩm p. */
async function productMenu(page, p) {
  await page.goto(`${BASE}/products?tab=ALL&q=${encodeURIComponent(p.name)}`);
  const r = page.getByRole('row', { name: `Xem chi tiết sản phẩm ${p.name}`, exact: true });
  await r.waitFor();
  await settle(page);
  return r;
}
async function setProductActive(page, p, active) {
  const r = await productMenu(page, p);
  await r.getByRole('button', { name: 'Tùy chọn khác' }).click();
  await page.getByRole('menuitem', { name: active ? 'Hiện lại sản phẩm' : 'Ẩn sản phẩm' }).click();
  const dlg = page.getByRole('dialog').filter({ hasText: active ? 'Kích hoạt sản phẩm' : 'Ẩn sản phẩm' });
  await dlg.getByRole('button', { name: active ? 'Kích hoạt' : 'Ẩn sản phẩm', exact: true }).click();
  await dlg.waitFor({ state: 'hidden', timeout: 30000 });
  await r.getByText(active ? 'Đang bán' : 'Đã ẩn', { exact: true }).waitFor();
}

// Các phiên giữ hàng dài: { page, p, at, error }
const hold = {};
async function startHold(id, p, prepare) {
  const h = (hold[id] = { p });
  try {
    h.page = rec.track(await newPage(browser));
    await uiLogin(h.page, ACCOUNTS.owner);
    await openPos(h.page);
    await add(h.page, p);
    await prepare?.(h);
    h.at ??= Date.now();
  } catch (e) {
    h.error = e;
  }
}
const ready = (id) => {
  if (hold[id].error) throw hold[id].error;
  return hold[id];
};
/** Chờ popup nhắc giữ hàng: không muộn hơn 16 phút kể từ lúc giữ. */
async function waitReminder(h) {
  await holdDialog(h.page).waitFor({ timeout: Math.max(1000, h.at + 16 * MIN - Date.now()) });
  h.remindedAfter ??= Date.now() - h.at;
}
async function holdAll(h, p) {
  await setQty(h.page, p.available);
  await waitQty(h.page, p.available);
  for (let i = 0; i < 20 && (await stockOf(p)) > 0; i++) await sleep(500);
  check((await stockOf(p)) === 0, `Chưa giữ hết ${label(p)}`);
}
/** Chờ tới khi hàng của phiên giữ được trả về (số còn bán được > 0), tối đa 22,5 phút từ lúc giữ. */
async function waitRelease(h, p) {
  while (Date.now() < h.at + 22.5 * MIN) {
    if ((await stockOf(p)) > 0) return Date.now() - h.at;
    await sleep(5000);
  }
  throw new Error(`Quá 22,5 phút ${label(p)} vẫn chưa được trả lại`);
}
/** Chờ sẵn câu báo hết hạn chuyển khoản (câu báo chỉ hiện vài giây) và chụp ngay khi hiện. */
function watchExpiry(h, id, minutes) {
  h.expired = h.page.getByText('Hóa đơn 1: hết thời gian chờ chuyển khoản nên đơn đã bị hủy.').first().waitFor({ timeout: minutes * MIN }).then(
    async () => {
      h.expiredAfter = Date.now() - h.at;
      await snap(h.page, id);
      return true;
    },
    () => false
  );
}

let first = null; // hóa đơn của ST-POS-04
let hidden = null; // sản phẩm đang bị ẩn bởi ST-POS-03 (để dọn dẹp)
try {
  await uiLogin(owner, ACCOUNTS.owner);
  await uiLogin(family, ACCOUNTS.family);
  const sp = await pickProduct(owner, 8);
  const prices = (await api(owner, 'GET', '/sales/in-store/prices')).data;
  const promos = (await api(owner, 'GET', '/promotions')).data;
  const busy = new Set((Array.isArray(promos) ? promos : promos.content ?? []).filter((p) => p.status === 'ACTIVE' && p.schedule !== 'ENDED').flatMap((p) => (p.productIds ?? []).map(Number)));
  // Mỗi case giữ hàng dùng một sản phẩm riêng, còn ít hàng, không có khuyến mãi đang chạy
  const pool = (await inventory())
    .filter((v) => v.status === 'ACTIVE' && v.product_status === 'ACTIVE' && Number(v.price) >= 100000 && Number(v.price) <= 1000000 && v.available_quantity >= 3 && v.available_quantity <= 12 && /^TH\d{6,}$/.test(v.barcode || ''))
    .filter((v) => Number(v.product_id) !== sp.id && !busy.has(Number(v.product_id)))
    .filter((v, i, all) => all.findIndex((x) => x.product_id === v.product_id) === i)
    .map((v) => ({ id: Number(v.product_id), variantId: Number(v.detail_id), name: v.product_name, color: v.color, size: v.size, code: v.barcode, price: Number(prices[v.detail_id]?.price ?? v.price), available: Number(v.available_quantity) }))
    // tên không trùng tên sản phẩm khác (để tìm trên trang Sản phẩm)
    .filter((p, i, all) => all.findIndex((x) => x.name === p.name) === i);
  check(pool.length >= 8, `Chỉ có ${pool.length} sản phẩm phù hợp, cần 8`);
  const [p3, p9, p16, p17, p18, p19, p20, p21] = pool;
  console.log(`SP bán: ${label(sp)} (${sp.available}).`);
  for (const [k, p] of Object.entries({ p3, p9, p16, p17, p18, p19, p20, p21 })) console.log(`  ${k}: ${label(p)} (${p.available}) ${money(p.price)}`);

  const before21 = (await sales()).total;
  await startHold('17', p17);
  await startHold('18', p18, (h) => holdAll(h, p18));
  await startHold('19', p19, (h) => holdAll(h, p19));
  await startHold('20', p20, async (h) => {
    await openTransfer(h.page, p20.price, true);
    h.at = Date.now();
    watchExpiry(h, 'ST-POS-20', 27);
  });
  await startHold('21', p21, async (h) => {
    await setQty(h.page, 2);
    await waitQty(h.page, 2);
    await openTransfer(h.page, p21.price * 2, true);
    h.at = Date.now();
    watchExpiry(h, 'ST-POS-21', 23);
  });
  // Bấm "Tiếp tục giữ" của ST-POS-17 và ST-POS-20 chạy nền ngay khi popup hiện (không chờ các case ngắn xong)
  const bg = (fn) => fn().then(() => null, (e) => e);
  const keep17 = bg(async () => {
    const h = ready('17');
    await waitReminder(h);
    await snap(h.page, 'ST-POS-17');
    await holdDialog(h.page).getByRole('button', { name: 'Tiếp tục giữ' }).click();
    await seeText(h.page, 'Hóa đơn 1: đã gia hạn giữ hàng.');
    await snap(h.page, 'ST-POS-17');
    await holdDialog(h.page).waitFor({ state: 'hidden' });
  });
  const keep20 = bg(async () => {
    const h = ready('20');
    await waitReminder(h);
    await snap(h.page, 'ST-POS-20');
    await holdDialog(h.page).getByRole('button', { name: 'Tiếp tục giữ' }).click();
    await holdDialog(h.page).waitFor({ state: 'hidden' });
    const qr = h.page.getByRole('dialog').filter({ hasText: 'Hóa đơn 1 · Chuyển khoản' });
    await qr.getByText('Đang chờ khách chuyển khoản').waitFor();
    await snap(h.page, 'ST-POS-20');
    h.keptAt = Date.now();
  });
  for (const [id, h] of Object.entries(hold)) console.log(`Giữ hàng ST-POS-${id}: ${h.error ? `LỖI ${h.error.message.split('\n')[0]}` : 'đã bắt đầu'}`);

  await rec.tc('ST-POS-01', async () => {
    await fresh(owner);
    await search(owner).fill(sp.name);
    await owner.getByText(sp.code, { exact: true }).first().click();
    await waitQty(owner, 1);
    check((await row(owner, 'Tổng tiền hàng')).includes(money(sp.price)), `Bước 1: ${await row(owner, 'Tổng tiền hàng')}`);
    await snap(owner, 'ST-POS-01');
    await scan(owner, sp.code);
    await waitQty(owner, 2);
    check((await qty(owner).count()) === 1, 'Thêm dòng mới thay vì tăng số lượng');
    check((await row(owner, 'Tổng tiền hàng')).includes(money(sp.price * 2)), `Bước 2: ${await row(owner, 'Tổng tiền hàng')}`);
    await scan(owner, 'TH999999');
    await seeText(owner, 'Không tìm thấy hàng có mã vạch TH999999.');
    check((await qty(owner).first().inputValue()) === '2', 'Hóa đơn bị thay đổi');
    await snap(owner, 'ST-POS-01');
    await search(owner).fill('');
    await clear(owner);
  });

  await rec.tc('ST-POS-02', async () => {
    await fresh(owner);
    await add(owner, sp);
    await setQty(owner, 999);
    await owner.getByText(/chỉ có \d+ sản phẩm có thể bán\.$/).first().waitFor();
    await waitQty(owner, 1);
    await snap(owner, 'ST-POS-02');
    await cancelButton(owner).click();
    await seeText(owner, 'Đã hủy hóa đơn.');
    await snap(owner, 'ST-POS-02');
    await seeText(owner, 'Chưa có sản phẩm nào');
  });

  await rec.tc('ST-POS-03', async () => {
    const before = (await sales()).total;
    await fresh(owner);
    await add(owner, p3);
    const admin = rec.track(await owner.context().newPage());
    try {
      await setProductActive(admin, p3, false);
      hidden = p3;
      await snap(admin, 'ST-POS-03');
      await owner.bringToFront();
      await payCash(owner);
      await seeText(owner, `${label(p3)} hiện không bán được, vui lòng xóa khỏi hóa đơn.`);
      await snap(owner, 'ST-POS-03');
      check(!(await receiptOf(owner).count()), 'Đã hiện hóa đơn');
      check((await flat(owner.locator('main').first())).includes(p3.name), 'Sản phẩm bị mất khỏi hóa đơn');
      check((await sales()).total === before, 'Danh sách hóa đơn đã thay đổi');
      await clear(owner);
      await setProductActive(admin, p3, true);
      hidden = null;
      await snap(admin, 'ST-POS-03');
    } finally {
      await admin.close();
    }
  });

  await rec.tc('ST-POS-04', async () => {
    const stock = await stockOf(sp);
    const due = sp.price - 10000;
    await fresh(owner);
    await add(owner, sp);
    const dlg = await discount(owner, 'VNĐ', 10000);
    await dlg.waitFor({ state: 'hidden' });
    check((await row(owner, 'Tổng phải trả')).includes(money(due)), `Tổng phải trả: ${await row(owner, 'Tổng phải trả')}`);
    await paid(owner).fill(String(due + 50000));
    check((await row(owner, 'Tiền trả lại khách')).includes('50.000 đ'), `Tiền trả lại: ${await row(owner, 'Tiền trả lại khách')}`);
    await snap(owner, 'ST-POS-04');
    await payCash(owner);
    const { text, number } = await readReceipt(owner);
    check(/^POS-\d{8}-\w{6}$/.test(number), `Số hóa đơn sai dạng: ${number}`);
    for (const t of ['Giảm giá thêm − 10.000 đ', `TỔNG THANH TOÁN ${money(due)}`, 'Phương thức Tiền mặt', 'Tiền trả lại 50.000 đ', 'Trạng thái Đã thanh toán']) check(text.includes(t), `Hóa đơn thiếu "${t}": ${text}`);
    await snap(owner, 'ST-POS-04');
    first = { number, due, seller: text.match(/Người bán (.+?) Khách hàng/)?.[1] };
    await newSale(owner);
    check((await stockOf(sp)) === stock - 1, `Tồn trước ${stock}, sau ${await stockOf(sp)}`);
    await openHistory(owner, number);
    check((await flat(historyRow(owner, number))).includes(money(due)), 'Tổng tiền trong danh sách không đúng');
  });

  await rec.tc('ST-POS-05', async () => {
    await fresh(owner);
    await add(owner, sp);
    const dlg = await discount(owner, 'VNĐ', sp.price + 1000);
    await seeText(owner, 'Giảm giá lớn hơn tổng tiền hàng, vui lòng sửa lại.');
    await snap(owner, 'ST-POS-05');
    await dlg.getByPlaceholder('Nhập số tiền giảm').fill(String(sp.price));
    await dlg.getByRole('button', { name: 'Áp dụng' }).click();
    await dlg.waitFor({ state: 'hidden' });
    check((await row(owner, 'Tổng phải trả')).includes('0 đ'), `Tổng phải trả: ${await row(owner, 'Tổng phải trả')}`);
    await snap(owner, 'ST-POS-05');
    await clear(owner);
  });

  await rec.tc('ST-POS-06', async () => {
    await fresh(family);
    await add(family, sp);
    const dlg = await discount(family, '%', 11);
    await dlg.getByText('Thành viên gia đình chỉ được giảm tối đa 10% tổng tiền hàng.').waitFor();
    await snap(family, 'ST-POS-06');
    await dlg.getByPlaceholder('Nhập % giảm').fill('10');
    await dlg.getByRole('button', { name: 'Áp dụng' }).click();
    await dlg.waitFor({ state: 'hidden' });
    await seeText(family, 'Giảm giá (10%)');
    const due = sp.price - Math.round(sp.price * 0.1);
    check((await row(family, 'Tổng phải trả')).includes(money(due)), `Tổng phải trả: ${await row(family, 'Tổng phải trả')}`);
    await payCash(family);
    const { text, number } = await readReceipt(family);
    check(text.includes(`TỔNG THANH TOÁN ${money(due)}`) && text.includes('Đã thanh toán'), `Hóa đơn: ${text}`);
    const seller = text.match(/Người bán (.+?) Khách hàng/)?.[1];
    check(seller && seller !== '—' && seller !== first?.seller, `Người bán trên hóa đơn: ${seller}`);
    check((await sales(number)).items[0]?.sellerName === seller, 'Người bán trong danh sách khác hóa đơn');
    await snap(family, 'ST-POS-06');
    await newSale(family);
  });

  await rec.tc('ST-POS-07', async () => {
    await fresh(owner);
    await payCash(owner);
    await seeText(owner, 'Vui lòng thêm sản phẩm vào hóa đơn.');
    await snap(owner, 'ST-POS-07');
    const before = (await sales()).total;
    await add(owner, sp);
    await paid(owner).fill(String(sp.price - 1000));
    await payCash(owner);
    await seeText(owner, 'Tiền khách trả chưa đủ.');
    await snap(owner, 'ST-POS-07');
    check(!(await receiptOf(owner).count()), 'Đã hiện hóa đơn');
    check((await sales()).total === before, 'Số hóa đơn đã thay đổi');
    await clear(owner);
  });

  await rec.tc('ST-POS-08', async () => {
    const stock = await stockOf(sp);
    await fresh(owner);
    await add(owner, sp);
    const dlg = await discount(owner, '%', 100);
    await dlg.waitFor({ state: 'hidden' });
    check((await row(owner, 'Tổng phải trả')).includes('0 đ'), `Tổng phải trả: ${await row(owner, 'Tổng phải trả')}`);
    await owner.getByRole('button', { name: /Chuyển khoản$/ }).click();
    await seeText(owner, 'Hóa đơn 0 đ chỉ thanh toán được bằng tiền mặt.');
    await snap(owner, 'ST-POS-08');
    check(!(await owner.getByRole('img', { name: 'Mã QR chuyển khoản' }).count()), 'Vẫn hiện mã QR');
    await payCash(owner);
    const { text, number } = await readReceipt(owner);
    for (const t of ['TỔNG THANH TOÁN 0 đ', 'Phương thức Tiền mặt', 'Trạng thái Đã thanh toán']) check(text.includes(t), `Hóa đơn thiếu "${t}": ${text}`);
    await snap(owner, 'ST-POS-08');
    await newSale(owner);
    check((await stockOf(sp)) === stock - 1, `Tồn trước ${stock}, sau ${await stockOf(sp)}`);
    await openHistory(owner, number);
    check((await flat(historyRow(owner, number))).includes('0 đ'), 'Tổng tiền trong danh sách không phải 0 đ');
  });

  await rec.tc('ST-POS-09', async () => {
    await fresh(owner);
    await add(owner, p9);
    check((await row(owner, 'Tổng tiền hàng')).includes(money(p9.price)), `Giá ban đầu: ${await row(owner, 'Tổng tiền hàng')}`);
    const admin = rec.track(await owner.context().newPage());
    try {
      await openAddForm(admin, '/promotions', 'Thêm khuyến mãi sản phẩm');
      await fillGeneral(admin, { name: promoName, start: at(0), end: at(1) });
      await admin.getByLabel('Giảm bao nhiêu phần trăm').fill('20');
      await admin.getByPlaceholder('Tìm sản phẩm...').fill(p9.name);
      await admin.locator('div:has(> .MuiCheckbox-root)').filter({ hasNotText: 'Chọn tất cả' }).filter({ hasText: p9.name }).first().click();
      await seeText(admin, 'Đã chọn 1 sản phẩm');
      await submitTo(admin, 'Tạo khuyến mãi sản phẩm', (u) => u.pathname === '/promotions');
      await snap(admin, 'ST-POS-09');
    } finally {
      await admin.close();
    }
    let sale = 0;
    for (let i = 0; i < 30 && !(sale && sale < p9.price); i++) {
      sale = Number((await api(owner, 'GET', '/sales/in-store/prices')).data[p9.variantId]?.price ?? 0);
      if (!(sale && sale < p9.price)) await sleep(2000);
    }
    check(sale && sale < p9.price, `Khuyến mãi chưa áp dụng, giá ${sale}`);
    check(Math.abs(sale - p9.price * 0.8) <= 1000, `Giá khuyến mãi ${sale} không phải 80% của ${p9.price}`);
    await owner.bringToFront();
    await payCash(owner);
    await seeText(owner, 'Giá sản phẩm vừa thay đổi do khuyến mãi. Đã cập nhật lại giá, vui lòng kiểm tra và thanh toán lại.');
    check(!(await receiptOf(owner).count()), 'Đã hiện hóa đơn với giá cũ');
    await owner.waitForFunction((t) => document.body.innerText.includes(t), money(sale));
    await snap(owner, 'ST-POS-09');
    await payCash(owner);
    const { text } = await readReceipt(owner);
    check(text.includes(`TỔNG THANH TOÁN ${money(sale)}`) && text.includes('Đã thanh toán'), `Hóa đơn: ${text}`);
    await snap(owner, 'ST-POS-09');
    await newSale(owner);
    // Bước 5 (dọn dẹp): kết thúc sớm khuyến mãi
    await cleanPromotions(owner, new Set([promoName]));
    const pr = await findPromotion(owner, promoName);
    check(!pr || !pr.canEndEarly, `Khuyến mãi chưa kết thúc: ${JSON.stringify(pr)}`);
  });

  await rec.tc('ST-POS-10', async () => {
    await fresh(owner);
    const stock = await stockOf(sp);
    const before = (await sales()).total;
    await add(owner, sp);
    await payButton(owner).dblclick();
    const { text } = await readReceipt(owner);
    check(text.includes('Đã thanh toán'), `Hóa đơn: ${text}`);
    await sleep(3000);
    check((await receiptOf(owner).count()) === 1, 'Hiện nhiều hơn một hóa đơn');
    await snap(owner, 'ST-POS-10');
    await newSale(owner);
    check((await sales()).total === before + 1, `Danh sách tăng ${(await sales()).total - before} hóa đơn, mong đợi 1`);
    check((await stockOf(sp)) === stock - 1, `Tồn trước ${stock}, sau ${await stockOf(sp)}`);
  });

  await rec.tc('ST-POS-11', async () => {
    const pg = rec.track(await newPage(browser));
    try {
      await uiLogin(pg, ACCOUNTS.owner);
      await openPos(pg);
      await add(pg, sp);
      await pg.getByTitle('Mở thêm hóa đơn cho khách tiếp theo').click();
      await tab(pg, 2).waitFor();
      await seeText(pg, 'Chưa có sản phẩm nào');
      await add(pg, sp);
      await snap(pg, 'ST-POS-11');
      await payCash(pg);
      const { text } = await readReceipt(pg);
      check(text.includes(`TỔNG THANH TOÁN ${money(sp.price)}`), `Hóa đơn: ${text}`);
      await newSale(pg);
      await waitQty(pg, 1);
      check((await flat(pg.locator('main').first())).includes(sp.name), 'Hóa đơn 1 mất sản phẩm');
      for (let i = 0; i < 8 && (await pg.getByTitle('Đóng hóa đơn này').count()) < 8; i++) await pg.getByTitle('Mở thêm hóa đơn cho khách tiếp theo').click();
      await pg.getByTitle('Mở thêm hóa đơn cho khách tiếp theo').click();
      await seeText(pg, 'Chỉ mở được tối đa 8 hóa đơn cùng lúc. Vui lòng thanh toán hoặc đóng bớt hóa đơn.');
      check((await pg.getByTitle('Đóng hóa đơn này').count()) === 8, `Có ${await pg.getByTitle('Đóng hóa đơn này').count()} tab`);
      await snap(pg, 'ST-POS-11');
      await tab(pg, 1).dispatchEvent('click');
      await waitQty(pg, 1);
      await pg.getByRole('img', { name: sp.name }).first().click();
      const { box, n } = await sellable(pg);
      const apiBefore = await stockOf(sp);
      await snap(pg, 'ST-POS-11');
      await pg.keyboard.press('Escape');
      await box.waitFor({ state: 'hidden' });
      await tab(pg, 1).locator('xpath=..').getByTitle('Đóng hóa đơn này').dispatchEvent('click');
      await tab(pg, 1).waitFor({ state: 'hidden' });
      // Đóng tab thì trả hàng ở nền: chờ server trả xong rồi mới mở thông tin sản phẩm (popup tải số liệu một lần lúc mở)
      for (let i = 0; i < 30 && (await stockOf(sp)) < apiBefore + 1; i++) await sleep(500);
      // tìm theo mã vạch để mở đúng biến thể vừa bán (tìm theo tên sẽ ra mọi biến thể của sản phẩm)
      await search(pg).fill(sp.code);
      await pg.getByText(sp.code, { exact: true }).first().waitFor();
      await pg.getByTitle('Xem thông tin sản phẩm').first().click();
      await pg.getByRole('dialog').getByText(sp.code, { exact: true }).first().waitFor();
      const after = await sellable(pg);
      const apiAfter = await stockOf(sp);
      console.log(`ST-POS-11: Còn có thể bán (giao diện) ${n} -> ${after.n}; số còn bán được (API) ${apiBefore} -> ${apiAfter}`);
      check(after.n === n + 1, `Còn có thể bán trước ${n}, sau khi đóng tab ${after.n} (API ${apiBefore} -> ${apiAfter})`);
      await snap(pg, 'ST-POS-11');
    } finally {
      await pg.context().close();
    }
  });

  await rec.tc('ST-POS-12', async () => {
    const pg = rec.track(await newPage(browser));
    try {
      await uiLogin(pg, ACCOUNTS.owner);
      await openPos(pg);
      const free = await stockOf(sp);
      await add(pg, sp);
      // chờ server giữ hàng xong (giỏ chỉ được lưu sau khi giữ xong)
      for (let i = 0; i < 20 && (await stockOf(sp)) !== free - 1; i++) await sleep(500);
      await settle(pg, 1500);
      await snap(pg, 'ST-POS-12');
      await logout(pg);
      await uiLogin(pg, ACCOUNTS.family);
      await openPos(pg);
      await seeText(pg, 'Chưa có sản phẩm nào');
      check(!(await pg.getByText(sp.name).count()), 'Thành viên gia đình thấy hóa đơn của chủ cửa hàng');
      check((await pg.getByTitle('Đóng hóa đơn này').count()) <= 1, 'Thành viên gia đình thấy nhiều tab');
      await snap(pg, 'ST-POS-12');
      await logout(pg);
      await uiLogin(pg, ACCOUNTS.owner);
      await openPos(pg);
      await waitQty(pg, 1);
      check((await flat(pg.locator('main').first())).includes(sp.name), 'Hóa đơn của chủ cửa hàng bị mất');
      await snap(pg, 'ST-POS-12');
      await clear(pg);
    } finally {
      await pg.context().close();
    }
  });

  rec.skip('ST-POS-13', 'Pending', 'Quét bằng camera: làm tay (trình duyệt tự động không có camera)');

  await rec.tc('ST-POS-14', async () => {
    await fresh(owner);
    await add(owner, sp);
    const qr = await openTransfer(owner, sp.price);
    await snap(owner, 'ST-POS-14');
    await qr.getByTitle('Thu nhỏ').click();
    await qr.waitFor({ state: 'hidden' });
    await owner.getByText('Hóa đơn 1 · QR', { exact: true }).waitFor();
    check(!(await qty(owner).first().isEditable()), 'Vẫn sửa được số lượng khi chờ chuyển khoản');
    await snap(owner, 'ST-POS-14');
    await owner.getByRole('button', { name: /Mở mã QR$/ }).click();
    await qr.getByRole('button', { name: 'Giả lập thanh toán thành công' }).click();
    const { text, number } = await readReceipt(owner);
    check(text.includes('Phương thức Chuyển khoản') && text.includes('Đã thanh toán'), `Hóa đơn: ${text}`);
    await snap(owner, 'ST-POS-14');
    await newSale(owner);
    await openHistory(owner, number);
    check((await flat(historyRow(owner, number))).includes('Chuyển khoản'), 'Danh sách không ghi Chuyển khoản');
  });

  await rec.tc('ST-POS-15', async () => {
    await fresh(owner);
    const before = (await sales()).total;
    await add(owner, sp);
    const qr = await openTransfer(owner, sp.price);
    await qr.getByRole('button', { name: 'Hủy thanh toán chuyển khoản' }).click();
    await owner.getByText('Đã hủy thanh toán chuyển khoản.', { exact: true }).waitFor({ timeout: 30000 });
    await snap(owner, 'ST-POS-15');
    check((await qty(owner).first().inputValue()) === '1' && (await qty(owner).first().isEditable()), 'Sản phẩm không còn hoặc không sửa được');
    await payCash(owner);
    const { text } = await readReceipt(owner);
    check(text.includes('Phương thức Tiền mặt') && text.includes('Đã thanh toán'), `Hóa đơn: ${text}`);
    await snap(owner, 'ST-POS-15');
    await newSale(owner);
    check((await sales()).total === before + 1, 'Danh sách không tăng đúng 1 hóa đơn');
  });

  await rec.tc('ST-POS-16', async () => {
    await fresh(owner);
    await add(owner, p16);
    await setQty(owner, p16.available);
    await waitQty(owner, p16.available);
    for (let i = 0; i < 20 && (await stockOf(p16)) > 0; i++) await sleep(500);
    check((await stockOf(p16)) === 0, 'Chưa giữ hết hàng');
    await snap(owner, 'ST-POS-16');
    await fresh(family);
    await scan(family, p16.code);
    await seeText(family, `${label(p16)} chỉ có 0 sản phẩm có thể bán.`);
    await snap(family, 'ST-POS-16');
    check((await qty(family).count()) === 0, 'Sản phẩm vẫn được thêm');
    await clear(owner);
    await fresh(family); // bỏ số còn lại đã nhớ tạm
    await add(family, p16);
    await snap(family, 'ST-POS-16');
    await clear(family);
  });

  await rec.tc('ST-POS-22', async () => {
    check(first, 'Thiếu hóa đơn của ST-POS-04');
    await openHistory(owner, first.number);
    const rows = owner.getByRole('link', { name: /^Xem chi tiết hóa đơn / });
    await owner.waitForFunction(() => document.querySelectorAll('[aria-label^="Xem chi tiết hóa đơn "]').length === 1);
    await snap(owner, 'ST-POS-22');
    await owner.getByRole('combobox').nth(1).click();
    await owner.getByRole('option', { name: 'Chuyển khoản', exact: true }).click();
    await seeText(owner, 'Chưa có hóa đơn nào');
    await owner.getByRole('button', { name: 'Bỏ lọc' }).click();
    await owner.waitForFunction(() => document.querySelectorAll('[aria-label^="Xem chi tiết hóa đơn "]').length > 1);
    check((await rows.count()) > 1, 'Bỏ lọc không hiện lại danh sách');
    await openHistory(owner, first.number);
    await historyRow(owner, first.number).click();
    await owner.waitForURL(/\/in-store-sales\/history\/\d+$/);
    await seeText(owner, 'Tổng kết hóa đơn');
    const text = await flat(owner.locator('body'));
    for (const t of [first.number, first.seller, 'Tiền mặt', sp.name, 'Giảm giá thêm -10.000 đ', `Tổng thanh toán ${money(first.due)}`]) check(text.includes(t), `Chi tiết thiếu "${t}"`);
    await snap(owner, 'ST-POS-22');
    await owner.getByRole('button', { name: /In hóa đơn$/ }).first().click();
    const r = await readReceipt(owner);
    check(r.number === first.number && r.text.includes(`TỔNG THANH TOÁN ${money(first.due)}`), `Hóa đơn in lại: ${r.text}`);
  });

  await rec.tc('ST-POS-23', async () => {
    const c = await newPage(browser);
    try {
      await uiLogin(c, ACCOUNTS.customerA);
      for (const p of ['/in-store-sales', '/in-store-sales/history']) {
        await c.goto(`${BASE}${p}`, { waitUntil: 'commit' });
        await c.waitForURL((u) => u.pathname === '/', { waitUntil: 'commit' });
      }
      await settle(c);
      await snap(c, 'ST-POS-23');
    } finally {
      await c.context().close();
    }
    const g = await newPage(browser);
    try {
      await g.goto(`${BASE}/in-store-sales`, { waitUntil: 'commit' });
      await g.waitForURL((u) => u.pathname === '/login', { waitUntil: 'commit' });
      await g.getByLabel('Email').waitFor();
      await snap(g, 'ST-POS-23');
    } finally {
      await g.context().close();
    }
  });

  console.log('Các case ngắn đã xong, chờ hết hạn giữ hàng...');

  await rec.tc('ST-POS-17', async () => {
    const h = ready('17');
    const e = await keep17;
    if (e) throw e;
    check(h.remindedAfter > 14.5 * MIN, `Nhắc quá sớm: ${Math.round(h.remindedAfter / 1000)} giây`);
    check((await qty(h.page).first().inputValue()) === '1', 'Số lượng đã thay đổi');
    check((await stockOf(p17)) === p17.available - 1, 'Hàng không còn được giữ sau khi gia hạn');
  });

  await rec.tc('ST-POS-18', async () => {
    const h = ready('18');
    await waitReminder(h);
    await snap(h.page, 'ST-POS-18');
    const releasedAfter = await waitRelease(h, p18);
    check(releasedAfter > 19 * MIN, `Trả hàng quá sớm: ${Math.round(releasedAfter / 1000)} giây`);
    console.log(`ST-POS-18: hàng được trả sau ${(releasedAfter / MIN).toFixed(1)} phút`);
    check((await flat(h.page.locator('main').first())).includes(p18.name), 'Giỏ của chủ cửa hàng không còn trên màn hình');
    await fresh(family);
    await add(family, p18);
    await snap(family, 'ST-POS-18');
    await clear(family);
    await holdDialog(h.page).getByRole('button', { name: 'Hủy hóa đơn' }).click();
    await seeText(h.page, 'Đã hủy hóa đơn.');
    await seeText(h.page, 'Chưa có sản phẩm nào');
    await snap(h.page, 'ST-POS-18');
  });

  await rec.tc('ST-POS-19', async () => {
    const h = ready('19');
    await waitReminder(h);
    const releasedAfter = await waitRelease(h, p19);
    console.log(`ST-POS-19: hàng được trả sau ${(releasedAfter / MIN).toFixed(1)} phút`);
    await fresh(family);
    await add(family, p19);
    for (let i = 0; i < 20 && (await stockOf(p19)) !== p19.available - 1; i++) await sleep(500);
    check((await stockOf(p19)) === p19.available - 1, `Thành viên gia đình chưa giữ được 1 cái: còn ${await stockOf(p19)}`);
    await snap(family, 'ST-POS-19');
    const left = p19.available - 1;
    await holdDialog(h.page).getByRole('button', { name: 'Tiếp tục giữ' }).click();
    await seeText(h.page, `Hóa đơn 1: ${label(p19)} chỉ còn ${left}, đã giảm về ${left}.`);
    await snap(h.page, 'ST-POS-19');
    await waitQty(h.page, left);
    await payCash(h.page);
    const { text } = await readReceipt(h.page);
    check(text.includes(`TỔNG THANH TOÁN ${money(p19.price * left)}`) && text.includes('Đã thanh toán'), `Hóa đơn: ${text}`);
    await snap(h.page, 'ST-POS-19');
    await newSale(h.page);
    await clear(family);
  });

  await rec.tc('ST-POS-21', async () => {
    const h = ready('21');
    check(await h.expired, 'Không thấy thông báo đơn chuyển khoản bị hủy do hết hạn');
    check(h.expiredAfter > 19 * MIN && h.expiredAfter < 22.5 * MIN, `Hủy sau ${Math.round(h.expiredAfter / 1000)} giây`);
    console.log(`ST-POS-21: đơn chuyển khoản bị hủy sau ${(h.expiredAfter / MIN).toFixed(1)} phút`);
    check(!(await h.page.getByRole('img', { name: 'Mã QR chuyển khoản' }).count()), 'Mã QR vẫn mở');
    await waitQty(h.page, 2);
    check(await qty(h.page).first().isEditable(), 'Hóa đơn chưa sửa lại được');
    await settle(h.page, 3000);
    await snap(h.page, 'ST-POS-21');
    await payCash(h.page);
    const { text } = await readReceipt(h.page);
    check(text.includes(`TỔNG THANH TOÁN ${money(p21.price * 2)}`) && text.includes('Phương thức Tiền mặt'), `Hóa đơn: ${text}`);
    await newSale(h.page);
    const list = await sales();
    check(list.total === before21 + sold, `Danh sách có ${list.total} hóa đơn, mong đợi ${before21 + sold - 1} trước + 1 đơn tiền mặt (${sold} đơn đã bán trong lượt này)`);
    await h.page.goto(`${BASE}/in-store-sales/history`);
    await h.page.getByRole('link', { name: /^Xem chi tiết hóa đơn / }).first().waitFor();
    await snap(h.page, 'ST-POS-21');
  });

  await rec.tc('ST-POS-20', async () => {
    const h = ready('20');
    const e = await keep20;
    if (e) throw e;
    check(h.remindedAfter > 14.5 * MIN, `Nhắc quá sớm: ${Math.round(h.remindedAfter / 1000)} giây`);
    // Chờ tới 25 phút kể từ lúc tạo QR (quá hạn 20 phút ban đầu)
    const wait = h.at + 25 * MIN - Date.now();
    if (wait > 0) await sleep(wait);
    check(!h.expiredAfter, `Đơn bị hủy sau ${Math.round((h.expiredAfter ?? 0) / 1000)} giây dù đã gia hạn`);
    const qr = h.page.getByRole('dialog').filter({ hasText: 'Hóa đơn 1 · Chuyển khoản' });
    await qr.getByText('Đang chờ khách chuyển khoản').waitFor();
    await snap(h.page, 'ST-POS-20');
    await qr.getByRole('button', { name: 'Giả lập thanh toán thành công' }).click();
    const { text, number } = await readReceipt(h.page);
    check(text.includes('Phương thức Chuyển khoản') && text.includes('Đã thanh toán'), `Hóa đơn: ${text}`);
    await snap(h.page, 'ST-POS-20');
    await newSale(h.page);
    await openHistory(h.page, number);
    check((await flat(historyRow(h.page, number))).includes('Chuyển khoản'), 'Danh sách không ghi Chuyển khoản');
    console.log(`ST-POS-20: thanh toán sau ${((Date.now() - h.at) / MIN).toFixed(1)} phút kể từ lúc tạo QR`);
  });
} finally {
  // Hiện lại sản phẩm nếu ST-POS-03 dừng giữa chừng; kết thúc khuyến mãi test
  if (hidden) {
    const r = await api(owner, 'PATCH', `/products/${hidden.id}/status`, { status: 'ACTIVE' }).catch((e) => ({ status: e.message }));
    console.log(`DỌN DẸP: hiện lại sản phẩm ${hidden.name} -> ${r.status} (kiểm tra lại trên trang Sản phẩm)`);
  }
  await cleanPromotions(owner, new Set([promoName])).catch(() => {});
  // Trả lại hàng đang giữ ở mọi phiên
  for (const page of [owner, family, ...Object.values(hold).map((h) => h.page)]) {
    if (!page || page.isClosed()) continue;
    try {
      const me = page.url().startsWith(BASE) && !page.url().includes('/login');
      if (!me) continue;
      await openPos(page);
      const qr = page.getByRole('dialog').filter({ hasText: 'Chuyển khoản' });
      if (await qr.getByRole('button', { name: 'Hủy thanh toán chuyển khoản' }).count()) {
        await qr.getByRole('button', { name: 'Hủy thanh toán chuyển khoản' }).click();
        await page.getByText('Đã hủy thanh toán chuyển khoản.').waitFor({ timeout: 15000 });
      }
      if (await holdDialog(page).count()) await holdDialog(page).getByRole('button', { name: 'Hủy hóa đơn' }).click();
      else if (await qty(page).count()) await cancelButton(page).click();
      await page.getByText('Chưa có sản phẩm nào').waitFor({ timeout: 15000 });
    } catch (e) {
      console.log(`DỌN DẸP: một phiên chưa trả được hàng (tự trả sau 20 phút): ${e.message.split('\n')[0]}`);
    }
  }
  rec.save();
  await browser.close();
}
