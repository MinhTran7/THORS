package com.thors.module.warehouse.repository;

import com.thors.module.warehouse.entity.WarehouseNotice;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

/** Thông báo của Kho (bảng notification, mỗi người nhận một dòng). */
@Transactional
public interface WarehouseNoticeRepository extends JpaRepository<WarehouseNotice, Integer> {
    /** 50 thông báo Kho mới nhất của một người (type bắt đầu bằng WAREHOUSE_). */
    List<WarehouseNotice> findTop50ByUserIdAndTypeStartingWithOrderByNotificationIdDesc(int user, String typePrefix);

    /** Một thông báo cho mọi chủ cửa hàng đang hoạt động, một câu INSERT ... SELECT. */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(value = "INSERT INTO notification(user_id,title,message,type,related_entity_type,related_entity_id)"
            + " SELECT u.user_id,:title,:message,:type,:entityType,:entity FROM `user` u"
            + " WHERE u.role='OWNER' AND u.account_status='ACTIVE'", nativeQuery = true)
    int toOwners(
            @Param("title") String title,
            @Param("message") String message,
            @Param("type") String type,
            @Param("entityType") String entityType,
            @Param("entity") int entity);

    /** Một thông báo cho một người. */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(value = "INSERT INTO notification(user_id,title,message,type,related_entity_type,related_entity_id)"
            + " VALUES(:user,:title,:message,:type,:entityType,:entity)", nativeQuery = true)
    int toUser(
            @Param("user") int user,
            @Param("title") String title,
            @Param("message") String message,
            @Param("type") String type,
            @Param("entityType") String entityType,
            @Param("entity") int entity);

    /** Đánh dấu đã đọc (chỉ thông báo của chính người đó). SQL_v4.1: read_at NULL = chưa đọc. */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(value = "UPDATE notification SET read_at=CURRENT_TIMESTAMP WHERE notification_id=:id AND user_id=:user",
            nativeQuery = true)
    int read(@Param("id") int id, @Param("user") int user);
}
