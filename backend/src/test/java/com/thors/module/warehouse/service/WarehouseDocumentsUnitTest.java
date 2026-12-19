package com.thors.module.warehouse.service;

import static org.junit.jupiter.api.Assertions.*;

import com.thors.common.ApiException;
import com.thors.module.account.entity.Account;
import com.thors.module.warehouse.dto.WarehouseRequests.*;
import com.thors.module.warehouse.repository.WarehouseStore;
import java.math.BigDecimal;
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
 * Unit test cho WarehouseDocuments (phiếu đặt hàng, phiếu nhập kèm kiểm hàng bằng quét, phiếu trả
 * nhà cung cấp) theo sheet "WarehouseDocuments" của Report-5.1_Unit Test. Chạy trên H2 nhúng
 * (warehouse-flow-schema.sql) vì service dùng JdbcTemplate trực tiếp.
 * Loại: N = Normal, A = Abnormal, B = Boundary.
 */
@DisplayName("WarehouseDocuments Unit Test")
class WarehouseDocumentsUnitTest {
  private static final Account OWNER = account(1, "OWNER");
  private static final Account FAMILY = account(2, "FAMILY_MEMBER");
  private static final Account CUSTOMER = account(3, "CUSTOMER");
  private static final int PRICE = 50000;

  private EmbeddedDatabase database;
  private JdbcTemplate db;
  private TransactionTemplate tx;
  private WarehouseDocuments docs;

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
    docs = new WarehouseDocuments(new WarehouseStore(db), new WarehousePolicy());
    db.update("INSERT INTO rack(rack_id,rack_code) VALUES(1,'A')");
    db.update("INSERT INTO shelf_level(shelf_level_id,rack_id,level_number) VALUES(1,1,1),(2,1,2)");
    db.update("UPDATE product_detail SET barcode='TH000001' WHERE detail_id=1");
    db.update("UPDATE product_detail SET barcode='TH000002' WHERE detail_id=2");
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

  /** Kiểm mã HTTP, mã lỗi và đúng nguyên văn thông báo lỗi. */
  private static void assertError(ApiException e, int status, String code, String message) {
    assertEquals(status, e.status);
    assertEquals(code, e.code);
    assertEquals(message, e.getMessage());
  }

  private static final String FORBIDDEN = "Bạn không có quyền thực hiện thao tác kho này.";
  /** Nhãn biến thể 1 / 2 trong dữ liệu mẫu (sản phẩm · màu · size). */
  private static final String V1 = "Áo thun · Đen · M";
  private static final String V2 = "Áo thun · Đen · L";

  private static int id(Map<String, Object> row) {
    return ((Number) row.get("receipt_id")).intValue();
  }

  private int stock(int detail) {
    return db.queryForObject("SELECT stock_quantity FROM product_detail WHERE detail_id=?", Integer.class, detail);
  }

  private String status(int doc) {
    return db.queryForObject("SELECT status FROM stock_receipt WHERE receipt_id=?", String.class, doc);
  }

  private int line(int doc, int detail) {
    return db.queryForObject("SELECT receipt_item_id FROM stock_receipt_item WHERE receipt_id=? AND detail_id=?",
        Integer.class, doc, detail);
  }

  private int scanned(int item) {
    return db.queryForObject("SELECT scanned_quantity FROM stock_receipt_item WHERE receipt_item_id=?", Integer.class, item);
  }

  private int audits(String action, int doc) {
    return db.queryForObject("SELECT COUNT(*) FROM audit_log WHERE action_type=? AND entity_id=?", Integer.class, action, doc);
  }

  private int movements(String type) {
    return db.queryForObject("SELECT COUNT(*) FROM stock_adjustment WHERE movement_type=?", Integer.class, type);
  }

  private static Line poLine(int detail, int qty) {
    return new Line(detail, qty, BigDecimal.valueOf(PRICE), null);
  }

  /** Phiếu đặt nháp của {@code who} với các cặp (biến thể, số lượng). */
  private int draftOrder(Account who, int... detailQty) {
    var lines = new ArrayList<Line>();
    for (int i = 0; i < detailQty.length; i += 2) lines.add(poLine(detailQty[i], detailQty[i + 1]));
    return id(run(() -> docs.create(who, new Document("PURCHASE_ORDER", null, "NCC A", null, lines))));
  }

  private int confirmedOrder(int... detailQty) {
    int po = draftOrder(OWNER, detailQty);
    run(() -> docs.confirm(OWNER, po));
    return po;
  }

  /**
   * Phiếu nhập nháp từ phiếu đặt {@code po}, một dòng biến thể {@code detail}. Nhận khác số còn thiếu của
   * đơn đặt thì phải ghi lý do, nên khi số lượng lệch helper ghi kèm lý do "NCC giao theo đợt".
   */
  private int draftReceipt(int po, int detail, int qty) {
    int src = line(po, detail);
    int left = db.queryForObject("SELECT quantity FROM stock_receipt_item WHERE receipt_item_id=?", Integer.class, src)
        - db.queryForObject("SELECT COALESCE(SUM(i.quantity),0) FROM stock_receipt_item i"
            + " JOIN stock_receipt r ON r.receipt_id=i.receipt_id"
            + " WHERE i.source_receipt_item_id=? AND r.receipt_type='RECEIPT' AND r.status='CONFIRMED'", Integer.class, src);
    String note = qty == left ? null : "NCC giao theo đợt";
    return id(run(() -> docs.create(OWNER, new Document("RECEIPT", po, null, note,
        List.of(new Line(detail, qty, BigDecimal.valueOf(PRICE), src))))));
  }

  /** Phiếu nhập đã Owner xác nhận, đang chờ kiểm hàng (APPROVED). */
  private int approvedReceipt(int po, int detail, int qty) {
    int r = draftReceipt(po, detail, qty);
    run(() -> docs.confirm(OWNER, r));
    return r;
  }

  /** Quét đủ và chốt nhận: tồn kho tăng đúng số lượng. */
  private int receivedReceipt(int po, int detail, int qty) {
    int r = approvedReceipt(po, detail, qty);
    db.update("UPDATE stock_receipt_item SET scanned_quantity=quantity WHERE receipt_id=?", r);
    run(() -> docs.receive(OWNER, r, null));
    return r;
  }

  /** Đã nhập {@code qty} biến thể 1 vào kho; trả về mã phiếu nhập. */
  private int stockedReceipt(int qty) {
    return receivedReceipt(confirmedOrder(1, qty), 1, qty);
  }

  private int returnDoc(int receipt, int qty, String reason) {
    return id(run(() -> docs.create(OWNER, new Document("SUPPLIER_RETURN", receipt, null, reason,
        List.of(new Line(1, qty, BigDecimal.valueOf(PRICE), line(receipt, 1)))))));
  }

