package com.thors.module.warehouse.service;

import static org.junit.jupiter.api.Assertions.*;

import com.thors.common.ApiException;
import com.thors.module.account.entity.Account;
import com.thors.module.warehouse.dto.WarehouseRequests.Move;
import com.thors.module.warehouse.dto.WarehouseRequests.Rack;
import com.thors.module.warehouse.dto.WarehouseRequests.RelativeRack;
import com.thors.module.warehouse.dto.WarehouseRequests.Tier;
import com.thors.module.warehouse.repository.WarehouseStore;
import java.math.BigDecimal;
import java.nio.file.Path;
import java.util.*;
import java.util.function.Supplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabase;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabaseBuilder;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabaseType;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Unit test cho WarehouseLayout (sơ đồ kho: kệ, tầng và xếp/chuyển hàng giữa các tầng) theo sheet
 * "WarehouseLayout" của Report-5.1_Unit Test. Chạy trên H2 trong bộ nhớ (warehouse-flow-schema.sql),
 * không đụng DB thật.
 * Dữ liệu ban đầu: kệ A tại (40,40) có 2 tầng A1, A2; kệ B tại (254,40) có 1 tầng B1 (sát cạnh A, cách
 * đúng 24 px); biến thể #1 tồn 10, trong đó 4 cái nằm ở A1 → còn 6 cái "chưa xếp".
 * Kích thước kệ: rộng 190, khoảng cách tối thiểu 24, cao 134 + 44 × số tầng − 4; sơ đồ 0–1800.
 * Loại: N = Normal, A = Abnormal, B = Boundary.
 */
@DisplayName("WarehouseLayout Unit Test")
class WarehouseLayoutUnitTest {
  private static final Account OWNER = account(1, "OWNER");
  private static final Account FAMILY = account(2, "FAMILY_MEMBER");
  private static final Account CUSTOMER = account(3, "CUSTOMER");

  @TempDir Path photosDir;
  private EmbeddedDatabase database;
  private JdbcTemplate db;
  private TransactionTemplate tx;
  private WarehouseLayout layout;
  private int rackA;
  private int rackB;
  private int tierA1;
  private int tierA2;
  private int tierB1;
  private int placeA1;

  private static Account account(int id, String role) {
    return new Account(id, role, "U" + id, "", "u" + id + "@example.com", null, null, null, "ACTIVE", null, null, null, 0, null);
  }

  @BeforeEach
  void setup() {
    // Tên cột chữ thường như MySQL (RackGeometry chép dòng sang LinkedHashMap theo tên cột).
    database = new EmbeddedDatabaseBuilder()
        .setName("layout" + UUID.randomUUID().toString().replace("-", "") + ";DATABASE_TO_LOWER=TRUE")
        .setType(EmbeddedDatabaseType.H2)
        .addScript("classpath:/warehouse-flow-schema.sql")
        .build();
    db = new JdbcTemplate(database);
    tx = new TransactionTemplate(new DataSourceTransactionManager(database));
    db.execute("ALTER TABLE rack ADD (zone VARCHAR(50), coordinate_x DECIMAL(8,2) NOT NULL DEFAULT 40,"
        + " coordinate_y DECIMAL(8,2) NOT NULL DEFAULT 40, is_active TINYINT NOT NULL DEFAULT 1)");
    db.execute("ALTER TABLE shelf_level ADD (status VARCHAR(20) NOT NULL DEFAULT 'AVAILABLE',"
        + " is_active TINYINT NOT NULL DEFAULT 1, level_name VARCHAR(50))");
    db.execute("""
        CREATE TABLE product_location_image (product_location_image_id INT AUTO_INCREMENT PRIMARY KEY, product_location_id INT NOT NULL,
          image_url VARCHAR(500) NOT NULL, cloud_public_id VARCHAR(255), deleted_at TIMESTAMP)""");
    db.execute("""
        ALTER TABLE stock_adjustment ADD (request_status VARCHAR(20), request_shelf_id INT, request_note VARCHAR(2000),
          request_photo_keys VARCHAR(400), decided_by INT, decided_at TIMESTAMP)""");
    rackA = newRack("A", 40, 40);
    rackB = newRack("B", 254, 40);
    tierA1 = newTier(rackA, 1);
    tierA2 = newTier(rackA, 2);
    tierB1 = newTier(rackB, 1);
    db.update("UPDATE product_detail SET stock_quantity=10 WHERE detail_id=1");
    db.update("INSERT INTO product_location(detail_id,shelf_level_id,quantity) VALUES(1,?,4)", tierA1);
    placeA1 = db.queryForObject("SELECT MAX(product_location_id) FROM product_location", Integer.class);
    var store = new WarehouseStore(db);
    layout = new WarehouseLayout(store, new WarehousePolicy(), new WarehousePhotos(photosDir.toString()));
  }

