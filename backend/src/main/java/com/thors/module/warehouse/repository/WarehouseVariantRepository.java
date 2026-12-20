package com.thors.module.warehouse.repository;

import com.thors.module.warehouse.entity.WarehouseVariant;
import jakarta.persistence.LockModeType;
import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

/**
 * Đọc / ghi các cột Kho quản lý trong product_detail. Đổi tồn bằng một câu UPDATE có điều kiện (không đọc rồi
 * ghi), trả số dòng đổi: 0 = tồn vừa thay đổi / không đủ, người gọi báo lỗi.
 *
 * <p>Đọc tồn dùng {@link #stockOf} / {@link #lockStock}: trả thẳng con số trong DB, không lấy bản entity cũ còn
 * trong bộ nhớ đệm JPA (tồn có thể vừa bị module khác đổi bằng SQL trong cùng transaction).
 */
@Transactional
public interface WarehouseVariantRepository extends JpaRepository<WarehouseVariant, Integer> {
    /** Tồn hiện tại; trống = không có biến thể. */
    @Query("select v.stockQuantity from WarehouseVariant v where v.detailId = :detail")
    Optional<Integer> stockOf(@Param("detail") int detail);

    /** Tồn hiện tại và khóa dòng biến thể (SELECT ... FOR UPDATE) tới hết transaction. */
    @Query(value = "SELECT stock_quantity FROM product_detail WHERE detail_id=:detail FOR UPDATE", nativeQuery = true)
    Optional<Integer> lockStock(@Param("detail") int detail);

    /** Đọc và khóa dòng biến thể. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select v from WarehouseVariant v where v.detailId = :detail")
    Optional<WarehouseVariant> lockById(@Param("detail") int detail);

    /** Các biến thể chưa có mã vạch, khóa dòng (cấp mã lần lượt). */
    @Query(value = "SELECT detail_id FROM product_detail WHERE barcode IS NULL OR barcode='' ORDER BY detail_id FOR UPDATE",
            nativeQuery = true)
    List<Integer> lockMissingBarcodes();

    /** Số màu/size đang dùng mã vạch này (để tránh cấp trùng). */
    long countByBarcode(String barcode);

    /** Biến thể đang dùng có mã (không phân biệt hoa thường) — quét mã ở bảng chọn hàng. */
    @Query("select v.detailId from WarehouseVariant v where upper(v.barcode) = :code and v.status <> 'DELETED'")
    List<Integer> idsByBarcodeIgnoreCase(@Param("code") String code);

    /** Màu/size này của sản phẩm đã có chưa (không phân biệt hoa thường). */
    @Query("select count(v) from WarehouseVariant v where v.productId = :product"
            + " and lower(v.color) = lower(:color) and lower(v.size) = lower(:size)")
    long countSame(@Param("product") int product, @Param("color") String color, @Param("size") String size);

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
    @Query("update WarehouseVariant v set v.status = 'DELETED', v.onlineSalesEnabled = 0 where v.detailId = :detail")
    int softDelete(@Param("detail") int detail);

    /** Bỏ giá bán của màu/size này (giá trống) của sản phẩm. */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("update WarehouseVariant v set v.price = null where v.productId = :product"
            + " and lower(v.color) = lower(:color) and lower(v.size) = lower(:size)")
    int clearPrice(@Param("product") int product, @Param("color") String color, @Param("size") String size);

    /** Thêm lại màu/size đã xóa mềm: cho hiện lại. */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("update WarehouseVariant v set v.status = 'ACTIVE' where v.productId = :product"
            + " and lower(v.color) = lower(:color) and lower(v.size) = lower(:size) and v.status = 'DELETED'")
    int restore(@Param("product") int product, @Param("color") String color, @Param("size") String size);

    /** Đặt giá bán của một màu/size chưa bị xóa. */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("update WarehouseVariant v set v.price = :price where v.detailId = :detail and v.status <> 'DELETED'")
    int setPrice(@Param("detail") int detail, @Param("price") BigDecimal price);

    /** Gán mã vạch cho biến thể chưa có mã. */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("update WarehouseVariant v set v.barcode = :code where v.detailId = :detail"
            + " and (v.barcode is null or v.barcode = '')")
    int setMissingBarcode(@Param("detail") int detail, @Param("code") String code);
}
