package com.thors.module.order.repository;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Các tab của màn hình "Đơn hàng online" phía cửa hàng (kiểu Kênh người bán Shopee): mỗi tab và tab con là
 * một điều kiện SQL trên bảng orders (bí danh o). Trả hàng / hoàn tiền không có tab ở đây: đã có trang
 * Trả hàng riêng (module returns).
 *
 * <p>Đơn giao không thành công (shipment_status FAILED / RETURNING / RETURNED do GHN báo về) không đổi
 * order_status, nên được tách khỏi "Chờ lấy hàng" / "Đang giao" và gom vào tab riêng.
 */
public final class OrderBoard {
    private OrderBoard() {}

    /** Đơn có sự cố giao hàng. */
    static final String FAILED_SHIP = "COALESCE(o.shipment_status, '') IN ('FAILED', 'RETURNING', 'RETURNED')";

    /** Một tab: điều kiện chung và các tab con (key -> điều kiện thêm), theo đúng thứ tự hiển thị. */
    record Tab(String where, Map<String, String> subs) {}

    private static Map<String, String> subs(String... pairs) {
        Map<String, String> out = new LinkedHashMap<>();
        for (int i = 0; i < pairs.length; i += 2) out.put(pairs[i], pairs[i + 1]);
        return out;
    }

    static final Map<String, Tab> TABS = new LinkedHashMap<>();

    static {
        TABS.put("ALL", new Tab("1 = 1", Map.of()));
        TABS.put("PENDING", new Tab("o.order_status = 'PENDING_CONFIRMATION'", Map.of()));
        TABS.put(
                "TO_SHIP",
                new Tab(
                        "o.order_status = 'AWAITING_PICKUP' AND NOT " + FAILED_SHIP,
                        // UNPROCESSED "Chưa giao vận chuyển": chưa chọn hình thức giao; PROCESSED "Chờ GHN lấy hàng":
                        // đã tạo vận đơn GHN, chờ GHN tới lấy (tự giao thì chuyển thẳng sang SHIPPING)
                        subs("UNPROCESSED", "o.shipping_carrier IS NULL", "PROCESSED", "o.shipping_carrier IS NOT NULL")));
        TABS.put("SHIPPING", new Tab("o.order_status = 'SHIPPING' AND NOT " + FAILED_SHIP, Map.of()));
        TABS.put(
                "DELIVERED",
                new Tab(
                        "o.order_status IN ('DELIVERED', 'COMPLETED')",
                        subs("AWAITING_CUSTOMER", "o.order_status = 'DELIVERED'", "COMPLETED", "o.order_status = 'COMPLETED'")));
        TABS.put(
                "CANCELLED",
                new Tab(
                        "o.order_status IN ('CANCELLED', 'REJECTED', 'EXPIRED')",
                        subs(
                                "REFUND_PENDING", "o.payment_status = 'REFUND_PENDING'",
                                "CANCELLED", "o.order_status = 'CANCELLED'",
                                "REJECTED", "o.order_status = 'REJECTED'",
                                "EXPIRED", "o.order_status = 'EXPIRED'")));
        TABS.put(
                "FAILED",
                new Tab(
                        FAILED_SHIP,
                        subs(
                                "FAILED", "o.shipment_status = 'FAILED'",
                                "RETURNING", "o.shipment_status = 'RETURNING'",
                                "RETURNED", "o.shipment_status = 'RETURNED'")));
    }

    /** Lọc đơn vị vận chuyển: SELF / GHN / NONE (chưa giao cho ai). */
    static final Map<String, String> CARRIERS =
            Map.of(
                    "SELF", "o.shipping_carrier = 'SELF'",
                    "GHN", "o.shipping_carrier = 'GHN'",
                    "NONE", "o.shipping_carrier IS NULL");

    /** Sắp xếp; giá trị rỗng (NULL) luôn nằm cuối. */
    static final Map<String, String> SORTS =
            Map.of(
                    "ORDER_DESC", "o.order_date DESC, o.order_id DESC",
                    "ORDER_ASC", "o.order_date ASC, o.order_id ASC",
                    "CONFIRMED_DESC", "o.confirmed_at IS NULL, o.confirmed_at DESC, o.order_id DESC",
                    "CONFIRMED_ASC", "o.confirmed_at IS NULL, o.confirmed_at ASC, o.order_id ASC",
                    "CANCELLED_DESC", "o.cancelled_at IS NULL, o.cancelled_at DESC, o.order_id DESC",
                    "CANCELLED_ASC", "o.cancelled_at IS NULL, o.cancelled_at ASC, o.order_id ASC",
                    "TOTAL_DESC", "o.total_amount DESC, o.order_id DESC",
                    "TOTAL_ASC", "o.total_amount ASC, o.order_id ASC");

    public static boolean isTab(String tab) {
        return TABS.containsKey(tab);
    }

    public static boolean isSub(String tab, String sub) {
        return TABS.containsKey(tab) && TABS.get(tab).subs().containsKey(sub);
    }

    public static boolean isCarrier(String carrier) {
        return CARRIERS.containsKey(carrier);
    }

    public static boolean isSort(String sort) {
        return SORTS.containsKey(sort);
    }

    /** Bộ lọc của màn hình cửa hàng; null ở từng trường = không lọc (sort null = ngày đặt mới nhất). */
    public record Filter(String tab, String sub, String carrier, String sort) {
        String where() {
            Tab t = TABS.get(tab);
            StringBuilder sb = new StringBuilder(" AND (").append(t.where()).append(")");
            if (sub != null) sb.append(" AND (").append(t.subs().get(sub)).append(")");
            if (carrier != null) sb.append(" AND (").append(CARRIERS.get(carrier)).append(")");
            return sb.toString();
        }

        String orderBy() {
            return SORTS.getOrDefault(sort == null ? "ORDER_DESC" : sort, SORTS.get("ORDER_DESC"));
        }
    }

    /** Các khóa đếm cho thanh tab: "TAB" và "TAB.SUB", theo thứ tự hiển thị. */
    static List<Map.Entry<String, String>> countKeys() {
        List<Map.Entry<String, String>> out = new java.util.ArrayList<>();
        TABS.forEach(
                (key, tab) -> {
                    out.add(Map.entry(key, tab.where()));
                    tab.subs().forEach((sub, cond) -> out.add(Map.entry(key + "." + sub, "(" + tab.where() + ") AND (" + cond + ")")));
                });
        return out;
    }
}
