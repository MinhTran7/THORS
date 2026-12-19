package com.thors.module.warehouse.service;

import static org.junit.jupiter.api.Assertions.*;

import com.thors.common.ApiException;
import com.thors.module.account.entity.Account;
import com.thors.module.warehouse.dto.WarehouseRequests.*;
import com.thors.module.warehouse.repository.WarehouseStore;
import java.math.BigDecimal;
import java.time.LocalDate;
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
 * Unit test cho WarehouseInventory (màn hình Tồn kho và báo cáo) theo sheet "WarehouseInventory" của
 * Report-5.1_Unit Test: danh sách tồn (tổng/đã xếp/chưa xếp/đang giữ/có thể bán/đang đặt, lọc, sắp xếp,
 * phân trang, giá vốn chỉ Owner thấy), chi tiết biến thể, thẻ kho, ngưỡng tồn tối thiểu và báo cáo
 * nhập - xuất - tồn theo kỳ. Chạy trên DB H2 trong bộ nhớ (warehouse-flow-schema.sql).
 * Dữ liệu mẫu: 6 biến thể, ban đầu tồn 0 (1-3: Áo thun, 4: Áo sơ mi, 5-6: Quần jean); kệ A tầng 1, 2.
 * Loại: N = Normal, A = Abnormal, B = Boundary.
 */
@DisplayName("WarehouseInventory Unit Test")
class WarehouseInventoryUnitTest {
  private static final Account OWNER = account(1, "OWNER");
  private static final Account FAMILY = account(2, "FAMILY_MEMBER");
  private static final Account CUSTOMER = account(3, "CUSTOMER");

  private EmbeddedDatabase database;
  private JdbcTemplate db;
  private TransactionTemplate tx;
  private WarehouseDocuments docs;
  private WarehouseInventory inventory;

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
    db.execute("ALTER TABLE stock_receipt ADD CONSTRAINT ck_receipt_type CHECK (receipt_type IN ('PURCHASE_ORDER','RECEIPT','SUPPLIER_RETURN'))");
    db.execute("ALTER TABLE stock_receipt DROP CONSTRAINT ck_stock_receipt_1");
    db.execute("ALTER TABLE stock_receipt ADD CONSTRAINT ck_stock_receipt_1 CHECK (status IN"
        + " ('DRAFT','PENDING_CONFIRMATION','APPROVED','CONFIRMED','REJECTED','CANCELLED','CLOSED'))");
    var store = new WarehouseStore(db);
    var policy = new WarehousePolicy();
    docs = new WarehouseDocuments(store, policy);
    inventory = new WarehouseInventory(store, policy, new WarehouseOrders(store, policy));
    db.update("INSERT INTO rack(rack_id,rack_code) VALUES(1,'A')");
    db.update("INSERT INTO shelf_level(shelf_level_id,rack_id,level_number) VALUES(1,1,1),(2,1,2)");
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

  /** Kiểm mã HTTP, mã lỗi và đúng nguyên văn câu báo lỗi. */
  private static void error(ApiException e, int status, String code, String message) {
    assertEquals(status, e.status);
    assertEquals(code, e.code);
    assertEquals(message, e.getMessage());
  }

  private static int id(Map<String, Object> row, String key) {
    return ((Number) row.get(key)).intValue();
  }

  private int stock(int detail) {
    return db.queryForObject("SELECT stock_quantity FROM product_detail WHERE detail_id=?", Integer.class, detail);
  }

  private Integer minStock(int detail) {
    return db.queryForObject("SELECT min_stock_quantity FROM product_detail WHERE detail_id=?", Integer.class, detail);
  }

  /** Owner xác nhận phiếu; phiếu nhập chờ kiểm hàng thì quét đủ và nhận hàng luôn. */
  private void confirmAll(int id) {
    var doc = run(() -> docs.confirm(OWNER, id, null));
    if ("APPROVED".equals(doc.get("status")) && "RECEIPT".equals(doc.get("receipt_type"))) {
      db.update("UPDATE stock_receipt_item SET scanned_quantity=quantity WHERE receipt_id=?", id);
      run(() -> docs.receive(OWNER, id, null));
    }
  }

