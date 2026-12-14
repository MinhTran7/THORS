package com.thors.module.order.repository;

import com.thors.module.order.dto.OrderViews.*;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

/**
 * Dùng các bảng orders, order_item, shipment (chuyến giao đi OUTBOUND của đơn), payment, product_detail,
 * media (ảnh sản phẩm) và user.
 *
 * <p>Mỗi đơn có tối đa một dòng shipment direction = 'OUTBOUND', tạo khi đơn được giao cho đơn vị vận
 * chuyển hoặc cửa hàng tự đi giao ({@link #ensureOutbound}).
 */
@Repository
public class OrderRepository {
    private final JdbcTemplate db;

    public OrderRepository(JdbcTemplate db) {
        this.db = db;
    }

    public record Slice(List<ListItem> items, long total) {}

    /** Đơn kèm chủ đơn và loại đơn để Service kiểm tra quyền xem. */
    public record Found(int userId, String orderType, Detail detail) {}

    /** Giờ Việt Nam: khách lọc theo ngày VN, còn DB lưu giờ UTC. */
    private static final ZoneId VN = ZoneId.of("Asia/Ho_Chi_Minh");

    /** Chuyến giao đi của đơn (bí danh s); đơn chưa giao thì các cột s.* là NULL. */
    static final String SHIP_JOIN = " LEFT JOIN shipment s ON s.order_id = o.order_id AND s.direction = 'OUTBOUND'";

    /**
     * Đọc nguyên giá trị UTC trong DB. Không dùng getTimestamp().toLocalDateTime() vì nó đổi sang múi giờ
     * của máy chạy backend (máy dev ở VN sẽ lệch 7 tiếng khi frontend coi giá trị là UTC).
     */
    private static LocalDateTime time(ResultSet rs, String column) throws SQLException {
        return rs.getObject(column, LocalDateTime.class);
    }

    // ------------------------------------------------------------------
    // Tài khoản ngân hàng (bảng payment)
    // ------------------------------------------------------------------

    /** Lần thanh toán thành công gần nhất của đơn (nơi lưu tài khoản người trả và tài khoản nhận hoàn). */
    private static final String LATEST_PAID =
            " FROM payment WHERE order_id = ? AND payment_status = 'SUCCESS' ORDER BY paid_at DESC, payment_id DESC LIMIT 1";

    /**
     * Tên ngân hàng không lưu trong DB (tra từ mã BIN ở giao diện), nên bankName luôn null.
     */
    private static BankAccount account(String bin, String number, String name) {
        return number == null || number.isBlank() ? null : new BankAccount(bin, null, number, name);
    }

    /** Tài khoản khách đã chuyển khoản cho đơn (lần thanh toán thành công gần nhất); null nếu PayOS không gửi. */
    public BankAccount payerAccount(int orderId) {
        return db.query(
                        "SELECT payer_bank_bin, payer_account_number, payer_account_name" + LATEST_PAID,
                        (rs, i) ->
                                account(
                                        rs.getString("payer_bank_bin"),
                                        rs.getString("payer_account_number"),
                                        rs.getString("payer_account_name")),
                        orderId)
                .stream()
                .filter(java.util.Objects::nonNull)
                .findFirst()
                .orElse(null);
    }

    /** Tài khoản nhận tiền hoàn của đơn; null nếu chưa có. */
    public BankAccount refundAccount(int orderId) {
        return db.query(
                        "SELECT refund_bank_bin, refund_account_number, refund_account_name" + LATEST_PAID,
                        (rs, i) ->
                                account(
                                        rs.getString("refund_bank_bin"),
                                        rs.getString("refund_account_number"),
                                        rs.getString("refund_account_name")),
                        orderId)
                .stream()
                .filter(java.util.Objects::nonNull)
                .findFirst()
                .orElse(null);
    }

    /**
     * Lưu tài khoản nhận tiền hoàn vào lần thanh toán thành công gần nhất của đơn. false = đơn chưa có lần
     * thanh toán thành công nào (chưa có tiền để hoàn).
     */
    public boolean saveRefundAccount(int orderId, BankAccount account) {
        return db.update(
                        "UPDATE payment p JOIN (SELECT payment_id" + LATEST_PAID + ") x ON x.payment_id = p.payment_id"
                                + " SET p.refund_bank_bin = ?, p.refund_account_number = ?, p.refund_account_name = ?",
                        orderId,
                        account.bankBin(),
                        account.accountNumber(),
                        account.accountName())
                > 0;
    }

    /**
     * Owner xác nhận tay đã nhận tiền (khách chuyển khoản thẳng, hoặc webhook PayOS không tới): ghi một lần
     * thanh toán thành công provider = 'MANUAL' bằng tổng tiền đơn, nếu đơn chưa có lần thành công nào.
     */
    public void recordManualPayment(int orderId) {
        db.update(
                "INSERT INTO payment (order_id, provider, payment_status, amount, paid_at)"
                        + " SELECT order_id, 'MANUAL', 'SUCCESS', total_amount, NOW() FROM orders"
                        + " WHERE order_id = ? AND total_amount > 0"
                        + " AND NOT EXISTS (SELECT 1 FROM payment WHERE order_id = ? AND payment_status = 'SUCCESS')",
                orderId,
                orderId);
    }

    /** 0h của ngày {@code day} theo giờ VN, đổi ra giờ UTC để so với cột trong DB. */
    private static LocalDateTime vnStartOfDayUtc(LocalDate day) {
        return day.atStartOfDay(VN).withZoneSameInstant(ZoneOffset.UTC).toLocalDateTime();
    }

    private final RowMapper<ListItem> listMapper =
            (rs, i) ->
                    new ListItem(
                            rs.getInt("order_id"),
                            rs.getString("order_number"),
                            time(rs, "order_date"),
                            rs.getString("order_status"),
                            rs.getString("payment_method"),
                            rs.getString("payment_status"),
                            rs.getLong("total_amount"),
                            rs.getString("delivery_name"),
                            rs.getString("delivery_phone"),
                            rs.getString("delivery_address"),
                            rs.getLong("item_count"),
                            rs.getString("first_item"),
                            rs.getString("carrier"),
                            List.of(),
                            null,
                            null,
                            null);

