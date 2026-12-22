package com.thors.module.order.service;

import com.thors.module.order.repository.DeliveryRepository;
import com.thors.common.ApiException;
import com.thors.module.account.entity.Account;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Set;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/**
 * Thông tin cho hộp thoại "Giao hàng" của đơn online: địa chỉ giao, link Google Maps chỉ đường từ cửa hàng
 * tới địa chỉ đó, và hình thức giao.
 *
 * <p>Đơn khách đặt trên web được chọn sẵn hình thức theo phí ship trang Đặt hàng đã tính (xem
 * ShippingFeeService): phí 0đ (khách ở gần) = cửa hàng tự giao, có phí = GHN. Chủ shop vẫn đổi được (trước đây
 * bị khóa, đã bỏ theo yêu cầu). Đơn tạo từ Facebook chọn sẵn hình thức mặc định.
 */
@Service
public class DeliveryService {
    private static final Set<String> STORE_ROLES = Set.of("OWNER", "FAMILY_MEMBER");
    static final String SELF = "SELF";
    static final String GHN = GhnShippingService.CARRIER;

    /** defaultCarrier: hình thức giao chọn sẵn (chủ shop đổi được); mapUrl: null nếu đơn chưa có địa chỉ. */
    public record Suggestion(String address, String mapUrl, String defaultCarrier) {}

    private final DeliveryRepository repo;
    private final double storeLat;
    private final double storeLng;
    private final String defaultCarrier;

    public DeliveryService(
            DeliveryRepository repo,
            @Value("${thors.shipping.store-lat:20.900063}") double storeLat,
            @Value("${thors.shipping.store-lng:105.749828}") double storeLng,
            @Value("${thors.shipping.default-carrier:GHN}") String defaultCarrier) {
        this.repo = repo;
        this.storeLat = storeLat;
        this.storeLng = storeLng;
        this.defaultCarrier = defaultCarrier;
    }

    /** Địa chỉ, link chỉ đường và hình thức giao chọn sẵn cho một đơn; chỉ cửa hàng xem được. */
    public Suggestion suggest(Account actor, int orderId) {
        if (!STORE_ROLES.contains(actor.role()))
            throw new ApiException(403, "ROLE", "Chỉ cửa hàng được xem thông tin giao hàng.");
        DeliveryRepository.Geo order = find(orderId);
        String byFee = carrierByFee(order);
        return new Suggestion(order.address(), mapUrl(order.address()), byFee != null ? byFee : defaultCarrier);
    }

    /** Hình thức gợi ý theo phí ship khách đã trả (0đ = tự giao, có phí = GHN); null với đơn Facebook / chưa có phí. */
    String carrierByFee(DeliveryRepository.Geo order) {
        if (order.facebook() || order.shippingFee() == null) return null;
        return order.shippingFee().signum() == 0 ? SELF : GHN;
    }

    private DeliveryRepository.Geo find(int orderId) {
        return repo.findOnline(orderId)
                .orElseThrow(() -> new ApiException(404, "ORDER_NOT_FOUND", "Không tìm thấy đơn hàng."));
    }

    /** Link Google Maps chỉ đường từ cửa hàng tới địa chỉ dạng chữ; Google tự tìm địa chỉ, không cần key. */
    String mapUrl(String address) {
        if (address == null || address.isBlank()) return null;
        return "https://www.google.com/maps/dir/?api=1&origin=" + storeLat + "," + storeLng
                + "&destination=" + URLEncoder.encode(address.trim(), StandardCharsets.UTF_8)
                + "&travelmode=driving";
    }
}
