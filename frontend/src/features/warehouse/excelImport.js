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
  ['salePrice', 'Giá bán (không bắt buộc)']
];
// Nhà cung cấp chọn trên phiếu, không đọc từ file Excel (file cũ còn cột này thì bỏ qua).

// Các trường chỉ có ở phiếu đặt hàng
export const ORDER_ONLY_FIELDS = ['unitPrice', 'salePrice', 'category'];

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
  /** Đường dẫn đầy đủ của danh mục, vd "Nữ > Áo > Áo thun". */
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

/**
 * Danh mục ghi trong Excel chưa khớp đúng danh mục nào: dò đường dẫn "Cha > Con > Cháu" từ gốc xuống.
 *  - Phần đầu đã có thì dùng lại.
 *  - Tên tầng tiếp theo nằm gọn trong tên một danh mục cuối đã có cùng nhánh ("Áo polo" ~ "Áo Polo Nam") → dùng luôn danh mục đó.
 *  - Phần còn thiếu sẽ được tạo (từ danh mục lớn tới danh mục con). Tên mới trùng một danh mục ở nhánh khác (tên danh mục
 *    không được trùng) thì thêm phần tên của danh mục cha theo cách đặt tên đang dùng: "Áo thun" trong "Áo Nam" → "Áo thun Nam".
 * Trả { use: { categoryId, path } } | { create: { parentId, names, path } } | { error, withinId? }.
 * withinId: danh mục đã dò tới được (để đoán danh mục con bên dưới theo tên sản phẩm).
 */
export function planNewCategory(text, allCategories = []) {
  const names = String(text || '')
    .split('>')
    .map((x) => x.trim().replace(/\s+/g, ' '))
    .filter(Boolean);
  if (names.length < 2)
    return {
      error: `Danh mục “${text}” chưa có trong THORS. Ghi đủ đường dẫn từ danh mục lớn tới danh mục con (ví dụ Áo > Áo Nam > Áo polo) để app tự tạo.`
    };
  const active = allCategories.filter((c) => !c.status || c.status === 'ACTIVE');
  const hasChild = new Set(active.map((c) => c.parentId).filter((id) => id != null));
  let parentId = null;
  let parentName = '';
  let i = 0;
  for (; i < names.length; i++) {
    const hit = allCategories.find((c) => (c.parentId ?? null) === parentId && matchText(c.categoryName) === matchText(names[i]));
    if (!hit) break;
    if (hit.status && hit.status !== 'ACTIVE')
      return { error: `Danh mục “${hit.categoryName}” đang ngưng hoạt động. Hãy bật lại ở trang Danh mục trước.`, withinId: parentId };
    parentId = hit.categoryId;
    parentName = hit.categoryName;
  }
  if (i === names.length) return { error: `Danh mục “${names.join(' > ')}” còn danh mục con bên dưới.`, withinId: parentId };
  const done = names.slice(0, i);
  // "Áo polo" trong nhánh đã có "Áo Polo Nam" (danh mục cuối) → dùng danh mục đã có, không tạo thêm
  if (parentId != null && i === names.length - 1) {
    const want = words(names[i]);
    const near = active.filter(
      (c) => c.parentId === parentId && !hasChild.has(c.categoryId) && want.every((w) => words(c.categoryName).includes(w))
    );
    if (near.length === 1) return { use: { categoryId: near[0].categoryId, path: [...done, near[0].categoryName].join(' > ') } };
  }
  const missing = [];
  for (const name of names.slice(i)) {
    if (name.length > 100) return { error: `Tên danh mục “${name.slice(0, 30)}…” quá dài.` };
    let finalName = name;
    /** Tên danh mục này đã có ở đâu trong hệ thống chưa (tên danh mục không được trùng). */
    const taken = (n) => allCategories.some((c) => matchText(c.categoryName) === matchText(n));
    if (taken(finalName)) {
      const own = words(finalName);
      const extra = String(parentName)
        .split(/\s+/)
        .filter((w) => w && !own.includes(words(w)[0]));
      if (extra.length) finalName = `${finalName} ${extra.join(' ')}`;
      if (!extra.length || taken(finalName) || finalName.length > 100)
        return {
          error: `Đã có danh mục tên “${name}” ở nhánh khác. Tên danh mục không được trùng, hãy ghi đúng đường dẫn của danh mục đó hoặc đổi tên.`,
          withinId: parentId
        };
    }
    missing.push(finalName);
    parentName = finalName;
  }
  return { create: { parentId, names: missing, path: [...done, ...missing].join(' > ') } };
}

// Từ đồng nghĩa hay gặp trong tên hàng (so không dấu)
const SYNONYMS = { jean: ['jin'], jin: ['jean'], thun: ['phong'], phong: ['thun'] };
/** Tách chữ thành các từ không dấu, chữ thường. */
const words = (v) => headerText(v).split(' ').filter(Boolean);

