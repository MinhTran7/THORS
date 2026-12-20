package com.thors.module.warehouse.service;

import com.thors.module.warehouse.repository.WarehouseStore;
import static com.thors.module.warehouse.repository.WarehouseStore.*;

import com.thors.module.account.entity.Account;
import java.math.BigDecimal;
import java.text.Normalizer;
import java.util.*;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Read model for purchase orders. Every number is derived from stored documents:
 *
 * <ul>
 *   <li>ordered = quantity of the order line (never rewritten by receipts);
 *   <li>received = CONFIRMED receipt lines linked to the order line. A linked line with another
 *       detail_id is reported as "substitute"; anything above the ordered quantity as "over";
 *   <li>remaining = ordered - min(ordered, received) while the order is CONFIRMED, never negative;
 *   <li>open obligation ("đang đặt") only counts CONFIRMED orders, never draft/cancelled/closed.
 * </ul>
 *
 * Supplier identity is the manufacturer_name string of the order (no supplier table): trimmed,
 * whitespace collapsed, lower-cased; accents are kept so "An" and "Ân" stay different suppliers.
 */
@Service
// Chỉ đọc: chạy chung transaction nếu đã có, không tự mở transaction mới (mỗi transaction tốn thêm ~7 lượt gửi lệnh tới DB cloud)
@Transactional(propagation = Propagation.SUPPORTS)
public class WarehouseOrders {
    private static final Set<String> HISTORY = Set.of("CONFIRMED", "CLOSED");

    private final WarehouseStore s;
    private final WarehousePolicy policy;

    /**
     * @param s      truy cập dữ liệu kho dùng chung
     * @param policy kiểm tra quyền
     */
    public WarehouseOrders(WarehouseStore s, WarehousePolicy policy) {
        this.s = s;
        this.policy = policy;
    }

    /**
     * Khóa so sánh tên nhà cung cấp: bỏ khoảng trắng thừa, chữ thường, GIỮ dấu ("An" khác "Ân").
     *
     * @param name tên nhà cung cấp
     * @return khóa; null thành chuỗi rỗng
     */
    static String supplierKey(Object name) {
        return name == null
                ? ""
                : name.toString().trim().replaceAll("\\s+", " ").toLowerCase(Locale.forLanguageTag("vi"));
    }

    /**
     * Khóa tìm kiếm: bỏ dấu tiếng Việt (đ → d), chữ thường, bỏ khoảng trắng thừa.
     *
     * @param text chữ cần chuẩn hóa
     * @return khóa; null thành chuỗi rỗng
     */
    static String searchKey(Object text) {
        if (text == null) return "";
        return Normalizer.normalize(text.toString(), Normalizer.Form.NFD)
                .replaceAll("\\p{M}", "")
                .replace('đ', 'd')
                .replace('Đ', 'D')
                .toLowerCase(Locale.ROOT)
                .replaceAll("\\s+", " ")
                .trim();
    }

    /** Mã hiển thị của đơn đặt hàng, vd PD00012. */
    static String code(int id) {
        return String.format(Locale.ROOT, "PD%05d", id);
    }

    /** One purchase-order line with everything derived from linked receipts and returns. */
    static final class LineState {
        int itemId, orderId, detailId, ordered;
        BigDecimal price;
        String orderStatus, supplier;
        Object orderDate;
        long exact, substitute, pending, returned;
        // Số lượng trên phiếu nhập đã duyệt, đang chờ kiểm hàng (chưa vào kho)
        long checking;

        long received() {
            return exact + substitute;
        }

        long fulfilled() {
            return Math.min(ordered, received());
        }

        long over() {
            return Math.max(0, received() - ordered);
        }

        long shortfall() {
            return ordered - fulfilled();
        }

        long remaining() {
            return "CONFIRMED".equals(orderStatus) ? shortfall() : 0;
        }

        long closedShort() {
            return "CLOSED".equals(orderStatus) ? shortfall() : 0;
        }
    }

    /** Tình trạng nhận hàng của mọi dòng đơn đặt (xem bản có tham số bên dưới). */
    Map<Integer, LineState> lineStates() {
        return lineStates(null);
    }

