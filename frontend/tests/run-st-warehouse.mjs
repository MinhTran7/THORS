// System test (end-to-end) các tab Kho của Report-5.3 (WH-Receiving, WH-SupplierReturn, WH-Stock, WH-Location):
// giao diện thật + backend + database chung thật. Chạy: node tests/run-st-warehouse.mjs
// Tài khoản lấy từ tests/.env.system (không commit).
//
// Dữ liệu test đều mang chữ "ST" để không lẫn với dữ liệu thật: nhà cung cấp "Xưởng May ST", sản phẩm "Áo thun ST"
// (Đen M, Đen L), kệ "ST-A" (tầng ST-A1, ST-A2). Bước chuẩn bị tạo chúng nếu chưa có (qua API của Owner).
// Phiếu kho, công nợ và lịch sử tồn không xóa được; cuối lượt chạy, hàng ST còn trong kho được kiểm kê về 0
// để không làm sai tồn kho / lợi nhuận thật.
// Tab WH-Defect (ST-WH-51..57): trang Xử lý hàng lỗi đã bỏ khỏi hệ thống, ghi N/A.
import { randomUUID } from 'node:crypto';
import { existsSync, readFileSync, writeFileSync } from 'node:fs';
import path from 'node:path';
import { ACCOUNTS, BASE, OUT, api, apiLogin, check, launch, newPage, recorder, seeText, settle, uiLogin } from './st-lib.mjs';
import { withEvidence } from './st-evidence.mjs';

const rec = withEvidence(recorder('warehouse'), 'warehouse');
const browser = await launch();

// ---------------------------------------------------------------- Dữ liệu test
const SUPPLIER = 'Xưởng May ST';
const PRODUCT = 'Áo thun ST';
const COLOR = 'Đen';
const SIZE_M = 'M';
const SIZE_L = 'L';
const SALE_PRICE = 150000;
const UNIT_COST = 80000;
const RACK = 'ST-A';
const TEST_RACK_PREFIX = 'ST-'; // kệ test (ST-A, ST-B) không tính khi tìm chỗ trống cho kệ test
const TIER_NAMES = ['ST-A1', 'ST-A2'];
const RACK_STEP = 214; // khoảng cách ngang giữa hai kệ cạnh nhau trên sơ đồ (rộng kệ + 24 px)
const ITEM_M = `${PRODUCT} · ${COLOR} · ${SIZE_M}`;
const ITEM_L = `${PRODUCT} · ${COLOR} · ${SIZE_L}`;

// Câu báo của giao diện / backend (giống hệt code)
const MSG = {
  poDraft: 'Đã lưu phiếu đặt nháp.',
  poConfirmed: 'Đã lưu và xác nhận phiếu đặt hàng. Khi hàng về, lập phiếu nhập từ phiếu đặt này.',
  statusChanged: 'Đã cập nhật trạng thái phiếu.',
  chooseSupplier: 'Chọn nhà cung cấp để bắt đầu thêm hàng.',
  enterQty: 'Nhập số lượng',
  sentToOwner: 'Đã gửi chủ cửa hàng xác nhận.',
  receiptConfirmed: 'Đã xác nhận phiếu nhập, chờ in tem và quét kiểm hàng.',
  forbidden: 'Bạn không có quyền thực hiện thao tác kho này.'
};

// Database chung ở cloud trả lời chậm: chờ câu báo tối đa 45 giây
const WAIT_MS = 45000;
const saw = (page, text) => seeText(page, text, { timeout: WAIT_MS });
const pathOf = (page) => new URL(page.url()).pathname;
const money = (n) => `${Number(n).toLocaleString('vi-VN')} ₫`;
const docCode = (prefix, id) => `${prefix}${String(id).padStart(5, '0')}`;

/** Gọi API, lỗi thì ném (dùng cho bước chuẩn bị / kiểm tra kết quả). */
async function must(page, method, url, body) {
  const res = await api(page, method, url, body);
  if (res.status >= 300) throw new Error(`${method} ${url} → ${res.status} ${JSON.stringify(res.data)}`);
  return res.data;
}
/** Gọi API mong lỗi: trả { status, code, message }. */
async function fails(page, method, url, body) {
  const res = await api(page, method, url, body);
  check(res.status >= 400, `${method} ${url} không bị chặn (${res.status})`);
  return { status: res.status, code: res.data?.code, message: res.data?.message };
}

// ---------------------------------------------------------------- Chuẩn bị
const owner = rec.track(await newPage(browser));
await uiLogin(owner, ACCOUNTS.owner);
const family = rec.track(await newPage(browser));
await uiLogin(family, ACCOUNTS.family);

const snapshot = () => must(owner, 'GET', '/warehouse/snapshot');
const findVariant = async (size) =>
  (await snapshot()).variants.find((v) => v.product_name === PRODUCT && v.color === COLOR && v.size === size);

async function prepare() {
  if (!(await findVariant(SIZE_M)) || !(await findVariant(SIZE_L))) {
    const categories = await must(owner, 'GET', '/categories');
    const parents = new Set(categories.map((c) => c.parentId).filter((x) => x != null));
    const leaves = categories.filter((c) => (!c.status || c.status === 'ACTIVE') && !parents.has(c.categoryId));
    const leaf = leaves.find((c) => /áo thun/i.test(c.categoryName)) || leaves[0];
    check(leaf, 'Không có danh mục con nào để tạo sản phẩm test');
    await must(owner, 'POST', '/warehouse/catalog/products', {
      categoryId: leaf.categoryId,
      productName: PRODUCT,
      variants: [SIZE_M, SIZE_L].map((size) => ({ color: COLOR, size, salePrice: SALE_PRICE })),
      allowSimilar: true
    });
  }
  const ids = [(await findVariant(SIZE_M)).detail_id, (await findVariant(SIZE_L)).detail_id];
  await must(owner, 'POST', '/warehouse/barcodes/generate', { detailIds: ids });
  let snap = await snapshot();
  let rack = snap.racks.find((r) => r.rack_code === RACK && r.is_active);
  // Kệ test nằm ở mép phải sơ đồ (bên phải kệ xa nhất, cùng hàng trên cùng), không chen vào giữa các kệ thật
  const others = snap.racks.filter((r) => r.is_active && !r.rack_code.startsWith(TEST_RACK_PREFIX));
  const spot = {
    code: RACK,
    zone: '',
    x: Math.max(...others.map((r) => Number(r.coordinate_x))) + RACK_STEP,
    y: Math.min(...others.map((r) => Number(r.coordinate_y))),
    active: true
  };
  if (!rack) await must(owner, 'POST', '/warehouse/racks', spot);
  else if (Number(rack.coordinate_x) !== spot.x || Number(rack.coordinate_y) !== spot.y) await must(owner, 'PUT', `/warehouse/racks/${rack.rack_id}`, spot);
  snap = await snapshot();
  rack = snap.racks.find((r) => r.rack_code === RACK && r.is_active);
  for (const [i, name] of TIER_NAMES.entries()) {
    if (!snap.tiers.some((t) => t.rack_id === rack.rack_id && t.is_active && t.level_name === name))
      await must(owner, 'POST', `/warehouse/racks/${rack.rack_id}/tiers`, { number: i + 1, status: 'AVAILABLE', active: true, name });
  }
  snap = await snapshot();
  const tiers = TIER_NAMES.map((name) => snap.tiers.find((t) => t.rack_id === rack.rack_id && t.level_name === name));
  const vM = snap.variants.find((v) => v.detail_id === ids[0]);
  const vL = snap.variants.find((v) => v.detail_id === ids[1]);
  return { rack, tiers, vM, vL };
}
const data = await prepare();
const M = data.vM.detail_id;
const L = data.vL.detail_id;
console.log(`Chuẩn bị xong: ${ITEM_M} (${data.vM.barcode}), ${ITEM_L} (${data.vL.barcode}), kệ ${RACK}`);

/** Một dòng tồn kho của biến thể (API trang Tồn kho). */
async function stockOf(detailId) {
  const res = await must(owner, 'GET', `/warehouse/inventory/${detailId}`);
  return {
    stock: Number(res.stock_quantity),
    incoming: Number(res.incoming_quantity ?? (res.incoming || []).reduce((n, o) => n + Number(o.remaining), 0)),
    raw: res
  };
}
const orderOf = (id) => must(owner, 'GET', `/warehouse/orders/${id}`);
const documents = () => must(owner, 'GET', '/warehouse/documents');
const lastDoc = async (type, page = owner) =>
  (await must(page, 'GET', '/warehouse/documents')).filter((d) => d.receipt_type === type).sort((a, b) => b.receipt_id - a.receipt_id)[0];

// ---------------------------------------------------------------- Giao diện: phiếu đặt hàng
const qtyBox = (page, label) => page.getByRole('dialog').getByLabel(`Số lượng ${label}`, { exact: true });
async function openPoForm(page) {
  await page.goto(`${BASE}/warehouse/orders`);
  await settle(page);
  await page.getByRole('button', { name: 'Tạo phiếu đặt hàng' }).click();
  await page.getByRole('dialog').getByText('1. Nhà cung cấp').waitFor();
}
async function chooseSupplier(page, name) {
  const box = page.getByPlaceholder('Gõ tên để chọn nhà cung cấp đã có, hoặc nhập tên mới');
  await box.fill(name);
  await box.press('Tab');
  await page.getByText(`Nhà cung cấp trên phiếu: ${name}`).waitFor();
}
/** Tích chọn hàng ở bảng "Tất cả sản phẩm" rồi điền số lượng / đơn giá ở bảng hàng trên phiếu. */
async function addLines(page, lines) {
  await page.getByRole('button', { name: 'Tất cả sản phẩm (mọi nhà cung cấp)' }).click();
  await page.getByLabel('Tìm hàng để đặt').fill(PRODUCT);
  for (const { label, qty, price } of lines) {
    await page.getByLabel(`Chọn ${label}`, { exact: true }).check();
    await page.getByLabel(`Số lượng ${label}`, { exact: true }).fill(String(qty));
    await page.getByLabel(`Đơn giá nhập ${label}`, { exact: true }).fill(String(price));
  }
}
/** Mở chi tiết phiếu đặt trên trang Đơn đặt hàng. */
async function openOrder(page, id) {
  await page.goto(`${BASE}/warehouse/orders?id=${id}`);
  await page.getByRole('dialog').getByText(`${docCode('PD', id)} · Phiếu đặt hàng`).waitFor();
}
/** Bấm nút thao tác ở chân hộp thoại, rồi xác nhận ở hộp thoại hỏi lại (nhập lý do nếu có). */
async function act(page, button, { reason, confirm } = {}) {
  await page.getByRole('dialog').last().getByRole('button', { name: button, exact: true }).click();
  const ask = page.getByRole('dialog').last();
  if (reason !== undefined) await ask.getByRole('textbox').last().fill(reason);
  await ask.getByRole('button', { name: confirm || 'Xác nhận', exact: true }).click();
}

// id phiếu dùng chung giữa các case. Chạy lại một phần (ST_ONLY=...) thì đọc lại id của lượt trước, khỏi tạo phiếu mới.
const STATE_FILE = path.join(OUT, 'warehouse-state.json');
const state = process.env.ST_ONLY && existsSync(STATE_FILE) ? JSON.parse(readFileSync(STATE_FILE, 'utf8')) : {};
const keep = () => writeFileSync(STATE_FILE, JSON.stringify(state));