  @AfterEach
  void cleanup() {
    database.shutdown();
  }

  private int newRack(String code, double x, double y) {
    db.update("INSERT INTO rack(rack_code,coordinate_x,coordinate_y) VALUES(?,?,?)", code, x, y);
    return db.queryForObject("SELECT MAX(rack_id) FROM rack", Integer.class);
  }

  private int newTier(int rack, int number) {
    db.update("INSERT INTO shelf_level(rack_id,level_number) VALUES(?,?)", rack, number);
    return db.queryForObject("SELECT MAX(shelf_level_id) FROM shelf_level", Integer.class);
  }

  private <T> T run(Supplier<T> action) {
    return tx.execute(status -> action.get());
  }

  private ApiException fails(Runnable action) {
    return assertThrows(ApiException.class, () -> run(() -> {
      action.run();
      return null;
    }));
  }

  private static void conflict(ApiException e, String part) {
    assertEquals(409, e.status);
    assertEquals("WAREHOUSE_CONFLICT", e.code);
    assertTrue(e.getMessage().contains(part), e.getMessage());
  }

  private static void forbidden(ApiException e) {
    assertEquals(403, e.status);
    assertEquals("WAREHOUSE_FORBIDDEN", e.code);
    assertEquals("Bạn không có quyền thực hiện thao tác kho này.", e.getMessage());
  }

  private static void notFound(ApiException e) {
    assertEquals(404, e.status);
    assertEquals("NOT_FOUND", e.code);
    assertEquals("Không tìm thấy dữ liệu kho.", e.getMessage());
  }

  private static double d(Object v) {
    return ((Number) v).doubleValue();
  }

  private Map<String, Object> rackRow(int id) {
    return db.queryForMap("SELECT * FROM rack WHERE rack_id=?", id);
  }

  private long rackCount() {
    return db.queryForObject("SELECT COUNT(*) FROM rack", Long.class);
  }

  private long tierCount(int rack) {
    return db.queryForObject("SELECT COUNT(*) FROM shelf_level WHERE rack_id=?", Long.class, rack);
  }

  private long audits(String action) {
    return db.queryForObject("SELECT COUNT(*) FROM audit_log WHERE action_type=?", Long.class, action);
  }

  /** Số lượng biến thể #1 đang nằm trên một tầng. */
  private int at(int tier) {
    return db.queryForObject("SELECT COALESCE(SUM(quantity),0) FROM product_location WHERE detail_id=1 AND shelf_level_id=?",
        Integer.class, tier);
  }

  private int stock() {
    return db.queryForObject("SELECT stock_quantity FROM product_detail WHERE detail_id=1", Integer.class);
  }

  private long moves() {
    return db.queryForObject("SELECT COUNT(*) FROM stock_adjustment WHERE movement_type='MOVE'", Long.class);
  }

  private static Rack rack(String code, double x, double y, boolean active) {
    return new Rack(code, "Khu 1", BigDecimal.valueOf(x), BigDecimal.valueOf(y), active);
  }