  /** Phiếu đặt {@code ordered} đã xác nhận, rồi phiếu nhập {@code received} giá {@code price} đã xác nhận. */
  private int receive(int detail, int ordered, int received, int price) {
    int po = id(run(() -> docs.create(OWNER, new Document("PURCHASE_ORDER", null, "NCC A", null,
        List.of(new Line(detail, ordered, BigDecimal.valueOf(price), null))))), "receipt_id");
    confirmAll(po);
    int line = db.queryForObject("SELECT receipt_item_id FROM stock_receipt_item WHERE receipt_id=?", Integer.class, po);
    // Nhận khác số đặt thì phải ghi lý do
    String note = received == ordered ? null : "NCC giao theo đợt";
    int rc = id(run(() -> docs.create(OWNER, new Document("RECEIPT", po, null, note,
        List.of(new Line(detail, received, BigDecimal.valueOf(price), line))))), "receipt_id");
    confirmAll(rc);
    return po;
  }

  /** Phiếu đặt {@code ordered} đã xác nhận, chưa nhập: hàng đang đặt (còn chờ). */
  private int order(int detail, int ordered, int price) {
    int po = id(run(() -> docs.create(OWNER, new Document("PURCHASE_ORDER", null, "NCC A", null,
        List.of(new Line(detail, ordered, BigDecimal.valueOf(price), null))))), "receipt_id");
    confirmAll(po);
    return po;
  }

  /** Ghi biến thể đang để ở tầng {@code shelf} (như một lần MOVE; kệ chỉ ghi chỗ để, không ghi số chiếc). */
  private int place(int detail, int shelf) {
    int qty = stock(detail);
    db.update("INSERT INTO product_location(detail_id,shelf_level_id,quantity) VALUES(?,?,1)", detail, shelf);
    int loc = db.queryForObject("SELECT MAX(product_location_id) FROM product_location", Integer.class);
    db.update("INSERT INTO stock_adjustment(detail_id,quantity_change,reason,adjusted_by,movement_type,movement_quantity,destination_location_id,request_key)"
        + " VALUES(?,0,'Xếp hàng',1,'MOVE',?,?,?)", detail, qty, loc, UUID.randomUUID().toString());
    return loc;
  }

  /** Một dòng đơn online đang giữ {@code qty} hàng. */
  private void hold(int detail, int qty) {
    db.update("INSERT INTO orders(order_number,order_type,order_status) VALUES(?,'Online','PENDING_CONFIRMATION')",
        "ORD-" + UUID.randomUUID().toString().substring(0, 8));
    int order = db.queryForObject("SELECT MAX(order_id) FROM orders", Integer.class);
    db.update("INSERT INTO order_item(order_id,detail_id,quantity,reserved_quantity) VALUES(?,?,?,?)", order, detail, qty, qty);
  }

  /** Một dòng phiếu nhập đã xác nhận có đơn giá {@code price} (để thẻ kho/giá vốn có chứng từ). */
  private int priceLine(int detail, int price) {
    db.update("INSERT INTO stock_receipt(receipt_type,created_by,status) VALUES('RECEIPT',1,'CONFIRMED')");
    int doc = db.queryForObject("SELECT MAX(receipt_id) FROM stock_receipt", Integer.class);
    db.update("INSERT INTO stock_receipt_item(receipt_id,detail_id,quantity,unit_price) VALUES(?,?,1,?)", doc, detail, price);
    return db.queryForObject("SELECT MAX(receipt_item_id) FROM stock_receipt_item", Integer.class);
  }

  /** Một dòng sổ kho ở thời điểm {@code at}, đồng thời cập nhật tồn. */
  private void move(int detail, String at, int change, String type, Integer receiptItem) {
    db.update("INSERT INTO stock_adjustment(detail_id,quantity_change,reason,adjusted_at,adjusted_by,movement_type,movement_quantity,receipt_item_id)"
        + " VALUES(?,?,'test',?,1,?,?,?)", detail, change, java.sql.Timestamp.valueOf(at), type, Math.abs(change), receiptItem);
    db.update("UPDATE product_detail SET stock_quantity=stock_quantity+? WHERE detail_id=?", change, detail);
  }

  /** Sổ kho của biến thể 5 (Quần jean Xanh 30): +10 @100 (1/1), -3 kiểm kê (2/1), +5 @130 (3/1). Tồn 12. */
  private void ledgerOfVariant5() {
    move(5, "2026-01-01 12:00:00", 10, "RECEIPT", priceLine(5, 100));
    move(5, "2026-01-02 12:00:00", -3, "ADJUSTMENT", null);
    move(5, "2026-01-03 12:00:00", 5, "RECEIPT", priceLine(5, 130));
  }

