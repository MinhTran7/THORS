package com.thors.module.dashboard;

import com.thors.common.ApiException;
import com.thors.module.account.entity.Account;
import com.thors.module.warehouse.service.WarehouseInventory;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.BadSqlGrammarException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Số liệu bảng điều khiển, tính trực tiếp từ dữ liệu đơn hàng và kho (không lưu bảng tổng hợp riêng).
 *
 * <ul>
 *   <li><b>Kênh bán</b>: Tại quầy = order_type 'In-Store'; Website = đơn Online do chính khách hàng
 *       (role CUSTOMER) tạo; Facebook = đơn Online do nhân viên tạo từ màn hình Social POS.
 *   <li><b>Doanh thu</b>: tổng total_amount của đơn đã thu tiền (payment_status PAID / REFUND_PENDING /
 *       PARTIALLY_REFUNDED / REFUNDED; COD được chuyển PAID khi giao thành công) trừ số tiền đã hoàn
 *       (payment.refunded_amount, hoặc tiền hoàn của phiếu trả hàng đã hoàn tất nếu lớn hơn - đơn COD không có
 *       dòng payment). Lọc theo ngày đặt đơn.
 *   <li><b>Tồn kho</b>: cùng công thức với màn hình Tồn kho ({@code WarehouseInventory}): theo từng biến
 *       thể, có thể bán = tồn − đang giữ cho đơn; Hết hàng khi tồn = 0; Sắp hết khi có ngưỡng tối thiểu
 *       và có thể bán ≤ ngưỡng. Chỉ tính sản phẩm và biến thể đang hoạt động.
 * </ul>
 *
 * <p>Owner xem toàn cửa hàng. Family Member chỉ xem doanh số của đơn do chính mình tạo (bán tại quầy,
 * Facebook) cùng cảnh báo kho; không xem đơn chờ xử lý, thành viên.
 */
@Service
@Transactional(readOnly = true)
public class DashboardService {

    static final int MAX_RANGE_DAYS = 366;

    private static final String CHANNEL_SQL =
            "CASE WHEN o.order_type = 'In-Store' THEN 'IN_STORE'"
                    + " WHEN cu.role = 'CUSTOMER' THEN 'WEB' ELSE 'FACEBOOK' END";

    // Đơn đã thu tiền VÀ không bị hủy / từ chối / hết hạn. Đơn đã chuyển khoản rồi bị hủy (Chờ hoàn tiền -> Đã hoàn tiền)
    // chỉ đổi trạng thái, không ghi số tiền hoàn, nên trước đây vẫn bị tính đủ doanh thu; đơn hủy không bán được hàng
    // nên loại hẳn (cả doanh thu, giá vốn, sản phẩm bán chạy).
    // orders.order_date lưu giờ UTC: mốc lọc phải đổi 0h giờ Việt Nam sang UTC, gom theo ngày / năm thì cộng 7 tiếng
    // (Việt Nam không đổi giờ mùa hè) - trước đây so thẳng 0h VN với giờ UTC nên đơn 0h-7h sáng bị tính vào hôm trước.
    private static final ZoneId VN = ZoneId.of("Asia/Ho_Chi_Minh");
    private static final String VN_DATE_SQL = "DATE_ADD(o.order_date, INTERVAL 7 HOUR)";

    /** 0h ngày {@code day} giờ Việt Nam, đổi sang giờ UTC để so với orders.order_date. */
    static LocalDateTime vnStartOfDayUtc(LocalDate day) {
        return day.atStartOfDay(VN).withZoneSameInstant(ZoneOffset.UTC).toLocalDateTime();
    }

    private static final String PAID_SQL =
            "(o.payment_status IN ('PAID','REFUND_PENDING','PARTIALLY_REFUNDED','REFUNDED')"
                    + " AND o.order_status NOT IN ('CANCELLED','REJECTED','EXPIRED'))";

    /**
     * Tiền đã hoàn của từng đơn = lấy số LỚN HƠN giữa payment.refunded_amount và tổng refund_amount của các phiếu trả
     * hàng đã hoàn tất. Đơn COD không có dòng payment nên trước đây trả hàng đơn COD không bị trừ doanh thu; đơn chuyển
     * khoản / tại quầy thì hai số bằng nhau (hoàn tất trả hàng cũng cộng vào payment), hoàn tiền không qua trả hàng
     * (vd. từ chối đơn đã thanh toán) vẫn lấy từ payment. Dùng MAX chứ không cộng để không trừ hai lần.
     * Chặn trên bằng total_amount: không hoàn quá số khách đã trả (phiếu cũ hoàn theo đơn giá, bỏ qua voucher của đơn).
     */
    private static final String REFUNDS_JOIN =
            " LEFT JOIN (SELECT rf_raw.order_id, LEAST(rf_raw.refunded, ro.total_amount) AS refunded FROM ("
                    + " SELECT order_id, MAX(refunded) AS refunded FROM ("
                    + " SELECT order_id, SUM(refunded_amount) AS refunded FROM payment GROUP BY order_id"
                    + " UNION ALL"
                    + " SELECT rr.order_id, SUM(rri.refund_amount) AS refunded FROM return_request rr"
                    + " JOIN return_request_item rri ON rri.return_request_id = rr.return_request_id"
                    + " WHERE rr.status = 'COMPLETED' GROUP BY rr.order_id"
                    + ") refund_sources GROUP BY order_id) rf_raw"
                    + " JOIN orders ro ON ro.order_id = rf_raw.order_id) rf"
                    + " ON rf.order_id = o.order_id";

