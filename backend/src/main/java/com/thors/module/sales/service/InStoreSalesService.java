package com.thors.module.sales.service;

import com.thors.common.ApiException;
import com.thors.module.account.entity.Account;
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
import com.thors.module.sales.dto.VariantSale;
import com.thors.module.sales.entity.InStoreOrder;
import com.thors.module.sales.entity.InStoreOrderItem;
import com.thors.module.sales.mapper.InStoreSalesMapper;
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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.UUID;
import java.util.function.BiFunction;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

@Service
public class InStoreSalesService {

    private static final int MAX_LINES = 100;
    private static final int MAX_PAGE_SIZE = 50;
    private static final BigDecimal FAMILY_DISCOUNT_PERCENT = BigDecimal.TEN;
    private static final Pattern KEY = Pattern.compile("^[A-Za-z0-9-]{8,64}$");
    private static final String CANCEL_REASON = "Người bán hủy hóa đơn";
    private static final String EXPIRE_REASON = "Hết thời gian chờ chuyển khoản";
    private static final Duration HOLD_RELEASE_AFTER = Duration.ofMinutes(20);

    private final InStoreSalesRepository repository;
    private final InStoreSaleCompleter completer;
    private final PricingService pricing;
    private final PayOSService payOS;
    private final WarehouseStore warehouse;

