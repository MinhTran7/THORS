package com.thors.module.sales.service;

import com.thors.common.ApiException;
import com.thors.module.account.entity.Account;
import com.thors.module.payment.service.PayOSService;
import com.thors.module.promotion.dto.SalePrice;
import com.thors.module.promotion.service.PricingService;
import com.thors.module.sales.dto.CreateInStoreSaleRequest;
import com.thors.module.sales.dto.DraftHoldResponse;
import com.thors.module.sales.dto.HoldDraftRequest;
import com.thors.module.sales.dto.InStoreSaleDetailResponse;
import com.thors.module.sales.dto.InStoreSalePageResponse;
import com.thors.module.sales.dto.PaymentSummary;
import com.thors.module.sales.dto.SellerOption;
import com.thors.module.sales.dto.VariantSale;
import com.thors.module.sales.entity.SaleVariant;
import com.thors.module.sales.repository.InStoreSalesRepository;
import com.thors.module.warehouse.repository.WarehouseStore;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.function.BiFunction;

@Service
public class InStoreSalesService {

    private final InStoreSalesRepository repository;
    private final InStoreSaleValidator validator;
    private final PricingService pricing;
    private final InStoreSaleCompleter completer;
    private final PayOSService payOS;
    private final WarehouseStore warehouse;

    public InStoreSalesService(InStoreSalesRepository repository, InStoreSaleValidator validator, PricingService pricing,
                               InStoreSaleCompleter completer, PayOSService payOS, WarehouseStore warehouse) {
        this.repository = repository;
        this.validator = validator;
        this.pricing = pricing;
        this.completer = completer;
        this.payOS = payOS;
        this.warehouse = warehouse;
    }

    // ---- Giữ hàng cho hóa đơn chờ ----

    // Đặt giỏ hàng của hóa đơn chờ draftKey = items và giữ đúng số đó (reserved_quantity), để kênh khác không bán
    // phần này. Chỉ kiểm tra tồn khi tăng số lượng; không đủ hàng thì báo lỗi và giữ nguyên như trước.
    // READ_COMMITTED: số hàng đang giữ cho đơn khác luôn đọc bản mới nhất sau khi khóa biến thể
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public DraftHoldResponse holdDraft(Account seller, String draftKey, HoldDraftRequest request) {
        String key = validator.draftKey(draftKey);
        if (key == null) {
            throw new ApiException(400, "INVALID_SALE", "Mã hóa đơn chờ không hợp lệ. Vui lòng tải lại trang.");
        }
        Map<Integer, Integer> quantities = validator.heldQuantities(request == null ? null : request.items());

        warehouse.lock();
        Optional<InStoreSalesRepository.Draft> draft = ownDraft(seller, key);
        Map<Integer, Integer> own = draft.map(d -> repository.findHeldLines(d.orderId())).orElse(Map.of());
        if (quantities.isEmpty()) {
            draft.ifPresent(d -> repository.deleteDraft(d.orderId()));
            return new DraftHoldResponse(List.of());
        }

        Map<Integer, SaleVariant> variants = lockVariants(quantities.keySet(), own);
        BiFunction<Integer, BigDecimal, SalePrice> quoter = draftQuoter();
        List<SaleLine> lines = new ArrayList<>();
        List<DraftHoldResponse.Line> held = new ArrayList<>();
        for (var entry : quantities.entrySet()) {
            SaleVariant variant = variants.get(entry.getKey());
            validator.holdable(variant, entry.getValue(), own.getOrDefault(entry.getKey(), 0));
            lines.add(new SaleLine(variant, entry.getValue(), quoter.apply(variant.productId(), variant.price())));
            held.add(new DraftHoldResponse.Line(entry.getKey(), entry.getValue(), Math.max(entry.getValue(), variant.available())));
        }

        LocalDateTime now = LocalDateTime.now();
        int orderId = draft.map(InStoreSalesRepository.Draft::orderId).orElseGet(() ->
                SaleNumbers.insertWithUniqueNumber("POS", number -> repository.insertDraft(number, seller.id(), key, now)));
        repository.deleteItems(orderId);
        for (SaleLine line : lines) {
            repository.insertItem(orderId, line.variant(), line.quantity(), line.price());
        }
        repository.touchDraft(orderId, lines.stream().map(SaleLine::total).reduce(BigDecimal.ZERO, BigDecimal::add), now);
        return new DraftHoldResponse(held);
    }