  /** Đặt biến thể 1 ở tầng 1 kệ A (quantity 1 = có ở đây); trả về product_location_id. */
  private int place() {
    db.update("INSERT INTO product_location(detail_id,shelf_level_id,quantity) VALUES(1,1,1)");
    return db.queryForObject("SELECT MAX(product_location_id) FROM product_location", Integer.class);
  }

  private int at(int location) {
    return db.queryForObject("SELECT quantity FROM product_location WHERE product_location_id=?", Integer.class, location);
  }

  /** Một dòng đơn bán online đang giữ {@code qty} chiếc. */
  private void hold(int detail, int qty) {
    db.update("INSERT INTO orders(order_number,order_type,order_status)"
        + " VALUES(?,'Online','PENDING_CONFIRMATION')", "ORD-" + UUID.randomUUID().toString().substring(0, 8));
    int order = db.queryForObject("SELECT MAX(order_id) FROM orders", Integer.class);
    db.update("INSERT INTO order_item(order_id,detail_id,quantity,reserved_quantity) VALUES(?,?,?,?)", order, detail, qty, qty);
  }

  // ---------- create ----------

  @Nested
  @DisplayName("create(Account a, Document r)")
  class Create {
    @Test
    @DisplayName("UTC001 - N - OWNER tạo phiếu đặt hàng: lưu nháp, tên NCC được cắt khoảng trắng, ghi nhật ký")
    void utc001() {
      var doc = run(() -> docs.create(OWNER, new Document("PURCHASE_ORDER", null, "  NCC A  ", "Đặt hàng tháng 12",
          List.of(poLine(1, 10), poLine(2, 5)))));
      int po = id(doc);
      assertEquals("DRAFT", doc.get("status"));
      assertEquals("PURCHASE_ORDER", doc.get("receipt_type"));
      assertEquals("NCC A", doc.get("manufacturer_name"));
      assertEquals(1, ((Number) doc.get("created_by")).intValue());
      assertEquals(2, db.queryForObject("SELECT COUNT(*) FROM stock_receipt_item WHERE receipt_id=?", Integer.class, po));
      assertEquals(1, audits("DOCUMENT_CREATE", po));
      assertEquals(0, stock(1), "phiếu đặt không làm đổi tồn kho");
    }

    @Test
    @DisplayName("UTC002 - N - FAMILY_MEMBER được tạo phiếu đặt hàng (nháp, người tạo là người nhà)")
    void utc002() {
      var doc = run(() -> docs.create(FAMILY, new Document("PURCHASE_ORDER", null, "NCC A", null, List.of(poLine(1, 3)))));
      assertEquals("DRAFT", doc.get("status"));
      assertEquals(2, ((Number) doc.get("created_by")).intValue());
      assertEquals(1, audits("DOCUMENT_CREATE", id(doc)));
    }

    @Test
    @DisplayName("UTC003 - A - CUSTOMER tạo phiếu đặt → 403 WAREHOUSE_FORBIDDEN")
    void utc003() {
      var e = fails(() -> docs.create(CUSTOMER, new Document("PURCHASE_ORDER", null, "NCC A", null, List.of(poLine(1, 3)))));
      assertError(e, 403, "WAREHOUSE_FORBIDDEN", FORBIDDEN);
      assertEquals(0, db.queryForObject("SELECT COUNT(*) FROM stock_receipt", Integer.class));
    }

    @Test
    @DisplayName("UTC004 - A - Phiếu đặt không nhập nhà cung cấp (chỉ khoảng trắng) → 409 WAREHOUSE_CONFLICT")
    void utc004() {
      var e = fails(() -> docs.create(OWNER, new Document("PURCHASE_ORDER", null, "   ", null, List.of(poLine(1, 3)))));
      assertError(e, 409, "WAREHOUSE_CONFLICT", "Phiếu đặt phải có nhà sản xuất/nhà cung cấp và không có phiếu nguồn.");
    }

    @Test
    @DisplayName("UTC005 - A - Phiếu đặt có hai dòng cùng màu/size → 409 WAREHOUSE_CONFLICT")
    void utc005() {
      var e = fails(() -> docs.create(OWNER, new Document("PURCHASE_ORDER", null, "NCC A", null,
          List.of(poLine(1, 3), poLine(1, 2)))));
      assertError(e, 409, "WAREHOUSE_CONFLICT", "Mỗi màu/size chỉ được có một dòng trong phiếu.");
    }

    @Test
    @DisplayName("UTC006 - A - Phiếu đặt chọn biến thể không tồn tại → 404 NOT_FOUND")
    void utc006() {
      var e = fails(() -> docs.create(OWNER, new Document("PURCHASE_ORDER", null, "NCC A", null, List.of(poLine(999, 3)))));
      assertError(e, 404, "NOT_FOUND", "Không tìm thấy dữ liệu kho.");
    }

    @Test
    @DisplayName("UTC007 - B - Phiếu nhập đúng bằng số còn thiếu của phiếu đặt → tạo nháp, chưa cộng tồn")
    void utc007() {
      int po = confirmedOrder(1, 10);
      int r = draftReceipt(po, 1, 10);
      assertEquals("DRAFT", status(r));
      assertEquals(po, db.queryForObject("SELECT source_receipt_id FROM stock_receipt WHERE receipt_id=?", Integer.class, r));
      assertEquals(0, stock(1));
      assertEquals(1, audits("DOCUMENT_CREATE", r));
    }

    @Test
    @DisplayName("UTC008 - B - Phiếu nhập vượt số còn thiếu 1 chiếc mà không ghi lý do → 409 WAREHOUSE_CONFLICT")
    void utc008() {
      int po = confirmedOrder(1, 10);
      var e = fails(() -> docs.create(OWNER, new Document("RECEIPT", po, null, null,
          List.of(new Line(1, 11, BigDecimal.valueOf(PRICE), line(po, 1))))));
      assertError(e, 409, "WAREHOUSE_CONFLICT", "Số nhận thực tế khác đơn đặt (thừa 1 sản phẩm). Nhập lý do.");
      assertEquals(1, db.queryForObject("SELECT COUNT(*) FROM stock_receipt", Integer.class), "chỉ còn đơn đặt");
    }

    @Test
    @DisplayName("UTC009 - A - Phiếu nhập có đơn giá khác giá đặt → 409 WAREHOUSE_CONFLICT")
    void utc009() {
      int po = confirmedOrder(1, 10);
      var e = fails(() -> docs.create(OWNER, new Document("RECEIPT", po, null, null,
          List.of(new Line(1, 10, BigDecimal.valueOf(PRICE + 1000), line(po, 1))))));
      assertError(e, 409, "WAREHOUSE_CONFLICT", "Đơn giá thực nhập khác giá đặt cần Owner duyệt kèm lý do;"
          + " schema hiện tại chưa lưu được nên phiếu nhập giữ giá đặt.");
    }

