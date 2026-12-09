package com.thors.module.notification.repository;

import com.thors.module.notification.entity.NotificationEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

/**
 * Bảng notification qua JPA: kiểm tra quyền sở hữu, đánh dấu đã đọc. Danh sách, đếm và tạo thông báo ở
 * {@link NotificationRepository}.
 */
@Transactional
public interface NotificationJpaRepository extends JpaRepository<NotificationEntity, Integer> {

    boolean existsByNotificationIdAndUserId(int notificationId, int userId);

    /** Chỉ cập nhật khi chưa đọc, nên gọi lại nhiều lần vẫn giữ nguyên read_at đầu tiên. */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(value = "UPDATE notification SET read_at=CURRENT_TIMESTAMP"
            + " WHERE notification_id=:id AND user_id=:user AND read_at IS NULL", nativeQuery = true)
    int markRead(@Param("id") int id, @Param("user") int user);

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(value = "UPDATE notification SET read_at=CURRENT_TIMESTAMP WHERE user_id=:user AND read_at IS NULL",
            nativeQuery = true)
    int markAllRead(@Param("user") int user);
}
