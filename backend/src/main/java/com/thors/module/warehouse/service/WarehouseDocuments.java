package com.thors.module.warehouse.service;

import com.thors.module.warehouse.repository.WarehouseStore;
import static com.thors.module.warehouse.repository.WarehouseStore.*;

import com.thors.common.ApiException;
import com.thors.module.account.entity.Account;
import com.thors.module.warehouse.dto.WarehouseRequests.*;
import java.math.BigDecimal;
import java.util.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional(isolation = Isolation.READ_COMMITTED)
public class WarehouseDocuments {
    private final WarehouseStore s;
    private final WarehousePolicy policy;

    public WarehouseDocuments(WarehouseStore s, WarehousePolicy policy) {
        this.s = s;
        this.policy = policy;
    }

    private Map<String, Object> header(int id) {
        return s.one("SELECT * FROM stock_receipt WHERE receipt_id=?", id);
    }

    private List<Map<String, Object>> lines(int id) {
        return s.jdbc()
                .queryForList(
                        """
            SELECT i.*,p.product_name,d.color,d.size FROM stock_receipt_item i
            JOIN product_detail d ON d.detail_id=i.detail_id JOIN product p ON p.product_id=d.product_id
            WHERE i.receipt_id=? ORDER BY i.receipt_item_id
            """,
                        id);
    }

    private long handled(int sourceItem, String type) {
        return s.count(
                """
                SELECT COALESCE(SUM(i.quantity),0) FROM stock_receipt_item i
                JOIN stock_receipt r ON r.receipt_id=i.receipt_id
                WHERE i.source_receipt_item_id=? AND r.receipt_type=? AND r.status='CONFIRMED'
                """,
                sourceItem,
                type);
    }

    /**
     * Quantity of a receipt line already returned to the supplier: only dispatched returns (CONFIRMED),
     * excluding the return being checked. Draft/pending/approved returns do not reduce what is still
     * returnable; over-return is stopped when a return is dispatched (checked again inside the lock).
     */
    private long returned(int sourceItem, Integer self) {
        return s.count(
                """
                SELECT COALESCE(SUM(i.quantity),0) FROM stock_receipt_item i
                JOIN stock_receipt r ON r.receipt_id=i.receipt_id
                WHERE i.source_receipt_item_id=? AND r.receipt_type='SUPPLIER_RETURN'
                  AND r.status='CONFIRMED' AND r.receipt_id<>?
                """,
                sourceItem,
                self == null ? 0 : self);
    }

    // Chỉ đọc: chạy chung transaction nếu đã có, không tự mở transaction mới (mỗi transaction tốn thêm ~7 lượt gửi lệnh tới DB cloud)
    @Transactional(propagation = Propagation.SUPPORTS)
    public List<Map<String, Object>> list(Account a) {
        policy.view(a);
        var docs =
                s.jdbc()
                        .queryForList(
                                """
                SELECT r.*,COALESCE(r.manufacturer_name,parent.manufacturer_name,root.manufacturer_name) AS manufacturer_name,u.full_name AS creator_name,c.full_name AS confirmer_name,
                  mv.moved_at AS dispatched_at,parent.receipt_type AS source_type
                FROM stock_receipt r JOIN `user` u ON u.user_id=r.created_by
                LEFT JOIN `user` c ON c.user_id=r.confirmed_by
                LEFT JOIN stock_receipt parent ON parent.receipt_id=r.source_receipt_id
                LEFT JOIN stock_receipt root ON root.receipt_id=parent.source_receipt_id
                LEFT JOIN (SELECT i.receipt_id,MAX(m.adjusted_at) AS moved_at FROM stock_adjustment m
                  JOIN stock_receipt_item i ON i.receipt_item_id=m.receipt_item_id
                  WHERE m.movement_type='SUPPLIER_RETURN' GROUP BY i.receipt_id) mv ON mv.receipt_id=r.receipt_id
                ORDER BY r.receipt_id DESC
                """);
        // DB ghi giờ UTC: đổi sang giờ cửa hàng (Việt Nam) trước khi trả về
        var clock = s.clockOffset();
        for (var d : docs)
            storeTime(d, clock, "receipt_date", "confirmed_at", "closed_at", "dispatched_at", "approved_at", "created_at", "updated_at");
        // Two bulk queries keep list rendering independent of document count.
        var byDoc = new HashMap<Integer, List<Map<String, Object>>>();
        for (var line :
                s.jdbc()
                        .queryForList(
                                """
                SELECT i.*,p.product_name,d.color,d.size,d.barcode,d.price,d.product_id,COALESCE(h.done,0) AS handled_quantity,
                  COALESCE(a.held,0) AS reserved_quantity,COALESCE(ex.qty,0) AS exchanged_quantity
                FROM stock_receipt_item i JOIN product_detail d ON d.detail_id=i.detail_id
                LEFT JOIN (SELECT return_item_id,SUM(quantity) AS qty FROM supplier_settlement
                  WHERE settlement_type='EXCHANGE' AND voided_at IS NULL GROUP BY return_item_id) ex
                  ON ex.return_item_id=i.receipt_item_id
                JOIN product p ON p.product_id=d.product_id JOIN stock_receipt parent ON parent.receipt_id=i.receipt_id
                LEFT JOIN (SELECT x.source_receipt_item_id,SUM(x.quantity) AS done
                  FROM stock_receipt_item x JOIN stock_receipt r ON r.receipt_id=x.receipt_id
                  WHERE r.status='CONFIRMED' AND r.receipt_type IN ('RECEIPT','SUPPLIER_RETURN')
                  GROUP BY x.source_receipt_item_id) h ON h.source_receipt_item_id=i.receipt_item_id
                LEFT JOIN (SELECT x.source_receipt_item_id,SUM(x.quantity) AS held
                  FROM stock_receipt_item x JOIN stock_receipt r ON r.receipt_id=x.receipt_id
                  WHERE r.status='APPROVED' AND r.receipt_type='SUPPLIER_RETURN'
                  GROUP BY x.source_receipt_item_id) a ON a.source_receipt_item_id=i.receipt_item_id
                ORDER BY i.receipt_item_id
                """))
            byDoc.computeIfAbsent(num(line, "receipt_id"), k -> new ArrayList<>()).add(line);
        // Active (not voided) supplier settlements: per return by type, per receipt as offset target.
        var settled = new HashMap<Integer, Map<String, BigDecimal>>();
        var payments = new HashMap<Integer, BigDecimal>();
        var offsets = new HashMap<Integer, BigDecimal>();
        for (var row :
                s.jdbc()
                        .queryForList(
                                """
                SELECT return_id,target_receipt_id,settlement_type,SUM(amount) AS amount FROM supplier_settlement
                WHERE voided_at IS NULL GROUP BY return_id,target_receipt_id,settlement_type
                """)) {
            var amount = (BigDecimal) row.get("amount");
            if (row.get("return_id") != null)
                settled.computeIfAbsent(num(row, "return_id"), k -> new HashMap<>())
                        .merge((String) row.get("settlement_type"), amount, BigDecimal::add);
            if (row.get("target_receipt_id") != null)
                ("PAYMENT".equals(row.get("settlement_type")) ? payments : offsets)
                        .merge(num(row, "target_receipt_id"), amount, BigDecimal::add);
        }
        for (var doc : docs) {
            int id = num(doc, "receipt_id");
            var items = byDoc.getOrDefault(id, List.of());
            doc.put("items", items);
            var total =
                    items.stream()
                            .map(
                                    i ->
                                            ((BigDecimal) i.get("unit_price"))
                                                    .multiply(BigDecimal.valueOf(num(i, "quantity"))))
                            .reduce(BigDecimal.ZERO, BigDecimal::add);
            doc.put("total_amount", total);
            if (is(doc, "receipt_type", "RECEIPT")) {
                var paid = payments.getOrDefault(id, BigDecimal.ZERO);
                var offset = offsets.getOrDefault(id, BigDecimal.ZERO);
                doc.put("paid_amount", paid);
                doc.put("offset_amount", offset);
                // Exchange receipts and unconfirmed receipts create no debt; NULL basis = not declared.
                doc.put(
                        "debt_amount",
                        (is(doc, "status", "CONFIRMED") || is(doc, "status", "APPROVED"))
                                        && is(doc, "source_type", "PURCHASE_ORDER")
                                ? WarehouseSettlements.debt(
                                        total,
                                        doc.get("paid_before_tracking") == null && is(doc, "status", "APPROVED")
                                                ? java.math.BigDecimal.ZERO
                                                : doc.get("paid_before_tracking"),
                                        paid.add(offset))
                                : null);
            }
            if (is(doc, "receipt_type", "SUPPLIER_RETURN")) {
                var by = settled.getOrDefault(id, Map.of());
                BigDecimal done = BigDecimal.ZERO;
                for (var type : List.of("REFUND", "DEBT_OFFSET", "CREDIT_HOLD", "EXCHANGE")) {
                    var v = by.getOrDefault(type, BigDecimal.ZERO);
                    doc.put(type.toLowerCase(Locale.ROOT) + "_amount", v);
                    done = done.add(v);
                }
                doc.put("settled_amount", done);
                doc.put("unsettled_amount", total.subtract(done));
                // Separate from the document status: money/goods coming back from the supplier.
                doc.put(
                        "settlement_status",
                        !is(doc, "status", "CONFIRMED")
                                ? "NOT_APPLICABLE"
                                : done.signum() == 0
                                        ? "UNSETTLED"
                                        : done.compareTo(total) >= 0 ? "SETTLED" : "PARTIAL");
            }
        }
        return docs;
    }

