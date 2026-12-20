// Các mục hiện trong menu "Kho cửa hàng". Kiểm kê (/warehouse/counts) và Báo cáo tồn kho
// (/warehouse/report) vẫn có route nhưng không hiện trong menu.
export const warehouseMenu = [
  ['inventory', 'Tồn kho'],
  ['orders', 'Đơn đặt hàng'],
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
  MAINTENANCE: 'Bảo trì'
};
export const typeLabel = { PURCHASE_ORDER: 'Phiếu đặt hàng', RECEIPT: 'Phiếu nhập hàng', SUPPLIER_RETURN: 'Phiếu trả hàng nhà cung cấp' };
// Phiếu đặt hàng: nháp chia "chưa gửi" / "đã gửi" chủ cửa hàng (cùng tab Nháp); không có "Từ chối".
// CONFIRMED = đã chốt đặt với nhà cung cấp (hàng chưa chắc đã về) → "Đã đặt hàng", không dùng "Đã xác nhận" dễ hiểu nhầm
const orderStatusLabel = { DRAFT: 'Nháp - chưa gửi', PENDING_CONFIRMATION: 'Nháp - đã gửi', CONFIRMED: 'Đã đặt hàng', REJECTED: 'Đã hủy' };
// Phiếu trả NCC: không còn bước "Chờ xuất trả" (xác nhận là xuất trả luôn). Phiếu APPROVED cũ (nếu còn) hiện là Nháp.
const returnStatusLabel = { PENDING_CONFIRMATION: 'Chờ duyệt', APPROVED: 'Nháp', CONFIRMED: 'Đã xuất trả' };
// Receipts: only what matters on the receiving page – waiting, received, cancelled.
const receiptStatusLabel = {
  DRAFT: 'Chờ nhập hàng',
  PENDING_CONFIRMATION: 'Chờ chủ cửa hàng xác nhận',
  APPROVED: 'Nhập kho',
  CONFIRMED: 'Hoàn tất', // giống trang Phiếu nhập hàng
  REJECTED: 'Đã hủy',
  CANCELLED: 'Đã hủy'
};
/**
 * Nhãn phiếu nháp (đặt hàng / nhập hàng): người nhà lưu nháp = "Nháp - chưa gửi", đã gửi chủ cửa hàng
 * (PENDING_CONFIRMATION) = "Nháp - đã gửi" (chủ cửa hàng xem thì ghi "Family gửi"),
 * phiếu chủ cửa hàng tự lập = "Nháp". Phiếu không còn nháp: null.
 * Phiếu nhập người nhà đã kiểm số lượng và gửi: người nhà thấy "Đã kiểm - chờ chủ xác nhận",
 * chủ cửa hàng thấy "Family đã kiểm - chờ xác nhận" (không phải nháp).
 */
export const draftLabel = (d, owner = false) =>
  d.status === 'PENDING_CONFIRMATION'
    ? owner
      ? d.receipt_type === 'RECEIPT'
        ? 'Family đã kiểm - chờ xác nhận'
        : 'Family đặt - chờ xác nhận'
      : d.receipt_type === 'RECEIPT'
        ? 'Đã kiểm - chờ chủ xác nhận'
        : 'Nháp - đã gửi'
    : d.status === 'DRAFT'
      ? d.creator_role === 'OWNER'
        ? 'Nháp'
        : 'Nháp - chưa gửi'
      : null;
/** Tên trạng thái hiển thị của phiếu, theo loại phiếu (trả / nhập / đặt), không có thì tên chung. */
export const statusText = (status, type) =>
  (type === 'SUPPLIER_RETURN' && returnStatusLabel[status]) ||
  (type === 'RECEIPT' && receiptStatusLabel[status]) ||
  (type === 'PURCHASE_ORDER' && orderStatusLabel[status]) ||
  statusLabel[status] ||
  status;
