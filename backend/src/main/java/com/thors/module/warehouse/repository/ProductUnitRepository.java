package com.thors.module.warehouse.repository;

import com.thors.module.warehouse.entity.ProductUnitEntity;
import java.util.Collection;
import java.util.List;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

/**
 * Đọc / ghi sổ hàng lỗi (bảng product_unit). Nội dung lỗi nằm trong cột JSON defect_info (SQL_v4.1); chuỗi JSON
 * do {@link ProductUnits} dựng sẵn, các câu ở đây chỉ ghi nguyên chuỗi đó.
 */
@Transactional
public interface ProductUnitRepository extends JpaRepository<ProductUnitEntity, Integer> {
    /** defect_info (chuỗi JSON) của một chiếc lỗi. */
    interface Info {
        Integer getUnitId();

        String getDefectInfo();
    }

    /** Số thứ tự lớn nhất đã dùng của các dòng hàng lỗi của màu/size (0 nếu chưa có). */
    @Query("select coalesce(max(u.seq), 0) from ProductUnitEntity u where u.detailId = :detail")
    int maxSeq(@Param("detail") int detail);

    /** Số chiếc của biến thể đang ở một trạng thái lỗi (OPEN = đang báo lỗi, chưa xử lý). */
    long countByDetailIdAndDefectStatus(int detail, String defectStatus);

    /** Các chiếc đang lỗi của biến thể, báo sớm nhất trước (unit_id tăng theo lúc báo). */
    @Query("select u.unitId from ProductUnitEntity u where u.detailId = :detail and u.defectStatus = 'OPEN'"
            + " order by u.unitId")
    List<Integer> openIds(@Param("detail") int detail, Pageable limit);

    @Query(value = "SELECT unit_id AS unitId,defect_info AS defectInfo FROM product_unit WHERE unit_id IN (:ids)",
            nativeQuery = true)
    /** defect_info của nhiều chiếc lỗi cùng lúc. */
    List<Info> info(@Param("ids") Collection<Integer> ids);

    /** Mọi nội dung lỗi khác nhau đã ghi (để lấy lại các tên lỗi tự gõ). */
    @Query(value = "SELECT DISTINCT defect_info FROM product_unit WHERE defect_info IS NOT NULL", nativeQuery = true)
    List<String> distinctInfo();

    /** Báo lỗi các chiếc {@code ids}. */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(value = "UPDATE product_unit SET defect_status='OPEN',defect_info=:info WHERE unit_id IN (:ids)",
            nativeQuery = true)
    int report(@Param("ids") Collection<Integer> ids, @Param("info") String info);

    /** Đóng các lỗi đang mở khi hàng rời kho (trả NCC / bán / mất). */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(value = "UPDATE product_unit SET status=:status,product_location_id=NULL,defect_status=:defectStatus,"
            + "defect_info=:info,updated_at=CURRENT_TIMESTAMP WHERE defect_status='OPEN' AND unit_id IN (:ids)",
            nativeQuery = true)
    int close(
            @Param("ids") Collection<Integer> ids,
            @Param("status") String status,
            @Param("defectStatus") String defectStatus,
            @Param("info") String info);

    /** "Sửa xong": chiếc lại bán được bình thường. */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(value = "UPDATE product_unit SET defect_status='FIXED',defect_info=:info"
            + " WHERE unit_id=:id AND defect_status='OPEN'", nativeQuery = true)
    int fix(@Param("id") int id, @Param("info") String info);

    /** "Bỏ hẳn": chiếc thành Mất/hỏng. */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(value = "UPDATE product_unit SET status='LOST',product_location_id=NULL,note=:text,"
            + "defect_status='DISCARDED',defect_info=:info,updated_at=CURRENT_TIMESTAMP WHERE unit_id=:id",
            nativeQuery = true)
    int discard(@Param("id") int id, @Param("text") String text, @Param("info") String info);
}