  private static Move move(Integer from, Integer to, int qty, String key) {
    return new Move(1, from, to, qty, null, null, key);
  }

  private static Move move(Integer from, Integer to, int qty) {
    return move(from, to, qty, UUID.randomUUID().toString());
  }

  @Nested
  @DisplayName("snapshot(Account a)")
  class Snapshot {
    @Test
    @DisplayName("UTC001 - N - Owner xem sơ đồ: đủ kệ, tầng, vị trí hàng và số hàng đã/chưa xếp")
    @SuppressWarnings("unchecked")
    void utc001() {
      var map = run(() -> layout.snapshot(OWNER));
      assertEquals(2, ((List<?>) map.get("racks")).size());
      assertEquals(3, ((List<?>) map.get("tiers")).size());
      assertEquals(1, ((List<?>) map.get("locations")).size());
      var variant = ((List<Map<String, Object>>) map.get("variants")).stream()
          .filter(v -> ((Number) v.get("detail_id")).intValue() == 1).findFirst().orElseThrow();
      assertEquals(4, ((Number) variant.get("assigned_quantity")).intValue());
      assertEquals(6, ((Number) variant.get("unassigned_quantity")).intValue());
    }

    @Test
    @DisplayName("UTC002 - N - Thành viên gia đình (Family) cũng xem được sơ đồ kho")
    void utc002() {
      var map = run(() -> layout.snapshot(FAMILY));
      assertEquals(2, ((List<?>) map.get("racks")).size());
    }

    @Test
    @DisplayName("UTC003 - N - Kệ lưu bị chồng lên nhau được tính lại tọa độ khi hiển thị, DB không đổi")
    @SuppressWarnings("unchecked")
    void utc003() {
      db.update("UPDATE rack SET coordinate_x=100 WHERE rack_id=?", rackB);
      var racks = (List<Map<String, Object>>) run(() -> layout.snapshot(OWNER)).get("racks");
      var b = racks.stream().filter(r -> "B".equals(r.get("rack_code"))).findFirst().orElseThrow();
      assertEquals(254.0, d(b.get("coordinate_x")));
      assertEquals(40.0, d(b.get("coordinate_y")));
      assertEquals(100.0, d(rackRow(rackB).get("coordinate_x")), "xem sơ đồ không ghi DB");
    }

    @Test
    @DisplayName("UTC004 - A - Khách hàng (CUSTOMER) xem sơ đồ kho → 403")
    void utc004() {
      forbidden(fails(() -> layout.snapshot(CUSTOMER)));
    }
  }

  @Nested
  @DisplayName("saveRack(Account a, Integer id, Rack r)")
  class SaveRack {
    @Test
    @DisplayName("UTC005 - N - Owner thêm kệ mới ở chỗ trống: lưu kệ (mã được cắt khoảng trắng) và ghi audit")
    void utc005() {
      var row = run(() -> layout.saveRack(OWNER, null, rack(" C ", 700, 600, true)));
      assertEquals("C", row.get("rack_code"));
      assertEquals(700.0, d(row.get("coordinate_x")));
      assertEquals(600.0, d(row.get("coordinate_y")));
      assertEquals(3, rackCount());
      assertEquals(1, audits("RACK_SAVE"));
    }

    @Test
    @DisplayName("UTC006 - B - Kệ mới đặt dưới kệ A cách đúng 24 px (y = 282) → hợp lệ")
    void utc006() {
      // Kệ A 2 tầng cao 218: 40 + 218 + 24 = 282.
      var row = run(() -> layout.saveRack(OWNER, null, rack("C", 40, 282, true)));
      assertEquals(282.0, d(row.get("coordinate_y")));
      assertEquals(3, rackCount());
      assertEquals(1, audits("RACK_SAVE"));
    }

    @Test
    @DisplayName("UTC007 - B - Kệ mới đặt dưới kệ A chỉ cách 23 px (y = 281) → 409 chồng kệ")
    void utc007() {
      conflict(fails(() -> layout.saveRack(OWNER, null, rack("C", 40, 281, true))), "chồng lên kệ A");
      assertEquals(2, rackCount());
    }

