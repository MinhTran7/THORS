package com.thors.module.warehouse.repository;

import com.thors.module.warehouse.entity.WarehouseVariant;
import java.math.BigDecimal;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

/**
 * Ghi các cột Kho quản lý trong product_detail. Đổi tồn bằng một câu UPDATE có điều kiện (không đọc rồi ghi),
 * trả số dòng đổi: 0 = tồn vừa thay đổi / không đủ, người gọi báo lỗi.
 */
@Transactional
public interface WarehouseVariantRepository extends JpaRepository<WarehouseVariant, Integer> {
    /** Trừ tồn, chỉ khi còn đủ. */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("update WarehouseVariant v set v.stockQuantity = v.stockQuantity - :qty"
            + " where v.detailId = :detail and v.stockQuantity >= :qty")
    int take(@Param("detail") int detail, @Param("qty") int qty);

    /** Cộng tồn khi nhập, không vượt giới hạn số nguyên. */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("update WarehouseVariant v set v.stockQuantity = v.stockQuantity + :qty"
            + " where v.detailId = :detail and v.stockQuantity <= 2147483647 - :qty")
    int add(@Param("detail") int detail, @Param("qty") int qty);

    /** Kiểm kê: cộng/trừ chênh lệch, tồn không được âm. */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("update WarehouseVariant v set v.stockQuantity = v.stockQuantity + :diff"
            + " where v.detailId = :detail and v.stockQuantity + :diff >= 0")
    int adjust(@Param("detail") int detail, @Param("diff") int diff);

    /** Ngưỡng tồn tối thiểu; null = chưa thiết lập. */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("update WarehouseVariant v set v.minStockQuantity = :min where v.detailId = :detail")
    int setMinimum(@Param("detail") int detail, @Param("min") Integer min);

    /** Xóa mềm: ẩn khỏi kho và ngừng bán online, giữ lịch sử. */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("update WarehouseVariant v set v.status = 'DELETED', v.onlineSalesEnabled = false where v.detailId = :detail")
    int softDelete(@Param("detail") int detail);

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("update WarehouseVariant v set v.price = null where v.productId = :product"
            + " and lower(v.color) = lower(:color) and lower(v.size) = lower(:size)")
    int clearPrice(@Param("product") int product, @Param("color") String color, @Param("size") String size);

    /** Thêm lại màu/size đã xóa mềm: cho hiện lại. */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("update WarehouseVariant v set v.status = 'ACTIVE' where v.productId = :product"
            + " and lower(v.color) = lower(:color) and lower(v.size) = lower(:size) and v.status = 'DELETED'")
    int restore(@Param("product") int product, @Param("color") String color, @Param("size") String size);

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("update WarehouseVariant v set v.price = :price where v.detailId = :detail and v.status <> 'DELETED'")
    int setPrice(@Param("detail") int detail, @Param("price") BigDecimal price);

    /** Gán mã vạch cho biến thể chưa có mã. */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("update WarehouseVariant v set v.barcode = :code where v.detailId = :detail"
            + " and (v.barcode is null or v.barcode = '')")
    int setMissingBarcode(@Param("detail") int detail, @Param("code") String code);
}