// Receipt line still returnable: received − dispatched (confirmed) returns. See returnableQty.
// Money/goods coming back from the supplier after dispatch; separate from the document status.
// Supplier return list: one combined status (document step + money) instead of two columns.
export const returnStages = [
  ['DRAFT', 'Nháp', 'default'],
  ['PENDING_CONFIRMATION', 'Chờ duyệt', 'warning'],
  ['UNPAID', 'Chờ NCC trả tiền', 'warning'],
  ['PARTIAL', 'NCC trả một phần', 'info'],
  ['DONE', 'Hoàn tất', 'success'],
  ['CANCELLED', 'Đã hủy', 'default']
];
/**
 * Tab của phiếu trả ở danh sách: DRAFT (nháp, đã gửi, chờ xuất trả), CANCELLED (đã hủy / bị từ chối cũ),
 * phiếu đã xuất trả thì theo tiền NCC: DONE (xong), PARTIAL (trả một phần), UNPAID (chưa trả).
 */
export const returnStage = (d) =>
  // Phiếu người nhà đã gửi duyệt (giống Đặt hàng / Nhập hàng) và phiếu cũ đã duyệt chưa xuất trả: vẫn ở tab Nháp
  ['PENDING_CONFIRMATION', 'APPROVED'].includes(d.status)
    ? 'DRAFT'
    : d.status === 'REJECTED'
      ? 'CANCELLED' // không còn "Từ chối": phiếu bị từ chối cũ xếp vào Đã hủy
      : d.status !== 'CONFIRMED'
        ? d.status
        : Number(d.unsettled_amount || 0) <= 0
          ? 'DONE'
          : Number(d.settled_amount || 0) > 0
            ? 'PARTIAL'
            : 'UNPAID';
/**
 * Nhãn phiếu trả ở tab Nháp, tách chủ cửa hàng / người nhà như Đặt hàng và Nhập hàng:
 * người nhà gửi duyệt = "Nháp - đã gửi" (người nhà) / "Family trả hàng - chờ duyệt" (chủ cửa hàng);
 * người nhà chưa gửi = "Nháp - chưa gửi"; chủ cửa hàng tự lập = "Nháp".
 * Phiếu người nhà bị chủ cửa hàng hủy: người nhà thấy "Chủ cửa hàng đã hủy" (chủ cửa hàng không thấy phiếu này).
 * Còn lại: null (dùng nhãn theo tab).
 */
export const returnDraftLabel = (d, owner) =>
  !owner && d.creator_role !== 'OWNER' && ['CANCELLED', 'REJECTED'].includes(d.status)
    ? 'Chủ cửa hàng đã hủy'
    : d.status === 'PENDING_CONFIRMATION'
      ? owner
        ? 'Family trả hàng - chờ duyệt'
        : 'Nháp - đã gửi'
      : d.status === 'DRAFT' && d.creator_role !== 'OWNER'
        ? 'Nháp - chưa gửi'
        : null;
/**
 * Tên trạng thái của một phiếu (đặt hàng / nhập hàng / trả NCC) theo người đang xem, giống hệt các trang
 * Đặt hàng nhập, Phiếu nhập hàng, Trả hàng NCC: chủ cửa hàng không thấy nhãn của người nhà và ngược lại.
 * Dùng ở chỗ gộp nhiều loại phiếu (lịch sử nhà cung cấp).
 */
export const docStatusLabel = (d, owner) => {
  if (d.receipt_type === 'PURCHASE_ORDER') {
    if (d.status === 'DRAFT' && d.creator_role === 'OWNER') return 'Nháp';
    if (d.status === 'PENDING_CONFIRMATION') return owner ? 'Family đặt - chờ xác nhận' : 'Nháp - đã gửi';
    return statusText(d.status, d.receipt_type);
  }
  if (d.receipt_type === 'RECEIPT') {
    if (owner && d.status === 'APPROVED' && d.receive_request) return 'Xác nhận nhập hàng - family gửi';
    return draftLabel(d, owner) || statusText(d.status, d.receipt_type);
  }
  if (d.receipt_type === 'SUPPLIER_RETURN') {
    const stage = returnStage(d);
    return returnDraftLabel(d, owner) || returnStages.find(([v]) => v === stage)?.[1] || statusText(d.status, d.receipt_type);
  }
  return statusText(d.status, d.receipt_type);
};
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
  i.expected_quantity != null && Number(i.expected_quantity) === Number(i.quantity) && Number(i.scanned_quantity) < Number(i.quantity);