// ================================================================ WH-Receiving
await rec.tc('ST-WH-01', async () => {
  const before = await stockOf(M);
  await openPoForm(owner);
  await chooseSupplier(owner, SUPPLIER);
  await addLines(owner, [
    { label: ITEM_M, qty: 20, price: UNIT_COST },
    { label: ITEM_L, qty: 10, price: UNIT_COST }
  ]);
  await owner.getByText(`Tổng tiền đặt: ${money(30 * UNIT_COST)}`).waitFor();
  await owner.getByRole('button', { name: 'Lưu phiếu nháp' }).click();
  await saw(owner, MSG.poDraft);
  const po = await lastDoc('PURCHASE_ORDER');
  check(po.manufacturer_name === SUPPLIER && po.status === 'DRAFT', `Phiếu mới nhất không phải nháp của ${SUPPLIER}: ${po.manufacturer_name} ${po.status}`);
  check(Number(po.total_amount) === 30 * UNIT_COST, `Tổng tiền ${po.total_amount}`);
  state.po = po.receipt_id;
  keep();
  await owner.getByText(docCode('PD', po.receipt_id)).first().waitFor();
  const after = await stockOf(M);
  check(after.stock === before.stock && after.incoming === before.incoming, `Nháp làm đổi tồn/đang đặt: ${JSON.stringify([before, after].map((x) => [x.stock, x.incoming]))}`);
});

await rec.tc('ST-WH-02', async () => {
  const before = await stockOf(M);
  await openOrder(owner, state.po);
  await act(owner, 'Xác nhận đặt hàng');
  await saw(owner, MSG.statusChanged);
  const po = await orderOf(state.po);
  check(po.status === 'CONFIRMED', `Trạng thái ${po.status}`);
  const after = await stockOf(M);
  check(after.incoming === before.incoming + 20 && after.stock === before.stock, `Đang đặt ${before.incoming}→${after.incoming}, tồn ${before.stock}→${after.stock}`);
  check((after.raw.incoming || []).some((o) => Number(o.remaining) === 20), 'Chi tiết biến thể không có phiếu đặt còn chờ 20');
});

await rec.tc('ST-WH-03', async () => {
  const docsBefore = (await documents()).length;
  await openPoForm(owner);
  await saw(owner, MSG.chooseSupplier);
  check(await owner.getByRole('button', { name: 'Lưu phiếu nháp' }).isDisabled(), 'Chưa chọn NCC mà nút Lưu phiếu nháp vẫn bấm được');
  await chooseSupplier(owner, SUPPLIER);
  check(await owner.getByRole('button', { name: 'Lưu phiếu nháp' }).isDisabled(), 'Chưa có hàng mà nút Lưu phiếu nháp vẫn bấm được');
  await addLines(owner, [{ label: ITEM_M, qty: 0, price: UNIT_COST }]);
  await owner.getByRole('button', { name: 'Lưu phiếu nháp' }).click();
  await saw(owner, MSG.enterQty);
  check((await documents()).length === docsBefore, 'Phiếu sai vẫn được lưu');
  await owner.keyboard.press('Escape');
});

await rec.tc('ST-WH-04', async () => {
  const docsBefore = (await documents()).length;
  await openPoForm(owner);
  await chooseSupplier(owner, SUPPLIER);
  const dlg = owner.getByRole('dialog').last();
  const template = await download(owner, dlg.getByRole('button', { name: 'Tải mẫu Excel' }));
  check(template.name.endsWith('.xlsx'), `Tên file mẫu ${template.name}`);
  // Điền 3 dòng: 2 dòng đúng, 1 dòng số lượng sai
  const { default: ExcelJS } = await import('exceljs');
  const book = new ExcelJS.Workbook();
  await book.xlsx.readFile(template.to);
  const sheet = book.getWorksheet('DuLieu');
  const header = sheet.getRow(1).values.map((v) => String(v ?? ''));
  for (const col of ['Tên sản phẩm', 'Màu', 'Size', 'Số lượng đặt', 'Giá nhập']) check(header.includes(col), `File mẫu thiếu cột ${col}`);
  const at = (name) => header.indexOf(name);
  const rows = [
    [SIZE_M, '4'],
    [SIZE_L, '2'],
    [SIZE_M, 'ba']
  ];
  sheet.spliceRows(2, sheet.rowCount);
  rows.forEach(([size, qty], i) => {
    const row = sheet.getRow(i + 2);
    row.getCell(at('Tên sản phẩm')).value = PRODUCT;
    row.getCell(at('Màu')).value = COLOR;
    row.getCell(at('Size')).value = size;
    row.getCell(at('Số lượng đặt')).value = qty;
    row.getCell(at('Giá nhập')).value = String(UNIT_COST);
  });
  const filled = path.join(OUT, 'st-wh-04-phieu-dat.xlsx');
  await book.xlsx.writeFile(filled);
  await dlg.getByRole('button', { name: 'Nhập từ Excel' }).click();
  const imp = owner.getByRole('dialog', { name: 'Nhập dữ liệu từ Excel' });
  await imp.getByLabel('Chọn file Excel').setInputFiles(filled);
  await imp.getByText('Số lượng phải là số nguyên, không có dấu phân cách.').first().waitFor({ timeout: WAIT_MS });
  check(await imp.getByRole('button', { name: 'Áp dụng vào phiếu' }).isDisabled(), 'Còn dòng lỗi mà vẫn áp dụng được');
  await imp.getByLabel('Chỉ hiện dòng lỗi').check();
  check((await imp.locator('tbody tr').count()) === 1, 'Lọc "Chỉ hiện dòng lỗi" không còn đúng 1 dòng');
  await imp.getByLabel('Bỏ qua dòng 4').click(); // Bỏ qua dòng lỗi (dòng 4 của file); dòng biến khỏi bộ lọc lỗi
  await imp.getByText('3 dòng · 0 dòng lỗi · 2 biến thể hợp lệ · Tổng số lượng 6').waitFor();
  await imp.getByRole('button', { name: 'Áp dụng vào phiếu' }).click();
  check((await qtyBox(owner, ITEM_M).inputValue()) === '4' && (await qtyBox(owner, ITEM_L).inputValue()) === '2', 'Số lượng trên phiếu khác file');
  check((await documents()).length === docsBefore, 'Chưa bấm Lưu mà phiếu đã được lưu');
  await owner.keyboard.press('Escape');
});

// Mỗi lượt chạy một tên mới (thêm ngày giờ chạy), vì sản phẩm đã tạo không xóa được và tên trùng thì phải xác nhận lại
const RUN_STAMP = new Date().toISOString().slice(5, 16).replace(/\D/g, '');
const QUICK_PRODUCT = `Quần short ST ${RUN_STAMP}`;
const QUICK_COLOR = 'Xanh';
const QUICK_COST = 60000;
const QUICK_QTY = 5;
/** Chọn danh mục ở hộp "Tạo nhanh": mỗi cấp chọn mục đầu tiên (ưu tiên "Quần") cho tới danh mục con cuối. */
async function pickCategory(page, dlg) {
  for (let level = 0; level < 5; level++) {
    const boxes = dlg.getByLabel(/^(Danh mục lớn|Trong “)/);
    const count = await boxes.count();
    await boxes.nth(count - 1).click();
    const options = page.getByRole('option').filter({ hasNotText: '+ Thêm mới ở đây' });
    const quan = options.filter({ hasText: /^Quần/ });
    await ((await quan.count()) ? quan.first() : options.first()).click();
    await settle(page, 300);
    if ((await dlg.getByLabel(/^(Danh mục lớn|Trong “)/).count()) === count) return;
  }
}

await rec.tc('ST-WH-05', async () => {
  check(!(await snapshot()).variants.some((v) => v.product_name === QUICK_PRODUCT), `Đã có sản phẩm ${QUICK_PRODUCT} từ lượt trước`);
  await openPoForm(owner);
  await chooseSupplier(owner, SUPPLIER);
  // Tên trùng sản phẩm đã có: phải tích xác nhận mới tạo
  await owner.getByRole('button', { name: 'Tạo nhanh hàng mới' }).click();
  let quick = owner.getByRole('dialog', { name: 'Tạo nhanh hàng mới' });
  await quick.getByLabel('Tên sản phẩm').fill(PRODUCT);
  await pickCategory(owner, quick);
  await quick.getByLabel('Màu dòng 1', { exact: true }).fill(COLOR);
  await quick.getByLabel('Size dòng 1', { exact: true }).fill('XL');
  await quick.getByLabel('Số lượng đặt dòng 1', { exact: true }).fill('1');
  await quick.getByLabel('Đơn giá nhập dòng 1', { exact: true }).fill(String(UNIT_COST));
  await quick.getByRole('button', { name: 'Tạo và thêm vào phiếu' }).click();
  await quick.getByText('Nếu chắc chắn là sản phẩm khác, đánh dấu xác nhận rồi bấm lại.', { exact: false }).waitFor({ timeout: WAIT_MS });
  await quick.getByLabel('Tôi xác nhận đây là sản phẩm khác, vẫn tạo mới').waitFor();
  await owner.keyboard.press('Escape');
  // Hàng mới thật sự
  await owner.getByRole('button', { name: 'Tạo nhanh hàng mới' }).click();
  quick = owner.getByRole('dialog', { name: 'Tạo nhanh hàng mới' });
  await quick.getByLabel('Tên sản phẩm').fill(QUICK_PRODUCT);
  await pickCategory(owner, quick);
  await quick.getByLabel('Màu dòng 1', { exact: true }).fill(QUICK_COLOR);
  await quick.getByLabel('Size dòng 1', { exact: true }).fill(SIZE_M);
  await quick.getByLabel('Số lượng đặt dòng 1', { exact: true }).fill(String(QUICK_QTY));
  await quick.getByLabel('Đơn giá nhập dòng 1', { exact: true }).fill(String(QUICK_COST));
  await quick.getByRole('button', { name: 'Tạo và thêm vào phiếu' }).click();
  await saw(owner, 'Đã thêm vào phiếu với số lượng và đơn giá nhập vừa khai báo; phiếu chưa được lưu.');
  const label = `${QUICK_PRODUCT} · ${QUICK_COLOR} · ${SIZE_M}`;
  check((await qtyBox(owner, label).inputValue()) === String(QUICK_QTY), 'Dòng hàng mới không có số lượng 5');
  await owner.getByRole('button', { name: 'Lưu phiếu nháp' }).click();
  await saw(owner, MSG.poDraft);
  const po = await lastDoc('PURCHASE_ORDER');
  check(po.items.some((i) => i.product_name === QUICK_PRODUCT && Number(i.quantity) === QUICK_QTY && Number(i.unit_price) === QUICK_COST), 'Phiếu nháp không có dòng Quần short ST');
  const products = await must(owner, 'GET', `/warehouse/inventory?q=${encodeURIComponent(QUICK_PRODUCT)}`);
  check(JSON.stringify(products).includes(QUICK_PRODUCT), 'Sản phẩm mới không có trong danh sách hàng');
});

await rec.tc('ST-WH-06', async () => {
  // Chuẩn bị: phiếu đặt 5 Đen L đã xác nhận (qua giao diện "Lưu và xác nhận đặt hàng")
  await openPoForm(owner);
  await chooseSupplier(owner, SUPPLIER);
  await addLines(owner, [{ label: ITEM_L, qty: 5, price: UNIT_COST }]);
  await owner.getByRole('button', { name: 'Lưu và xác nhận đặt hàng' }).click();
  await saw(owner, MSG.poConfirmed);
  const po = await lastDoc('PURCHASE_ORDER');
  const before = await stockOf(L);
  await openOrder(owner, po.receipt_id);
  await act(owner, 'Hủy đơn', { reason: 'NCC hết vải' });
  await saw(owner, MSG.statusChanged);
  const after = await orderOf(po.receipt_id);
  check(['CANCELLED'].includes(after.status), `Trạng thái ${after.status}`);
  check(after.rejection_reason === 'NCC hết vải', `Lý do ${after.rejection_reason}`);
  const now = await stockOf(L);
  check(now.incoming === before.incoming - 5, `Đang đặt Đen L ${before.incoming}→${now.incoming}`);
});

