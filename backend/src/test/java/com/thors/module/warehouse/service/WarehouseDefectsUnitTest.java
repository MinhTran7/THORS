package com.thors.module.warehouse.service;

import static org.junit.jupiter.api.Assertions.*;

import com.thors.common.ApiException;
import com.thors.module.account.entity.Account;
import com.thors.module.warehouse.repository.WarehouseStore;
import java.nio.file.Files;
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
import com.thors.common.StandaloneJpa;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabase;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabaseBuilder;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabaseType;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Unit test cho WarehouseDefects (hàng lỗi, trang 9) theo sheet "WarehouseDefects" của
 * Report-5.1_Unit Test. Chạy trên H2 nhúng (warehouse-flow-schema.sql): xem mẫu lỗi, báo lỗi theo mã
 * chung của biến thể, sửa xong, bỏ hẳn (chỉ chủ cửa hàng, trừ tồn), danh sách hàng lỗi.
 * Dữ liệu mẫu: Áo thun Đen M (biến thể #1, mã TH000001) tồn 5, trong đó 2 chiếc ở ô A1, 3 chiếc chưa xếp.
 * Loại: N = Normal, A = Abnormal, B = Boundary.
 */
@DisplayName("WarehouseDefects Unit Test")
class WarehouseDefectsUnitTest {
  private static final Account OWNER = account(1, "OWNER");
  private static final Account FAMILY = account(2, "FAMILY_MEMBER");
  private static final Account CUSTOMER = account(4, "CUSTOMER");
  private static final String PHOTO = "0123456789abcdef0123456789abcdef.jpg";

  @TempDir Path photosDir;

  private EmbeddedDatabase database;
  private JdbcTemplate db;
  private TransactionTemplate tx;
  private WarehouseDefects defects;

  private static Account account(int id, String role) {
    return new Account(id, role, "U" + id, "", "u" + id + "@example.com", null, null, null, "ACTIVE", null, null, null, 0, null);
  }

  @BeforeEach
  void setup() throws Exception {
    database = new EmbeddedDatabaseBuilder()
        .generateUniqueName(true)
        .setType(EmbeddedDatabaseType.H2)
        .addScript("classpath:/warehouse-flow-schema.sql")
        .build();
    db = new JdbcTemplate(database);
    tx = new TransactionTemplate(StandaloneJpa.transactions(database));
    Files.writeString(photosDir.resolve(PHOTO), "jpg");
    defects = new WarehouseDefects(new WarehouseStore(db), new WarehousePolicy(), new WarehousePhotos(photosDir.toString()));
    db.update("INSERT INTO rack(rack_id,rack_code) VALUES(1,'A')");
    db.update("INSERT INTO shelf_level(shelf_level_id,rack_id,level_number) VALUES(1,1,1)");
    db.update("UPDATE product_detail SET stock_quantity=5,barcode='TH000001' WHERE detail_id=1");
    db.update("INSERT INTO product_location(detail_id,shelf_level_id,quantity) VALUES(1,1,1)"); // A1 ghi đang để màu/size này
  }

  @AfterEach
  void cleanup() {
    database.shutdown();
  }

  // ---------- helper ----------

  private <T> T run(Supplier<T> action) {
    return tx.execute(status -> action.get());
  }

  private ApiException fails(Runnable action) {
    return assertThrows(ApiException.class, () -> run(() -> {
      action.run();
      return null;
    }));
  }

  private static void error(ApiException e, int status, String code) {
    assertEquals(status, e.status);
    assertEquals(code, e.code);
  }

  private static void error(ApiException e, int status, String code, String message) {
    error(e, status, code);
    assertEquals(message, e.getMessage());
  }

  private int audits(String action) {
    return rows("SELECT COUNT(*) FROM audit_log WHERE action_type=?", action);
  }

  private int stock(int detail) {
    return db.queryForObject("SELECT stock_quantity FROM product_detail WHERE detail_id=?", Integer.class, detail);
  }

  private int shelf() {
    return db.queryForObject("SELECT quantity FROM product_location WHERE detail_id=1", Integer.class);
  }

  private int open() {
    return db.queryForObject("SELECT COUNT(*) FROM product_unit WHERE defect_status='OPEN'", Integer.class);
  }

  private String defectStatus(int id) {
    return db.queryForObject("SELECT defect_status FROM product_unit WHERE unit_id=?", String.class, id);
  }

  private int rows(String sql, Object... args) {
    return db.queryForObject(sql, Integer.class, args);
  }

  /** Người nhà báo {@code qty} chiếc lỗi "Rách" của mã {@code code}; trả về id dòng lỗi đầu tiên. */
  private int report(String code, int qty) {
    var result = run(() -> defects.report(FAMILY, code, qty, List.of("Rách"), "Rách ở vai", "SUPPLIER", List.of(PHOTO)));
    return ((Number) ((Map<?, ?>) ((List<?>) result.get("items")).get(0)).get("defect_id")).intValue();
  }

  @Nested
  @DisplayName("types(Account a)")
  class Types {
    @Test
    @DisplayName("UTC001 - N - Người nhà xem mẫu lỗi: đủ 8 lỗi mặc định, bắt đầu bằng \"Rách\"")
    void utc001() {
      var types = run(() -> defects.types(FAMILY));
      assertEquals(WarehouseDefects.DEFAULT_TYPES, types);
      assertEquals("Rách", types.get(0));
    }

    @Test
    @DisplayName("UTC002 - A - Khách hàng (CUSTOMER) xem mẫu lỗi → 403 WAREHOUSE_FORBIDDEN")
    void utc002() {
      error(fails(() -> defects.types(CUSTOMER)), 403, "WAREHOUSE_FORBIDDEN", "Bạn không có quyền thực hiện thao tác kho này.");
    }
  }

  @Nested
  @DisplayName("report(Account a, String rawCode, Integer quantity, List<String> types, String description, String source, List<String> photoKeys)")
  class Report {
    @Test
    @DisplayName("UTC003 - N - Người nhà báo 2 chiếc lỗi bằng mã chữ thường: 2 dòng lỗi đang mở, tồn không đổi")
    void utc003() {
      var result = run(() -> defects.report(FAMILY, " th000001 ", 2, List.of("Rách", "Bung chỉ"), "Rách ở vai", "SUPPLIER", List.of(PHOTO)));
      assertEquals("TH000001", result.get("code"));
      assertEquals(2, result.get("quantity"));
      assertEquals(2, result.get("open"));
      assertEquals(2, ((List<?>) result.get("items")).size());
      assertEquals(5, stock(1), "báo lỗi không trừ tồn");
      assertEquals(2, open());
      // hai chiếc cùng một lần báo: cùng nội dung lỗi
      for (int id : db.queryForList("SELECT unit_id FROM product_unit WHERE defect_status='OPEN'", Integer.class))
        assertEquals("Rách, Bung chỉ", defectInfo(id, "types"));
      assertEquals(1, rows("SELECT COUNT(*) FROM audit_log WHERE action_type='DEFECT_REPORT'"));
    }

    @Test
    @DisplayName("UTC004 - B - Không nhập số chiếc (null): mặc định báo 1 chiếc")
    void utc004() {
      var result = run(() -> defects.report(FAMILY, "TH000001", null, List.of("Ố bẩn"), null, "WAREHOUSE", null));
      assertEquals(1, result.get("quantity"));
      assertEquals(1, open());
      assertEquals(1, audits("DEFECT_REPORT"));
    }

    @Test
    @DisplayName("UTC005 - B - Báo đúng bằng số chiếc chưa lỗi (5/5) được; báo thêm 1 chiếc → 409 WAREHOUSE_CONFLICT")
    void utc005() {
      report("TH000001", 5);
      var e = fails(() -> defects.report(FAMILY, "TH000001", 1, List.of("Rách"), null, "WAREHOUSE", null));
      error(e, 409, "WAREHOUSE_CONFLICT");
      assertTrue(e.getMessage().contains("tối đa 0"), e.getMessage());
      assertEquals(5, open());
    }

    @Test
    @DisplayName("UTC006 - A - Báo nhiều hơn tồn (6 > 5) → 409 WAREHOUSE_CONFLICT, không tạo dòng lỗi")
    void utc006() {
      error(fails(() -> defects.report(FAMILY, "TH000001", 6, List.of("Rách"), null, "WAREHOUSE", null)), 409, "WAREHOUSE_CONFLICT",
          "Áo thun · Đen · M: tồn 5, đang báo lỗi 0 — chỉ báo thêm được tối đa 5 chiếc.");
      assertEquals(0, open());
    }

    @Test
    @DisplayName("UTC007 - B - Số chiếc 0 hoặc 1001 (ngoài khoảng 1..1000) → 409 WAREHOUSE_CONFLICT")
    void utc007() {
      error(fails(() -> defects.report(FAMILY, "TH000001", 0, List.of("Rách"), null, "WAREHOUSE", null)), 409, "WAREHOUSE_CONFLICT",
          "Số chiếc lỗi từ 1 đến 1000.");
      error(fails(() -> defects.report(FAMILY, "TH000001", 1001, List.of("Rách"), null, "WAREHOUSE", null)), 409, "WAREHOUSE_CONFLICT",
          "Số chiếc lỗi từ 1 đến 1000.");
      assertEquals(0, open());
    }

    @Test
    @DisplayName("UTC008 - A - Không chọn lỗi nào (thiếu lý do) → 409 WAREHOUSE_CONFLICT")
    void utc008() {
      var e = fails(() -> defects.report(FAMILY, "TH000001", 1, List.of(" "), null, "WAREHOUSE", null));
      error(e, 409, "WAREHOUSE_CONFLICT");
      assertTrue(e.getMessage().contains("ít nhất một lỗi"));
    }

    @Test
    @DisplayName("UTC009 - A - Mã hàng không có trong kho → 404 BARCODE_NOT_FOUND")
    void utc009() {
      error(fails(() -> defects.report(FAMILY, "TH999999", 1, List.of("Rách"), null, "WAREHOUSE", null)), 404, "BARCODE_NOT_FOUND",
          "Không tìm thấy hàng hóa có mã TH999999.");
    }

    @Test
    @DisplayName("UTC010 - A - Người nhà gõ lỗi mới chưa có trong danh sách → 409 WAREHOUSE_CONFLICT")
    void utc010() {
      var e = fails(() -> defects.report(FAMILY, "TH000001", 1, List.of("Thủng lỗ"), null, "WAREHOUSE", null));
      error(e, 409, "WAREHOUSE_CONFLICT");
      assertTrue(e.getMessage().contains("chủ cửa hàng"));
    }

    @Test
    @DisplayName("UTC011 - N - Chủ cửa hàng gõ lỗi mới: được lưu và thành lựa chọn trong mẫu lỗi")
    void utc011() {
      run(() -> defects.report(OWNER, "TH000001", 1, List.of("  Thủng   lỗ "), null, "CUSTOMER", null));
      assertEquals("Thủng lỗ", defectInfo(db.queryForObject("SELECT unit_id FROM product_unit", Integer.class), "types"));
      assertTrue(run(() -> defects.types(FAMILY)).contains("Thủng lỗ"));
      assertEquals(1, audits("DEFECT_REPORT"));
    }

    @Test
    @DisplayName("UTC012 - A - Nguồn lỗi không hợp lệ → 409 WAREHOUSE_CONFLICT")
    void utc012() {
      var e = fails(() -> defects.report(FAMILY, "TH000001", 1, List.of("Rách"), null, "KHAC", null));
      error(e, 409, "WAREHOUSE_CONFLICT");
      assertTrue(e.getMessage().contains("nguồn lỗi"));
    }
  }

  @Nested
  @DisplayName("fix(Account a, int unitId, String note)")
  class Fix {
    @Test
    @DisplayName("UTC013 - N - Người nhà đánh dấu sửa xong: lỗi thành FIXED, tồn không đổi, lưu ghi chú")
    void utc013() {
      int id = report("TH000001", 1);
      var row = run(() -> defects.fix(FAMILY, id, "Giặt sạch"));
      assertEquals("FIXED", row.get("status"));
      assertEquals("FIXED", defectStatus(id));
      assertEquals("Giặt sạch", defectInfo(id, "resolve_note"));
      assertEquals(5, stock(1));
      assertEquals(1, audits("DEFECT_FIX"));
    }

    @Test
    @DisplayName("UTC014 - A - Sửa lại chiếc lỗi đã xử lý → 409 WAREHOUSE_CONFLICT")
    void utc014() {
      int id = report("TH000001", 1);
      run(() -> defects.fix(FAMILY, id, null));
      var e = fails(() -> defects.fix(FAMILY, id, null));
      error(e, 409, "WAREHOUSE_CONFLICT");
      assertTrue(e.getMessage().contains("đã được xử lý"));
    }

    @Test
    @DisplayName("UTC015 - A - Mã dòng lỗi không tồn tại → 404 NOT_FOUND")
    void utc015() {
      error(fails(() -> defects.fix(FAMILY, 999, null)), 404, "NOT_FOUND", "Không tìm thấy chiếc hàng lỗi.");
    }
  }

  @Nested
  @DisplayName("discard(Account a, int unitId, String note)")
  class Discard {
    @Test
    @DisplayName("UTC016 - N - Chủ cửa hàng bỏ hẳn 1 chiếc lỗi: tồn 5→4, A1 vẫn ghi để hàng, ghi sổ điều chỉnh -1")
    void utc016() {
      int id = report("TH000001", 1);
      var row = run(() -> defects.discard(OWNER, id, "Rách nặng"));
      assertEquals("DISCARDED", row.get("status"));
      assertEquals(4, stock(1));
      assertEquals(1, shelf(), "vẫn còn hàng nên A1 vẫn ghi để màu/size này");
      assertEquals("LOST", db.queryForObject("SELECT status FROM product_unit WHERE unit_id=?", String.class, id));
      assertEquals(-1, rows("SELECT quantity_change FROM stock_adjustment WHERE request_key=?", "defect:" + id));
      assertEquals(1, rows("SELECT COUNT(*) FROM audit_log WHERE action_type='DEFECT_DISCARD' AND entity_id=?", id));
    }

    @Test
    @DisplayName("UTC017 - N - Bỏ hẳn chiếc cuối cùng: tồn 1→0, A1 không còn ghi để màu/size này")
    void utc017() {
      db.update("UPDATE product_detail SET stock_quantity=1 WHERE detail_id=1"); // còn đúng 1 chiếc
      int id = report("TH000001", 1);
      run(() -> defects.discard(OWNER, id, "Rách nặng"));
      assertEquals(0, stock(1));
      assertEquals(0, shelf(), "hết hàng thì A1 không còn ghi");
      assertEquals(0, rows("SELECT COUNT(source_location_id) FROM stock_adjustment WHERE request_key=?", "defect:" + id),
          "sổ chỉ ghi giảm tổng tồn, không ghi kệ");
      assertEquals(1, audits("DEFECT_DISCARD"));
    }

    @Test
    @DisplayName("UTC018 - A - Người nhà bỏ hẳn chiếc lỗi → 403 WAREHOUSE_FORBIDDEN, tồn không đổi")
    void utc018() {
      int id = report("TH000001", 1);
      error(fails(() -> defects.discard(FAMILY, id, "Rách nặng")), 403, "WAREHOUSE_FORBIDDEN", "Bạn không có quyền thực hiện thao tác kho này.");
      assertEquals(5, stock(1));
      assertEquals("OPEN", defectStatus(id));
    }

    @Test
    @DisplayName("UTC019 - A - Bỏ hẳn không nhập lý do (chỉ khoảng trắng) → 409 WAREHOUSE_CONFLICT")
    void utc019() {
      int id = report("TH000001", 1);
      var e = fails(() -> defects.discard(OWNER, id, "   "));
      error(e, 409, "WAREHOUSE_CONFLICT");
      assertTrue(e.getMessage().contains("lý do"));
      assertEquals(5, stock(1));
    }

    @Test
    @DisplayName("UTC020 - A - Toàn bộ tồn đang giữ cho đơn bán → 409 WAREHOUSE_CONFLICT, không bỏ được")
    void utc020() {
      int id = report("TH000001", 1);
      db.update("INSERT INTO orders(order_number) VALUES('DH002')");
      db.update("INSERT INTO order_item(order_id,detail_id,quantity,reserved_quantity) VALUES(1,1,5,5)");
      var e = fails(() -> defects.discard(OWNER, id, "Rách"));
      error(e, 409, "WAREHOUSE_CONFLICT");
      assertTrue(e.getMessage().contains("đang giữ"));
      assertEquals(5, stock(1));
    }

    @Test
    @DisplayName("UTC021 - B - Bỏ chiếc cuối cùng: tồn về 0, chủ cửa hàng nhận thông báo Hết hàng")
    void utc021() {
      db.update("UPDATE product_detail SET stock_quantity=1,barcode='TH000002' WHERE detail_id=2");
      int id = report("TH000002", 1);
      run(() -> defects.discard(OWNER, id, "Hỏng hẳn"));
      assertEquals(0, stock(2));
      assertEquals(1, rows("SELECT COUNT(*) FROM notification WHERE type='STOCK_OUT' AND related_entity_id=2"
          + " AND title='Hết hàng: Áo thun · Đen · L'"));
      assertEquals(1, rows("SELECT COUNT(*) FROM notification WHERE user_id=1"));
      assertEquals(1, audits("DEFECT_DISCARD"));
    }

    @Test
    @DisplayName("UTC022 - B - Tồn giảm từ 5 xuống đúng ngưỡng tối thiểu 4: thông báo Sắp hết hàng")
    void utc022() {
      db.update("UPDATE product_detail SET min_stock_quantity=4 WHERE detail_id=1");
      int id = report("TH000001", 1);
      run(() -> defects.discard(OWNER, id, "Rách nặng"));
      assertEquals(4, stock(1));
      assertEquals(1, rows("SELECT COUNT(*) FROM notification WHERE type='STOCK_LOW' AND related_entity_id=1"
          + " AND title='Sắp hết hàng: Áo thun · Đen · M'"));
      assertEquals(1, rows("SELECT COUNT(*) FROM notification WHERE user_id=1"));
      assertEquals(1, audits("DEFECT_DISCARD"));
    }

    @Test
    @DisplayName("UTC023 - B - Tồn đã về 0 trong khi lỗi còn mở → 409 báo \"đã hết hàng\", tồn không âm")
    void utc023() {
      int id = report("TH000001", 1);
      db.update("DELETE FROM product_location");
      db.update("UPDATE product_detail SET stock_quantity=0 WHERE detail_id=1");
      var e = fails(() -> defects.discard(OWNER, id, "Rách"));
      error(e, 409, "WAREHOUSE_CONFLICT");
      assertTrue(e.getMessage().contains("hết hàng"), e.getMessage());
      assertEquals(0, stock(1));
      assertEquals("OPEN", defectStatus(id));
    }

    @Test
    @DisplayName("UTC024 - A - Bỏ hẳn chiếc đã bỏ trước đó → 409 WAREHOUSE_CONFLICT, tồn chỉ giảm một lần")
    void utc024() {
      int id = report("TH000001", 1);
      run(() -> defects.discard(OWNER, id, "Rách nặng"));
      error(fails(() -> defects.discard(OWNER, id, "Rách nặng")), 409, "WAREHOUSE_CONFLICT", "Lỗi này đã được xử lý.");
      assertEquals(4, stock(1));
    }
  }

  @Nested
  @DisplayName("list(Account a, String status, String q)")
  class ListDefects {
    @Test
    @DisplayName("UTC025 - N - Danh sách mặc định chỉ lỗi đang mở, tìm theo mã, kèm số đếm theo trạng thái")
    void utc025() {
      int fixed = report("TH000001", 1);
      run(() -> defects.fix(FAMILY, fixed, null));
      report("TH000001", 2);
      var list = run(() -> defects.list(FAMILY, null, "th0000"));
      assertEquals(2, ((List<?>) list.get("items")).size());
      var counts = (Map<?, ?>) list.get("counts");
      assertEquals(2L, counts.get("OPEN"));
      assertEquals(1L, counts.get("FIXED"));
      assertEquals(3, ((List<?>) run(() -> defects.list(FAMILY, "all", null)).get("items")).size());
    }

    @Test
    @DisplayName("UTC026 - A - Lọc theo trạng thái không hợp lệ → 409 WAREHOUSE_CONFLICT")
    void utc026() {
      error(fails(() -> defects.list(FAMILY, "BROKEN", null)), 409, "WAREHOUSE_CONFLICT", "Trạng thái không hợp lệ.");
    }
  }
  /** Một trường trong nội dung lỗi (cột JSON product_unit.defect_info, SQL_v4.1) của chiếc {@code id}. */
  private String defectInfo(int id, String field) {
    try {
      var node = new com.fasterxml.jackson.databind.ObjectMapper()
          .readTree(db.queryForObject("SELECT defect_info FROM product_unit WHERE unit_id=?", String.class, id));
      return node.hasNonNull(field) ? node.get(field).asText() : null;
    } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
      throw new IllegalStateException(e);
    }
  }

}
