package com.thors.module.promotion.service;

import com.thors.module.promotion.dto.SalePrice;
import com.thors.module.promotion.entity.Promotion;
import com.thors.module.promotion.repository.PromotionRepository;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.function.BiFunction;

@Service
public class PricingService {

    private final PromotionRepository repository;

    public PricingService(PromotionRepository repository) {
        this.repository = repository;
    }

    // Giá bán của một sản phẩm sau khi áp khuyến mãi đang chạy
    public SalePrice quote(int productId, BigDecimal price) {
        return priced(repository.findRunningProductPromotion(productId, ShopTime.now()), price);
    }

    // Chỉ lấy giá sau giảm
    public BigDecimal salePrice(int productId, BigDecimal price) {
        return quote(productId, price).price();
    }

    // Tính giá cho nhiều sản phẩm: đọc khuyến mãi đang chạy một lần rồi dùng lại
    public BiFunction<Integer, BigDecimal, SalePrice> quoter() {
        List<Promotion> running = repository.findRunningProductPromotions(ShopTime.now());
        return (productId, price) -> priced(running.stream()
                .filter(p -> p.productIds().contains(productId))
                .findFirst(), price);
    }

    // Áp một khuyến mãi (nếu có) vào giá gốc
    private static SalePrice priced(Optional<Promotion> promotion, BigDecimal price) {
        return promotion
                .map(p -> new SalePrice(price, p.priceAfter(price), p.promotionId()))
                .orElseGet(() -> new SalePrice(price, price, null));
    }
}
