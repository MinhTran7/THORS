package com.thors.module.notification.dto;

import java.time.LocalDateTime;
import java.util.List;

public class NotificationViews {

    /**
     * Một thông báo của người dùng hiện tại. thors_v4 mỗi người nhận một dòng nên id và notificationId cùng là
     * notification_id (giữ cả hai cho frontend cũ).
     */
    public record Item(
            int id,
            int notificationId,
            String title,
            String message,
            String type,
            String relatedEntityType,
            Integer relatedEntityId,
            boolean read,
            LocalDateTime readAt,
            LocalDateTime createdAt) {}

    public record Page(List<Item> items, int page, int size, long total, int totalPages) {}

    /** Cài đặt nhận thông báo. available luôn true trên thors_v4 (giữ trường cho frontend: false thì ẩn công tắc). */
    public record Preferences(boolean available, boolean promotion) {}

    /** Body của PUT /api/notifications/preferences. */
    public record UpdatePreferences(Boolean promotion) {}
}