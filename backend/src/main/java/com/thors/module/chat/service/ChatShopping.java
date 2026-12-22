package com.thors.module.chat.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.thors.module.cart.service.CartService;
import com.thors.module.chat.repository.ChatRepository;
import com.thors.module.promotion.dto.SalePrice;
import com.thors.module.promotion.dto.VoucherView;
import com.thors.module.promotion.entity.Promotion;
import com.thors.module.promotion.repository.PromotionRepository;
import com.thors.module.promotion.service.PricingService;
import com.thors.module.promotion.service.PromotionService;
import com.thors.module.promotion.service.ShopTime;
import com.thors.module.returns.dto.ReturnRequestResponse;
import com.thors.module.returns.repository.ReturnRepository;
import com.thors.module.shop.repository.ShopRepository;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;
import java.util.function.BiFunction;
import org.springframework.stereotype.Component;

/**
 * Khuyến mãi, giỏ hàng và yêu cầu trả hàng cho trợ lý AI. Chỉ đọc, gọi lại code của các module đó nên giá và mã giảm
 * giá trong chat giống trang giỏ hàng / đặt hàng. customerId luôn là khách của cuộc chat, không do mô hình truyền.
 */
@Component
public class ChatShopping {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final DateTimeFormatter MINUTE = DateTimeFormatter.ofPattern("HH:mm dd/MM/yyyy");

    /** Số sản phẩm tối đa liệt kê cho mỗi đợt giảm giá. */
    static final int MAX_SALE_PRODUCTS = 6;
    static final int MAX_RETURNS = 5;

    private static final Map<String, String> RETURN_STATUS =
            Map.of(
                    "PENDING", "Chờ cửa hàng duyệt",
                    "APPROVED", "Cửa hàng đã duyệt",
                    "RECEIVED", "Cửa hàng đã nhận hàng trả, đang kiểm hàng",
                    "COMPLETED", "Đã hoàn tất",
                    "REJECTED", "Cửa hàng đã từ chối");

    private final ChatRepository chats;
    private final ShopRepository shop;
    private final PromotionService promotions;
    private final PromotionRepository promotionRows;
    private final PricingService pricing;
    private final CartService carts;
    private final ReturnRepository returns;

    public ChatShopping(
            ChatRepository chats, ShopRepository shop, PromotionService promotions, PromotionRepository promotionRows,
            PricingService pricing, CartService carts, ReturnRepository returns) {
        this.chats = chats;
        this.shop = shop;
        this.promotions = promotions;
        this.promotionRows = promotionRows;
        this.pricing = pricing;
        this.carts = carts;
        this.returns = returns;
    }

    /** Tính giá sau khuyến mãi đang chạy: (product_id, giá gốc) -> giá. Đọc khuyến mãi một lần, dùng cho nhiều sản phẩm. */
    BiFunction<Integer, BigDecimal, SalePrice> prices() {
        return pricing.quoter();
    }

    // ------------------------------------------------------------------ Khuyến mãi