    @Test
    @DisplayName("UTC010 - A - Phiếu nhập từ phiếu đặt chưa xác nhận (nháp) → 409 WAREHOUSE_CONFLICT")
    void utc010() {
      int po = draftOrder(OWNER, 1, 10);
      var e = fails(() -> draftReceipt(po, 1, 5));
      assertError(e, 409, "WAREHOUSE_CONFLICT", "Phiếu nguồn phải được xác nhận và chưa đóng/hủy.");
    }

    @Test
    @DisplayName("UTC011 - A - Phiếu nhập từ phiếu đặt đã nhận đủ → 409 WAREHOUSE_CONFLICT")
    void utc011() {
      int po = confirmedOrder(1, 5);
      receivedReceipt(po, 1, 5);
      var e = fails(() -> draftReceipt(po, 1, 1));
      assertError(e, 409, "WAREHOUSE_CONFLICT", "Đơn đặt đã nhận đủ nên không lập phiếu nhập thông thường."
          + " Nhận vượt cần luồng ngoại lệ do Owner duyệt, hiện chưa có chỗ lưu trong schema.");
    }

    @Test
    @DisplayName("UTC012 - N - Phiếu trả NCC từ phiếu nhập đã nhận hàng → tạo nháp, chưa trừ tồn")
    void utc012() {
      int r = stockedReceipt(10);
      int ret = returnDoc(r, 4, "Lỗi may");
      assertEquals("DRAFT", status(ret));
      assertEquals("SUPPLIER_RETURN", db.queryForObject("SELECT receipt_type FROM stock_receipt WHERE receipt_id=?", String.class, ret));
      assertEquals(10, stock(1));
      assertEquals(1, audits("DOCUMENT_CREATE", ret));
    }

    @Test
    @DisplayName("UTC013 - B - Phiếu trả vượt số còn được trả 1 chiếc (đã xuất trả trước đó) → 409 WAREHOUSE_CONFLICT")
    void utc013() {
      int r = stockedReceipt(10);
      int first = returnDoc(r, 8, "Lỗi may");
      run(() -> docs.confirm(OWNER, first, null));
      var e = fails(() -> returnDoc(r, 3, "Lỗi màu"));
      assertError(e, 409, "WAREHOUSE_CONFLICT", "Trả vượt: đã nhập 10, đã trả/đã duyệt trả 8, còn được trả 2, lần này 3.");
      int ok = returnDoc(r, 2, "Lỗi màu");
      assertEquals("DRAFT", status(ok), "đúng bằng số còn được trả (2) thì cho tạo");
      assertEquals(1, audits("DOCUMENT_CREATE", ok));
    }

    @Test
    @DisplayName("UTC014 - A - Phiếu trả lấy nguồn là phiếu đặt (không phải phiếu nhập) → 409 WAREHOUSE_CONFLICT")
    void utc014() {
      int po = confirmedOrder(1, 10);
      var e = fails(() -> docs.create(OWNER, new Document("SUPPLIER_RETURN", po, null, "Lỗi",
          List.of(new Line(1, 1, BigDecimal.valueOf(PRICE), line(po, 1))))));
      assertError(e, 409, "WAREHOUSE_CONFLICT", "Phiếu nguồn phải được xác nhận và chưa đóng/hủy.");
    }
  }

  // ---------- confirm(a, id) ----------

  @Nested
  @DisplayName("confirm(Account a, int id)")
  class Confirm {
    @Test
    @DisplayName("UTC015 - N - OWNER xác nhận phiếu đặt nháp → CONFIRMED, lưu người xác nhận và nhật ký")
    void utc015() {
      int po = draftOrder(OWNER, 1, 10);
      var doc = run(() -> docs.confirm(OWNER, po));
      assertEquals("CONFIRMED", doc.get("status"));
      assertEquals(1, ((Number) doc.get("confirmed_by")).intValue());
      assertNotNull(doc.get("confirmed_at"));
      assertEquals(1, audits("DOCUMENT_CONFIRM", po));
    }

    @Test
    @DisplayName("UTC016 - N - OWNER xác nhận phiếu đặt người nhà đã gửi (PENDING_CONFIRMATION) → CONFIRMED")
    void utc016() {
      int po = draftOrder(FAMILY, 1, 10);
      run(() -> docs.submit(FAMILY, po));
      assertEquals("PENDING_CONFIRMATION", status(po));
      run(() -> docs.confirm(OWNER, po));
      assertEquals("CONFIRMED", status(po));
      assertEquals(1, audits("DOCUMENT_CONFIRM", po));
    }

    @Test
    @DisplayName("UTC017 - A - FAMILY_MEMBER xác nhận phiếu đặt → 403 WAREHOUSE_FORBIDDEN, phiếu giữ nguyên")
    void utc017() {
      int po = draftOrder(FAMILY, 1, 10);
      var e = fails(() -> docs.confirm(FAMILY, po));
      assertError(e, 403, "WAREHOUSE_FORBIDDEN", FORBIDDEN);
      assertEquals("DRAFT", status(po));
    }

    @Test
    @DisplayName("UTC018 - B - Xác nhận lại phiếu đặt đã xác nhận → trả phiếu cũ, không ghi thêm nhật ký")
    void utc018() {
      int po = confirmedOrder(1, 10);
      var doc = run(() -> docs.confirm(OWNER, po));
      assertEquals("CONFIRMED", doc.get("status"));
      assertEquals(1, audits("DOCUMENT_CONFIRM", po));
    }

    @Test
    @DisplayName("UTC019 - A - Xác nhận phiếu đặt đã hủy → 409 WAREHOUSE_CONFLICT")
    void utc019() {
      int po = draftOrder(OWNER, 1, 10);
      run(() -> docs.end(OWNER, po, "cancel", "Không đặt nữa"));
      var e = fails(() -> docs.confirm(OWNER, po));
      assertError(e, 409, "WAREHOUSE_CONFLICT", "Phiếu không ở trạng thái có thể xác nhận.");
      assertEquals("CANCELLED", status(po));
    }

    @Test
    @DisplayName("UTC020 - A - Xác nhận phiếu đặt đã đóng → 409 WAREHOUSE_CONFLICT")
    void utc020() {
      int po = confirmedOrder(1, 10);
      run(() -> docs.end(OWNER, po, "close", "NCC hết hàng"));
      var e = fails(() -> docs.confirm(OWNER, po));
      assertError(e, 409, "WAREHOUSE_CONFLICT", "Phiếu không ở trạng thái có thể xác nhận.");
      assertEquals("CLOSED", status(po));
    }

