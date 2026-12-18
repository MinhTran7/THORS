package com.thors.module.returns.repository;

import com.thors.module.returns.dto.ReturnRequestResponse;
import com.thors.module.returns.dto.ReturnableOrderResponse;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Repository;

import java.math.BigDecimal;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Schema v4 (thors_v4): return_request chỉ còn order_id, reason, status, created_by, processed_by...;
 * tên / SĐT / tài khoản khách lấy theo đơn: orders.delivery_name / delivery_phone, tài khoản nhận hoàn ở
 * payment.refund_* (lần thanh toán thành công gần nhất, dùng chung với hủy đơn); vận chuyển hàng trả ở
 * shipment (direction = 'RETURN'); ảnh bằng chứng / biên lai ở media (RETURN_EVIDENCE / RETURN_RECEIPT);
 * vai trò ở user.role (bỏ bảng role); đơn tại quầy dùng mã đơn làm số hóa đơn (bỏ bảng invoice).
 */
@Repository
public class ReturnRepository {

    /**
     * Mã ngắn ngân hàng (frontend Trả hàng dùng, vd "MB") <-> mã BIN (payment.refund_bank_bin, trang Đơn hàng dùng,
     * vd "970422"). DB thống nhất lưu BIN; API Trả hàng vẫn trả mã ngắn như cũ. Cùng danh sách với VIETNAMESE_BANKS
     * ở frontend/src/utils/vietqr.js (thêm ngân hàng thì thêm cả hai nơi).
     */
    private static final Map<String, String> BANK_CODE_TO_BIN = Map.ofEntries(
            Map.entry("MB", "970422"), Map.entry("VCB", "970436"), Map.entry("TCB", "970407"),
            Map.entry("ICB", "970415"), Map.entry("BIDV", "970418"), Map.entry("ACB", "970416"),
            Map.entry("VPB", "970432"), Map.entry("TPB", "970423"), Map.entry("STB", "970403"),
            Map.entry("VIB", "970441"), Map.entry("HDB", "970437"), Map.entry("OCB", "970448"),
            Map.entry("VBA", "970405"), Map.entry("MSB", "970426"), Map.entry("SHB", "970443"),
            Map.entry("LPB", "970449"));

    /** Mã ngắn -> BIN để lưu; đã là BIN hoặc mã lạ thì giữ nguyên. */
    static String toBankBin(String bankCode) {
        if (bankCode == null) return null;
        String code = bankCode.trim();
        return BANK_CODE_TO_BIN.getOrDefault(code.toUpperCase(), code);
    }

    /** BIN đọc từ DB -> mã ngắn cho frontend Trả hàng; không có trong danh sách thì trả nguyên giá trị. */
    static String toBankCode(String bankBin) {
        if (bankBin == null) return null;
        String bin = bankBin.trim();
        return BANK_CODE_TO_BIN.entrySet().stream()
                .filter(e -> e.getValue().equals(bin))
                .map(Map.Entry::getKey)
                .findFirst()
                .orElse(bin);
    }

    /** Chuyến gửi hàng trả của phiếu (rs) và chuyến giao đi của đơn (os). */
    private static final String SHIPMENT_JOINS = """
            LEFT JOIN shipment rs ON rs.return_request_id = rr.return_request_id AND rs.direction = 'RETURN'
            LEFT JOIN shipment os ON os.order_id = o.order_id AND os.direction = 'OUTBOUND'
            """;

    /** Lần thanh toán thành công gần nhất của đơn (rp): nơi lưu tài khoản nhận tiền hoàn. */
    private static final String REFUND_PAYMENT_JOIN = """
            LEFT JOIN payment rp ON rp.payment_id = (SELECT p.payment_id FROM payment p
                WHERE p.order_id = o.order_id AND p.payment_status = 'SUCCESS' ORDER BY p.paid_at DESC, p.payment_id DESC LIMIT 1)
            """;

    /** Các cột của phiếu trả hàng lấy từ bảng khác (giữ nguyên tên cột cũ để phần đọc kết quả không đổi). */
    private static final String RETURN_COLUMNS = """
                rr.return_request_id,
                rr.order_id,
                o.order_number,
                o.user_id,
                o.delivery_name AS customer_name,
                o.delivery_phone AS customer_phone,
                rr.reason,
                rr.status,
                rr.request_type,
                rr.requested_at,
                rr.processed_at,
                rr.created_by,
                cu.full_name AS created_by_name,
                rr.processed_by,
                pu.full_name AS processed_by_name,
                rp.refund_bank_bin AS bank_code,
                rp.refund_account_number AS bank_account_number,
                rp.refund_account_name AS bank_account_name,
                -- Phí ship hàng trả shop hoàn cho khách: chỉ khi shop chịu phí (shipment chỉ có một cột fee)
                CASE WHEN rs.fee_payer = 'SHOP' THEN COALESCE(rs.fee, 0) ELSE 0 END AS return_shipping_fee,
                COALESCE(rs.fee_payer, 'CUSTOMER') AS return_shipping_payer,
                rs.tracking_number AS return_tracking_code,
                (SELECT GROUP_CONCAT(m.url ORDER BY m.media_id SEPARATOR ',') FROM media m
                   WHERE m.owner_type = 'RETURN_EVIDENCE' AND m.owner_id = rr.return_request_id AND m.deleted_at IS NULL) AS evidence_urls,
                rs.fee AS customer_shipping_fee,
                (SELECT m.url FROM media m WHERE m.owner_type = 'RETURN_RECEIPT' AND m.owner_id = rr.return_request_id
                   AND m.deleted_at IS NULL ORDER BY m.media_id DESC LIMIT 1) AS shipping_receipt_url,
                (SELECT ou.user_id FROM `user` ou WHERE ou.user_id = o.user_id AND ou.role = 'CUSTOMER') AS order_user_id,
                -- Đơn Facebook: đơn online không do tài khoản Khách hàng đặt (phí ship thỏa thuận qua Messenger)
                (o.order_type <> 'In-Store' AND NOT EXISTS (
                    SELECT 1 FROM `user` su WHERE su.user_id = o.user_id AND su.role = 'CUSTOMER')) AS facebook_order,
                os.fee_payer AS order_shipping_payer,
                (SELECT al.new_value FROM audit_log al WHERE al.entity_affected = 'return_request' AND al.entity_id = rr.return_request_id
                   AND al.action_type = 'RETURN_REJECTED' ORDER BY al.performed_at DESC, al.log_id DESC LIMIT 1) AS reject_reason,
                COALESCE((SELECT SUM(rri.refund_amount) FROM return_request_item rri WHERE rri.return_request_id = rr.return_request_id), 0) AS total_refund_amount
            """;

