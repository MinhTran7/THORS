package com.thors.module.returns.service;

import com.thors.common.ApiException;
import com.thors.module.account.entity.Account;
import com.thors.module.notification.service.NotificationTypes;
import com.thors.module.returns.dto.CreateReturnRequest;
import com.thors.module.returns.dto.ProcessReturnRequest;
import com.thors.module.returns.dto.ReturnRequestResponse;
import com.thors.module.returns.dto.ReturnableOrderResponse;
import com.thors.module.returns.dto.ShippingReceiptRequest;
import com.thors.module.returns.repository.ReturnRepository;
import com.thors.security.SessionAccess;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;
import com.cloudinary.Cloudinary;
import com.cloudinary.utils.ObjectUtils;

import java.io.IOException;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

@Service
public class ReturnService {

    private static final Logger logger = LoggerFactory.getLogger(ReturnService.class);

    /** Khách được tự gửi yêu cầu trả hàng online trong bấy nhiêu ngày kể từ lúc giao thành công. */
    public static final int RETURN_DAYS = 3;

    private static final DateTimeFormatter VN_TIME = DateTimeFormatter.ofPattern("HH:mm dd/MM/yyyy");

    /**
     * Lý do khách không được tự gửi yêu cầu trả hàng online cho đơn này; null = được gửi.
     * now và deliveredAt cùng theo giờ UTC (như trong DB). Yêu cầu trước bị từ chối thì được gửi lại.
     */
    static String customerReturnBlock(ReturnableOrderResponse order, LocalDateTime now) {
        String last = order.getActiveReturnStatus();
        if (last != null && !"REJECTED".equalsIgnoreCase(last))
            return "COMPLETED".equalsIgnoreCase(last)
                    ? "Đơn hàng này đã trả hàng xong, không thể gửi thêm yêu cầu trả hàng."
                    : "Đơn hàng này đang có một yêu cầu trả hàng đang được xử lý.";
        LocalDateTime delivered = order.getDeliveredAt();
        if (delivered == null)
            return "Chưa ghi nhận thời điểm giao thành công của đơn này nên không gửi yêu cầu trả hàng online được."
                    + " Vui lòng liên hệ cửa hàng.";
        LocalDateTime deadline = delivered.plusDays(RETURN_DAYS);
        if (!now.isBefore(deadline))
            return "Đã quá hạn " + RETURN_DAYS + " ngày kể từ lúc giao hàng (hạn trả đến "
                    + deadline.atOffset(ZoneOffset.UTC).atZoneSameInstant(VN).format(VN_TIME)
                    + "). Vui lòng liên hệ cửa hàng nếu cần hỗ trợ.";
        return null;
    }

    private static final ZoneId VN = ZoneId.of("Asia/Ho_Chi_Minh");

    private final ReturnRepository returnRepository;
    private final SessionAccess sessionAccess;
    private final Cloudinary cloudinary;
    // Email "đã hoàn tiền" cho khách (tuỳ chọn: test dựng service bằng constructor thì không có, bỏ qua gửi mail)
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private ReturnMailService returnMailService;
    // Chuông thông báo (tuỳ chọn như email: test dựng bằng constructor thì không có, bỏ qua)
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.thors.module.notification.service.NotificationPublisher notifications;

    // Nhắn Messenger cho khách đơn Facebook khi phiếu đổi trạng thái (tuỳ chọn như email: test dựng bằng constructor thì không có)
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private org.springframework.context.ApplicationEventPublisher events;

    /**
     * Phiếu trả hàng của đơn Facebook vừa đổi trạng thái (APPROVED / REJECTED / RECEIVED / COMPLETED).
     * FacebookService nghe sự kiện này sau khi lưu xong để nhắn Messenger cho khách (khách Facebook không có tài khoản
     * nên không nhận được thông báo trong hệ thống).
     */
    public record FacebookReturnStatusEvent(
            int returnRequestId, String orderNumber, String psid, String status, String reason, BigDecimal refundAmount) {}

    private void publishFacebookReturnStatus(ReturnRequestResponse returnReq, String status, String reason, BigDecimal refundAmount) {
        if (events == null || returnReq == null) return;
        String psid = returnRepository.facebookPsid(returnReq.getOrderId());
        if (psid == null) return; // không phải đơn Facebook
        events.publishEvent(new FacebookReturnStatusEvent(
                returnReq.getReturnRequestId(), returnReq.getOrderNumber(), psid, status, reason, refundAmount));
    }

    /**
     * Tỉ lệ khách thực trả cho tiền hàng = (tổng đơn - phí ship) / tiền hàng trước giảm giá (voucher, giảm tay ở quầy).
     * Đơn không giảm giá = 1. Trước đây hoàn theo đơn giá x số lượng nên đơn có voucher bị hoàn dư phần đã giảm.
     */
    PaidRatio paidRatio(int orderId) {
        ReturnRepository.OrderAmounts a = returnRepository.orderAmounts(orderId);
        if (a == null || a.itemsAmount() == null || a.totalAmount() == null || a.itemsAmount().signum() <= 0) {
            return PaidRatio.FULL;
        }
        BigDecimal paidForItems = a.totalAmount().subtract(a.shippingFee() != null ? a.shippingFee() : BigDecimal.ZERO);
        if (paidForItems.signum() < 0) paidForItems = BigDecimal.ZERO;
        if (paidForItems.compareTo(a.itemsAmount()) >= 0) return PaidRatio.FULL;
        return new PaidRatio(paidForItems, a.itemsAmount());
    }

    /** Tỉ lệ dạng phân số paid / items (giữ nguyên tử - mẫu để nhân trước chia sau, không sai số làm tròn). */
    record PaidRatio(BigDecimal paid, BigDecimal items) {
        static final PaidRatio FULL = new PaidRatio(BigDecimal.ONE, BigDecimal.ONE);
    }

    /** Tiền hoàn mặc định của một món = đơn giá x số lượng x paid / items, làm tròn xuống tới đồng. */
    static BigDecimal defaultRefund(BigDecimal unitPrice, int qty, PaidRatio ratio) {
        if (unitPrice == null) return BigDecimal.ZERO;
        return unitPrice.multiply(BigDecimal.valueOf(qty)).multiply(ratio.paid())
                .divide(ratio.items(), 0, java.math.RoundingMode.DOWN);
    }

    /** Không cho tổng tiền hoàn của một đơn (các phiếu đã hoàn tất + phiếu này) vượt số khách đã trả cho tiền hàng. */
    void ensureRefundWithinPaid(int orderId, BigDecimal thisRefund) {
        ensureRefundWithinPaid(orderId, thisRefund, null);
    }

    /**
     * excludeReturnRequestId: phiếu đang xử lý nếu nó đã được lưu COMPLETED (trả tại quầy hoàn tất ngay), để không
     * bị tính 2 lần (trước đây trả quá nửa đơn tại quầy luôn báo "còn hoàn tối đa 0 ₫").
     */
    void ensureRefundWithinPaid(int orderId, BigDecimal thisRefund, Integer excludeReturnRequestId) {
        ReturnRepository.OrderAmounts a = returnRepository.orderAmounts(orderId);
        if (a == null || a.totalAmount() == null || thisRefund == null) return;
        BigDecimal cap = a.totalAmount().subtract(a.shippingFee() != null ? a.shippingFee() : BigDecimal.ZERO);
        BigDecimal done = excludeReturnRequestId != null
                ? returnRepository.completedRefundTotal(orderId, excludeReturnRequestId)
                : returnRepository.completedRefundTotal(orderId);
        BigDecimal remaining = cap.subtract(done != null ? done : BigDecimal.ZERO).max(BigDecimal.ZERO);
        if (thisRefund.compareTo(remaining) > 0) {
            throw new ApiException(400, "REFUND_EXCEEDS_PAID",
                    "Tổng tiền hoàn vượt số khách đã trả cho tiền hàng của đơn (còn hoàn tối đa "
                            + java.text.NumberFormat.getInstance(java.util.Locale.forLanguageTag("vi-VN")).format(remaining) + " ₫).");
        }
    }

