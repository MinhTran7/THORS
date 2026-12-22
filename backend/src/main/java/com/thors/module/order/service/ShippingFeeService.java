package com.thors.module.order.service;

import com.thors.module.order.client.GhnClient;
import com.thors.module.order.client.GhnClient.Area;
import com.thors.module.order.client.GhnClient.CreateRequest;
import com.thors.module.order.client.GhnClient.Item;
import com.thors.module.order.client.GhnClient.Suggestion;
import com.thors.module.order.client.OsmGeocoder;
import com.thors.module.order.client.OsrmRouter;
import java.math.BigDecimal;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/**
 * Phí vận chuyển khách trả cho đơn online, tính theo địa chỉ nhận.
 *
 * <p>Vị trí giao lấy từ chính địa chỉ khách đã chọn (không nhận tọa độ từ trình duyệt, để khách không khai vị
 * trí khác địa chỉ): tìm vị trí chính xác của phần chi tiết địa chỉ trong Phường/Xã (OsmGeocoder.locateNear),
 * không thấy thì lấy điểm giữa Phường/Xã (OsmGeocoder.locateWard), rồi tính quãng đường đi thật từ cửa hàng
 * (OSRM). Quãng đường không quá {@code thors.shipping.self-radius-km} (5 km) thì cửa hàng tự giao, miễn phí
 * (nguồn SELF). Không xác định được vị trí hoặc không tính được quãng đường thì không miễn phí. Còn lại hỏi GHN phí dự kiến (không tạo vận đơn); GHN không trả lời được (lỗi, chậm, chưa
 * cấu hình, không nhận ra địa chỉ) thì dùng phí mặc định {@code thors.shipping.default-fee} (30.000đ).
 *
 * <p>Bên cửa hàng, đơn có phí ship 0đ được chọn sẵn "Cửa hàng tự giao" (xem DeliveryService).
 *
 * <p>Trang Đặt hàng và lúc tạo đơn gọi cùng hàm này, nên phí khách thấy và phí ghi vào đơn khớp nhau nhờ bộ
 * nhớ tạm: phí GHN giữ {@link #GHN_TTL_MILLIS}, phí mặc định chỉ giữ {@link #DEFAULT_TTL_MILLIS} để sớm hỏi lại GHN.
 */
@Service
public class ShippingFeeService {
    private static final Logger log = LoggerFactory.getLogger(ShippingFeeService.class);

    public static final String SOURCE_GHN = "GHN";
    public static final String SOURCE_DEFAULT = "DEFAULT";
    /** Trong bán kính tự giao: cửa hàng tự giao, miễn phí. */
    public static final String SOURCE_SELF = "SELF";

    /** Thời gian nhớ phí lấy được từ GHN (30 phút) và phí mặc định (2 phút). */
    static final long GHN_TTL_MILLIS = 30 * 60 * 1000L;
    static final long DEFAULT_TTL_MILLIS = 2 * 60 * 1000L;

    /**
     * Phí vận chuyển và nguồn: SELF (tự giao, miễn phí), GHN, hoặc DEFAULT khi GHN không trả lời được.
     * distanceKm: quãng đường đi thật (km) từ cửa hàng tới địa chỉ; null nếu không xác định được vị trí chính
     * xác của địa chỉ hoặc không tính được quãng đường (khi đó không miễn phí). freeRadiusKm: quãng đường miễn ship.
     */
    public record Quote(BigDecimal fee, String source, Double distanceKm, double freeRadiusKm) {}

    /** Phí đã nhớ của một Phường/Xã và thời điểm hết hạn. */
    private record Cached(BigDecimal fee, String source, long expiresAt) {}

    private final GhnClient ghn;
    private final OsmGeocoder geocoder;
    private final OsrmRouter router;
    private final BigDecimal defaultFee;
    private final int weightG;
    private final double storeLat;
    private final double storeLng;
    private final double selfRadiusKm;
    private final Map<String, Cached> cache = new ConcurrentHashMap<>();

