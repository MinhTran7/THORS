package com.thors.module.sales.service;

import com.thors.common.ApiException;
import com.thors.module.account.entity.Account;
import com.thors.module.order.repository.OrderRepository;
import com.thors.module.order.service.OrderService;
import com.thors.module.payment.service.PayOSService;
import com.thors.module.promotion.dto.SalePrice;
import com.thors.module.promotion.service.PricingService;
import com.thors.module.promotion.service.ShopTime;
import com.thors.module.sales.dto.CreateInStoreSaleRequest;
import com.thors.module.sales.dto.CreateInStoreSaleRequest.ItemRequest;
import com.thors.module.sales.dto.HoldDraftRequest;
import com.thors.module.sales.dto.HoldDraftResponse;
import com.thors.module.sales.dto.InStoreSaleDetailResponse;
import com.thors.module.sales.dto.InStoreSalePageResponse;
import com.thors.module.sales.dto.PaymentSummary;
import com.thors.module.sales.dto.SellerOption;
import com.thors.module.sales.dto.VariantBarcode;
import com.thors.module.sales.dto.VariantSale;
import com.thors.module.sales.entity.InStoreOrder;
import com.thors.module.sales.entity.InStoreOrderItem;
import com.thors.module.sales.mapper.InStoreSalesMapper;
import com.thors.module.sales.repository.InStoreOrderRepository;
import com.thors.module.sales.repository.InStoreSalesRepository;
import com.thors.module.sales.repository.InStoreSalesRepository.Variant;
import com.thors.module.warehouse.repository.WarehouseStore;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeMap;
import java.util.UUID;
import java.util.function.BiFunction;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

@Service
public class InStoreSalesService {

    // Câu báo chung cho mọi lỗi dữ liệu gửi lên sai (người bán bình thường không gặp)
    static final String BAD_DATA = "Dữ liệu hóa đơn không hợp lệ. Vui lòng tải lại trang.";
    private static final int MAX_LINES = 100;
    private static final int MAX_PAGE_SIZE = 50;
    private static final BigDecimal FAMILY_DISCOUNT_PERCENT = BigDecimal.TEN;
    private static final Pattern KEY = Pattern.compile("^[A-Za-z0-9-]{8,64}$");
    private static final String CANCEL_REASON = "Người bán hủy hóa đơn";
    private static final String EXPIRE_REASON = "Hết thời gian chờ chuyển khoản";
    private static final Duration HOLD_RELEASE_AFTER = Duration.ofMinutes(20);

    private final InStoreOrderRepository orders;
    private final InStoreSalesRepository sales;
    private final InStoreSaleCompleter completer;
    private final PricingService pricing;
    private final PayOSService payOS;
    private final WarehouseStore warehouse;
    private final OrderRepository orderRecords;
    private final OrderService orderService;

    public InStoreSalesService(InStoreOrderRepository orders, InStoreSalesRepository sales, InStoreSaleCompleter completer,
                               PricingService pricing, PayOSService payOS, WarehouseStore warehouse,
                               OrderRepository orderRecords, OrderService orderService) {
        this.orders = orders;
        this.sales = sales;
        this.completer = completer;
        this.pricing = pricing;
        this.payOS = payOS;
        this.warehouse = warehouse;
        this.orderRecords = orderRecords;
        this.orderService = orderService;
    }

    // Giữ hàng cho giỏ đang soạn của một tab (tạo hoặc cập nhật hóa đơn chờ), đặt lại hạn giữ 20 phút; giỏ rỗng thì bỏ hóa đơn chờ.
    // fit = true (bấm "Tiếp tục giữ"): dòng thiếu hàng giảm về số còn lại, dòng hết hàng / ngừng bán thì bỏ, không báo lỗi
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public HoldDraftResponse holdDraft(Account seller, String draftKey, HoldDraftRequest request) {
        String key = draftKey(draftKey);
        if (key == null) {
            throw invalid(BAD_DATA);
        }
        Map<Integer, Integer> asked = quantities(request == null ? null : request.items(), true);

        warehouse.lock();
        Optional<InStoreOrder> draft = ownDraft(seller, key);
        Map<Integer, Integer> own = draft.map(InStoreOrder::heldQuantities).orElse(Map.of());
        Map<Integer, Variant> variants = lockVariants(asked.keySet(), own);
        Map<Integer, Integer> quantities = request != null && request.fitToStock() ? fitToStock(asked, variants) : asked;
        if (quantities.isEmpty()) {
            draft.ifPresent(orders::delete);
            return new HoldDraftResponse(null, List.of());
        }
        checkExist(quantities.keySet(), variants);
        quantities.forEach((detailId, quantity) -> {
            if (quantity > own.getOrDefault(detailId, 0)) {
                checkSellable(variants.get(detailId), quantity);
            }
        });
        InStoreOrder order = saveDraft(seller, key, draft, quantities, variants);
        List<HoldDraftResponse.Line> lines = order.items().stream()
                .map(item -> new HoldDraftResponse.Line(item.detailId(), item.quantity(),
                        Math.max(item.quantity(), variants.get(item.detailId()).available()), item.unitPrice(), item.originalPrice()))
                .toList();
        return new HoldDraftResponse(order.orderNumber(), lines, HOLD_RELEASE_AFTER.toSeconds());
    }

