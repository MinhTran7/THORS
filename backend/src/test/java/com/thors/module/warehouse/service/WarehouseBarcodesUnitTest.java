package com.thors.module.warehouse.service;

import static org.junit.jupiter.api.Assertions.*;

import com.thors.common.ApiException;
import com.thors.module.account.entity.Account;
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
 * Unit test cho WarehouseBarcodes (Mã vạch) theo sheet "WarehouseBarcodes" của Report-5.1_Unit Test:
 * tạo mã chung còn thiếu cho biến thể (TH + 6 số mã biến thể, không bao giờ thay mã đã có, trùng thì
 * thêm hậu tố) và tra mã vạch khi quét (biến thể, vị trí đang có hàng, số chiếc đang lỗi).
 * Chạy trên DB H2 trong bộ nhớ (warehouse-flow-schema.sql); 6 biến thể mẫu ban đầu chưa có mã.
 * Loại: N = Normal, A = Abnormal, B = Boundary.
 */
@DisplayName("WarehouseBarcodes Unit Test")
class WarehouseBarcodesUnitTest {
  private static final Account OWNER = account(1, "OWNER");
  private static final Account FAMILY = account(2, "FAMILY_MEMBER");
  private static final Account CUSTOMER = account(3, "CUSTOMER");

  private EmbeddedDatabase database;
  private JdbcTemplate db;
  private TransactionTemplate tx;
  private WarehouseBarcodes barcodes;

  private static Account account(int id, String role) {
    return new Account(id, role, "User " + id, "", "u" + id + "@thors.vn", null, null, null, "ACTIVE", null, null, null, 0, null);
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
    barcodes = new WarehouseBarcodes(new WarehouseStore(db), new WarehousePolicy());
    db.update("INSERT INTO rack(rack_id,rack_code) VALUES(1,'A'),(2,'B')");
    db.update("INSERT INTO shelf_level(shelf_level_id,rack_id,level_number) VALUES(1,1,1),(2,2,2),(3,1,3)");
  }

  @AfterEach
  void cleanup() {
    database.shutdown();
  }

  private <T> T run(Supplier<T> action) {
    return tx.execute(status -> action.get());
  }

  /** Chạy action, bắt buộc ném ApiException đúng mã HTTP, mã lỗi và đúng nguyên văn câu báo. */
  private static void error(Runnable action, int status, String code, String message) {
    var e = assertThrows(ApiException.class, action::run);
    assertEquals(status, e.status);
    assertEquals(code, e.code);
    assertEquals(message, e.getMessage());
  }

  private String code(int detail) {
    return db.queryForObject("SELECT barcode FROM product_detail WHERE detail_id=?", String.class, detail);
  }

  private int audits() {
    return db.queryForObject("SELECT COUNT(*) FROM audit_log WHERE action_type='BARCODE_GENERATE'", Integer.class);
  }

  private Map<String, Object> generate(Account who, List<Integer> only) {
    return run(() -> barcodes.generate(who, only));
  }

  @Nested
  @DisplayName("generate(Account actor, List<Integer> only)")
  class Generate {
    @Test
    @DisplayName("UTC001 - N - Owner tạo mã cho mọi biến thể chưa có mã (TH + 6 số) và ghi nhật ký")
    void utc001() {
      var result = generate(OWNER, null);
      assertEquals(6, result.get("generated"));
      assertEquals(List.of("TH000001", "TH000002", "TH000003", "TH000004", "TH000005", "TH000006"), result.get("codes"));
      assertEquals("TH000001", code(1));
      assertEquals("TH000006", code(6));
      assertEquals(1, audits());
      assertEquals(0, db.queryForObject("SELECT SUM(stock_quantity) FROM product_detail", Integer.class), "không đổi tồn");
    }