    @Test
    @DisplayName("UTC021 - N - OWNER xác nhận phiếu nhập → APPROVED (chờ kiểm hàng), số quét về 0, tồn chưa đổi")
    void utc021() {
      int po = confirmedOrder(1, 10);
      int r = draftReceipt(po, 1, 6);
      var doc = run(() -> docs.confirm(OWNER, r));
      assertEquals("APPROVED", doc.get("status"));
      assertEquals(0, scanned(line(r, 1)));
      assertEquals(0, stock(1));
      assertEquals(0, movements("RECEIPT"));
      assertEquals(1, audits("DOCUMENT_CONFIRM", r));
    }

    @Test
    @DisplayName("UTC022 - B - Xác nhận lại phiếu nhập đang chờ kiểm hàng → trả phiếu cũ, giữ số đã quét")
    void utc022() {
      int po = confirmedOrder(1, 10);
      int r = approvedReceipt(po, 1, 6);
      run(() -> docs.scan(OWNER, r, new Scan("TH000001", null, null, null)));
      var doc = run(() -> docs.confirm(OWNER, r));
      assertEquals("APPROVED", doc.get("status"));
      assertEquals(1, scanned(line(r, 1)));
      assertEquals(1, audits("DOCUMENT_CONFIRM", r));
    }
  }

  // ---------- confirm(a, id, expectedRemaining) ----------

  @Nested
  @DisplayName("confirm(Account a, int id, Map<Integer, Integer> expectedRemaining)")
  class ConfirmExpected {
    @Test
    @DisplayName("UTC023 - N - Số còn thiếu lúc xem khớp hiện tại → phiếu nhập APPROVED")
    void utc023() {
      int po = confirmedOrder(1, 10);
      int r = draftReceipt(po, 1, 4);
      var doc = run(() -> docs.confirm(OWNER, r, Map.of(line(po, 1), 10)));
      assertEquals("APPROVED", doc.get("status"));
      assertEquals(1, audits("DOCUMENT_CONFIRM", r));
    }

    @Test
    @DisplayName("UTC024 - A - Số còn thiếu đã đổi do đợt nhập khác vừa chốt → 409 WAREHOUSE_STALE")
    void utc024() {
      int po = confirmedOrder(1, 10);
      int src = line(po, 1);
      int r = draftReceipt(po, 1, 3);
      // Lúc xem thấy còn thiếu 10; trong lúc đó một đợt nhập 4 chiếc khác của đơn này đã được chốt.
      db.update("INSERT INTO stock_receipt(receipt_type,source_receipt_id,created_by,status) VALUES('RECEIPT',?,1,'CONFIRMED')", po);
      int other = db.queryForObject("SELECT MAX(receipt_id) FROM stock_receipt", Integer.class);
      db.update("INSERT INTO stock_receipt_item(receipt_id,detail_id,source_receipt_item_id,quantity,unit_price,scanned_quantity)"
          + " VALUES(?,1,?,4,?,4)", other, src, PRICE);
      var e = fails(() -> docs.confirm(OWNER, r, Map.of(src, 10)));
      assertError(e, 409, "WAREHOUSE_STALE", "Số liệu đơn đặt đã thay đổi do có đợt nhập khác vừa được xác nhận. "
          + V1 + ": còn thiếu lúc xem 10, hiện tại 6. Hãy tải lại và xác nhận lại.");
      assertEquals("DRAFT", status(r));
    }
  }

  // ---------- confirm(a, id, expectedRemaining): xuất trả NCC ----------

  @Nested
  @DisplayName("confirm(Account a, int id, Map<Integer, Integer> expectedRemaining) - xác nhận và xuất trả NCC")
  class ConfirmDispatch {
    @Test
    @DisplayName("UTC025 - N - Xác nhận và xuất trả 5 → CONFIRMED, tồn 10→5, chỉ trừ tổng tồn, hàng vẫn ở kệ")
    void utc025() {
      int r = stockedReceipt(10);
      int shelf = place();
      int ret = returnDoc(r, 5, "Lỗi may");
      var doc = run(() -> docs.confirm(OWNER, ret, null));
      assertEquals("CONFIRMED", doc.get("status"));
      assertEquals(5, stock(1));
      assertEquals(1, at(shelf), "kho không đếm theo kệ: còn hàng thì vẫn ở kệ");
      assertEquals(1, movements("SUPPLIER_RETURN"));
      assertEquals(1, audits("DOCUMENT_APPROVE", ret));
      assertEquals(1, audits("DOCUMENT_DISPATCH", ret));
    }

    @Test
    @DisplayName("UTC026 - B - Bấm xuất trả lần hai trên phiếu đã xuất → trả phiếu cũ, không trừ tồn thêm")
    void utc026() {
      int r = stockedReceipt(10);
      int ret = returnDoc(r, 5, "Lỗi may");
      run(() -> docs.confirm(OWNER, ret, null));
      var doc = run(() -> docs.confirm(OWNER, ret, null));
      assertEquals("CONFIRMED", doc.get("status"));
      assertEquals(5, stock(1));
      assertEquals(1, movements("SUPPLIER_RETURN"));
      assertEquals(1, audits("DOCUMENT_DISPATCH", ret));
    }

    @Test
    @DisplayName("UTC027 - A - Tồn hiện tại không đủ số cần trả → 409 WAREHOUSE_CONFLICT, phiếu vẫn nháp")
    void utc027() {
      int r = stockedReceipt(10);
      int ret = returnDoc(r, 5, "Lỗi may");
      db.update("UPDATE product_detail SET stock_quantity=3 WHERE detail_id=1"); // đã bán 7 chiếc
      var e = fails(() -> docs.confirm(OWNER, ret, null));
      assertError(e, 409, "WAREHOUSE_CONFLICT", V1 + ": tồn hiện tại 3, không đủ trả 5.");
      assertEquals("DRAFT", status(ret), "duyệt bị hoàn tác cùng transaction");
      assertEquals(3, stock(1));
    }

    @Test
    @DisplayName("UTC028 - B - Trả hết 10 chiếc (tồn về 0) → xuất trả đủ, hàng được gỡ khỏi kệ")
    void utc028() {
      int r = stockedReceipt(10);
      int shelf = place();
      int ret = returnDoc(r, 10, "Lỗi may");
      var doc = run(() -> docs.confirm(OWNER, ret, null));
      assertEquals("CONFIRMED", doc.get("status"));
      assertEquals(0, stock(1));
      assertEquals(-10, db.queryForObject("SELECT quantity_change FROM stock_adjustment WHERE movement_type='SUPPLIER_RETURN'", Integer.class));
      assertEquals(0, at(shelf), "hết hàng thì không còn ở kệ");
    }

    @Test
    @DisplayName("UTC029 - A - Phiếu trả chưa nhập lý do → 409 WAREHOUSE_CONFLICT")
    void utc029() {
      int r = stockedReceipt(10);
      int ret = returnDoc(r, 2, null);
      var e = fails(() -> docs.confirm(OWNER, ret, null));
      assertError(e, 409, "WAREHOUSE_CONFLICT", "Nhập lý do trả hàng trước khi gửi duyệt hoặc xác nhận.");
    }

