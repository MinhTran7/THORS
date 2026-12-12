package com.thors.module.notification.entity;

import jakarta.persistence.*;
import java.time.LocalDateTime;
import org.hibernate.annotations.DynamicInsert;

/**
 * Một dòng của bảng {@code notification}. thors_v4: mỗi người nhận một dòng ({@code user_id}), thay cặp bảng
 * notification + user_notification cũ; {@code read_at} NULL = chưa đọc (thay cột is_read).
 * {@code created_at} và {@code read_at} do DB điền.
 */
@Entity(name = "Notification")
@Table(name = "notification")
@DynamicInsert
public class NotificationEntity {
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

    @Column(name = "read_at", insertable = false, updatable = false)
    public LocalDateTime readAt;

    @Column(name = "created_at", insertable = false, updatable = false)
    public LocalDateTime createdAt;
}
