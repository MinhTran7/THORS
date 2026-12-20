package com.thors.module.warehouse.repository;

import com.thors.module.warehouse.entity.ProductLocationEntity;
import jakarta.persistence.LockModeType;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

/**
 * Đọc / ghi bảng product_location. Câu có {@code updated_at=CURRENT_TIMESTAMP} viết SQL gốc để lấy đúng đồng hồ DB
 * và giữ nguyên số giây (JPQL của Hibernate thêm phần lẻ giây, MySQL làm tròn cột DATETIME).
 */
@Transactional
public interface ProductLocationRepository extends JpaRepository<ProductLocationEntity, Integer> {
    /** Đọc và khóa dòng (SELECT ... FOR UPDATE) tới hết transaction. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select l from ProductLocationEntity l where l.productLocationId = :id")
    Optional<ProductLocationEntity> lockById(@Param("id") int id);

    /** Vị trí của biến thể trên một tầng (mỗi cặp chỉ một dòng), khóa dòng. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select l from ProductLocationEntity l where l.detailId = :detail and l.shelfLevelId = :shelf")
    Optional<ProductLocationEntity> lockByDetailAndShelf(@Param("detail") int detail, @Param("shelf") int shelf);

    /** Mọi vị trí hàng, theo id. */
    List<ProductLocationEntity> findAllByOrderByProductLocationId();

    /** Số màu/size đang nằm ở tầng này (quantity > 0 = có ở đây). */
    @Query("select count(l) from ProductLocationEntity l where l.shelfLevelId = :shelf and l.quantity > 0")
    long itemsOnTier(@Param("shelf") int shelf);

    /** Đánh dấu màu/size có (1) / không còn (0) ở vị trí này. */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(value = "UPDATE product_location SET quantity=:present,updated_at=CURRENT_TIMESTAMP"
            + " WHERE product_location_id=:id", nativeQuery = true)
    int mark(@Param("id") int id, @Param("present") int present);

    /** Sửa mô tả của vị trí (không đổi giờ cập nhật). */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("update ProductLocationEntity l set l.description = :description where l.productLocationId = :id")
    int setDescription(@Param("id") int id, @Param("description") String description);

    /** Bỏ yêu cầu đang chờ của dòng này. */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(value = "UPDATE product_location SET pending_action=NULL,pending_shelf_level_id=NULL,pending_description=NULL,"
            + "pending_images=NULL,requested_by=NULL,requested_at=NULL WHERE product_location_id=:id", nativeQuery = true)
    int clearRequest(@Param("id") int id);

    /** Bỏ mọi yêu cầu chuyển tới tầng này (trước khi xóa tầng). */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(value = "UPDATE product_location SET pending_action=NULL,pending_shelf_level_id=NULL,pending_description=NULL,"
            + "pending_images=NULL,requested_by=NULL,requested_at=NULL WHERE pending_shelf_level_id=:shelf", nativeQuery = true)
    int clearRequestsTo(@Param("shelf") int shelf);

    /** Sửa mô tả (null = xóa) và ghi lúc sửa. */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(value = "UPDATE product_location SET description=:description,updated_at=CURRENT_TIMESTAMP"
            + " WHERE product_location_id=:id", nativeQuery = true)
    int describe(@Param("id") int id, @Param("description") String description);
}
