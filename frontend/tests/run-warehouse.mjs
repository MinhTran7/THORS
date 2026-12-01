// Pure-logic checks for the purchase-order Excel import (no browser, no backend, no database).
import assert from 'node:assert/strict';
import { checkImport, inferMapping } from '../src/features/warehouse/excelImport.js';

const variants = [
  { detail_id: 1, product_id: 10, product_name: 'Áo thun', color: 'Đen', size: 'M' },
  { detail_id: 2, product_id: 10, product_name: 'Áo thun', color: 'Đen', size: 'L' },
  { detail_id: 3, product_id: 11, product_name: 'Quần jean', color: 'Xanh', size: '30' }
];
const mapping = { ...inferMapping([]), productName: '0', color: '1', size: '2', quantity: '3', unitPrice: '4' };
const rows = (...data) => data.map((cells, i) => ({ rowNumber: i + 2, cells }));
const check = (input, options = {}) =>
  checkImport(input, mapping, { type: 'PURCHASE_ORDER', variants, currentItems: [], ...options });

let passed = 0;
const test = (name, fn) => {
  fn();
  passed++;
  console.log(`✓ ${name}`);
};

test('rows match variants by name/color/size (case/space-insensitive, accents kept)', () => {
  const r = check(rows(['Áo thun', 'Đen', 'M', '10', '50000'], ['QUẦN  jean', 'xanh', '30', '5', '70000']));
  assert.equal(r.valid, true);
  assert.deepEqual(
    r.items.map((i) => [i.detailId, i.quantity, i.unitPrice]),
    [
      [1, 10, 50000],
      [3, 5, 70000]
    ]
  );
});

const leafCategories = [
  { categoryId: 7, categoryName: 'Nữ > Áo thun', leafName: 'Áo thun' },
  { categoryId: 8, categoryName: 'Nam > Áo thun', leafName: 'Áo thun' },
  { categoryId: 9, categoryName: 'Nam > Quần', leafName: 'Quần' }
];
const newMapping = { ...mapping, category: '5', salePrice: '6' };
const checkNew = (input) =>
  checkImport(input, newMapping, { type: 'PURCHASE_ORDER', variants, currentItems: [], leafCategories });

test('unknown goods are never added silently: they wait for "Tạo hàng mới"', () => {
  const r = checkNew(rows(['Áo mới', 'Đỏ', 'M', '3', '1000', 'Nữ > Áo thun', '250000']));
  assert.equal(r.valid, false);
  assert.match(r.rows[0].errors[0], /Hàng mới chưa có trong THORS/);
  assert.deepEqual(r.newItems, [
    { productName: 'Áo mới', color: 'Đỏ', size: 'M', productId: null, categoryId: 7, salePrice: 250000 }
  ]);
});

test('a brand-new product needs a category that exists in THORS', () => {
  assert.match(checkNew(rows(['Áo mới', 'Đỏ', 'M', '3', '1000', '', ''])).rows[0].errors[0], /cần Danh mục/);
  assert.match(checkNew(rows(['Áo mới', 'Đỏ', 'M', '3', '1000', 'Váy', ''])).rows[0].errors[0], /không có trong THORS/);
  // Leaf name alone is accepted only when it is unique ("Áo thun" exists under Nam and Nữ)
  assert.match(checkNew(rows(['Áo mới', 'Đỏ', 'M', '3', '1000', 'Áo thun', ''])).rows[0].errors[0], /không có trong THORS/);
  assert.equal(checkNew(rows(['Quần mới', 'Đen', '31', '3', '1000', 'quần', ''])).newItems[0].categoryId, 9);
});

test('a new colour/size of an existing product is added to that product (category not needed, sale price optional)', () => {
  const r = checkNew(rows(['Áo thun', 'Trắng', 'M', '3', '1000', '', '']));
  assert.deepEqual(r.newItems, [{ productName: 'Áo thun', color: 'Trắng', size: 'M', productId: 10, categoryId: null, salePrice: null }]);
});

