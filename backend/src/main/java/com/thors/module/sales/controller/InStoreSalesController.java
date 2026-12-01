package com.thors.module.sales.controller;

import com.thors.module.sales.dto.CreateInStoreSaleRequest;
import com.thors.module.sales.dto.DraftHoldResponse;
import com.thors.module.sales.dto.HoldDraftRequest;
import com.thors.module.sales.dto.InStoreSaleDetailResponse;
import com.thors.module.sales.dto.InStoreSalePageResponse;
import com.thors.module.sales.dto.PaymentSummary;
import com.thors.module.sales.dto.SellerOption;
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

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public InStoreSaleDetailResponse create(@RequestBody CreateInStoreSaleRequest request) {
        return service.createSale(sessions.current(), request);
    }

    // body { draftKey }: tab vẫn mở sau khi hủy nên hàng chuyển sang giữ cho hóa đơn chờ đó
    @PostMapping("/{orderId}/cancel")
    public InStoreSaleDetailResponse cancel(@PathVariable int orderId, @RequestBody(required = false) Map<String, String> body) {
        return service.cancel(sessions.current(), orderId, body == null ? null : body.get("draftKey"));
    }

    // Giỏ hàng hiện tại của hóa đơn chờ: giữ đúng số hàng này đến khi thanh toán xong hoặc đóng tab
    @PutMapping("/drafts/{draftKey}")
    public DraftHoldResponse holdDraft(@PathVariable String draftKey, @RequestBody HoldDraftRequest request) {
        return service.holdDraft(sessions.current(), draftKey, request);
    }

    @DeleteMapping("/drafts/{draftKey}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void releaseDraft(@PathVariable String draftKey) {
        service.releaseDraft(sessions.current(), draftKey);
    }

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

    @GetMapping("/{orderId}")
    public InStoreSaleDetailResponse detail(@PathVariable int orderId) {
        return service.getSaleDetail(orderId);
    }

    // Tiền mặt / chuyển khoản trong khoảng ngày của bảng điều khiển (yyyy-MM-dd, gồm cả hai đầu)
    @GetMapping("/payment-summary")
    public PaymentSummary paymentSummary(@RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
                                         @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
        return service.paymentSummary(sessions.current(), from, to);
    }

    @GetMapping("/sellers")
    public List<SellerOption> sellers() {
        return service.listSellers();
    }

    @GetMapping("/prices/{productId}")
    public Map<Integer, VariantSale> variantSales(@PathVariable int productId) {
        return service.variantSales(productId);
    }
}
