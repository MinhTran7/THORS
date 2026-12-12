package com.thors.module.warehouse.entity;

import jakarta.persistence.*;
import org.hibernate.annotations.DynamicInsert;

/**
 * Một dòng của bảng {@code notification} do Kho gửi (chuông thông báo). SQL_v4: mỗi người nhận một dòng
 * ({@code user_id}), thay cặp bảng notification + user_notification cũ.
 */
@Entity(name = "WarehouseNotice")
@Table(name = "notification")
@DynamicInsert
public class WarehouseNotice {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "notification_id")
    public Integer notificationId;

    /** Người nhận. */
    @Column(name = "user_id")
    public Integer userId;

    @Column(name = "title")
    public String title;

    @Column(name = "message")
    public String message;

    @Column(name = "type")
    public String type;

    @Column(name = "related_entity_type")
    public String relatedEntityType;

    @Column(name = "related_entity_id")
    public Integer relatedEntityId;

    /** NULL = chưa đọc (SQL_v4.1 bỏ cột is_read). */
    @Column(name = "read_at", insertable = false, updatable = false)
    public java.time.LocalDateTime readAt;

    @Column(name = "created_at", insertable = false, updatable = false)
    public java.time.LocalDateTime createdAt;

    /** Dòng như {@code SELECT n.*} trước đây; is_read tính từ read_at, user_notification_id giữ tên cũ. */
    public java.util.Map<String, Object> row() {
        return Rows.of(
                "notification_id", notificationId,
                "user_notification_id", notificationId,
                "user_id", userId,
                "title", title,
                "message", message,
                "type", type,
                "related_entity_type", relatedEntityType,
                "related_entity_id", relatedEntityId,
                "is_read", readAt == null ? 0 : 1,
                "read_at", readAt,
                "created_at", createdAt);
    }
}
