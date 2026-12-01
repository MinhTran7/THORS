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

@Repository
public class ReturnRepository {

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

    public Optional<ReturnableOrderResponse> findOrderByNumber(String orderNumber) {
        String sql = """
            SELECT 
                order_id,
                user_id,
                -- Đơn tại quầy hiện mã hóa đơn INV- (mã in cho khách); tạo phiếu bằng mã này vẫn tra lại được
                CASE WHEN order_type = 'In-Store' THEN COALESCE((SELECT i.invoice_number FROM invoice i WHERE i.order_id = orders.order_id LIMIT 1), order_number)
                     ELSE order_number END AS order_number,
                order_status,
                payment_status,
                delivery_name,
                delivery_phone,
                delivery_address,
                shipping_carrier,
                tracking_number,
                shipment_status,
                order_date,
                total_amount,
                shipment_delivered_at,
                -- Đơn Facebook: đơn online không do tài khoản Khách hàng đặt (giống bộ lọc nguồn ở trang Đơn hàng)
                (order_type <> 'In-Store' AND NOT EXISTS (
                    SELECT 1 FROM `user` su JOIN `role` sr ON sr.role_id = su.role_id
                    WHERE su.user_id = orders.user_id AND sr.role_name = 'CUSTOMER')) AS facebook_order
            FROM orders
            WHERE order_number = ?
               -- Đơn bán tại quầy: nhân viên cầm hóa đơn nên nhập mã hóa đơn (INV-...), mã đơn POS-... không in cho khách
               OR order_id = (SELECT i.order_id FROM invoice i WHERE i.invoice_number = ? LIMIT 1)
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
                orderNumber,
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
        String sql = """
            INSERT INTO return_request (
                order_id,
                user_id,
                reason,
                status,
                requested_at,
                created_by,
                request_type,
                customer_name,
                customer_phone,
                bank_code,
                bank_account_number,
                bank_account_name,
                return_shipping_fee,
                return_shipping_payer,
                return_tracking_code,
                evidence_urls
            ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            """;

        KeyHolder keyHolder = new GeneratedKeyHolder();

        jdbcTemplate.update(connection -> {
            PreparedStatement ps = connection.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS);
            ps.setInt(1, orderId);
            if (userId != null) {
                ps.setInt(2, userId);
            } else {
                ps.setNull(2, java.sql.Types.INTEGER);
            }
            ps.setString(3, reason);
            ps.setString(4, status);
            ps.setTimestamp(5, Timestamp.valueOf(requestedAt != null ? requestedAt : LocalDateTime.now()));
            ps.setInt(6, createdBy);
            ps.setString(7, requestType != null ? requestType : "RETURN");
            ps.setString(8, customerName);
            ps.setString(9, customerPhone);
            ps.setString(10, bankCode);
            ps.setString(11, bankAccountNumber);
            ps.setString(12, bankAccountName);
            ps.setBigDecimal(13, returnShippingFee != null ? returnShippingFee : BigDecimal.ZERO);
            ps.setString(14, returnShippingPayer != null ? returnShippingPayer : "CUSTOMER");
            ps.setString(15, returnTrackingCode);
            ps.setString(16, evidenceUrls);
            return ps;
        }, keyHolder);

        Number key = keyHolder.getKey();
        return key != null ? key.intValue() : 0;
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
        StringBuilder sql = new StringBuilder("""
            SELECT 
                rr.return_request_id,
                rr.order_id,
                CASE WHEN o.order_type = 'In-Store' THEN COALESCE((SELECT i.invoice_number FROM invoice i WHERE i.order_id = o.order_id LIMIT 1), o.order_number)
                     ELSE o.order_number END AS order_number,
                rr.user_id,
                rr.customer_name,
                rr.customer_phone,
                rr.reason,
                rr.status,
                rr.request_type,
                rr.requested_at,
                rr.processed_at,
                rr.created_by,
                cu.full_name AS created_by_name,
                rr.processed_by,
                pu.full_name AS processed_by_name,
                rr.bank_code,
                rr.bank_account_number,
                rr.bank_account_name,
                rr.return_shipping_fee,
                rr.return_shipping_payer,
                rr.return_tracking_code,
                rr.evidence_urls,
                rr.customer_shipping_fee,
                rr.shipping_receipt_url,
                (SELECT ou.user_id FROM `user` ou JOIN `role` orl ON orl.role_id = ou.role_id
                   WHERE ou.user_id = o.user_id AND orl.role_name = 'CUSTOMER') AS order_user_id,
                -- Đơn Facebook: đơn online không do tài khoản Khách hàng đặt (phí ship thỏa thuận qua Messenger)
                (o.order_type <> 'In-Store' AND NOT EXISTS (
                    SELECT 1 FROM `user` su JOIN `role` sr ON sr.role_id = su.role_id
                    WHERE su.user_id = o.user_id AND sr.role_name = 'CUSTOMER')) AS facebook_order,
                o.shipping_payer AS order_shipping_payer,
                (SELECT al.new_value FROM audit_log al WHERE al.entity_affected = 'return_request' AND al.entity_id = rr.return_request_id
                   AND al.action_type = 'RETURN_REJECTED' ORDER BY al.performed_at DESC, al.log_id DESC LIMIT 1) AS reject_reason,
                COALESCE((SELECT SUM(rri.refund_amount) FROM return_request_item rri WHERE rri.return_request_id = rr.return_request_id), 0) AS total_refund_amount
            FROM return_request rr
            JOIN orders o ON rr.order_id = o.order_id
            LEFT JOIN user cu ON rr.created_by = cu.user_id
            LEFT JOIN user pu ON rr.processed_by = pu.user_id
            WHERE 1=1
            """);

        List<Object> params = new ArrayList<>();

        if (status != null && !status.isBlank() && !"ALL".equalsIgnoreCase(status)) {
            sql.append(" AND rr.status = ? ");
            params.add(status.toUpperCase());
        }

        if (search != null && !search.isBlank()) {
            sql.append(" AND (o.order_number LIKE ? OR EXISTS (SELECT 1 FROM invoice i WHERE i.order_id = o.order_id AND i.invoice_number LIKE ?) OR rr.customer_name LIKE ? OR rr.customer_phone LIKE ? OR rr.return_request_id = ?) ");
            String searchPattern = "%" + search.trim() + "%";
            params.add(searchPattern);
            params.add(searchPattern); // mã hóa đơn INV-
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
            res.setBankCode(rs.getString("bank_code"));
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
            sql.append(" AND (o.order_number LIKE ? OR EXISTS (SELECT 1 FROM invoice i WHERE i.order_id = o.order_id AND i.invoice_number LIKE ?) OR rr.customer_name LIKE ? OR rr.customer_phone LIKE ? OR rr.return_request_id = ?) ");
            String searchPattern = "%" + search.trim() + "%";
            params.add(searchPattern);
            params.add(searchPattern); // mã hóa đơn INV-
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
                    .append(" (SELECT 1 FROM `user` su JOIN `role` sr ON sr.role_id = su.role_id")
                    .append(" WHERE su.user_id = o.user_id AND sr.role_name = 'CUSTOMER') ");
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
        String sql = """
            SELECT 
                rr.return_request_id,
                rr.order_id,
                CASE WHEN o.order_type = 'In-Store' THEN COALESCE((SELECT i.invoice_number FROM invoice i WHERE i.order_id = o.order_id LIMIT 1), o.order_number)
                     ELSE o.order_number END AS order_number,
                rr.user_id,
                rr.customer_name,
                rr.customer_phone,
                rr.reason,
                rr.status,
                rr.request_type,
                rr.requested_at,
                rr.processed_at,
                rr.created_by,
                cu.full_name AS created_by_name,
                rr.processed_by,
                pu.full_name AS processed_by_name,
                rr.bank_code,
                rr.bank_account_number,
                rr.bank_account_name,
                rr.return_shipping_fee,
                rr.return_shipping_payer,
                rr.return_tracking_code,
                rr.evidence_urls,
                rr.customer_shipping_fee,
                rr.shipping_receipt_url,
                (SELECT ou.user_id FROM `user` ou JOIN `role` orl ON orl.role_id = ou.role_id
                   WHERE ou.user_id = o.user_id AND orl.role_name = 'CUSTOMER') AS order_user_id,
                -- Đơn Facebook: đơn online không do tài khoản Khách hàng đặt (phí ship thỏa thuận qua Messenger)
                (o.order_type <> 'In-Store' AND NOT EXISTS (
                    SELECT 1 FROM `user` su JOIN `role` sr ON sr.role_id = su.role_id
                    WHERE su.user_id = o.user_id AND sr.role_name = 'CUSTOMER')) AS facebook_order,
                o.shipping_payer AS order_shipping_payer,
                (SELECT al.new_value FROM audit_log al WHERE al.entity_affected = 'return_request' AND al.entity_id = rr.return_request_id
                   AND al.action_type = 'RETURN_REJECTED' ORDER BY al.performed_at DESC, al.log_id DESC LIMIT 1) AS reject_reason,
                COALESCE((SELECT SUM(rri.refund_amount) FROM return_request_item rri WHERE rri.return_request_id = rr.return_request_id), 0) AS total_refund_amount
            FROM return_request rr
            JOIN orders o ON rr.order_id = o.order_id
            LEFT JOIN user cu ON rr.created_by = cu.user_id
            LEFT JOIN user pu ON rr.processed_by = pu.user_id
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
                r.setBankCode(rs.getString("bank_code"));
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
        String sql = """
            UPDATE return_request
            SET return_shipping_fee = COALESCE(?, return_shipping_fee),
                return_shipping_payer = COALESCE(?, return_shipping_payer),
                return_tracking_code = COALESCE(?, return_tracking_code)
            WHERE return_request_id = ?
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
                idempotency_key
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
        jdbcTemplate.update(
                "UPDATE return_request SET bank_code = ?, bank_account_number = ?, bank_account_name = ? WHERE return_request_id = ?",
                bankCode, accountNumber, accountName, returnRequestId);
    }

    /** Ghi 1 dòng audit_log cho yêu cầu đổi trả (ai làm, làm gì, giá trị mới). */
    /** Khách báo đã gửi hàng trả về: mã vận đơn, tiền cước đã trả, ảnh biên lai (gửi lại thì ghi đè). */
    public void updateShippingReceipt(int returnRequestId, String trackingCode, BigDecimal shippingFee, String receiptUrl) {
        jdbcTemplate.update(
                "UPDATE return_request SET return_tracking_code = ?, customer_shipping_fee = ?, shipping_receipt_url = ? WHERE return_request_id = ?",
                trackingCode, shippingFee, receiptUrl, returnRequestId);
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
                        + " JOIN `role` r ON r.role_id = u.role_id WHERE o.order_id = ? AND r.role_name = 'CUSTOMER'",
                Integer.class, orderId);
        return ids.isEmpty() ? null : ids.get(0);
    }

    public void audit(int actorId, String action, int returnRequestId, String detail) {
        jdbcTemplate.update(
                "INSERT INTO audit_log(user_id,action_type,entity_affected,entity_id,new_value,actor_type)"
                        + " VALUES(?,?,'return_request',?,?,'USER')",
                actorId, action, returnRequestId, detail);
    }

    /** Người nhận email hoàn tiền: khách có tài khoản Khách hàng (có email) của đơn; đơn khách vãng lai / Facebook thì không có. */
    public Optional<com.thors.module.returns.service.ReturnMailService.Recipient> customerRecipient(int orderId) {
        List<com.thors.module.returns.service.ReturnMailService.Recipient> rows = jdbcTemplate.query(
                """
                SELECT u.full_name, u.email FROM orders o
                JOIN `user` u ON u.user_id = o.user_id
                JOIN `role` r ON r.role_id = u.role_id
                WHERE o.order_id = ? AND r.role_name = 'CUSTOMER' AND u.email IS NOT NULL AND u.email <> ''
                """,
                (rs, i) -> new com.thors.module.returns.service.ReturnMailService.Recipient(
                        rs.getString("full_name"), rs.getString("email")),
                orderId);
        return rows.stream().findFirst();
    }
}


