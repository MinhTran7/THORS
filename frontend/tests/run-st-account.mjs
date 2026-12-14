// System test (end-to-end) tab "Account" của Report-5.3: giao diện thật + backend + database thật.
// Chạy: node tests/run-st-account.mjs   (cần Vite dev server ở ST_BASE_URL và backend đang chạy)
// Tài khoản lấy từ tests/.env.system. Mỗi test tự trả dữ liệu về như cũ (tên, mật khẩu, ảnh, trạng thái).
// ST-ACC-10 bước 3–4 đổi hẳn mật khẩu Owner và cần OTP từ email Owner: chỉ chạy khi ST_ALLOW_OWNER_RESET=1.
import { writeFileSync } from 'node:fs';
import path from 'node:path';
import { ACCOUNTS, BASE, OUT, api, apiLogin, check, fillLogin, launch, newPage, openLogin, pngFile, recorder, seeText, settle, uiLogin } from './st-lib.mjs';

const rec = recorder('account');
const browser = await launch();
const A = ACCOUNTS.customerA;
const rand = () => String(Math.floor(Math.random() * 1e8)).padStart(8, '0');
const pathOf = (page) => new URL(page.url()).pathname;
const toastOrText = (page, text) => seeText(page, text);


// ---------------------------------------------------------------- Scenario A
await rec.tc('ST-ACC-01', async () => {
  const owner = rec.track(await newPage(browser));
  await uiLogin(owner, ACCOUNTS.owner);
  check(pathOf(owner) === '/workspace', `Owner vào ${pathOf(owner)}, mong đợi /workspace`);
  const nav = owner.locator('nav, aside, .MuiDrawer-root').first();
  await nav.getByText('Gia đình', { exact: true }).first().waitFor();
  if (!(await owner.getByText('Đơn hàng online', { exact: true }).first().isVisible().catch(() => false)))
    await owner.getByText('Bán hàng', { exact: true }).first().click();
  await owner.getByText('Đơn hàng online', { exact: true }).first().waitFor();

  // Bước 3: đăng xuất (menu tài khoản), lặp lại bước 1–2 với Customer trên cùng trình duyệt
  await owner.getByRole('button', { name: 'Menu tài khoản' }).click();
  await owner.getByRole('menuitem', { name: 'Đăng xuất' }).click();
  await owner.waitForURL((u) => !u.pathname.startsWith('/workspace'), { timeout: 15000 });
  await uiLogin(owner, A);
  await owner.waitForURL((u) => u.pathname === '/', { timeout: 15000 });
  await owner.getByRole('button', { name: /^Thông báo/ }).first().waitFor();
  await owner.getByLabel('Đơn hàng của tôi').first().waitFor();
  await owner.getByLabel(/^Giỏ hàng/).first().waitFor();
  await owner.context().close();
});

await rec.tc('ST-ACC-02', async () => {
  const page = rec.track(await newPage(browser));
  await openLogin(page);
  await fillLogin(page, { email: A.email, password: A.password + 'x' });
  await seeText(page, 'Email hoặc mật khẩu không đúng. Nếu đã sai 5 lần liên tiếp, vui lòng đợi 15 phút.');
  check(pathOf(page) === '/login', `Không ở /login mà ở ${pathOf(page)}`);
  await page.context().close();
});

await rec.tc('ST-ACC-03', async () => {
  const page = rec.track(await newPage(browser));
  await uiLogin(page, A);
  await page.getByRole('button', { name: 'Tài khoản' }).first().click();
  await page.getByRole('menuitem', { name: 'Đăng xuất' }).click();
  await page.waitForURL((u) => u.pathname === '/', { timeout: 15000 });
  // Header trở về trạng thái chưa đăng nhập: có link Đăng nhập, không còn chuông thông báo
  await page.getByText('Đăng nhập', { exact: true }).first().waitFor();
  check((await page.getByRole('button', { name: /^Thông báo/ }).count()) === 0, 'Sau đăng xuất header vẫn có chuông thông báo');
  await page.goto(`${BASE}/profile`);
  await page.waitForURL((u) => u.pathname === '/login', { timeout: 15000 });
  await page.context().close();
});

