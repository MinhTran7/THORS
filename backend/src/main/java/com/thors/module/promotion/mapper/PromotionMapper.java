package com.thors.module.promotion.mapper;

import com.thors.module.promotion.dto.PromotionRequest;
import com.thors.module.promotion.dto.PromotionView;
import com.thors.module.promotion.dto.VoucherView;
import com.thors.module.promotion.entity.Promotion;

import java.time.LocalDateTime;

public final class PromotionMapper {
    private PromotionMapper() {
    }

    // Entity -> dữ liệu trả về giao diện, kèm trạng thái và các thao tác được phép lúc này
    public static PromotionView toView(Promotion p, LocalDateTime now) {
        return new PromotionView(p.promotionId(), p.type(), p.name(), p.description(), p.discountType(),
                p.discountValue(), p.minOrderValue(), p.maxDiscountAmount(), p.usageLimit(), p.usedCount(),
                p.productIds(), p.startDate(), p.endDate(), p.status(), p.schedule(now).name(), p.canEdit(now),
                p.canAdjust(now), p.canEnable(now), p.canDisable(now), p.canEndEarly(now), p.canDelete(now));
    }

    // Tạo entity mới từ dữ liệu đã kiểm tra (mặc định đang bật)
    public static Promotion toEntity(PromotionRequest r) {
        return new Promotion(null, r.type(), r.name(), r.description(), r.discountType(), r.discountValue(),
                r.minOrderValue(), r.maxDiscountAmount(), r.usageLimit(), 0, r.productIds(), r.startDate(),
                r.endDate(), Promotion.ACTIVE);
    }

    // Entity -> mã giảm giá hiển thị cho khách
    public static VoucherView toVoucher(Promotion p) {
        return new VoucherView(p.promotionId(), p.name(), p.description(), p.discountType(), p.discountValue(),
                p.minOrderValue(), p.maxDiscountAmount(), p.startDate(), p.endDate(), p.remaining());
    }
}