    @Test
    @DisplayName("UTC008 - A - Mã kệ trùng (không phân biệt hoa thường, 'a' trùng 'A') → 409")
    void utc008() {
      conflict(fails(() -> layout.saveRack(OWNER, null, rack("a", 700, 600, true))), "đã tồn tại");
      assertEquals(2, rackCount());
    }

    @Test
    @DisplayName("UTC009 - N - Owner sửa kệ B đang trống: đổi khu và ẩn kệ")
    void utc009() {
      var row = run(() -> layout.saveRack(OWNER, rackB, new Rack("B", "Khu 2", BigDecimal.valueOf(254), BigDecimal.valueOf(40), false)));
      assertEquals("Khu 2", row.get("zone"));
      assertEquals(0, ((Number) rackRow(rackB).get("is_active")).intValue());
      assertEquals(1, audits("RACK_SAVE"));
    }

    @Test
    @DisplayName("UTC010 - A - Ẩn kệ A khi còn 4 sản phẩm trên kệ → 409, kệ vẫn hoạt động")
    void utc010() {
      conflict(fails(() -> layout.saveRack(OWNER, rackA, rack("A", 40, 40, false))), "Chỉ được ẩn kệ");
      assertEquals(1, ((Number) rackRow(rackA).get("is_active")).intValue());
    }

    @Test
    @DisplayName("UTC011 - A - Thành viên gia đình thêm kệ → 403 (chỉ Owner)")
    void utc011() {
      forbidden(fails(() -> layout.saveRack(FAMILY, null, rack("C", 700, 600, true))));
      assertEquals(2, rackCount());
    }
  }

  @Nested
  @DisplayName("saveRelativeRack(Account a, Integer id, RelativeRack r)")
  class SaveRelativeRack {
    @Test
    @DisplayName("UTC012 - N - Thêm kệ mới bên phải kệ B → đặt tại (468, 40)")
    void utc012() {
      var row = run(() -> layout.saveRelativeRack(OWNER, null, new RelativeRack("C", null, true, rackB, "RIGHT")));
      assertEquals(468.0, d(row.get("coordinate_x")));
      assertEquals(40.0, d(row.get("coordinate_y")));
      assertEquals(3, rackCount());
      assertEquals(1, audits("RACK_SAVE"));
    }

    @Test
    @DisplayName("UTC013 - N - Thêm kệ bên trái kệ A (sát mép): các kệ cũ dịch sang phải 214 px để chừa chỗ")
    void utc013() {
      var row = run(() -> layout.saveRelativeRack(OWNER, null, new RelativeRack("C", null, true, rackA, "LEFT")));
      assertEquals(40.0, d(row.get("coordinate_x")));
      assertEquals(254.0, d(rackRow(rackA).get("coordinate_x")));
      assertEquals(468.0, d(rackRow(rackB).get("coordinate_x")));
      assertEquals(2, audits("RACK_LAYOUT_SHIFT"));
      assertEquals(1, audits("RACK_SAVE"));
    }

    @Test
    @DisplayName("UTC014 - A - Thêm kệ bên phải kệ A nhưng chỗ đó đã có kệ B → 409")
    void utc014() {
      conflict(fails(() -> layout.saveRelativeRack(OWNER, null, new RelativeRack("C", null, true, rackA, "RIGHT"))),
          "đã có kệ B");
      assertEquals(2, rackCount());
    }

    @Test
    @DisplayName("UTC015 - B - Kệ B ở x = 1586: kệ mới bên phải nằm đúng mép sơ đồ x = 1800 → hợp lệ")
    void utc015() {
      db.update("UPDATE rack SET coordinate_x=1586 WHERE rack_id=?", rackB);
      var row = run(() -> layout.saveRelativeRack(OWNER, null, new RelativeRack("C", null, true, rackB, "RIGHT")));
      assertEquals(1800.0, d(row.get("coordinate_x")));
      assertEquals(1, audits("RACK_SAVE"));
    }