    /**
     * Danh sách đơn online. customerId != null thì chỉ lấy đơn của khách đó (Customer xem đơn của mình);
     * null thì lấy mọi đơn online (Owner, Family Member, Staff).
     *
     * <p>dateFrom / dateTo (có thể null): lọc theo ngày đặt, gồm cả hai ngày đầu cuối. paymentFilter
     * (có thể null): lọc đúng giá trị cột payment_method (COD, ONLINE, CASH).
     *
     * <p>sourceFilter (có thể null): WEB hoặc FACEBOOK. Bảng orders không lưu nguồn đơn, nên suy từ
     * tài khoản gắn với đơn giống DashboardService: khách tự đặt trên web thì user_id là tài khoản
     * CUSTOMER; đơn Social POS do nhân viên tạo nên user_id là tài khoản nhân viên.
     */
    public Slice search(
            Integer customerId,
            String orderType,
            List<String> statuses,
            String q,
            LocalDate dateFrom,
            LocalDate dateTo,
            String paymentFilter,
            String sourceFilter,
            int page,
            int size) {
        return search(customerId, orderType, statuses, q, dateFrom, dateTo, paymentFilter, sourceFilter, null, page, size);
    }

    /**
     * Như trên; returnDays != null là tab "Trả hàng" của khách: chỉ lấy đơn đã giao / hoàn thành mà mốc giao
     * thành công chưa quá returnDays ngày (còn được yêu cầu trả hàng), cùng các đơn đã có yêu cầu trả hàng.
     */
    public Slice search(
            Integer customerId,
            String orderType,
            List<String> statuses,
            String q,
            LocalDate dateFrom,
            LocalDate dateTo,
            String paymentFilter,
            String sourceFilter,
            Integer returnDays,
            int page,
            int size) {
        return search(customerId, orderType, statuses, q, dateFrom, dateTo, paymentFilter, sourceFilter, returnDays, null, page, size);
    }

    /**
     * Như trên; board != null là màn hình cửa hàng lọc theo tab kiểu Shopee (tab, tab con, đơn vị vận
     * chuyển, sắp xếp). Mỗi dòng kèm StoreInfo (giao vận, mốc xác nhận / hủy, yêu cầu trả hàng mới nhất).
     */
    public Slice search(
            Integer customerId,
            String orderType,
            List<String> statuses,
            String q,
            LocalDate dateFrom,
            LocalDate dateTo,
            String paymentFilter,
            String sourceFilter,
            Integer returnDays,
            OrderBoard.Filter board,
            int page,
            int size) {
        var where = new StringBuilder(" WHERE o.order_type = ?");
        List<Object> args = new ArrayList<>();
        args.add(orderType);
        if (customerId != null) {
            where.append(" AND o.user_id = ?");
            args.add(customerId);
        }
        if (returnDays != null) {
            where.append(
                    " AND ((o.order_status IN ('DELIVERED', 'COMPLETED') AND s.delivered_at IS NOT NULL"
                            + " AND s.delivered_at >= DATE_SUB(NOW(), INTERVAL ? DAY))"
                            + " OR EXISTS (SELECT 1 FROM return_request rr WHERE rr.order_id = o.order_id))");
            args.add(returnDays);
        }
        if (statuses != null && !statuses.isEmpty()) {
            where.append(" AND o.order_status IN (")
                    .append(String.join(",", Collections.nCopies(statuses.size(), "?")))
                    .append(")");
            args.addAll(statuses);
        }
        if (dateFrom != null) {
            where.append(" AND o.order_date >= ?");
            args.add(vnStartOfDayUtc(dateFrom));
        }
        if (dateTo != null) {
            // Nhỏ hơn 0h của ngày kế tiếp để lấy trọn cả ngày dateTo
            where.append(" AND o.order_date < ?");
            args.add(vnStartOfDayUtc(dateTo.plusDays(1)));
        }
        if (paymentFilter != null) {
            where.append(" AND o.payment_method = ?");
            args.add(paymentFilter);
        }
        appendSourceFilter(where, sourceFilter);
        if (q != null) {
            String like =
                    "%"
                            + q.toLowerCase()
                            .replace("\\", "\\\\")
                            .replace("%", "\\%")
                            .replace("_", "\\_")
                            + "%";
            where.append(
                    " AND (LOWER(o.order_number) LIKE ? OR LOWER(o.delivery_name) LIKE ? OR o.delivery_phone LIKE ?"
                            + " OR EXISTS (SELECT 1 FROM order_item sx WHERE sx.order_id = o.order_id"
                            + " AND LOWER(sx.product_name_snapshot) LIKE ?))");
            args.add(like);
            args.add(like);
            args.add(like);
            args.add(like);
        }
        if (board != null) where.append(board.where());

        Long total =
                db.queryForObject("SELECT COUNT(*) FROM orders o" + SHIP_JOIN + where, Long.class, args.toArray());

        List<Object> pageArgs = new ArrayList<>(args);
        pageArgs.add(size);
        pageArgs.add((long) page * size);

        List<ListItem> items =
                db.query(
                        """
                        SELECT o.order_id, o.order_number, o.order_date, o.order_status,
                               o.payment_method, o.payment_status, o.total_amount,
                               o.delivery_name, o.delivery_phone, o.delivery_address, s.carrier,
                               (SELECT COALESCE(SUM(oi.quantity), 0) FROM order_item oi
                                 WHERE oi.order_id = o.order_id) AS item_count,
                               (SELECT oi.product_name_snapshot FROM order_item oi
                                 WHERE oi.order_id = o.order_id ORDER BY oi.order_item_id LIMIT 1) AS first_item
                        FROM orders o
                        """
                                + SHIP_JOIN
                                + where
                                + " ORDER BY "
                                + (board != null ? board.orderBy() : "o.order_date DESC, o.order_id DESC")
                                + " LIMIT ? OFFSET ?",
                        listMapper,
                        pageArgs.toArray());

        Map<Integer, List<Preview>> previews = previews(items.stream().map(ListItem::id).toList());
        List<ListItem> withLines =
                items.stream().map(it -> it.withLines(previews.getOrDefault(it.id(), List.of()))).toList();
        // Khách xem đơn của mình: kèm hạn trả hàng và trạng thái yêu cầu trả hàng để hiện trên thẻ đơn
        if (customerId != null) withLines = withReturnInfo(withLines, returnDays != null ? returnDays : RETURN_DAYS);
        if (board != null) withLines = withStoreInfo(withLines);
        return new Slice(withLines, total == null ? 0 : total);
    }

