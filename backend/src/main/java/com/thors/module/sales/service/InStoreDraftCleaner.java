package com.thors.module.sales.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;

// Hóa đơn chờ giữ hàng đến khi thanh toán hoặc đóng tab. Lưới an toàn: tab trên trình duyệt chỉ sống 24 giờ,
// nên hóa đơn chờ không được sửa trong 24 giờ (trình duyệt bị xóa dữ liệu, đổi máy...) thì nhả hàng
@Component
public class InStoreDraftCleaner {

    static final int STALE_HOURS = 24;

    private static final Logger log = LoggerFactory.getLogger(InStoreDraftCleaner.class);

    private final InStoreSalesService service;

    public InStoreDraftCleaner(InStoreSalesService service) {
        this.service = service;
    }

    @Scheduled(fixedDelay = 15 * 60 * 1000, initialDelay = 60 * 1000)
    public void releaseStale() {
        try {
            int released = service.releaseStaleDrafts(LocalDateTime.now().minusHours(STALE_HOURS));
            if (released > 0) {
                log.info("Đã nhả hàng của {} hóa đơn chờ tại quầy bị bỏ quên", released);
            }
        } catch (RuntimeException ex) {
            log.warn("Không dọn được hóa đơn chờ tại quầy: {}", ex.getMessage());
        }
    }
}
