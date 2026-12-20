package com.thors.module.warehouse.service;

import com.thors.module.warehouse.repository.WarehouseStore;
import static com.thors.module.warehouse.repository.WarehouseStore.*;

import com.thors.module.account.entity.Account;
import com.thors.module.warehouse.entity.*;
import com.thors.module.warehouse.dto.WarehouseRequests.Settlement;
import java.math.BigDecimal;
import java.text.NumberFormat;
import java.time.LocalDate;
import java.util.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Money between the shop and a supplier, and replacement goods agreed for supplier returns.
 *
 * <p>Purchase debt of a confirmed receipt from a purchase order:
 * {@code value − paid_before_tracking − Σ PAYMENT − Σ DEBT_OFFSET − Σ CREDIT_USE}. Each amount is
 * counted once and the debt never goes below zero. {@code paid_before_tracking} is NULL for receipts
 * confirmed before payment tracking (e.g. imported from Excel): they are treated as fully paid (debt 0)
 * unless the Owner declares otherwise; receipts confirmed later start at 0 paid.
 *
 * <p>A dispatched return's value (Σ quantity × unit price) is settled by REFUND (several times
 * allowed), DEBT_OFFSET (on one receipt of the same supplier), CREDIT_HOLD (supplier keeps it; later
 * CREDIT_USE on a receipt) or EXCHANGE (supplier will deliver the same variant again). Exchange goods
 * enter stock only through a normal RECEIPT whose source is the return, confirmed by the Owner; that
 * receipt creates no new debt because the returned goods paid for it.
 *
 * <p>Entries are corrected by voiding with a reason, never deleted.
 */
@Service
@Transactional(isolation = Isolation.READ_COMMITTED)
public class WarehouseSettlements {
    private static final Set<String> FOR_RETURN = Set.of("REFUND", "DEBT_OFFSET", "CREDIT_HOLD", "EXCHANGE");
    private static final java.time.format.DateTimeFormatter VN_DATE = java.time.format.DateTimeFormatter.ofPattern("dd/MM/yyyy");
    private final WarehouseStore s;
    private final WarehousePolicy policy;

    /**
     * @param s      truy cập dữ liệu kho dùng chung
     * @param policy kiểm tra quyền
     */
    public WarehouseSettlements(WarehouseStore s, WarehousePolicy policy) {
        this.s = s;
        this.policy = policy;
    }

    /** Debt of a purchase receipt; an old receipt with nothing declared counts as fully paid. */
    static BigDecimal debt(BigDecimal value, Object paidBefore, BigDecimal reductions) {
        if (paidBefore == null) return BigDecimal.ZERO;
        return value.subtract((BigDecimal) paidBefore).subtract(reductions).max(BigDecimal.ZERO);
    }

    /** Định dạng số tiền kiểu Việt Nam, vd "1.200.000 ₫". */
    private static String vnd(BigDecimal v) {
        return NumberFormat.getIntegerInstance(Locale.forLanguageTag("vi")).format(v) + " ₫";
    }

    /** Mã hiển thị của phiếu: tiền tố + 5 chữ số, vd PN00012. */
    private static String code(String prefix, int id) {
        return prefix + String.format("%05d", id);
    }

    /** Tên nhà cung cấp của một phiếu (lấy từ phiếu hoặc phiếu nguồn); không có thì chuỗi rỗng. */
    private String supplierOf(int doc) {
        var name = s.supplierName(doc);
        return name == null ? "" : name;
    }

    /** Giá trị phiếu: tổng số lượng × đơn giá các dòng. */
    private BigDecimal value(int doc) {
        return s.jpa().receiptItems().value(doc);
    }

    /**
     * SQL_v4.1 bỏ cột supplier_settlement.supplier_name: tên nhà cung cấp của một khoản = nhà cung cấp của phiếu
     * nó gắn vào (phiếu trả, không có thì phiếu nhập), lấy như {@link WarehouseStore#supplierName}: tên của phiếu,
     * không có thì của phiếu nguồn, rồi phiếu nguồn của phiếu nguồn. {@code x} = bí danh bảng supplier_settlement.
     */
    private static final String SUPPLIER_NAME =
            "COALESCE(TRIM(COALESCE(sr.manufacturer_name,sp.manufacturer_name,sg.manufacturer_name)),'')";

