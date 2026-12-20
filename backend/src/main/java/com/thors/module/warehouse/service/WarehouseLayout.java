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

/**
 * SƠ ĐỒ KHO VÀ VỊ TRÍ HÀNG:
 *   - Kệ (rack) và tầng (shelf_level): thêm / sửa / xóa, đặt kệ trên sơ đồ, xếp gọn các kệ theo hàng.
 *     Kệ thuộc "Khu tạm" là chỗ để hàng chưa xếp lên kệ chính.
 *   - Vị trí hàng (product_location): chỉ đánh dấu "màu/size này CÓ ở tầng này", không đếm số lượng theo kệ.
 *     Xếp / chuyển hàng không làm đổi tổng tồn.
 *   - Mô tả và ảnh của từng vị trí.
 *   - Thành viên gia đình không đổi kho trực tiếp: xếp / chuyển / sửa mô tả - ảnh chỉ tạo YÊU CẦU,
 *     chủ cửa hàng xác nhận mới áp dụng.
 *   - Thông báo kho của người đang đăng nhập.
 * Xóa kệ / tầng chỉ được khi không còn hàng.
 */
@Service
@Transactional(isolation = Isolation.READ_COMMITTED)
public class WarehouseLayout {
    private final WarehouseStore s;
    private final WarehousePolicy policy;
    private final WarehousePhotos photos;