// ---------------------------------------------------------------- Giao diện: phiếu nhập hàng
/** Phiếu đặt đã xác nhận (bước chuẩn bị qua API). */
async function confirmedPo(lines) {
  const po = await must(owner, 'POST', '/warehouse/documents', {
    type: 'PURCHASE_ORDER',
    sourceId: null,
    manufacturer: SUPPLIER,
    note: 'ST chuẩn bị',
    items: lines.map(([detailId, quantity]) => ({ detailId, quantity, unitPrice: UNIT_COST, sourceItemId: null }))
  });
  await must(owner, 'POST', `/warehouse/documents/${po.receipt_id}/confirm`);
  return po.receipt_id;
}
/** Trang Phiếu nhập hàng: bấm dòng "Chờ nhập hàng" của phiếu đặt để mở form nhận hàng. */
async function openWaiting(page, poId) {
  await page.goto(`${BASE}/warehouse/receipts`);
  await settle(page);
  await page.getByPlaceholder(/Tìm/).first().fill(docCode('PD', poId)).catch(() => {});
  await page.getByRole('row').filter({ hasText: `Từ ${docCode('PD', poId)}` }).first().click();
  await page.getByRole('dialog').getByText(/^Nhận hàng/).first().waitFor();
}
async function openReceipt(page, id) {
  await page.goto(`${BASE}/warehouse/receipts?id=${id}`);
  await page.getByRole('dialog').getByText(`${docCode('PN', id)} ·`).first().waitFor();
}
const receiptOf = async (id) => (await documents()).find((d) => d.receipt_id === id);
const scanBox = (page) => page.getByLabel('Mã tem kiểm hàng');
async function scanCode(page, code, times = 1) {
  for (let i = 0; i < times; i++) {
    await scanBox(page).fill(code);
    await scanBox(page).press('Enter');
    await settle(page, 300);
  }
}
/** Bước chọn kệ khi nhập kho (trang Vị trí kho ?receive=): cất mọi món vào một tầng rồi bấm nút xác nhận. */
async function placeAll(page, tier, button) {
  await page.waitForURL('**/warehouse/locations?receive=*', { timeout: 20000 });
  await page.getByLabel('Cất nhanh vào ô').selectOption(String(tier.shelf_level_id));
  await page.getByRole('button', { name: /^Cất \d+ món chưa có chỗ để vào/ }).click();
  await page.getByText('Món nào cũng có chỗ để, có thể xác nhận').waitFor();
  await page.getByRole('button', { name: button, exact: true }).last().click();
}

await rec.tc('ST-WH-07', async () => {
  const before = await stockOf(M);
  await openWaiting(family, state.po);
  check((await qtyBox(family, ITEM_M).inputValue()) === '20', 'Form nhận hàng không điền sẵn số còn thiếu 20');
  await qtyBox(family, ITEM_M).fill('5');
  await qtyBox(family, ITEM_L).fill('0');
  await family.getByRole('dialog').getByRole('button', { name: 'Gửi chủ cửa hàng', exact: true }).click();
  await saw(family, 'Số nhận thực tế khác đơn đặt (thiếu 25 sản phẩm). Nhập lý do.');
  await family.getByRole('dialog').getByLabel(/Lý do nhận thiếu/).fill('NCC giao trước 5 cái');
  await family.getByRole('dialog').getByRole('button', { name: 'Gửi chủ cửa hàng', exact: true }).click();
  await saw(family, MSG.sentToOwner);
  const receipt = await lastDoc('RECEIPT');
  check(receipt.source_receipt_id === state.po && receipt.status === 'PENDING_CONFIRMATION', `Phiếu nhập ${receipt.receipt_id} ${receipt.status}`);
  state.receipt = receipt.receipt_id;
  keep();
  const after = await stockOf(M);
  check(after.stock === before.stock, `Tồn đổi ${before.stock}→${after.stock}`);
});

await rec.tc('ST-WH-08', async () => {
  state.po2 = await confirmedPo([[M, 3]]);
  keep();
  const count = (await documents()).length;
  await openWaiting(owner, state.po2);
  await qtyBox(owner, ITEM_M).fill('8');
  await owner.getByRole('dialog').getByText('Thừa 5 sản phẩm.').waitFor();
  await owner.getByRole('dialog').getByRole('button', { name: 'Xác nhận phiếu nhập', exact: true }).click();
  await saw(owner, 'Số nhận thực tế khác đơn đặt (thừa 5 sản phẩm). Nhập lý do.');
  check((await documents()).length === count, 'Phiếu nhập vẫn được lưu khi chưa có lý do');
  await owner.keyboard.press('Escape');
});

await rec.tc('ST-WH-09', async () => {
  const before = await stockOf(M);
  await openReceipt(owner, state.receipt);
  await act(owner, 'Xác nhận phiếu nhập');
  await saw(owner, MSG.statusChanged);
  const r = await receiptOf(state.receipt);
  check(r.status === 'APPROVED', `Trạng thái ${r.status}`);
  await openReceipt(owner, state.receipt);
  await owner.getByLabel('Mã tem kiểm hàng').waitFor();
  check((await stockOf(M)).stock === before.stock, 'Tồn đã tăng trước khi kiểm hàng');
});

await rec.tc('ST-WH-10', async () => {
  await openReceipt(owner, state.receipt);
  await owner.getByRole('dialog').getByRole('button', { name: 'In tem', exact: true }).click();
  const box = owner.getByLabel(`Số tem ${data.vM.barcode}`);
  await box.waitFor();
  check((await box.inputValue()) === '5', `Số tem mặc định ${await box.inputValue()}, mong đợi 5`);
  const [file] = await Promise.all([owner.waitForEvent('download', { timeout: 30000 }), owner.getByRole('button', { name: 'Tải file PDF' }).click()]);
  check(file.suggestedFilename().toLowerCase().endsWith('.pdf'), `File tải về: ${file.suggestedFilename()}`);
  const saved = await file.path();
  check(saved, 'Không lưu được file PDF');
  await owner.getByRole('button', { name: 'Đóng', exact: true }).last().click().catch(() => owner.keyboard.press('Escape'));
});

await rec.tc('ST-WH-11', async () => {
  await openReceipt(owner, state.receipt);
  await scanCode(owner, data.vM.barcode, 5);
  await owner.getByText('Đã đếm 5 / 5').waitFor();
  await scanCode(owner, 'TH999999');
  await saw(owner, 'Không tìm thấy hàng hóa có mã TH999999.');
  await scanCode(owner, data.vL.barcode);
  await saw(owner, `${ITEM_L} không có trong phiếu nhập này. Kiểm tra lại hàng giao (sai mẫu/màu/size?).`);
  await scanCode(owner, data.vM.barcode);
  await saw(owner, `${ITEM_M}: phiếu chỉ có 5 sản phẩm, đã đếm đủ. Không cộng thêm được.`);
  await owner.getByText('Đã đếm 5 / 5').waitFor();
  await owner.getByLabel(`Bớt 1 ${ITEM_M}`).click();
  await owner.getByText('Đã đếm 4 / 5').waitFor();
  await settle(owner, 1500);
  await scanCode(owner, data.vM.barcode);
  await owner.getByText('Đã đếm 5 / 5').waitFor();
  const r = await receiptOf(state.receipt);
  check(Number(r.items.find((i) => i.detail_id === M).scanned_quantity) === 5, 'Số đã đếm lưu trên máy chủ khác 5');
});

await rec.tc('ST-WH-12', async () => {
  const before = await stockOf(M);
  await openReceipt(owner, state.receipt);
  await owner.getByRole('button', { name: 'Xác nhận nhập kho', exact: true }).click();
  await placeAll(owner, data.tiers[0], 'Xác nhận nhập kho');
  await owner.waitForURL((u) => !u.searchParams.has('receive'), { timeout: 20000 });
  const r = await receiptOf(state.receipt);
  check(r.status === 'CONFIRMED', `Phiếu nhập ${r.status}`);
  const after = await stockOf(M);
  check(after.stock === before.stock + 5, `Tồn ${before.stock}→${after.stock}`);
  const hist = await must(owner, 'GET', `/warehouse/history/${M}`);
  const rows = hist.items || hist.movements || hist;
  check(rows.some((m) => Number(m.quantity_change ?? m.change ?? m.delta) === 5 && Number(m.balance_after) === after.stock), 'Lịch sử tồn không có dòng nhập +5');
});

/** Phiếu nhập "Nhập kho" (chờ quét) từ phiếu đặt, số nhận đúng số đặt (bước chuẩn bị qua API). */
async function approvedReceipt(poId, detailId, qty) {
  const po = await orderOf(poId);
  const line = po.items.find((i) => i.detail_id === detailId);
  const r = await must(owner, 'POST', '/warehouse/documents', {
    type: 'RECEIPT',
    sourceId: poId,
    manufacturer: null,
    note: '',
    items: [{ detailId, quantity: qty, unitPrice: Number(line.unit_price), sourceItemId: line.receipt_item_id }]
  });
  await must(owner, 'POST', `/warehouse/documents/${r.receipt_id}/confirm`, { expectedRemaining: { [line.receipt_item_id]: qty } });
  return r.receipt_id;
}

await rec.tc('ST-WH-13', async () => {
  // PD po2: đặt 3 Đen M; phiếu nhập 3, chỉ quét được 2
  state.receipt2 = await approvedReceipt(state.po2, M, 3);
  keep();
  const before = await stockOf(M);
  await openReceipt(family, state.receipt2);
  await scanCode(family, data.vM.barcode, 2);
  await family.getByText('Đã đếm 2 / 3').waitFor();
  await family.getByText('Đang thiếu 1 sản phẩm so với phiếu. Báo chủ cửa hàng xác nhận nhập kho và ghi lý do thiếu.').waitFor();
  check(await family.getByRole('button', { name: 'Xếp hàng lên kệ', exact: true }).isDisabled(), 'Family vẫn bấm được nhập kho khi đếm thiếu');
  await openReceipt(owner, state.receipt2);
  await owner.getByText('Đang thiếu 1 sản phẩm so với phiếu. Bấm "Xác nhận nhập kho" để ghi là mất hàng: kho chỉ cộng số đã đếm, cần ghi lý do mất.').waitFor();
  await owner.getByRole('button', { name: 'Xác nhận nhập kho', exact: true }).click();
  const ask = owner.getByRole('dialog').last();
  await ask.getByText('Nhập kho 2 / 3 sản phẩm đã đếm.', { exact: false }).waitFor();
  check(await ask.getByRole('button', { name: 'Xác nhận', exact: true }).isDisabled(), 'Chưa nhập lý do mất hàng mà vẫn xác nhận được');
  await ask.getByLabel('Lý do mất hàng').fill('Rơi mất 1 khi dỡ hàng');
  await ask.getByRole('button', { name: 'Xác nhận', exact: true }).click();
  await placeAll(owner, data.tiers[0], 'Xác nhận nhập kho');
  await owner.waitForURL((u) => !u.searchParams.has('receive'), { timeout: WAIT_MS });
  const after = await stockOf(M);
  check(after.stock === before.stock + 2, `Tồn ${before.stock}→${after.stock}, mong đợi +2`);
  const r = await receiptOf(state.receipt2);
  const line = r.items.find((i) => i.detail_id === M);
  check(r.status === 'CONFIRMED' && Number(line.quantity) === 3 && Number(line.scanned_quantity) === 2, `Phiếu ${r.status}, thực nhận ${line.quantity}, vào kho ${line.scanned_quantity}`);
  check(Number(r.total_amount) === 3 * UNIT_COST, `Tiền phiếu ${r.total_amount}, mong đợi vẫn trả NCC đủ 3 cái`);
});

