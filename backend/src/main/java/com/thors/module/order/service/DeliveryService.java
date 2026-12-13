package com.thors.module.order.service;

import com.thors.module.order.repository.DeliveryRepository;
import com.thors.common.ApiException;
import com.thors.module.account.entity.Account;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.Set;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/**
 * Thông tin cho hộp thoại "Giao hàng" của đơn online: địa chỉ giao, link Google Maps chỉ đường từ cửa hàng
 * tới địa chỉ đó, và hình thức giao.
 *
 * <p>Đơn khách đặt trên web từ mốc {@code thors.shipping.carrier-locked-since} đã được trang Đặt hàng quyết
 * định hình thức giao theo quãng đường (xem ShippingFeeService): phí ship 0đ = cửa hàng tự giao, có phí = GHN.
 * Hình thức này bị khóa, chủ shop không đổi được. Đơn cũ hơn mốc và đơn tạo từ Facebook thì chủ shop tự chọn
 * (chọn sẵn hình thức mặc định).
 */
@Service
public class DeliveryService {
    private static final Set<String> STORE_ROLES = Set.of("OWNER", "FAMILY_MEMBER");
    static final String SELF = "SELF";
    static final String GHN = GhnShippingService.CARRIER;

    /**
     * defaultCarrier: hình thức giao chọn sẵn; lockedCarrier: hình thức bắt buộc (null = chủ shop tự chọn);
     * mapUrl: null nếu đơn chưa có địa chỉ.
     */
    public record Suggestion(String address, String mapUrl, String defaultCarrier, String lockedCarrier) {}

    private final DeliveryRepository repo;
    private final double storeLat;
    private final double storeLng;
    private final String defaultCarrier;
    private final LocalDateTime lockedSince;

    public DeliveryService(
            DeliveryRepository repo,
            @Value("${thors.shipping.store-lat:20.900063}") double storeLat,
            @Value("${thors.shipping.store-lng:105.749828}") double storeLng,
            @Value("${thors.shipping.default-carrier:GHN}") String defaultCarrier,
            @Value("${thors.shipping.carrier-locked-since:2026-12-13T10:00:00}") String lockedSince) {
        this.repo = repo;
        this.storeLat = storeLat;
        this.storeLng = storeLng;
        this.defaultCarrier = defaultCarrier;
        this.lockedSince = LocalDateTime.parse(lockedSince.trim());
    }

    public Suggestion suggest(Account actor, int orderId) {
        if (!STORE_ROLES.contains(actor.role()))
            throw new ApiException(403, "ROLE", "Chỉ cửa hàng được xem thông tin giao hàng.");
        DeliveryRepository.Geo order = find(orderId);
        String locked = lockedCarrier(order);
        return new Suggestion(order.address(), mapUrl(order.address()), locked != null ? locked : defaultCarrier, locked);
    }

    /**
     * Chặn chủ shop chọn hình thức giao khác hình thức đã quyết định lúc khách đặt hàng.
     *
     * @throws ApiException 409 CARRIER_LOCKED khi carrier khác hình thức bắt buộc
     */
    public void requireAllowedCarrier(int orderId, String carrier) {
        String locked = lockedCarrier(find(orderId));
        if (locked != null && !locked.equals(carrier)) {
            String label = SELF.equals(locked) ? "cửa hàng tự giao (khách ở gần, được miễn phí ship)"
                    : "GHN (khách đã trả phí ship GHN)";
            throw new ApiException(409, "CARRIER_LOCKED", "Đơn này chỉ giao bằng " + label + ".");
        }
    }

    /** Hình thức giao bắt buộc của đơn, null nếu chủ shop được tự chọn. */
    String lockedCarrier(DeliveryRepository.Geo order) {
        if (order.facebook() || order.orderDate() == null || order.orderDate().isBefore(lockedSince)) return null;
        if (order.shippingFee() == null) return null;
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