    /** onlyDetail khác null: chỉ đọc dòng phiếu đặt của đúng biến thể đó (quét mã thì nhanh hơn). */
    Map<Integer, LineState> lineStates(Integer onlyDetail) {
        String orderLine = onlyDetail == null ? "" : " AND i.detail_id=" + onlyDetail.intValue();
        String sourceLine = onlyDetail == null
                ? ""
                : " AND %s.source_receipt_item_id IN (SELECT receipt_item_id FROM stock_receipt_item WHERE detail_id="
                        + onlyDetail.intValue() + ")";
        var states = new LinkedHashMap<Integer, LineState>();
        for (var row :
                s.jdbc()
                        .queryForList(
                                """
                SELECT i.receipt_item_id,i.receipt_id,i.detail_id,i.quantity,i.unit_price,
                  r.status,r.manufacturer_name,r.receipt_date
                FROM stock_receipt_item i JOIN stock_receipt r ON r.receipt_id=i.receipt_id
                WHERE r.receipt_type='PURCHASE_ORDER'"""
                                        + orderLine
                                        + " ORDER BY i.receipt_item_id")) {
            var l = new LineState();
            l.itemId = num(row, "receipt_item_id");
            l.orderId = num(row, "receipt_id");
            l.detailId = num(row, "detail_id");
            l.ordered = num(row, "quantity");
            l.price = (BigDecimal) row.get("unit_price");
            l.orderStatus = (String) row.get("status");
            l.supplier = (String) row.get("manufacturer_name");
            l.orderDate = row.get("receipt_date");
            states.put(l.itemId, l);
        }
        var returned = new HashMap<Integer, Long>();
        for (var row :
                s.jdbc()
                        .queryForList(
                                """
                SELECT y.source_receipt_item_id AS line_id,SUM(y.quantity) AS qty
                FROM stock_receipt_item y JOIN stock_receipt t ON t.receipt_id=y.receipt_id
                WHERE t.receipt_type='SUPPLIER_RETURN' AND t.status='CONFIRMED'
                  AND y.source_receipt_item_id IS NOT NULL"""
                                        + (onlyDetail == null
                                                ? ""
                                                // trả NCC trỏ về dòng phiếu nhập; dòng nhập đó trỏ về dòng đặt của biến thể này
                                                : " AND y.source_receipt_item_id IN (SELECT x.receipt_item_id FROM stock_receipt_item x"
                                                        + " WHERE x.source_receipt_item_id IN (SELECT receipt_item_id FROM"
                                                        + " stock_receipt_item WHERE detail_id=" + onlyDetail.intValue() + "))")
                                        + " GROUP BY y.source_receipt_item_id"))
            returned.put(num(row, "line_id"), ((Number) row.get("qty")).longValue());
        for (var row :
                s.jdbc()
                        .queryForList(
                                """
                SELECT x.receipt_item_id,x.source_receipt_item_id,x.detail_id,x.quantity,r.status
                FROM stock_receipt_item x JOIN stock_receipt r ON r.receipt_id=x.receipt_id
                WHERE r.receipt_type='RECEIPT' AND x.source_receipt_item_id IS NOT NULL"""
                                        + (onlyDetail == null ? "" : String.format(sourceLine, "x")))) {
            var l = states.get(num(row, "source_receipt_item_id"));
            if (l == null) continue;
            int qty = num(row, "quantity");
            String status = (String) row.get("status");
            if ("CONFIRMED".equals(status)) {
                if (num(row, "detail_id") == l.detailId) l.exact += qty;
                else l.substitute += qty;
                l.returned += returned.getOrDefault(num(row, "receipt_item_id"), 0L);
            } else if (Set.of("DRAFT", "PENDING_CONFIRMATION").contains(status)) l.pending += qty;
            else if ("APPROVED".equals(status)) l.checking += qty;
        }
        return states;
    }

