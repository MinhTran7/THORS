package com.thors.module.warehouse.repository;

import com.thors.module.warehouse.entity.ProductLocationEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

/**
 * Ghi bảng product_location. Câu có {@code updated_at=CURRENT_TIMESTAMP} viết SQL gốc để lấy đúng đồng hồ DB
 * và giữ nguyên số giây (JPQL của Hibernate thêm phần lẻ giây, MySQL làm tròn cột DATETIME).
 */
@Transactional
public interface ProductLocationRepository extends JpaRepository<ProductLocationEntity, Integer> {
    /** Đánh dấu sản phẩm có (1) / không còn (0) ở vị trí này. */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(value = "UPDATE product_location SET quantity=:quantity,updated_at=CURRENT_TIMESTAMP"
            + " WHERE product_location_id=:id", nativeQuery = true)
    int mark(@Param("id") int id, @Param("quantity") int quantity);

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("update ProductLocationEntity l set l.description = :description where l.productLocationId = :id")
    int setDescription(@Param("id") int id, @Param("description") String description);

    /** Sửa mô tả (null = xóa) và ghi lúc sửa. */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(value = "UPDATE product_location SET description=:description,updated_at=CURRENT_TIMESTAMP"
            + " WHERE product_location_id=:id", nativeQuery = true)
    int describe(@Param("id") int id, @Param("description") String description);

    /** Ảnh vị trí: chuỗi JSON [{"url","public_id"}], null = không có ảnh. */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("update ProductLocationEntity l set l.images = :images where l.productLocationId = :id")
    int setImages(@Param("id") int id, @Param("images") String images);
}
