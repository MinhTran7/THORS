package com.thors.module.sales.service;

import com.thors.module.account.repository.AccountRepository;
import com.thors.module.sales.entity.InStoreOrder;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
public class InStoreSalesScheduler {

    private static final Logger log = LoggerFactory.getLogger(InStoreSalesScheduler.class);

    private final InStoreSalesService service;
    private final AccountRepository accounts;

    public InStoreSalesScheduler(InStoreSalesService service, AccountRepository accounts) {
        this.service = service;
        this.accounts = accounts;
    }

    // Mỗi phút: trả hàng của hóa đơn chờ bị bỏ quên và hủy các đơn chờ chuyển khoản đã quá hạn
    @Scheduled(fixedDelay = 60_000L, initialDelay = 60_000L)
    public void releaseIdleHolds() {
        try {
            int released = service.releaseIdleDrafts();
            if (released > 0) {
                log.info("Đã trả hàng của {} hóa đơn chờ quá lâu không thao tác", released);
            }
            for (InStoreOrder order : service.findExpiredTransfers()) {
                expire(order);
            }
        } catch (RuntimeException e) {
            log.warn("Không trả được hàng đang giữ quá hạn: {}", e.toString());
        }
    }

    // Hủy một đơn chờ chuyển khoản quá hạn; lỗi ở đơn này không làm dừng các đơn khác
    private void expire(InStoreOrder order) {
        try {
            accounts.byId(order.sellerId()).ifPresent(seller -> service.expireTransfer(seller, order.orderId()));
        } catch (RuntimeException e) {
            log.warn("Không hủy được đơn chờ chuyển khoản {}: {}", order.orderId(), e.toString());
        }
    }
}
