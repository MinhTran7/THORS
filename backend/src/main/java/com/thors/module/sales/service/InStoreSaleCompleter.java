package com.thors.module.sales.service;

import com.thors.common.ApiException;
import com.thors.module.promotion.service.ShopTime;
import com.thors.module.sales.entity.InStoreOrder;
import com.thors.module.sales.entity.InStoreOrderItem;
import com.thors.module.sales.repository.InStoreOrderRepository;
import com.thors.module.sales.repository.InStoreSalesRepository;
import com.thors.module.warehouse.repository.WarehouseStore;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

@Service
public class InStoreSaleCompleter {

    private final InStoreOrderRepository orders;
    private final InStoreSalesRepository sales;
    private final WarehouseStore warehouse;

    public InStoreSaleCompleter(InStoreOrderRepository orders, InStoreSalesRepository sales, WarehouseStore warehouse) {
        this.orders = orders;
        this.sales = sales;
        this.warehouse = warehouse;
    }

    // Chốt một đơn đang chờ thanh toán (dùng cho tiền mặt): trừ kho, chuyển sang hoàn tất
    @Transactional
    public void complete(int orderId, String paymentMethod) {
        InStoreOrder order = lock(orderId).orElseThrow(InStoreSaleCompleter::notFound);
        if (!order.isAwaitingPayment()) {
            throw new ApiException(400, "SALE_NOT_PENDING", InStoreSalesService.BAD_DATA);
        }
        finish(order, paymentMethod);
    }

    // Khóa đơn để sửa, chỉ trả về khi đơn vẫn đang chờ thanh toán
    @Transactional
    public Optional<InStoreOrder> lockAwaiting(int orderId) {
        return lock(orderId).filter(InStoreOrder::isAwaitingPayment);
    }

    // payOS báo khách đã chuyển khoản: chốt đơn; nếu đơn đã bị hủy thì đánh dấu chờ hoàn tiền
    @Transactional
    public void onTransferPaid(int orderId) {
        lock(orderId).ifPresent(order -> {
            if (order.isAwaitingPayment()) {
                finish(order, InStoreOrder.TRANSFER);
            } else if (order.isCancelled()) {
                order.markRefundPending();
            }
        });
    }

    // Khóa kho trước rồi mới khóa đơn (luôn cùng thứ tự để không bị deadlock)
    private Optional<InStoreOrder> lock(int orderId) {
        warehouse.lock();
        orders.flush();
        return orders.lockById(orderId);
    }

    // Trừ kho từng dòng hàng rồi chốt đơn; tiền mặt thì ghi thêm một lần thanh toán thành công
    private void finish(InStoreOrder order, String paymentMethod) {
        LocalDateTime now = ShopTime.nowUtc();
        int orderId = order.orderId();
        String reason = "Bán tại cửa hàng " + order.orderNumber();
        orders.flush();
        for (InStoreOrderItem item : List.copyOf(order.items())) {
            warehouse.sell(order.sellerId(), item.detailId(), item.quantity(), item.reservedQuantity(), item.orderItemId(),
                    "POS_OUT:item:" + item.orderItemId(), reason);
        }
        // Kho trừ hàng bằng câu lệnh xóa bộ nhớ đệm JPA, nên phải đọc lại đơn trước khi sửa
        InStoreOrder sold = orders.lockById(orderId).orElseThrow(InStoreSaleCompleter::notFound);
        sold.complete(paymentMethod, now);
        if (InStoreOrder.CASH.equals(paymentMethod) && sold.totalAmount().signum() > 0) {
            sales.insertCashPayment(orderId, sold.totalAmount(), now);
        }
        orders.flush();
    }

    // Lỗi 404 khi không thấy hóa đơn
    private static ApiException notFound() {
        return new ApiException(404, "NOT_FOUND", InStoreSalesService.BAD_DATA);
    }
}