    /**
     * Tiến độ nhận hàng của một đơn đã xác nhận / đã đóng:
     * RECEIVED (đủ), PARTIAL (một phần), NOT_RECEIVED (chưa nhận), CLOSED_SHORT (đóng khi còn thiếu);
     * đơn ở trạng thái khác thì NOT_APPLICABLE.
     *
     * @param status trạng thái đơn
     * @param lines  các dòng của đơn
     * @return mã tiến độ
     */
    private static String progress(String status, List<LineState> lines) {
        if (!HISTORY.contains(status)) return "NOT_APPLICABLE";
        long ordered = lines.stream().mapToLong(l -> l.ordered).sum();
        long fulfilled = lines.stream().mapToLong(LineState::fulfilled).sum();
        if ("CLOSED".equals(status) && fulfilled < ordered) return "CLOSED_SHORT";
        if (ordered > 0 && fulfilled >= ordered) return "RECEIVED";
        return fulfilled == 0 ? "NOT_RECEIVED" : "PARTIAL";
    }

    /**
     * One combined state for the order list. Confirmed orders collapse to WAITING / RECEIVED /
     * CLOSED_SHORT / CANCELLED; an order closed before anything arrived counts as CANCELLED.
     * Draft, pending and rejected orders keep their document status.
     */
    private static String state(String status, String progress, long fulfilled) {
        if ("CANCELLED".equals(status)) return "CANCELLED";
        if ("CLOSED_SHORT".equals(progress)) return fulfilled == 0 ? "CANCELLED" : "CLOSED_SHORT";
        if ("RECEIVED".equals(progress)) return "RECEIVED";
        if ("NOT_RECEIVED".equals(progress) || "PARTIAL".equals(progress)) return "WAITING";
        return status;
    }

    /**
     * Một dòng của danh sách đơn đặt: thông tin phiếu + tổng số đặt / đã nhận / còn thiếu, tiến độ, trạng thái gộp.
     *
     * @param doc   phần đầu đơn
     * @param lines các dòng của đơn
     * @return dòng hiển thị
     */
    private static Map<String, Object> summary(Map<String, Object> doc, List<LineState> lines) {
        var row = new LinkedHashMap<String, Object>();
        row.put("receipt_id", doc.get("receipt_id"));
        row.put("receipt_type", "PURCHASE_ORDER");
        row.put("code", code(num(doc, "receipt_id")));
        row.put("manufacturer_name", doc.get("manufacturer_name"));
        row.put("receipt_date", doc.get("receipt_date"));
        row.put("status", doc.get("status"));
        row.put("created_by", doc.get("created_by"));
        row.put("creator_name", doc.get("creator_name"));
        row.put("creator_role", doc.get("creator_role"));
        row.put("line_count", lines.size());
        row.put(
                "total_amount",
                lines.stream()
                        .map(l -> l.price.multiply(BigDecimal.valueOf(l.ordered)))
                        .reduce(BigDecimal.ZERO, BigDecimal::add));
        row.put("ordered_quantity", lines.stream().mapToLong(l -> l.ordered).sum());
        row.put("received_quantity", lines.stream().mapToLong(LineState::received).sum());
        row.put("fulfilled_quantity", lines.stream().mapToLong(LineState::fulfilled).sum());
        row.put("remaining_quantity", lines.stream().mapToLong(LineState::remaining).sum());
        row.put("closed_short_quantity", lines.stream().mapToLong(LineState::closedShort).sum());
        row.put("over_quantity", lines.stream().mapToLong(LineState::over).sum());
        row.put("substitute_quantity", lines.stream().mapToLong(l -> l.substitute).sum());
        row.put("returned_quantity", lines.stream().mapToLong(l -> l.returned).sum());
        row.put("pending_receipt_quantity", lines.stream().mapToLong(l -> l.pending).sum());
        row.put("progress", progress((String) doc.get("status"), lines));
        row.put("state", state((String) doc.get("status"), (String) row.get("progress"), (Long) row.get("fulfilled_quantity")));
        // Đặt hàng chỉ theo dõi đến lúc nhận hàng: đã lập phiếu nhập (đang kiểm ở trang Nhập hàng) là đơn xong,
        // tính theo số thực nhận trên phiếu: đủ/dư = Đã nhận đủ, ít hơn = Đã nhận thiếu. Kiểm hàng là việc của trang Nhập hàng.
        long checking = lines.stream().mapToLong(l -> l.checking).sum();
        row.put("checking_quantity", checking);
        if ("WAITING".equals(row.get("state")) && checking > 0) {
            long got = (Long) row.get("received_quantity") + checking;
            String done = got >= (Long) row.get("ordered_quantity") ? "RECEIVED" : "CLOSED_SHORT";
            row.put("state", done);
            row.put("progress", done); // nhãn tiến độ trong chi tiết đơn khớp với danh sách
        }
        return row;
    }