    private void validate(Document r, Integer self) {
        if ("PURCHASE_ORDER".equals(r.type())) {
            if (r.sourceId() != null || r.manufacturer() == null || r.manufacturer().isBlank())
                throw invalid("Phiếu đặt phải có nhà sản xuất/nhà cung cấp và không có phiếu nguồn.");
        } else {
            if (r.sourceId() == null) throw invalid("Phải chọn phiếu nguồn trước.");
            var source = header(r.sourceId());
            // A receipt comes from a purchase order, or from a dispatched return whose lines wait for
            // replacement goods (exchange); a return always comes from a receipt.
            String expected =
                    "RECEIPT".equals(r.type())
                            ? (exchangeSource(source) ? "SUPPLIER_RETURN" : "PURCHASE_ORDER")
                            : "RECEIPT";
            if (!is(source, "receipt_type", expected) || !is(source, "status", "CONFIRMED"))
                throw invalid("Phiếu nguồn phải được xác nhận và chưa đóng/hủy.");
            if ("RECEIPT".equals(r.type()) && !exchangeSource(source) && remaining(r.sourceId()) <= 0)
                throw invalid(
                        "Đơn đặt đã nhận đủ nên không lập phiếu nhập thông thường. Nhận vượt cần luồng"
                                + " ngoại lệ do Owner duyệt, hiện chưa có chỗ lưu trong schema.");
            // Nhận thiếu hoặc thừa so với đơn đặt: kiểm hàng diễn ra ngay ở bước nhận, nên lý do ghi tại đây (ghi chú phiếu).
            if ("RECEIPT".equals(r.type()) && !exchangeSource(source)) {
                long shortBy = 0, overBy = 0;
                for (var it : s.jdbc()
                        .queryForList(
                                "SELECT receipt_item_id,quantity FROM stock_receipt_item WHERE receipt_id=?",
                                r.sourceId())) {
                    int itemId = num(it, "receipt_item_id");
                    long left = Math.max(0, num(it, "quantity") - handled(itemId, "RECEIPT"));
                    long got = r.items().stream()
                            .filter(l -> l.sourceItemId() != null && l.sourceItemId() == itemId)
                            .mapToLong(l -> l.quantity())
                            .sum();
                    if (got < left) shortBy += left - got;
                    if (got > left) overBy += got - left;
                }
                if ((shortBy > 0 || overBy > 0) && (r.note() == null || r.note().isBlank()))
                    throw invalid("Số nhận thực tế khác đơn đặt ("
                            + (shortBy > 0 ? "thiếu " + shortBy : "")
                            + (shortBy > 0 && overBy > 0 ? ", " : "")
                            + (overBy > 0 ? "thừa " + overBy : "")
                            + " sản phẩm). Nhập lý do.");
            }
        }
        var seen = new HashSet<Integer>();
        for (var line : r.items()) {
            s.one("SELECT detail_id FROM product_detail WHERE detail_id=?", line.detailId());
            if (!seen.add(line.detailId()))
                throw invalid("Mỗi màu/size chỉ được có một dòng trong phiếu.");
            if ("PURCHASE_ORDER".equals(r.type())) {
                if (line.sourceItemId() != null) throw invalid("Dòng đặt hàng không có dòng nguồn.");
            } else {
                if (line.sourceItemId() == null) throw invalid("Dòng nhập/trả phải liên kết dòng nguồn.");
                var original =
                        s.one("SELECT * FROM stock_receipt_item WHERE receipt_item_id=?", line.sourceItemId());
                boolean receipt = "RECEIPT".equals(r.type());
                if (num(original, "receipt_id") != r.sourceId())
                    throw invalid("Dòng không thuộc phiếu nguồn đã chọn.");
                if (num(original, "detail_id") != line.detailId())
                    throw invalid(
                            receipt
                                    ? "Màu/size thực giao khác dòng đặt. Nhận thay thế cần Owner duyệt kèm lý"
                                            + " do; schema hiện tại chưa lưu được nên phải nhập đúng biến thể."
                                    : "Màu/size không khớp dòng phiếu nhập nguồn.");
                if (line.unitPrice().compareTo((BigDecimal) original.get("unit_price")) != 0)
                    throw invalid(
                            receipt
                                    ? "Đơn giá thực nhập khác giá đặt cần Owner duyệt kèm lý do; schema hiện"
                                            + " tại chưa lưu được nên phiếu nhập giữ giá đặt."
                                    : "Đơn giá trả lấy từ dòng phiếu nhập nguồn.");
                boolean exchange = receipt && exchangeSource(source(r));
                long base = exchange ? exchanged(line.sourceItemId()) : num(original, "quantity"),
                        done = receipt ? handled(line.sourceItemId(), r.type()) : returned(line.sourceItemId(), self);
                long left = Math.max(0, base - done);
                // Nhận theo đơn đặt được nhận nhiều hơn số đặt (ghi nhận số thực nhận, tiền tính theo số đó);
                // hàng đổi của nhà cung cấp và phiếu trả vẫn không được vượt.
                if (line.quantity() > left && (!receipt || exchange))
                    throw invalid(
                            exchange
                                    ? String.format(
                                            "Nhận hàng đổi vượt: nhà cung cấp đổi %d, đã nhận %d, còn chờ %d, lần"
                                                    + " này %d.",
                                            base, done, left, line.quantity())
                                    : String.format(
                                            "Trả vượt: đã nhập %d, đã trả/đã duyệt trả %d, còn được trả %d,"
                                                    + " lần này %d.",
                                            base, done, left, line.quantity()));
            }
        }
    }

