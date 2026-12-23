package com.thors.module.warehouse.service;

import com.thors.module.warehouse.repository.WarehouseStore;
import static com.thors.module.warehouse.repository.WarehouseStore.*;

import com.thors.common.ApiException;
import com.thors.module.account.entity.Account;
import com.thors.module.warehouse.entity.*;
import com.thors.module.warehouse.dto.WarehouseRequests.*;
import java.math.BigDecimal;
import java.util.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/**
 * PHIẾU KHO: đặt hàng, nhập hàng, trả hàng nhà cung cấp. Cả ba lưu chung bảng stock_receipt
 * (cột receipt_type) và stock_receipt_item (các dòng hàng).
 *
 * Ba loại phiếu:
 *   - PURCHASE_ORDER (đơn đặt hàng, mã PD): đặt hàng nhà cung cấp, KHÔNG đổi tồn kho.
 *   - RECEIPT (phiếu nhập, mã PN): nhận hàng theo một đơn đặt (hoặc hàng đổi của một phiếu trả).
 *     Xác nhận → "Chờ kiểm hàng" (APPROVED) → quét tem từng sản phẩm (scan) → chốt nhập kho (receive)
 *     mới CỘNG tồn. Nhận thiếu thì đơn đặt tự đóng.
 *   - SUPPLIER_RETURN (phiếu trả, mã PT): trả hàng của một phiếu nhập. Duyệt (approve) → "Chờ xuất trả";
 *     xác nhận xuất trả (confirm) mới TRỪ tồn.
 *
 * Trạng thái chung: DRAFT (nháp) → PENDING_CONFIRMATION (đã gửi chủ cửa hàng) → APPROVED / CONFIRMED;
 * kết thúc khác: REJECTED (từ chối), CANCELLED (hủy), CLOSED (đóng đơn đặt).
 * Nháp là việc riêng của người lập: chủ cửa hàng và thành viên gia đình không thấy nháp của nhau.
 * Mọi thao tác ghi đổi dữ liệu đều chạy sau s.lock() (khóa chung của kho) để hai người bấm cùng lúc không đè nhau,
 * và ghi audit_log (DOCUMENT_*).
 */
@Service
@Transactional(isolation = Isolation.READ_COMMITTED)
public class WarehouseDocuments {
    private final WarehouseStore s;
    private final WarehousePolicy policy;

    /**
     * @param s      truy cập dữ liệu kho dùng chung (SQL, JPA, khóa kho, thẻ kho, thông báo)
     * @param policy kiểm tra quyền chủ cửa hàng / thành viên gia đình
     */
    public WarehouseDocuments(WarehouseStore s, WarehousePolicy policy) {
        this.s = s;
        this.policy = policy;
    }

    /**
     * Đọc phần đầu phiếu (loại, trạng thái, nhà cung cấp, phiếu nguồn...).
     *
     * @param id id phiếu
     * @return phiếu dạng bảng tên cột → giá trị
     * @throws ApiException 404 NOT_FOUND nếu không có
     */
    private Map<String, Object> header(int id) {
        return s.jpa().receipts().findById(id).map(StockReceiptEntity::row)
                .orElseThrow(() -> new com.thors.common.ApiException(404, "NOT_FOUND", "Không tìm thấy dữ liệu kho."));
    }

    /**
     * Các dòng hàng của phiếu, kèm tên sản phẩm, màu, size.
     *
     * @param id id phiếu
     * @return các dòng theo thứ tự lập
     */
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

    /**
     * Số đã xử lý của một dòng nguồn: tổng số lượng trên các phiếu loại {@code type} ĐÃ XÁC NHẬN lấy dòng này làm nguồn
     * (vd đã nhận bao nhiêu của một dòng đơn đặt).
     *
     * @param sourceItem id dòng nguồn
     * @param type       loại phiếu con: RECEIPT hoặc SUPPLIER_RETURN
     * @return tổng số lượng
     */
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

    /** Chuỗi "?,?,?" cho câu IN (...) có {@code n} giá trị. */
    private static String marks(int n) {
        return String.join(",", Collections.nCopies(n, "?"));
    }