  private Map<String, Object> list(Account who, String q, String color, String size, Integer category, Integer shelf,
      String state, Integer slowDays, String sort, int page, int pageSize, boolean all) {
    return run(() -> inventory.list(who, q, color, size, category, shelf, state, slowDays, sort, page, pageSize, all));
  }

  private Map<String, Object> listAll(Account who) {
    return list(who, null, null, null, null, null, null, null, null, 0, 100, true);
  }

  @SuppressWarnings("unchecked")
  private static List<Map<String, Object>> items(Map<String, Object> result) {
    return (List<Map<String, Object>>) result.get("items");
  }

  private static List<Integer> ids(Map<String, Object> result) {
    return items(result).stream().map(r -> id(r, "detail_id")).toList();
  }

  private static Map<String, Object> rowOf(Map<String, Object> result, int detail) {
    return items(result).stream().filter(r -> id(r, "detail_id") == detail).findFirst().orElseThrow();
  }

  @SuppressWarnings("unchecked")
  private static Map<String, Object> metrics(Map<String, Object> result) {
    return (Map<String, Object>) result.get("metrics");
  }

  @Nested
  @DisplayName("list(Account a, String q, String color, String size, Integer categoryId, Integer shelfId, String state,"
      + " Integer slowDays, String sort, int page, int pageSize, boolean all)")
  class ListInventory {
    @Test
    @DisplayName("UTC001 - N - Owner xem tồn: tổng tồn, số trên kệ / chưa lên kệ, đang giữ chỉ trừ có thể bán, đang đặt và giá vốn")
    void utc001() {
      receive(1, 30, 30, 50000);
      order(1, 70, 50000);
      place(1, 1);
      hold(1, 4);
      var r = rowOf(listAll(OWNER), 1);
      assertEquals(30, r.get("stock_quantity"));
      assertEquals(30, r.get("assigned_quantity"), "đã có kệ nên cả 30 chiếc tính là đã lên kệ");
      assertEquals(0, r.get("unassigned_quantity"));
      assertEquals(4, r.get("held_quantity"));
      assertEquals(26, r.get("available_quantity"));
      assertEquals(70L, r.get("incoming_quantity"), "phiếu đặt còn chờ, không cộng vào tồn");
      assertEquals("SP00010", r.get("product_code"));
      assertEquals("IN", r.get("stock_state"));
      assertEquals(new BigDecimal("50000"), r.get("unit_cost"));
      assertEquals(new BigDecimal("1500000"), r.get("stock_value"));
      assertEquals(30, stock(1), "xem tồn không đổi DB");
      var m = metrics(listAll(OWNER));
      assertEquals(30L, m.get("stock"));
      assertEquals(4L, m.get("held"));
      assertEquals(new BigDecimal("1500000"), m.get("stock_value"));
    }

    @Test
    @DisplayName("UTC002 - N - Người nhà xem tồn: đủ số lượng nhưng không thấy giá vốn, giá trị tồn")
    void utc002() {
      receive(1, 30, 30, 50000);
      order(1, 70, 50000);
      var result = listAll(FAMILY);
      var r = rowOf(result, 1);
      assertEquals(30, r.get("stock_quantity"));
      assertEquals(70L, r.get("incoming_quantity"));
      assertFalse(r.containsKey("unit_cost"));
      assertFalse(r.containsKey("stock_value"));
      assertFalse(metrics(result).containsKey("stock_value"));
    }

    @Test
    @DisplayName("UTC003 - N - Tìm không dấu, theo mã SP và lọc màu, size, danh mục, tầng kệ")
    void utc003() {
      receive(1, 10, 10, 1000);
      place(1, 2);
      assertEquals(List.of(4), ids(list(OWNER, "ao so mi", null, null, null, null, null, null, null, 0, 20, false)));
      assertEquals(2, list(OWNER, "SP00012", null, null, null, null, null, null, null, 0, 20, false).get("total"));
      assertEquals(3, list(OWNER, null, "Đen", null, null, null, null, null, null, 0, 20, false).get("total"));
      assertEquals(3, list(OWNER, null, null, "M", null, null, null, null, null, 0, 20, false).get("total"));
      assertEquals(2, list(OWNER, null, null, null, 2, null, null, null, null, 0, 20, false).get("total"));
      assertEquals(List.of(1), ids(list(OWNER, null, null, null, null, 2, null, null, null, 0, 20, false)));
    }