await rec.tc('ST-WH-14', async () => {
  state.po3 = await confirmedPo([[M, 2]]);
  state.receipt3 = await approvedReceipt(state.po3, M, 2);
  keep();
  await openReceipt(owner, state.receipt3);
  await owner.getByText('Đã đếm 0 / 2').waitFor();
  check(await owner.getByRole('button', { name: 'Xác nhận nhập kho', exact: true }).isDisabled(), 'Chưa quét gì mà nút Xác nhận nhập kho vẫn bấm được');
  const blocked = await fails(owner, 'POST', `/warehouse/documents/${state.receipt3}/receive`, {});
  check(blocked.message === 'Chưa quét sản phẩm nào. Nếu hàng chưa về, hãy hủy phiếu nhập.', `Câu báo: ${blocked.message}`);
  check((await receiptOf(state.receipt3)).status === 'APPROVED', 'Phiếu đổi trạng thái');
  // Dọn: phiếu đang Nhập kho không hủy được, nên quét đủ rồi nhập kho (tồn ST được kiểm kê về 0 ở cuối lượt chạy)
  for (let i = 0; i < 2; i++) await must(owner, 'POST', `/warehouse/documents/${state.receipt3}/scan`, { code: data.vM.barcode });
  await must(owner, 'POST', `/warehouse/documents/${state.receipt3}/receive`, { places: [{ detailId: M, shelfId: data.tiers[0].shelf_level_id }] });
});

await rec.tc('ST-WH-15', async () => {
  const po = await orderOf(state.po);
  check(po.status === 'CLOSED_SHORT' || po.progress === 'CLOSED_SHORT' || Number(po.closed_short_quantity) === 25, `Phiếu đặt chưa tự đóng thiếu: ${po.status} ${po.progress} ${po.closed_short_quantity}`);
  await openOrder(owner, state.po);
  await owner.getByRole('dialog').getByText(/Đã đóng đơn, nhận thiếu 25 sản phẩm/).waitFor();
  await owner.goto(`${BASE}/warehouse/receipts`);
  await settle(owner);
  check((await owner.getByRole('row').filter({ hasText: `Từ ${docCode('PD', state.po)}` }).filter({ hasText: 'Chờ nhập hàng' }).count()) === 0, 'Phiếu đặt vẫn còn dòng Chờ nhập hàng');
  const v = await stockOf(M);
  check(!(v.raw.incoming || []).some((o) => o.receipt_id === state.po || o.order_id === state.po), 'Phiếu đặt vẫn tính vào Đang đặt');
});

await rec.tc('ST-WH-16', async () => {
  await openOrder(owner, state.po);
  check((await owner.getByRole('dialog').getByRole('button', { name: 'Hủy đơn', exact: true }).count()) === 0, 'Phiếu đặt đã nhận hàng vẫn có nút Hủy đơn');
  const blocked = await fails(owner, 'POST', `/warehouse/documents/${state.po}/cancel`, { reason: 'Thử hủy' });
  state.cancelMsg = blocked.message;
  keep();
  check(blocked.message === 'Không thể hủy/từ chối phiếu đã xử lý. Phiếu nhập đã xác nhận phải dùng phiếu trả.', `Câu báo: ${blocked.message}`);
  await owner.keyboard.press('Escape');
});

await rec.tc('ST-WH-17', async () => {
  await owner.goto(`${BASE}/warehouse/locations`);
  await settle(owner);
  await owner.getByText(TIER_NAMES[0], { exact: true }).first().click();
  await owner.getByText(ITEM_M).first().waitFor();
  const v = await stockOf(M);
  check((v.raw.location_rows || v.raw.locations || []).some((l) => String(l.label).includes(TIER_NAMES[0])), 'Chi tiết biến thể không có vị trí ST-A1');
});

// Công nợ của phiếu nhập 5 × 80.000 (ST-WH-12)
async function openDebt(page) {
  await openReceipt(page, state.receipt);
  await page.getByRole('dialog').getByText('Công nợ nhà cung cấp').waitFor();
}
const debtOf = async (id) => (await must(owner, 'GET', `/warehouse/documents/${id}/settlements`)).debt;

await rec.tc('ST-WH-18', async () => {
  await openDebt(owner);
  const dlg = owner.getByRole('dialog').first();
  await dlg.getByText(`Tổng tiền phiếu: ${money(5 * UNIT_COST)}`).waitFor();
  await dlg.getByRole('button', { name: 'Thanh toán', exact: true }).click();
  const pay = owner.getByRole('dialog').last();
  await pay.locator('#settlement-amount').fill('150000');
  await pay.getByRole('button', { name: 'Ghi nhận', exact: true }).click();
  await saw(owner, 'Đã ghi nhận: thanh toán.');
  const d = await debtOf(state.receipt);
  check(Number(d.debt_amount) === 5 * UNIT_COST - 150000, `Còn nợ ${d.debt_amount}`);
  await owner.goto(`${BASE}/warehouse/suppliers`);
  await settle(owner);
  await owner.getByRole('row').filter({ hasText: SUPPLIER }).first().waitFor();
});

await rec.tc('ST-WH-19', async () => {
  const owed = Number((await debtOf(state.receipt)).debt_amount);
  await openDebt(owner);
  await owner.getByRole('dialog').first().getByRole('button', { name: 'Thanh toán', exact: true }).click();
  const pay = owner.getByRole('dialog').last();
  await pay.locator('#settlement-amount').fill(String(owed + 1));
  await pay.getByText(`Số tiền là số nguyên từ 1 đến ${money(owed)}.`).waitFor();
  check(await pay.getByRole('button', { name: 'Ghi nhận', exact: true }).isDisabled(), 'Vượt số nợ mà vẫn ghi nhận được');
  await pay.locator('#settlement-amount').fill('10000');
  const tomorrow = new Date(Date.now() + 864e5 + 7 * 36e5).toISOString().slice(0, 10);
  await pay.locator('#settlement-date').fill(tomorrow);
  await pay.getByText('Chọn ngày giao dịch, không sau hôm nay.').waitFor();
  check(await pay.getByRole('button', { name: 'Ghi nhận', exact: true }).isDisabled(), 'Ngày tương lai mà vẫn ghi nhận được');
  await owner.keyboard.press('Escape');
  check(Number((await debtOf(state.receipt)).debt_amount) === owed, 'Số nợ bị đổi');
});

await rec.tc('ST-WH-20', async () => {
  await openDebt(owner);
  const dlg = owner.getByRole('dialog').first();
  await dlg.getByText('Hủy lần trả này', { exact: true }).first().click();
  const ask = owner.getByRole('dialog').last();
  await ask.getByRole('textbox').last().fill('Ghi nhầm số tiền');
  await ask.getByRole('button', { name: 'Xác nhận', exact: true }).click();
  await saw(owner, 'Đã hủy lần trả.');
  check(Number((await debtOf(state.receipt)).debt_amount) === 5 * UNIT_COST, 'Còn nợ chưa về 400.000');
  await dlg.getByText('Đã hủy').first().waitFor();
});

// ================================================================ WH-SupplierReturn
const RETURN_REASON = 'Lỗi đường may';
const RETURN_MSG = {
  draft: 'Đã lưu phiếu nháp.',
  sent: 'Đã gửi chủ cửa hàng duyệt.',
  dispatched: 'Đã xuất trả hàng cho nhà cung cấp.',
  noReason: 'Nhập lý do trả hàng trước khi xác nhận phiếu.',
  refunded: 'Đã ghi nhận tiền NCC trả.'
};
/** Phiếu nhập đã nhập kho 5 Đen M (qua API) làm nguồn cho các phiếu trả. */
async function stockedReceipt(qty) {
  const po = await confirmedPo([[M, qty]]);
  const id = await approvedReceipt(po, M, qty);
  for (let i = 0; i < qty; i++) await must(owner, 'POST', `/warehouse/documents/${id}/scan`, { code: data.vM.barcode });
  await must(owner, 'POST', `/warehouse/documents/${id}/receive`, { places: [{ detailId: M, shelfId: data.tiers[0].shelf_level_id }] });
  return id;
}
const RETURN_SOURCE_QTY = 5;
/** Từ chi tiết phiếu nhập nguồn bấm "Trả hàng nhà cung cấp": form "Tạo phiếu trả" đã gắn sẵn phiếu nhập nguồn. */
async function openReturnForm(page) {
  await openReceipt(page, state.retSource);
  await page.getByRole('dialog').getByRole('button', { name: 'Trả hàng nhà cung cấp', exact: true }).click();
  await page.getByRole('dialog').last().getByText('Tạo phiếu trả', { exact: true }).waitFor();
  return page.getByRole('dialog').last();
}
async function openReturn(page, id) {
  await page.goto(`${BASE}/warehouse/returns?id=${id}`);
  await page.getByRole('dialog').getByText(`${docCode('PT', id)} ·`).first().waitFor();
  return page.getByRole('dialog').first();
}
/** Kiểm kê (Owner, qua API) đưa tồn của biến thể về `counted`; tồn lệch giảm ghi lý do "Đếm nhầm trước đó". */
const COUNT_DOWN_REASON = 'COUNT_ERROR';
async function countTo(detailId, counted) {
  const now = (await stockOf(detailId)).stock;
  if (now === counted) return;
  const c = await must(owner, 'POST', '/warehouse/counts', {
    note: 'ST đưa tồn về số cần cho test',
    requestKey: randomUUID(),
    lines: [{ detailId, counted, reason: counted < now ? COUNT_DOWN_REASON : 'UNKNOWN_SURPLUS', note: null }]
  });
  await must(owner, 'POST', `/warehouse/counts/${c.count_id}/confirm`);
}
const lastReturn = (page = owner) => lastDoc('SUPPLIER_RETURN', page);
const returnOf = async (id) => (await documents()).find((d) => d.receipt_id === id);

await rec.tc('ST-WH-21', async () => {
  state.retSource = await stockedReceipt(RETURN_SOURCE_QTY);
  keep();
  const before = await stockOf(M);
  const form = await openReturnForm(owner);
  await form.getByLabel(`Số lượng ${ITEM_M}`, { exact: true }).fill('2');
  check((await form.getByLabel('Đơn giá trả').first().inputValue()).replace(/\D/g, '') === String(UNIT_COST), 'Đơn giá trả không lấy từ phiếu nhập');
  await form.getByLabel('Lý do trả hàng').fill(RETURN_REASON);
  await form.getByRole('button', { name: 'Lưu phiếu nháp', exact: true }).click();
  await saw(owner, RETURN_MSG.draft);
  const r = await lastReturn();
  check(r.status === 'DRAFT' && r.source_receipt_id === state.retSource, `Phiếu trả ${r.receipt_id} ${r.status} nguồn ${r.source_receipt_id}`);
  check(Number(r.total_amount) === 2 * UNIT_COST && r.note === RETURN_REASON, `Tổng ${r.total_amount}, lý do ${r.note}`);
  state.ret = r.receipt_id;
  keep();
  check((await stockOf(M)).stock === before.stock, 'Lưu nháp phiếu trả mà tồn đã giảm');
});

