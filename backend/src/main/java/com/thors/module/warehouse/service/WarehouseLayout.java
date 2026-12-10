package com.thors.module.warehouse.service;

import com.thors.module.warehouse.repository.WarehouseStore;
import com.thors.module.warehouse.util.RackGeometry;

import static com.thors.module.warehouse.repository.WarehouseStore.*;

import com.thors.common.ApiException;
import com.thors.module.account.entity.Account;
import com.thors.module.warehouse.entity.ProductLocationEntity;
import com.thors.module.warehouse.entity.RackEntity;
import com.thors.module.warehouse.entity.ShelfLevelEntity;
import com.thors.module.warehouse.entity.StockAdjustmentEntity;
import com.thors.module.warehouse.entity.WarehouseMedia;
import com.thors.module.warehouse.entity.WarehouseNotice;
import com.thors.module.warehouse.dto.WarehouseRequests;
import com.thors.module.warehouse.dto.WarehouseRequests.*;
import java.math.BigDecimal;
import java.util.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional(isolation = Isolation.READ_COMMITTED)
public class WarehouseLayout {
    private final WarehouseStore s;
    private final WarehousePolicy policy;
    private final WarehousePhotos photos;

    public WarehouseLayout(
            WarehouseStore s,
            WarehousePolicy policy,
            WarehousePhotos photos) {
        this.s = s;
        this.policy = policy;
        this.photos = photos;
    }

    // Chỉ đọc: chạy chung transaction nếu đã có, không tự mở transaction mới (mỗi transaction tốn thêm ~7 lượt gửi lệnh tới DB cloud)
    @Transactional(propagation = Propagation.SUPPORTS)
    public Map<String, Object> snapshot(Account a) {
        policy.view(a);

        var variants = s.jdbc().queryForList("""
SELECT d.detail_id,d.product_id,d.barcode,d.color,d.size,d.stock_quantity,d.status,p.product_name,
  COALESCE(l.assigned,0) AS assigned_quantity,GREATEST(0,d.stock_quantity-COALESCE(l.assigned,0)) AS unassigned_quantity
FROM product_detail d JOIN product p ON p.product_id=d.product_id
LEFT JOIN (SELECT detail_id,SUM(quantity) AS assigned FROM product_location WHERE quantity>0 GROUP BY detail_id) l ON l.detail_id=d.detail_id
WHERE d.status<>'DELETED'
ORDER BY p.product_name,d.color,d.size
""");

        // (SQL_v4 không còn trạng thái "Tạm khóa" BLOCKED: ràng buộc ck_shelf_level_2 chặn, nên không cần đổi lại.)
        var tiers = tierRows();

        var racks = RackGeometry.normalize(rackRows(live(s.jpa().racks().findAllByOrderByRackCode())), tiers);

        // Vị trí trên tầng đã xóa (chỉ còn để giữ lịch sử, số lượng 0) không hiện trên sơ đồ
        var liveTiers = new HashSet<Object>();
        for (var t : tiers) liveTiers.add(t.get("shelf_level_id"));
        var locations = s.jpa().locations().findAllByOrderByProductLocationId().stream()
                .map(ProductLocationEntity::row)
                .filter(l -> liveTiers.contains(l.get("shelf_level_id")))
                .toList();
        // Ảnh vị trí nằm trong bảng media (owner_type LOCATION); giao diện vẫn nhận danh sách "images" riêng như cũ.
        var images = s.jpa().media().findByOwnerTypeAndDeletedAtIsNullOrderByMediaId(WarehouseMedia.LOCATION).stream()
                .map(WarehouseLayout::imageRow)
                .toList();

        return Map.of(
                "variants", variants,
                "racks", racks,
                "tiers", tiers,
                "locations", locations,
                "images", images);
    }

    // ===== Ảnh thực tế tại vị trí: bảng media, owner_type LOCATION, owner_id = product_location_id =====

    /** Mỗi vị trí tối đa 8 ảnh. */
    private static final int MAX_IMAGES = 8;

    /** Ảnh theo dạng giao diện dùng; mã ảnh (product_location_image_id) = media_id, nút "giữ ảnh" gửi lại mã này. */
    private static Map<String, Object> imageRow(WarehouseMedia m) {
        var row = new LinkedHashMap<String, Object>();
        row.put("product_location_image_id", m.mediaId);
        row.put("product_location_id", m.ownerId);
        row.put("image_url", m.url);
        row.put("cloud_public_id", m.cloudPublicId);
        return row;
    }

    private List<WarehouseMedia> storedImages(int location) {
        return s.jpa().media().findByOwnerTypeAndOwnerIdAndDeletedAtIsNullOrderByMediaId(WarehouseMedia.LOCATION, location);
    }

