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
    String COUNTED_ORDER = "order_status NOT IN ('CANCELLED', 'REJECTED', 'EXPIRED')";

    List<Promotion> findAllByOrderByPromotionIdDesc();

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select p from Promotion p where p.promotionId = :id")
    Optional<Promotion> lockById(@Param("id") int id);

    @Query("select p from Promotion p where p.applyScope = 'ORDER' and p.status = 'ACTIVE' and p.endDate > :now"
            + " order by p.endDate, p.promotionId desc")
    List<Promotion> findAvailableVouchers(@Param("now") LocalDateTime now);

    @Query("select p from Promotion p where p.applyScope = 'PRODUCT' and p.status = 'ACTIVE'"
            + " and p.startDate <= :now and p.endDate > :now order by p.promotionId desc")
    List<Promotion> findRunningProductPromotions(@Param("now") LocalDateTime now);

    @Query("select p from Promotion p join p.productIds pid where p.applyScope = 'PRODUCT' and p.status = 'ACTIVE'"
            + " and p.startDate <= :now and p.endDate > :now and pid = :productId order by p.promotionId desc")
    List<Promotion> findRunningForProduct(@Param("productId") int productId, @Param("now") LocalDateTime now,
                                          Pageable page);

    default Optional<Promotion> findRunningProductPromotion(int productId, LocalDateTime now) {
        return findRunningForProduct(productId, now, PageRequest.of(0, 1)).stream().findFirst();
    }

    @Query("select distinct p from Promotion p join p.productIds pid where p.applyScope = 'PRODUCT'"
            + " and p.status = 'ACTIVE' and p.promotionId <> :excludeId and p.startDate < :end and p.endDate > :start"
            + " and pid in :productIds order by p.promotionId")
    List<Promotion> findOverlapping(@Param("excludeId") int excludeId, @Param("productIds") List<Integer> productIds,
                                    @Param("start") LocalDateTime start, @Param("end") LocalDateTime end);

    default Optional<Promotion> findOverlappingProductPromotion(int excludeId, List<Integer> productIds,
                                                                LocalDateTime start, LocalDateTime end) {
        if (productIds.isEmpty()) return Optional.empty();
        return findOverlapping(excludeId, productIds, start, end).stream().findFirst();
    }

    @Query(nativeQuery = true, value = "SELECT promotion_id FROM promotion FOR UPDATE")
    List<Integer> lockForWrite();

    @Query(nativeQuery = true, value = "SELECT COUNT(*) FROM product WHERE status = 'ACTIVE' AND product_id IN (:ids)")
    int countActiveProducts(@Param("ids") List<Integer> productIds);

    @Query(nativeQuery = true,
            value = "SELECT COUNT(*) FROM orders WHERE promotion_id = :id AND " + COUNTED_ORDER + " FOR SHARE")
    int countUsage(@Param("id") int promotionId);

    @Query(nativeQuery = true, value = "SELECT COUNT(*) FROM orders WHERE promotion_id = :id AND user_id = :userId AND "
            + COUNTED_ORDER + " FOR SHARE")
    int countUsageBy(@Param("id") int promotionId, @Param("userId") int userId);

    default boolean hasUsed(int promotionId, int userId) {
        return countUsageBy(promotionId, userId) > 0;
    }

    @Query(nativeQuery = true, value = "SELECT DISTINCT promotion_id FROM orders WHERE user_id = :userId"
            + " AND promotion_id IS NOT NULL AND " + COUNTED_ORDER)
    List<Integer> findUsedPromotionIds(@Param("userId") int userId);

    @Query(nativeQuery = true, value = "SELECT (SELECT COUNT(*) FROM orders WHERE promotion_id = :id)"
            + " + (SELECT COUNT(*) FROM order_item WHERE promotion_id = :id)")
    int countLinkedOrders(@Param("id") int promotionId);

    default boolean hasOrders(int promotionId) {
        return countLinkedOrders(promotionId) > 0;
    }
}