    // Đóng tab / hủy hóa đơn chờ: nhả hết hàng đang giữ
    @Transactional
    public void releaseDraft(Account seller, String draftKey) {
        String key = validator.draftKey(draftKey);
        if (key == null) {
            return;
        }
        warehouse.lock();
        ownDraft(seller, key).ifPresent(d -> repository.deleteDraft(d.orderId()));
    }

    // Lưới an toàn: hóa đơn chờ không ai sửa trong staleBefore (trình duyệt bị xóa dữ liệu, máy hỏng...) thì nhả hàng
    @Transactional
    public int releaseStaleDrafts(LocalDateTime staleBefore) {
        warehouse.lock();
        List<Integer> stale = repository.lockStaleDrafts(staleBefore);
        stale.forEach(repository::deleteDraft);
        return stale.size();
    }

    // ---- Tạo hóa đơn ----

    // READ_COMMITTED: số hàng đang giữ cho đơn online luôn đọc bản mới nhất sau khi khóa biến thể
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public InStoreSaleDetailResponse createSale(Account seller, CreateInStoreSaleRequest request) {
        String requestId = validator.requestId(request.requestId());
        String draftKey = validator.draftKey(request.draftKey());
        Map<Integer, Integer> quantities = validator.quantities(request.items());

        warehouse.lock();
        String paymentMethod = validator.paymentMethod(request.paymentMethod());
        var existing = repository.findOrderIdByRequest(requestId);
        if (existing.isPresent()) {
            return previousSale(existing.get(), quantities, paymentMethod);
        }
        // Hàng hóa đơn chờ này đang giữ được tính là của chính nó; giữ chỗ chuyển sang hóa đơn thật trong cùng transaction
        Optional<InStoreSalesRepository.Draft> draft = draftKey == null ? Optional.empty() : ownDraft(seller, draftKey);
        Map<Integer, Integer> own = draft.map(d -> repository.findHeldLines(d.orderId())).orElse(Map.of());
        Map<Integer, SaleVariant> variants = lockVariants(quantities.keySet(), own);

        BiFunction<Integer, BigDecimal, SalePrice> quoter = pricing.quoter();
        List<SaleLine> lines = new ArrayList<>();
        for (var entry : quantities.entrySet()) {
            SaleVariant variant = variants.get(entry.getKey());
            validator.sellable(variant, entry.getValue());
            lines.add(new SaleLine(variant, entry.getValue(), quoter.apply(variant.productId(), variant.price())));
        }
        BigDecimal subtotal = lines.stream().map(SaleLine::total).reduce(BigDecimal.ZERO, BigDecimal::add);
        validator.samePrice(request.expectedSubtotal(), subtotal);

        BigDecimal discount = validator.discount(request.discountAmount(), subtotal, seller);
        BigDecimal total = subtotal.subtract(discount);
        validator.transferAmount(paymentMethod, total);

        draft.ifPresent(d -> repository.deleteDraft(d.orderId()));
        int orderId = SaleNumbers.insertWithUniqueNumber("POS", number ->
                repository.insertOrder(number, seller.id(), paymentMethod, subtotal, discount, total, requestId, LocalDateTime.now()));
        for (SaleLine line : lines) {
            repository.insertItem(orderId, line.variant(), line.quantity(), line.price());
        }
        if ("CASH".equals(paymentMethod)) {
            completer.complete(orderId, paymentMethod);
        }
        return findSale(orderId);
    }

    // Hủy hóa đơn chờ chuyển khoản. Kiểm tra là hóa đơn tại quầy trước khi gọi PayOS;
    // hóa đơn đã thanh toán hoặc đã hủy (bấm hủy lại) thì trả về nguyên trạng.
    // draftKey: tab vẫn mở để sửa / thanh toán lại, nên hàng chuyển sang giữ cho hóa đơn chờ đó ngay
    // (cùng transaction, kênh khác không chen vào mua được)
    @Transactional
    public InStoreSaleDetailResponse cancel(Account seller, int orderId) {
        return cancel(seller, orderId, null);
    }