    public ReturnService(ReturnRepository returnRepository, SessionAccess sessionAccess) {
        this(returnRepository, sessionAccess, null);
    }

    @org.springframework.beans.factory.annotation.Autowired
    public ReturnService(ReturnRepository returnRepository, SessionAccess sessionAccess, @org.springframework.lang.Nullable Cloudinary cloudinary) {
        this.returnRepository = returnRepository;
        this.sessionAccess = sessionAccess;
        this.cloudinary = cloudinary;
    }

    // ==========================================
    // LOOKUP ORDER
    // ==========================================

    @Transactional(readOnly = true)
    public ReturnableOrderResponse getOrderByNumber(String orderNumber) {
        if (orderNumber == null || orderNumber.isBlank()) {
            throw new ApiException(400, "INVALID_ORDER_NUMBER", "Mã đơn hàng không được để trống.");
        }

        ReturnableOrderResponse order = returnRepository.findOrderByNumber(orderNumber.trim())
                .orElseThrow(() -> new ApiException(404, "ORDER_NOT_FOUND", "Không tìm thấy đơn hàng với mã: " + orderNumber));

        String status = order.getOrderStatus();
        if (!"DELIVERED".equalsIgnoreCase(status) && !"COMPLETED".equalsIgnoreCase(status)) {
            // Không hiện mã trạng thái (COMPLETED / DELIVERED / AWAITING_PICKUP...) cho nhân viên
            throw new ApiException(
                400,
                "ORDER_NOT_RETURNABLE",
                "Chỉ có thể hoàn hàng cho đơn hàng đã hoàn tất hoặc giao thành công."
            );
        }

        return order;
    }

    // ==========================================
    // TRACK ORDER (PUBLIC / GUEST TRACKING)
    // ==========================================

    @Transactional(readOnly = true)
    /**
     * Xác thực người xem trang tra cứu đơn: nhập ít nhất 4 số cuối SĐT người nhận (hoặc cả số, nhận cả dạng
     * +84). Trước đây so "endsWith" hai chiều nên nhập 1 chữ số trùng số cuối, hoặc đơn không có SĐT, cũng
     * được xác thực và xem được SĐT, địa chỉ đầy đủ.
     */
    /** Che SĐT cho người chưa xác thực: giữ tối đa 4 số đầu, luôn che hết 4 số cuối. Rỗng thì trả về rỗng. */
    static String maskPhone(String digits) {
        if (digits == null || digits.isEmpty()) return digits;
        int keep = Math.max(0, Math.min(4, digits.length() - 4));
        return digits.substring(0, keep) + "*".repeat(digits.length() - keep);
    }

    static boolean phoneMatches(String orderPhone, String input) {
        String expected = orderPhone == null ? "" : orderPhone.replaceAll("[^0-9]", "");
        String entered = input == null ? "" : input.replaceAll("[^0-9]", "");
        if (entered.startsWith("84") && entered.length() == 11) entered = "0" + entered.substring(2);
        if (expected.startsWith("84") && expected.length() == 11) expected = "0" + expected.substring(2);
        return expected.length() >= 4 && entered.length() >= 4 && expected.endsWith(entered);
    }

    // Chống dò 4 số cuối SĐT (chỉ 10.000 khả năng): sai 5 lần liên tiếp với cùng một mã đơn thì khóa 15 phút
    // kể từ lần sai cuối. Đếm theo MÃ ĐƠN (không theo IP) nên đổi IP / mạng cũng không dò tiếp được.
    // Lưu trong bộ nhớ: khởi động lại server thì đếm lại từ đầu (chấp nhận được với quy mô shop).
    static final int MAX_PHONE_ATTEMPTS = 5;
    static final long PHONE_LOCK_MILLIS = 15 * 60 * 1000L;

    private record PhoneAttempts(int failures, long lastFailure) {}

    private final ConcurrentHashMap<String, PhoneAttempts> phoneAttempts = new ConcurrentHashMap<>();

    /** Như phoneMatches nhưng có đếm số lần sai theo mã đơn; đang bị khóa thì ném 429 (không so SĐT). */
    boolean verifyPhone(String orderNumber, String orderPhone, String input) {
        String key = orderNumber == null ? "" : orderNumber.trim().toUpperCase();
        long now = System.currentTimeMillis();
        PhoneAttempts a = phoneAttempts.get(key);
        if (a != null && now - a.lastFailure() > PHONE_LOCK_MILLIS) {
            phoneAttempts.remove(key, a);
            a = null;
        }
        if (a != null && a.failures() >= MAX_PHONE_ATTEMPTS) {
            long minutes = Math.max(1, (PHONE_LOCK_MILLIS - (now - a.lastFailure()) + 59_999) / 60_000);
            throw new ApiException(429, "PHONE_TOO_MANY_ATTEMPTS",
                    "Bạn đã nhập sai số điện thoại quá " + MAX_PHONE_ATTEMPTS + " lần. Vui lòng thử lại sau "
                            + minutes + " phút.");
        }
        if (phoneMatches(orderPhone, input)) {
            phoneAttempts.remove(key);
            return true;
        }
        phoneAttempts.merge(key, new PhoneAttempts(1, now),
                (old, first) -> now - old.lastFailure() > PHONE_LOCK_MILLIS
                        ? first
                        : new PhoneAttempts(old.failures() + 1, now));
        // Dọn bớt mục đã hết hạn để bộ nhớ không phình khi bị dò nhiều mã đơn
        if (phoneAttempts.size() > 10_000) {
            phoneAttempts.entrySet().removeIf(e -> now - e.getValue().lastFailure() > PHONE_LOCK_MILLIS);
        }
        return false;
    }

    /**
     * Khách xác nhận "Đã nhận được hàng" trên trang tra cứu công khai (khách mua qua Facebook không có tài
     * khoản nên không có nút này ở trang đơn của khách). Bắt buộc xác thực SĐT; chỉ đơn đang "Đã giao"
     * mới chuyển sang "Hoàn tất" (không thì hệ thống tự hoàn tất sau 3 ngày).
     */
    @Transactional
    public ReturnableOrderResponse confirmReceived(String orderNumber, String phone) {
        if (orderNumber == null || orderNumber.isBlank()) {
            throw new ApiException(400, "INVALID_ORDER_NUMBER", "Mã đơn hàng không được để trống.");
        }
        ReturnableOrderResponse order = returnRepository.findOrderByNumber(orderNumber.trim())
                .orElseThrow(() -> new ApiException(404, "ORDER_NOT_FOUND", "Không tìm thấy đơn hàng với mã: " + orderNumber));

        if (!verifyPhone(orderNumber, order.getCustomerPhone(), phone)) {
            throw new ApiException(403, "PHONE_NOT_VERIFIED", "Vui lòng xác thực đúng 4 số cuối số điện thoại người nhận.");
        }
        if ("COMPLETED".equals(order.getOrderStatus())) {
            return trackOrder(orderNumber, phone);
        }
        if (!"DELIVERED".equals(order.getOrderStatus())) {
            throw new ApiException(409, "ORDER_NOT_DELIVERED", "Đơn hàng chưa được giao nên chưa thể xác nhận đã nhận hàng.");
        }
        if (!returnRepository.markOrderReceived(order.getOrderId())) {
            throw new ApiException(409, "ORDER_STATE", "Trạng thái đơn vừa thay đổi, vui lòng tải lại trang.");
        }
        return trackOrder(orderNumber, phone);
    }

