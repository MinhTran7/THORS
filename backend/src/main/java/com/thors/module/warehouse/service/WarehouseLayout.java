package com.thors.module.warehouse.service;

import com.thors.module.warehouse.repository.WarehouseStore;
import com.thors.module.warehouse.util.RackGeometry;

import static com.thors.module.warehouse.repository.WarehouseStore.*;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.thors.module.account.entity.Account;
import com.thors.module.warehouse.entity.ProductLocationEntity;
import com.thors.module.warehouse.entity.RackEntity;
import com.thors.module.warehouse.entity.ShelfLevelEntity;
import com.thors.module.warehouse.entity.StockAdjustmentEntity;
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
  COALESCE(l.assigned,0) AS assigned_quantity,CASE WHEN COALESCE(l.assigned,0)=0 THEN GREATEST(0,d.stock_quantity) ELSE 0 END AS unassigned_quantity
FROM product_detail d JOIN product p ON p.product_id=d.product_id
LEFT JOIN (SELECT detail_id,COUNT(*) AS assigned FROM product_location WHERE quantity>0 GROUP BY detail_id) l ON l.detail_id=d.detail_id
WHERE d.status<>'DELETED'
ORDER BY p.product_name,d.color,d.size
""");

        // (SQL_v4 không còn trạng thái "Tạm khóa" BLOCKED: ràng buộc ck_shelf_level_2 chặn, nên không cần đổi lại.)
        var tiers = s.jdbc().queryForList(
                "SELECT * FROM shelf_level ORDER BY rack_id,level_number DESC");

        var racks = RackGeometry.normalize(
                s.jdbc().queryForList("SELECT * FROM rack ORDER BY rack_code"),
                tiers);

        // Ảnh vị trí nằm trong cột JSON product_location.images; giao diện vẫn nhận danh sách "images" riêng như cũ.
        var locations = s.jdbc().queryForList(
                "SELECT * FROM product_location ORDER BY product_location_id");
        var images = new ArrayList<Map<String, Object>>();
        for (var l : locations) {
            images.addAll(imageRows(num(l, "product_location_id"), l.remove("images")));
        }

        return Map.of(
                "variants", variants,
                "racks", racks,
                "tiers", tiers,
                "locations", locations,
                "images", images);
    }

    // ===== Ảnh thực tế tại vị trí: product_location.images = [{"url","public_id"}] =====

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final TypeReference<List<Map<String, Object>>> IMAGE_LIST = new TypeReference<>() {};

    /** Đọc cột images (chuỗi JSON); trống → danh sách rỗng (sửa được). */
    private static List<Map<String, Object>> parseImages(Object value) {
        if (value instanceof byte[] bytes) value = new String(bytes, java.nio.charset.StandardCharsets.UTF_8);
        if (value == null || value.toString().isBlank()) return new ArrayList<>();
        try {
            return new ArrayList<>(JSON.readValue(value.toString(), IMAGE_LIST));
        } catch (java.io.IOException e) {
            throw new IllegalStateException("Cột product_location.images không phải JSON hợp lệ.", e);
        }
    }

    private static String imagesJson(List<Map<String, Object>> images) {
        if (images.isEmpty()) return null;
        try {
            return JSON.writeValueAsString(images);
        } catch (java.io.IOException e) {
            throw new IllegalStateException(e);
        }
    }

    /**
     * Ảnh của một vị trí theo dạng giao diện dùng. Mã ảnh = mã vị trí × 100 + thứ tự ảnh (mỗi vị trí tối đa 8
     * ảnh), để nút "giữ ảnh" gửi lại đúng ảnh nào.
     */
    private static List<Map<String, Object>> imageRows(int location, Object value) {
        var rows = new ArrayList<Map<String, Object>>();
        var images = parseImages(value);
        for (int i = 0; i < images.size(); i++) {
            var row = new LinkedHashMap<String, Object>();
            row.put("product_location_image_id", location * IMAGE_SLOTS + i);
            row.put("product_location_id", location);
            row.put("image_url", images.get(i).get("url"));
            row.put("cloud_public_id", images.get(i).get("public_id"));
            rows.add(row);
        }
        return rows;
    }

    private static final int IMAGE_SLOTS = 100;

    private List<Map<String, Object>> storedImages(int location) {
        return parseImages(s.one(
                "SELECT images FROM product_location WHERE product_location_id=?", location).get("images"));
    }

    public Map<String, Object> saveRack(
            Account a,
            Integer id,
            Rack r) {
        policy.owner(a);
        s.lock();

        if (s.count(
                "SELECT COUNT(*) FROM rack WHERE LOWER(rack_code)=LOWER(?) AND rack_id<>?",
                r.code().trim(),
                id == null ? 0 : id) > 0) {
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

        RackGeometry.requireFree(
                candidate,
                s.jdbc().queryForList("SELECT * FROM rack"),
                s.jdbc().queryForList("SELECT * FROM shelf_level"));

        if (id != null) {
            s.one("SELECT * FROM rack WHERE rack_id=?", id);

            if (!r.active()
                    && s.count(
                    "SELECT COALESCE(SUM(p.quantity),0) FROM product_location p "
                            + "JOIN shelf_level l ON l.shelf_level_id=p.shelf_level_id "
                            + "WHERE l.rack_id=?",
                    id) > 0) {
                throw invalid(
                        "Chỉ được ẩn kệ khi đã chuyển hết hàng ra ngoài.");
            }

            s.jpa().racks().update(id, r.code().trim(), r.zone(), r.x(), r.y(), r.active());
        } else {
            var rack = new RackEntity();
            rack.rackCode = r.code().trim();
            rack.zone = r.zone();
            rack.coordinateX = r.x();
            rack.coordinateY = r.y();
            rack.isActive = r.active();
            id = s.jpa().racks().save(rack).rackId;
        }

        s.audit(a.id(), "RACK_SAVE", id, r.code());
        return s.one("SELECT * FROM rack WHERE rack_id=?", id);
    }

    public Map<String, Object> saveRelativeRack(
            Account a,
            Integer id,
            RelativeRack r) {
        policy.owner(a);
        s.lock();
        normalizeStored(a);

        var racks = s.jdbc().queryForList(
                "SELECT * FROM rack ORDER BY rack_id");
        var tiers = s.jdbc().queryForList(
                "SELECT * FROM shelf_level");

        var current = id == null
                ? null
                : s.one("SELECT * FROM rack WHERE rack_id=?", id);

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

        var racks = s.jdbc().queryForList(
                "SELECT * FROM rack ORDER BY is_active DESC,rack_code,rack_id");
        var tiers = s.jdbc().queryForList(
                "SELECT * FROM shelf_level");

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

        s.one("SELECT * FROM rack WHERE rack_id=?", rack);

        if (id != null) {
            var current = s.one(
                    "SELECT * FROM shelf_level WHERE shelf_level_id=? AND rack_id=?",
                    id,
                    rack);

            // Chỉ được chuyển tầng sang Bảo trì khi tầng không còn hàng
            if ("MAINTENANCE".equals(r.status())
                    && !is(current, "status", "MAINTENANCE")
                    && s.count(
                    "SELECT COALESCE(SUM(quantity),0) FROM product_location "
                            + "WHERE shelf_level_id=?",
                    id) > 0) {
                throw invalid(
                        "Tầng còn hàng nên chưa chuyển sang Bảo trì được. Hãy chuyển hết hàng sang tầng khác trước.");
            }

            if (!r.active()
                    && s.count(
                    "SELECT COALESCE(SUM(quantity),0) FROM product_location "
                            + "WHERE shelf_level_id=?",
                    id) > 0) {
                throw invalid(
                        "Chỉ được ẩn tầng khi đã chuyển hết hàng.");
            }

            s.jpa().tiers().update(id, r.number(), r.status(), r.active());
        } else {
            var tier = new ShelfLevelEntity();
            tier.rackId = rack;
            tier.levelNumber = r.number();
            tier.status = r.status();
            tier.isActive = r.active();
            id = s.jpa().tiers().save(tier).shelfLevelId;
        }

        RackGeometry.requireFree(
                s.one("SELECT * FROM rack WHERE rack_id=?", rack),
                s.jdbc().queryForList("SELECT * FROM rack"),
                s.jdbc().queryForList("SELECT * FROM shelf_level"));

        String name = r.name() == null || r.name().isBlank() ? null : r.name().trim().replaceAll("\\s+", " ");
        s.jpa().tiers().rename(id, name);

        s.audit(a.id(), "TIER_SAVE", id, r.status());

        return s.one(
                "SELECT * FROM shelf_level WHERE shelf_level_id=?",
                id);
    }

    private void normalizeStored(Account a) {
        var original = s.jdbc().queryForList(
                "SELECT * FROM rack ORDER BY rack_code");
        var tiers = s.jdbc().queryForList(
                "SELECT * FROM shelf_level");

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

        var old = s.jdbc().queryForList(
                "SELECT * FROM stock_adjustment WHERE idempotency_key=?",
                "move:" + r.requestKey());

        if (!old.isEmpty()) {
            var m = old.get(0);
            Integer target = null;

            if (m.get("destination_location_id") != null) {
                target = num(
                        s.one(
                                "SELECT shelf_level_id FROM product_location "
                                        + "WHERE product_location_id=?",
                                m.get("destination_location_id")),
                        "shelf_level_id");
            }

            if (num(m, "detail_id") != r.detailId()
                    || num(m, "movement_quantity") != r.quantity()
                    || !Objects.equals(
                    m.get("source_location_id"),
                    r.fromLocationId())
                    || !Objects.equals(target, r.toShelfId())) {
                throw invalid(
                        "Mã thao tác đã được dùng với nội dung khác.");
            }

            return Map.of("message", "Thao tác đã được xử lý.");
        }

        // Kho không đếm số lượng theo vị trí: product_location chỉ đánh dấu "sản phẩm có ở tầng này"
        // (quantity > 0 = có, 0 = đã chuyển đi). Xếp/chuyển kệ không cộng trừ số, tổng tồn giữ nguyên.
        s.one(
                "SELECT * FROM product_detail WHERE detail_id=? FOR UPDATE",
                r.detailId());

        if (r.fromLocationId() == null) {
            if (r.toShelfId() == null) {
                throw invalid("Phải chọn vị trí đích.");
            }
        } else {
            var from = s.one(
                    "SELECT * FROM product_location WHERE product_location_id=? FOR UPDATE",
                    r.fromLocationId());

            if (num(from, "detail_id") != r.detailId()
                    || num(from, "quantity") <= 0) {
                throw invalid(
                        "Sản phẩm này hiện không ở vị trí nguồn đã chọn.");
            }

            if (Objects.equals(
                    from.get("shelf_level_id"),
                    r.toShelfId())) {
                throw invalid(
                        "Vị trí nguồn và đích phải khác nhau.");
            }
        }

        Integer destination = null;

        if (r.toShelfId() != null) {
            var tier = s.one(
                    "SELECT l.*,r.is_active AS rack_active FROM shelf_level l "
                            + "JOIN rack r ON r.rack_id=l.rack_id WHERE l.shelf_level_id=?",
                    r.toShelfId());

            if (num(tier, "is_active") != 1
                    || num(tier, "rack_active") != 1
                    || !is(tier, "status", "AVAILABLE")) {
                throw invalid(
                        "Chỉ được đưa hàng vào tầng đang hoạt động và còn chỗ.");
            }

            var found = s.jdbc().queryForList(
                    "SELECT * FROM product_location WHERE detail_id=? "
                            + "AND shelf_level_id=? FOR UPDATE",
                    r.detailId(),
                    r.toShelfId());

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
                destination = num(
                        found.get(0),
                        "product_location_id");
            }

            if (r.description() != null
                    && !r.description().isBlank()) {
                s.jpa().locations().setDescription(destination, r.description().trim());
            }

            if (r.photoKeys() != null
                    && !r.photoKeys().isEmpty()) {
                attach(destination, r.photoKeys());
            }

            // Đánh dấu sản phẩm có ở tầng đích
            s.jpa().locations().mark(destination, 1);
        }

        if (r.fromLocationId() != null) {
            // Chuyển đi: sản phẩm không còn ở tầng nguồn
            s.jpa().locations().mark(r.fromLocationId(), 0);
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

    private void attach(
            int location,
            List<String> keys) {
        saveImages(location, storedImages(location), keys);
    }

    /** Thêm ảnh mới (bỏ qua ảnh trùng link) vào {@code images} rồi ghi lại cột JSON của vị trí. */
    private void saveImages(int location, List<Map<String, Object>> images, List<String> keys) {
        for (var key : new LinkedHashSet<>(keys)) {
            photos.existing(key);

            // Ảnh mới nằm trên Cloudinary: lưu thẳng link Cloudinary và public_id để thay/xóa sau này.
            String url = photos.url(key);

            if (images.stream().noneMatch(i -> url.equals(i.get("url")))) {
                var image = new LinkedHashMap<String, Object>();
                image.put("url", url);
                image.put("public_id", photos.publicId(key));
                images.add(image);
            }
        }

        if (images.size() > 8) {
            throw invalid("Mỗi vị trí tối đa 8 ảnh.");
        }
        s.jpa().locations().setImages(location, imagesJson(images));
    }

    public Map<String, Object> metadata(
            Account a,
            int id,
            WarehouseRequests.Metadata r) {
        policy.owner(a);
        s.lock();

        var location = s.one(
                "SELECT * FROM product_location WHERE product_location_id=?",
                id);

        var keep = r.keepImageIds() == null
                ? List.<Integer>of()
                : r.keepImageIds();

        // Mã ảnh = mã vị trí × 100 + thứ tự ảnh (xem imageRows)
        var stored = parseImages(location.get("images"));
        for (int image : keep) {
            if (image / IMAGE_SLOTS != id || image % IMAGE_SLOTS >= stored.size())
                throw new com.thors.common.ApiException(404, "NOT_FOUND", "Không tìm thấy dữ liệu kho.");
        }

        // Ảnh không được giữ thì bỏ khỏi vị trí; ảnh giữ lại giữ nguyên thứ tự
        var kept = new ArrayList<Map<String, Object>>();
        for (int i = 0; i < stored.size(); i++) {
            if (keep.contains(id * IMAGE_SLOTS + i)) kept.add(stored.get(i));
        }
        saveImages(id, kept, r.photoKeys() == null ? List.of() : r.photoKeys());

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
        return s.jdbc().queryForList(
                "SELECT n.*,n.notification_id AS user_notification_id "
                        + "FROM notification n "
                        + "WHERE n.user_id=? AND n.type LIKE 'WAREHOUSE_%' "
                        + "ORDER BY n.notification_id DESC LIMIT 50",
                a.id());
    }

    public void readNotice(Account a, int id) {
        policy.view(a);

        s.jpa().notices().read(id, a.id());
    }
}