    /** Gắn StoreInfo (giao vận, mốc xác nhận / hủy, lý do giao không thành công) cho các dòng của màn hình cửa hàng. */
    private List<ListItem> withStoreInfo(List<ListItem> items) {
        if (items.isEmpty()) return items;
        String in = String.join(",", Collections.nCopies(items.size(), "?"));
        Object[] ids = items.stream().map(ListItem::id).toArray();
        Map<Integer, StoreInfo> infos = new HashMap<>();
        db.query(
                "SELECT o.order_id, s.status AS shipment_status, s.tracking_number, o.confirmed_at, o.cancelled_at,"
                        + " o.cancel_reason, s.delivered_at, s.fail_reason"
                        + " FROM orders o" + SHIP_JOIN + " WHERE o.order_id IN (" + in + ")",
                rs -> {
                    infos.put(
                            rs.getInt("order_id"),
                            new StoreInfo(
                                    rs.getString("shipment_status"),
                                    rs.getString("tracking_number"),
                                    time(rs, "confirmed_at"),
                                    time(rs, "cancelled_at"),
                                    rs.getString("cancel_reason"),
                                    time(rs, "delivered_at"),
                                    rs.getString("fail_reason")));
                },
                ids);
        return items.stream().map(it -> it.withStore(infos.get(it.id()))).toList();
    }

    // ------------------------------------------------------------------
    // Giao không thành công (cửa hàng tự giao; đơn GHN do GHN báo về)
    // ------------------------------------------------------------------

    /** Chuyến giao đi của một đơn đang giao, không phải GHN (bí danh s, đơn o). */
    private static final String SELF_SHIPPING =
            " WHERE s.order_id = ? AND s.direction = 'OUTBOUND' AND o.order_status = 'SHIPPING'"
                    + " AND COALESCE(s.carrier, '') <> 'GHN'";

    private static final String SHIPMENT_OF_ORDER = "shipment s JOIN orders o ON o.order_id = s.order_id";

    /**
     * Ghi nhận giao không thành công: shipment.status = FAILED, đơn vẫn "Đang giao" để chủ shop giao lại
     * hoặc hủy. false = đơn không còn ở trạng thái đó.
     */
    public boolean markDeliveryFailed(int orderId, String reason) {
        return db.update(
                        "UPDATE " + SHIPMENT_OF_ORDER + " SET s.status = 'FAILED', s.updated_at = NOW(), s.fail_reason = ?"
                                + SELF_SHIPPING + " AND COALESCE(s.status, '') NOT IN ('FAILED', 'RETURNING', 'RETURNED')",
                        reason,
                        orderId)
                > 0;
    }

    /** Giao lại đơn đã báo giao không thành công: shipment.status về IN_TRANSIT. */
    public boolean redeliver(int orderId) {
        return db.update(
                        "UPDATE " + SHIPMENT_OF_ORDER + " SET s.status = 'IN_TRANSIT', s.updated_at = NOW()"
                                + SELF_SHIPPING + " AND s.status = 'FAILED'",
                        orderId)
                > 0;
    }

    /**
     * Hủy đơn sau khi giao không thành công: CANCELLED, hàng coi như đã hoàn về shop (shipment RETURNED).
     * Không cộng lại kho ở đây (hàng đã xuất kho lúc xác nhận; nhập lại là việc của module kho).
     */
    public boolean cancelFailedDelivery(int orderId, String reason) {
        boolean changed =
                db.update(
                                "UPDATE " + SHIPMENT_OF_ORDER
                                        + " SET o.order_status = 'CANCELLED', o.cancel_reason = ?, o.cancelled_at = NOW(),"
                                        + " s.status = 'RETURNED', s.updated_at = NOW()"
                                        + SELF_SHIPPING + " AND s.status = 'FAILED'",
                                reason,
                                orderId)
                        > 0;
        if (changed) db.update("UPDATE order_item SET reserved_quantity = 0 WHERE order_id = ?", orderId);
        return changed;
    }

    /**
     * Số đơn cho thanh tab của màn hình cửa hàng: khóa "TAB" và "TAB.SUB" (xem OrderBoard). Đếm trên mọi
     * đơn của loại / nguồn đó, không theo ô tìm kiếm.
     */
    public Map<String, Long> boardCounts(String orderType, String sourceFilter) {
        return countGroup(orderType, sourceFilter, OrderBoard.countKeys());
    }

    private Map<String, Long> countGroup(String orderType, String sourceFilter, List<Map.Entry<String, String>> keys) {
        var select = new StringBuilder("SELECT ");
        for (int i = 0; i < keys.size(); i++) {
            if (i > 0) select.append(", ");
            select.append("COALESCE(SUM(CASE WHEN ").append(keys.get(i).getValue()).append(" THEN 1 ELSE 0 END), 0) AS c").append(i);
        }
        var where = new StringBuilder(" FROM orders o" + SHIP_JOIN + " WHERE o.order_type = ?");
        appendSourceFilter(where, sourceFilter);
        Map<String, Long> out = new java.util.LinkedHashMap<>();
        db.query(
                select.toString() + where,
                rs -> {
                    for (int i = 0; i < keys.size(); i++) out.put(keys.get(i).getKey(), rs.getLong("c" + i));
                },
                orderType);
        return out;
    }

    /** Số ngày khách được yêu cầu trả hàng, tính từ lúc giao thành công (trùng mốc tự hoàn thành đơn). */
    public static final int RETURN_DAYS = 3;

    /**
     * Gắn hạn trả hàng (mốc giao thành công + days, chỉ khi đơn đã giao / hoàn thành và chưa quá hạn) và
     * trạng thái yêu cầu trả hàng mới nhất. Lỗi đọc thì để trống, danh sách đơn vẫn hiện bình thường.
     */
    private List<ListItem> withReturnInfo(List<ListItem> items, int days) {
        if (items.isEmpty()) return items;
        String in = String.join(",", Collections.nCopies(items.size(), "?"));
        Object[] ids = items.stream().map(ListItem::id).toArray();
        Map<Integer, LocalDateTime> deadlines = new HashMap<>();
        Map<Integer, String> statuses = new HashMap<>();
        try {
            db.query(
                    "SELECT o.order_id, s.delivered_at FROM orders o" + SHIP_JOIN + " WHERE o.order_id IN (" + in + ")"
                            + " AND o.order_status IN ('DELIVERED', 'COMPLETED') AND s.delivered_at IS NOT NULL",
                    rs -> {
                        LocalDateTime delivered = time(rs, "delivered_at");
                        LocalDateTime deadline = delivered == null ? null : delivered.plusDays(days);
                        if (deadline != null && deadline.isAfter(LocalDateTime.now(ZoneOffset.UTC)))
                            deadlines.put(rs.getInt("order_id"), deadline);
                    },
                    ids);
            db.query(
                    "SELECT rr.order_id, rr.status FROM return_request rr WHERE rr.order_id IN (" + in + ")"
                            + " ORDER BY rr.return_request_id",
                    rs -> {
                        statuses.put(rs.getInt("order_id"), rs.getString("status")); // dòng sau (mới hơn) ghi đè
                    },
                    ids);
        } catch (org.springframework.dao.DataAccessException e) {
            org.slf4j.LoggerFactory.getLogger(OrderRepository.class)
                    .warn("Không đọc được thông tin trả hàng cho danh sách đơn: {}", e.getMessage());
        }
        return items.stream().map(it -> it.withReturn(deadlines.get(it.id()), statuses.get(it.id()))).toList();
    }