    private static final String SUPPLIER_JOIN =
            " LEFT JOIN stock_receipt sr ON sr.receipt_id=COALESCE(x.return_id,x.target_receipt_id)"
                    + " LEFT JOIN stock_receipt sp ON sp.receipt_id=sr.source_receipt_id"
                    + " LEFT JOIN stock_receipt sg ON sg.receipt_id=sp.source_receipt_id";

    /** Part of a dispatched return not yet refunded, offset, held as credit or exchanged. */
    private BigDecimal unsettled(int returnId) {
        return value(returnId)
                .subtract(s.jpa().settlements().sumForReturn(returnId, List.of("REFUND", "DEBT_OFFSET", "CREDIT_HOLD", "EXCHANGE")));
    }

    /** Credit held by a supplier (all its returns) minus what was already used. */
    private BigDecimal credit(String supplier) {
        String key = WarehouseOrders.supplierKey(supplier);
        var balance = BigDecimal.ZERO;
        for (var row :
                s.jdbc()
                        .queryForList(
                                """
                SELECT SUPPLIER_NAME AS supplier_name,x.settlement_type,SUM(x.amount) AS amount FROM supplier_settlement x
                SUPPLIER_JOIN
                WHERE x.voided_at IS NULL AND x.settlement_type IN ('CREDIT_HOLD','CREDIT_USE')
                GROUP BY SUPPLIER_NAME,x.settlement_type
                """.replace("SUPPLIER_NAME", SUPPLIER_NAME).replace("SUPPLIER_JOIN", SUPPLIER_JOIN)))
            if (WarehouseOrders.supplierKey(row.get("supplier_name")).equals(key))
                balance =
                        "CREDIT_HOLD".equals(row.get("settlement_type"))
                                ? balance.add((BigDecimal) row.get("amount"))
                                : balance.subtract((BigDecimal) row.get("amount"));
        return balance;
    }

    /** Purchase receipt (CONFIRMED, from a purchase order) with its debt numbers. */
    private Map<String, Object> purchase(int receipt) {
        var doc =
                s.one(
                        """
                SELECT r.*,p.receipt_type AS source_type FROM stock_receipt r
                LEFT JOIN stock_receipt p ON p.receipt_id=r.source_receipt_id WHERE r.receipt_id=?
                """,
                        receipt);
        // Thanh toán được từ lúc phiếu nhập Chờ kiểm hàng: số lượng và tiền đã chốt ở bước nhận hàng.
        if (!is(doc, "receipt_type", "RECEIPT") || !(is(doc, "status", "CONFIRMED") || is(doc, "status", "APPROVED")))
            throw invalid("Chỉ ghi thanh toán/đối trừ cho phiếu nhập đã xác nhận.");
        if (!is(doc, "source_type", "PURCHASE_ORDER"))
            throw invalid("Phiếu nhập hàng đổi không phát sinh công nợ.");
        var value = value(receipt);
        var paid = s.jpa().settlements().sumForReceipt(receipt, List.of("PAYMENT"));
        var offset = s.jpa().settlements().sumForReceipt(receipt, List.of("DEBT_OFFSET", "CREDIT_USE"));
        // Phiếu mới đang Chờ kiểm hàng: chưa trả gì trước khi theo dõi (giống lúc nhập kho xong)
        Object paidBefore = doc.get("paid_before_tracking");
        if (paidBefore == null && is(doc, "status", "APPROVED")) paidBefore = BigDecimal.ZERO;
        var result = new LinkedHashMap<String, Object>();
        result.put("value", value);
        result.put("paid_before_tracking", paidBefore);
        result.put("paid_amount", paid);
        result.put("offset_amount", offset);
        result.put("debt_amount", debt(value, paidBefore, paid.add(offset)));
        return result;
    }

