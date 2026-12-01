// Các mục hiện trong menu "Kho cửa hàng". Kiểm kê (/warehouse/counts) và Báo cáo tồn kho
// (/warehouse/report) vẫn có route nhưng không hiện trong menu.
export const warehouseMenu = [
  ['inventory', 'Tồn kho'],
  ['orders', 'Đặt hàng nhập'],
  ['receipts', 'Nhập hàng'],
  ['returns', 'Trả hàng nhà cung cấp'],
  ['suppliers', 'Nhà cung cấp'],
  ['locations', 'Vị trí lưu kho']
];
export const statusLabel = {
  DRAFT: 'Nháp',
  PENDING_CONFIRMATION: 'Chờ xác nhận',
  APPROVED: 'Chờ xuất trả',
  CONFIRMED: 'Đã xác nhận',
  REJECTED: 'Từ chối',
  CANCELLED: 'Đã hủy',
  CLOSED: 'Đã đóng',
  AVAILABLE: 'Còn chỗ',
  FULL: 'Đã đầy',
  BLOCKED: 'Tạm khóa',
  MAINTENANCE: 'Bảo trì'
};
export const typeLabel = { PURCHASE_ORDER: 'Phiếu đặt hàng', RECEIPT: 'Phiếu nhập hàng', SUPPLIER_RETURN: 'Phiếu trả hàng nhà cung cấp' };
// Supplier returns: approval and physical dispatch are separate steps.
const returnStatusLabel = { PENDING_CONFIRMATION: 'Chờ duyệt', APPROVED: 'Chờ xuất trả', CONFIRMED: 'Đã xuất trả' };
// Receipts: only what matters on the receiving page – waiting, received, cancelled.
const receiptStatusLabel = {
  DRAFT: 'Chờ nhập hàng',
  PENDING_CONFIRMATION: 'Chờ chủ cửa hàng xác nhận',
  APPROVED: 'Nhập kho',
  CONFIRMED: 'Đã nhận',
  REJECTED: 'Đã hủy',
  CANCELLED: 'Đã hủy'
};
export const statusText = (status, type) =>
  (type === 'SUPPLIER_RETURN' && returnStatusLabel[status]) ||
  (type === 'RECEIPT' && receiptStatusLabel[status]) ||
  statusLabel[status] ||
  status;
// Receipt line still returnable: received − dispatched (confirmed) returns. See returnableQty.
// Money/goods coming back from the supplier after dispatch; separate from the document status.
// Supplier return list: one combined status (document step + money) instead of two columns.
export const returnStages = [
  ['DRAFT', 'Nháp', 'default'],
  ['PENDING_CONFIRMATION', 'Chờ duyệt', 'warning'],
  ['APPROVED', 'Chờ xuất trả', 'info'],
  ['UNPAID', 'Chờ NCC trả tiền', 'warning'],
  ['PARTIAL', 'NCC trả một phần', 'info'],
  ['DONE', 'Hoàn tất', 'success'],
  ['REJECTED', 'Từ chối', 'error'],
  ['CANCELLED', 'Đã hủy', 'default']
];
export const returnStage = (d) =>
  d.status !== 'CONFIRMED'
    ? d.status
    : Number(d.unsettled_amount || 0) <= 0
      ? 'DONE'
      : Number(d.settled_amount || 0) > 0
        ? 'PARTIAL'
        : 'UNPAID';
export const settlementStatusLabel = {
  NOT_APPLICABLE: 'Chưa xuất trả',
  UNSETTLED: 'NCC chưa trả',
  PARTIAL: 'NCC trả một phần',
  SETTLED: 'NCC đã trả đủ'
};
export const settlementTypeLabel = {
  PAYMENT: 'Thanh toán',
  REFUND: 'Nhận hoàn tiền',
  DEBT_OFFSET: 'Giảm công nợ',
  CREDIT_HOLD: 'Giữ tiền đối trừ',
  CREDIT_USE: 'Dùng tiền đối trừ',
  EXCHANGE: 'Đổi hàng'
};
export const paymentMethodLabel = { CASH: 'Tiền mặt', BANK_TRANSFER: 'Chuyển khoản' };
// Only dispatched returns (handled_quantity) reduce it; approved returns waiting for dispatch do not.
// Dòng phiếu nhập đã nhập kho thiếu (hàng mất trong cửa hàng): phiếu giữ số và tiền theo phiếu (quantity),
// kho chỉ cộng số đã đếm (scanned_quantity). Chỉ dùng cho phiếu nhập đã xác nhận.
export const lostLine = (i) =>
  i.expected_quantity != null &&
  Number(i.expected_quantity) === Number(i.quantity) &&
  Number(i.scanned_quantity) < Number(i.quantity);
