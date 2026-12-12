package com.thors.module.sales.service;

import com.thors.common.ApiException;
import com.thors.module.sales.entity.InStoreOrder;
import com.thors.module.sales.entity.InStoreOrderItem;
import com.thors.module.sales.repository.InStoreSalesRepository;
import com.thors.module.warehouse.repository.WarehouseStore;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.Optional;

@Service
public class InStoreSaleCompleter {

    private final InStoreSalesRepository repository;
    private final WarehouseStore warehouse;

    public InStoreSaleCompleter(InStoreSalesRepository repository, WarehouseStore warehouse) {
        this.repository = repository;
        this.warehouse = warehouse;
    }

    @Transactional
    public void complete(int orderId, String paymentMethod) {
        InStoreOrder order = lock(orderId)
                .orElseThrow(() -> new ApiException(404, "NOT_FOUND", "Không tìm thấy hóa đơn bán hàng tại quầy."));
        if (!order.isAwaitingPayment()) {
            throw new ApiException(400, "SALE_NOT_PENDING", "Hóa đơn không còn chờ thanh toán.");
        }
        finish(order, paymentMethod);
    }

    @Transactional
    public Optional<InStoreOrder> lockAwaiting(int orderId) {
        return lock(orderId).filter(InStoreOrder::isAwaitingPayment);
    }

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

    private Optional<InStoreOrder> lock(int orderId) {
        warehouse.lock();
        repository.flush();
        return repository.lockById(orderId);
    }

    private void finish(InStoreOrder order, String paymentMethod) {
        LocalDateTime now = LocalDateTime.now();
        String reason = "Bán tại cửa hàng " + order.orderNumber();
        repository.flush();
        for (InStoreOrderItem item : order.items()) {
            warehouse.sell(order.sellerId(), item.detailId(), item.quantity(), item.reservedQuantity(), item.orderItemId(),
                    "POS_OUT:item:" + item.orderItemId(), reason);
        }
        order.complete(paymentMethod, now);
        if (InStoreOrder.CASH.equals(paymentMethod) && order.totalAmount().signum() > 0) {
            repository.insertCashPayment(order.orderId(), order.totalAmount(), now);
        }
        repository.flush();
    }
}
