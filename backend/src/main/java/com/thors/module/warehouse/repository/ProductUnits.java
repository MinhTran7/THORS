package com.thors.module.warehouse.repository;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.thors.module.warehouse.entity.ProductUnitEntity;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.function.Supplier;
import org.springframework.data.domain.PageRequest;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Sổ hàng lỗi, dùng lại bảng product_unit.
 *
 * <p>Kho dùng MÃ CHUNG cho mỗi biến thể (product_detail.barcode): nhập N chiếc thì in N tem giống nhau,
 * mọi thao tác kho tính theo số lượng. Không còn serial từng chiếc. Bảng product_unit chỉ còn để ghi
 * hàng lỗi: báo N chiếc lỗi = thêm N dòng có defect_status='OPEN'. Cột serial_code của các dòng này là mã
 * nội bộ (không in tem, không quét). Các dòng serial cũ không lỗi (defect_status NULL) không còn được đọc.
 *
 * <p>Nội dung lỗi nằm trong cột JSON defect_info (SQL_v4.1, thay các cột defect_* cũ):
 * {"types","note","source","by","at","resolved_by","resolved_at","resolve_note"}. JSON được dựng bằng Java
 * (không dùng hàm JSON riêng của MySQL); các mốc giờ lấy theo đồng hồ DB như trước.
 *
 * <p>Số chiếc đang lỗi của một biến thể không bao giờ vượt tồn: khi tồn giảm (bán, kiểm kê thiếu...) mà
 * số lỗi đang mở lớn hơn tồn, phần dư được đóng ({@link #clampDefects}). Trả NCC đóng lỗi trước
 * ({@link #closeDefects}), vì hàng lỗi được trả trước.
 */
public final class ProductUnits {
    public static final String IN_STOCK = "IN_STOCK",
            SOLD = "SOLD",
            RETURNED_SUPPLIER = "RETURNED_SUPPLIER",
            LOST = "LOST";

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final DateTimeFormatter AT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    /** Chỉ dùng khi tạo kiểu chỉ đọc ({@link #ProductUnits(JdbcTemplate)}). */
    private final JdbcTemplate db;
    private final ProductUnitRepository units;
    private final WarehouseVariantRepository variants;
    /** Giờ hiện tại theo đồng hồ DB. */
    private final Supplier<LocalDateTime> clock;

    /**
     * Bản đầy đủ (đọc + ghi hàng lỗi) dùng trong ứng dụng.
     *
     * @param units    repository bảng product_unit
     * @param variants repository màu/size
     * @param clock    giờ hiện tại theo đồng hồ DB
     */
    public ProductUnits(
            ProductUnitRepository units, WarehouseVariantRepository variants, Supplier<LocalDateTime> clock) {
        this.db = null;
        this.units = units;
        this.variants = variants;
        this.clock = clock;
    }

    /** Chỉ đọc số chiếc lỗi bằng SQL (vd quầy bán hỏi số chiếc lỗi trong test); không ghi được hàng lỗi. */
    public ProductUnits(JdbcTemplate db) {
        this.db = db;
        this.units = null;
        this.variants = null;
        this.clock = null;
    }

    /** Repository để ghi hàng lỗi; bản chỉ đọc (tạo bằng JdbcTemplate) thì báo lỗi. */
    private ProductUnitRepository writer() {
        if (units == null) throw new IllegalStateException("ProductUnits tạo kiểu chỉ đọc nên không ghi được hàng lỗi.");
        return units;
    }

    /** Mã nội bộ của một dòng hàng lỗi: TH + 6 số mã biến thể + "-" + số thứ tự 4 số (không in tem). */
    static String internalCode(int detail, int seq) {
        return String.format(Locale.ROOT, "TH%06d-%04d", detail, seq);
    }

    /** SQL_v4.1 luôn có bảng product_unit (giữ hàm cho nơi gọi cũ). */
    public boolean ready() {
        return true;
    }

    /** SQL_v4.1 luôn có cột lỗi (defect_status, defect_info) (giữ hàm cho nơi gọi cũ). */
    public boolean defectsReady() {
        return true;
    }

    /** Số chiếc đang báo lỗi (chưa xử lý) của một biến thể. */
    public int openDefects(int detail) {
        if (units == null) {
            Integer n = db.queryForObject(
                    "SELECT COUNT(*) FROM product_unit WHERE detail_id=? AND defect_status='OPEN'", Integer.class, detail);
            return n == null ? 0 : n;
        }
        return (int) units.countByDetailIdAndDefectStatus(detail, "OPEN");
    }

    /** Thêm {@code count} dòng hàng lỗi (đang trong kho) cho biến thể; trả về unit_id theo thứ tự. */
    public List<Integer> create(int detail, int count, String note) {
        if (count <= 0) return List.of();
        var repo = writer();
        int next = repo.maxSeq(detail) + 1;
        var rows = new ArrayList<ProductUnitEntity>(count);
        for (int i = 0; i < count; i++) {
            var unit = new ProductUnitEntity();
            unit.detailId = detail;
            unit.seq = next + i;
            unit.serialCode = internalCode(detail, next + i);
            unit.status = IN_STOCK;
            unit.note = note;
            rows.add(unit);
        }
        // Lúc nhập = created_at do DB điền (SQL_v4.1 bỏ cột in_at)
        return repo.saveAll(rows).stream().map(u -> u.unitId).sorted().toList();
    }

    /** Báo lỗi các chiếc {@code ids}: một nội dung lỗi chung, giờ báo theo đồng hồ DB. */
    public void report(Collection<Integer> ids, String types, String note, String source, int by) {
        var info = JSON.createObjectNode();
        info.put("types", types);
        info.put("note", note);
        info.put("source", source);
        info.put("by", by);
        info.put("at", now());
        writer().report(ids, text(info));
    }

    /** "Sửa xong" một chiếc đang lỗi; trả số dòng đổi (0 = lỗi đã được xử lý trước đó). */
    public int fix(int id, int by, String note) {
        return writer().fix(id, resolved(id, by, note));
    }

    /** "Bỏ hẳn" một chiếc lỗi: thành Mất/hỏng. */
    public void discard(int id, String text, int by, String reason) {
        writer().discard(id, text, resolved(id, by, reason));
    }

    /**
     * Đóng tối đa {@code count} lỗi đang mở của biến thể (lỗi báo sớm nhất trước), theo cách hàng rời kho:
     * RETURNED (trả NCC), SOLD (bán), DISCARDED (mất / kiểm kê thiếu). Trả về số lỗi đã đóng.
     */
    public int closeDefects(int detail, int count, String defectStatus, String note) {
        if (count <= 0) return 0;
        var repo = writer();
        var ids = repo.openIds(detail, PageRequest.of(0, count));
        if (ids.isEmpty()) return 0;
        String status = switch (defectStatus) {
            case "RETURNED" -> RETURNED_SUPPLIER;
            case "SOLD" -> SOLD;
            default -> LOST;
        };
        String text = note == null ? null : note.length() > 255 ? note.substring(0, 255) : note;
        String at = now();
        // Các chiếc cùng một lần báo lỗi có cùng nội dung: gom lại, mỗi nhóm một câu UPDATE.
        var groups = new LinkedHashMap<String, List<Integer>>();
        for (var row : repo.info(ids)) {
            var info = parse(row.getDefectInfo());
            info.put("resolved_at", at);
            info.put("resolve_note", text);
            groups.computeIfAbsent(text(info), k -> new ArrayList<>()).add(row.getUnitId());
        }
        for (var g : groups.entrySet()) repo.close(g.getValue(), status, defectStatus, g.getKey());
        return ids.size();
    }

    /** Sau khi tồn giảm: số lỗi đang mở không được vượt tồn, phần dư đóng theo {@code defectStatus}. */
    public void clampDefects(int detail, String defectStatus, String note) {
        var stock = variants.stockOf(detail);
        if (stock.isEmpty()) return;
        int extra = openDefects(detail) - Math.max(0, stock.get());
        closeDefects(detail, extra, defectStatus, note);
    }

    /** Nội dung lỗi của các chiếc (unit_id → JSON đã đọc); chiếc không có nội dung lỗi thì không có trong kết quả. */
    public Map<Integer, ObjectNode> info(Collection<Integer> ids) {
        var result = new HashMap<Integer, ObjectNode>();
        if (ids.isEmpty()) return result;
        for (var row : writer().info(ids))
            if (row.getDefectInfo() != null) result.put(row.getUnitId(), parse(row.getDefectInfo()));
        return result;
    }

    /** Mọi tên lỗi đã từng ghi (types cách nhau ", "). */
    public Set<String> usedTypes() {
        var used = new TreeSet<String>(String.CASE_INSENSITIVE_ORDER);
        for (var raw : writer().distinctInfo()) {
            String types = parse(raw).path("types").asText("");
            if (!types.isEmpty()) used.addAll(Arrays.asList(types.split(", ")));
        }
        return used;
    }

    /**
     * Thêm thông tin xử lý xong (người xử lý, lúc xử lý, ghi chú) vào defect_info của một dòng hàng lỗi.
     *
     * @param id   id dòng hàng lỗi
     * @param by   id người xử lý
     * @param note ghi chú
     * @return defect_info mới dạng JSON
     */
    private String resolved(int id, int by, String note) {
        var rows = writer().info(List.of(id));
        var info = rows.isEmpty() ? JSON.createObjectNode() : parse(rows.get(0).getDefectInfo());
        info.put("resolved_by", by);
        info.put("resolved_at", now());
        info.put("resolve_note", note);
        return text(info);
    }

    /** Giờ hiện tại theo đồng hồ DB, dạng chuỗi. */
    private String now() {
        return clock.get().format(AT);
    }

    /**
     * Đọc cột defect_info (JSON); rỗng thì trả đối tượng JSON rỗng.
     *
     * @throws IllegalStateException nếu không phải JSON hợp lệ
     */
    static ObjectNode parse(String json) {
        if (json == null || json.isBlank()) return JSON.createObjectNode();
        try {
            return (ObjectNode) JSON.readTree(json);
        } catch (JsonProcessingException | ClassCastException e) {
            throw new IllegalStateException("Cột product_unit.defect_info không phải JSON hợp lệ.", e);
        }
    }

    /** Ghi đối tượng JSON thành chuỗi. */
    private static String text(ObjectNode info) {
        try {
            return JSON.writeValueAsString(info);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Chuỗi n dấu hỏi cách nhau dấu phẩy, cho mệnh đề SQL IN (?,?,...). */
    public static String marks(int n) {
        return String.join(",", Collections.nCopies(n, "?"));
    }

    /** Nối hai danh sách tham số SQL thành một mảng. */
    public static Object[] concat(Object[] head, List<?> tail) {
        var all = new ArrayList<Object>(Arrays.asList(head));
        all.addAll(tail);
        return all.toArray();
    }
}
