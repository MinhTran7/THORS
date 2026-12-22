package com.thors.module.sales.controller;

import com.thors.module.promotion.dto.SalePrice;
import com.thors.module.sales.dto.CancelTransferRequest;
import com.thors.module.sales.dto.CreateInStoreSaleRequest;
import com.thors.module.sales.dto.HoldDraftRequest;
import com.thors.module.sales.dto.HoldDraftResponse;
import com.thors.module.sales.dto.InStoreSaleDetailResponse;
import com.thors.module.sales.dto.InStoreSalePageResponse;
import com.thors.module.sales.dto.PaymentSummary;
import com.thors.module.sales.dto.SellerOption;
import com.thors.module.sales.dto.VariantBarcode;
import com.thors.module.sales.dto.VariantSale;
import com.thors.module.sales.service.InStoreSalesService;
import com.thors.security.SessionAccess;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/sales/in-store")
public class InStoreSalesController {

    private final InStoreSalesService service;
    private final SessionAccess sessions;

    public InStoreSalesController(InStoreSalesService service, SessionAccess sessions) {
        this.service = service;
        this.sessions = sessions;
    }

    // Bấm thanh toán: tạo hóa đơn bán tại quầy
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public InStoreSaleDetailResponse create(@RequestBody CreateInStoreSaleRequest request) {
        return service.createSale(sessions.current(), request);
    }

    // Hủy đơn đang chờ chuyển khoản
    @PostMapping("/{orderId}/cancel")
    public InStoreSaleDetailResponse cancel(@PathVariable int orderId, @RequestBody(required = false) CancelTransferRequest request) {
        return service.cancel(sessions.current(), orderId, request == null ? null : request.draftKey());
    }

    // Giả lập khách đã chuyển khoản thành công (dùng để chạy thử, không cần chuyển tiền thật)
    @PostMapping("/{orderId}/simulate-paid")
    public InStoreSaleDetailResponse simulatePaid(@PathVariable int orderId) {
        return service.simulateTransferPaid(sessions.current(), orderId);
    }

    // Gia hạn giữ hàng cho đơn chờ chuyển khoản
    @PutMapping("/{orderId}/hold")
    public InStoreSaleDetailResponse keepTransfer(@PathVariable int orderId) {
        return service.keepTransfer(orderId);
    }

    // Giữ hàng cho giỏ đang soạn của một tab
    @PutMapping("/drafts/{draftKey}")
    public HoldDraftResponse holdDraft(@PathVariable String draftKey, @RequestBody HoldDraftRequest request) {
        return service.holdDraft(sessions.current(), draftKey, request);
    }

    // Bỏ giỏ đang soạn của một tab, trả hàng
    @DeleteMapping("/drafts/{draftKey}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void releaseDraft(@PathVariable String draftKey) {
        service.releaseDraft(sessions.current(), draftKey);
    }

    // Lịch sử hóa đơn đã thanh toán, có lọc và phân trang
    @GetMapping
    public InStoreSalePageResponse list(@RequestParam(required = false) String q,
                                        @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate fromDate,
                                        @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate toDate,
                                        @RequestParam(required = false) Integer sellerId,
                                        @RequestParam(required = false) String paymentMethod,
                                        @RequestParam(defaultValue = "0") int page,
                                        @RequestParam(defaultValue = "10") int size) {
        return service.listSales(q, fromDate, toDate, sellerId, paymentMethod, page, size);
    }

    // Chi tiết một hóa đơn
    @GetMapping("/{orderId}")
    public InStoreSaleDetailResponse detail(@PathVariable int orderId) {
        return service.getSale(orderId);
    }

    // Tổng tiền mặt / chuyển khoản theo khoảng ngày
    @GetMapping("/payment-summary")
    public PaymentSummary paymentSummary(@RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
                                         @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
        return service.paymentSummary(sessions.current(), from, to);
    }

    // Danh sách người bán cho bộ lọc
    @GetMapping("/sellers")
    public List<SellerOption> sellers() {
        return service.listSellers();
    }

    // Danh sách mã vạch cho ô tìm kiếm
    @GetMapping("/barcodes")
    public List<VariantBarcode> barcodes() {
        return service.listBarcodes();
    }

    // Giá gốc và giá sau khuyến mãi của mọi biến thể
    @GetMapping("/prices")
    public Map<Integer, SalePrice> salePrices() {
        return service.salePrices();
    }

    // Số còn bán được của các biến thể đang trong giỏ: ?ids=1,2,3 -> { mã biến thể: số còn bán được }
    @GetMapping("/available")
    public Map<Integer, Integer> available(@RequestParam(required = false) List<Integer> ids) {
        return service.availableOf(ids);
    }

    // Giá bán hiện tại và số còn bán được của các biến thể một sản phẩm
    @GetMapping("/prices/{productId}")
    public Map<Integer, VariantSale> variantSales(@PathVariable int productId) {
        return service.variantSales(productId);
    }
}