    /**
     * Phần đầu mọi đơn đặt hàng (mới nhất trước) kèm tên người lập / người xác nhận, lý do từ chối / đóng;
     * thời gian đã đổi sang giờ cửa hàng.
     */
    private List<Map<String, Object>> orderHeaders() {
        var rows = s.jdbc()
                .queryForList(
                        """
            SELECT r.receipt_id,r.manufacturer_name,r.receipt_date,r.status,r.created_by,r.note,
              r.confirmed_at,CASE WHEN r.status<>'CLOSED' THEN r.status_reason END AS rejection_reason,r.closed_at,
              CASE WHEN r.status='CLOSED' THEN r.status_reason END AS close_reason,
              u.full_name AS creator_name,u.role AS creator_role,c.full_name AS confirmer_name
            FROM stock_receipt r JOIN `user` u ON u.user_id=r.created_by
            LEFT JOIN `user` c ON c.user_id=r.confirmed_by
            WHERE r.receipt_type='PURCHASE_ORDER' ORDER BY r.receipt_id DESC
            """);
        // DB ghi giờ UTC: đổi sang giờ cửa hàng (Việt Nam) trước khi trả về, như kiểm kê/hàng lỗi đã làm
        var offset = s.clockOffset();
        for (var r : rows) storeTime(r, offset, "receipt_date", "confirmed_at", "closed_at");
        return rows;
    }

    /**
     * Nháp (DRAFT) là việc riêng của bên lập: nháp chủ cửa hàng thì người nhà không thấy,
     * nháp người nhà chưa gửi thì chủ cửa hàng không thấy.
     */
    static boolean hiddenDraft(Account viewer, Map<String, Object> doc) {
        return "DRAFT".equals(doc.get("status"))
                && "OWNER".equals(viewer.role()) != "OWNER".equals(doc.get("creator_role"));
    }

    /** Paged purchase-order list; search/filter run on backend data, not on the open page. */
    public Map<String, Object> list(
            Account a, String q, String status, String progress, String supplier, int page, int size) {
        return list(a, q, status, progress, null, supplier, page, size);
    }

    /**
     * Như bản trên, có thêm lọc theo tab trạng thái {@code state}. Nháp của bên kia (chủ cửa hàng / người nhà) bị ẩn;
     * kèm số đơn theo từng tab (tính trước khi lọc theo tab).
     *
     * @param a        người đang đăng nhập
     * @param q        từ khóa (mã, nhà cung cấp, người lập)
     * @param status   lọc theo trạng thái phiếu
     * @param progress lọc theo tiến độ (có thể nhiều, cách nhau dấu phẩy)
     * @param state    lọc theo tab
     * @param supplier lọc theo nhà cung cấp
     * @param page     số trang (từ 0)
     * @param size     số dòng mỗi trang (1–100)
     * @return các dòng của trang, tổng số, số đơn theo tab
     */
    public Map<String, Object> list(
            Account a, String q, String status, String progress, String state, String supplier, int page, int size) {
        policy.view(a);
        int pageSize = Math.max(1, Math.min(size, 100));
        int pageNo = Math.max(0, page);
        var byOrder =
                lineStates().values().stream().collect(Collectors.groupingBy(l -> l.orderId));
        String query = searchKey(q);
        String supplierFilter = supplierKey(supplier);
        var rows = new ArrayList<Map<String, Object>>();
        // Số phiếu theo từng trạng thái (cho thanh tab), tính trước khi lọc theo trạng thái.
        var stateCounts = new LinkedHashMap<String, Integer>();
        boolean owner = "OWNER".equals(a.role());
        for (var doc : orderHeaders()) {
            // Nháp của bên kia (chủ cửa hàng / người nhà) không hiện, cả số đếm tab
            if (hiddenDraft(a, doc)) continue;
            var row = summary(doc, byOrder.getOrDefault(num(doc, "receipt_id"), List.of()));
            // Tab Nháp gồm "Nháp - chưa gửi" (DRAFT) và "Nháp - đã gửi" (PENDING_CONFIRMATION); phiếu "từ chối" cũ xếp vào Đã hủy.
            if ("PENDING_CONFIRMATION".equals(row.get("state"))) row.put("state", "DRAFT");
            if ("REJECTED".equals(row.get("state"))) row.put("state", "CANCELLED");
            if (status != null && !status.isBlank() && !status.equals(row.get("status"))) continue;
            if (progress != null && !progress.isBlank() && !List.of(progress.split(",")).contains(row.get("progress"))) continue;
            if (!supplierFilter.isEmpty() && !supplierFilter.equals(supplierKey(row.get("manufacturer_name"))))
                continue;
            if (!query.isEmpty()
                    && !searchKey(row.get("code") + " " + row.get("receipt_id") + " "
                                    + row.get("manufacturer_name") + " " + row.get("creator_name"))
                            .contains(query)) continue;
            stateCounts.merge(String.valueOf(row.get("state")), 1, Integer::sum);
            if (state != null && !state.isBlank() && !state.equals(row.get("state"))) continue;
            rows.add(row);
        }
        int from = Math.min(rows.size(), pageNo * pageSize);
        var result = new LinkedHashMap<String, Object>();
        result.put("items", rows.subList(from, Math.min(rows.size(), from + pageSize)));
        result.put("total", rows.size());
        result.put("state_counts", stateCounts);
        result.put("page", pageNo);
        result.put("size", pageSize);
        return result;
    }