    private static final String RETURN_FROM = """
            FROM return_request rr
            JOIN orders o ON rr.order_id = o.order_id
            LEFT JOIN user cu ON rr.created_by = cu.user_id
            LEFT JOIN user pu ON rr.processed_by = pu.user_id
            """ + SHIPMENT_JOINS + REFUND_PAYMENT_JOIN;

    /** Tìm theo mã đơn, tên / SĐT người nhận của đơn, hoặc số phiếu (5 tham số). */
    private static final String SEARCH_SQL =
            " AND (o.order_number LIKE ? OR o.delivery_name LIKE ? OR o.delivery_phone LIKE ? OR rr.return_request_id = ?) ";

    private final JdbcTemplate jdbcTemplate;

    public ReturnRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    // ==========================================
    // ORDER LOOKUP
    // ==========================================

    /** Khách xác nhận đã nhận hàng: "Đã giao" => "Hoàn tất". Trả về false nếu đơn không còn ở "Đã giao". */
    public boolean markOrderReceived(int orderId) {
        return jdbcTemplate.update(
                "UPDATE orders SET order_status = 'COMPLETED' WHERE order_id = ? AND order_status = 'DELIVERED'",
                orderId) > 0;
    }

    // Lần thanh toán thành công gần nhất của đơn: tài khoản nhận hoàn lưu trên dòng này (cùng chỗ chủ shop nhập ở chi tiết đơn)
    private static final String LATEST_PAID_PAYMENT =
            "SELECT payment_id FROM payment WHERE order_id = ? AND payment_status = 'SUCCESS'"
                    + " ORDER BY paid_at DESC, payment_id DESC LIMIT 1";

    /** Tài khoản nhận hoàn đã lưu của đơn: [bin, số TK, tên]; chưa có thì rỗng. */
    public Optional<String[]> findRefundAccount(int orderId) {
        return jdbcTemplate.query(
                "SELECT p.refund_bank_bin, p.refund_account_number, p.refund_account_name FROM payment p"
                        + " JOIN (" + LATEST_PAID_PAYMENT + ") x ON x.payment_id = p.payment_id",
                (rs, i) -> new String[] {rs.getString(1), rs.getString(2), rs.getString(3)},
                orderId).stream()
                .filter(a -> a[1] != null && !a[1].isBlank())
                .findFirst();
    }

    /** Khách tự khai tài khoản nhận hoàn (trang tra cứu đơn): ghi vào lần thanh toán thành công gần nhất. */
    public boolean saveTrackingRefundAccount(int orderId, String bankBin, String accountNumber, String accountName) {
        return jdbcTemplate.update(
                        "UPDATE payment p JOIN (" + LATEST_PAID_PAYMENT + ") x ON x.payment_id = p.payment_id"
                                + " SET p.refund_bank_bin = ?, p.refund_account_number = ?, p.refund_account_name = ?",
                        orderId,
                        bankBin,
                        accountNumber,
                        accountName)
                > 0;
    }

