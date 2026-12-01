package com.thors.module.warehouse.service;

import com.thors.module.warehouse.repository.WarehouseStore;
import static com.thors.module.warehouse.repository.WarehouseStore.*;

import com.thors.common.ApiException;
import com.thors.module.account.entity.Account;
import com.thors.module.warehouse.dto.WarehouseRequests.*;
import java.util.*;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Stock count (kiểm kê). A count records, per variant and location (or the unplaced part), the
 * system quantity at the time it was saved and the counted quantity. Draft / pending counts never
 * touch stock. On confirmation every line is compared with the current quantity: anything that
 * moved since counting blocks the confirmation (the count has to be saved again to take the new
 * system figures), so an old count never silently overwrites newer stock. Differences need a reason;
 * "missing document" differences must be fixed with the original business document (receipt, sale,
 * supplier return) and block confirmation. Confirmed differences are ADJUSTMENT rows in the ledger.
 */
@Service
@Transactional(isolation = Isolation.READ_COMMITTED)
public class WarehouseCounts {
    static final Map<String, String> REASONS =
            Map.of(
                    "COUNT_ERROR", "Sai lệch ghi nhận trước đây",
                    "DAMAGED", "Hàng hư hỏng",
                    "LOST", "Thất lạc / mất",
                    // Mã FOUND giữ nguyên trong DB, nghĩa nay là "tìm lại hàng đã báo mất" (chỉ trong số đã báo mất)
                    "FOUND", "Tìm lại hàng đã báo mất",
                    "MISSING_DOCUMENT", "Thiếu chứng từ (nhập/bán/trả chưa ghi)");

    private final WarehouseStore s;
    private final WarehousePolicy policy;

    public WarehouseCounts(WarehouseStore s, WarehousePolicy policy) {
        this.s = s;
        this.policy = policy;
    }

    static String code(int id) {
        return String.format(Locale.ROOT, "KK%05d", id);
    }

    private Map<String, Object> header(int id) {
        return s.migrated(() -> s.one("SELECT * FROM stock_count WHERE count_id=?", id));
    }

    /** Số trên máy của một màu/size = tổng tồn (kho không đếm số lượng theo vị trí). Khóa dòng. */
    private int current(int detail, Integer location) {
        return num(s.one("SELECT stock_quantity FROM product_detail WHERE detail_id=? FOR UPDATE", detail), "stock_quantity");
    }

    /**
     * Số hàng đã báo "Thất lạc / mất" ở các phiếu kiểm kê đã xác nhận mà chưa được tìm lại, theo màu/size.
     * Tìm lại hàng (lý do FOUND) không được vượt số này. {@code except} = phiếu đang xét (không tính chính nó).
     */
    private Map<Integer, Long> recoverable(Integer detail, Integer except) {
        var result = new HashMap<Integer, Long>();
        for (var row : s.jdbc().queryForList(
                """
                SELECT i.detail_id,
                  SUM(CASE WHEN i.reason_code='LOST' AND i.counted_quantity<i.system_quantity
                           THEN i.system_quantity-i.counted_quantity ELSE 0 END)
                  - SUM(CASE WHEN i.reason_code='FOUND' AND i.counted_quantity>i.system_quantity
                             THEN i.counted_quantity-i.system_quantity ELSE 0 END) AS open_lost
                FROM stock_count_item i JOIN stock_count c ON c.count_id=i.count_id
                WHERE c.status='CONFIRMED' AND (? IS NULL OR i.detail_id=?) AND (? IS NULL OR c.count_id<>?)
                GROUP BY i.detail_id
                """,
                detail, detail, except, except)) {
            long open = ((Number) row.get("open_lost")).longValue();
            if (open > 0) result.put(num(row, "detail_id"), open);
        }
        return result;
    }

    /** Cho form kiểm kê: màu/size nào còn hàng đã báo mất chưa tìm lại, bao nhiêu cái. */
    @Transactional(propagation = Propagation.SUPPORTS)
    public Map<Integer, Long> recoverable(Account a) {
        policy.view(a);
        return s.migrated(() -> recoverable(null, null));
    }

    /** Các phiếu kiểm kê đã báo mất màu/size này (để ghi nguồn gốc khi tìm lại). */
    private List<String> lossCounts(int detail) {
        return s.jdbc().queryForList(
                        "SELECT DISTINCT c.count_id FROM stock_count_item i JOIN stock_count c ON c.count_id=i.count_id"
                                + " WHERE c.status='CONFIRMED' AND i.detail_id=? AND i.reason_code='LOST'"
                                + " AND i.counted_quantity<i.system_quantity ORDER BY c.count_id",
                        Integer.class, detail)
                .stream().map(WarehouseCounts::code).toList();
    }