    /**
     * Tầng đang dùng của các kệ đang dùng, dạng {@code SELECT * FROM shelf_level} trước SQL_v4.1 (có is_active),
     * theo kệ, tầng cao trước. Tầng/kệ đã xóa nhưng còn giữ để đọc lịch sử (status INACTIVE / is_active 0) bị bỏ qua.
     */
    private List<Map<String, Object>> tierRows() {
        var racks = new HashSet<Integer>();
        for (var r : live(s.jpa().racks().findAll())) racks.add(r.rackId);
        return s.jpa().tiers().findAllByOrderByRackIdAscLevelNumberDesc().stream()
                .filter(t -> t.active() && racks.contains(t.rackId))
                .map(ShelfLevelEntity::row)
                .toList();
    }

    /** Chỉ kệ đang dùng (is_active = 1); kệ đã xóa nhưng còn giữ để đọc lịch sử thì bỏ qua. */
    private static List<RackEntity> live(List<RackEntity> racks) {
        return racks.stream().filter(r -> Objects.equals(r.isActive, 1)).toList();
    }

    /** Kệ đang dùng; kệ đã xóa coi như không còn. */
    private RackEntity liveRack(int id) {
        var r = rack(id);
        if (!Objects.equals(r.isActive, 1)) throw notFound();
        return r;
    }

    private static List<Map<String, Object>> rackRows(List<RackEntity> racks) {
        return racks.stream().map(RackEntity::row).toList();
    }

    private RackEntity rack(int id) {
        return s.jpa().racks().findById(id).orElseThrow(WarehouseLayout::notFound);
    }

    private static ApiException notFound() {
        return new ApiException(404, "NOT_FOUND", "Không tìm thấy dữ liệu kho.");
    }

    public Map<String, Object> saveRack(
            Account a,
            Integer id,
            Rack r) {
        policy.owner(a);
        s.lock();

        if (s.jpa().racks().countSameCode(r.code().trim(), id == null ? 0 : id) > 0) {
            throw invalid(
                    "Mã kệ " + r.code().trim()
                            + " đã tồn tại. Hãy chọn mã khác hoặc sửa kệ hiện có.");
        }

        normalizeStored(a);

        var candidate = new LinkedHashMap<String, Object>();
        candidate.put("rack_id", id == null ? -1 : id);
        candidate.put("rack_code", r.code());
        candidate.put("coordinate_x", r.x());
        candidate.put("coordinate_y", r.y());

        RackGeometry.requireFree(candidate, rackRows(live(s.jpa().racks().findAll())), tierRows());

        if (id != null) {
            liveRack(id);

            if (!r.active()
                    && s.count(
                    "SELECT COALESCE(SUM(p.quantity),0) FROM product_location p "
                            + "JOIN shelf_level l ON l.shelf_level_id=p.shelf_level_id "
                            + "WHERE l.rack_id=?",
                    id) > 0) {
                throw invalid(
                        "Chỉ được ẩn kệ khi đã chuyển hết hàng ra ngoài.");
            }

            s.jpa().racks().update(id, r.code().trim(), r.zone(), r.x(), r.y(), r.active() ? 1 : 0);
        } else {
            var rack = new RackEntity();
            rack.rackCode = r.code().trim();
            rack.zone = r.zone();
            rack.coordinateX = r.x();
            rack.coordinateY = r.y();
            rack.isActive = r.active() ? 1 : 0;
            id = s.jpa().racks().save(rack).rackId;
        }

        s.audit(a.id(), "RACK_SAVE", id, r.code());
        return rack(id).row();
    }