    @Test
    @DisplayName("UTC004 - N - Lọc trạng thái tồn; thống kê tính trên mọi biến thể khớp tìm kiếm (không theo trạng thái, không chỉ trang hiện tại)")
    void utc004() {
      receive(1, 10, 10, 1000);
      var out = list(OWNER, null, null, null, null, null, "out", null, null, 0, 20, false);
      assertEquals(5, out.get("total"));
      assertFalse(ids(out).contains(1));
      assertEquals(List.of(1), ids(list(OWNER, null, null, null, null, null, "in", null, null, 0, 20, false)));
      assertEquals(List.of(1), ids(list(OWNER, null, null, null, null, null, "unassigned", null, null, 0, 20, false)));
      var m = metrics(list(OWNER, null, null, null, null, null, "out", null, null, 0, 1, false));
      assertEquals(6, m.get("variants"));
      assertEquals(1L, m.get("count_in"));
      assertEquals(5L, m.get("count_out"));
      assertEquals(10L, m.get("stock"));
    }

    @Test
    @DisplayName("UTC005 - N - Sắp xếp theo tên (mặc định), tên giảm dần, tồn giảm dần, tồn tăng dần")
    void utc005() {
      receive(1, 10, 10, 1000);
      receive(4, 10, 3, 1000);
      assertEquals(List.of(4, 2, 1, 3, 6, 5), ids(list(OWNER, null, null, null, null, null, null, null, null, 0, 20, false)));
      assertEquals(List.of(5, 6, 3, 1, 2, 4), ids(list(OWNER, null, null, null, null, null, null, null, "name_desc", 0, 20, false)));
      assertEquals(List.of(1, 4), ids(list(OWNER, null, null, null, null, null, null, null, "stock_desc", 0, 2, false)));
      assertEquals(List.of(2, 3, 6, 5, 4, 1), ids(list(OWNER, null, null, null, null, null, null, null, "stock_asc", 0, 20, false)));
    }

    @Test
    @DisplayName("UTC006 - N - Phân trang: trang 2 (page=1), 2 dòng/trang")
    void utc006() {
      var result = list(OWNER, null, null, null, null, null, null, null, null, 1, 2, false);
      assertEquals(List.of(1, 3), ids(result));
      assertEquals(6, result.get("total"));
      assertEquals(1, result.get("page"));
      assertEquals(2, result.get("size"));
    }

    @Test
    @DisplayName("UTC007 - B - Cỡ trang 0 thành 1, cỡ trang 101 thành 100, trang -1 thành 0, all=true lấy hết")
    void utc007() {
      var one = list(OWNER, null, null, null, null, null, null, null, null, 0, 0, false);
      assertEquals(1, one.get("size"));
      assertEquals(1, items(one).size());
      assertEquals(100, list(OWNER, null, null, null, null, null, null, null, null, 0, 101, false).get("size"));
      var negative = list(OWNER, null, null, null, null, null, null, null, null, -1, 2, false);
      assertEquals(0, negative.get("page"));
      assertEquals(List.of(4, 2), ids(negative));
      var all = list(OWNER, null, null, null, null, null, null, null, null, 5, 2, true);
      assertEquals(6, items(all).size());
      assertEquals(0, all.get("page"));
    }

    @Test
    @DisplayName("UTC008 - B - Số ngày không bán: 1 và 3650 hợp lệ; 0 và 3651 báo 400 INVENTORY_FILTER")
    void utc008() {
      assertEquals(1, list(OWNER, null, null, null, null, null, "slow", 1, null, 0, 20, false).get("slow_days"));
      assertEquals(3650, list(OWNER, null, null, null, null, null, "slow", 3650, null, 0, 20, false).get("slow_days"));
      assertEquals(30, list(OWNER, null, null, null, null, null, null, null, null, 0, 20, false).get("slow_days"));
      error(fails(() -> inventory.list(OWNER, null, null, null, null, null, "slow", 0, null, 0, 20, false)), 400, "INVENTORY_FILTER", "Số ngày không bán phải từ 1 đến 3650.");
      error(fails(() -> inventory.list(OWNER, null, null, null, null, null, "slow", 3651, null, 0, 20, false)), 400, "INVENTORY_FILTER", "Số ngày không bán phải từ 1 đến 3650.");
    }

