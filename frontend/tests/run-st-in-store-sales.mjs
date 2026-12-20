// System test tab "In-Store Sales" của Report-5.3 (ST-POS-01..14): giao diện + backend + database thật.
// Chạy: ST_SALES_COMPLETE_OK=1 node tests/run-st-in-store-sales.mjs   (khoảng 22 phút vì chờ hết hạn giữ hàng thật)
// Tạo đơn bán thật (ST-POS-03, 04, 06, 07, 08): trừ tồn kho, tính doanh thu, không hoàn tác được.
// ST-POS-10, 11, 12 bắt đầu giữ hàng ngay từ đầu; các case ngắn chạy trong lúc chờ 15–20 phút.
import { ACCOUNTS, BASE, api, check, recorder, seeText, settle, sleep, uiLogin } from './st-lib.mjs';
import { flat, launchLight, money, pickProduct, snap, newPage } from './st-workflow-lib.mjs';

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
const payCash = (page) => page.getByRole('button', { name: /Hoàn tất thanh toán$/ }).click();
const receiptOf = (page) => page.getByRole('dialog').filter({ hasText: 'HÓA ĐƠN BÁN HÀNG' });
const holdDialog = (page) => page.getByRole('dialog').filter({ hasText: 'sắp hết thời gian giữ hàng' });
const label = (p) => [p.name, p.color, p.size].filter(Boolean).join(' · ');

async function openPos(page) {
  await page.goto(`${BASE}/in-store-sales`);
  await search(page).waitFor();
  await settle(page);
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
async function openTransfer(page, p) {
  await page.getByRole('button', { name: /Chuyển khoản$/ }).click();
  const qr = page.getByRole('dialog').filter({ hasText: 'Hóa đơn 1 · Chuyển khoản' });
  await qr.getByText('Đang chờ khách chuyển khoản').waitFor({ timeout: 30000 });
  await qr.getByRole('img', { name: 'Mã QR chuyển khoản' }).waitFor({ timeout: 30000 });
  await qr.getByText(money(p.price), { exact: true }).waitFor();
  return qr;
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
    h.at = Date.now();
  } catch (e) {
    h.error = e;
  }
}
const ready = (id) => {
  if (hold[id].error) throw hold[id].error;
  return hold[id];
};
/** Chờ popup nhắc giữ hàng: không sớm hơn 14 phút 30 giây, không muộn hơn 16 phút kể từ lúc giữ. */
async function waitReminder(h) {
  await holdDialog(h.page).waitFor({ timeout: Math.max(1000, h.at + 16 * MIN - Date.now()) });
  h.remindedAfter ??= Date.now() - h.at;
}

