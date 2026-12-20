// System test (end-to-end) tab "Auth" của Report-5.3: giao diện thật + backend + database thật.
// Chạy: node tests/run-st-auth.mjs   (cần Vite dev server ở ST_BASE_URL và backend đang chạy)
// Tài khoản lấy từ tests/.env.system (không commit). Mỗi test tự trả tài khoản về như cũ.
//
// Case cần mã OTP trong hộp thư thật hoặc trang Google / Facebook thật không tự động được: ghi "Manual"
// (người kiểm thử làm tay theo các bước trong sheet). Email mới cho bước đăng ký dùng dạng
// <tên>+<nhãn>@<miền> của email Owner (Gmail gửi về cùng hộp thư), không tạo tài khoản nào vì không nhập đúng OTP.
// ST-AUTH-11 khóa đăng nhập Customer B 15 phút rồi chờ hết 15 phút để kiểm tra mở lại (ST_SKIP_WAIT=1 để bỏ bước chờ).
import { ACCOUNTS, BASE, api, apiLogin, check, fillLogin, launch, newPage, openLogin, recorder, seeText, settle, sleep, uiLogin } from './st-lib.mjs';
import { withEvidence } from './st-evidence.mjs';

const rec = withEvidence(recorder('auth'), 'auth');
const browser = await launch();
const pathOf = (page) => new URL(page.url()).pathname;

// Câu báo của hệ thống (giống hệt backend / giao diện)
const MSG = {
  credentials: 'Email hoặc mật khẩu không đúng. Nếu đã sai 5 lần liên tiếp, vui lòng đợi 15 phút.',
  cooldown: 'Đã nhập sai mật khẩu 5 lần. Vui lòng đợi hết 15 phút kể từ lần sai thứ 5.',
  blocked: 'Tài khoản đã bị khóa hoặc vô hiệu hóa.',
  emailInUse: 'Email đã được sử dụng.',
  name: 'Nhập họ tên.',
  email: 'Email chưa đúng định dạng, ví dụ: ten@gmail.com.',
  emailTypo: 'Tên miền email bị gõ nhầm. Có phải bạn muốn nhập ',
  passwordShort: 'Mật khẩu cần ít nhất 8 ký tự.',
  passwordMix: 'Mật khẩu phải có cả chữ và số.',
  confirm: 'Mật khẩu xác nhận không khớp.',
  enterPassword: 'Nhập mật khẩu.',
  otpInvalid: 'Mã OTP không đúng. Tối đa 5 lần thử.',
  otpLocked: 'Đã nhập sai OTP 5 lần',
  otpSent: 'Mã OTP đã gửi qua email đến',
  forgotGeneric: 'Nếu tài khoản có kênh đã xác minh phù hợp, hệ thống sẽ gửi OTP.',
  currentWrong: 'Mật khẩu hiện tại không đúng.',
  samePassword: 'Mật khẩu mới phải khác mật khẩu hiện tại.',
  passwordUpdated: 'Mật khẩu đã được cập nhật. Vui lòng đăng nhập lại.'
};
const WRONG_LIMIT = 5; // số lần sai mật khẩu / OTP trước khi bị khóa
const COOLDOWN_MS = 15 * 60 * 1000; // thời gian khóa 15 phút
const NEW_PASSWORD = 'Thors' + 'St2026'; // mật khẩu hợp lệ: ≥ 8 ký tự, có chữ và số

/** Email chưa có tài khoản, về cùng hộp thư với Owner (dấu + của Gmail). */
const freshEmail = (tag) => {
  const [local, domain] = ACCOUNTS.owner.email.split('@');
  return `${local.split('+')[0]}+st${tag}${Date.now().toString(36)}@${domain}`;
};

async function register(page, { name = 'Khách ST', email, password = NEW_PASSWORD, confirm = password }) {
  await page.goto(`${BASE}/register`);
  await page.getByLabel('Họ tên').fill(name);
  await page.getByLabel('Email').fill(email);
  await page.getByLabel('Mật khẩu', { exact: true }).fill(password);
  await page.getByLabel('Xác nhận mật khẩu').fill(confirm);
  await page.getByRole('button', { name: 'Đăng ký và nhận OTP' }).click();
}