    private static final List<String> CHANNELS = List.of("IN_STORE", "WEB", "FACEBOOK");

    private final JdbcTemplate jdbc;
    private final WarehouseInventory inventory;

    public DashboardService(JdbcTemplate jdbc, WarehouseInventory inventory) {
        this.jdbc = jdbc;
        this.inventory = inventory;
    }

    public Map<String, Object> summary(Account actor, LocalDate from, LocalDate to) {
        return summary(actor, from, to, false);
    }

    /** monthly = true: biểu đồ gộp theo tháng (dùng khi lọc theo năm), mỗi mốc có date = "yyyy-MM". */
    public Map<String, Object> summary(Account actor, LocalDate from, LocalDate to, boolean monthly) {
        boolean owner = "OWNER".equals(actor.role());
        if (!owner && !"FAMILY_MEMBER".equals(actor.role())) {
            throw new ApiException(403, "FORBIDDEN", "Bạn không có quyền xem bảng điều khiển.");
        }

        LocalDate today = LocalDate.now();
        LocalDate end = to != null ? to : today;
        LocalDate start = from != null ? from : end.minusDays(6);
        if (start.isAfter(end)) {
            throw new ApiException(400, "DATE_RANGE", "Ngày bắt đầu phải trước hoặc bằng ngày kết thúc.");
        }
        if (ChronoUnit.DAYS.between(start, end) + 1 > MAX_RANGE_DAYS) {
            throw new ApiException(400, "DATE_RANGE", "Chỉ xem được tối đa " + MAX_RANGE_DAYS + " ngày mỗi lần.");
        }

        // Owner: cả cửa hàng; Family Member: chỉ đơn do mình tạo
        Integer onlyCreator = owner ? null : actor.id();
        LocalDateTime fromTime = vnStartOfDayUtc(start);
        LocalDateTime toTime = vnStartOfDayUtc(end.plusDays(1));

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("scope", owner ? "SHOP" : "MINE");
        result.put("from", start.toString());
        result.put("to", end.toString());
        result.put("groupBy", monthly ? "MONTH" : "DAY");
        result.put("generatedAt", LocalDateTime.now().toString());
        Map<String, Object> sales = sales(fromTime, toTime, onlyCreator);
        List<Map<String, Object>> daily = daily(start, end, fromTime, toTime, onlyCreator, monthly);
        WarehouseInventory.ProfitCosts costs = null;
        if (owner) {
            // Lợi nhuận chỉ Owner xem (giá vốn, hao hụt là số liệu riêng của chủ cửa hàng)
            costs = inventory.profitCosts();
            profit(sales, daily, fromTime, toTime, monthly, costs);
        }
        result.put("sales", sales);
        result.put("daily", daily);
        result.put("topProducts", topProducts(fromTime, toTime, onlyCreator));
        result.put("years", revenueYears(onlyCreator));
        result.put("stock", stock());
        if (owner) {
            result.put("pending", pending());
            result.put("shop", shop());
            // Thuế theo năm dương lịch: năm đang lọc (lọc theo năm) hoặc năm của ngày kết thúc
            result.put("tax", tax(monthly ? start.getYear() : end.getYear(), costs));
        }
        return result;
    }

    // ------------------------------------------------------------------
    // Doanh thu & số đơn theo kênh
    // ------------------------------------------------------------------