    private static boolean exchangeSource(Map<String, Object> source) {
        return is(source, "receipt_type", "SUPPLIER_RETURN");
    }

    private Map<String, Object> source(Document r) {
        return header(r.sourceId());
    }

    /** Replacement quantity the supplier agreed to deliver for one return line (active EXCHANGE). */
    private long exchanged(int returnItem) {
        return s.count(
                "SELECT COALESCE(SUM(quantity),0) FROM supplier_settlement WHERE return_item_id=? AND"
                        + " settlement_type='EXCHANGE' AND voided_at IS NULL",
                returnItem);
    }

    public Map<String, Object> create(Account a, Document r) {
        policy.create(a, r.type());
        // Khóa chung: 2 người bấm cùng lúc thì lần lượt từng người, người sau thấy phiếu của người trước
        s.lock();
        // Một đơn đặt chỉ có MỘT phiếu nhập đang xử lý: ai bấm trước người đó lập được, người sau báo lỗi.
        if ("RECEIPT".equals(r.type()) && r.sourceId() != null) {
            var open = s.jdbc().queryForList(
                    "SELECT r.receipt_id,u.full_name FROM stock_receipt r JOIN `user` u ON u.user_id=r.created_by"
                            + " WHERE r.source_receipt_id=? AND r.receipt_type='RECEIPT'"
                            + " AND r.status IN ('DRAFT','PENDING_CONFIRMATION','APPROVED') ORDER BY r.receipt_id LIMIT 1",
                    r.sourceId());
            if (!open.isEmpty())
                throw new ApiException(
                        409,
                        "RECEIPT_IN_PROGRESS",
                        "Đơn này đã có phiếu nhập "
                                + String.format(Locale.ROOT, "PN%05d", num(open.get(0), "receipt_id")) + " do "
                                + open.get(0).get("full_name") + " lập. Hãy mở phiếu đó để tiếp tục.");
        }
        validate(r, null);
        // Exchange receipts keep the supplier name themselves: their chain (return → receipt → order)
        // is one level deeper than a normal receipt.
        String manufacturer =
                "PURCHASE_ORDER".equals(r.type())
                        ? r.manufacturer().trim()
                        : "RECEIPT".equals(r.type()) && exchangeSource(source(r))
                                ? s.supplierName(r.sourceId())
                                : null;
        int id =
                s.insert(
                        "INSERT INTO"
                                + " stock_receipt(receipt_type,source_receipt_id,manufacturer_name,created_by,note,status)"
                                + " VALUES(?,?,?,?,?,'DRAFT')",
                        r.type(),
                        r.sourceId(),
                        manufacturer,
                        a.id(),
                        r.note());
        writeLines(id, r);
        s.audit(a.id(), "DOCUMENT_CREATE", id, r.type());
        return header(id);
    }

    private void writeLines(int id, Document r) {
        for (var l : r.items())
            s.insert(
                    "INSERT INTO"
                            + " stock_receipt_item(receipt_id,detail_id,quantity,unit_price,source_receipt_item_id)"
                            + " VALUES(?,?,?,?,?)",
                    id,
                    l.detailId(),
                    l.quantity(),
                    l.unitPrice(),
                    l.sourceItemId());
    }

    public Map<String, Object> edit(Account a, int id, Document r) {
        policy.view(a);
        s.lock();
        var old = header(id);
        policy.edit(a, old);
        // The owner may still adjust a purchase order a family member sent for confirmation.
        boolean ownerReview =
                "OWNER".equals(a.role())
                        && is(old, "status", "PENDING_CONFIRMATION")
                        && is(old, "receipt_type", "PURCHASE_ORDER");
        if (!is(old, "status", "DRAFT") && !ownerReview) throw invalid("Chỉ được sửa phiếu nháp.");
        if (!is(old, "receipt_type", r.type())
                || !Objects.equals(old.get("source_receipt_id"), r.sourceId()))
            throw invalid("Không được đổi loại hoặc phiếu nguồn khi sửa.");
        validate(r, id);
        s.jdbc().update("DELETE FROM stock_receipt_item WHERE receipt_id=?", id);
        s.jdbc()
                .update(
                        "UPDATE stock_receipt SET manufacturer_name=?,note=? WHERE receipt_id=?",
                        "PURCHASE_ORDER".equals(r.type())
                                ? r.manufacturer().trim()
                                : old.get("manufacturer_name"),
                        r.note(),
                        id);
        writeLines(id, r);
        s.audit(a.id(), "DOCUMENT_EDIT", id, r.type());
        return header(id);
    }

    public Map<String, Object> submit(Account a, int id) {
        policy.view(a);
        s.lock();
        var doc = header(id);
        policy.edit(a, doc);
        if (is(doc, "status", "PENDING_CONFIRMATION")) return doc;
        if (!is(doc, "status", "DRAFT")) throw invalid("Chỉ gửi xác nhận phiếu nháp.");
        requireReturnReason(doc);
        validateExisting(doc);
        s.jdbc()
                .update("UPDATE stock_receipt SET status='PENDING_CONFIRMATION' WHERE receipt_id=?", id);
        notifyOwners(
                id,
                "Phiếu kho chờ xác nhận",
                "Phiếu #" + id + " đang chờ chủ cửa hàng xác nhận.",
                "WAREHOUSE_PENDING");
        s.audit(a.id(), "DOCUMENT_SUBMIT", id, "");
        return header(id);
    }

    private void validateExisting(Map<String, Object> doc) {
        var items =
                lines(num(doc, "receipt_id")).stream()
                        .map(
                                l ->
                                        new Line(
                                                num(l, "detail_id"),
                                                num(l, "quantity"),
                                                (BigDecimal) l.get("unit_price"),
                                                (Integer) l.get("source_receipt_item_id")))
                        .toList();
        if (items.isEmpty()) throw invalid("Phiếu chưa có sản phẩm.");
        validate(
                new Document(
                        (String) doc.get("receipt_type"),
                        (Integer) doc.get("source_receipt_id"),
                        (String) doc.get("manufacturer_name"),
                        (String) doc.get("note"),
                        items),
                num(doc, "receipt_id"));
    }

    private void requireReturnReason(Map<String, Object> doc) {
        Object note = doc.get("note");
        if (is(doc, "receipt_type", "SUPPLIER_RETURN") && (note == null || note.toString().isBlank()))
            throw invalid("Nhập lý do trả hàng trước khi gửi duyệt hoặc xác nhận.");
    }

    public Map<String, Object> confirm(Account a, int id) {
        return confirm(a, id, null, null);
    }

    public Map<String, Object> confirm(Account a, int id, Map<Integer, Integer> expectedRemaining) {
        return confirm(a, id, expectedRemaining, null);
    }