    public Map<String, Object> saveRelativeRack(
            Account a,
            Integer id,
            RelativeRack r) {
        policy.owner(a);
        s.lock();
        normalizeStored(a);

        var racks = rackRows(live(s.jpa().racks().findAllByOrderByRackId()));
        var tiers = tierRows();

        var current = id == null
                ? null
                : liveRack(id).row();

        var others = racks.stream()
                .filter(v -> id == null || num(v, "rack_id") != id)
                .toList();

        double x;
        double y;

        if (r.direction().equals("KEEP")) {
            if (current == null) {
                throw invalid("Kệ mới cần chọn vị trí đặt.");
            }

            x = ((Number) current.get("coordinate_x")).doubleValue();
            y = ((Number) current.get("coordinate_y")).doubleValue();
        } else if (r.direction().equals("FIRST")) {
            if (!others.isEmpty()) {
                throw invalid(
                        "Kho đã có kệ. Hãy chọn kệ làm mốc và hướng đặt.");
            }

            x = 40;
            y = 40;
        } else {
            var ref = others.stream()
                    .filter(v ->
                            r.referenceRackId() != null
                                    && num(v, "rack_id") == r.referenceRackId())
                    .findFirst()
                    .orElseThrow(() ->
                            invalid("Hãy chọn kệ làm mốc khác kệ đang sửa."));

            var b = RackGeometry.box(ref, tiers);

            double height = current == null
                    ? RackGeometry.height(0)
                    : RackGeometry.box(current, tiers).height();

            x = b.x();
            y = b.y();

            switch (r.direction()) {
                case "RIGHT" ->
                        x += RackGeometry.WIDTH + RackGeometry.GAP;
                case "LEFT" ->
                        x -= RackGeometry.WIDTH + RackGeometry.GAP;
                case "BELOW" ->
                        y += b.height() + RackGeometry.GAP;
                case "ABOVE" ->
                        y -= height + RackGeometry.GAP;
                default ->
                        throw invalid("Hướng đặt kệ không hợp lệ.");
            }
        }

        double dx = Math.max(0, 40 - x);
        double dy = Math.max(0, 40 - y);

        if (r.direction().equals("KEEP")) {
            dx = 0;
            dy = 0;
        }

        x += dx;
        y += dy;

        var shifted = new ArrayList<Map<String, Object>>();

        for (var other : others) {
            var copy = new LinkedHashMap<String, Object>(other);

            copy.put(
                    "coordinate_x",
                    ((Number) other.get("coordinate_x")).doubleValue() + dx);

            copy.put(
                    "coordinate_y",
                    ((Number) other.get("coordinate_y")).doubleValue() + dy);

            shifted.add(copy);
        }

        var candidate = new LinkedHashMap<String, Object>();
        candidate.put("rack_id", id == null ? -1 : id);
        candidate.put("coordinate_x", x);
        candidate.put("coordinate_y", y);

        for (var v : shifted) {
            requireMapBounds(v);
        }

        requireMapBounds(candidate);

        var conflict = RackGeometry.collision(
                RackGeometry.box(candidate, tiers),
                shifted.stream()
                        .map(v -> RackGeometry.box(v, tiers))
                        .toList());

        if (conflict.isPresent()) {
            var code = shifted.stream()
                    .filter(v ->
                            num(v, "rack_id") == conflict.get().id())
                    .findFirst()
                    .orElseThrow()
                    .get("rack_code");

            throw invalid(
                    "Vị trí này đã có kệ " + code
                            + ". Hãy chọn hướng hoặc kệ làm mốc khác.");
        }

        if (dx > 0 || dy > 0) {
            for (var v : shifted) {
                s.jpa().racks().moveTo(num(v, "rack_id"), decimal(v.get("coordinate_x")), decimal(v.get("coordinate_y")));

                s.audit(
                        a.id(),
                        "RACK_LAYOUT_SHIFT",
                        num(v, "rack_id"),
                        "Chừa chỗ đặt kệ");
            }
        }

        if (id != null) {
            s.jpa().racks().moveTo(id, decimal(x), decimal(y));
        }

        return saveRack(
                a,
                id,
                new Rack(
                        r.code(),
                        r.zone(),
                        BigDecimal.valueOf(x),
                        BigDecimal.valueOf(y),
                        r.active()));
    }

    private void requireMapBounds(Map<String, Object> rack) {
        double x = ((Number) rack.get("coordinate_x")).doubleValue();
        double y = ((Number) rack.get("coordinate_y")).doubleValue();

        if (x < 0 || y < 0
                || x > RackGeometry.MAX
                || y > RackGeometry.MAX) {
            throw invalid(
                    "Không đủ chỗ theo hướng này. Hãy chọn hướng khác hoặc xếp gọn kho.");
        }
    }

    public Map<String, Object> tidyRacks(Account a) {
        policy.owner(a);
        s.lock();

        var racks = rackRows(live(s.jpa().racks().findAllByOrderByIsActiveDescRackCodeAscRackIdAsc()));
        var tiers = tierRows();

        double y = 40;

        for (int start = 0; start < racks.size(); start += 4) {
            var row = racks.subList(
                    start,
                    Math.min(start + 4, racks.size()));

            if (y > RackGeometry.MAX) {
                throw invalid(
                        "Kho chưa đủ chỗ để xếp tất cả kệ theo hàng. Bố cục cũ được giữ nguyên.");
            }

            double height = 0;

            for (int column = 0; column < row.size(); column++) {
                var rack = row.get(column);

                double x = 40
                        + column * (RackGeometry.WIDTH + RackGeometry.GAP);

                height = Math.max(
                        height,
                        RackGeometry.box(rack, tiers).height());

                s.jpa().racks().moveTo(num(rack, "rack_id"), decimal(x), decimal(y));

                s.audit(
                        a.id(),
                        "RACK_LAYOUT_TIDY",
                        num(rack, "rack_id"),
                        "Xếp gọn theo hàng");
            }

            y += height + RackGeometry.GAP;
        }

        return Map.of("message", "Đã xếp gọn theo hàng.");
    }