    // Số lượng giữ được theo hàng còn bán được: thiếu thì giảm về số còn lại, hết hàng / ngừng bán / không còn thì bỏ dòng
    private static Map<Integer, Integer> fitToStock(Map<Integer, Integer> asked, Map<Integer, Variant> variants) {
        Map<Integer, Integer> result = new TreeMap<>();
        asked.forEach((detailId, quantity) -> Optional.ofNullable(variants.get(detailId))
                .filter(v -> v.active() && v.price() != null && v.price().signum() >= 0 && v.available() > 0)
                .ifPresent(v -> result.put(detailId, Math.min(quantity, v.available()))));
        return result;
    }

    // Bỏ hóa đơn chờ của một tab (đóng tab / xóa giỏ), hàng được trả lại kho
    @Transactional
    public void releaseDraft(Account seller, String draftKey) {
        String key = draftKey(draftKey);
        if (key == null) {
            return;
        }
        warehouse.lock();
        ownDraft(seller, key).ifPresent(orders::delete);
    }

    // Xóa các hóa đơn chờ quá lâu không thao tác để trả hàng; trả về số hóa đơn đã xóa
    @Transactional
    public int releaseIdleDrafts() {
        warehouse.lock();
        List<InStoreOrder> drafts = orders.lockIdleDrafts(InStoreOrder.DRAFT_KEY, ShopTime.nowUtc().minus(HOLD_RELEASE_AFTER));
        orders.deleteAll(drafts);
        return drafts.size();
    }

    // Tạo hóa đơn khi bấm thanh toán: tiền mặt thì chốt ngay, chuyển khoản thì giữ hàng chờ khách trả
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public InStoreSaleDetailResponse createSale(Account seller, CreateInStoreSaleRequest request) {
        CreateInStoreSaleRequest sale = validate(request);
        Map<Integer, Integer> quantities = quantities(sale.items(), false);

        warehouse.lock();
        Optional<InStoreOrder> existing = orders.findByRequestKey(InStoreOrder.SALE_KEY + sale.requestId());
        if (existing.isPresent()) {
            return previousSale(existing.get(), quantities, sale.paymentMethod());
        }
        Optional<InStoreOrder> draft = sale.draftKey() == null ? Optional.empty() : ownDraft(seller, sale.draftKey());
        Map<Integer, Variant> variants = lockVariants(quantities.keySet(), draft.map(InStoreOrder::heldQuantities).orElse(Map.of()));
        checkExist(quantities.keySet(), variants);
        quantities.forEach((detailId, quantity) -> checkSellable(variants.get(detailId), quantity));

        List<InStoreOrderItem> items = toItems(quantities, variants, false);
        BigDecimal subtotal = items.stream().map(InStoreOrderItem::total).reduce(BigDecimal.ZERO, BigDecimal::add);
        if (sale.expectedSubtotal().compareTo(subtotal) != 0) {
            throw new ApiException(409, "PRICE_CHANGED",
                    "Giá sản phẩm vừa thay đổi do khuyến mãi. Đã cập nhật lại giá, vui lòng kiểm tra và thanh toán lại.");
        }
        checkDiscount(sale.discountAmount(), subtotal, seller);
        boolean transfer = InStoreOrder.TRANSFER.equals(sale.paymentMethod());
        if (transfer && subtotal.compareTo(sale.discountAmount()) == 0) {
            throw invalid(BAD_DATA);
        }

        // Tab đang giữ hàng thì chuyển luôn hóa đơn chờ thành hóa đơn bán, không xóa rồi tạo lại
        LocalDateTime now = ShopTime.nowUtc();
        InStoreOrder order = draft.orElseGet(() ->
                InStoreSalesMapper.toSale(newOrderNumber(), seller.id(), sale.paymentMethod(), sale.requestId(), now));
        if (draft.isPresent()) {
            String number = order.orderNumber().startsWith(numberPrefix()) ? order.orderNumber() : newOrderNumber();
            order.toSale(number, sale.paymentMethod(), InStoreOrder.SALE_KEY + sale.requestId(), now);
        }
        order.fill(items, sale.discountAmount());
        if (transfer) {
            order.holdUntil(now.plus(HOLD_RELEASE_AFTER));
        }
        orders.save(order);
        if (!transfer) {
            completer.complete(order.orderId(), InStoreOrder.CASH);
        }
        return savedSale(order.orderId());
    }

