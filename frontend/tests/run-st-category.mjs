// System test (end-to-end) tab "PR-Category" của Report-5.3: giao diện thật + backend + database thật.
// Chạy: node tests/run-st-category.mjs   (cần Vite dev server ở ST_BASE_URL và backend đang chạy)
// Chạy lại vài case: ST_ONLY=ST-CAT-07,ST-CAT-08 (các case dùng tiếp dữ liệu của nhau, nên đặt thêm ST_KEEP=1 ở lần chạy trước).
// Dọn dẹp: danh mục không có API xóa nên cuối bài được ngưng hoạt động và đổi tên "... cũ <mã>"; sản phẩm test được xóa.
import { ACCOUNTS, BASE, api, check, launch, newPage, recorder, seeText, settle, sleep, uiLogin, waitFor } from './st-lib.mjs';

const ROOT = 'Áo khoác ST';
const MEN = 'Áo khoác ST nam';
const WOMEN = 'Áo khoác ST nữ';
const PANTS = 'Quần ST';
const DESC = 'Áo khoác test ST';
const BOMBER = 'Áo bomber ST';
const DIRECT = ['Áo gió ST', 'Áo dạ ST'];

const rec = recorder('category');
const browser = await launch();
const owner = rec.track(await newPage(browser));

// ---------------------------------------------------------------- dữ liệu (chuẩn bị / dọn dẹp qua API)
const categories = async () => (await api(owner, 'GET', '/categories')).data;
const byName = async (name) => (await categories()).find((c) => c.categoryName === name);

async function createProduct(categoryName, productName) {
  const category = await byName(categoryName);
  check(category, `Chưa có danh mục "${categoryName}" để gắn sản phẩm test`);
  const res = await api(owner, 'POST', '/products', {
    categoryId: category.categoryId,
    productName,
    variants: [{ size: 'M', color: 'Đen', price: 250000 }],
    onlineSalesEnabled: true
  });
  check(res.status < 300, `Tạo sản phẩm test "${productName}" lỗi: ${res.status} ${JSON.stringify(res.data)}`);
}

async function testProducts() {
  const res = await api(owner, 'GET', '/products');
  const list = Array.isArray(res.data) ? res.data : res.data?.items ?? res.data?.content ?? [];
  return list.filter((p) => [BOMBER, ...DIRECT].includes(p.productName ?? p.name));
}

async function cleanup() {
  for (const p of await testProducts()) {
    const res = await api(owner, 'DELETE', `/products/${p.productId ?? p.id}`);
    if (res.status >= 300) console.log(`   không xóa được sản phẩm ${p.productName}: ${JSON.stringify(res.data)}`);
  }
  const stamp = Date.now().toString(36);
  // Con trước, cha sau (backend chặn ngưng cha còn con đang hoạt động)
  for (const name of [MEN, WOMEN, PANTS, ROOT]) {
    const c = await byName(name);
    if (!c) continue;
    if (c.status === 'ACTIVE') await api(owner, 'PATCH', `/categories/${c.categoryId}/status`, { status: 'INACTIVE' });
    const res = await api(owner, 'PUT', `/categories/${c.categoryId}`, {
      categoryName: `${name} cũ ${stamp}`,
      description: c.description || '',
      parentId: c.parentId ?? '',
      targetGroup: c.targetGroup || '',
      icon: c.icon || ''
    });
    if (res.status >= 300) console.log(`   không đổi tên được "${name}": ${JSON.stringify(res.data)}`);
  }
}

// ---------------------------------------------------------------- thao tác giao diện
const dialog = () => owner.getByRole('dialog').last();
const row = (name) => owner.locator(`tr[aria-label="Xem chi tiết danh mục ${name}"]`);
const searchBox = () => owner.getByPlaceholder('Tìm theo tên danh mục hoặc mô tả...');
const nameInput = () => dialog().getByPlaceholder(/^Nhập tên danh mục/);
const descInput = () => dialog().getByPlaceholder(/^Mô tả tóm tắt/);
const addButton = () => owner.getByRole('button', { name: 'Thêm danh mục', exact: true });
const card = (label) => owner.locator(`[aria-label^="${label}: "]`);
const cardCount = async (label) => Number((await card(label).getAttribute('aria-label')).match(/: (\d+)/)[1]);