    // Tên chủ TK chứa các cụm này là tài khoản công ty / ví trung gian, không chuyển hoàn vào được (cùng luật phía chủ shop)
    private static final List<String> INTERMEDIARY_ACCOUNT_KEYWORDS =
            List.of("CONG TY", "DICH VU DI DONG", "M_SERVICE", "ZALOPAY", "SHOPEEPAY", "VNPAY");

    /**
     * Khách tự khai tài khoản nhận tiền hoàn trên trang tra cứu đơn (đơn đã thanh toán rồi bị hủy / từ chối, đang
     * "Chờ hoàn tiền"). Cần đúng 4 số cuối SĐT người nhận. Lưu cùng chỗ chủ shop nhập ở chi tiết đơn nên chủ shop
     * thấy ngay và quét VietQR để hoàn; khai lại thì ghi đè (đến khi shop bấm "Đã hoàn tiền").
     */
    @Transactional
    public ReturnableOrderResponse submitRefundAccount(String orderNumber, String phone, String bankBin,
            String accountNumber, String accountName) {
        if (orderNumber == null || orderNumber.isBlank()) {
            throw new ApiException(400, "INVALID_ORDER_NUMBER", "Mã đơn hàng không được để trống.");
        }
        ReturnableOrderResponse order = returnRepository.findOrderByNumber(orderNumber.trim())
                .orElseThrow(() -> new ApiException(404, "ORDER_NOT_FOUND", "Không tìm thấy đơn hàng với mã: " + orderNumber));
        if (!verifyPhone(orderNumber, order.getCustomerPhone(), phone)) {
            throw new ApiException(403, "PHONE_NOT_VERIFIED", "Vui lòng xác thực đúng 4 số cuối số điện thoại người nhận.");
        }
        if (!"REFUND_PENDING".equals(order.getPaymentStatus())) {
            throw new ApiException(409, "REFUND_NOT_PENDING", "Đơn hàng này không ở trạng thái chờ hoàn tiền.");
        }

        String bin = bankBin == null ? "" : bankBin.trim();
        String number = accountNumber == null ? "" : accountNumber.replaceAll("\\s", "");
        String name = accountName == null ? "" : accountName.trim().toUpperCase(java.util.Locale.ROOT);
        if (!bin.matches("\\d{6}")) {
            throw new ApiException(400, "REFUND_ACCOUNT", "Vui lòng chọn ngân hàng nhận tiền hoàn.");
        }
        if (!number.matches("\\d{6,19}")) {
            throw new ApiException(400, "REFUND_ACCOUNT", "Số tài khoản chỉ gồm 6–19 chữ số.");
        }
        if (name.isEmpty()) {
            throw new ApiException(400, "REFUND_ACCOUNT", "Vui lòng nhập tên chủ tài khoản.");
        }
        if (name.length() > 100) {
            throw new ApiException(400, "REFUND_ACCOUNT", "Tên chủ tài khoản quá dài.");
        }
        if (INTERMEDIARY_ACCOUNT_KEYWORDS.stream().anyMatch(name::contains)) {
            throw new ApiException(400, "REFUND_ACCOUNT",
                    "Không dùng tài khoản công ty trung gian / ví điện tử. Vui lòng nhập tài khoản ngân hàng cá nhân.");
        }
        if (!returnRepository.saveTrackingRefundAccount(order.getOrderId(), bin, number, name)) {
            throw new ApiException(409, "REFUND_UNAVAILABLE",
                    "Đơn chưa có giao dịch thanh toán thành công nên chưa lưu được tài khoản hoàn tiền.");
        }
        if (notifications != null) {
            notifications.toRole("OWNER",
                    com.thors.module.notification.service.NotificationTypes.ORDER_STATUS,
                    "Khách đã gửi tài khoản nhận hoàn tiền",
                    "Đơn " + order.getOrderNumber() + ": khách đã khai tài khoản nhận hoàn. Quét mã VietQR trong chi tiết đơn để hoàn tiền.",
                    com.thors.module.notification.service.NotificationTypes.ENTITY_ORDER,
                    order.getOrderId());
        }
        return trackOrder(orderNumber, phone);
    }

    public ReturnableOrderResponse trackOrder(String orderNumber, String phone) {
        if (orderNumber == null || orderNumber.isBlank()) {
            throw new ApiException(400, "INVALID_ORDER_NUMBER", "Mã đơn hàng không được để trống.");
        }

        ReturnableOrderResponse order = returnRepository.findOrderByNumber(orderNumber.trim())
                .orElseThrow(() -> new ApiException(404, "ORDER_NOT_FOUND", "Không tìm thấy đơn hàng với mã: " + orderNumber));

        String rawPhone = order.getCustomerPhone() != null ? order.getCustomerPhone().replaceAll("[^0-9]", "") : "";
        // Mở trang lần đầu (chưa nhập SĐT) chỉ xem bản che, không tính là một lần nhập sai
        boolean isVerified = phone != null && !phone.isBlank()
                && verifyPhone(orderNumber, order.getCustomerPhone(), phone);

        order.setVerified(isVerified);

        // Đã xác thực + đơn đang chờ hoàn tiền: trả tài khoản nhận hoàn đã khai (che STK, chỉ 4 số cuối)
        if (isVerified && "REFUND_PENDING".equals(order.getPaymentStatus())) {
            returnRepository.findRefundAccount(order.getOrderId()).ifPresent(a -> {
                String digits = a[1].replaceAll("\\D", "");
                order.setRefundBankBin(a[0]);
                order.setRefundAccountLast4(digits.length() > 4 ? digits.substring(digits.length() - 4) : digits);
                order.setRefundAccountName(a[2]);
            });
        }

        if (!isVerified) {
            // Che bớt SĐT: 0566****** — phải che hết 4 số cuối vì 4 số cuối chính là mã mở khóa
            // (trước đây hiện "0566***971" lộ sẵn 3/4 số, chỉ cần đoán 1 chữ số là mở được)
            order.setCustomerPhone(maskPhone(rawPhone));
            // Che bớt địa chỉ
            String addr = order.getDeliveryAddress();
            if (addr != null && addr.length() > 10) {
                order.setDeliveryAddress(addr.substring(0, 6) + "******");
            }
        }

        return order;
    }

    // ==========================================
    // CREATE RETURN REQUEST
    // ==========================================

    @Transactional
    public ReturnRequestResponse createReturnRequest(CreateReturnRequest request) {
        Account currentUser = sessionAccess.current();
        ReturnableOrderResponse order = getOrderByNumber(request != null ? request.getOrderNumber() : null);
        return createReturnRequestInternal(request, order, currentUser);
    }

