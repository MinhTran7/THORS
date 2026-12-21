package com.thors.module.chat.service;

import com.thors.common.ApiException;
import com.thors.module.chat.repository.ChatRepository;
import com.thors.module.imagesearch.color.ProductGroup;
import com.thors.module.imagesearch.service.ImageSearchResult;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.thors.module.order.client.GhnClient;
import com.thors.module.order.repository.OrderRepository;
import com.thors.module.promotion.dto.SalePrice;
import com.thors.module.shop.repository.ShopRepository;
import dev.langchain4j.agent.tool.P;
import dev.langchain4j.agent.tool.ReturnBehavior;
import dev.langchain4j.agent.tool.Tool;
import java.math.BigDecimal;
import java.text.NumberFormat;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.BiFunction;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Các công cụ (chỉ đọc) của trợ lý AI, khai báo bằng {@link Tool} của LangChain4j; AiServices tự gửi khai báo cho
 * Gemini, gọi đúng hàm khi mô hình yêu cầu rồi gửi kết quả (chuỗi JSON) lại cho mô hình.
 *
 * <p>Mỗi lượt trả lời tạo một ChatTools riêng gắn với khách của cuộc chat ({@link #customerId}): công cụ đơn hàng luôn
 * dùng customerId này, không bao giờ lấy từ tham số do mô hình truyền. Đồng thời ghi lại sản phẩm vừa xem
 * ({@link #productCard()}, để gắn thẻ sản phẩm vào câu trả lời) và việc chuyển cho nhân viên ({@link #handedOff()}).
 */
public class ChatTools {
    private static final Logger log = LoggerFactory.getLogger(ChatTools.class);
    private static final ObjectMapper JSON = new ObjectMapper();

    /** Số sản phẩm tối đa search_products trả cho mô hình. */
    static final int MAX_PRODUCTS = 6;
    /** Số thẻ sản phẩm tối đa gửi kèm (mẫu gần giống ảnh khách gửi, hoặc kết quả tìm sản phẩm). */
    static final int MAX_CARDS = 3;
    static final String POLICY_FALLBACK_NOTE =
            "Không tìm được đoạn sát nghĩa, đây là toàn bộ chính sách và câu hỏi thường gặp của cửa hàng.";
    static final String NO_JOURNEY_NOTE = "Chưa lấy được hành trình từ GHN lúc này, đây là trạng thái mới nhất cửa hàng ghi nhận.";

    private final ChatRepository chats;
    private final ChatAutoReply settings;
    private final ShopRepository shop;
    private final ChatKnowledge knowledge;
    private final GhnClient ghn;
    private final int customerId;
    private final ChatImageSearch images;
    /** Ảnh khách gửi gần nhất trong cuộc chat (ChatBot.customerImages), cũ trước mới sau. */
    private final List<String> imageUrls;
    /** Chữ khách tự viết trong đoạn chat gần đây (ChatBot.customerTexts), để kiểm tra điều AI nói là khách đã cho biết. */
    private final List<String> customerTexts;

    private final ChatWeather weather;
    private final ChatSizeAdvice sizes;
    private final ChatShopping shopping;

    private volatile Integer productCard;
    private volatile boolean handedOff;
    private volatile List<Integer> similarCards = List.of();
    /** Sản phẩm search_products đã tìm thấy trong lượt này, theo thứ tự phù hợp. */
    private final Map<Integer, Found> found = java.util.Collections.synchronizedMap(new java.util.LinkedHashMap<>());

    /** Sản phẩm đã tìm thấy: tên (để so với câu trả lời) và còn hàng không. */
    private record Found(String name, boolean inStock) {}

    public ChatTools(ChatRepository chats, ChatAutoReply settings, ShopRepository shop, ChatKnowledge knowledge, GhnClient ghn, int customerId,
            ChatImageSearch images, List<String> imageUrls, List<String> customerTexts, ChatWeather weather, ChatSizeAdvice sizes, ChatShopping shopping) {
        this.chats = chats;
        this.settings = settings;
        this.shop = shop;
        this.knowledge = knowledge;
        this.ghn = ghn;
        this.customerId = customerId;
        this.images = images;
        this.imageUrls = imageUrls;
        this.customerTexts = customerTexts;
        this.weather = weather;
        this.sizes = sizes;
        this.shopping = shopping;
    }

    /** Sản phẩm xem gần nhất bằng get_product, hoặc tìm được bằng ảnh khách gửi (gắn thẻ vào câu trả lời); null = không có. */
    public Integer productCard() {
        return productCard;
    }

    /** Sản phẩm gần giống ảnh khách gửi (khi không có đúng mẫu), để gửi thẻ kèm câu trả lời; không gồm productCard. */
    public List<Integer> similarCards() {
        return similarCards.stream().filter(id -> !id.equals(productCard)).limit(MAX_CARDS).toList();
    }

    /** Câu trả lời có mời khách xem sản phẩm mà không nêu tên ("tham khảo các mẫu bên dưới"). */
    private static final java.util.regex.Pattern SHOWS_PRODUCTS =
            java.util.regex.Pattern.compile("(?iu)bên dưới|dưới đây|sau đây|tham khảo|gợi ý|gửi (?:lại )?(?:cho )?bạn");

    /**
     * Sản phẩm tìm bằng search_products cần gửi thẻ kèm câu trả lời answer: các sản phẩm được nêu tên; không nêu tên nào
     * mà có mời xem sản phẩm thì lấy các sản phẩm còn hàng đầu tiên. Không gồm productCard.
     */
    public List<Integer> foundCards(String answer) {
        synchronized (found) {
            java.util.Set<String> names = namesIn(answer, found.values().stream().map(Found::name).toList());
            List<Integer> named = found.entrySet().stream()
                    .filter(e -> names.contains(e.getValue().name().toLowerCase(Locale.ROOT)))
                    .map(Map.Entry::getKey)
                    .toList();
            if (named.isEmpty() && productCard == null && SHOWS_PRODUCTS.matcher(answer).find())
                named = found.entrySet().stream().filter(e -> e.getValue().inStock()).map(Map.Entry::getKey).toList();
            return named.stream().filter(id -> !id.equals(productCard)).limit(MAX_CARDS).toList();
        }
    }

    /**
     * Các tên (chữ thường) được nhắc trong answer. Xét tên dài trước và bỏ phần đã khớp, để nhắc "Áo Thun Basic" không bị
     * tính là nhắc cả "Áo Thun".
     */
    private static java.util.Set<String> namesIn(String answer, List<String> names) {
        List<String> longestFirst = names.stream().map(n -> n.toLowerCase(Locale.ROOT)).filter(n -> !n.isBlank()).distinct()
                .sorted(java.util.Comparator.comparingInt(String::length).reversed()).toList();
        String text = answer.toLowerCase(Locale.ROOT);
        java.util.Set<String> out = new java.util.HashSet<>();
        for (String name : longestFirst) {
            if (!text.contains(name)) continue;
            out.add(name);
            text = text.replace(name, "\n");
        }
        return out;
    }

    /** true nếu mô hình đã gọi handoff_to_staff trong lượt này. */
    public boolean handedOff() {
        return handedOff;
    }

    // ------------------------------------------------------------------ Khai báo công cụ

    @Tool(name = "search_products", value = "Tìm sản phẩm đang bán trên website theo ý nghĩa và theo tên: được cả loại sản phẩm (giày, áo thun) lẫn nhu cầu (đồ mặc đi biển, áo đi làm). Màu / size từng sản phẩm xem bằng get_product. Trả về tối đa 6 sản phẩm kèm khoảng giá và còn hàng không.")
    public String searchProducts(
            @P("Nội dung cần tìm, ví dụ: áo thun trắng, đồ mặc đi biển") String query,
            @P(value = "Giá tối đa (VND), nếu khách nêu ngân sách", required = false) Long maxPrice) {
        return run("search_products", () -> searchProductsJson(query == null ? "" : query, maxPrice));
    }

    @Tool(name = "search_by_image", value = "Tìm sản phẩm của shop giống với ảnh khách vừa gửi trong chat (hệ thống tự lấy ảnh, không cần truyền gì). Trả về với từng ảnh: shop có mẫu này không, còn hàng màu nào, và các sản phẩm gần giống.")
    public String searchByImage() {
        return run("search_by_image", this::searchByImageJson);
    }

    @Tool(name = "search_policies", value = "Tìm trong chính sách và câu hỏi thường gặp của cửa hàng (đổi trả, giao hàng, thanh toán, giờ làm việc, phí ship...). Trả về các đoạn liên quan nhất.")
    public String searchPolicies(@P("Câu hỏi của khách, ví dụ: có freeship không") String query) {
        return run("search_policies", () -> searchPoliciesJson(query == null ? "" : query));
    }

    @Tool(name = "get_product", value = "Xem chi tiết một sản phẩm: mô tả, danh mục, giá và số lượng còn của từng màu / size.")
    public String getProduct(@P("Mã sản phẩm (product_id) lấy từ search_products hoặc thẻ sản phẩm khách gửi") Integer productId) {
        if (productId != null && productId > 0) productCard = productId;
        return run("get_product", () -> getProductJson(productId == null ? 0 : productId));
    }

    @Tool(name = "get_my_orders", value = "Xem đơn hàng online của chính khách đang chat: trạng thái đơn, trạng thái giao hàng và lúc cập nhật, ngày đặt, tổng tiền, sản phẩm, đơn vị vận chuyển, mã vận đơn, lý do hủy. Không truyền status: trả mọi đơn đang xử lý (chờ thanh toán, chờ xác nhận, chờ lấy hàng, đang giao, đã giao) cùng vài đơn gần nhất. Khách hỏi đơn theo trạng thái (vd \"đơn nào đang giao\", \"đơn đã hủy\") thì truyền status. Hành trình chi tiết của một đơn xem bằng track_order.")
    public String getMyOrders(
            @P(value = "Lọc theo trạng thái (để trống nếu không lọc): AWAITING_PAYMENT = chờ thanh toán, PENDING_CONFIRMATION = chờ xác nhận, AWAITING_PICKUP = chờ lấy hàng, SHIPPING = đang giao, DELIVERED = đã giao, COMPLETED = hoàn thành, CANCELLED = đã hủy, REJECTED = bị từ chối, EXPIRED = hết hạn thanh toán", required = false) String status) {
        return run("get_my_orders", () -> myOrdersJson(status));
    }

    @Tool(name = "track_order", value = "Tra hành trình giao hàng của một đơn của chính khách đang chat: trạng thái giao hàng và các mốc của đơn vị vận chuyển (đã lấy hàng, đang phân loại, đang giao...).")
    public String trackOrder(@P("Mã đơn hàng, ví dụ ORD-100 (lấy từ get_my_orders nếu khách không nói)") String orderNumber) {
        return run("track_order", () -> trackOrderJson(orderNumber));
    }

    @Tool(name = "get_weather", value = "Xem thời tiết hiện tại và dự báo 7 ngày tới ở một thành phố của Việt Nam. Chỉ gọi khi khách đã nói mình ở đâu hoặc muốn xem nơi nào; chưa nói thì hỏi lại, không tự chọn thành phố.")
    public String getWeather(
            @P("Tên thành phố lớn, có dấu, ví dụ: Hà Nội, Hồ Chí Minh (không dùng Sài Gòn), Đà Nẵng. Khách nói huyện / xã / tỉnh thì dùng thành phố trung tâm, ví dụ Nghệ An -> Vinh, Thạch Thất -> Hà Nội") String city,
            @P("Chép nguyên văn địa danh khách đã viết trong đoạn chat, ví dụ: Nghệ An, sài gòn, hcm. Khách chưa viết địa danh nào thì để chuỗi rỗng, không tự điền") String customerPlace) {
        return run("get_weather", () -> customerWrote(customerPlace)
                ? weather.weather(city)
                : JSON.createObjectNode().put("error", "Khách chưa nói ở đâu nên chưa xem được thời tiết. Không đoán thành phố; hãy hỏi lại: "
                        + "\"Bạn đang ở tỉnh / thành phố nào để mình xem thời tiết giúp bạn?\""));
    }

    /** Các từ hay đi kèm câu hỏi thời tiết; cụm chỉ gồm các từ này ("hôm nay", "chỗ mình") không phải địa danh. */
    private static final Set<String> NOT_PLACE_WORDS = Set.of("thoi", "tiet", "hom", "nay", "ngay", "mai", "bay", "gio", "the", "nao",
            "ra", "sao", "o", "cho", "day", "toi", "minh", "em", "ben", "tinh", "thanh", "pho", "troi", "nong", "lanh", "mua", "nang");

    /**
     * Địa danh AI đưa ra có đúng là khách đã viết không (không phân biệt hoa thường, dấu). Dặn trong prompt là chưa đủ: khách
     * chỉ hỏi "thời tiết hôm nay thế nào" thì AI vẫn có thể tự chọn một thành phố, nên phải đối chiếu với tin của khách.
     */
    private boolean customerWrote(String place) {
        String words = plainWords(place);
        if (words.isEmpty() || NOT_PLACE_WORDS.containsAll(List.of(words.split(" ")))) return false;
        return customerTexts.stream().anyMatch(text -> (" " + plainWords(text) + " ").contains(" " + words + " "));
    }

    /** "TP. Đà Nẵng" -> "tp da nang": bỏ dấu, viết thường, chỉ giữ chữ và số. */
    private static String plainWords(String text) {
        return ProductGroup.fold(text).replaceAll("[^a-z0-9]+", " ").trim();
    }

    @Tool(name = "get_my_measurements", value = "Xem số đo cơ thể chính khách đang chat đã lưu ở mục \"Số đo của tôi\": giới tính, chiều cao, cân nặng, vòng ngực / eo / hông, chiều dài bàn chân, kiểu mặc (ôm / vừa / rộng).")
    public String getMyMeasurements() {
        return run("get_my_measurements", () -> sizes.measurements(customerId));
    }

    @Tool(name = "suggest_size", value = "Gợi ý size của một sản phẩm và xem bảng size của sản phẩm đó. Tự dùng số đo khách đã lưu; chỉ truyền số đo khi khách nói trong chat (ví dụ \"cao 1m70 nặng 60kg\", hoặc hỏi mua cho người khác).")
    public String suggestSize(
            @P("Mã sản phẩm (product_id) lấy từ search_products hoặc thẻ sản phẩm khách gửi") Integer productId,
            @P(value = "Chiều cao (cm) khách nói", required = false) Double heightCm,
            @P(value = "Cân nặng (kg) khách nói", required = false) Double weightKg,
            @P(value = "Vòng ngực (cm) khách nói", required = false) Double chestCm,
            @P(value = "Vòng eo (cm) khách nói", required = false) Double waistCm,
            @P(value = "Vòng hông (cm) khách nói", required = false) Double hipCm,
            @P(value = "Chiều dài bàn chân (cm) khách nói", required = false) Double footCm) {
        if (productId != null && productId > 0) productCard = productId;
        return run("suggest_size", () -> sizes.suggest(customerId, productId == null ? 0 : productId,
                new ChatSizeAdvice.Given(heightCm, weightKg, chestCm, waistCm, hipCm, footCm)));
    }

    @Tool(name = "get_promotions", value = "Xem khuyến mãi của cửa hàng: mã giảm giá khách đang chat còn dùng được (mức giảm, đơn tối thiểu, hạn) và các đợt giảm giá sản phẩm đang chạy kèm sản phẩm.")
    public String getPromotions() {
        return run("get_promotions", () -> {
            ObjectNode r = shopping.promotions(customerId);
            r.path("product_sales").forEach(s -> s.path("products").forEach(this::remember));
            return r;
        });
    }

    @Tool(name = "get_my_cart", value = "Xem giỏ hàng của chính khách đang chat: sản phẩm, màu / size, số lượng, giá đã trừ khuyến mãi, món hết hàng, tạm tính, và mã giảm giá dùng được với giỏ này (saves = số tiền giảm, need_more = còn thiếu bao nhiêu để dùng mã).")
    public String getMyCart() {
        return run("get_my_cart", () -> {
            ObjectNode r = shopping.cart(customerId);
            r.path("items").forEach(this::remember);
            return r;
        });
    }

    @Tool(name = "get_my_returns", value = "Xem các yêu cầu trả hàng của chính khách đang chat: trạng thái, sản phẩm, việc khách cần làm tiếp, lý do từ chối, số tiền đã hoàn.")
    public String getMyReturns() {
        return run("get_my_returns", () -> shopping.returns(customerId));
    }

    /** Ghi nhớ sản phẩm (product_id, name, in_stock) để gửi thẻ khi câu trả lời nêu tên. */
    private void remember(com.fasterxml.jackson.databind.JsonNode p) {
        found.putIfAbsent(p.path("product_id").asInt(), new Found(p.path("name").asText(), p.path("in_stock").asBoolean()));
    }

    /** IMMEDIATE: chuyển xong thì dừng luôn, không gọi lại mô hình; ChatBot gửi tin HANDOFF cho khách. */
    @Tool(name = "handoff_to_staff", value = "Chuyển cuộc trò chuyện cho nhân viên cửa hàng (khách muốn gặp người thật, khiếu nại, xin giảm giá, hoặc câu hỏi bạn không trả lời được).", returnBehavior = ReturnBehavior.IMMEDIATE)
    public String handoffToStaff(@P(value = "Lý do chuyển, ngắn gọn", required = false) String reason) {
        handedOff = true;
        return "{\"result\":\"Đã chuyển cho nhân viên\"}";
    }

    /** Lỗi trong công cụ không làm hỏng cả lượt trả lời: báo cho mô hình là không lấy được dữ liệu. */
    private static String run(String name, Supplier<ObjectNode> action) {
        try {
            return action.get().toString();
        } catch (RuntimeException e) {
            log.warn("Công cụ {} của trợ lý lỗi: {}", name, e.getMessage());
            return JSON.createObjectNode().put("error", "Không lấy được dữ liệu").toString();
        }
    }

    // ------------------------------------------------------------------ Tìm sản phẩm (SD3)

    /**
     * Tìm theo nghĩa (embedding) trước, rồi thêm kết quả tìm theo tên, bỏ trùng, tối đa {@link #MAX_PRODUCTS}. Kho tri
     * thức lỗi / chưa sẵn sàng thì chỉ còn tìm theo tên.
     */
    ObjectNode searchProductsJson(String query, Long maxPrice) {
        // Phần 1: tìm theo nghĩa trong kho tri thức ("đồ mặc đi biển"). Giá, tồn kho luôn đọc mới từ DB, không lấy từ kho tri thức
        ArrayNode out = JSON.createArrayNode();
        var prices = shopping.prices();
        java.util.Set<Long> seen = new java.util.HashSet<>();

        List<ChatKnowledge.Hit> hits;
        try {
            hits = knowledge.search(query.trim(), java.util.Set.of(ChatKnowledge.PRODUCT), 12);
        } catch (RuntimeException e) {
            log.warn("Tìm sản phẩm theo nghĩa lỗi, chỉ tìm theo tên: {}", e.getMessage());
            hits = List.of();
        }
        for (ChatKnowledge.Hit h : hits) {
            if (out.size() >= MAX_PRODUCTS) break;
            int id;
            try {
                // key của chunk: "3" hoặc "3#1", "3#2"... (nhiều chunk cùng sản phẩm thì chỉ lấy chunk điểm cao nhất)
                id = Integer.parseInt(ChatKnowledgeLoader.sourceKey(h.key()));
            } catch (NumberFormatException e) {
                continue;
            }
            if (seen.contains((long) id)) continue;
            Map<String, Object> p = shop.findProduct(id);
            if (p == null) continue; // đã ngừng bán sau lần đồng bộ gần nhất
            List<Map<String, Object>> variants = shop.findVariants(id);
            if (variants.isEmpty()) continue;
            long min = Long.MAX_VALUE, max = 0, stock = 0;
            for (Map<String, Object> v : variants) {
                long price = salePrice(prices, id, v.get("price"));
                min = Math.min(min, price);
                max = Math.max(max, price);
                stock += number(v.get("stock"));
            }
            if (maxPrice != null && min > maxPrice) continue;
            addProduct(out, id, String.valueOf(p.get("productName")), String.valueOf(p.get("categoryName")), min, max, stock);
            seen.add((long) id);
        }

        // Phần 2: bổ sung kết quả tìm theo tên
        // Tìm theo tên sản phẩm (khớp cả cụm). Tên thường không có màu ("giày màu đen" không ra gì), nên không có
        // kết quả thì bớt dần từ cuối: "giày màu" rồi "giày".
        String used = query.trim().replaceAll("\\s+", " ");
        List<Map<String, Object>> rows = shop.findProducts(used, null, null, 0, 12);
        String[] words = used.split(" ");
        for (int n = words.length - 1; n >= 1 && rows.isEmpty(); n--) {
            used = String.join(" ", java.util.Arrays.copyOf(words, n));
            rows = shop.findProducts(used, null, null, 0, 12);
        }
        boolean byName = false;
        for (Map<String, Object> p : rows) {
            if (out.size() >= MAX_PRODUCTS) break;
            long id = number(p.get("productId"));
            long min = salePrice(prices, (int) id, p.get("minPrice"));
            if (seen.contains(id) || (maxPrice != null && min > maxPrice)) continue;
            addProduct(out, id, String.valueOf(p.get("productName")), String.valueOf(p.get("categoryName")), min,
                    salePrice(prices, (int) id, p.get("maxPrice")), number(p.get("totalStock")));
            seen.add(id);
            byName = true;
        }

        ObjectNode result = JSON.createObjectNode();
        result.set("products", out);
        if (out.isEmpty()) result.put("note", "Không tìm thấy sản phẩm phù hợp");
        else if (byName && !used.equalsIgnoreCase(query.trim()))
            result.put("note", "Không có tên khớp đúng \"" + query.trim() + "\", đây là kết quả cho \"" + used
                    + "\". Màu / size của từng sản phẩm xem bằng get_product.");
        return result;
    }

    /** Thêm một sản phẩm vào kết quả và ghi nhớ để gửi thẻ. */
    private void addProduct(ArrayNode out, long id, String name, String category, long min, long max, long stock) {
        found.putIfAbsent((int) id, new Found(name, stock > 0));
        out.addObject()
                .put("product_id", id)
                .put("name", name)
                .put("category", category)
                .put("price_from", vnd(min))
                .put("price_to", vnd(max))
                .put("in_stock", stock > 0);
    }

    // ------------------------------------------------------------------ Tìm bằng ảnh khách gửi

    /** Kết quả bộ tìm bằng ảnh cho từng ảnh trong {@link #imageUrls}; ảnh lỗi thì chỉ ảnh đó báo error. */
    ObjectNode searchByImageJson() {
        ObjectNode result = JSON.createObjectNode();
        if (imageUrls.isEmpty()) return result.put("error", "Khách chưa gửi ảnh nào gần đây.");
        ArrayNode out = result.putArray("images");
        var prices = shopping.prices();
        java.util.Set<Integer> cards = new java.util.LinkedHashSet<>();
        for (String url : imageUrls) {
            ObjectNode n = out.addObject();
            ImageSearchResult r;
            try {
                r = images.search(url);
            } catch (ApiException e) {
                log.warn("Tìm bằng ảnh trong chat lỗi: {}", e.getMessage());
                n.put("error", e.getMessage());
                continue;
            }
            n.put("status", r.status());
            // Câu gốc của NOT_FOUND nói "xem các sản phẩm khác bên dưới" (viết cho trang tìm bằng ảnh), không hợp với chat
            n.put("message", "NOT_FOUND".equals(r.status()) ? "Shop chưa có mẫu này." : r.message());
            if (r.product() != null) {
                productCard = r.product().productId();
                ArrayNode colors = imageProduct(n.putObject("product"), r.product(), prices).putArray("colors");
                if (r.product().colors() != null)
                    for (var c : r.product().colors()) colors.addObject().put("color", c.color()).put("available", c.stock());
            }
            ArrayNode similar = n.putArray("similar_products");
            // Mô hình chỉ thấy đúng các sản phẩm được gửi thẻ, để lời nói và thẻ khớp nhau
            r.suggestions().stream().limit(MAX_CARDS).forEach(p -> {
                imageProduct(similar.addObject(), p, prices);
                if ("NOT_FOUND".equals(r.status()) || "SIMILAR".equals(r.status())) cards.add(p.productId());
            });
        }
        similarCards = List.copyOf(cards);
        return result;
    }

    /** Thông tin một sản phẩm tìm được bằng ảnh, giá đã trừ khuyến mãi. */
    private static ObjectNode imageProduct(ObjectNode n, ImageSearchResult.Product p, BiFunction<Integer, BigDecimal, SalePrice> prices) {
        n.put("product_id", p.productId()).put("name", p.productName()).put("category", p.categoryName());
        if (p.minPrice() != null) n.put("price_from", vnd(salePrice(prices, p.productId(), p.minPrice())));
        if (p.maxPrice() != null) n.put("price_to", vnd(salePrice(prices, p.productId(), p.maxPrice())));
        return n;
    }

    // ------------------------------------------------------------------ Chính sách / FAQ (SD4)

    /** Các đoạn chính sách / FAQ gần nghĩa nhất; không có hoặc lỗi thì trả toàn bộ FAQ + chính sách. */
    ObjectNode searchPoliciesJson(String query) {
        List<ChatKnowledge.Hit> hits;
        try {
            hits = knowledge.search(query, java.util.Set.of(ChatKnowledge.FAQ, ChatKnowledge.POLICY), 3);
        } catch (RuntimeException e) {
            log.warn("Tìm chính sách theo nghĩa lỗi, trả toàn bộ: {}", e.getMessage());
            hits = List.of();
        }
        ObjectNode result = JSON.createObjectNode();
        ArrayNode results = result.putArray("results");
        if (!hits.isEmpty()) {
            for (ChatKnowledge.Hit h : hits) results.add(h.content());
            return result;
        }
        for (var f : settings.faqs())
            if (f.answer() != null) results.add("Hỏi: " + f.question() + "\nĐáp: " + f.answer());
        for (String[] p : ChatKnowledge.policies(settings.workingHoursText())) results.add(p[1]);
        result.put("note", POLICY_FALLBACK_NOTE);
        return result;
    }

    // ------------------------------------------------------------------ Chi tiết sản phẩm

    /** Chi tiết một sản phẩm đang bán: mô tả, giá và tồn kho từng màu / size. */
    ObjectNode getProductJson(int productId) {
        Map<String, Object> p = productId > 0 ? shop.findProduct(productId) : null;
        if (p == null) return JSON.createObjectNode().put("error", "Không tìm thấy sản phẩm đang bán với mã này");
        ObjectNode out = JSON.createObjectNode()
                .put("product_id", productId)
                .put("name", String.valueOf(p.get("productName")))
                .put("category", String.valueOf(p.get("categoryName")))
                // Mô tả có thể là JSON {"v":1,...} của trang quản lý: đổi sang chữ, không đưa JSON / đường dẫn ảnh cho mô hình
                .put("description", shorten(ChatKnowledge.descriptionText(p.get("description") == null ? null : String.valueOf(p.get("description"))), 600));
        ArrayNode variants = out.putArray("variants");
        var prices = shopping.prices();
        for (Map<String, Object> v : shop.findVariants(productId)) {
            long original = number(v.get("price"));
            long price = salePrice(prices, productId, original);
            ObjectNode n = variants.addObject()
                    .put("size", String.valueOf(v.get("size")))
                    .put("color", String.valueOf(v.get("color")))
                    .put("price", vnd(price))
                    .put("available", number(v.get("stock")));
            if (price < original) n.put("original_price", vnd(original));
        }
        return out;
    }

    // ------------------------------------------------------------------ Đơn hàng (SD5, SD6)

    /** Trạng thái đơn -> chữ cho khách. */
    private static final Map<String, String> STATUS =
            Map.of(
                    "AWAITING_PAYMENT", "Chờ thanh toán", "PENDING_CONFIRMATION", "Chờ cửa hàng xác nhận",
                    "AWAITING_PICKUP", "Đã xác nhận, đang chuẩn bị giao", "SHIPPING", "Đang giao", "DELIVERED", "Đã giao",
                    "COMPLETED", "Hoàn thành", "CANCELLED", "Đã hủy", "REJECTED", "Bị từ chối", "EXPIRED", "Hết hạn thanh toán");
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("dd/MM/yyyy");
    private static final DateTimeFormatter MINUTE = DateTimeFormatter.ofPattern("HH:mm dd/MM/yyyy");

    /** Trạng thái giao hàng (shipment.status của chuyến giao đi) -> chữ cho khách. */
    private static final Map<String, String> SHIPMENT =
            Map.of(
                    "CREATED", "Đã tạo vận đơn", "AWAITING_PICKUP", "Chờ đơn vị vận chuyển lấy hàng",
                    "IN_TRANSIT", "Đơn vị vận chuyển đang giao", "DELIVERED", "Đã giao thành công",
                    "FAILED", "Giao không thành công", "RETURNING", "Đang hoàn về cửa hàng",
                    "RETURNED", "Đã hoàn về cửa hàng", "CANCELLED", "Vận đơn đã hủy");

    /** Trạng thái trong hành trình GHN -> chữ cho khách; trạng thái lạ giữ nguyên. */
    private static final Map<String, String> GHN_EVENT =
            Map.ofEntries(
                    Map.entry("ready_to_pick", "Chờ GHN đến lấy hàng"),
                    Map.entry("picking", "Nhân viên GHN đang đến lấy hàng"),
                    Map.entry("money_collect_picking", "Nhân viên GHN đang lấy hàng"),
                    Map.entry("picked", "GHN đã lấy hàng"),
                    Map.entry("storing", "Hàng đang ở kho GHN"),
                    Map.entry("transporting", "Đang luân chuyển giữa các kho GHN"),
                    Map.entry("sorting", "Đang phân loại tại kho GHN"),
                    Map.entry("delivering", "Nhân viên GHN đang giao đến bạn"),
                    Map.entry("money_collect_delivering", "Nhân viên GHN đang giao đến bạn"),
                    Map.entry("delivered", "Đã giao thành công"),
                    Map.entry("delivery_fail", "Giao không thành công"),
                    Map.entry("waiting_to_return", "Chờ hoàn hàng về cửa hàng"),
                    Map.entry("return", "Đang hoàn hàng về cửa hàng"),
                    Map.entry("return_transporting", "Đang hoàn hàng về cửa hàng"),
                    Map.entry("return_sorting", "Đang hoàn hàng về cửa hàng"),
                    Map.entry("returning", "Đang hoàn hàng về cửa hàng"),
                    Map.entry("return_fail", "Hoàn hàng không thành công"),
                    Map.entry("returned", "Đã hoàn hàng về cửa hàng"),
                    Map.entry("cancel", "Vận đơn đã bị hủy"),
                    Map.entry("exception", "Vận đơn gặp sự cố"),
                    Map.entry("damage", "Hàng bị hư hỏng"),
                    Map.entry("lost", "Hàng bị thất lạc"));

    /** Thời điểm UTC trong DB -> "HH:mm dd/MM/yyyy" giờ VN. */
    private static String vnMinute(LocalDateTime utc) {
        return utc.atOffset(ZoneOffset.UTC).atZoneSameInstant(ChatAutoReply.VN).format(MINUTE);
    }

    /** Thời điểm GHN (chuỗi ISO, ví dụ 2026-11-23T02:00:00Z) -> giờ VN; không đọc được thì "". */
    static String ghnTime(String iso) {
        if (iso == null || iso.isBlank()) return "";
        try {
            return java.time.OffsetDateTime.parse(iso.trim()).atZoneSameInstant(ChatAutoReply.VN).format(MINUTE);
        } catch (java.time.format.DateTimeParseException e) {
            return "";
        }
    }

    /** Tên đơn vị vận chuyển để nói với khách. */
    private static String carrierName(String carrier) {
        return "GHN".equals(carrier) ? "Giao Hàng Nhanh" : "SELF".equals(carrier) ? "Cửa hàng tự giao" : carrier;
    }

    /** Các trường chung của một đơn: trạng thái đơn, trạng thái giao hàng, đơn vị vận chuyển. */
    private static void putShipping(ObjectNode n, ChatRepository.RecentOrder o) {
        if (o.carrier() != null) n.put("carrier", carrierName(o.carrier()));
        if (o.trackingNumber() != null) n.put("tracking_number", o.trackingNumber());
        if (o.shipmentStatus() != null) n.put("shipping_status", SHIPMENT.getOrDefault(o.shipmentStatus(), o.shipmentStatus()));
        if (o.shipmentUpdatedAt() != null) n.put("shipping_updated", vnMinute(o.shipmentUpdatedAt()));
    }

    /** Hành trình giao một đơn của CHÍNH khách đang chat (customerId lấy từ cuộc chat). */
    ObjectNode trackOrderJson(String orderNumber) {
        String number = orderNumber == null ? "" : orderNumber.trim();
        if (number.isEmpty()) return JSON.createObjectNode().put("error", "Vui lòng cho biết mã đơn hàng cần tra.");
        var found = chats.ownOrder(customerId, number);
        if (found.isEmpty())
            return JSON.createObjectNode().put("error", "Không tìm thấy đơn " + number + " trong các đơn của bạn.");
        var o = found.get();
        ObjectNode out = JSON.createObjectNode()
                .put("order_number", o.orderNumber())
                .put("status", STATUS.getOrDefault(o.status(), o.status()));
        putShipping(out, o);

        if ("GHN".equals(o.carrier()) && o.trackingNumber() != null) {
            if (!ghn.isConfigured()) {
                out.put("note", NO_JOURNEY_NOTE);
                return out;
            }
            try {
                ArrayNode journey = JSON.createArrayNode();
                for (GhnClient.Step s : ghn.journey(o.trackingNumber()))
                    journey.addObject().put("time", ghnTime(s.time())).put("event", GHN_EVENT.getOrDefault(s.status(), s.status()));
                out.set("journey", journey);
            } catch (RuntimeException e) {
                log.warn("Không lấy được hành trình GHN {}: {}", o.trackingNumber(), e.getMessage());
                out.put("note", NO_JOURNEY_NOTE);
            }
        } else if ("SELF".equals(o.carrier())) {
            out.put("note", "Đơn do cửa hàng tự giao nên không có hành trình chi tiết.");
        } else {
            out.put("note", "Đơn chưa được giao cho đơn vị vận chuyển.");
        }
        return out;
    }

    /** Đơn còn đang xử lý (chưa hoàn thành / hủy); cùng danh sách với ChatRepository.activeOrders. */
    static final List<String> ACTIVE_STATUSES = List.of("AWAITING_PAYMENT", "PENDING_CONFIRMATION", "AWAITING_PICKUP", "SHIPPING", "DELIVERED");
    /** Tối đa bấy nhiêu đơn mỗi trạng thái / đơn đang xử lý; cộng thêm {@link #RECENT_ORDERS} đơn gần nhất. */
    static final int MAX_ORDERS = 10;
    static final int RECENT_ORDERS = 5;

    /**
     * Đơn của CHÍNH khách đang chat (không gửi SĐT / địa chỉ / email). status = null: mọi đơn đang xử lý (tối đa
     * {@link #MAX_ORDERS}) cộng {@link #RECENT_ORDERS} đơn gần nhất, bỏ trùng, mới nhất trước — để đơn đang giao không
     * bị các đơn mới hơn đã hủy đẩy ra ngoài. status có giá trị: chỉ các đơn ở trạng thái đó.
     */
    ObjectNode myOrdersJson(String status) {
        String filter = status == null ? "" : status.trim().toUpperCase(Locale.ROOT);
        List<ChatRepository.RecentOrder> orders;
        if (!filter.isEmpty()) {
            if (!STATUS.containsKey(filter))
                return JSON.createObjectNode().put("error", "Trạng thái không hợp lệ. Dùng một trong: " + String.join(", ", STATUS.keySet()));
            orders = chats.ordersWithStatus(customerId, List.of(filter), MAX_ORDERS);
        } else {
            Map<String, ChatRepository.RecentOrder> merged = new java.util.LinkedHashMap<>();
            for (var o : chats.ordersWithStatus(customerId, ACTIVE_STATUSES, MAX_ORDERS)) merged.put(o.orderNumber(), o);
            for (var o : chats.recentOrders(customerId, RECENT_ORDERS)) merged.putIfAbsent(o.orderNumber(), o);
            orders = merged.values().stream()
                    .sorted(java.util.Comparator.comparing(ChatRepository.RecentOrder::orderDate,
                            java.util.Comparator.nullsLast(java.util.Comparator.reverseOrder())))
                    .toList();
        }

        ArrayNode out = JSON.createArrayNode();
        for (var o : orders) {
            ObjectNode n = out.addObject()
                    .put("order_number", o.orderNumber())
                    .put("status", STATUS.getOrDefault(o.status(), o.status()))
                    .put("order_date", o.orderDate() == null ? "" : o.orderDate().atOffset(ZoneOffset.UTC).atZoneSameInstant(ChatAutoReply.VN).format(DAY))
                    .put("total", vnd(o.totalAmount()))
                    .put("items", o.items() == null ? "" : o.items().replace(" ()", "").replace("( ", "(").replace(" )", ")"));
            putShipping(n, o);
            if (o.cancelReason() != null && !o.cancelReason().isBlank()) n.put("cancel_reason", o.cancelReason());
            if (o.deliveredAt() != null)
                n.put("return_deadline", vnMinute(o.deliveredAt().plusDays(OrderRepository.RETURN_DAYS)));
        }
        ObjectNode result = JSON.createObjectNode();
        result.set("orders", out);
        if (!filter.isEmpty()) {
            result.put("filter", STATUS.get(filter));
            if (out.isEmpty()) result.put("note", "Khách không có đơn nào ở trạng thái " + STATUS.get(filter));
        } else if (out.isEmpty()) {
            result.put("note", "Khách chưa có đơn hàng online nào");
        } else {
            result.put("note", "Gồm mọi đơn đang xử lý và " + RECENT_ORDERS + " đơn gần nhất; đơn cũ hơn đã hoàn thành / hủy có thể không có trong danh sách.");
        }
        return result;
    }

    // ------------------------------------------------------------------ Tiện ích

    private static long number(Object o) {
        return o instanceof Number n ? n.longValue() : 0;
    }

    /** Giá sau khuyến mãi đang chạy của sản phẩm (không có khuyến mãi thì là giá gốc). */
    private static long salePrice(BiFunction<Integer, BigDecimal, SalePrice> prices, int productId, Object original) {
        return prices.apply(productId, BigDecimal.valueOf(number(original))).price().longValue();
    }

    /** 180000 -> "180.000 ₫" */
    static String vnd(long amount) {
        return NumberFormat.getNumberInstance(Locale.forLanguageTag("vi-VN")).format(amount) + " ₫";
    }

    /** Gộp khoảng trắng và cắt bớt cho ngắn, để không gửi thừa chữ cho mô hình. */
    private static String shorten(String s, int max) {
        String t = s.replaceAll("\\s+", " ").trim();
        return t.length() > max ? t.substring(0, max) + "…" : t;
    }
}
