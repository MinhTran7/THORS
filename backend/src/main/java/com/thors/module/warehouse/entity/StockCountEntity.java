package com.thors.module.warehouse.entity;

import jakarta.persistence.*;
import java.time.LocalDateTime;
import java.util.Map;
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

    /** Lý do từ chối hoặc hủy (SQL_v4.1 đổi tên từ rejection_reason). */
    @Column(name = "status_reason")
    public String statusReason;

    /** DB điền lúc thêm. */
    @Column(name = "created_at", insertable = false, updatable = false)
    public LocalDateTime createdAt;

    /** Ghi bằng câu UPDATE lúc xác nhận / từ chối. */
    @Column(name = "confirmed_by", insertable = false, updatable = false)
    public Integer confirmedBy;

    @Column(name = "confirmed_at", insertable = false, updatable = false)
    public LocalDateTime confirmedAt;

    /** Dòng như {@code SELECT * FROM stock_count} trước SQL_v4.1 (lý do vẫn ở trường rejection_reason). */
    public Map<String, Object> row() {
        return Rows.of(
                "count_id", countId,
                "status", status,
                "note", note,
                "request_key", requestKey,
                "created_by", createdBy,
                "created_at", createdAt,
                "counted_at", countedAt,
                "confirmed_by", confirmedBy,
                "confirmed_at", confirmedAt,
                "rejection_reason", statusReason);
    }
}