    @Transactional
    public ReturnRequestResponse createPublicReturnRequest(CreateReturnRequest request) {
        if (request == null) {
            throw new ApiException(400, "INVALID_REQUEST", "Dữ liệu yêu cầu hoàn hàng không hợp lệ.");
        }

        String orderNumber = request.getOrderNumber();
        if (orderNumber == null || orderNumber.isBlank()) {
            throw new ApiException(400, "INVALID_ORDER_NUMBER", "Mã đơn hàng không được để trống.");
        }

        ReturnableOrderResponse order = getOrderByNumber(orderNumber);

        String reqPhone = request.getCustomerPhone() != null ? request.getCustomerPhone().replaceAll("[^0-9]", "") : "";
        String orderPhone = order.getCustomerPhone() != null ? order.getCustomerPhone().replaceAll("[^0-9]", "") : "";

        // Cùng quy tắc trang tra cứu: tối thiểu 4 số cuối SĐT người nhận (trước đây 1 chữ số cũng qua)
        if (!verifyPhone(orderNumber, orderPhone, reqPhone)) {
            throw new ApiException(400, "PHONE_MISMATCH", "Số điện thoại xác thực không khớp với đơn hàng.");
        }

        if (order.getActiveReturnStatus() != null &&
                ("PENDING".equalsIgnoreCase(order.getActiveReturnStatus()) || "APPROVED".equalsIgnoreCase(order.getActiveReturnStatus()))) {
            throw new ApiException(400, "RETURN_ALREADY_EXISTS", "Đơn hàng này đang có một yêu cầu hoàn trả đang được xử lý.");
        }

        request.setInstantComplete(false); // Khách gửi online luôn ở trạng thái PENDING
        return createReturnRequestInternal(request, order, null);
    }

    private ReturnRequestResponse createReturnRequestInternal(CreateReturnRequest request, ReturnableOrderResponse order, Account currentUser) {
        if (request == null) {
            throw new ApiException(400, "INVALID_REQUEST", "Dữ liệu yêu cầu hoàn hàng không hợp lệ.");
        }

        String reason = request.getReason();
        if (reason == null || reason.isBlank()) {
            throw new ApiException(400, "REASON_REQUIRED", "Lý do hoàn hàng không được để trống.");
        }

        List<CreateReturnRequest.ItemRequest> items = request.getItems();
        if (items == null || items.isEmpty()) {
            throw new ApiException(400, "ITEMS_REQUIRED", "Cần chọn ít nhất một sản phẩm để hoàn trả.");
        }

        String orderNumber = order.getOrderNumber();
        Map<Integer, ReturnableOrderResponse.OrderItemDetail> orderItemMap = order.getItems().stream()
                .collect(Collectors.toMap(ReturnableOrderResponse.OrderItemDetail::getOrderItemId, item -> item));

        for (CreateReturnRequest.ItemRequest itemReq : items) {
            if (itemReq.getOrderItemId() == null) {
                throw new ApiException(400, "INVALID_ITEM", "Mã sản phẩm trong đơn không hợp lệ.");
            }

            ReturnableOrderResponse.OrderItemDetail existingItem = orderItemMap.get(itemReq.getOrderItemId());
            if (existingItem == null) {
                throw new ApiException(400, "ITEM_NOT_IN_ORDER", "Sản phẩm không thuộc đơn hàng " + orderNumber);
            }

            int qty = itemReq.getQuantityReturned() != null ? itemReq.getQuantityReturned() : 0;
            if (qty <= 0) {
                throw new ApiException(400, "INVALID_QUANTITY", "Số lượng trả của sản phẩm " + existingItem.getProductName() + " phải lớn hơn 0.");
            }

            if (qty > existingItem.getQuantityReturnable()) {
                throw new ApiException(
                    400,
                    "QUANTITY_EXCEEDED",
                    "Số lượng trả (" + qty + ") vượt quá số lượng còn được phép hoàn (" + existingItem.getQuantityReturnable() + ") của sản phẩm " + existingItem.getProductName()
                );
            }
        }

        String requestType = "EXCHANGE".equalsIgnoreCase(request.getRequestType()) ? "EXCHANGE" : "RETURN";
        String customerName = request.getCustomerName() != null && !request.getCustomerName().isBlank()
                ? request.getCustomerName().trim()
                : order.getCustomerName();
        String customerPhone = request.getCustomerPhone() != null && !request.getCustomerPhone().isBlank()
                ? request.getCustomerPhone().trim()
                : order.getCustomerPhone();

        boolean isCustomer = currentUser != null && "CUSTOMER".equalsIgnoreCase(currentUser.role());
        if (isCustomer && order.getUserId() != null && !order.getUserId().equals(currentUser.id())) {
            throw new ApiException(403, "FORBIDDEN", "Bạn chỉ có thể yêu cầu hoàn hàng cho đơn hàng của chính mình.");
        }

        // Khách tự gửi yêu cầu online (tài khoản khách, hoặc trang tra cứu công khai khi chưa đăng nhập): chỉ
        // trong RETURN_DAYS ngày kể từ lúc giao thành công, mỗi đơn một lần. Nhân viên tạo tại quầy thì không chặn.
        if (isCustomer || currentUser == null) {
            String blocked = customerReturnBlock(order, LocalDateTime.now(ZoneOffset.UTC));
            if (blocked != null) throw new ApiException(400, "RETURN_NOT_ALLOWED", blocked);
        }

        boolean isInstant = currentUser != null && !isCustomer && request.isInstantComplete();
        String initialStatus = isInstant ? "COMPLETED" : "PENDING";
        LocalDateTime now = LocalDateTime.now();
        int createdById = currentUser != null ? currentUser.id() : (order.getUserId() != null ? order.getUserId() : 1);

        int returnRequestId = returnRepository.insertReturnRequest(
                order.getOrderId(),
                order.getUserId() != null ? order.getUserId() : (currentUser != null ? currentUser.id() : null),
                reason.trim(),
                initialStatus,
                now,
                createdById,
                requestType,
                customerName,
                customerPhone,
                request.getBankCode(),
                request.getBankAccountNumber(),
                request.getBankAccountName(),
                request.getReturnShippingFee() != null ? request.getReturnShippingFee() : BigDecimal.ZERO,
                request.getReturnShippingPayer() != null ? request.getReturnShippingPayer() : "CUSTOMER",
                request.getReturnTrackingCode(),
                request.getEvidenceUrls()
        );

        BigDecimal totalRefund = BigDecimal.ZERO;
        PaidRatio ratio = paidRatio(order.getOrderId());

        for (CreateReturnRequest.ItemRequest itemReq : items) {
            ReturnableOrderResponse.OrderItemDetail detail = orderItemMap.get(itemReq.getOrderItemId());
            int qtyReturned = itemReq.getQuantityReturned();
            int qtyReceived = isInstant
                    ? (itemReq.getQuantityReceived() != null ? itemReq.getQuantityReceived() : qtyReturned)
                    : 0;
            int qtyRestocked = isInstant
                    ? (itemReq.getQuantityRestocked() != null ? itemReq.getQuantityRestocked() : qtyReceived)
                    : 0;
            BigDecimal refund = itemReq.getRefundAmount() != null
                    ? itemReq.getRefundAmount()
                    : defaultRefund(detail.getUnitPrice(), isInstant ? qtyReceived : qtyReturned, ratio);

            int returnRequestItemId = returnRepository.insertReturnRequestItem(
                    returnRequestId,
                    itemReq.getOrderItemId(),
                    qtyReturned,
                    itemReq.getItemReason() != null ? itemReq.getItemReason().trim() : reason.trim(),
                    qtyReceived,
                    qtyRestocked,
                    refund
            );

            if (isInstant && qtyRestocked > 0) {
                returnRepository.restockProductDetail(detail.getDetailId(), qtyRestocked);
                String idempotencyKey = "RESTOCK:RET-" + returnRequestId + ":ITEM-" + returnRequestItemId + ":" + UUID.randomUUID().toString().substring(0, 8);
                returnRepository.insertStockAdjustmentRestock(
                        detail.getDetailId(),
                        qtyRestocked,
                        currentUser.id(),
                        "Nhập lại kho từ hoàn hàng tại quầy #" + orderNumber + " (Yêu cầu #" + returnRequestId + ")",
                        returnRequestItemId > 0 ? returnRequestItemId : null,
                        idempotencyKey
                );
            }

            if (isInstant) {
                totalRefund = totalRefund.add(refund);
            }
        }

        if (isInstant) {
            ensureRefundWithinPaid(order.getOrderId(), totalRefund, returnRequestId);
            returnRepository.updateReturnRequestStatus(returnRequestId, "COMPLETED", currentUser.id(), now);
            if (totalRefund.compareTo(BigDecimal.ZERO) > 0) {
                returnRepository.updatePaymentRefund(order.getOrderId(), totalRefund);
            }
        }

        // Trả tại quầy (hoàn tất ngay) không báo khách: khách đứng tại quầy, cửa hàng không biết chắc là tài khoản nào
        if (!isInstant) {
            notifyCustomer(order.getOrderId(), "Đã gửi yêu cầu trả hàng",
                    "Yêu cầu trả hàng cho đơn " + orderNumber + " đã được gửi. Cửa hàng sẽ kiểm tra và phản hồi sớm nhất.");
            notifyStore(returnRequestId, "Có yêu cầu trả hàng mới",
                    "Đơn " + orderNumber + ": " + (customerName != null ? customerName : "khách") + " yêu cầu trả hàng. Lý do: "
                            + reason.trim() + ". Vào Trả hàng để duyệt.");
        }

        logger.info("Created return request {} (instant={}) for order {}", returnRequestId, isInstant, orderNumber);
        return returnRepository.findReturnRequestById(returnRequestId)
                .orElseThrow(() -> new ApiException(500, "SYSTEM_ERROR", "Lỗi tạo yêu cầu hoàn hàng."));
    }

