package com.thors.module.payment.service;

import com.thors.module.order.repository.OrderRepository;
import com.thors.module.order.service.OrderService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Mỗi 5 phút: hủy đơn Facebook chuyển khoản quá hạn, sau khi đã hỏi PayOS là khách thật sự chưa trả tiền. */
@Component
public class FacebookPaymentExpiry {
    private static final Logger log = LoggerFactory.getLogger(FacebookPaymentExpiry.class);

    private final OrderRepository orders;
    private final OrderService orderService;
    private final PayOSService payos;

    public FacebookPaymentExpiry(OrderRepository orders, OrderService orderService, PayOSService payos) {
        this.orders = orders;
        this.orderService = orderService;
        this.payos = payos;
    }

    @Scheduled(fixedDelay = 5 * 60 * 1000L, initialDelay = 45 * 1000L)
    public void run() {
        try {
            for (int orderId : orders.overdueFacebookTransferOrders()) {
                try {
                    if (payos.isSurelyUnpaid(orderId) && orderService.expireUnpaidFacebookOrder(orderId))
                        log.info("Đơn Facebook #{} quá hạn thanh toán, đã hủy", orderId);
                } catch (RuntimeException e) {
                    log.warn("Không xử lý được đơn quá hạn #{}: {}", orderId, e.getMessage());
                }
            }
        } catch (RuntimeException e) {
            log.warn("Không lấy được đơn Facebook quá hạn: {}", e.getClass().getSimpleName());
        }
    }
}