    /** includeStaffInfo = true thì kèm thông tin khách và người xác nhận (không trả cho Customer). */
    public Optional<Found> find(int orderId, boolean includeStaffInfo) {
        List<Found> rows =
                db.query(
                        """
                        SELECT o.*, s.carrier, s.tracking_number, s.status AS shipment_status,
                               s.created_at AS shipment_created_at, s.picked_up_at, s.delivered_at, s.fail_reason,
                               cu.full_name AS customer_name, cu.email AS customer_email,
                               cu.phone AS customer_phone, cf.full_name AS confirmed_by_name
                        FROM orders o
                        """
                                + SHIP_JOIN
                                + """
                        JOIN `user` cu ON cu.user_id = o.user_id
                        LEFT JOIN `user` cf ON cf.user_id = o.confirmed_by
                        WHERE o.order_id = ?
                        """,
                        (rs, i) -> {
                            String carrier = rs.getString("carrier");
                            String tracking = rs.getString("tracking_number");
                            String shipStatus = rs.getString("shipment_status");
                            Shipment shipment =
                                    carrier == null && tracking == null && shipStatus == null
                                            ? null
                                            : new Shipment(
                                            carrier,
                                            tracking,
                                            shipStatus,
                                            time(rs, "shipment_created_at"),
                                            time(rs, "picked_up_at"),
                                            time(rs, "delivered_at"),
                                            rs.getString("fail_reason"));
                            Customer customer =
                                    includeStaffInfo
                                            ? new Customer(
                                            rs.getInt("user_id"),
                                            rs.getString("customer_name"),
                                            rs.getString("customer_email"),
                                            rs.getString("customer_phone"))
                                            : null;
                            Detail detail =
                                    new Detail(
                                            rs.getInt("order_id"),
                                            rs.getString("order_number"),
                                            time(rs, "order_date"),
                                            rs.getString("order_status"),
                                            rs.getString("payment_method"),
                                            rs.getString("payment_status"),
                                            time(rs, "payment_expires_at"),
                                            rs.getLong("items_amount"),
                                            rs.getString("promotion_name_snapshot"),
                                            rs.getLong("discount_amount"),
                                            rs.getLong("shipping_fee"),
                                            rs.getLong("total_amount"),
                                            rs.getString("delivery_name"),
                                            rs.getString("delivery_phone"),
                                            rs.getString("delivery_address"),
                                            time(rs, "confirmed_at"),
                                            includeStaffInfo ? rs.getString("confirmed_by_name") : null,
                                            time(rs, "cancelled_at"),
                                            rs.getString("cancel_reason"),
                                            shipment,
                                            customer,
                                            List.of(),
                                            null,
                                            null,
                                            null);
                            return new Found(rs.getInt("user_id"), rs.getString("order_type"), detail);
                        },
                        orderId);

        if (rows.isEmpty()) return Optional.empty();
        Found found = rows.get(0);
        Detail d = found.detail();
        Detail withLines =
                new Detail(
                        d.id(),
                        d.orderNumber(),
                        d.orderDate(),
                        d.orderStatus(),
                        d.paymentMethod(),
                        d.paymentStatus(),
                        d.paymentExpiresAt(),
                        d.itemsAmount(),
                        d.promotionName(),
                        d.discountAmount(),
                        d.shippingFee(),
                        d.totalAmount(),
                        d.deliveryName(),
                        d.deliveryPhone(),
                        d.deliveryAddress(),
                        d.confirmedAt(),
                        d.confirmedByName(),
                        d.cancelledAt(),
                        d.cancelReason(),
                        d.shipment(),
                        d.customer(),
                        lines(orderId),
                        refundAccount(orderId),
                        "ONLINE".equals(d.paymentMethod()) ? payerAccount(orderId) : null,
                        latestReturnStatus(orderId));
        return Optional.of(new Found(found.userId(), found.orderType(), withLines));
    }

    /**
     * Tên và email của khách đặt đơn, chỉ khi tài khoản gắn với đơn là Khách hàng (đơn Facebook do nhân viên tạo
     * gắn tài khoản nhân viên nên không có). Dùng để gửi email báo trạng thái đơn.
     */
    public Optional<com.thors.module.order.service.OrderMailService.Recipient> customerRecipient(int orderId) {
        List<com.thors.module.order.service.OrderMailService.Recipient> rows =
                db.query(
                        """
                        SELECT u.full_name, u.email FROM orders o
                        JOIN `user` u ON u.user_id = o.user_id
                        WHERE o.order_id = ? AND u.role = 'CUSTOMER' AND u.email IS NOT NULL AND u.email <> ''
                        """,
                        (rs, i) ->
                                new com.thors.module.order.service.OrderMailService.Recipient(
                                        rs.getString("full_name"), rs.getString("email")),
                        orderId);
        return rows.stream().findFirst();
    }

    /**
     * Tài khoản có phải Khách hàng không. Đơn Facebook (Social POS) gắn tài khoản nhân viên tạo đơn, khách
     * Facebook không có tài khoản web, nên thông báo "gửi khách" của các đơn này phải bỏ qua.
     */
    public boolean isCustomerAccount(int userId) {
        Integer n =
                db.queryForObject(
                        "SELECT COUNT(*) FROM `user` WHERE user_id = ? AND role = 'CUSTOMER'", Integer.class, userId);
        return n != null && n > 0;
    }

    /** Các tài khoản đang hoạt động xử lý đơn của cửa hàng (chủ shop và người nhà). */
    public List<Integer> storeUserIds() {
        return db.queryForList(
                "SELECT user_id FROM `user` WHERE role IN ('OWNER', 'FAMILY_MEMBER') AND account_status = 'ACTIVE'",
                Integer.class);
    }