    /**
     * Owner confirmation. PURCHASE_ORDER: DRAFT|PENDING → CONFIRMED. RECEIPT: DRAFT|PENDING → APPROVED
     * ("Chờ kiểm hàng"): stock is unchanged until labels are scanned and the goods check is closed
     * ({@link #receive}). SUPPLIER_RETURN: this is
     * "Xác nhận xuất trả" (the only place a return reduces stock); from DRAFT|PENDING it first runs the
     * same approval as {@link #approve} ("Xác nhận và xuất trả").
     */
    public Map<String, Object> confirm(
            Account a, int id, Map<Integer, Integer> expectedRemaining, List<Pick> picks) {
        policy.owner(a);
        s.lock();
        var doc = header(id);
        if (is(doc, "status", "CONFIRMED")) return doc;
        if (is(doc, "receipt_type", "SUPPLIER_RETURN")) return dispatch(a, doc, picks);
        if (is(doc, "receipt_type", "RECEIPT") && is(doc, "status", "APPROVED")) return doc;
        if (!is(doc, "status", "PENDING_CONFIRMATION") && !is(doc, "status", "DRAFT"))
            throw invalid("Phiếu không ở trạng thái có thể xác nhận.");
        // Receipt of replacement goods for a supplier return (exchange) instead of a purchase order.
        boolean exchange =
                is(doc, "receipt_type", "RECEIPT") && exchangeSource(header(num(doc, "source_receipt_id")));
        if (is(doc, "receipt_type", "RECEIPT") && !exchange && expectedRemaining != null)
            checkStale(id, expectedRemaining);
        validateExisting(doc);
        if (is(doc, "receipt_type", "RECEIPT")) {
            s.migrated(
                    () -> s.jdbc().update("UPDATE stock_receipt_item SET scanned_quantity=0 WHERE receipt_id=?", id));
            s.jdbc()
                    .update(
                            "UPDATE stock_receipt SET status='APPROVED',confirmed_by=?,confirmed_at=CURRENT_TIMESTAMP"
                                    + " WHERE receipt_id=?",
                            a.id(),
                            id);
            // Phiếu nhập theo đơn đặt: thanh toán được ngay từ Chờ kiểm hàng, bắt đầu với "chưa trả gì"
            if (!exchange)
                s.jdbc()
                        .update(
                                "UPDATE stock_receipt SET paid_before_tracking=0 WHERE receipt_id=? AND"
                                        + " paid_before_tracking IS NULL",
                                id);
            s.audit(a.id(), "DOCUMENT_CONFIRM", id, "RECEIPT");
            return header(id);
        }
        s.jdbc()
                .update(
                        "UPDATE stock_receipt SET"
                                + " status='CONFIRMED',confirmed_by=?,confirmed_at=CURRENT_TIMESTAMP WHERE"
                                + " receipt_id=?",
                        a.id(),
                        id);
        s.audit(a.id(), "DOCUMENT_CONFIRM", id, (String) doc.get("receipt_type"));
        return header(id);
    }

    private static String label(Map<String, Object> v) {
        return v.get("product_name") + " · " + v.get("color") + " · " + v.get("size");
    }

    private Map<String, Object> waitingCheck(int id) {
        var doc = header(id);
        if (!is(doc, "receipt_type", "RECEIPT") || !is(doc, "status", "APPROVED"))
            throw invalid("Phiếu nhập không ở trạng thái chờ kiểm hàng.");
        return doc;
    }

    /**
     * Goods check: scanning the variant's shared code adds 1 to its line; a typed count ({@code itemId} +
     * {@code quantity}) sets the line (also used for "bớt 1"). The Owner may count past the receipt line
     * (decided once when closing the check); a family member stops at the receipt quantity.
     */
    public Map<String, Object> scan(Account a, int id, Scan r) {
        policy.create(a, "RECEIPT");
        s.lock();
        waitingCheck(id);
        return s.migrated(() -> scanLine(a, id, r));
    }

    private Map<String, Object> scanLine(Account a, int id, Scan r) {
        var lines = lines(id);
        Map<String, Object> line;
        int target;
        if (r.code() != null && !r.code().isBlank()) {
            String code = r.code().trim().toUpperCase(Locale.ROOT);
            var found =
                    s.jdbc()
                            .queryForList(
                                    "SELECT d.detail_id,d.color,d.size,p.product_name FROM product_detail d"
                                            + " JOIN product p ON p.product_id=d.product_id WHERE d.barcode IN (?,?)"
                                            + " ORDER BY d.barcode=? DESC",
                                    code,
                                    r.code().trim(),
                                    r.code().trim()); // barcode is case-sensitive: as typed or upper case
            if (found.isEmpty())
                throw new ApiException(
                        404,
                        "BARCODE_NOT_FOUND",
                        "Không tìm thấy hàng hóa có mã " + code + ".");
            int detail = num(found.get(0), "detail_id");
            line =
                    lines.stream()
                            .filter(l -> num(l, "detail_id") == detail)
                            .findFirst()
                            .orElseThrow(
                                    () ->
                                            new ApiException(
                                                    409,
                                                    "SCAN_NOT_IN_RECEIPT",
                                                    label(found.get(0))
                                                            + " không có trong phiếu nhập này. Kiểm tra lại hàng giao"
                                                            + " (sai mẫu/màu/size?)."));
            target = num(line, "scanned_quantity") + 1;
        } else if (r.itemId() != null && r.quantity() != null) {
            line =
                    lines.stream()
                            .filter(l -> num(l, "receipt_item_id") == r.itemId())
                            .findFirst()
                            .orElseThrow(() -> invalid("Dòng hàng không thuộc phiếu nhập này."));
            target = r.quantity();
        } else throw invalid("Cần mã hàng, hoặc dòng hàng và số lượng.");
        int expected = num(line, "quantity");
        // Hàng đổi của nhà cung cấp không được nhận vượt (lúc chốt cũng chặn), nên chặn ngay khi quét.
        if (target > expected && exchangeSource(header(num(header(id), "source_receipt_id"))))
            throw new ApiException(
                    409,
                    "SCAN_OVER_EXCHANGE",
                    label(line) + ": phiếu nhập hàng đổi chỉ có " + expected
                            + " sản phẩm, đã quét đủ. Hàng đổi không nhận thừa được.");
        // Số trên phiếu đã là số thực nhận (nhập lúc xác nhận phiếu), nên không ai được đếm quá số đó.
        if (target > expected)
            throw new ApiException(
                    409,
                    "SCAN_OVER",
                    label(line) + ": phiếu chỉ có " + expected + " sản phẩm, đã đếm đủ. Không cộng thêm được.");
        s.jdbc()
                .update(
                        "UPDATE stock_receipt_item SET scanned_quantity=? WHERE receipt_item_id=?",
                        target,
                        num(line, "receipt_item_id"));
        var result = new HashMap<>(line);
        result.put("scanned_quantity", target);
        return result;
    }

    /**
     * "Chốt nhận hàng": the only place a receipt increases stock, by the scanned quantities. Each line
     * becomes what was scanned (expected_quantity keeps the number on the receipt); lines with nothing
     * scanned are dropped, so the purchase order still shows them as missing. A difference needs a
     * reason and the Owner; a family member can close a check only when everything matches.
     */
    public Map<String, Object> receive(Account a, int id, String reason) {
        return receive(a, id, reason, null);
    }

    /**
     * surplus: cách xử lý phần quét thừa của từng dòng (receipt_item_id -> BUY/GIFT/RETURN).
     * null = cách cũ (phần thừa tính tiền như mua thêm); có gửi thì mọi dòng thừa phải được chọn.
     */
    public Map<String, Object> receive(Account a, int id, String reason, Map<Integer, String> surplus) {
        return receive(a, id, reason, surplus, false);
    }

    /** lost=true: nhập kho số đã đếm; phần thiếu là hàng mất trong cửa hàng (Owner, bắt buộc lý do). */
    public Map<String, Object> receive(Account a, int id, String reason, Map<Integer, String> surplus, boolean lost) {
        policy.create(a, "RECEIPT");
        s.lock();
        var doc = header(id);
        if (is(doc, "receipt_type", "RECEIPT") && is(doc, "status", "CONFIRMED")) return doc;
        waitingCheck(id);
        return s.migrated(() -> closeCheck(a, doc, reason, surplus, lost));
    }