// ---------------------------------------------------------------- Scenario B (Customer A)
const cust = rec.track(await newPage(browser));
await uiLogin(cust, A);
const original = (await api(cust, 'GET', '/accounts/profile')).data;

await rec.tc('ST-ACC-04', async () => {
  const newName = `${original.fullName} ST`;
  const local = '09' + rand();
  await cust.goto(`${BASE}/profile`);
  await cust.getByRole('link', { name: /Cập nhật hồ sơ/i }).or(cust.getByRole('button', { name: /Cập nhật hồ sơ/i })).first().click();
  await cust.waitForURL('**/profile/edit');
  await cust.getByLabel('Họ và tên').first().fill(newName);
  await cust.getByLabel('Số điện thoại').first().fill(local);
  await cust.getByRole('button', { name: 'Lưu', exact: true }).click();
  await toastOrText(cust, 'Hồ sơ của bạn đã được cập nhật.');
  await cust.goto(`${BASE}/profile`);
  await settle(cust);
  await seeText(cust, newName);
  try {
    await seeText(cust, local);
  } finally {
    // Trả lại tên cũ (số điện thoại không xóa được về trống, giữ số test)
    const back = await api(cust, 'PATCH', '/accounts/profile', { fullName: original.fullName });
    check(back.status < 300, `Không trả lại được tên cũ: ${back.status}`);
  }
});

await rec.tc('ST-ACC-05', async () => {
  await cust.goto(`${BASE}/profile/edit`);
  await settle(cust);
  await cust.locator('input[type=file]').setInputFiles(await pngFile(cust));
  await seeText(cust, 'Ảnh mới (lưu để áp dụng)');
  await cust.getByRole('button', { name: 'Lưu', exact: true }).click();
  await seeText(cust, 'Hồ sơ của bạn đã được cập nhật.', { timeout: 30000 });
  await seeText(cust, 'Ảnh hiện tại');
  const saved = (await api(cust, 'GET', '/accounts/profile')).data.avatarUrl;
  check(saved && saved !== original.avatarUrl, 'avatarUrl không đổi sau khi Lưu');
  await cust.reload();
  await settle(cust);
  check((await cust.locator(`img[src="${saved}"]`).count()) > 0, 'Tải lại trang Cập nhật hồ sơ không thấy ảnh mới');
  await cust.goto(`${BASE}/profile`);
  await settle(cust);
  check((await cust.locator(`img[src="${saved}"]`).count()) > 0, 'Trang Hồ sơ của tôi không hiện ảnh mới');
  // Trả lại như cũ: tài khoản vốn không có ảnh thì xóa ảnh test
  if (!original.avatarUrl) await api(cust, 'DELETE', '/accounts/profile/avatar');
});

await rec.tc('ST-ACC-06', async () => {
  await cust.goto(`${BASE}/profile/edit`);
  await settle(cust);
  await cust.locator('input[type=file]').setInputFiles({ name: 'big.jpg', mimeType: 'image/jpeg', buffer: Buffer.alloc(6 * 1024 * 1024, 1) });
  await seeText(cust, 'Ảnh đại diện tối đa 5 MB.');
  await seeText(cust, 'Ảnh hiện tại');
  check(await cust.getByRole('button', { name: 'Lưu', exact: true }).isDisabled(), 'Nút Lưu vẫn bấm được');
});

await rec.tc('ST-ACC-07', async () => {
  const newPass = `Stpass${rand()}`;
  await cust.goto(`${BASE}/profile/password`);
  await settle(cust);
  await cust.getByLabel('Mật khẩu hiện tại').fill(A.password);
  await cust.getByLabel('Mật khẩu mới').fill(newPass);
  await cust.getByLabel('Xác nhận mật khẩu').fill(newPass);
  await seeText(cust, 'Đã đạt đủ yêu cầu');
  // Ghi mật khẩu tạm ra file TRƯỚC khi đổi: lỡ script dừng giữa chừng vẫn biết mật khẩu để đổi lại
  writeFileSync(path.join(OUT, 'customerA-temp-password.txt'), `${new Date().toISOString()} ${newPass}\n`, { flag: 'a' });
  try {
    await cust.getByRole('button', { name: 'Cập nhật', exact: true }).click();
    await cust.waitForURL((u) => u.pathname === '/login', { timeout: 15000 });
    await seeText(cust, 'Mật khẩu đã được cập nhật. Vui lòng đăng nhập lại.');
    await fillLogin(cust, A);
    await seeText(cust, 'Email hoặc mật khẩu không đúng');
    await openLogin(cust);
    await fillLogin(cust, { email: A.email, password: newPass });
    await cust.waitForURL((u) => !u.pathname.startsWith('/login'), { timeout: 20000 });
  } finally {
    // Đổi lại mật khẩu cũ
    await apiLogin(cust, { email: A.email, password: newPass }).catch(() => {});
    const r = await api(cust, 'POST', '/auth/change-password', { currentPassword: newPass, password: A.password, confirmPassword: A.password });
    if (r.status >= 300) console.log(`!! KHÔNG đổi lại được mật khẩu Customer A, mật khẩu hiện tại: ${newPass} (${r.status} ${JSON.stringify(r.data)})`);
  }
});
await cust.context().close();

