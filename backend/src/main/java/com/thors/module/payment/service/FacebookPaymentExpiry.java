package com.thors.module.payment.service;

import com.thors.common.ApiException;
import com.thors.module.account.repository.AccountRepository;
import com.thors.module.facebook.repository.FacebookOrderRepository;
import com.thors.module.order.repository.OrderRepository;
import com.thors.module.order.service.OrderService;
import com.thors.module.order.service.OrderStatus;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Việc nền cho đơn Facebook chuyển khoản:
 * <ul>
 *   <li>Mỗi phút: khách đã trả tiền thì tự xác nhận đơn (trừ kho, sang "Chờ lấy hàng", nhắn Messenger), kể cả khi
 *       nhân viên đã đóng hộp thoại QR trên Facebook POS.
 *   <li>Mỗi 5 phút: hủy đơn quá hạn, sau khi đã hỏi PayOS là khách thật sự chưa trả tiền.
 * </ul>
 */
@Component
public class FacebookPaymentExpiry {
    private static final Logger log = LoggerFactory.getLogger(FacebookPaymentExpiry.class);

    private final OrderRepository orders;
    private final OrderService orderService;
    private final PayOSService payos;
    private final FacebookOrderRepository facebookOrders;
    private final AccountRepository accounts;

    public FacebookPaymentExpiry(OrderRepository orders, OrderService orderService, PayOSService payos,
            FacebookOrderRepository facebookOrders, AccountRepository accounts) {
        this.orders = orders;
        this.orderService = orderService;
        this.payos = payos;
        this.facebookOrders = facebookOrders;
        this.accounts = accounts;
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

    /**
     * Mỗi phút: hỏi PayOS các đơn Facebook chuyển khoản đang chờ xác nhận; đã trả tiền thì xác nhận bằng đúng hàm
     * xác nhận của module Order (như khi chủ shop bấm "Xác nhận đơn"). Hộp thoại QR vừa xác nhận trước thì bỏ qua.
     */
    @Scheduled(fixedDelay = 60 * 1000L, initialDelay = 30 * 1000L)
    public void confirmPaid() {
        try {
            for (var pending : facebookOrders.pendingFacebookTransfers()) {
                int orderId = pending.orderId();
                try {
                    var actor = accounts.byId(pending.actorId()).orElse(null);
                    if (actor == null) continue;
                    if (!Boolean.TRUE.equals(payos.checkPaymentStatus(actor, orderId).get("paid"))) continue;
                    orderService.changeStatus(actor, orderId, OrderStatus.AWAITING_PICKUP, null, null, null, null, null);
                    log.info("Đơn Facebook #{} đã được thanh toán, tự xác nhận đơn", orderId);
                } catch (ApiException e) {
                    // ORDER_TRANSITION / ORDER_STATE: hộp thoại QR hoặc chủ shop vừa xác nhận trước, không cần làm gì
                    if (!"ORDER_TRANSITION".equals(e.code) && !"ORDER_STATE".equals(e.code))
                        log.warn("Không tự xác nhận được đơn Facebook #{}: {}", orderId, e.getMessage());
                } catch (RuntimeException e) {
                    log.warn("Không tự xác nhận được đơn Facebook #{}: {}", orderId, e.getMessage());
                }
            }
        } catch (RuntimeException e) {
            log.warn("Không lấy được đơn Facebook chờ xác nhận: {}", e.getClass().getSimpleName());
        }
    }
}