    // Người bán hủy đơn chờ chuyển khoản; có draftKey thì giữ lại hàng vào hóa đơn chờ của tab đó
    @Transactional
    public InStoreSaleDetailResponse cancel(Account seller, int orderId, String draftKey) {
        cancelTransfer(seller, orderId, CANCEL_REASON, draftKey(draftKey));
        return savedSale(orderId);
    }

    // Giả lập khách đã chuyển khoản (cho đồ án, người bán nào cũng bấm được): dùng lại cách "Xác nhận đã thu tiền" của phần thanh toán
    // (ghi thanh toán MANUAL rồi chạy luồng đã trả tiền như webhook payOS), luồng đó tự chốt đơn tại quầy
    @Transactional
    public InStoreSaleDetailResponse simulateTransferPaid(Account seller, int orderId) {
        // Hủy link payOS để khách không trả thật nữa; nếu payOS báo khách đã trả thật thì đơn đã được chốt
        if (orders.isAwaitingTransfer(orderId) && !payOS.cancelPaymentLink(seller, orderId)) {
            warehouse.lock();
            orderRecords.recordManualPayment(orderId);
            orderService.onOnlinePaymentPaid(orderId);
        }
        return savedSale(orderId);
    }

    // Người bán chọn "Tiếp tục giữ": gia hạn thời gian giữ hàng của đơn chờ chuyển khoản
    @Transactional
    public InStoreSaleDetailResponse keepTransfer(int orderId) {
        if (orders.isAwaitingTransfer(orderId)) {
            completer.lockAwaiting(orderId).ifPresent(order -> order.holdUntil(ShopTime.nowUtc().plus(HOLD_RELEASE_AFTER)));
        }
        return savedSale(orderId);
    }

    // Các đơn chờ chuyển khoản đã quá hạn giữ hàng (cho job tự hủy)
    @Transactional(readOnly = true)
    public List<InStoreOrder> findExpiredTransfers() {
        LocalDateTime now = ShopTime.nowUtc();
        return orders.findExpiredTransfers(InStoreOrder.SALE_KEY, now, now.minus(HOLD_RELEASE_AFTER));
    }

    // Tự hủy một đơn chờ chuyển khoản đã quá hạn, trả hàng về kho
    @Transactional
    public void expireTransfer(Account seller, int orderId) {
        cancelTransfer(seller, orderId, EXPIRE_REASON, null);
    }

    // Hủy link payOS rồi hủy đơn và trả hàng; nếu payOS báo khách đã trả thì không hủy (đơn sẽ được chốt)
    private void cancelTransfer(Account seller, int orderId, String reason, String reholdKey) {
        if (!orders.isAwaitingTransfer(orderId) || payOS.cancelPaymentLink(seller, orderId)) {
            return;
        }
        completer.lockAwaiting(orderId).ifPresent(order -> {
            sales.failPendingPayments(orderId, reason);
            Map<Integer, Integer> quantities = new TreeMap<>(order.quantities());
            order.cancel(reason, ShopTime.nowUtc());
            if (reholdKey != null) {
                orders.flush();
                Map<Integer, Variant> variants = lockVariants(quantities.keySet(), Map.of());
                checkExist(quantities.keySet(), variants);
                saveDraft(seller, reholdKey, ownDraft(seller, reholdKey), quantities, variants);
            }
        });
    }

