// System test (end-to-end) tab "Order" của Report-5.3: giao diện thật + backend + database thật.
// Chạy: node tests/run-st-order.mjs   (cần Vite dev server ở ST_BASE_URL và backend đang chạy)
// Đơn test đều là của Customer A, 1 sản phẩm (ST_VARIANT_ID). Mỗi đơn kết thúc ở trạng thái đóng
// (Hoàn thành / Bị từ chối / Đã hủy / Hết hạn). ST-ORD-12 chờ đơn online hết hạn (10 phút + tối đa 5 phút);
// đặt ST_SKIP_EXPIRY=1 để bỏ qua.
import { mkdirSync } from 'node:fs';
import path from 'node:path';
import { ACCOUNTS, BASE, OUT, PRODUCT_ID, api, check, createOrder, launch, newPage, notifications, pngFile, recorder, seeText, settle, sleep, uiLogin, variantStock, waitFor } from './st-lib.mjs';

const rec = recorder('order');
const EVID = path.join(OUT, process.env.ST_EVIDENCE_DIR || 'evidence');
mkdirSync(EVID, { recursive: true });
const shot12 = (i) => path.join(EVID, `ST-ORD-12-${i}.png`);
const browser = await launch();
const cust = rec.track(await newPage(browser));
const owner = rec.track(await newPage(browser));
await uiLogin(cust, ACCOUNTS.customerA);
await uiLogin(owner, ACCOUNTS.owner);

const findOrder = async (page, orderNumber) => {
  const res = await api(page, 'GET', `/orders?q=${encodeURIComponent(orderNumber)}&page=0&size=20`);
  return (res.data.items ?? []).find((o) => o.orderNumber === orderNumber);
};
const notified = (page, title, orderId, contains) =>
  waitFor(async () => (await notifications(page, 30)).find((n) => n.title === title && (orderId == null || n.relatedEntityId === orderId) && (!contains || n.content?.includes(contains) || n.message?.includes(contains) || n.body?.includes(contains))), 20000);
const statusOf = async (page, id) => (await api(page, 'GET', `/orders/${id}`)).data?.orderStatus;
const dialog = (page) => page.getByRole('dialog');

/** Trang sản phẩm: chọn size và màu đầu tiên còn hàng (bắt buộc trước khi mua). */
async function chooseVariant(page) {
  await page.locator('.MuiChip-clickable:not(.Mui-disabled)').first().click();
  await page.getByRole('radiogroup', { name: 'Màu sắc' }).getByRole('radio').first().click();
  await sleep(300);
}

async function openDetail(page, id) {
  await page.goto(`${BASE}/orders/${id}`);
  await settle(page);
}

/** Mở Đơn hàng online (/orders), tìm theo mã rồi bấm vào đơn trong danh sách để mở chi tiết. */
async function openFromList(page, order) {
  await page.goto(`${BASE}/orders`);
  await settle(page);
  await page.getByLabel('Tìm kiếm đơn hàng').fill(order.orderNumber);
  const row = page.locator(`[aria-label="Xem chi tiết đơn ${order.orderNumber}"]`).first();
  await row.waitFor();
  await row.click();
  await page.waitForURL(`**/orders/${order.id}`);
  await settle(page);
}

// ---------------------------------------------------------------- ST-ORD-12 bước 1 (đặt trước, kiểm tra ở cuối)
let online;
await rec.tc('ST-ORD-12', async () => {
  await cust.goto(`${BASE}/shop/products/${PRODUCT_ID}`);
  await settle(cust);
  await chooseVariant(cust);
  await cust.getByRole('button', { name: /Mua ngay/i }).click();
  await cust.waitForURL('**/checkout**');
  await settle(cust);
  await cust.getByText('Thanh toán trực tuyến (PayOS / VietQR)').click();
  await cust.getByRole('button', { name: /Đặt hàng & thanh toán/i }).click();
  await waitFor(async () => {
    const list = (await api(cust, 'GET', '/orders?page=0&size=5')).data.items ?? [];
    online = list.find((o) => o.orderStatus === 'AWAITING_PAYMENT' && o.paymentMethod === 'ONLINE');
    return online;
  }, 20000);
  check(online, 'Không thấy đơn online ở Chờ thanh toán');
  console.log(`   đơn online ${online.orderNumber} (#${online.id}) - kiểm tra hết hạn ở cuối`);
  // Bằng chứng bước 1 (case báo DEFER nên recorder không tự giữ ảnh): trang chi tiết đơn ở Chờ thanh toán
  await openDetail(cust, online.id);
  await cust.screenshot({ path: shot12(1) });
  throw new Error('DEFER');
});