    /** Trạng thái yêu cầu trả hàng mới nhất của đơn; null nếu chưa có. */
    private String latestReturnStatus(int orderId) {
        List<String> rows =
                db.queryForList(
                        "SELECT status FROM return_request WHERE order_id = ? ORDER BY return_request_id DESC LIMIT 1",
                        String.class,
                        orderId);
        return rows.isEmpty() ? null : rows.get(0);
    }

    /** Ảnh đại diện của sản phẩm pd.product_id (ảnh chính trước, rồi ảnh thêm sớm nhất). */
    private static final String PRODUCT_IMAGE =
            "(SELECT m.url FROM media m WHERE m.owner_type = 'PRODUCT' AND m.owner_id = pd.product_id"
                    + " AND m.deleted_at IS NULL ORDER BY m.is_primary DESC, m.media_id LIMIT 1)";

    private List<Line> lines(int orderId) {
        return db.query(
                "SELECT oi.order_item_id, oi.detail_id, pd.product_id, oi.product_name_snapshot,"
                        + " oi.size_snapshot, oi.color_snapshot, oi.quantity, oi.unit_price, "
                        + PRODUCT_IMAGE + " AS image_url"
                        + " FROM order_item oi JOIN product_detail pd ON pd.detail_id = oi.detail_id"
                        + " WHERE oi.order_id = ? ORDER BY oi.order_item_id",
                (rs, i) -> {
                    int quantity = rs.getInt("quantity");
                    long unitPrice = rs.getLong("unit_price");
                    return new Line(
                            rs.getInt("order_item_id"),
                            rs.getInt("detail_id"),
                            rs.getObject("product_id", Integer.class),
                            rs.getString("product_name_snapshot"),
                            rs.getString("size_snapshot"),
                            rs.getString("color_snapshot"),
                            quantity,
                            unitPrice,
                            quantity * unitPrice,
                            rs.getString("image_url"));
                },
                orderId);
    }

    // ------------------------------------------------------------------
    // Gửi vận đơn qua đơn vị vận chuyển (GHN)
    // ------------------------------------------------------------------

    /** Thông tin đơn cần để tạo vận đơn. */
    public record ShipInput(
            String orderNumber,
            String name,
            String phone,
            String address,
            String paymentMethod,
            String paymentStatus,
            long totalAmount,
            Integer weightG) {}

    /** Một dòng hàng gửi kèm vận đơn. */
    public record ShipItem(String name, String code, int quantity, long price) {}

    public Optional<ShipInput> findShipInput(int orderId) {
        List<ShipInput> rows =
                db.query(
                        "SELECT o.order_number, o.delivery_name, o.delivery_phone, o.delivery_address,"
                                + " o.payment_method, o.payment_status, o.total_amount, s.package_weight_g"
                                + " FROM orders o" + SHIP_JOIN + " WHERE o.order_id = ?",
                        (rs, i) ->
                                new ShipInput(
                                        rs.getString("order_number"),
                                        rs.getString("delivery_name"),
                                        rs.getString("delivery_phone"),
                                        rs.getString("delivery_address"),
                                        rs.getString("payment_method"),
                                        rs.getString("payment_status"),
                                        rs.getLong("total_amount"),
                                        rs.getObject("package_weight_g", Integer.class)),
                        orderId);
        return rows.stream().findFirst();
    }

    public List<ShipItem> shipItems(int orderId) {
        return db.query(
                """
                SELECT oi.product_name_snapshot, oi.size_snapshot, oi.color_snapshot, oi.detail_id,
                       oi.quantity, oi.unit_price
                FROM order_item oi WHERE oi.order_id = ? ORDER BY oi.order_item_id
                """,
                (rs, i) -> {
                    StringBuilder name = new StringBuilder(rs.getString("product_name_snapshot"));
                    String size = rs.getString("size_snapshot");
                    String color = rs.getString("color_snapshot");
                    if (size != null && !size.isBlank()) name.append(" - ").append(size);
                    if (color != null && !color.isBlank()) name.append(" - ").append(color);
                    return new ShipItem(
                            name.toString(),
                            String.valueOf(rs.getInt("detail_id")),
                            rs.getInt("quantity"),
                            rs.getLong("unit_price"));
                },
                orderId);
    }

    /** Tạo dòng shipment OUTBOUND cho đơn nếu chưa có (mỗi đơn tối đa một chuyến giao đi). */
    void ensureOutbound(int orderId) {
        db.update(
                "INSERT INTO shipment (order_id, direction) SELECT ?, 'OUTBOUND' FROM DUAL"
                        + " WHERE NOT EXISTS (SELECT 1 FROM shipment WHERE order_id = ? AND direction = 'OUTBOUND')",
                orderId,
                orderId);
    }

    /**
     * Lưu vận đơn thật của đơn vị vận chuyển. Đơn vẫn giữ trạng thái {@code from} (Chờ lấy hàng) cho tới
     * khi bên vận chuyển báo đã lấy hàng. Chỉ lưu khi đơn còn ở trạng thái {@code from} và chưa có mã vận
     * đơn, để hai người không cùng gửi một đơn. Trả về false nếu không lưu được.
     *
     * @param carrierFee phí thực trả cho đơn vị vận chuyển (lưu vào shipment.fee)
     */
    public boolean shipWithCarrier(
            int orderId, String from, String carrier, String trackingNumber, long carrierFee, int weightG) {
        ensureOutbound(orderId);
        return db.update(
                        "UPDATE " + SHIPMENT_OF_ORDER
                                + " SET s.carrier = ?, s.tracking_number = ?, s.fee = ?, s.package_weight_g = ?,"
                                + " s.status = 'CREATED', s.created_at = NOW(), s.picked_up_at = NULL, s.updated_at = NOW()"
                                + " WHERE s.order_id = ? AND s.direction = 'OUTBOUND' AND s.tracking_number IS NULL"
                                + " AND o.order_status = ?",
                        carrier,
                        trackingNumber,
                        carrierFee,
                        weightG,
                        orderId,
                        from)
                > 0;
    }

    /** Đơn đã gửi đơn vị vận chuyển, dùng khi nhận cập nhật trạng thái giao từ bên đó. */
    public record Tracked(
            int orderId,
            int userId,
            String orderNumber,
            String orderStatus,
            String shipmentStatus,
            String lastEventId,
            LocalDateTime shipmentUpdatedAt) {}

    private final RowMapper<Tracked> trackedMapper =
            (rs, i) ->
                    new Tracked(
                            rs.getInt("order_id"),
                            rs.getInt("user_id"),
                            rs.getString("order_number"),
                            rs.getString("order_status"),
                            rs.getString("status"),
                            rs.getString("last_event_id"),
                            time(rs, "updated_at"));