    /**
     * Kiểm tra khoản trừ nợ trên một phiếu nhập: phải chọn phiếu, cùng nhà cung cấp, phiếu đã khai báo
     * số trả trước, và không vượt số còn nợ.
     *
     * @param target   id phiếu nhập
     * @param supplier nhà cung cấp của khoản tiền
     * @param amount   số tiền
     * @throws ApiException 400 kèm câu báo
     */
    private void checkDebt(Integer target, String supplier, BigDecimal amount) {
        if (target == null) throw invalid("Chọn phiếu nhập.");
        var p = purchase(target);
        if (!WarehouseOrders.supplierKey(supplierOf(target)).equals(WarehouseOrders.supplierKey(supplier)))
            throw invalid("Phiếu nhập phải cùng nhà cung cấp.");
        var debt = (BigDecimal) p.get("debt_amount");
        if (p.get("paid_before_tracking") == null)
            throw invalid(
                    code("PN", target)
                            + " là phiếu nhập cũ chưa khai báo số đã thanh toán trước đó nên được coi là đã trả đủ"
                            + " (còn nợ 0 ₫). Khai báo số đã trả trước nếu phiếu này vẫn còn nợ.");
        if (amount.compareTo(debt) > 0)
            throw invalid(
                    "Vượt số còn nợ của phiếu nhập " + code("PN", target) + ": còn nợ " + vnd(debt) + ", lần này "
                            + vnd(amount) + ".");
    }

    /**
     * GHI MỘT KHOẢN THANH TOÁN / ĐỐI TRỪ với nhà cung cấp (chỉ chủ cửa hàng):
     *   - Cho phiếu trả đã xuất: REFUND (hoàn tiền), DEBT_OFFSET (trừ nợ một phiếu nhập), CREDIT_HOLD (để NCC giữ),
     *     EXCHANGE (NCC giao lại hàng cùng màu/size).
     *   - Cho phiếu nhập: PAYMENT (trả tiền), DEBT_OFFSET, CREDIT_USE (dùng tiền NCC đang giữ).
     * Gửi lại cùng requestKey thì trả khoản đã ghi (không ghi trùng).
     *
     * @param a người đang đăng nhập
     * @param r loại, phiếu, số tiền / số lượng, cách trả, ngày, requestKey
     * @return khoản vừa ghi
     */
    public Map<String, Object> record(Account a, Settlement r) {
        policy.owner(a);
        s.lock();
        var existing = s.jpa().settlements().findByRequestKey(r.requestKey());
        if (existing.isPresent()) return entry(existing.get().settlementId); // retried request
        String type = r.type(), supplier;
        Integer returnId = null, itemId = null, target = null, quantity = null;
        BigDecimal amount = r.amount();
        if (FOR_RETURN.contains(type)) {
            if (r.returnId() == null) throw invalid("Chọn phiếu trả hàng.");
            var ret = s.one("SELECT * FROM stock_receipt WHERE receipt_id=?", r.returnId());
            if (!is(ret, "receipt_type", "SUPPLIER_RETURN") || !is(ret, "status", "CONFIRMED"))
                throw invalid("Chỉ xử lý tiền/đổi hàng cho phiếu trả đã xuất trả.");
            returnId = r.returnId();
            supplier = supplierOf(returnId);
            if ("EXCHANGE".equals(type)) {
                if (r.itemId() == null || r.quantity() == null)
                    throw invalid("Chọn dòng hàng và số lượng nhà cung cấp sẽ đổi.");
                var line = s.one("SELECT * FROM stock_receipt_item WHERE receipt_item_id=?", r.itemId());
                if (num(line, "receipt_id") != returnId) throw invalid("Dòng hàng không thuộc phiếu trả này.");
                long done = s.jpa().settlements().exchanged(r.itemId());
                long left = num(line, "quantity") - done;
                if (r.quantity() > left)
                    throw invalid(
                            String.format(
                                    "Đổi hàng vượt: đã trả %d, đã ghi đổi %d, còn đổi được %d, lần này %d.",
                                    num(line, "quantity"), done, left, r.quantity()));
                itemId = r.itemId();
                quantity = r.quantity();
                amount = ((BigDecimal) line.get("unit_price")).multiply(BigDecimal.valueOf(quantity));
            } else if (amount == null) throw invalid("Nhập số tiền.");
            var open = unsettled(returnId);
            if (amount.compareTo(open) > 0)
                throw invalid(
                        "Vượt phần chưa xử lý của phiếu trả " + code("PT", returnId) + ": còn " + vnd(open)
                                + ", lần này " + vnd(amount) + ".");
            if ("DEBT_OFFSET".equals(type)) {
                checkDebt(r.targetReceiptId(), supplier, amount);
                target = r.targetReceiptId();
            }
        } else { // PAYMENT, CREDIT_USE: reduce the debt of one purchase receipt
            if (amount == null) throw invalid("Nhập số tiền.");
            if (r.targetReceiptId() == null) throw invalid("Chọn phiếu nhập.");
            supplier = supplierOf(r.targetReceiptId());
            if ("CREDIT_USE".equals(type)) {
                var balance = credit(supplier);
                if (amount.compareTo(balance) > 0)
                    throw invalid("Tiền đối trừ đang giữ của nhà cung cấp chỉ còn " + vnd(balance) + ".");
            }
            checkDebt(r.targetReceiptId(), supplier, amount);
            target = r.targetReceiptId();
        }
        boolean money = "REFUND".equals(type) || "PAYMENT".equals(type);
        if (money && r.method() == null) throw invalid("Chọn hình thức thanh toán.");
        var entry = new SupplierSettlementEntity();
        entry.settlementType = type;
        entry.returnId = returnId;
        entry.returnItemId = itemId;
        entry.targetReceiptId = target;
        entry.quantity = quantity;
        entry.amount = amount;
        entry.paymentMethod = money ? r.method() : null;
        entry.transactionDate = r.date() == null ? LocalDate.now() : r.date();
        var earliest = earliestDate(returnId, target);
        if (earliest != null && entry.transactionDate.isBefore(earliest))
            throw invalid("Ngày giao dịch không được trước " + (returnId != null ? "ngày lập phiếu trả" : "ngày đặt hàng")
                    + " (" + earliest.format(VN_DATE) + ").");
        entry.note = r.note() == null || r.note().isBlank() ? null : r.note().trim();
        entry.createdBy = a.id();
        entry.requestKey = r.requestKey();
        int id = s.jpa().settlements().save(entry).settlementId;
        for (var doc : new LinkedHashSet<>(Arrays.asList(returnId, target)))
            if (doc != null) s.audit(a.id(), "DOCUMENT_" + type, doc, amount.toPlainString());
        return entry(id);
    }