async function logout(page) {
  await page.getByRole('button', { name: /Menu tài khoản|Tài khoản/ }).first().click();
  await page.getByRole('menuitem', { name: 'Đăng xuất' }).click();
}

// Chỉ làm tay (cần hộp thư / Google / Facebook thật)
const MANUAL = {
  'ST-AUTH-01': 'Cần mã OTP trong hộp thư thật',
  'ST-AUTH-05': 'Cần mã OTP của hai email (cũ / mới) trong hộp thư thật',
  'ST-AUTH-13': 'Tài khoản Family mới phải xác minh OTP gửi về email của Family',
  'ST-AUTH-14': 'Cần đăng nhập Google thật',
  'ST-AUTH-15': 'Cần đăng nhập Google thật',
  'ST-AUTH-16': 'Cần đăng nhập Google thật',
  'ST-AUTH-17': 'Cần trang chọn tài khoản Google thật',
  'ST-AUTH-18': 'Cần đăng nhập Facebook thật và OTP email',
  'ST-AUTH-19': 'Cần đăng nhập Facebook thật',
  'ST-AUTH-20': 'Cần trang đăng nhập Facebook thật',
  'ST-AUTH-21': 'Cần mã OTP trong hộp thư thật'
};

// ---------------------------------------------------------------- Đăng ký
await rec.tc('ST-AUTH-02', async () => {
  const page = rec.track(await newPage(browser));
  await page.goto(`${BASE}/register`);
  const submit = page.getByRole('button', { name: 'Đăng ký và nhận OTP' });
  await submit.click();
  await seeText(page, MSG.name);
  await page.getByLabel('Họ tên').fill('Khách ST');
  await page.getByLabel('Email').fill('abc@');
  await submit.click();
  await seeText(page, MSG.email);
  await page.getByLabel('Email').fill('khach.st@gmail.con');
  await submit.click();
  await seeText(page, `${MSG.emailTypo}khach.st@gmail.com?`);
  await page.getByLabel('Email').fill(freshEmail('02'));
  await page.getByLabel('Mật khẩu', { exact: true }).fill('abc123');
  await submit.click();
  await seeText(page, MSG.passwordShort);
  await page.getByLabel('Mật khẩu', { exact: true }).fill('abcdefgh');
  await submit.click();
  await seeText(page, MSG.passwordMix);
  await page.getByLabel('Mật khẩu', { exact: true }).fill(NEW_PASSWORD);
  await page.getByLabel('Xác nhận mật khẩu').fill(NEW_PASSWORD + 'x');
  await submit.click();
  await seeText(page, MSG.confirm);
  check(pathOf(page) === '/register', `Đã rời trang đăng ký: ${pathOf(page)}`);
  await page.context().close();
});

await rec.tc('ST-AUTH-03', async () => {
  const page = rec.track(await newPage(browser));
  await register(page, { email: ACCOUNTS.owner.email });
  await seeText(page, MSG.emailInUse);
  check(pathOf(page) === '/register', `Không còn ở trang đăng ký: ${pathOf(page)}`);
  await page.context().close();
});

await rec.tc('ST-AUTH-04', async () => {
  const page = rec.track(await newPage(browser));
  const email = freshEmail('04');
  await register(page, { email });
  await page.waitForURL('**/auth/verify', { timeout: 20000 });
  await seeText(page, MSG.otpSent);
  const code = page.getByLabel('Mã OTP');
  const verify = page.getByRole('button', { name: 'Xác minh', exact: true });
  for (let i = 1; i < WRONG_LIMIT; i++) {
    await code.fill('000000');
    await verify.click();
    await seeText(page, MSG.otpInvalid);
    await page.getByText(MSG.otpInvalid).first().waitFor({ state: 'hidden', timeout: 8000 }).catch(() => {});
  }
  await code.fill('000000');
  await verify.click();
  await seeText(page, MSG.otpLocked);
  // Bước 4: mã nào cũng không nhập được nữa (nút Xác minh bị khóa, gửi lại mã phải chờ 15 phút)
  await page.getByRole('button', { name: /Gửi lại mã sau 1[45]:/ }).waitFor();
  check(await page.getByRole('button', { name: 'Xác minh', exact: true }).isDisabled(), 'Nút Xác minh vẫn bấm được sau 5 lần sai');
  // Không có tài khoản nào được tạo: đăng nhập email này báo sai email/mật khẩu
  await openLogin(page);
  await fillLogin(page, { email, password: NEW_PASSWORD });
  await seeText(page, MSG.credentials);
  await page.context().close();
});