// Số thực sự đã vào kho (đã dán tem) của một dòng phiếu nhập đã xác nhận.
export const stockedQty = (i) => (lostLine(i) ? Number(i.scanned_quantity) : Number(i.quantity));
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
/** Định dạng tiền VNĐ, vd 120000 → 120.000 ₫. */
export const money = (v) => new Intl.NumberFormat('vi-VN', { style: 'currency', currency: 'VND' }).format(Number(v || 0));
/** Định dạng số kiểu Việt Nam, vd 1200 → 1.200. */
export const number = (v) => new Intl.NumberFormat('vi-VN').format(Number(v || 0));
/** Tên hiển thị một màu/size: "Tên sản phẩm · Màu · Size". */
export const variantLabel = (v) => `${v.product_name} · ${v.color} · ${v.size}`;
// Trạng thái sản phẩm / biến thể đang bán
const SELLING = 'ACTIVE';
/**
 * Hàng ngừng kinh doanh: sản phẩm ẩn hoặc biến thể tắt. Bảng chọn hàng có variant_status, snapshot kho dùng status.
 * Không có thông tin trạng thái (hàng vừa tạo nhanh) thì coi là đang bán.
 */
export const stoppedVariant = (v) =>
  Boolean(v) && ((v.product_status ?? SELLING) !== SELLING || (v.variant_status ?? v.status ?? SELLING) !== SELLING);
/** Sản phẩm ẩn → Danh sách sản phẩm, tab "Đã ẩn", tìm đúng mã #ID; chỉ biến thể tắt → trang sửa sản phẩm đó. */
export const productHidden = (v) => (v.product_status ?? SELLING) !== SELLING;
/**
 * Link để bật bán lại hàng ngừng kinh doanh: sản phẩm ẩn → danh sách sản phẩm ẩn; biến thể tắt → trang sửa sản phẩm.
 */
export const enableLink = (v) =>
  productHidden(v) ? `/products?${new URLSearchParams({ tab: 'INACTIVE', q: `#${v.product_id}` })}` : `/products/${v.product_id}/edit`;
/** Mã hiển thị của phiếu: PD (đặt), PN (nhập), PT (trả) + 5 chữ số. */
export const docCode = (d) =>
  `${d.receipt_type === 'PURCHASE_ORDER' ? 'PD' : d.receipt_type === 'RECEIPT' ? 'PN' : 'PT'}${String(d.receipt_id).padStart(5, '0')}`;
/** Tổng số lượng các dòng của phiếu. */
export const totalQty = (d) => (d.items || []).reduce((n, i) => n + Number(i.quantity), 0);
/** Tổng số đã xử lý (đã nhận / đã trả) các dòng của phiếu. */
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
/** Chữ có chứa MỌI từ người dùng gõ không (không phân biệt hoa thường, bỏ dấu). */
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
/** Tên tầng theo id (vd A2); không tìm thấy thì "Chưa xếp vị trí". */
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
// Confirmed orders collapse to 4 states. Tab Nháp gồm cả "Nháp - chưa gửi" và "Nháp - đã gửi";
// không có "Từ chối" (phiếu cũ hiện là Đã hủy).
export const orderStateLabel = {
  WAITING: 'Chờ nhận hàng',
  RECEIVED: 'Đã nhận đủ',
  CLOSED_SHORT: 'Đã nhận thiếu',
  CANCELLED: 'Đã hủy',
  DRAFT: 'Nháp'
};
export const orderStateColor = {
  WAITING: 'warning',
  RECEIVED: 'success',
  CLOSED_SHORT: 'error',
  CANCELLED: 'default',
  DRAFT: 'default'
};
// Combined state; the backend sends it as `state`, computed here too so the list never shows raw codes.
// An order closed with nothing received counts as cancelled.
export const orderState = (d) => {
  if (d.state && orderStateLabel[d.state]) return d.state;
  if (['CANCELLED', 'REJECTED'].includes(d.status)) return 'CANCELLED';
  if (d.status === 'PENDING_CONFIRMATION') return 'DRAFT';
  if (d.progress === 'CLOSED_SHORT') return Number(d.fulfilled_quantity) > 0 ? 'CLOSED_SHORT' : 'CANCELLED';
  if (d.progress === 'RECEIVED') return 'RECEIVED';
  if (['NOT_RECEIVED', 'PARTIAL'].includes(d.progress) || d.status === 'CONFIRMED') return 'WAITING';
  return d.status;
};
/** Mã đơn đặt hàng, vd PD00012. */
export const orderCode = (id) => `PD${String(id).padStart(5, '0')}`;
/** Khóa so sánh tên nhà cung cấp: bỏ khoảng trắng thừa, chữ thường (giữ dấu), như backend. */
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
/** Mã phiếu kiểm kê, vd KK00012. */
export const countCode = (id) => `KK${String(id).padStart(5, '0')}`;
// Kiểm kê theo cùng quy tắc Nhập hàng (README "quy tắc Owner / Family"): không có "Từ chối" (phiếu từ chối cũ
// hiện như Đã hủy); phiếu người nhà đã gửi vẫn nằm ở tab Nháp; tên trạng thái theo người đang xem.
/** Tab của phiếu kiểm kê: nháp và đã gửi → DRAFT; bị từ chối cũ → CANCELLED; còn lại theo trạng thái. */
export const countTab = (c) =>
  ['DRAFT', 'PENDING_CONFIRMATION'].includes(c.status) ? 'DRAFT' : c.status === 'REJECTED' ? 'CANCELLED' : c.status;