    /** Khóa dòng (FOR UPDATE) để hai cập nhật cùng lúc của một vận đơn không ghi đè nhau. */
    public Optional<Tracked> findByTrackingForUpdate(String carrier, String trackingNumber) {
        return db.query(
                        "SELECT o.order_id, o.user_id, o.order_number, o.order_status, s.status, s.last_event_id, s.updated_at"
                                + " FROM " + SHIPMENT_OF_ORDER
                                + " WHERE s.direction = 'OUTBOUND' AND s.carrier = ? AND s.tracking_number = ? FOR UPDATE",
                        trackedMapper,
                        carrier,
                        trackingNumber)
                .stream()
                .findFirst();
    }

    /** Mã vận đơn của các đơn đang giao qua carrier mà trạng thái giao chưa kết thúc. */
    public List<String> activeTrackingNumbers(String carrier) {
        return db.queryForList(
                "SELECT s.tracking_number FROM " + SHIPMENT_OF_ORDER
                        + " WHERE s.direction = 'OUTBOUND' AND s.carrier = ? AND s.tracking_number IS NOT NULL"
                        + " AND o.order_status IN ('AWAITING_PICKUP', 'SHIPPING', 'DELIVERED')"
                        + " AND (s.status IS NULL OR s.status NOT IN ('DELIVERED', 'RETURNED', 'CANCELLED'))"
                        + " ORDER BY s.updated_at",
                String.class,
                carrier);
    }

    /**
     * Ghi trạng thái giao mới. pickedUp / delivered = true thì ghi mốc lấy hàng / giao thành công (chỉ
     * ghi lần đầu).
     */
    public void applyShipmentEvent(
            int orderId,
            String shipmentStatus,
            String eventId,
            LocalDateTime eventTime,
            boolean pickedUp,
            boolean delivered) {
        // eventTime là giờ UTC; truyền LocalDateTime để driver ghi nguyên giá trị, không đổi theo múi giờ máy
        LocalDateTime at = eventTime;
        db.update(
                """
                UPDATE shipment SET status = ?, last_event_id = ?, updated_at = ?,
                       picked_up_at = IF(? AND picked_up_at IS NULL, ?, picked_up_at),
                       delivered_at = IF(? AND delivered_at IS NULL, ?, delivered_at)
                WHERE order_id = ? AND direction = 'OUTBOUND'
                """,
                shipmentStatus,
                eventId,
                at,
                pickedUp,
                at,
                delivered,
                at,
                orderId);
    }

    /** Đơn vị vận chuyển báo đã lấy hàng: AWAITING_PICKUP -> SHIPPING. */
    public boolean markShippingByCarrier(int orderId) {
        return db.update(
                        "UPDATE orders SET order_status = 'SHIPPING' WHERE order_id = ? AND order_status = 'AWAITING_PICKUP'",
                        orderId)
                > 0;
    }

    /**
     * Đơn vị vận chuyển báo đã giao: AWAITING_PICKUP / SHIPPING -> DELIVERED (có thể lỡ sự kiện lấy
     * hàng), đơn COD coi như đã thu tiền.
     */
    public boolean markDeliveredByCarrier(int orderId) {
        return db.update(
                        """
                        UPDATE orders SET order_status = 'DELIVERED',
                               payment_status = IF(payment_method = 'COD', 'PAID', payment_status)
                        WHERE order_id = ? AND order_status IN ('AWAITING_PICKUP', 'SHIPPING')
                        """,
                        orderId)
                > 0;
    }

    /** Đơn vị vận chuyển hủy vận đơn: đơn đang chờ lấy / đang giao chuyển sang CANCELLED. */
    public boolean markCancelledByCarrier(int orderId, String reason) {
        return db.update(
                        """
                        UPDATE orders SET order_status = 'CANCELLED', cancel_reason = ?, cancelled_at = NOW()
                        WHERE order_id = ? AND order_status IN ('AWAITING_PICKUP', 'SHIPPING')
                        """,
                        reason,
                        orderId)
                > 0;
    }

    /** Đơn vị vận chuyển của đơn (null nếu chưa gửi). */
    public Optional<String> carrierOf(int orderId) {
        return db.queryForList(
                        "SELECT carrier FROM shipment WHERE order_id = ? AND direction = 'OUTBOUND'", String.class, orderId)
                .stream()
                .filter(java.util.Objects::nonNull)
                .findFirst();
    }

    // ------------------------------------------------------------------
    // Chuyển trạng thái đơn
    // ------------------------------------------------------------------

    /**
     * Chuyển đơn từ trạng thái {@code from} sang {@code to}, kèm các cột đi theo từng bước. Điều kiện
     * {@code order_status = from} trong WHERE chống hai người cùng đổi một đơn. Trả về false nếu đơn
     * không còn ở trạng thái {@code from}.
     *
     * <p>SHIPPING / DELIVERED ghi thêm vào chuyến giao đi (shipment OUTBOUND) sau khi đổi được trạng thái đơn.
     */
    public boolean transition(
            int orderId, String from, String to, Integer actorId, String reason, String carrier) {
        var set = new StringBuilder("order_status = ?");
        List<Object> args = new ArrayList<>();
        args.add(to);
        switch (to) {
            case "AWAITING_PICKUP" -> {
                set.append(", confirmed_by = ?, confirmed_at = NOW()");
                args.add(actorId);
            }
            case "REJECTED", "CANCELLED", "EXPIRED" -> {
                set.append(", cancel_reason = ?, cancelled_at = NOW()");
                args.add(reason);
            }
            case "DELIVERED" -> set.append(", payment_status = IF(payment_method = 'COD', 'PAID', payment_status)");
            default -> {}
        }
        args.add(orderId);
        args.add(from);
        boolean changed =
                db.update("UPDATE orders SET " + set + " WHERE order_id = ? AND order_status = ?", args.toArray())
                        > 0;
        if (!changed) return false;
        switch (to) {
            case "SHIPPING" -> {
                // SELF = cửa hàng tự giao (không có mã vận đơn); còn lại là đơn vị vận chuyển bên thứ ba
                boolean self = "SELF".equals(carrier);
                ensureOutbound(orderId);
                db.update(
                        "UPDATE " + SHIPMENT_OF_ORDER + " SET s.carrier = ?, s.tracking_number = "
                                + (self ? "NULL" : "CONCAT('TRK-', o.order_number)")
                                + ", s.status = 'IN_TRANSIT', s.created_at = NOW(), s.picked_up_at = NOW(), s.updated_at = NOW()"
                                + " WHERE s.order_id = ? AND s.direction = 'OUTBOUND'",
                        carrier,
                        orderId);
            }
            case "DELIVERED" ->
                    db.update(
                            "UPDATE shipment SET status = 'DELIVERED', delivered_at = NOW(), updated_at = NOW()"
                                    + " WHERE order_id = ? AND direction = 'OUTBOUND'",
                            orderId);
            // Đơn đóng mà chưa trừ kho: trả lại phần hàng đang giữ (order_item.reserved_quantity, vd. đơn Facebook
            // giữ hàng khi chốt) để màn hình Tồn kho / đơn khác bán được. Đơn đã trừ kho thì phần giữ đã về 0.
            case "REJECTED", "CANCELLED", "EXPIRED" ->
                    db.update("UPDATE order_item SET reserved_quantity = 0 WHERE order_id = ?", orderId);
            default -> {}
        }
        return true;
    }