    @Test
    @DisplayName("UTC016 - B - Kệ B ở x = 1587: kệ mới bên phải ra ngoài sơ đồ (x = 1801) → 409")
    void utc016() {
      db.update("UPDATE rack SET coordinate_x=1587 WHERE rack_id=?", rackB);
      conflict(fails(() -> layout.saveRelativeRack(OWNER, null, new RelativeRack("C", null, true, rackB, "RIGHT"))),
          "Không đủ chỗ");
      assertEquals(2, rackCount());
    }

    @Test
    @DisplayName("UTC017 - A - Mã trùng khi thêm kệ bên trái: báo 409 và các kệ cũ không bị dịch")
    void utc017() {
      conflict(fails(() -> layout.saveRelativeRack(OWNER, null, new RelativeRack("b", null, true, rackA, "LEFT"))),
          "đã tồn tại");
      assertEquals(40.0, d(rackRow(rackA).get("coordinate_x")));
      assertEquals(254.0, d(rackRow(rackB).get("coordinate_x")));
    }

    @Test
    @DisplayName("UTC018 - A - Chọn \"kệ đầu tiên\" (FIRST) khi kho đã có kệ → 409")
    void utc018() {
      conflict(fails(() -> layout.saveRelativeRack(OWNER, null, new RelativeRack("C", null, true, null, "FIRST"))),
          "Kho đã có kệ");
    }

    @Test
    @DisplayName("UTC019 - A - Thành viên gia đình thêm kệ theo hướng → 403")
    void utc019() {
      forbidden(fails(() -> layout.saveRelativeRack(FAMILY, null, new RelativeRack("C", null, true, rackB, "RIGHT"))));
    }
  }

  @Nested
  @DisplayName("tidyRacks(Account a)")
  class TidyRacks {
    @Test
    @DisplayName("UTC020 - N - Owner xếp gọn: các kệ xếp lại thành hàng từ (40, 40) theo mã kệ")
    void utc020() {
      db.update("UPDATE rack SET coordinate_x=900, coordinate_y=700 WHERE rack_id=?", rackA);
      db.update("UPDATE rack SET coordinate_x=500, coordinate_y=500 WHERE rack_id=?", rackB);
      var result = run(() -> layout.tidyRacks(OWNER));
      assertEquals("Đã xếp gọn theo hàng.", result.get("message"));
      assertEquals(40.0, d(rackRow(rackA).get("coordinate_x")));
      assertEquals(40.0, d(rackRow(rackA).get("coordinate_y")));
      assertEquals(254.0, d(rackRow(rackB).get("coordinate_x")));
      assertEquals(40.0, d(rackRow(rackB).get("coordinate_y")));
      assertEquals(2, audits("RACK_LAYOUT_TIDY"));
    }

    @Test
    @DisplayName("UTC021 - A - Thành viên gia đình xếp gọn kho → 403")
    void utc021() {
      forbidden(fails(() -> layout.tidyRacks(FAMILY)));
    }
  }

  @Nested
  @DisplayName("saveTier(Account a, int rack, Integer id, Tier r)")
  class SaveTier {
    @Test
    @DisplayName("UTC022 - N - Owner thêm tầng 3 cho kệ A")
    void utc022() {
      var row = run(() -> layout.saveTier(OWNER, rackA, null, new Tier(3, "AVAILABLE", true, null)));
      assertEquals(3, ((Number) row.get("level_number")).intValue());
      assertEquals("AVAILABLE", row.get("status"));
      assertEquals(3, tierCount(rackA));
      assertEquals(1, audits("TIER_SAVE"));
    }

