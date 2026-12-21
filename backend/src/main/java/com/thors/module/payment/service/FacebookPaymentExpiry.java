package com.thors.module.payment.service;

import com.thors.common.ApiException;
import com.thors.module.account.repository.AccountRepository;
import com.thors.module.facebook.repository.FacebookOrderRepository;
import com.thors.module.notification.service.NotificationPublisher;
import com.thors.module.notification.service.NotificationTypes;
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
 *       nhân viên đã đóng hộp thoại QR trên Facebook POS; rồi báo người tạo đơn là khách đã chuyển khoản.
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
    private final NotificationPublisher notifications;

    public FacebookPaymentExpiry(OrderRepository orders, OrderService orderService, PayOSService payos,
            FacebookOrderRepository facebookOrders, AccountRepository accounts, NotificationPublisher notifications) {
        this.orders = orders;
        this.orderService = orderService;
        this.payos = payos;
        this.facebookOrders = facebookOrders;
        this.accounts = accounts;
        this.notifications = notifications;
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
                    var detail = orderService.changeStatus(actor, orderId, OrderStatus.AWAITING_PICKUP, null, null, null, null, null);
                    log.info("Đơn Facebook #{} đã được thanh toán, tự xác nhận đơn", orderId);
                    notifyPaid(actor.id(), orderId, detail != null ? detail.orderNumber() : null);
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

    /** Sau bấy nhiêu phút kể từ lúc chốt đơn mà khách chưa chuyển khoản thì nhắc nhân viên (một lần mỗi đơn). */
    static final int REMIND_AFTER_MINUTES = 30;
    /** Tiêu đề thông báo nhắc; cũng dùng để biết đơn nào đã nhắc rồi (không gửi lại). */
    static final String REMIND_TITLE = "Khách chưa chuyển khoản";

    /**
     * Mỗi phút: đơn Facebook chuyển khoản đã chốt quá 30 phút mà khách chưa trả tiền (đơn vẫn chờ, còn hạn) thì báo
     * người tạo đơn để nhắc khách hoặc hủy đơn. Mỗi đơn chỉ nhắc một lần. Lỗi không làm hỏng các việc nền khác.
     */
    @Scheduled(fixedDelay = 60 * 1000L, initialDelay = 50 * 1000L)
    public void remindUnpaid() {
        try {
            for (var r : facebookOrders.unpaidTransfersToRemind(REMIND_AFTER_MINUTES, REMIND_TITLE)) {
                try {
                    String amount = String.format("%,d", r.totalAmount()).replace(',', '.') + " ₫";
                    notifications.toUser(r.actorId(), NotificationTypes.ORDER_STATUS, REMIND_TITLE,
                            "Đơn Facebook " + r.orderNumber() + " (" + amount + ") đã " + REMIND_AFTER_MINUTES
                                    + " phút mà khách chưa chuyển khoản. Hãy nhắc khách thanh toán hoặc hủy đơn.",
                            NotificationTypes.ENTITY_ORDER, r.orderId());
                } catch (RuntimeException e) {
                    log.warn("Không nhắc được đơn Facebook chưa thanh toán #{}: {}", r.orderId(), e.getMessage());
                }
            }
        } catch (RuntimeException e) {
            log.warn("Không lấy được đơn Facebook chưa thanh toán để nhắc: {}", e.getClass().getSimpleName());
        }
    }

    /**
     * Báo người tạo đơn (người được ghi là xác nhận) rằng khách đã chuyển khoản. Thông báo "đơn đã được xử lý" của
     * module Order bỏ qua chính người thao tác, nên trước đây người tạo đơn không biết khách đã trả tiền để soạn hàng.
     * Lỗi gửi thông báo không được làm hỏng việc xác nhận đơn (đơn đã xác nhận xong).
     */
    private void notifyPaid(int actorId, int orderId, String orderNumber) {
        try {
            String number = orderNumber != null ? orderNumber : "#" + orderId;
            notifications.toUser(actorId, NotificationTypes.ORDER_STATUS, "Khách đã chuyển khoản",
                    "Đơn Facebook " + number + " đã được thanh toán và tự xác nhận, sẵn sàng soạn hàng.",
                    NotificationTypes.ENTITY_ORDER, orderId);
        } catch (RuntimeException e) {
            log.warn("Không gửi được thông báo đã thanh toán cho đơn Facebook #{}: {}", orderId, e.getMessage());
        }
    }
}
