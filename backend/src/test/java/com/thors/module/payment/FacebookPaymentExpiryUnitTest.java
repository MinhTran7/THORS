package com.thors.module.payment;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.thors.common.ApiException;
import com.thors.module.account.entity.Account;
import com.thors.module.account.repository.AccountRepository;
import com.thors.module.facebook.repository.FacebookOrderRepository;
import com.thors.module.facebook.repository.FacebookOrderRepository.PendingTransfer;
import com.thors.module.notification.service.NotificationPublisher;
import com.thors.module.order.repository.OrderRepository;
import com.thors.module.order.service.OrderService;
import com.thors.module.payment.service.FacebookPaymentExpiry;
import com.thors.module.payment.service.PayOSService;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Việc nền đơn Facebook chuyển khoản: tự xác nhận khi khách đã trả (1 phút) và hủy đơn quá hạn (5 phút). */
class FacebookPaymentExpiryUnitTest {
    private static final Account OWNER = new Account(
            1, "OWNER", "Chủ shop", "x", "owner@thors.vn", "0912345678", null, "ACTIVE", null, null, null, 0, null);

    private OrderRepository orders;
    private OrderService orderService;
    private PayOSService payos;
    private FacebookOrderRepository facebookOrders;
    private AccountRepository accounts;
    private NotificationPublisher notifications;
    private FacebookPaymentExpiry job;

    @BeforeEach
    void setUp() {
        orders = mock(OrderRepository.class);
        orderService = mock(OrderService.class);
        payos = mock(PayOSService.class);
        facebookOrders = mock(FacebookOrderRepository.class);
        accounts = mock(AccountRepository.class);
        notifications = mock(NotificationPublisher.class);
        job = new FacebookPaymentExpiry(orders, orderService, payos, facebookOrders, accounts, notifications);
    }

    private void pending(PendingTransfer... list) {
        when(facebookOrders.pendingFacebookTransfers()).thenReturn(List.of(list));
        when(accounts.byId(1)).thenReturn(Optional.of(OWNER));
    }

    private void verifyNoConfirm() {
        verify(orderService, never()).changeStatus(any(), anyInt(), any(), any(), any(), any(), any(), any());
    }

    // ---------------- confirmPaid() ----------------

    @Test
    void confirmPaid_paidOrder_confirmedAwaitingPickup() {
        pending(new PendingTransfer(133, 1));
        when(payos.checkPaymentStatus(OWNER, 133)).thenReturn(Map.of("paid", true, "paymentStatus", "PAID"));

        job.confirmPaid();

        verify(orderService).changeStatus(OWNER, 133, "AWAITING_PICKUP", null, null, null, null, null);
    }

    @Test
    void confirmPaid_notPaidYet_orderLeftPending() {
        pending(new PendingTransfer(134, 1));
        when(payos.checkPaymentStatus(OWNER, 134)).thenReturn(Map.of("paid", false, "paymentStatus", "UNPAID"));

        job.confirmPaid();

        verifyNoConfirm();
    }

    @Test
    void confirmPaid_noPendingOrders_payosNotCalled() {
        pending();

        job.confirmPaid();

        verifyNoInteractions(payos);
        verifyNoConfirm();
    }

    @Test
    void confirmPaid_actorNotFound_orderSkipped() {
        when(facebookOrders.pendingFacebookTransfers()).thenReturn(List.of(new PendingTransfer(135, 77)));
        when(accounts.byId(77)).thenReturn(Optional.empty());

        job.confirmPaid();

        verifyNoInteractions(payos);
        verifyNoConfirm();
    }

    @Test
    void confirmPaid_alreadyConfirmedByDialog_ignoredAndNextOrderStillConfirmed() {
        pending(new PendingTransfer(133, 1), new PendingTransfer(135, 1));
        when(payos.checkPaymentStatus(eq(OWNER), anyInt())).thenReturn(Map.of("paid", true));
        when(orderService.changeStatus(OWNER, 133, "AWAITING_PICKUP", null, null, null, null, null))
                .thenThrow(new ApiException(409, "ORDER_TRANSITION",
                        "Không thể chuyển đơn từ AWAITING_PICKUP sang AWAITING_PICKUP."));

        assertDoesNotThrow(job::confirmPaid);

        verify(orderService).changeStatus(OWNER, 135, "AWAITING_PICKUP", null, null, null, null, null);
        // Đơn 133 đã được hộp thoại QR xác nhận (người tạo đã biết) -> chỉ báo cho đơn 135
        verify(notifications, never()).toUser(anyInt(), any(), any(), any(), any(), eq(133));
        verify(notifications).toUser(eq(1), eq("ORDER_STATUS"), eq("Khách đã chuyển khoản"), anyString(), eq("ORDER"), eq(135));
    }

    @Test
    void confirmPaid_paidOrder_notifiesCreatorCustomerPaid() {
        pending(new PendingTransfer(133, 1));
        when(payos.checkPaymentStatus(OWNER, 133)).thenReturn(Map.of("paid", true));

        job.confirmPaid();

        verify(notifications).toUser(eq(1), eq("ORDER_STATUS"), eq("Khách đã chuyển khoản"),
                contains("#133"), eq("ORDER"), eq(133));
    }

    @Test
    void confirmPaid_notPaid_noNotification() {
        pending(new PendingTransfer(134, 1));
        when(payos.checkPaymentStatus(OWNER, 134)).thenReturn(Map.of("paid", false));

        job.confirmPaid();

        verifyNoInteractions(notifications);
    }

    @Test
    void confirmPaid_notificationFails_stillNoThrowAndNextOrderConfirmed() {
        pending(new PendingTransfer(133, 1), new PendingTransfer(135, 1));
        when(payos.checkPaymentStatus(eq(OWNER), anyInt())).thenReturn(Map.of("paid", true));
        doThrow(new RuntimeException("db down")).when(notifications)
                .toUser(anyInt(), any(), any(), any(), any(), eq(133));

        assertDoesNotThrow(job::confirmPaid);

        verify(orderService).changeStatus(OWNER, 135, "AWAITING_PICKUP", null, null, null, null, null);
    }

    @Test
    void confirmPaid_payosConnectError_noConfirmAndNoThrow() {
        pending(new PendingTransfer(133, 1));
        when(payos.checkPaymentStatus(OWNER, 133))
                .thenThrow(new ApiException(500, "PAYOS_CONNECT_ERROR", "Không kết nối được PayOS."));

        assertDoesNotThrow(job::confirmPaid);

        verifyNoConfirm();
    }

    @Test
    void confirmPaid_databaseError_noThrow() {
        when(facebookOrders.pendingFacebookTransfers()).thenThrow(new IllegalStateException("DB down"));

        assertDoesNotThrow(job::confirmPaid);

        verifyNoInteractions(payos, orderService);
    }

    // ---------------- run() ----------------

    @Test
    void run_overdueAndSurelyUnpaid_expired() {
        when(orders.overdueFacebookTransferOrders()).thenReturn(List.of(140));
        when(payos.isSurelyUnpaid(140)).thenReturn(true);
        when(orderService.expireUnpaidFacebookOrder(140)).thenReturn(true);

        job.run();

        verify(orderService).expireUnpaidFacebookOrder(140);
    }

    @Test
    void run_customerMayHavePaid_notExpired() {
        when(orders.overdueFacebookTransferOrders()).thenReturn(List.of(141));
        when(payos.isSurelyUnpaid(141)).thenReturn(false);

        job.run();

        verify(orderService, never()).expireUnpaidFacebookOrder(anyInt());
    }
}