async function menuGo(group, item) {
  const link = owner.getByRole('link', { name: item, exact: true });
  if (!(await link.first().isVisible().catch(() => false))) await owner.getByText(group, { exact: true }).first().click();
  await link.first().click();
  await settle(owner);
}

async function openCategories() {
  await owner.goto(`${BASE}/categories`);
  await settle(owner);
  await addButton().waitFor();
}

/** Đưa dòng danh mục ra màn hình (mở danh mục cha nếu cần). */
async function reveal(name, parent) {
  await row(parent ?? name).first().waitFor();
  if (parent && !(await row(name).isVisible())) await row(parent).locator('td').nth(1).click();
  await row(name).waitFor();
  return row(name);
}

async function rowMenu(name, item, parent) {
  const r = await reveal(name, parent);
  await r.getByRole('button', { name: 'Tùy chọn khác' }).click();
  await owner.getByRole('menuitem', { name: item, exact: true }).click();
}

async function pickTarget(label) {
  await dialog().getByRole('combobox').click();
  await owner.getByRole('option', { name: label, exact: true }).click();
}

async function seeMessage(text) {
  await seeText(owner, text);
}

const submitCreate = () => dialog().getByRole('button', { name: 'Tạo danh mục' }).click();

async function createRoot(name, description = '') {
  await addButton().click();
  await nameInput().fill(name);
  if (description) await descInput().fill(description);
  await submitCreate();
}

async function expectStatus(name, text, parent) {
  const r = await reveal(name, parent);
  await r.locator('td').nth(4).getByText(text, { exact: true }).waitFor();
}

async function deactivate(name, parent) {
  await rowMenu(name, 'Ngưng hoạt động', parent);
  await dialog().getByRole('button', { name: 'Ngưng hoạt động', exact: true }).click();
  await seeMessage(`Đã ngưng hoạt động danh mục "${name}".`);
  await settle(owner);
}

/** Khách (chưa đăng nhập) tìm sản phẩm trên gian hàng Online. */
async function shopHas(productName) {
  const guest = rec.track(await newPage(browser));
  await guest.goto(`${BASE}/`);
  await settle(guest);
  const box = guest.getByPlaceholder('Tìm tên sản phẩm').first();
  await box.fill(productName);
  await box.press('Enter');
  await settle(guest, 2000);
  const found = (await guest.locator('main, body').getByRole('heading', { name: productName }).count()) > 0
    || (await guest.locator(`img[alt="${productName}"]`).count()) > 0
    || (await guest.getByText(productName, { exact: true }).count()) > 0;
  await guest.context().close();
  return found;
}

// ---------------------------------------------------------------- chạy
await uiLogin(owner, ACCOUNTS.owner);
if (!process.env.ST_ONLY) await cleanup();