    /** Mã giảm giá khách còn dùng được và các đợt giảm giá sản phẩm đang chạy. */
    public ObjectNode promotions(int customerId) {
        LocalDateTime now = ShopTime.now();
        ObjectNode out = JSON.createObjectNode();

        ArrayNode vouchers = out.putArray("vouchers");
        for (VoucherView v : promotions.getVouchers(customerId)) {
            ObjectNode n = vouchers.addObject().put("name", v.name());
            if (v.description() != null && !v.description().isBlank()) n.put("description", v.description());
            n.put("discount", discount(v.discountType(), v.discountValue(), v.maxDiscountAmount()));
            if (v.minOrderValue() != null && v.minOrderValue().signum() > 0) n.put("min_order", vnd(v.minOrderValue()));
            if (v.startDate().isAfter(now)) n.put("not_started_until", v.startDate().format(MINUTE));
            n.put("ends", v.endDate().format(MINUTE));
            if (v.remaining() != null) n.put("remaining_uses", v.remaining());
        }

        ArrayNode sales = out.putArray("product_sales");
        for (Promotion p : promotionRows.findRunningProductPromotions(now)) {
            ObjectNode n = sales.addObject()
                    .put("name", p.name())
                    .put("discount", discount(p.discountType(), p.discountValue(), p.maxDiscountAmount()))
                    .put("ends", p.endDate().format(MINUTE));
            ArrayNode products = n.putArray("products");
            for (int id : p.productIds()) {
                if (products.size() >= MAX_SALE_PRODUCTS) {
                    n.put("note", "Còn sản phẩm khác trong đợt giảm giá này, đây chỉ là một phần.");
                    break;
                }
                saleProduct(products, p, id);
            }
        }

        if (vouchers.isEmpty() && sales.isEmpty()) return out.put("note", "Hiện không có khuyến mãi nào khách dùng được.");
        return out.put("note", "Mã giảm giá: khách chọn ở bước đặt hàng, mỗi đơn một mã, mỗi khách dùng mỗi mã một lần. "
                + "Giảm giá sản phẩm được trừ tự động.");
    }

    /** Thêm một sản phẩm của đợt giảm giá: giá thấp nhất trước / sau giảm và còn hàng không. */
    private void saleProduct(ArrayNode products, Promotion p, int id) {
        Map<String, Object> product = shop.findProduct(id);
        if (product == null) return; // đã ngừng bán
        BigDecimal min = null;
        long stock = 0;
        for (Map<String, Object> v : shop.findVariants(id)) {
            BigDecimal price = money(v.get("price"));
            min = min == null ? price : min.min(price);
            stock += money(v.get("stock")).longValue();
        }
        if (min == null) return;
        products.addObject()
                .put("product_id", id)
                .put("name", String.valueOf(product.get("productName")))
                .put("price_from", vnd(p.priceAfter(min)))
                .put("original_price_from", vnd(min))
                .put("in_stock", stock > 0);
    }

    // ------------------------------------------------------------------ Giỏ hàng

    /** Giỏ hàng của khách: giá đã trừ khuyến mãi, món không mua được, tạm tính và mã giảm giá dùng được với giỏ này. */
    public ObjectNode cart(int customerId) {
        ObjectNode out = JSON.createObjectNode();
        ArrayNode items = out.putArray("items");
        BigDecimal total = BigDecimal.ZERO;
        for (Map<String, Object> i : carts.getCart(customerId)) {
            long quantity = money(i.get("quantity")).longValue();
            long stock = money(i.get("stock")).longValue();
            BigDecimal original = money(i.get("price"));
            BigDecimal price = money(i.get("salePrice"));
            boolean onSale = i.get("available") instanceof Boolean b ? b : money(i.get("available")).signum() > 0;
            ObjectNode n = items.addObject()
                    .put("product_id", money(i.get("productId")).intValue())
                    .put("name", String.valueOf(i.get("productName")))
                    .put("size", String.valueOf(i.get("size")))
                    .put("color", String.valueOf(i.get("color")))
                    .put("quantity", quantity)
                    .put("price", vnd(price))
                    .put("in_stock", onSale && stock > 0);
            if (price.compareTo(original) < 0) n.put("original_price", vnd(original));
            if (!onSale) n.put("problem", "Sản phẩm đã ngừng bán online");
            else if (stock <= 0) n.put("problem", "Đã hết hàng");
            else if (quantity > stock) n.put("problem", "Chỉ còn " + stock + " sản phẩm");
            else total = total.add(price.multiply(BigDecimal.valueOf(quantity)));
        }
        if (items.isEmpty()) return out.put("note", "Giỏ hàng của khách đang trống.");

        out.put("subtotal", vnd(total));
        LocalDateTime now = ShopTime.now();
        ArrayNode vouchers = out.putArray("vouchers");
        for (VoucherView v : promotions.getVouchers(customerId)) {
            if (v.startDate().isAfter(now) || total.signum() == 0) continue;
            ObjectNode n = vouchers.addObject().put("name", v.name());
            BigDecimal missing = v.minOrderValue() == null ? BigDecimal.ZERO : v.minOrderValue().subtract(total);
            if (missing.signum() > 0) {
                n.put("need_more", vnd(missing));
                continue;
            }
            BigDecimal off = Promotion.discountOf(total, v.discountType(), v.discountValue());
            n.put("saves", vnd(v.maxDiscountAmount() == null ? off : off.min(v.maxDiscountAmount())));
        }
        return out.put("note", "subtotal chỉ tính các món mua được, chưa gồm phí giao hàng và mã giảm giá. Mỗi đơn chỉ dùng một mã.");
    }