    /** Order header, per-line progress and the linked receipts / supplier returns. */
    public Map<String, Object> detail(Account a, int id) {
        policy.view(a);
        var doc =
                orderHeaders().stream()
                        .filter(d -> num(d, "receipt_id") == id)
                        .filter(d -> !hiddenDraft(a, d))
                        .findFirst()
                        .orElseThrow(
                                () -> new com.thors.common.ApiException(404, "NOT_FOUND", "Không tìm thấy phiếu đặt."));
        var states = lineStates();
        var lines =
                states.values().stream().filter(l -> l.orderId == id).toList();
        var variantRows =
                s.jdbc()
                        .queryForList(
                                """
                SELECT i.receipt_item_id,i.detail_id,p.product_id,p.product_name,d.color,d.size,
                  d.status AS variant_status,p.status AS product_status
                FROM stock_receipt_item i JOIN product_detail d ON d.detail_id=i.detail_id
                JOIN product p ON p.product_id=d.product_id WHERE i.receipt_id=?
                """,
                                id);
        var labels = new HashMap<Integer, Map<String, Object>>();
        for (var r : variantRows) labels.put(num(r, "receipt_item_id"), r);
        var items = new ArrayList<Map<String, Object>>();
        for (var l : lines) {
            var row = new LinkedHashMap<String, Object>();
            var label = labels.getOrDefault(l.itemId, Map.of());
            row.put("receipt_item_id", l.itemId);
            row.put("detail_id", l.detailId);
            row.put("product_name", label.get("product_name"));
            row.put("color", label.get("color"));
            row.put("size", label.get("size"));
            // Trạng thái bán: giao diện hiện "Ngừng kinh doanh · bật lại" và khóa nút đặt khi hàng đã ngừng
            row.put("product_id", label.get("product_id"));
            row.put("variant_status", label.get("variant_status"));
            row.put("product_status", label.get("product_status"));
            row.put("ordered_quantity", l.ordered);
            row.put("unit_price", l.price);
            row.put("received_exact", l.exact);
            row.put("received_substitute", l.substitute);
            row.put("fulfilled_quantity", l.fulfilled());
            row.put("over_quantity", l.over());
            row.put("remaining_quantity", l.remaining());
            row.put("closed_short_quantity", l.closedShort());
            row.put("returned_quantity", l.returned);
            row.put("pending_receipt_quantity", l.pending);
            items.add(row);
        }
        var receipts =
                s.jdbc()
                        .queryForList(
                                """
                SELECT r.receipt_id,r.receipt_type,r.status,r.receipt_date,r.confirmed_at,r.source_receipt_id,
                  u.full_name AS creator_name,
                  COALESCE(SUM(i.quantity),0) AS quantity,COALESCE(SUM(i.quantity*i.unit_price),0) AS amount
                FROM stock_receipt r JOIN `user` u ON u.user_id=r.created_by
                LEFT JOIN stock_receipt_item i ON i.receipt_id=r.receipt_id
                WHERE (r.receipt_type='RECEIPT' AND r.source_receipt_id=?)
                   OR (r.receipt_type='SUPPLIER_RETURN' AND r.source_receipt_id IN
                       (SELECT x.receipt_id FROM stock_receipt x WHERE x.receipt_type='RECEIPT' AND x.source_receipt_id=?))
                GROUP BY r.receipt_id,r.receipt_type,r.status,r.receipt_date,r.confirmed_at,r.source_receipt_id,u.full_name
                ORDER BY r.receipt_id
                """,
                                id,
                                id);
        var relatedOffset = s.clockOffset();
        for (var r : receipts) storeTime(r, relatedOffset, "receipt_date", "confirmed_at");
        var result = copy(summary(doc, lines));
        result.put("note", doc.get("note"));
        result.put("confirmed_at", doc.get("confirmed_at"));
        result.put("confirmer_name", doc.get("confirmer_name"));
        result.put("rejection_reason", doc.get("rejection_reason"));
        result.put("closed_at", doc.get("closed_at"));
        result.put("close_reason", doc.get("close_reason"));
        result.put("items", items);
        result.put("related", receipts);
        result.put(
                "can_cancel_confirmed",
                "CONFIRMED".equals(doc.get("status"))
                        && receipts.stream()
                                .noneMatch(
                                        r -> "RECEIPT".equals(r.get("receipt_type"))
                                                // APPROVED = phiếu nhập đang kiểm hàng (đơn đã nhận hàng): không hủy đơn được nữa
                                                && Set.of("DRAFT", "PENDING_CONFIRMATION", "APPROVED", "CONFIRMED")
                                                        .contains(r.get("status"))));
        return result;
    }