await rec.tc('ST-CAT-01', async () => {
  await owner.goto(`${BASE}/workspace`);
  await settle(owner);
  await menuGo('Sản phẩm', 'Danh mục');
  await owner.getByRole('heading', { name: 'Danh mục sản phẩm' }).waitFor();
  for (const label of ['Tất cả danh mục', 'Đang hoạt động', 'Đã ngưng']) await card(label).waitFor();
  const heads = (await owner.locator('thead th').allInnerTexts()).map((t) => t.trim().toUpperCase());
  const want = ['STT', 'TÊN DANH MỤC', 'ĐỐI TƯỢNG', 'SỐ SẢN PHẨM', 'TRẠNG THÁI', 'THAO TÁC'];
  check(JSON.stringify(heads) === JSON.stringify(want), `Cột bảng khác sheet: ${heads.join(', ')}`);
  const list = await categories();
  const roots = list.filter((c) => !c.parentId);
  const shownRoots = await owner.locator('tbody tr').count();
  check(shownRoots === Math.min(5, roots.length), `Trang đầu có ${shownRoots} danh mục gốc, mong đợi ${Math.min(5, roots.length)}`);

  // Bước 3: mở một danh mục gốc có con
  const parent = roots.find((r) => list.some((c) => c.parentId === r.categoryId));
  check(parent, 'Không có danh mục gốc nào có danh mục con (thiếu điều kiện trước)');
  const child = list.find((c) => c.parentId === parent.categoryId);
  while (!(await row(parent.categoryName).count())) {
    await owner.getByRole('button', { name: 'Trang sau' }).click();
    await sleep(500);
  }
  await row(parent.categoryName).locator('td').nth(1).click();
  await row(child.categoryName).waitFor();
  const indent = async (name) => (await row(name).locator('td').nth(1).locator('p').first().boundingBox()).x;
  check((await indent(child.categoryName)) > (await indent(parent.categoryName)), 'Danh mục con không thụt vào dưới danh mục cha');

  // Bước 4: hộp thoại chi tiết
  await row(parent.categoryName).locator('td').nth(4).click();
  await dialog().getByText('Chi tiết danh mục').waitFor();
  for (const label of ['TÊN DANH MỤC', 'MÔ TẢ', 'DANH MỤC CHA', 'ĐỐI TƯỢNG', 'DANH MỤC CON', 'SỐ LƯỢNG SẢN PHẨM THUỘC DANH MỤC', 'TRẠNG THÁI']) {
    await dialog().getByText(label, { exact: true }).waitFor();
  }
  await dialog().getByText(/^\d+ sản phẩm$/).waitFor();
  await dialog().getByRole('button', { name: 'Đóng', exact: true }).waitFor();
  await dialog().getByRole('button', { name: 'Chỉnh sửa danh mục', exact: true }).waitFor();
  await dialog().getByRole('button', { name: 'Đóng', exact: true }).click();
});

await rec.tc('ST-CAT-02', async () => {
  await openCategories();
  const before = await cardCount('Tất cả danh mục');
  await addButton().click();
  await dialog().getByText('Thêm danh mục mới').waitFor();
  await nameInput().fill(ROOT);
  await dialog().getByRole('button', { name: 'Danh mục cha: Không có (danh mục gốc)' }).waitFor();
  await dialog().getByRole('combobox').getByText('Không áp dụng').waitFor();
  await descInput().fill(DESC);
  await submitCreate();
  await seeMessage('Tạo danh mục mới thành công.');
  await settle(owner);
  await expectStatus(ROOT, 'Hoạt động');
  check((await cardCount('Tất cả danh mục')) === before + 1, 'Số trên thẻ "Tất cả danh mục" không tăng 1');
});

await rec.tc('ST-CAT-03', async () => {
  await openCategories();
  const before = (await categories()).length;
  await addButton().click();
  await submitCreate();
  await sleep(500);
  const missing = await nameInput().evaluate((el) => el.validity.valueMissing);
  check(missing && (await dialog().isVisible()), 'Ô tên trống không bị trình duyệt chặn');
  await nameInput().fill('    ');
  await submitCreate();
  await dialog().getByText('Vui lòng nhập tên danh mục.').waitFor();
  await nameInput().fill('');
  await nameInput().focus();
  await owner.keyboard.insertText('a'.repeat(120));
  check((await nameInput().inputValue()).length === 100, `Ô tên giữ ${(await nameInput().inputValue()).length} ký tự, mong đợi 100`);
  await descInput().focus();
  await owner.keyboard.insertText('b'.repeat(300));
  check((await descInput().inputValue()).length === 255, `Ô mô tả giữ ${(await descInput().inputValue()).length} ký tự, mong đợi 255`);
  await pickTarget('+ Khác (nhập tên mới)…');
  const custom = dialog().getByPlaceholder('Nhập đối tượng mới, ví dụ: Bé gái');
  await custom.focus();
  await owner.keyboard.insertText('c'.repeat(40));
  check((await custom.inputValue()).length === 30, `Ô đối tượng giữ ${(await custom.inputValue()).length} ký tự, mong đợi 30`);
  await dialog().getByText('Tối đa 30 ký tự. Lưu danh mục xong, đối tượng này có trong mục "Đã lưu" để lần sau chọn lại.').waitFor();
  await dialog().getByRole('button', { name: 'Hủy', exact: true }).click();
  check((await categories()).length === before, 'Có danh mục được tạo dù dữ liệu không hợp lệ');
});

