package com.thors.module.order.service;

import com.thors.common.ApiException;
import com.thors.module.account.entity.Account;
import com.thors.module.notification.service.NotificationPublisher;
import com.thors.module.notification.service.NotificationTypes;
import com.thors.module.order.dto.OrderViews;
import com.thors.module.order.dto.OrderViews.Detail;
import com.thors.module.order.dto.OrderViews.Page;
import com.thors.module.order.repository.OrderBoard;
import com.thors.module.order.repository.OrderRepository;
import com.thors.module.sales.service.InStoreSaleCompleter;
import com.thors.module.warehouse.repository.WarehouseStore;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * NGHIỆP VỤ ĐƠN HÀNG ONLINE sau khi đơn đã được tạo (việc tạo đơn nằm ở CheckoutService).
 *
 * <ul>
 *   <li>Xem: danh sách, số đơn theo trạng thái / tab, chi tiết đơn. Khách chỉ thấy đơn của chính mình.
 *   <li>Đổi trạng thái: xác nhận, từ chối, giao hàng, đã giao, hủy, hoàn tất ({@link #changeStatus}).
 *   <li>Giao không thành công: báo thất bại, giao lại, hủy đơn.
 *   <li>Tiền: ghi nhận khách đã trả online, lưu tài khoản nhận hoàn, xác nhận đã hoàn tiền.
 *   <li>Việc nền (OrderScheduler gọi): hủy đơn quá hạn thanh toán, tự hoàn tất đơn đã giao.
 * </ul>
 *
 * Mỗi lần đổi trạng thái đều báo cho các bên liên quan: thông báo trên web, email, tin Messenger (đơn Facebook).
 */
@Service
public class OrderService {
    /** Số đơn tối đa mỗi trang; client xin nhiều hơn thì cũng chỉ trả bấy nhiêu. */
    private static final int MAX_SIZE = 50;

    /** Các vai trò xử lý đơn online của cửa hàng. */
    private static final Set<String> STORE_ROLES = Set.of("OWNER", "FAMILY_MEMBER");

    /** Vai trò nhận thông báo hoàn tiền (chỉ chủ shop; cùng tên với Account.role()). */
    private static final String OWNER_ROLE = "OWNER";

    /** Luồng xử lý của cửa hàng (Owner và Family Member): trạng thái hiện tại -> các trạng thái được chuyển tới. */
    private static final Map<String, List<String>> OWNER_FLOW =
            Map.of(
                    OrderStatus.PENDING_CONFIRMATION,
                    List.of(OrderStatus.AWAITING_PICKUP, OrderStatus.REJECTED),
                    OrderStatus.AWAITING_PICKUP, List.of(OrderStatus.SHIPPING),
                    OrderStatus.SHIPPING, List.of(OrderStatus.DELIVERED));

    /**
     * Customer: hủy khi cửa hàng chưa xác nhận; bấm "Đã nhận hàng" khi đơn đã giao. Owner không tự
     * hoàn tất đơn, nếu khách không bấm thì hệ thống tự hoàn tất sau AUTO_COMPLETE_DAYS ngày.
     */
    private static final Map<String, List<String>> CUSTOMER_FLOW =
            Map.of(
                    OrderStatus.AWAITING_PAYMENT, List.of(OrderStatus.CANCELLED),
                    OrderStatus.PENDING_CONFIRMATION, List.of(OrderStatus.CANCELLED),
                    OrderStatus.DELIVERED, List.of(OrderStatus.COMPLETED));

    /** Số ngày sau khi giao mà khách chưa xác nhận thì đơn tự hoàn tất. */
    private static final int AUTO_COMPLETE_DAYS = 3;

    /**
     * Các vai trò nhận thông báo đơn hàng phía cửa hàng (cùng tên với Account.role()). Người nhà xử lý đơn
     * như chủ shop nên cũng nhận đủ thông báo.
     */
    private static final List<String> STORE_NOTIFY_ROLES = List.of("OWNER", "FAMILY_MEMBER");

    /**
     * Hình thức giao: SELF = cửa hàng tự giao (địa chỉ gần), GHN = tạo vận đơn GHN (địa chỉ xa). Chỉ GHN đã
     * kết nối API nên các hãng khác (GHTK, Viettel Post, J&T) không còn chọn được; đơn cũ vẫn giữ giá trị.
     */
    private static final Set<String> ALLOWED_CARRIERS = Set.of("SELF", "GHN");

    /** Bộ lọc hình thức thanh toán: khớp đúng giá trị cột orders.payment_method. */
    private static final Set<String> PAYMENT_FILTERS = Set.of("COD", "ONLINE", "CASH");

    /** Bộ lọc nguồn đơn: WEB (khách tự đặt) hoặc FACEBOOK (nhân viên tạo từ Social POS). */
    private static final Set<String> SOURCE_FILTERS = Set.of("WEB", "FACEBOOK");

    private final OrderRepository orders;
    private final NotificationPublisher notifications;
    private final GhnShippingService ghnShipping;
    /** Sự kiện gửi tin Messenger cho khách Facebook sau khi transaction đổi trạng thái/hoàn tiền commit. */
    public record FacebookOrderStatusEvent(
            int orderId,
            String orderNumber,
            String psid,
            String targetStatus,
            String reason,
            String carrier,
            long totalAmount,
            boolean refundPending,
            boolean refundAccountKnown) {}

    private final WarehouseStore warehouse;
    private final OrderMailService orderMail;
    private final InStoreSaleCompleter inStoreSales;
    private final ApplicationEventPublisher events;

    public OrderService(
            OrderRepository orders,
            NotificationPublisher notifications,
            GhnShippingService ghnShipping,
            WarehouseStore warehouse,
            OrderMailService orderMail) {
        this(orders, notifications, ghnShipping, warehouse, orderMail, null, null);
    }

    public OrderService(
            OrderRepository orders,
            NotificationPublisher notifications,
            GhnShippingService ghnShipping,
            WarehouseStore warehouse,
            OrderMailService orderMail,
            InStoreSaleCompleter inStoreSales) {
        this(orders, notifications, ghnShipping, warehouse, orderMail, inStoreSales, null);
    }

    public OrderService(
            OrderRepository orders,
            NotificationPublisher notifications,
            GhnShippingService ghnShipping,
            WarehouseStore warehouse,
            OrderMailService orderMail,
            ApplicationEventPublisher events) {
        this(orders, notifications, ghnShipping, warehouse, orderMail, null, events);
    }

    @Autowired
    public OrderService(
            OrderRepository orders,
            NotificationPublisher notifications,
            GhnShippingService ghnShipping,
            WarehouseStore warehouse,
            OrderMailService orderMail,
            InStoreSaleCompleter inStoreSales,
            ApplicationEventPublisher events) {
        this.orders = orders;
        this.inStoreSales = inStoreSales;
        this.notifications = notifications;
        this.ghnShipping = ghnShipping;
        this.orderMail = orderMail;
        this.warehouse = warehouse;
        this.events = events;
    }

    /** Người của cửa hàng: chủ shop hoặc người nhà. */
    private static boolean isStore(Account actor) {
        return STORE_ROLES.contains(actor.role());
    }

    private static boolean isCustomer(Account actor) {
        return "CUSTOMER".equals(actor.role());
    }

    /** Chỉ khách, chủ shop và người nhà dùng được module đơn online; vai trò khác (vd Staff, Admin) bị chặn 403. */
    private static void requireOrderAccess(Account actor) {
        if (!isCustomer(actor) && !isStore(actor))
            throw new ApiException(403, "ROLE", "Vai trò này không được xem đơn hàng online.");
    }

    /**
     * View Order List: Customer thấy đơn của chính mình; Owner và Family Member thấy mọi đơn
     * online. Có lọc theo trạng thái, ngày đặt (dateFrom, dateTo, gồm cả hai đầu), hình thức thanh
     * toán (COD / ONLINE / CASH), tìm theo mã đơn / tên / số điện thoại người nhận và phân trang.
     */
    public Page list(
            Account actor,
            String status,
            String q,
            LocalDate dateFrom,
            LocalDate dateTo,
            String paymentMethod,
            String source,
            int page,
            int size) {
        return list(actor, status, q, dateFrom, dateTo, paymentMethod, source, null, null, null, null, page, size);
    }

    /**
     * Như trên; tab != null (chỉ cửa hàng) là màn hình kiểu Kênh người bán: lọc theo tab / tab con (xem
     * OrderBoard), đơn vị vận chuyển (SELF / GHN / NONE) và sắp xếp. Khi có tab thì bỏ qua status.
     */
    public Page list(
            Account actor,
            String status,
            String q,
            LocalDate dateFrom,
            LocalDate dateTo,
            String paymentMethod,
            String source,
            String tab,
            String sub,
            String carrier,
            String sort,
            int page,
            int size) {
        requireOrderAccess(actor);
        OrderBoard.Filter board = boardFilter(actor, tab, sub, carrier, sort);
        if (board != null) status = null;
        // status=RETURNS: tab "Trả hàng" của khách (đơn còn trong hạn trả hàng + đơn đã có yêu cầu trả hàng)
        boolean returnsTab = RETURNS_TAB.equalsIgnoreCase(String.valueOf(blankToNull(status)));
        List<String> statuses = returnsTab ? List.of() : parseStatuses(status);
        String safeQuery = blankToNull(q);
        if (safeQuery != null && safeQuery.length() > 100)
            throw new ApiException(400, "QUERY", "Từ khóa tìm kiếm quá dài.");

        if (dateFrom != null && dateTo != null && dateFrom.isAfter(dateTo))
            throw new ApiException(400, "DATE_RANGE", "Ngày bắt đầu phải trước hoặc bằng ngày kết thúc.");

        String safePayment = blankToNull(paymentMethod);
        if (safePayment != null) {
            safePayment = safePayment.toUpperCase();
            if (!PAYMENT_FILTERS.contains(safePayment))
                throw new ApiException(400, "PAYMENT_METHOD", "Hình thức thanh toán không hợp lệ.");
        }

        // Khách chỉ thấy đơn của mình nên bộ lọc nguồn không có ý nghĩa, bỏ qua
        String safeSource = normalizeSource(actor, source);

        int safePage = Math.max(page, 0);
        int safeSize = Math.min(Math.max(size, 1), MAX_SIZE);
        Integer customerId = isCustomer(actor) ? actor.id() : null;

        var slice =
                orders.search(
                        customerId,
                        OrderStatus.TYPE_ONLINE,
                        statuses,
                        safeQuery,
                        dateFrom,
                        dateTo,
                        safePayment,
                        safeSource,
                        returnsTab ? OrderRepository.RETURN_DAYS : null,
                        board,
                        safePage,
                        safeSize);
        int totalPages = (int) Math.ceil(slice.total() / (double) safeSize);
        return new Page(slice.items(), safePage, safeSize, slice.total(), totalPages);
    }

    /** Kiểm tra bộ lọc tab của màn hình cửa hàng; null = không dùng tab (khách luôn null). */
    private static OrderBoard.Filter boardFilter(Account actor, String tab, String sub, String carrier, String sort) {
        String safeTab = upper(tab);
        if (safeTab == null || !isStore(actor)) return null;
        if (!OrderBoard.isTab(safeTab)) throw new ApiException(400, "TAB", "Tab đơn hàng không hợp lệ.");
        String safeSub = upper(sub);
        if (safeSub != null && !OrderBoard.isSub(safeTab, safeSub))
            throw new ApiException(400, "SUB_TAB", "Tab con không hợp lệ.");
        String safeCarrier = upper(carrier);
        if (safeCarrier != null && !OrderBoard.isCarrier(safeCarrier))
            throw new ApiException(400, "CARRIER", "Đơn vị vận chuyển không hợp lệ.");
        String safeSort = upper(sort);
        if (safeSort != null && !OrderBoard.isSort(safeSort))
            throw new ApiException(400, "SORT", "Cách sắp xếp không hợp lệ.");
        return new OrderBoard.Filter(safeTab, safeSub, safeCarrier, safeSort);
    }

    /** Chuẩn hóa tham số lọc: bỏ khoảng trắng, viết hoa; rỗng thì null. */
    private static String upper(String value) {
        String v = blankToNull(value);
        return v == null ? null : v.toUpperCase();
    }

    /** Số đơn cho từng tab / tab con của màn hình cửa hàng (chỉ Owner, Family Member). */
    public Map<String, Long> boardCounts(Account actor, String source) {
        requireOrderAccess(actor);
        if (!isStore(actor)) throw new ApiException(403, "ROLE", "Chỉ cửa hàng mới xem được số đơn theo tab.");
        return orders.boardCounts(OrderStatus.TYPE_ONLINE, normalizeSource(actor, source));
    }

    /** Kiểm tra bộ lọc nguồn đơn (WEB / FACEBOOK); khách thì luôn null vì chỉ xem đơn của mình. */
    private String normalizeSource(Account actor, String source) {
        String safeSource = isCustomer(actor) ? null : blankToNull(source);
        if (safeSource != null) {
            safeSource = safeSource.toUpperCase();
            if (!SOURCE_FILTERS.contains(safeSource))
                throw new ApiException(400, "SOURCE", "Nguồn đơn không hợp lệ.");
        }
        return safeSource;
    }

    /** Số đơn theo từng trạng thái: Customer đếm đơn của mình, nhân viên cửa hàng đếm mọi đơn online. */
    public Map<String, Long> counts(Account actor) {
        return counts(actor, null);
    }

    /** Số đơn theo từng trạng thái có thể lọc thêm theo nguồn (WEB hoặc FACEBOOK). */
    public Map<String, Long> counts(Account actor, String source) {
        requireOrderAccess(actor);
        String safeSource = normalizeSource(actor, source);
        return orders.countByStatus(isCustomer(actor) ? actor.id() : null, OrderStatus.TYPE_ONLINE, safeSource);
    }

    /**
     * View Order Detail: Customer chỉ xem đơn của mình (đơn của người khác trả 404 để không lộ đơn có
     * tồn tại); nhân viên cửa hàng xem mọi đơn online, kèm thông tin khách.
     */
    public Detail detail(Account actor, int orderId) {
        requireOrderAccess(actor);
        var found =
                orders.find(orderId, isStore(actor))
                        .filter(f -> OrderStatus.TYPE_ONLINE.equals(f.orderType()))
                        .filter(f -> !isCustomer(actor) || f.userId() == actor.id())
                        .orElseThrow(
                                () -> new ApiException(404, "ORDER_NOT_FOUND", "Không tìm thấy đơn hàng."));
        return found.detail();
    }

    // ------------------------------------------------------------------
    // Thông báo khi có đơn mới: gọi từ mọi nơi tạo đơn online (checkout, thanh toán xong)
    // ------------------------------------------------------------------

    /**
     * Gọi ngay sau khi một đơn online mới được tạo (checkout). Đơn chờ thanh toán
     * online thì chỉ báo khách; chủ shop chỉ được báo khi đơn đã sẵn sàng để xác nhận.
     */
    public void notifyOrderPlaced(int customerId, int orderId, String orderNumber, String orderStatus) {
        if (OrderStatus.AWAITING_PAYMENT.equals(orderStatus)) {
            notifyCustomer(
                    customerId,
                    orderId,
                    "Đặt hàng thành công",
                    "Đơn " + orderNumber + " đã được tạo. Vui lòng thanh toán để cửa hàng xử lý đơn.");
            return;
        }
        notifyCustomer(
                customerId,
                orderId,
                "Đặt hàng thành công",
                "Đơn " + orderNumber + " đã được ghi nhận và đang chờ cửa hàng xác nhận.");
        notifyOwnersNewOrder(orderId, orderNumber);
    }

    /**
     * Báo chủ shop có đơn đang chờ xác nhận. Gọi thêm ở chỗ xử lý thanh toán online thành công (đơn
     * chuyển từ AWAITING_PAYMENT sang PENDING_CONFIRMATION).
     */
    public void notifyOwnersNewOrder(int orderId, String orderNumber) {
        notifyStore(orderId, "Có đơn hàng online mới", "Đơn " + orderNumber + " đang chờ xác nhận.");
    }

    /**
     * Đơn Facebook vừa được nhân viên tạo từ Social POS: báo những người xử lý đơn còn lại của cửa hàng
     * (người tạo đơn tự biết nên không báo lại). Đơn Facebook không có tài khoản khách nên không báo khách.
     */
    public void notifyFacebookOrderCreated(Account creator, int orderId, String orderNumber) {
        notifyStoreExcept(
                creator.id(),
                orderId,
                "Có đơn hàng Facebook mới",
                "Đơn " + orderNumber + " vừa được " + actorName(creator) + " tạo từ Facebook và đang chờ xác nhận.");
    }

    /** Báo cho mọi người xử lý đơn của cửa hàng (chủ shop và người nhà). */
    private void notifyStore(int orderId, String title, String message) {
        for (String role : STORE_NOTIFY_ROLES)
            notifications.toRole(
                    role, NotificationTypes.ORDER_STATUS, title, message, NotificationTypes.ENTITY_ORDER, orderId);
    }

    /** Báo những người xử lý đơn khác của cửa hàng, trừ người vừa thao tác. */
    private void notifyStoreExcept(int actorId, int orderId, String title, String message) {
        List<Integer> others = orders.storeUserIds().stream().filter(id -> id != actorId).toList();
        notifications.toUsers(
                others, NotificationTypes.ORDER_STATUS, title, message, NotificationTypes.ENTITY_ORDER, orderId);
    }

    /** Chỉ chủ shop: các việc chỉ Owner làm được (xác nhận đã hoàn tiền). */
    private void notifyOwner(int orderId, String title, String message) {
        notifications.toRole(
                OWNER_ROLE, NotificationTypes.ORDER_STATUS, title, message, NotificationTypes.ENTITY_ORDER, orderId);
    }

    /** Tên người thao tác để ghi trong thông báo; chưa có tên thì gọi theo vai trò. */
    private static String actorName(Account actor) {
        String name = actor.fullName();
        if (name == null || name.isBlank()) return "OWNER".equals(actor.role()) ? "chủ shop" : "người nhà";
        return name.trim();
    }

    /**
     * Module thanh toán gọi khi xác nhận khách đã trả tiền online (webhook PayOS hoặc lần kiểm tra trạng
     * thái), thay cho việc tự cập nhật bảng orders. Gọi nhiều lần cho cùng một đơn cũng chỉ báo một lần.
     *
     * <ul>
     *   <li>Đơn đang chờ thanh toán: chuyển sang chờ xác nhận, báo khách và báo chủ shop có đơn mới.
     *   <li>Đơn đã hủy / hết hạn / bị từ chối mà khách vẫn trả tiền: báo chủ shop để hoàn tiền.
     * </ul>
     */
    @Transactional
    public void onOnlinePaymentPaid(int orderId) {
        var p = orders.findPayableForUpdate(orderId).orElse(null);
        // Đơn đã được khóa dòng và đã PAID thì bỏ qua: webhook PayOS có thể gọi lại nhiều lần cho cùng một đơn
        if (p == null || "PAID".equalsIgnoreCase(p.paymentStatus())) return;
        // Đơn bán tại quầy trả bằng chuyển khoản: chuyển cho module bán tại quầy xử lý
        if ("In-Store".equals(p.orderType())) {
            if (inStoreSales != null) inStoreSales.onTransferPaid(orderId);
            return;
        }
        orders.markOnlinePaid(orderId);

        String number = p.orderNumber();
        switch (p.orderStatus()) {
            case OrderStatus.AWAITING_PAYMENT -> {
                notifyCustomer(p.userId(), orderId, "Thanh toán thành công",
                        "Đơn " + number + " đã được thanh toán và đang chờ cửa hàng xác nhận.");
                notifyOwnersNewOrder(orderId, number);
            }
            case OrderStatus.CANCELLED, OrderStatus.EXPIRED, OrderStatus.REJECTED -> {
                notifyCustomer(p.userId(), orderId, "Đã nhận thanh toán cho đơn đã đóng",
                        "Cửa hàng đã nhận tiền cho đơn " + number
                                + " nhưng đơn đã đóng trước đó. Cửa hàng sẽ liên hệ để hoàn tiền cho bạn.");
                // Chỉ Owner bấm được "Đã hoàn tiền" nên chỉ báo Owner (giống khi khách hủy đơn đã trả tiền)
                notifyOwner(
                        orderId,
                        "Cần hoàn tiền cho khách",
                        "Đơn " + number + " đã " + closedLabel(p.orderStatus())
                                + " nhưng khách vừa thanh toán online. Vui lòng hoàn tiền cho khách.");
            }
            default -> {}
        }
    }

    /** Chữ mô tả lý do đơn đã đóng, ghép vào thông báo hoàn tiền. */
    private static String closedLabel(String status) {
        return switch (status) {
            case OrderStatus.EXPIRED -> "hết hạn thanh toán";
            case OrderStatus.REJECTED -> "bị từ chối";
            default -> "bị hủy";
        };
    }

    /**
     * Chuyển trạng thái đơn. Owner đi theo luồng xác nhận -> giao -> hoàn tất (hoặc từ chối); Customer
     * chỉ hủy được đơn của mình khi chưa được xác nhận. Mỗi lần chuyển đều gửi thông báo cho bên còn lại.
     * Owner xác nhận đơn (sang chờ lấy hàng) thì trừ tồn kho ngay trong cùng transaction: mỗi dòng ghi
     * "Xuất bán" (ORDER_OUT) vào thẻ kho, lấy hàng chưa xếp trước rồi tới vị trí trên kệ. Không đủ hàng
     * thì không xác nhận được.
     *
     * <p>Chọn GHN khi chuyển sang SHIPPING thì tạo vận đơn thật trên GHN; weightG là cân nặng Owner
     * nhập (null = cân nặng mặc định), ghnProvinceId / ghnWardId là Tỉnh / Phường-Xã theo danh mục mới
     * (2 cấp) của GHN Owner chọn.
     */
    @Transactional
    public Detail changeStatus(
            Account actor,
            int orderId,
            String target,
            String reason,
            String carrier,
            Integer weightG,
            Integer ghnProvinceId,
            Integer ghnWardId) {
        return changeStatus(actor, orderId, target, reason, carrier, weightG, ghnProvinceId, ghnWardId, null);
    }

    /**
     * Như trên, kèm tài khoản nhận tiền hoàn: bắt buộc khi khách hủy đơn đã thanh toán online
     * (cửa hàng không hoàn tiền tự động, chủ shop quét mã VietQR tạo từ tài khoản này để trả lại).
     */
    @Transactional
    public Detail changeStatus(
            Account actor,
            int orderId,
            String target,
            String reason,
            String carrier,
            Integer weightG,
            Integer ghnProvinceId,
            Integer ghnWardId,
            OrderViews.BankAccount refundAccount) {
        requireOrderAccess(actor);
        // Bước 1: kiểm tra quyền và dữ liệu gửi lên (trạng thái đích, lý do, hình thức giao)
        if (!isCustomer(actor) && !isStore(actor))
            throw new ApiException(403, "ROLE", "Chỉ chủ shop và người nhà được xử lý đơn hàng online.");
        if (target == null || !OrderStatus.ALL.contains(target))
            throw new ApiException(400, "ORDER_STATUS", "Trạng thái đơn hàng không hợp lệ.");
        String safeReason = blankToNull(reason);
        if (safeReason != null && safeReason.length() > 255)
            throw new ApiException(400, "REASON", "Lý do quá dài (tối đa 255 ký tự).");
        String safeCarrier = blankToNull(carrier);
        if (OrderStatus.SHIPPING.equals(target)) {
            if (safeCarrier == null || !ALLOWED_CARRIERS.contains(safeCarrier))
                throw new ApiException(400, "CARRIER", "Vui lòng chọn hình thức giao hàng.");
        } else {
            safeCarrier = null;
        }

        var found =
                orders.find(orderId, isStore(actor))
                        .filter(f -> OrderStatus.TYPE_ONLINE.equals(f.orderType()))
                        .filter(f -> !isCustomer(actor) || f.userId() == actor.id())
                        .orElseThrow(
                                () -> new ApiException(404, "ORDER_NOT_FOUND", "Không tìm thấy đơn hàng."));
        // Bước 2: tra bảng luồng trạng thái theo vai trò, không cho nhảy cóc (vd chờ xác nhận -> đã giao)
        String current = found.detail().orderStatus();
        String number = found.detail().orderNumber();

        boolean allowed =
                (isCustomer(actor) ? CUSTOMER_FLOW : OWNER_FLOW)
                        .getOrDefault(current, List.of())
                        .contains(target);
        if (!allowed)
            throw new ApiException(
                    409, "ORDER_TRANSITION", "Không thể chuyển đơn từ " + current + " sang " + target + ".");

        // Đơn chuyển khoản phải thu được tiền rồi mới xác nhận (trừ kho) / giao: loại đơn này không thu hộ khi giao
        if ((OrderStatus.AWAITING_PICKUP.equals(target) || OrderStatus.SHIPPING.equals(target))
                && "ONLINE".equalsIgnoreCase(found.detail().paymentMethod())
                && !"PAID".equalsIgnoreCase(found.detail().paymentStatus()))
            throw new ApiException(
                    409,
                    "PAYMENT_REQUIRED",
                    "Khách chưa thanh toán đơn chuyển khoản này nên chưa xác nhận / giao hàng được.");

        // Đơn đã tạo vận đơn GHN: "Đang giao" / "Đã giao" do GHN báo về (webhook / hỏi định kỳ), chủ shop
        // không tự bấm
        var shipment = found.detail().shipment();
        if ((OrderStatus.SHIPPING.equals(target) || OrderStatus.DELIVERED.equals(target))
                && shipment != null
                && GhnShippingService.CARRIER.equals(shipment.carrier()))
            throw new ApiException(
                    409,
                    "CARRIER_MANAGED",
                    "Đơn đã gửi GHN sẽ tự chuyển trạng thái khi GHN lấy hàng và giao thành công.");

        // Khách hủy đơn đã thanh toán online: phải có tài khoản nhận tiền hoàn hợp lệ
        boolean paidOnline =
                "ONLINE".equals(found.detail().paymentMethod()) && "PAID".equals(found.detail().paymentStatus());
        OrderViews.BankAccount safeRefund = null;
        if (paidOnline && isCustomer(actor) && OrderStatus.CANCELLED.equals(target))
            safeRefund = requireBankAccount(refundAccount);

        String finalReason = safeReason;
        if (finalReason == null && OrderStatus.REJECTED.equals(target)) finalReason = "Cửa hàng từ chối đơn";
        if (finalReason == null && OrderStatus.CANCELLED.equals(target)) finalReason = "Khách hủy đơn";

        // Bước 3: ghi trạng thái mới. orders.transition chỉ cập nhật khi đơn VẪN còn ở trạng thái current, nên nếu hai người
        // cùng thao tác thì người sau nhận lỗi 409 "vừa thay đổi" thay vì ghi đè lên người trước.
        boolean confirm = OrderStatus.AWAITING_PICKUP.equals(target);
        // Khóa kho trước khi đổi trạng thái, cùng thứ tự với các thao tác kho khác.
        if (confirm) warehouse.lock();
        if (OrderStatus.SHIPPING.equals(target) && GhnShippingService.CARRIER.equals(safeCarrier)) {
            // Tạo vận đơn GHN và lưu vào đơn; tự kiểm tra trạng thái đơn và báo lỗi nếu không được
            ghnShipping.ship(orderId, current, weightG, ghnProvinceId, ghnWardId);
        } else if (!orders.transition(orderId, current, target, actor.id(), finalReason, safeCarrier))
            throw new ApiException(
                    409, "ORDER_STATE", "Trạng thái đơn vừa thay đổi, vui lòng tải lại trang.");
        if (confirm) {
            // Xác nhận đơn = xuất kho thật từng dòng hàng. Cùng transaction với việc đổi trạng thái: một dòng thiếu hàng thì
            // tất cả được hoàn tác, đơn vẫn ở "Chờ xác nhận".
            for (var line : orders.unshippedLines(orderId))
                warehouse.sell(
                        actor.id(),
                        line.detailId(),
                        line.quantity(),
                        line.reserved(),
                        line.orderItemId(),
                        "ORDER_OUT:item:" + line.orderItemId(),
                        "Xuất bán đơn online " + number);
            orders.markStockDeducted(orderId);
        }

        int customerId = found.userId();

        // Bước 4: hoàn tiền (nếu có)
        // Đơn đã thanh toán online mà bị hủy / từ chối: cần hoàn tiền cho khách
        boolean refundNeeded =
                (OrderStatus.CANCELLED.equals(target) || OrderStatus.REJECTED.equals(target))
                        && orders.markRefundPendingIfPaid(orderId) > 0;
        String refundAmount = vnd(found.detail().totalAmount());
        boolean refundAccountKnown = false;
        if (refundNeeded) {
            // Chỉ dùng tài khoản PayOS trả về khi có đủ tên chủ tài khoản cá nhân (tránh ví trung gian như MoMo)
            OrderViews.BankAccount account = safeRefund != null ? safeRefund : usablePayerAccount(orderId);
            if (account != null) {
                refundAccountKnown = true;
                orders.saveRefundAccount(orderId, account);
            }
            notifyOwner(
                    orderId,
                    "Cần hoàn tiền cho khách",
                    "Đơn " + number + " đã thanh toán " + refundAmount + " nhưng bị "
                            + (OrderStatus.CANCELLED.equals(target) ? "khách hủy" : "từ chối")
                            + ". Hãy chuyển khoản trả lại khách rồi bấm \"Đã hoàn tiền\".");
            notifyCustomer(customerId, orderId, "Đơn hàng đang chờ hoàn tiền",
                    account != null
                            ? "Cửa hàng sẽ hoàn " + refundAmount + " cho đơn " + number + " vào tài khoản "
                                    + account.accountNumber() + "."
                            : "Đơn " + number + " sẽ được hoàn " + refundAmount
                                    + ". Vui lòng vào chi tiết đơn để nhập tài khoản nhận tiền hoàn.");
        }

        // Bước 5: báo cho khách và cửa hàng theo trạng thái mới
        switch (target) {
            case OrderStatus.AWAITING_PICKUP -> {
                notifyCustomer(customerId, orderId, "Đơn hàng đã được xác nhận",
                        "Đơn " + number + " đã được xác nhận và đang chờ lấy hàng.");
                // Email cho khách (gửi ngầm sau khi xác nhận đã lưu xong; lỗi email không ảnh hưởng xác nhận đơn)
                orders.customerRecipient(orderId)
                        .ifPresent(to -> orderMail.sendConfirmedAfterCommit(to, found.detail()));
            }
            case OrderStatus.REJECTED ->
                    notifyCustomer(customerId, orderId, "Đơn hàng bị từ chối",
                            "Đơn " + number + " bị từ chối: " + finalReason);
            case OrderStatus.SHIPPING -> {
                if (GhnShippingService.CARRIER.equals(safeCarrier))
                    notifyCustomer(customerId, orderId, "Đơn hàng đã được gửi GHN",
                            "Đơn " + number + " đã được tạo vận đơn GHN và đang chờ GHN đến lấy hàng.");
                else
                    notifyCustomer(customerId, orderId, "Đơn hàng đang được giao",
                            "SELF".equals(safeCarrier)
                                    ? "Đơn " + number + " đang được cửa hàng giao đến bạn."
                                    : "Đơn " + number + " đã được giao cho đơn vị vận chuyển.");
            }
            case OrderStatus.DELIVERED ->
                    notifyCustomer(customerId, orderId, "Đơn hàng đã giao",
                            "Đơn " + number + " đã được giao thành công.");
            case OrderStatus.COMPLETED ->
                    notifyStore(orderId, "Khách đã nhận hàng", "Đơn " + number + " đã được khách xác nhận nhận hàng.");
            // Đơn hủy lúc còn chờ thanh toán thì chủ shop chưa từng được báo có đơn, nên không báo hủy
            case OrderStatus.CANCELLED -> {
                if (OrderStatus.PENDING_CONFIRMATION.equals(current))
                    notifyStore(orderId, "Khách đã hủy đơn", "Đơn " + number + " đã bị khách hủy: " + finalReason);
            }
            default -> {}
        }

        // Chủ shop và người nhà cùng xử lý đơn: một người thao tác thì báo những người còn lại
        if (isStore(actor)) {
            String who = actorName(actor);
            String done =
                    switch (target) {
                        case OrderStatus.AWAITING_PICKUP -> "đã được " + who + " xác nhận";
                        case OrderStatus.REJECTED -> "đã bị " + who + " từ chối: " + finalReason;
                        case OrderStatus.SHIPPING ->
                                GhnShippingService.CARRIER.equals(safeCarrier)
                                        ? "đã được " + who + " gửi GHN"
                                        : "đã được " + who + " chuyển sang đang giao";
                        case OrderStatus.DELIVERED -> "đã được " + who + " xác nhận giao thành công";
                        default -> null;
                    };
            if (done != null)
                notifyStoreExcept(actor.id(), orderId, "Đơn hàng đã được xử lý", "Đơn " + number + " " + done + ".");
        }
        if (List.of(OrderStatus.AWAITING_PICKUP, OrderStatus.REJECTED, OrderStatus.SHIPPING, OrderStatus.DELIVERED)
                .contains(target)) {
            publishFacebookStatus(
                    orderId,
                    number,
                    target,
                    finalReason,
                    safeCarrier,
                    found.detail().totalAmount(),
                    refundNeeded,
                    refundAccountKnown);
        }
        return detail(actor, orderId);
    }

    // ------------------------------------------------------------------
    // Giao không thành công (đơn cửa hàng tự giao). Đơn GHN do GHN báo về qua GhnStatusService.
    // ------------------------------------------------------------------

    /** Đơn đang giao do cửa hàng tự giao, chỉ chủ shop / người nhà thao tác. */
    private OrderRepository.Found selfShippingOrder(Account actor, int orderId) {
        requireOrderAccess(actor);
        if (!isStore(actor))
            throw new ApiException(403, "ROLE", "Chỉ chủ shop và người nhà được xử lý giao hàng.");
        var found =
                orders.find(orderId, true)
                        .filter(f -> OrderStatus.TYPE_ONLINE.equals(f.orderType()))
                        .orElseThrow(() -> new ApiException(404, "ORDER_NOT_FOUND", "Không tìm thấy đơn hàng."));
        if (!OrderStatus.SHIPPING.equals(found.detail().orderStatus()))
            throw new ApiException(409, "ORDER_TRANSITION", "Chỉ xử lý được đơn đang giao.");
        var shipment = found.detail().shipment();
        if (shipment != null && GhnShippingService.CARRIER.equals(shipment.carrier()))
            throw new ApiException(
                    409, "CARRIER_MANAGED", "Đơn đã gửi GHN: trạng thái giao do GHN báo về, cửa hàng không tự cập nhật.");
        return found;
    }

    /** Bắt buộc có lý do, tối đa 255 ký tự (độ dài cột trong DB). */
    private static String requireReason(String reason) {
        String safe = blankToNull(reason);
        if (safe == null) throw new ApiException(400, "REASON", "Vui lòng chọn hoặc nhập lý do.");
        if (safe.length() > 255) throw new ApiException(400, "REASON", "Lý do quá dài (tối đa 255 ký tự).");
        return safe;
    }

    /** Chủ shop báo giao không thành công: đơn vẫn "Đang giao", chuyển sang tab "Giao không thành công". */
    @Transactional
    public Detail markDeliveryFailed(Account actor, int orderId, String reason) {
        String safeReason = requireReason(reason);
        var found = selfShippingOrder(actor, orderId);
        String number = found.detail().orderNumber();
        if (!orders.markDeliveryFailed(orderId, safeReason))
            throw new ApiException(
                    409, "ORDER_STATE", "Đơn đã được báo giao không thành công hoặc vừa thay đổi, vui lòng tải lại trang.");
        notifyCustomer(found.userId(), orderId, "Giao hàng không thành công",
                "Cửa hàng chưa giao được đơn " + number + " (" + safeReason + "). Cửa hàng sẽ liên hệ với bạn để giao lại.");
        notifyStoreExcept(actor.id(), orderId, "Giao hàng không thành công",
                "Đơn " + number + " được " + actorName(actor) + " báo giao không thành công: " + safeReason + ".");
        // Đơn Facebook: nhắn Messenger cho khách (đơn khác tự bỏ qua)
        publishFacebookStatus(orderId, number, "DELIVERY_FAILED", safeReason, null, found.detail().totalAmount(), false, false);
        return detail(actor, orderId);
    }

    /** Giao lại đơn đã báo giao không thành công: về lại "Đang giao". */
    @Transactional
    public Detail redeliver(Account actor, int orderId) {
        var found = selfShippingOrder(actor, orderId);
        String number = found.detail().orderNumber();
        if (!orders.redeliver(orderId))
            throw new ApiException(409, "ORDER_STATE", "Chỉ giao lại được đơn đang ở trạng thái giao không thành công.");
        notifyCustomer(found.userId(), orderId, "Đơn hàng đang được giao lại",
                "Cửa hàng đang giao lại đơn " + number + " đến bạn.");
        notifyStoreExcept(actor.id(), orderId, "Đơn hàng được giao lại",
                "Đơn " + number + " được " + actorName(actor) + " giao lại.");
        // Đơn Facebook: nhắn Messenger cho khách (đơn khác tự bỏ qua)
        publishFacebookStatus(orderId, number, "REDELIVERING", null, null, found.detail().totalAmount(), false, false);
        return detail(actor, orderId);
    }

    /**
     * Hủy đơn sau khi giao không thành công. Đơn đã thanh toán online chuyển "Chờ hoàn tiền" như khi hủy
     * bình thường. Hàng đã xuất kho lúc xác nhận đơn: chưa tự nhập lại kho, chỉ nhắc chủ shop.
     */
    @Transactional
    public Detail cancelFailedDelivery(Account actor, int orderId, String reason) {
        String safeReason = requireReason(reason);
        var found = selfShippingOrder(actor, orderId);
        var shipment = found.detail().shipment();
        if (shipment == null || !"FAILED".equals(shipment.status()))
            throw new ApiException(409, "ORDER_STATE", "Chỉ hủy được đơn đã báo giao không thành công.");
        String number = found.detail().orderNumber();
        String finalReason = ("Giao không thành công: " + safeReason);
        if (finalReason.length() > 255) finalReason = finalReason.substring(0, 255);
        if (!orders.cancelFailedDelivery(orderId, finalReason))
            throw new ApiException(409, "ORDER_STATE", "Trạng thái đơn vừa thay đổi, vui lòng tải lại trang.");

        int customerId = found.userId();
        String amount = vnd(found.detail().totalAmount());
        // Ghi lại để nhắn Messenger cho đơn Facebook: có phải hoàn tiền không, đã có tài khoản nhận hoàn chưa
        boolean refundNeeded = false;
        boolean refundAccountKnown = false;
        if (orders.markRefundPendingIfPaid(orderId) > 0) {
            refundNeeded = true;
            OrderViews.BankAccount account = usablePayerAccount(orderId);
            if (account != null) orders.saveRefundAccount(orderId, account);
            refundAccountKnown = account != null;
            notifyOwner(orderId, "Cần hoàn tiền cho khách",
                    "Đơn " + number + " đã thanh toán " + amount
                            + " nhưng bị hủy vì giao không thành công. Hãy chuyển khoản trả lại khách rồi bấm \"Đã hoàn tiền\".");
            notifyCustomer(customerId, orderId, "Đơn hàng đang chờ hoàn tiền",
                    account != null
                            ? "Cửa hàng sẽ hoàn " + amount + " cho đơn " + number + " vào tài khoản " + account.accountNumber() + "."
                            : "Đơn " + number + " sẽ được hoàn " + amount
                                    + ". Vui lòng vào chi tiết đơn để nhập tài khoản nhận tiền hoàn.");
        }
        notifyCustomer(customerId, orderId, "Đơn hàng đã bị hủy", "Đơn " + number + " đã bị hủy. " + finalReason + ".");
        notifyStore(orderId, "Đơn hủy sau khi giao không thành công",
                "Đơn " + number + " đã được " + actorName(actor) + " hủy (" + safeReason
                        + "). Hàng đã xuất kho, hãy báo bộ phận kho nhập lại hàng hoàn.");
        // Đơn Facebook: nhắn Messenger báo hủy + hoàn tiền (đơn khác tự bỏ qua)
        publishFacebookStatus(orderId, number, "CANCELLED", finalReason, null, found.detail().totalAmount(),
                refundNeeded, refundAccountKnown);
        return detail(actor, orderId);
    }

    /**
     * Owner xác nhận đã chuyển khoản trả lại khách cho đơn đang "Chờ hoàn tiền" (PayOS không hoàn tự động).
     */
    @Transactional
    public Detail markRefunded(Account actor, int orderId) {
        requireOrderAccess(actor);
        if (!"OWNER".equals(actor.role()))
            throw new ApiException(403, "ROLE", "Chỉ Owner được xác nhận đã hoàn tiền.");
        var found =
                orders.find(orderId, true)
                        .filter(f -> OrderStatus.TYPE_ONLINE.equals(f.orderType()))
                        .orElseThrow(
                                () -> new ApiException(404, "ORDER_NOT_FOUND", "Không tìm thấy đơn hàng."));
        if (!isUsableRefundAccount(found.detail().refundAccount()))
            throw new ApiException(
                    409,
                    "REFUND_ACCOUNT_REQUIRED",
                    "Tài khoản nhận hoàn chưa đầy đủ hoặc là tài khoản ví trung gian. Hãy nhập STK ngân hàng cá nhân của khách trước khi xác nhận đã hoàn tiền.");
        if (orders.markRefunded(orderId) == 0)
            throw new ApiException(409, "REFUND_STATE", "Đơn này không ở trạng thái chờ hoàn tiền.");
        notifyCustomer(found.userId(), orderId, "Đã hoàn tiền",
                "Cửa hàng đã hoàn " + vnd(found.detail().totalAmount()) + " cho đơn "
                        + found.detail().orderNumber() + ".");
        publishFacebookStatus(
                orderId,
                found.detail().orderNumber(),
                "REFUNDED",
                null,
                null,
                found.detail().totalAmount(),
                false,
                true);
        return detail(actor, orderId);
    }

    /**
     * Owner xác nhận đã nhận tiền thanh toán cho đơn online (vd. khách chuyển khoản trực tiếp hoặc
     * webhook PayOS không tới được môi trường local). Cập nhật payment_status = PAID để tính doanh thu.
     */
    @Transactional
    public Detail confirmOnlinePaid(Account actor, int orderId) {
        requireOrderAccess(actor);
        if (!"OWNER".equals(actor.role()))
            throw new ApiException(403, "ROLE", "Chỉ Owner được xác nhận đã thu tiền.");
        var found =
                orders.find(orderId, true)
                        .filter(f -> OrderStatus.TYPE_ONLINE.equals(f.orderType()))
                        .orElseThrow(
                                () -> new ApiException(404, "ORDER_NOT_FOUND", "Không tìm thấy đơn hàng."));
        var d = found.detail();
        if (!"ONLINE".equalsIgnoreCase(d.paymentMethod()))
            throw new ApiException(409, "PAYMENT_METHOD", "Chỉ áp dụng cho đơn thanh toán chuyển khoản / online.");
        if (Set.of(OrderStatus.CANCELLED, OrderStatus.REJECTED, OrderStatus.EXPIRED).contains(d.orderStatus()))
            throw new ApiException(409, "ORDER_STATE", "Đơn hàng đã đóng, không thể xác nhận thanh toán.");
        if (!"PAID".equalsIgnoreCase(d.paymentStatus())) {
            orders.recordManualPayment(orderId);
            onOnlinePaymentPaid(orderId);
        }
        return detail(actor, orderId);
    }

    /**
     * Nhập / sửa tài khoản nhận tiền hoàn khi đơn đang "Chờ hoàn tiền": khách tự nhập, hoặc Owner nhập giúp
     * (vd. sau khi gọi điện hỏi khách) khi PayOS không gửi tài khoản người chuyển.
     */
    @Transactional
    public Detail saveRefundAccount(Account actor, int orderId, OrderViews.BankAccount account) {
        requireOrderAccess(actor);
        boolean owner = "OWNER".equals(actor.role());
        if (!isCustomer(actor) && !owner)
            throw new ApiException(403, "ROLE", "Chỉ khách hàng hoặc Owner nhập tài khoản nhận tiền hoàn.");
        var found =
                orders.find(orderId, owner)
                        .filter(f -> OrderStatus.TYPE_ONLINE.equals(f.orderType()))
                        .filter(f -> owner || f.userId() == actor.id())
                        .orElseThrow(
                                () -> new ApiException(404, "ORDER_NOT_FOUND", "Không tìm thấy đơn hàng."));
        if (!"REFUND_PENDING".equals(found.detail().paymentStatus()))
            throw new ApiException(409, "REFUND_STATE", "Đơn này không ở trạng thái chờ hoàn tiền.");
        if (!orders.saveRefundAccount(orderId, requireBankAccount(account)))
            throw new ApiException(409, "REFUND_UNAVAILABLE",
                    "Đơn chưa có giao dịch thanh toán thành công nên chưa lưu được tài khoản hoàn tiền.");
        if (owner)
            notifyCustomer(found.userId(), orderId, "Đã ghi nhận tài khoản nhận hoàn tiền",
                    "Cửa hàng sẽ hoàn tiền đơn " + found.detail().orderNumber() + " vào tài khoản "
                            + account.accountNumber() + ".");
        else
            notifyOwner(
                    orderId,
                    "Khách đã gửi tài khoản nhận hoàn tiền",
                    "Đơn " + found.detail().orderNumber() + ": quét mã VietQR trong chi tiết đơn để hoàn tiền cho khách.");
        return detail(actor, orderId);
    }

    /** Từ khóa nhận ra tài khoản của ví / công ty trung gian: hoàn tiền vào đó thì khách không nhận được. */
    private static final List<String> INTERMEDIARY_PAYER_KEYWORDS =
            List.of("CONG TY", "DICH VU DI DONG", "M_SERVICE", "ZALOPAY", "SHOPEEPAY", "VNPAY");

    /** Tài khoản khách đã dùng để chuyển khoản, chỉ khi dùng lại được để hoàn tiền; không thì null (khách phải tự nhập). */
    private OrderViews.BankAccount usablePayerAccount(int orderId) {
        OrderViews.BankAccount payer = orders.payerAccount(orderId);
        return isUsableRefundAccount(payer) ? payer : null;
    }

    /** Tài khoản nhận hoàn hợp lệ phải đủ BIN, STK và tên cá nhân (loại trừ ví trung gian khi thiếu tên hoặc tên công ty ví). */
    private static boolean isUsableRefundAccount(OrderViews.BankAccount a) {
        if (a == null) return false;
        String bin = blankToNull(a.bankBin());
        String number = blankToNull(a.accountNumber());
        String name = blankToNull(a.accountName());
        if (bin == null || number == null || name == null) return false;
        String cleanNumber = number.replaceAll("\\s", "");
        if (!bin.matches("\\d{6}") || !cleanNumber.matches("\\d{6,19}")) return false;
        return !isIntermediaryName(name);
    }

    /** Tên chủ tài khoản có phải ví / công ty trung gian không. */
    private static boolean isIntermediaryName(String name) {
        String upper = name.trim().toUpperCase(java.util.Locale.ROOT);
        return INTERMEDIARY_PAYER_KEYWORDS.stream().anyMatch(upper::contains);
    }

    /** Kiểm tra tài khoản nhận tiền hoàn: mã BIN 6 số, số tài khoản 6–19 chữ số, tên chủ tài khoản. */
    private static OrderViews.BankAccount requireBankAccount(OrderViews.BankAccount a) {
        String bin = a == null ? null : blankToNull(a.bankBin());
        String number = a == null ? null : blankToNull(a.accountNumber());
        String name = a == null ? null : blankToNull(a.accountName());
        if (bin == null || number == null || name == null)
            throw new ApiException(400, "REFUND_ACCOUNT",
                    "Đơn đã thanh toán: vui lòng nhập ngân hàng, số tài khoản và tên chủ tài khoản để nhận tiền hoàn.");
        number = number.replaceAll("\\s", "");
        if (!bin.matches("\\d{6}"))
            throw new ApiException(400, "REFUND_ACCOUNT", "Ngân hàng nhận tiền hoàn không hợp lệ.");
        if (!number.matches("\\d{6,19}"))
            throw new ApiException(400, "REFUND_ACCOUNT", "Số tài khoản chỉ gồm 6–19 chữ số.");
        if (name.length() > 100)
            throw new ApiException(400, "REFUND_ACCOUNT", "Tên chủ tài khoản quá dài.");
        if (isIntermediaryName(name))
            throw new ApiException(400, "REFUND_ACCOUNT",
                    "Không dùng tài khoản công ty trung gian / ví điện tử. Vui lòng nhập tài khoản ngân hàng cá nhân của khách.");
        String bankName = blankToNull(a.bankName());
        return new OrderViews.BankAccount(bin, bankName == null ? null : bankName.trim(), number,
                name.trim().toUpperCase(java.util.Locale.ROOT));
    }

    /** 120000 -> "120.000 ₫" */
    private static String vnd(long amount) {
        return String.format(java.util.Locale.ROOT, "%,d", amount).replace(',', '.') + " ₫";
    }

    /**
     * Việc nền: hủy đơn online chờ thanh toán đã quá hạn (đơn chuyển khoản được giữ 10 phút, hạn lưu ở
     * payment_expires_at). Trả về số đơn đã chuyển sang hết hạn.
     */
    @Transactional
    public int expireUnpaidOrders() {
        int count = 0;
        for (var due : orders.expiredUnpaid()) {
            boolean moved =
                    orders.transition(
                            due.orderId(),
                            OrderStatus.AWAITING_PAYMENT,
                            OrderStatus.EXPIRED,
                            null,
                            "Hết hạn thanh toán",
                            null);
            if (!moved) continue;
            notifyCustomer(
                    due.userId(),
                    due.orderId(),
                    "Đơn hàng đã hết hạn",
                    "Đơn " + due.orderNumber() + " đã quá 10 phút chưa thanh toán nên đã bị hủy.");
            // Đơn Facebook: nhắn Messenger báo hết hạn (đơn khác tự bỏ qua)
            publishFacebookStatus(due.orderId(), due.orderNumber(), OrderStatus.EXPIRED, null, null, 0, false, false);
            count++;
        }
        return count;
    }

    /** Đơn Facebook chuyển khoản quá hạn chưa trả tiền: hết hạn, trả hàng đang giữ, báo cửa hàng và nhắn khách. */
    @Transactional
    public boolean expireUnpaidFacebookOrder(int orderId) {
        var p = orders.findPayableForUpdate(orderId).orElse(null);
        if (p == null
                || !OrderStatus.PENDING_CONFIRMATION.equals(p.orderStatus())
                || !"UNPAID".equalsIgnoreCase(p.paymentStatus())) return false;
        if (!orders.transition(orderId, OrderStatus.PENDING_CONFIRMATION, OrderStatus.EXPIRED, null,
                "Hết hạn thanh toán", null)) return false;
        notifyStore(orderId, "Đơn Facebook đã hết hạn",
                "Đơn " + p.orderNumber() + " quá hạn chưa thanh toán nên đã bị hủy, hàng được trả lại kho.");
        publishFacebookStatus(orderId, p.orderNumber(), OrderStatus.EXPIRED, null, null, 0, false, false);
        return true;
    }

    /** Việc nền: tự hoàn tất đơn đã giao quá AUTO_COMPLETE_DAYS ngày mà khách chưa xác nhận. */
    @Transactional
    public int autoCompleteDelivered() {
        int count = 0;
        for (var due : orders.deliveredLongAgo(AUTO_COMPLETE_DAYS)) {
            boolean moved =
                    orders.transition(
                            due.orderId(),
                            OrderStatus.DELIVERED,
                            OrderStatus.COMPLETED,
                            null,
                            null,
                            null);
            if (!moved) continue;
            notifyCustomer(
                    due.userId(),
                    due.orderId(),
                    "Đơn hàng hoàn tất",
                    "Đơn " + due.orderNumber() + " đã tự động hoàn tất sau " + AUTO_COMPLETE_DAYS
                            + " ngày kể từ khi giao.");
            notifyStore(
                    due.orderId(),
                    "Đơn hàng tự động hoàn tất",
                    "Đơn " + due.orderNumber() + " đã tự hoàn tất vì khách chưa xác nhận sau "
                            + AUTO_COMPLETE_DAYS + " ngày kể từ khi giao.");
            count++;
        }
        return count;
    }

    /**
     * Phát sự kiện để module Facebook nhắn Messenger cho khách. Dùng sự kiện thay vì gọi thẳng để module đơn hàng không
     * phụ thuộc module Facebook. Đơn không đến từ Facebook (không có psid) thì bỏ qua.
     */
    void publishFacebookStatus(
            int orderId,
            String orderNumber,
            String targetStatus,
            String reason,
            String carrier,
            long totalAmount,
            boolean refundPending,
            boolean refundAccountKnown) {
        if (events == null) return;
        String psid = orders.findFacebookPsid(orderId);
        if (psid == null) return;
        events.publishEvent(
                new FacebookOrderStatusEvent(
                        orderId,
                        orderNumber,
                        psid,
                        targetStatus,
                        reason,
                        carrier,
                        totalAmount,
                        refundPending,
                        refundAccountKnown));
    }

    /** Đơn Facebook gắn tài khoản nhân viên (khách không có tài khoản web) nên không gửi. */
    private void notifyCustomer(int userId, int orderId, String title, String message) {
        if (!orders.isCustomerAccount(userId)) return;
        notifications.toUser(
                userId,
                NotificationTypes.ORDER_STATUS,
                title,
                message,
                NotificationTypes.ENTITY_ORDER,
                orderId);
    }

    /** Giá trị đặc biệt của tham số status cho tab "Trả hàng". */
    static final String RETURNS_TAB = "RETURNS";

    /** status là một trạng thái hoặc nhiều trạng thái ngăn cách bằng dấu phẩy (ví dụ tab "Đã hủy"). */
    private static List<String> parseStatuses(String status) {
        String safe = blankToNull(status);
        if (safe == null) return List.of();
        List<String> out = new java.util.ArrayList<>();
        for (String part : safe.split(",")) {
            String s = part.trim();
            if (s.isEmpty()) continue;
            if (!OrderStatus.ALL.contains(s))
                throw new ApiException(400, "ORDER_STATUS", "Trạng thái đơn hàng không hợp lệ.");
            out.add(s);
        }
        return out;
    }

    /** Bỏ khoảng trắng hai đầu; chuỗi rỗng coi như không có (null). */
    private static String blankToNull(String value) {
        if (value == null) return null;
        String s = value.trim();
        return s.isEmpty() ? null : s;
    }
}