/**
 * Đoán danh mục cuối cho hàng mới theo tên sản phẩm, khi file không ghi danh mục (hoặc ghi danh mục lớn còn danh mục con).
 * So từng chữ (không dấu) của tên với đường dẫn danh mục và tên các sản phẩm đang nằm trong danh mục đó; chữ càng hiếm
 * càng có trọng số cao (chữ "áo" có ở mọi danh mục áo nên gần như không tính). Hai danh mục điểm bằng nhau thì không đoán.
 * withinId: chỉ xét các danh mục nằm dưới danh mục này. Trả { categoryId, categoryName } hoặc null.
 */
export function guessCategory(productName, leafCategories = [], variants = [], allCategories = [], withinId = null) {
  let leaves = leafCategories;
  if (withinId != null) {
    const parentOf = new Map(allCategories.map((c) => [c.categoryId, c.parentId ?? null]));
    /** Danh mục {@code id} có nằm trong nhánh danh mục withinId không. */
    const under = (id) => {
      for (let x = parentOf.get(id), guard = 0; x != null && guard < 20; x = parentOf.get(x), guard++) if (x === withinId) return true;
      return false;
    };
    leaves = leaves.filter((c) => under(c.categoryId));
  }
  if (!leaves.length) return null;
  const names = new Map();
  variants.forEach((v) => {
    if (v.category_id == null) return;
    if (!names.has(v.category_id)) names.set(v.category_id, new Set());
    names.get(v.category_id).add(v.product_name);
  });
  // Tên sản phẩm cũ so cả dấu ("lỗ" khác "lỡ"); tên danh mục so không dấu
  const exactWords = (v) => matchText(v).split(/[^\p{L}\p{N}]+/u).filter(Boolean);
  const docs = leaves.map((c) => ({
    c,
    own: new Set(words(c.categoryName)),
    products: new Set([...(names.get(c.categoryId) || [])].flatMap(exactWords))
  }));
  /** Trọng số của một từ: từ càng hiếm trong các danh mục thì càng cao (từ có ở mọi nơi gần như 0). */
  const weight = (forms, field) => {
    const n = Math.max(...forms.map((f) => docs.filter((d) => d[field].has(f)).length));
    return n ? Math.log(1 + docs.length / n) : 0;
  };
  const want = [...new Set(words(productName))];
  const wantExact = [...new Set(exactWords(productName))];
  // Tên danh mục quyết định trước; tên các sản phẩm đang có trong danh mục chỉ để phân định khi hòa điểm
  const scored = docs
    .map((d) => {
      let own = 0;
      for (const w of want) {
        const forms = [w, ...(SYNONYMS[w] || [])];
        if (forms.some((f) => d.own.has(f))) own += weight(forms, 'own');
      }
      let products = 0;
      for (const w of wantExact) if (d.products.has(w)) products += weight([w], 'products');
      return { c: d.c, score: own * 100 + products };
    })
    .sort((a, b) => b.score - a.score);
  const [best, second] = scored;
  if (!best || best.score < 0.2 || (second && best.score - second.score < 1e-9)) return null;
  return { categoryId: best.c.categoryId, categoryName: best.c.categoryName };
}

/** Chuẩn hóa chữ để so khớp: bỏ khoảng trắng thừa, chữ thường (giữ dấu). */
export const matchText = (v) =>
  String(v ?? '')
    .normalize('NFKC')
    .trim()
    .replace(/\s+/g, ' ')
    .toLocaleLowerCase('vi');

/** Chuẩn hóa tên cột để nhận dạng: bỏ dấu, đ → d, chỉ giữ chữ và số. */
const headerText = (v) =>
  matchText(v)
    .normalize('NFD')
    .replace(/[\u0300-\u036f]/g, '')
    .replace(/đ/g, 'd')
    .replace(/[^a-z0-9]+/g, ' ')
    .trim();

/**
 * Đoán cột nào trong file là trường nào (tên hàng, màu, size, số lượng...) theo tên cột ở dòng tiêu đề.
 *
 * @param header các ô của dòng tiêu đề
 * @returns tên trường → số thứ tự cột (chuỗi rỗng = không có)
 */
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

/**
 * Đoán dòng tiêu đề trong 30 dòng đầu: dòng nhận ra được nhiều cột nhất.
 *
 * @returns số thứ tự dòng tiêu đề
 */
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

/**
 * Đọc số nguyên trong khoảng minimum..maximum; sai thì báo lỗi kèm tên ô.
 *
 * @param value   giá trị ô
 * @param label   tên ô trong câu báo
 * @param minimum nhỏ nhất
 * @param maximum lớn nhất
 */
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

/** Giá trị ô của trường {@code key} trong một dòng (trường chưa gán cột thì chuỗi rỗng). */
const read = (row, mapping, key) =>
  mapping[key] === '' || mapping[key] == null
    ? ''
    : row.cells[Number(mapping[key])] ?? '';

