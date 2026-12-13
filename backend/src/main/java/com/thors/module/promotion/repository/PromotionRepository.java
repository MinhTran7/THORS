package com.thors.module.promotion.repository;

import com.thors.module.promotion.entity.Promotion;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

public interface PromotionRepository extends JpaRepository<Promotion, Integer> {
    // Điều kiện đơn được tính là đã dùng khuyến mãi (không tính đơn hủy, bị từ chối, hết hạn)
    String COUNTED_ORDER = "order_status NOT IN ('CANCELLED', 'REJECTED', 'EXPIRED')";

    // Tất cả khuyến mãi, mới nhất trước
    List<Promotion> findAllByOrderByPromotionIdDesc();

    // Lấy và khóa một khuyến mãi
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select p from Promotion p where p.promotionId = :id")
    Optional<Promotion> lockById(@Param("id") int id);

    // Mã giảm giá đang bật và chưa kết thúc
    @Query("select p from Promotion p where p.applyScope = 'ORDER' and p.status = 'ACTIVE' and p.endDate > :now"
            + " order by p.endDate, p.promotionId desc")
    List<Promotion> findAvailableVouchers(@Param("now") LocalDateTime now);

    // Các khuyến mãi sản phẩm đang chạy
    @Query("select p from Promotion p where p.applyScope = 'PRODUCT' and p.status = 'ACTIVE'"
            + " and p.startDate <= :now and p.endDate > :now order by p.promotionId desc")
    List<Promotion> findRunningProductPromotions(@Param("now") LocalDateTime now);

    // Khuyến mãi đang chạy của một sản phẩm
    @Query("select p from Promotion p join p.productIds pid where p.applyScope = 'PRODUCT' and p.status = 'ACTIVE'"
            + " and p.startDate <= :now and p.endDate > :now and pid = :productId order by p.promotionId desc")
    List<Promotion> findRunningForProduct(@Param("productId") int productId, @Param("now") LocalDateTime now,
                                          Pageable page);

    // Khuyến mãi đang chạy của một sản phẩm (lấy cái mới nhất)
    default Optional<Promotion> findRunningProductPromotion(int productId, LocalDateTime now) {
        return findRunningForProduct(productId, now, PageRequest.of(0, 1)).stream().findFirst();
    }

    // Khuyến mãi sản phẩm khác đang bật có chung sản phẩm và giao thời gian
    @Query("select distinct p from Promotion p join p.productIds pid where p.applyScope = 'PRODUCT'"
            + " and p.status = 'ACTIVE' and p.promotionId <> :excludeId and p.startDate < :end and p.endDate > :start"
            + " and pid in :productIds order by p.promotionId")
    List<Promotion> findOverlapping(@Param("excludeId") int excludeId, @Param("productIds") List<Integer> productIds,
                                    @Param("start") LocalDateTime start, @Param("end") LocalDateTime end);

    // Khuyến mãi đầu tiên bị trùng (nếu có)
    default Optional<Promotion> findOverlappingProductPromotion(int excludeId, List<Integer> productIds,
                                                                LocalDateTime start, LocalDateTime end) {
        if (productIds.isEmpty()) return Optional.empty();
        return findOverlapping(excludeId, productIds, start, end).stream().findFirst();
    }

    // Khóa bảng khuyến mãi để hai người không cùng tạo khuyến mãi trùng sản phẩm
    @Query(nativeQuery = true, value = "SELECT promotion_id FROM promotion FOR UPDATE")
    List<Integer> lockForWrite();

    // Số sản phẩm còn bán trong danh sách
    @Query(nativeQuery = true, value = "SELECT COUNT(*) FROM product WHERE status = 'ACTIVE' AND product_id IN (:ids)")
    int countActiveProducts(@Param("ids") List<Integer> productIds);

    // Số lượt đã dùng khuyến mãi
    @Query(nativeQuery = true,
            value = "SELECT COUNT(*) FROM orders WHERE promotion_id = :id AND " + COUNTED_ORDER + " FOR SHARE")
    int countUsage(@Param("id") int promotionId);

    // Số lượt một khách đã dùng khuyến mãi
    @Query(nativeQuery = true, value = "SELECT COUNT(*) FROM orders WHERE promotion_id = :id AND user_id = :userId AND "
            + COUNTED_ORDER + " FOR SHARE")
    int countUsageBy(@Param("id") int promotionId, @Param("userId") int userId);

    // Khách đã dùng khuyến mãi này chưa
    default boolean hasUsed(int promotionId, int userId) {
        return countUsageBy(promotionId, userId) > 0;
    }

    // Các khuyến mãi khách đã dùng
    @Query(nativeQuery = true, value = "SELECT DISTINCT promotion_id FROM orders WHERE user_id = :userId"
            + " AND promotion_id IS NOT NULL AND " + COUNTED_ORDER)
    List<Integer> findUsedPromotionIds(@Param("userId") int userId);

    // Số đơn / dòng hàng có gắn khuyến mãi này
    @Query(nativeQuery = true, value = "SELECT (SELECT COUNT(*) FROM orders WHERE promotion_id = :id)"
            + " + (SELECT COUNT(*) FROM order_item WHERE promotion_id = :id)")
    int countLinkedOrders(@Param("id") int promotionId);

    // Khuyến mãi đã có đơn dùng chưa (có thì không cho xóa)
    default boolean hasOrders(int promotionId) {
        return countLinkedOrders(promotionId) > 0;
    }
}