    // ==========================================
    // GET RETURNS LIST & DETAIL
    // ==========================================

    @Transactional(readOnly = true)
    public Map<String, Object> getReturnRequests(String status, String search, int page, int pageSize) {
        return getReturnRequests(status, search, null, null, null, page, pageSize);
    }

    /** Danh sách có lọc kênh (IN_STORE / WEB / FACEBOOK) và khoảng ngày gửi yêu cầu. */
    @Transactional(readOnly = true)
    public Map<String, Object> getReturnRequests(String status, String search, String channel,
                                                 java.time.LocalDate dateFrom, java.time.LocalDate dateTo, int page, int pageSize) {
        int safePage = Math.max(1, page);
        int safeSize = Math.min(100, Math.max(1, pageSize));
        int offset = (safePage - 1) * safeSize;

        List<ReturnRequestResponse> content = returnRepository.findReturnRequests(status, search, channel, dateFrom, dateTo, offset, safeSize);
        int totalElements = returnRepository.countReturnRequests(status, search, channel, dateFrom, dateTo);
        int totalPages = Math.max(1, (int) Math.ceil((double) totalElements / safeSize));

        return Map.of(
                "content", content,
                "totalElements", totalElements,
                "totalPages", totalPages,
                "currentPage", safePage,
                "pageSize", safeSize
        );
    }

    @Transactional(readOnly = true)
    public ReturnRequestResponse getReturnRequestById(int returnRequestId) {
        return returnRepository.findReturnRequestById(returnRequestId)
                .orElseThrow(() -> new ApiException(404, "RETURN_NOT_FOUND", "Không tìm thấy yêu cầu hoàn hàng ID: " + returnRequestId));
    }

    // ==========================================
    // PROCESS RETURN REQUEST (WORKFLOW)
    // ==========================================