/** Trạng thái để hiển thị: REJECTED cũ đổi thành CANCELLED. */
export const countStatusValue = (c) => (c.status === 'REJECTED' ? 'CANCELLED' : c.status);
/**
 * Tên trạng thái phiếu kiểm kê theo người đang xem (chủ cửa hàng thấy "Family kiểm kê - chờ xác nhận",
 * người nhà thấy "Nháp - đã gửi").
 */
export const countStatusLabel = (c, owner) => {
  if (c.status === 'DRAFT') return c.creator_role === 'OWNER' ? 'Nháp' : 'Nháp - chưa gửi';
  if (c.status === 'PENDING_CONFIRMATION') return owner ? 'Family kiểm kê - chờ xác nhận' : 'Nháp - đã gửi';
  return statusText(countStatusValue(c));
};
export const countReasonLabel = {
  COUNT_ERROR: 'Sai lệch ghi nhận trước đây',
  DAMAGED: 'Hàng hư hỏng',
  LOST: 'Thất lạc / mất',
  FOUND: 'Tìm lại hàng đã báo mất',
  MISSING_DOCUMENT: 'Quên lập phiếu (nhập/bán/trả)',
  UNKNOWN_SURPLUS: 'Thừa chưa rõ nguồn gốc'
};
// Như "cân bằng kho" ở các phần mềm khác: mọi chênh lệch sửa tồn bằng số đếm khi xác nhận, lý do chỉ để ghi nhận.
// Đếm dư: "Tìm lại hàng đã báo mất" (chỉ khi còn hàng đã báo mất chưa tìm lại, openLost = số đó) hoặc "Thừa chưa rõ
// nguồn gốc". Đếm thiếu: các lý do còn lại. "Quên lập phiếu" không còn chọn được (chỉ còn hiện ở phiếu cũ).
export const countReasonsFor = (counted, system, openLost = 0) =>
  Number(counted) > Number(system) ? [...(openLost > 0 ? ['FOUND'] : []), 'UNKNOWN_SURPLUS'] : ['COUNT_ERROR', 'DAMAGED', 'LOST'];
// Danh mục từ API kho (category_id, category_name, parent_id) -> dạng ô lọc cây danh mục CategoryTreeSelect
export const warehouseCategories = (rows = []) =>
  rows.map((c) => ({ categoryId: c.category_id, categoryName: c.category_name, parentId: c.parent_id ?? null }));
// Mã sản phẩm SP + 5 số mã sản phẩm, khớp WarehouseInventory.productCode ở backend.
export const productCode = (id) => `SP${String(id).padStart(5, '0')}`;
/** Mã kho của sản phẩm (vd SP00012). */
export const skuLabel = (v) => v.product_code;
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