await rec.tc('ST-AUTH-06', async () => {
  const page = rec.track(await newPage(browser));
  const email = freshEmail('06');
  await register(page, { email });
  await page.waitForURL('**/auth/verify', { timeout: 20000 });
  // Rời màn hình nhập mã khi chưa xác minh rồi đăng nhập bằng email + mật khẩu vừa đăng ký
  await openLogin(page);
  await fillLogin(page, { email, password: NEW_PASSWORD });
  await seeText(page, MSG.credentials);
  check(pathOf(page) === '/login', `Không ở /login mà ở ${pathOf(page)}`);
  await page.context().close();
});

// ---------------------------------------------------------------- Đăng nhập email / mật khẩu
await rec.tc('ST-AUTH-07', async () => {
  const page = rec.track(await newPage(browser));
  await uiLogin(page, ACCOUNTS.owner);
  check(pathOf(page) === '/workspace', `Owner vào ${pathOf(page)}, mong đợi /workspace`);
  for (const group of ['Sản phẩm', 'Bán hàng', 'Khuyến mãi', 'Kênh bán hàng', 'Nhập hàng', 'Kho hàng', 'Gia đình'])
    await page.getByText(group, { exact: true }).first().waitFor();
  await page.goto(`${BASE}/warehouse/inventory`);
  await seeText(page, 'Tồn kho');
  await rec.shot(page);
  await page.context().close();
});

await rec.tc('ST-AUTH-08', async () => {
  const page = rec.track(await newPage(browser));
  await uiLogin(page, ACCOUNTS.family);
  check(pathOf(page) === '/in-store-sales', `Family vào ${pathOf(page)}, mong đợi /in-store-sales`);
  await page.getByText('Nhập hàng', { exact: true }).first().waitFor();
  await page.getByText('Kho hàng', { exact: true }).first().waitFor();
  for (const hidden of ['Gia đình', 'Danh sách sản phẩm', 'Khuyến mãi sản phẩm', 'Bảng điều khiển'])
    check((await page.getByRole('link', { name: hidden, exact: true }).count()) === 0, `Menu Family có "${hidden}"`);
  for (const url of ['/family', '/products']) {
    await page.goto(`${BASE}${url}`);
    await page.waitForURL('**/in-store-sales', { timeout: 15000 });
  }
  await page.context().close();
});

await rec.tc('ST-AUTH-09', async () => {
  const page = rec.track(await newPage(browser));
  const products = await api(page, 'GET', '/shop/products?page=0&size=1');
  const first = (products.data?.items || products.data?.content || [])[0];
  check(first, 'Cửa hàng không có sản phẩm nào để mở');
  const productPath = `/shop/products/${first.id ?? first.productId}`;
  await page.goto(`${BASE}${productPath}`);
  await settle(page);
  await page.goto(`${BASE}/login?returnTo=${encodeURIComponent(productPath)}`);
  await fillLogin(page, ACCOUNTS.customerA);
  await page.waitForURL((u) => u.pathname === productPath, { timeout: 20000 });
  await rec.shot(page);
  await page.context().close();
});

await rec.tc('ST-AUTH-10', async () => {
  const page = rec.track(await newPage(browser));
  await openLogin(page);
  await fillLogin(page, { email: ACCOUNTS.owner.email, password: ACCOUNTS.owner.password + 'x' });
  await seeText(page, MSG.credentials);
  await rec.shot(page, { quick: true });
  await openLogin(page);
  await fillLogin(page, { email: `khong-ton-tai-${Date.now()}@thors.vn`, password: NEW_PASSWORD });
  await seeText(page, MSG.credentials);
  await openLogin(page);
  await page.getByLabel('Email').fill(ACCOUNTS.owner.email);
  await page.getByRole('button', { name: 'Đăng nhập', exact: true }).click();
  await seeText(page, MSG.enterPassword);
  check(pathOf(page) === '/login', `Không ở /login mà ở ${pathOf(page)}`);
  // Đăng nhập đúng để xóa chuỗi sai của Owner
  await uiLogin(page, ACCOUNTS.owner);
  await page.context().close();
});