    @Transactional
    public ReturnRequestResponse processReturnRequest(int returnRequestId, ProcessReturnRequest request) {
        Account currentUser = sessionAccess.current();

        // Check role: OWNER, ADMIN, FAMILY_MEMBER (hệ thống đã bỏ vai trò STAFF, thay bằng FAMILY_MEMBER)
        String userRole = currentUser.role();
        if (!Set.of("OWNER", "ADMIN", "FAMILY_MEMBER").contains(userRole)) {
            throw new ApiException(403, "FORBIDDEN", "Chỉ Quản lý (Owner/Admin) hoặc Thành viên gia đình mới có quyền xử lý hoàn hàng.");
        }

        ReturnRequestResponse returnReq = getReturnRequestById(returnRequestId);
        String currentStatus = returnReq.getStatus();
        String action = request.getAction() != null ? request.getAction().toUpperCase() : "";

        if (action.isBlank()) {
            throw new ApiException(400, "ACTION_REQUIRED", "Hành động xử lý (action) không được để trống.");
        }

        LocalDateTime now = LocalDateTime.now();

        if (request.getReturnShippingFee() != null || request.getReturnShippingPayer() != null || request.getReturnTrackingCode() != null) {
            returnRepository.updateReturnOnlineInfo(
                returnRequestId,
                request.getReturnShippingFee(),
                request.getReturnShippingPayer(),
                request.getReturnTrackingCode()
            );
        }

        switch (action) {
            case "APPROVE" -> {
                if (!"PENDING".equals(currentStatus)) {
                    throw new ApiException(400, "INVALID_STATE", "Chỉ có thể phê duyệt yêu cầu ở trạng thái Chờ xử lý (PENDING).");
                }
                returnRepository.updateReturnRequestStatus(returnRequestId, "APPROVED", currentUser.id(), now);
                notifyCustomer(returnReq.getOrderId(), "Yêu cầu trả hàng đã được duyệt",
                        "Yêu cầu trả hàng cho đơn " + returnReq.getOrderNumber() + " đã được duyệt."
                                + " Vui lòng đóng gói, gửi hàng về cửa hàng rồi nhập mã vận đơn ở trang đơn hàng.");
                publishFacebookReturnStatus(returnReq, "APPROVED", null, null);
            }

            case "REJECT" -> {
                if ("COMPLETED".equals(currentStatus) || "REJECTED".equals(currentStatus)) {
                    throw new ApiException(400, "INVALID_STATE", "Không thể từ chối yêu cầu đã hoàn tất hoặc đã bị từ chối.");
                }
                // Bắt buộc lý do từ chối (khách xem được). Lưu ở audit_log (RETURN_REJECTED), không thêm cột cho bảng phiếu.
                String rejectReason = trimTo(request.getNote(), 500);
                if (rejectReason == null || rejectReason.length() < 5) {
                    throw new ApiException(400, "REJECT_REASON_REQUIRED", "Vui lòng nhập lý do từ chối (ít nhất 5 ký tự) để báo cho khách.");
                }
                returnRepository.updateReturnRequestStatus(returnRequestId, "REJECTED", currentUser.id(), now);
                returnRepository.audit(currentUser.id(), "RETURN_REJECTED", returnRequestId, rejectReason);
                notifyCustomer(returnReq.getOrderId(), "Yêu cầu trả hàng không được chấp nhận",
                        "Yêu cầu trả hàng cho đơn " + returnReq.getOrderNumber() + " bị từ chối. Lý do: " + rejectReason);
                publishFacebookReturnStatus(returnReq, "REJECTED", rejectReason, null);
            }

            case "RECEIVE" -> {
                // Đúng thứ tự bước: phải Duyệt (APPROVED) rồi mới ghi nhận đã nhận hàng (không nhận thẳng từ Chờ duyệt)
                if (!"APPROVED".equals(currentStatus)) {
                    throw new ApiException(400, "INVALID_STATE", "Chỉ ghi nhận đã nhận hàng sau khi cửa hàng đã duyệt yêu cầu.");
                }
                // Đơn có tài khoản khách: phải chờ khách báo đã gửi hàng (mã vận đơn) rồi mới ghi nhận nhận hàng.
                // Đơn khách vãng lai không có chỗ báo gửi nên không chặn.
                if (returnReq.isOrderHasAccount() && (returnReq.getReturnTrackingCode() == null || returnReq.getReturnTrackingCode().isBlank())) {
                    throw new ApiException(400, "NOT_SHIPPED_YET", "Khách chưa báo đã gửi hàng (chưa có mã vận đơn), chưa thể ghi nhận đã nhận hàng.");
                }

                if (request.getItems() != null && !request.getItems().isEmpty()) {
                    Map<Integer, ReturnRequestResponse.ItemDetail> itemMap = returnReq.getItems().stream()
                            .collect(Collectors.toMap(ReturnRequestResponse.ItemDetail::getReturnRequestItemId, i -> i));

                    for (ProcessReturnRequest.ProcessItemRequest itemReq : request.getItems()) {
                        ReturnRequestResponse.ItemDetail existing = itemMap.get(itemReq.getReturnRequestItemId());
                        if (existing != null) {
                            int qtyRecv = itemReq.getQuantityReceived() != null ? itemReq.getQuantityReceived() : existing.getQuantityReturned();
                            qtyRecv = Math.min(qtyRecv, existing.getQuantityReturned());
                            returnRepository.updateReturnRequestItem(
                                    existing.getReturnRequestItemId(),
                                    qtyRecv,
                                    existing.getQuantityRestocked(),
                                    existing.getRefundAmount()
                            );
                        }
                    }
                }
                returnRepository.updateReturnRequestStatus(returnRequestId, "RECEIVED", currentUser.id(), now);
                notifyCustomer(returnReq.getOrderId(), "Cửa hàng đã nhận hàng trả",
                        "Cửa hàng đã nhận được hàng trả của đơn " + returnReq.getOrderNumber() + "."
                                + " Hàng đang được kiểm tra, tiền hoàn sẽ chuyển sau khi kiểm xong.");
                publishFacebookReturnStatus(returnReq, "RECEIVED", null, null);
            }

            case "COMPLETE" -> {
                if ("COMPLETED".equals(currentStatus)) {
                    throw new ApiException(400, "ALREADY_COMPLETED", "Yêu cầu hoàn hàng này đã được hoàn tất trước đó.");
                }
                if ("REJECTED".equals(currentStatus)) {
                    throw new ApiException(400, "INVALID_STATE", "Không thể hoàn tất yêu cầu đã bị từ chối.");
                }
                // Đúng thứ tự bước: chỉ kiểm hàng, nhập kho và hoàn tiền khi hàng đã về shop (RECEIVED),
                // tránh hoàn tiền khi chưa duyệt / chưa thấy hàng. Trả tại quầy hoàn tất ngay lúc tạo phiếu (instantComplete) nên không qua đây.
                if (!"RECEIVED".equals(currentStatus)) {
                    throw new ApiException(400, "INVALID_STATE", "Chỉ kiểm hàng, nhập kho và hoàn tiền sau khi đã xác nhận nhận hàng về shop.");
                }

                Map<Integer, ReturnRequestResponse.ItemDetail> itemMap = returnReq.getItems().stream()
                        .collect(Collectors.toMap(ReturnRequestResponse.ItemDetail::getReturnRequestItemId, i -> i));

                BigDecimal totalRefund = BigDecimal.ZERO;
                PaidRatio ratio = paidRatio(returnReq.getOrderId());

                List<ProcessReturnRequest.ProcessItemRequest> processItems = request.getItems();
                if (processItems == null || processItems.isEmpty()) {
                    // Default fallback: receive all returned, restock all received, full refund
                    for (ReturnRequestResponse.ItemDetail existing : returnReq.getItems()) {
                        int qtyRecv = existing.getQuantityReceived() > 0 ? existing.getQuantityReceived() : existing.getQuantityReturned();
                        int qtyRestock = existing.getQuantityRestocked() > 0 ? existing.getQuantityRestocked() : qtyRecv;
                        BigDecimal refund = existing.getRefundAmount().compareTo(BigDecimal.ZERO) > 0
                                ? existing.getRefundAmount()
                                : defaultRefund(existing.getUnitPrice(), qtyRecv, ratio);

                        returnRepository.updateReturnRequestItem(
                                existing.getReturnRequestItemId(),
                                qtyRecv,
                                qtyRestock,
                                refund
                        );

                        if (qtyRestock > 0) {
                            returnRepository.restockProductDetail(existing.getDetailId(), qtyRestock);
                            String idempotencyKey = "RESTOCK:RET-" + returnRequestId + ":ITEM-" + existing.getReturnRequestItemId() + ":" + UUID.randomUUID().toString().substring(0, 8);
                            returnRepository.insertStockAdjustmentRestock(
                                    existing.getDetailId(),
                                    qtyRestock,
                                    currentUser.id(),
                                    "Nhập lại kho từ đơn hoàn #" + returnReq.getOrderNumber() + " (Yêu cầu #" + returnRequestId + ")",
                                    existing.getReturnRequestItemId(),
                                    idempotencyKey
                            );
                        }
                        totalRefund = totalRefund.add(refund);
                    }
                } else {
                    for (ProcessReturnRequest.ProcessItemRequest itemReq : processItems) {
                        ReturnRequestResponse.ItemDetail existing = itemMap.get(itemReq.getReturnRequestItemId());
                        if (existing == null) continue;

                        int qtyRecv = itemReq.getQuantityReceived() != null ? itemReq.getQuantityReceived() : existing.getQuantityReturned();
                        int qtyRestock = itemReq.getQuantityRestocked() != null ? itemReq.getQuantityRestocked() : 0;
                        BigDecimal refund = itemReq.getRefundAmount() != null
                                ? itemReq.getRefundAmount()
                                : defaultRefund(existing.getUnitPrice(), qtyRecv, ratio);

                        // Validations
                        if (qtyRecv > existing.getQuantityReturned()) {
                            throw new ApiException(400, "INVALID_RECEIVED_QTY", "Số lượng nhận không được vượt quá số lượng yêu cầu trả.");
                        }
                        if (qtyRestock > qtyRecv) {
                            throw new ApiException(400, "INVALID_RESTOCKED_QTY", "Số lượng nhập lại kho không được vượt quá số lượng thực nhận.");
                        }
                        if (refund.compareTo(BigDecimal.ZERO) < 0) {
                            throw new ApiException(400, "INVALID_REFUND_AMOUNT", "Số tiền hoàn không được âm.");
                        }

                        returnRepository.updateReturnRequestItem(
                                existing.getReturnRequestItemId(),
                                qtyRecv,
                                qtyRestock,
                                refund
                        );

                        if (qtyRestock > 0) {
                            returnRepository.restockProductDetail(existing.getDetailId(), qtyRestock);
                            String idempotencyKey = "RESTOCK:RET-" + returnRequestId + ":ITEM-" + existing.getReturnRequestItemId() + ":" + UUID.randomUUID().toString().substring(0, 8);
                            returnRepository.insertStockAdjustmentRestock(
                                    existing.getDetailId(),
                                    qtyRestock,
                                    currentUser.id(),
                                    "Nhập lại kho từ đơn hoàn #" + returnReq.getOrderNumber() + " (Yêu cầu #" + returnRequestId + ")",
                                    existing.getReturnRequestItemId(),
                                    idempotencyKey
                            );
                        }
                        totalRefund = totalRefund.add(refund);
                    }
                }

                // Tổng hoàn không vượt số khách đã trả (lỗi thì rollback cả phiếu, kể cả nhập kho ở trên)
                ensureRefundWithinPaid(returnReq.getOrderId(), totalRefund);

                // Chuyển phiếu sang COMPLETED TRƯỚC rồi mới cập nhật trạng thái tiền của đơn: updatePaymentRefund cộng
                // tiền hoàn của các phiếu COMPLETED, làm ngược lại thì phiếu này chưa được tính nên đơn trả hết tiền
                // vẫn bị ghi "Đã hoàn tiền một phần" (giống luồng tại quầy ở trên).
                returnRepository.updateReturnRequestStatus(returnRequestId, "COMPLETED", currentUser.id(), now);

                if (totalRefund.compareTo(BigDecimal.ZERO) > 0) {
                    returnRepository.updatePaymentRefund(returnReq.getOrderId(), totalRefund);
                }
                logger.info("Completed return request {} with total refund {}", returnRequestId, totalRefund);
                // Số tiền báo khách = tiền hàng + phí ship shop hoàn (nếu nhân viên có nhập), chuông và Messenger như nhau
                BigDecimal shipBack = request.getReturnShippingFee() != null ? request.getReturnShippingFee() : BigDecimal.ZERO;
                BigDecimal paidBack = totalRefund.add(shipBack);
                notifyCustomer(returnReq.getOrderId(), "Đã hoàn tiền trả hàng",
                        "Yêu cầu trả hàng cho đơn " + returnReq.getOrderNumber() + " đã hoàn tất"
                                + (paidBack.signum() > 0 ? ", cửa hàng đã hoàn " + money(paidBack) + " vào tài khoản của bạn." : "."));
                publishFacebookReturnStatus(returnReq, "COMPLETED", null, paidBack);

                // Báo khách qua email (gửi sau khi lưu xong, chạy ngầm; lỗi email không làm hỏng việc hoàn tất)
                if (returnMailService != null) {
                    int orderId = returnReq.getOrderId();
                    returnRepository.customerRecipient(orderId).ifPresent(to ->
                            returnRepository.findReturnRequestById(returnRequestId)
                                    .ifPresent(done -> returnMailService.sendRefundedAfterCommit(to, done)));
                }
            }

            default -> throw new ApiException(400, "UNKNOWN_ACTION", "Hành động không hợp lệ: " + action + ". Hỗ trợ: APPROVE, REJECT, RECEIVE, COMPLETE.");
        }

        return getReturnRequestById(returnRequestId);
    }