    public ShippingFeeService(
            GhnClient ghn,
            OsmGeocoder geocoder,
            OsrmRouter router,
            @Value("${thors.shipping.default-fee:30000}") long defaultFee,
            @Value("${thors.ghn.default-weight-g:500}") int weightG,
            @Value("${thors.shipping.store-lat:20.900063}") double storeLat,
            @Value("${thors.shipping.store-lng:105.749828}") double storeLng,
            @Value("${thors.shipping.self-radius-km:5}") double selfRadiusKm) {
        this.ghn = ghn;
        this.geocoder = geocoder;
        this.router = router;
        this.defaultFee = BigDecimal.valueOf(defaultFee);
        this.weightG = weightG;
        this.storeLat = storeLat;
        this.storeLng = storeLng;
        this.selfRadiusKm = selfRadiusKm;
    }

    /**
     * Phí vận chuyển tới địa chỉ: chi tiết (số nhà, tên địa điểm...), Phường/Xã, Tỉnh/Thành theo địa giới mới,
     * đúng như địa chỉ khách đã chọn / đã lưu.
     *
     * @throws IllegalArgumentException khi chưa có tỉnh hoặc phường/xã
     */
    public Quote quote(String provinceName, String wardName, String addressDetail) {
        if (blank(provinceName) || blank(wardName)) {
            throw new IllegalArgumentException("Vui lòng chọn địa chỉ nhận hàng để tính phí vận chuyển.");
        }
        // Ở gần (quãng đường trong bán kính tự giao): miễn phí, không cần hỏi GHN
        Double distanceKm = roadDistanceKm(provinceName.trim(), wardName.trim(), addressDetail);
        if (distanceKm != null && distanceKm <= selfRadiusKm) {
            return new Quote(BigDecimal.ZERO, SOURCE_SELF, distanceKm, selfRadiusKm);
        }
        // Ở xa hoặc không xác định được vị trí: phí GHN (GHN lỗi thì phí mặc định)
        Cached c = carrierFee(provinceName, wardName);
        return new Quote(c.fee(), c.source(), distanceKm, selfRadiusKm);
    }

    /**
     * Như {@link #quote} nhưng địa chỉ ở xa cũng có số km để người bán xem (POS Facebook): lấy quãng đường tới điểm
     * giữa Phường/Xã. Phí và hình thức giao giữ nguyên như quote; vẫn null khi không định vị được Phường/Xã.
     */
    public Quote quoteWithDistance(String provinceName, String wardName, String addressDetail) {
        Quote quote = quote(provinceName, wardName, addressDetail);
        if (quote.distanceKm() != null) return quote;
        Double distanceKm = geocoder.locateWard(wardName.trim(), provinceName.trim())
                .map(this::drivingKm)
                .orElse(null);
        return new Quote(quote.fee(), quote.source(), distanceKm, quote.freeRadiusKm());
    }

    /** Quãng đường đi từ cửa hàng tới điểm (km, làm tròn 0,1); null nếu không tính được đường đi. */
    private Double drivingKm(OsmGeocoder.Point point) {
        OptionalDouble road = router.drivingKm(storeLat, storeLng, point.lat(), point.lng());
        return road.isPresent() ? Math.round(road.getAsDouble() * 10) / 10.0 : null;
    }

    /**
     * Quãng đường đi thật (km, làm tròn 0,1) từ cửa hàng tới địa chỉ; null nếu không xác định được vị trí hoặc
     * không tính được đường đi.
     *
     * <p>Vị trí: ưu tiên vị trí chính xác của phần chi tiết địa chỉ; không tìm được thì lấy điểm giữa Phường/Xã
     * (OsmGeocoder.locateWard). Trước đây không tìm được là không miễn phí, nhưng vùng quanh cửa hàng bản đồ ghi
     * rất ít địa điểm, đến địa chỉ "Bách Hóa Xanh, Xã Bình Minh" ngay tại cửa hàng cũng bị tính phí GHN.
     *
     * <p>Đường đi luôn dài hơn hoặc bằng đường thẳng, nên địa chỉ được miễn phí chắc chắn nằm trong vòng
     * {@code selfRadiusKm} (đường thẳng) quanh cửa hàng: địa chỉ chính xác chỉ tìm trong khung đó, điểm giữa xã xa
     * hơn bán kính (đường thẳng) thì không cần hỏi đường đi.
     */
    private Double roadDistanceKm(String provinceName, String wardName, String addressDetail) {
        Optional<OsmGeocoder.Point> place = geocoder.locateNear(
                addressDetail, wardName, new OsmGeocoder.Point(storeLat, storeLng), selfRadiusKm);
        if (place.isEmpty()) {
            place = geocoder.locateWard(wardName, provinceName)
                    .filter(p -> straightKm(storeLat, storeLng, p.lat(), p.lng()) <= selfRadiusKm);
        }
        return place.map(this::drivingKm).orElse(null);
    }

