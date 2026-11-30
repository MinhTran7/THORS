export const MAX_IMPORT_ROWS = 2000;
export const MAX_DOCUMENT_LINES = 200;
export const MAX_FILE_BYTES = 5 * 1024 * 1024;

// Hàng được nhận ra bằng Tên sản phẩm + Màu + Size (file Excel không còn cột mã biến thể / mã sản phẩm).
// Danh mục và Giá bán chỉ dùng cho HÀNG MỚI chưa có trong THORS (phiếu đặt hàng); hàng đã có bỏ qua 2 cột này.
export const IMPORT_FIELDS = [
  ['productName', 'Tên sản phẩm'],
  ['color', 'Màu'],
  ['size', 'Size'],
  ['category', 'Danh mục (hàng mới)'],
  ['quantity', 'Số lượng'],
  ['unitPrice', 'Giá nhập'],
  ['salePrice', 'Giá bán (không bắt buộc)'],
  ['manufacturer', 'Nhà sản xuất / nhà cung cấp']
];

// Các trường chỉ có ở phiếu đặt hàng
export const ORDER_ONLY_FIELDS = ['unitPrice', 'salePrice', 'category', 'manufacturer'];

const aliases = {
  category: ['danh muc', 'danh muc san pham', 'loai hang', 'category'],
  salePrice: ['gia ban', 'gia ban le', 'gia ban khong bat buoc', 'sale price', 'sale_price'],
  productName: [
    'ten san pham',
    'ten hang',
    'san pham',
    'product name',
    'product'
  ],
  color: ['mau', 'mau sac', 'color', 'colour'],
  size: ['size', 'kich co', 'kich thuoc'],
  quantity: [
    'so luong',
    'so luong dat',
    'so luong thuc nhan',
    'sl',
    'sl giao',
    'sl nhap',
    'quantity',
    'qty'
  ],
  unitPrice: [
    'don gia',
    'don gia nhap',
    'gia nhap',
    'gia von',
    'unit price',
    'unit_price'
  ],
  manufacturer: [
    'nha cung cap',
    'nha san xuat',
    'nha san xuat nha cung cap',
    'ncc',
    'supplier',
    'manufacturer'
  ]
};

/**
 * Danh mục con đang hoạt động (danh mục cuối, gắn được sản phẩm) từ GET /categories.
 * categoryName = đường dẫn đầy đủ "Nữ > Áo > Áo thun" để không nhầm các danh mục con trùng tên.
 */
export function leafCategoryList(categories = []) {
  const active = categories.filter((c) => !c.status || c.status === 'ACTIVE');
  const byId = new Map(active.map((c) => [c.categoryId, c]));
  const hasChild = new Set(active.map((c) => c.parentId).filter((id) => id != null));
  const path = (c) => {
    const names = [];
    for (let x = c, guard = 0; x && guard < 10; x = byId.get(x.parentId), guard++) names.unshift(String(x.categoryName || '').trim());
    return names.join(' > ');
  };
  return active
    .filter((c) => !hasChild.has(c.categoryId))
    .map((c) => ({ categoryId: c.categoryId, categoryName: path(c), leafName: String(c.categoryName || '').trim() }))
    .sort((a, b) => a.categoryName.localeCompare(b.categoryName, 'vi'));
}

export const matchText = (v) =>
  String(v ?? '')
    .normalize('NFKC')
    .trim()
    .replace(/\s+/g, ' ')
    .toLocaleLowerCase('vi');

const headerText = (v) =>
  matchText(v)
    .normalize('NFD')
    .replace(/[\u0300-\u036f]/g, '')
    .replace(/đ/g, 'd')
    .replace(/[^a-z0-9]+/g, ' ')
    .trim();

export function inferMapping(header) {
  return Object.fromEntries(
    IMPORT_FIELDS.map(([key]) => {
      const index = header.findIndex((h) =>
        aliases[key].some((a) => headerText(a) === headerText(h))
      );

      return [key, index < 0 ? '' : String(index)];
    })
  );
}

export function guessHeader(rows) {
  let best = 0;
  let score = -1;

  rows.slice(0, 30).forEach((row, i) => {
    const map = inferMapping(row);
    const next =
      Object.values(map).filter((v) => v !== '').length +
      (map.quantity !== '' ? 4 : 0);

    if (next > score) {
      best = i;
      score = next;
    }
  });

  return best;
}

