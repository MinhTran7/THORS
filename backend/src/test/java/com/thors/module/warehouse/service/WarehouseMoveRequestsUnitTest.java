package com.thors.module.warehouse.service;

import static org.junit.jupiter.api.Assertions.*;

import com.thors.common.ApiException;
import com.thors.module.account.entity.Account;
import com.thors.module.warehouse.dto.WarehouseRequests.Move;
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
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabase;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabaseBuilder;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabaseType;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Unit test cho WarehouseMoveRequests (yêu cầu xếp/chuyển kệ của thành viên gia đình, chờ Owner duyệt)
 * theo sheet "WarehouseMoveRequests" của Report-5.1_Unit Test. Chạy trên H2 trong bộ nhớ
 * (warehouse-flow-schema.sql + cột yêu cầu của 2026-11-18_move_request_columns.sql), không đụng DB thật.
 * Dữ liệu ban đầu: kệ A có tầng A1, A2; biến thể #1 tồn 10, trong đó 4 cái ở A1 → 6 cái "chưa xếp".
 * Yêu cầu là một dòng stock_adjustment có request_status; hàng chỉ thật sự chuyển khi Owner duyệt.
 * Loại: N = Normal, A = Abnormal, B = Boundary.
 */
@DisplayName("WarehouseMoveRequests Unit Test")
class WarehouseMoveRequestsUnitTest {
  private static final Account OWNER = account(1, "OWNER");
  private static final Account FAMILY = account(2, "FAMILY_MEMBER");
  private static final Account CUSTOMER = account(3, "CUSTOMER");
  private static final Account OTHER_FAMILY = account(4, "FAMILY_MEMBER");
  private static final String PHOTO = "0123456789abcdef0123456789abcdef.jpg";

  @TempDir Path photosDir;
  private EmbeddedDatabase database;
  private JdbcTemplate db;
  private TransactionTemplate tx;
  private WarehouseMoveRequests requests;
  private int tierA1;
  private int tierA2;
  private int placeA1;

  private static Account account(int id, String role) {
    return new Account(id, role, "U" + id, "", "u" + id + "@example.com", null, null, null, "ACTIVE", null, null, null, 0, null);
  }

  @BeforeEach
  void setup() throws Exception {
    database = new EmbeddedDatabaseBuilder()
        .setName("movereq" + UUID.randomUUID().toString().replace("-", "") + ";DATABASE_TO_LOWER=TRUE")
        .setType(EmbeddedDatabaseType.H2)
        .addScript("classpath:/warehouse-flow-schema.sql")
        .build();
    db = new JdbcTemplate(database);
    tx = new TransactionTemplate(new DataSourceTransactionManager(database));
    db.execute("ALTER TABLE rack ADD (zone VARCHAR(50), coordinate_x DECIMAL(8,2) NOT NULL DEFAULT 40,"
        + " coordinate_y DECIMAL(8,2) NOT NULL DEFAULT 40, is_active TINYINT NOT NULL DEFAULT 1)");
    db.execute("ALTER TABLE shelf_level ADD (status VARCHAR(20) NOT NULL DEFAULT 'AVAILABLE',"
        + " is_active TINYINT NOT NULL DEFAULT 1)");
    db.execute("""
        CREATE TABLE product_location_image (product_location_image_id INT AUTO_INCREMENT PRIMARY KEY, product_location_id INT NOT NULL,
          image_url VARCHAR(500) NOT NULL, cloud_public_id VARCHAR(255), deleted_at TIMESTAMP)""");
    db.execute("""
        ALTER TABLE stock_adjustment ADD (request_status VARCHAR(20), request_shelf_id INT, request_note VARCHAR(2000),
          request_photo_keys VARCHAR(400), decided_by INT, decided_at TIMESTAMP)""");
    db.update("INSERT INTO `user` VALUES (4, 2, 'Người nhà 2', 'ACTIVE')");
    db.update("INSERT INTO rack(rack_code) VALUES('A')");
    int rack = db.queryForObject("SELECT MAX(rack_id) FROM rack", Integer.class);
    tierA1 = newTier(rack, 1);
    tierA2 = newTier(rack, 2);
    db.update("UPDATE product_detail SET stock_quantity=10 WHERE detail_id=1");
    db.update("INSERT INTO product_location(detail_id,shelf_level_id,quantity) VALUES(1,?,4)", tierA1);
    placeA1 = db.queryForObject("SELECT MAX(product_location_id) FROM product_location", Integer.class);
    Files.writeString(photosDir.resolve(PHOTO), "jpg");
    var store = new WarehouseStore(db);
    var policy = new WarehousePolicy();
    var photos = new WarehousePhotos(photosDir.toString());
    requests = new WarehouseMoveRequests(store, policy, new WarehouseLayout(store, policy, photos), photos);
  }