    @Test
    @DisplayName("UTC030 - A - FAMILY_MEMBER xuất trả → 403 WAREHOUSE_FORBIDDEN")
    void utc030() {
      int r = stockedReceipt(10);
      int ret = returnDoc(r, 2, "Lỗi may");
      var e = fails(() -> docs.confirm(FAMILY, ret, null));
      assertError(e, 403, "WAREHOUSE_FORBIDDEN", FORBIDDEN);
      assertEquals(10, stock(1));
    }

    @Test
    @DisplayName("UTC031 - B - Tồn sau trả nhỏ hơn hàng giữ cho đơn bán 1 chiếc (10-5 < 6) → 409 WAREHOUSE_CONFLICT")
    void utc031() {
      int r = stockedReceipt(10);
      hold(1, 6);
      int ret = returnDoc(r, 5, "Lỗi may");
      var e = fails(() -> docs.confirm(OWNER, ret, null));
      assertError(e, 409, "WAREHOUSE_CONFLICT", V1 + ": tồn 10, đang giữ cho đơn bán 6 — chỉ xuất trả được tối đa 4.");
      assertEquals(10, stock(1));
    }

    @Test
    @DisplayName("UTC032 - B - Tồn sau trả đúng bằng hàng giữ (10-5 = 5) → xuất trả thành công")
    void utc032() {
      int r = stockedReceipt(10);
      hold(1, 5);
      int ret = returnDoc(r, 5, "Lỗi may");
      run(() -> docs.confirm(OWNER, ret, null));
      assertEquals("CONFIRMED", status(ret));
      assertEquals(5, stock(1));
      assertEquals(1, audits("DOCUMENT_APPROVE", ret));
      assertEquals(1, audits("DOCUMENT_DISPATCH", ret));
    }

    @Test
    @DisplayName("UTC033 - A - Xuất trả phiếu trả đã hủy → 409 WAREHOUSE_CONFLICT, tồn giữ nguyên")
    void utc033() {
      int r = stockedReceipt(10);
      int ret = returnDoc(r, 3, "Lỗi may");
      run(() -> docs.end(OWNER, ret, "cancel", "Không trả nữa"));
      var e = fails(() -> docs.confirm(OWNER, ret, null));
      assertError(e, 409, "WAREHOUSE_CONFLICT", "Chỉ xuất trả phiếu đã duyệt (chờ xuất trả).");
      assertEquals("CANCELLED", status(ret));
      assertEquals(10, stock(1));
    }
  }

  // ---------- scan ----------

  @Nested
  @DisplayName("scan(Account a, int id, Scan r)")
  class ScanCheck {
    @Test
    @DisplayName("UTC034 - N - Quét mã hàng có trong phiếu → số đã quét của dòng tăng 1, tồn chưa đổi")
    void utc034() {
      int r = approvedReceipt(confirmedOrder(1, 10), 1, 3);
      var row = run(() -> docs.scan(FAMILY, r, new Scan(" th000001 ", null, null, null)));
      assertEquals(1, row.get("scanned_quantity"));
      assertEquals(1, scanned(line(r, 1)));
      assertEquals(0, stock(1));
    }

    @Test
    @DisplayName("UTC035 - A - Quét mã không có trong hệ thống → 404 BARCODE_NOT_FOUND")
    void utc035() {
      int r = approvedReceipt(confirmedOrder(1, 10), 1, 3);
      var e = fails(() -> docs.scan(OWNER, r, new Scan("TH999999", null, null, null)));
      assertError(e, 404, "BARCODE_NOT_FOUND", "Không tìm thấy hàng hóa có mã TH999999.");
    }

    @Test
    @DisplayName("UTC036 - A - Quét mã của biến thể không thuộc phiếu nhập → 409 SCAN_NOT_IN_RECEIPT")
    void utc036() {
      int r = approvedReceipt(confirmedOrder(1, 10), 1, 3);
      var e = fails(() -> docs.scan(OWNER, r, new Scan("TH000002", null, null, null)));
      assertError(e, 409, "SCAN_NOT_IN_RECEIPT", V2 + " không có trong phiếu nhập này. Kiểm tra lại hàng giao (sai mẫu/màu/size?).");
      assertEquals(0, scanned(line(r, 1)));
    }

    @Test
    @DisplayName("UTC037 - B - Đã quét đủ số trên phiếu: quét tiếp (FAMILY_MEMBER hay OWNER) → 409 SCAN_OVER, giữ số đã quét")
    void utc037() {
      int r = approvedReceipt(confirmedOrder(1, 10), 1, 2);
      run(() -> docs.scan(OWNER, r, new Scan("TH000001", null, null, null)));
      run(() -> docs.scan(OWNER, r, new Scan("TH000001", null, null, null)));
      var e = fails(() -> docs.scan(FAMILY, r, new Scan("TH000001", null, null, null)));
      assertError(e, 409, "SCAN_OVER", V1 + ": phiếu chỉ có 2 sản phẩm, đã đếm đủ. Không cộng thêm được.");
      assertError(fails(() -> docs.scan(OWNER, r, new Scan("TH000001", null, null, null))), 409, "SCAN_OVER", V1 + ": phiếu chỉ có 2 sản phẩm, đã đếm đủ. Không cộng thêm được.");
      assertEquals(2, scanned(line(r, 1)));
    }

    @Test
    @DisplayName("UTC038 - B - OWNER gửi over=true khi quét vượt 1 → vẫn 409 SCAN_OVER (số trên phiếu đã là số thực nhận)")
    void utc038() {
      int r = approvedReceipt(confirmedOrder(1, 10), 1, 2);
      int item = line(r, 1);
      run(() -> docs.scan(OWNER, r, new Scan(null, item, 2, null)));
      var e = fails(() -> docs.scan(OWNER, r, new Scan("TH000001", null, null, true)));
      assertError(e, 409, "SCAN_OVER", V1 + ": phiếu chỉ có 2 sản phẩm, đã đếm đủ. Không cộng thêm được.");
      assertEquals(2, scanned(item));
    }

    @Test
    @DisplayName("UTC039 - A - FAMILY_MEMBER gửi over=true khi quét vượt → vẫn 409 SCAN_OVER")
    void utc039() {
      int r = approvedReceipt(confirmedOrder(1, 10), 1, 2);
      int item = line(r, 1);
      var e = fails(() -> docs.scan(FAMILY, r, new Scan(null, item, 3, true)));
      assertError(e, 409, "SCAN_OVER", V1 + ": phiếu chỉ có 2 sản phẩm, đã đếm đủ. Không cộng thêm được.");
      assertEquals(0, scanned(item));
    }

