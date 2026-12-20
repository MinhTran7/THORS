package com.thors.module.warehouse.service;

import com.thors.module.warehouse.repository.WarehouseStore;
import static com.thors.module.warehouse.repository.WarehouseStore.*;

import com.thors.common.ApiException;
import com.thors.module.account.entity.Account;
import com.thors.module.warehouse.entity.*;
import com.thors.module.warehouse.dto.WarehouseRequests.*;
import java.util.*;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Kiểm kê theo mặt hàng (màu/size): kho không đếm số lượng theo kệ nên mỗi màu/size đếm một dòng, so với tổng tồn.
 * Phiếu lưu số trên máy lúc đếm và số đếm được; lệch thì cần lý do (đếm dư chỉ "Thừa chưa rõ nguồn gốc" hoặc
 * "Tìm lại hàng đã báo mất"). Phiếu nháp / chờ xác nhận không đổi tồn. Lúc xác nhận, tồn nào đã đổi sau khi đếm thì chặn (lưu lại
 * phiếu để lấy số mới), nên số đếm cũ không ghi đè số mới. Xác nhận thì tổng tồn bằng số đếm; mỗi dòng lệch ghi một
 * dòng ADJUSTMENT trên thẻ kho.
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
                    "MISSING_DOCUMENT", "Thiếu chứng từ (nhập/bán/trả chưa ghi)",
                    // Như "cân bằng kho" ở các phần mềm khác: đếm dư không rõ nguồn vẫn cộng vào tồn khi xác nhận
                    "UNKNOWN_SURPLUS", "Thừa chưa rõ nguồn gốc");

    private final WarehouseStore s;
    private final WarehousePolicy policy;

    /**
     * @param s      truy cập dữ liệu kho dùng chung
     * @param policy kiểm tra quyền
     */
    public WarehouseCounts(WarehouseStore s, WarehousePolicy policy) {
        this.s = s;
        this.policy = policy;
    }

    /** Mã hiển thị của phiếu kiểm kê, vd KK00012. */
    static String code(int id) {
        return String.format(Locale.ROOT, "KK%05d", id);
    }

    /**
     * Đọc phần đầu phiếu kiểm kê.
     *
     * @param id id phiếu
     * @throws ApiException 404 nếu không có
     */
    private Map<String, Object> header(int id) {
        return s.jpa().counts().findById(id).map(StockCountEntity::row)
                .orElseThrow(() -> new com.thors.common.ApiException(404, "NOT_FOUND", "Không tìm thấy dữ liệu kho."));
    }

    /**
     * Số hàng đã báo mất mà chưa được tìm lại, theo màu/size: báo "Thất lạc / mất" ở các phiếu kiểm kê đã xác nhận
     * cộng hàng mất lúc nhập kho (phiếu nhập Owner chốt "mất hàng"), trừ số đã "Tìm lại hàng đã báo mất".
     * Tìm lại hàng (lý do FOUND) không được vượt số này. {@code except} = phiếu đang xét (không tính chính nó).
     */
    private Map<Integer, Long> recoverable(Integer detail, Integer except) {
        var result = new HashMap<Integer, Long>();
        for (var row : s.jdbc().queryForList(
                """
                SELECT x.detail_id,
                  SUM(CASE WHEN x.reason='LOST' AND x.diff<0 THEN -x.diff ELSE 0 END)
                  - SUM(CASE WHEN x.reason='FOUND' AND x.diff>0 THEN x.diff ELSE 0 END) AS open_lost
                FROM (SELECT i.count_id,i.detail_id,MAX(i.reason_code) AS reason,
                        SUM(i.counted_quantity-i.system_quantity) AS diff
                      FROM stock_count_item i JOIN stock_count c ON c.count_id=i.count_id
                      WHERE c.status='CONFIRMED' AND (? IS NULL OR i.detail_id=?) AND (? IS NULL OR c.count_id<>?)
                      GROUP BY i.count_id,i.detail_id) x
                GROUP BY x.detail_id
                """,
                detail, detail, except, except)) {
            result.put(num(row, "detail_id"), ((Number) row.get("open_lost")).longValue());
        }
        // Hàng mất lúc nhập kho cũng tìm lại được
        for (var row : s.jdbc().queryForList(WarehouseInventory.RECEIPT_LOSS_SQL))
            if (detail == null || num(row, "detail_id") == detail)
                result.merge(num(row, "detail_id"), ((Number) row.get("lost")).longValue(), Long::sum);
        result.values().removeIf(open -> open <= 0);
        return result;
    }

    /** Cho form kiểm kê: màu/size nào còn hàng đã báo mất chưa tìm lại, bao nhiêu cái. */
    @Transactional(propagation = Propagation.SUPPORTS)
    public Map<Integer, Long> recoverable(Account a) {
        policy.view(a);
        return s.migrated(() -> recoverable(null, null));
    }

    /** Các phiếu kiểm kê / phiếu nhập đã báo mất màu/size này (để ghi nguồn gốc khi tìm lại). */
    private List<String> lossCounts(int detail) {
        var codes = new ArrayList<>(s.jdbc().queryForList(
                        "SELECT DISTINCT c.count_id FROM stock_count_item i JOIN stock_count c ON c.count_id=i.count_id"
                                + " WHERE c.status='CONFIRMED' AND i.detail_id=? AND i.reason_code='LOST'"
                                + " AND i.counted_quantity<i.system_quantity ORDER BY c.count_id",
                        Integer.class, detail)
                .stream().map(WarehouseCounts::code).toList());
        new TreeSet<>(s.jdbc().queryForList(WarehouseInventory.RECEIPT_LOSS_SQL).stream()
                        .filter(r -> num(r, "detail_id") == detail).map(r -> num(r, "receipt_id")).toList())
                .forEach(r -> codes.add(String.format(Locale.ROOT, "PN%05d", r)));
        return codes;
    }

    /**
     * Ghi các dòng đếm của phiếu. Mỗi dòng lưu tồn hệ thống lúc đếm và số đếm được.
     * Dòng lệch phải có lý do hợp lệ:
     *   - đếm dư: "Thừa chưa rõ nguồn gốc" hoặc "Tìm lại hàng đã báo mất" (không vượt số đã báo mất mà chưa tìm lại);
     *   - đếm thiếu: không chọn được hai lý do trên;
     *   - "Quên lập phiếu" không còn dùng.
     * Mỗi màu/size chỉ một dòng.
     *
     * @param id id phiếu
     * @param r  các dòng đếm
     */
    private void writeLines(int id, Count r) {
        var seen = new HashSet<Integer>();
        for (var l : r.lines()) {
            int detail = l.detailId();
            if (!seen.add(detail))
                throw invalid("Mỗi màu/size chỉ kiểm một lần trong phiếu.");
            int system = s.lockedStock(detail);
            long diff = (long) l.counted() - system;
            if (diff != 0 && l.reason() == null)
                throw invalid("Dòng #" + detail + " lệch " + diff + ": cần chọn lý do chênh lệch.");
            // Như "cân bằng kho" ở các phần mềm khác: mọi chênh lệch sửa tồn khi xác nhận. "Quên lập phiếu" (không sửa
            // tồn, chờ chứng từ) không còn chọn được; phiếu cũ đã lưu lý do này vẫn xác nhận / xem được.
            if (diff != 0 && "MISSING_DOCUMENT".equals(l.reason()))
                throw invalid("Dòng #" + detail + ": lý do \"Quên lập phiếu\" không còn dùng, hãy chọn lý do khác.");
            // Đếm dư: "Tìm lại hàng đã báo mất" (không vượt số đã báo mất mà chưa tìm lại) hoặc "Thừa chưa rõ nguồn gốc".
            if (diff > 0 && !"FOUND".equals(l.reason()) && !"UNKNOWN_SURPLUS".equals(l.reason()))
                throw invalid("Dòng #" + detail + " đếm dư " + diff
                        + ": chọn \"Thừa chưa rõ nguồn gốc\" hoặc \"Tìm lại hàng đã báo mất\".");
            if (diff < 0 && "UNKNOWN_SURPLUS".equals(l.reason()))
                throw invalid("Dòng #" + detail + " đếm thiếu: không chọn được \"Thừa chưa rõ nguồn gốc\".");
            if (diff != 0 && "FOUND".equals(l.reason())) {
                if (diff < 0) throw invalid("Dòng #" + detail + " đếm thiếu: không chọn được \"Tìm lại hàng đã báo mất\".");
                long open = recoverable(detail, id).getOrDefault(detail, 0L);
                if (diff > open)
                    throw invalid("Dòng #" + detail + ": chỉ tìm lại được tối đa " + open
                            + " cái (số đã báo mất mà chưa tìm lại), đang ghi dư " + diff + ".");
            }
            var line = new StockCountItemEntity();
            line.countId = id;
            line.detailId = detail;
            line.systemQuantity = system;
            line.countedQuantity = l.counted();
            line.reasonCode = diff != 0 ? l.reason() : null;
            line.note = blank(l.note());
            s.jpa().countItems().save(line);
        }
    }

    /**
     * LẬP PHIẾU KIỂM KÊ NHÁP. Gửi lại cùng requestKey thì trả phiếu đã lập (không tạo trùng).
     *
     * @param a người đang đăng nhập
     * @param r ghi chú, các dòng đếm, requestKey
     * @return chi tiết phiếu
     */
    public Map<String, Object> create(Account a, Count r) {
        policy.view(a);
        s.lock();
        if (r.requestKey() != null) {
            var old = s.jpa().counts().findByRequestKey(r.requestKey());
            if (old.isPresent()) return detail(a, old.get().countId);
        }
        int id;
        try {
            var count = new StockCountEntity();
            count.status = "DRAFT";
            count.note = blank(r.note());
            count.createdBy = a.id();
            count.countedAt = s.dbNow(); // lúc chụp số hệ thống, theo đồng hồ DB
            count.requestKey = r.requestKey();
            id = s.added(s.jpa().counts().save(count)).countId;
        } catch (DataIntegrityViolationException e) {
            // Trùng request_key: cùng một lần bấm gửi hai lần
            throw invalid("Phiếu kiểm kê này đã được gửi, hãy tải lại.");
        }
        writeLines(id, r);
        s.audit(a.id(), "COUNT_CREATE", id, code(id));
        return detail(a, id);
    }

    /** Chuỗi rỗng / chỉ khoảng trắng thành null, còn lại bỏ khoảng trắng hai đầu. */
    private static String blank(String v) {
        return v == null || v.isBlank() ? null : v.trim();
    }

    /**
     * Bắt buộc người này được sửa phiếu: người lập hoặc chủ cửa hàng; phiếu nháp
     * (chủ cửa hàng còn sửa được phiếu chờ xác nhận).
     *
     * @throws ApiException 403 / 400 nếu không được sửa
     */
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
        s.jpa().countItems().deleteLines(id);
        s.jpa().counts().resave(id, blank(r.note()));
        writeLines(id, r);
        s.audit(a.id(), "COUNT_EDIT", id, code(id));
        return detail(a, id);
    }

    /**
     * THÀNH VIÊN GIA ĐÌNH GỬI PHIẾU NHÁP cho chủ cửa hàng xác nhận (DRAFT → PENDING_CONFIRMATION).
     * Chủ cửa hàng không cần gửi, xác nhận trực tiếp.
     *
     * @param a  người đang đăng nhập (người lập phiếu)
     * @param id id phiếu
     * @return chi tiết phiếu
     */
    public Map<String, Object> submit(Account a, int id) {
        policy.view(a);
        s.lock();
        var doc = header(id);
        if ("OWNER".equals(a.role()))
            throw invalid("Chủ cửa hàng xác nhận trực tiếp phiếu kiểm kê, không cần gửi xác nhận.");
        if (num(doc, "created_by") != a.id())
            throw new ApiException(403, "WAREHOUSE_FORBIDDEN", "Chỉ người lập phiếu được gửi xác nhận.");
        if (s.jpa().counts().submit(id) != 1)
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
        // Gom theo mặt hàng (phiếu cũ còn có thể ghi mỗi kệ một dòng: cộng lại thành tổng)
        var groups = new LinkedHashMap<Integer, List<Map<String, Object>>>();
        for (var l : lines) groups.computeIfAbsent(num(l, "detail_id"), k -> new ArrayList<>()).add(l);
        var changed = new ArrayList<String>();
        var missing = new ArrayList<String>();
        var needDocs = new ArrayList<String>();
        var apply = new ArrayList<Integer>();
        for (var g : groups.entrySet()) {
            int detail = g.getKey();
            var first = g.getValue().get(0);
            String label = first.get("product_name") + " · " + first.get("color") + " · " + first.get("size");
            int surplus = 0, system = 0;
            String reason = null;
            for (var l : g.getValue()) {
                surplus += num(l, "counted_quantity") - num(l, "system_quantity");
                system += num(l, "system_quantity");
                if (l.get("reason_code") != null) reason = (String) l.get("reason_code");
            }
            // "Quên lập phiếu": kiểm kê không sửa mặt hàng này, tồn được sửa bằng chính phiếu nhập / đơn bán / phiếu
            // trả người dùng lập (trước hay sau đều được) → không chặn xác nhận, không so số.
            if (surplus != 0 && "MISSING_DOCUMENT".equals(reason)) {
                needDocs.add(label + (surplus > 0
                        ? ": dư " + surplus + " cái, lập phiếu nhập " + surplus + " cái."
                        : ": thiếu " + -surplus + " cái, lập đơn bán hoặc phiếu trả NCC " + -surplus + " cái."));
                continue;
            }
            int now = s.lockedStock(detail);
            if (now != system) changed.add(label + ": lúc đếm " + system + ", hiện " + now);
            if (surplus > 0 && !"FOUND".equals(reason) && !"UNKNOWN_SURPLUS".equals(reason)) missing.add(label);
            // Tìm lại hàng đã báo mất: kiểm lại lúc xác nhận (phiếu khác có thể vừa tìm lại trước)
            if (surplus > 0 && "FOUND".equals(reason)) {
                long open = recoverable(detail, id).getOrDefault(detail, 0L);
                if (surplus > open)
                    throw invalid(label + ": chỉ còn " + open + " cái đã báo mất chưa tìm lại, không ghi tìm lại "
                            + surplus + " được. Mở phiếu, sửa số đếm hoặc chọn \"Thừa chưa rõ nguồn gốc\".");
            }
            apply.add(detail);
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
        for (int detail : apply) {
            var group = groups.get(detail);
            var first = group.get(0);
            String label = first.get("product_name") + " · " + first.get("color") + " · " + first.get("size");
            int total = 0;
            String reason = null;
            for (var l : group) {
                total += num(l, "counted_quantity") - num(l, "system_quantity");
                if (l.get("reason_code") != null) reason = (String) l.get("reason_code");
            }
            if (total == 0) continue;
            int before = s.lockedStock(detail);
            String why = REASONS.get(reason) + ("FOUND".equals(reason)
                    ? " (đã báo mất ở " + String.join(", ", lossCounts(detail)) + ")" : "");
            var note = group.stream().map(l -> l.get("note")).filter(Objects::nonNull).findFirst().orElse(null);
            var m = StockAdjustmentEntity.of(
                    detail,
                    "ADJUSTMENT",
                    total,
                    trim("Kiểm kê " + code(id) + ": " + why + (note == null ? "" : " — " + note)),
                    a.id(),
                    "count:" + id + ":" + num(first, "count_item_id"));
            s.jpa().movements().save(m);
            if (s.jpa().variants().adjust(detail, total) != 1)
                throw invalid("Tồn của biến thể #" + detail + " không thể âm.");
            if (total < 0) {
                s.stockAlert(detail, before);
                // Đếm thiếu mà số chiếc đang báo lỗi lớn hơn tồn còn lại: phần lỗi dư coi như đã mất.
                s.units().clampDefects(detail, "DISCARDED", trim("Kiểm kê " + code(id) + ": đếm thiếu"));
                s.clearShelvesIfEmpty(detail);
            } else {
                // Đếm dư: hàng nằm ở chỗ màu/size đang có; hết chỗ (đã bán hết trước đó) thì về lại vị trí gần nhất
                s.restoreLastShelf(detail);
            }
            int stock = num(s.one("SELECT stock_quantity FROM product_detail WHERE detail_id=?", detail), "stock_quantity");
            int held = s.held(detail);
            if (held > stock)
                warnings.add(label + ": tồn còn " + stock + " nhưng đơn bán đang giữ " + held + " — cần xử lý các đơn này.");
        }
        if (s.jpa().counts().confirm(id, a.id()) != 1) throw invalid("Phiếu kiểm kê vừa thay đổi, hãy tải lại.");
        s.audit(a.id(), "COUNT_CONFIRM", id, code(id));
        var result = copy(detail(a, id));
        result.put("warnings", warnings);
        return result;
    }

    /** Cắt chuỗi còn tối đa 255 ký tự (độ dài cột lý do). */
    private static String trim(String v) {
        return v.length() > 255 ? v.substring(0, 255) : v;
    }

    /**
     * KẾT THÚC PHIẾU KIỂM KÊ:
     *   - reject: chủ cửa hàng từ chối phiếu đang chờ xác nhận (bắt buộc lý do).
     *   - cancel: người lập hoặc chủ cửa hàng hủy phiếu nháp / chờ xác nhận (lý do không bắt buộc).
     * Không đổi tồn kho.
     *
     * @param a      người đang đăng nhập
     * @param id     id phiếu
     * @param action reject hoặc cancel
     * @param reason lý do
     * @return chi tiết phiếu
     */
    public Map<String, Object> end(Account a, int id, String action, String reason) {
        policy.view(a);
        s.lock();
        // Như phiếu trả NCC: hủy phiếu không cần lý do (từ chối – chỉ còn ở API cũ – vẫn cần)
        String why = reason == null || reason.isBlank() ? null : trim(reason.trim());
        if ("reject".equals(action) && why == null) throw invalid("Cần nhập lý do.");
        var doc = header(id);
        boolean ownerUser = "OWNER".equals(a.role());
        int changed;
        if ("reject".equals(action)) {
            policy.owner(a);
            changed = s.jpa().counts().reject(id, why, a.id());
            if (changed != 1) throw invalid("Chỉ từ chối được phiếu đang chờ xác nhận.");
        } else {
            if (!ownerUser && num(doc, "created_by") != a.id())
                throw new ApiException(403, "WAREHOUSE_FORBIDDEN", "Chỉ người lập phiếu hoặc chủ cửa hàng được hủy.");
            changed = s.jpa().counts().cancel(id, why);
            if (changed != 1) throw invalid("Chỉ hủy được phiếu nháp hoặc chờ xác nhận.");
        }
        s.audit(a.id(), "COUNT_" + action.toUpperCase(Locale.ROOT), id, why == null ? "" : why);
        return detail(a, id);
    }

    // Chỉ đọc: chạy chung transaction nếu đã có, không tự mở transaction mới (mỗi transaction tốn thêm ~7 lượt gửi lệnh tới DB cloud)
    @Transactional(propagation = Propagation.SUPPORTS)
    public List<Map<String, Object>> list(Account a, Integer detail) {
        policy.view(a);
        var offset = s.clockOffset();
        // Như Đặt hàng / Nhập hàng: nháp của chủ cửa hàng người nhà không thấy, nháp chưa gửi của người nhà chủ không thấy
        var rows = new ArrayList<>(WarehouseInventory.stored(offset, s.migrated(() -> s.jdbc().queryForList(
                """
                SELECT c.*,c.status_reason AS rejection_reason,u.full_name AS creator_name,u.role AS creator_role,
                  v.full_name AS confirmer_name,
                  (SELECT COUNT(*) FROM stock_count_item i WHERE i.count_id=c.count_id) AS line_count,
                  (SELECT COUNT(*) FROM stock_count_item i WHERE i.count_id=c.count_id AND i.counted_quantity<>i.system_quantity) AS diff_lines,
                  (SELECT COALESCE(SUM(i.counted_quantity-i.system_quantity),0) FROM stock_count_item i WHERE i.count_id=c.count_id) AS net_difference
                FROM stock_count c JOIN `user` u ON u.user_id=c.created_by LEFT JOIN `user` v ON v.user_id=c.confirmed_by
                WHERE (? IS NULL OR EXISTS (SELECT 1 FROM stock_count_item i WHERE i.count_id=c.count_id AND i.detail_id=?))
                ORDER BY c.count_id DESC
                """,
                detail,
                detail)), "created_at", "counted_at", "confirmed_at"));
        // Phiếu đã hủy (gồm phiếu từ chối cũ) cũng chỉ bên lập phiếu thấy: chủ cửa hàng và người nhà độc lập nhau
        boolean ownerViewer = "OWNER".equals(a.role());
        rows.removeIf(c -> WarehouseOrders.hiddenDraft(a, c)
                || List.of("CANCELLED", "REJECTED").contains(c.get("status"))
                        && ownerViewer != "OWNER".equals(c.get("creator_role")));
        return rows;
    }

    /**
     * Dòng "Thiếu chứng từ" của phiếu đã xác nhận: đã lập chứng từ bù chưa. Không có liên kết phiếu ↔ chứng từ, nên
     * đối chiếu theo thẻ kho của màu/size từ lúc đếm: đếm dư ← phiếu nhập (RECEIPT), đếm thiếu ← đơn bán (ORDER_OUT)
     * hoặc trả NCC (SUPPLIER_RETURN). Nhiều phiếu kiểm kê cùng thiếu chứng từ một màu/size thì phiếu đếm trước nhận
     * chứng từ trước, một chứng từ không tính cho hai phiếu. Ghi vào dòng: document_status (DONE / PARTIAL / NONE),
     * document_done, document_needed, document_codes.
     */
    private void documentFollowUp(List<Map<String, Object>> lines) {
        var details = new LinkedHashSet<Integer>();
        for (var l : lines)
            if ("MISSING_DOCUMENT".equals(l.get("reason_code")) && num(l, "difference") != 0) details.add(num(l, "detail_id"));
        for (int detail : details) {
            // Mọi dòng thiếu chứng từ đã xác nhận của màu/size này, phiếu đếm trước đứng trước
            var claims = s.jdbc().queryForList(
                    """
                    SELECT i.count_item_id,c.counted_at,i.counted_quantity-i.system_quantity AS diff
                    FROM stock_count_item i JOIN stock_count c ON c.count_id=i.count_id
                    WHERE c.status='CONFIRMED' AND i.detail_id=? AND i.reason_code='MISSING_DOCUMENT'
                      AND i.counted_quantity<>i.system_quantity
                    ORDER BY c.counted_at,i.count_item_id
                    """,
                    detail);
            if (claims.isEmpty()) continue;
            var done = new HashMap<Integer, Long>();
            var codes = new HashMap<Integer, LinkedHashSet<String>>();
            for (var m : s.jdbc().queryForList(
                    """
                    SELECT m.adjusted_at,m.quantity_change,m.movement_type,ri.receipt_id,o.order_number
                    FROM stock_adjustment m
                    LEFT JOIN stock_receipt_item ri ON ri.receipt_item_id=m.receipt_item_id
                    LEFT JOIN order_item oi ON oi.order_item_id=m.order_item_id
                    LEFT JOIN orders o ON o.order_id=oi.order_id
                    WHERE m.detail_id=? AND m.adjusted_at>=?
                      AND ((m.movement_type='RECEIPT' AND m.quantity_change>0)
                        OR (m.movement_type IN ('ORDER_OUT','SUPPLIER_RETURN') AND m.quantity_change<0))
                    ORDER BY m.adjusted_at,m.adjustment_id
                    """,
                    detail, claims.get(0).get("counted_at"))) {
                long left = Math.abs(num(m, "quantity_change"));
                boolean in = num(m, "quantity_change") > 0;
                String code = "RECEIPT".equals(m.get("movement_type"))
                        ? String.format(Locale.ROOT, "PN%05d", num(m, "receipt_id"))
                        : "SUPPLIER_RETURN".equals(m.get("movement_type"))
                                ? String.format(Locale.ROOT, "PT%05d", num(m, "receipt_id"))
                                : m.get("order_number") == null ? "đơn bán" : "đơn " + m.get("order_number");
                for (var c : claims) {
                    if (left == 0) break;
                    long diff = num(c, "diff");
                    if (diff > 0 != in || epoch(c.get("counted_at")) > epoch(m.get("adjusted_at"))) continue;
                    int item = num(c, "count_item_id");
                    long take = Math.min(left, Math.abs(diff) - done.getOrDefault(item, 0L));
                    if (take <= 0) continue;
                    done.merge(item, take, Long::sum);
                    codes.computeIfAbsent(item, k -> new LinkedHashSet<>()).add(code);
                    left -= take;
                }
            }
            for (var l : lines) {
                if (num(l, "detail_id") != detail || !"MISSING_DOCUMENT".equals(l.get("reason_code"))) continue;
                int item = num(l, "count_item_id");
                long need = Math.abs(num(l, "difference"));
                long got = done.getOrDefault(item, 0L);
                l.put("document_status", got >= need ? "DONE" : got > 0 ? "PARTIAL" : "NONE");
                l.put("document_done", got);
                l.put("document_needed", need);
                l.put("document_codes", new ArrayList<>(codes.getOrDefault(item, new LinkedHashSet<>())));
            }
        }
    }

    /**
     * Đổi một mốc thời gian đọc từ DB (Timestamp / LocalDateTime / OffsetDateTime) ra mili giây để so sánh;
     * kiểu khác thì trả Long.MIN_VALUE.
     */
    private static long epoch(Object t) {
        if (t instanceof java.sql.Timestamp ts) return ts.getTime();
        if (t instanceof java.time.LocalDateTime d) return d.toInstant(java.time.ZoneOffset.UTC).toEpochMilli();
        if (t instanceof java.time.OffsetDateTime d) return d.toInstant().toEpochMilli();
        return Long.MIN_VALUE;
    }

    // Chỉ đọc: chạy chung transaction nếu đã có, không tự mở transaction mới (mỗi transaction tốn thêm ~7 lượt gửi lệnh tới DB cloud)
    @Transactional(propagation = Propagation.SUPPORTS)
    public Map<String, Object> detail(Account a, int id) {
        policy.view(a);
        var doc = copy(s.migrated(() -> s.one(
                """
                SELECT c.*,c.status_reason AS rejection_reason,u.full_name AS creator_name,u.role AS creator_role,
                  v.full_name AS confirmer_name
                FROM stock_count c
                JOIN `user` u ON u.user_id=c.created_by LEFT JOIN `user` v ON v.user_id=c.confirmed_by WHERE c.count_id=?
                """,
                id)));
        doc.put("code", code(id));
        var offset = s.clockOffset();
        storeTime(doc, offset, "created_at", "counted_at", "confirmed_at");
        var lines = new ArrayList<Map<String, Object>>();
        boolean open = is(doc, "status", "DRAFT") || is(doc, "status", "PENDING_CONFIRMATION");
        for (var row : s.jdbc().queryForList(
                """
                SELECT i.*,p.product_name,p.product_id,d.color,d.size,d.barcode,d.stock_quantity
                FROM stock_count_item i JOIN product_detail d ON d.detail_id=i.detail_id JOIN product p ON p.product_id=d.product_id
                WHERE i.count_id=? ORDER BY p.product_name,d.color,d.size,i.count_item_id
                """,
                id)) {
            var line = copy(row);
            line.put("difference", num(row, "counted_quantity") - num(row, "system_quantity"));
            line.put("reason_label", row.get("reason_code") == null ? null : REASONS.get((String) row.get("reason_code")));
            if (open) {
                // Số hiện tại của dòng = tổng tồn của màu/size
                long now = num(row, "stock_quantity");
                line.put("current_quantity", now);
                // Dòng "Quên lập phiếu" không sửa tồn khi xác nhận nên tồn đổi (do vừa lập phiếu) cũng không sao
                line.put("changed_since_count", now != num(row, "system_quantity")
                        && !"MISSING_DOCUMENT".equals(row.get("reason_code")));
            }
            lines.add(line);
        }
        if (is(doc, "status", "CONFIRMED")) documentFollowUp(lines);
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