await rec.tc('ST-WH-22', async () => {
  const count = (await documents()).length;
  const form = await openReturnForm(owner);
  // Gõ quá số còn được trả: ô tự giảm về đúng số đó (giao diện trừ cả 2 cái đang nằm ở phiếu nháp ST-WH-21)
  const DRAFTED = 2;
  await form.getByLabel(`Số lượng ${ITEM_M}`, { exact: true }).fill('6');
  const shown = await form.getByLabel(`Số lượng ${ITEM_M}`, { exact: true }).inputValue();
  check(shown === String(RETURN_SOURCE_QTY - DRAFTED), `Ô số lượng hiện ${shown}, mong đợi tự giảm về ${RETURN_SOURCE_QTY - DRAFTED}`);
  // Gửi thẳng API vượt số: máy chủ chặn
  const src = (await receiptOf(state.retSource)).items.find((i) => i.detail_id === M);
  const blocked = await fails(owner, 'POST', '/warehouse/documents', {
    type: 'SUPPLIER_RETURN', sourceId: state.retSource, manufacturer: null, note: RETURN_REASON,
    items: [{ detailId: M, quantity: 6, unitPrice: UNIT_COST, sourceItemId: src.receipt_item_id }]
  });
  check(blocked.message === 'Trả vượt: đã nhập 5, đã trả/đã duyệt trả 0, còn được trả 5, lần này 6.', `Câu báo: ${blocked.message}`);
  await form.getByLabel(`Số lượng ${ITEM_M}`, { exact: true }).fill('1');
  await form.getByLabel('Lý do trả hàng').fill('');
  await form.getByRole('button', { name: 'Xác nhận và xuất trả', exact: true }).click();
  await saw(owner, RETURN_MSG.noReason);
  check((await documents()).length === count, 'Phiếu trả sai vẫn được lưu');
  await owner.keyboard.press('Escape');
});

await rec.tc('ST-WH-23', async () => {
  const form = await openReturnForm(family);
  await form.getByLabel(`Số lượng ${ITEM_M}`, { exact: true }).fill('1');
  await form.getByLabel('Lý do trả hàng').fill(RETURN_REASON);
  await form.getByRole('button', { name: 'Gửi chủ cửa hàng duyệt', exact: true }).click();
  await saw(family, RETURN_MSG.sent);
  const r = await lastReturn(family);
  check(r.status === 'PENDING_APPROVAL' || r.status === 'PENDING_CONFIRMATION', `Phiếu trả ${r.receipt_id} ${r.status}`);
  state.retFamily = r.receipt_id;
  keep();
  const before = await stockOf(M);
  const dlg = await openReturn(owner, r.receipt_id);
  await dlg.getByRole('button', { name: 'Duyệt và xuất trả', exact: true }).click();
  const ask = owner.getByRole('dialog').last();
  await ask.getByText('Tồn hiện có').waitFor();
  await ask.getByRole('button', { name: 'Xác nhận và xuất trả', exact: true }).click();
  await saw(owner, RETURN_MSG.dispatched);
  check((await returnOf(r.receipt_id)).status === 'CONFIRMED', 'Phiếu trả chưa sang đã xuất trả');
  const after = await stockOf(M);
  check(after.stock === before.stock - 1, `Tồn ${before.stock}→${after.stock}`);
});

await rec.tc('ST-WH-24', async () => {
  const form = await openReturnForm(family);
  await form.getByLabel(`Số lượng ${ITEM_M}`, { exact: true }).fill('1');
  await form.getByLabel('Lý do trả hàng').fill(RETURN_REASON);
  await form.getByRole('button', { name: 'Gửi chủ cửa hàng duyệt', exact: true }).click();
  await saw(family, RETURN_MSG.sent);
  const r = await lastReturn(family);
  const before = await stockOf(M);
  const dlg = await openReturn(owner, r.receipt_id);
  check((await dlg.getByRole('button', { name: 'Từ chối', exact: false }).count()) === 0, 'Vẫn còn nút Từ chối');
  await act(owner, 'Hủy phiếu');
  await saw(owner, MSG.statusChanged);
  // Phiếu Family bị hủy chỉ còn hiện ở danh sách của Family (người lập)
  const mine = (await must(family, 'GET', '/warehouse/documents')).find((d) => d.receipt_id === r.receipt_id);
  check(mine?.status === 'CANCELLED', `Phiếu trả ${r.receipt_id}: ${mine?.status}`);
  check((await stockOf(M)).stock === before.stock, 'Hủy phiếu trả mà tồn đổi');
  await openReturn(family, r.receipt_id);
  await family.getByRole('dialog').getByText('Đã hủy').first().waitFor();
});

await rec.tc('ST-WH-25', async () => {
  const before = await stockOf(M);
  const dlg = await openReturn(owner, state.ret);
  await dlg.getByRole('button', { name: 'Xác nhận và xuất trả', exact: true }).click();
  const ask = owner.getByRole('dialog').last();
  await ask.getByRole('row').filter({ hasText: ITEM_M }).getByText(String(before.stock), { exact: true }).waitFor();
  await ask.getByRole('button', { name: 'Xác nhận và xuất trả', exact: true }).click();
  await saw(owner, RETURN_MSG.dispatched);
  check((await returnOf(state.ret)).status === 'CONFIRMED', 'Phiếu trả chưa sang đã xuất trả');
  const after = await stockOf(M);
  check(after.stock === before.stock - 2, `Tồn ${before.stock}→${after.stock}`);
  const hist = await must(owner, 'GET', `/warehouse/history/${M}`);
  const rows = hist.items || hist.movements || hist;
  check(rows.some((m) => Number(m.quantity_change ?? m.change ?? m.delta) === -2 && Number(m.balance_after) === after.stock), 'Lịch sử tồn không có dòng trả NCC −2');
});

await rec.tc('ST-WH-26', async () => {
  // Phiếu trả nháp 1 cái (qua API), rồi kiểm kê Đen M về 0 để tồn không đủ trả
  const draft = await must(owner, 'POST', '/warehouse/documents', {
    type: 'SUPPLIER_RETURN',
    sourceId: state.retSource,
    manufacturer: null,
    note: RETURN_REASON,
    items: [{ detailId: M, quantity: 1, unitPrice: UNIT_COST, sourceItemId: (await receiptOf(state.retSource)).items.find((i) => i.detail_id === M).receipt_item_id }]
  });
  state.retShort = draft.receipt_id;
  keep();
  await countTo(M, 0);
  const dlg = await openReturn(owner, draft.receipt_id);
  await dlg.getByRole('button', { name: 'Xác nhận và xuất trả', exact: true }).click();
  const ask = owner.getByRole('dialog').last();
  await ask.getByText(`Không đủ hàng để trả: ${ITEM_M}.`).waitFor();
  check(await ask.getByRole('button', { name: 'Xác nhận và xuất trả', exact: true }).isDisabled(), 'Không đủ hàng mà vẫn bấm xuất trả được');
  const blocked = await fails(owner, 'POST', `/warehouse/documents/${draft.receipt_id}/confirm`);
  check(blocked.message === `${ITEM_M}: tồn hiện tại 0, không đủ trả 1.`, `Câu báo: ${blocked.message}`);
  check((await returnOf(draft.receipt_id)).status === 'DRAFT' && (await stockOf(M)).stock === 0, 'Phiếu trả / tồn bị đổi');
  await owner.keyboard.press('Escape');
  await must(owner, 'POST', `/warehouse/documents/${draft.receipt_id}/cancel`, { reason: 'ST dọn dữ liệu' });
});


await rec.tc('ST-WH-28', async () => {
  const dlg = await openReturn(owner, state.ret);
  await dlg.getByRole('button', { name: 'Ghi nhận NCC trả tiền', exact: true }).click();
  const pay = owner.getByRole('dialog').last();
  await pay.locator('#settlement-amount').fill(String(2 * UNIT_COST + 1000));
  await pay.getByText(`Số tiền là số nguyên từ 1 đến ${money(2 * UNIT_COST)}.`).waitFor();
  check(await pay.getByRole('button', { name: 'Ghi nhận', exact: true }).isDisabled(), 'Vượt phần chưa xử lý mà vẫn ghi nhận được');
  await pay.locator('#settlement-amount').fill(String(2 * UNIT_COST));
  await pay.getByRole('button', { name: 'Ghi nhận', exact: true }).click();
  await saw(owner, RETURN_MSG.refunded);
  const r = await returnOf(state.ret);
  check(Number(r.unsettled_amount) === 0, `Còn ${r.unsettled_amount} chưa xử lý`);
  await dlg.getByRole('button', { name: 'Ghi nhận NCC trả tiền', exact: true }).waitFor({ state: 'detached' });
});


// ================================================================ WH-Stock
const STOCK_FOR_TESTS = 6; // tồn Đen M đưa về trước các case tồn kho / kiểm kê
const today = () => new Date().toLocaleDateString('sv-SE');
const tomorrow = () => new Date(Date.now() + 864e5).toLocaleDateString('sv-SE');
async function openInventory(page, query = '') {
  await page.goto(`${BASE}/warehouse/inventory${query}`);
  await settle(page);
}
const searchBox = (page) => page.getByLabel('Tìm tồn kho');
const tableText = (page) => page.locator('table').first().innerText();
/** Tải file khi bấm nút, trả đường dẫn file đã lưu trong thư mục kết quả. */
async function download(page, button) {
  const [file] = await Promise.all([page.waitForEvent('download', { timeout: WAIT_MS }), button.click()]);
  const to = path.join(OUT, file.suggestedFilename());
  await file.saveAs(to);
  return { to, name: file.suggestedFilename() };
}
/** Đọc sheet đầu tiên của file Excel thành mảng dòng (chuỗi). */
async function readXlsx(file) {
  const { default: ExcelJS } = await import('exceljs');
  const wb = new ExcelJS.Workbook();
  await wb.xlsx.readFile(file);
  const rows = [];
  wb.worksheets[0].eachRow((row) => rows.push(row.values.slice(1).map((c) => (c && typeof c === 'object' && 'result' in c ? c.result : c))));
  return rows;
}

await rec.tc('ST-WH-30', async () => {
  await countTo(M, STOCK_FOR_TESTS);
  await countTo(L, 0);
  await openInventory(owner);
  for (const col of ['Tổng tồn', 'Đang giữ', 'Đang đặt', 'Trạng thái', 'Vị trí']) await owner.getByRole('columnheader', { name: col, exact: true }).first().waitFor();
  await searchBox(owner).fill(PRODUCT);
  await owner.getByRole('row').filter({ hasText: PRODUCT }).first().waitFor();
  await searchBox(owner).fill(data.vM.barcode);
  await settle(owner);
  await owner.getByRole('row').filter({ hasText: PRODUCT }).first().waitFor();
  // Tab "Hết hàng": có Áo thun ST (Đen L = 0); tab "Còn hàng": cũng có (Đen M = 6)
  await searchBox(owner).fill(PRODUCT);
  await owner.getByRole('tab', { name: 'Hết hàng', exact: true }).click();
  await settle(owner);
  const out = await must(owner, 'GET', `/warehouse/inventory?q=${encodeURIComponent(PRODUCT)}&state=out`);
  check(JSON.stringify(out).includes(`"detail_id":${L}`) && !JSON.stringify(out).includes(`"detail_id":${M},`), 'Lọc Hết hàng sai');
  await owner.getByRole('row').filter({ hasText: PRODUCT }).first().waitFor();
  await owner.getByRole('tab', { name: 'Tất cả', exact: true }).click();
  await owner.getByLabel('Sắp xếp').click();
  await owner.getByRole('option', { name: 'Tồn giảm dần' }).click();
  await settle(owner);
  check(new URL(owner.url()).searchParams.get('sort') === 'stock_desc', 'Chưa sắp xếp Tồn giảm dần');
});