    // ------------------------------------------------------------------
    // Trừ kho khi Owner xác nhận đơn online
    // ------------------------------------------------------------------

    /** Dòng hàng cần xuất kho của một đơn: số lượng và phần đang giữ chỗ cho chính dòng đó. */
    public record StockLine(int orderItemId, int detailId, int quantity, int reserved) {}

    /**
     * Các dòng của đơn chưa trừ kho: đơn đã đánh dấu trừ kho trả về rỗng, dòng đã có thẻ kho "Xuất bán"
     * (vd. đơn Facebook đã trừ khi tạo) cũng bỏ qua, để không trừ hai lần.
     */
    public List<StockLine> unshippedLines(int orderId) {
        return db.query(
                "SELECT oi.order_item_id, oi.detail_id, oi.quantity, oi.reserved_quantity"
                        + " FROM order_item oi JOIN orders o ON o.order_id = oi.order_id"
                        + " WHERE oi.order_id = ? AND o.stock_deducted_at IS NULL"
                        + " AND NOT EXISTS (SELECT 1 FROM stock_adjustment sa"
                        + "   WHERE sa.order_item_id = oi.order_item_id AND sa.movement_type = 'ORDER_OUT')"
                        + " ORDER BY oi.order_item_id",
                (rs, i) ->
                        new StockLine(
                                rs.getInt("order_item_id"),
                                rs.getInt("detail_id"),
                                rs.getInt("quantity"),
                                rs.getInt("reserved_quantity")),
                orderId);
    }

    /** Số đã xuất kho còn chưa nhập lại của từng dòng đơn (để trả lại kho khi cửa hàng hủy đơn chưa giao). */
    public List<StockLine> shippedLines(int orderId) {
        return db.query(
                "SELECT oi.order_item_id, oi.detail_id, -SUM(sa.quantity_change) AS quantity"
                        + " FROM order_item oi JOIN stock_adjustment sa ON sa.order_item_id = oi.order_item_id"
                        + " WHERE oi.order_id = ? AND sa.movement_type IN ('ORDER_OUT','RESTOCK')"
                        + " GROUP BY oi.order_item_id, oi.detail_id HAVING -SUM(sa.quantity_change) > 0"
                        + " ORDER BY oi.order_item_id",
                (rs, i) -> new StockLine(rs.getInt("order_item_id"), rs.getInt("detail_id"), rs.getInt("quantity"), 0),
                orderId);
    }

    /** Đánh dấu đơn đã trừ kho; phần giữ chỗ (nếu có) đã được dùng hết. */
    public void markStockDeducted(int orderId) {
        db.update("UPDATE order_item SET reserved_quantity = 0 WHERE order_id = ?", orderId);
        db.update("UPDATE orders SET stock_deducted_at = NOW() WHERE order_id = ? AND stock_deducted_at IS NULL", orderId);
    }

    // ------------------------------------------------------------------
    // Dòng sản phẩm rút gọn cho danh sách đơn
    // ------------------------------------------------------------------

    private record PreviewRow(int orderId, Preview preview) {}

    /** Các dòng sản phẩm của nhiều đơn trong một truy vấn (hiện ảnh, tên, phân loại trong danh sách đơn). */
    private Map<Integer, List<Preview>> previews(List<Integer> orderIds) {
        Map<Integer, List<Preview>> byOrder = new HashMap<>();
        if (orderIds.isEmpty()) return byOrder;
        String marks = String.join(",", Collections.nCopies(orderIds.size(), "?"));
        List<PreviewRow> rows =
                db.query(
                        "SELECT oi.order_id, oi.detail_id, oi.product_name_snapshot, oi.size_snapshot, oi.color_snapshot,"
                                + " oi.quantity, oi.unit_price, " + PRODUCT_IMAGE + " AS image_url"
                                + " FROM order_item oi JOIN product_detail pd ON pd.detail_id = oi.detail_id"
                                + " WHERE oi.order_id IN (" + marks + ")"
                                + " ORDER BY oi.order_id, oi.order_item_id",
                        (rs, i) ->
                                new PreviewRow(
                                        rs.getInt("order_id"),
                                        new Preview(
                                                rs.getString("product_name_snapshot"),
                                                rs.getString("size_snapshot"),
                                                rs.getString("color_snapshot"),
                                                rs.getInt("quantity"),
                                                rs.getLong("unit_price"),
                                                rs.getString("image_url"),
                                                rs.getInt("detail_id"))),
                        orderIds.toArray());
        for (PreviewRow r : rows) byOrder.computeIfAbsent(r.orderId(), k -> new ArrayList<>()).add(r.preview());
        return byOrder;
    }

    // ------------------------------------------------------------------
    // Việc chạy nền: đơn hết hạn thanh toán, đơn đã giao quá lâu
    // ------------------------------------------------------------------

    /**
     * Đơn online đã thanh toán (PayOS) mà bị hủy / từ chối: chuyển tiền sang "Chờ hoàn tiền" để chủ shop
     * hoàn lại cho khách. Trả về số dòng đổi (0 = đơn chưa thanh toán, không cần hoàn).
     */
    public int markRefundPendingIfPaid(int orderId) {
        return db.update(
                "UPDATE orders SET payment_status = 'REFUND_PENDING'"
                        + " WHERE order_id = ? AND payment_method = 'ONLINE' AND payment_status = 'PAID'"
                        + " AND order_status IN ('CANCELLED', 'REJECTED')",
                orderId);
    }