let first = null; // hóa đơn của ST-POS-03
try {
  await uiLogin(owner, ACCOUNTS.owner);
  const sp = await pickProduct(owner, 8);
  // 3 biến thể khác, còn ít hàng, để giữ toàn bộ số lượng
  const prices = (await api(owner, 'GET', '/sales/in-store/prices')).data;
  const few = (await inventory())
    .filter((v) => v.status === 'ACTIVE' && v.product_status === 'ACTIVE' && Number(v.price) >= 100000 && v.available_quantity >= 2 && v.available_quantity <= 12 && /^TH\d{6,}$/.test(v.barcode || ''))
    .filter((v) => Number(v.product_id) !== sp.id)
    .filter((v, i, all) => all.findIndex((x) => x.product_id === v.product_id) === i)
    .slice(0, 3)
    .map((v) => ({ id: Number(v.product_id), variantId: Number(v.detail_id), name: v.product_name, color: v.color, size: v.size, code: v.barcode, price: Number(prices[v.detail_id]?.price ?? v.price), available: Number(v.available_quantity) }));
  check(few.length === 3, 'Không đủ 3 sản phẩm còn ít hàng để test giữ hàng');
  const [p9, p10, p11] = few;
  console.log(`SP bán: ${label(sp)} (${sp.available}). SP giữ: ${few.map((p) => `${label(p)} (${p.available})`).join('; ')}`);

  await startHold('10', p10);
  await startHold('11', p11, async (h) => {
    await setQty(h.page, p11.available);
    await waitQty(h.page, p11.available);
    for (let i = 0; i < 20 && (await stockOf(p11)) > 0; i++) await sleep(500);
    check((await stockOf(p11)) === 0, `Chưa giữ hết ${label(p11)}`);
  });
  await startHold('12', p10, async (h) => {
    h.before = (await sales()).total;
    await openTransfer(h.page, p10);
    // Thông báo chỉ hiện 3 giây nên chờ sẵn từ bây giờ và chụp ngay khi hiện
    h.expired = h.page.getByText('Hóa đơn 1: hết thời gian chờ chuyển khoản nên đơn đã bị hủy.').waitFor({ timeout: 23 * MIN }).then(
      async () => {
        h.expiredAfter = Date.now() - h.at;
        await snap(h.page, 'ST-POS-12');
        return true;
      },
      () => false
    );
  });
  for (const [id, h] of Object.entries(hold)) console.log(`Giữ hàng ST-POS-${id}: ${h.error ? `LỖI ${h.error.message.split('\n')[0]}` : 'đã bắt đầu'}`);

  await rec.tc('ST-POS-01', async () => {
    await openPos(owner);
    await search(owner).fill(sp.name);
    await owner.getByText(sp.code, { exact: true }).first().click();
    await waitQty(owner, 1);
    check((await row(owner, 'Tổng tiền hàng')).includes(money(sp.price)), `Bước 1: ${await row(owner, 'Tổng tiền hàng')}`);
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
    await openPos(owner);
    await add(owner, sp);
    await setQty(owner, 999);
    await owner.getByText(/chỉ có \d+ sản phẩm có thể bán\.$/).first().waitFor();
    await waitQty(owner, 1);
    await snap(owner, 'ST-POS-02');
    await clear(owner);
  });

  await rec.tc('ST-POS-03', async () => {
    const stock = await stockOf(sp);
    const due = sp.price - 10000;
    await openPos(owner);
    await add(owner, sp);
    await owner.getByRole('button', { name: 'edit' }).first().click();
    const dlg = owner.getByRole('dialog').filter({ hasText: 'Áp dụng' });
    await dlg.getByRole('button', { name: 'VNĐ', exact: true }).click();
    await dlg.getByPlaceholder('Nhập số tiền giảm').fill('10000');
    await dlg.getByRole('button', { name: 'Áp dụng' }).click();
    await dlg.waitFor({ state: 'hidden' });
    check((await row(owner, 'Tổng phải trả')).includes(money(due)), `Tổng phải trả: ${await row(owner, 'Tổng phải trả')}`);
    await paid(owner).fill(String(due + 50000));
    check((await row(owner, 'Tiền trả lại khách')).includes('50.000 đ'), `Tiền trả lại: ${await row(owner, 'Tiền trả lại khách')}`);
    await snap(owner, 'ST-POS-03');
    await payCash(owner);
    const { text, number } = await readReceipt(owner);
    for (const t of ['Giảm giá thêm − 10.000 đ', `TỔNG THANH TOÁN ${money(due)}`, 'Phương thức Tiền mặt', 'Tiền trả lại 50.000 đ', 'Trạng thái Đã thanh toán']) check(text.includes(t), `Hóa đơn thiếu "${t}": ${text}`);
    await snap(owner, 'ST-POS-03');
    first = { number, due, seller: text.match(/Người bán (.+?) Khách hàng/)?.[1] };
    await newSale(owner);
    check((await stockOf(sp)) === stock - 1, `Tồn trước ${stock}, sau ${await stockOf(sp)}`);
    await openHistory(owner, number);
    check((await flat(historyRow(owner, number))).includes(money(due)), 'Tổng tiền trong danh sách không đúng');
  });

  await rec.tc('ST-POS-04', async () => {
    await uiLogin(family, ACCOUNTS.family);
    await openPos(family);
    await add(family, sp);
    await family.getByRole('button', { name: 'edit' }).first().click();
    const dlg = family.getByRole('dialog').filter({ hasText: 'Áp dụng' });
    await dlg.getByRole('button', { name: '%', exact: true }).click();
    await dlg.getByPlaceholder('Nhập % giảm').fill('11');
    await dlg.getByRole('button', { name: 'Áp dụng' }).click();
    await dlg.getByText('Thành viên gia đình chỉ được giảm tối đa 10% tổng tiền hàng.').waitFor();
    await snap(family, 'ST-POS-04');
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
    await snap(family, 'ST-POS-04');
    await newSale(family);
  });

  await rec.tc('ST-POS-05', async () => {
    await openPos(owner);
    await payCash(owner);
    await seeText(owner, 'Vui lòng thêm sản phẩm vào hóa đơn.');
    await snap(owner, 'ST-POS-05');
    const before = (await sales()).total;
    await add(owner, sp);
    await paid(owner).fill(String(sp.price - 1000));
    await payCash(owner);
    await seeText(owner, 'Tiền khách trả chưa đủ.');
    await snap(owner, 'ST-POS-05');
    check(!(await receiptOf(owner).count()), 'Đã hiện hóa đơn');
    check((await sales()).total === before, 'Số hóa đơn đã thay đổi');
    await clear(owner);
  });

  await rec.tc('ST-POS-06', async () => {
    await openPos(owner);
    const before = (await sales()).total;
    await add(owner, sp);
    await owner.getByTitle('Mở thêm hóa đơn cho khách tiếp theo').click();
    await owner.locator('span', { hasText: /^Hóa đơn 2$/ }).waitFor();
    await seeText(owner, 'Chưa có sản phẩm nào');
    await add(owner, sp);
    await snap(owner, 'ST-POS-06');
    await payCash(owner);
    const { text } = await readReceipt(owner);
    check(text.includes(`TỔNG THANH TOÁN ${money(sp.price)}`), `Hóa đơn: ${text}`);
    await newSale(owner);
    await waitQty(owner, 1);
    check((await flat(owner.locator('main').first())).includes(sp.name), 'Hóa đơn 1 mất sản phẩm');
    check(!(await owner.locator('span', { hasText: /^Hóa đơn 2/ }).count()), 'Hóa đơn 2 chưa đóng');
    check((await sales()).total === before + 1, 'Số hóa đơn không tăng đúng 1');
    await snap(owner, 'ST-POS-06');
    await clear(owner);
  });

  await rec.tc('ST-POS-07', async () => {
    await openPos(owner);
    await add(owner, sp);
    const qr = await openTransfer(owner, sp);
    await snap(owner, 'ST-POS-07');
    await qr.getByTitle('Thu nhỏ').click();
    await qr.waitFor({ state: 'hidden' });
    await owner.getByText('Hóa đơn 1 · QR', { exact: true }).waitFor();
    check(!(await qty(owner).first().isEditable()), 'Vẫn sửa được số lượng khi chờ chuyển khoản');
    await owner.getByRole('button', { name: /Mở mã QR$/ }).click();
    await qr.getByRole('button', { name: 'Giả lập thanh toán thành công' }).click();
    const { text, number } = await readReceipt(owner);
    check(text.includes('Phương thức Chuyển khoản') && text.includes('Đã thanh toán'), `Hóa đơn: ${text}`);
    await snap(owner, 'ST-POS-07');
    await newSale(owner);
    await openHistory(owner, number);
    check((await flat(historyRow(owner, number))).includes('Chuyển khoản'), 'Danh sách không ghi Chuyển khoản');
  });

  await rec.tc('ST-POS-08', async () => {
    await openPos(owner);
    const before = (await sales()).total;
    await add(owner, sp);
    const qr = await openTransfer(owner, sp);
    await qr.getByRole('button', { name: 'Hủy thanh toán chuyển khoản' }).click();
    await owner.getByText('Đã hủy thanh toán chuyển khoản.', { exact: true }).waitFor({ timeout: 30000 });
    await snap(owner, 'ST-POS-08');
    check((await qty(owner).first().inputValue()) === '1' && (await qty(owner).first().isEditable()), 'Sản phẩm không còn hoặc không sửa được');
    await payCash(owner);
    const { text } = await readReceipt(owner);
    check(text.includes('Phương thức Tiền mặt') && text.includes('Đã thanh toán'), `Hóa đơn: ${text}`);
    await snap(owner, 'ST-POS-08');
    await newSale(owner);
    check((await sales()).total === before + 1, 'Danh sách không tăng đúng 1 hóa đơn');
  });

  await rec.tc('ST-POS-09', async () => {
    await openPos(owner);
    await add(owner, p9);
    await setQty(owner, p9.available);
    for (let i = 0; i < 20 && (await stockOf(p9)) > 0; i++) await sleep(500);
    check((await stockOf(p9)) === 0, 'Chưa giữ hết hàng');
    await snap(owner, 'ST-POS-09');
    if (!family.url().startsWith(BASE) || family.url().includes('/login')) await uiLogin(family, ACCOUNTS.family);
    await openPos(family);
    await scan(family, p9.code);
    await seeText(family, `${label(p9)} chỉ có 0 sản phẩm có thể bán.`);
    await snap(family, 'ST-POS-09');
    check((await qty(family).count()) === 0, 'Sản phẩm vẫn được thêm');
    await clear(owner);
    await openPos(family); // bỏ giá / số còn lại đã nhớ tạm
    await add(family, p9);
    await snap(family, 'ST-POS-09');
    await clear(family);
  });

  await rec.tc('ST-POS-13', async () => {
    check(first, 'Thiếu hóa đơn của ST-POS-03');
    await openHistory(owner, first.number);
    const rows = owner.getByRole('link', { name: /^Xem chi tiết hóa đơn / });
    await owner.waitForFunction(() => document.querySelectorAll('[aria-label^="Xem chi tiết hóa đơn "]').length === 1);
    await snap(owner, 'ST-POS-13');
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
    await snap(owner, 'ST-POS-13');
    await owner.getByRole('button', { name: /In hóa đơn$/ }).first().click();
    const r = await readReceipt(owner);
    check(r.number === first.number && r.text.includes(`TỔNG THANH TOÁN ${money(first.due)}`), `Hóa đơn in lại: ${r.text}`);
  });

  await rec.tc('ST-POS-14', async () => {
    const c = await newPage(browser);
    try {
      await uiLogin(c, ACCOUNTS.customerA);
      for (const p of ['/in-store-sales', '/in-store-sales/history']) {
        await c.goto(`${BASE}${p}`, { waitUntil: 'commit' });
        await c.waitForURL((u) => u.pathname === '/', { waitUntil: 'commit' });
      }
    } finally {
      await c.context().close();
    }
    const g = await newPage(browser);
    try {
      await g.goto(`${BASE}/in-store-sales`, { waitUntil: 'commit' });
      await g.waitForURL((u) => u.pathname === '/login', { waitUntil: 'commit' });
      await g.getByLabel('Email').waitFor();
    } finally {
      await g.context().close();
    }
  });

  console.log('Các case ngắn đã xong, chờ hết hạn giữ hàng...');

  await rec.tc('ST-POS-10', async () => {
    const h = ready('10');
    await waitReminder(h);
    check(h.remindedAfter > 14.5 * MIN, `Nhắc quá sớm: ${Math.round(h.remindedAfter / 1000)} giây`);
    await snap(h.page, 'ST-POS-10');
    await holdDialog(h.page).getByRole('button', { name: 'Tiếp tục giữ' }).click();
    await seeText(h.page, 'Hóa đơn 1: đã gia hạn giữ hàng.');
    await snap(h.page, 'ST-POS-10');
    await holdDialog(h.page).waitFor({ state: 'hidden' });
    check((await qty(h.page).first().inputValue()) === '1', 'Số lượng đã thay đổi');
    h.renewed = true;
  });

  await rec.tc('ST-POS-11', async () => {
    const h = ready('11');
    await waitReminder(h);
    await snap(h.page, 'ST-POS-11');
    let releasedAfter = 0;
    while (Date.now() < h.at + 22.5 * MIN) {
      if ((await stockOf(p11)) > 0) {
        releasedAfter = Date.now() - h.at;
        break;
      }
      await sleep(5000);
    }
    check(releasedAfter, 'Quá 22 phút hàng vẫn chưa được trả lại');
    check(releasedAfter > 19 * MIN, `Trả hàng quá sớm: ${Math.round(releasedAfter / 1000)} giây`);
    console.log(`ST-POS-11: hàng được trả sau ${(releasedAfter / MIN).toFixed(1)} phút`);
    await openPos(family);
    await add(family, p11);
    await snap(family, 'ST-POS-11');
    await clear(family);
    await holdDialog(h.page).getByRole('button', { name: 'Hủy hóa đơn' }).click();
    await seeText(h.page, 'Đã hủy hóa đơn.');
    await seeText(h.page, 'Chưa có sản phẩm nào');
  });

  await rec.tc('ST-POS-12', async () => {
    const h = ready('12');
    check(await h.expired, 'Không thấy thông báo đơn chuyển khoản bị hủy do hết hạn');
    check(h.expiredAfter > 19 * MIN && h.expiredAfter < 22.5 * MIN, `Hủy sau ${Math.round(h.expiredAfter / 1000)} giây`);
    console.log(`ST-POS-12: đơn chuyển khoản bị hủy sau ${(h.expiredAfter / MIN).toFixed(1)} phút`);
    check(!(await h.page.getByRole('img', { name: 'Mã QR chuyển khoản' }).count()), 'Mã QR vẫn mở');
    await waitQty(h.page, 1);
    check(await qty(h.page).first().isEditable(), 'Hóa đơn chưa sửa lại được');
    const key = (await api(h.page, 'GET', '/sales/in-store?page=0&size=1')).data;
    check(key.items.every((s) => s.paymentStatus === undefined || s.paymentStatus === 'PAID'), 'Danh sách có hóa đơn chưa thanh toán');
    check(key.total === h.before + sold, `Danh sách có ${key.total} hóa đơn, mong đợi ${h.before + sold} (${sold} đơn đã bán trong lượt này)`);
  });
} finally {
  // Trả lại hàng đang giữ ở mọi phiên
  for (const page of [owner, family, ...Object.values(hold).map((h) => h.page)]) {
    if (!page || page.isClosed()) continue;
    try {
      const me = page.url().startsWith(BASE) && !page.url().includes('/login');
      if (!me) continue;
      await openPos(page);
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
