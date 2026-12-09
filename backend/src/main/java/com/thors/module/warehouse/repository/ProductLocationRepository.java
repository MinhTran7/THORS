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

    List<ProductLocationEntity> findAllByOrderByProductLocationId();

    /** Các vị trí của một biến thể: đang có hàng trước. */
    List<ProductLocationEntity> findByDetailIdOrderByQuantityDescProductLocationId(int detail);

    /** Số hàng đang ở tầng này (tổng quantity các vị trí). */
    @Query("select coalesce(sum(l.quantity), 0) from ProductLocationEntity l where l.shelfLevelId = :shelf")
    long quantityOnTier(@Param("shelf") int shelf);

    /** Cộng/trừ số lượng ở một vị trí (không cho âm); trả số dòng đổi, 0 = vị trí không đủ hàng. */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(value = "UPDATE product_location SET quantity=quantity+:delta,updated_at=CURRENT_TIMESTAMP"
            + " WHERE product_location_id=:id AND quantity+:delta>=0", nativeQuery = true)
    int change(@Param("id") int id, @Param("delta") int delta);

    /** Các kệ đang có hàng của một màu/size, kệ nhiều hàng nhất trước; khóa dòng tới hết transaction. */
    @Query(value = "SELECT product_location_id,quantity FROM product_location WHERE detail_id=:detail AND quantity>0"
            + " ORDER BY quantity DESC,product_location_id FOR UPDATE", nativeQuery = true)
    List<Object[]> lockStocked(@Param("detail") int detail);

    /** Tổng số đang nằm trên các kệ của một màu/size. */
    @Query("select coalesce(sum(l.quantity), 0) from ProductLocationEntity l where l.detailId = :detail")
    long shelved(@Param("detail") int detail);

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("update ProductLocationEntity l set l.description = :description where l.productLocationId = :id")
    int setDescription(@Param("id") int id, @Param("description") String description);

    /** Sửa mô tả (null = xóa) và ghi lúc sửa. */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(value = "UPDATE product_location SET description=:description,updated_at=CURRENT_TIMESTAMP"
            + " WHERE product_location_id=:id", nativeQuery = true)
    int describe(@Param("id") int id, @Param("description") String description);
}
