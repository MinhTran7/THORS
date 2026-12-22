package com.thors.it;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.thors.module.account.entity.Account;
import com.thors.module.chat.ai.GeminiChat;
import com.thors.module.chat.ai.GeminiEmbeddings;
import com.thors.module.chat.service.ChatBot;
import com.thors.module.chat.service.ChatBotAccess;
import com.thors.module.chat.service.ChatImageSearch;
import com.thors.module.chat.service.ChatKnowledge;
import com.thors.module.chat.service.ChatShopping;
import com.thors.module.imagesearch.service.ImageSearchResult;
import com.thors.module.order.client.GhnClient;
import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.data.embedding.Embedding;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.data.message.ToolExecutionResultMessage;
import dev.langchain4j.data.message.UserMessage;
import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.exception.HttpException;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.embedding.EmbeddingModel;
import dev.langchain4j.model.output.Response;
import java.text.Normalizer;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.mock.web.MockMultipartFile;

/**
 * Integration test tab "Chat" (IT-CHAT-01..24) của Report-5.2_Integration Test: ChatController ↔ ChatService ↔
 * ChatAutoReply / ChatBot (AiServices thật của LangChain4j + ChatTools thật) ↔ ChatKnowledge / MySqlEmbeddingStore ↔
 * ChatRepository ↔ DB.
 *
 * <p>Đồ giả (theo cột Procedure / Pre-conditions của sheet): Gemini chat là {@link ScriptedGemini} (trả lời theo kịch
 * bản: gọi đúng công cụ của ChatTools rồi trả lời từ kết quả công cụ), Gemini embedding là {@link FakeEmbeddings}
 * (vector túi từ), kết quả tìm bằng ảnh là {@link FakeImageSearch}, GHN API là GhnClient giả, Cloudinary là uploader giả. Các bước chạy theo lịch (đồng bộ kho tri thức,
 * đỡ lời khi khách chờ lâu) được gọi trực tiếp.
 */
@Import({IntegrationTestBase.Fakes.class, ChatIntegrationTest.GeminiFakes.class})
class ChatIntegrationTest extends IntegrationTestBase {

    // ------------------------------------------------------------------ Gemini giả

    @TestConfiguration
    static class GeminiFakes {
        @Bean
        @Primary
        ScriptedGemini scriptedGemini() {
            return new ScriptedGemini();
        }

        @Bean
        @Primary
        FakeEmbeddings fakeEmbeddings() {
            return new FakeEmbeddings();
        }

        @Bean
        @Primary
        FakeImageSearch fakeImageSearch() {
            return new FakeImageSearch();
        }
    }

    /** Tìm bằng ảnh giả: không tải ảnh từ Cloudinary, không chạy mô hình; ghi lại link ảnh và trả kết quả đã đặt sẵn. */
    static class FakeImageSearch extends ChatImageSearch {
        final List<String> urls = new CopyOnWriteArrayList<>();
        volatile ImageSearchResult result;

        FakeImageSearch() {
            super(null);
        }

        @Override
        public ImageSearchResult search(String imageUrl) {
            urls.add(imageUrl);
            return result;
        }
    }

    /** Gemini chat giả: luôn "đã cấu hình"; broken = true giống API key sai (HTTP 400). */
    static class ScriptedGemini extends GeminiChat {
        volatile boolean broken;
        final AtomicInteger calls = new AtomicInteger();
        private final ChatModel model = new ChatModel() {
            @Override
            public ChatResponse doChat(ChatRequest request) {
                calls.incrementAndGet();
                if (broken) throw new HttpException(400, "API key not valid. Please pass a valid API key.");
                return ChatResponse.builder().aiMessage(next(request.messages())).build();
            }
        };

        ScriptedGemini() {
            super("", "gemini-test", "http://127.0.0.1:9");
        }

        @Override
        public boolean configured() {
            return true;
        }

        @Override
        public ChatModel model() {
            return model;
        }
    }

    static final ObjectMapper JSON = new ObjectMapper();
    static final Pattern ORDER_NUMBER = Pattern.compile("ORD-[A-Z0-9-]+");