// Số thực sự đã vào kho (đã dán tem) của một dòng phiếu nhập đã xác nhận.
export const stockedQty = (i) => (lostLine(i) ? Number(i.scanned_quantity) : Number(i.quantity));
// Phiếu nhập đã nhập kho: đã xếp hết lên kệ chưa (mọi dòng có hàng vào kho đều không còn hàng "chưa xếp vị trí").
// Cùng cách tính với nhãn "Đã xếp hết" trên từng dòng phiếu. variants = danh sách biến thể trong snapshot kho.
export const receiptShelved = (d, variants) =>
  (d.items || []).every((i) => {
    if (!stockedQty(i)) return true;
    const v = (variants || []).find((x) => x.detail_id === i.detail_id);
    return !v || Number(v.unassigned_quantity || 0) <= 0;
  });
// Còn được trả NCC: theo số thực nhận với NCC (quantity) trừ số đã trả.
export const returnableQty = (i) => Math.max(0, Number(i.quantity) - Number(i.handled_quantity || 0));
// Số của một dòng phiếu nhập đang nằm trong phiếu trả chưa xuất (nháp / chờ duyệt / chờ xuất trả).
// exceptId: bỏ qua phiếu trả đang sửa. Dùng để không lập phiếu trả trùng cho cùng số hàng.
export const reservedReturnQty = (documents, sourceItemId, exceptId) =>
  documents
    .filter(
      (d) =>
        d.receipt_type === 'SUPPLIER_RETURN' &&
        ['DRAFT', 'PENDING_CONFIRMATION', 'APPROVED'].includes(d.status) &&
        d.receipt_id !== exceptId
    )
    .flatMap((d) => d.items || [])
    .filter((i) => i.source_receipt_item_id === sourceItemId)
    .reduce((n, i) => n + Number(i.quantity || 0), 0);
export const money = (v) => new Intl.NumberFormat('vi-VN', { style: 'currency', currency: 'VND' }).format(Number(v || 0));
export const number = (v) => new Intl.NumberFormat('vi-VN').format(Number(v || 0));
export const variantLabel = (v) => `${v.product_name} · ${v.color} · ${v.size}`;
export const docCode = (d) =>
  `${d.receipt_type === 'PURCHASE_ORDER' ? 'PD' : d.receipt_type === 'RECEIPT' ? 'PN' : 'PT'}${String(d.receipt_id).padStart(5, '0')}`;
export const totalQty = (d) => (d.items || []).reduce((n, i) => n + Number(i.quantity), 0);
export const handledQty = (d) => (d.items || []).reduce((n, i) => n + Number(i.handled_quantity), 0);
// Search helpers: ignore case and Vietnamese accents ("giay dep" finds "Giày Dép"); every typed word must match.
export const plainText = (s) =>
  String(s ?? '')
    .normalize('NFD')
    .replace(/[\u0300-\u036f]/g, '')
    .replace(/đ/g, 'd')
    .replace(/Đ/g, 'D')
    .toLowerCase()
    .trim();
export const textMatches = (text, input) => {
  const hay = plainText(text);
  return plainText(input)
    .split(/\s+/)
    .filter(Boolean)
    .every((w) => hay.includes(w));
};
// Giờ:phút ngày/tháng/năm, không hiện giây (vd 17:18 29/11/2026)
export const when = (v) => {
  if (!v) return '—';
  const d = new Date(v);
  const time = d.toLocaleTimeString('vi-VN', { hour: '2-digit', minute: '2-digit', hour12: false });
  return `${time} ${d.toLocaleDateString('vi-VN', { day: '2-digit', month: '2-digit', year: 'numeric' })}`;
};
/** Tên tầng chủ cửa hàng đặt; chưa đặt thì mã kệ + số tầng (vd A2). */
export const tierName = (rack, tier) => tier?.level_name?.trim() || `${rack?.rack_code || '?'}${tier?.level_number ?? ''}`;
export const locationLabel = (data, id) => {
  const t = data.tiers.find((x) => x.shelf_level_id === id);
  const r = data.racks.find((x) => x.rack_id === t?.rack_id);
  return t && r ? tierName(r, t) : 'Chưa xếp vị trí';
};
// Receiving progress of a purchase order, derived by the backend from confirmed receipts.
export const progressLabel = {
  NOT_APPLICABLE: 'Chưa áp dụng',
  NOT_RECEIVED: 'Chưa nhận',
  PARTIAL: 'Nhận một phần',
  RECEIVED: 'Đã nhận đủ',
  CLOSED_SHORT: 'Đã nhận thiếu'
};
export const progressColor = {
  NOT_APPLICABLE: 'default',
  NOT_RECEIVED: 'info',
  PARTIAL: 'warning',
  RECEIVED: 'success',
  CLOSED_SHORT: 'error'
};
// One combined state for the purchase-order list: document status + receiving progress.
// Confirmed orders collapse to 4 states; draft/pending/rejected keep their document status.
export const orderStateLabel = {
  WAITING: 'Chờ nhận hàng',
  RECEIVED: 'Đã nhận đủ',
  CLOSED_SHORT: 'Đã nhận thiếu',
  CANCELLED: 'Đã hủy',
  DRAFT: 'Nháp',
  PENDING_CONFIRMATION: 'Chờ xác nhận',
  REJECTED: 'Từ chối'
};
export const orderStateColor = {
  WAITING: 'warning',
  RECEIVED: 'success',
  CLOSED_SHORT: 'error',
  CANCELLED: 'default',
  DRAFT: 'default',
  PENDING_CONFIRMATION: 'info',
  REJECTED: 'error'
};
// Combined state; the backend sends it as `state`, computed here too so the list never shows raw codes.
// An order closed with nothing received counts as cancelled.
export const orderState = (d) => {
  if (d.state && orderStateLabel[d.state]) return d.state;
  if (d.status === 'CANCELLED') return 'CANCELLED';
  if (d.progress === 'CLOSED_SHORT') return Number(d.fulfilled_quantity) > 0 ? 'CLOSED_SHORT' : 'CANCELLED';
  if (d.progress === 'RECEIVED') return 'RECEIVED';
  if (['NOT_RECEIVED', 'PARTIAL'].includes(d.progress) || d.status === 'CONFIRMED') return 'WAITING';
  return d.status;
};
export const orderCode = (id) => `PD${String(id).padStart(5, '0')}`;
export const supplierKey = (v) =>
  String(v || '')
    .trim()
    .replace(/\s+/g, ' ')
    .toLocaleLowerCase('vi');
