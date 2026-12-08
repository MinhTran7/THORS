package com.thors.module.promotion.mapper;

import com.thors.module.promotion.dto.PromotionRequest;
import com.thors.module.promotion.dto.PromotionView;
import com.thors.module.promotion.dto.VoucherView;
import com.thors.module.promotion.entity.Promotion;

import java.time.LocalDateTime;

public final class PromotionMapper {
    private PromotionMapper() {
    }

    public static PromotionView toView(Promotion p, LocalDateTime now) {
        return new PromotionView(p.promotionId(), p.type(), p.name(), p.description(), p.discountType(),
                p.discountValue(), p.minOrderValue(), p.maxDiscountAmount(), p.usageLimit(), p.usedCount(),
                p.productIds(), p.startDate(), p.endDate(), p.status(), p.schedule(now).name(), p.canEdit(now),
                p.canAdjust(now), p.canEnable(now), p.canDisable(now), p.canEndEarly(now), p.canDelete(now));
    }

    public static Promotion toEntity(PromotionRequest r) {
        return new Promotion(null, r.type(), r.name(), r.description(), r.discountType(), r.discountValue(),
                r.minOrderValue(), r.maxDiscountAmount(), r.usageLimit(), 0, r.productIds(), r.startDate(),
                r.endDate(), Promotion.ACTIVE);
    }

    public static VoucherView toVoucher(Promotion p) {
        return new VoucherView(p.promotionId(), p.name(), p.description(), p.discountType(), p.discountValue(),
                p.minOrderValue(), p.maxDiscountAmount(), p.startDate(), p.endDate(), p.remaining());
    }
}