    public Optional<ReturnableOrderResponse> findOrderByNumber(String orderNumber) {
        String sql = """
            SELECT 
                o.order_id,
                o.user_id,
                -- Đơn tại quầy: v4 bỏ bảng invoice, mã đơn chính là số hóa đơn in cho khách
                o.order_number,
                o.order_status,
                o.payment_status,
                o.delivery_name,
                o.delivery_phone,
                o.delivery_address,
                s.carrier AS shipping_carrier,
                s.tracking_number,
                s.status AS shipment_status,
                o.order_date,
                o.total_amount,
                s.delivered_at AS shipment_delivered_at,
                -- Đơn Facebook: đơn online không do tài khoản Khách hàng đặt (giống bộ lọc nguồn ở trang Đơn hàng)
                (o.order_type <> 'In-Store' AND NOT EXISTS (
                    SELECT 1 FROM `user` su
                    WHERE su.user_id = o.user_id AND su.role = 'CUSTOMER')) AS facebook_order
            FROM orders o
            LEFT JOIN shipment s ON s.order_id = o.order_id AND s.direction = 'OUTBOUND'
            WHERE o.order_number = ?
            """;

        try {
            ReturnableOrderResponse order = jdbcTemplate.queryForObject(
                sql,
                (rs, rowNum) -> {
                    ReturnableOrderResponse res = new ReturnableOrderResponse();
                    res.setOrderId(rs.getInt("order_id"));
                    int uId = rs.getInt("user_id");
                    res.setUserId(rs.wasNull() ? null : uId);
                    res.setOrderNumber(rs.getString("order_number"));
                    res.setOrderStatus(rs.getString("order_status"));
                    res.setPaymentStatus(rs.getString("payment_status"));
                    res.setCustomerName(rs.getString("delivery_name"));
                    res.setCustomerPhone(rs.getString("delivery_phone"));
                    res.setDeliveryAddress(rs.getString("delivery_address"));
                    res.setShippingCarrier(rs.getString("shipping_carrier"));
                    res.setTrackingNumber(rs.getString("tracking_number"));
                    res.setShipmentStatus(rs.getString("shipment_status"));
                    Timestamp ts = rs.getTimestamp("order_date");
                    res.setOrderDate(ts != null ? ts.toLocalDateTime() : null);
                    res.setTotalAmount(rs.getBigDecimal("total_amount"));
                    // Giữ nguyên giờ UTC trong DB (getTimestamp().toLocalDateTime() đổi sang giờ máy, lệch 7 tiếng)
                    res.setDeliveredAt(rs.getObject("shipment_delivered_at", java.time.LocalDateTime.class));
                    res.setFacebookOrder(rs.getBoolean("facebook_order"));
                    return res;
                },
                orderNumber
            );

            if (order != null) {
                order.setItems(findOrderItemsWithReturnedStats(order.getOrderId()));

                // Tìm yêu cầu đổi trả gần nhất nếu có
                String retSql = """
                    SELECT return_request_id, status, reason, requested_at 
                    FROM return_request 
                    WHERE order_id = ? 
                    ORDER BY return_request_id DESC LIMIT 1
                    """;
                try {
                    // RowCallbackHandler: Spring đã đặt con trỏ vào từng dòng, KHÔNG gọi rrs.next() (trước đây gọi next()
                    // nên bỏ qua dòng đầu -> đơn chỉ có 1 phiếu thì trang tra cứu không thấy phiếu trả hàng)
                    jdbcTemplate.query(retSql, rrs -> {
                        order.setActiveReturnId(rrs.getInt("return_request_id"));
                        order.setActiveReturnStatus(rrs.getString("status"));
                        order.setActiveReturnReason(rrs.getString("reason"));
                        Timestamp rts = rrs.getTimestamp("requested_at");
                        order.setActiveReturnCreatedAt(rts != null ? rts.toLocalDateTime() : null);
                    }, order.getOrderId());
                } catch (Exception ignored) {}
            }

            return Optional.ofNullable(order);
        } catch (EmptyResultDataAccessException e) {
            return Optional.empty();
        }
    }

    public List<ReturnableOrderResponse.OrderItemDetail> findOrderItemsWithReturnedStats(int orderId) {
        String sql = """
            SELECT 
                oi.order_item_id,
                oi.detail_id,
                oi.product_name_snapshot,
                oi.size_snapshot,
                oi.color_snapshot,
                oi.quantity,
                oi.unit_price,
                COALESCE(SUM(CASE WHEN rr.status != 'REJECTED' THEN rri.quantity_returned ELSE 0 END), 0) AS returned_so_far
            FROM order_item oi
            LEFT JOIN return_request_item rri 
                ON oi.order_item_id = rri.order_item_id
            LEFT JOIN return_request rr 
                ON rri.return_request_id = rr.return_request_id
            WHERE oi.order_id = ?
            GROUP BY 
                oi.order_item_id,
                oi.detail_id,
                oi.product_name_snapshot,
                oi.size_snapshot,
                oi.color_snapshot,
                oi.quantity,
                oi.unit_price
            """;

        return jdbcTemplate.query(
            sql,
            (rs, rowNum) -> {
                ReturnableOrderResponse.OrderItemDetail item = new ReturnableOrderResponse.OrderItemDetail();
                item.setOrderItemId(rs.getInt("order_item_id"));
                item.setDetailId(rs.getInt("detail_id"));
                item.setProductName(rs.getString("product_name_snapshot"));
                item.setSize(rs.getString("size_snapshot"));
                item.setColor(rs.getString("color_snapshot"));
                int purchased = rs.getInt("quantity");
                int returned = rs.getInt("returned_so_far");
                item.setQuantityPurchased(purchased);
                item.setQuantityReturnedSoFar(returned);
                item.setQuantityReturnable(Math.max(0, purchased - returned));
                item.setUnitPrice(rs.getBigDecimal("unit_price"));
                return item;
            },
            orderId
        );
    }

    // ==========================================
    // INSERT RETURN REQUEST
    // ==========================================

    public int insertReturnRequest(
        int orderId,
        Integer userId,
        String reason,
        String status,
        LocalDateTime requestedAt,
        int createdBy,
        String requestType,
        String customerName,
        String customerPhone
    ) {
        return insertReturnRequest(
            orderId, userId, reason, status, requestedAt, createdBy, requestType,
            customerName, customerPhone, null, null, null, BigDecimal.ZERO, "CUSTOMER", null, null
        );
    }

    public int insertReturnRequest(
        int orderId,
        Integer userId,
        String reason,
        String status,
        LocalDateTime requestedAt,
        int createdBy,
        String requestType,
        String customerName,
        String customerPhone,
        String bankCode,
        String bankAccountNumber,
        String bankAccountName,
        BigDecimal returnShippingFee,
        String returnShippingPayer,
        String returnTrackingCode,
        String evidenceUrls
    ) {
        // v4: userId không lưu (khách = orders.user_id); các thông tin còn lại ghi sang đơn / payment / shipment / media
        String sql = """
            INSERT INTO return_request (
                order_id,
                reason,
                status,
                requested_at,
                created_by,
                request_type
            ) VALUES (?, ?, ?, ?, ?, ?)
            """;

        KeyHolder keyHolder = new GeneratedKeyHolder();

        jdbcTemplate.update(connection -> {
            PreparedStatement ps = connection.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS);
            ps.setInt(1, orderId);
            ps.setString(2, reason);
            ps.setString(3, status);
            ps.setTimestamp(4, Timestamp.valueOf(requestedAt != null ? requestedAt : LocalDateTime.now()));
            ps.setInt(5, createdBy);
            ps.setString(6, requestType != null ? requestType : "RETURN");
            return ps;
        }, keyHolder);