    // ==========================================
    // UPDATE REFUND INFO (khách nhập sai tài khoản nhận tiền)
    // ==========================================

    /**
     * Nhân viên sửa thông tin nhận tiền hoàn khi khách nhập sai (đã gọi điện xác nhận lại với khách).
     * Chỉ khi yêu cầu chưa xong (Chờ duyệt / Đã duyệt / Đã nhận hàng). Ghi audit_log thông tin cũ -> mới (che bớt số tài khoản).
     */
    @Transactional
    public ReturnRequestResponse updateRefundInfo(int returnRequestId, com.thors.module.returns.dto.UpdateRefundInfoRequest request) {
        Account currentUser = sessionAccess.current();
        if (currentUser == null || !Set.of("OWNER", "ADMIN", "FAMILY_MEMBER").contains(currentUser.role())) {
            throw new ApiException(403, "FORBIDDEN", "Chỉ Quản lý hoặc Thành viên gia đình mới sửa được thông tin nhận tiền.");
        }
        ReturnRequestResponse returnReq = getReturnRequestById(returnRequestId);
        if (!Set.of("PENDING", "APPROVED", "RECEIVED").contains(returnReq.getStatus())) {
            throw new ApiException(400, "INVALID_STATE", "Yêu cầu đã hoàn tất hoặc đã bị từ chối nên không sửa thông tin nhận tiền được nữa.");
        }
        if (request == null) {
            throw new ApiException(400, "REFUND_INFO_REQUIRED", "Vui lòng nhập thông tin nhận tiền.");
        }
        String bankCode = request.getBankCode() == null ? "" : request.getBankCode().trim();
        String account = request.getBankAccountNumber() == null ? "" : request.getBankAccountNumber().replaceAll("\\s+", "");
        String name = normalizeAccountName(request.getBankAccountName());
        if (bankCode.isEmpty()) {
            throw new ApiException(400, "BANK_REQUIRED", "Vui lòng chọn ngân hàng nhận tiền.");
        }
        if (!account.matches("\\d{6,20}")) {
            throw new ApiException(400, "INVALID_ACCOUNT_NUMBER", "Số tài khoản chỉ gồm chữ số, từ 6 đến 20 số.");
        }
        if (name.isEmpty() || name.length() > 100) {
            throw new ApiException(400, "INVALID_ACCOUNT_NAME", "Vui lòng nhập tên chủ tài khoản (tối đa 100 ký tự).");
        }

        returnRepository.updateRefundInfo(returnRequestId, bankCode, account, name);
        returnRepository.audit(currentUser.id(), "RETURN_REFUND_INFO_UPDATED", returnRequestId,
                "Sửa thông tin nhận tiền: " + refundInfoText(returnReq.getBankCode(), returnReq.getBankAccountNumber(), returnReq.getBankAccountName())
                        + " -> " + refundInfoText(bankCode, account, name));
        logger.info("Refund info of return request {} updated by user {}", returnRequestId, currentUser.id());
        return getReturnRequestById(returnRequestId);
    }

    // ==========================================
    // KHÁCH: BIÊN LAI CƯỚC GỬI HÀNG TRẢ VỀ
    // ==========================================

    /** Tiền cước khách khai tối đa (chặn nhập nhầm số quá lớn; mức bồi hoàn thực do cửa hàng quyết). */
    static final BigDecimal MAX_CUSTOMER_SHIPPING_FEE = new BigDecimal("2000000");

    /**
     * Phiếu trả hàng mới nhất của đơn thuộc chính khách đang đăng nhập (null nếu chưa có phiếu).
     * Đơn của người khác / khách vãng lai báo 404 (không lộ là đơn có tồn tại).
     */
    private ReturnRequestResponse myLatestReturn(int orderId) {
        Account customer = sessionAccess.current();
        if (customer == null || !"CUSTOMER".equalsIgnoreCase(customer.role())) {
            throw new ApiException(403, "FORBIDDEN", "Chỉ khách hàng mới dùng được chức năng này.");
        }
        Integer ownerId = returnRepository.orderOwnerId(orderId);
        if (ownerId == null || ownerId != customer.id()) {
            throw new ApiException(404, "ORDER_NOT_FOUND", "Không tìm thấy đơn hàng.");
        }
        return returnRepository.latestReturnRequestIdForOrder(orderId)
                .flatMap(returnRepository::findReturnRequestById)
                .orElse(null);
    }

    /** Thông tin gửi hàng trả về của khách (chỉ các trường cần cho khung biên lai, không trả tài khoản ngân hàng). */
    public Map<String, Object> getMyShippingReceipt(int orderId) {
        ReturnRequestResponse r = myLatestReturn(orderId);
        if (r == null) return Map.of();
        Map<String, Object> out = new java.util.LinkedHashMap<>();
        out.put("returnRequestId", r.getReturnRequestId());
        out.put("status", r.getStatus());
        out.put("returnShippingPayer", r.getReturnShippingPayer());
        out.put("trackingCode", r.getReturnTrackingCode());
        out.put("shippingFee", r.getCustomerShippingFee());
        out.put("receiptUrl", r.getShippingReceiptUrl());
        return out;
    }

