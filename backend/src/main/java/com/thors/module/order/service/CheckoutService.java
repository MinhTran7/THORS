package com.thors.module.order.service;

import com.thors.module.address.repository.AddressRepository;
import com.thors.module.cart.repository.CartRepository;
import com.thors.module.order.dto.CreateOrderRequest;
import com.thors.module.order.repository.CheckoutRepository;
import com.thors.module.promotion.entity.Promotion;
import com.thors.module.promotion.repository.PromotionRepository;
import com.thors.module.promotion.dto.SalePrice;
import com.thors.module.promotion.service.PricingService;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * ĐẶT HÀNG ONLINE: từ giỏ hàng hoặc nút "Mua ngay" tạo ra một đơn hàng.
 *
 * <p>Nguyên tắc: không tin số tiền trình duyệt gửi lên. Giá sản phẩm, khuyến mãi và phí ship đều được tính lại ở đây từ
 * dữ liệu trong DB / GHN.
 *
 * <p>Ba vấn đề chạy đồng thời đã được xử lý:
 * <ul>
 *   <li>Khách bấm đặt hai lần: khóa theo khách (lockCustomer) + mã chống gửi trùng (requestId) nên chỉ ra một đơn.
 *   <li>Hai khách cùng mua món cuối cùng: khóa dòng biến thể khi đọc tồn kho (findDetailForOrder, FOR UPDATE).
 *   <li>Mã giảm giá còn một lượt mà nhiều người dùng: khóa dòng khuyến mãi (lockById) trước khi đếm lượt.
 * </ul>
 */
@Service
public class CheckoutService {

    /** Đơn thanh toán online (chuyển khoản / PayOS) chỉ giữ hàng trong ngần này phút, quá hạn tự hủy. */
    public static final int ONLINE_PAYMENT_HOLD_MINUTES = 10;

    /** Giữ kết quả của mỗi mã chống gửi trùng (requestId) trong ngần này phút. */
    private static final long REQUEST_TTL_MILLIS = 10 * 60 * 1000L;

    /**
     * userId:requestId -> kết quả đơn đã tạo. Trang Đặt hàng gửi lại cùng requestId (bấm 2 lần, mạng tự gửi lại)
     * thì trả về đúng đơn đã tạo thay vì tạo đơn thứ hai. Kết hợp với khóa theo khách nên hai yêu cầu chạy lần lượt.
     */
    private final Map<String, PlacedOrder> placedRequests = new ConcurrentHashMap<>();

    /** Kết quả một lần đặt đã thành công và thời điểm đặt (để xóa khi quá hạn giữ). */
    private record PlacedOrder(Map<String, Object> result, long at) {
    }

    private final CheckoutRepository checkoutRepository;
    private final CartRepository cartRepository;
    private final AddressRepository addressRepository;
    private final PromotionRepository promotionRepository;
    private final PricingService pricing;
    private final OrderService orderService;
    private final ShippingFeeService shippingFees;

    public CheckoutService(CheckoutRepository checkoutRepository,
                           CartRepository cartRepository,
                           AddressRepository addressRepository,
                           PromotionRepository promotionRepository,
                           PricingService pricing,
                           OrderService orderService,
                           ShippingFeeService shippingFees) {
        this.checkoutRepository = checkoutRepository;
        this.cartRepository = cartRepository;
        this.addressRepository = addressRepository;
        this.promotionRepository = promotionRepository;
        this.pricing = pricing;
        this.orderService = orderService;
        this.shippingFees = shippingFees;
    }

    /** Phí vận chuyển tới một địa chỉ, cho trang Đặt hàng hiện trước khi khách bấm đặt. */
    public ShippingFeeService.Quote shippingFee(String provinceName, String wardName, String addressDetail) {
        return shippingFees.quote(provinceName, wardName, addressDetail);
    }

    /** Người nhận: address là địa chỉ đầy đủ ghi vào đơn; province / ward / detail để tính phí ship. */
    private record Receiver(String name, String phone, String address, String province, String ward, String detail) {
    }

    /** Một dòng hàng sắp đặt: biến thể, số lượng, giá đã áp khuyến mãi và thông tin đọc từ DB. */
    private record Line(int detailId, int quantity, SalePrice price, Map<String, Object> detail) {
    }