    /** Kịch bản của "mô hình": lượt đầu chọn công cụ theo tin khách, lượt sau trả lời từ kết quả công cụ. */
    static AiMessage next(List<ChatMessage> messages) {
        int lastUser = -1;
        for (int i = 0; i < messages.size(); i++) if (messages.get(i) instanceof UserMessage) lastUser = i;
        String text = ((UserMessage) messages.get(lastUser)).singleText();
        String folded = fold(text);
        ToolExecutionResultMessage result = null;
        for (int i = lastUser + 1; i < messages.size(); i++)
            if (messages.get(i) instanceof ToolExecutionResultMessage r) result = r;

        try {
            if (result == null) {
                if (text.contains("[Khách gửi một ảnh]")) return call("search_by_image", "{}");
                if (folded.contains("nhan vien")) return call("handoff_to_staff", "{\"reason\":\"Khách muốn gặp nhân viên\"}");
                Matcher m = ORDER_NUMBER.matcher(text);
                if (m.find()) return call("track_order", "{\"orderNumber\":\"" + m.group() + "\"}");
                if (folded.contains("doi tra")) {
                    String injected = policyLine(text);
                    return injected != null ? AiMessage.from("Dạ, " + injected) : call("search_policies", "{\"query\":\"đổi trả\"}");
                }
                if (folded.contains("ao thun")) return call("search_products", "{\"query\":\"áo thun trắng\"}");
                return AiMessage.from("Dạ mình có thể giúp gì thêm cho bạn ạ?");
            }
            JsonNode r = JSON.readTree(result.text());
            switch (result.toolName()) {
                case "search_products" -> {
                    JsonNode products = r.path("products");
                    if (products.isEmpty()) return AiMessage.from("Dạ hiện shop chưa có sản phẩm này ạ.");
                    return call("get_product", "{\"productId\":" + products.get(0).path("product_id").asInt() + "}");
                }
                case "get_product" -> {
                    List<String> colors = new ArrayList<>();
                    String price = "";
                    for (JsonNode v : r.path("variants")) {
                        if (v.path("available").asInt() > 0) colors.add(v.path("color").asText());
                        price = v.path("price").asText();
                    }
                    return AiMessage.from("Dạ shop có " + r.path("name").asText() + " còn màu " + String.join(", ", colors)
                            + ", giá " + price + " ạ.");
                }
                case "search_by_image" -> {
                    return AiMessage.from("Dạ, " + r.path("images").get(0).path("message").asText());
                }
                case "track_order" -> {
                    if (r.has("error")) return AiMessage.from("Dạ, " + r.path("error").asText());
                    JsonNode journey = r.path("journey");
                    JsonNode last = journey.get(journey.size() - 1);
                    return AiMessage.from("Đơn " + r.path("order_number").asText() + " " + r.path("status").asText().toLowerCase()
                            + ". Mốc mới nhất: " + last.path("event").asText() + " lúc " + last.path("time").asText() + ".");
                }
                case "search_policies" -> {
                    for (JsonNode s : r.path("results"))
                        if (s.asText().contains("3 ngày")) return AiMessage.from("Dạ, " + s.asText());
                    return AiMessage.from("Dạ hiện mình chưa có thông tin này ạ.");
                }
                default -> {
                    return AiMessage.from("Dạ mình chưa trả lời được ạ.");
                }
            }
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /** Đoạn chính sách đổi trả mà RAG đã ghép vào tin của khách (nếu có). */
    static String policyLine(String text) {
        for (String line : text.split("\n")) if (line.contains("3 ngày") && line.contains("trả hàng")) return line.trim();
        return null;
    }

    static int callId;

    static AiMessage call(String tool, String arguments) {
        return AiMessage.from(ToolExecutionRequest.builder().id("call-" + (++callId)).name(tool).arguments(arguments).build());
    }

    static String fold(String s) {
        return Normalizer.normalize(s.toLowerCase(Locale.ROOT), Normalizer.Form.NFD).replaceAll("\\p{M}+", "").replace('đ', 'd');
    }

    /** Gemini embedding giả: vector túi từ (64 chiều) của chữ đã bỏ dấu; đếm số đoạn được gửi đi. */
    static class FakeEmbeddings extends GeminiEmbeddings {
        final AtomicInteger documents = new AtomicInteger();
        private final EmbeddingModel queries = new EmbeddingModel() {
            @Override
            public Response<List<Embedding>> embedAll(List<TextSegment> segments) {
                return Response.from(segments.stream().map(s -> Embedding.from(vector(s.text()))).toList());
            }
        };

        FakeEmbeddings() {
            super("", "http://127.0.0.1:9", "fake-embedding-001", 64);
        }

        @Override
        public boolean configured() {
            return true;
        }

        @Override
        public List<float[]> embedDocuments(List<TextSegment> chunks) {
            documents.addAndGet(chunks.size());
            return chunks.stream().map(c -> vector(c.text())).toList();
        }

        @Override
        public float[] embedQuery(String query) {
            return vector(query);
        }

        @Override
        public EmbeddingModel queryModel() {
            return queries;
        }

        static float[] vector(String text) {
            float[] v = new float[64];
            for (String w : fold(text).split("[^a-z0-9]+")) if (!w.isEmpty()) v[Math.floorMod(w.hashCode(), 64)] += 1;
            double n = 0;
            for (float x : v) n += x * x;
            n = Math.sqrt(n);
            if (n > 0) for (int i = 0; i < v.length; i++) v[i] = (float) (v[i] / n);
            return v;
        }
    }

    // ------------------------------------------------------------------ Dữ liệu

    @Autowired ScriptedGemini gemini;
    @Autowired FakeEmbeddings embeddings;
    @Autowired FakeImageSearch imageSearch;
    @Autowired ChatBot bot;
    @Autowired ChatKnowledge knowledge;
    @Autowired ChatShopping shopping;

    Account owner;
    Account family;
    Account customer;
    Account customerB;
    int whiteTee;
    int whiteTeeDetail;

    @BeforeEach
    void seed() {
        gemini.broken = false;
        owner = account("OWNER", "Chủ shop", "owner@example.com");
        family = account("FAMILY_MEMBER", "Người nhà", "family@example.com");
        customer = account("CUSTOMER", "Khách An", "an@example.com");
        customerB = account("CUSTOMER", "Khách Bình", "binh@example.com");
        // Trợ lý AI tắt, giờ làm việc cả ngày (từng TC tự đổi khi cần)
        setting("chatBotMode", "OFF");
        setting("chatOpenTime", "00:00");
        setting("chatCloseTime", "23:59");
        int ao = category("Áo", null);
        whiteTee = product(ao, "Áo thun trắng basic");
        whiteTeeDetail = variant(whiteTee, "M", "Trắng", 150_000, 5);
        productImage(whiteTee, CLOUD + "thors/products/ao-thun-trang.png");
    }

    void setting(String key, String value) {
        db.update("DELETE FROM website_setting WHERE setting_key = ?", key);
        db.update("INSERT INTO website_setting (setting_key, setting_value) VALUES (?, ?)", key, value);
    }

    /** Đơn online của khách; carrier / tracking != null thì có chuyến giao GHN. */
    int order(Account who, String number, String status, String tracking) {
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        int id = insert("INSERT INTO orders (order_number, order_type, user_id, order_date, order_status, payment_method,"
                        + " payment_status, items_amount, total_amount) VALUES (?, 'Online', ?, ?, ?, 'COD', 'UNPAID', 150000, 180000)",
                number, who.id(), now, status);
        insert("INSERT INTO order_item (order_id, detail_id, quantity, unit_price, product_name_snapshot, size_snapshot,"
                        + " color_snapshot) VALUES (?, ?, 1, 150000, 'Áo thun trắng basic', 'M', 'Trắng')",
                id, whiteTeeDetail);
        if (tracking != null)
            insert("INSERT INTO shipment (order_id, direction, carrier, tracking_number, status, created_at, updated_at)"
                            + " VALUES (?, 'OUTBOUND', 'GHN', ?, 'IN_TRANSIT', ?, ?)",
                    id, tracking, now, now);
        return id;
    }

    MockHttpServletResponse say(MockHttpSession s, Map<String, Object> body) throws Exception {
        return post("/api/chat/me/messages", body, s);
    }

    MockHttpServletResponse say(MockHttpSession s, String text) throws Exception {
        var r = say(s, Map.of("body", text));
        assertEquals(200, r.getStatus(), r.getContentAsString());
        return r;
    }

    JsonNode thread(MockHttpSession s) throws Exception {
        var r = get("/api/chat/me", s);
        assertEquals(200, r.getStatus(), r.getContentAsString());
        return body(r).path("messages");
    }

    List<String> sides(int customerId) {
        return db.queryForList("SELECT sender_side FROM chat_message WHERE customer_id = ? ORDER BY message_id",
                String.class, customerId);
    }

    List<String> bodies(int customerId, String side) {
        return db.queryForList("SELECT body FROM chat_message WHERE customer_id = ? AND sender_side = ? ORDER BY message_id",
                String.class, customerId, side);
    }

    JsonNode settings(MockHttpSession ownerSession) throws Exception {
        var r = get("/api/chat/settings", ownerSession);
        assertEquals(200, r.getStatus(), r.getContentAsString());
        return body(r);
    }

    // ------------------------------------------------------------------ Khách nhắn tin và tin tự động

    @Test
    @DisplayName("IT-CHAT-01: Tin đầu tiên của khách tạo cuộc trò chuyện và nhận tin chào")
    void itChat01() throws Exception {
        var s = login(customer);
        JsonNode sent = body(say(s, "Shop ơi"));
        assertEquals("CUSTOMER", sent.path("side").asText());
        assertEquals("Shop ơi", sent.path("body").asText());
        assertEquals(1, count("SELECT COUNT(*) FROM chat_message WHERE customer_id = ? AND sender_side = 'CUSTOMER'", customer.id()));

        JsonNode messages = thread(s);
        assertEquals(2, messages.size(), messages.toString());
        assertEquals("CUSTOMER", messages.get(0).path("side").asText());
        JsonNode greeting = messages.get(1);
        assertEquals("AUTO", greeting.path("side").asText());
        assertTrue(greeting.path("body").asText().startsWith("Cảm ơn bạn đã nhắn tin cho THORS!"), greeting.toString());
        assertEquals(0, greeting.path("senderId").asInt());
        assertTrue(greeting.path("senderName").isNull(), "Tin AUTO không hiện tên nhân viên");
    }

    @Test
    @DisplayName("IT-CHAT-02: Nhắn ngoài giờ nhận tin ngoài giờ, không lặp trong 3 giờ")
    void itChat02() throws Exception {
        var vn = ChatBotAccess.nowVn();
        String open = vn.plusHours(2).format(DateTimeFormatter.ofPattern("HH:00"));
        String close = vn.plusHours(3).format(DateTimeFormatter.ofPattern("HH:00"));
        assertEquals(200, put("/api/chat/settings", Map.of("chatOpenTime", open, "chatCloseTime", close), login(owner)).getStatus());
        // Khách đã nhắn 1 giờ trước (nên không được chào lại)
        db.update("INSERT INTO chat_message (customer_id, sender_id, sender_side, body, created_at) VALUES (?, ?, 'CUSTOMER', 'Hôm qua', ?)",
                customer.id(), customer.id(), LocalDateTime.now(ZoneOffset.UTC).minusHours(1));

        var s = login(customer);
        say(s, "Còn size M không?");
        say(s, "Shop ơi?");
        assertEquals(List.of("CUSTOMER", "CUSTOMER", "AUTO", "CUSTOMER"), sides(customer.id()));
        assertEquals(List.of("Hiện cửa hàng đang ngoài giờ làm việc (" + open + " – " + close
                + "). Chúng tôi sẽ trả lời bạn ngay khi mở cửa nhé!"), bodies(customer.id(), "AUTO"));
    }

    @Test
    @DisplayName("IT-CHAT-03: Gửi ảnh và thẻ đơn hàng")
    void itChat03() throws Exception {
        int orderId = order(customer, "ORD-IT-301", "PENDING_CONFIRMATION", null);
        var s = login(customer);
        var file = new MockMultipartFile("file", "anh.png", "image/png", png(600));
        assertTrue(file.getSize() > 1_000_000, "Ảnh ~1 MB: " + file.getSize());
        var up = send(multipart("/api/chat/upload").file(file), s);
        assertEquals(200, up.getStatus(), up.getContentAsString());
        String url = body(up).path("url").asText();
        assertTrue(url.startsWith("https://res.cloudinary.com/") && url.contains("/thors/chat/"), url);

        Map<String, Object> msg = new HashMap<>();
        msg.put("imageUrl", url);
        msg.put("orderId", orderId);
        assertEquals(200, say(s, msg).getStatus());

        JsonNode m = thread(s).get(0);
        assertEquals(url, m.path("imageUrl").asText());
        JsonNode card = m.path("order");
        assertEquals("ORD-IT-301", card.path("orderNumber").asText());
        assertEquals("PENDING_CONFIRMATION", card.path("status").asText());
        assertEquals(180_000, card.path("totalAmount").asLong());
    }

    @Test
    @DisplayName("IT-CHAT-04: Không đính kèm đơn của khách khác")
    void itChat04() throws Exception {
        int ofB = order(customerB, "ORD-IT-401", "PENDING_CONFIRMATION", null);
        error(say(login(customer), Map.of("orderId", ofB)), 400, "ORDER_NOT_FOUND", "Không tìm thấy đơn hàng này của khách.");
        assertEquals(0, count("SELECT COUNT(*) FROM chat_message"));
    }

    @Test
    @DisplayName("IT-CHAT-05: Link ảnh ngoài Cloudinary bị từ chối")
    void itChat05() throws Exception {
        error(say(login(customer), Map.of("imageUrl", "https://example.com/a.jpg")), 400, "IMAGE_URL",
                "Ảnh không hợp lệ, vui lòng tải ảnh lên lại.");
        assertEquals(0, count("SELECT COUNT(*) FROM chat_message"));
    }

    @Test
    @DisplayName("IT-CHAT-06: Bấm câu hỏi \"Đơn hàng của tôi tới đâu rồi?\"")
    void itChat06() throws Exception {
        order(customer, "ORD-IT-601", "SHIPPING", "GHN601");
        var s = login(customer);
        var faqs = get("/api/chat/me/faq", s);
        assertEquals(200, faqs.getStatus());
        assertEquals("orders", body(faqs).get(0).path("id").asText());

        var r = post("/api/chat/me/faq", Map.of("id", "orders"), s);
        assertEquals(200, r.getStatus(), r.getContentAsString());
        JsonNode pair = body(r);
        assertEquals(2, pair.size());
        assertEquals("CUSTOMER", pair.get(0).path("side").asText());
        assertEquals("FAQ", pair.get(1).path("side").asText());
        assertTrue(pair.get(1).path("body").asText().contains("ORD-IT-601: đang được giao đến bạn (Giao Hàng Nhanh, mã vận đơn GHN601)"),
                pair.get(1).toString());
        Integer orderId = db.queryForObject("SELECT order_id FROM orders WHERE order_number = 'ORD-IT-601'", Integer.class);
        assertEquals(1, pair.get(1).path("mentionedOrders").size());
        assertEquals(orderId, pair.get(1).path("mentionedOrders").get(0).path("id").asInt(), "Kèm thẻ đơn được nhắc");
        assertEquals("SHIPPING", pair.get(1).path("mentionedOrders").get(0).path("status").asText());
    }

    @Test
    @DisplayName("IT-CHAT-07: Câu hỏi thường gặp đã bị xóa")
    void itChat07() throws Exception {
        var s = login(customer);
        assertTrue(body(get("/api/chat/me/faq", s)).toString().contains("faq-0"), "Danh sách cũ có faq-0");
        assertEquals(200, put("/api/chat/settings", Map.of("chatFaq", ""), login(owner)).getStatus());
        error(post("/api/chat/me/faq", Map.of("id", "faq-0"), s), 404, "FAQ_NOT_FOUND",
                "Câu hỏi này không còn, vui lòng tải lại khung chat.");
    }

    // ------------------------------------------------------------------ Cửa hàng xem và trả lời

    @Test
    @DisplayName("IT-CHAT-08: Danh sách cuộc trò chuyện và số chưa đọc")
    void itChat08() throws Exception {
        var a = login(customer);
        say(a, "Shop ơi");
        say(a, "Còn hàng không?");
        say(login(customerB), "Cho mình hỏi");
        var o = login(owner);

        var status = get("/api/chat/status", o);
        assertEquals(200, status.getStatus());
        assertEquals(2, body(status).path("unread").asInt());

        JsonNode found = body(get("/api/chat/conversations?q=" + "Khách An", o));
        assertEquals(1, found.size(), found.toString());
        JsonNode c = found.get(0);
        assertEquals(customer.id(), c.path("customerId").asInt());
        assertEquals(2, c.path("unread").asInt());
        assertEquals(string("SELECT body FROM chat_message WHERE customer_id = ? ORDER BY message_id DESC LIMIT 1", customer.id()),
                c.path("lastText").asText());

        JsonNode all = body(get("/api/chat/conversations", o));
        assertEquals(List.of(customerB.id(), customer.id()),
                List.of(all.get(0).path("customerId").asInt(), all.get(1).path("customerId").asInt()), "Tin mới nhất trước");
    }

    @Test
    @DisplayName("IT-CHAT-09: Cửa hàng trả lời và khách thấy \"đã xem\"")
    void itChat09() throws Exception {
        var a = login(customer);
        long lastOfCustomer = body(say(a, "Áo này còn không shop?")).path("id").asLong();
        var o = login(owner);
        int id = customer.id();

        var t = get("/api/chat/conversations/" + id, o);
        assertEquals(200, t.getStatus());
        assertEquals(200, post("/api/chat/conversations/" + id + "/read", Map.of("upTo", lastOfCustomer), o).getStatus());
        var r = post("/api/chat/conversations/" + id + "/messages", Map.of("body", "Dạ còn ạ"), o);
        assertEquals(200, r.getStatus(), r.getContentAsString());
        assertEquals("STORE", body(r).path("side").asText());

        var mine = get("/api/chat/me", a);
        JsonNode th = body(mine);
        JsonNode reply = null;
        for (JsonNode m : th.path("messages")) if ("Dạ còn ạ".equals(m.path("body").asText())) reply = m;
        assertNotNull(reply, th.toString());
        assertEquals(0, reply.path("senderId").asInt());
        assertTrue(reply.path("senderName").isNull());
        assertEquals(lastOfCustomer, th.path("otherLastReadId").asLong());
    }

    @Test
    @DisplayName("IT-CHAT-10: Khách không vào được trang chat của cửa hàng")
    void itChat10() throws Exception {
        error(get("/api/chat/conversations", login(customer)), 403, "FORBIDDEN", "Yêu cầu không hợp lệ hoặc không có quyền truy cập.");
    }

    @Test
    @DisplayName("IT-CHAT-11: Ảnh quá 5MB bị từ chối")
    void itChat11() throws Exception {
        var file = new MockMultipartFile("file", "big.png", "image/png", new byte[6 * 1024 * 1024]);
        error(send(multipart("/api/chat/upload").file(file), login(owner)), 400, "FILE_TOO_LARGE", "Ảnh tối đa 5MB.");
        verify(uploader, never()).upload(any(), anyMap());
    }

    // ------------------------------------------------------------------ Cài đặt tin tự động và trợ lý AI

    @Test
    @DisplayName("IT-CHAT-12: Owner lưu cài đặt, đọc lại đúng")
    void itChat12() throws Exception {
        var o = login(owner);
        Map<String, Object> values = Map.of("chatGreeting", "Xin chào", "chatOpenTime", "07:30", "chatBotMode", "ALWAYS",
                "chatBotWaitMinutes", "5");
        assertEquals(200, put("/api/chat/settings", values, o).getStatus());

        JsonNode s = settings(o);
        values.forEach((k, v) -> assertEquals(v, s.path(k).asText(), k));
        assertEquals("true", s.path("botConfigured").asText());
        values.forEach((k, v) -> assertEquals(v, string("SELECT setting_value FROM website_setting WHERE setting_key = ?", k), k));
    }

    @Test
    @DisplayName("IT-CHAT-13: Giờ làm việc sai định dạng")
    void itChat13() throws Exception {
        var o = login(owner);
        error(put("/api/chat/settings", Map.of("chatOpenTime", "25:00"), o), 400, "VALIDATION",
                "Giờ làm việc phải có dạng HH:mm (ví dụ 08:00).");
        assertEquals("00:00", settings(o).path("chatOpenTime").asText());
    }

    @Test
    @DisplayName("IT-CHAT-14: Family Member không sửa được cài đặt")
    void itChat14() throws Exception {
        error(put("/api/chat/settings", Map.of("chatGreeting", "Hi"), login(family)), 403, "FORBIDDEN",
                "Yêu cầu không hợp lệ hoặc không có quyền truy cập.");
        assertEquals(0, count("SELECT COUNT(*) FROM website_setting WHERE setting_key = 'chatGreeting'"));
    }

    // ------------------------------------------------------------------ Trợ lý AI

    @Test
    @DisplayName("IT-CHAT-15: Đồng bộ kho tri thức tạo embedding")
    void itChat15() throws Exception {
        knowledge.sync();
        for (String type : List.of("PRODUCT", "FAQ", "POLICY"))
            assertTrue(count("SELECT COUNT(*) FROM chat_knowledge WHERE source_type = ? AND embedding IS NOT NULL"
                    + " AND LENGTH(content_hash) = 64", type) > 0, type);
        assertEquals(1, count("SELECT COUNT(*) FROM chat_knowledge WHERE source_type = 'PRODUCT' AND source_key = ?",
                String.valueOf(whiteTee)));

        int sent = embeddings.documents.get();
        ChatKnowledge.SyncResult again = knowledge.sync();
        assertEquals(0, again.embedded(), "Không tạo lại embedding cho đoạn không đổi");
        assertEquals(sent, embeddings.documents.get());
    }

    @Test
    @DisplayName("IT-CHAT-16: Trợ lý trả lời câu hỏi sản phẩm kèm thẻ sản phẩm")
    void itChat16() throws Exception {
        knowledge.sync();
        setting("chatBotMode", "ALWAYS");
        var s = login(customer);
        say(s, "Shop có áo thun trắng không?");
        ChatBotAccess.drain(bot);

        JsonNode bot = null;
        for (JsonNode m : thread(s)) if ("BOT".equals(m.path("side").asText())) bot = m;
        assertNotNull(bot, "Có tin BOT");
        String text = bot.path("body").asText();
        assertTrue(text.contains("Áo thun trắng basic") && text.contains("150.000 ₫"), text);
        assertFalse(text.contains("product_id") || text.contains("**") || text.contains("#"), text);
        assertEquals(whiteTee, bot.path("product").path("id").asInt(), "Thẻ sản phẩm đang bán");
        assertEquals(150_000, bot.path("product").path("minPrice").asLong());
    }

    @Test
    @DisplayName("IT-CHAT-17: Trợ lý tra hành trình đơn GHN của chính khách")
    void itChat17() throws Exception {
        setting("chatBotMode", "ALWAYS");
        order(customer, "ORD-IT-17A", "SHIPPING", "GHN17A");
        order(customerB, "ORD-IT-17B", "SHIPPING", "GHN17B");
        when(ghn.journey("GHN17A")).thenReturn(List.of(
                new GhnClient.Step("picked", "2026-12-13T01:00:00Z"),
                new GhnClient.Step("delivering", "2026-12-13T03:00:00Z")));
        var s = login(customer);

        say(s, "Đơn ORD-IT-17A của mình tới đâu rồi?");
        ChatBotAccess.drain(bot);
        List<String> answers = bodies(customer.id(), "BOT");
        assertEquals(1, answers.size(), sides(customer.id()).toString());
        assertTrue(answers.get(0).contains("Nhân viên GHN đang giao đến bạn lúc 10:00 13/12/2026"), answers.get(0));

        say(s, "Còn đơn ORD-IT-17B thì sao?");
        ChatBotAccess.drain(bot);
        answers = bodies(customer.id(), "BOT");
        assertEquals(2, answers.size());
        String second = answers.get(1);
        assertTrue(second.contains("Không tìm thấy đơn ORD-IT-17B trong các đơn của bạn"), second);
        assertFalse(second.contains("GHN17B") || second.contains("đang giao"), second);
        for (JsonNode m : thread(s))
            assertFalse(m.path("mentionedOrders").toString().contains("ORD-IT-17B"), "Đơn của khách khác không được gắn link / thẻ: " + m);
    }

    @Test
    @DisplayName("IT-CHAT-18: Khách muốn gặp nhân viên: chuyển và trợ lý im lặng")
    void itChat18() throws Exception {
        setting("chatBotMode", "ALWAYS");
        var s = login(customer);
        say(s, "Cho mình gặp nhân viên");
        ChatBotAccess.drain(bot);
        assertEquals(List.of("Mình đã chuyển câu hỏi của bạn cho nhân viên cửa hàng. Nhân viên sẽ trả lời bạn sớm nhất có thể nhé!"),
                bodies(customer.id(), "HANDOFF"));

        int calls = gemini.calls.get();
        say(s, "Alo");
        ChatBotAccess.drain(bot);
        assertEquals(0, bodies(customer.id(), "BOT").size(), "Không có tin BOT mới");
        assertEquals(calls, gemini.calls.get(), "Không gọi Gemini");
    }

    @Test
    @DisplayName("IT-CHAT-19: Nhân viên vừa trả lời thì trợ lý không chen ngang")
    void itChat19() throws Exception {
        var s = login(customer);
        say(s, "Shop ơi"); // trợ lý đang tắt
        var o = login(owner);
        assertEquals(200, post("/api/chat/conversations/" + customer.id() + "/messages", Map.of("body", "Dạ shop nghe ạ"), o)
                .getStatus());
        setting("chatBotMode", "ALWAYS");

        say(s, "Áo thun trắng còn size M không?");
        ChatBotAccess.drain(bot);
        assertEquals(0, bodies(customer.id(), "BOT").size());
        assertTrue(settings(o).path("botLastEvent").asText()
                .contains("không trả lời ngay vì nhân viên vừa trả lời trong 30 phút"));
    }

    @Test
    @DisplayName("IT-CHAT-20: Trợ lý trả lời thay khi khách chờ quá thời gian")
    void itChat20() throws Exception {
        knowledge.sync();
        setting("chatBotMode", "AWAY");
        setting("chatBotWaitMinutes", "2");
        var s = login(customer);
        var sentAt = ChatBotAccess.nowVn();
        say(s, "Cho mình hỏi đổi trả hàng thế nào?");
        ChatBotAccess.drain(bot);
        assertEquals(List.of("CUSTOMER", "AUTO"), sides(customer.id()), "Bước 2 chỉ có tin AUTO");

        ChatBotAccess.answerWaiting(bot, sentAt.plusMinutes(3));
        ChatBotAccess.drain(bot);
        List<String> answers = bodies(customer.id(), "BOT");
        assertEquals(1, answers.size(), sides(customer.id()) + " / botLastEvent: " + bot.lastEvent());
        assertTrue(answers.get(0).contains("3 ngày"), answers.get(0));

        ChatBotAccess.answerWaiting(bot, sentAt.plusMinutes(4));
        ChatBotAccess.drain(bot);
        assertEquals(1, bodies(customer.id(), "BOT").size(), "Không trả lời lặp");
    }

    @Test
    @DisplayName("IT-CHAT-21: Gemini lỗi thì quay về tin tự động")
    void itChat21() throws Exception {
        gemini.broken = true;
        setting("chatBotMode", "ALWAYS");
        var s = login(customer);
        assertEquals(200, say(s, Map.of("body", "Shop ơi")).getStatus());
        ChatBotAccess.drain(bot);

        assertEquals(List.of("CUSTOMER", "AUTO"), sides(customer.id()));
        assertTrue(bodies(customer.id(), "AUTO").get(0).startsWith("Cảm ơn bạn đã nhắn tin cho THORS!"));
        String event = settings(login(owner)).path("botLastEvent").asText();
        assertTrue(event.contains("lỗi") && event.contains("HTTP 400"), event);
    }

    @Test
    @DisplayName("IT-CHAT-22: Câu hỏi thường gặp đã trả lời thì trợ lý không trả lời lại; tin hỏi trước đó vẫn được trả lời thay")
    void itChat22() throws Exception {
        knowledge.sync();
        setting("chatBotMode", "AWAY");
        setting("chatBotWaitMinutes", "2");
        setting("chatOpenTime", "00:00");
        setting("chatCloseTime", "00:00"); // mở cả ngày: trợ lý không trả lời ngay
        var s = login(customer);
        var start = ChatBotAccess.nowVn();
        assertEquals(200, post("/api/chat/me/faq", Map.of("id", "faq-0"), s).getStatus());
        ChatBotAccess.answerWaiting(bot, start.plusMinutes(3));
        ChatBotAccess.drain(bot);
        assertEquals(List.of("CUSTOMER", "FAQ"), sides(customer.id()));

        say(s, "Cho mình hỏi đổi trả hàng thế nào?");
        assertEquals(200, post("/api/chat/me/faq", Map.of("id", "faq-0"), s).getStatus());
        ChatBotAccess.answerWaiting(bot, start.plusMinutes(4));
        ChatBotAccess.drain(bot);
        List<String> answers = bodies(customer.id(), "BOT");
        assertEquals(1, answers.size(), sides(customer.id()) + " / " + bot.lastEvent());
        assertTrue(answers.get(0).contains("3 ngày"), answers.get(0));
    }

    @Test
    @DisplayName("IT-CHAT-23: Khách gửi ảnh, shop chưa có mẫu này thì trợ lý gửi thẻ mẫu gần giống")
    void itChat23() throws Exception {
        setting("chatBotMode", "ALWAYS");
        imageSearch.urls.clear();
        imageSearch.result = new ImageSearchResult("NOT_FOUND", "Shop chưa có mẫu này. Bạn có thể xem các sản phẩm khác bên dưới.",
                null, null, List.of(new ImageSearchResult.Product(whiteTee, "Áo thun trắng basic", "Áo", null, null, null, 0.7, null)), "Áo");
        var s = login(customer);
        var up = send(multipart("/api/chat/upload").file(new MockMultipartFile("file", "anh.png", "image/png", png(50))), s);
        assertEquals(200, up.getStatus(), up.getContentAsString());
        String url = body(up).path("url").asText();
        assertEquals(200, say(s, Map.of("imageUrl", url)).getStatus());
        ChatBotAccess.drain(bot);

        assertEquals(List.of(url), imageSearch.urls, "Tìm đúng ảnh khách vừa gửi");
        JsonNode messages = thread(s);
        assertEquals(List.of("CUSTOMER", "BOT", "BOT"), sides(customer.id()), bot.lastEvent());
        assertEquals("Dạ, Shop chưa có mẫu này.", messages.get(1).path("body").asText());
        assertTrue(messages.get(2).path("body").isNull(), "Tin thứ hai chỉ có thẻ sản phẩm");
        assertEquals(whiteTee, messages.get(2).path("product").path("id").asInt());
        assertEquals(150_000, messages.get(2).path("product").path("minPrice").asLong());

        say(s, "Vậy à shop");
        ChatBotAccess.drain(bot);
        assertEquals(List.of("CUSTOMER", "BOT", "BOT", "CUSTOMER", "BOT"), sides(customer.id()), "Hỏi tiếp không gửi lại thẻ");
    }

    int promotion(String name, String scope, int percent, int minOrder) {
        var now = java.time.LocalDateTime.now(java.time.ZoneId.of("Asia/Ho_Chi_Minh"));
        return insert("INSERT INTO promotion (name, discount_type, discount_value, min_order_value, apply_scope, start_date,"
                        + " end_date, status, created_by) VALUES (?, 'PERCENT', ?, ?, ?, ?, ?, 'ACTIVE', ?)",
                name, percent, minOrder, scope, now.minusDays(1), now.plusDays(5), owner.id());
    }

    @Test
    @DisplayName("IT-CHAT-24: Trợ lý đọc khuyến mãi, giỏ hàng và yêu cầu trả hàng của chính khách")
    void itChat24() throws Exception {
        int sale = promotion("Sale áo thun", "PRODUCT", 10, 0);
        db.update("INSERT INTO promotion_product (promotion_id, product_id) VALUES (?, ?)", sale, whiteTee);
        promotion("GIAM20", "ORDER", 20, 200_000);
        promotion("DONLON", "ORDER", 30, 500_000);
        insert("INSERT INTO cart_item (user_id, detail_id, quantity) VALUES (?, ?, 2)", customer.id(), whiteTeeDetail);

        JsonNode promos = shopping.promotions(customer.id());
        assertEquals(2, promos.path("vouchers").size(), promos.toString());
        JsonNode onSale = promos.path("product_sales").get(0).path("products").get(0);
        assertEquals("135.000 ₫", onSale.path("price_from").asText());
        assertEquals("150.000 ₫", onSale.path("original_price_from").asText());

        JsonNode cart = shopping.cart(customer.id());
        assertEquals("270.000 ₫", cart.path("subtotal").asText(), cart.toString());
        for (JsonNode v : cart.path("vouchers")) {
            if ("GIAM20".equals(v.path("name").asText())) assertEquals("54.000 ₫", v.path("saves").asText());
            else assertEquals("230.000 ₫", v.path("need_more").asText());
        }
        assertTrue(shopping.cart(customerB.id()).path("items").isEmpty(), "Không thấy giỏ của khách khác");

        int order = order(customer, "ORD-IT-24", "DELIVERED", null);
        int item = count("SELECT order_item_id FROM order_item WHERE order_id = ?", order);
        int rr = insert("INSERT INTO return_request (order_id, request_type, reason, status, created_by, requested_at)"
                + " VALUES (?, 'RETURN', 'Chật', 'APPROVED', ?, ?)", order, customer.id(), java.time.LocalDateTime.now());
        insert("INSERT INTO return_request_item (return_request_id, order_item_id, quantity_returned, refund_amount)"
                + " VALUES (?, ?, 1, 150000)", rr, item);
        JsonNode mine = shopping.returns(customer.id()).path("returns");
        assertEquals(1, mine.size());
        assertEquals("ORD-IT-24", mine.get(0).path("order_number").asText());
        assertEquals("Cửa hàng đã duyệt", mine.get(0).path("status").asText());
        assertTrue(mine.get(0).path("next_step").asText().contains("mã vận đơn"));
        assertFalse(mine.get(0).has("refunded"), "Chưa hoàn tất thì không nói đã hoàn tiền");
        assertTrue(shopping.returns(customerB.id()).path("returns").isEmpty(), "Không thấy phiếu của khách khác");
    }
}