    /**
     * Khách báo đã gửi hàng trả về: mã vận đơn (bắt buộc), tiền cước đã trả, ảnh biên lai (bắt buộc khi cước > 0).
     * Chỉ khi phiếu mới nhất của đơn đang Đã duyệt (APPROVED); gửi lại thì ghi đè. Ghi audit_log.
     */
    @Transactional
    public Map<String, Object> submitMyShippingReceipt(int orderId, ShippingReceiptRequest request) {
        ReturnRequestResponse r = myLatestReturn(orderId);
        if (r == null || !"APPROVED".equals(r.getStatus())) {
            throw new ApiException(400, "INVALID_STATE",
                    "Chỉ báo gửi hàng sau khi cửa hàng đã duyệt yêu cầu trả hàng và trước khi cửa hàng nhận được hàng.");
        }
        if (request == null) {
            throw new ApiException(400, "SHIPMENT_REQUIRED", "Vui lòng nhập thông tin gửi hàng.");
        }
        String tracking = trimTo(request.getTrackingCode(), 100);
        BigDecimal fee = request.getShippingFee();
        String receiptUrl = trimTo(request.getReceiptUrl(), 500);
        if (tracking == null) {
            throw new ApiException(400, "TRACKING_REQUIRED", "Vui lòng nhập mã vận đơn.");
        }
        if (fee == null || fee.signum() < 0 || fee.compareTo(MAX_CUSTOMER_SHIPPING_FEE) > 0) {
            throw new ApiException(400, "INVALID_SHIPPING_FEE", "Tiền cước phải từ 0 đến 2.000.000 ₫.");
        }
        if (receiptUrl != null && !receiptUrl.startsWith("https://")) {
            throw new ApiException(400, "INVALID_RECEIPT", "Ảnh biên lai không hợp lệ, vui lòng tải lại.");
        }
        if (fee.signum() > 0 && receiptUrl == null) {
            throw new ApiException(400, "RECEIPT_REQUIRED", "Vui lòng tải lên ảnh biên lai cước vận chuyển.");
        }

        BigDecimal roundedFee = fee.setScale(0, java.math.RoundingMode.HALF_UP);
        returnRepository.updateShippingReceipt(r.getReturnRequestId(), tracking, roundedFee, receiptUrl);
        returnRepository.audit(sessionAccess.current().id(), "RETURN_SHIPPING_RECEIPT", r.getReturnRequestId(),
                "Khách báo đã gửi hàng: mã vận đơn " + tracking + ", cước " + roundedFee.toPlainString() + " ₫");
        notifyStore(r.getReturnRequestId(), "Khách đã gửi hàng trả",
                "Đơn " + r.getOrderNumber() + ": khách đã gửi hàng trả (yêu cầu #" + r.getReturnRequestId() + "), mã vận đơn " + tracking
                        + ". Nhận được hàng thì vào Trả hàng bấm \"Đã nhận hàng\".");
        return getMyShippingReceipt(orderId);
    }

    // ==========================================
    // THÔNG BÁO (giống thông báo đơn hàng)
    // ==========================================

    /** Báo khách có tài khoản của đơn; bấm vào mở trang đơn hàng. Đơn khách vãng lai / Facebook thì bỏ qua. */
    private void notifyCustomer(int orderId, String title, String message) {
        if (notifications == null) return;
        Integer customerId = returnRepository.customerAccountId(orderId);
        if (customerId == null) return;
        notifications.toUser(customerId, NotificationTypes.RETURN_REQUEST, title, message,
                NotificationTypes.ENTITY_ORDER, orderId);
    }

    /** Báo chủ shop (chỉ Owner xử lý trang Trả hàng); bấm vào mở thẳng phiếu trả hàng. */
    private void notifyStore(int returnRequestId, String title, String message) {
        if (notifications == null) return;
        notifications.toRole("OWNER", NotificationTypes.RETURN_REQUEST, title, message,
                NotificationTypes.ENTITY_RETURN_REQUEST, returnRequestId);
    }

    private static String money(BigDecimal amount) {
        return String.format(java.util.Locale.ROOT, "%,d", amount.setScale(0, java.math.RoundingMode.HALF_UP).longValue())
                .replace(',', '.') + " ₫";
    }

    /** Cắt khoảng trắng, rỗng thì null, dài quá thì cắt bớt. */
    private static String trimTo(String value, int max) {
        if (value == null || value.isBlank()) return null;
        String v = value.trim();
        return v.length() > max ? v.substring(0, max) : v;
    }

    /** Tên chủ tài khoản như ngân hàng hiển thị: viết hoa, bỏ dấu, gộp khoảng trắng (vd "Nguyễn Văn A" -> "NGUYEN VAN A"). */
    static String normalizeAccountName(String raw) {
        if (raw == null) return "";
        String noMarks = java.text.Normalizer.normalize(raw, java.text.Normalizer.Form.NFD).replaceAll("\\p{M}+", "");
        return noMarks.replace('đ', 'd').replace('Đ', 'D').trim().replaceAll("\\s+", " ").toUpperCase(java.util.Locale.ROOT);
    }

    /** "MB ****2424 NGUYEN VAN A" cho nhật ký (chỉ lộ 4 số cuối). */
    private static String refundInfoText(String bankCode, String account, String name) {
        String acc = account == null || account.isBlank() ? "(trống)" : ReturnMailService.maskAccount(account);
        return (bankCode == null ? "" : bankCode + " ") + acc + (name == null || name.isBlank() ? "" : " " + name);
    }

    // ==========================================
    // UPLOAD EVIDENCE (IMAGE / VIDEO)
    // ==========================================

    public Map<String, Object> uploadEvidence(MultipartFile file) {
        if (file == null || file.isEmpty()) {
            throw new ApiException(400, "FILE_EMPTY", "Vui lòng chọn ảnh hoặc video.");
        }
        if (file.getSize() > 25 * 1024 * 1024) {
            throw new ApiException(400, "FILE_TOO_LARGE", "Dung lượng tệp tối đa là 25MB.");
        }
        // Endpoint công khai: chỉ nhận ảnh / video (khớp accept="image/*,video/*" ở CustomerReturnDialog),
        // không để khách vãng lai đẩy tệp tùy ý (pdf, zip, html...) lên Cloudinary
        String contentType = file.getContentType();
        if (contentType == null || !(contentType.startsWith("image/") || contentType.startsWith("video/"))) {
            throw new ApiException(400, "FILE_TYPE_INVALID", "Chỉ nhận tệp ảnh hoặc video.");
        }
        if (cloudinary == null) {
            throw new ApiException(500, "CLOUDINARY_NOT_CONFIGURED", "Dịch vụ tải tệp chưa được cấu hình.");
        }

        try {
            Map<?, ?> uploadResult = cloudinary.uploader().upload(
                    file.getBytes(),
                    ObjectUtils.asMap(
                            "folder", "thors/returns",
                            "resource_type", "auto"
                    )
            );
            return Map.of(
                    "url", uploadResult.get("secure_url"),
                    "resourceType", uploadResult.get("resource_type") != null ? uploadResult.get("resource_type") : "image"
            );
        } catch (IOException e) {
            logger.error("Failed to upload evidence to Cloudinary: ", e);
            // Chi tiết lỗi đã ghi log; không trả lỗi nội bộ của Cloudinary ra ngoài
            throw new ApiException(500, "UPLOAD_FAILED", "Không thể tải tệp lên. Vui lòng thử lại.");
        }
    }
}