await rec.tc('ST-WH-31', async () => {
  await countTo(M, STOCK_FOR_TESTS);
  await openInventory(owner);
  // Bóp cò máy quét: chuỗi ký tự gõ rất nhanh rồi Enter, không cần bấm vào ô nào
  await owner.locator('body').click({ position: { x: 5, y: 300 } });
  await owner.keyboard.type(data.vM.barcode, { delay: 5 });
  await owner.keyboard.press('Enter');
  const dlg = owner.getByRole('dialog').last();
  await dlg.getByText(ITEM_M, { exact: true }).waitFor({ timeout: WAIT_MS });
  await dlg.getByText(`Tổng tồn: ${STOCK_FOR_TESTS}`).waitFor();
  await dlg.getByText('Vị trí lưu kho').waitFor();
  await dlg.getByText(TIER_NAMES[0], { exact: false }).first().waitFor();
  await dlg.getByLabel('Mã vạch', { exact: true }).fill('ABC123');
  await dlg.getByRole('button', { name: 'Tìm hàng', exact: true }).click();
  await dlg.getByText('Không tìm thấy hàng hóa có mã vạch này.').waitFor();
  await dlg.getByLabel('Mã vạch', { exact: true }).fill('');
  await dlg.getByLabel('Mã vạch', { exact: true }).fill('TH999999');
  await dlg.getByRole('button', { name: 'Tìm hàng', exact: true }).click();
  await dlg.getByText('Không tìm thấy hàng hóa có mã vạch này.').waitFor();
});

await rec.tc('ST-WH-32', async () => {
  const v = await stockOf(M);
  await openInventory(owner, `?detail=${M}`);
  const dlg = owner.getByRole('dialog').last();
  await dlg.getByRole('tab', { name: 'Tổng quan' }).waitFor();
  await dlg.getByRole('row').filter({ hasText: TIER_NAMES[0] }).first().waitFor();
  const holds = (v.raw.holds || []).length + (v.raw.incoming || []).length;
  await dlg.getByRole('tab', { name: `Đơn giữ & đang đặt (${holds})` }).waitFor();
  await dlg.getByRole('tab', { name: 'Lịch sử biến động tồn kho' }).click();
  await dlg.getByRole('columnheader', { name: 'Tồn sau' }).waitFor();
  const first = dlg.getByRole('row').nth(1);
  const text = await first.innerText();
  check(text.includes(String(v.stock)), `Dòng mới nhất của lịch sử không có Tồn sau = ${v.stock}: ${text}`);
  for (const kind of ['Điều chỉnh kiểm kê', 'Trả nhà cung cấp', 'Nhập hàng']) await dlg.getByText(kind, { exact: false }).first().waitFor();
});

await rec.tc('ST-WH-33', async () => {
  const threshold = STOCK_FOR_TESTS + 5;
  await countTo(M, STOCK_FOR_TESTS);
  await openInventory(owner, `?detail=${M}`);
  let dlg = owner.getByRole('dialog').last();
  if (await dlg.getByRole('button', { name: 'Bỏ ngưỡng' }).count()) {
    await dlg.getByRole('button', { name: 'Bỏ ngưỡng' }).click();
    await saw(owner, 'Đã lưu ngưỡng tồn tối thiểu.');
  }
  await dlg.getByLabel('Ngưỡng tồn tối thiểu').fill('-1');
  check(await dlg.getByRole('button', { name: 'Lưu ngưỡng' }).isDisabled(), 'Ngưỡng âm mà vẫn lưu được');
  await dlg.getByLabel('Ngưỡng tồn tối thiểu').fill(String(threshold));
  await dlg.getByRole('button', { name: 'Lưu ngưỡng' }).click();
  await saw(owner, 'Đã lưu ngưỡng tồn tối thiểu.');
  await dlg.getByText(`Căn cứ: có thể bán ${STOCK_FOR_TESTS} so với ngưỡng ${threshold}.`).waitFor();
  await openInventory(owner, `?state=low&q=${encodeURIComponent(PRODUCT)}`);
  await owner.getByRole('row').filter({ hasText: PRODUCT }).first().waitFor();
  await openInventory(family, `?detail=${M}`);
  dlg = family.getByRole('dialog').last();
  await dlg.getByText(`Ngưỡng tối thiểu: ${threshold}`).waitFor();
  check((await dlg.getByRole('button', { name: 'Lưu ngưỡng' }).count()) === 0, 'Family sửa được ngưỡng');
  await must(owner, 'PUT', `/warehouse/inventory/${M}/threshold`, { min: null }); // dọn: bỏ ngưỡng
  // Ngưỡng quá 1.000.000: giao diện cho bấm Lưu, câu báo phải là tiếng Việt dễ hiểu
  await openInventory(owner, `?detail=${M}`);
  dlg = owner.getByRole('dialog').last();
  await dlg.getByLabel('Ngưỡng tồn tối thiểu').fill('1000001');
  await dlg.getByRole('button', { name: 'Lưu ngưỡng' }).click();
  const shown = await owner.getByText(/Ngưỡng tối thiểu phải|must be/).first().innerText({ timeout: WAIT_MS });
  check(shown.includes('Ngưỡng tối thiểu phải từ 0 đến 1.000.000.'), `Câu báo hiện ra: "${shown.trim()}"`);
});

await rec.tc('ST-WH-34', async () => {
  await openInventory(owner, `?q=${encodeURIComponent(PRODUCT)}`);
  await owner.getByRole('row').filter({ hasText: PRODUCT }).first().waitFor();
  const file = await download(owner, owner.getByRole('button', { name: 'Xuất Excel' }));
  check(file.name.endsWith('.xlsx'), `Tên file ${file.name}`);
  const rows = await readXlsx(file.to);
  const lines = rows.filter((r) => r.some((c) => String(c ?? '').includes(PRODUCT)));
  check(lines.length === 2, `File có ${lines.length} dòng Áo thun ST, mong đợi 2 (Đen M, Đen L)`);
  check(!rows.some((r) => r.some((c) => /Quần|Giày/.test(String(c ?? '')))), 'File có hàng ngoài kết quả lọc');
  check(lines.some((r) => r.includes(STOCK_FOR_TESTS)), `Không dòng nào có tồn ${STOCK_FOR_TESTS}`);
});

await rec.tc('ST-WH-35', async () => {
  await openInventory(owner, `?q=${encodeURIComponent(PRODUCT)}`);
  await owner.getByLabel(`Chọn mọi biến thể của ${PRODUCT}`).check();
  await owner.getByRole('button', { name: 'In tem các dòng đã chọn (2)' }).click();
  const dlg = owner.getByRole('dialog').last();
  await dlg.getByText('Theo tổng tồn', { exact: true }).click();
  check((await dlg.getByLabel(`Số tem ${data.vM.barcode}`).inputValue()) === String(STOCK_FOR_TESTS), 'Số tem Đen M khác tổng tồn');
  const file = await download(owner, dlg.getByRole('button', { name: 'Tải file PDF' }));
  check(file.name.endsWith('.pdf') && readFileSync(file.to).subarray(0, 4).toString() === '%PDF', `File ${file.name} không phải PDF`);
  await owner.keyboard.press('Escape');
});

await rec.tc('ST-WH-36', async () => {
  await countTo(M, STOCK_FOR_TESTS); // Tồn Đen M cố định để so với báo cáo
  const day = today();
  await owner.goto(`${BASE}/warehouse/report?from=${day}&to=${day}`);
  await settle(owner);
  // Ô tìm chỉ lọc khi bấm Enter (hoặc rời ô)
  await owner.getByLabel('Tìm trong báo cáo').fill(PRODUCT);
  await owner.getByLabel('Tìm trong báo cáo').press('Enter');
  const row = owner.getByRole('row').filter({ hasText: PRODUCT }).first();
  await row.waitFor({ timeout: WAIT_MS });
  for (const col of ['Nhập vào', 'Bán / xuất', 'Còn lại']) await owner.getByRole('columnheader', { name: col, exact: true }).first().waitFor();
  const rep = await must(owner, 'GET', `/warehouse/inventory/report?from=${day}&to=${day}&onlyMoving=true`);
  const p = rep.items.find((x) => x.detail_id === M);
  check(p, 'Báo cáo không có Áo thun ST · Đen · M');
  check(Number(p.opening) + Number(p.increase) - Number(p.decrease) === Number(p.closing), `Đầu ${p.opening} + nhập ${p.increase} − xuất ${p.decrease} ≠ còn ${p.closing}`);
  check(Number(p.closing) === STOCK_FOR_TESTS, `Còn lại ${p.closing}, tồn thật ${STOCK_FOR_TESTS}`);
  // Dòng trên màn hình là cả sản phẩm (cộng mọi màu/size)
  const all = rep.items.filter((x) => x.product_name === PRODUCT);
  const sum = (k) => all.reduce((n, x) => n + Number(x[k]), 0);
  const text = await row.innerText();
  check(text.includes(String(sum('increase'))) && text.includes(String(sum('closing'))), `Dòng báo cáo trên màn hình: ${text}`);
  const file = await download(owner, owner.getByRole('button', { name: 'Xuất Excel' }));
  const lines = (await readXlsx(file.to)).filter((r) => r.some((c) => String(c ?? '').includes(PRODUCT)));
  check(lines.some((r) => r.includes(Number(p.closing)) && r.includes(Number(p.increase))), `Dòng Excel: ${JSON.stringify(lines)}`);
});

await rec.tc('ST-WH-37', async () => {
  await owner.goto(`${BASE}/warehouse/report?from=${tomorrow()}&to=${today()}`);
  await saw(owner, 'Chọn kỳ báo cáo hợp lệ (từ ngày ≤ đến ngày).');
  await owner.goto(`${BASE}/warehouse/report?from=${today()}&to=${tomorrow()}`);
  await saw(owner, 'Kỳ báo cáo không được sau hôm nay.');
});

// ---------------------------------------------------------------- Kiểm kê
async function openCountForm(page) {
  await page.goto(`${BASE}/warehouse/counts`);
  await settle(page);
  await page.getByRole('button', { name: 'Lập phiếu kiểm kê' }).click();
  const dlg = page.getByRole('dialog').last();
  // Gõ / quét đủ mã vạch: dòng được thêm ngay, không cần chọn trong danh sách
  await dlg.getByLabel('Thêm biến thể cần kiểm (tên, màu, size, mã vạch)').fill(data.vM.barcode);
  await dlg.getByLabel(`Thực đếm ${ITEM_M}`).waitFor();
  return dlg;
}
async function chooseReason(page, dlg, reason) {
  await dlg.getByLabel(`Lý do ${ITEM_M}`).click();
  await page.getByRole('option', { name: reason, exact: true }).click();
}
const lastCount = async (page = owner) => (await must(page, 'GET', '/warehouse/counts')).sort((a, b) => b.count_id - a.count_id)[0];