    private static final Set<String> SURPLUS = Set.of("BUY", "GIFT", "RETURN");

    /** Ghi chú hao hụt lưu ở receive_note (tối đa 255 ký tự). */
    private static String lossNote(List<String> losses, String note) {
        String text = String.join("; ", losses) + " · Lý do: " + note;
        return text.length() > 255 ? text.substring(0, 255) : text;
    }

    private Map<String, Object> closeCheck(
            Account a, Map<String, Object> doc, String reason, Map<Integer, String> surplus, boolean lost) {
        int id = num(doc, "receipt_id");
        var lines = lines(id);
        var diffs = new ArrayList<String>();
        var losses = new ArrayList<String>();
        boolean onlyShort = true;
        long total = 0;
        for (var l : lines) {
            int qty = num(l, "quantity"), scanned = num(l, "scanned_quantity");
            total += scanned;
            if (scanned != qty) diffs.add(label(l) + ": phiếu " + qty + ", quét " + scanned);
            if (scanned > qty) onlyShort = false;
            if (scanned < qty) losses.add(label(l) + ": mất " + (qty - scanned) + " (phiếu " + qty + ", đếm " + scanned + ")");
        }
        if (total == 0) throw invalid("Chưa quét sản phẩm nào. Nếu hàng chưa về, hãy hủy phiếu nhập.");
        String note = reason == null ? "" : reason.trim();
        boolean exchange = exchangeSource(header(num(doc, "source_receipt_id")));
        // Mất hàng trong cửa hàng (đếm thiếu ở bước nhập kho): Owner nhập kho số đã đếm, có lý do. Phiếu nhập giữ
        // nguyên số và tiền (nhà cung cấp đã giao đủ), phần thiếu ghi là hao hụt. Không áp dụng cho hàng đổi.
        boolean lossMode = lost && !diffs.isEmpty() && onlyShort && !exchange;
        if (lossMode) {
            policy.owner(a);
            if (note.isEmpty()) throw invalid("Nhập lý do mất hàng.");
        }
        // Bước kiểm hàng chỉ còn dán và quét tem: phải quét đủ số trên phiếu (nhận thiếu đã ghi lý do lúc lập phiếu).
        if (!diffs.isEmpty() && !lossMode)
            throw invalid("Chưa quét đủ tem (" + String.join("; ", diffs) + "). Quét đủ số trên phiếu rồi mới nhập kho.");
        // Phần quét thừa: Owner chọn mua thêm (tính tiền), NCC tặng (dòng riêng giá 0đ) hay trả lại NCC (không nhập).
        var choice = new HashMap<Integer, String>();
        var handling = new ArrayList<String>();
        for (var l : lines) {
            int qty = num(l, "quantity"), scanned = num(l, "scanned_quantity");
            if (exchange || scanned <= qty) continue;
            String c = surplus == null ? "BUY" : surplus.get(num(l, "receipt_item_id"));
            if (c == null || !SURPLUS.contains(c))
                throw invalid("Chọn cách xử lý " + (scanned - qty) + " sản phẩm thừa của " + label(l)
                        + ": mua thêm, NCC tặng hoặc trả lại NCC.");
            choice.put(num(l, "receipt_item_id"), c);
            handling.add(label(l) + " thừa " + (scanned - qty) + ": "
                    + switch (c) { case "GIFT" -> "NCC tặng"; case "RETURN" -> "trả lại NCC"; default -> "mua thêm"; });
        }
        var giveBack = new ArrayList<Line>();
        for (var l : lines) {
            int item = num(l, "receipt_item_id"),
                    detail = num(l, "detail_id"),
                    qty = num(l, "quantity"),
                    scanned = num(l, "scanned_quantity"),
                    src = num(l, "source_receipt_item_id");
            String c = choice.get(item);
            // NCC tặng: số trên phiếu giữ giá, phần thừa thành dòng 0đ. Trả lại NCC: nhập đủ số đã nhận (hàng đã
            // về kho), rồi tự lập phiếu trả phần thừa để Owner xuất trả và báo nhà cung cấp.
            int gift = "GIFT".equals(c) ? scanned - qty : 0;
            if (gift > 0) scanned = qty;
            if ("RETURN".equals(c)) giveBack.add(new Line(detail, scanned - qty, (BigDecimal) l.get("unit_price"), item));
            // Hao hụt: dòng giữ số trên phiếu (vẫn tính tiền), kho chỉ cộng số đã đếm.
            boolean keep = lossMode && scanned < qty;
            if (scanned == 0 && !keep) {
                s.jdbc().update("DELETE FROM stock_receipt_item WHERE receipt_item_id=?", item);
                continue;
            }
            // Another receipt of the same order may have been closed meanwhile. More than the order is
            // only what the Owner accepted while scanning (and never for exchanged goods).
            long base = exchange ? exchanged(src) : num(s.one("SELECT quantity FROM stock_receipt_item WHERE receipt_item_id=?", src), "quantity");
            long left = Math.max(0, base - handled(src, "RECEIPT"));
            // Nhận theo đơn đặt được phép nhận thừa (đã ghi lý do lúc lập phiếu) và mỗi đơn chỉ có một phiếu nhập
            // đang mở, nên chỉ còn chặn vượt với hàng đổi của nhà cung cấp.
            if (exchange && scanned > left)
                throw invalid(
                        String.format(
                                "%s: nguồn chỉ còn chờ nhận %d nhưng đã quét %d. Có đợt nhập khác vừa được chốt;"
                                        + " hãy kiểm lại số quét.",
                                label(l), left, scanned));
            s.jdbc()
                    .update(
                            "UPDATE stock_receipt_item SET quantity=?,expected_quantity=? WHERE receipt_item_id=?",
                            keep ? qty : scanned,
                            qty,
                            item);
            if (scanned > 0 && s.jdbc()
                            .update(
                                    "UPDATE product_detail SET stock_quantity=stock_quantity+? WHERE detail_id=?"
                                            + " AND stock_quantity<=2147483647-?",
                                    scanned,
                                    detail,
                                    scanned)
                    != 1) throw invalid("Tổng tồn vượt giới hạn cho phép.");
            if (scanned > 0)
                movement(a, detail, scanned, "RECEIPT", item, null, "receipt:" + id + ":" + item, "Nhập theo phiếu #" + id);
            if (gift > 0) {
                // Số quét được chia sang dòng tặng, để tổng số đã quét vẫn đúng.
                s.jdbc().update("UPDATE stock_receipt_item SET scanned_quantity=? WHERE receipt_item_id=?", qty, item);
                // Dòng NCC tặng: đơn giá 0đ, expected_quantity=0 để giao diện ghi "NCC tặng"; công nợ không tăng.
                int giftItem = s.insert(
                        "INSERT INTO stock_receipt_item(receipt_id,detail_id,source_receipt_item_id,quantity,unit_price,"
                                + "scanned_quantity,expected_quantity) VALUES(?,?,?,?,0,?,0)",
                        id, detail, src, gift, gift);
                if (s.jdbc().update(
                                "UPDATE product_detail SET stock_quantity=stock_quantity+? WHERE detail_id=?"
                                        + " AND stock_quantity<=2147483647-?",
                                gift, detail, gift)
                        != 1) throw invalid("Tổng tồn vượt giới hạn cho phép.");
                movement(a, detail, gift, "RECEIPT", giftItem, null, "receipt:" + id + ":" + giftItem,
                        "NCC tặng theo phiếu #" + id);
            }
        }
        s.jdbc()
                .update(
                        "UPDATE stock_receipt SET status='CONFIRMED',confirmed_by=?,confirmed_at=CURRENT_TIMESTAMP,"
                                + "receive_note=? WHERE receipt_id=?",
                        a.id(),
                        lossMode
                                ? lossNote(losses, note)
                                : note.isEmpty() ? null : note,
                        id);
        Integer returnId = giveBack.isEmpty() ? null : surplusReturn(a, id, giveBack);
        String summary = (diffs.isEmpty()
                        ? "Khớp phiếu"
                        : (lossMode ? "Hao hụt khi nhập kho: " + String.join("; ", losses) : String.join("; ", diffs))
                                + " · Lý do: " + note)
                + (handling.isEmpty() ? "" : " · Phần thừa: " + String.join("; ", handling))
                + (returnId == null ? "" : " · Đã lập phiếu trả " + String.format(Locale.ROOT, "PT%05d", returnId));
        s.audit(a.id(), "DOCUMENT_RECEIVE", id, summary.length() > 500 ? summary.substring(0, 500) : summary);
        if (!exchange) {
            // A purchase received from now on starts with nothing paid; payments are recorded separately.
            s.jdbc()
                    .update(
                            "UPDATE stock_receipt SET paid_before_tracking=0 WHERE receipt_id=? AND"
                                    + " paid_before_tracking IS NULL",
                            id);
            int po = num(doc, "source_receipt_id");
            long missing = remaining(po);
            // Nhận thiếu: đơn đặt TỰ ĐÓNG luôn, không chờ giao bù. Cần thêm hàng thì lập đơn đặt mới.
            // (Chỉ đóng khi không còn phiếu nhập nào khác của đơn này đang xử lý dở.)
            boolean otherOpen =
                    s.count(
                            "SELECT COUNT(*) FROM stock_receipt WHERE source_receipt_id=? AND receipt_type='RECEIPT'"
                                    + " AND status IN ('DRAFT','PENDING_CONFIRMATION','APPROVED')",
                            po)
                            > 0;
            if (missing > 0 && !otherOpen) {
                String poCode = String.format(Locale.ROOT, "PD%05d", po);
                String receiptCode = String.format(Locale.ROOT, "PN%05d", id);
                // Lý do nhận thiếu do người nhận ghi ở phiếu nhập (ghi chú) lúc lập phiếu
                String why = doc.get("note") == null ? "" : doc.get("note").toString().trim();
                String closeReason = "Nhận thiếu " + missing + " sản phẩm ở phiếu nhập " + receiptCode
                        + (why.isEmpty() ? "" : ": " + why)
                        + ". Cần thêm hàng thì lập đơn đặt mới.";
                s.jdbc()
                        .update(
                                "UPDATE stock_receipt SET status='CLOSED',closed_at=CURRENT_TIMESTAMP,close_reason=?"
                                        + " WHERE receipt_id=? AND status='CONFIRMED'",
                                closeReason,
                                po);
                s.audit(a.id(), "DOCUMENT_CLOSE", po, closeReason);
                notifyOwners(
                        po,
                        "Đơn đặt nhận thiếu hàng",
                        "Đơn đặt " + poCode + " nhận thiếu " + missing + " sản phẩm (phiếu nhập " + receiptCode
                                + "). Đơn đã tự đóng; cần thêm hàng thì lập đơn đặt mới.",
                        "WAREHOUSE_SHORTAGE");
            }
        }
        var result = new HashMap<>(header(id));
        if (returnId != null) result.put("surplus_return_id", returnId);
        return result;
    }