    private void writeLines(int id, Count r) {
        var seen = new HashSet<String>();
        for (var l : r.lines()) {
            if (!seen.add(String.valueOf(l.detailId())))
                throw invalid("Mỗi màu/size chỉ kiểm một lần trong phiếu.");
            int system = current(l.detailId(), null);
            boolean differs = l.counted() != system;
            if (differs && l.reason() == null)
                throw invalid("Dòng #" + l.detailId() + " lệch " + (l.counted() - system) + ": cần chọn lý do chênh lệch.");
            // Mọi hàng tăng thêm phải có nguồn gốc: đếm dư chỉ được "Quên lập phiếu" (lập phiếu nhập) hoặc
            // "Tìm lại hàng đã báo mất" (không vượt số đã báo mất mà chưa tìm lại).
            if (l.counted() > system && !"MISSING_DOCUMENT".equals(l.reason()) && !"FOUND".equals(l.reason()))
                throw invalid("Dòng #" + l.detailId() + " đếm dư " + (l.counted() - system)
                        + ": chọn \"Quên lập phiếu\" (lập phiếu nhập) hoặc \"Tìm lại hàng đã báo mất\".");
            if (differs && "FOUND".equals(l.reason())) {
                if (l.counted() < system) throw invalid("Dòng #" + l.detailId() + " đếm thiếu: không chọn được \"Tìm lại hàng đã báo mất\".");
                long open = recoverable(l.detailId(), id).getOrDefault(l.detailId(), 0L);
                if (l.counted() - system > open)
                    throw invalid("Dòng #" + l.detailId() + ": chỉ tìm lại được tối đa " + open
                            + " cái (số đã báo mất mà chưa tìm lại), đang ghi dư " + (l.counted() - system) + ".");
            }
            s.insert(
                    "INSERT INTO stock_count_item(count_id,detail_id,product_location_id,system_quantity,counted_quantity,reason_code,note)"
                            + " VALUES(?,?,?,?,?,?,?)",
                    id,
                    l.detailId(),
                    null, // không ghi theo vị trí
                    system,
                    l.counted(),
                    differs ? l.reason() : null,
                    l.note() == null || l.note().isBlank() ? null : l.note().trim());
        }
    }

    public Map<String, Object> create(Account a, Count r) {
        policy.view(a);
        s.lock();
        if (r.requestKey() != null) {
            var old = s.migrated(() -> s.jdbc().queryForList("SELECT count_id FROM stock_count WHERE request_key=?", r.requestKey()));
            if (!old.isEmpty()) return detail(a, num(old.get(0), "count_id"));
        }
        int id;
        try {
            id = s.migrated(() -> s.insert(
                    "INSERT INTO stock_count(status,note,created_by,counted_at,request_key) VALUES('DRAFT',?,?,CURRENT_TIMESTAMP,?)",
                    blank(r.note()),
                    a.id(),
                    r.requestKey()));
        } catch (DuplicateKeyException e) {
            throw invalid("Phiếu kiểm kê này đã được gửi, hãy tải lại.");
        }
        writeLines(id, r);
        s.audit(a.id(), "COUNT_CREATE", id, code(id));
        return detail(a, id);
    }

    private static String blank(String v) {
        return v == null || v.isBlank() ? null : v.trim();
    }

    private void editable(Account a, Map<String, Object> doc) {
        boolean ownerUser = "OWNER".equals(a.role());
        if (!ownerUser && num(doc, "created_by") != a.id())
            throw new ApiException(403, "WAREHOUSE_FORBIDDEN", "Chỉ người lập phiếu hoặc chủ cửa hàng được sửa phiếu kiểm kê.");
        if (!(is(doc, "status", "DRAFT") || ownerUser && is(doc, "status", "PENDING_CONFIRMATION")))
            throw invalid("Chỉ sửa được phiếu kiểm kê nháp (chủ cửa hàng sửa được phiếu chờ xác nhận).");
    }

    /** Saving again re-reads the system quantities (new count time). */
    public Map<String, Object> edit(Account a, int id, Count r) {
        policy.view(a);
        s.lock();
        var doc = header(id);
        editable(a, doc);
        s.jdbc().update("DELETE FROM stock_count_item WHERE count_id=?", id);
        s.jdbc().update("UPDATE stock_count SET note=?,counted_at=CURRENT_TIMESTAMP WHERE count_id=?", blank(r.note()), id);
        writeLines(id, r);
        s.audit(a.id(), "COUNT_EDIT", id, code(id));
        return detail(a, id);
    }