    public InStoreSalesService(InStoreSalesRepository repository, InStoreSaleCompleter completer, PricingService pricing,
                               PayOSService payOS, WarehouseStore warehouse) {
        this.repository = repository;
        this.completer = completer;
        this.pricing = pricing;
        this.payOS = payOS;
        this.warehouse = warehouse;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public HoldDraftResponse holdDraft(Account seller, String draftKey, HoldDraftRequest request) {
        String key = draftKey(draftKey);
        if (key == null) {
            throw invalid("Mã hóa đơn chờ không hợp lệ. Vui lòng tải lại trang.");
        }
        Map<Integer, Integer> quantities = quantities(request == null ? null : request.items(), true);

        warehouse.lock();
        Optional<InStoreOrder> draft = ownDraft(seller, key);
        if (quantities.isEmpty()) {
            draft.ifPresent(repository::delete);
            return new HoldDraftResponse(null, List.of());
        }
        Map<Integer, Integer> own = draft.map(InStoreOrder::heldQuantities).orElse(Map.of());
        Map<Integer, Variant> variants = lockVariants(quantities.keySet(), own);
        BiFunction<Integer, BigDecimal, SalePrice> quoter = pricing.quoter();
        List<InStoreOrderItem> items = new ArrayList<>();
        List<HoldDraftResponse.Line> held = new ArrayList<>();
        quantities.forEach((detailId, quantity) -> {
            Variant variant = variants.get(detailId);
            if (quantity > own.getOrDefault(detailId, 0)) {
                checkSellable(variant, quantity);
            }
            SalePrice price = InStoreSalesMapper.toDraftPrice(quoter.apply(variant.productId(), variant.price()));
            items.add(InStoreSalesMapper.toItem(variant, quantity, price));
            held.add(new HoldDraftResponse.Line(detailId, quantity, Math.max(quantity, variant.available())));
        });

        LocalDateTime now = ShopTime.nowUtc();
        InStoreOrder order = draft.orElseGet(() -> InStoreSalesMapper.toDraft(newOrderNumber(), seller.id(), key, now));
        order.fill(items, BigDecimal.ZERO);
        order.touch(now);
        repository.save(order);
        return new HoldDraftResponse(order.orderNumber(), held);
    }

    @Transactional
    public void releaseDraft(Account seller, String draftKey) {
        String key = draftKey(draftKey);
        if (key == null) {
            return;
        }
        warehouse.lock();
        ownDraft(seller, key).ifPresent(repository::delete);
    }

    @Transactional
    public int releaseIdleDrafts() {
        warehouse.lock();
        List<InStoreOrder> drafts = repository.lockIdleDrafts(ShopTime.nowUtc().minus(HOLD_RELEASE_AFTER));
        drafts.forEach(repository::delete);
        return drafts.size();
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public InStoreSaleDetailResponse createSale(Account seller, CreateInStoreSaleRequest request) {
        CreateInStoreSaleRequest sale = validate(request);
        Map<Integer, Integer> quantities = toMap(sale.items());

        warehouse.lock();
        Optional<InStoreOrder> existing = repository.findByRequestId(sale.requestId());
        if (existing.isPresent()) {
            return previousSale(existing.get(), quantities, sale.paymentMethod());
        }
        Optional<InStoreOrder> draft = sale.draftKey() == null ? Optional.empty() : ownDraft(seller, sale.draftKey());
        Map<Integer, Integer> own = draft.map(InStoreOrder::heldQuantities).orElse(Map.of());
        Map<Integer, Variant> variants = lockVariants(quantities.keySet(), own);

        BiFunction<Integer, BigDecimal, SalePrice> quoter = pricing.quoter();
        List<InStoreOrderItem> items = new ArrayList<>();
        quantities.forEach((detailId, quantity) -> {
            Variant variant = variants.get(detailId);
            checkSellable(variant, quantity);
            items.add(InStoreSalesMapper.toItem(variant, quantity, quoter.apply(variant.productId(), variant.price())));
        });
        BigDecimal subtotal = items.stream().map(InStoreOrderItem::total).reduce(BigDecimal.ZERO, BigDecimal::add);
        if (sale.expectedSubtotal().compareTo(subtotal) != 0) {
            throw new ApiException(409, "PRICE_CHANGED",
                    "Giá sản phẩm vừa thay đổi do khuyến mãi. Đã cập nhật lại giá, vui lòng kiểm tra và thanh toán lại.");
        }
        checkDiscount(sale.discountAmount(), subtotal, seller);
        if (InStoreOrder.TRANSFER.equals(sale.paymentMethod()) && subtotal.compareTo(sale.discountAmount()) == 0) {
            throw invalid("Hóa đơn 0 đ không cần chuyển khoản, vui lòng chọn tiền mặt.");
        }

        draft.ifPresent(repository::delete);
        repository.flush();
        InStoreOrder order = InStoreSalesMapper.toSale(newOrderNumber(), seller.id(), sale.paymentMethod(), sale.requestId(),
                ShopTime.nowUtc());
        order.fill(items, sale.discountAmount());
        if (InStoreOrder.TRANSFER.equals(sale.paymentMethod())) {
            order.holdUntil(ShopTime.nowUtc().plus(HOLD_RELEASE_AFTER));
        }
        repository.save(order);
        if (InStoreOrder.CASH.equals(sale.paymentMethod())) {
            completer.complete(order.orderId(), InStoreOrder.CASH);
        }
        return findSale(order.orderId());
    }

    @Transactional
    public InStoreSaleDetailResponse cancel(Account seller, int orderId, String draftKey) {
        cancelTransfer(seller, orderId, CANCEL_REASON, draftKey(draftKey));
        return findSale(orderId);
    }

    @Transactional
    public InStoreSaleDetailResponse keepTransfer(int orderId) {
        if (!repository.isDraft(orderId)) {
            completer.lockAwaiting(orderId).ifPresent(order -> order.holdUntil(ShopTime.nowUtc().plus(HOLD_RELEASE_AFTER)));
        }
        return findSale(orderId);
    }

    @Transactional(readOnly = true)
    public List<InStoreSalesRepository.ExpiredTransfer> findExpiredTransfers() {
        LocalDateTime now = ShopTime.nowUtc();
        return repository.findExpiredTransfers(now, now.minus(HOLD_RELEASE_AFTER));
    }

    @Transactional
    public void expireTransfer(Account seller, int orderId) {
        cancelTransfer(seller, orderId, EXPIRE_REASON, null);
    }

    private void cancelTransfer(Account seller, int orderId, String reason, String reholdKey) {
        InStoreSaleDetailResponse sale = findSale(orderId);
        if (!InStoreOrder.AWAITING_PAYMENT.equals(sale.orderStatus()) || repository.isDraft(orderId)) {
            return;
        }
        if (!payOS.cancelPaymentLink(seller, orderId)) {
            completer.lockAwaiting(orderId).ifPresent(order -> {
                repository.failPendingPayments(orderId, reason);
                Map<Integer, Integer> quantities = new TreeMap<>(order.quantities());
                order.cancel(reason, ShopTime.nowUtc());
                if (reholdKey != null) {
                    rehold(seller, reholdKey, quantities);
                }
            });
        }
    }

    @Transactional(readOnly = true)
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
        long total = repository.countSales(filter);
        return new InStoreSalePageResponse(repository.findSales(filter, safeSize, (long) safePage * safeSize),
                total, (int) Math.ceil((double) total / safeSize));
    }

    @Transactional(readOnly = true)
    public InStoreSaleDetailResponse getSaleDetail(int orderId) {
        return findSale(orderId);
    }

    @Transactional(readOnly = true)
    public PaymentSummary paymentSummary(Account viewer, LocalDate fromDate, LocalDate toDate) {
        LocalDate to = toDate != null ? toDate : ShopTime.today();
        LocalDate from = fromDate != null ? fromDate : to;
        checkDateRange(from, to);
        Integer sellerId = "OWNER".equals(viewer.role()) ? null : viewer.id();
        return repository.paymentSummary(ShopTime.toUtc(from.atStartOfDay()), ShopTime.toUtc(to.plusDays(1).atStartOfDay()), sellerId);
    }

    @Transactional(readOnly = true)
    public List<SellerOption> listSellers() {
        return repository.findSellers();
    }

    @Transactional(readOnly = true)
    public Map<Integer, VariantSale> variantSales(int productId) {
        BiFunction<Integer, BigDecimal, SalePrice> quoter = pricing.quoter();
        Map<Integer, VariantSale> result = new LinkedHashMap<>();
        repository.findVariantStocks(productId).forEach((detailId, v) ->
                result.put(detailId, new VariantSale(quoter.apply(productId, v.price()).price(),
                        Math.max(0, v.available() - warehouse.units().openDefects(detailId)))));
        return result;
    }

    private CreateInStoreSaleRequest validate(CreateInStoreSaleRequest request) {
        if (request == null) {
            throw invalid("Thiếu thông tin hóa đơn.");
        }
        if (request.requestId() == null || !KEY.matcher(request.requestId()).matches()) {
            throw invalid("Mã yêu cầu thanh toán không hợp lệ. Vui lòng tải lại trang.");
        }
        List<ItemRequest> items = quantities(request.items(), false).entrySet().stream()
                .map(e -> new ItemRequest(e.getKey(), e.getValue()))
                .toList();
        BigDecimal discount = request.discountAmount() == null ? BigDecimal.ZERO : request.discountAmount();
        if (discount.signum() < 0 || discount.stripTrailingZeros().scale() > 0) {
            throw invalid("Giảm giá phải là số VNĐ nguyên và không âm.");
        }
        if (request.expectedSubtotal() == null) {
            throw invalid("Thiếu tổng tiền hàng để đối chiếu giá.");
        }
        return new CreateInStoreSaleRequest(request.requestId(), items, discount.setScale(0, RoundingMode.UNNECESSARY),
                paymentMethod(request.paymentMethod()), request.expectedSubtotal(), draftKey(request.draftKey()));
    }

    private static String draftKey(String draftKey) {
        if (draftKey == null || draftKey.isBlank()) {
            return null;
        }
        if (!KEY.matcher(draftKey).matches()) {
            throw invalid("Mã hóa đơn chờ không hợp lệ. Vui lòng tải lại trang.");
        }
        return draftKey;
    }

    private static Map<Integer, Integer> quantities(List<ItemRequest> items, boolean allowEmpty) {
        if (items == null || items.isEmpty()) {
            if (allowEmpty) {
                return new TreeMap<>();
            }
            throw invalid("Hóa đơn phải có ít nhất một sản phẩm.");
        }
        if (items.size() > MAX_LINES) {
            throw invalid("Một hóa đơn không được vượt quá " + MAX_LINES + " dòng sản phẩm.");
        }
        Map<Integer, Integer> quantities = new TreeMap<>();
        for (ItemRequest item : items) {
            if (item == null || item.detailId() == null || item.detailId() <= 0 || item.quantity() == null || item.quantity() <= 0) {
                throw invalid("Hóa đơn có sản phẩm hoặc số lượng không hợp lệ.");
            }
            try {
                quantities.merge(item.detailId(), item.quantity(), Math::addExact);
            } catch (ArithmeticException ex) {
                throw invalid("Số lượng sản phẩm vượt giới hạn cho phép.");
            }
        }
        return quantities;
    }

    private static Map<Integer, Integer> toMap(List<ItemRequest> items) {
        return items.stream().collect(Collectors.toMap(ItemRequest::detailId, ItemRequest::quantity, Integer::sum, TreeMap::new));
    }

    private static String paymentMethod(String method) {
        if (method == null) {
            throw invalid("Vui lòng chọn phương thức thanh toán.");
        }
        return switch (method.trim().toUpperCase(Locale.ROOT)) {
            case "CASH" -> InStoreOrder.CASH;
            case "TRANSFER" -> InStoreOrder.TRANSFER;
            default -> throw invalid("Phương thức thanh toán chỉ được là tiền mặt hoặc chuyển khoản.");
        };
    }

    private static void checkSellable(Variant v, int quantity) {
        if (!v.active()) {
            throw invalid("Sản phẩm hoặc biến thể đã ngừng hoạt động: " + v.productName());
        }
        if (v.price() == null || v.price().signum() < 0) {
            throw invalid("Giá bán của sản phẩm không hợp lệ: " + v.productName());
        }
        if (quantity > v.available()) {
            String label = Stream.of(v.productName(), v.color(), v.size())
                    .filter(s -> s != null && !s.isBlank())
                    .collect(Collectors.joining(" · "));
            throw invalid(label + (v.available() > 0 ? ": chỉ còn " + v.available() + " sản phẩm." : ": đã hết hàng."));
        }
    }

    private static void checkDiscount(BigDecimal discount, BigDecimal subtotal, Account seller) {
        if (discount.compareTo(subtotal) > 0) {
            throw invalid("Giảm giá không được vượt tổng tiền hàng.");
        }
        if ("FAMILY_MEMBER".equals(seller.role())
                && discount.multiply(BigDecimal.valueOf(100)).compareTo(subtotal.multiply(FAMILY_DISCOUNT_PERCENT)) > 0) {
            throw invalid("Thành viên gia đình chỉ được giảm tối đa " + FAMILY_DISCOUNT_PERCENT + "% tổng tiền hàng.");
        }
    }

    private static void checkDateRange(LocalDate fromDate, LocalDate toDate) {
        if (fromDate != null && toDate != null && fromDate.isAfter(toDate)) {
            throw invalid("Từ ngày không được sau đến ngày.");
        }
    }

    private Optional<InStoreOrder> ownDraft(Account seller, String draftKey) {
        Optional<InStoreOrder> draft = repository.lockDraft(draftKey);
        if (draft.isPresent() && draft.get().sellerId() != seller.id()) {
            throw new ApiException(403, "FORBIDDEN", "Hóa đơn chờ này thuộc người bán khác.");
        }
        return draft;
    }

    private Map<Integer, Variant> lockVariants(Iterable<Integer> detailIds, Map<Integer, Integer> own) {
        repository.flush();
        Map<Integer, Variant> variants = new LinkedHashMap<>();
        for (int detailId : detailIds) {
            Variant variant = repository.lockVariant(detailId).orElseThrow(() -> invalid(
                    "Có sản phẩm trong hóa đơn không còn tồn tại. Vui lòng xóa sản phẩm đó và thêm lại."));
            variants.put(detailId, variant.withDefective(warehouse.units().openDefects(detailId))
                    .releasing(own.getOrDefault(detailId, 0)));
        }
        return variants;
    }

    private void rehold(Account seller, String draftKey, Map<Integer, Integer> quantities) {
        Map<Integer, Variant> variants = lockVariants(quantities.keySet(), Map.of());
        BiFunction<Integer, BigDecimal, SalePrice> quoter = pricing.quoter();
        List<InStoreOrderItem> items = new ArrayList<>();
        quantities.forEach((detailId, quantity) -> {
            Variant variant = variants.get(detailId);
            SalePrice price = InStoreSalesMapper.toDraftPrice(quoter.apply(variant.productId(), variant.price()));
            items.add(InStoreSalesMapper.toItem(variant, quantity, price));
        });
        LocalDateTime now = ShopTime.nowUtc();
        InStoreOrder draft = ownDraft(seller, draftKey)
                .orElseGet(() -> InStoreSalesMapper.toDraft(newOrderNumber(), seller.id(), draftKey, now));
        draft.fill(items, BigDecimal.ZERO);
        draft.touch(now);
        repository.save(draft);
    }

    private InStoreSaleDetailResponse previousSale(InStoreOrder order, Map<Integer, Integer> quantities, String paymentMethod) {
        if (!order.quantities().equals(quantities) || !paymentMethod.equals(order.paymentMethod())) {
            throw new ApiException(409, "SALE_ALREADY_CREATED", "Hóa đơn " + order.orderNumber()
                    + " đã được tạo từ lần bấm trước. Vui lòng kiểm tra lịch sử bán hàng.");
        }
        return findSale(order.orderId());
    }

    private String newOrderNumber() {
        String date = ShopTime.today().format(DateTimeFormatter.BASIC_ISO_DATE);
        while (true) {
            String number = "POS-" + date + "-" + UUID.randomUUID().toString().replace("-", "").substring(0, 6).toUpperCase();
            if (!repository.existsByOrderNumber(number)) {
                return number;
            }
        }
    }

    private InStoreSaleDetailResponse findSale(int orderId) {
        repository.flush();
        return repository.findSale(orderId)
                .orElseThrow(() -> new ApiException(404, "NOT_FOUND", "Không tìm thấy hóa đơn bán hàng tại quầy."));
    }

    private static ApiException invalid(String message) {
        return new ApiException(400, "INVALID_SALE", message);
    }
}