  @AfterEach
  void cleanup() {
    database.shutdown();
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

  /** Số lượng biến thể #1 đang nằm trên một tầng. */
  private int at(int tier) {
    return db.queryForObject("SELECT COALESCE(SUM(quantity),0) FROM product_location WHERE detail_id=1 AND shelf_level_id=?",
        Integer.class, tier);
  }

  private int stock() {
    return db.queryForObject("SELECT stock_quantity FROM product_detail WHERE detail_id=1", Integer.class);
  }

  /** Số lần chuyển hàng thật (dòng MOVE không phải yêu cầu). */
  private long realMoves() {
    return db.queryForObject("SELECT COUNT(*) FROM stock_adjustment WHERE movement_type='MOVE' AND request_status IS NULL", Long.class);
  }

  private long requestRows() {
    return db.queryForObject("SELECT COUNT(*) FROM stock_adjustment WHERE request_status IS NOT NULL", Long.class);
  }

  private String status(int id) {
    return db.queryForObject("SELECT request_status FROM stock_adjustment WHERE adjustment_id=?", String.class, id);
  }

  private long notices(int user, String type) {
    return db.queryForObject("SELECT COUNT(*) FROM user_notification un JOIN notification n ON n.notification_id=un.notification_id"
        + " WHERE un.user_id=? AND n.type=?", Long.class, user, type);
  }

  private long audits(String action) {
    return db.queryForObject("SELECT COUNT(*) FROM audit_log WHERE action_type=?", Long.class, action);
  }

  private static Move move(Integer from, Integer to, int qty) {
    return new Move(1, from, to, qty, null, null, UUID.randomUUID().toString());
  }

  private static int id(Map<String, Object> row) {
    return ((Number) row.get("request_id")).intValue();
  }

  /** Thành viên gia đình gửi yêu cầu chuyển {@code qty} từ A1 sang A2, trả về mã yêu cầu. */
  private int pendingA1toA2(int qty) {
    return id(run(() -> requests.submit(FAMILY, move(placeA1, tierA2, qty))));
  }

  @Nested
  @DisplayName("list(Account a, String status)")
  class ListRequests {
    @Test
    @DisplayName("UTC001 - N - Owner xem tất cả yêu cầu (không lọc), mới nhất đứng đầu")
    void utc001() {
      int first = pendingA1toA2(1);
      int second = pendingA1toA2(2);
      run(() -> requests.end(OWNER, first, "reject", "Sai kệ"));
      var rows = run(() -> requests.list(OWNER, null));
      assertEquals(2, rows.size());
      assertEquals(second, id(rows.get(0)));
      assertEquals("REJECTED", rows.get(1).get("status"));
    }

    @Test
    @DisplayName("UTC002 - N - Thành viên gia đình lọc theo trạng thái PENDING → chỉ yêu cầu đang chờ")
    void utc002() {
      int first = pendingA1toA2(1);
      int second = pendingA1toA2(2);
      run(() -> requests.end(OWNER, first, "reject", "Sai kệ"));
      var rows = run(() -> requests.list(FAMILY, "PENDING"));
      assertEquals(1, rows.size());
      assertEquals(second, id(rows.get(0)));
    }

    @Test
    @DisplayName("UTC003 - B - Trạng thái lọc chỉ toàn khoảng trắng → coi như không lọc")
    void utc003() {
      int first = pendingA1toA2(1);
      pendingA1toA2(2);
      run(() -> requests.end(OWNER, first, "reject", "Sai kệ"));
      assertEquals(2, run(() -> requests.list(OWNER, "   ")).size());
    }

    @Test
    @DisplayName("UTC004 - A - Khách hàng (CUSTOMER) xem danh sách yêu cầu → 403")
    void utc004() {
      forbidden(fails(() -> requests.list(CUSTOMER, null)));
    }
  }

  @Nested
  @DisplayName("submit(Account a, Move r)")
  class Submit {
    @Test
    @DisplayName("UTC005 - N - Thành viên gia đình gửi yêu cầu: lưu PENDING, kho chưa đổi, Owner nhận thông báo")
    void utc005() {
      var row = run(() -> requests.submit(FAMILY, new Move(1, placeA1, tierA2, 3, "Tầng 2 bên phải", List.of(PHOTO),
          UUID.randomUUID().toString())));
      assertEquals("PENDING", row.get("status"));
      assertEquals("Tầng 2 bên phải", row.get("description"));
      assertEquals(PHOTO, row.get("photo_keys"));
      assertEquals(4, at(tierA1));
      assertEquals(0, at(tierA2));
      assertEquals(0, realMoves());
      assertEquals(1, notices(1, "WAREHOUSE_MOVE_PENDING"));
      assertEquals(1, audits("LOCATION_MOVE_REQUEST"));
    }

    @Test
    @DisplayName("UTC006 - N - Owner gửi thao tác chuyển: hàng chuyển ngay, không tạo yêu cầu chờ duyệt")
    void utc006() {
      var result = run(() -> requests.submit(OWNER, move(null, tierA2, 2)));
      assertEquals("Đã cập nhật vị trí; tổng tồn giữ nguyên.", result.get("message"));
      assertEquals(2, at(tierA2));
      assertEquals(1, realMoves());
      assertEquals(0, requestRows());
      assertEquals(1, audits("LOCATION_MOVE"));
    }

    @Test
    @DisplayName("UTC007 - B - Còn 6 hàng chưa xếp, đã có yêu cầu chờ 5 cái; xin xếp thêm 2 (vượt 1) → 409")
    void utc007() {
      run(() -> requests.submit(FAMILY, move(null, tierA2, 5)));
      conflict(fails(() -> requests.submit(FAMILY, move(null, tierA2, 2))),
          "Không đủ hàng chưa xếp vị trí (đã có 5 sản phẩm trong yêu cầu đang chờ duyệt).");
      assertEquals(1, audits("LOCATION_MOVE_REQUEST"), "lần xin 2 cái bị từ chối không ghi log");
      assertEquals("PENDING", run(() -> requests.submit(FAMILY, move(null, tierA2, 1))).get("status"),
          "xin đúng 1 cái còn lại thì được");
      assertEquals(2, audits("LOCATION_MOVE_REQUEST"));
      assertEquals(2, notices(1, "WAREHOUSE_MOVE_PENDING"));
    }

    @Test
    @DisplayName("UTC008 - N - Gửi lại cùng requestKey, cùng nội dung → trả lại yêu cầu cũ, không tạo thêm")
    void utc008() {
      var same = move(placeA1, tierA2, 1);
      int first = id(run(() -> requests.submit(FAMILY, same)));
      int again = id(run(() -> requests.submit(FAMILY, same)));
      assertEquals(first, again);
      assertEquals(1, requestRows());
      assertEquals(1, audits("LOCATION_MOVE_REQUEST"), "gửi lại không ghi thêm log");
    }

    @Test
    @DisplayName("UTC009 - A - Dùng lại requestKey cũ với số lượng khác → 409")
    void utc009() {
      String key = UUID.randomUUID().toString();
      run(() -> requests.submit(FAMILY, new Move(1, placeA1, tierA2, 1, null, null, key)));
      conflict(fails(() -> requests.submit(FAMILY, new Move(1, placeA1, tierA2, 2, null, null, key))), "nội dung khác");
      assertEquals(1, requestRows());
    }
  }

  @Nested
  @DisplayName("approve(Account a, int id)")
  class Approve {
    @Test
    @DisplayName("UTC010 - N - Owner duyệt: hàng chuyển thật A1 → A2, tổng tồn không đổi, người gửi được báo")
    void utc010() {
      int req = pendingA1toA2(3);
      var row = run(() -> requests.approve(OWNER, req));
      assertEquals("APPROVED", row.get("status"));
      assertEquals(1, ((Number) row.get("decided_by")).intValue());
      assertNotNull(row.get("decided_at"));
      assertEquals(1, at(tierA1));
      assertEquals(3, at(tierA2));
      assertEquals(10, stock());
      assertEquals(1, realMoves());
      assertEquals(1, notices(2, "WAREHOUSE_MOVE_APPROVED"));
      assertEquals(1, audits("LOCATION_MOVE"));
      assertEquals(1, audits("LOCATION_MOVE_APPROVE"));
    }

    @Test
    @DisplayName("UTC011 - N - Duyệt lại yêu cầu đã APPROVED → trả lại kết quả, hàng chỉ chuyển một lần")
    void utc011() {
      int req = pendingA1toA2(3);
      run(() -> requests.approve(OWNER, req));
      var again = run(() -> requests.approve(OWNER, req));
      assertEquals("APPROVED", again.get("status"));
      assertEquals(3, at(tierA2));
      assertEquals(1, realMoves());
      assertEquals(1, audits("LOCATION_MOVE_APPROVE"), "duyệt lại không ghi thêm log");
    }

    @Test
    @DisplayName("UTC012 - A - Thành viên gia đình tự duyệt yêu cầu → 403, yêu cầu vẫn chờ")
    void utc012() {
      int req = pendingA1toA2(3);
      forbidden(fails(() -> requests.approve(FAMILY, req)));
      assertEquals("PENDING", status(req));
      assertEquals(4, at(tierA1));
    }

    @Test
    @DisplayName("UTC013 - A - Duyệt yêu cầu đã bị từ chối (khác PENDING) → 409")
    void utc013() {
      int req = pendingA1toA2(3);
      run(() -> requests.end(OWNER, req, "reject", "Sai kệ"));
      conflict(fails(() -> requests.approve(OWNER, req)), "đã được xử lý");
      assertEquals(0, realMoves());
    }

    @Test
    @DisplayName("UTC014 - A - Trong lúc chờ, A1 chỉ còn 1 cái (yêu cầu 3) → duyệt báo 409, yêu cầu vẫn PENDING")
    void utc014() {
      int req = pendingA1toA2(3);
      db.update("UPDATE product_location SET quantity=1 WHERE product_location_id=?", placeA1);
      conflict(fails(() -> requests.approve(OWNER, req)), "Vị trí nguồn không đủ");
      assertEquals("PENDING", status(req));
      assertEquals(0, realMoves());
    }
  }

  @Nested
  @DisplayName("end(Account a, int id, String action, String reason)")
  class End {
    @Test
    @DisplayName("UTC015 - N - Owner từ chối có lý do: REJECTED, lưu lý do, người gửi được báo, kho không đổi")
    void utc015() {
      int req = pendingA1toA2(3);
      var row = run(() -> requests.end(OWNER, req, "reject", "  Sai kệ "));
      assertEquals("REJECTED", row.get("status"));
      assertEquals("Sai kệ", row.get("rejection_reason"));
      assertEquals(1, notices(2, "WAREHOUSE_MOVE_REJECTED"));
      assertEquals(4, at(tierA1));
      assertEquals(0, realMoves());
      assertEquals(1, audits("LOCATION_MOVE_REJECT"));
    }

    @Test
    @DisplayName("UTC016 - B - Owner từ chối với lý do chỉ toàn khoảng trắng → 409, yêu cầu vẫn chờ")
    void utc016() {
      int req = pendingA1toA2(3);
      conflict(fails(() -> requests.end(OWNER, req, "reject", "   ")), "Nhập lý do từ chối");
      assertEquals("PENDING", status(req));
    }

    @Test
    @DisplayName("UTC017 - A - Thành viên gia đình từ chối yêu cầu → 403 (chỉ Owner)")
    void utc017() {
      int req = pendingA1toA2(3);
      forbidden(fails(() -> requests.end(FAMILY, req, "reject", "x")));
      assertEquals("PENDING", status(req));
    }

    @Test
    @DisplayName("UTC018 - N - Người gửi tự hủy yêu cầu của mình: CANCELLED, không gửi thông báo từ chối")
    void utc018() {
      int req = pendingA1toA2(3);
      var row = run(() -> requests.end(FAMILY, req, "cancel", null));
      assertEquals("CANCELLED", row.get("status"));
      assertEquals(0, notices(2, "WAREHOUSE_MOVE_REJECTED"));
      assertEquals(4, at(tierA1));
      assertEquals(1, audits("LOCATION_MOVE_CANCEL"));
    }

    @Test
    @DisplayName("UTC019 - A - Thành viên gia đình khác hủy yêu cầu không phải của mình → 403")
    void utc019() {
      int req = pendingA1toA2(3);
      forbidden(fails(() -> requests.end(OTHER_FAMILY, req, "cancel", null)));
      assertEquals("PENDING", status(req));
    }

    @Test
    @DisplayName("UTC020 - A - Từ chối yêu cầu đã được duyệt → 409")
    void utc020() {
      int req = pendingA1toA2(3);
      run(() -> requests.approve(OWNER, req));
      conflict(fails(() -> requests.end(OWNER, req, "reject", "Sai kệ")), "đã được xử lý");
      assertEquals("APPROVED", status(req));
    }
  }
}
