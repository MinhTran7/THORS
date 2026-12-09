package com.thors.module.warehouse.service;

import com.thors.module.warehouse.repository.WarehouseStore;
import com.thors.module.warehouse.repository.ProductUnits;

import static com.thors.module.warehouse.repository.WarehouseStore.*;

import com.thors.common.ApiException;
import com.thors.module.account.entity.Account;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.thors.module.warehouse.entity.ProductUnitEntity;
import com.thors.module.warehouse.entity.StockAdjustmentEntity;
import com.thors.module.warehouse.entity.WarehouseMedia;
import java.util.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Hàng lỗi. Kho dùng mã chung cho mỗi biến thể nên báo lỗi = quét mã biến thể + số chiếc lỗi; mỗi chiếc
 * lỗi là một dòng trong product_unit (cột defect_status + JSON defect_info, không có bảng riêng; lịch sử nằm
 * trong audit_log). Ảnh báo lỗi nằm ở bảng media (owner_type UNIT_DEFECT, owner_id = unit_id).
 *
 * <p>Báo lỗi không đổi tồn: chiếc lỗi vẫn trong kho, được đếm riêng để quầy bán cảnh báo và để trả NCC
 * đóng lỗi trước. Tồn chỉ giảm khi trả NCC (phiếu trả) hoặc chủ cửa hàng "Bỏ hẳn" ({@link #discard}).
 *
 * <p>Mẫu lỗi: {@link #DEFAULT_TYPES} + các lỗi chủ cửa hàng đã tự gõ (lấy lại từ những lỗi đã ghi).
 */
@Service
@Transactional(isolation = Isolation.READ_COMMITTED)
public class WarehouseDefects {
    static final List<String> DEFAULT_TYPES =
            List.of("Rách", "Bung chỉ", "Ố bẩn", "Lỗi khóa kéo / cúc", "Phai màu", "Sai màu / size", "Lỗi in / thêu", "Khác");
    static final Set<String> SOURCES = Set.of("SUPPLIER", "WAREHOUSE", "CUSTOMER");
    static final Set<String> STATUSES = Set.of("OPEN", "FIXED", "DISCARDED", "RETURNED", "SOLD");

    private final WarehouseStore s;
    private final WarehousePolicy policy;
    private final WarehousePhotos photos;

    public WarehouseDefects(WarehouseStore s, WarehousePolicy policy, WarehousePhotos photos) {
        this.s = s;
        this.policy = policy;
        this.photos = photos;
    }

    private void requireColumns() {
        if (!s.units().ready() || !s.units().defectsReady())
            throw new ApiException(
                    503,
                    "MIGRATION_REQUIRED",
                    "Database chưa có phần hàng lỗi. Cần chạy database/migrations/2026-11-16_product_unit.sql rồi"
                            + " 2026-11-17_unit_defect.sql.");
    }

    /** Mẫu lỗi để chọn: lỗi mặc định rồi đến các lỗi tự gõ đã từng dùng. */
    // Chỉ đọc: chạy chung transaction nếu đã có, không tự mở transaction mới (mỗi transaction tốn thêm ~7 lượt gửi lệnh tới DB cloud)
    @Transactional(propagation = Propagation.SUPPORTS)
    public List<String> types(Account a) {
        policy.view(a);
        requireColumns();
        return knownTypes();
    }

    private List<String> knownTypes() {
        var all = new LinkedHashSet<>(DEFAULT_TYPES);
        var used = s.units().usedTypes();
        for (var t : used) if (all.stream().noneMatch(x -> x.equalsIgnoreCase(t))) all.add(t);
        return List.copyOf(all);
    }

    /**
     * Báo {@code quantity} chiếc lỗi của biến thể có mã chung {@code rawCode}: thêm {@code quantity} dòng lỗi
     * đang mở. Không vượt số chiếc chưa báo lỗi (tồn - đang lỗi). Tồn không đổi. Chủ cửa hàng được gõ lỗi
     * mới; người nhà chọn trong mẫu có sẵn.
     */
    public Map<String, Object> report(
            Account a,
            String rawCode,
            Integer quantity,
            List<String> types,
            String description,
            String source,
            List<String> photoKeys) {
        policy.view(a);
        requireColumns();
        String code = rawCode == null ? "" : rawCode.trim().toUpperCase(Locale.ROOT);
        if (code.isEmpty()) throw invalid("Quét hoặc nhập mã hàng.");
        int qty = quantity == null ? 1 : quantity;
        if (qty < 1 || qty > 1000) throw invalid("Số chiếc lỗi từ 1 đến 1000.");
        if (!SOURCES.contains(source)) throw invalid("Chọn nguồn lỗi.");
        var known = knownTypes();
        var chosen = new ArrayList<String>();
        for (var raw : types == null ? List.<String>of() : types) {
            String t = raw == null ? "" : raw.trim().replaceAll("\\s+", " ");
            if (t.isEmpty()) continue;
            var match = known.stream().filter(k -> k.equalsIgnoreCase(t)).findFirst();
            if (match.isEmpty()) {
                if (!"OWNER".equals(a.role()))
                    throw invalid("Lỗi \"" + t + "\" chưa có trong danh sách. Nhờ chủ cửa hàng thêm lỗi mới.");
                if (t.length() > 60) throw invalid("Tên lỗi tối đa 60 ký tự.");
                if (t.contains(",")) throw invalid("Tên lỗi không được có dấu phẩy.");
            }
            String name = match.orElse(t);
            if (!chosen.contains(name)) chosen.add(name);
        }
        if (chosen.isEmpty()) throw invalid("Chọn ít nhất một lỗi.");
        String text = String.join(", ", chosen);
        if (text.length() > 500) throw invalid("Chọn ít lỗi hơn.");
        String desc = description == null || description.isBlank() ? null : description.trim();
        if (desc != null && desc.length() > 500) throw invalid("Mô tả tối đa 500 ký tự.");
        var keys = photoKeys == null ? List.<String>of() : photoKeys.stream().distinct().toList();
        if (keys.size() > 8) throw invalid("Tối đa 8 ảnh.");
        keys.forEach(photos::existing);

        s.lock();
        var found = s.jdbc().queryForList(
                "SELECT d.detail_id,d.color,d.size,p.product_name FROM product_detail d JOIN product p ON p.product_id=d.product_id"
                        + " WHERE d.barcode IN (?,?) AND d.status<>'DELETED' ORDER BY d.barcode=? DESC",
                code,
                rawCode.trim(),
                rawCode.trim()); // barcode is case-sensitive: as typed or upper case
        if (found.isEmpty()) throw new ApiException(404, "BARCODE_NOT_FOUND", "Không tìm thấy hàng hóa có mã " + code + ".");
        int detail = num(found.get(0), "detail_id");
        String label = found.get(0).get("product_name") + " · " + found.get(0).get("color") + " · " + found.get(0).get("size");
        int stock = s.lockedStock(detail);
        int open = s.units().openDefects(detail);
        if (qty > stock - open)
            throw invalid(String.format(Locale.ROOT,
                    "%s: tồn %d, đang báo lỗi %d — chỉ báo thêm được tối đa %d chiếc.",
                    label, stock, open, Math.max(0, stock - open)));
        var ids = s.units().create(detail, qty, "Báo lỗi");
        s.units().report(ids, text, desc, source, a.id());
        // Mỗi chiếc lỗi đều có các ảnh đã chụp (một câu INSERT cho mỗi ảnh)
        for (var key : keys) s.jpa().media().attachToUnits(ids, photos.url(key), photos.publicId(key), a.id());
        s.audit(a.id(), "DEFECT_REPORT", ids.get(0), trim(code + " ×" + qty + ": " + text + (desc == null ? "" : " — " + desc)));
        var items = shaped(s.jdbc().queryForList(
                s.withTierLabel(ROW) + " WHERE u.unit_id IN (" + ProductUnits.marks(ids.size()) + ") ORDER BY u.unit_id",
                ids.toArray()));
        return Map.of("code", code, "quantity", qty, "open", open + qty, "items", items);
    }

    private static final String ROW =
            """
            SELECT u.unit_id AS defect_id,u.unit_id,u.detail_id,u.defect_status AS status,
              d.barcode,u.status AS unit_status,d.color,d.size,p.product_name,p.product_id,
              TIER_LABEL AS tier_label
            FROM product_unit u
            JOIN product_detail d ON d.detail_id=u.detail_id JOIN product p ON p.product_id=d.product_id
            LEFT JOIN product_location l ON l.product_location_id=u.product_location_id
            LEFT JOIN shelf_level t ON t.shelf_level_id=l.shelf_level_id LEFT JOIN rack r ON r.rack_id=t.rack_id
            """;

    /**
     * Thêm vào mỗi dòng các trường lỗi như trước SQL_v4.1: đọc từ JSON defect_info (types, description, source,
     * reported_at, resolved_at, resolve_note, tên người báo / xử lý) và ảnh từ bảng media (photo_keys).
     */
    private List<Map<String, Object>> shaped(List<Map<String, Object>> rows) {
        var offset = s.clockOffset();
        var ids = rows.stream().map(r -> num(r, "unit_id")).toList();
        var infos = s.units().info(ids);
        var photoKeys = new HashMap<Integer, List<String>>();
        if (!ids.isEmpty())
            for (var m : s.jpa().media().findByOwnerTypeAndOwnerIdInAndDeletedAtIsNullOrderByMediaId(WarehouseMedia.UNIT_DEFECT, ids))
                photoKeys.computeIfAbsent(m.ownerId, k -> new ArrayList<>()).add(m.url.substring(m.url.lastIndexOf('/') + 1));
        var people = new HashSet<Integer>();
        for (var info : infos.values())
            for (var f : List.of("by", "resolved_by")) if (info.hasNonNull(f)) people.add(info.get(f).asInt());
        var names = names(people);
        var out = new ArrayList<Map<String, Object>>();
        for (var row : rows) {
            var m = copy(row);
            var info = infos.getOrDefault(num(row, "unit_id"), com.fasterxml.jackson.databind.node.JsonNodeFactory.instance.objectNode());
            m.put("defect_types", text(info, "types"));
            m.put("description", text(info, "note"));
            m.put("source", text(info, "source"));
            m.put("reported_at", time(text(info, "at")));
            m.put("resolved_at", time(text(info, "resolved_at")));
            m.put("resolve_note", text(info, "resolve_note"));
            m.put("reporter_name", info.hasNonNull("by") ? names.get(info.get("by").asInt()) : null);
            m.put("resolver_name", info.hasNonNull("resolved_by") ? names.get(info.get("resolved_by").asInt()) : null);
            m.put("location", row.get("tier_label"));
            m.put("photo_keys", photoKeys.getOrDefault(num(row, "unit_id"), List.of()));
            String types = text(info, "types");
            m.put("types", types == null ? List.of() : List.of(types.split(", ")));
            storeTime(m, offset, "reported_at", "resolved_at");
            out.add(m);
        }
        return out;
    }

    private static String text(ObjectNode info, String field) {
        return info.hasNonNull(field) ? info.get(field).asText() : null;
    }

    /** Họ tên của những người báo / xử lý lỗi. */
    private Map<Integer, String> names(Set<Integer> ids) {
        var names = new HashMap<Integer, String>();
        if (ids.isEmpty()) return names;
        for (var row : s.jdbc().queryForList(
                "SELECT user_id,full_name FROM `user` WHERE user_id IN (" + ProductUnits.marks(ids.size()) + ")",
                ids.toArray()))
            names.put(num(row, "user_id"), (String) row.get("full_name"));
        return names;
    }

    private Map<String, Object> one(int unitId) {
        return shaped(s.jdbc().queryForList(s.withTierLabel(ROW) + " WHERE u.unit_id=?", unitId)).get(0);
    }

    /** Danh sách chiếc lỗi theo trạng thái lỗi (mặc định đang lỗi), tìm theo mã hàng / tên sản phẩm. */
    // Chỉ đọc: chạy chung transaction nếu đã có, không tự mở transaction mới (mỗi transaction tốn thêm ~7 lượt gửi lệnh tới DB cloud)
    @Transactional(propagation = Propagation.SUPPORTS)
    public Map<String, Object> list(Account a, String status, String q) {
        policy.view(a);
        requireColumns();
        var where = new StringBuilder(" WHERE u.defect_status IS NOT NULL");
        var args = new ArrayList<Object>();
        String st = status == null || status.isBlank() ? "OPEN" : status.trim().toUpperCase(Locale.ROOT);
        if (!"ALL".equals(st)) {
            if (!STATUSES.contains(st)) throw invalid("Trạng thái không hợp lệ.");
            where.append(" AND u.defect_status=?");
            args.add(st);
        }
        if (q != null && !q.isBlank()) {
            where.append(" AND (UPPER(d.barcode) LIKE ? OR LOWER(p.product_name) LIKE ?)");
            String like = "%" + q.trim().toLowerCase(Locale.ROOT) + "%";
            args.add(like.toUpperCase(Locale.ROOT));
            args.add(like);
        }
        var rows = s.jdbc().queryForList(s.withTierLabel(ROW) + where + " ORDER BY u.unit_id DESC LIMIT 500", args.toArray());
        var counts = new LinkedHashMap<String, Long>();
        for (var row : s.jdbc().queryForList(
                "SELECT defect_status,COUNT(*) AS n FROM product_unit WHERE defect_status IS NOT NULL GROUP BY defect_status"))
            counts.put((String) row.get("defect_status"), ((Number) row.get("n")).longValue());
        return Map.of("items", shaped(rows), "counts", counts);
    }

    private ProductUnitEntity openDefect(int unitId) {
        var unit = s.jpa().units().findById(unitId).orElse(null);
        if (unit == null || unit.defectStatus == null)
            throw new ApiException(404, "NOT_FOUND", "Không tìm thấy chiếc hàng lỗi.");
        if (!"OPEN".equals(unit.defectStatus)) throw invalid("Lỗi này đã được xử lý.");
        return unit;
    }

    private String barcode(int detail) {
        return s.jpa().variants().findById(detail).map(v -> v.barcode).orElse(null);
    }

    /** "Sửa xong": chiếc lại bán được bình thường. Tồn không đổi. */
    public Map<String, Object> fix(Account a, int unitId, String note) {
        policy.view(a);
        requireColumns();
        s.lock();
        var unit = openDefect(unitId);
        s.units().fix(unitId, a.id(), trim(note));
        s.audit(a.id(), "DEFECT_FIX", unitId, barcode(unit.detailId) + (note == null || note.isBlank() ? "" : ": " + trim(note)));
        return one(unitId);
    }

    /**
     * Chủ cửa hàng "Bỏ hẳn" một chiếc lỗi: tồn giảm 1, chiếc thành Mất/hỏng, sổ kho ghi một dòng điều chỉnh.
     * Lấy ra ở kệ đang nhiều hàng nhất; không còn trên kệ thì lấy ở hàng chưa lên kệ.
     */
    public Map<String, Object> discard(Account a, int unitId, String note) {
        policy.owner(a);
        requireColumns();
        String reason = trim(note);
        if (reason == null) throw invalid("Nhập lý do bỏ chiếc hàng này.");
        s.lock();
        var unit = openDefect(unitId);
        int detail = unit.detailId;
        String code = barcode(detail);
        int stock = s.lockedStock(detail);
        // Out of stock is checked first so stock 0 is reported as such, not as an order hold.
        if (stock < 1) throw invalid("Biến thể này đã hết hàng trong kho.");
        int held = s.held(detail);
        if (stock - 1 < held)
            throw invalid("Biến thể này đang giữ " + held + " cho đơn bán, tồn chỉ còn " + stock
                    + ". Xử lý đơn trước rồi mới bỏ chiếc lỗi.");
        // Lấy chiếc lỗi ra khỏi kệ đang nhiều hàng nhất (như bán hàng); không còn trên kệ thì lấy ở hàng chưa lên kệ
        Integer location = s.takeShelves(detail, 1, stock).get(0).locationId();
        if (s.jpa().variants().take(detail, 1) != 1)
            throw invalid("Tồn vừa thay đổi, hãy tải lại.");
        var info = s.units().info(List.of(unitId)).get(unitId);
        String text = trim("Bỏ hàng lỗi " + code + " (" + (info == null ? null : text(info, "types")) + "): " + reason);
        // một chiếc chỉ bỏ được một lần (request_key "defect:<mã>")
        var m = StockAdjustmentEntity.of(detail, "ADJUSTMENT", -1, text, a.id(), "defect:" + unitId);
        m.sourceLocationId = location;
        s.jpa().movements().save(m);
        s.units().discard(unitId, text, a.id(), reason);
        s.stockAlert(detail, stock);
        s.audit(a.id(), "DEFECT_DISCARD", unitId, text);
        return one(unitId);
    }

    private static String trim(String v) {
        if (v == null || v.isBlank()) return null;
        v = v.trim();
        return v.length() > 255 ? v.substring(0, 255) : v;
    }
}
