package com.thors.module.warehouse.repository;

import com.thors.module.warehouse.entity.ShelfLevelEntity;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

/** Đọc / ghi bảng shelf_level (tầng kệ). Tầng ẩn = status INACTIVE (SQL_v4.1 bỏ cột is_active). */
@Transactional
public interface ShelfLevelRepository extends JpaRepository<ShelfLevelEntity, Integer> {
    /** Theo kệ, tầng cao ở trên (như sơ đồ kho). */
    List<ShelfLevelEntity> findAllByOrderByRackIdAscLevelNumberDesc();

    /** Một tầng, chỉ khi nó thuộc đúng kệ {@code rack}. */
    Optional<ShelfLevelEntity> findByShelfLevelIdAndRackId(int id, int rack);

    /** status = trạng thái đã chọn, hoặc INACTIVE khi ẩn tầng ({@link ShelfLevelEntity#stored}). */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("update ShelfLevelEntity t set t.levelNumber = :number, t.status = :status where t.shelfLevelId = :id")
    int update(@Param("id") int id, @Param("number") int number, @Param("status") String status);

    /** Tên tầng; null = hiển thị mã kệ + số tầng. */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("update ShelfLevelEntity t set t.levelName = :name where t.shelfLevelId = :id")
    int rename(@Param("id") int id, @Param("name") String name);
}