        Number key = keyHolder.getKey();
        int returnRequestId = key != null ? key.intValue() : 0;
        if (returnRequestId == 0) return 0;

        // Tên / SĐT khách theo đơn; đơn tại quầy (khách vãng lai) chưa có thì ghi thông tin nhân viên nhập vào đơn
        jdbcTemplate.update(
                // LEFT(...): vừa độ dài cột của orders (delivery_name 100, delivery_phone 15 ký tự)
                "UPDATE orders SET delivery_name = COALESCE(NULLIF(delivery_name, ''), LEFT(?, 100)),"
                        + " delivery_phone = COALESCE(NULLIF(delivery_phone, ''), LEFT(?, 15)) WHERE order_id = ?",
                customerName, customerPhone, orderId);
        if (bankAccountNumber != null && !bankAccountNumber.isBlank()) {
            saveRefundAccount(orderId, bankCode, bankAccountNumber, bankAccountName);
        }
        boolean shopPays = "SHOP".equalsIgnoreCase(returnShippingPayer);
        boolean hasFee = returnShippingFee != null && returnShippingFee.signum() > 0;
        if (shopPays || hasFee || (returnTrackingCode != null && !returnTrackingCode.isBlank())) {
            updateReturnOnlineInfo(returnRequestId, hasFee ? returnShippingFee : null,
                    returnShippingPayer, returnTrackingCode);
        }
        if (evidenceUrls != null) {
            for (String url : evidenceUrls.split(",")) {
                if (!url.isBlank()) insertMedia("RETURN_EVIDENCE", returnRequestId, url.trim());
            }
        }
        return returnRequestId;
    }

    /** Thêm một ảnh vào bảng media (ảnh bằng chứng / biên lai của phiếu trả hàng). */
    private void insertMedia(String ownerType, int ownerId, String url) {
        jdbcTemplate.update("INSERT INTO media (owner_type, owner_id, url) VALUES (?, ?, ?)", ownerType, ownerId, url);
    }

    /** Tạo dòng shipment RETURN cho phiếu nếu chưa có (mỗi phiếu tối đa một chuyến gửi hàng trả). */
    private void ensureReturnShipment(int returnRequestId) {
        jdbcTemplate.update(
                "INSERT INTO shipment (order_id, return_request_id, direction)"
                        + " SELECT rr.order_id, rr.return_request_id, 'RETURN' FROM return_request rr WHERE rr.return_request_id = ?"
                        + " AND NOT EXISTS (SELECT 1 FROM shipment s WHERE s.return_request_id = ? AND s.direction = 'RETURN')",
                returnRequestId, returnRequestId);
    }

    /**
     * Lưu tài khoản nhận tiền hoàn vào lần thanh toán thành công gần nhất của đơn (như OrderRepository.saveRefundAccount).
     * Đơn COD đã thu tiền khi giao nhưng chưa có dòng payment thì ghi một lần thanh toán tiền mặt (provider NULL)
     * bằng tổng đơn trước, để có chỗ lưu tài khoản và số tiền đã hoàn.
     */
    private void saveRefundAccount(int orderId, String bankCode, String accountNumber, String accountName) {
        jdbcTemplate.update(
                "INSERT INTO payment (order_id, payment_status, amount, paid_at)"
                        + " SELECT order_id, 'SUCCESS', total_amount, NOW() FROM orders"
                        + " WHERE order_id = ? AND total_amount > 0"
                        + " AND payment_status IN ('PAID', 'REFUND_PENDING', 'PARTIALLY_REFUNDED', 'REFUNDED')"
                        + " AND NOT EXISTS (SELECT 1 FROM payment WHERE order_id = ? AND payment_status = 'SUCCESS')",
                orderId, orderId);
        jdbcTemplate.update(
                "UPDATE payment p JOIN (SELECT payment_id FROM payment WHERE order_id = ? AND payment_status = 'SUCCESS'"
                        + " ORDER BY paid_at DESC, payment_id DESC LIMIT 1) x ON x.payment_id = p.payment_id"
                        + " SET p.refund_bank_bin = ?, p.refund_account_number = ?, p.refund_account_name = ?",
                orderId, toBankBin(bankCode), accountNumber, accountName);
    }

    public int insertReturnRequestItem(
        int returnRequestId,
        int orderItemId,
        int quantityReturned,
        String itemReason,
        int quantityReceived,
        int quantityRestocked,
        BigDecimal refundAmount
    ) {
        String sql = """
            INSERT INTO return_request_item (
                return_request_id,
                order_item_id,
                quantity_returned,
                item_reason,
                quantity_received,
                quantity_restocked,
                refund_amount
            ) VALUES (?, ?, ?, ?, ?, ?, ?)
            """;

        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbcTemplate.update(con -> {
            PreparedStatement ps = con.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS);
            ps.setInt(1, returnRequestId);
            ps.setInt(2, orderItemId);
            ps.setInt(3, quantityReturned);
            ps.setString(4, itemReason);
            ps.setInt(5, quantityReceived);
            ps.setInt(6, quantityRestocked);
            ps.setBigDecimal(7, refundAmount != null ? refundAmount : BigDecimal.ZERO);
            return ps;
        }, keyHolder);

        Number key = keyHolder.getKey();
        return key != null ? key.intValue() : 0;
    }

    // ==========================================
    // QUERY RETURN REQUESTS
    // ==========================================

    public List<ReturnRequestResponse> findReturnRequests(String status, String search, int offset, int limit) {
        return findReturnRequests(status, search, null, null, null, offset, limit);
    }

    /**
     * Danh sách phiếu đổi trả có lọc. channel: IN_STORE (tại quầy), WEB (khách tự đặt trên website), FACEBOOK
     * (đơn nhân viên tạo qua Messenger); null = tất cả. dateFrom / dateTo: ngày gửi yêu cầu, gồm cả hai đầu.
     */
    public List<ReturnRequestResponse> findReturnRequests(String status, String search, String channel,
                                                          LocalDate dateFrom, LocalDate dateTo, int offset, int limit) {
        StringBuilder sql = new StringBuilder("            SELECT \n" + RETURN_COLUMNS + RETURN_FROM + """
            WHERE 1=1
            """);

        List<Object> params = new ArrayList<>();

        if (status != null && !status.isBlank() && !"ALL".equalsIgnoreCase(status)) {
            sql.append(" AND rr.status = ? ");
            params.add(status.toUpperCase());
        }

        if (search != null && !search.isBlank()) {
            sql.append(SEARCH_SQL);
            String searchPattern = "%" + search.trim() + "%";
            params.add(searchPattern);
            params.add(searchPattern);
            params.add(searchPattern);
            try {
                params.add(Integer.parseInt(search.trim()));
            } catch (NumberFormatException e) {
                params.add(-1);
            }
        }
        appendChannelAndDate(sql, params, channel, dateFrom, dateTo);

        sql.append(" ORDER BY rr.requested_at DESC LIMIT ? OFFSET ? ");
        params.add(limit);
        params.add(offset);

        List<ReturnRequestResponse> list = jdbcTemplate.query(sql.toString(), (rs, rowNum) -> {
            ReturnRequestResponse res = new ReturnRequestResponse();
            res.setReturnRequestId(rs.getInt("return_request_id"));
            res.setOrderId(rs.getInt("order_id"));
            res.setOrderNumber(rs.getString("order_number"));
            int uId = rs.getInt("user_id");
            res.setUserId(rs.wasNull() ? null : uId);
            res.setCustomerName(rs.getString("customer_name"));
            res.setCustomerPhone(rs.getString("customer_phone"));
            res.setReason(rs.getString("reason"));
            res.setStatus(rs.getString("status"));
            res.setRequestType(rs.getString("request_type"));

            Timestamp reqTs = rs.getTimestamp("requested_at");
            res.setRequestedAt(reqTs != null ? reqTs.toLocalDateTime() : null);

            Timestamp procTs = rs.getTimestamp("processed_at");
            res.setProcessedAt(procTs != null ? procTs.toLocalDateTime() : null);

            res.setCreatedBy(rs.getInt("created_by"));
            res.setCreatedByName(rs.getString("created_by_name"));

            int procBy = rs.getInt("processed_by");
            res.setProcessedBy(rs.wasNull() ? null : procBy);
            res.setProcessedByName(rs.getString("processed_by_name"));

            res.setTotalRefundAmount(rs.getBigDecimal("total_refund_amount"));
            res.setBankCode(toBankCode(rs.getString("bank_code")));
            res.setBankAccountNumber(rs.getString("bank_account_number"));
            res.setBankAccountName(rs.getString("bank_account_name"));
            res.setReturnShippingFee(rs.getBigDecimal("return_shipping_fee"));
            res.setReturnShippingPayer(rs.getString("return_shipping_payer"));
            res.setReturnTrackingCode(rs.getString("return_tracking_code"));
            res.setEvidenceUrls(rs.getString("evidence_urls"));
            res.setCustomerShippingFee(rs.getBigDecimal("customer_shipping_fee"));
            res.setShippingReceiptUrl(rs.getString("shipping_receipt_url"));
            res.setFacebookOrder(rs.getBoolean("facebook_order"));
            res.setOrderShippingPayer(rs.getString("order_shipping_payer"));
            res.setRejectReason(rs.getString("reject_reason"));
            rs.getInt("order_user_id");
            res.setOrderHasAccount(!rs.wasNull());
            return res;
        }, params.toArray());

        for (ReturnRequestResponse item : list) {
            item.setItems(findItemsByReturnRequestId(item.getReturnRequestId()));
        }

        return list;
    }

    public int countReturnRequests(String status, String search) {
        return countReturnRequests(status, search, null, null, null);
    }

    public int countReturnRequests(String status, String search, String channel, LocalDate dateFrom, LocalDate dateTo) {
        StringBuilder sql = new StringBuilder("""
            SELECT COUNT(*)
            FROM return_request rr
            JOIN orders o ON rr.order_id = o.order_id
            WHERE 1=1
            """);

        List<Object> params = new ArrayList<>();

        if (status != null && !status.isBlank() && !"ALL".equalsIgnoreCase(status)) {
            sql.append(" AND rr.status = ? ");
            params.add(status.toUpperCase());
        }

        if (search != null && !search.isBlank()) {
            sql.append(SEARCH_SQL);
            String searchPattern = "%" + search.trim() + "%";
            params.add(searchPattern);
            params.add(searchPattern);
            params.add(searchPattern);
            try {
                params.add(Integer.parseInt(search.trim()));
            } catch (NumberFormatException e) {
                params.add(-1);
            }
        }
        appendChannelAndDate(sql, params, channel, dateFrom, dateTo);

        Integer count = jdbcTemplate.queryForObject(sql.toString(), Integer.class, params.toArray());
        return count != null ? count : 0;
    }

    /**
     * Lọc theo kênh bán và ngày gửi yêu cầu (dùng chung cho danh sách và đếm).
     * Bảng orders không lưu nguồn web / Facebook nên suy như trang Đơn hàng: đơn online do khách tự đặt thì
     * user_id là tài khoản CUSTOMER, đơn Facebook do nhân viên tạo thì không.
     * requested_at được ghi bằng Timestamp.valueOf(LocalDateTime.now()) nên so sánh cũng truyền Timestamp
     * theo cùng cách (0h ngày đầu đến trước 0h ngày sau ngày cuối) để khớp múi giờ.
     */
    private static void appendChannelAndDate(StringBuilder sql, List<Object> params, String channel,
                                             LocalDate dateFrom, LocalDate dateTo) {
        if ("IN_STORE".equalsIgnoreCase(channel)) {
            sql.append(" AND o.order_type = 'In-Store' ");
        } else if ("WEB".equalsIgnoreCase(channel) || "FACEBOOK".equalsIgnoreCase(channel)) {
            sql.append(" AND o.order_type <> 'In-Store' AND ")
                    .append("WEB".equalsIgnoreCase(channel) ? "EXISTS" : "NOT EXISTS")
                    .append(" (SELECT 1 FROM `user` su")
                    .append(" WHERE su.user_id = o.user_id AND su.role = 'CUSTOMER') ");
        }
        if (dateFrom != null) {
            sql.append(" AND rr.requested_at >= ? ");
            params.add(Timestamp.valueOf(dateFrom.atStartOfDay()));
        }
        if (dateTo != null) {
            sql.append(" AND rr.requested_at < ? ");
            params.add(Timestamp.valueOf(dateTo.plusDays(1).atStartOfDay()));
        }
    }

    public Optional<ReturnRequestResponse> findReturnRequestById(int returnRequestId) {
        String sql = "            SELECT \n" + RETURN_COLUMNS + RETURN_FROM + """
            WHERE rr.return_request_id = ?
            """;

        try {
            ReturnRequestResponse res = jdbcTemplate.queryForObject(sql, (rs, rowNum) -> {
                ReturnRequestResponse r = new ReturnRequestResponse();
                r.setReturnRequestId(rs.getInt("return_request_id"));
                r.setOrderId(rs.getInt("order_id"));
                r.setOrderNumber(rs.getString("order_number"));
                int uId = rs.getInt("user_id");
                r.setUserId(rs.wasNull() ? null : uId);
                r.setCustomerName(rs.getString("customer_name"));
                r.setCustomerPhone(rs.getString("customer_phone"));
                r.setReason(rs.getString("reason"));
                r.setStatus(rs.getString("status"));
                r.setRequestType(rs.getString("request_type"));

                Timestamp reqTs = rs.getTimestamp("requested_at");
                r.setRequestedAt(reqTs != null ? reqTs.toLocalDateTime() : null);

                Timestamp procTs = rs.getTimestamp("processed_at");
                r.setProcessedAt(procTs != null ? procTs.toLocalDateTime() : null);

                r.setCreatedBy(rs.getInt("created_by"));
                r.setCreatedByName(rs.getString("created_by_name"));

                int procBy = rs.getInt("processed_by");
                r.setProcessedBy(rs.wasNull() ? null : procBy);
                r.setProcessedByName(rs.getString("processed_by_name"));

                r.setTotalRefundAmount(rs.getBigDecimal("total_refund_amount"));
                r.setBankCode(toBankCode(rs.getString("bank_code")));
                r.setBankAccountNumber(rs.getString("bank_account_number"));
                r.setBankAccountName(rs.getString("bank_account_name"));
                r.setReturnShippingFee(rs.getBigDecimal("return_shipping_fee"));
                r.setReturnShippingPayer(rs.getString("return_shipping_payer"));
                r.setReturnTrackingCode(rs.getString("return_tracking_code"));
                r.setEvidenceUrls(rs.getString("evidence_urls"));
                r.setCustomerShippingFee(rs.getBigDecimal("customer_shipping_fee"));
                r.setShippingReceiptUrl(rs.getString("shipping_receipt_url"));
                r.setFacebookOrder(rs.getBoolean("facebook_order"));
                r.setOrderShippingPayer(rs.getString("order_shipping_payer"));
                r.setRejectReason(rs.getString("reject_reason"));
                rs.getInt("order_user_id");
                r.setOrderHasAccount(!rs.wasNull());
                return r;
            }, returnRequestId);

            if (res != null) {
                res.setItems(findItemsByReturnRequestId(returnRequestId));
            }

            return Optional.ofNullable(res);
        } catch (EmptyResultDataAccessException e) {
            return Optional.empty();
        }
    }

    public List<ReturnRequestResponse.ItemDetail> findItemsByReturnRequestId(int returnRequestId) {
        String sql = """
            SELECT 
                rri.return_request_item_id,
                rri.order_item_id,
                oi.detail_id,
                oi.product_name_snapshot,
                oi.size_snapshot,
                oi.color_snapshot,
                oi.unit_price,
                oi.quantity AS quantity_purchased,
                rri.quantity_returned,
                rri.item_reason,
                rri.quantity_received,
                rri.quantity_restocked,
                rri.refund_amount
            FROM return_request_item rri
            JOIN order_item oi ON rri.order_item_id = oi.order_item_id
            WHERE rri.return_request_id = ?
            """;

        return jdbcTemplate.query(sql, (rs, rowNum) -> {
            ReturnRequestResponse.ItemDetail item = new ReturnRequestResponse.ItemDetail();
            item.setReturnRequestItemId(rs.getInt("return_request_item_id"));
            item.setOrderItemId(rs.getInt("order_item_id"));
            item.setDetailId(rs.getInt("detail_id"));
            item.setProductName(rs.getString("product_name_snapshot"));
            item.setSize(rs.getString("size_snapshot"));
            item.setColor(rs.getString("color_snapshot"));
            item.setUnitPrice(rs.getBigDecimal("unit_price"));
            item.setQuantityPurchased(rs.getInt("quantity_purchased"));
            item.setQuantityReturned(rs.getInt("quantity_returned"));
            item.setItemReason(rs.getString("item_reason"));
            item.setQuantityReceived(rs.getInt("quantity_received"));
            item.setQuantityRestocked(rs.getInt("quantity_restocked"));
            item.setRefundAmount(rs.getBigDecimal("refund_amount"));
            return item;
        }, returnRequestId);
    }

    // ==========================================
    // STATUS & RESTOCK UPDATES
    // ==========================================

    public void updateReturnRequestStatus(int returnRequestId, String status, Integer processedBy, LocalDateTime processedAt) {
        String sql = """
            UPDATE return_request
            SET status = ?,
                processed_by = ?,
                processed_at = ?
            WHERE return_request_id = ?
            """;

        jdbcTemplate.update(
            sql,
            status,
            processedBy,
            processedAt != null ? Timestamp.valueOf(processedAt) : Timestamp.valueOf(LocalDateTime.now()),
            returnRequestId
        );
    }

    public void updateReturnOnlineInfo(
        int returnRequestId,
        BigDecimal returnShippingFee,
        String returnShippingPayer,
        String returnTrackingCode
    ) {
        // v4: phí / bên chịu phí / mã vận đơn hàng trả nằm ở shipment RETURN của phiếu
        ensureReturnShipment(returnRequestId);
        String sql = """
            UPDATE shipment
            SET fee = COALESCE(?, fee),
                fee_payer = COALESCE(?, fee_payer),
                tracking_number = COALESCE(?, tracking_number)
            WHERE return_request_id = ? AND direction = 'RETURN'
            """;
        jdbcTemplate.update(
            sql,
            returnShippingFee,
            returnShippingPayer,
            returnTrackingCode,
            returnRequestId
        );
    }

    public void updateReturnRequestItem(int returnRequestItemId, int quantityReceived, int quantityRestocked, BigDecimal refundAmount) {
        String sql = """
            UPDATE return_request_item
            SET quantity_received = ?,
                quantity_restocked = ?,
                refund_amount = ?
            WHERE return_request_item_id = ?
            """;

        jdbcTemplate.update(
            sql,
            quantityReceived,
            quantityRestocked,
            refundAmount != null ? refundAmount : BigDecimal.ZERO,
            returnRequestItemId
        );
    }

    public void restockProductDetail(int detailId, int quantityRestocked) {
        String sql = """
            UPDATE product_detail
            SET stock_quantity = stock_quantity + ?
            WHERE detail_id = ?
            """;

        jdbcTemplate.update(sql, quantityRestocked, detailId);
    }

    public void insertStockAdjustmentRestock(
        int detailId,
        int quantity,
        int adjustedBy,
        String reason,
        Integer returnRequestItemId,
        String idempotencyKey
    ) {
        String sql = """
            INSERT INTO stock_adjustment (
                detail_id,
                movement_type,
                movement_quantity,
                quantity_change,
                adjusted_at,
                adjusted_by,
                reason,
                return_request_item_id,
                request_key
            ) VALUES (?, 'RESTOCK', ?, ?, NOW(), ?, ?, ?, ?)
            """;

        jdbcTemplate.update(
            sql,
            detailId,
            quantity,
            quantity,
            adjustedBy,
            reason,
            (returnRequestItemId != null && returnRequestItemId > 0) ? returnRequestItemId : null,
            idempotencyKey
        );
    }

    public void updatePaymentRefund(int orderId, BigDecimal refundAmount) {
        // Update payment table if records exist for this order
        // Note: payment.payment_status only allows 'PENDING','SUCCESS','FAILED','EXPIRED' per ck_payment_2
        String sqlPayment = """
            UPDATE payment
            SET refunded_amount = LEAST(amount, refunded_amount + ?)
            WHERE order_id = ?
            """;

        jdbcTemplate.update(sqlPayment, refundAmount, orderId);

        // Update orders payment_status
        String sqlOrder = """
            UPDATE orders
            SET payment_status = CASE 
                WHEN total_amount <= (
                    SELECT COALESCE(SUM(rri.refund_amount), 0) 
                    FROM return_request_item rri 
                    JOIN return_request rr ON rri.return_request_id = rr.return_request_id 
                    WHERE rr.order_id = ? AND rr.status = 'COMPLETED'
                ) THEN 'REFUNDED' 
                ELSE 'PARTIALLY_REFUNDED' 
            END
            WHERE order_id = ?
            """;

        jdbcTemplate.update(sqlOrder, orderId, orderId);
    }

    /** Sửa thông tin nhận tiền hoàn của yêu cầu đổi trả (khách nhập sai, nhân viên sửa giúp). */
    public void updateRefundInfo(int returnRequestId, String bankCode, String accountNumber, String accountName) {
        // v4: tài khoản nhận hoàn lưu theo đơn (payment.refund_*)
        jdbcTemplate.queryForList("SELECT order_id FROM return_request WHERE return_request_id = ?", Integer.class, returnRequestId)
                .stream().findFirst()
                .ifPresent(orderId -> saveRefundAccount(orderId, bankCode, accountNumber, accountName));
    }

    /** Ghi 1 dòng audit_log cho yêu cầu đổi trả (ai làm, làm gì, giá trị mới). */
    /** Khách báo đã gửi hàng trả về: mã vận đơn, tiền cước đã trả, ảnh biên lai (gửi lại thì ghi đè). */
    public void updateShippingReceipt(int returnRequestId, String trackingCode, BigDecimal shippingFee, String receiptUrl) {
        // v4: mã vận đơn + cước ở shipment RETURN; ảnh biên lai ở media (RETURN_RECEIPT), gửi lại thì ẩn ảnh cũ
        ensureReturnShipment(returnRequestId);
        jdbcTemplate.update(
                "UPDATE shipment SET tracking_number = ?, fee = ? WHERE return_request_id = ? AND direction = 'RETURN'",
                trackingCode, shippingFee, returnRequestId);
        jdbcTemplate.update(
                "UPDATE media SET deleted_at = NOW() WHERE owner_type = 'RETURN_RECEIPT' AND owner_id = ? AND deleted_at IS NULL",
                returnRequestId);
        if (receiptUrl != null && !receiptUrl.isBlank()) insertMedia("RETURN_RECEIPT", returnRequestId, receiptUrl);
    }

    /** Phiếu trả hàng mới nhất của đơn; rỗng nếu đơn chưa có phiếu. */
    public Optional<Integer> latestReturnRequestIdForOrder(int orderId) {
        List<Integer> ids = jdbcTemplate.query(
                "SELECT return_request_id FROM return_request WHERE order_id = ? ORDER BY requested_at DESC, return_request_id DESC LIMIT 1",
                (rs, i) -> rs.getInt(1), orderId);
        return ids.isEmpty() ? Optional.empty() : Optional.of(ids.get(0));
    }

    /** Chủ tài khoản của đơn (null nếu đơn khách vãng lai / Facebook). */
    /** PSID Messenger của đơn Facebook (null nếu không phải đơn Facebook / chưa có cột facebook_psid). */
    public String facebookPsid(int orderId) {
        try {
            List<String> rows = jdbcTemplate.query("SELECT facebook_psid FROM orders WHERE order_id = ?",
                    (rs, i) -> rs.getString(1), orderId);
            if (rows.isEmpty() || rows.get(0) == null || rows.get(0).isBlank()) return null;
            return rows.get(0).trim();
        } catch (org.springframework.jdbc.BadSqlGrammarException e) {
            return null;
        }
    }

    /** Tiền hàng (trước giảm giá), tổng khách trả và phí ship của đơn, để tính tiền hoàn đúng phần khách đã trả. */
    public record OrderAmounts(BigDecimal itemsAmount, BigDecimal totalAmount, BigDecimal shippingFee) {}

    public OrderAmounts orderAmounts(int orderId) {
        List<OrderAmounts> rows = jdbcTemplate.query(
                "SELECT items_amount, total_amount, shipping_fee FROM orders WHERE order_id = ?",
                (rs, i) -> new OrderAmounts(rs.getBigDecimal("items_amount"), rs.getBigDecimal("total_amount"),
                        rs.getBigDecimal("shipping_fee")),
                orderId);
        return rows.isEmpty() ? null : rows.get(0);
    }

    /** Tổng tiền hàng đã hoàn cho đơn qua các phiếu trả hàng đã hoàn tất. */
    public BigDecimal completedRefundTotal(int orderId) {
        return jdbcTemplate.queryForObject(
                "SELECT COALESCE(SUM(rri.refund_amount), 0) FROM return_request_item rri"
                        + " JOIN return_request rr ON rr.return_request_id = rri.return_request_id"
                        + " WHERE rr.order_id = ? AND rr.status = 'COMPLETED'",
                BigDecimal.class, orderId);
    }

    /** Như trên nhưng bỏ qua một phiếu (phiếu trả tại quầy vừa lưu COMPLETED, chưa được tính là "đã hoàn" trước đó). */
    public BigDecimal completedRefundTotal(int orderId, int excludeReturnRequestId) {
        return jdbcTemplate.queryForObject(
                "SELECT COALESCE(SUM(rri.refund_amount), 0) FROM return_request_item rri"
                        + " JOIN return_request rr ON rr.return_request_id = rri.return_request_id"
                        + " WHERE rr.order_id = ? AND rr.status = 'COMPLETED' AND rr.return_request_id <> ?",
                BigDecimal.class, orderId, excludeReturnRequestId);
    }

    public Integer orderOwnerId(int orderId) {
        List<Integer> ids = jdbcTemplate.query("SELECT user_id FROM orders WHERE order_id = ?", (rs, i) -> {
            int id = rs.getInt(1);
            return rs.wasNull() ? null : id;
        }, orderId);
        return ids.isEmpty() ? null : ids.get(0);
    }

    /** Tài khoản Khách hàng của đơn; null nếu đơn khách vãng lai hoặc đơn Facebook (gắn tài khoản nhân viên). */
    public Integer customerAccountId(int orderId) {
        List<Integer> ids = jdbcTemplate.queryForList(
                "SELECT u.user_id FROM orders o JOIN `user` u ON u.user_id = o.user_id"
                        + " WHERE o.order_id = ? AND u.role = 'CUSTOMER'",
                Integer.class, orderId);
        return ids.isEmpty() ? null : ids.get(0);
    }

    public void audit(int actorId, String action, int returnRequestId, String detail) {
        jdbcTemplate.update(
                "INSERT INTO audit_log(user_id,action_type,entity_affected,entity_id,new_value)"
                        + " VALUES(?,?,'return_request',?,?)",
                actorId, action, returnRequestId, detail);
    }

    /** Người nhận email hoàn tiền: khách có tài khoản Khách hàng (có email) của đơn; đơn khách vãng lai / Facebook thì không có. */
    public Optional<com.thors.module.returns.service.ReturnMailService.Recipient> customerRecipient(int orderId) {
        List<com.thors.module.returns.service.ReturnMailService.Recipient> rows = jdbcTemplate.query(
                """
                SELECT u.full_name, u.email FROM orders o
                JOIN `user` u ON u.user_id = o.user_id
                WHERE o.order_id = ? AND u.role = 'CUSTOMER' AND u.email IS NOT NULL AND u.email <> ''
                """,
                (rs, i) -> new com.thors.module.returns.service.ReturnMailService.Recipient(
                        rs.getString("full_name"), rs.getString("email")),
                orderId);
        return rows.stream().findFirst();
    }
}


