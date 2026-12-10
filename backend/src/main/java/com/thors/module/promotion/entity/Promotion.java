package com.thors.module.promotion.entity;

import jakarta.persistence.*;
import org.hibernate.annotations.DynamicInsert;
import org.hibernate.annotations.Fetch;
import org.hibernate.annotations.FetchMode;
import org.hibernate.annotations.Formula;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

@Entity
@Table(name = "promotion")
@DynamicInsert
public class Promotion {
    public static final String PRODUCT_DISCOUNT = "PRODUCT_DISCOUNT";
    public static final String ORDER_VOUCHER = "ORDER_VOUCHER";
    public static final String SCOPE_PRODUCT = "PRODUCT";
    public static final String SCOPE_ORDER = "ORDER";
    public static final String ACTIVE = "ACTIVE";
    public static final String INACTIVE = "INACTIVE";

    public enum Schedule { UPCOMING, ONGOING, ENDED }

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "promotion_id")
    private Integer promotionId;

    @Column(name = "name", nullable = false)
    private String name;

    @Column(name = "description")
    private String description;

    @Column(name = "discount_type", nullable = false)
    private String discountType;

    @Column(name = "discount_value", nullable = false)
    private BigDecimal discountValue;

    @Column(name = "min_order_value", nullable = false)
    private BigDecimal minOrderValue;

    @Column(name = "max_discount_amount")
    private BigDecimal maxDiscountAmount;

    @Column(name = "usage_limit")
    private Integer usageLimit;

    @Column(name = "apply_scope", nullable = false)
    private String applyScope;

    @Column(name = "start_date", nullable = false)
    private LocalDateTime startDate;

    @Column(name = "end_date", nullable = false)
    private LocalDateTime endDate;

    @Column(name = "status", nullable = false)
    private String status;

    @Column(name = "created_by", nullable = false, updatable = false)
    private Integer createdBy;

    @Formula("(SELECT COUNT(*) FROM orders o WHERE o.promotion_id = promotion_id"
            + " AND o.order_status NOT IN ('CANCELLED', 'REJECTED', 'EXPIRED'))")
    private int usedCount;

    @ElementCollection(fetch = FetchType.EAGER)
    @Fetch(FetchMode.SUBSELECT)
    @CollectionTable(name = "promotion_product", joinColumns = @JoinColumn(name = "promotion_id"))
    @Column(name = "product_id")
    @OrderBy
    private List<Integer> productIds = new ArrayList<>();

    protected Promotion() {
    }

    // Tạo khuyến mãi; loại mã giảm giá thì áp cho cả đơn, còn lại áp cho sản phẩm
    public Promotion(Integer promotionId, String type, String name, String description, String discountType,
                     BigDecimal discountValue, BigDecimal minOrderValue, BigDecimal maxDiscountAmount, Integer usageLimit,
                     Integer usedCount, List<Integer> productIds, LocalDateTime startDate,
                     LocalDateTime endDate, String status) {
        this.promotionId = promotionId;
        this.applyScope = ORDER_VOUCHER.equals(type) ? SCOPE_ORDER : SCOPE_PRODUCT;
        this.name = name;
        this.description = description;
        this.discountType = discountType;
        this.discountValue = discountValue;
        this.minOrderValue = minOrderValue;
        this.maxDiscountAmount = maxDiscountAmount;
        this.usageLimit = usageLimit;
        this.usedCount = usedCount == null ? 0 : usedCount;
        this.productIds = new ArrayList<>(productIds == null ? List.of() : productIds);
        this.startDate = startDate;
        this.endDate = endDate;
        this.status = status;
    }

    // Các hàm đọc thông tin khuyến mãi
    public Integer promotionId() {
        return promotionId;
    }

    public String type() {
        return isOrderVoucher() ? ORDER_VOUCHER : PRODUCT_DISCOUNT;
    }

    public String name() {
        return name;
    }

    public String description() {
        return description;
    }

    public String discountType() {
        return discountType;
    }

    public BigDecimal discountValue() {
        return discountValue;
    }

    public BigDecimal minOrderValue() {
        return minOrderValue;
    }

    public BigDecimal maxDiscountAmount() {
        return maxDiscountAmount;
    }

    public Integer usageLimit() {
        return usageLimit;
    }

    public int usedCount() {
        return usedCount;
    }

    public String applyScope() {
        return applyScope;
    }

    public List<Integer> productIds() {
        return List.copyOf(productIds);
    }

    public LocalDateTime startDate() {
        return startDate;
    }

    public LocalDateTime endDate() {
        return endDate;
    }

    public String status() {
        return status;
    }

    // Người tạo
    public void setCreatedBy(int userId) {
        this.createdBy = userId;
    }

    // Bật / tắt
    public void setStatus(String status) {
        this.status = status;
    }

    // Sửa toàn bộ nội dung theo bản đã kiểm tra
    public void edit(Promotion draft) {
        name = draft.name;
        description = draft.description;
        discountType = draft.discountType;
        discountValue = draft.discountValue;
        minOrderValue = draft.minOrderValue;
        maxDiscountAmount = draft.maxDiscountAmount;
        usageLimit = draft.usageLimit;
        startDate = draft.startDate;
        endDate = draft.endDate;
        productIds.clear();
        productIds.addAll(draft.productIds);
    }

    // Gia hạn và đổi lượt dùng khi đang chạy
    public void adjust(LocalDateTime endDate, Integer usageLimit) {
        this.endDate = endDate;
        this.usageLimit = usageLimit;
    }

    // Đặt lại thời gian kết thúc (kết thúc sớm)
    public void endAt(LocalDateTime endDate) {
        this.endDate = endDate;
    }

    // Có phải mã giảm giá cho đơn hàng không
    public boolean isOrderVoucher() {
        return SCOPE_ORDER.equals(applyScope);
    }

    // Đang bật không
    public boolean isActive() {
        return ACTIVE.equals(status);
    }

    // Đã hết lượt dùng chưa
    public boolean isExhausted() {
        return usageLimit != null && usedCount >= usageLimit;
    }

    // Số lượt còn lại (không giới hạn thì null)
    public Integer remaining() {
        return usageLimit == null ? null : Math.max(0, usageLimit - usedCount);
    }

    // Sắp diễn ra / đang diễn ra / đã kết thúc tại thời điểm now
    public Schedule schedule(LocalDateTime now) {
        if (now.isBefore(startDate)) return Schedule.UPCOMING;
        if (!now.isBefore(endDate)) return Schedule.ENDED;
        return Schedule.ONGOING;
    }

    // Các thao tác được phép tại thời điểm now
    public boolean canEdit(LocalDateTime now) {
        return schedule(now) == Schedule.UPCOMING;
    }

    public boolean canAdjust(LocalDateTime now) {
        return schedule(now) == Schedule.ONGOING;
    }

    public boolean canEnable(LocalDateTime now) {
        return !isActive() && schedule(now) != Schedule.ENDED;
    }

    public boolean canDisable(LocalDateTime now) {
        return isActive() && schedule(now) == Schedule.UPCOMING;
    }

    public boolean canEndEarly(LocalDateTime now) {
        return isActive() && schedule(now) == Schedule.ONGOING;
    }

    public boolean canDelete(LocalDateTime now) {
        return schedule(now) == Schedule.UPCOMING;
    }

    // Số tiền giảm cho một khoản tiền, không vượt mức giảm tối đa
    public BigDecimal discountOf(BigDecimal amount) {
        BigDecimal discount = discountOf(amount, discountType, discountValue);
        return maxDiscountAmount == null ? discount : discount.min(maxDiscountAmount);
    }

    // Giá sau giảm
    public BigDecimal priceAfter(BigDecimal price) {
        return price.subtract(discountOf(price));
    }

    // Số tiền giảm theo % hoặc số tiền cố định, không vượt số tiền gốc
    public static BigDecimal discountOf(BigDecimal amount, String type, BigDecimal value) {
        BigDecimal discount = "PERCENT".equals(type)
                ? amount.multiply(value).divide(BigDecimal.valueOf(100), 0, RoundingMode.HALF_UP)
                : value;
        return discount.min(amount);
    }
}