    /**
     * Tạo đơn hàng. Cả hàm là một transaction: lỗi ở bất kỳ bước nào thì không có gì được ghi.
     *
     * @param userId khách đang đăng nhập (lấy từ session, không lấy từ request)
     * @return mã đơn, tổng tiền, phí ship... cho trang Đặt hàng
     * @throws IllegalArgumentException dữ liệu không hợp lệ; CheckoutController trả 400 kèm câu báo
     */
    @Transactional
    public Map<String, Object> placeOrder(int userId, CreateOrderRequest request) {
        // Câu lệnh đầu tiên: khóa theo khách, các lần đặt của cùng một khách chạy lần lượt (xem lockCustomer)
        checkoutRepository.lockCustomer(userId);

        // Bước 1: chống tạo trùng đơn
        String requestKey = requestKey(userId, request.requestId());
        if (requestKey != null) {
            long now = System.currentTimeMillis();
            placedRequests.values().removeIf(p -> now - p.at() > REQUEST_TTL_MILLIS);
            PlacedOrder placed = placedRequests.get(requestKey);
            if (placed != null) {
                return placed.result(); // yêu cầu gửi trùng: trả lại đơn đã tạo
            }
        }

        String paymentMethod = "ONLINE".equalsIgnoreCase(request.paymentMethod()) ? "ONLINE" : "COD";

        // Bước 2: người nhận và danh sách hàng (chỉ nhận một trong hai nguồn: giỏ hàng hoặc "Mua ngay")
        Receiver receiver = resolveReceiver(userId, request);

        List<Integer> cartItemIds = new ArrayList<>();
        List<Line> lines = new ArrayList<>();
        boolean fromCart = request.cartItemIds() != null && !request.cartItemIds().isEmpty();
        boolean buyNow = request.items() != null && !request.items().isEmpty();
        if (fromCart == buyNow) {
            throw new IllegalArgumentException("Đơn hàng chưa có sản phẩm nào.");
        }

        if (fromCart) {
            for (Integer cartItemId : new LinkedHashSet<>(request.cartItemIds())) {
                if (cartItemId == null || cartItemId <= 0) {
                    throw new IllegalArgumentException("Mã sản phẩm trong giỏ không hợp lệ.");
                }
                Map<String, Object> cartItem = cartRepository.findItem(userId, cartItemId);
                if (cartItem == null) {
                    throw new IllegalArgumentException("Có sản phẩm không còn trong giỏ hàng.");
                }
                int detailId = ((Number) cartItem.get("detailId")).intValue();
                int quantity = ((Number) cartItem.get("quantity")).intValue();
                lines.add(loadLine(detailId, quantity));
                cartItemIds.add(cartItemId);
            }
        } else {
            for (CreateOrderRequest.Item item : request.items()) {
                if (item == null || item.productVariantId() == null || item.productVariantId() <= 0) {
                    throw new IllegalArgumentException("Biến thể sản phẩm không hợp lệ.");
                }
                if (item.quantity() == null || item.quantity() <= 0) {
                    throw new IllegalArgumentException("Số lượng phải lớn hơn 0.");
                }
                lines.add(loadLine(item.productVariantId(), item.quantity()));
            }
        }

        // Bước 3: tiền hàng = tổng (giá sau khuyến mãi x số lượng). Dùng BigDecimal để không sai số khi tính tiền
        BigDecimal itemsAmount = BigDecimal.ZERO;
        for (Line line : lines) {
            itemsAmount = itemsAmount.add(line.price().price().multiply(BigDecimal.valueOf(line.quantity())));
        }

        // Bước 4: mã giảm giá (nếu có): đúng loại, đang chạy, còn lượt, khách chưa dùng, đủ giá trị tối thiểu
        Integer promotionId = null;
        String promotionName = null;
        BigDecimal promotionDiscount = BigDecimal.ZERO;

        if (request.promotionId() != null) {
            Promotion promo = promotionRepository.lockById(request.promotionId())
                    .orElseThrow(() -> new IllegalArgumentException("Khuyến mãi không tồn tại."));
            if (!promo.isOrderVoucher()) {
                throw new IllegalArgumentException("Giảm giá sản phẩm được áp dụng tự động, không cần chọn mã.");
            }
            LocalDateTime now = LocalDateTime.now();
            if (!"ACTIVE".equals(promo.status()) || now.isBefore(promo.startDate()) || !now.isBefore(promo.endDate())) {
                throw new IllegalArgumentException("Khuyến mãi hiện không khả dụng.");
            }
            if (promo.usageLimit() != null && promotionRepository.countUsage(promo.promotionId()) >= promo.usageLimit()) {
                throw new IllegalArgumentException("Khuyến mãi đã hết lượt sử dụng.");
            }
            if (promotionRepository.hasUsed(promo.promotionId(), userId)) {
                throw new IllegalArgumentException("Bạn đã sử dụng mã giảm giá này rồi.");
            }
            if (itemsAmount.compareTo(promo.minOrderValue()) < 0) {
                throw new IllegalArgumentException("Đơn hàng chưa đạt giá trị tối thiểu để áp dụng khuyến mãi.");
            }

            promotionDiscount = promo.discountOf(itemsAmount);
            promotionId = promo.promotionId();
            promotionName = promo.name();
        }

        // Bước 5: phí ship
        // Phí ship tính lại ở đây, không lấy số trang gửi lên; trang chỉ gửi phí khách đang thấy để so
        BigDecimal shippingFee = shippingFees.quote(receiver.province(), receiver.ward(), receiver.detail()).fee();
        if (request.shippingFee() != null && request.shippingFee().compareTo(shippingFee) != 0) {
            throw new IllegalArgumentException("Phí vận chuyển vừa thay đổi thành "
                    + String.format(java.util.Locale.ROOT, "%,d", shippingFee.longValue()).replace(',', '.')
                    + "đ, vui lòng kiểm tra lại tổng tiền rồi đặt hàng.");
        }

        // Tổng tiền = tiền hàng - giảm giá + phí ship
        BigDecimal total = itemsAmount.subtract(promotionDiscount).add(shippingFee);

        // Bước 6: ghi đơn và các dòng hàng. Mã đơn có phần ngẫu nhiên, nếu trùng mã đã có thì thử mã khác (tối đa 3 lần)
        int orderId = 0;
        String orderNumber = null;
        for (int attempt = 0; attempt < 3 && orderId == 0; attempt++) {
            orderNumber = newOrderNumber();
            try {
                orderId = checkoutRepository.insertOrder(orderNumber, userId,
                        receiver.name(), receiver.phone(), receiver.address(),
                        itemsAmount, shippingFee, total, paymentMethod,
                        promotionId, promotionName, promotionDiscount);
            } catch (DuplicateKeyException ex) {
                if (attempt == 2) throw ex;
            }
        }

        for (Line line : lines) {
            Map<String, Object> d = line.detail();
            checkoutRepository.insertItem(orderId, line.detailId(), line.quantity(), line.price(),
                    String.valueOf(d.get("productName")), String.valueOf(d.get("size")), String.valueOf(d.get("color")));
        }

        // Thanh toán online: chỉ giữ đơn (và hàng) ONLINE_PAYMENT_HOLD_MINUTES phút
        if ("ONLINE".equalsIgnoreCase(paymentMethod)) {
            checkoutRepository.setPaymentDeadline(orderId, ONLINE_PAYMENT_HOLD_MINUTES);
        }

        // Bước 7: xóa các món đã đặt khỏi giỏ, gửi thông báo rồi trả kết quả
        for (Integer cartItemId : cartItemIds) {
            cartRepository.deleteItem(userId, cartItemId);
        }

        // Cùng quy tắc với CheckoutRepository.insertOrder: trả online thì chờ thanh toán trước
        String orderStatus = "ONLINE".equals(paymentMethod)
                ? OrderStatus.AWAITING_PAYMENT
                : OrderStatus.PENDING_CONFIRMATION;
        orderService.notifyOrderPlaced(userId, orderId, orderNumber, orderStatus);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("id", orderId);
        result.put("orderNumber", orderNumber);
        result.put("totalAmount", total);
        result.put("shippingFee", shippingFee);
        result.put("paymentMethod", paymentMethod);
        if ("ONLINE".equalsIgnoreCase(paymentMethod)) {
            result.put("paymentHoldMinutes", ONLINE_PAYMENT_HOLD_MINUTES);
        }
        if (promotionDiscount.compareTo(BigDecimal.ZERO) > 0) {
            result.put("discountAmount", promotionDiscount);
            result.put("promotionName", promotionName);
        }
        rememberRequest(requestKey, result);
        return result;
    }