    /** Chủ shop đã chuyển khoản trả lại khách: "Chờ hoàn tiền" -> "Đã hoàn tiền". */
    public int markRefunded(int orderId) {
        return db.update(
                "UPDATE orders SET payment_status = 'REFUNDED'"
                        + " WHERE order_id = ? AND payment_status = 'REFUND_PENDING'",
                orderId);
    }

    /** Đơn cần xử lý nền: mã, chủ đơn và số đơn để gửi thông báo. */
    public record Due(int orderId, int userId, String orderNumber) {}

    /**
     * Đơn chờ thanh toán đã quá hạn. Đơn cũ chưa được gán payment_expires_at (đặt trước khi có quy tắc
     * giữ 10 phút, hoặc tạo từ bản backend cũ) thì tính hạn = lúc đặt + 10 phút, để không đơn nào bị
     * kẹt ở "Chờ thanh toán" mãi.
     */
    public List<Due> expiredUnpaid() {
        return db.query(
                """
                SELECT order_id, user_id, order_number FROM orders
                WHERE order_type = 'Online' AND order_status = 'AWAITING_PAYMENT'
                  AND COALESCE(payment_expires_at, DATE_ADD(order_date, INTERVAL 10 MINUTE)) < NOW()
                """,
                (rs, i) -> new Due(rs.getInt("order_id"), rs.getInt("user_id"), rs.getString("order_number")));
    }

    /**
     * Đơn Facebook chuyển khoản đã quá hạn mà chưa trả tiền. Chỉ đơn có hạn (payment_expires_at): đơn chốt trước khi
     * có quy tắc này không bị tự hủy.
     */
    public List<Integer> overdueFacebookTransferOrders() {
        return db.query(
                "SELECT order_id FROM orders WHERE order_type = 'Online' AND facebook_psid IS NOT NULL"
                        + " AND order_status = 'PENDING_CONFIRMATION' AND payment_method = 'ONLINE'"
                        + " AND payment_status = 'UNPAID' AND payment_expires_at < NOW()",
                (rs, i) -> rs.getInt("order_id"));
    }

    /** Đơn online đã giao quá {@code days} ngày mà khách chưa xác nhận đã nhận hàng. */
    public List<Due> deliveredLongAgo(int days) {
        return db.query(
                "SELECT o.order_id, o.user_id, o.order_number FROM orders o" + SHIP_JOIN
                        + " WHERE o.order_type = 'Online' AND o.order_status = 'DELIVERED'"
                        + " AND s.delivered_at IS NOT NULL AND s.delivered_at < DATE_SUB(NOW(), INTERVAL ? DAY)",
                (rs, i) -> new Due(rs.getInt("order_id"), rs.getInt("user_id"), rs.getString("order_number")),
                days);
    }

    // ------------------------------------------------------------------
    // Ghi nhận thanh toán online (PayOS)
    // ------------------------------------------------------------------

    /** Đơn đang chờ ghi nhận thanh toán: trạng thái trước khi ghi nhận để biết cần báo gì. */
    public record Payable(int orderId, int userId, String orderNumber, String orderType, String orderStatus, String paymentStatus) {}

    /** Khóa dòng (FOR UPDATE) để webhook và lần kiểm tra trạng thái chạy cùng lúc không báo trùng. */
    public Optional<Payable> findPayableForUpdate(int orderId) {
        return db.query(
                        "SELECT order_id, user_id, order_number, order_type, order_status, payment_status"
                                + " FROM orders WHERE order_id = ? FOR UPDATE",
                        (rs, i) ->
                                new Payable(
                                        rs.getInt("order_id"),
                                        rs.getInt("user_id"),
                                        rs.getString("order_number"),
                                        rs.getString("order_type"),
                                        rs.getString("order_status"),
                                        rs.getString("payment_status")),
                        orderId)
                .stream()
                .findFirst();
    }

    /** Đánh dấu đã thanh toán; đơn đang chờ thanh toán thì chuyển sang chờ xác nhận. */
    public void markOnlinePaid(int orderId) {
        db.update(
                """
                UPDATE orders
                SET payment_status = 'PAID',
                    order_status = CASE WHEN order_status = 'AWAITING_PAYMENT'
                                        THEN 'PENDING_CONFIRMATION' ELSE order_status END
                WHERE order_id = ?
                  -- Đơn đã chờ hoàn / đã hoàn tiền thì không ghi đè lại thành PAID
                  AND payment_status NOT IN ('REFUND_PENDING', 'PARTIALLY_REFUNDED', 'REFUNDED')
                """,
                orderId);
    }

    private static void appendSourceFilter(StringBuilder where, String sourceFilter) {
        if (sourceFilter == null) return;
        where.append(sourceFilter.equals("WEB") ? " AND EXISTS" : " AND NOT EXISTS")
                .append(" (SELECT 1 FROM `user` su WHERE su.user_id = o.user_id AND su.role = 'CUSTOMER')");
    }

    private record StatusCount(String status, long count) {}

    /** Số đơn theo từng trạng thái; customerId = null thì tính mọi đơn của loại đó. */
    public Map<String, Long> countByStatus(Integer customerId, String orderType) {
        return countByStatus(customerId, orderType, null);
    }

    /** PSID Messenger gắn với đơn Facebook (null nếu là đơn web). */
    public String findFacebookPsid(int orderId) {
        List<String> rows =
                db.query(
                        "SELECT facebook_psid FROM orders WHERE order_id = ?",
                        (rs, i) -> rs.getString("facebook_psid"),
                        orderId);
        if (rows.isEmpty()) return null;
        String psid = rows.get(0);
        return psid == null || psid.isBlank() ? null : psid.trim();
    }

    /** Số đơn theo từng trạng thái, có thể lọc thêm theo nguồn (WEB hoặc FACEBOOK). */
    public Map<String, Long> countByStatus(Integer customerId, String orderType, String sourceFilter) {
        var sql = new StringBuilder("SELECT o.order_status, COUNT(*) AS n FROM orders o WHERE o.order_type = ?");
        List<Object> args = new ArrayList<>();
        args.add(orderType);
        if (customerId != null) {
            sql.append(" AND o.user_id = ?");
            args.add(customerId);
        }
        appendSourceFilter(sql, sourceFilter);
        sql.append(" GROUP BY o.order_status");
        Map<String, Long> out = new HashMap<>();
        for (StatusCount c :
                db.query(
                        sql.toString(),
                        (rs, i) -> new StatusCount(rs.getString("order_status"), rs.getLong("n")),
                        args.toArray())) {
            out.put(c.status(), c.count());
        }
        return out;
    }
}
