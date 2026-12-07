package com.thors.module.warehouse.entity;

import jakarta.persistence.*;
import org.hibernate.annotations.DynamicInsert;

/**
 * Bảng {@code stock_receipt}: đơn đặt (PURCHASE_ORDER), phiếu nhập (RECEIPT), phiếu trả NCC (SUPPLIER_RETURN).
 * Chỉ dùng để thêm phiếu mới; đổi trạng thái đi qua các câu UPDATE của {@code StockReceiptRepository}.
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

    @Column(name = "status")
    public String status;

    @Column(name = "note")
    public String note;

    @Column(name = "created_by")
    public Integer createdBy;

    @Column(name = "confirmed_by")
    public Integer confirmedBy;

    @Column(name = "receive_note")
    public String receiveNote;

    @Column(name = "rejection_reason")
    public String rejectionReason;

    @Column(name = "close_reason")
    public String closeReason;

    /** Đã trả trước khi theo dõi thanh toán; 0 = bắt đầu theo dõi từ "chưa trả gì". */
    @Column(name = "paid_before_tracking")
    public java.math.BigDecimal paidBeforeTracking;
}
