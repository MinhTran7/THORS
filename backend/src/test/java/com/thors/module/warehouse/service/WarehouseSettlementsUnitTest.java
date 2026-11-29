package com.thors.module.warehouse.service;

import static org.junit.jupiter.api.Assertions.*;

import com.thors.common.ApiException;
import com.thors.module.account.entity.Account;
import com.thors.module.warehouse.dto.WarehouseRequests.Settlement;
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
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabase;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabaseBuilder;
import org.springframework.jdbc.datasource.embedded.EmbeddedDatabaseType;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Unit test cho WarehouseSettlements (công nợ nhà cung cấp: thanh toán, hoàn tiền, đối trừ, giữ/dùng
 * tiền đối trừ, đổi hàng, hủy khoản ghi, khai báo số đã trả trước) trên H2 nhúng
 * (warehouse-flow-schema.sql). Phiếu mẫu: NCC A có phiếu nhập 10 x 100.000 = 1.000.000 ₫ từ đơn đặt hàng,
 * phiếu trả 2 x 100.000 = 200.000 ₫ đã xuất trả.
 * Loại: N = Normal, A = Abnormal, B = Boundary.
 */
@DisplayName("WarehouseSettlements Unit Test")
class WarehouseSettlementsUnitTest {
  private static final Account OWNER = account(1, "OWNER");
  private static final Account FAMILY = account(2, "FAMILY_MEMBER");
  private static final Account CUSTOMER = account(3, "CUSTOMER");

  private EmbeddedDatabase database;
  private JdbcTemplate db;
  private TransactionTemplate tx;
  private WarehouseSettlements settlements;