    public Map<String, Object> saveTier(
            Account a,
            int rack,
            Integer id,
            Tier r) {
        policy.owner(a);
        s.lock();
        normalizeStored(a);

        var rackEntity = liveRack(rack);
        String code = rackEntity.rackCode;
        // Khu tạm là chỗ dự phòng khi kho đầy nên luôn nhận hàng; Cửa hàng cũng vậy
        if (TEMP_ZONE.equals(rackEntity.zone) && "FULL".equals(r.status()))
            throw invalid("Khu tạm luôn nhận hàng nên không đặt là Đầy được. Muốn thêm chỗ thì bấm \"Thêm tầng\" hoặc tạo thêm Khu tạm.");
        if (SHOP_ZONE.equals(rackEntity.zone) && "FULL".equals(r.status()))
            throw invalid("Cửa hàng luôn nhận hàng nên không đặt là Đầy được. Muốn thêm chỗ bày hàng thì bấm \"Thêm tầng\".");
        var current = id == null
                ? null
                : s.jpa().tiers().findByShelfLevelIdAndRackId(id, rack)
                        .filter(ShelfLevelEntity::active)
                        .orElseThrow(WarehouseLayout::notFound);

        // Mỗi kệ chỉ có một tầng mang mỗi số (tầng đã xóa đã được đổi sang số ngoài 1–10)
        if (s.count("SELECT COUNT(*) FROM shelf_level WHERE rack_id=? AND level_number=? AND shelf_level_id<>?",
                rack, r.number(), id == null ? 0 : id) > 0) {
            throw invalid("Kệ " + code + " đã có tầng số " + r.number() + ". Hãy chọn số tầng khác.");
        }

        if (id != null) {
            // Chỉ được chuyển tầng sang Bảo trì khi tầng không còn hàng
            if ("MAINTENANCE".equals(r.status())
                    && !"MAINTENANCE".equals(current.status)
                    && s.jpa().locations().quantityOnTier(id) > 0) {
                throw invalid(
                        "Tầng còn hàng nên chưa chuyển sang Bảo trì được. Hãy chuyển hết hàng sang tầng khác trước.");
            }

            if (!r.active() && s.jpa().locations().quantityOnTier(id) > 0) {
                throw invalid(
                        "Chỉ được ẩn tầng khi đã chuyển hết hàng.");
            }

            // SQL_v4.1: tầng ẩn lưu status INACTIVE (không còn cột is_active)
            s.jpa().tiers().update(id, r.number(), ShelfLevelEntity.stored(r.status(), r.active()));
        } else {
            var tier = new ShelfLevelEntity();
            tier.rackId = rack;
            tier.levelNumber = r.number();
            tier.status = ShelfLevelEntity.stored(r.status(), r.active());
            id = s.jpa().tiers().save(tier).shelfLevelId;
        }

        RackGeometry.requireFree(rack(rack).row(), rackRows(live(s.jpa().racks().findAll())), tierRows());

        String name = r.name() == null || r.name().isBlank() ? null : r.name().trim().replaceAll("\\s+", " ");
        // Ô Khu tạm chưa đặt tên: lấy tên khu + số ô (vd "Sàn kho · 4") để không trùng giữa các khu
        if (name == null && (TEMP_ZONE.equals(rackEntity.zone) || SHOP_ZONE.equals(rackEntity.zone)))
            name = tempSpot(code, r.number());
        s.jpa().tiers().rename(id, name);

        s.audit(a.id(), "TIER_SAVE", id, r.status());

        return s.jpa().tiers().findById(id).orElseThrow(WarehouseLayout::notFound).row();
    }

    // ===== Xóa kệ / tầng: chỉ khi không còn hàng =====

    public Map<String, Object> deleteRack(Account a, int id) {
        policy.owner(a);
        s.lock();
        String code = liveRack(id).rackCode;

        long left = s.count(
                "SELECT COALESCE(SUM(p.quantity),0) FROM product_location p "
                        + "JOIN shelf_level l ON l.shelf_level_id=p.shelf_level_id WHERE l.rack_id=?",
                id);
        if (left > 0) {
            throw invalid("Kệ " + code + " còn " + left
                    + " chiếc hàng nên chưa xóa được. Hãy chuyển hết hàng sang kệ khác rồi xóa.");
        }

        for (int tier : s.jdbc().queryForList(
                "SELECT shelf_level_id FROM shelf_level WHERE rack_id=? AND status<>'INACTIVE'", Integer.class, id)) {
            removeTier(tier, code);
        }

        if (s.count("SELECT COUNT(*) FROM shelf_level WHERE rack_id=?", id) == 0) {
            s.jdbc().update("DELETE FROM rack WHERE rack_id=?", id);
        } else {
            // Còn tầng giữ lịch sử: ẩn kệ và đổi mã để mã cũ dùng lại được cho kệ mới
            String suffix = " - đã xóa " + id;
            String kept = code.length() + suffix.length() > 100 ? code.substring(0, 100 - suffix.length()).trim() : code;
            s.jdbc().update("UPDATE rack SET rack_code=?, is_active=0 WHERE rack_id=?", kept + suffix, id);
        }

        s.audit(a.id(), "RACK_DELETE", id, code);
        return Map.of("message", "Đã xóa kệ " + code + ".");
    }

