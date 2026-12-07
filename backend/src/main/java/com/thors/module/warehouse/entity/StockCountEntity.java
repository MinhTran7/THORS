package com.thors.module.warehouse.entity;

import jakarta.persistence.*;
import java.time.LocalDateTime;
import org.hibernate.annotations.DynamicInsert;

/** Bảng {@code stock_count}: phiếu kiểm kê. */
@Entity
@Table(name = "stock_count")
@DynamicInsert
public class StockCountEntity {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "count_id")
    public Integer countId;

    @Column(name = "status")
    public String status;

    @Column(name = "note")
    public String note;

    /** Chống tạo trùng khi bấm lặp (unique). */
    @Column(name = "request_key")
    public String requestKey;

    @Column(name = "created_by")
    public Integer createdBy;

    /** Lúc chụp số hệ thống, theo đồng hồ DB. */
    @Column(name = "counted_at")
    public LocalDateTime countedAt;

    @Column(name = "rejection_reason")
    public String rejectionReason;
}