  /** Phiếu nhập NCC A (đã khai báo trả trước 0), phiếu trả của nó và dòng hàng trả. */
  private int receipt;
  private int ret;
  private int retItem;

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
    settlements = new WarehouseSettlements(store, new WarehousePolicy());
    receipt = purchaseReceipt("NCC A", 10, 100000, BigDecimal.ZERO);
    ret = supplierReturn(receipt, 2, 100000, "CONFIRMED");
    retItem = db.queryForObject("SELECT receipt_item_id FROM stock_receipt_item WHERE receipt_id=?", Integer.class, ret);
  }

  @AfterEach
  void cleanup() {
    database.shutdown();
  }

  // ---------- helpers ----------

  private <T> T run(Supplier<T> action) {
    return tx.execute(status -> action.get());
  }

  private ApiException fails(Runnable action) {
    return assertThrows(ApiException.class, () -> run(() -> {
      action.run();
      return null;
    }));
  }

  private static void conflict(ApiException e, String text) {
    assertEquals(409, e.status);
    assertEquals("WAREHOUSE_CONFLICT", e.code);
    assertEquals(text, e.getMessage());
  }

  private static void denied(ApiException e) {
    assertEquals(403, e.status);
    assertEquals("WAREHOUSE_FORBIDDEN", e.code);
    assertEquals("Bạn không có quyền thực hiện thao tác kho này.", e.getMessage());
  }

  /** Mã phiếu như trong thông báo của code: tiền tố + 5 chữ số. */
  private static String code(String prefix, int id) {
    return prefix + String.format("%05d", id);
  }

  private static String key() {
    return UUID.randomUUID().toString();
  }

  private static BigDecimal vnd(long v) {
    return BigDecimal.valueOf(v);
  }

  private static void same(long expected, Object actual) {
    assertEquals(0, vnd(expected).compareTo((BigDecimal) actual), "expected " + expected + " but was " + actual);
  }

  private int doc(String type, Integer source, String supplier, String status, Integer detail, int qty, int price) {
    db.update("INSERT INTO stock_receipt(receipt_type,source_receipt_id,manufacturer_name,created_by,status) VALUES(?,?,?,1,?)",
        type, source, supplier, status);
    int id = db.queryForObject("SELECT MAX(receipt_id) FROM stock_receipt", Integer.class);
    if (detail != null)
      db.update("INSERT INTO stock_receipt_item(receipt_id,detail_id,quantity,unit_price) VALUES(?,?,?,?)", id, detail, qty, price);
    return id;
  }

  /** Đơn đặt hàng đã xác nhận + phiếu nhập CONFIRMED từ đơn đó; paidBefore null = phiếu cũ chưa khai báo. */
  private int purchaseReceipt(String supplier, int qty, int price, BigDecimal paidBefore) {
    int po = doc("PURCHASE_ORDER", null, supplier, "CONFIRMED", 1, qty, price);
    int rc = doc("RECEIPT", po, null, "CONFIRMED", 1, qty, price);
    db.update("UPDATE stock_receipt SET paid_before_tracking=? WHERE receipt_id=?", paidBefore, rc);
    return rc;
  }

  private int supplierReturn(int source, int qty, int price, String status) {
    return doc("SUPPLIER_RETURN", source, null, status, 1, qty, price);
  }

  /** Ghi thẳng một khoản vào supplier_settlement (dựng dữ liệu cho các ca đọc). */
  private int entry(String type, Integer returnId, Integer target, long amount, String method) {
    db.update("INSERT INTO supplier_settlement(settlement_type,supplier_name,return_id,target_receipt_id,amount,payment_method,"
        + "transaction_date,created_by,request_key) VALUES(?,'NCC A',?,?,?,?,CURRENT_DATE,1,?)",
        type, returnId, target, amount, method, key());
    return db.queryForObject("SELECT MAX(settlement_id) FROM supplier_settlement", Integer.class);
  }

  private Map<String, Object> record(Account who, String type, Integer returnId, Integer target, Long amount, String method) {
    return run(() -> settlements.record(who, new Settlement(type, returnId, target, null, null,
        amount == null ? null : vnd(amount), method, null, null, key())));
  }

  @SuppressWarnings("unchecked")
  private Map<String, Object> debtOf(int id) {
    return (Map<String, Object>) run(() -> settlements.forDocument(OWNER, id)).get("debt");
  }

  private int settlementCount() {
    return db.queryForObject("SELECT COUNT(*) FROM supplier_settlement", Integer.class);
  }

  private int audits(String action, int entity) {
    return db.queryForObject("SELECT COUNT(*) FROM audit_log WHERE action_type=? AND entity_id=?", Integer.class, action, entity);
  }

  // ---------- tests ----------

  @Nested
  @DisplayName("forDocument(Account a, int id)")
  class ForDocument {
    @Test
    @DisplayName("UTC001 - N - Công nợ = giá trị − đã trả trước − thanh toán − giảm công nợ − dùng tiền đối trừ")
    void utc001() {
      db.update("UPDATE stock_receipt SET paid_before_tracking=200000 WHERE receipt_id=?", receipt);
      entry("PAYMENT", null, receipt, 300000, "CASH");
      entry("DEBT_OFFSET", ret, receipt, 50000, null);
      entry("CREDIT_HOLD", ret, null, 150000, null);
      entry("CREDIT_USE", null, receipt, 100000, null);
      var result = run(() -> settlements.forDocument(OWNER, receipt));
      @SuppressWarnings("unchecked")
      var debt = (Map<String, Object>) result.get("debt");
      same(1000000, debt.get("value"));
      same(200000, debt.get("paid_before_tracking"));
      same(300000, debt.get("paid_amount"));
      same(150000, debt.get("offset_amount"));
      same(350000, debt.get("debt_amount"));
      assertEquals(3, ((List<?>) result.get("entries")).size(), "các khoản có target là phiếu nhập này");
      same(50000, result.get("supplier_credit"));
    }

    @Test
    @DisplayName("UTC002 - N - FAMILY_MEMBER xem được công nợ phiếu nhập")
    void utc002() {
      var result = run(() -> settlements.forDocument(FAMILY, receipt));
      @SuppressWarnings("unchecked")
      var debt = (Map<String, Object>) result.get("debt");
      assertNotNull(debt);
      same(1000000, debt.get("debt_amount"));
    }

    @Test
    @DisplayName("UTC003 - B - Phiếu nhập cũ chưa khai báo số đã trả trước → công nợ 0")
    void utc003() {
      int old = purchaseReceipt("NCC A", 5, 100000, null);
      var debt = debtOf(old);
      assertNull(debt.get("paid_before_tracking"));
      same(500000, debt.get("value"));
      same(0, debt.get("debt_amount"));
    }

    @Test
    @DisplayName("UTC004 - N - Phiếu trả hàng: trả về các khoản của phiếu trả, không có mục công nợ")
    void utc004() {
      entry("REFUND", ret, null, 80000, "CASH");
      entry("CREDIT_HOLD", ret, null, 70000, null);
      var result = run(() -> settlements.forDocument(OWNER, ret));
      assertEquals(2, ((List<?>) result.get("entries")).size());
      assertFalse(result.containsKey("debt"));
      same(70000, result.get("supplier_credit"));
    }

    @Test
    @DisplayName("UTC005 - B - Khoản đã hủy vẫn hiện trong danh sách nhưng không trừ công nợ")
    void utc005() {
      int pay = entry("PAYMENT", null, receipt, 300000, "CASH");
      db.update("UPDATE supplier_settlement SET voided_at=CURRENT_TIMESTAMP,voided_by=1,void_reason='Ghi nhầm' WHERE settlement_id=?", pay);
      var result = run(() -> settlements.forDocument(OWNER, receipt));
      assertEquals(1, ((List<?>) result.get("entries")).size());
      same(1000000, debtOf(receipt).get("debt_amount"));
    }

    @Test
    @DisplayName("UTC006 - A - CUSTOMER không được xem công nợ → 403")
    void utc006() {
      denied(fails(() -> settlements.forDocument(CUSTOMER, receipt)));
    }

    @Test
    @DisplayName("UTC007 - A - Phiếu không tồn tại → 404 NOT_FOUND")
    void utc007() {
      var e = fails(() -> settlements.forDocument(OWNER, 9999));
      assertEquals(404, e.status);
      assertEquals("NOT_FOUND", e.code);
      assertEquals("Không tìm thấy dữ liệu kho.", e.getMessage());
    }
  }

  @Nested
  @DisplayName("declareBasis(Account a, int receipt, BigDecimal paidBefore)")
  class DeclareBasis {
    @Test
    @DisplayName("UTC008 - N - Owner khai báo số đã trả trước cho phiếu nhập cũ, công nợ tính lại và ghi audit")
    void utc008() {
      int old = purchaseReceipt("NCC A", 10, 100000, null);
      var result = run(() -> settlements.declareBasis(OWNER, old, vnd(400000)));
      same(600000, result.get("debt_amount"));
      same(400000, db.queryForObject("SELECT paid_before_tracking FROM stock_receipt WHERE receipt_id=?", BigDecimal.class, old));
      assertEquals("chưa khai báo → 400000", db.queryForObject(
          "SELECT new_value FROM audit_log WHERE action_type='DOCUMENT_PAYMENT_BASIS' AND entity_id=?", String.class, old));
    }

    @Test
    @DisplayName("UTC009 - B - Khai báo đúng bằng phần còn lại sau các khoản đã ghi → công nợ 0")
    void utc009() {
      entry("PAYMENT", null, receipt, 300000, "CASH");
      var result = run(() -> settlements.declareBasis(OWNER, receipt, vnd(700000)));
      same(0, result.get("debt_amount"));
      assertEquals(1, audits("DOCUMENT_PAYMENT_BASIS", receipt));
    }

    @Test
    @DisplayName("UTC010 - B - Khai báo vượt phần còn lại 1 ₫ → 409, không đổi dữ liệu")
    void utc010() {
      entry("PAYMENT", null, receipt, 300000, "CASH");
      conflict(fails(() -> settlements.declareBasis(OWNER, receipt, vnd(700001))), "Số đã thanh toán trước vượt giá trị còn lại của phiếu nhập (tối đa 700.000 ₫ sau các khoản đã ghi).");
      same(0, db.queryForObject("SELECT paid_before_tracking FROM stock_receipt WHERE receipt_id=?", BigDecimal.class, receipt));
    }

    @Test
    @DisplayName("UTC011 - A - FAMILY_MEMBER không được khai báo → 403")
    void utc011() {
      denied(fails(() -> settlements.declareBasis(FAMILY, receipt, vnd(100000))));
    }

    @Test
    @DisplayName("UTC012 - A - Phiếu nhập hàng đổi (nguồn là phiếu trả) không có công nợ → 409")
    void utc012() {
      int exchange = doc("RECEIPT", ret, null, "CONFIRMED", 1, 1, 100000);
      conflict(fails(() -> settlements.declareBasis(OWNER, exchange, vnd(0))), "Phiếu nhập hàng đổi không phát sinh công nợ.");
    }
  }

  @Nested
  @DisplayName("record(Account a, Settlement r)")
  class Record {
    @Test
    @DisplayName("UTC013 - N - Ghi thanh toán (PAYMENT) cho phiếu nhập: giảm công nợ và ghi audit")
    void utc013() {
      var row = record(OWNER, "PAYMENT", null, receipt, 300000L, "CASH");
      assertEquals("PAYMENT", row.get("settlement_type"));
      assertEquals("NCC A", row.get("supplier_name"));
      assertEquals("CASH", row.get("payment_method"));
      same(700000, debtOf(receipt).get("debt_amount"));
      assertEquals(1, audits("DOCUMENT_PAYMENT", receipt));
    }

    @Test
    @DisplayName("UTC014 - B - Thanh toán đúng bằng số còn nợ → công nợ 0")
    void utc014() {
      var row = record(OWNER, "PAYMENT", null, receipt, 1000000L, "BANK_TRANSFER");
      assertEquals("PAYMENT", row.get("settlement_type"));
      assertEquals(1, settlementCount());
      same(0, debtOf(receipt).get("debt_amount"));
      assertEquals(1, audits("DOCUMENT_PAYMENT", receipt));
    }

    @Test
    @DisplayName("UTC015 - B - Thanh toán vượt số còn nợ 1 ₫ → 409")
    void utc015() {
      conflict(fails(() -> record(OWNER, "PAYMENT", null, receipt, 1000001L, "CASH")),
          "Vượt số còn nợ của phiếu nhập " + code("PN", receipt) + ": còn nợ 1.000.000 ₫, lần này 1.000.001 ₫.");
      assertEquals(0, settlementCount());
    }

    @Test
    @DisplayName("UTC016 - B - Phiếu nhập cũ chưa khai báo (công nợ 0): thanh toán 1 ₫ → 409, báo cần khai báo")
    void utc016() {
      int old = purchaseReceipt("NCC A", 5, 100000, null);
      conflict(fails(() -> record(OWNER, "PAYMENT", null, old, 1L, "CASH")), code("PN", old)
          + " là phiếu nhập cũ chưa khai báo số đã thanh toán trước đó nên được coi là đã trả đủ"
          + " (còn nợ 0 ₫). Khai báo số đã trả trước nếu phiếu này vẫn còn nợ.");
    }

    @Test
    @DisplayName("UTC017 - A - Thanh toán thiếu hình thức thanh toán → 409, không ghi khoản")
    void utc017() {
      conflict(fails(() -> record(OWNER, "PAYMENT", null, receipt, 1000L, null)), "Chọn hình thức thanh toán.");
      assertEquals(0, settlementCount());
    }

    @Test
    @DisplayName("UTC018 - A - FAMILY_MEMBER không được ghi thanh toán → 403")
    void utc018() {
      denied(fails(() -> record(FAMILY, "PAYMENT", null, receipt, 1000L, "CASH")));
      assertEquals(0, settlementCount());
    }

    @Test
    @DisplayName("UTC019 - N - Hoàn tiền (REFUND) một phần cho phiếu trả đã xuất")
    void utc019() {
      var row = record(OWNER, "REFUND", ret, null, 150000L, "BANK_TRANSFER");
      assertEquals(ret, ((Number) row.get("return_id")).intValue());
      same(150000, row.get("amount"));
      assertEquals(1, audits("DOCUMENT_REFUND", ret));
    }

    @Test
    @DisplayName("UTC020 - B - Hoàn tiền vượt phần chưa xử lý của phiếu trả 1 ₫ → 409")
    void utc020() {
      record(OWNER, "REFUND", ret, null, 150000L, "CASH");
      conflict(fails(() -> record(OWNER, "REFUND", ret, null, 50001L, "CASH")),
          "Vượt phần chưa xử lý của phiếu trả " + code("PT", ret) + ": còn 50.000 ₫, lần này 50.001 ₫.");
    }

    @Test
    @DisplayName("UTC021 - A - Hoàn tiền cho phiếu trả chưa xuất trả (APPROVED) → 409")
    void utc021() {
      int pending = supplierReturn(receipt, 1, 100000, "APPROVED");
      conflict(fails(() -> record(OWNER, "REFUND", pending, null, 1000L, "CASH")),
          "Chỉ xử lý tiền/đổi hàng cho phiếu trả đã xuất trả.");
    }

    @Test
    @DisplayName("UTC022 - A - Giảm công nợ (DEBT_OFFSET) vào phiếu nhập của nhà cung cấp khác → 409")
    void utc022() {
      int other = purchaseReceipt("NCC B", 10, 100000, BigDecimal.ZERO);
      conflict(fails(() -> record(OWNER, "DEBT_OFFSET", ret, other, 10000L, null)), "Phiếu nhập phải cùng nhà cung cấp.");
    }

    @Test
    @DisplayName("UTC023 - B - Giữ tiền đối trừ rồi dùng đúng bằng số dư (CREDIT_USE) → thành công")
    void utc023() {
      record(OWNER, "CREDIT_HOLD", ret, null, 200000L, null);
      var use = record(OWNER, "CREDIT_USE", null, receipt, 200000L, null);
      assertEquals("CREDIT_USE", use.get("settlement_type"));
      assertNull(use.get("payment_method"));
      assertEquals(1, audits("DOCUMENT_CREDIT_HOLD", ret));
      assertEquals(1, audits("DOCUMENT_CREDIT_USE", receipt));
      same(800000, debtOf(receipt).get("debt_amount"));
      same(0, run(() -> settlements.forDocument(OWNER, receipt)).get("supplier_credit"));
    }

    @Test
    @DisplayName("UTC024 - B - Dùng tiền đối trừ vượt số dư 1 ₫ → 409")
    void utc024() {
      record(OWNER, "CREDIT_HOLD", ret, null, 100000L, null);
      conflict(fails(() -> record(OWNER, "CREDIT_USE", null, receipt, 100001L, null)),
          "Tiền đối trừ đang giữ của nhà cung cấp chỉ còn 100.000 ₫.");
    }

    @Test
    @DisplayName("UTC025 - N - Đổi hàng (EXCHANGE): số tiền = đơn giá × số lượng đổi")
    void utc025() {
      var row = run(() -> settlements.record(OWNER,
          new Settlement("EXCHANGE", ret, null, retItem, 2, null, null, "NCC giao bù", null, key())));
      assertEquals("EXCHANGE", row.get("settlement_type"));
      same(200000, row.get("amount"));
      assertEquals(2, ((Number) row.get("quantity")).intValue());
      assertEquals("NCC giao bù", row.get("note"));
      assertEquals(1, audits("DOCUMENT_EXCHANGE", ret));
    }

    @Test
    @DisplayName("UTC026 - N - Gửi lại cùng requestKey → trả khoản cũ, không ghi trùng")
    void utc026() {
      String k = key();
      var first = run(() -> settlements.record(OWNER, new Settlement("PAYMENT", null, receipt, null, null, vnd(100000), "CASH", null, null, k)));
      var again = run(() -> settlements.record(OWNER, new Settlement("PAYMENT", null, receipt, null, null, vnd(100000), "CASH", null, null, k)));
      assertEquals(first.get("settlement_id"), again.get("settlement_id"));
      assertEquals(1, settlementCount());
      same(900000, debtOf(receipt).get("debt_amount"));
      assertEquals(1, audits("DOCUMENT_PAYMENT", receipt));
    }
  }

  @Nested
  @DisplayName("voidEntry(Account a, int id, String reason)")
  class VoidEntry {
    @Test
    @DisplayName("UTC027 - N - Hủy khoản thanh toán có lý do: công nợ trở lại, ghi audit")
    void utc027() {
      int pay = ((Number) record(OWNER, "PAYMENT", null, receipt, 300000L, "CASH").get("settlement_id")).intValue();
      var row = run(() -> settlements.voidEntry(OWNER, pay, "  Ghi nhầm  "));
      assertNotNull(row.get("voided_at"));
      assertEquals("Ghi nhầm", row.get("void_reason"));
      same(1000000, debtOf(receipt).get("debt_amount"));
      assertEquals(1, audits("DOCUMENT_SETTLEMENT_VOID", receipt));
    }

    @Test
    @DisplayName("UTC028 - A - Hủy không nhập lý do → 409")
    void utc028() {
      int pay = entry("PAYMENT", null, receipt, 300000, "CASH");
      conflict(fails(() -> settlements.voidEntry(OWNER, pay, "   ")), "Cần nhập lý do hủy.");
      assertNull(db.queryForMap("SELECT voided_at FROM supplier_settlement WHERE settlement_id=?", pay).get("voided_at"));
    }

    @Test
    @DisplayName("UTC029 - B - Khoản đã hủy rồi: trả về nguyên trạng, không đổi lý do cũ")
    void utc029() {
      int pay = entry("PAYMENT", null, receipt, 300000, "CASH");
      run(() -> settlements.voidEntry(OWNER, pay, "Lần 1"));
      var row = run(() -> settlements.voidEntry(OWNER, pay, "Lần 2"));
      assertEquals("Lần 1", row.get("void_reason"));
      assertEquals(1, audits("DOCUMENT_SETTLEMENT_VOID", receipt));
    }

    @Test
    @DisplayName("UTC030 - A - Hủy tiền đối trừ đã được dùng → 409")
    void utc030() {
      int hold = ((Number) record(OWNER, "CREDIT_HOLD", ret, null, 100000L, null).get("settlement_id")).intValue();
      record(OWNER, "CREDIT_USE", null, receipt, 60000L, null);
      conflict(fails(() -> settlements.voidEntry(OWNER, hold, "Ghi nhầm")),
          "Tiền đối trừ này đã được dùng (số dư còn 40.000 ₫). Hủy các lần dùng tiền đối trừ trước.");
    }

    @Test
    @DisplayName("UTC031 - A - FAMILY_MEMBER không được hủy khoản → 403")
    void utc031() {
      int pay = entry("PAYMENT", null, receipt, 300000, "CASH");
      denied(fails(() -> settlements.voidEntry(FAMILY, pay, "Ghi nhầm")));
    }
  }

  @Nested
  @DisplayName("credits(Account a)")
  class Credits {
    @Test
    @DisplayName("UTC032 - N - Tổng hợp theo nhà cung cấp: thanh toán, hoàn tiền, tiền đối trừ còn giữ, công nợ")
    void utc032() {
      record(OWNER, "PAYMENT", null, receipt, 300000L, "CASH");
      record(OWNER, "REFUND", ret, null, 50000L, "CASH");
      record(OWNER, "CREDIT_HOLD", ret, null, 150000L, null);
      record(OWNER, "CREDIT_USE", null, receipt, 100000L, null);
      purchaseReceipt("NCC B", 2, 50000, BigDecimal.ZERO);
      var list = run(() -> settlements.credits(FAMILY));
      assertEquals(2, list.size());
      var a = list.stream().filter(m -> "NCC A".equals(m.get("supplier_name"))).findFirst().orElseThrow();
      same(300000, a.get("payment_amount"));
      same(50000, a.get("refund_amount"));
      same(50000, a.get("credit_balance"));
      same(600000, a.get("debt_amount"));
      var b = list.stream().filter(m -> "NCC B".equals(m.get("supplier_name"))).findFirst().orElseThrow();
      same(100000, b.get("debt_amount"));
    }

    @Test
    @DisplayName("UTC033 - A - CUSTOMER không được xem công nợ nhà cung cấp → 403")
    void utc033() {
      denied(fails(() -> settlements.credits(CUSTOMER)));
    }
  }
}
