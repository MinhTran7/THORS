package com.thors.module.promotion.service;

import com.thors.common.ApiException;
import com.thors.module.promotion.dto.ProductCost;
import com.thors.module.promotion.dto.ProductDiscountReport;
import com.thors.module.promotion.dto.PromotionOrderDetail;
import com.thors.module.promotion.dto.VoucherReport;
import com.thors.module.promotion.entity.Promotion;
import com.thors.module.promotion.repository.PromotionReportRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.List;
import java.util.Set;

@Service
public class PromotionReportService {

    private static final Set<String> CHANNELS = Set.of("Online", "In-Store", "Facebook");
    private static final Set<String> NOT_COUNTED = Set.of("CANCELLED", "REJECTED", "EXPIRED");

    private final PromotionService promotions;
    private final PromotionReportRepository repository;

    public PromotionReportService(PromotionService promotions, PromotionReportRepository repository) {
        this.promotions = promotions;
        this.repository = repository;
    }

    @Transactional(readOnly = true)
    // Báo cáo mã giảm giá: các đơn đã dùng mã, tổng tiền giảm và doanh thu
    public VoucherReport getOrders(int id) {
        Promotion p = promotions.find(id);
        if (!p.isOrderVoucher()) {
            throw PromotionService.badRequest("PROMOTION_KIND_INVALID", "Khuyến mãi sản phẩm xem ở báo cáo hiệu quả khuyến mãi.");
        }
        List<VoucherReport.Order> orders = repository.findOrders(id);
        List<VoucherReport.Order> counted = orders.stream().filter(o -> !NOT_COUNTED.contains(o.orderStatus())).toList();
        return new VoucherReport(counted.size(), sum(counted.stream().map(VoucherReport.Order::discountAmount).toList()),
                sum(counted.stream().map(VoucherReport.Order::totalAmount).toList()), p.remaining(), orders);
    }

    @Transactional(readOnly = true)
    // Báo cáo giảm giá sản phẩm: các đơn có sản phẩm được giảm, lọc theo kênh bán
    public ProductDiscountReport getSales(int id, String channel) {
        if (promotions.find(id).isOrderVoucher()) {
            throw PromotionService.badRequest("PROMOTION_KIND_INVALID", "Mã giảm giá online xem ở danh sách đơn đã dùng mã.");
        }
        if (channel != null && !CHANNELS.contains(channel)) {
            throw PromotionService.badRequest("PROMOTION_CHANNEL_INVALID", "Kênh bán chỉ được là Online, In-Store hoặc Facebook.");
        }
        List<ProductDiscountReport.Order> orders = repository.findSaleOrders(id, channel);
        return new ProductDiscountReport(orders.size(), orders.stream().mapToInt(ProductDiscountReport.Order::quantity).sum(),
                sum(orders.stream().map(ProductDiscountReport.Order::discountAmount).toList()),
                sum(orders.stream().map(ProductDiscountReport.Order::revenue).toList()), orders);
    }

    @Transactional(readOnly = true)
    // Chi tiết một đơn trong báo cáo khuyến mãi
    public PromotionOrderDetail getOrderDetail(int id, int orderId) {
        promotions.find(id);
        return repository.findOrderDetail(id, orderId)
                .orElseThrow(() -> new ApiException(404, "PROMOTION_ORDER_NOT_FOUND", "Không tìm thấy đơn dùng khuyến mãi này."));
    }

    @Transactional(readOnly = true)
    // Giá nhập các sản phẩm (để cảnh báo giá sau giảm thấp hơn giá nhập)
    public List<ProductCost> getProductCosts() {
        return repository.findProductCosts();
    }

    // Cộng tổng một danh sách số tiền
    private static BigDecimal sum(List<BigDecimal> values) {
        return values.stream().reduce(BigDecimal.ZERO, BigDecimal::add);
    }
}