await rec.tc('ST-CAT-04', async () => {
  await openCategories();
  await createRoot(ROOT);
  await dialog()
    .getByText(`Danh mục "${ROOT}" đã tồn tại. Muốn chia theo Nam / Nữ / Trẻ em, hãy chọn "${ROOT}" làm danh mục cha và đặt tên riêng, ví dụ "${ROOT} trẻ em".`)
    .waitFor();
  await dialog().getByRole('button', { name: 'Hủy', exact: true }).click();
  await createRoot(PANTS);
  await seeMessage('Tạo danh mục mới thành công.');
  await settle(owner);
  await (await reveal(PANTS)).getByRole('button', { name: 'Chỉnh sửa danh mục' }).click();
  await nameInput().fill(ROOT);
  await dialog().getByRole('button', { name: 'Lưu thay đổi' }).click();
  await dialog().getByText('Tên danh mục đã tồn tại.').waitFor();
  await dialog().getByRole('button', { name: 'Hủy', exact: true }).click();
  check(await byName(PANTS), '"Quần ST" không giữ được tên cũ');
});

// Điều kiện trước của ST-CAT-11: 2 sản phẩm gắn thẳng vào "Áo khoác ST" khi chưa có danh mục con
if (!process.env.ST_ONLY) {
  try {
    for (const name of DIRECT) await createProduct(ROOT, name);
  } catch (e) {
    console.log(`   chuẩn bị sản phẩm trực tiếp lỗi: ${e.message}`);
  }
}

await rec.tc('ST-CAT-05', async () => {
  await openCategories();
  for (const [target, name] of [['Nam', MEN], ['Nữ', WOMEN]]) {
    await rowMenu(ROOT, 'Thêm danh mục con');
    await dialog().getByText('Thêm danh mục mới').waitFor();
    await dialog().getByRole('button', { name: `Danh mục cha: ${ROOT}` }).waitFor();
    await pickTarget(target);
    check((await nameInput().inputValue()) === name, `Tên gợi ý là "${await nameInput().inputValue()}", mong đợi "${name}"`);
    await submitCreate();
    await seeMessage(`Đã thêm danh mục con "${name}" vào "${ROOT}".`);
    await settle(owner);
    await row(name).waitFor();
  }
});

await rec.tc('ST-CAT-06', async () => {
  await openCategories();
  await (await reveal(ROOT)).getByRole('button', { name: 'Chỉnh sửa danh mục' }).click();
  await dialog().getByText('Chỉnh sửa danh mục').waitFor();
  check((await nameInput().inputValue()) === ROOT, 'Ô tên không có giá trị hiện tại');
  await dialog().getByRole('button', { name: /^Danh mục cha:/ }).click();
  const tree = owner.locator('.MuiPopover-paper').last();
  await tree.waitFor();
  const offered = (await tree.getByRole('button').allInnerTexts()).map((t) => t.trim());
  for (const name of [ROOT, MEN, WOMEN]) check(!offered.includes(name), `"${name}" vẫn có trong ô Danh mục cha`);
  check(!offered.some((t) => t.includes('(Đã ngưng)')), 'Ô Danh mục cha có danh mục đã ngưng');
  await owner.keyboard.press('Escape');
  await descInput().fill('Áo khoác thu đông ST');
  await dialog().getByRole('button', { name: 'Lưu thay đổi' }).click();
  await seeMessage('Cập nhật danh mục thành công.');
  await settle(owner);
  await row(ROOT).locator('td').nth(4).click();
  await dialog().getByText('Áo khoác thu đông ST', { exact: true }).waitFor();
  await dialog().getByRole('button', { name: 'Đóng', exact: true }).click();
});