    @Test
    @DisplayName("UTC040 - B - Nhập tay số lượng 0 cho dòng (bớt về 0) → số quét = 0")
    void utc040() {
      int r = approvedReceipt(confirmedOrder(1, 10), 1, 3);
      int item = line(r, 1);
      run(() -> docs.scan(OWNER, r, new Scan("TH000001", null, null, null)));
      var row = run(() -> docs.scan(OWNER, r, new Scan(null, item, 0, null)));
      assertEquals(0, row.get("scanned_quantity"));
      assertEquals(0, scanned(item));
    }

    @Test
    @DisplayName("UTC041 - A - Quét trên phiếu nhập chưa xác nhận (nháp) → 409 WAREHOUSE_CONFLICT")
    void utc041() {
      int r = draftReceipt(confirmedOrder(1, 10), 1, 3);
      var e = fails(() -> docs.scan(OWNER, r, new Scan("TH000001", null, null, null)));
      assertError(e, 409, "WAREHOUSE_CONFLICT", "Phiếu nhập không ở trạng thái chờ kiểm hàng.");
    }
  }

  // ---------- receive ----------

  @Nested
  @DisplayName("receive(Account a, int id, String reason)")
  class Receive {
    @Test
    @DisplayName("UTC042 - N - FAMILY_MEMBER chốt nhận khi số quét khớp phiếu → CONFIRMED, cộng tồn; nhận thiếu thì đơn đặt tự đóng")
    void utc042() {
      int po = confirmedOrder(1, 10);
      int r = approvedReceipt(po, 1, 3);
      db.update("UPDATE stock_receipt_item SET scanned_quantity=3 WHERE receipt_id=?", r);
      var doc = run(() -> docs.receive(FAMILY, r, null));
      assertEquals("CONFIRMED", doc.get("status"));
      assertEquals(3, stock(1));
      assertEquals(1, movements("RECEIPT"));
      assertEquals(0, ((Number) doc.get("paid_before_tracking")).intValue());
      assertNull(doc.get("receive_note"));
      assertEquals(1, audits("DOCUMENT_RECEIVE", r));
      assertEquals(List.of(String.format("Đơn đặt PD%05d nhận thiếu 7 sản phẩm (phiếu nhập PN%05d)."
              + " Đơn đã tự đóng; cần thêm hàng thì lập đơn đặt mới.", po, r)),
          db.queryForList("SELECT message FROM notification WHERE type='WAREHOUSE_SHORTAGE' AND related_entity_id=?",
              String.class, po));
      assertEquals("CLOSED", status(po));
    }

    @Test
    @DisplayName("UTC043 - N - OWNER nhập kho khi mất hàng (đếm thiếu) kèm lý do → kho cộng số đã đếm, phiếu giữ số, ghi hao hụt")
    void utc043() {
      int po = confirmedOrder(1, 10);
      int r = approvedReceipt(po, 1, 5);
      int item = line(r, 1);
      db.update("UPDATE stock_receipt_item SET scanned_quantity=4 WHERE receipt_item_id=?", item);
      var doc = run(() -> docs.receive(OWNER, r, "  Rơi mất 1  ", null, true));
      assertEquals("CONFIRMED", doc.get("status"));
      assertEquals(V1 + ": mất 1 (phiếu 5, đếm 4) · Lý do: Rơi mất 1", doc.get("receive_note"));
      assertEquals(4, stock(1));
      assertEquals(5, db.queryForObject("SELECT quantity FROM stock_receipt_item WHERE receipt_item_id=?", Integer.class, item),
          "nhà cung cấp đã giao đủ nên phiếu giữ số và tiền");
      assertEquals(1, db.queryForObject("SELECT COUNT(*) FROM notification WHERE type='WAREHOUSE_SHORTAGE' AND related_entity_id=?",
          Integer.class, po));
      assertEquals(1, audits("DOCUMENT_RECEIVE", r));
    }

    @Test
    @DisplayName("UTC044 - A - FAMILY_MEMBER nhập kho khi mất hàng (số quét thiếu) → 403 WAREHOUSE_FORBIDDEN")
    void utc044() {
      int r = approvedReceipt(confirmedOrder(1, 10), 1, 3);
      db.update("UPDATE stock_receipt_item SET scanned_quantity=2 WHERE receipt_id=?", r);
      var e = fails(() -> docs.receive(FAMILY, r, "Thiếu 1", null, true));
      assertError(e, 403, "WAREHOUSE_FORBIDDEN", FORBIDDEN);
      assertEquals("APPROVED", status(r));
      assertEquals(0, stock(1));
    }

    @Test
    @DisplayName("UTC045 - A - Chốt nhận khi chưa quét đủ tem; nhập kho mất hàng mà không nhập lý do → 409 WAREHOUSE_CONFLICT")
    void utc045() {
      int r = approvedReceipt(confirmedOrder(1, 10), 1, 3);
      db.update("UPDATE stock_receipt_item SET scanned_quantity=2 WHERE receipt_id=?", r);
      var e = fails(() -> docs.receive(OWNER, r, "Thiếu 1"));
      assertError(e, 409, "WAREHOUSE_CONFLICT",
          "Chưa quét đủ tem (" + V1 + ": phiếu 3, quét 2). Quét đủ số trên phiếu rồi mới nhập kho.");
      e = fails(() -> docs.receive(OWNER, r, "   ", null, true));
      assertError(e, 409, "WAREHOUSE_CONFLICT", "Nhập lý do mất hàng.");
      assertEquals("APPROVED", status(r));
      assertEquals(0, stock(1));
    }

    @Test
    @DisplayName("UTC046 - B - Chốt nhận khi chưa quét sản phẩm nào (tổng 0) → 409 WAREHOUSE_CONFLICT")
    void utc046() {
      int r = approvedReceipt(confirmedOrder(1, 10), 1, 3);
      var e = fails(() -> docs.receive(OWNER, r, "Hàng chưa về"));
      assertError(e, 409, "WAREHOUSE_CONFLICT", "Chưa quét sản phẩm nào. Nếu hàng chưa về, hãy hủy phiếu nhập.");
      assertEquals("APPROVED", status(r));
    }

    @Test
    @DisplayName("UTC047 - B - Chốt nhận lần hai trên phiếu đã nhận → trả phiếu cũ, không cộng tồn thêm")
    void utc047() {
      int po = confirmedOrder(1, 10);
      int r = receivedReceipt(po, 1, 3);
      var doc = run(() -> docs.receive(OWNER, r, null));
      assertEquals("CONFIRMED", doc.get("status"));
      assertEquals(3, stock(1));
      assertEquals(1, movements("RECEIPT"));
      assertEquals(1, audits("DOCUMENT_RECEIVE", r));
    }
  }

  // ---------- end ----------