// Inventory (Tồn kho)
export const movementLabel = {
  RECEIPT: 'Nhập hàng',
  ORDER_OUT: 'Xuất bán',
  SUPPLIER_RETURN: 'Trả nhà cung cấp',
  ADJUSTMENT: 'Điều chỉnh kiểm kê',
  RESTOCK: 'Khách trả, nhập lại',
  MOVE: 'Chuyển vị trí'
};
export const stockStateLabel = { IN: 'Còn hàng', LOW: 'Sắp hết', OUT: 'Hết hàng' };
export const stockStateColor = { IN: 'success', LOW: 'warning', OUT: 'error' };
export const countCode = (id) => `KK${String(id).padStart(5, '0')}`;
export const countReasonLabel = {
  COUNT_ERROR: 'Sai lệch ghi nhận trước đây',
  DAMAGED: 'Hàng hư hỏng',
  LOST: 'Thất lạc / mất',
  FOUND: 'Tìm thấy hàng',
  MISSING_DOCUMENT: 'Quên lập phiếu (nhập/bán/trả)'
};
// Danh mục từ API kho (category_id, category_name, parent_id) -> dạng ô lọc cây danh mục CategoryTreeSelect
export const warehouseCategories = (rows = []) =>
  rows.map((c) => ({ categoryId: c.category_id, categoryName: c.category_name, parentId: c.parent_id ?? null }));
// Mã sản phẩm SP + 5 số mã sản phẩm, khớp WarehouseInventory.productCode ở backend.
export const productCode = (id) => `SP${String(id).padStart(5, '0')}`;
// Hàng lỗi (mỗi chiếc lỗi một dòng trong bảng product_unit), khớp WarehouseDefects ở backend.
export const defectSourceLabel = { SUPPLIER: 'Lỗi từ nhà cung cấp', WAREHOUSE: 'Hư trong kho', CUSTOMER: 'Khách trả lại' };
export const defectStatusLabel = { OPEN: 'Đang lỗi', FIXED: 'Đã sửa', DISCARDED: 'Đã bỏ', RETURNED: 'Đã trả NCC', SOLD: 'Đã bán' };
export const defectStatusColor = { OPEN: 'error', FIXED: 'success', DISCARDED: 'default', RETURNED: 'warning', SOLD: 'default' };
export const skuLabel = (v) => `${v.product_code} · #${v.detail_id}`;
// Where a stock-card row's source document opens (existing pages, prefilled by id).
export const docLink = (m) =>
  ({
    PURCHASE_ORDER: `/warehouse/orders?id=${m.doc_id}`,
    RECEIPT: `/warehouse/receipts?id=${m.doc_id}`,
    SUPPLIER_RETURN: `/warehouse/returns?id=${m.doc_id}`,
    ONLINE_ORDER: `/orders/${m.doc_id}`,
    IN_STORE_ORDER: `/in-store-sales/history/${m.doc_id}`,
    CUSTOMER_RETURN: `/returns`,
    STOCK_COUNT: `/warehouse/counts?id=${m.doc_id}`
  })[m.doc_kind];