    /**
     * Ngày sớm nhất được ghi giao dịch: khoản của phiếu trả thì từ ngày lập phiếu trả, khoản của phiếu nhập thì
     * từ ngày lập đơn đặt hàng của phiếu nhập đó.
     *
     * @param returnId id phiếu trả (null nếu khoản thuộc phiếu nhập)
     * @param target   id phiếu nhập
     * @return ngày sớm nhất, null nếu không xác định được
     */
    private LocalDate earliestDate(Integer returnId, Integer target) {
        Integer doc = returnId != null ? returnId : target;
        if (doc == null) return null;
        String sql = returnId != null
                ? "SELECT receipt_date FROM stock_receipt WHERE receipt_id=?"
                : "SELECT p.receipt_date FROM stock_receipt r JOIN stock_receipt p ON p.receipt_id=r.source_receipt_id WHERE r.receipt_id=?";
        var dates = s.jdbc().queryForList(sql, java.sql.Timestamp.class, doc);
        return dates.isEmpty() || dates.get(0) == null ? null : dates.get(0).toLocalDateTime().toLocalDate();
    }

    /** Đọc một khoản thanh toán kèm tên nhà cung cấp. */
    private Map<String, Object> entry(int id) {
        return s.one("SELECT x.*," + SUPPLIER_NAME + " AS supplier_name FROM supplier_settlement x" + SUPPLIER_JOIN
                + " WHERE x.settlement_id=?", id);
    }