    @Test
    @DisplayName("UTC023 - N - Owner sửa tầng A2: đổi trạng thái FULL và đặt tên (gộp khoảng trắng thừa)")
    void utc023() {
      var row = run(() -> layout.saveTier(OWNER, rackA, tierA2, new Tier(2, "FULL", true, "  Góc   cửa ")));
      assertEquals("FULL", row.get("status"));
      assertEquals("Góc cửa", row.get("level_name"));
      assertEquals(1, audits("TIER_SAVE"));
    }

    @Test
    @DisplayName("UTC024 - A - Ẩn tầng A1 khi còn 4 sản phẩm trên tầng → 409")
    void utc024() {
      conflict(fails(() -> layout.saveTier(OWNER, rackA, tierA1, new Tier(1, "AVAILABLE", false, null))), "Chỉ được ẩn tầng");
      assertEquals(1, db.queryForObject("SELECT is_active FROM shelf_level WHERE shelf_level_id=?", Integer.class, tierA1));
    }

    @Test
    @DisplayName("UTC025 - A - Sửa tầng B1 nhưng gửi kèm kệ A (tầng không thuộc kệ) → 404")
    void utc025() {
      notFound(fails(() -> layout.saveTier(OWNER, rackA, tierB1, new Tier(1, "FULL", true, null))));
      assertEquals("AVAILABLE", db.queryForObject("SELECT status FROM shelf_level WHERE shelf_level_id=?", String.class, tierB1));
    }

    @Test
    @DisplayName("UTC026 - A - Thêm tầng làm kệ A cao lên, chồng lên kệ C ngay bên dưới → 409, không thêm tầng")
    void utc026() {
      newRack("C", 40, 282);
      conflict(fails(() -> layout.saveTier(OWNER, rackA, null, new Tier(3, "AVAILABLE", true, null))), "chồng lên kệ C");
      assertEquals(2, tierCount(rackA));
    }

    @Test
    @DisplayName("UTC027 - A - Thành viên gia đình thêm tầng → 403")
    void utc027() {
      forbidden(fails(() -> layout.saveTier(FAMILY, rackA, null, new Tier(3, "AVAILABLE", true, null))));
      assertEquals(2, tierCount(rackA));
    }
  }

  @Nested
  @DisplayName("move(Account a, Move r)")
  class MoveGoods {
    @Test
    @DisplayName("UTC028 - N - Xếp 2 sản phẩm chưa xếp lên tầng A2: tạo vị trí mới, ghi phiếu MOVE, tổng tồn không đổi")
    void utc028() {
      var result = run(() -> layout.move(OWNER, new Move(1, null, tierA2, 2, " Góc phải ", null, UUID.randomUUID().toString())));
      assertEquals("Đã cập nhật vị trí; tổng tồn giữ nguyên.", result.get("message"));
      assertEquals(2, at(tierA2));
      assertEquals(4, at(tierA1));
      assertEquals(10, stock());
      assertEquals("Góc phải", db.queryForObject(
          "SELECT description FROM product_location WHERE detail_id=1 AND shelf_level_id=?", String.class, tierA2));
      assertEquals(1, moves());
      assertEquals(0, db.queryForObject("SELECT quantity_change FROM stock_adjustment WHERE movement_type='MOVE'", Integer.class));
      assertEquals(1, audits("LOCATION_MOVE"));
    }

    @Test
    @DisplayName("UTC029 - B - Xếp đúng toàn bộ 6 sản phẩm chưa xếp lên tầng B1 → thành công")
    void utc029() {
      var result = run(() -> layout.move(OWNER, move(null, tierB1, 6)));
      assertEquals("Đã cập nhật vị trí; tổng tồn giữ nguyên.", result.get("message"));
      assertEquals(6, at(tierB1));
      assertEquals(10, stock());
      assertEquals(1, audits("LOCATION_MOVE"));
    }

    @Test
    @DisplayName("UTC030 - B - Xếp 7 sản phẩm khi chỉ còn 6 chưa xếp → 409")
    void utc030() {
      conflict(fails(() -> layout.move(OWNER, move(null, tierB1, 7))), "Không đủ hàng chưa xếp vị trí");
      assertEquals(0, at(tierB1));
      assertEquals(0, moves());
    }

