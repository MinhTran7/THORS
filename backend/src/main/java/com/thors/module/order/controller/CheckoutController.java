package com.thors.module.order.controller;

import com.thors.module.order.dto.CreateOrderRequest;
import com.thors.module.order.service.CheckoutService;
import com.thors.module.order.service.ShippingFeeService;
import com.thors.security.SessionUser;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.util.Map;

/** API của trang Đặt hàng (/api/checkout): tính phí ship và tạo đơn. Chỉ khách đã đăng nhập. */
@RestController
@RequestMapping("/api/checkout")
public class CheckoutController {

    private final CheckoutService checkoutService;

    public CheckoutController(CheckoutService checkoutService) {
        this.checkoutService = checkoutService;
    }

    /** Khách bấm "Đặt hàng": tạo đơn online. COD thì chờ cửa hàng xác nhận, ONLINE thì chờ khách thanh toán. */
    @PostMapping
    public ResponseEntity<Map<String, Object>> placeOrder(@RequestBody CreateOrderRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(checkoutService.placeOrder(currentUserId(), request));
    }

    /** Địa chỉ nhận dùng để tính phí ship, đúng như địa chỉ khách đã chọn (Tỉnh/Thành, Phường/Xã, chi tiết). */
    public record ShippingFeeRequest(String provinceName, String wardName, String addressDetail) {}

    /**
     * Phí vận chuyển tới địa chỉ khách chọn trên trang Đặt hàng. source = SELF (quãng đường từ cửa hàng không quá
     * 5 km: cửa hàng tự giao, miễn phí), GHN (giá GHN) hoặc DEFAULT (GHN không trả lời được, phí mặc định 30.000đ);
     * distanceKm = null khi không xác định được vị trí chính xác của địa chỉ.
     */
    @PostMapping("/shipping-fee")
    public Map<String, Object> shippingFee(@RequestBody ShippingFeeRequest request) {
        currentUserId(); // chỉ khách đã đăng nhập, tránh bị gọi tràn lan tới GHN
        ShippingFeeService.Quote quote =
                checkoutService.shippingFee(request.provinceName(), request.wardName(), request.addressDetail());
        Map<String, Object> body = new java.util.LinkedHashMap<>();
        body.put("shippingFee", quote.fee());
        body.put("source", quote.source());
        body.put("distanceKm", quote.distanceKm());
        body.put("freeRadiusKm", quote.freeRadiusKm());
        return body;
    }

    /** Dữ liệu đặt hàng không hợp lệ: trả 400 kèm câu báo tiếng Việt để trang Đặt hàng hiện cho khách. */
    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<Map<String, String>> handleValidationError(IllegalArgumentException ex) {
        return ResponseEntity.badRequest().body(Map.of("message", ex.getMessage()));
    }

    /** Lấy user_id từ session đăng nhập (giống CartController). */
    private int currentUserId() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth != null && auth.getPrincipal() instanceof SessionUser user) {
            return Math.toIntExact(user.userId());
        }
        throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Vui lòng đăng nhập.");
    }
}