    // Các hàm chỉ đọc bên dưới không mở transaction: mỗi transaction tốn thêm vài lượt đi về DB

    // Một trang lịch sử hóa đơn đã hoàn tất theo bộ lọc
    public InStoreSalePageResponse listSales(String q, LocalDate fromDate, LocalDate toDate, Integer sellerId,
                                             String paymentMethod, int page, int size) {
        checkDateRange(fromDate, toDate);
        int safePage = Math.max(page, 0);
        int safeSize = Math.min(Math.max(size, 1), MAX_PAGE_SIZE);
        var filter = new InStoreSalesRepository.Filter(
                q == null || q.isBlank() ? null : q.trim(),
                fromDate, toDate,
                sellerId != null && sellerId > 0 ? sellerId : null,
                paymentMethod == null || paymentMethod.isBlank() ? null : paymentMethod(paymentMethod));
        long total = sales.countSales(filter);
        return new InStoreSalePageResponse(sales.findSales(filter, safeSize, (long) safePage * safeSize),
                total, (int) Math.ceil((double) total / safeSize));
    }

    // Ghi các thay đổi đang chờ xuống DB rồi đọc chi tiết hóa đơn (dùng trong transaction)
    private InStoreSaleDetailResponse savedSale(int orderId) {
        orders.flush();
        return getSale(orderId);
    }

    // Chi tiết một hóa đơn tại quầy
    public InStoreSaleDetailResponse getSale(int orderId) {
        return sales.findSale(orderId)
                .orElseThrow(() -> new ApiException(404, "NOT_FOUND", "Không tìm thấy thông tin hóa đơn."));
    }

    // Tổng tiền mặt / chuyển khoản trong khoảng ngày; chủ cửa hàng xem cả cửa hàng, người khác chỉ xem đơn của mình
    public PaymentSummary paymentSummary(Account viewer, LocalDate fromDate, LocalDate toDate) {
        LocalDate to = toDate != null ? toDate : ShopTime.today();
        LocalDate from = fromDate != null ? fromDate : to;
        checkDateRange(from, to);
        Integer sellerId = "OWNER".equals(viewer.role()) ? null : viewer.id();
        return sales.paymentSummary(ShopTime.toUtc(from.atStartOfDay()), ShopTime.toUtc(to.plusDays(1).atStartOfDay()), sellerId);
    }

    // Danh sách người bán cho bộ lọc lịch sử
    public List<SellerOption> listSellers() {
        return sales.findSellers();
    }

    // Số còn bán được của các biến thể đang nằm trong giỏ (trang bán hàng hỏi định kỳ); tối đa 200 mã một lần
    public Map<Integer, Integer> availableOf(List<Integer> detailIds) {
        List<Integer> ids = detailIds == null ? List.of() : detailIds.stream().filter(Objects::nonNull).distinct().limit(200).toList();
        return sales.findAvailable(ids);
    }

    // Giá bán hiện tại (đã áp khuyến mãi) và số còn bán được của từng biến thể trong một sản phẩm
    public Map<Integer, VariantSale> variantSales(int productId) {
        BiFunction<Integer, BigDecimal, SalePrice> quoter = pricing.quoter();
        Map<Integer, VariantSale> result = new LinkedHashMap<>();
        sales.findVariantStocks(productId).forEach((detailId, v) ->
                result.put(detailId, new VariantSale(quoter.apply(productId, v.price()).price(),
                        Math.max(0, v.available() - v.defects()))));
        return result;
    }

    // Danh sách mã vạch của các biến thể (cho ô tìm kiếm sản phẩm)
    public List<VariantBarcode> listBarcodes() {
        return sales.findBarcodes();
    }

    // Giá gốc và giá sau khuyến mãi đang chạy của mọi biến thể (cho ô tìm kiếm sản phẩm)
    public Map<Integer, SalePrice> salePrices() {
        BiFunction<Integer, BigDecimal, SalePrice> quoter = pricing.quoter();
        Map<Integer, SalePrice> result = new LinkedHashMap<>();
        sales.findVariantPrices().forEach((detailId, v) -> result.put(detailId, quoter.apply(v.productId(), v.price())));
        return result;
    }