    public Map<String, Object> submit(Account a, int id) {
        policy.view(a);
        s.lock();
        var doc = header(id);
        if ("OWNER".equals(a.role()))
            throw invalid("Chủ cửa hàng xác nhận trực tiếp phiếu kiểm kê, không cần gửi xác nhận.");
        if (num(doc, "created_by") != a.id())
            throw new ApiException(403, "WAREHOUSE_FORBIDDEN", "Chỉ người lập phiếu được gửi xác nhận.");
        if (s.jdbc().update("UPDATE stock_count SET status='PENDING_CONFIRMATION' WHERE count_id=? AND status='DRAFT'", id) != 1)
            throw invalid("Chỉ gửi xác nhận được phiếu nháp.");
        s.audit(a.id(), "COUNT_SUBMIT", id, code(id));
        return detail(a, id);
    }

    /** Owner confirms a draft directly or approves a pending count. Stock changes only here. */
    public Map<String, Object> confirm(Account a, int id) {
        policy.owner(a);
        s.lock();
        var doc = header(id);
        if (is(doc, "status", "CONFIRMED")) return detail(a, id); // repeated request: already applied once
        if (!is(doc, "status", "DRAFT") && !is(doc, "status", "PENDING_CONFIRMATION"))
            throw invalid("Phiếu kiểm kê không còn chờ xác nhận.");
        var lines = s.jdbc().queryForList(
                """
                SELECT i.*,p.product_name,d.color,d.size FROM stock_count_item i
                JOIN product_detail d ON d.detail_id=i.detail_id JOIN product p ON p.product_id=d.product_id
                WHERE i.count_id=? ORDER BY i.detail_id,i.count_item_id
                """,
                id);
        // Phiếu lập theo cách cũ (tách theo vị trí) có số máy là số ở kệ, sẽ khác tổng tồn nên bị chặn bên dưới
        // cho tới khi mở phiếu lưu lại.
        var changed = new ArrayList<String>();
        var missing = new ArrayList<String>();
        var needDocs = new ArrayList<String>();
        for (var l : lines) {
            String label = l.get("product_name") + " · " + l.get("color") + " · " + l.get("size");
            int surplus = num(l, "counted_quantity") - num(l, "system_quantity");
            // "Quên lập phiếu": kiểm kê không sửa tồn dòng này, tồn được sửa bằng chính phiếu nhập / đơn bán / phiếu trả
            // người dùng lập (trước hay sau đều được) → không chặn xác nhận, không so số tồn.
            if (surplus != 0 && is(l, "reason_code", "MISSING_DOCUMENT")) {
                needDocs.add(label + (surplus > 0
                        ? ": dư " + surplus + " cái, lập phiếu nhập " + surplus + " cái."
                        : ": thiếu " + -surplus + " cái, lập đơn bán hoặc phiếu trả NCC " + -surplus + " cái."));
                continue;
            }
            int now = current(num(l, "detail_id"), null);
            if (now != num(l, "system_quantity"))
                changed.add(label + ": lúc đếm " + num(l, "system_quantity") + ", hiện " + now);
            if (surplus > 0 && !is(l, "reason_code", "FOUND"))
                missing.add(label);
            // Tìm lại hàng đã báo mất: kiểm lại lúc xác nhận (phiếu khác có thể vừa tìm lại trước)
            if (surplus > 0 && is(l, "reason_code", "FOUND")) {
                long open = recoverable(num(l, "detail_id"), id).getOrDefault(num(l, "detail_id"), 0L);
                if (surplus > open)
                    throw invalid(label + ": chỉ còn " + open + " cái đã báo mất chưa tìm lại, không ghi tìm lại "
                            + surplus + " được. Mở phiếu, sửa số đếm hoặc lập phiếu nhập cho phần dư.");
            }
        }
        if (!changed.isEmpty())
            throw new ApiException(
                    409,
                    "COUNT_STALE",
                    "Tồn đã thay đổi sau khi đếm (" + String.join("; ", changed)
                            + "). Không ghi đè bằng số đếm cũ: hãy mở phiếu, lưu lại để lấy số hệ thống mới và kiểm tra lại số đếm.");
        if (!missing.isEmpty())
            throw invalid("Chênh lệch do thiếu chứng từ phải được lập đúng chứng từ gốc (phiếu nhập, đơn bán, trả NCC) trước: "
                    + String.join("; ", missing) + ". Sau đó lưu lại phiếu kiểm kê.");
        var warnings = new ArrayList<String>();
        for (var n : needDocs) warnings.add("Chưa cập nhật tồn — " + n);
        for (var l : lines) {
            int detail = num(l, "detail_id");
            int diff = num(l, "counted_quantity") - num(l, "system_quantity");
            if (diff == 0 || is(l, "reason_code", "MISSING_DOCUMENT")) continue;
            Integer location = null; // chỉ sửa tổng tồn, không đụng tới kệ
            int before = s.jdbc().queryForObject("SELECT stock_quantity FROM product_detail WHERE detail_id=?", Integer.class, detail);
            if (s.jdbc().update(
                            "UPDATE product_detail SET stock_quantity=stock_quantity+? WHERE detail_id=? AND stock_quantity+?>=0",
                            diff,
                            detail,
                            diff)
                    != 1) throw invalid("Tồn của biến thể #" + detail + " không thể âm.");
            if (diff < 0) s.stockAlert(detail, before);
            s.jdbc().update(
                    """
                INSERT INTO stock_adjustment(detail_id,quantity_change,reason,adjusted_by,movement_type,movement_quantity,source_location_id,idempotency_key)
                VALUES(?,?,?,?,'ADJUSTMENT',?,?,?)
                """,
                    detail,
                    diff,
                    trim(
                            "Kiểm kê " + code(id) + ": " + REASONS.get((String) l.get("reason_code"))
                                    + (is(l, "reason_code", "FOUND") ? " (đã báo mất ở " + String.join(", ", lossCounts(detail)) + ")" : "")
                                    + (l.get("note") == null ? "" : " — " + l.get("note"))),
                    a.id(),
                    Math.abs(diff),
                    location,
                    "count:" + id + ":" + num(l, "count_item_id"));
            // Đếm thiếu mà số chiếc đang báo lỗi lớn hơn tồn còn lại: phần lỗi dư coi như đã mất.
            if (diff < 0) s.units().clampDefects(detail, "DISCARDED", trim("Kiểm kê " + code(id) + ": đếm thiếu"));
            int stock = num(s.one("SELECT stock_quantity FROM product_detail WHERE detail_id=?", detail), "stock_quantity");
            int held = s.held(detail);
            if (held > stock)
                warnings.add(l.get("product_name") + " · " + l.get("color") + " · " + l.get("size")
                        + ": tồn còn " + stock + " nhưng đơn bán đang giữ " + held + " — cần xử lý các đơn này.");
        }
        if (s.jdbc().update(
                        "UPDATE stock_count SET status='CONFIRMED',confirmed_by=?,confirmed_at=CURRENT_TIMESTAMP WHERE count_id=?"
                                + " AND status IN ('DRAFT','PENDING_CONFIRMATION')",
                        a.id(),
                        id)
                != 1) throw invalid("Phiếu kiểm kê vừa thay đổi, hãy tải lại.");
        s.audit(a.id(), "COUNT_CONFIRM", id, code(id));
        var result = copy(detail(a, id));
        result.put("warnings", warnings);
        return result;
    }