    /**
     * Phiếu trả hàng NCC tự lập cho phần giao thừa Owner chọn "Trả lại NCC": nguồn là phiếu nhập vừa chốt,
     * đơn giá theo dòng nhập. Owner đã quyết định nên phiếu ở trạng thái "Chờ xuất trả" (APPROVED); tồn kho
     * chỉ giảm khi Owner bấm "Xác nhận xuất trả" như mọi phiếu trả khác.
     */
    private int surplusReturn(Account a, int receiptId, List<Line> items) {
        String code = String.format(Locale.ROOT, "PN%05d", receiptId);
        var r = new Document("SUPPLIER_RETURN", receiptId, null, "Trả phần giao thừa khi kiểm hàng phiếu " + code, items);
        validate(r, null);
        int returnId = s.insert(
                "INSERT INTO stock_receipt(receipt_type,source_receipt_id,manufacturer_name,created_by,note,status,"
                        + "confirmed_by,confirmed_at) VALUES('SUPPLIER_RETURN',?,NULL,?,?,'APPROVED',?,CURRENT_TIMESTAMP)",
                receiptId, a.id(), r.note(), a.id());
        writeLines(returnId, r);
        s.audit(a.id(), "DOCUMENT_CREATE", returnId, "SUPPLIER_RETURN · phần thừa của " + code);
        s.audit(a.id(), "DOCUMENT_APPROVE", returnId, "SUPPLIER_RETURN");
        return returnId;
    }

    /** Owner approves a supplier return: DRAFT|PENDING_CONFIRMATION → APPROVED. Stock is unchanged. */
    public Map<String, Object> approve(Account a, int id) {
        policy.owner(a);
        s.lock();
        var doc = header(id);
        if (!is(doc, "receipt_type", "SUPPLIER_RETURN"))
            throw invalid("Chỉ phiếu trả hàng nhà cung cấp có bước duyệt trước khi xuất trả.");
        if (is(doc, "status", "APPROVED") || is(doc, "status", "CONFIRMED")) return doc;
        approveReturn(a, doc);
        return header(id);
    }

    private void approveReturn(Account a, Map<String, Object> doc) {
        if (!is(doc, "status", "DRAFT") && !is(doc, "status", "PENDING_CONFIRMATION"))
            throw invalid("Phiếu trả không ở trạng thái có thể duyệt.");
        requireReturnReason(doc);
        // Checked against already dispatched returns; approval reserves nothing (checked again at dispatch).
        validateExisting(doc);
        int id = num(doc, "receipt_id");
        s.jdbc()
                .update(
                        "UPDATE stock_receipt SET status='APPROVED',confirmed_by=?,confirmed_at=CURRENT_TIMESTAMP"
                                + " WHERE receipt_id=?",
                        a.id(),
                        id);
        s.audit(a.id(), "DOCUMENT_APPROVE", id, "SUPPLIER_RETURN");
    }