    /**
     * Như {@link #handled} nhưng cho NHIỀU dòng nguồn trong một câu SQL (một lượt tới DB):
     * dòng nguồn → tổng số đã ghi ở các phiếu loại {@code type} đã xác nhận, trừ phiếu {@code self}.
     * Dòng nguồn chưa có phiếu nào thì không có trong kết quả (tức 0).
     * Với phiếu trả: chỉ tính phiếu đã xuất trả (CONFIRMED); phiếu trả nháp / chờ duyệt chưa làm giảm số còn được trả,
     * trả vượt bị chặn lại lúc xuất trả.
     */
    private Map<Integer, Long> handledBySource(Collection<Integer> sourceItems, String type, Integer self) {
        var result = new HashMap<Integer, Long>();
        if (sourceItems.isEmpty()) return result;
        var args = new ArrayList<Object>(sourceItems);
        args.add(type);
        args.add(self == null ? 0 : self);
        for (var row : s.jdbc().queryForList(
                "SELECT i.source_receipt_item_id AS item, COALESCE(SUM(i.quantity),0) AS qty FROM stock_receipt_item i"
                        + " JOIN stock_receipt r ON r.receipt_id=i.receipt_id WHERE i.source_receipt_item_id IN ("
                        + marks(sourceItems.size()) + ") AND r.receipt_type=? AND r.status='CONFIRMED'"
                        + " AND r.receipt_id<>? GROUP BY i.source_receipt_item_id",
                args.toArray()))
            result.put(num(row, "item"), ((Number) row.get("qty")).longValue());
        return result;
    }