    private Map<String, Object> sales(LocalDateTime from, LocalDateTime to, Integer onlyCreator) {
        List<Object> args = new ArrayList<>(List.of(from, to));
        String sql =
                "SELECT " + CHANNEL_SQL + " AS channel,"
                        + " COUNT(*) AS created,"
                        + " SUM(CASE WHEN o.order_status IN ('CANCELLED','REJECTED','EXPIRED') THEN 1 ELSE 0 END) AS cancelled,"
                        + " SUM(CASE WHEN " + PAID_SQL + " THEN 1 ELSE 0 END) AS paid_orders,"
                        + " COALESCE(SUM(CASE WHEN " + PAID_SQL + " THEN o.total_amount ELSE 0 END), 0) AS gross,"
                        + " COALESCE(SUM(CASE WHEN " + PAID_SQL + " THEN COALESCE(rf.refunded, 0) ELSE 0 END), 0) AS refunded"
                        + " FROM orders o"
                        + " JOIN `user` cu ON cu.user_id = o.user_id"
                        + REFUNDS_JOIN
                        + " WHERE o.order_date >= ? AND o.order_date < ?"
                        + creatorFilter(onlyCreator, args)
                        + " GROUP BY channel";

        Map<String, Map<String, Object>> byChannel = new LinkedHashMap<>();
        for (String channel : CHANNELS) {
            byChannel.put(channel, channelRow(0, 0, 0, BigDecimal.ZERO, BigDecimal.ZERO));
        }

        long created = 0, cancelled = 0, paidOrders = 0;
        BigDecimal gross = BigDecimal.ZERO, refunded = BigDecimal.ZERO;

        for (Map<String, Object> row : jdbc.queryForList(sql, args.toArray())) {
            long c = num(row.get("created"));
            long x = num(row.get("cancelled"));
            long p = num(row.get("paid_orders"));
            BigDecimal g = money(row.get("gross"));
            BigDecimal r = money(row.get("refunded"));
            byChannel.put(String.valueOf(row.get("channel")), channelRow(c, x, p, g, r));
            created += c;
            cancelled += x;
            paidOrders += p;
            gross = gross.add(g);
            refunded = refunded.add(r);
        }

        Map<String, Object> sales = new LinkedHashMap<>();
        sales.put("netRevenue", gross.subtract(refunded));
        sales.put("grossRevenue", gross);
        sales.put("refunded", refunded);
        sales.put("ordersCreated", created);
        sales.put("ordersCancelled", cancelled);
        sales.put("paidOrders", paidOrders);
        sales.put("averageOrderValue", paidOrders == 0
                ? BigDecimal.ZERO
                : gross.divide(BigDecimal.valueOf(paidOrders), 0, RoundingMode.HALF_UP));
        sales.put("byChannel", byChannel);
        return sales;
    }

