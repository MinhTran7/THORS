package com.thors.module.promotion.service;

import com.thors.common.ApiException;
import com.thors.module.account.entity.Account;
import com.thors.module.promotion.dto.PromotionAdjustRequest;
import com.thors.module.promotion.dto.PromotionRequest;
import com.thors.module.promotion.dto.PromotionView;
import com.thors.module.promotion.dto.VoucherView;
import com.thors.module.promotion.entity.Promotion;
import com.thors.module.promotion.entity.Promotion.Schedule;
import com.thors.module.promotion.mapper.PromotionMapper;
import com.thors.module.promotion.repository.PromotionRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;

@Service
public class PromotionService {
    private static final BigDecimal ONE_HUNDRED = new BigDecimal("100");
    private static final BigDecimal MAX_AMOUNT = new BigDecimal("9999999999");
    private static final int NAME_MAX = 100;
    private static final int DESCRIPTION_MAX = 255;

    private final PromotionRepository repository;
    private final PromotionNotifier notifier;

    public PromotionService(PromotionRepository repository, PromotionNotifier notifier) {
        this.repository = repository;
        this.notifier = notifier;
    }

    @Transactional(readOnly = true)
    public List<PromotionView> list(Account actor) {
        LocalDateTime now = LocalDateTime.now();
        List<Promotion> promotions = "OWNER".equals(actor.role())
                ? repository.findAllByOrderByPromotionIdDesc()
                : availableVouchers(now, actor.id());
        return promotions.stream().map(p -> PromotionMapper.toView(p, now)).toList();
    }

    @Transactional(readOnly = true)
    public PromotionView detail(int id) {
        return PromotionMapper.toView(find(id), LocalDateTime.now());
    }

    @Transactional(readOnly = true)
    public List<VoucherView> getVouchers(Integer customerId) {
        return availableVouchers(LocalDateTime.now(), customerId).stream().map(PromotionMapper::toVoucher).toList();
    }

    @Transactional
    public void create(Account actor, PromotionRequest request) {
        Promotion promotion = PromotionMapper.toEntity(validate(request));
        if (!promotion.isOrderVoucher()) {
            checkOverlap(0, promotion.productIds(), promotion.startDate(), promotion.endDate());
        }
        promotion.setCreatedBy(actor.id());
        Promotion saved = repository.save(promotion);
        notifier.created(saved.promotionId(), saved);
    }

    @Transactional
    public void update(int id, PromotionRequest request) {
        Promotion existing = find(id);
        if (!existing.canEdit(LocalDateTime.now())) {
            throw badRequest("PROMOTION_STARTED", "Khuyến mãi đã bắt đầu nên không thể chỉnh sửa.");
        }
        Promotion changes = PromotionMapper.toEntity(validate(request));
        if (!changes.type().equals(existing.type())) {
            throw badRequest("PROMOTION_TYPE_LOCKED", "Không thể đổi loại khuyến mãi.");
        }
        if (!changes.isOrderVoucher() && existing.isActive()) {
            checkOverlap(id, changes.productIds(), changes.startDate(), changes.endDate());
        }
        existing.edit(changes);
    }

    @Transactional
    public void adjust(int id, PromotionAdjustRequest request) {
        if (!find(id).isOrderVoucher()) repository.lockForWrite();
        Promotion p = repository.lockById(id).orElseThrow(PromotionService::notFound);
        if (!p.canAdjust(LocalDateTime.now())) {
            throw badRequest("PROMOTION_NOT_RUNNING", "Chỉ sửa được thời gian và lượt dùng khi khuyến mãi đang diễn ra.");
        }
        LocalDateTime end = extendedEnd(p, request.endDate());
        Integer usageLimit = usageLimit(p, request.usageLimit());
        if (!p.isOrderVoucher() && p.isActive() && end.isAfter(p.endDate())) {
            checkOverlap(id, p.productIds(), p.startDate(), end);
        }
        p.adjust(end, usageLimit);
    }

    @Transactional
    public void changeStatus(int id, String status) {
        String next = status(status);
        Promotion p = find(id);
        LocalDateTime now = LocalDateTime.now();
        Schedule schedule = p.schedule(now);
        if (schedule == Schedule.ENDED) {
            throw badRequest("PROMOTION_ENDED", "Khuyến mãi đã kết thúc nên không thể bật hoặc tắt.");
        }
        if (Promotion.ACTIVE.equals(next)) {
            if (!p.canEnable(now)) return;
            if (!p.isOrderVoucher()) {
                checkOverlap(id, p.productIds(), p.startDate(), p.endDate());
            }
        } else if (!p.canDisable(now)) {
            if (schedule == Schedule.ONGOING && p.isActive()) {
                throw badRequest("PROMOTION_RUNNING", "Khuyến mãi đang diễn ra nên không thể tắt. Hãy dùng Kết thúc sớm.");
            }
            return;
        }
        p.setStatus(next);
    }

