package com.thors.module.warehouse.repository;

import com.thors.module.warehouse.entity.RackEntity;
import java.math.BigDecimal;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

/**
 * Đọc / ghi bảng rack. Mỗi UPDATE chạy ngay một câu rồi xóa bộ nhớ đệm JPA, để các câu đọc sau (JdbcTemplate
 * hay JPA) trong cùng transaction thấy giá trị mới.
 */
@Transactional
public interface RackRepository extends JpaRepository<RackEntity, Integer> {
    /** Mọi kệ, theo mã kệ. */
    List<RackEntity> findAllByOrderByRackCode();

    /** Mọi kệ, theo id (thứ tự tạo). */
    List<RackEntity> findAllByOrderByRackId();

    /** Kệ đang dùng trước, rồi theo mã kệ (xếp gọn kho). */
    List<RackEntity> findAllByOrderByIsActiveDescRackCodeAscRackIdAsc();

    /** Mã kệ đã có ở kệ khác chưa (không phân biệt hoa thường). */
    @Query("select count(r) from RackEntity r where lower(r.rackCode) = lower(:code) and r.rackId <> :except")
    long countSameCode(@Param("code") String code, @Param("except") int except);

    /** Sửa kệ: mã, khu, tọa độ, đang dùng (1) hay ẩn (0). */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("update RackEntity r set r.rackCode = :code, r.zone = :zone, r.coordinateX = :x, r.coordinateY = :y,"
            + " r.isActive = :active where r.rackId = :id")
    int update(
            @Param("id") int id,
            @Param("code") String code,
            @Param("zone") String zone,
            @Param("x") BigDecimal x,
            @Param("y") BigDecimal y,
            @Param("active") int active);

    /** Dời kệ tới tọa độ mới trên sơ đồ. */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("update RackEntity r set r.coordinateX = :x, r.coordinateY = :y where r.rackId = :id")
    int moveTo(@Param("id") int id, @Param("x") BigDecimal x, @Param("y") BigDecimal y);
}