    private static Map<String, Object> channelRow(
            long created, long cancelled, long paid, BigDecimal gross, BigDecimal refunded) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("ordersCreated", created);
        row.put("ordersCancelled", cancelled);
        row.put("paidOrders", paid);
        row.put("netRevenue", gross.subtract(refunded));
        return row;
    }

    // ------------------------------------------------------------------
    // Doanh thu thuần theo ngày (đủ mọi ngày trong khoảng, ngày không bán = 0)
    // ------------------------------------------------------------------

    private List<Map<String, Object>> daily(
            LocalDate start, LocalDate end, LocalDateTime from, LocalDateTime to, Integer onlyCreator,
            boolean monthly) {
        List<Object> args = new ArrayList<>(List.of(from, to));
        String sql =
                "SELECT CAST(" + VN_DATE_SQL + " AS DATE) AS sale_day, " + CHANNEL_SQL + " AS channel,"
                        + " COALESCE(SUM(o.total_amount - COALESCE(rf.refunded, 0)), 0) AS net"
                        + " FROM orders o"
                        + " JOIN `user` cu ON cu.user_id = o.user_id"
                        + REFUNDS_JOIN
                        + " WHERE " + PAID_SQL
                        + " AND o.order_date >= ? AND o.order_date < ?"
                        + creatorFilter(onlyCreator, args)
                        + " GROUP BY CAST(" + VN_DATE_SQL + " AS DATE), channel";

        // Mốc = ngày (yyyy-MM-dd) hoặc tháng (yyyy-MM) khi lọc theo năm
        Map<String, Map<String, Object>> days = new LinkedHashMap<>();
        for (LocalDate d = start; !d.isAfter(end); d = d.plusDays(1)) {
            days.computeIfAbsent(bucket(d, monthly), key -> {
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("date", key);
                for (String channel : CHANNELS) {
                    row.put(channel, BigDecimal.ZERO);
                }
                row.put("total", BigDecimal.ZERO);
                return row;
            });
        }

        for (Map<String, Object> r : jdbc.queryForList(sql, args.toArray())) {
            LocalDate day = toDate(r.get("sale_day"));
            Map<String, Object> row = days.get(bucket(day, monthly));
            if (row == null) {
                continue;
            }
            BigDecimal net = money(r.get("net"));
            String channel = String.valueOf(r.get("channel"));
            row.put(channel, ((BigDecimal) row.get(channel)).add(net));
            row.put("total", ((BigDecimal) row.get("total")).add(net));
        }
        return new ArrayList<>(days.values());
    }

    // ------------------------------------------------------------------
    // Lợi nhuận = doanh thu thuần − giá vốn hàng bán − hao hụt
    // ------------------------------------------------------------------

    /**
     * Giá vốn mỗi dòng đơn = (số lượng bán − số lượng khách trả đã nhập lại kho) × giá vốn đơn vị.
     * Giá vốn đơn vị lấy theo bình quân gia quyền liên hoàn lúc xuất kho (cùng cách tính màn hình Tồn kho);
     * dòng chưa có (đơn chưa trừ kho, hoặc hàng tồn không có chứng từ giá) dùng giá nhập bình quân của
     * biến thể; không có phiếu nhập nào thì tính giá vốn 0 và đếm vào costMissingItems.
     *
     * <p>Hao hụt (tính vào ngày xảy ra, không theo ngày bán): hàng mất lúc nhập kho (vẫn trả NCC đủ) và kiểm kê
     * thiếu, trừ phần kiểm kê "Tìm lại hàng đã báo mất". Thu nhập khác: kiểm kê dư "Thừa chưa rõ nguồn gốc" theo giá
     * vốn bình quân. Lợi nhuận = doanh thu thuần − giá vốn − hao hụt + thu nhập khác.
     * Xem {@link WarehouseInventory#profitCosts()}.
     */
    private void profit(
            Map<String, Object> sales, List<Map<String, Object>> daily, LocalDateTime from, LocalDateTime to,
            boolean monthly, WarehouseInventory.ProfitCosts costs) {
        Map<Integer, BigDecimal> soldCost = costs.sold();

        Map<Integer, BigDecimal> receiptAvg = new HashMap<>();
        for (Map<String, Object> r : jdbc.queryForList(
                "SELECT ri.detail_id, SUM(ri.quantity * ri.unit_price) / SUM(ri.quantity) AS avg_cost"
                        + " FROM stock_receipt_item ri WHERE ri.unit_price IS NOT NULL AND ri.quantity > 0"
                        + " GROUP BY ri.detail_id")) {
            receiptAvg.put((int) num(r.get("detail_id")), money(r.get("avg_cost")));
        }

        String sql =
                "SELECT CAST(" + VN_DATE_SQL + " AS DATE) AS sale_day, oi.order_item_id, oi.detail_id, oi.quantity,"
                        + " COALESCE(rs.restocked, 0) AS restocked"
                        + " FROM order_item oi"
                        + " JOIN orders o ON o.order_id = oi.order_id"
                        + " LEFT JOIN (SELECT rri.order_item_id, SUM(m.quantity_change) AS restocked"
                        + "   FROM stock_adjustment m"
                        + "   JOIN return_request_item rri ON rri.return_request_item_id = m.return_request_item_id"
                        + "   WHERE m.movement_type = 'RESTOCK' GROUP BY rri.order_item_id) rs"
                        + " ON rs.order_item_id = oi.order_item_id"
                        + " WHERE " + PAID_SQL
                        + " AND o.order_date >= ? AND o.order_date < ?";

        Map<String, BigDecimal> costByDay = new HashMap<>();
        BigDecimal totalCost = BigDecimal.ZERO;
        long missing = 0;
        for (Map<String, Object> r : jdbc.queryForList(sql, from, to)) {
            long qty = Math.max(num(r.get("quantity")) - num(r.get("restocked")), 0);
            if (qty == 0) {
                continue;
            }
            BigDecimal unit = soldCost.get((int) num(r.get("order_item_id")));
            if (unit == null) {
                unit = receiptAvg.get((int) num(r.get("detail_id")));
            }
            if (unit == null) {
                missing++;
                continue;
            }
            BigDecimal cost = unit.multiply(BigDecimal.valueOf(qty));
            costByDay.merge(bucket(toDate(r.get("sale_day")), monthly), cost, BigDecimal::add);
            totalCost = totalCost.add(cost);
        }

        // Hao hụt: thời điểm là giờ DB (UTC) như orders.order_date; gom ngày theo giờ Việt Nam (+7)
        Map<String, BigDecimal> lossByDay = new HashMap<>();
        BigDecimal lost = BigDecimal.ZERO, found = BigDecimal.ZERO, otherIncome = BigDecimal.ZERO;
        for (WarehouseInventory.Shrink sh : costs.shrinkage()) {
            if (sh.at() == null || sh.at().isBefore(from) || !sh.at().isBefore(to)) {
                continue;
            }
            // amount âm = tiền được thêm, nên trừ vào "mất" của ngày đó (lợi nhuận ngày tăng)
            lossByDay.merge(bucket(sh.at().plusHours(7).toLocalDate(), monthly), sh.amount(), BigDecimal::add);
            if ("COUNT_UNKNOWN".equals(sh.kind())) {
                otherIncome = otherIncome.add(sh.amount().negate());
            } else if (sh.amount().signum() > 0) {
                lost = lost.add(sh.amount());
            } else {
                found = found.add(sh.amount().negate());
            }
        }
        BigDecimal shrinkage = lost.subtract(found);

        for (Map<String, Object> row : daily) {
            BigDecimal cost = costByDay.getOrDefault((String) row.get("date"), BigDecimal.ZERO);
            BigDecimal loss = lossByDay.getOrDefault((String) row.get("date"), BigDecimal.ZERO);
            row.put("cost", cost.setScale(0, RoundingMode.HALF_UP));
            row.put("shrinkage", loss.setScale(0, RoundingMode.HALF_UP));
            row.put("profit", ((BigDecimal) row.get("total")).subtract(cost).subtract(loss)
                    .setScale(0, RoundingMode.HALF_UP));
        }

        BigDecimal net = (BigDecimal) sales.get("netRevenue");
        BigDecimal profit = net.subtract(totalCost).subtract(shrinkage).add(otherIncome);
        sales.put("costOfGoods", totalCost.setScale(0, RoundingMode.HALF_UP));
        // shrinkage = hao hụt ròng; shrinkageLost = mất (nhập kho + kiểm kê thiếu); shrinkageFound = tìm lại hàng đã báo mất
        sales.put("shrinkage", shrinkage.setScale(0, RoundingMode.HALF_UP));
        sales.put("shrinkageLost", lost.setScale(0, RoundingMode.HALF_UP));
        sales.put("shrinkageFound", found.setScale(0, RoundingMode.HALF_UP));
        // Thu nhập khác: hàng kiểm kê thừa chưa rõ nguồn gốc (theo giá vốn bình quân)
        sales.put("otherIncome", otherIncome.setScale(0, RoundingMode.HALF_UP));
        sales.put("profit", profit.setScale(0, RoundingMode.HALF_UP));
        sales.put("profitMargin", net.signum() > 0
                ? profit.multiply(BigDecimal.valueOf(100)).divide(net, 1, RoundingMode.HALF_UP)
                : null);
        sales.put("costMissingItems", missing);
    }

    // ------------------------------------------------------------------
    // Thuế hộ kinh doanh theo năm dương lịch (tạm tính)
    // ------------------------------------------------------------------

    private static final BigDecimal BILLION = new BigDecimal("1000000000");
    private static final BigDecimal EXEMPT_LIMIT = BILLION;                                // ≤ 1 tỷ: miễn
    private static final BigDecimal CHOICE_LIMIT = BILLION.multiply(BigDecimal.valueOf(3)); // ≤ 3 tỷ: được chọn
    private static final BigDecimal HIGH_LIMIT = BILLION.multiply(BigDecimal.valueOf(50));  // > 50 tỷ: 17%
    private static final BigDecimal PIT_REVENUE_RATE = new BigDecimal("0.005"); // 0,5% × (doanh thu − 1 tỷ)
    private static final BigDecimal PIT_PROFIT_RATE = new BigDecimal("0.15");   // 15% × lợi nhuận
    private static final BigDecimal PIT_PROFIT_RATE_HIGH = new BigDecimal("0.17"); // 17% × lợi nhuận (> 50 tỷ)
    private static final BigDecimal VAT_RATE = new BigDecimal("0.01");          // 1% × doanh thu

    /**
     * Doanh thu cả năm (toàn cửa hàng):
     * <ul>
     *   <li>≤ 1 tỷ: không nộp thuế TNCN, không nộp thuế GTGT;
     *   <li>&gt; 1 tỷ đến 3 tỷ: TNCN chọn cách có lợi hơn giữa 0,5% × (doanh thu − 1 tỷ) và
     *       15% × (doanh thu − chi phí); cộng GTGT 1% × doanh thu;
     *   <li>&gt; 3 tỷ: TNCN bắt buộc theo lợi nhuận, 15% (đến 50 tỷ) hoặc 17% (trên 50 tỷ); cộng GTGT 1%.
     * </ul>
     * Chi phí = giá vốn hàng bán (theo phiếu nhập có đơn giá) + hao hụt. Lợi nhuận âm thì thuế TNCN theo lợi nhuận = 0.
     */
    private Map<String, Object> tax(int year, WarehouseInventory.ProfitCosts costs) {
        LocalDateTime from = vnStartOfDayUtc(LocalDate.of(year, 1, 1));
        LocalDateTime to = vnStartOfDayUtc(LocalDate.of(year + 1, 1, 1));
        Map<String, Object> yearSales = sales(from, to, null);
        profit(yearSales, new ArrayList<>(), from, to, false, costs);

        BigDecimal revenue = (BigDecimal) yearSales.get("netRevenue");
        BigDecimal cost = (BigDecimal) yearSales.get("costOfGoods");
        BigDecimal profit = ((BigDecimal) yearSales.get("profit")).max(BigDecimal.ZERO);

        String bracket;
        String method = null;
        BigDecimal byRevenue = null;
        BigDecimal byProfit = null;
        BigDecimal pit = BigDecimal.ZERO;
        BigDecimal vat = BigDecimal.ZERO;
        BigDecimal profitRate = PIT_PROFIT_RATE;

        if (revenue.compareTo(EXEMPT_LIMIT) <= 0) {
            bracket = "EXEMPT";
        } else {
            vat = revenue.multiply(VAT_RATE);
            if (revenue.compareTo(CHOICE_LIMIT) <= 0) {
                bracket = "CHOICE";
                byRevenue = revenue.subtract(EXEMPT_LIMIT).multiply(PIT_REVENUE_RATE);
                byProfit = profit.multiply(PIT_PROFIT_RATE);
                // Tự chọn cách có lợi nhất (số thuế thấp hơn)
                method = byRevenue.compareTo(byProfit) <= 0 ? "REVENUE" : "PROFIT";
                pit = byRevenue.min(byProfit);
            } else {
                bracket = "PROFIT";
                method = "PROFIT";
                profitRate = revenue.compareTo(HIGH_LIMIT) > 0 ? PIT_PROFIT_RATE_HIGH : PIT_PROFIT_RATE;
                byProfit = profit.multiply(profitRate);
                pit = byProfit;
            }
        }

        Map<String, Object> tax = new LinkedHashMap<>();
        tax.put("year", year);
        tax.put("finished", year < LocalDate.now().getYear()); // năm chưa hết = tạm tính
        tax.put("revenue", revenue);
        tax.put("costOfGoods", cost);
        tax.put("shrinkage", yearSales.get("shrinkage"));
        tax.put("otherIncome", yearSales.get("otherIncome"));
        tax.put("profit", profit.setScale(0, RoundingMode.HALF_UP));
        tax.put("costMissingItems", yearSales.get("costMissingItems"));
        tax.put("bracket", bracket);
        tax.put("pitMethod", method);
        tax.put("pitByRevenue", byRevenue == null ? null : byRevenue.setScale(0, RoundingMode.HALF_UP));
        tax.put("pitByProfit", byProfit == null ? null : byProfit.setScale(0, RoundingMode.HALF_UP));
        tax.put("pitProfitRate", profitRate.multiply(BigDecimal.valueOf(100)).stripTrailingZeros().toPlainString());
        tax.put("pit", pit.setScale(0, RoundingMode.HALF_UP));
        tax.put("vat", vat.setScale(0, RoundingMode.HALF_UP));
        tax.put("total", pit.add(vat).setScale(0, RoundingMode.HALF_UP));
        tax.put("remainingToLimit", EXEMPT_LIMIT.subtract(revenue).max(BigDecimal.ZERO));
        return tax;
    }

    // ------------------------------------------------------------------
    // Sản phẩm đã bán: TẤT CẢ sản phẩm bán được trong khoảng lọc (theo số lượng trên đơn đã thu tiền),
    // xếp từ bán nhiều nhất đến bán ít nhất. Trước đây chỉ lấy top 5.
    // ------------------------------------------------------------------

    private List<Map<String, Object>> topProducts(LocalDateTime from, LocalDateTime to, Integer onlyCreator) {
        List<Object> args = new ArrayList<>(List.of(from, to));
        String sql =
                "SELECT pd.product_id AS productId, p.product_name AS productName,"
                        + " SUM(oi.quantity) AS quantity,"
                        + " SUM(oi.quantity * oi.unit_price) AS itemsAmount,"
                        // Doanh thu của sản phẩm = tiền hàng − phần giảm giá cấp đơn chia theo tỷ lệ tiền hàng
                        // − tiền đã hoàn cho dòng này qua phiếu trả hàng đã hoàn tất (không tính phí ship).
                        + " ROUND(SUM(oi.quantity * oi.unit_price"
                        + "   - CASE WHEN o.items_amount > 0"
                        + "       THEN oi.quantity * oi.unit_price * COALESCE(o.discount_amount, 0) / o.items_amount ELSE 0 END"
                        + "   - COALESCE(rt.refunded, 0)), 0) AS revenue,"
                        // Ảnh chính của sản phẩm (ảnh đánh dấu chính trước, chưa bị xóa).
                        // Schema v4: ảnh sản phẩm nằm ở bảng media (owner_type = 'PRODUCT'), không còn bảng product_image.
                        + " (SELECT pi.url FROM media pi WHERE pi.owner_type = 'PRODUCT' AND pi.owner_id = pd.product_id"
                        + " AND pi.deleted_at IS NULL ORDER BY pi.is_primary DESC, pi.media_id ASC LIMIT 1) AS imageUrl"
                        + " FROM order_item oi"
                        + " JOIN orders o ON o.order_id = oi.order_id"
                        + " JOIN product_detail pd ON pd.detail_id = oi.detail_id"
                        + " JOIN product p ON p.product_id = pd.product_id"
                        + " LEFT JOIN (SELECT rri.order_item_id, SUM(rri.refund_amount) AS refunded"
                        + "   FROM return_request_item rri"
                        + "   JOIN return_request rr ON rr.return_request_id = rri.return_request_id"
                        + "   WHERE rr.status = 'COMPLETED' GROUP BY rri.order_item_id) rt"
                        + " ON rt.order_item_id = oi.order_item_id"
                        + " WHERE " + PAID_SQL
                        + " AND o.order_date >= ? AND o.order_date < ?"
                        + creatorFilter(onlyCreator, args)
                        + " GROUP BY pd.product_id, p.product_name"
                        + " ORDER BY quantity DESC, revenue DESC, p.product_name ASC";
        return canonical(jdbc.queryForList(sql, args.toArray()), TOP_PRODUCT_KEYS);
    }

    // Khóa JSON cố định (H2 trả nhãn cột chữ thường, MySQL giữ nguyên chữ hoa/thường của alias)
    private static final List<String> TOP_PRODUCT_KEYS =
            List.of("productId", "productName", "quantity", "itemsAmount", "revenue", "imageUrl");
    private static final List<String> ALERT_KEYS =
            List.of("detailId", "productName", "size", "color", "stockQuantity", "sellable", "minStock", "state", "imageUrl");

    // Ảnh chính của sản phẩm (giống bảng "Sản phẩm đã bán") cho từng dòng cảnh báo tồn kho
    private static final String ALERT_IMAGE =
            ", (SELECT m.url FROM media m WHERE m.owner_type = 'PRODUCT' AND m.owner_id = p.product_id"
                    + " AND m.deleted_at IS NULL ORDER BY m.is_primary DESC, m.media_id ASC LIMIT 1) AS imageUrl";

    private static List<Map<String, Object>> canonical(List<Map<String, Object>> rows, List<String> keys) {
        List<Map<String, Object>> result = new ArrayList<>();
        for (Map<String, Object> row : rows) {
            Map<String, Object> clean = new LinkedHashMap<>();
            for (String key : keys) {
                // ColumnMapRowMapper trả map không phân biệt hoa/thường nên get theo tên chuẩn là đủ
                clean.put(key, row.get(key));
            }
            result.add(clean);
        }
        return result;
    }

    // ------------------------------------------------------------------
    // Cảnh báo kho — cùng công thức WarehouseInventory
    // ------------------------------------------------------------------

    private static final String HELD_JOIN =
            " LEFT JOIN (SELECT detail_id, SUM(reserved_quantity) AS held FROM order_item"
                    + " WHERE reserved_quantity > 0 GROUP BY detail_id) h ON h.detail_id = d.detail_id";

    private static final String ACTIVE_VARIANTS =
            " FROM product_detail d JOIN product p ON p.product_id = d.product_id"
                    + HELD_JOIN
                    + " WHERE p.status = 'ACTIVE' AND d.status = 'ACTIVE'";

    private Map<String, Object> stock() {
        Map<String, Object> stock = new LinkedHashMap<>();
        try {
            Map<String, Object> row = jdbc.queryForMap(
                    "SELECT COUNT(*) AS variants,"
                            + " SUM(CASE WHEN d.stock_quantity = 0 THEN 1 ELSE 0 END) AS out_count,"
                            + " SUM(CASE WHEN d.stock_quantity > 0 AND d.min_stock_quantity IS NOT NULL"
                            + "   AND d.stock_quantity - COALESCE(h.held, 0) <= d.min_stock_quantity THEN 1 ELSE 0 END) AS low_count,"
                            + " SUM(CASE WHEN d.min_stock_quantity IS NULL THEN 1 ELSE 0 END) AS no_threshold,"
                            + " COALESCE(SUM(GREATEST(d.stock_quantity - COALESCE(h.held, 0), 0)), 0) AS sellable"
                            + ACTIVE_VARIANTS);
            stock.put("thresholdSupported", true);
            stock.put("variants", num(row.get("variants")));
            stock.put("outOfStock", num(row.get("out_count")));
            stock.put("lowStock", num(row.get("low_count")));
            stock.put("noThreshold", num(row.get("no_threshold")));
            stock.put("sellableUnits", num(row.get("sellable")));
            stock.put("alerts", canonical(jdbc.queryForList(
                    "SELECT d.detail_id AS detailId, p.product_name AS productName, d.size, d.color,"
                            + " d.stock_quantity AS stockQuantity,"
                            + " GREATEST(d.stock_quantity - COALESCE(h.held, 0), 0) AS sellable,"
                            + " d.min_stock_quantity AS minStock,"
                            + " CASE WHEN d.stock_quantity = 0 THEN 'OUT' ELSE 'LOW' END AS state"
                            + ALERT_IMAGE
                            + ACTIVE_VARIANTS
                            + " AND (d.stock_quantity = 0 OR (d.min_stock_quantity IS NOT NULL"
                            + "   AND d.stock_quantity - COALESCE(h.held, 0) <= d.min_stock_quantity))"
                            + " ORDER BY (d.stock_quantity = 0) DESC, sellable ASC, p.product_name, d.detail_id"), ALERT_KEYS));
        } catch (BadSqlGrammarException e) {
            // Database chưa chạy migration 2026-11-06_inventory.sql (chưa có cột min_stock_quantity):
            // vẫn báo hết hàng, không báo "sắp hết" vì chưa có ngưỡng.
            Map<String, Object> row = jdbc.queryForMap(
                    "SELECT COUNT(*) AS variants,"
                            + " SUM(CASE WHEN d.stock_quantity = 0 THEN 1 ELSE 0 END) AS out_count,"
                            + " COALESCE(SUM(GREATEST(d.stock_quantity - COALESCE(h.held, 0), 0)), 0) AS sellable"
                            + ACTIVE_VARIANTS);
            stock.put("thresholdSupported", false);
            stock.put("variants", num(row.get("variants")));
            stock.put("outOfStock", num(row.get("out_count")));
            stock.put("lowStock", null);
            stock.put("noThreshold", null);
            stock.put("sellableUnits", num(row.get("sellable")));
            stock.put("alerts", canonical(jdbc.queryForList(
                    "SELECT d.detail_id AS detailId, p.product_name AS productName, d.size, d.color,"
                            + " d.stock_quantity AS stockQuantity, 0 AS sellable, NULL AS minStock, 'OUT' AS state"
                            + ALERT_IMAGE
                            + ACTIVE_VARIANTS
                            + " AND d.stock_quantity = 0 ORDER BY p.product_name, d.detail_id"), ALERT_KEYS));
        }
        return stock;
    }

    // ------------------------------------------------------------------
    // Đơn online đang chờ Owner xử lý (không phụ thuộc khoảng ngày)
    // ------------------------------------------------------------------

    private Map<String, Object> pending() {
        Map<String, Object> row = jdbc.queryForMap(
                "SELECT"
                        + " SUM(CASE WHEN order_status = 'PENDING_CONFIRMATION' THEN 1 ELSE 0 END) AS confirm_count,"
                        + " SUM(CASE WHEN order_status = 'AWAITING_PICKUP' THEN 1 ELSE 0 END) AS pickup_count,"
                        + " SUM(CASE WHEN order_status = 'AWAITING_PAYMENT' THEN 1 ELSE 0 END) AS payment_count"
                        + " FROM orders WHERE order_type = 'Online'");
        Map<String, Object> pending = new LinkedHashMap<>();
        pending.put("pendingConfirmation", num(row.get("confirm_count")));
        pending.put("awaitingPickup", num(row.get("pickup_count")));
        pending.put("awaitingPayment", num(row.get("payment_count")));
        return pending;
    }

    // ------------------------------------------------------------------
    // Thông tin cửa hàng (đếm thật, không phải chữ cố định)
    // ------------------------------------------------------------------

    private Map<String, Object> shop() {
        Map<String, Object> shop = new LinkedHashMap<>();
        shop.put("activeProducts", count("SELECT COUNT(*) FROM product WHERE status = 'ACTIVE'"));
        shop.put("activeCategories", count("SELECT COUNT(*) FROM category WHERE status = 'ACTIVE'"));
        shop.put("onlineVariants", count(
                "SELECT COUNT(*) FROM product_detail d JOIN product p ON p.product_id = d.product_id"
                        + " WHERE p.status = 'ACTIVE' AND d.status = 'ACTIVE' AND d.online_sales_enabled = 1"));
        shop.put("activeMembers", count(
                "SELECT COUNT(*) FROM `user` u"
                        + " WHERE u.role IN ('FAMILY_MEMBER','STAFF') AND u.account_status = 'ACTIVE'"));
        return shop;
    }

    // ------------------------------------------------------------------
    // Helpers
    // ------------------------------------------------------------------

    private static String creatorFilter(Integer onlyCreator, List<Object> args) {
        if (onlyCreator == null) {
            return "";
        }
        args.add(onlyCreator);
        return " AND o.user_id = ?";
    }

    /** Các năm có doanh thu (đơn đã thu tiền), mới nhất trước — cho ô lọc "Năm". */
    private List<Integer> revenueYears(Integer onlyCreator) {
        List<Object> args = new ArrayList<>();
        String sql = "SELECT DISTINCT YEAR(" + VN_DATE_SQL + ") AS y FROM orders o WHERE " + PAID_SQL
                + creatorFilter(onlyCreator, args) + " ORDER BY y DESC";
        List<Integer> years = new ArrayList<>();
        for (Map<String, Object> r : jdbc.queryForList(sql, args.toArray())) {
            years.add((int) num(r.get("y")));
        }
        return years;
    }

    private static String bucket(LocalDate day, boolean monthly) {
        return monthly ? day.toString().substring(0, 7) : day.toString();
    }

    private long count(String sql) {
        Long value = jdbc.queryForObject(sql, Long.class);
        return value != null ? value : 0;
    }

    private static long num(Object value) {
        return value instanceof Number n ? n.longValue() : 0;
    }

    private static BigDecimal money(Object value) {
        if (value instanceof BigDecimal b) {
            return b;
        }
        if (value instanceof Number n) {
            return BigDecimal.valueOf(n.longValue());
        }
        return BigDecimal.ZERO;
    }

    private static LocalDate toDate(Object value) {
        if (value instanceof java.sql.Date d) {
            return d.toLocalDate();
        }
        if (value instanceof LocalDate d) {
            return d;
        }
        if (value instanceof java.time.LocalDateTime t) {
            return t.toLocalDate();
        }
        return LocalDate.parse(String.valueOf(value).substring(0, 10));
    }
}