await rec.tc('ST-WH-38', async () => {
  const before = await stockOf(M);
  const dlg = await openCountForm(owner);
  await dlg.getByLabel(`Thực đếm ${ITEM_M}`).fill(String(before.stock - 1));
  await dlg.getByRole('row').filter({ hasText: ITEM_M }).getByText('-1', { exact: true }).waitFor();
  await chooseReason(owner, dlg, 'Thất lạc / mất');
  await dlg.getByRole('button', { name: 'Xác nhận kiểm kê' }).click();
  await saw(owner, 'Đã xác nhận kiểm kê, tồn đã cập nhật.');
  check((await lastCount()).status === 'CONFIRMED', 'Phiếu kiểm kê chưa xác nhận');
  const after = await stockOf(M);
  check(after.stock === before.stock - 1, `Tồn ${before.stock}→${after.stock}`);
  const hist = await must(owner, 'GET', `/warehouse/history/${M}`);
  const rows = hist.items || hist.movements || hist;
  check(rows.some((m) => Number(m.quantity_change ?? m.change ?? m.delta) === -1 && Number(m.balance_after) === after.stock), 'Lịch sử tồn không có dòng kiểm kê −1');
});

await rec.tc('ST-WH-39', async () => {
  const before = await stockOf(M);
  const dlg = await openCountForm(owner);
  await dlg.getByLabel(`Thực đếm ${ITEM_M}`).fill(String(before.stock - 2));
  await dlg.getByText('1 mặt hàng chưa nhập số đếm hoặc chưa chọn lý do').waitFor();
  check(await dlg.getByRole('button', { name: 'Xác nhận kiểm kê' }).isDisabled(), 'Thiếu lý do mà vẫn xác nhận được');
  check(await dlg.getByRole('button', { name: 'Lưu nháp' }).isDisabled(), 'Thiếu lý do mà vẫn lưu nháp được');
  const blocked = await fails(owner, 'POST', '/warehouse/counts', { note: '', requestKey: randomUUID(), lines: [{ detailId: M, counted: before.stock - 2, reason: null, note: null }] });
  check(blocked.message === `Dòng #${M} lệch -2: cần chọn lý do chênh lệch.`, `Câu báo: ${blocked.message}`);
  await owner.keyboard.press('Escape');
  check((await stockOf(M)).stock === before.stock, 'Tồn bị đổi');
});

await rec.tc('ST-WH-40', async () => {
  const before = await stockOf(M);
  let dlg = await openCountForm(family);
  await dlg.getByLabel(`Thực đếm ${ITEM_M}`).fill(String(before.stock - 1));
  await chooseReason(family, dlg, 'Hàng hư hỏng');
  await dlg.getByRole('button', { name: 'Gửi chủ cửa hàng' }).click();
  await saw(family, 'Đã gửi phiếu kiểm kê cho chủ cửa hàng.');
  const first = await lastCount(family);
  check(first.status === 'PENDING_CONFIRMATION' && (await stockOf(M)).stock === before.stock, `Phiếu ${first.status}, tồn đổi`);
  // Owner không duyệt: Hủy phiếu (trang Kiểm kê không có nút Từ chối)
  await owner.goto(`${BASE}/warehouse/counts?id=${first.count_id}`);
  await owner.getByRole('dialog').getByRole('button', { name: 'Hủy phiếu' }).click();
  await owner.getByRole('dialog').last().getByRole('button', { name: 'Xác nhận', exact: true }).click();
  await settle(owner);
  check((await must(owner, 'GET', `/warehouse/counts/${first.count_id}`)).status === 'CANCELLED', 'Phiếu chưa bị hủy');
  check((await stockOf(M)).stock === before.stock, 'Hủy phiếu mà tồn đổi');
  // Phiếu thứ hai: Owner duyệt
  dlg = await openCountForm(family);
  await dlg.getByLabel(`Thực đếm ${ITEM_M}`).fill(String(before.stock - 1));
  await chooseReason(family, dlg, 'Hàng hư hỏng');
  await dlg.getByRole('button', { name: 'Gửi chủ cửa hàng' }).click();
  await saw(family, 'Đã gửi phiếu kiểm kê cho chủ cửa hàng.');
  const second = await lastCount(family);
  await owner.goto(`${BASE}/warehouse/counts?id=${second.count_id}`);
  await owner.getByRole('dialog').getByRole('button', { name: 'Duyệt và cập nhật tồn' }).click();
  await saw(owner, 'Đã xác nhận kiểm kê, tồn đã cập nhật.');
  check((await stockOf(M)).stock === before.stock - 1, 'Tồn chưa theo số đếm');
});

await rec.tc('ST-WH-41', async () => {
  const before = await stockOf(M);
  const dlg = await openCountForm(family);
  await dlg.getByLabel(`Thực đếm ${ITEM_M}`).fill(String(before.stock));
  await dlg.getByRole('button', { name: 'Gửi chủ cửa hàng' }).click();
  await saw(family, 'Đã gửi phiếu kiểm kê cho chủ cửa hàng.');
  const stale = await lastCount(family);
  // Tồn đổi sau lúc đếm (Owner kiểm kê trực tiếp −1, thay cho một lần bán hàng)
  await countTo(M, before.stock - 1);
  await owner.goto(`${BASE}/warehouse/counts?id=${stale.count_id}`);
  const box = owner.getByRole('dialog').last();
  await box.getByText(/Có dòng đã phát sinh biến động sau lúc đếm/).waitFor({ timeout: WAIT_MS });
  check(await box.getByRole('button', { name: 'Duyệt và cập nhật tồn' }).isDisabled(), 'Phiếu cũ vẫn duyệt được');
  const blocked = await fails(owner, 'POST', `/warehouse/counts/${stale.count_id}/confirm`);
  check(blocked.code === 'COUNT_STALE' && blocked.message.startsWith('Tồn đã thay đổi sau khi đếm (') && blocked.message.endsWith('Không ghi đè bằng số đếm cũ: hãy mở phiếu, lưu lại để lấy số hệ thống mới và kiểm tra lại số đếm.'), `Câu báo: ${blocked.message}`);
  check((await stockOf(M)).stock === before.stock - 1, 'Tồn bị ghi đè bằng số đếm cũ');
  state.staleMsg = blocked.message;
  keep();
  await must(owner, 'POST', `/warehouse/counts/${stale.count_id}/cancel`, {});
});

// ================================================================ WH-Location
const NEW_RACK = 'ST-B';
const SAMPLE_TIER = 'Kệ hàng mẫu';
const NEW_RACK_TIERS = 3;
const LOC_MSG = {
  saved: 'Đã lưu cấu hình kho.',
  moved: 'Đã sắp xếp vị trí.',
  requested: 'Đã gửi, chờ chủ cửa hàng xác nhận. Vị trí trong kho chưa thay đổi.',
  approved: 'Đã xác nhận, kho đã cập nhật.',
  cancelled: 'Đã hủy yêu cầu. Vị trí trong kho giữ nguyên.',
  info: 'Đã lưu thông tin vị trí.'
};
async function openLocations(page, query = '') {
  await page.goto(`${BASE}/warehouse/locations${query}`);
  await settle(page);
  await page.getByText('Sơ đồ kho 2D').first().waitFor({ timeout: WAIT_MS });
}
// Khi đang sửa bố cục, nút tầng có thêm biểu tượng bút chì (nhãn "edit") đứng trước tên tầng
const tierButton = (page, name) => page.getByRole('button', { name: new RegExp(`(^|\\s)${name}\\b`) }).first();
/** Tầng theo tên hiện trên sơ đồ: tên riêng, hoặc mã kệ + số tầng khi tầng chưa đặt tên. */
async function tierOf(name) {
  const snap = await snapshot();
  const rackCode = (t) => snap.racks.find((r) => r.rack_id === t.rack_id)?.rack_code;
  return snap.tiers.find((t) => t.is_active && (t.level_name || `${rackCode(t)}${t.level_number}`) === name);
}
const rackOf = async (code) => (await snapshot()).racks.find((r) => r.rack_code === code && r.is_active);
/** Các tầng đang có Đen M (kho chỉ ghi có/không, không đếm số theo tầng). */
const shelvesOfM = async () => (await snapshot()).locations.filter((l) => l.detail_id === M && Number(l.quantity) > 0).map((l) => l.shelf_level_id);
/** Bước chuẩn bị (API): Đen M chỉ nằm ở tầng `name`. */
async function placeMOn(name) {
  const tier = await tierOf(name);
  const rows = (await snapshot()).locations.filter((l) => l.detail_id === M && Number(l.quantity) > 0);
  if (rows.length === 1 && rows[0].shelf_level_id === tier.shelf_level_id) return;
  const move = (fromLocationId) =>
    must(owner, 'POST', '/warehouse/moves', { detailId: M, fromLocationId, toShelfId: tier.shelf_level_id, description: '', photoKeys: [], requestKey: randomUUID() });
  if (!rows.length) return move(null);
  for (const r of rows) if (r.shelf_level_id !== tier.shelf_level_id) await move(r.product_location_id);
}
async function editLayout(page) {
  await page.getByRole('button', { name: 'Sửa bố cục kho' }).click();
  await page.getByRole('button', { name: 'Xong' }).waitFor();
}
async function rackForm(page, code, direction, reference) {
  await page.getByRole('button', { name: 'Thêm kệ' }).click();
  const dlg = page.getByRole('dialog').last();
  await dlg.getByLabel('Mã kệ').fill(code);
  if (direction) {
    await dlg.getByLabel('Đặt kệ ở đâu?').click();
    await page.getByRole('option', { name: direction, exact: true }).click();
    await dlg.getByLabel('So với kệ').click();
    await page.getByRole('option', { name: `Kệ ${reference}`, exact: true }).click();
  }
  return dlg;
}
/** Mở hộp thoại chuyển vị trí của Đen M (từ chi tiết tồn kho: "Xếp / chuyển vị trí"). */
async function moveForm(page, fromName, toName) {
  await openLocations(page, `?variant=${M}`);
  await page.getByRole('button', { name: 'Xếp / chuyển vị trí' }).first().click();
  const dlg = page.getByRole('dialog').last();
  await dlg.getByLabel('Chuyển từ').click();
  await page.getByRole('option', { name: new RegExp(fromName) }).first().click();
  await dlg.getByLabel('Chuyển đến').click();
  await page.getByRole('option', { name: new RegExp(toName) }).first().click();
  return dlg;
}

await rec.tc('ST-WH-42', async () => {
  await countTo(M, STOCK_FOR_TESTS);
  await openLocations(owner);
  await owner.getByText(`Kệ ${RACK}`, { exact: true }).first().waitFor();
  await owner.getByLabel('Tìm vị trí theo sản phẩm / màu / size').fill(`${PRODUCT} ${COLOR} ${SIZE_M}`);
  await owner.getByRole('option', { name: new RegExp(ITEM_M) }).first().click();
  check(new URL(owner.url()).searchParams.get('variant') === String(M), 'Chưa chọn được Đen M ở ô tìm vị trí');
  await tierButton(owner, TIER_NAMES[0]).click();
  await owner.getByText(`Vị trí ${TIER_NAMES[0]}`, { exact: false }).first().waitFor();
  await owner.getByText(ITEM_M).first().waitFor();
});

