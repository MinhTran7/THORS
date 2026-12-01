package com.thors.module.returns.service;

import com.thors.config.Settings;
import com.thors.module.returns.dto.ReturnRequestResponse;
import java.math.BigDecimal;
import java.text.NumberFormat;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Stream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Email báo khách "đã hoàn tiền" khi cửa hàng bấm "Xác nhận hoàn tất & nhập kho" cho yêu cầu đổi trả:
 * sản phẩm đã nhận lại, tiền hoàn từng món, bồi hoàn phí ship (nếu có), tổng chuyển khoản và tài khoản nhận (che bớt số).
 *
 * <p>Cùng cách làm với OrderMailService (email xác nhận đơn): dùng chung cấu hình email (Settings.delivery()),
 * gửi SAU khi transaction hoàn tất commit và chạy ngầm; chưa cấu hình email / gửi lỗi thì chỉ ghi log,
 * việc hoàn tất đổi trả không bị chậm hay hỏng theo. Chỉ gửi cho khách có tài khoản Khách hàng (có email).
 */
@Service
public class ReturnMailService {
    private static final Logger log = LoggerFactory.getLogger(ReturnMailService.class);

    /** Người nhận: khách có tài khoản Khách hàng của đơn gốc. */
    public record Recipient(String fullName, String email) {}

    private final Settings settings;
    private final ObjectProvider<JavaMailSender> mail;

    public ReturnMailService(Settings settings, ObjectProvider<JavaMailSender> mail) {
        this.settings = settings;
        this.mail = mail;
    }

    /** Hẹn gửi email "đã hoàn tiền" sau khi transaction hiện tại commit (không có transaction thì gửi luôn). */
    public void sendRefundedAfterCommit(Recipient to, ReturnRequestResponse request) {
        if (to == null || to.email() == null || to.email().isBlank() || request == null) return;
        Runnable send = () -> CompletableFuture.runAsync(() -> sendRefunded(to, request));
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(
                    new TransactionSynchronization() {
                        @Override
                        public void afterCommit() {
                            send.run();
                        }
                    });
        } else {
            send.run();
        }
    }

    /** @return true nếu đã gửi được. */
    boolean sendRefunded(Recipient to, ReturnRequestResponse request) {
        var delivery = settings.delivery();
        JavaMailSender sender = mail.getIfAvailable();
        if (delivery == null || !delivery.emailEnabled() || sender == null
                || delivery.emailFrom() == null || delivery.emailFrom().isBlank()) {
            log.info("Chưa gửi email hoàn tiền cho yêu cầu #{}: dịch vụ email chưa được cấu hình", request.getReturnRequestId());
            return false;
        }
        try {
            var m = new SimpleMailMessage();
            m.setFrom(delivery.emailFrom());
            m.setTo(to.email());
            m.setSubject("THORS - Đã hoàn tiền cho yêu cầu đổi trả đơn " + request.getOrderNumber());
            m.setText(refundedBody(to, request));
            sender.send(m);
            log.info("Đã gửi email hoàn tiền cho yêu cầu #{}", request.getReturnRequestId());
            return true;
        } catch (RuntimeException e) {
            log.warn("Gửi email hoàn tiền cho yêu cầu #{} thất bại: {}", request.getReturnRequestId(), e.getMessage());
            return false;
        }
    }

    static String refundedBody(Recipient to, ReturnRequestResponse r) {
        StringBuilder items = new StringBuilder();
        BigDecimal goods = BigDecimal.ZERO;
        if (r.getItems() != null) {
            for (var it : r.getItems()) {
                BigDecimal refund = it.getRefundAmount() == null ? BigDecimal.ZERO : it.getRefundAmount();
                goods = goods.add(refund);
                String variant = String.join(" / ", Stream.of(it.getSize(), it.getColor())
                        .filter(s -> s != null && !s.isBlank()).toList());
                items.append("  - ").append(it.getProductName());
                if (!variant.isEmpty()) items.append(" (").append(variant).append(")");
                items.append(" x").append(it.getQuantityReceived()).append(": ").append(vnd(refund)).append("\n");
            }
        }
        BigDecimal shipping = r.getReturnShippingFee() == null ? BigDecimal.ZERO : r.getReturnShippingFee();
        BigDecimal total = goods.add(shipping);
        String name = to.fullName() == null || to.fullName().isBlank() ? "bạn" : to.fullName();

        StringBuilder body = new StringBuilder()
                .append("Xin chào ").append(name).append(",\n\n")
                .append("Cửa hàng đã nhận lại hàng và hoàn tiền cho yêu cầu đổi trả #").append(r.getReturnRequestId())
                .append(" của đơn ").append(r.getOrderNumber()).append(".\n\n");
        if (!items.isEmpty()) body.append("Sản phẩm đã hoàn:\n").append(items).append("\n");
        body.append("Tiền hàng hoàn: ").append(vnd(goods)).append("\n");
        if (shipping.compareTo(BigDecimal.ZERO) > 0) body.append("Bồi hoàn phí gửi hàng: ").append(vnd(shipping)).append("\n");
        body.append("Tổng tiền hoàn: ").append(vnd(total)).append("\n");
        if (r.getBankAccountNumber() != null && !r.getBankAccountNumber().isBlank()) {
            body.append("Chuyển vào tài khoản: ").append(r.getBankCode() == null ? "" : r.getBankCode() + " ")
                    .append(maskAccount(r.getBankAccountNumber()));
            if (r.getBankAccountName() != null && !r.getBankAccountName().isBlank()) {
                body.append(" - ").append(r.getBankAccountName());
            }
            body.append("\n");
        }
        body.append("\nTiền có thể mất một lúc để về tài khoản tuỳ ngân hàng. Nếu sau 24 giờ chưa nhận được, ")
                .append("bạn vui lòng liên hệ cửa hàng và báo mã yêu cầu #").append(r.getReturnRequestId()).append(".\n\n")
                .append("Cảm ơn bạn đã mua sắm tại THORS!\n\n")
                .append("THORS");
        return body.toString();
    }

    /** Chỉ để lộ 4 số cuối tài khoản trong email, vd ****2424. */
    static String maskAccount(String account) {
        String digits = account.trim();
        return digits.length() <= 4 ? digits : "****" + digits.substring(digits.length() - 4);
    }

    private static String vnd(BigDecimal amount) {
        return NumberFormat.getNumberInstance(Locale.forLanguageTag("vi-VN")).format(amount.longValue()) + " ₫";
    }
}