    /** Khoảng cách đường thẳng (km) giữa hai tọa độ (công thức haversine). */
    static double straightKm(double lat1, double lng1, double lat2, double lng2) {
        double dLat = Math.toRadians(lat2 - lat1);
        double dLng = Math.toRadians(lng2 - lng1);
        double a = Math.pow(Math.sin(dLat / 2), 2)
                + Math.cos(Math.toRadians(lat1)) * Math.cos(Math.toRadians(lat2)) * Math.pow(Math.sin(dLng / 2), 2);
        return 6371.0 * 2 * Math.atan2(Math.sqrt(a), Math.sqrt(1 - a));
    }

    /** Phí GHN (hoặc phí mặc định), nhớ theo Phường/Xã. */
    private Cached carrierFee(String provinceName, String wardName) {
        String key = key(provinceName) + "|" + key(wardName);
        long now = System.currentTimeMillis();
        Cached cached = cache.get(key);
        if (cached != null && cached.expiresAt() > now) {
            return cached;
        }
        if (cache.size() > 5_000) {
            cache.values().removeIf(c -> c.expiresAt() <= now);
        }

        Long fee = askGhn(provinceName.trim(), wardName.trim());
        Cached result = fee != null
                ? new Cached(BigDecimal.valueOf(fee), SOURCE_GHN, now + GHN_TTL_MILLIS)
                : new Cached(defaultFee, SOURCE_DEFAULT, now + DEFAULT_TTL_MILLIS);
        cache.put(key, result);
        return result;
    }

    /** Phí GHN, hoặc null khi GHN không trả lời được (đã ghi log). */
    private Long askGhn(String provinceName, String wardName) {
        if (!ghn.isConfigured()) {
            return null;
        }
        try {
            // Tên tỉnh/phường của địa chỉ đã lưu có thể khác cách GHN viết ("Thành phố Hà Nội" / "Hà Nội"):
            // dò theo danh mục GHN rồi gửi đúng tên GHN dùng
            Suggestion s = ghn.suggest(wardName + ", " + provinceName);
            if (s.provinceId() == null || s.wardId() == null) {
                log.warn("Không khớp được địa chỉ '{}, {}' với danh mục GHN, dùng phí ship mặc định", wardName, provinceName);
                return null;
            }
            String ghnProvince = nameOf(ghn.provinces(), s.provinceId());
            String ghnWard = nameOf(ghn.wards(Integer.parseInt(s.provinceId())), s.wardId());
            CreateRequest request = new CreateRequest(
                    null, "Khách hàng", "0900000000", wardName + ", " + provinceName,
                    ghnProvince, ghnWard, 0, weightG, "",
                    List.of(new Item("Quần áo", "", 1, 0, weightG)));
            return ghn.previewFee(request);
        } catch (RuntimeException e) {
            log.warn("Không lấy được phí ship GHN cho '{}, {}': {}, dùng phí ship mặc định",
                    wardName, provinceName, e.getMessage());
            return null;
        }
    }

    /** Tên đúng theo danh mục GHN của một mã tỉnh / phường. */
    private static String nameOf(List<Area> areas, String id) {
        return areas.stream()
                .filter(a -> a.id().equals(id))
                .findFirst()
                .map(Area::name)
                .orElseThrow(() -> new IllegalStateException("Không thấy mục " + id + " trong danh mục GHN"));
    }

    /** Chuẩn hóa tên làm khóa bộ nhớ tạm (chữ thường, gộp khoảng trắng). */
    private static String key(String s) {
        return s.trim().toLowerCase(Locale.ROOT).replaceAll("\\s+", " ");
    }

    private static boolean blank(String s) {
        return s == null || s.isBlank();
    }
}