    private static String trim(String v) {
        return v.length() > 255 ? v.substring(0, 255) : v;
    }

    public Map<String, Object> end(Account a, int id, String action, String reason) {
        policy.view(a);
        s.lock();
        if (reason == null || reason.isBlank()) throw invalid("Cần nhập lý do.");
        var doc = header(id);
        boolean ownerUser = "OWNER".equals(a.role());
        int changed;
        if ("reject".equals(action)) {
            policy.owner(a);
            changed = s.jdbc().update(
                    "UPDATE stock_count SET status='REJECTED',rejection_reason=?,confirmed_by=?,confirmed_at=CURRENT_TIMESTAMP"
                            + " WHERE count_id=? AND status='PENDING_CONFIRMATION'",
                    trim(reason.trim()),
                    a.id(),
                    id);
            if (changed != 1) throw invalid("Chỉ từ chối được phiếu đang chờ xác nhận.");
        } else {
            if (!ownerUser && num(doc, "created_by") != a.id())
                throw new ApiException(403, "WAREHOUSE_FORBIDDEN", "Chỉ người lập phiếu hoặc chủ cửa hàng được hủy.");
            changed = s.jdbc().update(
                    "UPDATE stock_count SET status='CANCELLED',rejection_reason=? WHERE count_id=? AND status IN"
                            + " ('DRAFT','PENDING_CONFIRMATION')",
                    trim(reason.trim()),
                    id);
            if (changed != 1) throw invalid("Chỉ hủy được phiếu nháp hoặc chờ xác nhận.");
        }
        s.audit(a.id(), "COUNT_" + action.toUpperCase(Locale.ROOT), id, reason.trim());
        return detail(a, id);
    }