    public Map<String, Object> deleteTier(Account a, int rack, int id) {
        policy.owner(a);
        s.lock();
        String code = liveRack(rack).rackCode;
        var tier = s.jpa().tiers().findByShelfLevelIdAndRackId(id, rack)
                .filter(ShelfLevelEntity::active)
                .orElseThrow(WarehouseLayout::notFound);
        String label = tier.levelName == null || tier.levelName.isBlank() ? code + tier.levelNumber : tier.levelName.trim();

        long left = s.jpa().locations().quantityOnTier(id);
        if (left > 0) {
            throw invalid("Tầng " + label + " còn " + left
                    + " chiếc hàng nên chưa xóa được. Hãy chuyển hết hàng sang tầng khác rồi xóa.");
        }

        removeTier(id, code);
        s.audit(a.id(), "TIER_DELETE", id, label);
        return Map.of("message", "Đã xóa tầng " + label + ".");
    }

    /**
     * Xóa một tầng đã hết hàng. Tầng chưa từng dính tới phiếu, chuyển kệ, kiểm kê hay hàng lỗi thì xóa hẳn.
     * Có lịch sử thì không xóa được dòng (lịch sử trỏ tới nó): ẩn tầng (INACTIVE), giữ tên cũ để lịch sử vẫn đọc đúng,
     * và đổi số tầng sang số ngoài 1–10 để thêm lại tầng cùng số được.
     */
    private void removeTier(int tier, String rackCode) {
        long used = s.count("""
                SELECT COUNT(*) FROM product_location l WHERE l.shelf_level_id=? AND (
                  EXISTS (SELECT 1 FROM stock_adjustment x
                          WHERE x.source_location_id=l.product_location_id OR x.destination_location_id=l.product_location_id)
                  OR EXISTS (SELECT 1 FROM stock_count_item c WHERE c.product_location_id=l.product_location_id)
                  OR EXISTS (SELECT 1 FROM product_unit u WHERE u.product_location_id=l.product_location_id))
                """, tier);

        if (used == 0) {
            s.jdbc().update("""
                    UPDATE media SET deleted_at=CURRENT_TIMESTAMP
                    WHERE owner_type='LOCATION' AND deleted_at IS NULL
                      AND owner_id IN (SELECT product_location_id FROM product_location WHERE shelf_level_id=?)
                    """, tier);
            s.jdbc().update("DELETE FROM product_location WHERE shelf_level_id=?", tier);
            s.jdbc().update("DELETE FROM shelf_level WHERE shelf_level_id=?", tier);
            return;
        }

        var row = s.jdbc().queryForMap("SELECT level_number,level_name FROM shelf_level WHERE shelf_level_id=?", tier);
        String name = row.get("level_name") == null ? "" : row.get("level_name").toString().trim();
        String label = name.isEmpty() ? rackCode + row.get("level_number") : name;
        if (label.length() > 50) label = label.substring(0, 50).trim();
        s.jdbc().update(
                "UPDATE shelf_level SET level_name=?, status='INACTIVE', level_number=? WHERE shelf_level_id=?",
                label, 1000 + tier, tier);
    }

    // ===== Kho mới: tạo sẵn kệ =====

    /** Đánh dấu ở website_setting: đã tạo kệ mặc định (chỉ tạo một lần, xóa hết kệ sau đó không tạo lại). */
    public static final String DEFAULT_RACKS_KEY = "warehouse.defaultRacks";
    public static final int DEFAULT_RACKS = 4;
    public static final int DEFAULT_TIERS = 5;

    /**
     * Kho không có kệ nào và chưa từng được tạo kệ mặc định: tạo sẵn 4 kệ A, B, C, D, mỗi kệ 5 tầng "Còn chỗ",
     * xếp một hàng trên sơ đồ. Kho đang có kệ thì không tạo (và chưa đánh dấu). Trả true khi vừa tạo.
     */
    public boolean createDefaultRacks() {
        s.lock();
        if (s.count("SELECT COUNT(*) FROM website_setting WHERE setting_key=?", DEFAULT_RACKS_KEY) > 0) return false;

        if (s.count("SELECT COUNT(*) FROM rack") > 0) return false;

        for (int i = 0; i < DEFAULT_RACKS; i++) {
            var rack = new RackEntity();
            rack.rackCode = String.valueOf((char) ('A' + i));
            rack.coordinateX = BigDecimal.valueOf(40 + i * (RackGeometry.WIDTH + RackGeometry.GAP));
            rack.coordinateY = BigDecimal.valueOf(40);
            rack.isActive = 1;
            int id = s.jpa().racks().save(rack).rackId;
            for (int n = 1; n <= DEFAULT_TIERS; n++) {
                var tier = new ShelfLevelEntity();
                tier.rackId = id;
                tier.levelNumber = n;
                tier.status = "AVAILABLE";
                s.jpa().tiers().save(tier);
            }
        }

        s.jdbc().update("INSERT INTO website_setting(setting_key,setting_value) VALUES(?,?)", DEFAULT_RACKS_KEY, "created");
        return true;
    }

    // ===== Khu tạm: chỗ để hàng ngoài kệ (hàng để dưới sàn, phòng sau, thùng chờ), luôn nhận hàng =====

    /** Khu vực (rack.zone) của mọi Khu tạm. */
    public static final String TEMP_ZONE = "Kho tạm";
    static final String TEMP_CODE = "Khu tạm";
    static final int TEMP_SPOTS = 3;
    static final String STORE_CODE = "Cửa hàng";

