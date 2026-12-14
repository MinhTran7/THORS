package com.thors.module.dashboard;

import java.util.List;
import java.util.Map;
import javax.sql.DataSource;
import org.springframework.jdbc.core.JdbcTemplate;

/** H2 không có DATE_ADD(x, INTERVAL n HOUR) của MySQL: đổi sang DATEADD(HOUR, n, x) trước khi chạy. Chỉ dùng trong test. */
final class H2JdbcTemplate extends JdbcTemplate {

    H2JdbcTemplate(DataSource dataSource) {
        super(dataSource);
    }

    @Override
    public List<Map<String, Object>> queryForList(String sql, Object... args) {
        return super.queryForList(
                sql.replace("DATE_ADD(o.order_date, INTERVAL 7 HOUR)", "DATEADD(HOUR, 7, o.order_date)"), args);
    }
}
