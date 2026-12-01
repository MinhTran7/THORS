package com.thors.module.warehouse.service;

import static org.junit.jupiter.api.Assertions.*;

import com.thors.common.ApiException;
import com.thors.module.account.entity.Account;
import com.thors.module.warehouse.dto.WarehouseRequests.*;
import com.thors.module.warehouse.repository.WarehouseStore;
import java.util.*;
import java.util.function.Supplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabase;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabaseBuilder;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabaseType;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Unit test cho WarehouseCounts (kiểm kê kho, trang 6) theo sheet "WarehouseCounts" của
 * Report-5.1_Unit Test. Chạy trên H2 nhúng (warehouse-flow-schema.sql): lập phiếu kiểm kê, gửi xác
 * nhận, chủ cửa hàng xác nhận (tồn = số đếm), từ chối / hủy phiếu, xem chi tiết và danh sách.
 * Dữ liệu mẫu: Áo thun Đen M (biến thể #1) tồn 20, trong đó 12 chiếc ở ô A1, 8 chiếc chưa xếp.
 * Loại: N = Normal, A = Abnormal, B = Boundary.
 */
@DisplayName("WarehouseCounts Unit Test")
class WarehouseCountsUnitTest {
  private static final Account OWNER = account(1, "OWNER");
  private static final Account FAMILY = account(2, "FAMILY_MEMBER");
  private static final Account FAMILY2 = account(3, "FAMILY_MEMBER");
  private static final Account CUSTOMER = account(4, "CUSTOMER");

  private EmbeddedDatabase database;
  private JdbcTemplate db;
  private TransactionTemplate tx;
  private WarehouseCounts counts;
  /** Ô A1 chứa 12 chiếc của biến thể #1. */
  private int loc;

  private static Account account(int id, String role) {
    return new Account(id, role, "U" + id, "", "u" + id + "@example.com", null, null, null, "ACTIVE", null, null, null, 0, null);
  }

  @BeforeEach
  void setup() {
    database = new EmbeddedDatabaseBuilder()
        .generateUniqueName(true)
        .setType(EmbeddedDatabaseType.H2)
        .addScript("classpath:/warehouse-flow-schema.sql")
        .build();
    db = new JdbcTemplate(database);
    tx = new TransactionTemplate(new DataSourceTransactionManager(database));
    db.execute("ALTER TABLE stock_receipt ADD CONSTRAINT ck_receipt_type CHECK (receipt_type IN ('PURCHASE_ORDER','RECEIPT','SUPPLIER_RETURN'))");
    db.execute("ALTER TABLE stock_receipt DROP CONSTRAINT ck_stock_receipt_1");
    db.execute("ALTER TABLE stock_receipt ADD CONSTRAINT ck_stock_receipt_1 CHECK (status IN"
        + " ('DRAFT','PENDING_CONFIRMATION','APPROVED','CONFIRMED','REJECTED','CANCELLED','CLOSED'))");
    var store = new WarehouseStore(db);
    counts = new WarehouseCounts(store, new WarehousePolicy());
    db.update("INSERT INTO rack(rack_id,rack_code) VALUES(1,'A')");
    db.update("INSERT INTO shelf_level(shelf_level_id,rack_id,level_number) VALUES(1,1,1),(2,1,2)");
    db.update("UPDATE product_detail SET stock_quantity=20 WHERE detail_id=1");
    db.update("INSERT INTO product_location(detail_id,shelf_level_id,quantity) VALUES(1,1,12)");
    loc = db.queryForObject("SELECT MAX(product_location_id) FROM product_location", Integer.class);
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

  private static void error(ApiException e, int status, String code, String message) {
    assertEquals(status, e.status);
    assertEquals(code, e.code);
    assertEquals(message, e.getMessage());
  }

  private int audits(String action, int id) {
    return rows("SELECT COUNT(*) FROM audit_log WHERE action_type=? AND entity_id=?", action, id);
  }

  private static Count count(CountLine... lines) {
    return new Count(null, List.of(lines), UUID.randomUUID().toString());
  }

  private static int id(Map<String, Object> row, String key) {
    return ((Number) row.get(key)).intValue();
  }

  private int stock(int detail) {
    return db.queryForObject("SELECT stock_quantity FROM product_detail WHERE detail_id=?", Integer.class, detail);
  }

  private int at(int location) {
    return db.queryForObject("SELECT quantity FROM product_location WHERE product_location_id=?", Integer.class, location);
  }

  private String status(int id) {
    return db.queryForObject("SELECT status FROM stock_count WHERE count_id=?", String.class, id);
  }

  private int rows(String sql, Object... args) {
    return db.queryForObject(sql, Integer.class, args);
  }

  /** Phiếu kiểm kê của {@code who}: ô A1 đếm {@code atShelf}, phần chưa xếp đếm {@code unplaced}. */
  private int create(Account who, int atShelf, String shelfReason, int unplaced, String unplacedReason) {
    return id(run(() -> counts.create(who, count(
        new CountLine(1, loc, atShelf, shelfReason, null),
        new CountLine(1, null, unplaced, unplacedReason, null)))), "count_id");
  }

  /** Một đơn bán đang giữ {@code qty} chiếc của biến thể. */
  private void hold(int detail, int qty) {
    db.update("INSERT INTO orders(order_number) VALUES('DH-GIU')");
    int order = db.queryForObject("SELECT MAX(order_id) FROM orders", Integer.class);
    db.update("INSERT INTO order_item(order_id,detail_id,quantity,reserved_quantity) VALUES(?,?,?,?)", order, detail, qty, qty);
  }

  @Nested
  @DisplayName("create(Account a, Count r)")
  class Create {
    @Test
    @DisplayName("UTC001 - N - Người nhà lập phiếu kiểm kê khớp số: phiếu nháp, lưu số hệ thống, tồn không đổi")
    void utc001() {
      var doc = run(() -> counts.create(FAMILY, count(
          new CountLine(1, loc, 12, null, null), new CountLine(1, null, 8, null, null))));
      int id = id(doc, "count_id");
      assertEquals("DRAFT", doc.get("status"));
      assertEquals("KK" + String.format("%05d", id), doc.get("code"));
      assertEquals(2, ((List<?>) doc.get("lines")).size());
      assertEquals(12, rows("SELECT system_quantity FROM stock_count_item WHERE count_id=? AND product_location_id=?", id, loc));
      assertEquals(8, rows("SELECT system_quantity FROM stock_count_item WHERE count_id=? AND product_location_id IS NULL", id));
      assertEquals(20, stock(1), "phiếu nháp không đổi tồn");
      assertEquals(1, rows("SELECT COUNT(*) FROM audit_log WHERE action_type='COUNT_CREATE' AND entity_id=?", id));
    }

    @Test
    @DisplayName("UTC002 - N - Chủ cửa hàng lập phiếu có dòng lệch kèm lý do: lưu lý do, chênh lệch -2")
    void utc002() {
      int id = create(OWNER, 10, "DAMAGED", 8, null);
      assertEquals("DRAFT", status(id));
      assertEquals(1, audits("COUNT_CREATE", id));
      assertEquals("DAMAGED", db.queryForObject(
          "SELECT reason_code FROM stock_count_item WHERE count_id=? AND product_location_id=?", String.class, id, loc));
      var line = run(() -> counts.detail(OWNER, id)).get("lines");
      assertTrue(((List<?>) line).stream().anyMatch(l -> ((Number) ((Map<?, ?>) l).get("difference")).intValue() == -2));
      assertEquals(20, stock(1));
    }

    @Test
    @DisplayName("UTC003 - A - Dòng lệch số mà chưa chọn lý do → 409 WAREHOUSE_CONFLICT, không tạo phiếu")
    void utc003() {
      var e = fails(() -> counts.create(FAMILY, count(new CountLine(1, null, 5, null, null))));
      error(e, 409, "WAREHOUSE_CONFLICT", "Dòng #1 lệch -3: cần chọn lý do chênh lệch.");
      assertEquals(0, rows("SELECT COUNT(*) FROM stock_count"));
    }

    @Test
    @DisplayName("UTC004 - A - Một biến thể kiểm hai lần tại cùng vị trí (trùng dòng) → 409 WAREHOUSE_CONFLICT")
    void utc004() {
      var e = fails(() -> counts.create(FAMILY, count(
          new CountLine(1, loc, 12, null, null), new CountLine(1, loc, 12, null, null))));
      error(e, 409, "WAREHOUSE_CONFLICT",
          "Một biến thể chỉ kiểm một lần tại mỗi vị trí (và một lần cho phần chưa xếp).");
    }

    @Test
    @DisplayName("UTC005 - A - Vị trí kiểm kê không chứa biến thể được đếm → 409 WAREHOUSE_CONFLICT")
    void utc005() {
      var e = fails(() -> counts.create(FAMILY, count(new CountLine(2, loc, 0, null, null))));
      error(e, 409, "WAREHOUSE_CONFLICT", "Vị trí kiểm kê không chứa biến thể #2.");
    }

    @Test
    @DisplayName("UTC006 - A - Tồn ở vị trí lớn hơn tổng tồn (dữ liệu lệch) khi đếm phần chưa xếp → 409 WAREHOUSE_CONFLICT")
    void utc006() {
      db.update("UPDATE product_detail SET stock_quantity=10 WHERE detail_id=1"); // ô A1 có 12 > tổng 10
      var e = fails(() -> counts.create(FAMILY, count(new CountLine(1, null, 0, null, null))));
      error(e, 409, "WAREHOUSE_CONFLICT",
          "Biến thể #1: tồn vị trí lớn hơn tổng tồn, cần đối soát trước khi kiểm kê.");
    }

    @Test
    @DisplayName("UTC007 - A - Khách hàng (CUSTOMER) lập phiếu kiểm kê → 403 WAREHOUSE_FORBIDDEN")
    void utc007() {
      error(fails(() -> counts.create(CUSTOMER, count(new CountLine(1, null, 8, null, null)))), 403, "WAREHOUSE_FORBIDDEN", "Bạn không có quyền thực hiện thao tác kho này.");
      assertEquals(0, rows("SELECT COUNT(*) FROM stock_count"));
    }

    @Test
    @DisplayName("UTC008 - B - Đếm ô A1 còn 0 chiếc (lệch -12, lý do LOST): vẫn lưu được phiếu")
    void utc008() {
      int id = id(run(() -> counts.create(FAMILY, count(new CountLine(1, loc, 0, "LOST", null)))), "count_id");
      assertEquals("DRAFT", status(id));
      assertEquals(0, rows("SELECT counted_quantity FROM stock_count_item WHERE count_id=?", id));
      assertEquals(1, audits("COUNT_CREATE", id));
      assertEquals(12, at(loc), "chưa xác nhận nên ô kệ giữ nguyên");
    }

    @Test
    @DisplayName("UTC009 - B - Gửi lại cùng requestKey: trả lại phiếu đã tạo, không tạo phiếu thứ hai")
    void utc009() {
      var request = count(new CountLine(1, null, 8, null, null));
      int first = id(run(() -> counts.create(FAMILY, request)), "count_id");
      int second = id(run(() -> counts.create(FAMILY, request)), "count_id");
      assertEquals(first, second);
      assertEquals(1, rows("SELECT COUNT(*) FROM stock_count"));
      assertEquals(1, audits("COUNT_CREATE", first));
    }
  }

  @Nested
  @DisplayName("submit(Account a, int id)")
  class Submit {
    @Test
    @DisplayName("UTC010 - N - Người nhà gửi xác nhận phiếu nháp của mình: chuyển Chờ xác nhận, tồn không đổi")
    void utc010() {
      int id = create(FAMILY, 10, "DAMAGED", 8, null);
      var doc = run(() -> counts.submit(FAMILY, id));
      assertEquals("PENDING_CONFIRMATION", doc.get("status"));
      assertEquals("PENDING_CONFIRMATION", status(id));
      assertEquals(20, stock(1));
      assertEquals(1, audits("COUNT_SUBMIT", id));
    }

    @Test
    @DisplayName("UTC011 - A - Chủ cửa hàng gửi xác nhận (phải xác nhận trực tiếp) → 409 WAREHOUSE_CONFLICT")
    void utc011() {
      int id = create(OWNER, 12, null, 8, null);
      var e = fails(() -> counts.submit(OWNER, id));
      error(e, 409, "WAREHOUSE_CONFLICT", "Chủ cửa hàng xác nhận trực tiếp phiếu kiểm kê, không cần gửi xác nhận.");
      assertEquals("DRAFT", status(id));
    }

    @Test
    @DisplayName("UTC012 - A - Người nhà khác gửi phiếu không phải mình lập → 403 WAREHOUSE_FORBIDDEN")
    void utc012() {
      int id = create(FAMILY, 12, null, 8, null);
      error(fails(() -> counts.submit(FAMILY2, id)), 403, "WAREHOUSE_FORBIDDEN", "Chỉ người lập phiếu được gửi xác nhận.");
      assertEquals("DRAFT", status(id));
    }

    @Test
    @DisplayName("UTC013 - A - Gửi lại phiếu đang chờ xác nhận (không còn nháp) → 409 WAREHOUSE_CONFLICT")
    void utc013() {
      int id = create(FAMILY, 12, null, 8, null);
      run(() -> counts.submit(FAMILY, id));
      error(fails(() -> counts.submit(FAMILY, id)), 409, "WAREHOUSE_CONFLICT", "Chỉ gửi xác nhận được phiếu nháp.");
    }
  }

  @Nested
  @DisplayName("confirm(Account a, int id)")
  class Confirm {
    @Test
    @DisplayName("UTC014 - N - Chủ cửa hàng duyệt phiếu chờ xác nhận: tồn và ô kệ bằng số đếm, ghi sổ điều chỉnh")
    void utc014() {
      int id = create(FAMILY, 10, "DAMAGED", 8, null);
      run(() -> counts.submit(FAMILY, id));
      var result = run(() -> counts.confirm(OWNER, id));
      assertEquals("CONFIRMED", result.get("status"));
      assertEquals(List.of(), result.get("warnings"));
      assertEquals(18, stock(1));
      assertEquals(10, at(loc));
      assertEquals("CONFIRMED", status(id));
      assertEquals(-2, rows("SELECT quantity_change FROM stock_adjustment WHERE movement_type='ADJUSTMENT'"
          + " AND idempotency_key LIKE ?", "count:" + id + ":%"));
      assertEquals(1, rows("SELECT confirmed_by FROM stock_count WHERE count_id=?", id));
      assertEquals(1, audits("COUNT_CONFIRM", id));
    }

    @Test
    @DisplayName("UTC015 - N - Chủ cửa hàng xác nhận trực tiếp phiếu nháp đếm dư (FOUND): tồn tăng lên số đếm")
    void utc015() {
      int id = create(OWNER, 12, null, 11, "FOUND");
      run(() -> counts.confirm(OWNER, id));
      assertEquals(23, stock(1));
      assertEquals(12, at(loc));
      assertEquals("CONFIRMED", status(id));
      assertEquals(3, rows("SELECT quantity_change FROM stock_adjustment WHERE movement_type='ADJUSTMENT'"
          + " AND idempotency_key LIKE ?", "count:" + id + ":%"));
      assertEquals(1, audits("COUNT_CONFIRM", id));
    }

    @Test
    @DisplayName("UTC016 - B - Phiếu đếm khớp hoàn toàn: xác nhận được, không ghi dòng điều chỉnh nào")
    void utc016() {
      int id = create(OWNER, 12, null, 8, null);
      run(() -> counts.confirm(OWNER, id));
      assertEquals(20, stock(1));
      assertEquals(0, rows("SELECT COUNT(*) FROM stock_adjustment"));
      assertEquals("CONFIRMED", status(id));
      assertEquals(1, audits("COUNT_CONFIRM", id));
    }

    @Test
    @DisplayName("UTC017 - A - Người nhà xác nhận phiếu kiểm kê → 403 WAREHOUSE_FORBIDDEN, tồn không đổi")
    void utc017() {
      int id = create(FAMILY, 10, "DAMAGED", 8, null);
      run(() -> counts.submit(FAMILY, id));
      error(fails(() -> counts.confirm(FAMILY, id)), 403, "WAREHOUSE_FORBIDDEN", "Bạn không có quyền thực hiện thao tác kho này.");
      assertEquals(20, stock(1));
    }

    @Test
    @DisplayName("UTC018 - A - Tồn đã đổi sau khi đếm (có bán thêm) → 409 COUNT_STALE, không ghi đè tồn mới")
    void utc018() {
      int id = create(OWNER, 12, null, 10, "FOUND");
      db.update("UPDATE product_detail SET stock_quantity=19 WHERE detail_id=1"); // bán 1 chiếc chưa xếp
      var e = fails(() -> counts.confirm(OWNER, id));
      error(e, 409, "COUNT_STALE", "Tồn đã thay đổi sau khi đếm (Áo thun · Đen · M · chưa xếp: lúc đếm 8, hiện 7)."
          + " Không ghi đè bằng số đếm cũ: hãy mở phiếu, lưu lại để lấy số hệ thống mới và kiểm tra lại số đếm.");
      assertEquals(19, stock(1));
      assertEquals("DRAFT", status(id));
    }

    @Test
    @DisplayName("UTC019 - A - Số lượng tại ô kệ đổi sau khi đếm → 409 COUNT_STALE")
    void utc019() {
      int id = create(OWNER, 10, "LOST", 8, null);
      db.update("UPDATE product_location SET quantity=11 WHERE product_location_id=?", loc);
      db.update("UPDATE product_detail SET stock_quantity=19 WHERE detail_id=1");
      error(fails(() -> counts.confirm(OWNER, id)), 409, "COUNT_STALE",
          "Tồn đã thay đổi sau khi đếm (Áo thun · Đen · M · A1: lúc đếm 12, hiện 11)."
          + " Không ghi đè bằng số đếm cũ: hãy mở phiếu, lưu lại để lấy số hệ thống mới và kiểm tra lại số đếm.");
      assertEquals(11, at(loc));
    }

    @Test
    @DisplayName("UTC020 - B - Xác nhận lại phiếu đã xác nhận: trả phiếu cũ, tồn chỉ đổi một lần")
    void utc020() {
      int id = create(OWNER, 10, "DAMAGED", 8, null);
      run(() -> counts.confirm(OWNER, id));
      var again = run(() -> counts.confirm(OWNER, id));
      assertEquals("CONFIRMED", again.get("status"));
      assertEquals(18, stock(1));
      assertEquals(1, rows("SELECT COUNT(*) FROM stock_adjustment WHERE idempotency_key LIKE ?", "count:" + id + ":%"));
      assertEquals(1, audits("COUNT_CONFIRM", id));
    }

    @Test
    @DisplayName("UTC021 - B - Lệch do quên lập phiếu (MISSING_DOCUMENT): xác nhận được, tồn không đổi, nhắc lập phiếu")
    void utc021() {
      int id = create(OWNER, 12, null, 5, "MISSING_DOCUMENT");
      var result = run(() -> counts.confirm(OWNER, id));
      assertEquals("CONFIRMED", result.get("status"));
      assertEquals(20, stock(1));
      assertTrue(result.get("warnings").toString().contains("thiếu 7 cái, lập đơn bán hoặc phiếu trả NCC 7 cái"));
      assertEquals(0, rows("SELECT COUNT(*) FROM stock_adjustment WHERE idempotency_key LIKE ?", "count:" + id + ":%"));
    }

    @Test
    @DisplayName("UTC022 - A - Xác nhận phiếu đã hủy → 409 WAREHOUSE_CONFLICT")
    void utc022() {
      int id = create(FAMILY, 12, null, 8, null);
      run(() -> counts.end(FAMILY, id, "cancel", "đếm lại"));
      var e = fails(() -> counts.confirm(OWNER, id));
      error(e, 409, "WAREHOUSE_CONFLICT", "Phiếu kiểm kê không còn chờ xác nhận.");
    }

    @Test
    @DisplayName("UTC023 - B - Đếm cả biến thể còn 0: tồn về 0, chủ cửa hàng nhận thông báo Hết hàng")
    void utc023() {
      int id = create(OWNER, 0, "LOST", 0, "LOST");
      var result = run(() -> counts.confirm(OWNER, id));
      assertEquals("CONFIRMED", result.get("status"));
      assertEquals(0, stock(1));
      assertEquals(0, at(loc));
      assertEquals(1, rows("SELECT COUNT(*) FROM notification WHERE type='STOCK_OUT' AND related_entity_id=1"
          + " AND title='Hết hàng: Áo thun · Đen · M'"));
      assertEquals(1, rows("SELECT COUNT(*) FROM user_notification un JOIN notification n ON n.notification_id=un.notification_id"
          + " WHERE n.type='STOCK_OUT' AND un.user_id=1"));
      assertEquals(1, audits("COUNT_CONFIRM", id));
    }

    @Test
    @DisplayName("UTC024 - B - Đếm thiếu xuống dưới số đơn bán đang giữ: vẫn xác nhận, trả cảnh báo")
    void utc024() {
      hold(1, 15);
      int id = create(OWNER, 5, "LOST", 8, null);
      var result = run(() -> counts.confirm(OWNER, id));
      assertEquals("CONFIRMED", result.get("status"));
      assertEquals(13, stock(1));
      var warnings = (List<?>) result.get("warnings");
      assertEquals(List.of("Áo thun · Đen · M: tồn còn 13 nhưng đơn bán đang giữ 15 — cần xử lý các đơn này."), warnings);
      assertEquals(1, audits("COUNT_CONFIRM", id));
    }
  }

  @Nested
  @DisplayName("end(Account a, int id, String action, String reason)")
  class End {
    @Test
    @DisplayName("UTC025 - N - Chủ cửa hàng từ chối phiếu chờ xác nhận có lý do: trạng thái Từ chối, lưu lý do")
    void utc025() {
      int id = create(FAMILY, 10, "DAMAGED", 8, null);
      run(() -> counts.submit(FAMILY, id));
      var doc = run(() -> counts.end(OWNER, id, "reject", "  Đếm sai ô  "));
      assertEquals("REJECTED", doc.get("status"));
      assertEquals("Đếm sai ô", db.queryForObject("SELECT rejection_reason FROM stock_count WHERE count_id=?", String.class, id));
      assertEquals(20, stock(1));
      assertEquals(1, rows("SELECT COUNT(*) FROM audit_log WHERE action_type='COUNT_REJECT' AND entity_id=?", id));
    }

    @Test
    @DisplayName("UTC026 - A - Từ chối phiếu còn nháp (chưa gửi xác nhận) → 409 WAREHOUSE_CONFLICT")
    void utc026() {
      int id = create(FAMILY, 12, null, 8, null);
      error(fails(() -> counts.end(OWNER, id, "reject", "Sai")), 409, "WAREHOUSE_CONFLICT",
          "Chỉ từ chối được phiếu đang chờ xác nhận.");
      assertEquals("DRAFT", status(id));
    }

    @Test
    @DisplayName("UTC027 - A - Người nhà từ chối phiếu → 403 WAREHOUSE_FORBIDDEN")
    void utc027() {
      int id = create(FAMILY, 12, null, 8, null);
      run(() -> counts.submit(FAMILY, id));
      error(fails(() -> counts.end(FAMILY, id, "reject", "Sai")), 403, "WAREHOUSE_FORBIDDEN", "Bạn không có quyền thực hiện thao tác kho này.");
      assertEquals("PENDING_CONFIRMATION", status(id));
    }

    @Test
    @DisplayName("UTC028 - B - Lý do chỉ có khoảng trắng → 409 WAREHOUSE_CONFLICT")
    void utc028() {
      int id = create(FAMILY, 12, null, 8, null);
      run(() -> counts.submit(FAMILY, id));
      var e = fails(() -> counts.end(OWNER, id, "reject", "   "));
      error(e, 409, "WAREHOUSE_CONFLICT", "Cần nhập lý do.");
    }

    @Test
    @DisplayName("UTC029 - N - Người nhà hủy phiếu nháp của mình: trạng thái Đã hủy")
    void utc029() {
      int id = create(FAMILY, 12, null, 8, null);
      var doc = run(() -> counts.end(FAMILY, id, "cancel", "Đếm lại"));
      assertEquals("CANCELLED", doc.get("status"));
      assertEquals("CANCELLED", status(id));
      assertEquals(1, audits("COUNT_CANCEL", id));
    }

    @Test
    @DisplayName("UTC030 - A - Người nhà khác hủy phiếu không phải mình lập → 403 WAREHOUSE_FORBIDDEN")
    void utc030() {
      int id = create(FAMILY, 12, null, 8, null);
      error(fails(() -> counts.end(FAMILY2, id, "cancel", "Đếm lại")), 403, "WAREHOUSE_FORBIDDEN",
          "Chỉ người lập phiếu hoặc chủ cửa hàng được hủy.");
      assertEquals("DRAFT", status(id));
    }

    @Test
    @DisplayName("UTC031 - A - Hủy phiếu đã xác nhận → 409 WAREHOUSE_CONFLICT, tồn giữ nguyên")
    void utc031() {
      int id = create(OWNER, 10, "DAMAGED", 8, null);
      run(() -> counts.confirm(OWNER, id));
      error(fails(() -> counts.end(OWNER, id, "cancel", "Nhầm")), 409, "WAREHOUSE_CONFLICT",
          "Chỉ hủy được phiếu nháp hoặc chờ xác nhận.");
      assertEquals("CONFIRMED", status(id));
      assertEquals(18, stock(1));
    }
  }

  @Nested
  @DisplayName("detail(Account a, int id)")
  class Detail {
    @Test
    @DisplayName("UTC032 - N - Xem phiếu đang mở: mỗi dòng có tồn hiện tại và cờ đã đổi sau khi đếm")
    void utc032() {
      int id = create(FAMILY, 12, null, 8, null);
      db.update("UPDATE product_detail SET stock_quantity=19 WHERE detail_id=1");
      var doc = run(() -> counts.detail(OWNER, id));
      @SuppressWarnings("unchecked")
      var lines = (List<Map<String, Object>>) doc.get("lines");
      var unplaced = lines.stream().filter(l -> l.get("product_location_id") == null).findFirst().orElseThrow();
      assertEquals(7L, ((Number) unplaced.get("current_quantity")).longValue());
      assertEquals(true, unplaced.get("changed_since_count"));
      var shelf = lines.stream().filter(l -> l.get("product_location_id") != null).findFirst().orElseThrow();
      assertEquals(false, shelf.get("changed_since_count"));
    }

    @Test
    @DisplayName("UTC033 - A - Xem phiếu không tồn tại → 404 NOT_FOUND")
    void utc033() {
      error(fails(() -> counts.detail(OWNER, 999)), 404, "NOT_FOUND", "Không tìm thấy dữ liệu kho.");
    }
  }

  @Nested
  @DisplayName("list(Account a, Integer detail)")
  class ListCounts {
    @Test
    @DisplayName("UTC034 - N - Danh sách lọc theo biến thể: chỉ phiếu có dòng của biến thể đó, kèm số dòng lệch")
    void utc034() {
      int first = create(FAMILY, 10, "DAMAGED", 8, null);
      db.update("UPDATE product_detail SET stock_quantity=3 WHERE detail_id=2");
      run(() -> counts.create(FAMILY, count(new CountLine(2, null, 3, null, null))));
      assertEquals(2, run(() -> counts.list(OWNER, null)).size());
      var only = run(() -> counts.list(OWNER, 1));
      assertEquals(1, only.size());
      assertEquals(first, id(only.get(0), "count_id"));
      assertEquals(1, id(only.get(0), "diff_lines"));
      assertEquals(-2, id(only.get(0), "net_difference"));
    }

    @Test
    @DisplayName("UTC035 - A - Khách hàng (CUSTOMER) xem danh sách kiểm kê → 403 WAREHOUSE_FORBIDDEN")
    void utc035() {
      error(fails(() -> counts.list(CUSTOMER, null)), 403, "WAREHOUSE_FORBIDDEN", "Bạn không có quyền thực hiện thao tác kho này.");
    }
  }
}