    /**
     * The single stock path of a supplier return. Runs under the warehouse lock and in the caller's
     * transaction: any failure rolls back approval, location and stock changes together.
     */
    private Map<String, Object> dispatch(Account a, Map<String, Object> doc, List<Pick> picks) {
        int id = num(doc, "receipt_id");
        if (picks == null || picks.isEmpty())
            throw invalid("Chọn vị trí lấy hàng và số lượng lấy ở từng vị trí trước khi xuất trả.");
        if (is(doc, "status", "DRAFT") || is(doc, "status", "PENDING_CONFIRMATION")) approveReturn(a, doc);
        else if (!is(doc, "status", "APPROVED"))
            throw invalid("Chỉ xuất trả phiếu đã duyệt (chờ xuất trả).");
        doc = header(id);
        requireReturnReason(doc);
        // Recheck inside the lock against returns already dispatched: the first return dispatched wins,
        // a later one exceeding what is left fails here with "Trả vượt".
        validateExisting(doc);
        var lines = lines(id);
        var byItem = new HashMap<Integer, List<Pick>>();
        var seen = new HashSet<String>();
        for (var p : picks) {
            if (lines.stream().noneMatch(l -> num(l, "receipt_item_id") == p.itemId()))
                throw invalid("Dòng lấy hàng không thuộc phiếu trả này.");
            if (!seen.add(p.itemId() + ":" + p.locationId()))
                throw invalid("Mỗi vị trí chỉ khai báo một lần cho mỗi dòng hàng.");
            byItem.computeIfAbsent(p.itemId(), k -> new ArrayList<>()).add(p);
        }
        String reason = "Trả NCC phiếu #" + id + ": " + doc.get("note");
        if (reason.length() > 255) reason = reason.substring(0, 255);
        for (var line : lines)
            takeStock(a, line, byItem.getOrDefault(num(line, "receipt_item_id"), List.of()), reason);
        s.jdbc()
                .update(
                        "UPDATE stock_receipt SET status='CONFIRMED' WHERE receipt_id=? AND status='APPROVED'", id);
        s.audit(a.id(), "DOCUMENT_DISPATCH", id, "SUPPLIER_RETURN");
        return header(id);
    }

    private void takeStock(Account a, Map<String, Object> line, List<Pick> picks, String reason) {
        int detail = num(line, "detail_id"),
                qty = num(line, "quantity"),
                item = num(line, "receipt_item_id");
        String label = line.get("product_name") + " · " + line.get("color") + " · " + line.get("size");
        int picked = picks.stream().mapToInt(Pick::quantity).sum();
        if (picked != qty)
            throw invalid(String.format("%s: cần lấy %d nhưng phân bổ vị trí là %d.", label, qty, picked));
        var variant =
                s.one("SELECT stock_quantity FROM product_detail WHERE detail_id=? FOR UPDATE", detail);
        long stock = num(variant, "stock_quantity");
        if (stock < qty)
            throw invalid(String.format("%s: tồn hiện tại %d, không đủ trả %d.", label, stock, qty));
        int held = s.held(detail);
        if (stock - qty < held)
            throw invalid(String.format(
                    "%s: tồn %d, đang giữ cho đơn bán %d — chỉ xuất trả được tối đa %d.",
                    label, stock, held, Math.max(0, stock - held)));
        long assigned =
                s.count("SELECT COALESCE(SUM(quantity),0) FROM product_location WHERE detail_id=?", detail);
        if (assigned > stock)
            throw invalid(label + ": tồn tại vị trí lớn hơn tổng tồn; cần đối soát trước khi xuất trả.");
        for (var p : picks) {
            if (p.locationId() == null) {
                if (p.quantity() > stock - assigned)
                    throw invalid(
                            String.format(
                                    "%s: hàng chưa xếp vị trí chỉ còn %d, không lấy được %d.",
                                    label, stock - assigned, p.quantity()));
                movement(a, detail, -p.quantity(), "SUPPLIER_RETURN", item, null, "return:" + item + ":unassigned", reason);
                continue;
            }
            var rows =
                    s.jdbc()
                            .queryForList(
                                    s.withTierLabel("""
                SELECT l.quantity,l.detail_id,TIER_LABEL AS tier_label FROM product_location l
                JOIN shelf_level t ON t.shelf_level_id=l.shelf_level_id JOIN rack r ON r.rack_id=t.rack_id
                WHERE l.product_location_id=? FOR UPDATE
                """),
                                    p.locationId());
            if (rows.isEmpty() || num(rows.get(0), "detail_id") != detail)
                throw invalid(label + ": vị trí đã chọn không chứa biến thể này.");
            var loc = rows.get(0);
            String where = (String) loc.get("tier_label");
            int changed =
                    s.jdbc()
                            .update(
                                    "UPDATE product_location SET quantity=quantity-?,updated_at=CURRENT_TIMESTAMP"
                                            + " WHERE product_location_id=? AND quantity>=?",
                                    p.quantity(),
                                    p.locationId(),
                                    p.quantity());
            if (changed != 1)
                throw invalid(
                        String.format(
                                "%s: vị trí %s chỉ còn %d, không lấy được %d.",
                                label, where, num(loc, "quantity"), p.quantity()));
            movement(
                    a,
                    detail,
                    -p.quantity(),
                    "SUPPLIER_RETURN",
                    item,
                    p.locationId(),
                    "return:" + item + ":" + p.locationId(),
                    reason);
        }
        int before = s.jdbc().queryForObject("SELECT stock_quantity FROM product_detail WHERE detail_id=?", Integer.class, detail);
        int changed =
                s.jdbc()
                        .update(
                                "UPDATE product_detail SET stock_quantity=stock_quantity-? WHERE detail_id=? AND"
                                        + " stock_quantity>=?",
                                qty,
                                detail,
                                qty);
        if (changed != 1) throw invalid(label + ": tồn không đủ để xuất trả.");
        s.stockAlert(detail, before);
        // Hàng lỗi được trả trước: đóng các lỗi đang mở của biến thể (báo sớm nhất trước), tối đa số chiếc trả.
        s.units().closeDefects(detail, qty, "RETURNED", reason);
    }

    /** Status/audit trail and stock movements of one document, from the existing audit/movement logs. */
    // Chỉ đọc: chạy chung transaction nếu đã có, không tự mở transaction mới (mỗi transaction tốn thêm ~7 lượt gửi lệnh tới DB cloud)
    @Transactional(propagation = Propagation.SUPPORTS)
    public Map<String, Object> history(Account a, int id) {
        policy.view(a);
        header(id);
        var actions =
                s.jdbc()
                        .queryForList(
                                """
                SELECT l.action_type,l.performed_at,l.new_value,u.full_name AS actor_name FROM audit_log l
                LEFT JOIN `user` u ON u.user_id=l.user_id
                WHERE l.entity_affected='warehouse' AND l.entity_id=? AND l.action_type LIKE 'DOCUMENT_%'
                ORDER BY l.log_id
                """,
                                id);
        var movements =
                s.jdbc()
                        .queryForList(
                                s.withTierLabel("""
                SELECT m.adjustment_id,m.movement_type,m.quantity_change,m.adjusted_at,m.source_location_id,
                  u.full_name AS actor_name,p.product_name,d.color,d.size,r.rack_code,t.level_number,TIER_LABEL AS tier_label
                FROM stock_adjustment m JOIN stock_receipt_item i ON i.receipt_item_id=m.receipt_item_id
                JOIN product_detail d ON d.detail_id=m.detail_id JOIN product p ON p.product_id=d.product_id
                JOIN `user` u ON u.user_id=m.adjusted_by
                LEFT JOIN product_location l ON l.product_location_id=m.source_location_id
                LEFT JOIN shelf_level t ON t.shelf_level_id=l.shelf_level_id
                LEFT JOIN rack r ON r.rack_id=t.rack_id
                WHERE i.receipt_id=? ORDER BY m.adjustment_id
                """),
                                id);
        var offset = s.clockOffset();
        for (var r : actions) storeTime(r, offset, "performed_at");
        for (var r : movements) storeTime(r, offset, "adjusted_at");
        return Map.of("actions", actions, "movements", movements);
    }

    private void movement(
            Account a,
            int detail,
            int change,
            String type,
            int item,
            Integer source,
            String key,
            String reason) {
        s.movement(a.id(), detail, change, type, item, source, key, reason);
    }