    @Transactional
    public InStoreSaleDetailResponse cancel(Account seller, int orderId, String draftKey) {
        String key = validator.draftKey(draftKey);
        InStoreSaleDetailResponse sale = findSale(orderId);
        if (!"AWAITING_PAYMENT".equals(sale.orderStatus()) || repository.isDraft(orderId)) {
            return sale;
        }
        if (!payOS.cancelPaymentLink(seller, orderId) && completer.lockIfAwaiting(orderId)) {
            repository.failPendingPayments(orderId, "Người bán hủy hóa đơn");
            List<InStoreSalesRepository.OrderLine> lines = repository.findOrderLines(orderId);
            repository.releaseItems(orderId);
            repository.markCancelled(orderId, "Người bán hủy hóa đơn", LocalDateTime.now());
            if (key != null) {
                rehold(seller, key, lines);
            }
        }
        return findSale(orderId);
    }

    // ---- Lịch sử, chi tiết, giá ----

    @Transactional(readOnly = true)
    public InStoreSalePageResponse listSales(String q, LocalDate fromDate, LocalDate toDate, Integer sellerId,
                                             String paymentMethod, int page, int size) {
        validator.dateRange(fromDate, toDate);
        int safePage = Math.max(page, 0);
        int safeSize = Math.min(Math.max(size, 1), 50);
        var filter = new InStoreSalesRepository.Filter(
                q == null || q.isBlank() ? null : q.trim(),
                fromDate, toDate,
                sellerId != null && sellerId > 0 ? sellerId : null,
                paymentMethod == null || paymentMethod.isBlank() ? null : validator.paymentMethod(paymentMethod));
        long total = repository.countSales(filter);
        return new InStoreSalePageResponse(repository.findSales(filter, safeSize, (long) safePage * safeSize),
                total, (int) Math.ceil((double) total / safeSize));
    }

    @Transactional(readOnly = true)
    public InStoreSaleDetailResponse getSaleDetail(int orderId) {
        return findSale(orderId);
    }

    // Biểu đồ tiền mặt / chuyển khoản ở bảng điều khiển: cùng khoảng ngày với bảng điều khiển (mặc định hôm nay).
    // Owner xem cả cửa hàng, Family Member chỉ xem đơn do mình bán (như bảng điều khiển)
    @Transactional(readOnly = true)
    public PaymentSummary paymentSummary(Account viewer, LocalDate fromDate, LocalDate toDate) {
        LocalDate to = toDate != null ? toDate : LocalDate.now();
        LocalDate from = fromDate != null ? fromDate : to;
        validator.dateRange(from, to);
        Integer sellerId = "OWNER".equals(viewer.role()) ? null : viewer.id();
        return repository.paymentSummary(from.atStartOfDay(), to.plusDays(1).atStartOfDay(), sellerId);
    }

    public List<SellerOption> listSellers() {
        return repository.findSellers();
    }

    // Giá sau khuyến mãi và số còn bán được (đã trừ hàng giữ cho đơn khác) của từng biến thể
    public Map<Integer, VariantSale> variantSales(int productId) {
        BiFunction<Integer, BigDecimal, SalePrice> quoter = pricing.quoter();
        Map<Integer, VariantSale> result = new LinkedHashMap<>();
        repository.findVariantStocks(productId).forEach((detailId, v) ->
                result.put(detailId, new VariantSale(quoter.apply(productId, v.price()).price(),
                        Math.max(0, v.available() - warehouse.units().openDefects(detailId)))));
        return result;
    }

    // ---- Tiện ích ----

    // Hóa đơn chờ của chính người bán này (mỗi người bán có các tab riêng trên trình duyệt)
    private Optional<InStoreSalesRepository.Draft> ownDraft(Account seller, String draftKey) {
        Optional<InStoreSalesRepository.Draft> draft = repository.lockDraft(draftKey);
        if (draft.isPresent() && draft.get().sellerId() != seller.id()) {
            throw new ApiException(403, "FORBIDDEN", "Hóa đơn chờ này thuộc người bán khác.");
        }
        return draft;
    }