// ---------------------------------------------------------------- Scenario C (Owner)
const owner = rec.track(await newPage(browser));
await uiLogin(owner, ACCOUNTS.owner);

await rec.tc('ST-ACC-08', async () => {
  const stamp = Date.now().toString().slice(-6);
  const name = `ST Thanh vien ${stamp}`;
  await owner.goto(`${BASE}/family`);
  await settle(owner);
  await owner.getByRole('link', { name: 'Thêm thành viên' }).or(owner.getByRole('button', { name: 'Thêm thành viên' })).first().click();
  await owner.waitForURL('**/family/new');
  await owner.getByLabel('Tên', { exact: true }).fill(name);
  await owner.getByLabel('Email', { exact: true }).fill(`st.family.${stamp}@example.com`);
  await owner.getByLabel('Số điện thoại', { exact: true }).fill('03' + rand());
  await owner.getByLabel('Mật khẩu', { exact: true }).fill('Thors12345');
  await owner.getByRole('button', { name: 'Tạo tài khoản' }).click();
  await owner.waitForURL((u) => u.pathname === '/family', { timeout: 20000 });
  await seeText(owner, `Đã tạo tài khoản cho ${name}`);
  const row = owner.locator('tr', { hasText: name });
  await row.waitFor();
  check((await row.innerText()).includes('Chờ xác minh'), `Dòng mới không có trạng thái Chờ xác minh: ${await row.innerText()}`);
});

let familyId;
await rec.tc('ST-ACC-09', async () => {
  const list = (await api(owner, 'GET', `/accounts?q=${encodeURIComponent(ACCOUNTS.family.email)}`)).data;
  familyId = (list.items ?? []).find((a) => a.email === ACCOUNTS.family.email)?.id;
  check(familyId, 'Không tìm thấy thành viên gia đình test');
  const toggle = owner.getByLabel('Kích hoạt hoặc vô hiệu hóa tài khoản này');
  try {
    await owner.goto(`${BASE}/family/${familyId}`);
    await settle(owner);
    await seeText(owner, 'Đã kích hoạt');
    await toggle.click();
    await seeText(owner, 'Đã vô hiệu hóa tài khoản.');
    await seeText(owner, 'Đã vô hiệu hóa');

    const fam = rec.track(await newPage(browser));
    await openLogin(fam);
    await fillLogin(fam, ACCOUNTS.family);
    await seeText(fam, 'Tài khoản đã bị khóa hoặc vô hiệu hóa.');

    await toggle.click();
    await seeText(owner, 'Đã kích hoạt tài khoản.');
    await openLogin(fam);
    await fillLogin(fam, ACCOUNTS.family);
    await fam.waitForURL((u) => !u.pathname.startsWith('/login'), { timeout: 20000 });
    await fam.context().close();
  } finally {
    const now = (await api(owner, 'GET', `/accounts/${familyId}`)).data;
    if (now?.status === 'DISABLED') await api(owner, 'PATCH', `/accounts/${familyId}/status`, { status: 'ACTIVE' });
  }
});

// ---------------------------------------------------------------- Scenario D
const admin = rec.track(await newPage(browser));
await uiLogin(admin, ACCOUNTS.admin);
const ownerAccount = (await api(owner, 'GET', '/accounts/profile')).data;
const ownerName = ownerAccount.fullName;
const ownerRow = () => admin.locator('tr', { hasText: ACCOUNTS.owner.email });