  @Nested
  @DisplayName("end(Account a, int id, String action, String reason)")
  class End {
    @Test
    @DisplayName("UTC048 - N - Nhập một phần thì đơn đặt tự đóng (CLOSED, lưu lý do nhận thiếu); bấm đóng lại không đổi")
    void utc048() {
      int po = confirmedOrder(1, 10);
      int r = receivedReceipt(po, 1, 4);
      String reason = String.format("Nhận thiếu 6 sản phẩm ở phiếu nhập PN%05d: NCC giao theo đợt."
          + " Cần thêm hàng thì lập đơn đặt mới.", r);
      assertEquals("CLOSED", status(po));
      var doc = run(() -> docs.end(OWNER, po, "close", "NCC hết hàng"));
      assertEquals("CLOSED", doc.get("status"));
      assertEquals(reason, doc.get("close_reason"));
      assertNotNull(doc.get("closed_at"));
      assertEquals(1, audits("DOCUMENT_CLOSE", po));
    }

    @Test
    @DisplayName("UTC049 - A - Đóng phiếu đặt chưa xác nhận (nháp) → 409 WAREHOUSE_CONFLICT")
    void utc049() {
      int po = draftOrder(OWNER, 1, 10);
      var e = fails(() -> docs.end(OWNER, po, "close", "Không cần"));
      assertError(e, 409, "WAREHOUSE_CONFLICT", "Chỉ đóng đơn đặt đã xác nhận.");
      assertEquals("DRAFT", status(po));
    }

    @Test
    @DisplayName("UTC050 - A - Đóng phiếu đặt khi còn phiếu nhập chờ kiểm hàng → 409 WAREHOUSE_CONFLICT")
    void utc050() {
      int po = confirmedOrder(1, 10);
      approvedReceipt(po, 1, 4);
      var e = fails(() -> docs.end(OWNER, po, "close", "NCC hết hàng"));
      assertError(e, 409, "WAREHOUSE_CONFLICT",
          "Cần xử lý các phiếu nhập nháp/chờ xác nhận/chờ kiểm hàng trước khi đóng đơn đặt.");
      assertEquals("CONFIRMED", status(po));
    }

    @Test
    @DisplayName("UTC051 - N - Hủy phiếu đặt đã xác nhận nhưng chưa nhập hàng → CANCELLED, lưu lý do")
    void utc051() {
      int po = confirmedOrder(1, 10);
      var doc = run(() -> docs.end(OWNER, po, "cancel", "Đổi nhà cung cấp"));
      assertEquals("CANCELLED", doc.get("status"));
      assertEquals("Đổi nhà cung cấp", doc.get("rejection_reason"));
      assertEquals(1, audits("DOCUMENT_CANCEL", po));
    }

    @Test
    @DisplayName("UTC052 - A - Hủy phiếu đặt đã có hàng nhập thực tế → 409 WAREHOUSE_CONFLICT")
    void utc052() {
      int po = confirmedOrder(1, 10);
      receivedReceipt(po, 1, 10);
      var e = fails(() -> docs.end(OWNER, po, "cancel", "Không đặt nữa"));
      assertError(e, 409, "WAREHOUSE_CONFLICT", "Đơn đặt đã có hàng nhập thực tế nên không hủy được."
          + " Cần thêm hàng thì lập đơn đặt mới.");
      assertEquals("CONFIRMED", status(po));
    }

    @Test
    @DisplayName("UTC053 - A - Kết thúc phiếu không nhập lý do → 409 WAREHOUSE_CONFLICT")
    void utc053() {
      int po = confirmedOrder(1, 10);
      var e = fails(() -> docs.end(OWNER, po, "close", " "));
      assertError(e, 409, "WAREHOUSE_CONFLICT", "Cần nhập lý do.");
      assertEquals("CONFIRMED", status(po));
    }

    @Test
    @DisplayName("UTC054 - A - FAMILY_MEMBER đóng/hủy phiếu đặt → 403 WAREHOUSE_FORBIDDEN")
    void utc054() {
      int po = confirmedOrder(1, 10);
      var e = fails(() -> docs.end(FAMILY, po, "cancel", "Không đặt nữa"));
      assertError(e, 403, "WAREHOUSE_FORBIDDEN", FORBIDDEN);
      assertEquals("CONFIRMED", status(po));
    }

    @Test
    @DisplayName("UTC055 - N - Hủy phiếu nhập còn nháp (chưa cộng tồn) → CANCELLED")
    void utc055() {
      int r = draftReceipt(confirmedOrder(1, 10), 1, 4);
      run(() -> docs.end(OWNER, r, "cancel", "Hàng không về"));
      assertEquals("CANCELLED", status(r));
      assertEquals(0, stock(1));
      assertEquals(1, audits("DOCUMENT_CANCEL", r));
    }

    @Test
    @DisplayName("UTC056 - B - Đóng lại phiếu đặt đã đóng → trả phiếu cũ, không ghi thêm nhật ký")
    void utc056() {
      int po = confirmedOrder(1, 10);
      run(() -> docs.end(OWNER, po, "close", "NCC hết hàng"));
      var doc = run(() -> docs.end(OWNER, po, "close", "Lần hai"));
      assertEquals("CLOSED", doc.get("status"));
      assertEquals("NCC hết hàng", doc.get("close_reason"));
      assertEquals(1, audits("DOCUMENT_CLOSE", po));
    }

    @Test
    @DisplayName("UTC057 - A - Hủy phiếu trả NCC đã xuất trả → 409 WAREHOUSE_CONFLICT")
    void utc057() {
      int r = stockedReceipt(10);
      int ret = returnDoc(r, 2, "Lỗi may");
      run(() -> docs.confirm(OWNER, ret, null));
      var e = fails(() -> docs.end(OWNER, ret, "cancel", "Nhầm"));
      assertError(e, 409, "WAREHOUSE_CONFLICT",
          "Không thể hủy/từ chối phiếu đã xử lý. Phiếu nhập đã xác nhận phải dùng phiếu trả.");
      assertEquals("CONFIRMED", status(ret));
      assertEquals(8, stock(1));
    }
  }

  // ---------- WarehouseReceiving: nhập kho kèm chọn tầng (không đếm số theo kệ) ----------

  @Nested
  @DisplayName("WarehouseReceiving.receive(Account a, int id, ..., List<Place> places)")
  class ReceiveOnShelves {
    /** Dịch vụ nhập kho + xếp kệ; thêm cột trạng thái kệ/tầng như DB thật để xếp hàng được. */
    private WarehouseReceiving receiving() {
      db.execute("ALTER TABLE rack ADD (coordinate_x DECIMAL(8,2) NOT NULL DEFAULT 40,"
          + " coordinate_y DECIMAL(8,2) NOT NULL DEFAULT 40)");
      var store = new WarehouseStore(db);
      var policy = new WarehousePolicy();
      var layout = new WarehouseLayout(store, policy, new WarehousePhotos(System.getProperty("java.io.tmpdir")));
      return new WarehouseReceiving(store, new WarehouseDocuments(store, policy), layout);
    }