    /**
     * HỦY MỘT KHOẢN THANH TOÁN (chỉ chủ cửa hàng, bắt buộc lý do). Khoản chỉ bị đánh dấu hủy, không xóa.
     * Không hủy được phần hàng đổi đã nhận qua phiếu nhập, hoặc tiền NCC giữ đã được dùng.
     *
     * @param a      người đang đăng nhập
     * @param id     id khoản
     * @param reason lý do hủy
     * @return khoản sau khi hủy
     */
    public Map<String, Object> voidEntry(Account a, int id, String reason) {
        policy.owner(a);
        s.lock();
        var row = entry(id);
        if (row.get("voided_at") != null) return row;
        if (reason == null || reason.isBlank()) throw invalid("Cần nhập lý do hủy.");
        String type = (String) row.get("settlement_type");
        if ("EXCHANGE".equals(type)) {
            // Replacement goods already received through confirmed receipts must stay covered.
            int item = num(row, "return_item_id");
            long agreed = s.jpa().settlements().exchanged(item);
            long received =
                    s.count(
                            """
                    SELECT COALESCE(SUM(i.quantity),0) FROM stock_receipt_item i
                    JOIN stock_receipt r ON r.receipt_id=i.receipt_id
                    WHERE i.source_receipt_item_id=? AND r.receipt_type='RECEIPT' AND r.status='CONFIRMED'
                    """,
                            item);
            if (agreed - num(row, "quantity") < received)
                throw invalid(
                        String.format(
                                "Đã nhận %d sản phẩm hàng đổi qua phiếu nhập nên không hủy được phần đổi này.",
                                received));
        }
        if ("CREDIT_HOLD".equals(type)) {
            var balance = credit((String) row.get("supplier_name"));
            if (balance.compareTo((BigDecimal) row.get("amount")) < 0)
                throw invalid(
                        "Tiền đối trừ này đã được dùng (số dư còn " + vnd(balance)
                                + "). Hủy các lần dùng tiền đối trừ trước.");
        }
        s.jpa().settlements().voidEntry(id, a.id(), reason.trim());
        for (var doc : new LinkedHashSet<>(Arrays.asList(row.get("return_id"), row.get("target_receipt_id"))))
            if (doc != null) s.audit(a.id(), "DOCUMENT_SETTLEMENT_VOID", ((Number) doc).intValue(), type + ": " + reason.trim());
        return entry(id);
    }

    /**
     * Owner declares what had been paid on a receipt confirmed before payment tracking. May be
     * corrected later, but never below zero debt given the payments/offsets recorded since.
     */
    public Map<String, Object> declareBasis(Account a, int receipt, BigDecimal paidBefore) {
        policy.owner(a);
        s.lock();
        var p = purchase(receipt);
        var reductions = ((BigDecimal) p.get("paid_amount")).add((BigDecimal) p.get("offset_amount"));
        var max = ((BigDecimal) p.get("value")).subtract(reductions);
        if (paidBefore.compareTo(max) > 0)
            throw invalid(
                    "Số đã thanh toán trước vượt giá trị còn lại của phiếu nhập (tối đa " + vnd(max)
                            + " sau các khoản đã ghi).");
        s.jpa().receipts().setPaidBefore(receipt, paidBefore);
        Object old = p.get("paid_before_tracking");
        s.audit(
                a.id(),
                "DOCUMENT_PAYMENT_BASIS",
                receipt,
                (old == null ? "chưa khai báo" : ((BigDecimal) old).toPlainString()) + " → " + paidBefore.toPlainString());
        return purchase(receipt);
    }

    /** Entries of a return (source) or a receipt (target / exchange source), debt and supplier credit. */
    // Chỉ đọc: chạy chung transaction nếu đã có, không tự mở transaction mới (mỗi transaction tốn thêm ~7 lượt gửi lệnh tới DB cloud)
    @Transactional(propagation = Propagation.SUPPORTS)
    public Map<String, Object> forDocument(Account a, int id) {
        policy.view(a);
        var doc =
                s.one(
                        """
                SELECT r.*,p.receipt_type AS source_type FROM stock_receipt r
                LEFT JOIN stock_receipt p ON p.receipt_id=r.source_receipt_id WHERE r.receipt_id=?
                """,
                        id);
        var entries =
                s.jdbc()
                        .queryForList(
                                """
                SELECT x.*,SUPPLIER_NAME AS supplier_name,u.full_name AS creator_name,v.full_name AS voider_name,
                  p.product_name,d.color,d.size
                FROM supplier_settlement x JOIN `user` u ON u.user_id=x.created_by
                LEFT JOIN `user` v ON v.user_id=x.voided_by SUPPLIER_JOIN
                LEFT JOIN stock_receipt_item i ON i.receipt_item_id=x.return_item_id
                LEFT JOIN product_detail d ON d.detail_id=i.detail_id LEFT JOIN product p ON p.product_id=d.product_id
                WHERE x.return_id=? OR x.target_receipt_id=? ORDER BY x.transaction_date,x.settlement_id
                """.replace("SUPPLIER_NAME", SUPPLIER_NAME).replace("SUPPLIER_JOIN", SUPPLIER_JOIN),
                                id,
                                id);
        var result = new LinkedHashMap<String, Object>();
        result.put("entries", entries);
        result.put("supplier_credit", credit(supplierOf(id)));
        if (is(doc, "receipt_type", "RECEIPT")
                && (is(doc, "status", "CONFIRMED") || is(doc, "status", "APPROVED"))
                && is(doc, "source_type", "PURCHASE_ORDER"))
            result.put("debt", purchase(id));
        return result;
    }

