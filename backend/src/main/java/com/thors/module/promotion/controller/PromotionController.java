package com.thors.module.promotion.controller;

import com.thors.module.promotion.dto.PromotionAdjustRequest;
import com.thors.module.promotion.dto.ProductCost;
import com.thors.module.promotion.dto.PromotionOrderDetail;
import com.thors.module.promotion.dto.VoucherReport;
import com.thors.module.promotion.dto.PromotionRequest;
import com.thors.module.promotion.dto.ProductDiscountReport;
import com.thors.module.promotion.dto.PromotionStatusRequest;
import com.thors.module.promotion.dto.PromotionView;
import com.thors.module.promotion.service.PromotionReportService;
import com.thors.module.promotion.service.PromotionService;
import com.thors.security.SessionAccess;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import java.util.List;

@RestController
@RequestMapping("/api/promotions")
public class PromotionController {

    private final PromotionService service;
    private final PromotionReportService reports;
    private final SessionAccess sessions;

    public PromotionController(PromotionService service, PromotionReportService reports, SessionAccess sessions) {
        this.service = service;
        this.reports = reports;
        this.sessions = sessions;
    }

    // Danh sách khuyến mãi
    @GetMapping
    public List<PromotionView> list() {
        return service.list(sessions.current());
    }

    // Giá nhập các sản phẩm
    @GetMapping("/product-costs")
    public List<ProductCost> productCosts() {
        return reports.getProductCosts();
    }

    // Chi tiết một khuyến mãi
    @GetMapping("/{promotionId}")
    public PromotionView detail(@PathVariable int promotionId) {
        return service.detail(promotionId);
    }

    // Báo cáo các đơn đã dùng mã giảm giá
    @GetMapping("/{promotionId}/orders")
    public VoucherReport orders(@PathVariable int promotionId) {
        return reports.getOrders(promotionId);
    }

    // Chi tiết một đơn trong báo cáo
    @GetMapping("/{promotionId}/orders/{orderId}")
    public PromotionOrderDetail orderDetail(@PathVariable int promotionId, @PathVariable int orderId) {
        return reports.getOrderDetail(promotionId, orderId);
    }

    // Báo cáo hiệu quả giảm giá sản phẩm
    @GetMapping("/{promotionId}/sales")
    public ProductDiscountReport sales(@PathVariable int promotionId, @RequestParam(required = false) String channel) {
        return reports.getSales(promotionId, channel);
    }

    // Tạo khuyến mãi
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public void create(@RequestBody PromotionRequest request) {
        service.create(sessions.current(), request);
    }

    // Sửa khuyến mãi chưa bắt đầu
    @PutMapping("/{promotionId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void update(@PathVariable int promotionId, @RequestBody PromotionRequest request) {
        service.update(promotionId, request);
    }

    // Gia hạn / tăng lượt dùng khuyến mãi đang chạy
    @PatchMapping("/{promotionId}/adjust")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void adjust(@PathVariable int promotionId, @RequestBody PromotionAdjustRequest request) {
        service.adjust(promotionId, request);
    }

    // Bật / tắt khuyến mãi
    @PatchMapping("/{promotionId}/status")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void changeStatus(@PathVariable int promotionId, @RequestBody PromotionStatusRequest request) {
        service.changeStatus(promotionId, request.status());
    }

    // Kết thúc sớm
    @PostMapping("/{promotionId}/end")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void endEarly(@PathVariable int promotionId) {
        service.endEarly(promotionId);
    }

    // Xóa khuyến mãi
    @DeleteMapping("/{promotionId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable int promotionId) {
        service.delete(promotionId);
    }
}