    @Test
    @DisplayName("UTC002 - N - Mã đã có được giữ nguyên, mã rỗng ('') được tạo mới")
    void utc002() {
      db.update("UPDATE product_detail SET barcode='KEEP-3' WHERE detail_id=3");
      db.update("UPDATE product_detail SET barcode='' WHERE detail_id=2");
      assertEquals(5, generate(OWNER, null).get("generated"));
      assertEquals("KEEP-3", code(3));
      assertEquals("TH000002", code(2));
      assertEquals(1, audits());
    }

    @Test
    @DisplayName("UTC003 - N - Mã TH000002 đã bị biến thể khác dùng: tạo TH000002-1, không đụng mã cũ")
    void utc003() {
      db.update("UPDATE product_detail SET barcode='TH000002' WHERE detail_id=1");
      var result = generate(OWNER, List.of(2));
      assertEquals(1, result.get("generated"));
      assertEquals(List.of("TH000002-1"), result.get("codes"));
      assertEquals("TH000002-1", code(2));
      assertEquals("TH000002", code(1));
      assertEquals(1, audits());
    }

    @Test
    @DisplayName("UTC004 - N - Chỉ tạo cho các biến thể được chọn [2, 4]")
    void utc004() {
      assertEquals(2, generate(OWNER, List.of(2, 4)).get("generated"));
      assertEquals("TH000002", code(2));
      assertEquals("TH000004", code(4));
      assertNull(code(1));
      assertNull(code(3));
      assertEquals(1, audits());
    }

    @Test
    @DisplayName("UTC005 - B - Danh sách chọn rỗng được hiểu là tạo cho tất cả")
    void utc005() {
      assertEquals(6, generate(OWNER, List.of()).get("generated"));
      assertEquals("TH000005", code(5));
      assertEquals(1, audits());
    }

    @Test
    @DisplayName("UTC006 - B - Không còn biến thể thiếu mã: tạo 0 mã, không ghi nhật ký")
    void utc006() {
      generate(OWNER, null);
      var again = generate(OWNER, null);
      assertEquals(0, again.get("generated"));
      assertEquals(List.of(), again.get("codes"));
      assertEquals(1, audits(), "chỉ lần tạo đầu được ghi");
      assertEquals("TH000001", code(1), "mã đã in vẫn giữ nguyên");
    }

    @Test
    @DisplayName("UTC007 - A - Người nhà và khách hàng không được tạo mã (403 WAREHOUSE_FORBIDDEN)")
    void utc007() {
      error(() -> generate(FAMILY, null), 403, "WAREHOUSE_FORBIDDEN", "Bạn không có quyền thực hiện thao tác kho này.");
      error(() -> generate(CUSTOMER, null), 403, "WAREHOUSE_FORBIDDEN", "Bạn không có quyền thực hiện thao tác kho này.");
      assertNull(code(1));
      assertEquals(0, audits());
    }
  }

  @Nested
  @DisplayName("lookup(Account actor, String rawCode)")
  class Lookup {
    @Test
    @DisplayName("UTC008 - N - Người nhà quét ' th000001 ': ra biến thể và các kệ đang để hàng")
    void utc008() {
      db.update("UPDATE product_detail SET barcode='TH000001',stock_quantity=20 WHERE detail_id=1");
      db.update("INSERT INTO product_location(detail_id,shelf_level_id,quantity,description) VALUES"
          + "(1,1,1,'Vị trí A'),(1,2,1,'Vị trí B'),(1,3,0,'Đã chuyển đi')");
      var found = barcodes.lookup(FAMILY, " th000001 ");
      @SuppressWarnings("unchecked")
      var item = (Map<String, Object>) found.get("variant");
      assertEquals(1, ((Number) item.get("detail_id")).intValue());
      assertEquals("Áo thun", item.get("product_name"));
      assertEquals(150000, ((Number) item.get("price")).intValue());
      assertEquals(20, ((Number) item.get("assigned_quantity")).intValue(), "đã có kệ nên cả 20 chiếc tính là đã lên kệ");
      assertEquals(0, ((Number) item.get("unassigned_quantity")).intValue());
      assertEquals(0, item.get("defective_quantity"));
      @SuppressWarnings("unchecked")
      var locations = (List<Map<String, Object>>) found.get("locations");
      assertEquals(List.of("A1", "B2"), locations.stream().map(l -> l.get("tier_label")).toList(), "kệ đã chuyển đi bị bỏ");
      assertEquals(20, db.queryForObject("SELECT stock_quantity FROM product_detail WHERE detail_id=1", Integer.class));
    }