    /**
     * @param s      truy cập dữ liệu kho dùng chung
     * @param policy kiểm tra quyền
     * @param photos kiểm tra / xóa ảnh kho trên Cloudinary
     */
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
SELECT d.detail_id,d.product_id,d.barcode,d.color,d.size,d.stock_quantity,d.status,p.product_name,p.status AS product_status,
  CASE WHEN COALESCE(l.shelves,0)>0 THEN GREATEST(0,d.stock_quantity) ELSE 0 END AS assigned_quantity,
  CASE WHEN COALESCE(l.shelves,0)=0 THEN GREATEST(0,d.stock_quantity) ELSE 0 END AS unassigned_quantity
FROM product_detail d JOIN product p ON p.product_id=d.product_id
LEFT JOIN (SELECT pl.detail_id,COUNT(*) AS shelves FROM product_location pl JOIN shelf_level sl ON sl.shelf_level_id=pl.shelf_level_id JOIN rack rk ON rk.rack_id=sl.rack_id WHERE pl.quantity>0 AND COALESCE(rk.zone,'')<>'Kho tạm' GROUP BY pl.detail_id) l ON l.detail_id=d.detail_id
WHERE d.status<>'DELETED'
ORDER BY p.product_name,d.color,d.size
""");

        // (SQL_v4 không còn trạng thái "Tạm khóa" BLOCKED: ràng buộc ck_shelf_level_2 chặn, nên không cần đổi lại.)
        var tiers = tierRows();

        var racks = RackGeometry.normalize(rackRows(live(s.jpa().racks().findAllByOrderByRackCode())), tiers);

        // Vị trí trên tầng đã xóa (chỉ còn để giữ lịch sử) không hiện trên sơ đồ
        var liveTiers = new HashSet<Object>();
        for (var t : tiers) liveTiers.add(t.get("shelf_level_id"));
        var names = new HashMap<Object, Object>();
        for (var u : s.jdbc().queryForList("SELECT user_id,full_name FROM `user` WHERE user_id IN"
                + " (SELECT requested_by FROM product_location WHERE pending_action IS NOT NULL)"))
            names.put(num(u, "user_id"), u.get("full_name"));
        var locations = s.jpa().locations().findAllByOrderByProductLocationId().stream()
                .filter(l -> liveTiers.contains(l.shelfLevelId))
                .map(l -> {
                    var row = l.row();
                    if (l.pendingAction != null) {
                        var images = pendingImages(l.pendingImages);
                        row.put("requested_by_name", names.get(l.requestedBy));
                        row.put("pending_keep_image_ids", images.keep());
                        row.put("pending_image_urls", images.add().stream().map(photos::url).toList());
                    }
                    return row;
                })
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

    /**
     * Ảnh còn dùng (chưa xóa) của một vị trí hàng, theo thứ tự thêm.
     *
     * @param location id vị trí (product_location)
     * @return danh sách ảnh
     */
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

    /** Đổi danh sách kệ sang dạng bảng tên cột → giá trị (dùng cho RackGeometry và trả về giao diện). */
    private static List<Map<String, Object>> rackRows(List<RackEntity> racks) {
        return racks.stream().map(RackEntity::row).toList();
    }

    /**
     * Đọc một kệ theo id (kể cả kệ đã ẩn).
     *
     * @throws ApiException 404 nếu không có
     */
    private RackEntity rack(int id) {
        return s.jpa().racks().findById(id).orElseThrow(WarehouseLayout::notFound);
    }

    /** Lỗi 404 "Không tìm thấy dữ liệu kho". */
    private static ApiException notFound() {
        return new ApiException(404, "NOT_FOUND", "Không tìm thấy dữ liệu kho.");
    }

    /**
     * THÊM / SỬA KỆ theo tọa độ trên sơ đồ (chỉ chủ cửa hàng).
     * Mã kệ không được trùng; kệ không được đè lên kệ khác; chỉ ẩn được kệ khi đã hết hàng.
     *
     * @param a  người đang đăng nhập
     * @param id id kệ khi sửa; null khi thêm
     * @param r  mã, khu, tọa độ, đang dùng hay ẩn
     * @return kệ sau khi lưu
     */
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

            if (!r.active() && itemsOnRack(id) > 0) {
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

    /**
     * THÊM / SỬA KỆ bằng cách chọn KỆ MỐC + HƯỚNG đặt, thay vì nhập tọa độ (chỉ chủ cửa hàng).
     * KEEP = giữ chỗ cũ; FIRST = kệ đầu tiên của kho; hướng khác = đặt cạnh kệ mốc.
     * Không đủ chỗ hoặc đè lên kệ khác thì báo lỗi.
     *
     * @param a  người đang đăng nhập
     * @param id id kệ khi sửa; null khi thêm
     * @param r  mã, khu, kệ mốc, hướng
     * @return kệ sau khi lưu
     */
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

    /** Kệ phải nằm trong khung sơ đồ (0..RackGeometry.MAX), không thì báo "Không đủ chỗ theo hướng này". */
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

    /**
     * XẾP GỌN KHO: đặt lại tất cả kệ thành các hàng, mỗi hàng 4 kệ (chỉ chủ cửa hàng).
     * Không đủ chỗ thì báo lỗi và giữ nguyên bố cục cũ.
     *
     * @param a người đang đăng nhập
     * @return câu báo đã xếp gọn
     */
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

    /**
     * THÊM / SỬA TẦNG của một kệ (chỉ chủ cửa hàng).
     *   - Thêm: luôn đặt lên trên cùng, mỗi kệ tối đa 10 tầng.
     *   - Sửa: đổi số tầng = dời tầng tới vị trí đó, các tầng khác tự dồn lại.
     *   - Chỉ chuyển sang Bảo trì / ẩn được tầng khi đã hết hàng; Khu tạm không đặt là Đầy được.
     *
     * @param a    người đang đăng nhập
     * @param rack id kệ
     * @param id   id tầng khi sửa; null khi thêm
     * @param r    số tầng, tên, trạng thái, đang dùng hay ẩn
     * @return tầng sau khi lưu
     */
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
        // Khu tạm là chỗ dự phòng khi kho đầy nên luôn nhận hàng
        if (TEMP_ZONE.equals(rackEntity.zone) && "FULL".equals(r.status()))
            throw invalid("Khu tạm luôn nhận hàng nên không đặt là Đầy được. Muốn thêm chỗ thì bấm \"Thêm tầng\" hoặc tạo thêm Khu tạm.");
        compactTiers(rack, code, null, 0); // kệ còn lệch số từ trước (vd 1, 3, 4) thì dồn lại trước
        var current = id == null
                ? null
                : s.jpa().tiers().findByShelfLevelIdAndRackId(id, rack)
                        .filter(ShelfLevelEntity::active)
                        .orElseThrow(WarehouseLayout::notFound);

        // Thêm tầng: luôn đặt lên trên cùng, số = số tầng hiện có + 1 (mỗi kệ tối đa 10 tầng).
        // Sửa tầng: đổi số tầng = dời tầng tới vị trí đó, các tầng khác tự dồn (xem compactTiers).
        long tierCount = s.count("SELECT COUNT(*) FROM shelf_level WHERE rack_id=? AND status<>'INACTIVE'", rack);
        if (id == null && tierCount >= 10)
            throw invalid("Kệ " + code + " đã đủ 10 tầng, không thêm được nữa.");
        int number = current == null ? (int) tierCount + 1 : current.levelNumber;

        if (id != null) {
            // Chỉ được chuyển tầng sang Bảo trì khi tầng không còn hàng
            if ("MAINTENANCE".equals(r.status())
                    && !"MAINTENANCE".equals(current.status)
                    && s.jpa().locations().itemsOnTier(id) > 0) {
                throw invalid(
                        "Tầng còn hàng nên chưa chuyển sang Bảo trì được. Hãy chuyển hết hàng sang tầng khác trước.");
            }

            if (!r.active() && s.jpa().locations().itemsOnTier(id) > 0) {
                throw invalid(
                        "Chỉ được ẩn tầng khi đã chuyển hết hàng.");
            }

            // SQL_v4.1: tầng ẩn lưu status INACTIVE (không còn cột is_active). Số tầng đổi ở compactTiers bên dưới.
            s.jpa().tiers().update(id, current.levelNumber, ShelfLevelEntity.stored(r.status(), r.active()));
        } else {
            var tier = new ShelfLevelEntity();
            tier.rackId = rack;
            tier.levelNumber = number;
            tier.status = ShelfLevelEntity.stored(r.status(), r.active());
            id = s.jpa().tiers().save(tier).shelfLevelId;
        }

        RackGeometry.requireFree(rack(rack).row(), rackRows(live(s.jpa().racks().findAll())), tierRows());

        String name = r.name() == null || r.name().isBlank() ? null : r.name().trim().replaceAll("\\s+", " ");
        // Ô Khu tạm chưa đặt tên: lấy tên khu + số ô (vd "Sàn kho · 4") để không trùng giữa các khu
        if (name == null && TEMP_ZONE.equals(rackEntity.zone))
            name = tempSpot(code, number);
        s.jpa().tiers().rename(id, name);
        compactTiers(rack, code, current == null ? null : id, r.number());

        s.audit(a.id(), "TIER_SAVE", id, r.status());

        return s.jpa().tiers().findById(id).orElseThrow(WarehouseLayout::notFound).row();
    }

    // ===== Xóa kệ / tầng: chỉ khi không còn hàng =====

    /**
     * XÓA KỆ khi kệ không còn hàng (chỉ chủ cửa hàng). Kệ còn tầng giữ lịch sử thì chỉ ẩn
     * và đổi mã (thêm " - đã xóa id") để mã cũ dùng lại được.
     *
     * @param a  người đang đăng nhập
     * @param id id kệ
     * @return câu báo đã xóa
     */
    public Map<String, Object> deleteRack(Account a, int id) {
        policy.owner(a);
        s.lock();
        String code = liveRack(id).rackCode;

        long left = itemsOnRack(id);
        if (left > 0) {
            throw invalid("Kệ " + code + " còn " + left
                    + " mặt hàng nên chưa xóa được. Hãy chuyển hết hàng sang kệ khác rồi xóa.");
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

    /**
     * XÓA TẦNG khi tầng không còn hàng (chỉ chủ cửa hàng), rồi dồn lại số các tầng còn lại.
     *
     * @param a    người đang đăng nhập
     * @param rack id kệ
     * @param id   id tầng
     * @return câu báo đã xóa
     */
    public Map<String, Object> deleteTier(Account a, int rack, int id) {
        policy.owner(a);
        s.lock();
        String code = liveRack(rack).rackCode;
        var tier = s.jpa().tiers().findByShelfLevelIdAndRackId(id, rack)
                .filter(ShelfLevelEntity::active)
                .orElseThrow(WarehouseLayout::notFound);
        String label = tier.levelName == null || tier.levelName.isBlank() ? code + tier.levelNumber : tier.levelName.trim();

        long left = s.jpa().locations().itemsOnTier(id);
        if (left > 0) {
            throw invalid("Tầng " + label + " còn " + left
                    + " mặt hàng nên chưa xóa được. Hãy chuyển hết hàng sang tầng khác rồi xóa.");
        }

        removeTier(id, code);
        compactTiers(rack, code, null, 0);
        s.audit(a.id(), "TIER_DELETE", id, label);
        return Map.of("message", "Đã xóa tầng " + label + ".");
    }

    /** Số màu/size đang nằm trên các tầng của một kệ. */
    private long itemsOnRack(int rack) {
        return s.count("SELECT COUNT(*) FROM product_location p JOIN shelf_level l ON l.shelf_level_id=p.shelf_level_id"
                + " WHERE l.rack_id=? AND p.quantity>0", rack);
    }

    /**
     * Số tầng của một kệ luôn liền nhau 1, 2, 3… từ dưới lên: xóa tầng thì các tầng phía trên dồn xuống; {@code moved}
     * khác null thì dời tầng đó tới vị trí {@code position} (1 = dưới cùng), các tầng khác dồn theo. Tên tự đặt theo
     * số (vd "A3", "Sàn kho · 3") đổi theo số mới; tên tự đặt riêng giữ nguyên.
     */
    private void compactTiers(int rack, String code, Integer moved, int position) {
        var rows = new ArrayList<>(s.jdbc().queryForList(
                "SELECT shelf_level_id,level_number,level_name FROM shelf_level WHERE rack_id=? AND status<>'INACTIVE'"
                        + " ORDER BY level_number,shelf_level_id", rack));
        if (moved != null) {
            var row = rows.stream().filter(v -> num(v, "shelf_level_id") == moved).findFirst().orElse(null);
            if (row != null) {
                rows.remove(row);
                rows.add(Math.max(0, Math.min(rows.size(), position - 1)), row);
            }
        }
        boolean same = true;
        for (int i = 0; i < rows.size(); i++) same &= num(rows.get(i), "level_number") == i + 1;
        if (same) return;
        // Hai bước để không đụng số đang dùng giữa chừng
        for (int i = 0; i < rows.size(); i++)
            s.jdbc().update("UPDATE shelf_level SET level_number=? WHERE shelf_level_id=?", 500 + i, num(rows.get(i), "shelf_level_id"));
        for (int i = 0; i < rows.size(); i++) {
            var row = rows.get(i);
            int before = num(row, "level_number"), after = i + 1;
            String name = row.get("level_name") == null ? null : row.get("level_name").toString();
            if (name != null && before != after) {
                if (name.equals(tempSpot(code, before))) name = tempSpot(code, after);
                else if (name.equals(code + before)) name = code + after;
            }
            s.jdbc().update("UPDATE shelf_level SET level_number=?,level_name=? WHERE shelf_level_id=?",
                    after, name, num(row, "shelf_level_id"));
        }
    }

    /**
     * Xóa một tầng đã hết hàng. Tầng chưa từng dính tới phiếu, chuyển kệ, kiểm kê hay hàng lỗi thì xóa hẳn.
     * Có lịch sử thì không xóa được dòng (lịch sử trỏ tới nó): ẩn tầng (INACTIVE), giữ tên cũ để lịch sử vẫn đọc đúng,
     * và đổi số tầng sang số ngoài 1–10 để thêm lại tầng cùng số được.
     */
    private void removeTier(int tier, String rackCode) {
        s.jpa().locations().clearRequestsTo(tier);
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

    /** Đặt một Khu tạm vào chỗ trống đầu tiên trên sơ đồ; trả rack_id. */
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

    /**
     * Thêm một ô (tầng) cho kệ, trạng thái AVAILABLE, kèm tên.
     *
     * @param rack   id kệ
     * @param number số tầng
     * @param name   tên ô
     */
    private void addSpot(int rack, int number, String name) {
        var tier = new ShelfLevelEntity();
        tier.rackId = rack;
        tier.levelNumber = number;
        tier.status = "AVAILABLE";
        s.jpa().tiers().rename(s.jpa().tiers().save(tier).shelfLevelId, name);
    }

    /**
     * Sửa vị trí các kệ đang chồng lên nhau hoặc lệch khung trong DB (RackGeometry.normalize),
     * chỉ ghi các kệ thực sự bị dời, kèm audit RACK_LAYOUT_REPAIR.
     *
     * @param a người đang đăng nhập
     */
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

    /**
     * Xếp / chuyển kệ. Kho không đếm số lượng theo kệ: product_location chỉ đánh dấu "màu/size có ở tầng này"
     * (quantity 1 = có, 0 = đã chuyển đi). {@code fromLocationId} = null: thêm tầng cho màu/size (xếp hàng chờ xếp
     * kệ, hoặc để thêm ở một tầng nữa); có {@code fromLocationId}: chuyển từ tầng đó sang tầng đích ({@code toShelfId}
     * = null thì chỉ bỏ khỏi tầng đó). Tổng tồn giữ nguyên.
     */
    public Map<String, Object> move(Account a, Move r) {
        policy.view(a);
        // Family: chỉ gửi yêu cầu, kho chưa đổi cho tới khi chủ cửa hàng xác nhận
        if (!"OWNER".equals(a.role())) return requestMove(a, r);
        s.lock();
        return applyMove(a, r);
    }

    /** Xếp / chuyển thật (chủ cửa hàng làm, hoặc lúc xác nhận yêu cầu của Family). Gọi sau s.lock(). */
    private Map<String, Object> applyMove(Account a, Move r) {

        var old = s.jpa().movements().findByRequestKey("move:" + r.requestKey());

        if (old.isPresent()) {
            var m = old.get();
            Integer target = null;

            if (m.destinationLocationId != null) {
                target = s.jpa().locations().findById(m.destinationLocationId)
                        .orElseThrow(WarehouseLayout::notFound).shelfLevelId;
            }

            if (!Objects.equals(m.detailId, r.detailId())
                    || !Objects.equals(m.sourceLocationId, r.fromLocationId())
                    || !Objects.equals(target, r.toShelfId())) {
                throw invalid("Mã thao tác đã được dùng với nội dung khác.");
            }

            return Map.of("message", "Thao tác đã được xử lý.");
        }

        int stock = s.lockedStock(r.detailId());

        if (r.fromLocationId() == null) {
            if (r.toShelfId() == null) {
                throw invalid("Phải chọn vị trí đích.");
            }
            if (stock <= 0) {
                throw invalid("Màu/size này đã hết hàng nên không xếp lên kệ được.");
            }
        } else {
            var from = s.jpa().locations().lockById(r.fromLocationId()).orElseThrow(WarehouseLayout::notFound);

            if (!Objects.equals(from.detailId, r.detailId()) || from.quantity <= 0) {
                throw invalid("Sản phẩm này hiện không ở vị trí nguồn đã chọn.");
            }

            if (Objects.equals(from.shelfLevelId, r.toShelfId())) {
                throw invalid("Vị trí nguồn và đích phải khác nhau.");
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
                // Family đang xin xếp đúng màu/size này vào tầng này: chủ cửa hàng đã xếp rồi thì bỏ yêu cầu
                if ("PLACE".equals(found.get().pendingAction)) s.jpa().locations().clearRequest(destination);
            }

            if (r.description() != null && !r.description().isBlank()) {
                s.jpa().locations().setDescription(destination, r.description().trim());
            }

            if (r.photoKeys() != null && !r.photoKeys().isEmpty()) {
                attach(a, destination, r.photoKeys());
            }

            // Đánh dấu màu/size có ở tầng đích
            s.jpa().locations().mark(destination, 1);
        }

        // Chuyển đi: màu/size không còn ở tầng nguồn
        if (r.fromLocationId() != null) {
            s.jpa().locations().mark(r.fromLocationId(), 0);
            // Hàng đã rời tầng này: yêu cầu cũ của Family trên dòng này không còn ý nghĩa
            s.jpa().locations().clearRequest(r.fromLocationId());
        }

        // Dòng MOVE: tổng tồn không đổi (quantity_change = 0); movement_quantity = tồn lúc chuyển (chỉ để xem)
        var m = StockAdjustmentEntity.of(r.detailId(), "MOVE", 0, "Sắp xếp vị trí kho", a.id(), "move:" + r.requestKey());
        m.movementQuantity = stock;
        m.sourceLocationId = r.fromLocationId();
        m.destinationLocationId = destination;
        int id = s.jpa().movements().save(m).adjustmentId;

        s.audit(a.id(), "LOCATION_MOVE", id, "");

        return Map.of("message", "Đã cập nhật vị trí; tổng tồn giữ nguyên.");
    }

    /** Tầng còn nhận hàng: kệ đang dùng, tầng đang dùng và còn chỗ (tầng ẩn có status INACTIVE nên cũng bị chặn). */
    public void requireOpenShelf(int shelf) {
        var tier = s.jpa().tiers().findById(shelf).orElseThrow(WarehouseLayout::notFound);
        if (!Objects.equals(rack(tier.rackId).isActive, 1) || !"AVAILABLE".equals(tier.status))
            throw invalid("Chỉ được đưa hàng vào tầng đang hoạt động và còn chỗ.");
    }

    /**
     * Thêm ảnh mới vào vị trí, giữ nguyên các ảnh đang có.
     *
     * @param location id vị trí
     * @param keys     khóa các ảnh đã tải lên
     */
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

    /**
     * SỬA MÔ TẢ VÀ ẢNH của một vị trí hàng. Chủ cửa hàng sửa trực tiếp;
     * thành viên gia đình chỉ gửi yêu cầu chờ chủ cửa hàng xác nhận.
     *
     * @param a  người đang đăng nhập
     * @param id id vị trí
     * @param r  mô tả, ảnh giữ lại, ảnh mới
     * @return kết quả sửa hoặc yêu cầu vừa gửi
     */
    public Map<String, Object> metadata(
            Account a,
            int id,
            WarehouseRequests.Metadata r) {
        policy.view(a);
        if (!"OWNER".equals(a.role())) return requestEdit(a, id, r);
        s.lock();
        return applyMetadata(a, id, r);
    }

    /**
     * Ghi mô tả và ảnh của vị trí: bỏ ảnh không còn giữ, thêm ảnh mới (chỉ giữ được ảnh của chính vị trí này).
     *
     * @param a  người làm
     * @param id id vị trí
     * @param r  mô tả, ảnh giữ lại, ảnh mới
     * @return câu báo đã cập nhật
     */
    private Map<String, Object> applyMetadata(Account a, int id, WarehouseRequests.Metadata r) {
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
        if (!dropped.isEmpty()) {
            s.jpa().media().softDelete(dropped);
            discardPhotosLater(stored.stream().filter(m -> !keep.contains(m.mediaId)).map(m -> keyOf(m.url)).toList());
        }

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

    // ===== Yêu cầu của Family (xếp / chuyển / sửa mô tả - ảnh): chủ cửa hàng xác nhận mới đổi kho =====

    /** Ảnh đề xuất: keep = media_id giữ lại (null = giữ hết), add = ảnh mới (khóa ảnh đã tải lên). */
    private record PendingImages(List<Integer> keep, List<String> add) {}

    private static final com.fasterxml.jackson.databind.ObjectMapper JSON =
            new com.fasterxml.jackson.databind.ObjectMapper();

    /**
     * Đọc danh sách ảnh của một yêu cầu đang chờ (chuỗi JSON {keep, add}).
     *
     * @param json nội dung cột pending_images
     * @return ảnh giữ lại (null = giữ hết) và ảnh mới
     */
    private static PendingImages pendingImages(String json) {
        if (json == null || json.isBlank()) return new PendingImages(null, List.of());
        try {
            var node = JSON.readTree(json);
            List<Integer> keep = null;
            if (node.hasNonNull("keep")) {
                keep = new ArrayList<>();
                for (var k : node.get("keep")) keep.add(k.asInt());
            }
            var add = new ArrayList<String>();
            if (node.has("add")) for (var k : node.get("add")) add.add(k.asText());
            return new PendingImages(keep, add);
        } catch (Exception e) {
            return new PendingImages(null, List.of());
        }
    }

    /**
     * Ghi danh sách ảnh của yêu cầu thành chuỗi JSON {keep, add} (bỏ ảnh mới trùng nhau).
     *
     * @param keep id ảnh giữ lại
     * @param add  khóa ảnh mới
     * @return chuỗi JSON
     */
    private static String pendingImagesJson(List<Integer> keep, List<String> add) {
        var map = new LinkedHashMap<String, Object>();
        map.put("keep", keep);
        map.put("add", add == null ? List.of() : new ArrayList<>(new LinkedHashSet<>(add)));
        try {
            return JSON.writeValueAsString(map);
        } catch (Exception e) {
            throw invalid("Không đọc được danh sách ảnh.");
        }
    }

    /** Mã ảnh từ link đã lưu (…/<32 hex>.jpg); null nếu link không phải ảnh kho. */
    private static String keyOf(String url) {
        if (url == null) return null;
        String key = url.substring(url.lastIndexOf('/') + 1);
        return key.matches("[a-f0-9]{32}\\.(jpg|png|webp)") ? key : null;
    }

    /**
     * Xóa luôn trên Cloudinary các ảnh không còn chỗ nào dùng. Chạy sau khi lưu xong (lưu lỗi thì ảnh giữ nguyên);
     * ảnh còn ở vị trí khác, ảnh lỗi, yêu cầu chờ duyệt hay yêu cầu nhập kho thì không xóa.
     */
    void discardPhotosLater(Collection<String> keys) {
        var list = keys == null ? List.<String>of()
                : keys.stream().filter(Objects::nonNull).filter(photos::onCloudinary).distinct().toList();
        if (list.isEmpty()) return;
        Runnable work = () -> {
            for (var key : list) {
                try {
                    if (!photoInUse(key)) photos.deleteFromCloud(key);
                } catch (RuntimeException e) {
                    org.slf4j.LoggerFactory.getLogger(WarehouseLayout.class).warn("Không xóa được ảnh kho {}: {}", key, e.toString());
                }
            }
        };
        if (org.springframework.transaction.support.TransactionSynchronizationManager.isSynchronizationActive())
            org.springframework.transaction.support.TransactionSynchronizationManager.registerSynchronization(
                    new org.springframework.transaction.support.TransactionSynchronization() {
                        @Override
                        public void afterCommit() {
                            work.run();
                        }
                    });
        else work.run();
    }

    /**
     * Ảnh còn được dùng ở đâu không: trong media, trong yêu cầu vị trí đang chờ, hoặc trong yêu cầu nhập kho.
     * Còn dùng thì không xóa trên Cloudinary.
     *
     * @param key khóa ảnh
     * @return true nếu còn dùng
     */
    private boolean photoInUse(String key) {
        String hex = key.substring(0, key.indexOf('.'));
        Integer used = s.jdbc().queryForObject("""
                SELECT (SELECT COUNT(*) FROM media WHERE deleted_at IS NULL AND (cloud_public_id=? OR url LIKE ?))
                     + (SELECT COUNT(*) FROM product_location WHERE pending_images LIKE ?)
                     + (SELECT COUNT(*) FROM audit_log WHERE action_type=? AND new_value LIKE ?)
                """, Integer.class,
                WarehousePhotos.FOLDER + "/" + hex, "%/" + hex + ".%",
                "%" + hex + "%",
                WarehouseDocuments.RECEIVE_REQUEST, "%" + hex + "%");
        return used == null || used > 0;
    }

    /** Người dùng bỏ ảnh vừa tải lên mà chưa lưu: xóa luôn trên Cloudinary nếu ảnh chưa được dùng ở đâu. */
    public Map<String, Object> discardPhoto(Account a, String key) {
        policy.view(a);
        if (key == null || keyOf("/" + key) == null) throw new ApiException(404, "PHOTO_NOT_FOUND", "Không tìm thấy ảnh.");
        discardPhotosLater(List.of(key));
        return Map.of("message", "Đã bỏ ảnh.");
    }

    /** Bắt buộc mọi ảnh trong danh sách đã được tải lên thật (WarehousePhotos.existing). */
    private void checkPhotos(List<String> keys) {
        if (keys != null) for (var key : keys) photos.existing(key);
    }

    /** Chuỗi rỗng / chỉ khoảng trắng thành null, còn lại bỏ khoảng trắng hai đầu. */
    private static String clean(String text) {
        return text == null || text.isBlank() ? null : text.trim();
    }

    /** Một vị trí chỉ có một yêu cầu đang chờ: còn yêu cầu cũ thì báo lỗi. */
    private static void requireNoRequest(ProductLocationEntity row) {
        if (row.pendingAction != null)
            throw invalid("Hàng ở vị trí này đang có yêu cầu chờ chủ cửa hàng xác nhận."
                    + " Đợi xác nhận hoặc hủy yêu cầu cũ trước.");
    }

    /**
     * Lưu YÊU CẦU của thành viên gia đình lên dòng vị trí (pending_*), báo cho chủ cửa hàng và ghi audit.
     *
     * @param a           người gửi
     * @param id          id vị trí
     * @param action      loại yêu cầu (xếp, chuyển, sửa mô tả - ảnh)
     * @param shelf       tầng đích (nếu có)
     * @param description mô tả đề xuất
     * @param images      ảnh đề xuất dạng JSON
     */
    private void saveRequest(Account a, int id, String action, Integer shelf, String description, String images) {
        s.jdbc().update("UPDATE product_location SET pending_action=?,pending_shelf_level_id=?,pending_description=?,"
                        + "pending_images=?,requested_by=?,requested_at=CURRENT_TIMESTAMP WHERE product_location_id=?",
                action, shelf, description, images, a.id(), id);
        String text = requestText(id);
        s.notifyOwners("product_location", id, "Family đề xuất - chờ xác nhận",
                a.fullName() + " muốn " + text + ".", "WAREHOUSE_LOCATION_REQUEST");
        s.audit(a.id(), "LOCATION_REQUEST", id, action);
    }

    /** Family xin xếp hàng lên tầng (không có nguồn) hoặc chuyển từ một tầng sang tầng khác. */
    private Map<String, Object> requestMove(Account a, Move r) {
        s.lock();
        int stock = s.lockedStock(r.detailId());
        checkPhotos(r.photoKeys());
        String images = r.photoKeys() == null || r.photoKeys().isEmpty() ? null : pendingImagesJson(null, r.photoKeys());

        if (r.fromLocationId() == null) {
            if (r.toShelfId() == null) throw invalid("Phải chọn vị trí đích.");
            if (stock <= 0) throw invalid("Màu/size này đã hết hàng nên không xếp lên kệ được.");
            requireOpenShelf(r.toShelfId());
            var found = s.jpa().locations().lockByDetailAndShelf(r.detailId(), r.toShelfId());
            if (found.isPresent() && found.get().quantity > 0) throw invalid("Màu/size này đã nằm ở tầng đó rồi.");
            ProductLocationEntity row;
            if (found.isPresent()) {
                row = found.get();
                requireNoRequest(row);
            } else {
                // quantity 0 = chưa tính là có hàng ở tầng này cho tới khi chủ cửa hàng xác nhận
                row = new ProductLocationEntity();
                row.detailId = r.detailId();
                row.shelfLevelId = r.toShelfId();
                row.quantity = 0;
                row = s.jpa().locations().saveAndFlush(row);
            }
            saveRequest(a, row.productLocationId, "PLACE", null, clean(r.description()), images);
        } else {
            var from = s.jpa().locations().lockById(r.fromLocationId()).orElseThrow(WarehouseLayout::notFound);
            if (!Objects.equals(from.detailId, r.detailId()) || from.quantity <= 0)
                throw invalid("Sản phẩm này hiện không ở vị trí nguồn đã chọn.");
            if (Objects.equals(from.shelfLevelId, r.toShelfId())) throw invalid("Vị trí nguồn và đích phải khác nhau.");
            if (r.toShelfId() != null) requireOpenShelf(r.toShelfId());
            requireNoRequest(from);
            saveRequest(a, from.productLocationId, "MOVE", r.toShelfId(), clean(r.description()), images);
        }
        return Map.of("message", "Đã gửi, chờ chủ cửa hàng xác nhận. Vị trí trong kho chưa thay đổi.");
    }

    /** Family xin sửa mô tả / ảnh tại một vị trí. */
    private Map<String, Object> requestEdit(Account a, int id, WarehouseRequests.Metadata r) {
        s.lock();
        var row = s.jpa().locations().lockById(id).orElseThrow(WarehouseLayout::notFound);
        if (row.quantity <= 0) throw invalid("Hàng không còn ở vị trí này.");
        requireNoRequest(row);
        var keep = r.keepImageIds() == null ? List.<Integer>of() : r.keepImageIds();
        var stored = storedImages(id);
        for (int image : keep) if (stored.stream().noneMatch(m -> m.mediaId == image)) throw notFound();
        checkPhotos(r.photoKeys());
        var add = r.photoKeys() == null ? List.<String>of() : r.photoKeys();
        if (keep.size() + new LinkedHashSet<>(add).size() > MAX_IMAGES) throw invalid("Mỗi vị trí tối đa 8 ảnh.");
        saveRequest(a, id, "EDIT", null, clean(r.description()), pendingImagesJson(keep, add));
        return Map.of("message", "Đã gửi, chờ chủ cửa hàng xác nhận. Mô tả và ảnh chưa thay đổi.");
    }

    /** Câu mô tả yêu cầu, ví dụ "chuyển Áo Polo · đen · S từ Khu Để Quần · 3 sang C2". */
    private String requestText(int id) {
        var row = s.one(s.withTierLabel("""
                SELECT l.pending_action,p.product_name,d.color,d.size,TIER_LABEL AS here,
                  (SELECT COALESCE(NULLIF(TRIM(t2.level_name),''),CONCAT(r2.rack_code,t2.level_number))
                     FROM shelf_level t2 JOIN rack r2 ON r2.rack_id=t2.rack_id
                    WHERE t2.shelf_level_id=l.pending_shelf_level_id) AS target
                FROM product_location l
                JOIN product_detail d ON d.detail_id=l.detail_id JOIN product p ON p.product_id=d.product_id
                JOIN shelf_level t ON t.shelf_level_id=l.shelf_level_id JOIN rack r ON r.rack_id=t.rack_id
                WHERE l.product_location_id=?
                """), id);
        String item = row.get("product_name") + " · " + row.get("color") + " · " + row.get("size");
        return switch (String.valueOf(row.get("pending_action"))) {
            case "PLACE" -> "xếp " + item + " lên " + row.get("here");
            case "MOVE" -> row.get("target") == null
                    ? "bỏ " + item + " khỏi " + row.get("here")
                    : "chuyển " + item + " từ " + row.get("here") + " sang " + row.get("target");
            default -> "sửa mô tả / ảnh của " + item + " tại " + row.get("here");
        };
    }

    /** Chủ cửa hàng xác nhận yêu cầu: lúc này kho mới đổi (kiểm tra lại tầng còn chỗ, còn hàng...). */
    public Map<String, Object> approveRequest(Account a, int id) {
        policy.owner(a);
        s.lock();
        var row = s.jpa().locations().lockById(id).orElseThrow(WarehouseLayout::notFound);
        if (row.pendingAction == null) throw invalid("Yêu cầu này không còn, có thể đã được xử lý.");
        String action = row.pendingAction, text = requestText(id), description = row.pendingDescription;
        Integer requester = row.requestedBy, target = row.pendingShelfLevelId, detail = row.detailId, shelf = row.shelfLevelId;
        var images = pendingImages(row.pendingImages);
        s.jpa().locations().clearRequest(id);
        String key = UUID.randomUUID().toString();
        switch (action) {
            case "PLACE" -> applyMove(a, new Move(detail, null, shelf, description, images.add(), key));
            case "MOVE" -> applyMove(a, new Move(detail, id, target, description, images.add(), key));
            default -> {
                // Ảnh chủ cửa hàng đã xóa sau khi Family gửi thì bỏ qua
                var stored = storedImages(id).stream().map(m -> m.mediaId).toList();
                var keep = images.keep() == null ? stored : images.keep().stream().filter(stored::contains).toList();
                applyMetadata(a, id, new WarehouseRequests.Metadata(description, keep, images.add()));
            }
        }
        if (requester != null && requester != a.id())
            s.jpa().notices().toUser(requester, "Chủ cửa hàng đã xác nhận", "Đã " + text + ".",
                    "WAREHOUSE_LOCATION_APPROVED", "product_location", id);
        s.audit(a.id(), "LOCATION_REQUEST_APPROVE", id, action);
        return Map.of("message", "Đã xác nhận: " + text + ".");
    }

    /** Hủy yêu cầu (chủ cửa hàng, hoặc chính người gửi). Không cần lý do; kho không đổi. */
    public Map<String, Object> cancelRequest(Account a, int id) {
        policy.view(a);
        s.lock();
        var row = s.jpa().locations().lockById(id).orElseThrow(WarehouseLayout::notFound);
        if (row.pendingAction == null) throw invalid("Yêu cầu này không còn, có thể đã được xử lý.");
        boolean owner = "OWNER".equals(a.role());
        if (!owner && !Objects.equals(row.requestedBy, a.id()))
            throw new ApiException(403, "WAREHOUSE_FORBIDDEN", "Chỉ người gửi yêu cầu hoặc chủ cửa hàng được hủy.");
        String text = requestText(id), action = row.pendingAction;
        Integer requester = row.requestedBy;
        var images = pendingImages(row.pendingImages);
        s.jpa().locations().clearRequest(id);
        // Ảnh Family đã tải cho yêu cầu này: yêu cầu bị hủy thì xóa luôn trên Cloudinary
        discardPhotosLater(images.add());
        if (owner && requester != null && requester != a.id())
            s.jpa().notices().toUser(requester, "Chủ cửa hàng không đồng ý",
                    "Không " + text + ". Vị trí trong kho giữ nguyên.", "WAREHOUSE_LOCATION_DECLINED", "product_location", id);
        s.audit(a.id(), "LOCATION_REQUEST_CANCEL", id, action);
        return Map.of("message", "Đã hủy yêu cầu. Vị trí trong kho giữ nguyên.");
    }

    /**
     * 50 thông báo kho mới nhất của người đang đăng nhập (loại WAREHOUSE_*).
     *
     * @param a người đang đăng nhập
     * @return danh sách thông báo
     */
    public List<Map<String, Object>> notices(Account a) {
        policy.view(a);

        // SQL_v4: mỗi người nhận một dòng notification; user_notification_id giữ tên cũ cho giao diện
        return s.jpa().notices()
                .findTop50ByUserIdAndTypeStartingWithOrderByNotificationIdDesc(a.id(), "WAREHOUSE_")
                .stream()
                .map(WarehouseNotice::row)
                .toList();
    }

    /**
     * Đánh dấu một thông báo kho của người đang đăng nhập là đã đọc.
     *
     * @param a  người đang đăng nhập
     * @param id id thông báo
     */
    public void readNotice(Account a, int id) {
        policy.view(a);

        s.jpa().notices().read(id, a.id());
    }
}