    /** Supplier names known from orders; history counts only CONFIRMED/CLOSED orders. */
    public List<Map<String, Object>> suppliers(Account a) {
        policy.view(a);
        var groups = new LinkedHashMap<String, Map<String, Object>>();
        for (var doc : orderHeaders()) {
            String key = supplierKey(doc.get("manufacturer_name"));
            if (key.isEmpty()) continue;
            var g =
                    groups.computeIfAbsent(
                            key,
                            k -> {
                                var m = new LinkedHashMap<String, Object>();
                                m.put("name", doc.get("manufacturer_name").toString().trim());
                                m.put("confirmed_orders", 0);
                                m.put("all_orders", 0);
                                m.put("last_order_date", null);
                                return m;
                            });
            g.put("all_orders", (int) g.get("all_orders") + 1);
            if (HISTORY.contains(doc.get("status"))) {
                g.put("confirmed_orders", (int) g.get("confirmed_orders") + 1);
                if (g.get("last_order_date") == null) g.put("last_order_date", doc.get("receipt_date"));
            }
        }
        return new ArrayList<>(groups.values());
    }

    /**
     * Variant picker for a purchase order. scope=history keeps variants that appear on a CONFIRMED or
     * CLOSED order of the supplier (document history, not an official supply catalogue); scope=all
     * lists every variant. Stock is the store-wide total stock, not stock per supplier.
     */
    public Map<String, Object> variants(
            Account a,
            String supplier,
            String scope,
            String q,
            Integer categoryId,
            Integer excludeOrderId,
            int page,
            int size) {
        policy.view(a);
        String key = supplierKey(supplier);
        boolean historyOnly = !"all".equals(scope);
        var history = new HashMap<Integer, LineState>();
        var onOrderHere = new HashMap<Integer, Long>();
        var onOrderOther = new HashMap<Integer, Long>();
        var otherSuppliers = new HashMap<Integer, Set<String>>();
        // Open lines of other suppliers per variant, so the picker can show which orders make up "on order elsewhere".
        var otherOrders = new HashMap<Integer, List<Map<String, Object>>>();
        var receivedHere = new HashMap<Integer, Long>();
        // Quét / gõ đúng mã biến thể (TH000123): chỉ đọc đúng biến thể đó thay vì cả bảng
        Integer scanned = null;
        if (q != null && q.trim().matches("(?i)TH\\d{6,9}(-\\d+)?")) {
            var hit = s.jdbc().queryForList(
                    "SELECT detail_id FROM product_detail WHERE UPPER(barcode)=? AND status<>'DELETED'",
                    Integer.class, q.trim().toUpperCase(Locale.ROOT));
            if (hit.size() == 1) scanned = hit.get(0);
        }
        for (var l : lineStates(scanned).values()) {
            if (excludeOrderId != null && l.orderId == excludeOrderId) continue;
            boolean same = !key.isEmpty() && key.equals(supplierKey(l.supplier));
            if (same && HISTORY.contains(l.orderStatus)) {
                var last = history.get(l.detailId);
                if (last == null || last.orderId < l.orderId) history.put(l.detailId, l);
                receivedHere.merge(l.detailId, l.exact, Long::sum);
            }
            long open = l.remaining();
            if (open <= 0) continue;
            if (same) onOrderHere.merge(l.detailId, open, Long::sum);
            else {
                onOrderOther.merge(l.detailId, open, Long::sum);
                otherSuppliers
                        .computeIfAbsent(l.detailId, k -> new TreeSet<>())
                        .add(l.supplier == null ? "" : l.supplier.trim());
                var o = new LinkedHashMap<String, Object>();
                o.put("order_id", l.orderId);
                o.put("code", code(l.orderId));
                o.put("supplier", l.supplier);
                o.put("order_date", l.orderDate);
                o.put("price", l.price);
                o.put("ordered_quantity", l.ordered);
                o.put("fulfilled_quantity", l.fulfilled());
                o.put("remaining_quantity", open);
                otherOrders.computeIfAbsent(l.detailId, k -> new ArrayList<>()).add(o);
            }
        }
        String query = searchKey(q);
        var branch = s.categoryBranch(categoryId); // danh mục cha: gồm cả hàng của danh mục con, cháu
        var rows = new ArrayList<Map<String, Object>>();
        for (var v :
                s.jdbc()
                        .queryForList(
                                """
                SELECT d.detail_id,d.product_id,d.color,d.size,d.barcode,d.price AS sale_price,d.stock_quantity,
                  d.status AS variant_status,d.online_sales_enabled,p.product_name,p.status AS product_status,
                  p.category_id,c.category_name
                FROM product_detail d JOIN product p ON p.product_id=d.product_id
                LEFT JOIN category c ON c.category_id=p.category_id
                WHERE d.status<>'DELETED'"""
                                        + (scanned == null ? "" : " AND d.detail_id=" + scanned.intValue())
                                        + " ORDER BY p.product_name,d.color,d.size,d.detail_id")) {
            int detail = num(v, "detail_id");
            var last = history.get(detail);
            if (historyOnly && last == null) continue;
            if (!WarehouseStore.inCategoryBranch(branch, v)) continue;
            if (!query.isEmpty()
                    && !searchKey(v.get("product_name") + " " + v.get("color") + " " + v.get("size") + " #"
                                    + detail + " sp" + v.get("product_id") + " " + v.get("barcode"))
                            .contains(query)) continue;
            var row = copy(v);
            row.put("ordered_from_supplier", last != null);
            row.put("last_order_price", last == null ? null : last.price);
            row.put("last_order_date", last == null ? null : last.orderDate);
            row.put("last_order_id", last == null ? null : last.orderId);
            row.put("received_from_supplier", receivedHere.getOrDefault(detail, 0L));
            row.put("on_order_supplier", onOrderHere.getOrDefault(detail, 0L));
            row.put("on_order_other", onOrderOther.getOrDefault(detail, 0L));
            row.put("other_suppliers", otherSuppliers.getOrDefault(detail, Set.of()));
            var others = new ArrayList<>(otherOrders.getOrDefault(detail, List.of()));
            others.sort((x, y) -> Integer.compare((Integer) y.get("order_id"), (Integer) x.get("order_id")));
            row.put("other_orders", others);
            rows.add(row);
        }
        int pageSize = Math.max(1, Math.min(size, 100));
        int pageNo = Math.max(0, page);
        int from = Math.min(rows.size(), pageNo * pageSize);
        var items = rows.subList(from, Math.min(rows.size(), from + pageSize));
        attachImages(items);
        var result = new LinkedHashMap<String, Object>();
        result.put("items", items);
        result.put("total", rows.size());
        result.put("page", pageNo);
        result.put("size", pageSize);
        boolean hasHistory = !history.isEmpty();
        if (scanned != null && !hasHistory && !key.isEmpty()) {
            // Đường quét mã chỉ đọc 1 biến thể: kiểm riêng NCC này đã có phiếu đặt nào chưa
            hasHistory = s.jdbc()
                    .queryForList(
                            "SELECT DISTINCT manufacturer_name,receipt_id FROM stock_receipt WHERE receipt_type='PURCHASE_ORDER'"
                                    + " AND status IN ('CONFIRMED','CLOSED')")
                    .stream()
                    .anyMatch(r -> key.equals(supplierKey(r.get("manufacturer_name")))
                            && (excludeOrderId == null || num(r, "receipt_id") != excludeOrderId));
        }
        result.put("supplier_has_history", hasHistory);
        return result;
    }