// Admin khóa / mở khóa Customer B (bước chuẩn bị và dọn dẹp qua API của Admin)
const admin = rec.track(await newPage(browser));
await apiLogin(admin, ACCOUNTS.admin);
const findAccount = async (email) => {
  const res = await api(admin, 'GET', `/accounts?q=${encodeURIComponent(email)}`);
  const list = res.data?.items || res.data?.content || res.data || [];
  return list.find((a) => a.email?.toLowerCase() === email.toLowerCase());
};

await rec.tc('ST-AUTH-12', async () => {
  const target = await findAccount(ACCOUNTS.customerB.email);
  check(target, 'Admin không tìm thấy tài khoản Customer B');
  const cust = rec.track(await newPage(browser));
  await uiLogin(cust, ACCOUNTS.customerB);
  try {
    const locked = await api(admin, 'POST', `/accounts/${target.id}/lock`);
    check(locked.status < 300, `Admin không khóa được Customer B: ${locked.status} ${JSON.stringify(locked.data)}`);
    // Phiên đang mở bị đăng xuất: vào trang cần đăng nhập thì bị đưa về /login
    await cust.goto(`${BASE}/profile`);
    await cust.waitForURL('**/login**', { timeout: 15000 });
    await fillLogin(cust, ACCOUNTS.customerB);
    await seeText(cust, MSG.blocked);
    await rec.shot(cust, { quick: true });
    check(pathOf(cust) === '/login', `Tài khoản bị khóa vẫn vào được ${pathOf(cust)}`);
  } finally {
    const back = await api(admin, 'POST', `/accounts/${target.id}/unlock`);
    if (back.status >= 300) console.log(`!! Chưa mở khóa lại Customer B: ${back.status} ${JSON.stringify(back.data)}`);
  }
  await uiLogin(cust, ACCOUNTS.customerB);
  await cust.context().close();
});

// ---------------------------------------------------------------- Quên / đổi mật khẩu, đăng xuất
await rec.tc('ST-AUTH-22', async () => {
  const page = rec.track(await newPage(browser));
  await page.goto(`${BASE}/forgot-password`);
  await page.getByLabel('Email').fill(`khong-ton-tai-${Date.now()}@gmail.com`);
  await page.getByRole('button', { name: 'Gửi mã xác minh' }).click();
  await page.waitForURL('**/auth/verify**', { timeout: 20000 });
  await seeText(page, MSG.forgotGeneric);
  await page.context().close();
});

await rec.tc('ST-AUTH-23', async () => {
  const page = rec.track(await newPage(browser));
  const acc = ACCOUNTS.customerB;
  await uiLogin(page, acc);
  const change = async (current, next) => {
    await page.goto(`${BASE}/profile/password`);
    await page.getByLabel('Mật khẩu hiện tại').fill(current);
    await page.getByLabel('Mật khẩu mới', { exact: true }).fill(next);
    await page.getByLabel('Xác nhận mật khẩu').fill(next);
    await page.getByRole('button', { name: 'Cập nhật', exact: true }).click();
  };
  await change(acc.password + 'x', NEW_PASSWORD);
  await seeText(page, MSG.currentWrong);
  if (/^(?=.*\p{L})(?=.*\d)\S{8,64}$/u.test(acc.password)) {
    await change(acc.password, acc.password);
    await seeText(page, MSG.samePassword);
  }
  // Từ đây mật khẩu đã đổi: mọi bước nằm trong try để finally luôn trả mật khẩu cũ
  try {
    await change(acc.password, NEW_PASSWORD);
    // Câu báo chỉ hiện khoảng 3 giây: chờ ngay câu báo, không chờ URL trước
    await seeText(page, MSG.passwordUpdated, { timeout: 20000 }).catch((e) => {
      throw new Error(`Không thấy "${MSG.passwordUpdated}" (đang ở ${page.url()}): ${e.message.split('\n')[0]}`);
    });
    await rec.shot(page, { quick: true });
    check(pathOf(page) === '/login', `Sau khi đổi mật khẩu không về /login mà ở ${page.url()}`);
    await fillLogin(page, acc);
    await seeText(page, MSG.credentials);
    await openLogin(page);
    await fillLogin(page, { email: acc.email, password: NEW_PASSWORD });
    await page.waitForURL((u) => !u.pathname.startsWith('/login'), { timeout: 20000 });
  } finally {
    // Trả mật khẩu cũ cho Customer B
    await apiLogin(page, { email: acc.email, password: NEW_PASSWORD }).catch(() => {});
    const back = await api(page, 'POST', '/auth/change-password', {
      currentPassword: NEW_PASSWORD,
      password: acc.password,
      confirmPassword: acc.password
    });
    if (back.status >= 300) console.log(`!! Chưa trả mật khẩu cũ cho Customer B (mật khẩu hiện tại: ${NEW_PASSWORD}): ${back.status} ${JSON.stringify(back.data)}`);
  }
  await page.context().close();
});