    @Test
    @DisplayName("UTC031 - B - Chuyển hết 4 sản phẩm từ A1 sang A2 → A1 còn 0, A2 có 4")
    void utc031() {
      var result = run(() -> layout.move(OWNER, move(placeA1, tierA2, 4)));
      assertEquals("Đã cập nhật vị trí; tổng tồn giữ nguyên.", result.get("message"));
      assertEquals(0, at(tierA1));
      assertEquals(4, at(tierA2));
      assertEquals(10, stock());
      assertEquals(1, audits("LOCATION_MOVE"));
    }

    @Test
    @DisplayName("UTC032 - B - Chuyển 5 sản phẩm từ A1 khi A1 chỉ có 4 → 409")
    void utc032() {
      conflict(fails(() -> layout.move(OWNER, move(placeA1, tierA2, 5))), "Vị trí nguồn không đủ");
      assertEquals(4, at(tierA1));
    }

    @Test
    @DisplayName("UTC033 - A - Nơi lấy và nơi đặt cùng là tầng A1 → 409")
    void utc033() {
      conflict(fails(() -> layout.move(OWNER, move(placeA1, tierA1, 1))), "khác nhau");
    }

    @Test
    @DisplayName("UTC034 - A - Tầng đích đang FULL (không còn chỗ) → 409")
    void utc034() {
      db.update("UPDATE shelf_level SET status='FULL' WHERE shelf_level_id=?", tierA2);
      conflict(fails(() -> layout.move(OWNER, move(placeA1, tierA2, 1))), "tầng đang hoạt động");
      assertEquals(4, at(tierA1));
    }

    @Test
    @DisplayName("UTC035 - N - Đưa 1 sản phẩm từ A1 về \"Chưa xếp\" (không chọn tầng đích)")
    void utc035() {
      var result = run(() -> layout.move(OWNER, move(placeA1, null, 1)));
      assertEquals("Đã cập nhật vị trí; tổng tồn giữ nguyên.", result.get("message"));
      assertEquals(3, at(tierA1));
      assertEquals(10, stock());
      assertNull(db.queryForObject("SELECT destination_location_id FROM stock_adjustment WHERE movement_type='MOVE'", Integer.class));
      assertEquals(1, audits("LOCATION_MOVE"));
    }

    @Test
    @DisplayName("UTC036 - N - Gửi lại cùng requestKey, cùng nội dung → trả kết quả cũ, hàng chỉ chuyển một lần")
    void utc036() {
      String key = UUID.randomUUID().toString();
      run(() -> layout.move(OWNER, move(placeA1, tierA2, 2, key)));
      var again = run(() -> layout.move(OWNER, move(placeA1, tierA2, 2, key)));
      assertEquals("Thao tác đã được xử lý.", again.get("message"));
      assertEquals(2, at(tierA1));
      assertEquals(2, at(tierA2));
      assertEquals(1, moves());
      assertEquals(1, audits("LOCATION_MOVE"), "lần gửi lại không ghi thêm log");
    }

    @Test
    @DisplayName("UTC037 - A - Dùng lại requestKey cũ với số lượng khác → 409")
    void utc037() {
      String key = UUID.randomUUID().toString();
      run(() -> layout.move(OWNER, move(placeA1, tierA2, 2, key)));
      conflict(fails(() -> layout.move(OWNER, move(placeA1, tierA2, 3, key))), "nội dung khác");
      assertEquals(2, at(tierA2));
      assertEquals(1, moves());
    }

    @Test
    @DisplayName("UTC038 - A - Thành viên gia đình chuyển hàng trực tiếp → 403 (phải gửi yêu cầu)")
    void utc038() {
      forbidden(fails(() -> layout.move(FAMILY, move(placeA1, tierA2, 1))));
      assertEquals(4, at(tierA1));
    }
  }
}