    @Test
    @DisplayName("UTC009 - A - Bộ lọc trạng thái không hợp lệ báo 400 INVENTORY_FILTER")
    void utc009() {
      error(fails(() -> inventory.list(OWNER, null, null, null, null, null, "bogus", null, null, 0, 20, false)), 400, "INVENTORY_FILTER", "Bộ lọc trạng thái tồn không hợp lệ.");
      error(fails(() -> inventory.list(OWNER, null, null, null, null, null, "OUT", null, null, 0, 20, false)), 400, "INVENTORY_FILTER", "Bộ lọc trạng thái tồn không hợp lệ.");
    }

    @Test
    @DisplayName("UTC010 - A - Khách hàng (CUSTOMER) không được xem tồn kho")
    void utc010() {
      error(fails(() -> inventory.list(CUSTOMER, null, null, null, null, null, null, null, null, 0, 20, false)), 403, "WAREHOUSE_FORBIDDEN", "Bạn không có quyền thực hiện thao tác kho này.");
    }
  }

  @Nested
  @DisplayName("detail(Account a, int detail)")
  class Detail {
    @Test
    @DisplayName("UTC011 - N - Owner xem chi tiết: số liệu, vị trí, đơn đang giữ, phiếu đặt còn chờ, giá vốn")
    void utc011() {
      receive(1, 10, 10, 1000);
      int po = order(1, 20, 1000);
      place(1, 2);
      hold(1, 2);
      var d = run(() -> inventory.detail(OWNER, 1));
      assertEquals(10, d.get("stock_quantity"));
      assertEquals(10, d.get("assigned_quantity"));
      assertEquals(0, d.get("unassigned_quantity"));
      assertEquals(8, d.get("available_quantity"));
      @SuppressWarnings("unchecked")
      var locations = (List<Map<String, Object>>) d.get("location_rows");
      assertEquals(1, locations.size());
      assertEquals("A2", locations.get(0).get("label"));
      assertEquals(1, id(locations.get(0), "quantity"), "chỉ đánh dấu có để ở A2 (giữ cho màn bán hàng)");
      @SuppressWarnings("unchecked")
      var holds = (List<Map<String, Object>>) d.get("holds");
      assertEquals(1, holds.size());
      assertEquals(2, id(holds.get(0), "reserved_quantity"));
      @SuppressWarnings("unchecked")
      var incoming = (List<Map<String, Object>>) d.get("incoming");
      assertEquals(po, id(incoming.get(0), "order_id"));
      assertEquals(String.format("PD%05d", po), incoming.get(0).get("order_code"));
      assertEquals(20L, ((Number) incoming.get(0).get("remaining")).longValue());
      assertEquals(new BigDecimal("1000"), d.get("unit_cost"));
    }

    @Test
    @DisplayName("UTC012 - N - Người nhà xem chi tiết: có số lượng, không có giá vốn")
    void utc012() {
      receive(1, 10, 10, 1000);
      var d = run(() -> inventory.detail(FAMILY, 1));
      assertEquals(10, d.get("stock_quantity"));
      assertFalse(d.containsKey("unit_cost"));
      assertFalse(d.containsKey("stock_value"));
    }

    @Test
    @DisplayName("UTC013 - A - Biến thể không tồn tại hoặc đã xóa báo 404 NOT_FOUND")
    void utc013() {
      error(fails(() -> inventory.detail(OWNER, 999)), 404, "NOT_FOUND", "Không tìm thấy biến thể.");
      db.update("UPDATE product_detail SET status='DELETED' WHERE detail_id=2");
      error(fails(() -> inventory.detail(OWNER, 2)), 404, "NOT_FOUND", "Không tìm thấy biến thể.");
    }

    @Test
    @DisplayName("UTC014 - A - Khách hàng (CUSTOMER) không được xem chi tiết tồn")
    void utc014() {
      error(fails(() -> inventory.detail(CUSTOMER, 1)), 403, "WAREHOUSE_FORBIDDEN", "Bạn không có quyền thực hiện thao tác kho này.");
    }
  }

  @Nested
  @DisplayName("history(Account a, int detail, String kind, String type, LocalDate from, LocalDate to, int page, int pageSize)")
  class History {
    @Test
    @DisplayName("UTC015 - N - Thẻ kho: mới nhất trước, tồn sau mỗi dòng, chứng từ gốc")
    void utc015() {
      ledgerOfVariant5();
      var card = run(() -> inventory.history(OWNER, 5, "stock", null, null, null, 0, 20));
      var rows = items(card);
      assertEquals(3, card.get("total"));
      assertEquals(List.of(5, -3, 10), rows.stream().map(r -> id(r, "quantity_change")).toList());
      assertEquals(List.of(12, 7, 10), rows.stream().map(r -> id(r, "balance_after")).toList());
      assertEquals("RECEIPT", rows.get(0).get("doc_kind"));
      assertTrue(((String) rows.get(0).get("doc_code")).startsWith("PN"));
      assertEquals("Chủ cửa hàng", rows.get(0).get("actor_name"));
      assertEquals(0, card.get("ledger_gap"));
      assertEquals(12, stock(5));
    }

