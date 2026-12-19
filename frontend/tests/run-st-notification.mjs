// System test (end-to-end) tab "Notification" của Report-5.3: giao diện thật + backend + database thật.
// Chạy: node tests/run-st-notification.mjs   (chạy sau run-st-order.mjs, không chạy song song: cùng dùng
// thông báo của Customer A). Đơn dùng để sinh thông báo đều bị từ chối / hủy ngay (không ảnh hưởng tồn kho).
import { ACCOUNTS, BASE, api, changeStatus, check, createOrder, launch, newPage, notifications, recorder, seeText, settle, sleep, uiLogin, unreadCount, waitFor } from './st-lib.mjs';

const rec = recorder('notification');
const browser = await launch();
const cust = rec.track(await newPage(browser));
const owner = rec.track(await newPage(browser));
await uiLogin(cust, ACCOUNTS.customerA);
await uiLogin(owner, ACCOUNTS.owner);

const bellCount = async (page) => {
  const label = await page.getByRole('button', { name: /^Thông báo/ }).first().getAttribute('aria-label');
  return Number(label.match(/(\d+) chưa đọc/)?.[1] ?? 0);
};
const popoverItems = (page) => page.locator('.MuiPopover-paper button:has([aria-label="Đã đọc"]), .MuiPopover-paper button:has([aria-label="Chưa đọc"]), .MuiPopover-paper .MuiButtonBase-root:has([aria-label="Đã đọc"]), .MuiPopover-paper .MuiButtonBase-root:has([aria-label="Chưa đọc"])');

/** Tạo đơn của Customer A rồi Owner từ chối ngay: sinh thông báo "Đơn hàng bị từ chối" cho khách. */
async function rejectedOrder(reason = 'ST: sinh thông báo') {
  const order = await createOrder(cust);
  await changeStatus(owner, order.id, 'REJECTED', { reason });
  const n = await waitFor(async () => (await notifications(cust)).find((x) => x.relatedEntityId === order.id && x.title === 'Đơn hàng bị từ chối'), 15000);
  check(n, `Không có thông báo từ chối cho đơn ${order.orderNumber}`);
  return { order, notification: n };
}

let first;
await rec.tc('ST-NTF-01', async () => {
  // Chuẩn bị: Customer A có sẵn một đơn Chờ xác nhận (thông báo "Đặt hàng thành công" sinh ra trước bước 1)
  const order = await createOrder(cust);
  await waitFor(async () => (await notifications(cust)).some((x) => x.relatedEntityId === order.id), 15000);
  // Bước 1: ghi nhớ số trên chuông
  await cust.goto(`${BASE}/`);
  await settle(cust);
  const before = await bellCount(cust);
  // Bước 2: Owner từ chối đơn
  await changeStatus(owner, order.id, 'REJECTED', { reason: 'ST: sinh thông báo' });
  const n = await waitFor(async () => (await notifications(cust)).find((x) => x.relatedEntityId === order.id && x.title === 'Đơn hàng bị từ chối'), 15000);
  check(n, 'Không sinh thông báo từ chối');
  first = { order, notification: n };
  // Bước 3: tải lại trang, bấm chuông
  await cust.reload();
  await settle(cust);
  const after = await bellCount(cust);
  check(after === before + 1, `Số trên chuông ${before} -> ${after}, mong đợi +1`);
  await cust.getByRole('button', { name: /^Thông báo/ }).first().click();
  const top = popoverItems(cust).first();
  await top.waitFor();
  const text = await top.innerText();
  check(text.includes('Đơn hàng bị từ chối') && text.includes(first.order.orderNumber), `Thông báo đầu danh sách: ${text}`);
  await cust.keyboard.press('Escape');
});

await rec.tc('ST-NTF-02', async () => {
  check(first, 'Thiếu thông báo của ST-NTF-01');
  await cust.goto(`${BASE}/notifications`);
  await settle(cust);
  const before = await unreadCount(cust);
  const row = cust.getByRole('button').filter({ hasText: first.order.orderNumber }).filter({ hasText: 'Đơn hàng bị từ chối' }).first();
  await row.waitFor();
  const text = await row.innerText();
  check(/TRẠNG THÁI ĐƠN HÀNG/i.test(text), `Thiếu loại thông báo: ${text}`);
  check(/\d{2}\/\d{2}\/\d{4}/.test(text), `Thiếu thời gian: ${text}`);
  await row.click();
  await cust.waitForURL(`**/orders/${first.order.id}`);
  await cust.goto(`${BASE}/notifications`);
  await settle(cust);
  const after = await unreadCount(cust);
  check(after === before - 1, `Số chưa đọc ${before} -> ${after}, mong đợi giảm 1`);
  const item = (await notifications(cust)).find((x) => x.id === first.notification.id);
  check(item?.read, 'Thông báo chưa chuyển sang đã đọc');
  await seeText(cust, after > 0 ? `Bạn có ${after} thông báo chưa đọc.` : 'Bạn đã đọc hết thông báo.');
});

await rec.tc('ST-NTF-03', async () => {
  check(first, 'Thiếu thông báo của ST-NTF-01');
  await cust.goto(`${BASE}/notifications/${first.notification.id}`);
  await settle(cust);
  await seeText(cust, 'Đơn hàng bị từ chối');
  await seeText(cust, first.order.orderNumber);
  await cust.getByRole('link', { name: 'Xem đơn hàng' }).click();
  await cust.waitForURL(`**/orders/${first.order.id}`);
  await settle(cust);
  await seeText(cust, first.order.orderNumber);
});

