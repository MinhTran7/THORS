package com.thors.module.warehouse.repository;

import com.thors.module.warehouse.entity.ProductUnitEntity;
import java.util.Collection;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

/**
 * Ghi sổ hàng lỗi (bảng product_unit). Các câu ghi thời điểm (in_at, defect_at, out_at...) viết SQL gốc để lấy
 * đúng đồng hồ DB như trước.
 */
@Transactional
public interface ProductUnitRepository extends JpaRepository<ProductUnitEntity, Integer> {
    @Query("select coalesce(max(u.seq), 0) from ProductUnitEntity u where u.detailId = :detail")
    int maxSeq(@Param("detail") int detail);

    /** Các dòng vừa thêm: ghi lúc nhập kho. */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(value = "UPDATE product_unit SET in_at=CURRENT_TIMESTAMP WHERE unit_id IN (:ids)", nativeQuery = true)
    int stampIn(@Param("ids") Collection<Integer> ids);

    /** Báo lỗi các chiếc {@code ids}. */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(value = "UPDATE product_unit SET defect_status='OPEN',defect_types=:types,defect_note=:note,"
            + "defect_source=:source,defect_photos=:photos,defect_by=:by,defect_at=CURRENT_TIMESTAMP"
            + " WHERE unit_id IN (:ids)", nativeQuery = true)
    int report(
            @Param("ids") Collection<Integer> ids,
            @Param("types") String types,
            @Param("note") String note,
            @Param("source") String source,
            @Param("photos") String photos,
            @Param("by") int by);

    /** Đóng các lỗi đang mở khi hàng rời kho (trả NCC / bán / mất). */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(value = "UPDATE product_unit SET status=:status,product_location_id=NULL,out_at=CURRENT_TIMESTAMP,"
            + "defect_status=:defectStatus,defect_resolved_at=CURRENT_TIMESTAMP,defect_resolve_note=:note,"
            + "updated_at=CURRENT_TIMESTAMP WHERE defect_status='OPEN' AND unit_id IN (:ids)", nativeQuery = true)
    int close(
            @Param("ids") Collection<Integer> ids,
            @Param("status") String status,
            @Param("defectStatus") String defectStatus,
            @Param("note") String note);

    /** "Sửa xong": chiếc lại bán được bình thường. */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(value = "UPDATE product_unit SET defect_status='FIXED',defect_resolved_by=:by,"
            + "defect_resolved_at=CURRENT_TIMESTAMP,defect_resolve_note=:note WHERE unit_id=:id AND defect_status='OPEN'",
            nativeQuery = true)
    int fix(@Param("id") int id, @Param("by") int by, @Param("note") String note);

    /** "Bỏ hẳn": chiếc thành Mất/hỏng. */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(value = "UPDATE product_unit SET status='LOST',product_location_id=NULL,note=:text,out_at=CURRENT_TIMESTAMP,"
            + "defect_status='DISCARDED',defect_resolved_by=:by,defect_resolved_at=CURRENT_TIMESTAMP,"
            + "defect_resolve_note=:reason,updated_at=CURRENT_TIMESTAMP WHERE unit_id=:id", nativeQuery = true)
    int discard(@Param("id") int id, @Param("text") String text, @Param("by") int by, @Param("reason") String reason);
}