    // Chỉ đọc: gom mọi câu SQL vào MỘT transaction. Nếu không, mỗi lần gọi repository JPA tự mở transaction riêng (~5 lượt gửi lệnh tới DB cloud mỗi câu).
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public List<Map<String, Object>> list(Account a) {
        policy.view(a);
        var docs =
                s.jdbc()
                        .queryForList(
                                """
                SELECT r.*,COALESCE(r.manufacturer_name,parent.manufacturer_name,root.manufacturer_name) AS manufacturer_name,
                  CASE WHEN r.status<>'CLOSED' THEN r.status_reason END AS rejection_reason,
                  CASE WHEN r.status='CLOSED' THEN r.status_reason END AS close_reason,u.full_name AS creator_name,u.role AS creator_role,c.full_name AS confirmer_name,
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
        // Nháp là việc riêng của bên lập (chủ cửa hàng / người nhà): bên kia không thấy
        docs.removeIf(d -> WarehouseOrders.hiddenDraft(a, d));
        // Phiếu trả người nhà lập mà chủ cửa hàng đã hủy: phiếu của ai người đó quản lý, chủ cửa hàng không cần thấy
        if ("OWNER".equals(a.role()))
            docs.removeIf(d -> "SUPPLIER_RETURN".equals(d.get("receipt_type"))
                    && Set.of("CANCELLED", "REJECTED").contains(d.get("status"))
                    && !"OWNER".equals(d.get("creator_role")));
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
                SELECT i.*,p.product_name,d.color,d.size,d.barcode,d.price,d.product_id,d.status AS variant_status,
                  p.status AS product_status,COALESCE(h.done,0) AS handled_quantity,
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
        // Phiếu nhập chờ kiểm hàng mà người nhà đã kiểm, xếp kệ và gửi: kèm yêu cầu để chủ cửa hàng xác nhận
        var waiting = docs.stream()
                .filter(d -> is(d, "receipt_type", "RECEIPT") && is(d, "status", "APPROVED"))
                .map(d -> num(d, "receipt_id"))
                .toList();
        var requests = receiveRequests(waiting);
        for (var d : docs) {
            var request = requests.get(num(d, "receipt_id"));
            if (request != null && is(d, "status", "APPROVED")) d.put("receive_request", request);
        }
        return docs;
    }

    /**
     * KIỂM TRA NỘI DUNG PHIẾU trước khi lưu / gửi / xác nhận:
     *   - Đơn đặt: có nhà cung cấp, không có phiếu nguồn, dòng không có dòng nguồn.
     *   - Phiếu nhập / trả: có phiếu nguồn đã xác nhận đúng loại; mỗi dòng phải thuộc phiếu nguồn,
     *     đúng màu/size và đơn giá của dòng nguồn.
     *   - Phiếu nhập theo đơn: đơn còn hàng chưa nhận; nhận thiếu / thừa so với đơn thì bắt buộc ghi lý do.
     *   - Không trả vượt số đã nhập; không nhận hàng đổi vượt số nhà cung cấp đồng ý đổi.
     *   - Mỗi màu/size chỉ một dòng.
     *
     * @param r    nội dung phiếu
     * @param self id phiếu đang sửa (để không tính chính nó vào số đã trả); null khi tạo mới
     * @throws ApiException 400 kèm câu báo cụ thể
     */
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
                var sourceItems = s.jdbc()
                        .queryForList(
                                "SELECT receipt_item_id,quantity FROM stock_receipt_item WHERE receipt_id=?",
                                r.sourceId());
                var received = handledBySource(
                        sourceItems.stream().map(it -> num(it, "receipt_item_id")).toList(), "RECEIPT", null);
                for (var it : sourceItems) {
                    int itemId = num(it, "receipt_item_id");
                    long left = Math.max(0, num(it, "quantity") - received.getOrDefault(itemId, 0L));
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
        // Đọc trước, mỗi loại MỘT câu SQL cho cả phiếu (trước đây mỗi dòng vài câu, phiếu dài lưu rất chậm trên DB cloud):
        // màu/size có thật, dòng nguồn, số đã nhận / đã trả của từng dòng nguồn.
        boolean order = "PURCHASE_ORDER".equals(r.type());
        boolean receipt = "RECEIPT".equals(r.type());
        boolean exchange = receipt && exchangeSource(source(r));
        var detailIds = r.items().stream().map(Line::detailId).distinct().toList();
        var knownDetails = new HashSet<Integer>();
        if (!detailIds.isEmpty())
            for (var row : s.jdbc().queryForList(
                    "SELECT detail_id FROM product_detail WHERE detail_id IN (" + marks(detailIds.size()) + ")",
                    detailIds.toArray()))
                knownDetails.add(num(row, "detail_id"));
        var sourceIds = order
                ? List.<Integer>of()
                : r.items().stream().map(Line::sourceItemId).filter(Objects::nonNull).distinct().toList();
        var originals = new HashMap<Integer, Map<String, Object>>();
        if (!sourceIds.isEmpty())
            for (var row : s.jdbc().queryForList(
                    "SELECT * FROM stock_receipt_item WHERE receipt_item_id IN (" + marks(sourceIds.size()) + ")",
                    sourceIds.toArray()))
                originals.put(num(row, "receipt_item_id"), row);
        var doneBySource = order || exchange
                ? Map.<Integer, Long>of()
                : receipt
                        ? handledBySource(sourceIds, "RECEIPT", null)
                        : handledBySource(sourceIds, "SUPPLIER_RETURN", self);
        var seen = new HashSet<Integer>();
        for (var line : r.items()) {
            if (!knownDetails.contains(line.detailId())) throw notFound();
            if (!seen.add(line.detailId()))
                throw invalid("Mỗi màu/size chỉ được có một dòng trong phiếu.");
            if (order) {
                if (line.sourceItemId() != null) throw invalid("Dòng đặt hàng không có dòng nguồn.");
            } else {
                if (line.sourceItemId() == null) throw invalid("Dòng nhập/trả phải liên kết dòng nguồn.");
                var original = originals.get(line.sourceItemId());
                if (original == null) throw notFound();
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
                // Hàng đổi hiếm và ít dòng: vẫn hỏi từng dòng như cũ
                long base = exchange ? exchanged(line.sourceItemId()) : num(original, "quantity"),
                        done = exchange
                                ? handled(line.sourceItemId(), r.type())
                                : doneBySource.getOrDefault(line.sourceItemId(), 0L);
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

    /**
     * Phiếu nguồn là phiếu trả nhà cung cấp, tức phiếu nhập đang nhận HÀNG ĐỔI (không phải hàng theo đơn đặt).
     */
    private static boolean exchangeSource(Map<String, Object> source) {
        return is(source, "receipt_type", "SUPPLIER_RETURN");
    }

    /** Đọc phiếu nguồn của phiếu đang lập. */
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

    /**
     * TẠO PHIẾU NHÁP (đặt hàng, nhập hàng, trả nhà cung cấp).
     * Một đơn đặt chỉ có MỘT phiếu nhập đang xử lý: ai bấm trước lập được, người sau báo lỗi.
     *
     * @param a người đang đăng nhập
     * @param r loại phiếu, phiếu nguồn, nhà cung cấp, ghi chú, các dòng hàng
     * @return phiếu vừa tạo
     * @throws ApiException 409 RECEIPT_IN_PROGRESS nếu đơn đã có phiếu nhập đang xử lý; lỗi từ validate
     */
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
        int id = newDocument(r.type(), r.sourceId(), manufacturer, a.id(), r.note(), "DRAFT");
        writeLines(id, r);
        s.audit(a.id(), "DOCUMENT_CREATE", id, r.type());
        return header(id);
    }

    /** Thêm một phiếu kho (stock_receipt) qua JPA, trả mã phiếu. */
    private int newDocument(String type, Integer source, String manufacturer, int creator, String note, String status) {
        var doc = new StockReceiptEntity();
        doc.receiptType = type;
        doc.sourceReceiptId = source;
        doc.manufacturerName = manufacturer;
        doc.createdBy = creator;
        doc.note = note;
        doc.status = status;
        // đọc lại để có ngày lập phiếu do DB điền
        return s.added(s.jpa().receipts().save(doc)).receiptId;
    }

    /**
     * Ghi các dòng hàng của phiếu (màu/size, số lượng, đơn giá, dòng nguồn).
     *
     * @param id id phiếu
     * @param r  nội dung phiếu
     */
    private void writeLines(int id, Document r) {
        if (r.items().isEmpty()) return;
        // Một câu INSERT nhiều dòng = một lượt gửi tới DB cloud (ghi từng dòng tốn ~0,15 giây mỗi dòng).
        // Mã dòng do DB tự tăng nên JPA saveAll không gộp được, vì vậy ghi bằng SQL.
        var sql = new StringBuilder(
                "INSERT INTO stock_receipt_item (receipt_id,detail_id,source_receipt_item_id,quantity,unit_price) VALUES ");
        var args = new ArrayList<Object>();
        for (var l : r.items()) {
            if (!args.isEmpty()) sql.append(',');
            sql.append("(?,?,?,?,?)");
            args.addAll(Arrays.asList(id, l.detailId(), l.sourceItemId(), l.quantity(), l.unitPrice()));
        }
        s.jdbc().update(sql.toString(), args.toArray());
    }

    /**
     * SỬA PHIẾU NHÁP: thay toàn bộ dòng hàng. Chủ cửa hàng còn sửa được đơn đặt người nhà đã gửi xác nhận.
     * Không được đổi loại phiếu hoặc phiếu nguồn.
     *
     * @param a  người đang đăng nhập
     * @param id id phiếu
     * @param r  nội dung mới
     * @return phiếu sau khi sửa
     */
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
        s.jpa().receiptItems().deleteLines(id);
        s.jpa().receipts().setHeader(
                id,
                "PURCHASE_ORDER".equals(r.type())
                        ? r.manufacturer().trim()
                        : (String) old.get("manufacturer_name"),
                r.note());
        writeLines(id, r);
        s.audit(a.id(), "DOCUMENT_EDIT", id, r.type());
        return header(id);
    }

    /**
     * GỬI PHIẾU NHÁP cho chủ cửa hàng xác nhận (DRAFT → PENDING_CONFIRMATION) và báo cho chủ cửa hàng.
     * Phiếu trả bắt buộc có lý do.
     *
     * @param a  người đang đăng nhập
     * @param id id phiếu
     * @return phiếu sau khi gửi
     */
    public Map<String, Object> submit(Account a, int id) {
        policy.view(a);
        s.lock();
        var doc = header(id);
        policy.edit(a, doc);
        if (is(doc, "status", "PENDING_CONFIRMATION")) return doc;
        if (!is(doc, "status", "DRAFT")) throw invalid("Chỉ gửi xác nhận phiếu nháp.");
        requireReturnReason(doc);
        validateExisting(doc);
        // Phiếu đặt hàng: PENDING_CONFIRMATION hiện là "Nháp - đã gửi" (vẫn ở tab Nháp), chủ xác nhận thì thành Chờ nhập hàng.
        s.jpa().receipts().setStatus(id, "PENDING_CONFIRMATION");
        boolean order = is(doc, "receipt_type", "PURCHASE_ORDER");
        String code = String.format(Locale.ROOT, "PD%05d", id);
        notifyOwners(
                id,
                order ? "Phiếu đặt hàng " + code + " cần xác nhận" : "Phiếu kho chờ xác nhận",
                order
                        ? a.fullName() + " đã lập phiếu đặt hàng " + code + " và gửi bạn xác nhận."
                        : "Phiếu #" + id + " đang chờ chủ cửa hàng xác nhận.",
                "WAREHOUSE_PENDING");
        s.audit(a.id(), "DOCUMENT_SUBMIT", id, "");
        return header(id);
    }

    /**
     * Kiểm tra lại phiếu ĐÃ LƯU (đọc dòng từ DB rồi chạy validate): phải có dòng hàng;
     * đơn đặt không được có hàng ngừng kinh doanh.
     *
     * @param doc phần đầu phiếu
     */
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
        if (is(doc, "receipt_type", "PURCHASE_ORDER")) requireSellable(num(doc, "receipt_id"));
        validate(
                new Document(
                        (String) doc.get("receipt_type"),
                        (Integer) doc.get("source_receipt_id"),
                        (String) doc.get("manufacturer_name"),
                        (String) doc.get("note"),
                        items),
                num(doc, "receipt_id"));
    }

    /** Trạng thái sản phẩm / biến thể đang bán. */
    private static final String SELLING = "ACTIVE";

    /**
     * Phiếu đặt có hàng ngừng kinh doanh (sản phẩm ẩn hoặc biến thể tắt) thì chưa gửi duyệt / xác nhận đặt được:
     * bật lại bên Sản phẩm hoặc xóa dòng đó khỏi phiếu. Lưu nháp và sao chép vẫn giữ các dòng này.
     */
    private void requireSellable(int id) {
        var stopped = s.jdbc()
                .queryForList(
                        """
                SELECT p.product_name,d.color,d.size FROM stock_receipt_item i
                JOIN product_detail d ON d.detail_id=i.detail_id JOIN product p ON p.product_id=d.product_id
                WHERE i.receipt_id=? AND (d.status<>? OR p.status<>?) ORDER BY i.receipt_item_id
                """,
                        id, SELLING, SELLING);
        if (!stopped.isEmpty())
            throw invalid("Phiếu có hàng đang ngừng kinh doanh: "
                    + String.join("; ", stopped.stream().map(WarehouseDocuments::label).toList())
                    + ". Bật lại bên Sản phẩm hoặc xóa khỏi phiếu rồi mới đặt được.");
    }

    /** Phiếu trả nhà cung cấp phải có lý do (ghi chú) trước khi gửi duyệt hoặc xác nhận. */
    private void requireReturnReason(Map<String, Object> doc) {
        Object note = doc.get("note");
        if (is(doc, "receipt_type", "SUPPLIER_RETURN") && (note == null || note.toString().isBlank()))
            throw invalid("Nhập lý do trả hàng trước khi gửi duyệt hoặc xác nhận.");
    }

    /** Xác nhận phiếu không kèm số liệu đơn đặt mà màn hình đang thấy (xem bản đầy đủ bên dưới). */
    public Map<String, Object> confirm(Account a, int id) {
        return confirm(a, id, null);
    }

    /**
     * Owner confirmation. PURCHASE_ORDER: DRAFT|PENDING → CONFIRMED. RECEIPT: DRAFT|PENDING → APPROVED
     * ("Chờ kiểm hàng"): stock is unchanged until labels are scanned and the goods check is closed
     * ({@link #receive}). SUPPLIER_RETURN: this is
     * "Xác nhận xuất trả" (the only place a return reduces stock); from DRAFT|PENDING it first runs the
     * same approval as {@link #approve} ("Xác nhận và xuất trả").
     */
    public Map<String, Object> confirm(Account a, int id, Map<Integer, Integer> expectedRemaining) {
        policy.owner(a);
        s.lock();
        var doc = header(id);
        if (is(doc, "status", "CONFIRMED")) return doc;
        if (is(doc, "receipt_type", "SUPPLIER_RETURN")) return dispatch(a, doc);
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
            s.jpa().receiptItems().resetScans(id);
            s.jpa().receipts().confirm(id, "APPROVED", a.id());
            // Phiếu nhập theo đơn đặt: thanh toán được ngay từ Chờ kiểm hàng, bắt đầu với "chưa trả gì"
            if (!exchange)
                s.jpa().receipts().startPaymentTracking(id);
            s.audit(a.id(), "DOCUMENT_CONFIRM", id, "RECEIPT");
            return header(id);
        }
        s.jpa().receipts().confirm(id, "CONFIRMED", a.id());
        s.audit(a.id(), "DOCUMENT_CONFIRM", id, (String) doc.get("receipt_type"));
        return header(id);
    }

    /** Tên hiển thị một dòng hàng: "Tên sản phẩm · Màu · Size". */
    private static String label(Map<String, Object> v) {
        return v.get("product_name") + " · " + v.get("color") + " · " + v.get("size");
    }

    /** action_type trong audit_log của yêu cầu nhập kho người nhà gửi (xem {@link WarehouseReceiving}). */
    static final String RECEIVE_REQUEST = "RECEIVE_REQUEST";

    private static final com.fasterxml.jackson.databind.ObjectMapper REQUEST_JSON =
            new com.fasterxml.jackson.databind.ObjectMapper();

    /**
     * Người nhà gửi nhập kho: kiểm như lúc chốt nhập kho (phiếu đang chờ kiểm hàng, đã quét đủ số trên phiếu) nhưng
     * không ghi gì. Lỗi thì báo ngay, để chủ cửa hàng không nhận một yêu cầu không xác nhận được.
     */
    public void checkReceivable(Account a, int id, boolean lost) {
        policy.create(a, "RECEIPT");
        waitingCheck(id);
        var diffs = new ArrayList<String>();
        long total = 0;
        for (var l : lines(id)) {
            int qty = num(l, "quantity"), scanned = num(l, "scanned_quantity");
            total += scanned;
            if (scanned != qty) diffs.add(label(l) + ": phiếu " + qty + ", quét " + scanned);
        }
        if (total == 0) throw invalid("Chưa quét sản phẩm nào. Nếu hàng chưa về, hãy hủy phiếu nhập.");
        if (!diffs.isEmpty()) {
            if (lost) policy.owner(a); // nhập kho khi mất hàng: chỉ chủ cửa hàng
            throw invalid("Chưa quét đủ tem (" + String.join("; ", diffs) + "). Quét đủ số trên phiếu rồi mới nhập kho.");
        }
    }

    /**
     * Yêu cầu nhập kho mới nhất người nhà đã gửi cho từng phiếu (mã phiếu → places, reason, surplus,
     * requester_name, requested_at theo giờ cửa hàng). Phiếu không có yêu cầu thì không có trong kết quả.
     */
    public Map<Integer, Map<String, Object>> receiveRequests(Collection<Integer> receipts) {
        var result = new HashMap<Integer, Map<String, Object>>();
        if (receipts.isEmpty()) return result;
        var offset = s.clockOffset();
        var args = new ArrayList<Object>();
        args.add(RECEIVE_REQUEST);
        args.addAll(receipts);
        for (var row : s.jdbc().queryForList(
                "SELECT entity_id,new_value,performed_at FROM audit_log WHERE entity_affected='warehouse'"
                        + " AND action_type=? AND entity_id IN (" + String.join(",", Collections.nCopies(receipts.size(), "?"))
                        + ") ORDER BY log_id",
                args.toArray())) {
            Map<String, Object> request;
            try {
                request = new LinkedHashMap<>(REQUEST_JSON.readValue(
                        (String) row.get("new_value"),
                        new com.fasterxml.jackson.core.type.TypeReference<Map<String, Object>>() {}));
            } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
                throw new IllegalStateException("Yêu cầu nhập kho trong audit_log không phải JSON hợp lệ.", e);
            }
            request.put("requester_name", request.remove("by_name"));
            request.put("requested_at", time(row.get("performed_at")).minus(offset));
            result.put(((Number) row.get("entity_id")).intValue(), request); // dòng sau (mới hơn) thay dòng trước
        }
        return result;
    }

    /**
     * Bắt buộc phiếu là phiếu nhập đang "Chờ kiểm hàng" (APPROVED).
     *
     * @param id id phiếu
     * @return phần đầu phiếu
     */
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

    /**
     * Ghi một lần kiểm hàng: quét mã → cộng 1 vào dòng có màu/size đó; nhập số (itemId + quantity) → đặt số đã đếm.
     * Không được đếm quá số trên phiếu.
     *
     * @param a  người đang đăng nhập
     * @param id id phiếu nhập
     * @param r  mã quét được, hoặc dòng + số lượng
     * @return dòng sau khi cập nhật
     * @throws ApiException 404 BARCODE_NOT_FOUND; 409 SCAN_NOT_IN_RECEIPT / SCAN_OVER / SCAN_OVER_EXCHANGE
     */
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
        s.jpa().receiptItems().setScanned(num(line, "receipt_item_id"), target);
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

    /**
     * CHỐT KIỂM HÀNG của phiếu nhập — nơi duy nhất phiếu nhập CỘNG tồn kho (theo số đã quét).
     *   - Phải quét đủ số trên phiếu; riêng chủ cửa hàng được nhập kho số đã đếm khi hàng mất trong cửa hàng
     *     (lost = true, bắt buộc lý do; phần thiếu ghi là hao hụt, phiếu giữ nguyên số và tiền).
     *   - Phần quét thừa: chủ cửa hàng chọn mua thêm (BUY), nhà cung cấp tặng (GIFT, dòng riêng giá 0đ)
     *     hoặc trả lại (RETURN: tự lập phiếu trả "Chờ xuất trả").
     *   - Ghi thẻ kho, cảnh báo tồn, ghi audit DOCUMENT_RECEIVE.
     *   - Phiếu theo đơn đặt: bắt đầu theo dõi thanh toán; nhận thiếu mà không còn phiếu nhập nào khác đang xử lý
     *     thì đơn đặt TỰ ĐÓNG và báo chủ cửa hàng.
     *
     * @param a       người đang đăng nhập
     * @param doc     phần đầu phiếu nhập
     * @param reason  lý do (khi có chênh lệch)
     * @param surplus cách xử lý phần thừa theo dòng: BUY / GIFT / RETURN
     * @param lost    true = nhập kho số đã đếm, phần thiếu là hàng mất
     * @return phiếu sau khi chốt (kèm surplus_return_id nếu có tự lập phiếu trả)
     */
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
                s.jpa().receiptItems().deleteLine(item);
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
            s.jpa().receiptItems().setReceived(item, keep ? qty : scanned, qty);
            if (scanned > 0 && s.jpa().variants().add(detail, scanned) != 1)
                throw invalid("Tổng tồn vượt giới hạn cho phép.");
            if (scanned > 0)
                movement(a, detail, scanned, "RECEIPT", item, null, "receipt:" + id + ":" + item, "Nhập theo phiếu #" + id);
            if (gift > 0) {
                // Số quét được chia sang dòng tặng, để tổng số đã quét vẫn đúng.
                s.jpa().receiptItems().setScanned(item, qty);
                // Dòng NCC tặng: đơn giá 0đ, expected_quantity=0 để giao diện ghi "NCC tặng"; công nợ không tăng.
                var giftLine = new StockReceiptItemEntity();
                giftLine.receiptId = id;
                giftLine.detailId = detail;
                giftLine.sourceReceiptItemId = src;
                giftLine.quantity = gift;
                giftLine.unitPrice = BigDecimal.ZERO;
                giftLine.scannedQuantity = gift;
                giftLine.expectedQuantity = 0;
                int giftItem = s.jpa().receiptItems().save(giftLine).receiptItemId;
                if (s.jpa().variants().add(detail, gift) != 1)
                    throw invalid("Tổng tồn vượt giới hạn cho phép.");
                movement(a, detail, gift, "RECEIPT", giftItem, null, "receipt:" + id + ":" + giftItem,
                        "NCC tặng theo phiếu #" + id);
            }
        }
        s.jpa().receipts().receive(
                id,
                a.id(),
                lossMode
                        ? lossNote(losses, note)
                        : note.isEmpty() ? null : note);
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
            s.jpa().receipts().startPaymentTracking(id);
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
                s.jpa().receipts().closeConfirmed(po, closeReason);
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
        int returnId = newDocument("SUPPLIER_RETURN", receiptId, null, a.id(), r.note(), "APPROVED");
        s.jpa().receipts().confirm(returnId, "APPROVED", a.id()); // người duyệt + giờ duyệt theo đồng hồ DB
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

    /**
     * Duyệt phiếu trả: DRAFT | PENDING_CONFIRMATION → APPROVED ("Chờ xuất trả"). Chưa trừ tồn, chưa giữ hàng.
     *
     * @param a   người đang đăng nhập
     * @param doc phần đầu phiếu trả
     */
    private void approveReturn(Account a, Map<String, Object> doc) {
        if (!is(doc, "status", "DRAFT") && !is(doc, "status", "PENDING_CONFIRMATION"))
            throw invalid("Phiếu trả không ở trạng thái có thể duyệt.");
        requireReturnReason(doc);
        // Checked against already dispatched returns; approval reserves nothing (checked again at dispatch).
        validateExisting(doc);
        int id = num(doc, "receipt_id");
        s.jpa().receipts().confirm(id, "APPROVED", a.id());
        s.audit(a.id(), "DOCUMENT_APPROVE", id, "SUPPLIER_RETURN");
    }

    /**
     * The single stock path of a supplier return. Runs under the warehouse lock and in the caller's
     * transaction: any failure rolls back approval, location and stock changes together.
     */
    private Map<String, Object> dispatch(Account a, Map<String, Object> doc) {
        int id = num(doc, "receipt_id");
        if (is(doc, "status", "DRAFT") || is(doc, "status", "PENDING_CONFIRMATION")) approveReturn(a, doc);
        else if (!is(doc, "status", "APPROVED"))
            throw invalid("Chỉ xuất trả phiếu đã duyệt (chờ xuất trả).");
        doc = header(id);
        requireReturnReason(doc);
        // Recheck inside the lock against returns already dispatched: the first return dispatched wins,
        // a later one exceeding what is left fails here with "Trả vượt".
        validateExisting(doc);
        var lines = lines(id);
        String reason = "Trả NCC phiếu #" + id + ": " + doc.get("note");
        if (reason.length() > 255) reason = reason.substring(0, 255);
        for (var line : lines)
            takeStock(a, line, reason);
        s.jpa().receipts().moveStatus(id, "APPROVED", "CONFIRMED");
        s.audit(a.id(), "DOCUMENT_DISPATCH", id, "SUPPLIER_RETURN");
        return header(id);
    }

    /**
     * TRỪ TỒN cho một dòng phiếu trả: kiểm tra đủ tồn và không đụng vào hàng đang giữ cho đơn bán,
     * ghi thẻ kho, cảnh báo tồn, bỏ khỏi kệ nếu hết hàng, đóng các lỗi hàng đang mở của màu/size này.
     *
     * @param a      người đang đăng nhập
     * @param line   dòng phiếu trả
     * @param reason lý do ghi lên thẻ kho
     * @throws ApiException 400 nếu tồn không đủ
     */
    private void takeStock(Account a, Map<String, Object> line, String reason) {
        // Kho không đếm số lượng theo kệ: chỉ trừ tổng tồn, một dòng thẻ kho cho mỗi dòng phiếu.
        int detail = num(line, "detail_id"),
                qty = num(line, "quantity"),
                item = num(line, "receipt_item_id");
        String label = line.get("product_name") + " · " + line.get("color") + " · " + line.get("size");
        long stock = s.lockedStock(detail);
        if (stock < qty)
            throw invalid(String.format("%s: tồn hiện tại %d, không đủ trả %d.", label, stock, qty));
        int held = s.held(detail);
        if (stock - qty < held)
            throw invalid(String.format(
                    "%s: tồn %d, đang giữ cho đơn bán %d — chỉ xuất trả được tối đa %d.",
                    label, stock, held, Math.max(0, stock - held)));
        movement(a, detail, -qty, "SUPPLIER_RETURN", item, null, "return:" + item + ":unassigned", reason);
        int before = (int) stock;
        int changed = s.jpa().variants().take(detail, qty);
        if (changed != 1) throw invalid(label + ": tồn không đủ để xuất trả.");
        s.stockAlert(detail, before);
        s.clearShelvesIfEmpty(detail);
        // Hàng lỗi được trả trước: đóng các lỗi đang mở của biến thể (báo sớm nhất trước), tối đa số chiếc trả.
        s.units().closeDefects(detail, qty, "RETURNED", reason);
    }

    /** Status/audit trail and stock movements of one document, from the existing audit/movement logs. */
    // Chỉ đọc: gom mọi câu SQL vào MỘT transaction. Nếu không, mỗi lần gọi repository JPA tự mở transaction riêng (~5 lượt gửi lệnh tới DB cloud mỗi câu).
    @Transactional(isolation = Isolation.READ_COMMITTED)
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

    /**
     * Ghi một dòng thẻ kho (stock_adjustment) cho phiếu.
     *
     * @param a      người làm
     * @param detail id màu/size
     * @param change số thay đổi (+ nhập, - xuất)
     * @param type   loại thay đổi, vd SUPPLIER_RETURN
     * @param item   id dòng phiếu
     * @param source vị trí lấy hàng (null nếu không có)
     * @param key    khóa chống ghi trùng
     * @param reason lý do
     */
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

    /**
     * KẾT THÚC PHIẾU (chỉ chủ cửa hàng):
     *   - reject → REJECTED: từ chối phiếu đang chờ xác nhận.
     *   - cancel → CANCELLED: hủy phiếu (phiếu trả không cần lý do).
     *   - close  → CLOSED: đóng đơn đặt đã xác nhận, không chờ nhận phần còn thiếu nữa.
     * Các thao tác khác bắt buộc lý do. Không đóng / hủy được khi còn phiếu con đang xử lý.
     *
     * @param a      người đang đăng nhập
     * @param id     id phiếu
     * @param action reject, cancel hoặc close
     * @param reason lý do
     * @return phiếu sau khi kết thúc
     */
    public Map<String, Object> end(Account a, int id, String action, String reason) {
        policy.owner(a);
        s.lock();
        var doc = header(id);
        // Hủy phiếu trả NCC không cần lý do; các thao tác khác vẫn bắt buộc
        boolean returnCancel = "cancel".equals(action) && is(doc, "receipt_type", "SUPPLIER_RETURN");
        if (!returnCancel && (reason == null || reason.isBlank())) throw invalid("Cần nhập lý do.");
        if (reason != null && reason.isBlank()) reason = null;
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
            s.jpa().receipts().close(id, reason);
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
            s.jpa().receipts().cancelConfirmed(id, reason);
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
            s.jpa().receipts().end(id, target, reason);
        }
        s.audit(a.id(), "DOCUMENT_" + action.toUpperCase(Locale.ROOT), id, reason);
        return header(id);
    }

    /** Copies supplier, lines, quantities and prices of an order into a new draft; no history. */
    public Map<String, Object> copy(Account a, int id) {
        // Chủ cửa hàng và người nhà đều sao chép được; phiếu mới là nháp của người bấm
        policy.create(a, "PURCHASE_ORDER");
        s.lock();
        var doc = header(id);
        if (!is(doc, "receipt_type", "PURCHASE_ORDER")) throw invalid("Chỉ sao chép phiếu đặt hàng.");
        // Không sao chép được nháp riêng của bên kia (bên đó không thấy phiếu này)
        var creator = s.one("SELECT role AS creator_role FROM `user` WHERE user_id=?", num(doc, "created_by"));
        var check = new HashMap<String, Object>(doc);
        check.put("creator_role", creator.get("creator_role"));
        if (WarehouseOrders.hiddenDraft(a, check))
            throw new ApiException(404, "NOT_FOUND", "Không tìm thấy phiếu đặt.");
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
        int newId = newDocument("PURCHASE_ORDER", null, copy.manufacturer().trim(), a.id(), null, "DRAFT");
        writeLines(newId, copy);
        s.audit(a.id(), "DOCUMENT_COPY", newId, "PURCHASE_ORDER from " + id);
        return header(newId);
    }

    /**
     * Chặn xác nhận phiếu nhập khi số còn thiếu của đơn đặt đã đổi so với lúc người dùng xem
     * (có đợt nhập khác vừa được xác nhận).
     *
     * @param id       id phiếu nhập
     * @param expected id dòng đơn đặt → số còn thiếu màn hình đang thấy
     * @throws ApiException 409 WAREHOUSE_STALE kèm danh sách dòng đã đổi
     */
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

    /**
     * Tổng số còn thiếu của đơn đặt: mỗi dòng = số đặt - số đã nhận (không âm).
     *
     * @param po id đơn đặt
     * @return tổng số sản phẩm còn thiếu
     */
    private long remaining(int po) {
        return lines(po).stream()
                .mapToLong(l -> Math.max(0, num(l, "quantity") - handled(num(l, "receipt_item_id"), "RECEIPT")))
                .sum();
    }

    /**
     * Gửi thông báo về phiếu kho cho chủ cửa hàng.
     *
     * @param entity  id phiếu
     * @param title   tiêu đề
     * @param message nội dung
     * @param type    loại thông báo
     */
    private void notifyOwners(int entity, String title, String message, String type) {
        s.notifyOwners("stock_receipt", entity, title, message, type);
    }
}
