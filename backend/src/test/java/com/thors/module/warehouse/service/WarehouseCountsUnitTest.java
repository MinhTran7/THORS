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
import com.thors.common.StandaloneJpa;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabase;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabaseBuilder;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabaseType;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Unit test cho WarehouseCounts (kiểm kê kho, trang 6) theo sheet "WarehouseCounts" của
 * Report-5.1_Unit Test. Chạy trên H2 nhúng (warehouse-flow-schema.sql): lập phiếu kiểm kê, gửi xác
 * nhận, chủ cửa hàng xác nhận (tồn = số đếm), từ chối / hủy phiếu, xem chi tiết và danh sách.
 * Dữ liệu mẫu: Áo thun Đen M (biến thể #1) tồn 20, cả 20 chiếc đang ở kệ A1. Kiểm kê theo mặt hàng: mỗi kệ
 * đang chứa mặt hàng đếm một dòng; biến thể chưa lên kệ nào (vd #2) đếm một dòng "chưa lên kệ".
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
  /** Kệ A1 đang chứa cả 20 chiếc của biến thể #1. */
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
    tx = new TransactionTemplate(StandaloneJpa.transactions(database));
    db.execute("ALTER TABLE stock_receipt ADD CONSTRAINT ck_receipt_type CHECK (receipt_type IN ('PURCHASE_ORDER','RECEIPT','SUPPLIER_RETURN'))");
    db.execute("ALTER TABLE stock_receipt DROP CONSTRAINT ck_stock_receipt_1");
    db.execute("ALTER TABLE stock_receipt ADD CONSTRAINT ck_stock_receipt_1 CHECK (status IN"
        + " ('DRAFT','PENDING_CONFIRMATION','APPROVED','CONFIRMED','REJECTED','CANCELLED','CLOSED'))");
    var store = new WarehouseStore(db);
    counts = new WarehouseCounts(store, new WarehousePolicy());
    db.update("INSERT INTO rack(rack_id,rack_code) VALUES(1,'A')");
    db.update("INSERT INTO shelf_level(shelf_level_id,rack_id,level_number) VALUES(1,1,1),(2,1,2)");
    db.update("UPDATE product_detail SET stock_quantity=20 WHERE detail_id=1");
    db.update("INSERT INTO product_location(detail_id,shelf_level_id,quantity) VALUES(1,1,20)");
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

  private String status(int id) {
    return db.queryForObject("SELECT status FROM stock_count WHERE count_id=?", String.class, id);
  }

  private int rows(String sql, Object... args) {
    return db.queryForObject(sql, Integer.class, args);
  }

  /** Phiếu kiểm kê của {@code who}: biến thể #1 đếm được {@code counted} chiếc, lý do {@code reason}. */
  private int create(Account who, int counted, String reason) {
    return id(run(() -> counts.create(who, count(new CountLine(1, loc, counted, reason, null)))), "count_id");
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
    @DisplayName("UTC001 - N - Người nhà lập phiếu kiểm kê khớp số: phiếu nháp, số hệ thống = tổng tồn, tồn không đổi")
    void utc001() {
      var doc = run(() -> counts.create(FAMILY, count(new CountLine(1, loc, 20, null, null))));
      int id = id(doc, "count_id");
      assertEquals("DRAFT", doc.get("status"));
      assertEquals("KK" + String.format("%05d", id), doc.get("code"));
      assertEquals(1, ((List<?>) doc.get("lines")).size());
      assertEquals(20, rows("SELECT system_quantity FROM stock_count_item WHERE count_id=?", id));
      assertEquals(1, rows("SELECT COUNT(*) FROM stock_count_item WHERE count_id=? AND product_location_id=?", id, loc),
          "dòng đếm ghi theo kệ A1");
      assertEquals(20, stock(1), "phiếu nháp không đổi tồn");
      assertEquals(1, rows("SELECT COUNT(*) FROM audit_log WHERE action_type='COUNT_CREATE' AND entity_id=?", id));
    }

    @Test
    @DisplayName("UTC002 - N - Chủ cửa hàng lập phiếu có dòng lệch kèm lý do: lưu lý do, chênh lệch -2")
    void utc002() {
      int id = create(OWNER, 18, "DAMAGED");
      assertEquals("DRAFT", status(id));
      assertEquals(1, audits("COUNT_CREATE", id));
      assertEquals("DAMAGED", db.queryForObject(
          "SELECT reason_code FROM stock_count_item WHERE count_id=?", String.class, id));
      var line = run(() -> counts.detail(OWNER, id)).get("lines");
      assertTrue(((List<?>) line).stream().anyMatch(l -> ((Number) ((Map<?, ?>) l).get("difference")).intValue() == -2));
      assertEquals(20, stock(1));
    }

    @Test
    @DisplayName("UTC003 - A - Dòng lệch số mà chưa chọn lý do → 409 WAREHOUSE_CONFLICT, không tạo phiếu")
    void utc003() {
      var e = fails(() -> counts.create(FAMILY, count(new CountLine(1, loc, 5, null, null))));
      error(e, 409, "WAREHOUSE_CONFLICT", "Dòng #1 lệch -15: cần chọn lý do chênh lệch.");
      assertEquals(0, rows("SELECT COUNT(*) FROM stock_count"));
    }

    @Test
    @DisplayName("UTC004 - A - Một màu/size kiểm hai dòng trong cùng phiếu → 409 WAREHOUSE_CONFLICT")
    void utc004() {
      var e = fails(() -> counts.create(FAMILY, count(
          new CountLine(1, loc, 20, null, null), new CountLine(1, loc, 20, null, null))));
      error(e, 409, "WAREHOUSE_CONFLICT", "Mỗi kệ của một màu/size chỉ đếm một lần trong phiếu.");
      assertEquals(0, rows("SELECT COUNT(*) FROM stock_count"));
    }

    @Test
    @DisplayName("UTC005 - A - Đếm dư mà chọn lý do không phải Quên lập phiếu / Tìm lại hàng đã báo mất → 409 WAREHOUSE_CONFLICT")
    void utc005() {
      var e = fails(() -> counts.create(FAMILY, count(new CountLine(1, loc, 22, "DAMAGED", null))));
      error(e, 409, "WAREHOUSE_CONFLICT",
          "Dòng #1 đếm dư 2: chọn \"Quên lập phiếu\" (lập phiếu nhập) hoặc \"Tìm lại hàng đã báo mất\".");
      assertEquals(0, rows("SELECT COUNT(*) FROM stock_count"));
    }

    @Test
    @DisplayName("UTC006 - A - Ghi Tìm lại hàng đã báo mất khi chưa từng báo mất → 409 WAREHOUSE_CONFLICT")
    void utc006() {
      var e = fails(() -> counts.create(FAMILY, count(new CountLine(1, loc, 23, "FOUND", null))));
      error(e, 409, "WAREHOUSE_CONFLICT",
          "Dòng #1: chỉ tìm lại được tối đa 0 cái (số đã báo mất mà chưa tìm lại), đang ghi dư 3.");
      assertEquals(0, rows("SELECT COUNT(*) FROM stock_count"));
    }

    @Test
    @DisplayName("UTC007 - A - Khách hàng (CUSTOMER) lập phiếu kiểm kê → 403 WAREHOUSE_FORBIDDEN")
    void utc007() {
      error(fails(() -> counts.create(CUSTOMER, count(new CountLine(1, loc, 8, null, null)))), 403, "WAREHOUSE_FORBIDDEN", "Bạn không có quyền thực hiện thao tác kho này.");
      assertEquals(0, rows("SELECT COUNT(*) FROM stock_count"));
    }

    @Test
    @DisplayName("UTC008 - B - Đếm còn 0 chiếc (lệch -20, lý do LOST): vẫn lưu được phiếu")
    void utc008() {
      int id = create(FAMILY, 0, "LOST");
      assertEquals("DRAFT", status(id));
      assertEquals(0, rows("SELECT counted_quantity FROM stock_count_item WHERE count_id=?", id));
      assertEquals(1, audits("COUNT_CREATE", id));
      assertEquals(20, stock(1), "chưa xác nhận nên tồn giữ nguyên");
    }

    @Test
    @DisplayName("UTC009 - B - Gửi lại cùng requestKey: trả lại phiếu đã tạo, không tạo phiếu thứ hai")
    void utc009() {
      var request = count(new CountLine(1, loc, 20, null, null));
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
      int id = create(FAMILY, 18, "DAMAGED");
      var doc = run(() -> counts.submit(FAMILY, id));
      assertEquals("PENDING_CONFIRMATION", doc.get("status"));
      assertEquals("PENDING_CONFIRMATION", status(id));
      assertEquals(20, stock(1));
      assertEquals(1, audits("COUNT_SUBMIT", id));
    }

    @Test
    @DisplayName("UTC011 - A - Chủ cửa hàng gửi xác nhận (phải xác nhận trực tiếp) → 409 WAREHOUSE_CONFLICT")
    void utc011() {
      int id = create(OWNER, 20, null);
      var e = fails(() -> counts.submit(OWNER, id));
      error(e, 409, "WAREHOUSE_CONFLICT", "Chủ cửa hàng xác nhận trực tiếp phiếu kiểm kê, không cần gửi xác nhận.");
      assertEquals("DRAFT", status(id));
    }

    @Test
    @DisplayName("UTC012 - A - Người nhà khác gửi phiếu không phải mình lập → 403 WAREHOUSE_FORBIDDEN")
    void utc012() {
      int id = create(FAMILY, 20, null);
      error(fails(() -> counts.submit(FAMILY2, id)), 403, "WAREHOUSE_FORBIDDEN", "Chỉ người lập phiếu được gửi xác nhận.");
      assertEquals("DRAFT", status(id));
    }

    @Test
    @DisplayName("UTC013 - A - Gửi lại phiếu đang chờ xác nhận (không còn nháp) → 409 WAREHOUSE_CONFLICT")
    void utc013() {
      int id = create(FAMILY, 20, null);
      run(() -> counts.submit(FAMILY, id));
      error(fails(() -> counts.submit(FAMILY, id)), 409, "WAREHOUSE_CONFLICT", "Chỉ gửi xác nhận được phiếu nháp.");
    }
  }

  @Nested
  @DisplayName("confirm(Account a, int id)")
  class Confirm {
    @Test
    @DisplayName("UTC014 - N - Chủ cửa hàng duyệt phiếu chờ xác nhận: tồn bằng số đếm, ghi sổ điều chỉnh")
    void utc014() {
      int id = create(FAMILY, 18, "DAMAGED");
      run(() -> counts.submit(FAMILY, id));
      var result = run(() -> counts.confirm(OWNER, id));
      assertEquals("CONFIRMED", result.get("status"));
      assertEquals(List.of(), result.get("warnings"));
      assertEquals(18, stock(1));
      assertEquals("CONFIRMED", status(id));
      assertEquals(-2, rows("SELECT quantity_change FROM stock_adjustment WHERE movement_type='ADJUSTMENT'"
          + " AND request_key LIKE ?", "count:" + id + ":%"));
      assertEquals(1, rows("SELECT confirmed_by FROM stock_count WHERE count_id=?", id));
      assertEquals(1, audits("COUNT_CONFIRM", id));
    }

    @Test
    @DisplayName("UTC015 - N - Chủ cửa hàng xác nhận trực tiếp phiếu đếm dư tìm lại hàng đã báo mất (FOUND): tồn tăng lên số đếm")
    void utc015() {
      int lost = create(OWNER, 17, "LOST");
      run(() -> counts.confirm(OWNER, lost)); // báo mất 3 cái, tồn còn 17
      int id = create(OWNER, 20, "FOUND");
      run(() -> counts.confirm(OWNER, id));
      assertEquals(20, stock(1));
      assertEquals("CONFIRMED", status(id));
      assertEquals(3, rows("SELECT quantity_change FROM stock_adjustment WHERE movement_type='ADJUSTMENT'"
          + " AND request_key LIKE ?", "count:" + id + ":%"));
      assertEquals(1, audits("COUNT_CONFIRM", id));
    }

    @Test
    @DisplayName("UTC016 - B - Phiếu đếm khớp hoàn toàn: xác nhận được, không ghi dòng điều chỉnh nào")
    void utc016() {
      int id = create(OWNER, 20, null);
      run(() -> counts.confirm(OWNER, id));
      assertEquals(20, stock(1));
      assertEquals(0, rows("SELECT COUNT(*) FROM stock_adjustment"));
      assertEquals("CONFIRMED", status(id));
      assertEquals(1, audits("COUNT_CONFIRM", id));
    }

    @Test
    @DisplayName("UTC017 - A - Người nhà xác nhận phiếu kiểm kê → 403 WAREHOUSE_FORBIDDEN, tồn không đổi")
    void utc017() {
      int id = create(FAMILY, 18, "DAMAGED");
      run(() -> counts.submit(FAMILY, id));
      error(fails(() -> counts.confirm(FAMILY, id)), 403, "WAREHOUSE_FORBIDDEN", "Bạn không có quyền thực hiện thao tác kho này.");
      assertEquals(20, stock(1));
    }

    @Test
    @DisplayName("UTC018 - A - Tồn đã đổi sau khi đếm (có bán thêm) → 409 COUNT_STALE, không ghi đè tồn mới")
    void utc018() {
      int id = create(OWNER, 18, "DAMAGED");
      db.update("UPDATE product_detail SET stock_quantity=19 WHERE detail_id=1"); // bán thêm 1 chiếc, lấy từ kệ A1
      db.update("UPDATE product_location SET quantity=19 WHERE product_location_id=?", loc);
      var e = fails(() -> counts.confirm(OWNER, id));
      error(e, 409, "COUNT_STALE", "Tồn đã thay đổi sau khi đếm (Áo thun · Đen · M · A1: lúc đếm 20, hiện 19)."
          + " Không ghi đè bằng số đếm cũ: hãy mở phiếu, lưu lại để lấy số hệ thống mới và kiểm tra lại số đếm.");
      assertEquals(19, stock(1));
      assertEquals("DRAFT", status(id));
    }

    @Test
    @DisplayName("UTC019 - B - Dời ô vị trí sang tầng khác sau khi đếm (số giữ nguyên): vẫn xác nhận được, số ở ô đó = số đếm")
    void utc019() {
      int id = create(OWNER, 18, "LOST");
      db.update("UPDATE product_location SET shelf_level_id=2 WHERE product_location_id=?", loc);
      var result = run(() -> counts.confirm(OWNER, id));
      assertEquals("CONFIRMED", result.get("status"));
      assertEquals(18, stock(1));
      assertEquals(2, rows("SELECT shelf_level_id FROM product_location WHERE product_location_id=?", loc));
      assertEquals(18, rows("SELECT quantity FROM product_location WHERE product_location_id=?", loc));
    }

    @Test
    @DisplayName("UTC020 - B - Xác nhận lại phiếu đã xác nhận: trả phiếu cũ, tồn chỉ đổi một lần")
    void utc020() {
      int id = create(OWNER, 18, "DAMAGED");
      run(() -> counts.confirm(OWNER, id));
      var again = run(() -> counts.confirm(OWNER, id));
      assertEquals("CONFIRMED", again.get("status"));
      assertEquals(18, stock(1));
      assertEquals(1, rows("SELECT COUNT(*) FROM stock_adjustment WHERE request_key LIKE ?", "count:" + id + ":%"));
      assertEquals(1, audits("COUNT_CONFIRM", id));
    }

    @Test
    @DisplayName("UTC021 - B - Lệch do quên lập phiếu (MISSING_DOCUMENT): xác nhận được, tồn không đổi, nhắc lập phiếu")
    void utc021() {
      int id = create(OWNER, 17, "MISSING_DOCUMENT");
      var result = run(() -> counts.confirm(OWNER, id));
      assertEquals("CONFIRMED", result.get("status"));
      assertEquals(20, stock(1));
      assertTrue(result.get("warnings").toString().contains("thiếu 3 cái, lập đơn bán hoặc phiếu trả NCC 3 cái"));
      assertEquals(0, rows("SELECT COUNT(*) FROM stock_adjustment WHERE request_key LIKE ?", "count:" + id + ":%"));
    }

    @Test
    @DisplayName("UTC022 - A - Xác nhận phiếu đã hủy → 409 WAREHOUSE_CONFLICT")
    void utc022() {
      int id = create(FAMILY, 20, null);
      run(() -> counts.end(FAMILY, id, "cancel", "đếm lại"));
      var e = fails(() -> counts.confirm(OWNER, id));
      error(e, 409, "WAREHOUSE_CONFLICT", "Phiếu kiểm kê không còn chờ xác nhận.");
    }

    @Test
    @DisplayName("UTC023 - B - Đếm cả biến thể còn 0: tồn về 0, chủ cửa hàng nhận thông báo Hết hàng")
    void utc023() {
      int id = create(OWNER, 0, "LOST");
      var result = run(() -> counts.confirm(OWNER, id));
      assertEquals("CONFIRMED", result.get("status"));
      assertEquals(0, stock(1));
      assertEquals(1, rows("SELECT COUNT(*) FROM notification WHERE type='STOCK_OUT' AND related_entity_id=1"
          + " AND title='Hết hàng: Áo thun · Đen · M'"));
      assertEquals(1, rows("SELECT COUNT(*) FROM notification n"
          + " WHERE n.type='STOCK_OUT' AND n.user_id=1"));
      assertEquals(1, audits("COUNT_CONFIRM", id));
    }

    @Test
    @DisplayName("UTC024 - B - Đếm thiếu xuống dưới số đơn bán đang giữ: vẫn xác nhận, trả cảnh báo")
    void utc024() {
      hold(1, 15);
      int id = create(OWNER, 13, "LOST");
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
      int id = create(FAMILY, 18, "DAMAGED");
      run(() -> counts.submit(FAMILY, id));
      var doc = run(() -> counts.end(OWNER, id, "reject", "  Đếm sai ô  "));
      assertEquals("REJECTED", doc.get("status"));
      assertEquals("Đếm sai ô", db.queryForObject("SELECT status_reason FROM stock_count WHERE count_id=?", String.class, id));
      assertEquals(20, stock(1));
      assertEquals(1, rows("SELECT COUNT(*) FROM audit_log WHERE action_type='COUNT_REJECT' AND entity_id=?", id));
    }

    @Test
    @DisplayName("UTC026 - A - Từ chối phiếu còn nháp (chưa gửi xác nhận) → 409 WAREHOUSE_CONFLICT")
    void utc026() {
      int id = create(FAMILY, 20, null);
      error(fails(() -> counts.end(OWNER, id, "reject", "Sai")), 409, "WAREHOUSE_CONFLICT",
          "Chỉ từ chối được phiếu đang chờ xác nhận.");
      assertEquals("DRAFT", status(id));
    }

    @Test
    @DisplayName("UTC027 - A - Người nhà từ chối phiếu → 403 WAREHOUSE_FORBIDDEN")
    void utc027() {
      int id = create(FAMILY, 20, null);
      run(() -> counts.submit(FAMILY, id));
      error(fails(() -> counts.end(FAMILY, id, "reject", "Sai")), 403, "WAREHOUSE_FORBIDDEN", "Bạn không có quyền thực hiện thao tác kho này.");
      assertEquals("PENDING_CONFIRMATION", status(id));
    }

    @Test
    @DisplayName("UTC028 - B - Lý do chỉ có khoảng trắng → 409 WAREHOUSE_CONFLICT")
    void utc028() {
      int id = create(FAMILY, 20, null);
      run(() -> counts.submit(FAMILY, id));
      var e = fails(() -> counts.end(OWNER, id, "reject", "   "));
      error(e, 409, "WAREHOUSE_CONFLICT", "Cần nhập lý do.");
    }

    @Test
    @DisplayName("UTC029 - N - Người nhà hủy phiếu nháp của mình: trạng thái Đã hủy")
    void utc029() {
      int id = create(FAMILY, 20, null);
      var doc = run(() -> counts.end(FAMILY, id, "cancel", "Đếm lại"));
      assertEquals("CANCELLED", doc.get("status"));
      assertEquals("CANCELLED", status(id));
      assertEquals(1, audits("COUNT_CANCEL", id));
    }

    @Test
    @DisplayName("UTC030 - A - Người nhà khác hủy phiếu không phải mình lập → 403 WAREHOUSE_FORBIDDEN")
    void utc030() {
      int id = create(FAMILY, 20, null);
      error(fails(() -> counts.end(FAMILY2, id, "cancel", "Đếm lại")), 403, "WAREHOUSE_FORBIDDEN",
          "Chỉ người lập phiếu hoặc chủ cửa hàng được hủy.");
      assertEquals("DRAFT", status(id));
    }

    @Test
    @DisplayName("UTC031 - A - Hủy phiếu đã xác nhận → 409 WAREHOUSE_CONFLICT, tồn giữ nguyên")
    void utc031() {
      int id = create(OWNER, 18, "DAMAGED");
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
      db.update("UPDATE product_detail SET stock_quantity=3 WHERE detail_id=2");
      int id = id(run(() -> counts.create(FAMILY, count(
          new CountLine(1, loc, 20, null, null), new CountLine(2, null, 3, null, null)))), "count_id");
      db.update("UPDATE product_detail SET stock_quantity=19 WHERE detail_id=1");
      db.update("UPDATE product_location SET quantity=19 WHERE product_location_id=?", loc);
      var doc = run(() -> counts.detail(OWNER, id));
      @SuppressWarnings("unchecked")
      var lines = (List<Map<String, Object>>) doc.get("lines");
      var changed = lines.stream().filter(l -> id(l, "detail_id") == 1).findFirst().orElseThrow();
      assertEquals(19L, ((Number) changed.get("current_quantity")).longValue());
      assertEquals(true, changed.get("changed_since_count"));
      var same = lines.stream().filter(l -> id(l, "detail_id") == 2).findFirst().orElseThrow();
      assertEquals(false, same.get("changed_since_count"));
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
      int first = create(FAMILY, 18, "DAMAGED");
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

  @Nested
  @DisplayName("Kiểm kê theo mặt hàng: đếm từng kệ")
  class PerShelf {
    @Test
    @DisplayName("UTC036 - N - Tổng khớp nhưng lệch giữa các kệ (A1 đếm 15, A2 đếm 5): không cần lý do, xác nhận sửa số từng kệ, tồn giữ 20")
    void utc036() {
      db.update("INSERT INTO product_location(detail_id,shelf_level_id,quantity) VALUES(1,2,0)");
      int loc2 = db.queryForObject("SELECT MAX(product_location_id) FROM product_location", Integer.class);
      int id = id(run(() -> counts.create(OWNER, count(new CountLine(1, loc, 15, null, null), new CountLine(1, loc2, 5, null, null)))),
          "count_id");
      run(() -> counts.confirm(OWNER, id));
      assertEquals("CONFIRMED", status(id));
      assertEquals(20, stock(1));
      assertEquals(15, rows("SELECT quantity FROM product_location WHERE product_location_id=?", loc));
      assertEquals(5, rows("SELECT quantity FROM product_location WHERE product_location_id=?", loc2));
    }

    @Test
    @DisplayName("UTC037 - A - Bỏ sót kệ đang chứa hàng (chỉ đếm phần chưa lên kệ) → 409, không tạo phiếu")
    void utc037() {
      var e = fails(() -> counts.create(FAMILY, count(new CountLine(1, null, 0, null, null))));
      error(e, 409, "WAREHOUSE_CONFLICT", "Dòng #1: chưa đếm kệ A1. Đếm đủ mọi kệ đang chứa mặt hàng này.");
      assertEquals(0, rows("SELECT COUNT(*) FROM stock_count"));
    }
  }
}