await rec.tc('ST-WH-43', async () => {
  await placeMOn(TIER_NAMES[0]);
  if (await rackOf(NEW_RACK)) await must(owner, 'DELETE', `/warehouse/racks/${(await rackOf(NEW_RACK)).rack_id}`);
  await openLocations(owner);
  await editLayout(owner);
  const dlg = await rackForm(owner, NEW_RACK, 'Bên phải', RACK);
  await dlg.getByRole('button', { name: 'Lưu', exact: true }).click();
  await saw(owner, LOC_MSG.saved);
  const a = await rackOf(RACK);
  const b = await rackOf(NEW_RACK);
  check(b && Number(b.coordinate_x) > Number(a.coordinate_x) && Number(b.coordinate_y) === Number(a.coordinate_y), `Kệ ${NEW_RACK} không nằm bên phải ${RACK}: ${JSON.stringify(b)}`);
  // Kệ mới chưa có tầng: thêm 3 tầng bằng nút "Thêm tầng" của kệ đó
  const box = owner.getByText(`Kệ ${NEW_RACK}`, { exact: true }).locator('xpath=ancestor::*[.//button[normalize-space()="Thêm tầng"]][1]');
  await box.getByRole('button', { name: 'Thêm tầng' }).click();
  const add = owner.getByRole('dialog').last();
  await add.getByLabel('Số tầng muốn thêm').fill(String(NEW_RACK_TIERS));
  await add.getByRole('button', { name: 'Lưu', exact: true }).click();
  await saw(owner, `Đã thêm ${NEW_RACK_TIERS} tầng.`);
  const tiers = (await snapshot()).tiers.filter((t) => t.rack_id === b.rack_id && t.is_active).map((t) => `${NEW_RACK}${t.level_number}`).sort();
  check(JSON.stringify(tiers) === JSON.stringify(['ST-B1', 'ST-B2', 'ST-B3']), `Tầng của ${NEW_RACK}: ${tiers}`);
});

await rec.tc('ST-WH-44', async () => {
  const count = (await snapshot()).racks.length;
  await openLocations(owner);
  await editLayout(owner);
  let dlg = await rackForm(owner, RACK.toLowerCase(), 'Bên phải', NEW_RACK);
  await dlg.getByRole('button', { name: 'Lưu', exact: true }).click();
  await dlg.getByText(`Mã kệ ${RACK.toLowerCase()} đã tồn tại. Hãy chọn mã khác hoặc sửa kệ hiện có.`).waitFor({ timeout: WAIT_MS });
  await dlg.getByLabel('Mã kệ').fill('KỆ 1!');
  await dlg.getByLabel('Mã kệ').blur();
  await dlg.getByText('Mã kệ chỉ gồm chữ, số, dấu cách, dấu - hoặc _.').waitFor();
  await dlg.getByLabel('Mã kệ').fill('');
  await dlg.getByLabel('Mã kệ').blur();
  await dlg.getByText('Nhập mã kệ.').waitFor();
  check((await snapshot()).racks.length === count, 'Có kệ mới bị tạo');
  await owner.keyboard.press('Escape');
});

await rec.tc('ST-WH-45', async () => {
  // Đặt kệ ST-B chồng lên kệ ST-A (máy chủ kiểm tra vị trí, giống khi kéo thả)
  const a = await rackOf(RACK);
  const b = await rackOf(NEW_RACK);
  const blocked = await fails(owner, 'PUT', `/warehouse/racks/${b.rack_id}`, { code: NEW_RACK, zone: '', x: Number(a.coordinate_x), y: Number(a.coordinate_y), active: true });
  state.overlapMsg = blocked.message;
  keep();
  check(/ST-A/.test(blocked.message || ''), `Câu báo: ${blocked.message}`);
  const same = await rackOf(NEW_RACK);
  check(Number(same.coordinate_x) === Number(b.coordinate_x) && Number(same.coordinate_y) === Number(b.coordinate_y), 'Kệ ST-B bị dời chỗ');
});

await rec.tc('ST-WH-46', async () => {
  await placeMOn(TIER_NAMES[0]);
  const a = await rackOf(RACK);
  await openLocations(owner);
  await editLayout(owner);
  // Kệ còn hàng: nút Xóa kệ bị khóa, máy chủ cũng chặn
  const blocked = await fails(owner, 'DELETE', `/warehouse/racks/${a.rack_id}`);
  check(/^Kệ ST-A còn \d+ mặt hàng nên chưa xóa được\. Hãy chuyển hết hàng sang kệ khác rồi xóa\.$/.test(blocked.message), `Câu báo: ${blocked.message}`);
  const t1 = await tierOf(TIER_NAMES[0]);
  const tierBlocked = await fails(owner, 'DELETE', `/warehouse/racks/${a.rack_id}/tiers/${t1.shelf_level_id}`);
  check(/^Tầng ST-A1 còn \d+ mặt hàng nên chưa xóa được\. Hãy chuyển hết hàng sang tầng khác rồi xóa\.$/.test(tierBlocked.message), `Câu báo: ${tierBlocked.message}`);
  await owner.keyboard.press('Escape');
  // Tầng 2 của ST-B: đặt Đầy + đổi tên (giao diện: bấm vào tầng khi đang sửa bố cục)
  await openLocations(owner);
  await editLayout(owner);
  await tierButton(owner, `${NEW_RACK}2`).click();
  const dlg = owner.getByRole('dialog').last();
  await dlg.getByLabel(/^Tên tầng/).fill(SAMPLE_TIER);
  await dlg.getByLabel('Trạng thái tầng').click();
  await owner.getByRole('option', { name: 'Đã đầy', exact: true }).click();
  await dlg.getByRole('button', { name: 'Lưu', exact: true }).click();
  await saw(owner, LOC_MSG.saved);
  await owner.getByText(SAMPLE_TIER).first().waitFor();
  const full = await tierOf(SAMPLE_TIER);
  check(full.status === 'FULL', `Trạng thái ${full.status}`);
  const into = await fails(owner, 'POST', '/warehouse/moves', { detailId: M, fromLocationId: null, toShelfId: full.shelf_level_id, description: '', photoKeys: [], requestKey: randomUUID() });
  check(into.message === 'Chỉ được đưa hàng vào tầng đang hoạt động và còn chỗ.', `Câu báo: ${into.message}`);
});

await rec.tc('ST-WH-47', async () => {
  await placeMOn(TIER_NAMES[0]);
  const before = await stockOf(M);
  const to = await tierOf(`${NEW_RACK}1`);
  const from = await tierOf(TIER_NAMES[0]);
  const dlg = await moveForm(owner, TIER_NAMES[0], `${NEW_RACK}1`);
  await dlg.getByRole('button', { name: 'Lưu vị trí' }).click();
  await saw(owner, LOC_MSG.moved);
  const now = await shelvesOfM();
  check(now.includes(to.shelf_level_id) && !now.includes(from.shelf_level_id), `Đen M đang ở tầng ${now}`);
  check((await stockOf(M)).stock === before.stock, 'Chuyển vị trí làm đổi tồn');
  // Nguồn không còn hàng / đích trùng chỗ cũ: máy chủ chặn
  const oldRow = (await snapshot()).locations.find((l) => l.detail_id === M && l.shelf_level_id === to.shelf_level_id);
  const same = await fails(owner, 'POST', '/warehouse/moves', { detailId: M, fromLocationId: oldRow.product_location_id, toShelfId: to.shelf_level_id, description: '', photoKeys: [], requestKey: randomUUID() });
  check(same.message === 'Vị trí nguồn và đích phải khác nhau.', `Câu báo: ${same.message}`);
  const hist = await must(owner, 'GET', `/warehouse/history/${M}?kind=move`);
  check(JSON.stringify(hist).includes(`${NEW_RACK}1`), 'Lịch sử vị trí không có lần chuyển sang ST-B1');
});

await rec.tc('ST-WH-48', async () => {
  await placeMOn(`${NEW_RACK}1`);
  const from = await tierOf(`${NEW_RACK}1`);
  const to = await tierOf(TIER_NAMES[0]);
  const dlg = await moveForm(family, `${NEW_RACK}1`, TIER_NAMES[0]);
  await dlg.getByRole('button', { name: 'Gửi yêu cầu' }).click();
  await saw(family, LOC_MSG.requested);
  check((await shelvesOfM()).includes(from.shelf_level_id), 'Family gửi yêu cầu mà vị trí đã đổi');
  await openLocations(owner);
  await tierButton(owner, `${NEW_RACK}1`).click();
  await owner.getByRole('button', { name: 'Xác nhận', exact: true }).first().click();
  await saw(owner, LOC_MSG.approved);
  const now = await shelvesOfM();
  check(now.includes(to.shelf_level_id) && !now.includes(from.shelf_level_id), `Đen M đang ở tầng ${now}`);
});

await rec.tc('ST-WH-49', async () => {
  await placeMOn(TIER_NAMES[0]);
  const before = await shelvesOfM();
  const dlg = await moveForm(family, TIER_NAMES[0], `${NEW_RACK}1`);
  await dlg.getByRole('button', { name: 'Gửi yêu cầu' }).click();
  await saw(family, LOC_MSG.requested);
  await openLocations(owner);
  await tierButton(owner, TIER_NAMES[0]).click();
  await owner.getByRole('button', { name: 'Hủy', exact: true }).first().click();
  await saw(owner, LOC_MSG.cancelled);
  check(JSON.stringify(await shelvesOfM()) === JSON.stringify(before), 'Hủy yêu cầu mà vị trí đổi');
  check(!(await snapshot()).locations.some((l) => l.detail_id === M && l.pending_action), 'Yêu cầu vẫn còn chờ');
});

await rec.tc('ST-WH-50', async () => {
  await placeMOn(TIER_NAMES[0]);
  await openLocations(owner);
  await tierButton(owner, TIER_NAMES[0]).click();
  await owner.getByRole('button', { name: 'Sửa mô tả / ảnh' }).first().click();
  const dlg = owner.getByRole('dialog').last();
  await dlg.getByLabel('Mô tả thực tế (không bắt buộc)').fill('Ngăn trái');
  const input = dlg.locator('input[type=file]');
  await input.setInputFiles({ name: 'qua-lon.png', mimeType: 'image/png', buffer: Buffer.alloc(6 * 1024 * 1024, 1) });
  await dlg.getByText('Ảnh tối đa 5 MB.').waitFor();
  await input.setInputFiles({ name: 'ngan-trai.png', mimeType: 'image/png', buffer: await owner.screenshot({ type: 'png', clip: { x: 0, y: 0, width: 200, height: 150 } }) });
  await dlg.getByRole('button', { name: 'Bỏ ảnh' }).first().waitFor({ timeout: WAIT_MS });
  await dlg.getByRole('button', { name: 'Lưu thông tin' }).click();
  await saw(owner, LOC_MSG.info);
  const t = await tierOf(TIER_NAMES[0]);
  const snap = await snapshot();
  const row = snap.locations.find((l) => l.detail_id === M && l.shelf_level_id === t.shelf_level_id);
  check(row.description === 'Ngăn trái', `Mô tả ${row.description}`);
  check(snap.images.some((i) => i.product_location_id === row.product_location_id), 'Ảnh chưa lưu');
  await openLocations(owner);
  await tierButton(owner, TIER_NAMES[0]).click();
  await owner.getByText('Ngăn trái').first().waitFor();
});


// ---------------------------------------------------------------- Dọn dữ liệu test (chạy đủ, hoặc đặt ST_CLEANUP=1)
if (!process.env.ST_ONLY || process.env.ST_CLEANUP) {
  try {
    for (const d of await documents())
      if (d.receipt_type === 'PURCHASE_ORDER' && d.manufacturer_name === SUPPLIER && d.status === 'CONFIRMED')
        await api(owner, 'POST', `/warehouse/documents/${d.receipt_id}/cancel`, { reason: 'ST dọn dữ liệu' });
    await countTo(M, 0);
    await countTo(L, 0);
    console.log('Đã dọn: hủy phiếu đặt ST còn chờ, kiểm kê hàng ST về 0.');
  } catch (e) {
    console.log(`Dọn dữ liệu chưa xong: ${e.message}`);
  }
}

rec.save();
await browser.close();