async function findOwnerRow() {
  await admin.goto(`${BASE}/accounts`);
  await settle(admin);
  const search = admin.getByPlaceholder(/Tìm/).first();
  if (await search.isVisible().catch(() => false)) {
    await search.fill(ACCOUNTS.owner.email);
    await settle(admin);
  }
  await ownerRow().waitFor();
  return ownerRow();
}

await rec.tc('ST-ACC-10', async () => {
  await owner.goto(`${BASE}/profile/password`);
  await settle(owner);
  await owner.getByRole('button', { name: 'Gửi yêu cầu cho Admin' }).click();
  await owner.getByRole('button', { name: 'Đã gửi yêu cầu' }).waitFor();
  const row = await findOwnerRow();
  await row.getByText('Đã yêu cầu đặt lại').first().waitFor();
  if (process.env.ST_ALLOW_OWNER_RESET !== '1')
    throw new Error('PARTIAL: bước 1–2 đạt; bước 3–4 (đặt lại mật khẩu Owner + OTP) chưa chạy, cần ST_ALLOW_OWNER_RESET=1');
  // Bước 3–4 chỉ chạy khi được cho phép rõ ràng (đổi hẳn mật khẩu tài khoản Owner thật)
  const temp = `Reset${rand()}a`;
  await row.getByRole('button', { name: /Đặt lại mật khẩu/ }).click();
  const dialog = admin.getByRole('dialog');
  const inputs = dialog.locator('input[type=password], input[type=text]');
  for (let i = 0; i < (await inputs.count()); i++) await inputs.nth(i).fill(temp);
  await dialog.getByRole('button', { name: /Đặt lại|Lưu|Xác nhận/ }).last().click();
  await seeText(admin, 'Chờ xác minh');
  console.log(`!! Mật khẩu tạm của Owner: ${temp}`);
});

await rec.tc('ST-ACC-11', async () => {
  try {
    const row = await findOwnerRow();
    await row.getByRole('button', { name: `Khóa ${ownerName}` }).click();
    await seeText(admin, `Đã khóa tài khoản ${ownerName}.`);
    await row.getByText('Đã khóa').first().waitFor();

    await owner.goto(`${BASE}/workspace`);
    await owner.waitForURL((u) => u.pathname === '/login' || u.pathname === '/', { timeout: 20000 });
    await openLogin(owner);
    await fillLogin(owner, ACCOUNTS.owner);
    await seeText(owner, 'Tài khoản đã bị khóa hoặc vô hiệu hóa.');

    await row.getByRole('button', { name: `Mở khóa ${ownerName}` }).click();
    await seeText(admin, `Đã mở khóa tài khoản ${ownerName}.`);
    await uiLogin(owner, ACCOUNTS.owner);
    check(pathOf(owner) === '/workspace', `Owner đăng nhập lại vào ${pathOf(owner)}`);
  } finally {
    const now = (await api(admin, 'GET', `/accounts/${ownerAccount.id}`)).data;
    if (now?.status === 'LOCKED') {
      await api(admin, 'POST', `/accounts/${ownerAccount.id}/unlock`);
      console.log('!! Đã mở khóa Owner trong bước dọn dẹp');
    }
  }
});

await rec.tc('ST-ACC-12', async () => {
  await admin.goto(`${BASE}/system-log`);
  await settle(admin);
  await admin.getByPlaceholder('Tìm người dùng hoặc hành động').fill(ownerName);
  await settle(admin, 1500);
  const lockRow = admin.locator('tr', { hasText: /(?<!Mở )Khóa tài khoản/ }).filter({ hasText: ownerName }).first();
  await lockRow.waitFor();
  const unlockRow = admin.locator('tr', { hasText: 'Mở khóa tài khoản' }).filter({ hasText: ownerName }).first();
  await unlockRow.waitFor();
  for (const row of [lockRow, unlockRow]) {
    const text = await row.innerText();
    check(text.includes('THORS Admin') && text.includes('Thành công'), `Bản ghi thiếu người thực hiện / kết quả: ${text}`);
  }
});

await browser.close();
rec.save();
