package com.thors.module.sales.service;

import com.thors.module.account.repository.AccountRepository;
import com.thors.module.sales.repository.InStoreSalesRepository.ExpiredTransfer;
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

    @Scheduled(fixedDelay = 60_000L, initialDelay = 60_000L)
    public void releaseIdleHolds() {
        try {
            int released = service.releaseIdleDrafts();
            if (released > 0) {
                log.info("Đã trả hàng của {} hóa đơn chờ quá lâu không thao tác", released);
            }
        } catch (RuntimeException e) {
            log.warn("Không trả được hàng của hóa đơn chờ: {}", e.toString());
        }
        try {
            for (ExpiredTransfer expired : service.findExpiredTransfers()) {
                try {
                    accounts.byId(expired.sellerId()).ifPresent(seller -> service.expireTransfer(seller, expired.orderId()));
                } catch (RuntimeException e) {
                    log.warn("Không hủy được đơn chờ chuyển khoản {}: {}", expired.orderId(), e.toString());
                }
            }
        } catch (RuntimeException e) {
            log.warn("Không tìm được đơn chờ chuyển khoản quá hạn: {}", e.toString());
        }
    }
}