    @Transactional
    public void endEarly(int id) {
        Promotion p = find(id);
        LocalDateTime now = LocalDateTime.now().truncatedTo(ChronoUnit.SECONDS);
        if (!p.canEndEarly(now)) {
            throw badRequest("PROMOTION_NOT_RUNNING", "Chỉ kết thúc sớm được khuyến mãi đang diễn ra.");
        }
        p.endAt(now.isAfter(p.startDate()) ? now : p.startDate().plusSeconds(1));
    }

    @Transactional
    public void delete(int id) {
        Promotion p = find(id);
        if (!p.canDelete(LocalDateTime.now()) || repository.hasOrders(id)) {
            throw badRequest("PROMOTION_NOT_DELETABLE", "Chỉ xóa được khuyến mãi sắp diễn ra và chưa có đơn nào sử dụng.");
        }
        repository.delete(p);
    }

    Promotion find(int id) {
        return repository.findById(id).orElseThrow(PromotionService::notFound);
    }

    private void checkOverlap(int id, List<Integer> productIds, LocalDateTime start, LocalDateTime end) {
        repository.lockForWrite();
        repository.findOverlappingProductPromotion(id, productIds, start, end).ifPresent(other -> {
            throw badRequest("PROMOTION_PRODUCT_OVERLAP",
                    "Có sản phẩm đang thuộc khuyến mãi “" + other.name() + "” trong cùng thời gian.");
        });
    }

    private List<Promotion> availableVouchers(LocalDateTime now, Integer customerId) {
        Set<Integer> used = customerId == null ? Set.of() : new HashSet<>(repository.findUsedPromotionIds(customerId));
        return repository.findAvailableVouchers(now).stream()
                .filter(p -> !p.isExhausted() && !used.contains(p.promotionId()))
                .toList();
    }

    private PromotionRequest validate(PromotionRequest r) {
        String type = upper(r.type());
        if (!Promotion.PRODUCT_DISCOUNT.equals(type) && !Promotion.ORDER_VOUCHER.equals(type)) {
            throw badRequest("PROMOTION_KIND_INVALID", "Loại khuyến mãi không hợp lệ.");
        }
        boolean voucher = Promotion.ORDER_VOUCHER.equals(type);

        String name = r.name() == null ? "" : r.name().trim();
        if (name.isEmpty() || name.length() > NAME_MAX) {
            throw badRequest("PROMOTION_NAME_INVALID", "Tên khuyến mãi không được để trống và tối đa 100 ký tự.");
        }
        String description = r.description() == null || r.description().isBlank() ? null : r.description().trim();
        if (description != null && description.length() > DESCRIPTION_MAX) {
            throw badRequest("PROMOTION_DESCRIPTION_INVALID", "Mô tả tối đa 255 ký tự.");
        }

        String discountType = upper(r.discountType());
        boolean percent = "PERCENT".equals(discountType);
        BigDecimal value = r.discountValue();
        if (!percent && !"FIXED".equals(discountType)) {
            throw badRequest("PROMOTION_TYPE_INVALID", "Loại giảm giá không hợp lệ.");
        }
        if (value == null || value.signum() <= 0) {
            throw badRequest("PROMOTION_VALUE_INVALID", "Giá trị giảm giá phải lớn hơn 0.");
        }
        if (percent && (value.compareTo(ONE_HUNDRED) > 0 || value.stripTrailingZeros().scale() > 2)) {
            throw badRequest("PROMOTION_PERCENT_INVALID", "Phần trăm giảm tối đa 100% và tối đa 2 chữ số thập phân.");
        }
        if (!percent && !isAmount(value)) {
            throw badRequest("PROMOTION_FIXED_INVALID", "Số tiền giảm cố định phải là số nguyên VNĐ, tối đa 9.999.999.999.");
        }

        BigDecimal minimum = BigDecimal.ZERO;
        BigDecimal maxDiscount = null;
        Integer usageLimit = null;
        if (voucher) {
            minimum = r.minOrderValue();
            if (minimum == null || minimum.signum() <= 0 || !isAmount(minimum)) {
                throw badRequest("PROMOTION_MINIMUM_INVALID", "Giá trị đơn tối thiểu phải là số nguyên VNĐ từ 1 đến 9.999.999.999.");
            }
            if (!percent && value.compareTo(minimum) >= 0) {
                throw badRequest("PROMOTION_VALUE_INVALID", "Số tiền giảm phải nhỏ hơn giá trị đơn tối thiểu.");
            }
            if (percent && r.maxDiscountAmount() != null) {
                maxDiscount = r.maxDiscountAmount();
                if (maxDiscount.signum() <= 0 || !isAmount(maxDiscount)) {
                    throw badRequest("PROMOTION_MAX_DISCOUNT_INVALID", "Mức giảm tối đa phải là số nguyên VNĐ từ 1 đến 9.999.999.999.");
                }
            }
            usageLimit = r.usageLimit();
            if (usageLimit == null || usageLimit < 1) {
                throw badRequest("PROMOTION_USAGE_LIMIT_INVALID", "Vui lòng nhập giới hạn lượt dùng từ 1 trở lên.");
            }
        }

        LocalDateTime start = r.startDate();
        LocalDateTime end = r.endDate();
        LocalDateTime now = LocalDateTime.now();
        LocalDateTime opened = r.openedAt() == null ? now.minusMinutes(15) : r.openedAt();
        if (opened.isAfter(now.plusMinutes(5)) || opened.isBefore(now.minusDays(1))) {
            throw badRequest("PROMOTION_FORM_EXPIRED", "Form đã mở quá lâu hoặc giờ trên máy không đúng. Vui lòng tải lại trang rồi thử lại.");
        }
        if (start == null || end == null) {
            throw badRequest("PROMOTION_DATES_INVALID", "Vui lòng chọn thời gian bắt đầu và kết thúc.");
        }
        if (start.isBefore(opened)) {
            throw badRequest("PROMOTION_START_BEFORE_OPEN", "Bạn không thể đặt thời gian bắt đầu trước thời gian tạo mã.");
        }
        if (!end.isAfter(start)) {
            throw badRequest("PROMOTION_DATES_INVALID", "Thời gian kết thúc phải sau thời gian bắt đầu.");
        }
        if (!end.isAfter(now)) {
            throw badRequest("PROMOTION_DATES_INVALID", "Thời gian kết thúc đã qua, vui lòng chọn lại.");
        }

        List<Integer> productIds = voucher ? List.of() : products(r.productIds());
        return new PromotionRequest(type, name, description, discountType, value, minimum, maxDiscount, start, end,
                usageLimit, productIds, opened);
    }