await rec.tc('ST-NTF-04', async () => {
  // Cần có cả đã đọc và chưa đọc: sinh thêm 2 thông báo chưa đọc (dùng luôn cho ST-NTF-05)
  await rejectedOrder();
  await rejectedOrder();
  await cust.goto(`${BASE}/notifications`);
  await settle(cust);
  await cust.getByRole('tab', { name: 'Chưa đọc' }).click();
  // Trang giữ danh sách cũ trong lúc tải kết quả lọc: chờ tối đa 10 giây cho danh sách cập nhật
  await waitFor(async () => (await cust.locator('[aria-label="Đã đọc"]').count()) === 0, 10000, 500);
  const unreadDots = await cust.locator('[aria-label="Chưa đọc"]').count();
  const readDots = await cust.locator('[aria-label="Đã đọc"]').count();
  check(unreadDots >= 2 && readDots === 0, `Lọc Chưa đọc: ${unreadDots} chưa đọc, ${readDots} đã đọc`);
  await cust.getByRole('tab', { name: 'Tất cả' }).click();
  // "Hiện lại toàn bộ": tổng ở dòng "Hiển thị … trong N thông báo" bằng tổng mọi thông báo (cả đã đọc)
  const all = await api(cust, 'GET', '/notifications?page=0&size=1');
  const total = all.data.totalElements ?? all.data.total;
  const unread = await unreadCount(cust);
  check(total > unread, `Dữ liệu không có thông báo đã đọc (tổng ${total}, chưa đọc ${unread})`);
  const shown = await waitFor(async () => {
    const t = await cust.getByText(/Hiển thị .* thông báo/).first().innerText().catch(() => '');
    return t.includes(`trong ${total} thông báo`) ? t : null;
  }, 10000, 500);
  check(shown, `Tab Tất cả không hiện đủ ${total} thông báo`);
});

await rec.tc('ST-NTF-05', async () => {
  check((await unreadCount(cust)) >= 2, 'Cần từ 2 thông báo chưa đọc');
  await cust.goto(`${BASE}/notifications`);
  await settle(cust);
  await cust.getByRole('button', { name: 'Đánh dấu tất cả đã đọc' }).click();
  await seeText(cust, 'Đã đánh dấu tất cả thông báo là đã đọc.');
  await seeText(cust, 'Bạn đã đọc hết thông báo.');
  check((await cust.locator('[aria-label="Chưa đọc"]').count()) === 0, 'Vẫn còn thông báo chưa đọc trên trang');
  check((await cust.getByRole('button', { name: /^Thông báo/ }).first().getAttribute('aria-label')) === 'Thông báo', 'Chuông vẫn còn số chưa đọc');
});

await rec.tc('ST-NTF-06', async () => {
  const order = await createOrder(cust);
  await changeStatus(cust, order.id, 'CANCELLED', { reason: 'ST: khách hủy thử' });
  await owner.goto(`${BASE}/workspace`);
  await settle(owner);
  await owner.getByRole('button', { name: 'Thông báo' }).first().click();
  const item = owner.locator('.MuiPopover-paper .MuiButtonBase-root').filter({ hasText: 'Khách đã hủy đơn' }).filter({ hasText: order.orderNumber }).first();
  await item.waitFor();
  await item.click();
  await owner.waitForURL(`**/orders/${order.id}`);
  await settle(owner);
  await seeText(owner, order.orderNumber);
});

await rec.tc('ST-NTF-07', async () => {
  const ownerName = (await api(owner, 'GET', '/accounts/profile')).data.fullName;
  await owner.goto(`${BASE}/profile/password`);
  await settle(owner);
  await owner.getByRole('button', { name: 'Gửi yêu cầu cho Admin' }).click();
  await owner.getByRole('button', { name: 'Đã gửi yêu cầu' }).waitFor();

  const admin = rec.track(await newPage(browser));
  await uiLogin(admin, ACCOUNTS.admin);
  await admin.getByRole('button', { name: 'Thông báo' }).first().click();
  const item = admin.locator('.MuiPopover-paper .MuiButtonBase-root').filter({ hasText: 'Yêu cầu đặt lại mật khẩu' }).filter({ hasText: ownerName }).first();
  await item.waitFor();
  await item.click();
  await admin.waitForURL('**/accounts');
  await settle(admin);
  await admin.locator('tr', { hasText: ACCOUNTS.owner.email }).getByText('Đã yêu cầu đặt lại').first().waitFor();
  await admin.context().close();
});

await rec.tc('ST-NTF-08', async () => {
  check(first, 'Thiếu thông báo của ST-NTF-01');
  const b = rec.track(await newPage(browser));
  await uiLogin(b, ACCOUNTS.customerB);
  await b.goto(`${BASE}/notifications/${first.notification.id}`);
  await settle(b);
  await seeText(b, 'Không tìm thấy thông báo này.');
  check(!(await b.locator('body').innerText()).includes(first.order.orderNumber), 'Trang lộ nội dung thông báo của Customer A');
  await b.context().close();
});

await sleep(200);
await browser.close();
rec.save();