await rec.tc('ST-CAT-07', async () => {
  await openCategories();
  const names = async () => (await owner.locator('tbody tr[aria-label]').evaluateAll((rs) => rs.map((r) => r.getAttribute('aria-label').replace('Xem chi tiết danh mục ', '')))).sort();
  await searchBox().fill(ROOT);
  await sleep(600);
  const list = await categories();
  const hit = list.filter((c) => `${c.categoryName}\n${c.description || ''}`.toLowerCase().includes(ROOT.toLowerCase()));
  const shown = await names();
  check([ROOT, MEN, WOMEN].every((n) => shown.includes(n)), `Thiếu danh mục khi tìm: ${shown.join(', ')}`);
  check(shown.every((n) => hit.some((c) => c.categoryName === n)), `Có danh mục không khớp từ khóa: ${shown.join(', ')}`);

  await searchBox().fill('');
  await card('Đã ngưng').click();
  await sleep(600);
  // Dòng cha chỉ để giữ cây được hiển thị mờ; các dòng khớp phải có nhãn "Đã ngưng"
  const badStatus = await owner.locator('tbody tr[aria-label]').evaluateAll((rs) =>
    rs.filter((r) => getComputedStyle(r.cells[0]).opacity === '1' && r.cells[4].innerText.trim() !== 'Đã ngưng').map((r) => r.getAttribute('aria-label'))
  );
  check(badStatus.length === 0, `Lọc "Đã ngưng" vẫn hiện: ${badStatus.join(', ')}`);
  check((await owner.locator('tbody tr[aria-label]').count()) > 0 || !list.some((c) => c.status === 'INACTIVE'), 'Lọc "Đã ngưng" không hiện dòng nào');

  await card('Tất cả danh mục').click();
  await owner.getByText('Tất cả đối tượng', { exact: true }).click();
  await owner.getByRole('option', { name: 'Nữ', exact: true }).click();
  await sleep(600);
  const badTarget = await owner.locator('tbody tr[aria-label]').evaluateAll((rs) =>
    rs.filter((r) => getComputedStyle(r.cells[0]).opacity === '1' && r.cells[2].innerText.trim() !== 'Nữ').map((r) => r.getAttribute('aria-label'))
  );
  check(badTarget.length === 0, `Lọc đối tượng "Nữ" vẫn hiện: ${badTarget.join(', ')}`);
  await row(WOMEN).waitFor();

  await owner.getByRole('combobox').filter({ hasText: 'Nữ' }).click();
  await owner.getByRole('option', { name: 'Tất cả đối tượng', exact: true }).click();
  await searchBox().fill('ZZZ ST 404');
  await seeMessage('Không tìm thấy danh mục phù hợp.');
  await seeMessage('Hãy thử tìm kiếm với từ khóa khác hoặc thêm danh mục mới.');
});

await rec.tc('ST-CAT-08', async () => {
  await openCategories();
  await rowMenu(ROOT, 'Ngưng hoạt động');
  await dialog().getByText('Xác nhận đổi trạng thái').waitFor();
  await dialog().getByText('Chưa thể ngưng hoạt động').waitFor();
  await dialog().getByText('Danh mục này còn 2 danh mục con đang hoạt động. Hãy ngưng các danh mục con trước.').waitFor();
  check(await dialog().getByRole('button', { name: 'Ngưng hoạt động', exact: true }).isDisabled(), 'Nút "Ngưng hoạt động" không bị khóa');
  await dialog().getByRole('button', { name: 'Đóng', exact: true }).click();
  await expectStatus(ROOT, 'Hoạt động');
});

