package com.thors.module.order.service;

import com.thors.module.notification.service.NotificationPublisher;
import com.thors.module.notification.service.NotificationTypes;
import com.thors.module.order.repository.OrderRepository;
import com.thors.module.order.repository.OrderRepository.Tracked;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Áp dụng trạng thái vận đơn GHN vào đơn hàng. Dùng chung cho webhook (GHN gọi về) và việc hỏi định kỳ.
 * Bỏ qua sự kiện đã xử lý (cùng mã vận đơn + trạng thái + thời điểm) và sự kiện cũ hơn sự kiện đã ghi.
 */
@Service
public class GhnStatusService {
    private static final Logger log = LoggerFactory.getLogger(GhnStatusService.class);
    /** Người xử lý đơn phía cửa hàng: chủ shop và người nhà đều nhận thông báo GHN. */
    private static final List<String> STORE_NOTIFY_ROLES = List.of("OWNER", "FAMILY_MEMBER");

    /** Trạng thái GHN -> shipment.status (theo ràng buộc ck_shipment_status). Trạng thái không có ở đây bị bỏ qua. */
    private static final Map<String, String> STATUS =
            Map.ofEntries(
                    Map.entry("ready_to_pick", "AWAITING_PICKUP"),
                    Map.entry("picking", "AWAITING_PICKUP"),
                    Map.entry("money_collect_picking", "AWAITING_PICKUP"),
                    Map.entry("picked", "IN_TRANSIT"),
                    Map.entry("storing", "IN_TRANSIT"),
                    Map.entry("transporting", "IN_TRANSIT"),
                    Map.entry("sorting", "IN_TRANSIT"),
                    Map.entry("delivering", "IN_TRANSIT"),
                    Map.entry("money_collect_delivering", "IN_TRANSIT"),
                    Map.entry("delivered", "DELIVERED"),
                    Map.entry("delivery_fail", "FAILED"),
                    Map.entry("exception", "FAILED"),
                    Map.entry("damage", "FAILED"),
                    Map.entry("lost", "FAILED"),
                    Map.entry("waiting_to_return", "RETURNING"),
                    Map.entry("return", "RETURNING"),
                    Map.entry("return_transporting", "RETURNING"),
                    Map.entry("return_sorting", "RETURNING"),
                    Map.entry("returning", "RETURNING"),
                    Map.entry("return_fail", "RETURNING"),
                    Map.entry("returned", "RETURNED"),
                    Map.entry("cancel", "CANCELLED"));

    /** Kết quả xử lý một sự kiện, để ghi log / trả lời webhook. */
    public enum Result { APPLIED, DUPLICATE, STALE, UNKNOWN_ORDER, IGNORED_STATUS }

    private final OrderRepository orders;
    private final NotificationPublisher notifications;

    public GhnStatusService(OrderRepository orders, NotificationPublisher notifications) {
        this.orders = orders;
        this.notifications = notifications;
    }

    // Nhắn Messenger cho khách đơn Facebook khi GHN hủy vận đơn (gắn bằng setter để không đổi constructor / test cũ)
    private ApplicationEventPublisher events;

    @Autowired(required = false)
    void setEvents(ApplicationEventPublisher events) {
        this.events = events;
    }