function integer(value, label, minimum, maximum) {
  const text = String(value ?? '').trim();

  if (!/^\d+$/.test(text)) {
    throw new Error(
      `${label} phải là số nguyên, không có dấu phân cách.`
    );
  }

  const number = Number(text);

  if (
    !Number.isSafeInteger(number) ||
    number < minimum ||
    number > maximum
  ) {
    throw new Error(
      `${label} phải từ ${minimum} đến ${maximum}.`
    );
  }

  return number;
}

const read = (row, mapping, key) =>
  mapping[key] === '' || mapping[key] == null
    ? ''
    : row.cells[Number(mapping[key])] ?? '';

export function checkImport(
  rows,
  mapping,
  {
    type,
    variants,
    sourceItems = [],
    currentItems = [],
    manufacturer = '',
    mergeDuplicates = false,
    existingMode = '',
    priceMode = '',
    // Danh mục con đang hoạt động [{categoryId, categoryName}] — để nhận cột Danh mục của hàng mới
    leafCategories = []
  }
) {
  const issues = [];
  const selected = rows.filter((r) => !r.skip);

  const mapped = Object.entries(mapping).filter(
    ([key, column]) =>
      column !== '' &&
      !(
        type !== 'PURCHASE_ORDER' &&
        ORDER_ONLY_FIELDS.includes(key)
      )
  );

  if (
    new Set(mapped.map(([, column]) => column)).size !== mapped.length
  ) {
    issues.push(
      'Mỗi cột Excel chỉ ghép với một trường dữ liệu. Hãy kiểm tra lại phần ghép cột.'
    );
  }

  if (mapping.quantity === '') {
    issues.push('Chọn cột Số lượng.');
  }

  if (mapping.productName === '') {
    issues.push('Chọn cột Tên sản phẩm.');
  }

  if (!selected.length) {
    issues.push('Chưa có dòng nào được chọn.');
  }

  const inspected = rows.map((row) => {
    if (row.skip) {
      return { ...row, errors: [], skipped: true };
    }

    const errors = [];
    let variant;
    let quantity;
    let unitPrice;

    const manualVariant =
      row.detailId != null && row.detailId !== '';

    if (manualVariant) {
      variant = variants.find(
        (v) => v.detail_id === Number(row.detailId)
      );
    } else {
      let found = variants;

      const id = read(row, mapping, 'detailId');
      const product = read(row, mapping, 'productId');
      const name = read(row, mapping, 'productName');
      const color = read(row, mapping, 'color');
      const size = read(row, mapping, 'size');

      if (String(id).trim()) {
        found = found.filter(
          (v) =>
            /^\d+$/.test(String(id).trim()) &&
            v.detail_id === Number(id)
        );
      } else if (String(product).trim()) {
        found = found.filter(
          (v) =>
            /^\d+$/.test(String(product).trim()) &&
            v.product_id === Number(product)
        );
      } else if (String(name).trim()) {
        found = found.filter(
          (v) => matchText(v.product_name) === matchText(name)
        );
      } else {
        found = [];
      }

      if (String(product).trim()) {
        found = found.filter(
          (v) =>
            /^\d+$/.test(String(product).trim()) &&
            v.product_id === Number(product)
        );
      }

      if (String(name).trim()) {
        found = found.filter(
          (v) => matchText(v.product_name) === matchText(name)
        );
      }

      if (String(color).trim()) {
        found = found.filter(
          (v) => matchText(v.color) === matchText(color)
        );
      }

      if (String(size).trim()) {
        found = found.filter(
          (v) => matchText(v.size) === matchText(size)
        );
      }

      if (found.length === 1) {
        variant = found[0];
      } else if (found.length === 0 && type === 'PURCHASE_ORDER') {
        // Chưa có trong THORS → hàng mới: cần đủ Tên + Màu + Size; Danh mục chỉ cần khi tên sản phẩm cũng mới.
        const productName = String(name).trim().replace(/\s+/g, ' ');
        const colorText = String(color).trim().replace(/\s+/g, ' ');
        const sizeText = String(size).trim().replace(/\s+/g, ' ');
        const sameName = variants.filter((v) => matchText(v.product_name) === matchText(productName));
        const productIds = [...new Set(sameName.map((v) => v.product_id))];
        const categoryText = String(read(row, mapping, 'category')).trim();
        // Khớp theo đường dẫn đầy đủ "Cha > Con" (như ô chọn trong file mẫu), hoặc tên danh mục con nếu chỉ có một
        const byLeaf = leafCategories.filter((c) => matchText(c.leafName) === matchText(categoryText));
        const category =
          leafCategories.find((c) => matchText(c.categoryName) === matchText(categoryText)) ||
          (byLeaf.length === 1 ? byLeaf[0] : undefined);
        const salePriceText = String(read(row, mapping, 'salePrice')).trim();
        const newErrors = [];
        if (!productName || !colorText || !sizeText) newErrors.push('Hàng mới cần đủ Tên sản phẩm, Màu và Size.');
        if (colorText.length > 30) newErrors.push('Màu tối đa 30 ký tự.');
        if (sizeText.length > 10) newErrors.push('Size tối đa 10 ký tự.');
        if (productName.length > 200) newErrors.push('Tên sản phẩm tối đa 200 ký tự.');
        if (productIds.length > 1) newErrors.push('Có nhiều sản phẩm cùng tên trong THORS. Hãy chọn lại biến thể.');
        if (!productIds.length && !categoryText) newErrors.push('Hàng mới cần Danh mục. Chọn trong danh sách của cột Danh mục.');
        else if (!productIds.length && !category)
          newErrors.push(`Danh mục “${categoryText}” không có trong THORS. Chọn trong danh sách của cột Danh mục.`);
        let salePrice = null;
        if (salePriceText) {
          try {
            salePrice = integer(salePriceText, 'Giá bán VNĐ', 0, 999999999999);
          } catch (e) {
            newErrors.push(e.message);
          }
        }
        if (newErrors.length) errors.push(...newErrors);
        else {
          errors.push('Hàng mới chưa có trong THORS. Bấm “Tạo hàng mới” phía trên để tạo.');
          row = {
            ...row,
            newItem: {
              productName,
              color: colorText,
              size: sizeText,
              productId: productIds[0] ?? null,
              categoryId: productIds.length ? null : category.categoryId,
              salePrice
            }
          };
        }
      } else {
        errors.push(
          found.length > 1
            ? 'Có nhiều biến thể phù hợp. Hãy chọn đúng màu/size.'
            : 'Không khớp sản phẩm, màu hoặc size. Hãy chọn lại biến thể.'
        );
      }
    }

    if (manualVariant && !variant) {
      errors.push('Biến thể được chọn không còn tồn tại.');
    }

    try {
      quantity = integer(
        row.quantity ?? read(row, mapping, 'quantity'),
        'Số lượng',
        1,
        1000000
      );
    } catch (e) {
      errors.push(e.message);
    }

    let source;

    if (type === 'PURCHASE_ORDER') {
      try {
        unitPrice = integer(
          row.unitPrice ?? read(row, mapping, 'unitPrice'),
          'Đơn giá VNĐ',
          0,
          999999999999
        );
      } catch (e) {
        errors.push(e.message);
      }
    } else if (variant) {
      source = sourceItems.find(
        (i) => i.detail_id === variant.detail_id
      );

      if (!source) {
        errors.push('Biến thể không thuộc phiếu đặt đã chọn.');
      } else {
        unitPrice = Number(source.unit_price);

        if (
          quantity >
          source.quantity - source.handled_quantity
        ) {
          errors.push(
            'Số lượng vượt phần còn được nhập của phiếu đặt.'
          );
        }
      }
    }

    return {
      ...row,
      variant,
      quantity,
      unitPrice,
      source,
      errors,
      supplier: String(
        read(row, mapping, 'manufacturer')
      ).trim()
    };
  });

  const groups = new Map();

  for (const row of inspected) {
    if (row.skipped || row.errors.length) continue;

    const key = row.variant.detail_id;

    if (!groups.has(key)) groups.set(key, []);
    groups.get(key).push(row);
  }

  let duplicateGroups = 0;

  for (const group of groups.values()) {
    if (group.length < 2) continue;

    duplicateGroups++;

    if (!mergeDuplicates) {
      group.forEach((r) =>
        r.errors.push(
          'Trùng biến thể. Bật gộp dòng trùng hoặc bỏ các dòng thừa.'
        )
      );
    }

    if (new Set(group.map((r) => r.unitPrice)).size > 1) {
      group.forEach((r) =>
        r.errors.push(
          'Các dòng cùng biến thể có đơn giá khác nhau. Hãy thống nhất đơn giá.'
        )
      );
    }

    const total = group.reduce(
      (n, r) => n + r.quantity,
      0
    );

    if (
      total > 1000000 ||
      (
        group[0].source &&
        total >
          group[0].source.quantity -
          group[0].source.handled_quantity
      )
    ) {
      group.forEach((r) =>
        r.errors.push(
          'Tổng số lượng sau gộp vượt giới hạn được nhập.'
        )
      );
    }
  }

  const suppliers = [
    ...new Set(
      inspected
        .filter((r) => !r.skipped && r.supplier)
        .map((r) => matchText(r.supplier))
    )
  ];

  if (
    type === 'PURCHASE_ORDER' &&
    suppliers.length > 1
  ) {
    issues.push(
      'Một phiếu đặt chỉ thuộc một nhà cung cấp. Hãy tách dữ liệu theo nhà cung cấp.'
    );
  }

  const importedManufacturer =
    inspected.find((r) => !r.skipped && r.supplier)?.supplier || '';

  if (
    type === 'PURCHASE_ORDER' &&
    importedManufacturer &&
    manufacturer.trim() &&
    matchText(importedManufacturer) !== matchText(manufacturer)
  ) {
    issues.push(
      'Nhà cung cấp trong file khác nhà cung cấp trên phiếu. Hãy kiểm tra lại.'
    );
  }

  const imports = [];

  for (const group of groups.values()) {
    if (group.some((r) => r.errors.length)) continue;

    const first = group[0];

    imports.push({
      detailId: first.variant.detail_id,
      quantity: group.reduce(
        (n, r) => n + r.quantity,
        0
      ),
      unitPrice: first.unitPrice,
      ...(first.source
        ? {
            sourceItemId: first.source.receipt_item_id,
            remaining:
              first.source.quantity -
              first.source.handled_quantity
          }
        : {})
    });
  }

  // Lines that already exist on the form: never replaced or added silently.
  const existing = new Map(currentItems.map((i) => [i.detailId, i]));
  const conflicts = imports.filter((i) => existing.has(i.detailId));
  const priceConflicts = conflicts.filter(
    (i) => Number(existing.get(i.detailId).unitPrice) !== Number(i.unitPrice)
  );

  if (conflicts.length && !existingMode) {
    issues.push(
      `Có ${conflicts.length} biến thể đã có trên phiếu. Hãy chọn cách xử lý dòng trùng với phiếu.`
    );
  }

  if (existingMode === 'add' && priceConflicts.length && !priceMode) {
    issues.push(
      `Có ${priceConflicts.length} biến thể cộng thêm nhưng đơn giá trong file khác đơn giá trên phiếu. Hãy chọn giá áp dụng.`
    );
  }

  const merged = new Map();

  for (const i of imports) {
    const old = existing.get(i.detailId);

    if (!old) continue;

    if (existingMode === 'keep') {
      merged.set(i.detailId, old);
    } else if (existingMode === 'add') {
      const quantity = Number(old.quantity || 0) + i.quantity;
      const limit = i.remaining ?? old.remaining;

      if (quantity > 1000000 || (limit != null && quantity > limit)) {
        issues.push(
          `Cộng thêm ${variants.find((v) => v.detail_id === i.detailId)?.product_name || `#${i.detailId}`} vượt giới hạn số lượng cho phép (${limit ?? 1000000}).`
        );
      }

      merged.set(i.detailId, {
        ...old,
        quantity,
        unitPrice:
          type === 'PURCHASE_ORDER' && priceMode === 'file'
            ? i.unitPrice
            : old.unitPrice
      });
    } else {
      merged.set(i.detailId, { ...old, ...i });
    }
  }

  const items = currentItems.map(
    (i) => merged.get(i.detailId) || i
  );

  for (const i of imports) {
    if (!existing.has(i.detailId)) {
      items.push(i);
    }
  }

  if (items.length > MAX_DOCUMENT_LINES) {
    issues.push(
      `Một phiếu hiện hỗ trợ tối đa ${MAX_DOCUMENT_LINES} biến thể. Hãy tách thành nhiều phiếu.`
    );
  }

  if (!imports.length) {
    issues.push('Chưa có dòng hợp lệ để đưa vào phiếu.');
  }

  const errorRows = inspected.filter(
    (r) => !r.skipped && r.errors.length
  );

  return {
    rows: inspected,
    issues,
    duplicateGroups,
    items,
    imports,
    importedManufacturer,
    replaced: conflicts.length,
    conflicts: conflicts.length,
    priceConflicts: priceConflicts.length,
    total: imports.reduce(
      (n, r) => n + r.quantity,
      0
    ),
    errorCount: errorRows.length,
    // Dòng hàng mới đủ thông tin, chờ bấm "Tạo hàng mới" (trùng Tên + Màu + Size chỉ tạo một lần)
    newItems: [
      ...new Map(
        inspected
          .filter((r) => !r.skipped && r.newItem)
          .map((r) => [
            `${matchText(r.newItem.productName)}\u0000${matchText(r.newItem.color)}\u0000${matchText(r.newItem.size)}`,
            r.newItem
          ])
      ).values()
    ],
    valid:
      issues.length === 0 &&
      errorRows.length === 0
  };
}

export const mappedValue = read;