// ---------------------------------------------------------------- Scenario A
const stock0 = await variantStock(cust);
let o1;
// Chạy lại từ giữa luồng: ST_ORDER1=<mã đơn> dùng lại đơn đã đặt ở ST-ORD-01
if (process.env.ST_ORDER1) o1 = await findOrder(cust, process.env.ST_ORDER1);
await rec.tc('ST-ORD-01', async () => {
  await cust.goto(`${BASE}/shop/products/${PRODUCT_ID}`);
  await settle(cust);
  await chooseVariant(cust);
  await cust.getByRole('button', { name: /Thêm vào giỏ hàng/i }).click();
  await sleep(1500);
  await cust.goto(`${BASE}/cart`);
  await settle(cust);
  // Chỉ chọn sản phẩm test
  const boxes = cust.locator('.thc-row input[type=checkbox]');
  for (let i = 0; i < (await boxes.count()); i++) if (await boxes.nth(i).isChecked()) await boxes.nth(i).uncheck();
  await cust.getByLabel(/^Chọn Áo Polo Nam$/).first().check();
  await cust.getByRole('button', { name: /Mua hàng \(1\)/ }).click();
  await cust.waitForURL('**/checkout**');
  await settle(cust, 2000);
  await cust.getByText('Thanh toán khi nhận hàng (COD)').click();
  await cust.getByRole('button', { name: 'Đặt hàng', exact: true }).click();
  await cust.waitForURL('**/order-success', { timeout: 30000 });
  const code = (await cust.getByText(/#ORD-/).first().innerText()).match(/ORD-[\w-]+/)[0];
  o1 = await findOrder(cust, code);
  check(o1, `Không tìm thấy đơn ${code}`);
  await cust.goto(`${BASE}/orders`);
  await settle(cust);
  const first = cust.locator('[aria-label^="Xem chi tiết đơn"]').first();
  check((await first.getAttribute('aria-label')).includes(code), 'Đơn mới không nằm đầu danh sách');
  const card = cust.locator(':has(> [aria-label="Xem chi tiết đơn ' + code + '"])').first();
  const text = (await card.count()) ? await card.innerText() : await cust.locator('body').innerText();
  check(/CHỜ XÁC NHẬN/i.test(text), 'Đơn mới không ở Chờ xác nhận');
  const total = new Intl.NumberFormat('vi-VN').format(o1.totalAmount);
  check(text.includes(total), `Không thấy tổng tiền ${total}`);
});

await rec.tc('ST-ORD-02', async () => {
  check(o1, 'Thiếu đơn của ST-ORD-01');
  await openFromList(owner, o1);
  await owner.getByRole('button', { name: 'Xác nhận đơn' }).click();
  await seeText(owner, `Đã xác nhận đơn ${o1.orderNumber}.`);
  await seeText(owner, 'Chờ lấy hàng');
  const after = await waitFor(async () => {
    const s = await variantStock(owner);
    return s === stock0 - 1 ? s : null;
  }, 10000);
  check(after === stock0 - 1, `Tồn kho ${stock0} -> ${await variantStock(owner)}, mong đợi giảm 1`);
});

await rec.tc('ST-ORD-03', async () => {
  check(o1, 'Thiếu đơn của ST-ORD-01');
  await cust.goto(`${BASE}/`);
  await settle(cust);
  const bell = cust.getByRole('button', { name: /^Thông báo, \d+ chưa đọc/ });
  await bell.waitFor();
  await bell.click();
  const item = cust.getByRole('button', { name: /Đơn hàng đã được xác nhận/ }).first();
  await item.waitFor();
  await item.click();
  await cust.waitForURL(`**/orders/${o1.id}`);
  await settle(cust);
  await seeText(cust, 'Chờ lấy hàng');
});

await rec.tc('ST-ORD-08', async () => {
  check(o1, 'Thiếu đơn của ST-ORD-01');
  await openDetail(cust, o1.id);
  await seeText(cust, 'Chờ lấy hàng');
  check((await cust.getByRole('button', { name: 'Hủy đơn' }).count()) === 0, 'Vẫn có nút Hủy đơn');
});

await rec.tc('ST-ORD-04', async () => {
  check(o1, 'Thiếu đơn của ST-ORD-01');
  await openDetail(owner, o1.id);
  await owner.getByRole('button', { name: 'Giao hàng' }).click();
  await dialog(owner).getByRole('combobox', { name: /Hình thức giao hàng/ }).click();
  await owner.getByRole('option', { name: 'Cửa hàng tự giao', exact: true }).click();
  await dialog(owner).getByRole('button', { name: 'Xác nhận' }).click();
  await seeText(owner, `Đơn ${o1.orderNumber} đã chuyển sang Đang giao.`);
  await seeText(owner, 'Đang giao');
  await seeText(owner, 'Cửa hàng tự giao');
  check(await notified(cust, 'Đơn hàng đang được giao', o1.id), 'Khách không nhận thông báo "Đơn hàng đang được giao"');
});

await rec.tc('ST-ORD-05', async () => {
  check(o1, 'Thiếu đơn của ST-ORD-01');
  await openDetail(owner, o1.id);
  const required = (await api(owner, 'GET', '/orders/delivery-proof/required')).data?.required;
  await owner.getByRole('button', { name: 'Xác nhận đã giao' }).first().click();
  if (required) {
    await dialog(owner).locator('input[type=file]').setInputFiles(await pngFile(owner, 'st-proof.png'));
    await dialog(owner).getByRole('button', { name: 'Xác nhận đã giao' }).click();
  }
  await seeText(owner, `Đã xác nhận giao thành công đơn ${o1.orderNumber}.`, { timeout: 30000 });
  check((await statusOf(owner, o1.id)) === 'DELIVERED', 'Đơn chưa ở Đã giao');
  check(await notified(cust, 'Đơn hàng đã giao', o1.id), 'Khách không nhận thông báo "Đơn hàng đã giao"');

  await openDetail(cust, o1.id);
  await cust.getByRole('button', { name: 'Đã nhận hàng' }).click();
  await seeText(cust, `Cảm ơn bạn đã xác nhận đã nhận đơn ${o1.orderNumber}.`);
  await seeText(cust, 'Hoàn thành');
  check(await notified(owner, 'Khách đã nhận hàng', o1.id), 'Owner không nhận thông báo "Khách đã nhận hàng"');
});

// ---------------------------------------------------------------- Scenario B
await rec.tc('ST-ORD-06', async () => {
  const before = await variantStock(cust);
  const o2 = await createOrder(cust);
  await openDetail(owner, o2.id);
  await owner.getByRole('button', { name: 'Từ chối đơn' }).click();
  await dialog(owner).getByLabel(/Lý do/).fill('Hết mẫu');
  await dialog(owner).getByRole('button', { name: 'Xác nhận' }).click();
  await seeText(owner, `Đã từ chối đơn ${o2.orderNumber}.`);
  await seeText(owner, 'Bị từ chối');
  await seeText(owner, 'Hết mẫu');
  check(await notified(cust, 'Đơn hàng bị từ chối', o2.id, 'Hết mẫu'), 'Khách không nhận "Đơn hàng bị từ chối" kèm lý do');
  check((await variantStock(owner)) === before, `Tồn kho đổi: ${before} -> ${await variantStock(owner)}`);
});

await rec.tc('ST-ORD-07', async () => {
  const o3 = await createOrder(cust);
  await openDetail(cust, o3.id);
  await cust.getByRole('button', { name: 'Hủy đơn' }).click();
  await dialog(cust).getByLabel(/Lý do/).fill('ST: đặt nhầm');
  await dialog(cust).getByRole('button', { name: 'Xác nhận' }).click();
  await seeText(cust, `Đã hủy đơn ${o3.orderNumber}.`);
  await seeText(cust, 'Đã hủy');
  check(await notified(owner, 'Khách đã hủy đơn', o3.id), 'Owner không nhận "Khách đã hủy đơn"');
});

// ---------------------------------------------------------------- Scenario C
await rec.tc('ST-ORD-09', async () => {
  check(o1, 'Thiếu đơn của ST-ORD-01');
  await owner.goto(`${BASE}/orders`);
  await settle(owner);
  await owner.getByRole('tab', { name: /^Đã giao/ }).click();
  await settle(owner);
  const pickCarrier = async (label) => {
    const field = owner.locator('div', { has: owner.getByText('Đơn vị vận chuyển', { exact: true }) }).last();
    await field.getByRole('combobox').click();
    await owner.getByRole('option', { name: label, exact: true }).click();
    await settle(owner, 1200);
  };
  await pickCarrier('Cửa hàng tự giao');
  await owner.getByLabel('Tìm kiếm đơn hàng').fill(o1.orderNumber);
  await settle(owner, 1500);
  const rows = owner.locator('[aria-label^="Xem chi tiết đơn"]');
  await rows.first().waitFor();
  // Ô tìm kiếm có độ trễ: chờ danh sách cập nhật (tối đa 10 giây) rồi mới kết luận
  const labelsNow = () => rows.evaluateAll((els) => [...new Set(els.map((e) => e.getAttribute('aria-label')))]);
  let labels = await waitFor(async () => {
    const l = await labelsNow();
    return l.length === 1 && l[0].includes(o1.orderNumber) ? l : null;
  }, 10000, 500);
  labels ??= await labelsNow();
  check(labels.length === 1 && labels[0].includes(o1.orderNumber), `Kết quả lọc: ${labels.join(', ')}`);
  await pickCarrier('Giao Hàng Nhanh');
  const gone = await waitFor(async () => (await owner.locator(`[aria-label="Xem chi tiết đơn ${o1.orderNumber}"]`).count()) === 0, 10000, 500);
  check(gone, 'Đổi sang GHN vẫn còn đơn ST');
});

await rec.tc('ST-ORD-10', async () => {
  const o4 = await createOrder(cust);
  const fam = rec.track(await newPage(browser));
  await uiLogin(fam, ACCOUNTS.family);
  await openFromList(fam, o4);
  await fam.getByRole('button', { name: 'Xác nhận đơn' }).waitFor();
  await fam.getByRole('button', { name: 'Từ chối đơn' }).click();
  await dialog(fam).getByLabel(/Lý do/).fill('ST: thành viên gia đình từ chối thử');
  await dialog(fam).getByRole('button', { name: 'Xác nhận' }).click();
  await seeText(fam, 'Bị từ chối');
  const famName = (await api(fam, 'GET', '/accounts/profile')).data.fullName;
  await fam.context().close();

  await owner.goto(`${BASE}/workspace`);
  await settle(owner);
  await owner.getByRole('button', { name: 'Thông báo' }).first().click();
  const item = owner.getByRole('button', { name: /Đơn hàng đã được xử lý/ }).filter({ hasText: o4.orderNumber }).first();
  await item.waitFor();
  check((await item.innerText()).includes(famName), `Thông báo không có tên ${famName}`);
  await owner.keyboard.press('Escape');
});

await rec.tc('ST-ORD-11', async () => {
  check(o1, 'Thiếu đơn của ST-ORD-01');
  const b = rec.track(await newPage(browser));
  await uiLogin(b, ACCOUNTS.customerB);
  await openDetail(b, o1.id);
  await seeText(b, 'Không xem được đơn hàng');
  check(!(await b.locator('body').innerText()).includes(o1.orderNumber), 'Trang lộ mã đơn của Customer A');
  await b.context().close();
});

// ---------------------------------------------------------------- ST-ORD-12: chờ hết hạn
const results = rec.save();
const i12 = results.findIndex((r) => r.id === 'ST-ORD-12');
if (i12 >= 0 && online) {
  if (process.env.ST_SKIP_EXPIRY === '1') {
    results[i12] = { id: 'ST-ORD-12', result: 'Pending', reason: `Bỏ qua chờ hết hạn; đơn ${online.orderNumber} sẽ tự hết hạn` };
  } else {
    console.log('Chờ đơn online hết hạn (tối đa ~16 phút)...');
    const created = new Date(online.createdAt ?? online.orderDate ?? Date.now()).getTime();
    const deadline = Math.max(created, Date.now() - 60000) + 16 * 60 * 1000;
    let status;
    while (Date.now() < deadline) {
      status = await statusOf(cust, online.id);
      if (status !== 'AWAITING_PAYMENT') break;
      await sleep(30000);
    }
    try {
      check(status === 'EXPIRED', `Sau thời hạn đơn ở ${status}`);
      await openDetail(cust, online.id);
      await seeText(cust, 'Hết hạn');
      await seeText(cust, 'Hết hạn thanh toán');
      await cust.screenshot({ path: shot12(2) });
      check(await notified(cust, 'Đơn hàng đã hết hạn', online.id), 'Không có thông báo "Đơn hàng đã hết hạn"');
      results[i12] = { id: 'ST-ORD-12', result: 'Passed', evidence: [shot12(1), shot12(2)] };
    } catch (e) {
      results[i12] = { id: 'ST-ORD-12', result: 'Failed', error: e.message.split('\n')[0] };
    }
  }
  console.log(`${results[i12].result} ST-ORD-12 ${results[i12].error ?? ''}`);
  rec.save();
}
await browser.close();