    // Khóa biến thể theo thứ tự ID (không deadlock), trừ hàng lỗi; own: phần chính hóa đơn này đang giữ
    private Map<Integer, SaleVariant> lockVariants(Iterable<Integer> detailIds, Map<Integer, Integer> own) {
        Map<Integer, SaleVariant> variants = new LinkedHashMap<>();
        for (int detailId : detailIds) {
            SaleVariant variant = repository.lockVariant(detailId).orElseThrow(() -> new ApiException(400, "INVALID_SALE",
                    "Có sản phẩm trong hóa đơn không còn tồn tại. Vui lòng xóa sản phẩm đó và thêm lại."));
            variants.put(detailId, variant.withDefective(warehouse.units().openDefects(detailId))
                    .releasing(own.getOrDefault(detailId, 0)));
        }
        return variants;
    }

    // Giá tạm cho dòng hóa đơn chờ: không gắn promotion_id (chưa bán, báo cáo / khóa sửa khuyến mãi không tính);
    // giá thật được tính lại lúc thanh toán
    private BiFunction<Integer, BigDecimal, SalePrice> draftQuoter() {
        BiFunction<Integer, BigDecimal, SalePrice> quoter = pricing.quoter();
        return (productId, price) -> {
            SalePrice quote = quoter.apply(productId, price);
            return new SalePrice(quote.originalPrice(), quote.price(), null);
        };
    }

    // Giữ lại đúng các dòng vừa nhả của hóa đơn chuyển khoản bị hủy cho hóa đơn chờ draftKey.
    // Không kiểm tra tồn: chính số hàng này vừa được nhả trong cùng transaction
    private void rehold(Account seller, String draftKey, List<InStoreSalesRepository.OrderLine> lines) {
        Map<Integer, Integer> quantities = new TreeMap<>();
        lines.forEach(line -> quantities.merge(line.detailId(), line.quantity(), Integer::sum));
        ownDraft(seller, draftKey).ifPresent(d -> repository.deleteDraft(d.orderId()));
        Map<Integer, SaleVariant> variants = lockVariants(quantities.keySet(), Map.of());
        BiFunction<Integer, BigDecimal, SalePrice> quoter = draftQuoter();
        LocalDateTime now = LocalDateTime.now();
        int orderId = SaleNumbers.insertWithUniqueNumber("POS", number -> repository.insertDraft(number, seller.id(), draftKey, now));
        BigDecimal subtotal = BigDecimal.ZERO;
        for (var entry : quantities.entrySet()) {
            SaleVariant variant = variants.get(entry.getKey());
            SaleLine line = new SaleLine(variant, entry.getValue(), quoter.apply(variant.productId(), variant.price()));
            repository.insertItem(orderId, variant, line.quantity(), line.price());
            subtotal = subtotal.add(line.total());
        }
        repository.touchDraft(orderId, subtotal, now);
    }

    // Gửi lại cùng requestId (bấm lại sau khi mất kết nối): đúng hóa đơn cũ thì trả về hóa đơn đó,
    // giỏ hàng hoặc cách thanh toán đã khác thì báo để người bán kiểm tra lịch sử, tránh mất món vừa thêm
    private InStoreSaleDetailResponse previousSale(int orderId, Map<Integer, Integer> quantities, String paymentMethod) {
        InStoreSaleDetailResponse sale = findSale(orderId);
        Map<Integer, Integer> saved = new HashMap<>();
        repository.findOrderLines(orderId).forEach(line -> saved.put(line.detailId(), line.quantity()));
        if (!saved.equals(quantities) || !paymentMethod.equals(sale.paymentMethod())) {
            throw new ApiException(409, "SALE_ALREADY_CREATED", "Hóa đơn " + sale.orderNumber()
                    + " đã được tạo từ lần bấm trước. Vui lòng kiểm tra lịch sử bán hàng.");
        }
        return sale;
    }

    private InStoreSaleDetailResponse findSale(int orderId) {
        return repository.findSale(orderId)
                .orElseThrow(() -> new ApiException(404, "NOT_FOUND", "Không tìm thấy hóa đơn bán hàng tại quầy."));
    }

    // Một dòng hóa đơn: price gồm giá gốc, giá sau khuyến mãi và khuyến mãi đã áp dụng
    private record SaleLine(SaleVariant variant, int quantity, SalePrice price) {
        BigDecimal total() {
            return price.price().multiply(BigDecimal.valueOf(quantity));
        }
    }
}