    private List<Integer> products(List<Integer> ids) {
        if (ids == null || ids.isEmpty()) {
            throw badRequest("PROMOTION_PRODUCTS_REQUIRED", "Vui lòng chọn ít nhất một sản phẩm áp dụng.");
        }
        List<Integer> unique = ids.stream().filter(Objects::nonNull).distinct().toList();
        if (unique.size() != ids.size() || repository.countActiveProducts(unique) != unique.size()) {
            throw badRequest("PROMOTION_PRODUCTS_INVALID", "Danh sách sản phẩm không hợp lệ hoặc có sản phẩm không còn hoạt động.");
        }
        return unique;
    }

    private LocalDateTime extendedEnd(Promotion p, LocalDateTime requested) {
        LocalDateTime end = requested == null ? p.endDate() : requested;
        if (end.isBefore(p.endDate())) {
            throw badRequest("PROMOTION_END_INVALID", "Chỉ được gia hạn, thời gian kết thúc mới phải sau thời gian cũ.");
        }
        return end;
    }

    private Integer usageLimit(Promotion p, Integer requested) {
        if (!p.isOrderVoucher() || requested == null) return p.usageLimit();
        int used = repository.countUsage(p.promotionId());
        if (requested < Math.max(1, used)) {
            throw badRequest("PROMOTION_USAGE_LIMIT_INVALID",
                    "Giới hạn lượt dùng phải từ 1 trở lên và không nhỏ hơn số lượt đã dùng (" + used + ").");
        }
        return requested;
    }

    private static String status(String status) {
        String next = upper(status);
        if (!Promotion.ACTIVE.equals(next) && !Promotion.INACTIVE.equals(next)) {
            throw badRequest("PROMOTION_STATUS_INVALID", "Trạng thái chỉ được là ACTIVE hoặc INACTIVE.");
        }
        return next;
    }

    private static boolean isAmount(BigDecimal value) {
        return value.stripTrailingZeros().scale() <= 0 && value.compareTo(MAX_AMOUNT) <= 0;
    }

    private static String upper(String value) {
        return value == null ? "" : value.trim().toUpperCase(Locale.ROOT);
    }

    private static ApiException notFound() {
        return new ApiException(404, "PROMOTION_NOT_FOUND", "Không tìm thấy khuyến mãi.");
    }

    static ApiException badRequest(String code, String message) {
        return new ApiException(400, code, message);
    }
}