    @Test
    @DisplayName("UTC016 - N - kind=move chỉ lấy dòng chuyển vị trí; kind=stock bỏ dòng chuyển vị trí")
    void utc016() {
      ledgerOfVariant5();
      place(5, 1);
      var moves = items(run(() -> inventory.history(OWNER, 5, "move", null, null, null, 0, 20)));
      assertEquals(1, moves.size());
      assertEquals("MOVE", moves.get(0).get("movement_type"));
      assertEquals("A1", moves.get(0).get("destination_label"));
      assertEquals(3, run(() -> inventory.history(FAMILY, 5, "stock", null, null, null, 0, 20)).get("total"));
    }

    @Test
    @DisplayName("UTC017 - N - Lọc theo loại chứng từ và theo khoảng ngày")
    void utc017() {
      ledgerOfVariant5();
      assertEquals(2, run(() -> inventory.history(OWNER, 5, "stock", "RECEIPT", null, null, 0, 20)).get("total"));
      var day = LocalDate.of(2026, 1, 2);
      var oneDay = items(run(() -> inventory.history(OWNER, 5, "stock", null, day, day, 0, 20)));
      assertEquals(1, oneDay.size());
      assertEquals("ADJUSTMENT", oneDay.get(0).get("movement_type"));
      assertEquals(7, id(oneDay.get(0), "balance_after"));
    }

    @Test
    @DisplayName("UTC018 - B - Phân trang thẻ kho: cỡ 0 thành 1, cỡ 1000 thành 100, trang âm thành 0")
    void utc018() {
      ledgerOfVariant5();
      var second = run(() -> inventory.history(OWNER, 5, "stock", null, null, null, 1, 0));
      assertEquals(1, second.get("size"));
      assertEquals(-3, id(items(second).get(0), "quantity_change"));
      var big = run(() -> inventory.history(OWNER, 5, "stock", null, null, null, -5, 1000));
      assertEquals(100, big.get("size"));
      assertEquals(0, big.get("page"));
      assertEquals(3, items(big).size());
    }

    @Test
    @DisplayName("UTC019 - A - Thẻ kho của biến thể không tồn tại báo 404 NOT_FOUND")
    void utc019() {
      error(fails(() -> inventory.history(OWNER, 999, "stock", null, null, null, 0, 20)), 404, "NOT_FOUND", "Không tìm thấy dữ liệu kho.");
    }
  }

  @Nested
  @DisplayName("threshold(Account a, int detail, Integer min)")
  class Threshold {
    @Test
    @DisplayName("UTC020 - N - Owner đặt ngưỡng 5: lưu DB và ghi nhật ký")
    void utc020() {
      var result = run(() -> inventory.threshold(OWNER, 1, 5));
      assertEquals(1, result.get("detail_id"));
      assertEquals(5, result.get("min_stock_quantity"));
      assertEquals(5, minStock(1));
      assertEquals("null -> 5", db.queryForObject(
          "SELECT new_value FROM audit_log WHERE action_type='INVENTORY_THRESHOLD' AND entity_id=1", String.class));
    }

    @Test
    @DisplayName("UTC021 - B - Ngưỡng 0 là ngưỡng thật (hết hàng bán được thì LOW); bỏ ngưỡng (null) thì không còn LOW")
    void utc021() {
      receive(1, 10, 5, 1000);
      hold(1, 5);
      assertEquals("IN", rowOf(listAll(OWNER), 1).get("stock_state"));
      run(() -> inventory.threshold(OWNER, 1, 0));
      assertEquals(0, minStock(1));
      assertEquals("LOW", rowOf(listAll(OWNER), 1).get("stock_state"));
      var cleared = run(() -> inventory.threshold(OWNER, 1, null));
      assertEquals("", cleared.get("min_stock_quantity"));
      assertNull(minStock(1));
      assertEquals("IN", rowOf(listAll(OWNER), 1).get("stock_state"));
      assertEquals(2, db.queryForObject("SELECT COUNT(*) FROM audit_log WHERE action_type='INVENTORY_THRESHOLD'", Integer.class));
    }

