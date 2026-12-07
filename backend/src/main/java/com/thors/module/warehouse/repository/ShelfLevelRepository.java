package com.thors.module.warehouse.repository;

import com.thors.module.warehouse.entity.ShelfLevelEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

/** Ghi bảng shelf_level (tầng kệ). */
@Transactional
public interface ShelfLevelRepository extends JpaRepository<ShelfLevelEntity, Integer> {
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("update ShelfLevelEntity t set t.levelNumber = :number, t.status = :status, t.isActive = :active"
            + " where t.shelfLevelId = :id")
    int update(
            @Param("id") int id,
            @Param("number") int number,
            @Param("status") String status,
            @Param("active") boolean active);

    /** Tên tầng; null = hiển thị mã kệ + số tầng. */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("update ShelfLevelEntity t set t.levelName = :name where t.shelfLevelId = :id")
    int rename(@Param("id") int id, @Param("name") String name);
}