    // ------------------------------------------------------------------ Trả hàng

    /** Các yêu cầu trả hàng gần nhất của khách (không gửi SĐT, tài khoản ngân hàng cho mô hình). */
    public ObjectNode returns(int customerId) {
        ObjectNode out = JSON.createObjectNode();
        ArrayNode list = out.putArray("returns");
        for (int id : chats.returnRequestIds(customerId, MAX_RETURNS)) {
            ReturnRequestResponse r = returns.findReturnRequestById(id).orElse(null);
            if (r == null) continue;
            ObjectNode n = list.addObject()
                    .put("order_number", r.getOrderNumber())
                    .put("type", "EXCHANGE".equals(r.getRequestType()) ? "Đổi hàng" : "Trả hàng")
                    .put("status", RETURN_STATUS.getOrDefault(r.getStatus(), r.getStatus()));
            if (r.getRequestedAt() != null) n.put("requested_at", r.getRequestedAt().format(MINUTE));
            ArrayNode items = n.putArray("items");
            for (var i : r.getItems() == null ? List.<ReturnRequestResponse.ItemDetail>of() : r.getItems())
                items.add(i.getProductName() + " (" + i.getSize() + " " + i.getColor() + ") x" + i.getQuantityReturned());
            boolean sent = r.getReturnTrackingCode() != null && !r.getReturnTrackingCode().isBlank();
            if (sent) n.put("return_tracking_number", r.getReturnTrackingCode());
            if ("APPROVED".equals(r.getStatus()))
                n.put("next_step", sent
                        ? "Hàng trả đang trên đường về cửa hàng."
                        : "Khách cần gửi hàng về cửa hàng rồi nhập mã vận đơn ở trang chi tiết đơn.");
            if ("COMPLETED".equals(r.getStatus()) && r.getTotalRefundAmount() != null) {
                BigDecimal refund = r.getTotalRefundAmount();
                if (r.getReturnShippingFee() != null) refund = refund.add(r.getReturnShippingFee());
                if (refund.signum() > 0) n.put("refunded", vnd(refund));
            }
            if ("REJECTED".equals(r.getStatus()) && r.getRejectReason() != null && !r.getRejectReason().isBlank())
                n.put("reject_reason", r.getRejectReason());
        }
        if (list.isEmpty()) out.put("note", "Khách chưa có yêu cầu trả hàng nào.");
        return out;
    }

    // ------------------------------------------------------------------ Tiện ích

    /** "Giảm 10%, tối đa 50.000 ₫" hoặc "Giảm 30.000 ₫". */
    private static String discount(String type, BigDecimal value, BigDecimal max) {
        String text = "Giảm " + ("PERCENT".equals(type) ? value.stripTrailingZeros().toPlainString() + "%" : vnd(value));
        return max == null ? text : text + ", tối đa " + vnd(max);
    }

    private static BigDecimal money(Object v) {
        return v == null ? BigDecimal.ZERO : new BigDecimal(v.toString());
    }

    private static String vnd(BigDecimal amount) {
        return ChatTools.vnd(amount.longValue());
    }
}