    @Test
    @DisplayName("UTC022 - B - Ngưỡng 1.000.000 hợp lệ; 1.000.001 và -1 báo 400 THRESHOLD")
    void utc022() {
      run(() -> inventory.threshold(OWNER, 1, 1_000_000));
      assertEquals(1_000_000, minStock(1));
      error(fails(() -> inventory.threshold(OWNER, 1, 1_000_001)), 400, "THRESHOLD", "Ngưỡng tối thiểu phải từ 0 đến 1.000.000.");
      error(fails(() -> inventory.threshold(OWNER, 1, -1)), 400, "THRESHOLD", "Ngưỡng tối thiểu phải từ 0 đến 1.000.000.");
      assertEquals(1_000_000, minStock(1), "ngưỡng cũ giữ nguyên");
      assertEquals(1, db.queryForObject("SELECT COUNT(*) FROM audit_log WHERE action_type='INVENTORY_THRESHOLD'", Integer.class),
          "chỉ lần hợp lệ được ghi nhật ký");
    }

    @Test
    @DisplayName("UTC023 - A - Người nhà không được đặt ngưỡng (403 WAREHOUSE_FORBIDDEN)")
    void utc023() {
      error(fails(() -> inventory.threshold(FAMILY, 1, 3)), 403, "WAREHOUSE_FORBIDDEN", "Bạn không có quyền thực hiện thao tác kho này.");
      assertNull(minStock(1));
      assertEquals(0, db.queryForObject("SELECT COUNT(*) FROM audit_log", Integer.class));
    }

    @Test
    @DisplayName("UTC024 - A - Đặt ngưỡng cho biến thể không tồn tại báo 404 NOT_FOUND")
    void utc024() {
      error(fails(() -> inventory.threshold(OWNER, 999, 3)), 404, "NOT_FOUND", "Không tìm thấy dữ liệu kho.");
      assertEquals(0, db.queryForObject("SELECT COUNT(*) FROM audit_log", Integer.class));
    }

    @Test
    @DisplayName("UTC025 - A - Đặt ngưỡng cho biến thể đã xóa báo 404 NOT_FOUND, ngưỡng không đổi")
    void utc025() {
      db.update("UPDATE product_detail SET status='DELETED' WHERE detail_id=2");
      Integer before = minStock(2);
      error(fails(() -> inventory.threshold(OWNER, 2, 3)), 404, "NOT_FOUND", "Không tìm thấy biến thể.");
      assertEquals(before, minStock(2));
      assertEquals(0, db.queryForObject("SELECT COUNT(*) FROM audit_log", Integer.class));
    }
  }

  @Nested
  @DisplayName("report(Account a, LocalDate from, LocalDate to, String q, Integer categoryId, boolean onlyMoving)")
  class Report {
    private final LocalDate jan2 = LocalDate.of(2026, 1, 2);
    private final LocalDate jan3 = LocalDate.of(2026, 1, 3);

    /** Biến thể 5: +10 @100 (1/1), bán 4 (2/1), +6 @130 (3/1), kiểm kê -1 (5/1). Tồn hiện tại 11. */
    private void data() {
      move(5, "2026-01-01 12:00:00", 10, "RECEIPT", priceLine(5, 100));
      move(5, "2026-01-02 12:00:00", -4, "ORDER_OUT", null);
      move(5, "2026-01-03 12:00:00", 6, "RECEIPT", priceLine(5, 130));
      move(5, "2026-01-05 12:00:00", -1, "ADJUSTMENT", null);
    }

    @Test
    @DisplayName("UTC026 - N - Owner xem báo cáo kỳ 2/1-3/1: đầu kỳ + nhập - xuất = cuối kỳ, có giá trị theo bình quân")
    void utc026() {
      data();
      var rep = run(() -> inventory.report(OWNER, jan2, jan3, null, null, true));
      assertEquals(true, rep.get("cost_visible"));
      var r = rowOf(rep, 5);
      assertEquals(10L, r.get("opening"));
      assertEquals(6L, r.get("increase"));
      assertEquals(4L, r.get("decrease"));
      assertEquals(12L, r.get("closing"));
      assertEquals(6L, r.get("in_RECEIPT"));
      assertEquals(4L, r.get("out_ORDER_OUT"));
      assertEquals(0L, r.get("ledger_gap"));
      assertEquals(new BigDecimal("1000"), r.get("opening_value"));
      assertEquals(new BigDecimal("1380"), r.get("closing_value"));
      @SuppressWarnings("unchecked")
      var totals = (Map<String, Object>) rep.get("totals");
      assertEquals(12L, totals.get("closing"));
      assertEquals(new BigDecimal("1380"), totals.get("closing_value"));
      assertEquals(11, stock(5), "báo cáo không đổi tồn");
    }