test('sale price and category are ignored for goods that already exist', () => {
  const r = checkNew(rows(['Áo thun', 'Đen', 'M', '3', '1000', 'Không có', 'abc']));
  assert.equal(r.valid, true);
  assert.equal(r.newItems.length, 0);
});

test('duplicate rows in the file are not summed silently', () => {
  const dup = rows(['Áo thun', 'Đen', 'M', '10', '50000'], ['Áo thun', 'Đen', 'M', '5', '50000']);
  assert.equal(check(dup).valid, false);
  const merged = check(dup, { mergeDuplicates: true });
  assert.equal(merged.valid, true);
  assert.equal(merged.items[0].quantity, 15);
});

test('merging duplicates with different prices requires a decision', () => {
  const r = check(rows(['Áo thun', 'Đen', 'M', '10', '50000'], ['Áo thun', 'Đen', 'M', '5', '48000']), { mergeDuplicates: true });
  assert.equal(r.valid, false);
  assert.ok(r.rows[0].errors.some((e) => /đơn giá khác nhau/.test(e)));
});

test('Excel combined with hand-picked lines asks how to treat overlaps', () => {
  const currentItems = [
    { detailId: 1, quantity: 4, unitPrice: 50000 },
    { detailId: 2, quantity: 6, unitPrice: 52000 }
  ];
  const input = rows(['Áo thun', 'Đen', 'M', '10', '50000'], ['Quần jean', 'Xanh', '30', '5', '70000']);
  const undecided = check(input, { currentItems });
  assert.equal(undecided.valid, false);
  assert.equal(undecided.conflicts, 1);

  const replaced = check(input, { currentItems, existingMode: 'replace' });
  assert.equal(replaced.valid, true);
  assert.deepEqual(
    replaced.items.map((i) => [i.detailId, i.quantity]),
    [
      [1, 10],
      [2, 6],
      [3, 5]
    ]
  );

  const added = check(input, { currentItems, existingMode: 'add' });
  assert.equal(added.items.find((i) => i.detailId === 1).quantity, 14);

  const kept = check(input, { currentItems, existingMode: 'keep' });
  assert.equal(kept.items.find((i) => i.detailId === 1).quantity, 4);
  assert.equal(kept.items.length, 3);
});

test('adding to an existing line with another price needs an explicit price choice', () => {
  const currentItems = [{ detailId: 1, quantity: 4, unitPrice: 50000 }];
  const input = rows(['Áo thun', 'Đen', 'M', '10', '45000']);
  const undecided = check(input, { currentItems, existingMode: 'add' });
  assert.equal(undecided.valid, false);
  assert.equal(undecided.priceConflicts, 1);
  const keepPrice = check(input, { currentItems, existingMode: 'add', priceMode: 'current' });
  assert.deepEqual([keepPrice.items[0].quantity, keepPrice.items[0].unitPrice], [14, 50000]);
  const filePrice = check(input, { currentItems, existingMode: 'add', priceMode: 'file' });
  assert.equal(filePrice.items[0].unitPrice, 45000);
});

test('receipt import cannot exceed the remaining quantity of the order line', () => {
  const sourceItems = [{ receipt_item_id: 7, detail_id: 1, quantity: 100, handled_quantity: 60, unit_price: 50000 }];
  const r = checkImport(rows(['Áo thun', 'Đen', 'M', '50']), mapping, { type: 'RECEIPT', variants, sourceItems, currentItems: [] });
  assert.equal(r.valid, false);
  assert.match(r.rows[0].errors.join(' '), /vượt phần còn được nhập/);
  const ok = checkImport(rows(['Áo thun', 'Đen', 'M', '40']), mapping, { type: 'RECEIPT', variants, sourceItems, currentItems: [] });
  assert.equal(ok.valid, true);
  assert.equal(ok.items[0].unitPrice, 50000, 'receipt price comes from the order line');
});

console.log(`\n${passed} warehouse import checks passed.`);
