package com.thors.module.warehouse.entity;

import jakarta.persistence.*;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.Map;
import org.hibernate.annotations.DynamicInsert;

/**
 * Bảng {@code stock_receipt}: đơn đặt (PURCHASE_ORDER), phiếu nhập (RECEIPT), phiếu trả NCC (SUPPLIER_RETURN).
 * Thêm phiếu qua entity; đổi trạng thái đi qua các câu UPDATE của {@code StockReceiptRepository}.
 *
 * <p>SQL_v4.1 gộp rejection_reason + close_reason thành {@code status_reason}: lý do đóng khi phiếu CLOSED,
 * lý do từ chối / hủy với các trạng thái khác. {@link #row()} vẫn trả hai trường cũ cho giao diện.
 */
@Entity
@Table(name = "stock_receipt")
@DynamicInsert
public class StockReceiptEntity {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "receipt_id")
    public Integer receiptId;

    @Column(name = "receipt_type")
    public String receiptType;

    @Column(name = "source_receipt_id")
    public Integer sourceReceiptId;

    @Column(name = "manufacturer_name")
    public String manufacturerName;

    /** DB điền lúc thêm. */
    @Column(name = "receipt_date", insertable = false, updatable = false)
    public LocalDateTime receiptDate;

    @Column(name = "status")
    public String status;

    @Column(name = "note")
    public String note;

    @Column(name = "receive_note")
    public String receiveNote;

    @Column(name = "created_by")
    public Integer createdBy;

    @Column(name = "confirmed_by")
    public Integer confirmedBy;

    /** Ghi bằng câu UPDATE theo đồng hồ DB. */
    @Column(name = "confirmed_at", insertable = false, updatable = false)
    public LocalDateTime confirmedAt;

    @Column(name = "closed_at", insertable = false, updatable = false)
    public LocalDateTime closedAt;

    @Column(name = "status_reason")
    public String statusReason;

    /** Đã trả trước khi theo dõi thanh toán; 0 = bắt đầu theo dõi từ "chưa trả gì". */
    @Column(name = "paid_before_tracking")
    public BigDecimal paidBeforeTracking;

    /** Dòng có tên cột như {@code SELECT * FROM stock_receipt} trước SQL_v4.1. */
    public Map<String, Object> row() {
        boolean closed = "CLOSED".equals(status);
        return Rows.of(
                "receipt_id", receiptId,
                "receipt_type", receiptType,
                "source_receipt_id", sourceReceiptId,
                "manufacturer_name", manufacturerName,
                "receipt_date", receiptDate,
                "status", status,
                "note", note,
                "receive_note", receiveNote,
                "created_by", createdBy,
                "confirmed_by", confirmedBy,
                "confirmed_at", confirmedAt,
                "closed_at", closedAt,
                "rejection_reason", closed ? null : statusReason,
                "close_reason", closed ? statusReason : null,
                "paid_before_tracking", paidBeforeTracking);
    }
}