    /** Tên một ô của Khu tạm, vd "Sàn kho · 2" (tên tầng tối đa 50 ký tự). */
    static String tempSpot(String area, int n) {
        String suffix = " · " + n;
        String base = area.length() + suffix.length() > 50 ? area.substring(0, 50 - suffix.length()).trim() : area;
        return base + suffix;
    }

    /**
     * Tạo một Khu tạm trên sơ đồ (được tạo nhiều khu, vd "Sàn kho", "Phòng sau"): một "kệ" mang khu vực "Kho tạm"
     * với 3 ô, đặt vào chỗ trống đầu tiên trên sơ đồ. Không đặt tên thì lấy "Khu tạm", "Khu tạm 2"... Hàng để ở đây
     * vẫn biết nằm đâu; các ô Khu tạm không bao giờ bị đặt là Đầy.
     */
    public Map<String, Object> createTemporaryArea(Account a, String requestedName) {
        policy.owner(a);
        s.lock();
        normalizeStored(a);
        var racks = live(s.jpa().racks().findAll());
        String name = areaName(racks, requestedName, TEMP_CODE);
        int id = placeArea(racks, name, TEMP_ZONE, TEMP_SPOTS, "Khu tạm");
        for (int n = 1; n <= TEMP_SPOTS; n++) addSpot(id, n, tempSpot(name, n));
        s.audit(a.id(), "RACK_SAVE", id, name);
        return Map.of("rack_id", id, "rack_code", name,
                "message", "Đã tạo " + name + " với " + TEMP_SPOTS + " ô. Hàng để ở đây vẫn bán được.");
    }

    // ===== Cửa hàng: hàng đang bày bán ngoài cửa hàng (chỉ một khu), bán tại quầy lấy ở đây trước =====

    /**
     * Tạo khu "Cửa hàng" trên sơ đồ: một "kệ" mang khu vực "Cửa hàng" với một chỗ để, luôn nhận hàng. Mỗi kho chỉ có
     * một khu Cửa hàng; số thực tế = Cửa hàng + kệ chính + Khu tạm (+ hàng chưa xếp kệ cũ). Chuyển hàng từ kho ra
     * cửa hàng bằng "Chuyển kệ" như các kệ khác.
     */
    public Map<String, Object> createStoreArea(Account a) {
        policy.owner(a);
        s.lock();
        normalizeStored(a);
        var racks = live(s.jpa().racks().findAll());
        if (racks.stream().anyMatch(r -> SHOP_ZONE.equals(r.zone)))
            throw invalid("Sơ đồ kho đã có khu Cửa hàng rồi. Muốn thêm chỗ bày hàng thì bấm \"Thêm tầng\" ở khu đó.");
        String name = areaName(racks, null, STORE_CODE);
        int id = placeArea(racks, name, SHOP_ZONE, 1, "khu Cửa hàng");
        addSpot(id, 1, name);
        s.audit(a.id(), "RACK_SAVE", id, name);
        return Map.of("rack_id", id, "rack_code", name,
                "message", "Đã tạo khu " + name + ". Chuyển hàng đang bày bán ra đây để biết cửa hàng đang có bao nhiêu.");
    }

    /** Tên khu: tên đã chọn (không được trùng kệ/khu khác), để trống thì lấy tên mặc định, "… 2", "… 3"... */
    private static String areaName(List<RackEntity> racks, String requested, String fallback) {
        var used = new HashSet<String>();
        racks.forEach(r -> used.add(r.rackCode.trim().toLowerCase(Locale.ROOT)));
        String name = requested == null ? "" : requested.trim().replaceAll("\s+", " ");
        if (name.isEmpty()) {
            name = fallback;
            for (int n = 2; used.contains(name.toLowerCase(Locale.ROOT)); n++) name = fallback + " " + n;
        } else if (used.contains(name.toLowerCase(Locale.ROOT))) {
            throw invalid("Đã có kệ hoặc khu tên \"" + name + "\". Hãy đặt tên khác.");
        }
        return name;
    }

    /** Đặt một khu (Khu tạm / Cửa hàng) vào chỗ trống đầu tiên trên sơ đồ; trả rack_id. */
    private int placeArea(List<RackEntity> racks, String name, String zone, int spots, String what) {
        var tiers = tierRows();
        var occupied = rackRows(racks).stream().map(v -> RackGeometry.box(v, tiers)).toList();
        double height = RackGeometry.height(spots);
        RackGeometry.Box spot = null;
        for (double y = 40; spot == null && y + height <= RackGeometry.MAX; y += 20)
            for (double x = 40; x + RackGeometry.WIDTH <= RackGeometry.MAX; x += RackGeometry.WIDTH + RackGeometry.GAP) {
                var candidate = new RackGeometry.Box(-1, x, y, height);
                if (RackGeometry.collision(candidate, occupied).isEmpty()) {
                    spot = candidate;
                    break;
                }
            }
        if (spot == null) throw invalid("Sơ đồ kho hết chỗ để đặt " + what + ". Hãy bấm \"Xếp gọn\" hoặc xóa bớt kệ trống.");

        var rack = new RackEntity();
        rack.rackCode = name;
        rack.zone = zone;
        rack.coordinateX = BigDecimal.valueOf(spot.x());
        rack.coordinateY = BigDecimal.valueOf(spot.y());
        rack.isActive = 1;
        return s.jpa().racks().save(rack).rackId;
    }