    private static final com.fasterxml.jackson.databind.ObjectMapper JSON = new com.fasterxml.jackson.databind.ObjectMapper();

    /**
     * Ảnh của từng biến thể, chỉ lấy cho các dòng trên trang đang xem: ảnh mà người dùng đã gắn đúng màu của biến thể
     * (bên Sản phẩm lưu trong mô tả, trường imageColors = { đường dẫn ảnh: tên màu }); màu đó chưa có ảnh riêng thì
     * dùng ảnh chính, không có ảnh chính thì ảnh đầu tiên.
     */
    void attachImages(List<Map<String, Object>> items) {
        var productIds = items.stream().map(r -> num(r, "product_id")).distinct().toList();
        var images = new HashMap<Integer, List<String>>();
        var colorOf = new HashMap<String, String>(); // đường dẫn ảnh -> màu đã chuẩn hóa
        if (!productIds.isEmpty()) {
            String marks = String.join(",", java.util.Collections.nCopies(productIds.size(), "?"));
            for (var img : s.jdbc().queryForList(
                    "SELECT owner_id AS product_id,url AS image_url FROM media WHERE owner_type='PRODUCT' AND deleted_at IS NULL"
                            + " AND owner_id IN (" + marks + ") ORDER BY is_primary DESC,media_id ASC",
                    productIds.toArray())) {
                images.computeIfAbsent(num(img, "product_id"), k -> new ArrayList<>()).add((String) img.get("image_url"));
            }
            for (var p : s.jdbc().queryForList(
                    "SELECT description FROM product WHERE product_id IN (" + marks + ")", productIds.toArray())) {
                readImageColors(p.get("description"), colorOf);
            }
        }
        for (var r : items) {
            var list = images.getOrDefault(num(r, "product_id"), List.of());
            String color = searchKey(r.get("color"));
            String pick = color.isEmpty() ? null
                    : list.stream().filter(url -> color.equals(colorOf.get(url))).findFirst().orElse(null);
            r.put("image_url", pick != null ? pick : list.isEmpty() ? null : list.get(0));
        }
    }

    /** Đọc imageColors trong mô tả sản phẩm (JSON có "v"); mô tả chữ thường hoặc JSON lỗi thì bỏ qua. */
    private static void readImageColors(Object description, Map<String, String> into) {
        String text = description == null ? "" : description.toString().trim();
        if (!text.startsWith("{")) return;
        try {
            var node = JSON.readTree(text).path("imageColors");
            node.fields().forEachRemaining(e -> {
                String c = searchKey(e.getValue().asText(""));
                if (!c.isEmpty()) into.put(e.getKey(), c);
            });
        } catch (Exception ignored) {
            // mô tả không phải JSON hợp lệ -> không có ảnh theo màu
        }
    }

}
