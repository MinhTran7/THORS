package com.thors.module.warehouse.repository;

import com.thors.module.warehouse.entity.RackEntity;
import java.math.BigDecimal;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

/**
 * Ghi bảng rack. Mỗi UPDATE chạy ngay một câu rồi xóa bộ nhớ đệm JPA, để các câu đọc sau (JdbcTemplate
 * hay JPA) trong cùng transaction thấy giá trị mới.
 */
@Transactional
public interface RackRepository extends JpaRepository<RackEntity, Integer> {
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("update RackEntity r set r.rackCode = :code, r.zone = :zone, r.coordinateX = :x, r.coordinateY = :y,"
            + " r.isActive = :active where r.rackId = :id")
    int update(
            @Param("id") int id,
            @Param("code") String code,
            @Param("zone") String zone,
            @Param("x") BigDecimal x,
            @Param("y") BigDecimal y,
            @Param("active") boolean active);

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("update RackEntity r set r.coordinateX = :x, r.coordinateY = :y where r.rackId = :id")
    int moveTo(@Param("id") int id, @Param("x") BigDecimal x, @Param("y") BigDecimal y);
}
