package com.thors.module.warehouse.repository;

import com.thors.common.ApiException;
import com.thors.common.RowLocks;
import com.thors.common.StandaloneJpa;
import com.thors.module.account.entity.AuditLogEntity;
import com.thors.module.warehouse.entity.StockAdjustmentEntity;
import java.util.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * Chỗ dùng chung của các service Kho.
 *
 * <p>Ghi dữ liệu (thêm / sửa / xóa) đi qua JPA: entity ở gói {@code warehouse.entity}, repository Spring Data
 * lấy bằng {@link #jpa()}. Đọc dữ liệu và báo cáo (nhiều JOIN, tên cột trả thẳng cho giao diện) vẫn dùng
 * SQL gốc qua {@link #jdbc()}. Hai bên chạy chung một transaction và một kết nối DB.
 */
@Repository
public class WarehouseStore {
    private final JdbcTemplate db;
    private final WarehouseJpa jpa;
    private final ProductUnits units;

    @Autowired
    public WarehouseStore(JdbcTemplate db, WarehouseJpa jpa) {
        this.db = db;
        this.jpa = jpa;
        this.units = jpa == null ? new ProductUnits(db) : new ProductUnits(jpa.units(), jpa.variants(), this::dbNow);
    }

    /** Tạo tay ngoài Spring (test): tự dựng JPA trên cùng DataSource. */
    public WarehouseStore(JdbcTemplate db) {
        this(db, StandaloneJpa.bean(db.getDataSource(), WarehouseJpa.class));
    }

    /** Sổ hàng lỗi (bảng product_unit); gọi {@link ProductUnits#clampDefects} khi tồn giảm. */
    public ProductUnits units() {
        return units;
    }

    /** Đọc / báo cáo bằng SQL gốc. */
    public JdbcTemplate jdbc() {
        return db;
    }

    /** Ghi dữ liệu qua JPA. */
    public WarehouseJpa jpa() {
        return jpa;
    }

    /**
     * Sau khi {@code save()} một dòng mới: ghi xuống DB và đọc lại, để các cột DB tự điền (ngày tạo, giá trị
     * mặc định) có trong entity trả về.
     */
    public <T> T added(T entity) {
        jpa.em().flush();
        jpa.em().refresh(entity);
        return entity;
    }

    /** SQL_v4 luôn có cột shelf_level.level_name (giữ hàm cho nơi gọi cũ). */
    public boolean tierNamesReady() {
        return true;
    }

    /**
     * SQL nhãn của một tầng: tên tầng chủ cửa hàng đặt, nếu chưa đặt thì mã kệ + số tầng (vd A2).
     * {@code rack}/{@code tier} là bí danh bảng rack / shelf_level trong câu SQL. NULL khi không có tầng.
     */
    public String tierLabel(String rack, String tier) {
        String plain = "CONCAT(" + rack + ".rack_code," + tier + ".level_number)";
        return "COALESCE(NULLIF(TRIM(" + tier + ".level_name),'')," + plain + ")";
    }

    /** Thay {@code TIER_LABEL} trong câu SQL bằng nhãn tầng của bí danh r (rack) / t (shelf_level). */
    public String withTierLabel(String sql) {
        return sql.replace("TIER_LABEL", tierLabel("r", "t"));
    }

    /**
     * Danh mục {@code id} cùng mọi danh mục con, cháu của nó, để lọc theo danh mục cha thì ra cả hàng của
     * nhánh con (giống bộ lọc danh mục trang khách). {@code null} khi không lọc theo danh mục.
     */
    public Set<Integer> categoryBranch(Integer id) {
        if (id == null) return null;
        var branch = new HashSet<Integer>();
        branch.add(id);
        List<Map<String, Object>> links;
        try {
            links = db.queryForList("SELECT category_id,parent_id FROM category WHERE parent_id IS NOT NULL");
        } catch (org.springframework.dao.DataAccessException e) {
            return branch; // DB chưa chạy migration 2026-11-10_category_hierarchy.sql: chưa có danh mục con
        }
        for (boolean grew = true; grew; ) {
            grew = false;
            for (var l : links)
                if (branch.contains(num(l, "parent_id")) && branch.add(num(l, "category_id"))) grew = true;
        }
        return branch;
    }

    /** Hàng có danh mục thuộc nhánh {@link #categoryBranch} không ({@code branch == null}: không lọc). */
    public static boolean inCategoryBranch(Set<Integer> branch, Map<String, Object> row) {
        return branch == null || (row.get("category_id") != null && branch.contains(num(row, "category_id")));
    }

    /** Danh mục cho ô lọc dạng cây ở trang kho: category_id, category_name, parent_id (nếu DB đã có cột). */
    public List<Map<String, Object>> categoryOptions() {
        try {
            return db.queryForList("SELECT category_id,category_name,parent_id FROM category ORDER BY category_name");
        } catch (org.springframework.dao.DataAccessException e) {
            return db.queryForList("SELECT category_id,category_name FROM category ORDER BY category_name");
        }
    }

    public Map<String, Object> one(String sql, Object... args) {
        var rows = db.queryForList(sql, args);
        if (rows.isEmpty()) throw new ApiException(404, "NOT_FOUND", "Không tìm thấy dữ liệu kho.");
        return rows.get(0);
    }

    public long count(String sql, Object... args) {
        return db.queryForObject(sql, Long.class, args);
    }

    /**
     * A single warehouse: serialize mutations on one existing row (lock.warehouse in website_setting, see
     * {@link RowLocks}). All mutations call this inside their transaction before reading mutable stock. No
     * lock table or JVM-local lock; works across app instances.
     */
    public void lock() {
        RowLocks.lock(db, RowLocks.WAREHOUSE);
    }

    /** Giờ hiện tại theo đồng hồ DB (như CURRENT_TIMESTAMP), cho cột bắt buộc phải có giá trị khi thêm dòng. */
    public java.time.LocalDateTime dbNow() {
        return time(db.queryForObject("SELECT CURRENT_TIMESTAMP", Object.class));
    }

    /** Supplier of a document: its own name, else its source's, else the source's source (order). */
    public String supplierName(int doc) {
        var row =
                one(
                        """
                SELECT COALESCE(r.manufacturer_name,p.manufacturer_name,g.manufacturer_name) AS name
                FROM stock_receipt r LEFT JOIN stock_receipt p ON p.receipt_id=r.source_receipt_id
                LEFT JOIN stock_receipt g ON g.receipt_id=p.source_receipt_id WHERE r.receipt_id=?
                """,
                        doc);
        return row.get("name") == null ? null : row.get("name").toString().trim();
    }

    /** One stock_adjustment row linked to a document line (and optionally a source location). */
    public void movement(
            int actor, int detail, int change, String type, int item, Integer source, String key, String reason) {
        var m = StockAdjustmentEntity.of(detail, type, change, reason, actor, key);
        m.receiptItemId = item;
        m.sourceLocationId = source;
        jpa.movements().save(m);
    }

    /** Khu vực (rack.zone) của khu "Cửa hàng": hàng đang bày bán ngoài cửa hàng. */
    public static final String SHOP_ZONE = "Cửa hàng";

    /**
     * Quantity held for customer orders. A hold is order_item.reserved_quantity: set when an online
     * order is placed, set back to 0 in the same transaction that ships (deducts) or releases it.
     */
    public int held(int detail) {
        return (int) count("SELECT COALESCE(SUM(reserved_quantity),0) FROM order_item WHERE detail_id=?", detail);
    }

    /**
     * Sale stock-out shared by in-store sales and online order confirmation. Caller holds {@link
     * #lock()}. Allowed only up to stock minus what other orders hold ({@code ownHeld} is the part
     * held by this order line, consumed here). Goods are taken from the fullest shelf first, then the
     * next ones, and only then from goods not on a shelf yet (one ORDER_OUT row per source, linked to the
     * order line), so total = on shelves + not on a shelf stays true. Returns the rows written.
     */
    public List<Map<String, Object>> sell(
            int actor, int detail, int qty, int ownHeld, int orderItem, String key, String reason) {
        int stock = lockedStock(detail);
        int others = held(detail) - ownHeld;
        if (qty > stock - others)
            throw invalid(
                    String.format(
                            "Biến thể #%d không đủ hàng có thể bán: tồn %d, đang giữ cho đơn khác %d, cần %d.",
                            detail, stock, Math.max(0, others), qty));
        var taken = take(actor, detail, qty, stock, orderItem, key, reason);
        if (jpa.variants().take(detail, qty) != 1)
            throw invalid("Biến thể #" + detail + ": tồn vừa thay đổi, hãy tải lại.");
        stockAlert(detail, stock);
        units.clampDefects(detail, "SOLD", reason);
        return taken;
    }

    /**
     * Ledger for a sale whose stock_quantity was already reduced by code outside the warehouse (the
     * Facebook order screen deducts on creation without a ledger row). Writes the same ORDER_OUT rows
     * and takes the same locations as {@link #sell}, but does not touch stock_quantity again. Caller
     * holds {@link #lock()}.
     */
    public void recordSold(int actor, int detail, int qty, int orderItem, String key, String reason) {
        take(actor, detail, qty, lockedStock(detail) + qty, orderItem, key, reason);
        units.clampDefects(detail, "SOLD", reason);
    }

    /** Tồn của biến thể, khóa dòng tới hết transaction; 404 khi không có biến thể. */
    public int lockedStock(int detail) {
        return jpa.variants()
                .lockStock(detail)
                .orElseThrow(() -> new ApiException(404, "NOT_FOUND", "Không tìm thấy dữ liệu kho."));
    }

    /** Một phần hàng lấy ra khỏi kho: từ kệ {@code locationId}, hoặc từ phần chưa lên kệ (null). */
    public record Taken(Integer locationId, int quantity) {}

    /**
     * Lấy {@code qty} chiếc của một màu/size ra khỏi kệ: kệ đang nhiều hàng nhất trước, chưa đủ thì kệ kế tiếp; phần
     * còn lại lấy ở hàng chưa lên kệ (hàng khách trả về chờ xếp). Trừ luôn số ở từng kệ. Kho không biết khách lấy ở
     * kệ nào nên số theo kệ là số ước tính, kiểm kê sẽ chỉnh lại. Người gọi đã khóa dòng tồn của màu/size và tự trừ
     * tổng tồn. {@code stockBefore} = tổng tồn trước khi lấy.
     */
    public List<Taken> takeShelves(int detail, int qty, int stockBefore) {
        return takeShelves(detail, qty, stockBefore, false);
    }

    /**
     * Như {@link #takeShelves(int, int, int)}; {@code storeFirst} (bán tại quầy) thì lấy ở khu "Cửa hàng" trước rồi
     * mới tới các kệ trong kho.
     */
    public List<Taken> takeShelves(int detail, int qty, int stockBefore, boolean storeFirst) {
        var taken = new ArrayList<Taken>();
        int left = qty;
        long onShelves = 0;
        var shelves = new ArrayList<>(jpa.locations().lockStocked(detail));
        if (storeFirst) {
            var store = new HashSet<Integer>(db.queryForList(
                    "SELECT l.product_location_id FROM product_location l JOIN shelf_level t ON t.shelf_level_id=l.shelf_level_id"
                            + " JOIN rack r ON r.rack_id=t.rack_id WHERE l.detail_id=? AND r.zone=?",
                    Integer.class, detail, SHOP_ZONE));
            // sort ổn định: giữ thứ tự "nhiều hàng trước" trong từng nhóm
            shelves.sort(Comparator.comparing((Object[] row) -> !store.contains(((Number) row[0]).intValue())));
        }
        for (var row : shelves) onShelves += ((Number) row[1]).longValue();
        for (var row : shelves) {
            if (left == 0) break;
            int location = ((Number) row[0]).intValue(), here = ((Number) row[1]).intValue();
            int n = Math.min(left, here);
            if (jpa.locations().change(location, -n) != 1)
                throw invalid("Số hàng ở kệ vừa thay đổi, hãy tải lại.");
            taken.add(new Taken(location, n));
            left -= n;
        }
        if (left > 0) {
            long unshelved = Math.max(0, stockBefore - onShelves);
            if (left > unshelved)
                throw invalid("Biến thể #" + detail + ": tồn không đủ để lấy " + qty + " chiếc.");
            taken.add(new Taken(null, left));
        }
        return taken;
    }

    /**
     * Bán hàng: lấy ở kệ (kệ nhiều hàng nhất trước, xem {@link #takeShelves}), mỗi nguồn một dòng ORDER_OUT gắn với
     * dòng đơn. {@code stock} = tổng tồn trước khi bán.
     */
    private List<Map<String, Object>> take(
            int actor, int detail, int qty, int stock, int orderItem, String key, String reason) {
        var rows = new ArrayList<Map<String, Object>>();
        // Bán tại quầy (POS_OUT) thì khách lấy hàng đang bày ở cửa hàng
        for (var t : takeShelves(detail, qty, stock, key.startsWith("POS_OUT:"))) {
            saleRow(actor, detail, -t.quantity(), orderItem, t.locationId(),
                    key + ":" + (t.locationId() == null ? "unplaced" : t.locationId()), reason);
            rows.add(Map.of("location_id", t.locationId() == null ? 0 : t.locationId(), "quantity", t.quantity()));
        }
        return rows;
    }

    private void saleRow(int actor, int detail, int change, int orderItem, Integer source, String key, String reason) {
        var m = StockAdjustmentEntity.of(detail, "ORDER_OUT", change, reason, actor, key);
        m.orderItemId = orderItem;
        m.sourceLocationId = source;
        jpa.movements().save(m);
    }

    /** Business days and displayed times are Vietnamese time. */
    public static final java.time.ZoneId STORE_ZONE = java.time.ZoneId.of("Asia/Ho_Chi_Minh");

    public static java.time.LocalDateTime time(Object v) {
        if (v == null) return null;
        if (v instanceof java.time.LocalDateTime t) return t;
        if (v instanceof java.sql.Timestamp t) return t.toLocalDateTime();
        if (v instanceof java.time.OffsetDateTime t) return t.toLocalDateTime();
        return java.time.LocalDateTime.parse(v.toString().replace(' ', 'T'));
    }

    /**
     * Timestamps are written by the database clock (CURRENT_TIMESTAMP, UTC on the shared MySQL).
     * database time − offset = store time; store day + offset = database time.
     */
    public java.time.Duration clockOffset() {
        // Độ lệch giờ (làm tròn 15 phút) gần như không đổi: nhớ 10 phút để khỏi hỏi DB ở mỗi request
        long nowMs = System.currentTimeMillis();
        var cached = offsetCache;
        if (cached != null && nowMs - offsetCachedAt < 600_000) return cached;
        var dbNow = time(db.queryForObject("SELECT LOCALTIMESTAMP", Object.class));
        long minutes = java.time.Duration.between(java.time.LocalDateTime.now(STORE_ZONE), dbNow).toMinutes();
        var offset = java.time.Duration.ofMinutes(Math.round(minutes / 15.0) * 15);
        offsetCache = offset;
        offsetCachedAt = nowMs;
        return offset;
    }

    private volatile java.time.Duration offsetCache;
    private volatile long offsetCachedAt;

    /** Rewrites the given timestamp fields of a row from database time to store (Vietnam) time. */
    public static void storeTime(Map<String, Object> row, java.time.Duration offset, String... fields) {
        for (var f : fields) if (row.get(f) != null) row.put(f, time(row.get(f)).minus(offset));
    }

    /** One notification for every active Owner (the bell in the header): one row per owner. */
    public void notifyOwners(String entityType, int entity, String title, String message, String type) {
        jpa.notices().toOwners(title.length() > 200 ? title.substring(0, 200) : title, message, type, entityType, entity);
    }

    /**
     * Call after stock of a variant went down from {@code before}. Notifies the Owner once when it
     * runs out (0) or first drops to its minimum stock; replaces the warning panel on the inventory page.
     */
    public void stockAlert(int detail, int before) {
        var v =
                one(
                        "SELECT d.stock_quantity,d.min_stock_quantity,d.color,d.size,p.product_name FROM product_detail d"
                                + " JOIN product p ON p.product_id=d.product_id WHERE d.detail_id=?",
                        detail);
        int after = num(v, "stock_quantity");
        if (after >= before) return;
        String name = v.get("product_name") + " · " + v.get("color") + " · " + v.get("size");
        Integer min = v.get("min_stock_quantity") == null ? null : num(v, "min_stock_quantity");
        if (after == 0)
            notifyOwners("product_detail", detail, "Hết hàng: " + name, name + " đã hết hàng trong kho.", "STOCK_OUT");
        else if (min != null && before > min && after <= min)
            notifyOwners(
                    "product_detail",
                    detail,
                    "Sắp hết hàng: " + name,
                    name + " chỉ còn " + after + " sản phẩm (ngưỡng tối thiểu " + min + ").",
                    "STOCK_LOW");
    }

    /** Runs a query that needs database/migrations/2026-11-06_inventory.sql; explains instead of a 500. */
    public <T> T migrated(java.util.function.Supplier<T> action) {
        try {
            return action.get();
        } catch (org.springframework.jdbc.BadSqlGrammarException e) {
            String m = String.valueOf(e.getMostSpecificCause().getMessage()).toLowerCase(Locale.ROOT);
            if (m.contains("scanned_quantity") || m.contains("expected_quantity") || m.contains("receive_note"))
                throw new ApiException(
                        503,
                        "MIGRATION_REQUIRED",
                        "Database chưa có phần kiểm hàng bằng quét. Cần chạy database/migrations/2026-11-15_receipt_scan_check.sql.");
            if (m.contains("product_unit"))
                throw new ApiException(
                        503,
                        "MIGRATION_REQUIRED",
                        "Database chưa có bảng hàng lỗi. Cần chạy database/migrations/2026-11-16_product_unit.sql.");
            if (m.contains("level_name"))
                throw new ApiException(
                        503,
                        "MIGRATION_REQUIRED",
                        "Database chưa có cột tên tầng. Cần chạy database/migrations/2026-12-08_shelf_level_name.sql.");
            if (m.contains("min_stock_quantity") || m.contains("stock_count"))
                throw new ApiException(
                        503,
                        "MIGRATION_REQUIRED",
                        "Database chưa có phần tồn kho mới. Cần chạy database/migrations/2026-11-06_inventory.sql.");
            throw e;
        }
    }

    public void audit(int actor, String action, int id, String detail) {
        jpa.logs().save(AuditLogEntity.of(actor, action, "warehouse", id, detail));
    }

    /** Số đọc từ dòng SQL (hoặc số thực đã tính) thành BigDecimal cho cột decimal. */
    public static java.math.BigDecimal decimal(Object value) {
        if (value == null) return null;
        if (value instanceof java.math.BigDecimal d) return d;
        return new java.math.BigDecimal(value.toString());
    }

    public static int num(Map<String, Object> row, String field) {
        Object value = row.get(field);
        return value instanceof Boolean b ? (b ? 1 : 0) : ((Number) value).intValue();
    }

    /** Mutable copy that keeps JDBC's case-insensitive column names. */
    public static Map<String, Object> copy(Map<String, Object> source) {
        var map = new org.springframework.util.LinkedCaseInsensitiveMap<Object>();
        map.putAll(source);
        return map;
    }

    public static boolean is(Map<String, Object> row, String field, String value) {
        return value.equals(row.get(field));
    }

    public static ApiException invalid(String message) {
        return new ApiException(409, "WAREHOUSE_CONFLICT", message);
    }
}