    /** Khóa chống gửi trùng "userId:requestId"; null khi trang không gửi requestId hợp lệ (không chống trùng theo mã). */
    private static String requestKey(int userId, String requestId) {
        if (requestId == null || requestId.isBlank() || requestId.length() > 100) {
            return null;
        }
        return userId + ":" + requestId.trim();
    }

    /**
     * Ghi nhớ kết quả ngay (trước khi commit) để yêu cầu trùng đang chờ khóa thấy được ngay khi được chạy;
     * nếu transaction bị rollback (đặt hàng lỗi) thì xóa đi, lần bấm lại được đặt như bình thường.
     */
    private void rememberRequest(String requestKey, Map<String, Object> result) {
        if (requestKey == null) {
            return;
        }
        placedRequests.put(requestKey, new PlacedOrder(result, System.currentTimeMillis()));
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCompletion(int status) {
                    if (status != STATUS_COMMITTED) {
                        placedRequests.remove(requestKey);
                    }
                }
            });
        }
    }

    /** Đọc một biến thể (kèm khóa dòng), kiểm tra còn bán online và đủ tồn kho, rồi tính giá sau khuyến mãi. */
    private Line loadLine(int detailId, int quantity) {
        Map<String, Object> detail = checkoutRepository.findDetailForOrder(detailId);
        if (detail == null) {
            throw new IllegalArgumentException("Không tìm thấy sản phẩm.");
        }
        String name = String.valueOf(detail.get("productName"));
        if (!isTrue(detail.get("available"))) {
            throw new IllegalArgumentException("\"" + name + "\" hiện không được bán online.");
        }
        int stock = ((Number) detail.get("stock")).intValue();
        if (quantity > stock) {
            throw new IllegalArgumentException("\"" + name + "\" chỉ còn " + stock + " sản phẩm trong kho.");
        }
        SalePrice price = pricing.quote(((Number) detail.get("productId")).intValue(), toMoney(detail.get("price")));
        return new Line(detailId, quantity, price, detail);
    }

    /** Người nhận lấy từ địa chỉ đã lưu của chính khách, hoặc từ địa chỉ mới nhập (phải kiểm tra tên, SĐT, địa chỉ). */
    private Receiver resolveReceiver(int userId, CreateOrderRequest request) {
        if (request.shippingAddressId() != null) {
            Map<String, Object> a = addressRepository.findOne(userId, request.shippingAddressId());
            if (a == null) {
                throw new IllegalArgumentException("Địa chỉ nhận hàng không hợp lệ.");
            }
            return new Receiver(
                    limit(str(a.get("recipientName")), 100),
                    limit(str(a.get("phone")), 15),
                    limit(joinAddress(str(a.get("addressDetail")), str(a.get("wardName")), str(a.get("provinceName"))), 255),
                    str(a.get("provinceName")),
                    str(a.get("wardName")),
                    str(a.get("addressDetail")));
        }
        CreateOrderRequest.ShippingAddressInput in = request.shippingAddress();
        if (in == null) {
            throw new IllegalArgumentException("Vui lòng chọn địa chỉ nhận hàng.");
        }
        String name = required(in.recipientName(), "Vui lòng nhập họ tên người nhận.").replaceAll("\\s+", " ");
        if (!com.thors.module.address.service.AddressService.NAME.matcher(name).matches()) {
            throw new IllegalArgumentException("Họ tên chỉ được gồm chữ cái và khoảng trắng (không số, ký tự đặc biệt, emoji).");
        }
        com.thors.module.address.service.AddressService.requireNameLength(name);
        String phone = com.thors.module.address.service.AddressService.normalizePhone(
                required(in.phone(), "Vui lòng nhập số điện thoại."));
        // Số mới: 0xxxxxxxxx; số +84… chỉ được khi đã có sẵn (số tài khoản / địa chỉ đã lưu)
        com.thors.module.address.service.AddressService.requirePhone(phone, addressRepository.knownPhones(userId));
        String province = required(in.provinceName(), "Vui lòng chọn tỉnh / thành phố.");
        String ward = required(in.wardName(), "Vui lòng chọn phường / xã.");
        String detail = required(in.addressDetail(), "Vui lòng nhập địa chỉ cụ thể.");
        return new Receiver(limit(name, 100), limit(phone, 15), limit(joinAddress(detail, ward, province), 255),
                province, ward, detail);
    }

    /** Mã đơn dạng ORD-yyyyMMdd-XXXXXX: ngày theo giờ Việt Nam và 6 ký tự ngẫu nhiên (không đoán được mã đơn người khác). */
    private String newOrderNumber() {
        String date = LocalDate.now(java.time.ZoneId.of("Asia/Ho_Chi_Minh")).format(DateTimeFormatter.BASIC_ISO_DATE);
        String suffix = UUID.randomUUID().toString().replace("-", "").substring(0, 6).toUpperCase();
        return "ORD-" + date + "-" + suffix;
    }

    /** Ghép địa chỉ "chi tiết, Phường/Xã, Tỉnh"; GhnClient.suggest và GeoClient tách lại theo đúng thứ tự này. */
    private String joinAddress(String detail, String ward, String province) {
        List<String> parts = new ArrayList<>();
        for (String p : new String[] {detail, ward, province}) {
            if (p != null && !p.isBlank()) parts.add(p.trim());
        }
        return String.join(", ", parts);
    }

    private String required(String value, String message) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(message);
        }
        return value.trim();
    }

    private String str(Object value) {
        return value == null ? "" : value.toString();
    }

    /** Cắt chuỗi cho vừa độ dài cột trong DB. */
    private String limit(String value, int max) {
        return value.length() <= max ? value : value.substring(0, max);
    }

    private BigDecimal toMoney(Object value) {
        return value instanceof BigDecimal b ? b : new BigDecimal(String.valueOf(value));
    }

    /** MySQL có thể trả kết quả điều kiện là Boolean hoặc số 0 / 1. */
    private boolean isTrue(Object value) {
        if (value instanceof Boolean b) return b;
        return value instanceof Number n && n.intValue() == 1;
    }
}