    public Map<String, Object> end(Account a, int id, String action, String reason) {
        policy.owner(a);
        s.lock();
        var doc = header(id);
        if (reason == null || reason.isBlank()) throw invalid("Cần nhập lý do.");
        String target =
                switch (action) {
                    case "reject" -> "REJECTED";
                    case "cancel" -> "CANCELLED";
                    case "close" -> "CLOSED";
                    default -> throw invalid("Thao tác không hợp lệ.");
                };
        if (is(doc, "status", target)) return doc;
        if ("close".equals(action)) {
            if (!is(doc, "receipt_type", "PURCHASE_ORDER") || !is(doc, "status", "CONFIRMED"))
                throw invalid("Chỉ đóng đơn đặt đã xác nhận.");
            if (s.count(
                    "SELECT COUNT(*) FROM stock_receipt WHERE source_receipt_id=? AND"
                            + " receipt_type='RECEIPT' AND status IN ('DRAFT','PENDING_CONFIRMATION','APPROVED')",
                    id)
                    > 0) throw invalid("Cần xử lý các phiếu nhập nháp/chờ xác nhận/chờ kiểm hàng trước khi đóng đơn đặt.");
            s.jdbc()
                    .update(
                            "UPDATE stock_receipt SET status='CLOSED',closed_at=CURRENT_TIMESTAMP,close_reason=?"
                                    + " WHERE receipt_id=?",
                            reason,
                            id);
        } else if ("cancel".equals(action)
                && is(doc, "receipt_type", "PURCHASE_ORDER")
                && is(doc, "status", "CONFIRMED")) {
            // A confirmed order may still be cancelled while nothing was actually received.
            // Ghi rõ phiếu nhập nào đang chặn và cần làm gì, để người dùng hiểu ngay.
            var open = s.jdbc().queryForList(
                    "SELECT receipt_id,status FROM stock_receipt WHERE source_receipt_id=? AND"
                            + " receipt_type='RECEIPT' AND status IN ('DRAFT','PENDING_CONFIRMATION','APPROVED')"
                            + " ORDER BY receipt_id",
                    id);
            if (!open.isEmpty()) {
                var names = open.stream()
                        .map(r -> String.format(java.util.Locale.ROOT, "PN%05d", num(r, "receipt_id")) + " ("
                                + switch (String.valueOf(r.get("status"))) {
                                    case "DRAFT" -> "Nháp";
                                    case "PENDING_CONFIRMATION" -> "Chờ xác nhận";
                                    default -> "Chờ kiểm hàng";
                                } + ")")
                        .toList();
                boolean one = names.size() == 1;
                throw invalid("Đơn này còn " + (one ? "phiếu nhập " : names.size() + " phiếu nhập ")
                        + String.join(", ", names) + " chưa xử lý. Hãy vào trang Phiếu nhập để hủy hoặc hoàn tất "
                        + (one ? "phiếu đó" : "các phiếu đó") + " trước, rồi quay lại hủy đơn.");
            }
            if (s.count(
                    "SELECT COUNT(*) FROM stock_receipt WHERE source_receipt_id=? AND"
                            + " receipt_type='RECEIPT' AND status='CONFIRMED'",
                    id)
                    > 0)
                throw invalid(
                        "Đơn đặt đã có hàng nhập thực tế nên không hủy được. Cần thêm hàng thì lập đơn đặt mới.");
            s.jdbc()
                    .update(
                            "UPDATE stock_receipt SET status='CANCELLED',rejection_reason=? WHERE receipt_id=?"
                                    + " AND status='CONFIRMED'",
                            reason,
                            id);
        } else {
            // An approved supplier return / a receipt waiting for its goods check has not touched
            // stock yet, so it can still be cancelled.
            // Phiếu nhập Chờ kiểm hàng đã nhận hàng (và có thể đã thanh toán) nên không hủy nữa; phiếu trả đã duyệt vẫn hủy được.
            var cancellable =
                    is(doc, "receipt_type", "SUPPLIER_RETURN")
                            ? Set.of("DRAFT", "PENDING_CONFIRMATION", "APPROVED")
                            : Set.of("DRAFT", "PENDING_CONFIRMATION");
            if (("reject".equals(action) && !is(doc, "status", "PENDING_CONFIRMATION"))
                    || (!"reject".equals(action) && !cancellable.contains(doc.get("status"))))
                throw invalid(
                        "Không thể hủy/từ chối phiếu đã xử lý. Phiếu nhập đã xác nhận phải dùng phiếu trả.");
            s.jdbc()
                    .update(
                            "UPDATE stock_receipt SET status=?,rejection_reason=? WHERE receipt_id=?",
                            target,
                            reason,
                            id);
        }
        s.audit(a.id(), "DOCUMENT_" + action.toUpperCase(Locale.ROOT), id, reason);
        return header(id);
    }

    /** Copies supplier, lines, quantities and prices of an order into a new draft; no history. */
    public Map<String, Object> copy(Account a, int id) {
        policy.owner(a);
        s.lock();
        var doc = header(id);
        if (!is(doc, "receipt_type", "PURCHASE_ORDER")) throw invalid("Chỉ sao chép phiếu đặt hàng.");
        var items =
                lines(id).stream()
                        .map(
                                l ->
                                        new Line(
                                                num(l, "detail_id"),
                                                num(l, "quantity"),
                                                (BigDecimal) l.get("unit_price"),
                                                null))
                        .toList();
        var copy =
                new Document(
                        "PURCHASE_ORDER", null, (String) doc.get("manufacturer_name"), null, items);
        validate(copy, null);
        int newId =
                s.insert(
                        "INSERT INTO"
                                + " stock_receipt(receipt_type,source_receipt_id,manufacturer_name,created_by,note,status)"
                                + " VALUES('PURCHASE_ORDER',NULL,?,?,NULL,'DRAFT')",
                        copy.manufacturer().trim(),
                        a.id());
        writeLines(newId, copy);
        s.audit(a.id(), "DOCUMENT_COPY", newId, "PURCHASE_ORDER from " + id);
        return header(newId);
    }

    private void checkStale(int id, Map<Integer, Integer> expected) {
        var changes = new ArrayList<String>();
        for (var line : lines(id)) {
            Integer source = (Integer) line.get("source_receipt_item_id");
            if (source == null || !expected.containsKey(source)) continue;
            var original = s.one("SELECT quantity FROM stock_receipt_item WHERE receipt_item_id=?", source);
            long now = Math.max(0, num(original, "quantity") - handled(source, "RECEIPT"));
            if (now != expected.get(source))
                changes.add(
                        line.get("product_name")
                                + " · "
                                + line.get("color")
                                + " · "
                                + line.get("size")
                                + ": còn thiếu lúc xem "
                                + expected.get(source)
                                + ", hiện tại "
                                + now);
        }
        if (!changes.isEmpty())
            throw new com.thors.common.ApiException(
                    409,
                    "WAREHOUSE_STALE",
                    "Số liệu đơn đặt đã thay đổi do có đợt nhập khác vừa được xác nhận. "
                            + String.join("; ", changes)
                            + ". Hãy tải lại và xác nhận lại.");
    }

    private long remaining(int po) {
        return lines(po).stream()
                .mapToLong(l -> Math.max(0, num(l, "quantity") - handled(num(l, "receipt_item_id"), "RECEIPT")))
                .sum();
    }

    private void notifyOwners(int entity, String title, String message, String type) {
        s.notifyOwners("stock_receipt", entity, title, message, type);
    }
}