    /**
     * Per supplier: payments, refunds, offsets, held credit balance and purchase debt. Debt only sums
     * receipts whose pre-tracking payment is declared; the others are counted separately.
     */
    // Chỉ đọc: chạy chung transaction nếu đã có, không tự mở transaction mới (mỗi transaction tốn thêm ~7 lượt gửi lệnh tới DB cloud)
    @Transactional(propagation = Propagation.SUPPORTS)
    public List<Map<String, Object>> credits(Account a) {
        policy.view(a);
        var bySupplier = new LinkedHashMap<String, Map<String, Object>>();
        java.util.function.Function<Object, Map<String, Object>> of =
                name ->
                        bySupplier.computeIfAbsent(
                                WarehouseOrders.supplierKey(name),
                                k -> {
                                    var x = new LinkedHashMap<String, Object>();
                                    x.put("supplier_name", name);
                                    for (var t : List.of("payment", "refund", "debt_offset", "credit_hold", "credit_use", "exchange"))
                                        x.put(t + "_amount", BigDecimal.ZERO);
                                    x.put("debt_amount", BigDecimal.ZERO);
                                    x.put("undeclared_receipts", 0);
                                    return x;
                                });
        for (var row :
                s.jdbc()
                        .queryForList(
                                """
                SELECT SUPPLIER_NAME AS supplier_name,x.settlement_type,SUM(x.amount) AS amount FROM supplier_settlement x
                SUPPLIER_JOIN
                WHERE x.voided_at IS NULL GROUP BY SUPPLIER_NAME,x.settlement_type ORDER BY SUPPLIER_NAME
                """.replace("SUPPLIER_NAME", SUPPLIER_NAME).replace("SUPPLIER_JOIN", SUPPLIER_JOIN))) {
            var m = of.apply(row.get("supplier_name"));
            String field = row.get("settlement_type").toString().toLowerCase(Locale.ROOT) + "_amount";
            m.put(field, ((BigDecimal) m.get(field)).add((BigDecimal) row.get("amount")));
        }
        for (var row :
                s.jdbc()
                        .queryForList(
                                """
                SELECT r.receipt_id,
                  CASE WHEN r.status='APPROVED' THEN COALESCE(r.paid_before_tracking,0) ELSE r.paid_before_tracking END
                    AS paid_before_tracking,TRIM(p.manufacturer_name) AS supplier_name,
                  (SELECT COALESCE(SUM(i.quantity*i.unit_price),0) FROM stock_receipt_item i WHERE i.receipt_id=r.receipt_id) AS receipt_value,
                  (SELECT COALESCE(SUM(x.amount),0) FROM supplier_settlement x
                    WHERE x.target_receipt_id=r.receipt_id AND x.voided_at IS NULL) AS reductions
                FROM stock_receipt r JOIN stock_receipt p ON p.receipt_id=r.source_receipt_id
                WHERE r.receipt_type='RECEIPT' AND r.status IN ('CONFIRMED','APPROVED') AND p.receipt_type='PURCHASE_ORDER'
                """)) {
            var m = of.apply(row.get("supplier_name"));
            var debt = debt((BigDecimal) row.get("receipt_value"), row.get("paid_before_tracking"), (BigDecimal) row.get("reductions"));
            if (row.get("paid_before_tracking") == null) m.put("undeclared_receipts", (int) m.get("undeclared_receipts") + 1);
            m.put("debt_amount", ((BigDecimal) m.get("debt_amount")).add(debt));
        }
        for (var m : bySupplier.values())
            m.put(
                    "credit_balance",
                    ((BigDecimal) m.get("credit_hold_amount")).subtract((BigDecimal) m.get("credit_use_amount")));
        return new ArrayList<>(bySupplier.values());
    }
}
