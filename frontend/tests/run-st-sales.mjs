// System test (end-to-end) tab "In-Store Sales" của Report-5.3: giao diện thật + backend + database thật.
// Chạy: node tests/run-st-sales.mjs   (chạy lại vài case: ST_ONLY=ST-POS-03,ST-POS-12)
// Case 08, 09, 10 tạo đơn bán thật (trừ tồn kho, tính doanh thu) hoặc để lại đơn đã hủy (không đảo ngược được):
// chỉ chạy khi có ST_SALES_COMPLETE_OK=1, nếu không ghi Pending. Các case khác luôn "Hủy hóa đơn" để trả hàng đang giữ.
import { ACCOUNTS, BASE, api, check, launch, newPage, recorder, seeText, settle, uiLogin } from './st-lib.mjs';

const COMPLETE_OK = process.env.ST_SALES_COMPLETE_OK === '1';
const PENDING_REASON = 'Chờ đồng ý: tạo đơn bán thật (trừ tồn kho, tính doanh thu) hoặc để lại đơn đã hủy (đặt ST_SALES_COMPLETE_OK=1 để chạy).';

const rec = recorder('sales');
const browser = await launch();
const owner = rec.track(await newPage(browser));
const family = rec.track(await newPage(browser));
const cust = rec.track(await newPage(browser));
const guest = rec.track(await newPage(browser));

// Định dạng tiền như giao diện: 120.000 đ
const money = (v) => `${Number(v || 0).toLocaleString('vi-VN')} đ`;
const only = process.env.ST_ONLY?.split(',').map((s) => s.trim()).filter(Boolean);

// Chọn SP test: biến thể đang bán, có giá, còn 3–50 sản phẩm có thể bán
async function pickVariant() {
  const res = await api(owner, 'GET', '/warehouse/inventory?all=true');
  const items = res.data.items ?? res.data;
  const ok = items.filter(
    (v) =>
      v.status === 'ACTIVE' &&
      v.product_status === 'ACTIVE' &&
      Number(v.price) >= 100000 &&
      v.available_quantity >= 3 &&
      v.available_quantity <= 50 &&
      /^TH\d{6,}$/.test(v.barcode || '')
  );
  check(ok.length, 'Không có biến thể phù hợp làm SP test');
  const v = ok[0];
  // Giá bán tại quầy (có thể đang có khuyến mãi)
  const prices = (await api(owner, 'GET', '/sales/in-store/prices')).data;
  const price = Number(prices?.[v.detail_id]?.price ?? v.price);
  return { name: v.product_name, color: v.color, size: v.size, code: v.barcode, price };
}

// Mở trang Bán tại quầy và chờ hóa đơn sẵn sàng
async function openPos(page) {
  await page.goto(`${BASE}/in-store-sales`);
  await settle(page);
  await page.getByPlaceholder('Tìm theo tên hoặc quét mã sản phẩm').waitFor();
}

// Ô tìm kiếm
const searchBox = (page) => page.getByPlaceholder('Tìm theo tên hoặc quét mã sản phẩm');
// Ô số lượng của dòng hàng (ô "Tiền khách trả" có placeholder nên không bị lấy nhầm)
const qtyInput = (page) => page.locator('input[type="text"][inputmode="numeric"]:not([placeholder])');
// Ô "Tiền khách trả"
const paidInput = (page) => page.getByText('Tiền khách trả', { exact: true }).locator('xpath=..').locator('input');
// Giá trị của một dòng tổng (Tổng tiền hàng, Tổng phải trả...)
const rowValue = async (page, label) =>
  (await page.getByText(label, { exact: true }).first().locator('xpath=ancestor::div[1]').innerText()).replace(/\s+/g, ' ');