    // Kiểm tra yêu cầu thanh toán, trả về bản đã chuẩn hóa (giảm giá, phương thức, draftKey)
    private static CreateInStoreSaleRequest validate(CreateInStoreSaleRequest request) {
        if (request == null) {
            throw invalid(BAD_DATA);
        }
        if (request.requestId() == null || !KEY.matcher(request.requestId()).matches()) {
            throw invalid(BAD_DATA);
        }
        BigDecimal discount = request.discountAmount() == null ? BigDecimal.ZERO : request.discountAmount();
        if (discount.signum() < 0 || discount.stripTrailingZeros().scale() > 0) {
            throw invalid(BAD_DATA);
        }
        if (request.expectedSubtotal() == null) {
            throw invalid(BAD_DATA);
        }
        return new CreateInStoreSaleRequest(request.requestId(), request.items(), discount.setScale(0, RoundingMode.UNNECESSARY),
                paymentMethod(request.paymentMethod()), request.expectedSubtotal(), draftKey(request.draftKey()));
    }

    // Kiểm tra mã hóa đơn chờ của tab; rỗng thì trả về null
    private static String draftKey(String draftKey) {
        if (draftKey == null || draftKey.isBlank()) {
            return null;
        }
        if (!KEY.matcher(draftKey).matches()) {
            throw invalid(BAD_DATA);
        }
        return draftKey;
    }

    // Gộp các dòng gửi lên thành map biến thể -> số lượng, kiểm tra số lượng hợp lệ
    private static Map<Integer, Integer> quantities(List<ItemRequest> items, boolean allowEmpty) {
        if (items == null || items.isEmpty()) {
            if (allowEmpty) {
                return new TreeMap<>();
            }
            throw invalid(BAD_DATA);
        }
        if (items.size() > MAX_LINES) {
            throw invalid(BAD_DATA);
        }
        Map<Integer, Integer> quantities = new TreeMap<>();
        for (ItemRequest item : items) {
            if (item == null || item.detailId() == null || item.detailId() <= 0 || item.quantity() == null || item.quantity() <= 0) {
                throw invalid(BAD_DATA);
            }
            try {
                quantities.merge(item.detailId(), item.quantity(), Math::addExact);
            } catch (ArithmeticException ex) {
                throw invalid(BAD_DATA);
            }
        }
        return quantities;
    }

    // Đổi phương thức thanh toán từ giao diện (CASH / TRANSFER) sang giá trị lưu trong DB
    private static String paymentMethod(String method) {
        if (method == null) {
            throw invalid(BAD_DATA);
        }
        return switch (method.trim().toUpperCase(Locale.ROOT)) {
            case "CASH" -> InStoreOrder.CASH;
            case "TRANSFER" -> InStoreOrder.TRANSFER;
            default -> throw invalid(BAD_DATA);
        };
    }

    // Biến thể còn bán được và đủ số lượng không
    private static void checkSellable(Variant v, int quantity) {
        String label = Stream.of(v.productName(), v.color(), v.size())
                .filter(s -> s != null && !s.isBlank())
                .collect(Collectors.joining(" · "));
        if (!v.active() || v.price() == null || v.price().signum() < 0) {
            throw invalid(label + " hiện không bán được, vui lòng xóa khỏi hóa đơn.");
        }
        if (quantity > v.available()) {
            throw invalid(label + " chỉ có " + Math.max(0, v.available()) + " sản phẩm có thể bán.");
        }
    }

    // Giảm giá không vượt tổng tiền; thành viên gia đình chỉ được giảm tối đa 10%
    private static void checkDiscount(BigDecimal discount, BigDecimal subtotal, Account seller) {
        if (discount.compareTo(subtotal) > 0) {
            throw invalid("Giảm giá không được vượt tổng tiền hàng.");
        }
        if ("FAMILY_MEMBER".equals(seller.role())
                && discount.multiply(BigDecimal.valueOf(100)).compareTo(subtotal.multiply(FAMILY_DISCOUNT_PERCENT)) > 0) {
            throw invalid("Thành viên gia đình chỉ được giảm tối đa " + FAMILY_DISCOUNT_PERCENT + "% tổng tiền hàng.");
        }
    }

    // Từ ngày không được sau đến ngày
    private static void checkDateRange(LocalDate fromDate, LocalDate toDate) {
        if (fromDate != null && toDate != null && fromDate.isAfter(toDate)) {
            throw invalid("Từ ngày không được sau đến ngày.");
        }
    }