await rec.tc('ST-CAT-09', async () => {
  if (!(await testProducts()).some((p) => (p.productName ?? p.name) === BOMBER)) await createProduct(MEN, BOMBER);
  check(await shopHas(BOMBER), `Trước khi ngưng, gian hàng không tìm thấy "${BOMBER}"`);
  await openCategories();
  await rowMenu(MEN, 'Ngưng hoạt động', ROOT);
  for (const text of [
    'Ảnh hưởng đến bán hàng',
    'Danh mục này đang có 1 sản phẩm. Khi ngưng hoạt động:',
    'Các sản phẩm này sẽ bị ẩn khỏi gian hàng Online ngay lập tức.',
    'Không chọn được danh mục này khi thêm sản phẩm hoặc chuyển sản phẩm sang.',
    'Sản phẩm không bị xóa; kích hoạt lại danh mục thì hiện lại như cũ.'
  ]) {
    await dialog().getByText(text).first().waitFor();
  }
  await dialog().getByRole('button', { name: 'Ngưng hoạt động', exact: true }).click();
  await seeMessage(`Đã ngưng hoạt động danh mục "${MEN}".`);
  await settle(owner);
  await expectStatus(MEN, 'Đã ngưng', ROOT);
  check(!(await shopHas(BOMBER)), `"${BOMBER}" vẫn hiện trên gian hàng`);

  await menuGo('Sản phẩm', 'Danh sách sản phẩm');
  await owner.getByRole('button', { name: 'Thêm sản phẩm' }).first().click();
  await settle(owner);
  await owner.getByRole('button', { name: /^Danh mục sản phẩm:/ }).click();
  const tree = owner.locator('.MuiPopover-paper').last();
  await tree.getByRole('button', { name: `Xem danh mục con của ${ROOT}` }).click();
  const item = tree.getByRole('button', { name: `${MEN} (Đã ngưng)`, exact: true });
  if (await item.count()) {
    await item.click();
    await sleep(500);
  }
  check((await owner.getByRole('button', { name: `Danh mục sản phẩm: ${ROOT} › ${MEN}` }).count()) === 0, `Vẫn chọn được "${MEN}"`);
  await owner.keyboard.press('Escape');
});

await rec.tc('ST-CAT-10', async () => {
  await openCategories();
  await deactivate(WOMEN, ROOT);
  await deactivate(ROOT);
  await expectStatus(WOMEN, 'Đã ngưng', ROOT);
  await expectStatus(ROOT, 'Đã ngưng');

  await rowMenu(MEN, 'Kích hoạt lại', ROOT);
  await dialog().getByText('Chưa thể kích hoạt').waitFor();
  await dialog().getByText(`Danh mục cha "${ROOT}" đang ngưng hoạt động. Hãy kích hoạt danh mục cha trước.`).waitFor();
  check(await dialog().getByRole('button', { name: 'Kích hoạt', exact: true }).isDisabled(), 'Nút "Kích hoạt" không bị khóa');
  await dialog().getByRole('button', { name: 'Đóng', exact: true }).click();

  await rowMenu(ROOT, 'Kích hoạt lại');
  await dialog().getByRole('button', { name: 'Kích hoạt', exact: true }).click();
  await seeMessage(`Đã kích hoạt danh mục "${ROOT}".`);
  await settle(owner);

  await rowMenu(MEN, 'Kích hoạt lại', ROOT);
  await dialog().getByText('1 sản phẩm của danh mục sẽ hiện lại trên gian hàng Online và danh mục chọn được khi thêm sản phẩm.').waitFor();
  await dialog().getByRole('button', { name: 'Kích hoạt', exact: true }).click();
  await seeMessage(`Đã kích hoạt danh mục "${MEN}".`);
  check(await shopHas(BOMBER), `"${BOMBER}" chưa hiện lại trên gian hàng`);
});

/** Chọn danh mục nhận trong hộp thoại chuyển sản phẩm (cây: mở nhánh cha rồi bấm tên con). */
async function pickDestination(name) {
  await dialog().getByRole('button', { name: /^Danh mục nhận sản phẩm:/ }).click();
  const tree = owner.locator('.MuiPopover-paper').last();
  const item = tree.getByRole('button', { name, exact: true });
  if (name && !(await item.count())) await tree.getByRole('button', { name: `Xem danh mục con của ${ROOT}` }).click();
  await item.click();
}
const moveButton = (n) => dialog().getByRole('button', { name: `Chuyển ${n} sản phẩm` });
const productCount = async (name, parent) => Number((await (await reveal(name, parent)).locator('td').nth(3).innerText()).trim());

