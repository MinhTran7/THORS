package com.thors.module.sales.repository;

import com.thors.module.sales.entity.InStoreOrder;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

public interface InStoreOrderRepository extends JpaRepository<InStoreOrder, Integer> {

    // Lấy và khóa một đơn tại quầy theo id
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT o FROM InStoreOrder o WHERE o.orderId = :id AND o.orderType = 'In-Store'")
    Optional<InStoreOrder> lockById(@Param("id") int orderId);

    // Lấy và khóa một đơn theo request_key (hóa đơn chờ của một tab)
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT o FROM InStoreOrder o WHERE o.requestKey = :key")
    Optional<InStoreOrder> lockByRequestKey(@Param("key") String requestKey);

    // Tìm đơn theo request_key, không khóa (kiểm tra bấm thanh toán lặp lại)
    Optional<InStoreOrder> findByRequestKey(String requestKey);

    // Mã đơn đã có ai dùng chưa
    boolean existsByOrderNumber(String orderNumber);

    boolean existsByOrderIdAndOrderStatusAndRequestKeyStartingWith(int orderId, String status, String prefix);

    // Đơn này có đang chờ khách chuyển khoản không (không tính hóa đơn chờ của giỏ hàng)
    default boolean isAwaitingTransfer(int orderId) {
        return existsByOrderIdAndOrderStatusAndRequestKeyStartingWith(orderId, InStoreOrder.AWAITING_PAYMENT, InStoreOrder.SALE_KEY);
    }

    // Lấy và khóa các hóa đơn chờ không thao tác từ trước mốc "before" (giờ UTC)
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT o FROM InStoreOrder o WHERE o.requestKey LIKE CONCAT(:prefix, '%') AND o.orderDate < :before")
    List<InStoreOrder> lockIdleDrafts(@Param("prefix") String draftPrefix, @Param("before") LocalDateTime before);

    // Các đơn chờ chuyển khoản đã quá hạn giữ hàng (đơn cũ chưa có hạn thì tính từ lúc tạo)
    @Query("SELECT o FROM InStoreOrder o WHERE o.orderType = 'In-Store' AND o.orderStatus = 'AWAITING_PAYMENT' "
            + "AND o.requestKey LIKE CONCAT(:prefix, '%') "
            + "AND (o.paymentExpiresAt < :now OR (o.paymentExpiresAt IS NULL AND o.orderDate < :createdBefore))")
    List<InStoreOrder> findExpiredTransfers(@Param("prefix") String salePrefix, @Param("now") LocalDateTime now,
                                            @Param("createdBefore") LocalDateTime createdBefore);
}