    private void addSpot(int rack, int number, String name) {
        var tier = new ShelfLevelEntity();
        tier.rackId = rack;
        tier.levelNumber = number;
        tier.status = "AVAILABLE";
        s.jpa().tiers().rename(s.jpa().tiers().save(tier).shelfLevelId, name);
    }

    private void normalizeStored(Account a) {
        var original = rackRows(live(s.jpa().racks().findAllByOrderByRackCode()));
        var tiers = tierRows();

        for (var r : RackGeometry.normalize(original, tiers)) {
            var before = original.stream()
                    .filter(v -> num(v, "rack_id") == num(r, "rack_id"))
                    .findFirst()
                    .orElseThrow();

            double x = ((Number) r.get("coordinate_x")).doubleValue();
            double y = ((Number) r.get("coordinate_y")).doubleValue();

            if (Double.compare(
                    x,
                    ((Number) before.get("coordinate_x")).doubleValue()) != 0
                    || Double.compare(
                    y,
                    ((Number) before.get("coordinate_y")).doubleValue()) != 0) {
                s.jpa().racks().moveTo(num(r, "rack_id"), decimal(x), decimal(y));

                s.audit(
                        a.id(),
                        "RACK_LAYOUT_REPAIR",
                        num(r, "rack_id"),
                        x + "," + y);
            }
        }
    }

    public Map<String, Object> move(Account a, Move r) {
        policy.owner(a);
        s.lock();

        var old = s.jpa().movements().findByRequestKey("move:" + r.requestKey());

        if (old.isPresent()) {
            var m = old.get();
            Integer target = null;

            if (m.destinationLocationId != null) {
                target = s.jpa().locations().findById(m.destinationLocationId)
                        .orElseThrow(WarehouseLayout::notFound).shelfLevelId;
            }

            if (!Objects.equals(m.detailId, r.detailId())
                    || !Objects.equals(m.movementQuantity, r.quantity())
                    || !Objects.equals(
                    m.sourceLocationId,
                    r.fromLocationId())
                    || !Objects.equals(target, r.toShelfId())) {
                throw invalid(
                        "Mã thao tác đã được dùng với nội dung khác.");
            }

            return Map.of("message", "Thao tác đã được xử lý.");
        }

        // Xếp / chuyển N chiếc: từ hàng chưa lên kệ (fromLocationId = null) hoặc từ một kệ, sang kệ khác hoặc về
        // "chưa lên kệ" (toShelfId = null). Tổng tồn giữ nguyên.
        int stock = s.lockedStock(r.detailId());

        if (r.fromLocationId() == null) {
            if (r.toShelfId() == null) {
                throw invalid("Phải chọn vị trí đích.");
            }
            long unshelved = Math.max(0, stock - s.jpa().locations().shelved(r.detailId()));
            if (r.quantity() > unshelved) {
                throw invalid("Không đủ hàng chưa lên kệ: còn " + unshelved + " chiếc, cần xếp " + r.quantity() + ".");
            }
        } else {
            var from = s.jpa().locations().lockById(r.fromLocationId()).orElseThrow(WarehouseLayout::notFound);

            if (!Objects.equals(from.detailId, r.detailId())
                    || from.quantity <= 0) {
                throw invalid(
                        "Sản phẩm này hiện không ở vị trí nguồn đã chọn.");
            }

            if (Objects.equals(
                    from.shelfLevelId,
                    r.toShelfId())) {
                throw invalid(
                        "Vị trí nguồn và đích phải khác nhau.");
            }

            if (r.quantity() > from.quantity) {
                throw invalid("Kệ nguồn chỉ còn " + from.quantity + " chiếc, không chuyển được " + r.quantity() + ".");
            }
        }

        Integer destination = null;

        if (r.toShelfId() != null) {
            requireOpenShelf(r.toShelfId());

            var found = s.jpa().locations().lockByDetailAndShelf(r.detailId(), r.toShelfId());

            if (found.isEmpty()) {
                // Mô tả và ảnh thực tế tại vị trí: không bắt buộc.
                var location = new ProductLocationEntity();
                location.detailId = r.detailId();
                location.shelfLevelId = r.toShelfId();
                location.quantity = 0;
                location.description =
                        r.description() == null || r.description().isBlank() ? null : r.description().trim();
                destination = s.jpa().locations().save(location).productLocationId;
            } else {
                destination = found.get().productLocationId;
            }

            if (r.description() != null
                    && !r.description().isBlank()) {
                s.jpa().locations().setDescription(destination, r.description().trim());
            }

            if (r.photoKeys() != null
                    && !r.photoKeys().isEmpty()) {
                attach(a, destination, r.photoKeys());
            }

            s.jpa().locations().change(destination, r.quantity());
        }

        if (r.fromLocationId() != null && s.jpa().locations().change(r.fromLocationId(), -r.quantity()) != 1) {
            throw invalid("Số hàng ở kệ nguồn vừa thay đổi, hãy tải lại.");
        }

        // Dòng MOVE: tổng tồn không đổi (quantity_change = 0), movement_quantity = số lượng xếp/chuyển
        var m = StockAdjustmentEntity.of(r.detailId(), "MOVE", 0, "Sắp xếp vị trí kho", a.id(), "move:" + r.requestKey());
        m.movementQuantity = r.quantity();
        m.sourceLocationId = r.fromLocationId();
        m.destinationLocationId = destination;
        int id = s.jpa().movements().save(m).adjustmentId;

        s.audit(
                a.id(),
                "LOCATION_MOVE",
                id,
                "");

        return Map.of(
                "message",
                "Đã cập nhật vị trí; tổng tồn giữ nguyên.");
    }