    // Lấy và khóa hóa đơn chờ của tab; báo lỗi nếu nó thuộc người bán khác
    private Optional<InStoreOrder> ownDraft(Account seller, String draftKey) {
        Optional<InStoreOrder> draft = orders.lockByRequestKey(InStoreOrder.DRAFT_KEY + draftKey);
        if (draft.isPresent() && draft.get().sellerId() != seller.id()) {
            throw new ApiException(403, "FORBIDDEN", BAD_DATA);
        }
        return draft;
    }

    // Khóa các biến thể cần bán; số còn bán được = tồn - hàng đang giữ - hàng lỗi + phần chính đơn này đang giữ
    private Map<Integer, Variant> lockVariants(Collection<Integer> detailIds, Map<Integer, Integer> own) {
        Map<Integer, Variant> variants = new LinkedHashMap<>();
        sales.lockVariants(detailIds).forEach((detailId, v) ->
                variants.put(detailId, v.withAvailable(v.available() + own.getOrDefault(detailId, 0))));
        return variants;
    }

    // Mọi biến thể trong hóa đơn phải còn tồn tại
    private static void checkExist(Collection<Integer> detailIds, Map<Integer, Variant> variants) {
        if (!variants.keySet().containsAll(detailIds)) {
            throw invalid("Có sản phẩm trong hóa đơn hiện không bán được, vui lòng xóa khỏi hóa đơn.");
        }
    }

    // Tạo các dòng hàng theo giá hiện tại; hóa đơn chờ chỉ ghi giá, chưa gắn khuyến mãi
    private List<InStoreOrderItem> toItems(Map<Integer, Integer> quantities, Map<Integer, Variant> variants, boolean draft) {
        BiFunction<Integer, BigDecimal, SalePrice> quoter = pricing.quoter();
        List<InStoreOrderItem> items = new ArrayList<>();
        quantities.forEach((detailId, quantity) -> {
            Variant variant = variants.get(detailId);
            SalePrice price = quoter.apply(variant.productId(), variant.price());
            items.add(InStoreSalesMapper.toItem(variant, quantity, draft ? InStoreSalesMapper.toDraftPrice(price) : price));
        });
        return items;
    }

    // Ghi giỏ hàng vào hóa đơn chờ của tab (chưa có thì tạo mới) để giữ hàng
    private InStoreOrder saveDraft(Account seller, String draftKey, Optional<InStoreOrder> draft,
                                   Map<Integer, Integer> quantities, Map<Integer, Variant> variants) {
        LocalDateTime now = ShopTime.nowUtc();
        InStoreOrder order = draft.orElseGet(() -> InStoreSalesMapper.toDraft(newOrderNumber(), seller.id(), draftKey, now));
        order.fill(toItems(quantities, variants, true), BigDecimal.ZERO);
        order.touch(now);
        return orders.save(order);
    }

    // Bấm thanh toán lặp lại (cùng requestId): trả đơn đã tạo nếu nội dung khớp, khác thì báo lỗi
    private InStoreSaleDetailResponse previousSale(InStoreOrder order, Map<Integer, Integer> quantities, String paymentMethod) {
        if (!order.quantities().equals(quantities) || !paymentMethod.equals(order.paymentMethod())) {
            throw new ApiException(409, "SALE_ALREADY_CREATED", "Hóa đơn " + order.orderNumber()
                    + " đã được tạo từ lần bấm trước. Vui lòng kiểm tra lịch sử bán hàng.");
        }
        return getSale(order.orderId());
    }

    // Phần đầu mã hóa đơn của hôm nay: POS-yyyyMMdd- (ngày theo giờ Việt Nam)
    private static String numberPrefix() {
        return "POS-" + ShopTime.today().format(DateTimeFormatter.BASIC_ISO_DATE) + "-";
    }

    // Sinh mã hóa đơn chưa trùng dạng POS-yyyyMMdd-XXXXXX
    private String newOrderNumber() {
        while (true) {
            String number = numberPrefix() + UUID.randomUUID().toString().replace("-", "").substring(0, 6).toUpperCase(Locale.ROOT);
            if (!orders.existsByOrderNumber(number)) {
                return number;
            }
        }
    }

    // Lỗi 400 cho dữ liệu bán hàng không hợp lệ
    private static ApiException invalid(String message) {
        return new ApiException(400, "INVALID_SALE", message);
    }
}