    @Test
    @DisplayName("UTC009 - N - Số chiếc đang lỗi chỉ đếm lỗi chưa xử lý (OPEN)")
    void utc009() {
      db.update("UPDATE product_detail SET barcode='TH000001',stock_quantity=5 WHERE detail_id=1");
      db.update("INSERT INTO product_unit(detail_id,seq,serial_code,status,defect_status) VALUES"
          + "(1,1,'TH000001-0001','IN_STOCK','OPEN'),(1,2,'TH000001-0002','IN_STOCK','OPEN'),(1,3,'TH000001-0003','IN_STOCK','FIXED')");
      @SuppressWarnings("unchecked")
      var item = (Map<String, Object>) barcodes.lookup(OWNER, "TH000001").get("variant");
      assertEquals(2, item.get("defective_quantity"));
    }

    @Test
    @DisplayName("UTC010 - A - Mã không có hoặc thuộc biến thể đã xóa báo 404 BARCODE_NOT_FOUND")
    void utc010() {
      error(() -> barcodes.lookup(OWNER, "TH999999"), 404, "BARCODE_NOT_FOUND", "Không tìm thấy hàng hóa có mã vạch này.");
      db.update("UPDATE product_detail SET barcode='TH000002',status='DELETED' WHERE detail_id=2");
      error(() -> barcodes.lookup(OWNER, "TH000002"), 404, "BARCODE_NOT_FOUND", "Không tìm thấy hàng hóa có mã vạch này.");
    }

    @Test
    @DisplayName("UTC011 - A - Mã chứa ký tự lạ (' OR 1=1 --) báo 400 INVALID_BARCODE")
    void utc011() {
      error(() -> barcodes.lookup(OWNER, "' OR 1=1 --"), 400, "INVALID_BARCODE", "Mã vạch không hợp lệ.");
    }

    @Test
    @DisplayName("UTC012 - B - Mã rỗng/null hoặc dài 41 ký tự báo 400; dài đúng 40 ký tự hợp lệ (không thấy thì 404)")
    void utc012() {
      error(() -> barcodes.lookup(OWNER, "   "), 400, "INVALID_BARCODE", "Mã vạch không hợp lệ.");
      error(() -> barcodes.lookup(OWNER, null), 400, "INVALID_BARCODE", "Mã vạch không hợp lệ.");
      error(() -> barcodes.lookup(OWNER, "A".repeat(41)), 400, "INVALID_BARCODE", "Mã vạch không hợp lệ.");
      error(() -> barcodes.lookup(OWNER, "A".repeat(40)), 404, "BARCODE_NOT_FOUND", "Không tìm thấy hàng hóa có mã vạch này.");
    }

    @Test
    @DisplayName("UTC013 - A - Khách hàng (CUSTOMER) không được tra mã kho")
    void utc013() {
      db.update("UPDATE product_detail SET barcode='TH000001' WHERE detail_id=1");
      error(() -> barcodes.lookup(CUSTOMER, "TH000001"), 403, "WAREHOUSE_FORBIDDEN", "Bạn không có quyền thực hiện thao tác kho này.");
    }

    @Test
    @DisplayName("UTC014 - N - Mã nhập tay lưu chữ thường (th-abc1) vẫn tra được khi quét đúng mã")
    void utc014() {
      db.update("UPDATE product_detail SET barcode='th-abc1' WHERE detail_id=1");
      @SuppressWarnings("unchecked")
      var item = (Map<String, Object>) barcodes.lookup(OWNER, "th-abc1").get("variant");
      assertEquals(1, ((Number) item.get("detail_id")).intValue());
      assertEquals("th-abc1", item.get("barcode"));
    }
  }
}