/**
 * KIỂM TRA DỮ LIỆU EXCEL trước khi điền vào phiếu: mỗi dòng phải khớp một màu/size (hoặc là hàng mới
 * kèm danh mục), số lượng / đơn giá hợp lệ; với phiếu nhập / trả còn phải khớp dòng của phiếu nguồn.
 * Dòng trùng có thể gộp; hàng đã có trên phiếu thì thay hoặc cộng thêm (existingMode).
 *
 * @param rows    các dòng đã đọc từ file
 * @param mapping trường → cột
 * @param options loại phiếu, danh sách màu/size, dòng nguồn, dòng đang có, cách xử lý trùng, danh mục
 * @returns các dòng đã kiểm (kèm lỗi từng dòng), lỗi chung, nhóm dòng trùng, các dòng điền được vào phiếu
 */
export function checkImport(
  rows,
  mapping,
  {
    type,
    variants,
    sourceItems = [],
    currentItems = [],
    mergeDuplicates = false,
    existingMode = '',
    priceMode = '',
    // Danh mục con đang hoạt động [{categoryId, categoryName}] — để nhận cột Danh mục của hàng mới
    leafCategories = [],
    // Mọi danh mục (để dò đường dẫn và tự tạo phần danh mục còn thiếu)
    allCategories = []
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
        // Nhận cả dấu › (trang Danh mục hiển thị "Áo › Áo Nam") lẫn >
        const categoryText = String(read(row, mapping, 'category')).trim().replace(/\s*[›>]\s*/g, ' > ');
        // Khớp theo đường dẫn đầy đủ "Cha > Con" (như ô chọn trong file mẫu), hoặc tên danh mục con nếu chỉ có một
        const byLeaf = leafCategories.filter((c) => matchText(c.leafName) === matchText(categoryText));
        const picked = row.categoryId ? leafCategories.find((c) => String(c.categoryId) === String(row.categoryId)) : undefined;
        let category =
          picked ||
          (categoryText &&
            (leafCategories.find((c) => matchText(c.categoryName) === matchText(categoryText)) ||
              (byLeaf.length === 1 ? byLeaf[0] : undefined)));
        const salePriceText = String(read(row, mapping, 'salePrice')).trim();
        const newErrors = [];
        if (!productName || !colorText || !sizeText) newErrors.push('Hàng mới cần đủ Tên sản phẩm, Màu và Size.');
        if (colorText.length > 30) newErrors.push('Màu tối đa 30 ký tự.');
        if (sizeText.length > 10) newErrors.push('Size tối đa 10 ký tự.');
        if (productName.length > 200) newErrors.push('Tên sản phẩm tối đa 200 ký tự.');
        if (productIds.length > 1) newErrors.push('Có nhiều sản phẩm cùng tên trong THORS. Hãy chọn lại biến thể.');
        // Sản phẩm mới: dùng danh mục trong file; danh mục chưa có thì app tự tạo theo đường dẫn; file không ghi
        // (hoặc ghi danh mục còn danh mục con) thì app tự đoán danh mục theo tên sản phẩm.
        let newCategory = null;
        let guessed = false;
        if (!productIds.length && !category) {
          const plan = categoryText ? planNewCategory(categoryText, allCategories) : null;
          if (plan?.use) category = leafCategories.find((c) => c.categoryId === plan.use.categoryId) || { ...plan.use, categoryName: plan.use.path };
          else if (plan?.create) newCategory = plan.create;
          else {
            const guess = guessCategory(productName, leafCategories, variants, allCategories, plan?.withinId ?? null);
            if (guess) {
              category = guess;
              guessed = true;
            } else
              newErrors.push(
                plan?.error
                  ? `${plan.error} Chọn danh mục ở ô bên dưới.`
                  : 'App chưa đoán được danh mục cho hàng mới này. Chọn danh mục ở ô bên dưới.'
              );
          }
        }
        let salePrice = null;
        if (salePriceText) {
          try {
            salePrice = integer(salePriceText, 'Giá bán VNĐ', 0, 999999999999);
          } catch (e) {
            newErrors.push(e.message);
          }
        }
        if (!productIds.length && !category && !newCategory) row = { ...row, needsCategory: true };
        if (newErrors.length) errors.push(...newErrors);
        else {
          errors.push(
            productIds.length
              ? 'Màu/size mới của sản phẩm đã có. App sẽ tự thêm vào sản phẩm đó.'
              : newCategory
                ? `Hàng mới. App sẽ tự tạo danh mục ${newCategory.names.map((n) => `“${n}”`).join(', ')} (${newCategory.path}) rồi tạo hàng.`
                : `Hàng mới, ${guessed ? 'app tự chọn' : 'vào'} danh mục ${category.categoryName}.`
          );
          row = {
            ...row,
            newItem: {
              productName,
              color: colorText,
              size: sizeText,
              productId: productIds[0] ?? null,
              categoryId: productIds.length || !category ? null : category.categoryId,
              categoryPath: productIds.length ? null : newCategory?.path || category?.categoryName || null,
              newCategory: productIds.length ? null : newCategory,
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
      errors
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
          `Cộng thêm ${variants.find((v) => v.detail_id === i.detailId)?.product_name || 'sản phẩm'} vượt giới hạn số lượng cho phép (${limit ?? 1000000}).`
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