    // Chỉ đọc: chạy chung transaction nếu đã có, không tự mở transaction mới (mỗi transaction tốn thêm ~7 lượt gửi lệnh tới DB cloud)
    @Transactional(propagation = Propagation.SUPPORTS)
    public List<Map<String, Object>> list(Account a, Integer detail) {
        policy.view(a);
        var offset = s.clockOffset();
        return WarehouseInventory.stored(offset, s.migrated(() -> s.jdbc().queryForList(
                """
                SELECT c.*,u.full_name AS creator_name,v.full_name AS confirmer_name,
                  (SELECT COUNT(*) FROM stock_count_item i WHERE i.count_id=c.count_id) AS line_count,
                  (SELECT COUNT(*) FROM stock_count_item i WHERE i.count_id=c.count_id AND i.counted_quantity<>i.system_quantity) AS diff_lines,
                  (SELECT COALESCE(SUM(i.counted_quantity-i.system_quantity),0) FROM stock_count_item i WHERE i.count_id=c.count_id) AS net_difference
                FROM stock_count c JOIN `user` u ON u.user_id=c.created_by LEFT JOIN `user` v ON v.user_id=c.confirmed_by
                WHERE (? IS NULL OR EXISTS (SELECT 1 FROM stock_count_item i WHERE i.count_id=c.count_id AND i.detail_id=?))
                ORDER BY c.count_id DESC
                """,
                detail,
                detail)), "created_at", "counted_at", "confirmed_at");
    }

    // Chỉ đọc: chạy chung transaction nếu đã có, không tự mở transaction mới (mỗi transaction tốn thêm ~7 lượt gửi lệnh tới DB cloud)
    @Transactional(propagation = Propagation.SUPPORTS)
    public Map<String, Object> detail(Account a, int id) {
        policy.view(a);
        var doc = copy(s.migrated(() -> s.one(
                """
                SELECT c.*,u.full_name AS creator_name,v.full_name AS confirmer_name FROM stock_count c
                JOIN `user` u ON u.user_id=c.created_by LEFT JOIN `user` v ON v.user_id=c.confirmed_by WHERE c.count_id=?
                """,
                id)));
        doc.put("code", code(id));
        var offset = s.clockOffset();
        storeTime(doc, offset, "created_at", "counted_at", "confirmed_at");
        var lines = new ArrayList<Map<String, Object>>();
        boolean open = is(doc, "status", "DRAFT") || is(doc, "status", "PENDING_CONFIRMATION");
        for (var row : s.jdbc().queryForList(
                s.withTierLabel("""
                SELECT i.*,p.product_name,p.product_id,d.color,d.size,d.barcode,d.stock_quantity,TIER_LABEL AS tier_label,
                  (SELECT COALESCE(SUM(x.quantity),0) FROM product_location x WHERE x.detail_id=i.detail_id) AS assigned_now,
                  l.quantity AS location_now
                FROM stock_count_item i JOIN product_detail d ON d.detail_id=i.detail_id JOIN product p ON p.product_id=d.product_id
                LEFT JOIN product_location l ON l.product_location_id=i.product_location_id
                LEFT JOIN shelf_level t ON t.shelf_level_id=l.shelf_level_id LEFT JOIN rack r ON r.rack_id=t.rack_id
                WHERE i.count_id=? ORDER BY p.product_name,d.color,d.size,i.count_item_id
                """),
                id)) {
            var line = copy(row);
            line.put("location_label", row.get("product_location_id") == null ? null : row.get("tier_label"));
            line.put("difference", num(row, "counted_quantity") - num(row, "system_quantity"));
            line.put("reason_label", row.get("reason_code") == null ? null : REASONS.get((String) row.get("reason_code")));
            if (open) {
                long now = num(row, "stock_quantity");
                line.put("current_quantity", now);
                // Dòng "Quên lập phiếu" không sửa tồn khi xác nhận nên tồn đổi (do vừa lập phiếu) cũng không sao
                line.put("changed_since_count", now != num(row, "system_quantity")
                        && !"MISSING_DOCUMENT".equals(row.get("reason_code")));
            }
            lines.add(line);
        }
        doc.put("lines", lines);
        doc.put(
                "history",
                WarehouseInventory.stored(offset, s.jdbc().queryForList(
                        """
                SELECT l.action_type,l.performed_at,l.new_value,u.full_name AS actor_name FROM audit_log l
                LEFT JOIN `user` u ON u.user_id=l.user_id
                WHERE l.entity_affected='warehouse' AND l.entity_id=? AND l.action_type LIKE 'COUNT_%' ORDER BY l.log_id
                """,
                        id), "performed_at"));
        return doc;
    }
}
