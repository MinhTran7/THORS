package com.thors.common;

import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Khóa dùng chung giữa các máy chủ: khóa một dòng của bảng website_setting (SELECT ... FOR UPDATE) trong
 * transaction hiện tại, nhả khi commit/rollback. Thay cho việc khóa dòng của bảng role (SQL_v4 đã bỏ bảng
 * role). Không khóa dòng user vì nhiều bảng có khóa ngoại tới user: chèn đơn hàng của chủ cửa hàng sẽ giữ
 * khóa chia sẻ trên dòng đó, rồi xin khóa ghi lại → hai đơn cùng lúc chặn nhau.
 *
 * <p>Trang cài đặt website chỉ đọc các khóa nó biết, nên các dòng "lock.*" không hiện ra ngoài.
 */
public final class RowLocks {
  /** Thao tác kho (nhập, xuất, kiểm kê, xếp kệ...): lần lượt từng thao tác. */
  public static final String WAREHOUSE = "lock.warehouse";
  /** Cấp tài khoản mới / liên kết Google, Facebook: không cấp trùng email, số điện thoại. */
  public static final String IDENTITY = "lock.identity";

  private RowLocks() {}

  public static void lock(JdbcTemplate db, String key) {
    String sql = "SELECT setting_key FROM website_setting WHERE setting_key=? FOR UPDATE";
    if (!db.queryForList(sql, String.class, key).isEmpty()) return;
    // Lần đầu trên DB mới: tạo dòng khóa rồi khóa nó.
    db.update("INSERT IGNORE INTO website_setting(setting_key,setting_value) VALUES(?,'')", key);
    db.queryForList(sql, String.class, key);
  }
}
