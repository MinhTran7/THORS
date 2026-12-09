package com.thors.module.warehouse.repository;

import com.thors.module.warehouse.entity.WarehouseMedia;
import java.util.Collection;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

/** Ảnh của Kho trong bảng media (LOCATION: ảnh vị trí, UNIT_DEFECT: ảnh báo lỗi). */
@Transactional
public interface WarehouseMediaRepository extends JpaRepository<WarehouseMedia, Integer> {
    /** Ảnh còn hiệu lực của một chủ ảnh, theo thứ tự thêm. */
    List<WarehouseMedia> findByOwnerTypeAndOwnerIdAndDeletedAtIsNullOrderByMediaId(String type, int owner);

    /** Ảnh còn hiệu lực của mọi chủ ảnh một loại (ảnh vị trí cho sơ đồ kho). */
    List<WarehouseMedia> findByOwnerTypeAndDeletedAtIsNullOrderByMediaId(String type);

    /** Ảnh còn hiệu lực của nhiều chủ ảnh (ảnh của các chiếc lỗi đang hiện). */
    List<WarehouseMedia> findByOwnerTypeAndOwnerIdInAndDeletedAtIsNullOrderByMediaId(String type, Collection<Integer> owners);

    /** Xóa mềm các ảnh {@code ids}; giờ xóa theo đồng hồ DB. */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(value = "UPDATE media SET deleted_at=CURRENT_TIMESTAMP WHERE media_id IN (:ids) AND deleted_at IS NULL",
            nativeQuery = true)
    int softDelete(@Param("ids") Collection<Integer> ids);

    /**
     * Gắn một ảnh cho nhiều chiếc lỗi cùng lúc (một câu INSERT ... SELECT, không thêm từng dòng): báo N chiếc
     * lỗi kèm ảnh thì mỗi chiếc đều có ảnh đó, như cột defect_photos trước đây.
     */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(value = "INSERT INTO media(owner_type,owner_id,url,cloud_public_id,uploaded_by)"
            + " SELECT 'UNIT_DEFECT',u.unit_id,:url,:publicId,:by FROM product_unit u WHERE u.unit_id IN (:units)",
            nativeQuery = true)
    int attachToUnits(
            @Param("units") Collection<Integer> units,
            @Param("url") String url,
            @Param("publicId") String publicId,
            @Param("by") int by);
}