    /** 1 = biến thể #1 có ở tầng này. */
    private int onShelf(int shelf) {
      return db.queryForObject("SELECT COALESCE(SUM(quantity),0) FROM product_location WHERE detail_id=1 AND shelf_level_id=?",
          Integer.class, shelf);
    }

    @Test
    @DisplayName("UTC058 - N - OWNER nhập 3 chiếc, chọn A1 và A2 → tồn 3, màu/size có ở cả A1 và A2")
    void utc058() {
      var service = receiving();
      int r = approvedReceipt(confirmedOrder(1, 3), 1, 3);
      db.update("UPDATE stock_receipt_item SET scanned_quantity=3 WHERE receipt_id=?", r);
      var doc = run(() -> service.receive(OWNER, r, null, null, false, List.of(new Place(1, 1), new Place(1, 2))));
      assertEquals("CONFIRMED", doc.get("status"));
      assertEquals(3, stock(1));
      assertEquals(1, onShelf(1));
      assertEquals(1, onShelf(2));
    }

    @Test
    @DisplayName("UTC059 - A - Chọn tầng cho màu/size không có trong lần nhập kho → 409, tồn và kệ không đổi")
    void utc059() {
      var service = receiving();
      int r = approvedReceipt(confirmedOrder(1, 3), 1, 3);
      db.update("UPDATE stock_receipt_item SET scanned_quantity=3 WHERE receipt_id=?", r);
      var e = fails(() -> service.receive(OWNER, r, null, null, false, List.of(new Place(1, 1), new Place(2, 1))));
      assertError(e, 409, "WAREHOUSE_CONFLICT", "Có vị trí cho màu/size không có trong lần nhập kho này.");
      assertEquals("APPROVED", status(r));
      assertEquals(0, stock(1));
      assertEquals(0, onShelf(1));
    }

    @Test
    @DisplayName("UTC060 - N - Kệ hết chỗ: cất vào Khu tạm → nhập kho được, tồn 3, không còn hàng chờ xếp kệ")
    void utc060() {
      var service = receiving();
      int r = approvedReceipt(confirmedOrder(1, 3), 1, 3);
      db.update("UPDATE stock_receipt_item SET scanned_quantity=3 WHERE receipt_id=?", r);
      // Khu tạm (khu vực "Kho tạm") có ô số 90
      db.update("INSERT INTO rack(rack_id,rack_code,zone,coordinate_x) VALUES(90,'Khu tạm','Kho tạm',300)");
      db.update("INSERT INTO shelf_level(shelf_level_id,rack_id,level_number) VALUES(90,90,1)");
      var doc = run(() -> service.receive(OWNER, r, null, null, false, List.of(new Place(1, 90))));
      assertEquals("CONFIRMED", doc.get("status"));
      assertEquals(3, stock(1));
      assertEquals(1, onShelf(90));
    }

    @Test
    @DisplayName("UTC061 - A - Không chọn kệ hay Khu tạm nào → 409, phiếu chưa nhập kho, tồn không tăng")
    void utc061() {
      var service = receiving();
      int r = approvedReceipt(confirmedOrder(1, 3), 1, 3);
      db.update("UPDATE stock_receipt_item SET scanned_quantity=3 WHERE receipt_id=?", r);
      var e = fails(() -> service.receive(OWNER, r, null, null, false, List.of()));
      assertError(e, 409, "WAREHOUSE_CONFLICT",
          V1 + ": chưa chọn chỗ để. Hãy chọn ít nhất một tầng ở kệ chính hoặc Khu tạm; kho hết chỗ thì tạo Khu tạm.");
      assertEquals("APPROVED", status(r));
      assertEquals(0, stock(1));
    }

    @Test
    @DisplayName("UTC062 - B - Chọn cùng tầng A1 hai lần → gộp làm một vị trí, nhập kho được")
    void utc062() {
      var service = receiving();
      int r = approvedReceipt(confirmedOrder(1, 3), 1, 3);
      db.update("UPDATE stock_receipt_item SET scanned_quantity=3 WHERE receipt_id=?", r);
      run(() -> service.receive(OWNER, r, null, null, false, List.of(new Place(1, 1), new Place(1, 1))));
      assertEquals(3, stock(1));
      assertEquals(1, db.queryForObject("SELECT COUNT(*) FROM product_location WHERE detail_id=1", Integer.class));
    }
  }

  // ---------- phiếu đặt có hàng ngừng kinh doanh ----------
  @Nested
  @DisplayName("submit / confirm - phiếu đặt có hàng ngừng kinh doanh")
  class StoppedItems {
    private static final String STOPPED = "Phiếu có hàng đang ngừng kinh doanh: ";
    private static final String STOPPED_HINT = ". Bật lại bên Sản phẩm hoặc xóa khỏi phiếu rồi mới đặt được.";
    /** Trạng thái tắt bán của sản phẩm / biến thể. */
    private static final String OFF = "INACTIVE";

    @Test
    @DisplayName("UTC063 - A - OWNER xác nhận phiếu đặt có sản phẩm đang ẩn → 409, chỉ liệt kê dòng ngừng bán, phiếu giữ nháp")
    void utc063() {
      int po = draftOrder(OWNER, 1, 10, 4, 5);
      db.update("UPDATE product SET status=? WHERE product_id=10", OFF);
      var e = fails(() -> docs.confirm(OWNER, po));
      assertError(e, 409, "WAREHOUSE_CONFLICT", STOPPED + V1 + STOPPED_HINT);
      assertEquals("DRAFT", status(po));
      assertEquals(0, audits("DOCUMENT_CONFIRM", po));
    }

    @Test
    @DisplayName("UTC064 - A - FAMILY_MEMBER gửi xác nhận phiếu đặt có màu/size đã tắt → 409, phiếu giữ nháp")
    void utc064() {
      int po = draftOrder(FAMILY, 1, 3, 2, 3);
      db.update("UPDATE product_detail SET status=? WHERE detail_id=2", OFF);
      var e = fails(() -> docs.submit(FAMILY, po));
      assertError(e, 409, "WAREHOUSE_CONFLICT", STOPPED + V2 + STOPPED_HINT);
      assertEquals("DRAFT", status(po));
    }

    @Test
    @DisplayName("UTC065 - N - Lưu nháp có hàng ngừng bán vẫn được; bật bán lại thì xác nhận được")
    void utc065() {
      db.update("UPDATE product_detail SET status=? WHERE detail_id=1", OFF);
      int po = draftOrder(OWNER, 1, 10);
      assertEquals("DRAFT", status(po));
      db.update("UPDATE product_detail SET status='ACTIVE' WHERE detail_id=1");
      run(() -> docs.confirm(OWNER, po));
      assertEquals("CONFIRMED", status(po));
    }
  }
}