await rec.tc('ST-CAT-11', async () => {
  // Điều kiện trước: cả hai danh mục con đang hoạt động
  for (const name of [WOMEN, MEN]) {
    const c = await byName(name);
    if (c?.status !== 'ACTIVE') await api(owner, 'PATCH', `/categories/${c.categoryId}/status`, { status: 'ACTIVE' });
  }
  await openCategories();
  const menBefore = await productCount(MEN, ROOT);
  await rowMenu(ROOT, 'Chuyển sản phẩm sang danh mục con');
  await dialog().getByText('Chuyển sản phẩm sang danh mục khác').waitFor();
  await dialog().getByText('Đang có 2 sản phẩm gắn trực tiếp.').waitFor();
  const preset = await dialog().getByRole('button', { name: /^Danh mục nhận sản phẩm:/ }).getAttribute('aria-label');
  check(preset.includes(MEN) || preset.includes(WOMEN), `Danh mục đích không được chọn sẵn: ${preset}`);
  await dialog().getByText(DIRECT[0], { exact: true }).click();
  await dialog().getByText('Đã chọn 1/2 sản phẩm.').waitFor();
  await pickDestination(MEN);
  await dialog().getByText('Chỉ chọn được danh mục con lá đang hoạt động thuộc chính nhánh danh mục này.').waitFor();
  await moveButton(1).click();
  await seeMessage(`Đã chuyển 1 sản phẩm sang danh mục "${MEN}".`);
  await dialog().getByText('Đang có 1 sản phẩm gắn trực tiếp.').waitFor();
  await dialog().getByRole('button', { name: 'Hủy', exact: true }).click();
  await settle(owner);
  check((await productCount(MEN, ROOT)) === menBefore + 1, `Số sản phẩm của "${MEN}" không tăng 1`);

  await rowMenu(ROOT, 'Chuyển sản phẩm sang danh mục con');
  await dialog().getByText('Đã chọn 1/1 sản phẩm.').waitFor();
  await pickDestination(WOMEN);
  await moveButton(1).click();
  await seeMessage(`Đã chuyển 1 sản phẩm sang danh mục "${WOMEN}".`);
  await settle(owner);
  await (await reveal(ROOT)).getByRole('button', { name: 'Tùy chọn khác' }).click();
  await owner.getByRole('menuitem', { name: 'Thêm danh mục con' }).waitFor();
  check((await owner.getByRole('menuitem', { name: 'Chuyển sản phẩm sang danh mục con' }).count()) === 0, 'Mục "Chuyển sản phẩm sang danh mục con" vẫn còn');
  await owner.keyboard.press('Escape');
});

await rec.tc('ST-CAT-12', async () => {
  // Điều kiện trước: danh mục cha còn ít nhất 1 sản phẩm gắn trực tiếp (chuyển ngược 2 sản phẩm test về cha)
  const root = await byName(ROOT);
  for (const [from, product] of [[MEN, DIRECT[0]], [WOMEN, DIRECT[1]]]) {
    const source = await byName(from);
    const found = (await api(owner, 'GET', `/categories/${source.categoryId}/direct-products`)).data.find((p) => p.productName === product);
    if (found) {
      const res = await api(owner, 'POST', `/categories/${source.categoryId}/transfer-products`, {
        targetCategoryId: root.categoryId,
        productIds: [found.productId],
        allowOutsideBranch: true
      });
      check(res.status < 300, `Chuẩn bị lỗi: ${JSON.stringify(res.data)}`);
    }
  }
  await openCategories();
  await rowMenu(ROOT, 'Chuyển sản phẩm sang danh mục con');
  await dialog().getByText(/^Đang có [1-9]\d* sản phẩm gắn trực tiếp\.$/).waitFor();
  const selectAll = dialog().getByRole('button', { name: /^(Chọn tất cả|Bỏ chọn tất cả)/ });
  if ((await selectAll.innerText()).startsWith('Chọn tất cả')) await selectAll.click();
  await dialog().getByRole('button', { name: 'Bỏ chọn tất cả' }).click();
  check(await moveButton(0).isDisabled(), 'Nút "Chuyển 0 sản phẩm" không bị khóa');
  await dialog().getByText(DIRECT[0], { exact: true }).or(dialog().getByText(DIRECT[1], { exact: true })).first().click();
  await dialog().getByRole('button', { name: /^Danh mục nhận sản phẩm:/ }).click();
  await owner.locator('.MuiPopover-paper').last().getByRole('button', { name: 'Chọn danh mục con (danh mục lá)' }).click();
  check(await moveButton(1).isDisabled(), 'Nút chuyển không bị khóa khi chưa chọn danh mục đích');
  await dialog().getByRole('button', { name: 'Hủy', exact: true }).click();
});

if (!process.env.ST_KEEP) await cleanup();
rec.save();
await browser.close();