    /**
     * Áp dụng một sự kiện GHN vào đơn: đổi mã trạng thái GHN sang trạng thái của hệ thống, bỏ sự kiện trùng / cũ, cập nhật
     * chuyến giao và đơn, rồi báo cho khách và cửa hàng.
     *
     * @param orderCode mã vận đơn GHN (OrderCode)
     * @param ghnStatus trạng thái GHN, ví dụ "delivered"
     * @param time thời điểm GHN ghi trạng thái (chuỗi ISO, ví dụ 2026-11-04T05:10:47.75Z); null = bây giờ
     * @param reason lý do GHN ghi kèm (hủy, giao thất bại...), có thể null
     */
    @Transactional
    public Result apply(String orderCode, String ghnStatus, String time, String reason) {
        String status = ghnStatus == null ? "" : ghnStatus.trim().toLowerCase();
        String mapped = STATUS.get(status);
        if (mapped == null) {
            log.info("Bỏ qua trạng thái GHN không xử lý: {} ({})", status, orderCode);
            return Result.IGNORED_STATUS;
        }
        Tracked t = orders.findByTrackingForUpdate(GhnShippingService.CARRIER, orderCode).orElse(null);
        if (t == null) {
            log.warn("Nhận trạng thái GHN cho vận đơn không có trong hệ thống: {}", orderCode);
            return Result.UNKNOWN_ORDER;
        }

        // Mã sự kiện = vận đơn + trạng thái + thời điểm: webhook và việc hỏi định kỳ cùng báo một sự kiện thì chỉ xử lý một lần
        LocalDateTime at = parseUtc(time);
        String eventId = limit(orderCode + "|" + status + "|" + (time == null ? "" : time.trim()), 100);
        if (eventId.equals(t.lastEventId())) return Result.DUPLICATE;
        // Đã xử lý một sự kiện mới hơn (GHN có thể gửi lệch thứ tự): không cho trạng thái lùi lại
        if (t.lastEventId() != null && t.shipmentUpdatedAt() != null && at.isBefore(t.shipmentUpdatedAt()))
            return Result.STALE;

        // Luôn cập nhật chuyến giao (shipment); trạng thái đơn chỉ đổi ở các trường hợp trong switch bên dưới
        orders.applyShipmentEvent(
                t.orderId(), mapped, eventId, at, "IN_TRANSIT".equals(mapped), "DELIVERED".equals(mapped));

        if (mapped.equals(t.shipmentStatus())) return Result.APPLIED; // cùng nhóm trạng thái, không báo lại

        switch (mapped) {
            case "IN_TRANSIT" -> {
                // GHN đã lấy hàng: lúc này đơn mới thực sự "Đang giao"
                orders.markShippingByCarrier(t.orderId());
                notifyCustomer(t, "Đơn hàng đang được giao",
                        "GHN đã lấy hàng đơn " + t.orderNumber() + " và đang giao đến bạn.");
                notifyOwner(t, "GHN đã lấy hàng", "GHN đã lấy hàng đơn " + t.orderNumber() + " và đang đi giao.");
            }
            case "DELIVERED" -> {
                if (orders.markDeliveredByCarrier(t.orderId()))
                    notifyCustomer(t, "Đơn hàng đã giao",
                            "Đơn " + t.orderNumber() + " đã được GHN giao thành công.");
                notifyOwner(t, "GHN đã giao đơn", "Đơn " + t.orderNumber() + " đã được GHN giao thành công.");
            }
            case "FAILED" -> {
                notifyCustomer(t, "Giao hàng không thành công",
                        "GHN chưa giao được đơn " + t.orderNumber()
                                + ". Cửa hàng sẽ liên hệ với bạn để sắp xếp lại việc giao hàng.");
                notifyOwner(t, "GHN giao không thành công",
                        "Đơn " + t.orderNumber() + " giao không thành công (" + status + "). Vui lòng kiểm tra trên GHN.");
            }
            case "RETURNING" -> {
                notifyCustomer(t, "Đơn hàng đang được hoàn về",
                        "Đơn " + t.orderNumber() + " không giao được và đang được GHN hoàn về cửa hàng.");
                notifyOwner(t, "Đơn đang hoàn về",
                        "Đơn " + t.orderNumber() + " đang được GHN hoàn về cửa hàng.");
            }
            case "RETURNED" -> {
                notifyCustomer(t, "Đơn hàng đã hoàn về cửa hàng",
                        "Đơn " + t.orderNumber() + " không giao được và đã được GHN hoàn về cửa hàng."
                                + " Cửa hàng sẽ liên hệ với bạn để xử lý.");
                notifyOwner(t, "Đơn đã hoàn về",
                        "Đơn " + t.orderNumber() + " đã được GHN hoàn về cửa hàng.");
            }
            case "CANCELLED" -> {
                // Vận đơn bị hủy trên GHN (shop hủy trên trang GHN hoặc GHN hủy): hủy luôn đơn trên THORS
                String why = "Vận đơn GHN bị hủy" + (blank(reason) ? "" : ": " + reason.trim());
                if (orders.markCancelledByCarrier(t.orderId(), limit(why, 255))) {
                    notifyCustomer(t, "Đơn hàng đã bị hủy", "Đơn " + t.orderNumber() + " đã bị hủy. " + why + ".");
                    publishFacebookCancelled(t, limit(why, 255));
                }
                notifyOwner(t, "Vận đơn GHN đã bị hủy", "Đơn " + t.orderNumber() + " đã bị hủy. " + why + ".");
            }
            default -> {}
        }
        log.info("GHN {} -> {} cho đơn {}", status, mapped, t.orderNumber());
        return Result.APPLIED;
    }

    /** Đơn Facebook bị GHN hủy vận đơn: phát sự kiện để FacebookService nhắn Messenger cho khách (đơn khác bỏ qua). */
    private void publishFacebookCancelled(Tracked t, String reason) {
        if (events == null) return;
        String psid = orders.findFacebookPsid(t.orderId());
        if (psid == null) return;
        events.publishEvent(new OrderService.FacebookOrderStatusEvent(
                t.orderId(), t.orderNumber(), psid, OrderStatus.CANCELLED, reason, null, 0, false, false));
    }

    /** Thời điểm GHN gửi (UTC, cùng múi giờ với DB); không đọc được thì lấy thời điểm hiện tại. */
    private static LocalDateTime parseUtc(String time) {
        if (time != null && !time.isBlank()) {
            try {
                return LocalDateTime.ofInstant(Instant.parse(time.trim()), ZoneOffset.UTC);
            } catch (DateTimeParseException ignored) {
                // rơi xuống dùng thời điểm hiện tại
            }
        }
        return LocalDateTime.now(ZoneOffset.UTC);
    }

    /** Đơn Facebook gắn tài khoản nhân viên (khách không có tài khoản web) nên không gửi. */
    private void notifyCustomer(Tracked t, String title, String message) {
        if (!orders.isCustomerAccount(t.userId())) return;
        notifications.toUser(
                t.userId(), NotificationTypes.ORDER_STATUS, title, message, NotificationTypes.ENTITY_ORDER, t.orderId());
    }

    /** Báo cho những người xử lý đơn của cửa hàng: chủ shop và người nhà. */
    private void notifyOwner(Tracked t, String title, String message) {
        for (String role : STORE_NOTIFY_ROLES)
            notifications.toRole(
                    role, NotificationTypes.ORDER_STATUS, title, message, NotificationTypes.ENTITY_ORDER, t.orderId());
    }

    private static boolean blank(String s) {
        return s == null || s.isBlank();
    }

    private static String limit(String s, int max) {
        return s.length() <= max ? s : s.substring(0, max);
    }
}