// Thêm SP test bằng cách gõ mã vạch rồi Enter
async function addByCode(page, sp) {
  await searchBox(page).fill(sp.code);
  await searchBox(page).press('Enter');
  await page.getByText(sp.name).first().waitFor();
  await page.waitForFunction(() => {
    const el = document.querySelector('input[type="text"][inputmode="numeric"]:not([placeholder])');
    return el && Number(el.value) >= 1;
  });
}

// Bấm "Hủy hóa đơn" nếu hóa đơn đang có hàng (dọn dẹp, trả hàng đang giữ)
async function cancelIfAny(page) {
  if (page.isClosed() || !page.url().includes('/in-store-sales')) return;
  await page.keyboard.press('Escape').catch(() => {});
  if (await page.getByText('Chưa có sản phẩm nào').count()) return;
  await page.getByRole('button', { name: /Hủy hóa đơn$/ }).click().catch(() => {});
  await settle(page, 500);
}

// Mở hộp thoại "Giảm giá" (nút sửa cạnh chữ "Giảm giá")
async function openDiscount(page) {
  await page.getByRole('button', { name: 'edit' }).first().click();
  const dlg = page.getByRole('dialog').filter({ hasText: 'Áp dụng' });
  await dlg.waitFor();
  return dlg;
}

let sp;
try {
  await uiLogin(owner, ACCOUNTS.owner);
  await owner.addInitScript(() => {
    window.print = () => {};
  });
  sp = await pickVariant();
  console.log(`SP test: ${sp.name} · ${sp.color} · ${sp.size} (${sp.code}), giá ${money(sp.price)}`);

  await rec.tc('ST-POS-01', async () => {
    await openPos(owner);
    // Bước 1
    await searchBox(owner).fill(sp.name);
    const option = owner.getByText(sp.code, { exact: true }).first();
    await option.waitFor();
    // Bước 2
    await option.click();
    await owner.getByText(sp.name).first().waitFor();
    check((await qtyInput(owner).first().inputValue()) === '1', 'Số lượng không phải 1');
    check((await rowValue(owner, 'Tổng tiền hàng')).includes(money(sp.price)), `Tổng tiền hàng: ${await rowValue(owner, 'Tổng tiền hàng')}`);
    check((await searchBox(owner).inputValue()) === '', 'Ô tìm kiếm chưa được xóa');
    // Bước 3
    await owner.getByRole('button', { name: /Hủy hóa đơn$/ }).click();
    await seeText(owner, 'Đã hủy hóa đơn.');
    await seeText(owner, 'Chưa có sản phẩm nào');
  });

  await rec.tc('ST-POS-02', async () => {
    await openPos(owner);
    // Bước 1, 2
    await addByCode(owner, sp);
    await searchBox(owner).fill(sp.code);
    await searchBox(owner).press('Enter');
    await owner.waitForFunction(() => document.querySelector('input[type="text"][inputmode="numeric"]:not([placeholder])')?.value === '2');
    check((await qtyInput(owner).count()) === 1, 'Thêm dòng mới thay vì tăng số lượng');
    // Bước 3
    await searchBox(owner).fill('TH999999');
    await searchBox(owner).press('Enter');
    await seeText(owner, 'Không tìm thấy hàng có mã vạch TH999999.');
    // Bước 4
    await owner.getByRole('button', { name: /Hủy hóa đơn$/ }).click();
    await seeText(owner, 'Đã hủy hóa đơn.');
  });

  await rec.tc('ST-POS-03', async () => {
    await openPos(owner);
    await addByCode(owner, sp);
    // Bước 2
    await qtyInput(owner).first().fill('999');
    await qtyInput(owner).first().press('Enter');
    const msg = owner.getByText(new RegExp(`^${sp.name} · ${sp.color} · ${sp.size} chỉ có \\d+ sản phẩm có thể bán\\.$`));
    await msg.first().waitFor();
    await owner.waitForFunction(() => document.querySelector('input[type="text"][inputmode="numeric"]:not([placeholder])')?.value === '1');
    // Bước 3
    await owner.getByRole('button', { name: /Hủy hóa đơn$/ }).click();
    await seeText(owner, 'Đã hủy hóa đơn.');
  });

  await rec.tc('ST-POS-04', async () => {
    await openPos(owner);
    await addByCode(owner, sp);
    // Bước 2
    await owner.getByTitle('Mở thêm hóa đơn cho khách tiếp theo').click();
    await owner.getByText('Hóa đơn 2', { exact: true }).first().waitFor();
    await seeText(owner, 'Chưa có sản phẩm nào');
    // Bước 3
    await owner.locator('span', { hasText: /^Hóa đơn 1$/ }).first().click();
    await owner.getByText(sp.name).first().waitFor();
    // Bước 4
    await owner.getByTitle('Đóng hóa đơn này').nth(1).click();
    await owner.getByText('Hóa đơn 2', { exact: true }).waitFor({ state: 'detached' });
    check(!(await owner.getByTitle('Đóng hóa đơn này').count()), 'Vẫn còn nhiều tab hóa đơn');
    await owner.getByRole('button', { name: /Hủy hóa đơn$/ }).click();
    await seeText(owner, 'Đã hủy hóa đơn.');
  });

  await rec.tc('ST-POS-05', async () => {
    await openPos(owner);
    await addByCode(owner, sp);
    // Bước 1
    let dlg = await openDiscount(owner);
    await dlg.getByText('Giảm giá', { exact: true }).waitFor();
    await dlg.getByText(`Tổng tiền hàng: ${money(sp.price)}`, { exact: true }).waitFor();
    // Bước 2
    await dlg.getByRole('button', { name: 'VNĐ', exact: true }).click();
    await dlg.getByPlaceholder('Nhập số tiền giảm').fill(String(sp.price + 1000));
    await dlg.getByRole('button', { name: 'Áp dụng' }).click();
    await dlg.getByText('Giảm giá lớn hơn tổng tiền hàng, vui lòng sửa lại.').waitFor();
    // Bước 3
    await dlg.getByPlaceholder('Nhập số tiền giảm').fill('10000');
    await dlg.getByRole('button', { name: 'Áp dụng' }).click();
    await dlg.waitFor({ state: 'hidden' });
    check((await rowValue(owner, 'Tổng phải trả')).includes(money(sp.price - 10000)), `Tổng phải trả: ${await rowValue(owner, 'Tổng phải trả')}`);
    await seeText(owner, '-10.000 đ');
    // Bước 4
    dlg = await openDiscount(owner);
    await dlg.getByRole('button', { name: '%', exact: true }).click();
    await dlg.getByPlaceholder('Nhập % giảm').fill('10');
    await dlg.getByRole('button', { name: 'Áp dụng' }).click();
    await dlg.waitFor({ state: 'hidden' });
    await seeText(owner, 'Giảm giá (10%)');
    await seeText(owner, `-${money(Math.round(sp.price * 0.1))}`);
    // Bước 5
    await owner.getByRole('button', { name: /Hủy hóa đơn$/ }).click();
    await seeText(owner, 'Đã hủy hóa đơn.');
  });

  await rec.tc('ST-POS-06', async () => {
    await uiLogin(family, ACCOUNTS.family);
    await openPos(family);
    await addByCode(family, sp);
    // Bước 1
    const dlg = await openDiscount(family);
    await dlg.getByText(`Tổng tiền hàng: ${money(sp.price)} · Giảm tối đa 10%`, { exact: true }).waitFor();
    // Bước 2
    await dlg.getByRole('button', { name: '%', exact: true }).click();
    await dlg.getByPlaceholder('Nhập % giảm').fill('11');
    await dlg.getByRole('button', { name: 'Áp dụng' }).click();
    await dlg.getByText('Thành viên gia đình chỉ được giảm tối đa 10% tổng tiền hàng.').waitFor();
    // Bước 3
    await dlg.getByPlaceholder('Nhập % giảm').fill('10');
    await dlg.getByRole('button', { name: 'Áp dụng' }).click();
    await dlg.waitFor({ state: 'hidden' });
    await seeText(family, 'Giảm giá (10%)');
    // Bước 4
    await family.getByRole('button', { name: /Hủy hóa đơn$/ }).click();
    await seeText(family, 'Đã hủy hóa đơn.');
  });

  await rec.tc('ST-POS-07', async () => {
    await openPos(owner);
    // Bước 1
    await owner.getByRole('button', { name: /Hoàn tất thanh toán$/ }).click();
    await seeText(owner, 'Vui lòng thêm sản phẩm vào hóa đơn.');
    // Bước 2
    await owner.getByRole('button', { name: /Hủy hóa đơn$/ }).click();
    await seeText(owner, 'Hóa đơn đang trống, không có gì để hủy.');
    // Bước 3
    const before = (await api(owner, 'GET', '/sales/in-store?page=0&size=1')).data.total;
    await addByCode(owner, sp);
    await paidInput(owner).fill(String(sp.price - 1000));
    await owner.getByRole('button', { name: /Hoàn tất thanh toán$/ }).click();
    await seeText(owner, 'Tiền khách trả chưa đủ.');
    check(!(await owner.getByText('HÓA ĐƠN BÁN HÀNG').count()), 'Đã hiện hóa đơn bán hàng');
    check((await api(owner, 'GET', '/sales/in-store?page=0&size=1')).data.total === before, 'Số hóa đơn đã thay đổi');
    // Bước 4
    await owner.getByRole('button', { name: /Hủy hóa đơn$/ }).click();
    await seeText(owner, 'Đã hủy hóa đơn.');
  });

  if (!COMPLETE_OK) {
    for (const id of ['ST-POS-08', 'ST-POS-09', 'ST-POS-10']) if (!only?.length || only.includes(id)) rec.skip(id, 'Pending', PENDING_REASON);
  } else {
    await rec.tc('ST-POS-08', async () => {
      await openPos(owner);
      // Bước 1, 2
      await addByCode(owner, sp);
      await paidInput(owner).fill(String(sp.price + 50000));
      check((await rowValue(owner, 'Tiền trả lại khách')).includes('50.000 đ'), `Tiền trả lại khách: ${await rowValue(owner, 'Tiền trả lại khách')}`);
      // Bước 3
      await owner.getByRole('button', { name: /Hoàn tất thanh toán$/ }).click();
      const receipt = owner.getByRole('dialog').filter({ hasText: 'HÓA ĐƠN BÁN HÀNG' });
      await receipt.waitFor();
      const text = (await receipt.innerText()).replace(/\s+/g, ' ');
      for (const t of ['Khách mua tại quầy', 'Tiền mặt', `Tiền nhận ${money(sp.price + 50000)}`, 'Tiền trả lại 50.000 đ', 'Đã thanh toán'])
        check(text.includes(t), `Hóa đơn thiếu "${t}": ${text}`);
      const number = text.match(/Số hóa đơn (\S+)/)?.[1];
      check(number, 'Không đọc được số hóa đơn');
      // Bước 4
      await receipt.getByRole('button', { name: /Bán đơn mới$/ }).click();
      await seeText(owner, 'Chưa có sản phẩm nào');
      const list = (await api(owner, 'GET', `/sales/in-store?q=${encodeURIComponent(number)}&page=0&size=8`)).data.items ?? [];
      check(list.some((s) => s.orderNumber === number), `Không thấy ${number} trong Danh sách hóa đơn`);
    });

    await rec.tc('ST-POS-09', async () => {
      await openPos(owner);
      // Bước 1
      await addByCode(owner, sp);
      await owner.getByRole('button', { name: /Chuyển khoản$/ }).click();
      const qr = owner.getByRole('dialog').filter({ hasText: 'Hóa đơn 1 · Chuyển khoản' });
      await qr.waitFor();
      await qr.getByText('Đang chờ khách chuyển khoản').waitFor();
      await qr.getByText(money(sp.price), { exact: true }).waitFor();
      await qr.getByRole('img', { name: 'Mã QR chuyển khoản' }).waitFor();
      // Bước 2
      await qr.getByTitle('Thu nhỏ').click();
      await qr.waitFor({ state: 'hidden' });
      await owner.getByText('Hóa đơn 1 · QR', { exact: true }).waitFor();
      await seeText(owner, 'Chờ chuyển khoản');
      // Bước 3
      await owner.getByRole('button', { name: /Mở mã QR$/ }).click();
      await qr.waitFor();
      await qr.getByRole('button', { name: 'Hủy thanh toán chuyển khoản' }).click();
      await seeText(owner, 'Đã hủy thanh toán chuyển khoản.');
      await seeText(owner, 'Đang tạo');
      await owner.getByText(sp.name).first().waitFor();
      // Bước 4
      await owner.getByRole('button', { name: /Hủy hóa đơn$/ }).click();
      await seeText(owner, 'Đã hủy hóa đơn.');
    });

    await rec.tc('ST-POS-10', async () => {
      await openPos(owner);
      // Bước 1
      await addByCode(owner, sp);
      await owner.getByRole('button', { name: /Chuyển khoản$/ }).click();
      const qr = owner.getByRole('dialog').filter({ hasText: 'Hóa đơn 1 · Chuyển khoản' });
      await qr.waitFor();
      // Bước 2
      await qr.getByRole('button', { name: 'Giả lập thanh toán thành công' }).click();
      const receipt = owner.getByRole('dialog').filter({ hasText: 'HÓA ĐƠN BÁN HÀNG' });
      await receipt.waitFor();
      const text = (await receipt.innerText()).replace(/\s+/g, ' ');
      for (const t of ['Chuyển khoản', 'Đã thanh toán']) check(text.includes(t), `Hóa đơn thiếu "${t}": ${text}`);
      const number = text.match(/Số hóa đơn (\S+)/)?.[1];
      // Bước 3
      await receipt.getByRole('button', { name: /Bán đơn mới$/ }).click();
      await seeText(owner, 'Chưa có sản phẩm nào');
      const list = (await api(owner, 'GET', `/sales/in-store?q=${encodeURIComponent(number)}&page=0&size=8`)).data.items ?? [];
      const sale = list.find((s) => s.orderNumber === number);
      check(sale, `Không thấy ${number} trong Danh sách hóa đơn`);
      await owner.goto(`${BASE}/in-store-sales/history`);
      await settle(owner);
      await owner.getByPlaceholder('Tìm theo mã hóa đơn...').fill(number);
      const row = owner.getByRole('link', { name: `Xem chi tiết hóa đơn ${number}` });
      await row.waitFor();
      check((await row.innerText()).includes('Chuyển khoản'), `Dòng ${number} không ghi "Chuyển khoản"`);
    });
  }

  // Mở danh sách hóa đơn và chờ tải xong
  async function openHistory() {
    await owner.goto(`${BASE}/in-store-sales/history`);
    await settle(owner);
    await owner.getByText('Đang tải danh sách hóa đơn...').waitFor({ state: 'hidden' });
    const rows = owner.getByRole('link', { name: /^Xem chi tiết hóa đơn / });
    await rows.first().waitFor();
    return rows;
  }

  await rec.tc('ST-POS-11', async () => {
    // Bước 1
    const rows = await openHistory();
    for (const col of ['Mã hóa đơn', 'Thời gian', 'Người bán', 'Tổng tiền', 'Phương thức'])
      await owner.getByRole('columnheader', { name: col, exact: true }).waitFor();
    const before = await rows.count();
    const firstLabel = await rows.first().getAttribute('aria-label');
    const number = firstLabel.replace('Xem chi tiết hóa đơn ', '');
    // Bước 2
    await owner.getByPlaceholder('Tìm theo mã hóa đơn...').fill(number);
    await owner.waitForFunction(
      (n) => {
        const r = document.querySelectorAll('[aria-label^="Xem chi tiết hóa đơn "]');
        return r.length === 1 && r[0].getAttribute('aria-label').endsWith(n);
      },
      number,
      { timeout: 15000 }
    );
    // Bước 3
    await owner.getByRole('button', { name: 'Bỏ lọc' }).click();
    await owner.getByRole('combobox').nth(1).click();
    await owner.getByRole('option', { name: 'Tiền mặt', exact: true }).click();
    await settle(owner);
    await owner.getByText('Đang tải danh sách hóa đơn...').waitFor({ state: 'hidden' });
    const n = await rows.count();
    for (let i = 0; i < n; i++) check((await rows.nth(i).innerText()).includes('Tiền mặt'), `Dòng ${i + 1} không phải "Tiền mặt"`);
    // Bước 4
    await owner.getByRole('button', { name: 'Bỏ lọc' }).click();
    await settle(owner);
    await owner.getByText('Đang tải danh sách hóa đơn...').waitFor({ state: 'hidden' });
    check((await rows.count()) === before, `Bỏ lọc: ${await rows.count()} dòng, ban đầu ${before}`);
  });

  await rec.tc('ST-POS-12', async () => {
    const rows = await openHistory();
    const row = rows.first();
    const number = (await row.getAttribute('aria-label')).replace('Xem chi tiết hóa đơn ', '');
    const rowText = (await row.innerText()).replace(/\s+/g, ' ');
    // Bước 1
    await row.click();
    await owner.waitForURL(/\/in-store-sales\/history\/\d+$/);
    await settle(owner);
    await owner.getByText('Đang tải thông tin chi tiết hóa đơn...').waitFor({ state: 'hidden' });
    for (const t of ['Mã hóa đơn', 'Thời gian', 'Người bán', 'Phương thức', 'Sản phẩm đã mua', 'Tổng kết hóa đơn', 'Tổng tiền hàng', 'Tổng thanh toán'])
      await seeText(owner, t);
    await seeText(owner, number);
    const method = rowText.includes('Tiền mặt') ? 'Tiền mặt' : 'Chuyển khoản';
    await seeText(owner, method);
    // Bước 2
    await owner.getByRole('button', { name: /In hóa đơn$/ }).first().click();
    const receipt = owner.getByRole('dialog').filter({ hasText: 'HÓA ĐƠN BÁN HÀNG' });
    await receipt.waitFor();
    const text = (await receipt.innerText()).replace(/\s+/g, ' ');
    check(text.includes(number) && text.includes('Khách mua tại quầy'), `Hóa đơn in thiếu số hóa đơn / "Khách mua tại quầy": ${text}`);
    // Bước 3
    await receipt.getByRole('button', { name: 'Đóng', exact: true }).click();
    await receipt.waitFor({ state: 'hidden' });
  });

  await rec.tc('ST-POS-13', async () => {
    // Bước 1
    await uiLogin(cust, ACCOUNTS.customerA);
    for (const path of ['/in-store-sales', '/in-store-sales/history']) {
      await cust.goto(`${BASE}${path}`, { waitUntil: 'commit' });
      await cust.waitForURL((u) => u.pathname === '/', { timeout: 15000, waitUntil: 'commit' });
    }
    // Bước 2
    await guest.goto(`${BASE}/in-store-sales`, { waitUntil: 'commit', timeout: 30000 });
    await guest.waitForURL((u) => u.pathname === '/login', { timeout: 15000, waitUntil: 'commit' });
  });
} finally {
  await cancelIfAny(owner).catch(() => {});
  await cancelIfAny(family).catch(() => {});
  rec.save();
  await browser.close();
}