    @Test
    @DisplayName("UTC027 - N - Người nhà xem báo cáo: có số lượng, không có giá trị")
    void utc027() {
      data();
      var rep = run(() -> inventory.report(FAMILY, jan2, jan3, null, null, true));
      assertEquals(false, rep.get("cost_visible"));
      var r = rowOf(rep, 5);
      assertEquals(12L, r.get("closing"));
      assertFalse(r.containsKey("closing_value"));
      assertFalse(r.containsKey("opening_value"));
      @SuppressWarnings("unchecked")
      var totals = (Map<String, Object>) rep.get("totals");
      assertFalse(totals.containsKey("closing_value"));
    }

    @Test
    @DisplayName("UTC028 - N - Chỉ hàng có phát sinh, lọc danh mục và tìm theo tên")
    void utc028() {
      data();
      assertEquals(List.of(5), ids(run(() -> inventory.report(OWNER, jan2, jan3, null, null, true))));
      assertEquals(6, items(run(() -> inventory.report(OWNER, jan2, jan3, null, null, false))).size());
      assertEquals(4, items(run(() -> inventory.report(OWNER, jan2, jan3, null, 1, false))).size());
      assertEquals(2, items(run(() -> inventory.report(OWNER, jan2, jan3, "quan jean", null, false))).size());
    }

    @Test
    @DisplayName("UTC029 - A - Kỳ sai (từ ngày > đến ngày, thiếu ngày) báo 400 REPORT_PERIOD")
    void utc029() {
      error(fails(() -> inventory.report(OWNER, jan3, jan2, null, null, false)), 400, "REPORT_PERIOD", "Chọn kỳ báo cáo hợp lệ (từ ngày ≤ đến ngày).");
      error(fails(() -> inventory.report(OWNER, null, jan2, null, null, false)), 400, "REPORT_PERIOD", "Chọn kỳ báo cáo hợp lệ (từ ngày ≤ đến ngày).");
      error(fails(() -> inventory.report(OWNER, jan2, null, null, null, false)), 400, "REPORT_PERIOD", "Chọn kỳ báo cáo hợp lệ (từ ngày ≤ đến ngày).");
    }

    @Test
    @DisplayName("UTC030 - B - Đến ngày = hôm nay hợp lệ; đến ngày = ngày mai báo 400 REPORT_PERIOD")
    void utc030() {
      var today = LocalDate.now(WarehouseStore.STORE_ZONE);
      var rep = run(() -> inventory.report(OWNER, today, today, null, null, false));
      assertEquals(today.toString(), rep.get("to"));
      error(fails(() -> inventory.report(OWNER, today, today.plusDays(1), null, null, false)), 400, "REPORT_PERIOD", "Kỳ báo cáo không được sau hôm nay.");
    }

    @Test
    @DisplayName("UTC031 - A - Khách hàng (CUSTOMER) không được xem báo cáo")
    void utc031() {
      var today = LocalDate.now(WarehouseStore.STORE_ZONE);
      error(fails(() -> inventory.report(CUSTOMER, today, today, null, null, false)), 403, "WAREHOUSE_FORBIDDEN", "Bạn không có quyền thực hiện thao tác kho này.");
    }

    @Test
    @DisplayName("UTC032 - N - Biến thể đã xóa: không phát sinh trong kỳ thì ẩn, có phát sinh thì vẫn hiện")
    void utc032() {
      data();
      var others = ids(run(() -> inventory.report(OWNER, jan2, jan3, null, null, false)));
      int idle = others.stream().filter(d -> d != 5).findFirst().orElseThrow();
      db.update("UPDATE product_detail SET status='DELETED' WHERE detail_id IN (5,?)", idle);
      var after = ids(run(() -> inventory.report(OWNER, jan2, jan3, null, null, false)));
      assertFalse(after.contains(idle), "biến thể đã xóa, không phát sinh thì ẩn");
      assertTrue(after.contains(5), "biến thể đã xóa nhưng có phát sinh trong kỳ vẫn hiện");
      assertEquals(others.size() - 1, after.size());
    }
  }
}
