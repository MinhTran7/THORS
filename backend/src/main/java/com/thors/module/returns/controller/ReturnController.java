package com.thors.module.returns.controller;

import com.thors.module.returns.dto.CreateReturnRequest;
import com.thors.module.returns.dto.ProcessReturnRequest;
import com.thors.module.returns.dto.ReturnRequestResponse;
import com.thors.module.returns.dto.ReturnableOrderResponse;
import com.thors.module.returns.service.ReturnService;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

@RestController
@RequestMapping("/api/returns")
public class ReturnController {

    private final ReturnService returnService;

    public ReturnController(ReturnService returnService) {
        this.returnService = returnService;
    }

    // ==========================================
    // LOOKUP ORDER & PUBLIC TRACKING
    // ==========================================

    @GetMapping("/orders/{orderNumber}")
    public ResponseEntity<ReturnableOrderResponse> getOrderByNumber(@PathVariable String orderNumber) {
        return ResponseEntity.ok(returnService.getOrderByNumber(orderNumber));
    }

    /**
     * Tra cứu tiến trình đơn hàng công khai (dành cho khách mua qua Facebook / Khách vãng lai)
     */
    @GetMapping("/track/{orderNumber}")
    public ResponseEntity<ReturnableOrderResponse> trackOrder(
            @PathVariable String orderNumber,
            @RequestParam(required = false) String phone
    ) {
        return ResponseEntity.ok(returnService.trackOrder(orderNumber, phone));
    }

    /**
     * Khách xác nhận "Đã nhận được hàng" trên trang tra cứu công khai (body: { "phone": "4 số cuối SĐT" }).
     * Đơn "Đã giao" chuyển sang "Hoàn tất"; trả về thông tin đơn mới nhất.
     */
    @PostMapping("/track/{orderNumber}/received")
    public ResponseEntity<ReturnableOrderResponse> confirmReceived(
            @PathVariable String orderNumber,
            @RequestBody(required = false) Map<String, String> body
    ) {
        String phone = body == null ? null : body.get("phone");
        return ResponseEntity.ok(returnService.confirmReceived(orderNumber, phone));
    }

    /**
     * Khách khai tài khoản nhận tiền hoàn trên trang tra cứu công khai (đơn đã thanh toán bị hủy / từ chối).
     * Body: { "phone": "4 số cuối SĐT", "bankBin", "accountNumber", "accountName" }; trả về thông tin đơn mới nhất.
     */
    @PostMapping("/track/{orderNumber}/refund-account")
    public ResponseEntity<ReturnableOrderResponse> submitRefundAccount(
            @PathVariable String orderNumber,
            @RequestBody(required = false) Map<String, String> body
    ) {
        Map<String, String> b = body == null ? Map.of() : body;
        return ResponseEntity.ok(returnService.submitRefundAccount(
                orderNumber, b.get("phone"), b.get("bankBin"), b.get("accountNumber"), b.get("accountName")));
    }

    /**
     * Khách hàng gửi yêu cầu đổi trả online công khai (xác thực qua số điện thoại nhận hàng)
     */
    @PostMapping("/public")
    public ResponseEntity<ReturnRequestResponse> createPublicReturnRequest(@RequestBody CreateReturnRequest request) {
        ReturnRequestResponse response = returnService.createPublicReturnRequest(request);
        return ResponseEntity.status(HttpStatus.CREATED).body(response);
    }

    /**
     * Tải ảnh/video bằng chứng hàng lỗi từ điện thoại hoặc máy tính
     */
    @PostMapping(value = "/upload-evidence", consumes = org.springframework.http.MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<Map<String, Object>> uploadEvidence(@RequestPart("file") org.springframework.web.multipart.MultipartFile file) {
        return ResponseEntity.ok(returnService.uploadEvidence(file));
    }

    // ==========================================
    // KHÁCH (ĐÃ ĐĂNG NHẬP): BIÊN LAI CƯỚC GỬI HÀNG TRẢ VỀ
    // ==========================================

    /** Thông tin gửi hàng trả về của đơn (mã vận đơn, cước, ảnh biên lai); {} nếu đơn chưa có yêu cầu trả hàng. */
    @GetMapping("/mine/orders/{orderId}/shipping-receipt")
    public ResponseEntity<Map<String, Object>> getMyShippingReceipt(@PathVariable int orderId) {
        return ResponseEntity.ok(returnService.getMyShippingReceipt(orderId));
    }

    /** Khách báo đã gửi hàng trả về sau khi cửa hàng duyệt. */
    @PutMapping("/mine/orders/{orderId}/shipping-receipt")
    public ResponseEntity<Map<String, Object>> submitMyShippingReceipt(
            @PathVariable int orderId,
            @RequestBody com.thors.module.returns.dto.ShippingReceiptRequest request
    ) {
        return ResponseEntity.ok(returnService.submitMyShippingReceipt(orderId, request));
    }

    // ==========================================
    // RETURN REQUEST LIST & DETAIL
    // ==========================================

    @GetMapping
    public ResponseEntity<Map<String, Object>> getReturnRequests(
            @RequestParam(required = false, defaultValue = "ALL") String status,
            @RequestParam(required = false, defaultValue = "") String search,
            // Kênh: IN_STORE / WEB / FACEBOOK; ngày gửi yêu cầu yyyy-MM-dd (gồm cả hai đầu)
            @RequestParam(required = false) String channel,
            @RequestParam(required = false) @org.springframework.format.annotation.DateTimeFormat(iso = org.springframework.format.annotation.DateTimeFormat.ISO.DATE) java.time.LocalDate dateFrom,
            @RequestParam(required = false) @org.springframework.format.annotation.DateTimeFormat(iso = org.springframework.format.annotation.DateTimeFormat.ISO.DATE) java.time.LocalDate dateTo,
            @RequestParam(required = false, defaultValue = "1") int page,
            @RequestParam(required = false, defaultValue = "10") int pageSize
    ) {
        return ResponseEntity.ok(returnService.getReturnRequests(status, search, channel, dateFrom, dateTo, page, pageSize));
    }

    @GetMapping("/{id}")
    public ResponseEntity<ReturnRequestResponse> getReturnRequestById(@PathVariable int id) {
        return ResponseEntity.ok(returnService.getReturnRequestById(id));
    }

    // ==========================================
    // CREATE RETURN REQUEST
    // ==========================================

    @PostMapping
    public ResponseEntity<ReturnRequestResponse> createReturnRequest(@RequestBody CreateReturnRequest request) {
        ReturnRequestResponse response = returnService.createReturnRequest(request);
        return ResponseEntity.status(HttpStatus.CREATED).body(response);
    }

    // ==========================================
    // PROCESS RETURN REQUEST (WORKFLOW)
    // ==========================================

    /** Nhân viên sửa thông tin nhận tiền hoàn khi khách nhập sai (ghi audit_log). */
    @PutMapping("/{id}/refund-info")
    public ResponseEntity<ReturnRequestResponse> updateRefundInfo(
            @PathVariable int id,
            @RequestBody com.thors.module.returns.dto.UpdateRefundInfoRequest request
    ) {
        return ResponseEntity.ok(returnService.updateRefundInfo(id, request));
    }

    @PostMapping("/{id}/process")
    public ResponseEntity<ReturnRequestResponse> processReturnRequest(
            @PathVariable int id,
            @RequestBody ProcessReturnRequest request
    ) {
        ReturnRequestResponse response = returnService.processReturnRequest(id, request);
        return ResponseEntity.ok(response);
    }
}

