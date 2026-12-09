package com.thors.module.warehouse.entity;

import jakarta.persistence.*;
import java.math.BigDecimal;
import java.time.LocalDate;
import org.hibernate.annotations.DynamicInsert;

/**
 * Bảng {@code supplier_settlement}: thanh toán / hoàn tiền / đối trừ / đổi hàng với nhà cung cấp. SQL_v4.1 bỏ
 * cột supplier_name: nhà cung cấp lấy theo phiếu (return_id hoặc target_receipt_id → manufacturer_name).
 */
@Entity
@Table(name = "supplier_settlement")
@DynamicInsert
public class SupplierSettlementEntity {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "settlement_id")
    public Integer settlementId;

    /** PAYMENT / REFUND / DEBT_OFFSET / CREDIT_HOLD / CREDIT_USE / EXCHANGE. */
    @Column(name = "settlement_type")
    public String settlementType;

    @Column(name = "return_id")
    public Integer returnId;

    @Column(name = "return_item_id")
    public Integer returnItemId;

    @Column(name = "target_receipt_id")
    public Integer targetReceiptId;

    @Column(name = "quantity")
    public Integer quantity;

    @Column(name = "amount")
    public BigDecimal amount;

    /** CASH / BANK_TRANSFER; chỉ có với PAYMENT và REFUND. */
    @Column(name = "payment_method")
    public String paymentMethod;

    @Column(name = "transaction_date")
    public LocalDate transactionDate;

    @Column(name = "note")
    public String note;

    /** Chống ghi trùng khi bấm lặp (unique). */
    @Column(name = "request_key")
    public String requestKey;

    @Column(name = "created_by")
    public Integer createdBy;

    /** Hủy khoản này: ghi bằng câu UPDATE theo đồng hồ DB. */
    @Column(name = "voided_at", insertable = false, updatable = false)
    public java.time.LocalDateTime voidedAt;
}