    /** Tầng còn nhận hàng: kệ đang dùng, tầng đang dùng và còn chỗ (tầng ẩn có status INACTIVE nên cũng bị chặn). */
    public void requireOpenShelf(int shelf) {
        var tier = s.jpa().tiers().findById(shelf).orElseThrow(WarehouseLayout::notFound);
        if (!Objects.equals(rack(tier.rackId).isActive, 1) || !"AVAILABLE".equals(tier.status))
            throw invalid("Chỉ được đưa hàng vào tầng đang hoạt động và còn chỗ.");
    }

    private void attach(Account a, int location, List<String> keys) {
        var current = storedImages(location);
        saveImages(a, location, current.size(), current, keys);
    }

    /**
     * Thêm ảnh mới (bỏ qua ảnh trùng link với ảnh {@code kept}) cho vị trí. {@code kept} = số ảnh còn giữ.
     * Ảnh mới nằm trên Cloudinary: lưu link Cloudinary và public_id để thay/xóa sau này.
     */
    private void saveImages(Account a, int location, int kept, List<WarehouseMedia> current, List<String> keys) {
        var urls = new HashSet<String>();
        for (var m : current) urls.add(m.url);
        var added = new ArrayList<WarehouseMedia>();
        for (var key : new LinkedHashSet<>(keys)) {
            photos.existing(key);
            String url = photos.url(key);
            if (urls.add(url)) {
                var image = new WarehouseMedia();
                image.ownerType = WarehouseMedia.LOCATION;
                image.ownerId = location;
                image.url = url;
                image.cloudPublicId = photos.publicId(key);
                image.uploadedBy = a.id();
                added.add(image);
            }
        }

        if (kept + added.size() > MAX_IMAGES) {
            throw invalid("Mỗi vị trí tối đa 8 ảnh.");
        }
        s.jpa().media().saveAll(added);
    }

    public Map<String, Object> metadata(
            Account a,
            int id,
            WarehouseRequests.Metadata r) {
        policy.owner(a);
        s.lock();

        s.jpa().locations().findById(id).orElseThrow(WarehouseLayout::notFound);

        var keep = r.keepImageIds() == null
                ? List.<Integer>of()
                : r.keepImageIds();

        // Mã ảnh = media_id (xem imageRow); chỉ giữ được ảnh của chính vị trí này
        var stored = storedImages(id);
        for (int image : keep) {
            if (stored.stream().noneMatch(m -> m.mediaId == image)) throw notFound();
        }

        // Ảnh không được giữ thì xóa mềm khỏi vị trí; ảnh giữ lại giữ nguyên thứ tự
        var kept = stored.stream().filter(m -> keep.contains(m.mediaId)).toList();
        var dropped = stored.stream().filter(m -> !keep.contains(m.mediaId)).map(m -> m.mediaId).toList();
        saveImages(a, id, kept.size(), kept, r.photoKeys() == null ? List.of() : r.photoKeys());
        if (!dropped.isEmpty()) s.jpa().media().softDelete(dropped);

        // Mô tả và ảnh thực tế tại vị trí: không bắt buộc.
        String description = r.description() == null || r.description().isBlank() ? null : r.description().trim();
        s.jpa().locations().describe(id, description);

        s.audit(
                a.id(),
                "LOCATION_METADATA",
                id,
                description);

        return Map.of(
                "message",
                "Đã cập nhật mô tả và ảnh.");
    }

    public List<Map<String, Object>> notices(Account a) {
        policy.view(a);

        // SQL_v4: mỗi người nhận một dòng notification; user_notification_id giữ tên cũ cho giao diện
        return s.jpa().notices()
                .findTop50ByUserIdAndTypeStartingWithOrderByNotificationIdDesc(a.id(), "WAREHOUSE_")
                .stream()
                .map(WarehouseNotice::row)
                .toList();
    }

    public void readNotice(Account a, int id) {
        policy.view(a);

        s.jpa().notices().read(id, a.id());
    }
}