await rec.tc('ST-AUTH-24', async () => {
  const page = rec.track(await newPage(browser));
  await uiLogin(page, ACCOUNTS.owner);
  await page.goto(`${BASE}/warehouse/inventory`);
  await seeText(page, 'Tồn kho');
  await logout(page);
  await page.waitForURL((u) => !u.pathname.startsWith('/warehouse'), { timeout: 15000 });
  await page.goBack();
  await settle(page);
  check(!pathOf(page).startsWith('/warehouse'), `Bấm Back vẫn mở lại ${pathOf(page)}`);
  await page.goto(`${BASE}/warehouse/inventory`);
  await page.waitForURL((u) => u.pathname === '/login' && u.searchParams.get('returnTo') === '/warehouse/inventory', { timeout: 15000 });
  await page.context().close();
});

await rec.tc('ST-AUTH-25', async () => {
  const page = rec.track(await newPage(browser));
  await page.goto(`${BASE}/warehouse/locations`);
  await page.waitForURL((u) => u.pathname === '/login' && u.searchParams.get('returnTo') === '/warehouse/locations', { timeout: 15000 });
  await fillLogin(page, ACCOUNTS.owner);
  await page.waitForURL('**/workspace', { timeout: 20000 });
  await page.goto(`${BASE}/warehouse/locations`);
  await seeText(page, 'Vị trí kho');
  await rec.shot(page);
  await page.context().close();
});

await rec.tc('ST-AUTH-26', async () => {
  const page = rec.track(await newPage(browser));
  await uiLogin(page, ACCOUNTS.customerA);
  for (const url of ['/warehouse/inventory', '/warehouse/orders']) {
    await page.goto(`${BASE}${url}`);
    await page.waitForURL((u) => u.pathname === '/', { timeout: 15000 });
  }
  check((await page.getByText('Kho hàng', { exact: true }).count()) === 0, 'Menu khách hàng có mục Kho hàng');
  await page.context().close();
});

// ST-AUTH-11 chạy cuối: khóa đăng nhập Customer B 15 phút
await rec.tc('ST-AUTH-11', async () => {
  const page = rec.track(await newPage(browser));
  const acc = ACCOUNTS.customerB;
  for (let i = 0; i < WRONG_LIMIT; i++) {
    await openLogin(page);
    await fillLogin(page, { email: acc.email, password: acc.password + 'x' });
    await seeText(page, MSG.credentials);
  }
  await openLogin(page);
  await fillLogin(page, acc);
  await seeText(page, MSG.cooldown);
  await rec.shot(page, { quick: true });
  check(pathOf(page) === '/login', `Đang khóa mà vẫn vào được ${pathOf(page)}`);
  if (process.env.ST_SKIP_WAIT) throw new Error('PARTIAL: bỏ bước chờ hết 15 phút (ST_SKIP_WAIT=1)');
  await sleep(COOLDOWN_MS + 30000);
  await uiLogin(page, acc);
  check(pathOf(page) !== '/login', 'Sau 15 phút vẫn chưa đăng nhập được');
  await page.context().close();
});

for (const [id, reason] of Object.entries(MANUAL)) rec.skip(id, 'Manual', reason);
await admin.context().close();
rec.save();
await browser.close();
