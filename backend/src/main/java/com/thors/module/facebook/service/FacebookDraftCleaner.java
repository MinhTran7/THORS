package com.thors.module.facebook.service;

import com.thors.module.facebook.repository.FacebookOrderRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Mỗi phút: nhả hàng của các hóa đơn Facebook đang soạn (đơn nháp 'fb-draft:') không ai sửa quá
 * {@link FacebookService#DRAFT_HOLD_MINUTES} phút, để khách bỏ chat giữa chừng không làm treo hàng.
 */
@Component
public class FacebookDraftCleaner {

    private static final Logger log = LoggerFactory.getLogger(FacebookDraftCleaner.class);

    private final FacebookOrderRepository orders;

    public FacebookDraftCleaner(FacebookOrderRepository orders) {
        this.orders = orders;
    }

    @Scheduled(fixedDelay = 60 * 1000L, initialDelay = 60 * 1000L)
    @Transactional
    public void releaseExpiredDrafts() {
        try {
            int released = orders.deleteExpiredDrafts(FacebookService.DRAFT_HOLD_MINUTES);
            if (released > 0) log.info("Đã nhả hàng của {} hóa đơn Facebook đang soạn quá hạn", released);
        } catch (RuntimeException e) {
            log.warn("Không nhả được hóa đơn Facebook quá hạn: {}", e.toString());
        }
    }
}
