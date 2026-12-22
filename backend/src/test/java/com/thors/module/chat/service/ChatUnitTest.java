package com.thors.module.chat.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.cloudinary.Cloudinary;
import com.cloudinary.Uploader;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.thors.common.ApiException;
import com.thors.module.account.entity.Account;
import com.thors.module.cart.service.CartService;
import com.thors.module.chat.ai.GeminiChat;
import com.thors.module.chat.ai.GeminiEmbeddings;
import com.thors.module.chat.ai.GeminiException;
import com.thors.module.chat.dto.ChatViews.ConversationSummary;
import com.thors.module.chat.dto.ChatViews.Message;
import com.thors.module.chat.dto.ChatViews.OrderCard;
import com.thors.module.chat.dto.ChatViews.ProductCard;
import com.thors.module.chat.dto.ChatViews.SendRequest;
import com.thors.module.chat.dto.ChatViews.Status;
import com.thors.module.chat.dto.ChatViews.Thread;
import com.thors.module.chat.repository.ChatKnowledgeRepository;
import com.thors.module.chat.repository.ChatKnowledgeRepository.ProductDoc;
import com.thors.module.chat.repository.ChatRepository;
import com.thors.module.chat.repository.ChatRepository.ActiveOrder;
import com.thors.module.chat.repository.ChatRepository.Conversation;
import com.thors.module.chat.repository.ChatRepository.RecentOrder;
import com.thors.module.chat.repository.ChatRepository.Waiting;
import com.thors.module.chat.repository.MySqlEmbeddingStore;
import com.thors.module.fitting.dto.BodyProfileRequest;
import com.thors.module.fitting.dto.SizeGuide;
import com.thors.module.fitting.dto.SizeRecommendation;
import com.thors.module.fitting.entity.BodyProfile;
import com.thors.module.fitting.entity.SizeChartRow;
import com.thors.module.fitting.repository.BodyProfileRepository;
import com.thors.module.fitting.service.SizeGuideService;
import com.thors.module.imagesearch.service.ImageSearchResult;
import com.thors.module.imagesearch.service.ImageSearchService;
import com.thors.module.order.client.GhnClient;
import com.thors.module.promotion.dto.VoucherView;
import com.thors.module.promotion.entity.Promotion;
import com.thors.module.promotion.repository.PromotionRepository;
import com.thors.module.promotion.service.PricingService;
import com.thors.module.promotion.service.PromotionService;
import com.thors.module.promotion.service.ShopTime;
import com.thors.module.returns.dto.ReturnRequestResponse;
import com.thors.module.returns.repository.ReturnRepository;
import com.thors.module.shop.repository.ShopRepository;
import com.thors.module.website.WebsiteSettingRepository;
import dev.langchain4j.agent.tool.ToolExecutionRequest;
import dev.langchain4j.agent.tool.ToolSpecification;
import dev.langchain4j.data.document.Metadata;
import dev.langchain4j.data.embedding.Embedding;
import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.data.message.ChatMessage;
import dev.langchain4j.data.message.ToolExecutionResultMessage;
import dev.langchain4j.data.segment.TextSegment;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import dev.langchain4j.model.embedding.EmbeddingModel;
import dev.langchain4j.model.output.Response;
import dev.langchain4j.store.embedding.EmbeddingMatch;
import dev.langchain4j.store.embedding.EmbeddingSearchResult;
import java.io.IOException;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import java.util.stream.IntStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.mockito.ArgumentCaptor;
import org.springframework.mock.web.MockMultipartFile;

/**
 * Unit test cho chức năng "Chat" (ChatService, ChatAutoReply, ChatBot, ChatKnowledge, ChatTools), viết theo sheet
 * "Chat" của Report-5.1_Unit Test (UTC-CHAT-001..206). Mỗi test mang đúng mã Test Case ID trong sheet.
 */
@DisplayName("Chat - Unit Test")
class ChatUnitTest {

    // ------------------------------------------------------------------ Dữ liệu dùng chung

    static final LocalDateTime AT = LocalDateTime.of(2026, 12, 1, 8, 0);
    static final ObjectMapper JSON = new ObjectMapper();
    static final String GREETING =
            "Cảm ơn bạn đã nhắn tin cho THORS! Cửa hàng đã nhận được tin nhắn và sẽ trả lời bạn sớm nhất có thể.";
    static final String AWAY =
            "Hiện cửa hàng đang ngoài giờ làm việc (08:00 – 22:00). Chúng tôi sẽ trả lời bạn ngay khi mở cửa nhé!";
    static final String NOT_READY = "Chức năng chat chưa sẵn sàng (database chưa chạy migration 2026-11-20_chat.sql).";
    static final String ONLY_CUSTOMER = "Chỉ khách hàng dùng được khung chat này.";
    static final String ONLY_STORE = "Chỉ cửa hàng xem được tin nhắn của khách.";
    static final String NO_ACTIVE_ORDER =
            "Hiện bạn không có đơn hàng nào đang xử lý. Bạn có thể xem lại các đơn đã đặt trong mục Đơn hàng.";

    static Account account(int id, String role, String fullName) {
        return new Account(id, role, fullName, "$2a$10$hash", "user" + id + "@shop.com", null, null,
                "ACTIVE", AT, AT, null, 0, null);
    }

    static Account customer() {
        return account(20, "CUSTOMER", "Nguyễn Văn A");
    }

    static Account owner() {
        return account(2, "OWNER", "Chủ Shop");
    }

    static Account family() {
        return account(3, "FAMILY_MEMBER", "Người Nhà");
    }

    static Account admin() {
        return account(1, "ADMIN", "Admin");
    }

    static void api(int status, String code, String message, Executable call) {
        ApiException e = assertThrows(ApiException.class, call);
        assertEquals(status, e.status);
        assertEquals(code, e.code);
        assertEquals(message, e.getMessage());
    }

    static Message msg(long id, String side, int senderId, String senderName, String body) {
        return new Message(id, side, senderId, senderName, body, null, null, null, AT);
    }

    static Conversation conv5() {
        return new Conversation(5, 20, 0, 0);
    }

    /** Bảng website_setting trong bộ nhớ: saveAll ghi vào, findAll đọc ra. */
    static WebsiteSettingRepository settingsRepo(Map<String, String> initial) {
        Map<String, String> store = new HashMap<>(initial);
        WebsiteSettingRepository repo = mock(WebsiteSettingRepository.class);
        when(repo.findAll()).thenAnswer(i -> new HashMap<>(store));
        doAnswer(i -> {
            store.putAll(i.getArgument(0));
            return null;
        }).when(repo).saveAll(anyMap());
        return repo;
    }

    static GeminiException geminiError() {
        try {
            GeminiEmbeddings.call(() -> {
                throw new IllegalStateException("network");
            });
        } catch (GeminiException e) {
            return e;
        }
        throw new AssertionError("GeminiEmbeddings.call phải ném GeminiException");
    }

    static JsonNode json(String s) {
        try {
            return JSON.readTree(s);
        } catch (IOException e) {
            throw new AssertionError(e);
        }
    }

    static RecentOrder order(String number, String status, LocalDateTime date, String carrier, String tracking) {
        return new RecentOrder(1, number, status, date, 250000, carrier, tracking, null, null, "Áo thun (M Đen) x1", null, null);
    }

    // ================================================================== ChatService

    abstract static class ServiceBase {
        ChatRepository chats;
        WebsiteSettingRepository settingsRepo;
        ChatAutoReply auto;
        Cloudinary cloudinary;
        ChatBot bot;
        ChatService service;

        @BeforeEach
        void setUp() {
            chats = mock(ChatRepository.class);
            when(chats.ready()).thenReturn(true);
            settingsRepo = settingsRepo(Map.of());
            auto = new ChatAutoReply(settingsRepo);
            cloudinary = mock(Cloudinary.class);
            bot = null;
            service = new ChatService(chats, cloudinary, auto, null);
        }

        void withBot() {
            bot = mock(ChatBot.class);
            service = new ChatService(chats, cloudinary, auto, bot);
        }
    }

    @Nested
    @DisplayName("ChatService.status")
    class StatusTests extends ServiceBase {
        @Test
        @DisplayName("UTC-CHAT-001: Khách hàng: chat sẵn sàng và số tin chưa đọc")
        void utc001() {
            when(chats.unreadForCustomer(20)).thenReturn(3);
            assertEquals(new Status(true, 3), service.status(customer()));
        }

        @Test
        @DisplayName("UTC-CHAT-002: Chủ cửa hàng: số cuộc trò chuyện có tin mới")
        void utc002() {
            when(chats.unreadConversationsForStore()).thenReturn(2);
            assertEquals(new Status(true, 2), service.status(owner()));
        }

        @Test
        @DisplayName("UTC-CHAT-003: Người nhà cũng là phía cửa hàng")
        void utc003() {
            when(chats.unreadConversationsForStore()).thenReturn(2);
            assertEquals(new Status(true, 2), service.status(family()));
        }

        @Test
        @DisplayName("UTC-CHAT-004: Admin không dùng chat")
        void utc004() {
            assertEquals(new Status(false, 0), service.status(admin()));
        }

        @Test
        @DisplayName("UTC-CHAT-005: Chưa chạy migration chat")
        void utc005() {
            when(chats.ready()).thenReturn(false);
            assertEquals(new Status(false, 0), assertDoesNotThrow(() -> service.status(customer())));
        }
    }

    @Nested
    @DisplayName("ChatService.myThread")
    class MyThread extends ServiceBase {
        List<Message> page;

        @BeforeEach
        void data() {
            when(chats.findByCustomer(20)).thenReturn(Optional.of(new Conversation(5, 20, 0, 110)));
            page = new ArrayList<>();
            for (int i = 0; i < 40; i++) {
                long id = 90 + i;
                page.add(i % 2 == 0 ? msg(id, "CUSTOMER", 20, "Nguyễn Văn A", "hỏi " + id) : msg(id, "STORE", 2, "Chủ Shop", "đáp " + id));
            }
            page.set(3, msg(93, "AUTO", 2, "Chủ Shop", "tự động"));
            page.set(5, msg(95, "BOT", 2, "Chủ Shop", "trợ lý"));
            when(chats.messages(5, 0, 0, 40)).thenReturn(page);
            when(chats.hasOlder(5, 90)).thenReturn(true);
            when(chats.customerName(20)).thenReturn("Nguyễn Văn A");
        }

        @Test
        @DisplayName("UTC-CHAT-006: Tải khung chat lần đầu, ẩn tên nhân viên")
        void utc006() {
            Thread t = service.myThread(customer(), 0, 0);
            assertEquals(5, t.conversationId());
            assertEquals("Nguyễn Văn A", t.customerName());
            assertEquals(40, t.messages().size());
            assertEquals(110, t.otherLastReadId());
            assertTrue(t.hasMore());
            for (Message m : t.messages()) {
                if ("CUSTOMER".equals(m.side())) {
                    assertEquals(20, m.senderId());
                } else {
                    assertEquals(0, m.senderId(), "tin " + m.side() + " phải ẩn người gửi");
                    assertNull(m.senderName());
                }
            }
        }

        @Test
        @DisplayName("UTC-CHAT-007: Tự cập nhật (afterId > 0) không hỏi tin cũ")
        void utc007() {
            when(chats.messages(5, 129, 0, 40)).thenReturn(List.of(msg(130, "STORE", 2, "Chủ Shop", "mới")));
            Thread t = service.myThread(customer(), 129, 0);
            verify(chats, never()).hasOlder(anyInt(), anyLong());
            assertFalse(t.hasMore());
        }

        @Test
        @DisplayName("UTC-CHAT-008: Khách chưa có cuộc trò chuyện")
        void utc008() {
            when(chats.findByCustomer(20)).thenReturn(Optional.empty());
            assertEquals(new Thread(null, "Nguyễn Văn A", List.of(), 0, false), service.myThread(customer(), 0, 0));
            verify(chats, never()).findOrCreate(anyInt());
        }

        @Test
        @DisplayName("UTC-CHAT-009: Chủ cửa hàng không dùng khung chat của khách")
        void utc009() {
            api(403, "ROLE", ONLY_CUSTOMER, () -> service.myThread(owner(), 0, 0));
        }
    }

    @Nested
    @DisplayName("ChatService.sendAsCustomer")
    class SendAsCustomer extends ServiceBase {
        Conversation c;

        @BeforeEach
        void data() {
            c = conv5();
            when(chats.findOrCreate(20)).thenReturn(c);
            when(chats.insertMessage(anyInt(), anyInt(), anyString(), any(), any(), any(), any())).thenReturn(120L);
            when(chats.messages(5, 119, 0, 1)).thenReturn(List.of(msg(120, "CUSTOMER", 20, "Nguyễn Văn A", "x")));
            when(chats.storeSenderId()).thenReturn(Optional.of(2));
        }

        SendRequest body(String body) {
            return new SendRequest(body, null, null, null);
        }

        @Test
        @DisplayName("UTC-CHAT-010: Gửi tin chữ, bỏ khoảng trắng hai đầu, chạy tin tự động")
        void utc010() {
            Message m = service.sendAsCustomer(customer(), body("  Áo còn size M không?  "));
            verify(chats).insertMessage(5, 20, "CUSTOMER", "Áo còn size M không?", null, null, null);
            verify(chats).previousMessageAt(5, 120); // autoReply(c, 120, now)
            assertEquals(120, m.id());
            assertEquals("CUSTOMER", m.side());
            assertEquals(20, m.senderId());
        }

        @Test
        @DisplayName("UTC-CHAT-011: Chưa chạy migration chat")
        void utc011() {
            when(chats.ready()).thenReturn(false);
            api(503, "CHAT_NOT_READY", NOT_READY, () -> service.sendAsCustomer(customer(), body("Chào shop")));
        }

        @Test
        @DisplayName("UTC-CHAT-012: Người nhà không gửi được tin phía khách")
        void utc012() {
            api(403, "ROLE", ONLY_CUSTOMER, () -> service.sendAsCustomer(family(), body("Chào shop")));
        }

        @Test
        @DisplayName("UTC-CHAT-013: Request null")
        void utc013() {
            api(400, "EMPTY_MESSAGE", "Tin nhắn trống.", () -> service.sendAsCustomer(customer(), null));
        }

        @Test
        @DisplayName("UTC-CHAT-014: Chỉ có khoảng trắng")
        void utc014() {
            api(400, "EMPTY_MESSAGE", "Tin nhắn trống.",
                    () -> service.sendAsCustomer(customer(), new SendRequest("   ", "  ", null, null)));
        }

        @Test
        @DisplayName("UTC-CHAT-015: Tin đúng 2000 ký tự")
        void utc015() {
            String text = "a".repeat(2000);
            assertDoesNotThrow(() -> service.sendAsCustomer(customer(), body(text)));
            verify(chats).insertMessage(5, 20, "CUSTOMER", text, null, null, null);
        }

        @Test
        @DisplayName("UTC-CHAT-016: Tin 2001 ký tự")
        void utc016() {
            api(400, "MESSAGE_TOO_LONG", "Tin nhắn tối đa 2000 ký tự.",
                    () -> service.sendAsCustomer(customer(), body("a".repeat(2001))));
        }

        @Test
        @DisplayName("UTC-CHAT-017: Gửi ảnh Cloudinary")
        void utc017() {
            String url = "https://res.cloudinary.com/demo/image/upload/thors/chat/a.jpg";
            assertDoesNotThrow(() -> service.sendAsCustomer(customer(), new SendRequest(null, url, null, null)));
            verify(chats).insertMessage(5, 20, "CUSTOMER", null, url, null, null);
        }

        @Test
        @DisplayName("UTC-CHAT-018: Ảnh không phải Cloudinary")
        void utc018() {
            api(400, "IMAGE_URL", "Ảnh không hợp lệ, vui lòng tải ảnh lên lại.",
                    () -> service.sendAsCustomer(customer(), new SendRequest(null, "https://example.com/a.jpg", null, null)));
        }

        @Test
        @DisplayName("UTC-CHAT-019: Link ảnh 501 ký tự")
        void utc019() {
            String url = "https://res.cloudinary.com/" + "a".repeat(474);
            assertEquals(501, url.length());
            api(400, "IMAGE_URL", "Ảnh không hợp lệ, vui lòng tải ảnh lên lại.",
                    () -> service.sendAsCustomer(customer(), new SendRequest(null, url, null, null)));
        }

        @Test
        @DisplayName("UTC-CHAT-020: Đính kèm đơn của chính khách")
        void utc020() {
            when(chats.orderOwner(15)).thenReturn(Optional.of(20));
            assertDoesNotThrow(() -> service.sendAsCustomer(customer(), new SendRequest(null, null, 15, null)));
            verify(chats).insertMessage(5, 20, "CUSTOMER", null, null, 15, null);
        }

        @Test
        @DisplayName("UTC-CHAT-021: Đơn của khách khác")
        void utc021() {
            when(chats.orderOwner(16)).thenReturn(Optional.of(21));
            api(400, "ORDER_NOT_FOUND", "Không tìm thấy đơn hàng này của khách.",
                    () -> service.sendAsCustomer(customer(), new SendRequest(null, null, 16, null)));
        }

        @Test
        @DisplayName("UTC-CHAT-022: Đơn không tồn tại")
        void utc022() {
            when(chats.orderOwner(999)).thenReturn(Optional.empty());
            api(400, "ORDER_NOT_FOUND", "Không tìm thấy đơn hàng này của khách.",
                    () -> service.sendAsCustomer(customer(), new SendRequest(null, null, 999, null)));
        }

        @Test
        @DisplayName("UTC-CHAT-023: Đính kèm thẻ sản phẩm")
        void utc023() {
            when(chats.productExists(55)).thenReturn(true);
            assertDoesNotThrow(() -> service.sendAsCustomer(customer(), new SendRequest("Còn size M không?", null, null, 55)));
            verify(chats).insertMessage(5, 20, "CUSTOMER", "Còn size M không?", null, null, 55);
        }

        @Test
        @DisplayName("UTC-CHAT-024: Sản phẩm không tồn tại")
        void utc024() {
            when(chats.productExists(999)).thenReturn(false);
            api(400, "PRODUCT_NOT_FOUND", "Không tìm thấy sản phẩm.",
                    () -> service.sendAsCustomer(customer(), new SendRequest(null, null, null, 999)));
        }

        @Test
        @DisplayName("UTC-CHAT-025: Trợ lý AI nhận trả lời thì chạy ngầm, tin tự động chỉ là fallback")
        void utc025() {
            withBot();
            when(bot.shouldHandle(eq(c), any())).thenReturn(true);
            assertDoesNotThrow(() -> service.sendAsCustomer(customer(), body("Shop có freeship không?")));
            verify(bot, times(1)).replyAsync(eq(c), any(Runnable.class));
            verify(chats, never()).previousMessageAt(anyInt(), anyLong());
        }
    }

    @Nested
    @DisplayName("ChatService.autoReply")
    class AutoReply extends ServiceBase {
        final ZonedDateTime day = ZonedDateTime.of(2026, 12, 12, 10, 0, 0, 0, ChatAutoReply.VN);
        final ZonedDateTime night = ZonedDateTime.of(2026, 12, 12, 23, 0, 0, 0, ChatAutoReply.VN);
        Conversation c;

        @BeforeEach
        void data() {
            c = conv5();
            when(chats.storeSenderId()).thenReturn(Optional.of(2));
        }

        LocalDateTime utc(ZonedDateTime vn) {
            return vn.withZoneSameInstant(ZoneOffset.UTC).toLocalDateTime();
        }

        @Test
        @DisplayName("UTC-CHAT-026: Tin đầu tiên trong giờ làm việc: gửi tin chào")
        void utc026() {
            service.autoReply(c, 120, day);
            verify(chats, times(1)).insertMessage(5, 2, "AUTO", GREETING, null, null, null);
            verify(chats, times(1)).insertMessage(anyInt(), anyInt(), anyString(), any(), any(), any(), any());
        }

        @Test
        @DisplayName("UTC-CHAT-027: Im lặng quá 12 giờ thì chào lại")
        void utc027() {
            when(chats.previousMessageAt(5, 120)).thenReturn(utc(day).minusHours(12).minusMinutes(1));
            service.autoReply(c, 120, day);
            verify(chats).insertMessage(5, 2, "AUTO", GREETING, null, null, null);
        }

        @Test
        @DisplayName("UTC-CHAT-028: Đang trò chuyện trong giờ làm việc: không tự trả lời")
        void utc028() {
            when(chats.previousMessageAt(5, 120)).thenReturn(utc(day).minusHours(1));
            when(chats.lastAutoAt(5)).thenReturn(utc(day).minusHours(1));
            service.autoReply(c, 120, day);
            verify(chats, never()).insertMessage(anyInt(), anyInt(), anyString(), any(), any(), any(), any());
        }

        @Test
        @DisplayName("UTC-CHAT-029: Ngoài giờ, tin ngoài giờ gần nhất đã quá 3 giờ")
        void utc029() {
            when(chats.previousMessageAt(5, 120)).thenReturn(utc(night).minusHours(1));
            when(chats.lastAutoAt(5)).thenReturn(utc(night).minusHours(4));
            service.autoReply(c, 120, night);
            verify(chats, times(1)).insertMessage(5, 2, "AUTO", AWAY, null, null, null);
            verify(chats, never()).insertMessage(5, 2, "AUTO", GREETING, null, null, null);
        }

        @Test
        @DisplayName("UTC-CHAT-030: Ngoài giờ nhưng vừa gửi tin ngoài giờ 2 giờ trước")
        void utc030() {
            when(chats.previousMessageAt(5, 120)).thenReturn(utc(night).minusHours(1));
            when(chats.lastAutoAt(5)).thenReturn(utc(night).minusHours(2));
            service.autoReply(c, 120, night);
            verify(chats, never()).insertMessage(anyInt(), anyInt(), anyString(), any(), any(), any(), any());
        }

        @Test
        @DisplayName("UTC-CHAT-031: Tin đầu tiên ngoài giờ: tin chào rồi tin ngoài giờ")
        void utc031() {
            service.autoReply(c, 120, night);
            var order = inOrder(chats);
            order.verify(chats).insertMessage(5, 2, "AUTO", GREETING, null, null, null);
            order.verify(chats).insertMessage(5, 2, "AUTO", AWAY, null, null, null);
            verify(chats, times(2)).insertMessage(anyInt(), anyInt(), anyString(), any(), any(), any(), any());
        }

        @Test
        @DisplayName("UTC-CHAT-032: Chưa có tài khoản chủ cửa hàng")
        void utc032() {
            when(chats.storeSenderId()).thenReturn(Optional.empty());
            assertDoesNotThrow(() -> service.autoReply(c, 120, day));
            verify(chats, never()).insertMessage(anyInt(), anyInt(), anyString(), any(), any(), any(), any());
        }
    }

    @Nested
    @DisplayName("ChatService.faqs / askFaq / orderStatusAnswer")
    class Faqs extends ServiceBase {
        @Test
        @DisplayName("UTC-CHAT-033: Danh sách câu hỏi thường gặp, không kèm câu trả lời")
        void utc033() {
            List<Map<String, String>> list = service.faqs(customer());
            assertEquals(4, list.size());
            assertEquals(Map.of("id", "orders", "question", "Đơn hàng của tôi tới đâu rồi?"), list.get(0));
            assertEquals(Map.of("id", "faq-0", "question", "Phí giao hàng bao nhiêu?"), list.get(1));
            assertEquals("faq-1", list.get(2).get("id"));
            assertEquals(Map.of("id", "faq-2", "question", "Đổi trả thế nào?"), list.get(3));
            list.forEach(m -> assertEquals(Set.of("id", "question"), m.keySet()));
        }

        @Test
        @DisplayName("UTC-CHAT-034: Chủ cửa hàng không xem FAQ phía khách")
        void utc034() {
            api(403, "ROLE", ONLY_CUSTOMER, () -> service.faqs(owner()));
        }

        void askSetup() {
            when(chats.storeSenderId()).thenReturn(Optional.of(2));
            when(chats.findOrCreate(20)).thenReturn(conv5());
            when(chats.insertMessage(anyInt(), anyInt(), anyString(), any(), any(), any(), any())).thenReturn(130L, 131L);
            when(chats.messages(5, 129, 0, 40)).thenReturn(List.of(
                    msg(130, "CUSTOMER", 20, "Nguyễn Văn A", "hỏi"), msg(131, "FAQ", 2, "Chủ Shop", "đáp")));
        }

        @Test
        @DisplayName("UTC-CHAT-035: Bấm câu hỏi: gửi câu hỏi và câu trả lời tự động")
        void utc035() {
            askSetup();
            List<Message> out = service.askFaq(customer(), "faq-0");
            verify(chats).insertMessage(5, 20, "CUSTOMER", "Phí giao hàng bao nhiêu?", null, null, null);
            verify(chats).insertMessage(5, 2, "FAQ",
                    "Phí giao hàng được tính theo địa chỉ và hiện ngay ở bước đặt hàng trước khi bạn xác nhận.", null, null, null);
            assertEquals(List.of(130L, 131L), out.stream().map(Message::id).toList());
            assertEquals(0, out.get(1).senderId());
        }

        @Test
        @DisplayName("UTC-CHAT-036: Câu hỏi trạng thái đơn trả lời theo đơn thật")
        void utc036() {
            askSetup();
            when(chats.activeOrders(20, 5)).thenReturn(List.of());
            service.askFaq(customer(), "orders");
            verify(chats).insertMessage(5, 2, "FAQ", NO_ACTIVE_ORDER, null, null, null);
        }

        @Test
        @DisplayName("UTC-CHAT-037: Câu hỏi không còn")
        void utc037() {
            api(404, "FAQ_NOT_FOUND", "Câu hỏi này không còn, vui lòng tải lại khung chat.",
                    () -> service.askFaq(customer(), "faq-99"));
        }

        @Test
        @DisplayName("UTC-CHAT-038: Chưa có tài khoản chủ cửa hàng")
        void utc038() {
            when(chats.storeSenderId()).thenReturn(Optional.empty());
            api(503, "NO_OWNER", "Cửa hàng chưa sẵn sàng trả lời.", () -> service.askFaq(customer(), "faq-0"));
            verify(chats, never()).insertMessage(anyInt(), anyInt(), anyString(), any(), any(), any(), any());
        }

        @Test
        @DisplayName("UTC-CHAT-039: Chưa chạy migration chat")
        void utc039() {
            when(chats.ready()).thenReturn(false);
            api(503, "CHAT_NOT_READY", NOT_READY, () -> service.askFaq(customer(), "faq-0"));
        }

        @Test
        @DisplayName("UTC-CHAT-040: Không có đơn đang xử lý")
        void utc040() {
            when(chats.activeOrders(20, 5)).thenReturn(List.of());
            assertEquals(NO_ACTIVE_ORDER, service.orderStatusAnswer(20));
        }

        @Test
        @DisplayName("UTC-CHAT-041: Đơn đang giao GHN và đơn chờ xác nhận")
        void utc041() {
            when(chats.activeOrders(20, 5)).thenReturn(List.of(
                    new ActiveOrder("ORD-15", "SHIPPING", AT, "GHN", "GHN123"),
                    new ActiveOrder("ORD-16", "PENDING_CONFIRMATION", AT, null, null)));
            assertEquals("Tình trạng đơn hàng của bạn:\n"
                    + "• Đơn ORD-15: đang được giao đến bạn (Giao Hàng Nhanh, mã vận đơn GHN123)\n"
                    + "• Đơn ORD-16: đang chờ cửa hàng xác nhận\n"
                    + "Bạn xem chi tiết từng đơn trong mục Đơn hàng nhé.", service.orderStatusAnswer(20));
        }

        @Test
        @DisplayName("UTC-CHAT-042: Đơn cửa hàng tự giao không có mã vận đơn")
        void utc042() {
            when(chats.activeOrders(20, 5)).thenReturn(List.of(new ActiveOrder("ORD-17", "SHIPPING", AT, "SELF", null)));
            String answer = service.orderStatusAnswer(20);
            assertTrue(answer.contains("\n• Đơn ORD-17: đang được giao đến bạn\n"), answer);
            assertFalse(answer.contains("mã vận đơn"));
        }
    }

    @Nested
    @DisplayName("ChatService: cửa hàng và cài đặt")
    class StoreSide extends ServiceBase {
        @Test
        @DisplayName("UTC-CHAT-043: Mẫu câu trả lời nhanh")
        void utc043() {
            List<String> list = service.quickReplies(family());
            assertEquals(5, list.size());
            assertEquals("Dạ cửa hàng chào bạn, bạn cần hỗ trợ gì ạ?", list.get(0));
        }

        @Test
        @DisplayName("UTC-CHAT-044: Khách không xem câu trả lời nhanh")
        void utc044() {
            api(403, "ROLE", ONLY_STORE, () -> service.quickReplies(customer()));
        }

        @Test
        @DisplayName("UTC-CHAT-045: Xem cài đặt kèm trạng thái trợ lý AI")
        void utc045() {
            withBot();
            when(bot.configured()).thenReturn(true);
            when(bot.lastEvent()).thenReturn(null);
            Map<String, String> s = service.autoSettings(owner());
            assertEquals(List.of("chatGreeting", "chatOpenTime", "chatCloseTime", "chatAwayMessage", "chatQuickReplies",
                    "chatFaq", "chatBotMode", "chatBotDailyLimit", "chatBotWaitMinutes", "botConfigured", "botLastEvent"),
                    new ArrayList<>(s.keySet()));
            assertEquals("true", s.get("botConfigured"));
            assertEquals("", s.get("botLastEvent"));
        }

        @Test
        @DisplayName("UTC-CHAT-046: Người nhà không sửa cài đặt")
        void utc046() {
            api(403, "ROLE", "Chỉ chủ cửa hàng được sửa tin nhắn tự động.", () -> service.autoSettings(family()));
        }

        @Test
        @DisplayName("UTC-CHAT-047: Lưu cài đặt khi không có trợ lý AI")
        void utc047() {
            Map<String, String> s = service.saveAutoSettings(owner(), Map.of("chatGreeting", "Xin chào"));
            verify(settingsRepo).saveAll(Map.of("chatGreeting", "Xin chào"));
            assertEquals("Xin chào", s.get("chatGreeting"));
            assertEquals("false", s.get("botConfigured"));
            assertEquals("", s.get("botLastEvent"));
        }

        @Test
        @DisplayName("UTC-CHAT-048: Khách đánh dấu đã đọc")
        void utc048() {
            when(chats.findByCustomer(20)).thenReturn(Optional.of(conv5()));
            service.readAsCustomer(customer(), 120);
            verify(chats).markRead(5, "CUSTOMER", 120);
        }

        @Test
        @DisplayName("UTC-CHAT-049: Khách chưa có cuộc trò chuyện")
        void utc049() {
            when(chats.findByCustomer(20)).thenReturn(Optional.empty());
            assertDoesNotThrow(() -> service.readAsCustomer(customer(), 120));
            verify(chats, never()).markRead(anyInt(), anyString(), anyLong());
        }

        ConversationSummary summary(int id) {
            return new ConversationSummary(id, 20 + id, "Khách " + id, "k" + id + "@mail.com", null, "hi", "CUSTOMER", AT, 1);
        }

        @Test
        @DisplayName("UTC-CHAT-050: Tìm cuộc trò chuyện")
        void utc050() {
            when(chats.conversations("an", 200)).thenReturn(List.of(summary(1), summary(2)));
            assertEquals(2, service.conversations(owner(), "an").size());
        }

        @Test
        @DisplayName("UTC-CHAT-051: Không có từ khóa")
        void utc051() {
            service.conversations(owner(), null);
            verify(chats).conversations(null, 200);
        }

        @Test
        @DisplayName("UTC-CHAT-052: Từ khóa đúng 100 ký tự")
        void utc052() {
            String q = "a".repeat(100);
            assertDoesNotThrow(() -> service.conversations(owner(), q));
            verify(chats).conversations(q, 200);
        }

        @Test
        @DisplayName("UTC-CHAT-053: Từ khóa 101 ký tự")
        void utc053() {
            api(400, "QUERY", "Từ khóa tìm kiếm quá dài.", () -> service.conversations(owner(), "a".repeat(101)));
        }

        void storeThreadSetup() {
            when(chats.find(5)).thenReturn(Optional.of(new Conversation(5, 20, 118, 0)));
            List<Message> page = new ArrayList<>();
            for (int i = 0; i < 40; i++) page.add(msg(90 + i, i % 2 == 0 ? "CUSTOMER" : "STORE", i % 2 == 0 ? 20 : 2,
                    i % 2 == 0 ? "Nguyễn Văn A" : "Chủ Shop", "tin " + i));
            when(chats.messages(5, 0, 0, 40)).thenReturn(page);
            when(chats.messages(5, 0, 90, 40)).thenReturn(page);
            when(chats.hasOlder(5, 90)).thenReturn(true);
            when(chats.customerName(20)).thenReturn("Nguyễn Văn A");
        }

        @Test
        @DisplayName("UTC-CHAT-054: Cửa hàng xem cuộc trò chuyện, không ẩn tên nhân viên")
        void utc054() {
            storeThreadSetup();
            Thread t = service.storeThread(owner(), 5, 0, 0);
            assertEquals(5, t.conversationId());
            assertEquals("Nguyễn Văn A", t.customerName());
            assertEquals(40, t.messages().size());
            assertEquals(118, t.otherLastReadId());
            assertTrue(t.hasMore());
            Message store = t.messages().get(1);
            assertEquals(2, store.senderId());
            assertEquals("Chủ Shop", store.senderName());
        }

        @Test
        @DisplayName("UTC-CHAT-055: Xem tin cũ hơn")
        void utc055() {
            storeThreadSetup();
            service.storeThread(owner(), 5, 0, 90);
            verify(chats).messages(5, 0, 90, 40);
        }

        @Test
        @DisplayName("UTC-CHAT-056: Cuộc trò chuyện không tồn tại")
        void utc056() {
            when(chats.find(999)).thenReturn(Optional.empty());
            api(404, "CHAT_NOT_FOUND", "Không tìm thấy cuộc trò chuyện.", () -> service.storeThread(owner(), 999, 0, 0));
        }

        @Test
        @DisplayName("UTC-CHAT-057: Cửa hàng trả lời khách")
        void utc057() {
            withBot();
            when(chats.find(5)).thenReturn(Optional.of(conv5()));
            when(chats.insertMessage(anyInt(), anyInt(), anyString(), any(), any(), any(), any())).thenReturn(125L);
            when(chats.messages(5, 124, 0, 1)).thenReturn(List.of(msg(125, "STORE", 2, "Chủ Shop", "Dạ còn ạ")));
            Message m = service.sendAsStore(owner(), 5, new SendRequest("Dạ còn ạ", null, null, null));
            verify(chats).insertMessage(5, 2, "STORE", "Dạ còn ạ", null, null, null);
            verify(chats, never()).previousMessageAt(anyInt(), anyLong());
            verifyNoInteractions(bot);
            assertEquals("STORE", m.side());
            assertEquals(2, m.senderId());
        }

        @Test
        @DisplayName("UTC-CHAT-058: Khách không gửi được tin phía cửa hàng")
        void utc058() {
            api(403, "ROLE", ONLY_STORE, () -> service.sendAsStore(customer(), 5, new SendRequest("hi", null, null, null)));
        }

        @Test
        @DisplayName("UTC-CHAT-059: Gửi vào cuộc trò chuyện không tồn tại")
        void utc059() {
            when(chats.find(999)).thenReturn(Optional.empty());
            api(404, "CHAT_NOT_FOUND", "Không tìm thấy cuộc trò chuyện.",
                    () -> service.sendAsStore(owner(), 999, new SendRequest("hi", null, null, null)));
        }

        @Test
        @DisplayName("UTC-CHAT-060: Cửa hàng đánh dấu đã đọc")
        void utc060() {
            when(chats.find(5)).thenReturn(Optional.of(conv5()));
            service.readAsStore(owner(), 5, 130);
            verify(chats).markRead(5, "STORE", 130);
        }

        @Test
        @DisplayName("UTC-CHAT-061: Đánh dấu đã đọc cuộc trò chuyện không tồn tại")
        void utc061() {
            when(chats.find(999)).thenReturn(Optional.empty());
            api(404, "CHAT_NOT_FOUND", "Không tìm thấy cuộc trò chuyện.", () -> service.readAsStore(owner(), 999, 130));
        }
    }

    @Nested
    @DisplayName("ChatService.upload")
    class Upload extends ServiceBase {
        static final String URL = "https://res.cloudinary.com/demo/image/upload/thors/chat/x.png";
        Uploader uploader;

        @BeforeEach
        void cloud() throws IOException {
            uploader = mock(Uploader.class);
            when(cloudinary.uploader()).thenReturn(uploader);
            when(uploader.upload(any(), anyMap())).thenReturn(Map.of("secure_url", URL));
        }

        MockMultipartFile file(String name, int size, String type) {
            return new MockMultipartFile("file", name, type, new byte[size]);
        }

        @Test
        @DisplayName("UTC-CHAT-062: Tải ảnh PNG 1MB")
        void utc062() throws IOException {
            MockMultipartFile f = file("a.png", 1024 * 1024, "image/png");
            assertEquals(Map.of("url", URL), service.upload(customer(), f));
            verify(uploader).upload(f.getBytes(), Map.of("folder", "thors/chat", "resource_type", "image"));
        }

        @Test
        @DisplayName("UTC-CHAT-063: Admin không gửi ảnh")
        void utc063() {
            api(403, "ROLE", "Không có quyền gửi ảnh.", () -> service.upload(admin(), file("a.png", 10, "image/png")));
        }

        @Test
        @DisplayName("UTC-CHAT-064: Không chọn ảnh")
        void utc064() {
            api(400, "FILE_EMPTY", "Vui lòng chọn ảnh.", () -> service.upload(customer(), null));
        }

        @Test
        @DisplayName("UTC-CHAT-065: Ảnh đúng 5MB")
        void utc065() throws IOException {
            assertDoesNotThrow(() -> service.upload(owner(), file("a.jpg", 5242880, "image/jpeg")));
            verify(uploader).upload(any(), anyMap());
        }

        @Test
        @DisplayName("UTC-CHAT-066: Ảnh 5MB + 1 byte")
        void utc066() {
            api(400, "FILE_TOO_LARGE", "Ảnh tối đa 5MB.", () -> service.upload(customer(), file("a.jpg", 5242881, "image/jpeg")));
        }

        @Test
        @DisplayName("UTC-CHAT-067: Không phải ảnh")
        void utc067() {
            api(400, "FILE_TYPE", "Chỉ gửi được tệp ảnh (JPG, PNG, WEBP...).",
                    () -> service.upload(customer(), file("a.pdf", 10, "application/pdf")));
        }

        @Test
        @DisplayName("UTC-CHAT-068: Chưa cấu hình Cloudinary")
        void utc068() {
            service = new ChatService(chats, null, auto, null);
            api(503, "CLOUDINARY_NOT_CONFIGURED", "Dịch vụ tải ảnh chưa được cấu hình.",
                    () -> service.upload(customer(), file("a.png", 10, "image/png")));
        }

        @Test
        @DisplayName("UTC-CHAT-069: Cloudinary lỗi")
        void utc069() throws IOException {
            when(uploader.upload(any(), anyMap())).thenThrow(new IOException("timeout"));
            api(502, "UPLOAD_FAILED", "Không tải được ảnh lên, vui lòng thử lại.",
                    () -> service.upload(customer(), file("a.png", 10, "image/png")));
        }
    }

    // ================================================================== ChatAutoReply

    @Nested
    @DisplayName("ChatAutoReply")
    class AutoReplySettings {
        WebsiteSettingRepository repo;
        ChatAutoReply auto;

        @BeforeEach
        void setUp() {
            repo = settingsRepo(Map.of());
            auto = new ChatAutoReply(repo);
        }

        void with(Map<String, String> saved) {
            repo = settingsRepo(saved);
            auto = new ChatAutoReply(repo);
        }

        void invalid(String message, Map<String, Object> values) {
            api(400, "VALIDATION", message, () -> auto.save(values));
            verify(repo, never()).saveAll(anyMap());
        }

        @Test
        @DisplayName("UTC-CHAT-070: Thiếu dữ liệu")
        void utc070() {
            api(400, "VALIDATION", "Thiếu dữ liệu.", () -> auto.save(null));
        }

        @Test
        @DisplayName("UTC-CHAT-071: Lưu khóa hợp lệ, bỏ khóa lạ")
        void utc071() {
            Map<String, Object> values = new LinkedHashMap<>();
            values.put("chatGreeting", " Xin chào ");
            values.put("chatOpenTime", "07:30");
            values.put("unknownKey", "x");
            Map<String, String> out = auto.save(values);
            verify(repo).saveAll(Map.of("chatGreeting", "Xin chào", "chatOpenTime", "07:30"));
            assertEquals("Xin chào", out.get("chatGreeting"));
            assertEquals("07:30", out.get("chatOpenTime"));
            assertEquals("22:00", out.get("chatCloseTime"));
            assertEquals(9, out.size());
        }

        @Test
        @DisplayName("UTC-CHAT-072: Tin chào đúng 500 ký tự")
        void utc072() {
            assertDoesNotThrow(() -> auto.save(Map.of("chatGreeting", "a".repeat(500))));
            verify(repo).saveAll(anyMap());
        }

        @Test
        @DisplayName("UTC-CHAT-073: Tin chào 501 ký tự")
        void utc073() {
            invalid("Nội dung quá dài (tối đa 500 ký tự).", Map.of("chatGreeting", "a".repeat(501)));
        }

        @Test
        @DisplayName("UTC-CHAT-074: Giờ không hợp lệ")
        void utc074() {
            invalid("Giờ làm việc phải có dạng HH:mm (ví dụ 08:00).", Map.of("chatOpenTime", "24:00"));
        }

        @Test
        @DisplayName("UTC-CHAT-075: Chuỗi rỗng là tắt")
        void utc075() {
            assertDoesNotThrow(() -> auto.save(Map.of("chatCloseTime", "")));
            verify(repo).saveAll(Map.of("chatCloseTime", ""));
        }

        @Test
        @DisplayName("UTC-CHAT-076: Chế độ trợ lý lạ")
        void utc076() {
            invalid("Chế độ trợ lý AI không hợp lệ.", Map.of("chatBotMode", "SOMETIMES"));
        }

        @Test
        @DisplayName("UTC-CHAT-077: Giới hạn tin âm")
        void utc077() {
            invalid("Giới hạn tin mỗi ngày phải là số từ 0 đến 9999.", Map.of("chatBotDailyLimit", "-1"));
        }

        @Test
        @DisplayName("UTC-CHAT-078: Thời gian chờ 121 phút")
        void utc078() {
            invalid("Thời gian chờ nhân viên phải từ 0 đến 120 phút.", Map.of("chatBotWaitMinutes", "121"));
        }

        @Test
        @DisplayName("UTC-CHAT-079: Giá trị biên hợp lệ của trợ lý AI")
        void utc079() {
            Map<String, Object> values = Map.of("chatBotWaitMinutes", "120", "chatBotDailyLimit", "9999", "chatBotMode", "ALWAYS");
            assertDoesNotThrow(() -> auto.save(values));
            verify(repo).saveAll(Map.of("chatBotWaitMinutes", "120", "chatBotDailyLimit", "9999", "chatBotMode", "ALWAYS"));
        }

        @Test
        @DisplayName("UTC-CHAT-080: Chế độ viết thường")
        void utc080() {
            with(Map.of("chatBotMode", "always"));
            assertEquals("ALWAYS", auto.botMode());
        }

        @Test
        @DisplayName("UTC-CHAT-081: Chế độ lạ coi như tắt")
        void utc081() {
            with(Map.of("chatBotMode", "xyz"));
            assertEquals("OFF", auto.botMode());
        }

        @Test
        @DisplayName("UTC-CHAT-082: Không đọc được cài đặt thì dùng mặc định")
        void utc082() {
            when(repo.findAll()).thenThrow(new RuntimeException("DB down"));
            assertEquals("ALWAYS", auto.botMode());
            assertEquals(200, auto.botDailyLimit());
            assertEquals(10, auto.botWaitMinutes());
        }

        @Test
        @DisplayName("UTC-CHAT-083: Số không đọc được")
        void utc083() {
            with(Map.of("chatBotWaitMinutes", "abc", "chatBotDailyLimit", "abc"));
            assertEquals(10, auto.botWaitMinutes());
            assertEquals(200, auto.botDailyLimit());
        }

        @Test
        @DisplayName("UTC-CHAT-084: Thời gian chờ âm thành 0")
        void utc084() {
            with(Map.of("chatBotWaitMinutes", "-5"));
            assertEquals(0, auto.botWaitMinutes());
        }

        @Test
        @DisplayName("UTC-CHAT-085: Đúng giờ mở là trong giờ")
        void utc085() {
            assertTrue(ChatAutoReply.withinHours(LocalTime.of(8, 0), LocalTime.of(8, 0), LocalTime.of(22, 0)));
        }

        @Test
        @DisplayName("UTC-CHAT-086: Đúng giờ đóng là ngoài giờ")
        void utc086() {
            assertFalse(ChatAutoReply.withinHours(LocalTime.of(22, 0), LocalTime.of(8, 0), LocalTime.of(22, 0)));
        }

        @Test
        @DisplayName("UTC-CHAT-087: Làm qua đêm")
        void utc087() {
            assertTrue(ChatAutoReply.withinHours(LocalTime.of(1, 0), LocalTime.of(18, 0), LocalTime.of(2, 0)));
            assertFalse(ChatAutoReply.withinHours(LocalTime.of(3, 0), LocalTime.of(18, 0), LocalTime.of(2, 0)));
        }

        @Test
        @DisplayName("UTC-CHAT-088: Giờ mở = giờ đóng là mở cả ngày")
        void utc088() {
            assertTrue(ChatAutoReply.withinHours(LocalTime.of(3, 0), LocalTime.of(8, 0), LocalTime.of(8, 0)));
        }

        @Test
        @DisplayName("UTC-CHAT-089: Tin ngoài giờ mặc định")
        void utc089() {
            assertEquals(AWAY, auto.awayMessage(ZonedDateTime.of(2026, 12, 12, 23, 0, 0, 0, ChatAutoReply.VN)));
        }

        @Test
        @DisplayName("UTC-CHAT-090: Giờ sai định dạng")
        void utc090() {
            with(Map.of("chatOpenTime", "abc"));
            assertNull(auto.awayMessage(ZonedDateTime.of(2026, 12, 12, 23, 0, 0, 0, ChatAutoReply.VN)));
        }

        @Test
        @DisplayName("UTC-CHAT-091: Bỏ dòng FAQ sai định dạng")
        void utc091() {
            with(Map.of("chatFaq", "Hỏi A | Đáp A\nkhông có gạch\n| thiếu hỏi\nHỏi B |"));
            assertEquals(List.of(new ChatAutoReply.Faq("orders", "Đơn hàng của tôi tới đâu rồi?", null),
                    new ChatAutoReply.Faq("faq-0", "Hỏi A", "Đáp A")), auto.faqs());
        }

        @Test
        @DisplayName("UTC-CHAT-092: Không có FAQ nào")
        void utc092() {
            with(Map.of("chatFaq", ""));
            assertEquals(List.of(new ChatAutoReply.Faq("orders", "Đơn hàng của tôi tới đâu rồi?", null)), auto.faqs());
        }
    }

    // ================================================================== ChatBot

    /** ChatModel giả lập: mỗi lần gọi trả kết quả do hàm script quyết định. */
    static final class FakeModel implements ChatModel {
        final Function<ChatRequest, ChatResponse> script;
        final AtomicInteger calls = new AtomicInteger();

        FakeModel(Function<ChatRequest, ChatResponse> script) {
            this.script = script;
        }

        @Override
        public ChatResponse doChat(ChatRequest request) {
            calls.incrementAndGet();
            return script.apply(request);
        }

        static ChatResponse text(String text) {
            return ChatResponse.builder().aiMessage(AiMessage.from(text)).build();
        }

        /** Gọi công cụ name; arg = giá trị cho tham số đầu tiên của công cụ (null = không truyền tham số). */
        static ChatResponse tool(ChatRequest request, String name, Object arg) {
            ToolSpecification spec = request.toolSpecifications().stream()
                    .filter(s -> s.name().equals(name)).findFirst().orElseThrow();
            String args = "{}";
            if (arg != null) {
                String param = spec.parameters().properties().keySet().iterator().next();
                args = "{\"" + param + "\":" + (arg instanceof String s ? "\"" + s + "\"" : arg) + "}";
            }
            ToolExecutionRequest call = ToolExecutionRequest.builder().id("call-1").name(name).arguments(args).build();
            return ChatResponse.builder().aiMessage(AiMessage.from(call)).build();
        }

        static boolean afterTool(ChatRequest request) {
            List<ChatMessage> m = request.messages();
            return m.get(m.size() - 1) instanceof ToolExecutionResultMessage;
        }
    }

    abstract static class BotBase {
        final ZonedDateTime night = ZonedDateTime.of(2026, 12, 12, 23, 0, 0, 0, ChatAutoReply.VN);
        final ZonedDateTime day = ZonedDateTime.of(2026, 12, 12, 10, 0, 0, 0, ChatAutoReply.VN);
        ChatRepository chats;
        ChatAutoReply settings;
        GeminiChat gemini;
        ShopRepository shop;
        ChatKnowledge knowledge;
        GhnClient ghn;
        ChatImageSearch images = mock(ChatImageSearch.class);
        ChatBot bot;

        @BeforeEach
        void setUp() {
            chats = mock(ChatRepository.class);
            settings = mock(ChatAutoReply.class);
            gemini = mock(GeminiChat.class);
            shop = mock(ShopRepository.class);
            knowledge = mock(ChatKnowledge.class);
            ghn = mock(GhnClient.class);
            when(gemini.configured()).thenReturn(true);
            when(chats.ready()).thenReturn(true);
            when(settings.botDailyLimit()).thenReturn(200);
            when(settings.workingHoursText()).thenReturn("08:00 – 22:00");
            bot = new ChatBot(chats, settings, gemini, shop, knowledge, ghn, images, mock(ChatWeather.class), mock(ChatSizeAdvice.class),
                    new ChatShopping(chats, shop, null, null, new PricingService(mock(PromotionRepository.class)), null, null));
        }

        LocalDateTime utc(ZonedDateTime vn) {
            return vn.withZoneSameInstant(ZoneOffset.UTC).toLocalDateTime();
        }

        void assertEvent(String suffix) {
            assertNotNull(bot.lastEvent());
            assertTrue(bot.lastEvent().endsWith(suffix), bot.lastEvent());
        }
    }

    @Nested
    @DisplayName("ChatBot.shouldHandle")
    class ShouldHandle extends BotBase {
        @BeforeEach
        void awayOutside() {
            when(settings.botMode()).thenReturn("AWAY");
            when(settings.withinWorkingHours(any())).thenReturn(false);
        }

        void skipped(String reason) {
            assertFalse(bot.shouldHandle(conv5(), night));
            assertEvent("Cuộc chat 5: không trả lời ngay vì " + reason + ".");
        }

        @Test
        @DisplayName("UTC-CHAT-093: Chưa có Gemini API key")
        void utc093() {
            when(gemini.configured()).thenReturn(false);
            skipped("chưa có Gemini API key");
        }

        @Test
        @DisplayName("UTC-CHAT-094: Trợ lý đang tắt")
        void utc094() {
            when(settings.botMode()).thenReturn("OFF");
            skipped("trợ lý đang tắt");
        }

        @Test
        @DisplayName("UTC-CHAT-095: Chế độ chỉ ngoài giờ, đang trong giờ")
        void utc095() {
            when(settings.withinWorkingHours(any())).thenReturn(true);
            assertFalse(bot.shouldHandle(conv5(), day));
            assertEvent("Cuộc chat 5: không trả lời ngay vì đang trong giờ làm việc (chế độ Chỉ ngoài giờ).");
        }

        @Test
        @DisplayName("UTC-CHAT-096: Ngoài giờ, không bị chặn")
        void utc096() {
            assertTrue(bot.shouldHandle(conv5(), night));
        }

        @Test
        @DisplayName("UTC-CHAT-097: Nhân viên trả lời cách 29 phút")
        void utc097() {
            when(chats.lastSideAt(5, "STORE")).thenReturn(utc(night).minusMinutes(29));
            skipped("nhân viên vừa trả lời trong 30 phút");
        }

        @Test
        @DisplayName("UTC-CHAT-098: Nhân viên trả lời cách 31 phút")
        void utc098() {
            when(chats.lastSideAt(5, "STORE")).thenReturn(utc(night).minusMinutes(31));
            assertTrue(bot.shouldHandle(conv5(), night));
        }

        @Test
        @DisplayName("UTC-CHAT-099: Đã chuyển cho nhân viên")
        void utc099() {
            when(chats.lastSideAt(5, "STORE")).thenReturn(utc(night).minusHours(2));
            when(chats.lastSideAt(5, "HANDOFF")).thenReturn(utc(night).minusHours(1));
            skipped("đã chuyển cho nhân viên, đang chờ nhân viên");
        }

        @Test
        @DisplayName("UTC-CHAT-100: Hết giới hạn tin của cửa hàng")
        void utc100() {
            when(chats.countSideSince(eq("BOT"), any(), isNull())).thenReturn(200);
            skipped("hết giới hạn tin trong ngày của cửa hàng");
        }

        @Test
        @DisplayName("UTC-CHAT-101: Cuộc chat hết 30 tin trong ngày")
        void utc101() {
            when(chats.countSideSince(eq("BOT"), any(), isNull())).thenReturn(40);
            when(chats.countSideSince(eq("BOT"), any(), eq(5))).thenReturn(30);
            skipped("cuộc chat đã dùng hết 30 tin trong ngày");
        }
    }

    @Nested
    @DisplayName("ChatBot.answerWaiting")
    class AnswerWaiting extends BotBase {
        @BeforeEach
        void waiting() {
            when(settings.botMode()).thenReturn("ALWAYS");
            when(settings.botWaitMinutes()).thenReturn(10);
            when(chats.unanswered(any(), any())).thenReturn(List.of(new Waiting(5, 100)));
            when(chats.find(5)).thenReturn(Optional.of(conv5()));
            when(chats.storeSenderId()).thenReturn(Optional.empty()); // reply dừng sớm, chỉ cần biết đã chạy
        }

        @Test
        @DisplayName("UTC-CHAT-102: Quá 10 phút chưa ai trả lời thì trợ lý trả lời thay")
        void utc102() {
            bot.answerWaiting(day);
            LocalDateTime now = utc(day);
            verify(chats).unanswered(now.minusMinutes(70), now.minusMinutes(10));
            verify(chats, timeout(3000)).storeSenderId(); // worker chạy reply(c)
        }

        @Test
        @DisplayName("UTC-CHAT-103: Không thử lại cùng một tin")
        void utc103() {
            bot.answerWaiting(day);
            bot.answerWaiting(day);
            verify(chats, times(1)).find(5);
        }

        @Test
        @DisplayName("UTC-CHAT-104: Thời gian chờ = 0 là không đỡ lời")
        void utc104() {
            when(settings.botWaitMinutes()).thenReturn(0);
            bot.answerWaiting(day);
            verify(chats, never()).unanswered(any(), any());
        }

        @Test
        @DisplayName("UTC-CHAT-105: Trợ lý đang tắt")
        void utc105() {
            when(settings.botMode()).thenReturn("OFF");
            bot.answerWaiting(day);
            verify(chats, never()).unanswered(any(), any());
        }

        @Test
        @DisplayName("UTC-CHAT-106: Đã chuyển cho nhân viên thì không trả lời thay")
        void utc106() {
            when(chats.lastSideAt(5, "STORE")).thenReturn(utc(day).minusHours(2));
            when(chats.lastSideAt(5, "HANDOFF")).thenReturn(utc(day).minusHours(1));
            bot.answerWaiting(day);
            assertEvent("Cuộc chat 5: quá 10 phút chưa ai trả lời nhưng không trả lời thay vì đã chuyển cho nhân viên, đang chờ nhân viên.");
            verify(chats, after(300).never()).storeSenderId();
        }

        @Test
        @DisplayName("UTC-CHAT-107: Lỗi DB khi tìm tin chờ trả lời")
        void utc107() {
            when(chats.unanswered(any(), any())).thenThrow(new RuntimeException("DB down"));
            assertDoesNotThrow(() -> bot.answerWaiting());
            assertEvent("Lỗi khi tìm tin chờ trả lời — DB down");
        }
    }

    @Nested
    @DisplayName("ChatBot.reply / history / describe / clean / replyAsync")
    class Reply extends BotBase {
        @BeforeEach
        void data() {
            when(chats.storeSenderId()).thenReturn(Optional.of(2));
            when(chats.messages(5, 0, 0, 48)).thenReturn(List.of(msg(100, "CUSTOMER", 20, "Nguyễn Văn A", "Áo 55 còn không?")));
        }

        @Test
        @DisplayName("UTC-CHAT-108: Xem sản phẩm rồi trả lời, gắn thẻ sản phẩm")
        void utc108() {
            when(gemini.model()).thenReturn(new FakeModel(r -> FakeModel.afterTool(r)
                    ? FakeModel.text("**Dạ** còn hàng ạ") : FakeModel.tool(r, "get_product", 55)));
            bot.reply(conv5());
            verify(chats).insertMessage(5, 2, "BOT", "Dạ còn hàng ạ", null, null, 55);
            assertEvent("Cuộc chat 5: đã trả lời khách.");
        }

        @Test
        @DisplayName("UTC-CHAT-109: Chuyển cho nhân viên")
        void utc109() {
            when(gemini.model()).thenReturn(new FakeModel(r -> FakeModel.tool(r, "handoff_to_staff", null)));
            bot.reply(conv5());
            verify(chats).insertMessage(5, 2, "HANDOFF",
                    "Mình đã chuyển câu hỏi của bạn cho nhân viên cửa hàng. Nhân viên sẽ trả lời bạn sớm nhất có thể nhé!",
                    null, null, null);
            verify(chats, never()).insertMessage(anyInt(), anyInt(), eq("BOT"), any(), any(), any(), any());
        }

        @Test
        @DisplayName("UTC-CHAT-110: Không có tin khách nào cần trả lời")
        void utc110() {
            when(chats.messages(5, 0, 0, 48)).thenReturn(List.of(msg(100, "STORE", 2, "Chủ Shop", "Chào bạn")));
            bot.reply(conv5());
            verify(gemini, never()).model();
            verify(chats, never()).insertMessage(anyInt(), anyInt(), anyString(), any(), any(), any(), any());
            assertEvent("Cuộc chat 5: không có tin khách nào cần trả lời.");
        }

        @Test
        @DisplayName("UTC-CHAT-111: Chưa có tài khoản chủ cửa hàng")
        void utc111() {
            when(chats.storeSenderId()).thenReturn(Optional.empty());
            IllegalStateException e = assertThrows(IllegalStateException.class, () -> bot.reply(conv5()));
            assertEquals("Chưa có tài khoản chủ cửa hàng", e.getMessage());
        }

        @Test
        @DisplayName("UTC-CHAT-112: Gemini trả lời rỗng")
        void utc112() {
            when(gemini.model()).thenReturn(new FakeModel(r -> FakeModel.text("   ")));
            IllegalStateException e = assertThrows(IllegalStateException.class, () -> bot.reply(conv5()));
            assertEquals("Gemini trả lời rỗng", e.getMessage());
        }

        @Test
        @DisplayName("UTC-CHAT-113: Bỏ tin cửa hàng đứng đầu, gộp tin liền nhau")
        void utc113() {
            when(chats.messages(5, 0, 0, 48)).thenReturn(List.of(
                    msg(1, "STORE", 2, "Chủ Shop", "chào"), msg(2, "CUSTOMER", 20, "A", "hỏi 1"),
                    msg(3, "CUSTOMER", 20, "A", "hỏi 2"), msg(4, "STORE", 2, "Chủ Shop", "đáp"),
                    msg(5, "CUSTOMER", 20, "A", "hỏi 3")));
            assertEquals(List.of(new ChatBot.Turn(true, "hỏi 1\nhỏi 2"), new ChatBot.Turn(false, "đáp"),
                    new ChatBot.Turn(true, "hỏi 3")), bot.history(conv5()));
        }

        @Test
        @DisplayName("UTC-CHAT-114: Lượt cuối không phải của khách")
        void utc114() {
            when(chats.messages(5, 0, 0, 48)).thenReturn(List.of(
                    msg(1, "CUSTOMER", 20, "A", "hỏi"), msg(2, "STORE", 2, "Chủ Shop", "đáp")));
            assertEquals(List.of(), bot.history(conv5()));
        }

        @Test
        @DisplayName("UTC-CHAT-115: Mô tả tin có ảnh, đơn, sản phẩm")
        void utc115() {
            Message m = new Message(1, "CUSTOMER", 20, "A", "Cái này", "https://res.cloudinary.com/x.jpg",
                    new OrderCard(15, "ORD-15", "SHIPPING", 250000, null, 1), new ProductCard(55, "Áo thun", null, 180000L), AT);
            assertEquals("Cái này [Khách gửi một ảnh] [Đính kèm đơn hàng ORD-15] [Khách gửi kèm thẻ sản phẩm \"Áo thun\" (product_id=55)]",
                    ChatBot.describe(m));
        }

        @Test
        @DisplayName("UTC-CHAT-116: Bỏ markdown")
        void utc116() {
            assertEquals("Áo thun đẹp", ChatBot.clean("## Áo **thun** __đẹp__"));
        }

        @Test
        @DisplayName("UTC-CHAT-117: Bỏ ghi chú product_id")
        void utc117() {
            assertEquals("Áo thun giá 180.000 ₫", ChatBot.clean("Áo thun [product_id=86] giá 180.000 ₫ (product_id: 86)"));
        }

        @Test
        @DisplayName("UTC-CHAT-118: null")
        void utc118() {
            assertEquals("", ChatBot.clean(null));
        }

        @Test
        @DisplayName("UTC-CHAT-119: Cắt còn 2000 ký tự")
        void utc119() {
            assertEquals("a".repeat(2000), ChatBot.clean("a".repeat(2100)));
        }

        @Test
        @DisplayName("UTC-CHAT-120: Trợ lý lỗi thì gửi tin tự động thường")
        void utc120() throws InterruptedException {
            when(chats.storeSenderId()).thenThrow(new RuntimeException("quota"));
            CountDownLatch done = new CountDownLatch(1);
            AtomicInteger fallbacks = new AtomicInteger();
            bot.replyAsync(conv5(), () -> {
                fallbacks.incrementAndGet();
                done.countDown();
            });
            assertTrue(done.await(3, TimeUnit.SECONDS));
            assertEquals(1, fallbacks.get());
            assertEvent("Cuộc chat 5: lỗi — quota");
        }

        @Test
        @DisplayName("UTC-CHAT-121: Fallback cũng lỗi thì không ném ra ngoài luồng chat-bot")
        void utc121() throws InterruptedException {
            when(chats.storeSenderId()).thenThrow(new RuntimeException("quota"));
            assertDoesNotThrow(() -> bot.replyAsync(conv5(), () -> {
                throw new RuntimeException("fallback lỗi");
            }));
            // Luồng chat-bot vẫn sống: việc tiếp theo vẫn chạy
            CountDownLatch next = new CountDownLatch(1);
            bot.replyAsync(conv5(), next::countDown);
            assertTrue(next.await(3, TimeUnit.SECONDS));
        }

        Message image(long id) {
            return new Message(id, "CUSTOMER", 20, "A", null, url(id), null, null, AT);
        }

        String url(long id) {
            return "https://res.cloudinary.com/" + id + ".jpg";
        }

        Message card(long id, int productId) {
            return new Message(id, "BOT", 2, "Chủ Shop", null, null, null, new ProductCard(productId, "Áo " + productId, null, 180000L), AT);
        }

        @Test
        @DisplayName("UTC-CHAT-157: Câu hỏi thường gặp đã trả lời không còn là tin chờ; tin hỏi trước đó vẫn chờ")
        void utc157() {
            Message q = msg(2, "CUSTOMER", 20, "A", "Phí ship?"), a = msg(3, "FAQ", 2, "Chủ Shop", "Theo địa chỉ");
            when(chats.messages(5, 0, 0, 48)).thenReturn(List.of(q, a));
            assertEquals(List.of(), bot.history(conv5()));

            when(chats.messages(5, 0, 0, 48)).thenReturn(List.of(msg(1, "CUSTOMER", 20, "A", "Còn size M?"), q, a));
            assertEquals(List.of(new ChatBot.Turn(true, "Phí ship?"), new ChatBot.Turn(false, "Theo địa chỉ"),
                    new ChatBot.Turn(true, "Còn size M?")), bot.history(conv5()));
        }

        @Test
        @DisplayName("UTC-CHAT-158: Tin chỉ có thẻ sản phẩm không tính vào 12 tin gần nhất")
        void utc158() {
            List<Message> m = new ArrayList<>();
            for (int i = 1; i <= 7; i++) {
                m.add(msg(i * 10, "CUSTOMER", 20, "A", "hỏi " + i));
                m.add(msg(i * 10 + 1, "BOT", 2, "Chủ Shop", "đáp " + i));
                for (int k = 2; k <= 4; k++) m.add(card(i * 10 + k, 50 + k));
            }
            m.add(msg(80, "CUSTOMER", 20, "A", "hỏi 8"));
            when(chats.messages(5, 0, 0, 48)).thenReturn(m);

            List<ChatBot.Turn> turns = bot.history(conv5());
            // 12 tin có chữ gần nhất là "đáp 2" .. "hỏi 8"; "đáp 2" đứng đầu bị bỏ vì không phải lượt của khách
            assertEquals(11, turns.size());
            assertEquals(new ChatBot.Turn(true, "hỏi 3"), turns.get(0));
            assertEquals(new ChatBot.Turn(false, "đáp 3"), turns.get(1));
            assertEquals(new ChatBot.Turn(true, "hỏi 8"), turns.get(10));
        }

        @Test
        @DisplayName("UTC-CHAT-159: Ảnh khách gửi gần nhất, dừng ở câu trả lời trước đó")
        void utc159() {
            List<Message> m = new ArrayList<>(List.of(image(1), msg(2, "BOT", 2, "Chủ Shop", "đáp"), image(3)));
            assertEquals(List.of(url(3)), ChatBot.customerImages(m));
            m.add(msg(4, "BOT", 2, "Chủ Shop", "có mẫu này"));
            m.add(msg(5, "CUSTOMER", 20, "A", "còn size M không"));
            assertEquals(List.of(url(3)), ChatBot.customerImages(m));
        }

        @Test
        @DisplayName("UTC-CHAT-160: Gửi 4 ảnh liền nhau chỉ lấy 3 ảnh mới nhất; không có ảnh thì rỗng")
        void utc160() {
            assertEquals(List.of(url(7), url(8), url(9)), ChatBot.customerImages(List.of(image(6), image(7), image(8), image(9))));
            assertEquals(List.of(), ChatBot.customerImages(List.of(msg(1, "CUSTOMER", 20, "A", "chào shop"))));
        }

        @Test
        @DisplayName("UTC-CHAT-206: Chữ khách tự viết: không lấy lời trợ lý, nhân viên và tin chỉ có ảnh")
        void utc206() {
            assertEquals(List.of("mình ở Vinh", "còn size M không"), ChatBot.customerTexts(List.of(
                    msg(1, "CUSTOMER", 20, "A", "mình ở Vinh"), msg(2, "BOT", 2, "Chủ Shop", "Hà Nội hôm nay mát"),
                    msg(3, "STORE", 2, "Chủ Shop", "Shop ở Hà Nội"), image(4), msg(5, "CUSTOMER", 20, "A", "còn size M không"))));
        }

        @Test
        @DisplayName("UTC-CHAT-161: Nói chuyển nhân viên mà không gọi công cụ thì vẫn chuyển thật")
        void utc161() {
            when(gemini.model()).thenReturn(new FakeModel(r -> FakeModel.text(
                    "Rất tiếc vì sự cố này ạ. Mình xin chuyển bộ phận nhân viên hỗ trợ ngay để giải quyết giúp bạn nhé.")));
            bot.reply(conv5());
            verify(chats).insertMessage(5, 2, "HANDOFF",
                    "Mình đã chuyển câu hỏi của bạn cho nhân viên cửa hàng. Nhân viên sẽ trả lời bạn sớm nhất có thể nhé!",
                    null, null, null);
            verify(chats, never()).insertMessage(anyInt(), anyInt(), eq("BOT"), any(), any(), any(), any());
        }

        @Test
        @DisplayName("UTC-CHAT-162: Câu khẳng định đã / đang chuyển nhân viên")
        void utc162() {
            assertTrue(ChatBot.claimsHandoff("Mình chuyển thông tin cho nhân viên hỗ trợ bạn ngay nhé"));
            assertTrue(ChatBot.claimsHandoff("Mình đã chuyển cho nhân viên, họ sẽ trả lời sớm nhất có thể."));
        }

        @Test
        @DisplayName("UTC-CHAT-163: Câu hỏi lại, đề nghị hoặc nói về nhân viên giao hàng không phải là chuyển")
        void utc163() {
            assertFalse(ChatBot.claimsHandoff("Bạn có muốn mình chuyển cho nhân viên không ạ?"));
            assertFalse(ChatBot.claimsHandoff("Nếu bạn muốn, mình sẽ chuyển cho nhân viên nhé."));
            assertFalse(ChatBot.claimsHandoff("Mình có thể chuyển bạn cho nhân viên."));
            assertFalse(ChatBot.claimsHandoff("Mình thấy đơn đã chuyển cho nhân viên GHN rồi ạ."));
            assertFalse(ChatBot.claimsHandoff("Đơn đã chuyển cho nhân viên giao hàng."));
            assertFalse(ChatBot.claimsHandoff(null));
        }

        void imageNotFound() {
            var p = new ImageSearchResult.Product(56, "Áo 56", "Áo", null, null, null, 0.7, null);
            when(images.search(any())).thenReturn(
                    new ImageSearchResult("NOT_FOUND", "Shop chưa có mẫu này.", null, null, List.of(p), "Áo"));
            when(gemini.model()).thenReturn(new FakeModel(r -> FakeModel.afterTool(r)
                    ? FakeModel.text("Shop chưa có mẫu này ạ") : FakeModel.tool(r, "search_by_image", null)));
        }

        @Test
        @DisplayName("UTC-CHAT-164: Không có đúng mẫu trong ảnh thì gửi thẻ các mẫu gần giống sau câu trả lời")
        void utc164() {
            imageNotFound();
            when(chats.messages(5, 0, 0, 48)).thenReturn(List.of(image(1)));
            bot.reply(conv5());
            var order = inOrder(chats);
            order.verify(chats).insertMessage(5, 2, "BOT", "Shop chưa có mẫu này ạ", null, null, null);
            order.verify(chats).insertMessage(5, 2, "BOT", null, null, null, 56);
        }

        @Test
        @DisplayName("UTC-CHAT-165: Hỏi tiếp về ảnh cũ thì không gửi lại thẻ")
        void utc165() {
            imageNotFound();
            when(chats.messages(5, 0, 0, 48)).thenReturn(List.of(image(1), msg(2, "BOT", 2, "Chủ Shop", "chưa có"),
                    card(3, 56), msg(4, "CUSTOMER", 20, "A", "thật à")));
            bot.reply(conv5());
            verify(chats).insertMessage(5, 2, "BOT", "Shop chưa có mẫu này ạ", null, null, null);
            verify(chats, never()).insertMessage(anyInt(), anyInt(), anyString(), isNull(), any(), any(), any());
        }
    }

    // ================================================================== ChatWeather, ChatImageSearch

    @Nested
    @DisplayName("ChatWeather")
    class Weather {
        final ChatWeather weather = new ChatWeather();

        @Test
        @DisplayName("UTC-CHAT-166: Nhiều nơi trùng tên thì chọn nơi đông dân nhất")
        void utc166() {
            assertEquals("Hà Nội", ChatWeather.biggest(json("{\"results\":[{\"name\":\"Làng\"},"
                    + "{\"name\":\"Hà Nội\",\"population\":8000000},{\"name\":\"Nơi nhỏ\",\"population\":5000}]}")).get("name").asText());
        }

        @Test
        @DisplayName("UTC-CHAT-167: Không có kết quả hoặc chỉ có nơi không ghi số dân")
        void utc167() {
            assertNull(ChatWeather.biggest(json("{\"results\":[{\"name\":\"Thạch Thất\"}]}")));
            assertNull(ChatWeather.biggest(json("{}")));
        }

        @Test
        @DisplayName("UTC-CHAT-168: Không có tên thành phố thì báo lỗi, không gọi dịch vụ")
        void utc168() {
            String error = "Không tìm thấy thành phố này. Hãy dùng tên thành phố lớn gần nhất, ví dụ Hà Nội, Vinh.";
            assertEquals(error, weather.weather(null).get("error").asText());
            assertEquals(error, weather.weather("   ").get("error").asText());
        }

        @Test
        @DisplayName("UTC-CHAT-169: Tóm tắt thời tiết hiện tại và dự báo từng ngày")
        void utc169() {
            JsonNode r = weather.summary("Hà Nội", json("""
                    {"current":{"temperature_2m":24.6,"apparent_temperature":26.4,"relative_humidity_2m":80,"weather_code":3},
                     "daily":{"time":["2026-12-20","2026-12-21"],"weather_code":[0,63],"temperature_2m_max":[27.5,22.2],
                              "temperature_2m_min":[18.4,16.6],"precipitation_probability_max":[5,90]}}"""));
            assertEquals("Hà Nội", r.get("city").asText());
            assertEquals(json("{\"weather\":\"Nhiều mây\",\"temperature_c\":25,\"feels_like_c\":26,\"humidity_percent\":80}").toString(),
                    r.get("now").toString());
            assertEquals(2, r.get("forecast").size());
            JsonNode rain = r.get("forecast").get(1);
            assertEquals("Thứ Hai 21/12/2026", rain.get("date").asText());
            assertEquals("Mưa vừa", rain.get("weather").asText());
            assertEquals(17, rain.get("min_c").asInt());
            assertEquals(22, rain.get("max_c").asInt());
            assertEquals(90, rain.get("rain_chance_percent").asInt());
        }

        @Test
        @DisplayName("UTC-CHAT-170: Đổi mã thời tiết WMO thành chữ")
        void utc170() {
            Map<Integer, String> expected = new LinkedHashMap<>();
            expected.put(0, "Trời quang");
            expected.put(2, "Ít mây");
            expected.put(3, "Nhiều mây");
            expected.put(48, "Sương mù");
            expected.put(51, "Mưa phùn");
            expected.put(61, "Mưa nhỏ");
            expected.put(81, "Mưa vừa");
            expected.put(65, "Mưa to");
            expected.put(71, "Tuyết");
            expected.put(99, "Mưa dông");
            expected.put(-1, "Không rõ");
            expected.put(100, "Không rõ");
            expected.forEach((code, text) -> assertEquals(text, ChatWeather.describe(code), "mã " + code));
        }
    }

    @Nested
    @DisplayName("ChatImageSearch.search")
    class ImageDownload {
        @Test
        @DisplayName("UTC-CHAT-171: Link ảnh không phải Cloudinary thì từ chối, không tải")
        void utc171() {
            ImageSearchService search = mock(ImageSearchService.class);
            ChatImageSearch images = new ChatImageSearch(search);
            api(400, "IMAGE_URL", "Ảnh không hợp lệ.", () -> images.search("https://example.com/a.jpg"));
            api(400, "IMAGE_URL", "Ảnh không hợp lệ.", () -> images.search("http://res.cloudinary.com/a.jpg"));
            api(400, "IMAGE_URL", "Ảnh không hợp lệ.", () -> images.search(null));
            verifyNoInteractions(search);
        }
    }

    // ================================================================== ChatKnowledge

    static EmbeddingModel embeddingModel(RuntimeException failure) {
        return new EmbeddingModel() {
            @Override
            public Response<List<Embedding>> embedAll(List<TextSegment> segments) {
                if (failure != null) throw failure;
                return Response.from(segments.stream().map(s -> Embedding.from(new float[] {1f, 0f})).toList());
            }
        };
    }

    static EmbeddingMatch<TextSegment> match(double relevance, String type, String key, String text) {
        TextSegment s = TextSegment.from(text, Metadata.from(ChatKnowledgeLoader.TYPE, type).put(ChatKnowledgeLoader.KEY, key));
        return new EmbeddingMatch<>(relevance, type + ":" + key, Embedding.from(new float[] {1f, 0f}), s);
    }

    @Nested
    @DisplayName("ChatKnowledge")
    class Knowledge {
        ChatKnowledgeRepository repo;
        MySqlEmbeddingStore store;
        GeminiEmbeddings embeddings;
        ChatAutoReply settings;
        ChatKnowledge knowledge;

        @BeforeEach
        void setUp() {
            repo = mock(ChatKnowledgeRepository.class);
            store = mock(MySqlEmbeddingStore.class);
            embeddings = mock(GeminiEmbeddings.class);
            settings = mock(ChatAutoReply.class);
            when(settings.workingHoursText()).thenReturn("08:00 – 22:00");
            knowledge = new ChatKnowledge(repo, store, embeddings, settings);
        }

        @Test
        @DisplayName("UTC-CHAT-122: Câu hỏi rỗng không gọi Gemini")
        void utc122() {
            assertEquals(List.of(), knowledge.search("   ", Set.of(ChatKnowledge.FAQ, ChatKnowledge.POLICY), 3));
            verifyNoInteractions(embeddings);
        }

        @Test
        @DisplayName("UTC-CHAT-123: Kho chưa có đoạn nào đúng loại")
        void utc123() {
            when(store.hasAny(Set.of(ChatKnowledge.PRODUCT))).thenReturn(false);
            assertEquals(List.of(), knowledge.search("áo đi biển", Set.of(ChatKnowledge.PRODUCT), 12));
            verifyNoInteractions(embeddings);
        }

        @Test
        @DisplayName("UTC-CHAT-124: Bỏ đoạn thấp hơn điểm cao nhất quá 0.05")
        void utc124() {
            when(store.hasAny(any())).thenReturn(true);
            when(embeddings.queryModel()).thenReturn(embeddingModel(null));
            when(store.search(any())).thenReturn(new EmbeddingSearchResult<>(List.of(
                    match(0.86, "FAQ", "faq-0", "Phí giao hàng"), match(0.85, "POLICY", "shipping", "Giao hàng"),
                    match(0.83, "POLICY", "return", "Đổi trả"))));
            List<ChatKnowledge.Hit> hits = knowledge.search("có freeship không", Set.of(ChatKnowledge.FAQ, ChatKnowledge.POLICY), 3);
            assertEquals(2, hits.size());
            assertEquals(0.72, hits.get(0).score(), 1e-9);
            assertEquals(0.70, hits.get(1).score(), 1e-9);
        }

        @Test
        @DisplayName("UTC-CHAT-125: Gemini lỗi khi tạo vector câu hỏi")
        void utc125() {
            when(store.hasAny(any())).thenReturn(true);
            when(embeddings.queryModel()).thenReturn(embeddingModel(new RuntimeException("connect timed out")));
            assertThrows(GeminiException.class,
                    () -> knowledge.search("có freeship không", Set.of(ChatKnowledge.FAQ, ChatKnowledge.POLICY), 3));
        }

        @Test
        @DisplayName("UTC-CHAT-126: Hai vector trùng nhau")
        void utc126() {
            assertEquals(1.0, ChatKnowledge.cosine(new float[] {1, 0}, new float[] {1, 0}), 1e-9);
        }

        @Test
        @DisplayName("UTC-CHAT-127: Hai vector vuông góc")
        void utc127() {
            assertEquals(0.0, ChatKnowledge.cosine(new float[] {1, 0}, new float[] {0, 1}), 1e-9);
        }

        @Test
        @DisplayName("UTC-CHAT-128: Khác số chiều / vector 0")
        void utc128() {
            assertEquals(0.0, ChatKnowledge.cosine(new float[] {1, 0}, new float[] {1, 0, 0}));
            assertEquals(0.0, ChatKnowledge.cosine(new float[] {0, 0}, new float[] {1, 0}));
        }

        @Test
        @DisplayName("UTC-CHAT-129: Chưa có Gemini API key")
        void utc129() {
            when(embeddings.configured()).thenReturn(false);
            assertEquals(new ChatKnowledge.SyncResult(0, 0, 0, "Chưa cấu hình Gemini API key"), knowledge.sync());
        }

        @Test
        @DisplayName("UTC-CHAT-130: Chưa chạy migration")
        void utc130() {
            when(embeddings.configured()).thenReturn(true);
            when(store.ready()).thenReturn(false);
            assertEquals(new ChatKnowledge.SyncResult(0, 0, 0, "Chưa chạy migration 2026-11-24_chat_rag.sql"), knowledge.sync());
        }

        /** Cho loader trả đúng total đoạn (sản phẩm + các chính sách có sẵn); trả về danh sách đoạn. */
        List<TextSegment> chunks(int total) {
            int base = new ChatKnowledgeLoader(repo, settings).chunks().size(); // chính sách + giờ làm việc
            List<ProductDoc> products = IntStream.rangeClosed(1, total - base)
                    .mapToObj(i -> new ProductDoc(i, "Sản phẩm " + i, "Áo", "Mô tả " + i)).toList();
            when(repo.productsForIndex()).thenReturn(products);
            List<TextSegment> all = new ChatKnowledgeLoader(repo, settings).chunks();
            assertEquals(total, all.size());
            return all;
        }

        static String id(TextSegment s) {
            return s.metadata().getString(ChatKnowledgeLoader.TYPE) + ":" + s.metadata().getString(ChatKnowledgeLoader.KEY);
        }

        void syncSetup() {
            when(embeddings.configured()).thenReturn(true);
            when(store.ready()).thenReturn(true);
            when(embeddings.modelName()).thenReturn("gemini-embedding-001");
            when(embeddings.embedDocuments(anyList())).thenAnswer(i -> {
                List<?> batch = i.getArgument(0);
                return batch.stream().map(b -> new float[] {1f, 0f}).toList();
            });
        }

        @Test
        @DisplayName("UTC-CHAT-131: Chỉ tạo embedding cho đoạn mới / đổi, xóa đoạn không còn")
        @SuppressWarnings("unchecked")
        void utc131() {
            syncSetup();
            List<TextSegment> all = chunks(120);
            Map<String, String> stored = new HashMap<>();
            for (int i = 0; i < 100; i++) stored.put(id(all.get(i)), ChatKnowledge.hash("gemini-embedding-001", all.get(i).text()));
            stored.put("PRODUCT:901", "x");
            stored.put("PRODUCT:902", "x");
            stored.put("PRODUCT:903", "x");
            when(store.storedHashes()).thenReturn(stored);

            assertEquals(new ChatKnowledge.SyncResult(120, 20, 3, null), knowledge.sync());
            ArgumentCaptor<List<TextSegment>> batches = ArgumentCaptor.forClass(List.class);
            verify(embeddings, times(1)).embedDocuments(batches.capture());
            assertEquals(20, batches.getValue().size());
            ArgumentCaptor<List<String>> ids = ArgumentCaptor.forClass(List.class);
            verify(store).addAll(ids.capture(), anyList(), anyList());
            assertEquals(20, ids.getValue().size());
            verify(store).removeAll(ArgumentMatchersHelper.collection(Set.of("PRODUCT:901", "PRODUCT:902", "PRODUCT:903")));
            verify(store).reload();
        }

        @Test
        @DisplayName("UTC-CHAT-132: 120 đoạn mới chia thành lô 50, 50, 20")
        @SuppressWarnings("unchecked")
        void utc132() {
            syncSetup();
            chunks(120);
            when(store.storedHashes()).thenReturn(Map.of());
            assertEquals(new ChatKnowledge.SyncResult(120, 120, 0, null), knowledge.sync());
            ArgumentCaptor<List<TextSegment>> batches = ArgumentCaptor.forClass(List.class);
            verify(embeddings, times(3)).embedDocuments(batches.capture());
            assertEquals(List.of(50, 50, 20), batches.getAllValues().stream().map(List::size).toList());
        }

        @Test
        @DisplayName("UTC-CHAT-133: Ghi rồi đọc lại vector")
        void utc133() {
            assertArrayEquals(new float[] {1.5f, -2.0f}, ChatKnowledge.fromBytes(ChatKnowledge.toBytes(new float[] {1.5f, -2.0f})));
        }

        @Test
        @DisplayName("UTC-CHAT-134: 5 byte không chia hết cho 4")
        void utc134() {
            IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> ChatKnowledge.fromBytes(new byte[5]));
            assertEquals("Dữ liệu vector không hợp lệ (5 byte).", e.getMessage());
        }
    }

    /** So khớp tham số Collection theo tập phần tử (removeAll có nhiều overload). */
    static final class ArgumentMatchersHelper {
        static Collection<String> collection(Set<String> expected) {
            return org.mockito.ArgumentMatchers.<Collection<String>>argThat(c -> c != null && Set.copyOf(c).equals(expected));
        }
    }

    // ================================================================== ChatTools

    @Nested
    @DisplayName("ChatTools")
    class Tools {
        ChatRepository chats;
        ShopRepository shop;
        ChatKnowledge knowledge;
        GhnClient ghn;
        ChatImageSearch images = mock(ChatImageSearch.class);
        ChatWeather weather = mock(ChatWeather.class);
        BodyProfileRepository profiles = mock(BodyProfileRepository.class);
        SizeGuideService guides = mock(SizeGuideService.class);
        PromotionRepository promotionRows = mock(PromotionRepository.class);
        /** Chữ khách đã viết trong chat; thêm vào trước khi gọi công cụ. */
        List<String> customerTexts = new ArrayList<>();
        ChatTools tools;

        @BeforeEach
        void setUp() {
            chats = mock(ChatRepository.class);
            shop = mock(ShopRepository.class);
            knowledge = mock(ChatKnowledge.class);
            ghn = mock(GhnClient.class);
            tools = tools("https://res.cloudinary.com/x.jpg");
        }

        ChatTools tools(String... imageUrls) {
            return new ChatTools(chats, new ChatAutoReply(settingsRepo(Map.of())), shop, knowledge, ghn, 20,
                    images, List.of(imageUrls), customerTexts, weather, new ChatSizeAdvice(profiles, guides),
                    new ChatShopping(chats, shop, null, null, new PricingService(promotionRows), null, null));
        }

        ChatKnowledge.Hit hit(String key) {
            return new ChatKnowledge.Hit(ChatKnowledge.PRODUCT, key, "Sản phẩm " + key, 0.7);
        }

        void product(int id, long... prices) {
            when(shop.findProduct(id)).thenReturn(Map.of("productName", "Sản phẩm " + id, "categoryName", "Áo"));
            List<Map<String, Object>> variants = new ArrayList<>();
            for (long p : prices) variants.add(Map.of("price", p, "stock", 3));
            when(shop.findVariants(id)).thenReturn(variants);
        }

        Map<String, Object> row(long id, long min) {
            return Map.of("productId", id, "productName", "Sản phẩm " + id, "categoryName", "Áo",
                    "minPrice", min, "maxPrice", min, "totalStock", 5);
        }

        List<Long> ids(JsonNode result) {
            List<Long> out = new ArrayList<>();
            result.get("products").forEach(p -> out.add(p.get("product_id").asLong()));
            return out;
        }

        @Test
        @DisplayName("UTC-CHAT-135: Tìm theo nghĩa, không lặp sản phẩm nhiều đoạn")
        void utc135() {
            when(knowledge.search(eq("áo đi biển"), eq(Set.of(ChatKnowledge.PRODUCT)), eq(12)))
                    .thenReturn(List.of(hit("55"), hit("55#1"), hit("56")));
            product(55, 180000, 200000);
            product(56, 150000);
            JsonNode r = json(tools.searchProducts("áo đi biển", null));
            assertEquals(List.of(55L, 56L), ids(r));
            JsonNode p55 = r.get("products").get(0);
            assertEquals("180.000 ₫", p55.get("price_from").asText());
            assertEquals("200.000 ₫", p55.get("price_to").asText());
            assertTrue(p55.get("in_stock").asBoolean());
            assertFalse(r.has("note"));
        }

        @Test
        @DisplayName("UTC-CHAT-136: Tìm theo nghĩa lỗi thì chỉ tìm theo tên")
        void utc136() {
            when(knowledge.search(anyString(), any(), anyInt())).thenThrow(geminiError());
            when(shop.findProducts(eq("áo thun"), isNull(), isNull(), eq(0), eq(12))).thenReturn(List.of(row(1, 100000), row(2, 120000)));
            JsonNode r = json(tools.searchProducts("áo thun", null));
            assertEquals(List.of(1L, 2L), ids(r));
            assertFalse(r.has("error"));
        }

        @Test
        @DisplayName("UTC-CHAT-137: Bớt dần từ cuối khi tên không khớp")
        void utc137() {
            when(shop.findProducts(eq("giày"), isNull(), isNull(), eq(0), eq(12))).thenReturn(List.of(row(1, 300000), row(2, 400000)));
            JsonNode r = json(tools.searchProducts("giày màu đen", null));
            assertEquals(2, r.get("products").size());
            assertEquals("Không có tên khớp đúng \"giày màu đen\", đây là kết quả cho \"giày\". Màu / size của từng sản phẩm xem bằng get_product.",
                    r.get("note").asText());
        }

        @Test
        @DisplayName("UTC-CHAT-138: Vượt ngân sách")
        void utc138() {
            when(knowledge.search(anyString(), any(), anyInt())).thenReturn(List.of(hit("55")));
            product(55, 180000);
            when(shop.findProducts(eq("áo"), isNull(), isNull(), eq(0), eq(12))).thenReturn(List.of(row(55, 180000)));
            JsonNode r = json(tools.searchProducts("áo", 150000L));
            assertEquals(0, r.get("products").size());
            assertEquals("Không tìm thấy sản phẩm phù hợp", r.get("note").asText());
        }

        @Test
        @DisplayName("UTC-CHAT-139: Tối đa 6 sản phẩm")
        void utc139() {
            List<ChatKnowledge.Hit> hits = new ArrayList<>();
            for (int i = 1; i <= 10; i++) {
                hits.add(hit(String.valueOf(i)));
                product(i, 100000);
            }
            when(knowledge.search(anyString(), any(), anyInt())).thenReturn(hits);
            assertEquals(6, json(tools.searchProducts("áo", null)).get("products").size());
        }

        @Test
        @DisplayName("UTC-CHAT-140: Trả đúng các đoạn chính sách tìm được")
        void utc140() {
            when(knowledge.search("có freeship không", Set.of(ChatKnowledge.FAQ, ChatKnowledge.POLICY), 3)).thenReturn(List.of(
                    new ChatKnowledge.Hit("FAQ", "faq-0", "Hỏi: Phí giao hàng?\nĐáp: Theo địa chỉ.", 0.72),
                    new ChatKnowledge.Hit("POLICY", "return", "Đổi trả trong 3 ngày.", 0.70)));
            JsonNode r = json(tools.searchPolicies("có freeship không"));
            assertEquals(2, r.get("results").size());
            assertEquals("Hỏi: Phí giao hàng?\nĐáp: Theo địa chỉ.", r.get("results").get(0).asText());
            assertEquals("Đổi trả trong 3 ngày.", r.get("results").get(1).asText());
            assertFalse(r.has("note"));
        }

        @Test
        @DisplayName("UTC-CHAT-141: Không tìm được thì trả toàn bộ FAQ + chính sách")
        void utc141() {
            when(knowledge.search(anyString(), any(), anyInt())).thenReturn(List.of());
            JsonNode r = json(tools.searchPolicies("xyz"));
            List<String> results = new ArrayList<>();
            r.get("results").forEach(n -> results.add(n.asText()));
            assertEquals(3, results.stream().filter(s -> s.startsWith("Hỏi: ")).count());
            assertTrue(results.contains("Hỏi: Phí giao hàng bao nhiêu?\nĐáp: Phí giao hàng được tính theo địa chỉ và hiện ngay ở bước đặt hàng trước khi bạn xác nhận."));
            assertTrue(results.size() > 3, "phải có cả các chính sách");
            assertEquals("Không tìm được đoạn sát nghĩa, đây là toàn bộ chính sách và câu hỏi thường gặp của cửa hàng.", r.get("note").asText());
        }

        @Test
        @DisplayName("UTC-CHAT-142: Xem chi tiết sản phẩm")
        void utc142() {
            when(shop.findProduct(55)).thenReturn(Map.of("productName", "Áo thun", "categoryName", "Áo", "description", "Áo cotton"));
            when(shop.findVariants(55)).thenReturn(List.of(Map.of("size", "M", "color", "Đen", "price", 180000L, "stock", 3)));
            JsonNode r = json(tools.getProduct(55));
            assertEquals(55, tools.productCard());
            assertEquals(55, r.get("product_id").asInt());
            assertEquals("Áo thun", r.get("name").asText());
            assertEquals("Áo", r.get("category").asText());
            assertEquals("Áo cotton", r.get("description").asText());
            JsonNode v = r.get("variants").get(0);
            assertEquals("M", v.get("size").asText());
            assertEquals("Đen", v.get("color").asText());
            assertEquals("180.000 ₫", v.get("price").asText());
            assertEquals(3, v.get("available").asInt());
        }

        @Test
        @DisplayName("UTC-CHAT-143: Không có mã sản phẩm")
        void utc143() {
            JsonNode r = json(tools.getProduct(null));
            assertNull(tools.productCard());
            assertEquals("Không tìm thấy sản phẩm đang bán với mã này", r.get("error").asText());
        }

        @Test
        @DisplayName("UTC-CHAT-144: Lỗi khi đọc sản phẩm")
        void utc144() {
            when(shop.findProduct(55)).thenThrow(new RuntimeException("DB down"));
            assertEquals("{\"error\":\"Không lấy được dữ liệu\"}", tools.getProduct(55));
        }

        @Test
        @DisplayName("UTC-CHAT-145: Đơn đang xử lý + đơn gần nhất, bỏ trùng, mới nhất trước")
        void utc145() {
            RecentOrder o15 = order("ORD-15", "SHIPPING", LocalDateTime.of(2026, 12, 10, 3, 0), "GHN", "GHN123");
            RecentOrder o12 = order("ORD-12", "COMPLETED", LocalDateTime.of(2026, 11, 20, 3, 0), "GHN", "GHN100");
            when(chats.ordersWithStatus(20, ChatTools.ACTIVE_STATUSES, 10)).thenReturn(List.of(o15));
            when(chats.recentOrders(20, 5)).thenReturn(List.of(o15, o12));
            JsonNode r = json(tools.getMyOrders(null));
            List<String> numbers = new ArrayList<>();
            r.get("orders").forEach(o -> numbers.add(o.get("order_number").asText()));
            assertEquals(List.of("ORD-15", "ORD-12"), numbers);
            assertEquals("Gồm mọi đơn đang xử lý và 5 đơn gần nhất; đơn cũ hơn đã hoàn thành / hủy có thể không có trong danh sách.",
                    r.get("note").asText());
        }

        @Test
        @DisplayName("UTC-CHAT-146: Lọc theo trạng thái")
        void utc146() {
            when(chats.ordersWithStatus(20, List.of("SHIPPING"), 10))
                    .thenReturn(List.of(order("ORD-15", "SHIPPING", AT, "GHN", "GHN123")));
            JsonNode r = json(tools.getMyOrders(" shipping "));
            assertEquals("Đang giao", r.get("filter").asText());
            assertEquals(1, r.get("orders").size());
            assertEquals("ORD-15", r.get("orders").get(0).get("order_number").asText());
            assertEquals("Đang giao", r.get("orders").get(0).get("status").asText());
        }

        @Test
        @DisplayName("UTC-CHAT-147: Trạng thái không hợp lệ")
        void utc147() {
            JsonNode r = json(tools.getMyOrders("abc"));
            assertTrue(r.get("error").asText().startsWith("Trạng thái không hợp lệ. Dùng một trong: "), r.toString());
        }

        @Test
        @DisplayName("UTC-CHAT-148: Khách chưa có đơn")
        void utc148() {
            JsonNode r = json(tools.getMyOrders(null));
            assertEquals(0, r.get("orders").size());
            assertEquals("Khách chưa có đơn hàng online nào", r.get("note").asText());
        }

        @Test
        @DisplayName("UTC-CHAT-149: Không có mã đơn")
        void utc149() {
            assertEquals("Vui lòng cho biết mã đơn hàng cần tra.", json(tools.trackOrder("  ")).get("error").asText());
        }

        @Test
        @DisplayName("UTC-CHAT-150: Sai mã hoặc đơn của khách khác")
        void utc150() {
            when(chats.ownOrder(20, "ORD-99")).thenReturn(Optional.empty());
            assertEquals("Không tìm thấy đơn ORD-99 trong các đơn của bạn.", json(tools.trackOrder("ORD-99")).get("error").asText());
        }

        void ghnOrder() {
            when(chats.ownOrder(20, "ORD-15")).thenReturn(Optional.of(order("ORD-15", "SHIPPING", AT, "GHN", "GHN123")));
            when(ghn.isConfigured()).thenReturn(true);
        }

        @Test
        @DisplayName("UTC-CHAT-151: Hành trình GHN")
        void utc151() {
            ghnOrder();
            when(ghn.journey("GHN123")).thenReturn(List.of(new GhnClient.Step("picked", "2026-12-10T03:00:00Z")));
            JsonNode r = json(tools.trackOrder("ORD-15"));
            assertEquals("Giao Hàng Nhanh", r.get("carrier").asText());
            assertEquals(1, r.get("journey").size());
            assertEquals("10:00 10/12/2026", r.get("journey").get(0).get("time").asText());
            assertEquals("GHN đã lấy hàng", r.get("journey").get(0).get("event").asText());
        }

        @Test
        @DisplayName("UTC-CHAT-152: GHN lỗi thì trả trạng thái cửa hàng ghi nhận")
        void utc152() {
            ghnOrder();
            when(ghn.journey("GHN123")).thenThrow(new RuntimeException("GHN timeout"));
            JsonNode r = json(tools.trackOrder("ORD-15"));
            assertEquals("Chưa lấy được hành trình từ GHN lúc này, đây là trạng thái mới nhất cửa hàng ghi nhận.", r.get("note").asText());
            assertFalse(r.has("journey"));
        }

        @Test
        @DisplayName("UTC-CHAT-153: Đơn cửa hàng tự giao")
        void utc153() {
            when(chats.ownOrder(20, "ORD-17")).thenReturn(Optional.of(order("ORD-17", "SHIPPING", AT, "SELF", null)));
            assertEquals("Đơn do cửa hàng tự giao nên không có hành trình chi tiết.", json(tools.trackOrder("ORD-17")).get("note").asText());
        }

        @Test
        @DisplayName("UTC-CHAT-154: Đơn chưa giao cho đơn vị vận chuyển")
        void utc154() {
            when(chats.ownOrder(20, "ORD-16")).thenReturn(Optional.of(order("ORD-16", "PENDING_CONFIRMATION", AT, null, null)));
            assertEquals("Đơn chưa được giao cho đơn vị vận chuyển.", json(tools.trackOrder("ORD-16")).get("note").asText());
        }

        @Test
        @DisplayName("UTC-CHAT-155: Chuyển cho nhân viên")
        void utc155() {
            assertEquals("{\"result\":\"Đã chuyển cho nhân viên\"}", tools.handoffToStaff("khách muốn gặp nhân viên"));
            assertTrue(tools.handedOff());
        }

        @Test
        @DisplayName("UTC-CHAT-156: Thời gian GHN không đọc được")
        void utc156() {
            assertEquals("", ChatTools.ghnTime("abc"));
            assertEquals("", ChatTools.ghnTime(null));
        }

        BigDecimal n(String v) {
            return new BigDecimal(v);
        }

        void savedBody() {
            when(profiles.findByUserId(20)).thenReturn(Optional.of(
                    new BodyProfile(20, "MALE", n("170.0"), n("60.0"), null, null, null, null, "REGULAR", AT)));
        }

        SizeGuide guideM() {
            var row = new SizeChartRow("M", n("165"), n("172"), n("55"), n("65"), null, null, null, null, null, null, null, null, 1);
            var fit = new SizeRecommendation.SizeFit("M", 0, true, List.of(
                    new SizeRecommendation.MeasureFit("height", "Chiều cao", n("170"), n("165"), n("172"), "FIT")));
            return new SizeGuide(List.of(row), new SizeRecommendation("M", "HIGH", true, null, false, List.of(fit)), false, false, "TOP");
        }

        @Test
        @DisplayName("UTC-CHAT-182: Xem số đo khách đã lưu, số đo chưa nhập thì không có")
        void utc182() {
            savedBody();
            JsonNode r = json(tools.getMyMeasurements());
            assertEquals("Nam", r.get("gender").asText());
            assertEquals("170 cm", r.get("height").asText());
            assertEquals("60 kg", r.get("weight").asText());
            assertEquals("Vừa", r.get("fit_preference").asText());
            assertFalse(r.has("chest"));
        }

        @Test
        @DisplayName("UTC-CHAT-183: Khách chưa lưu số đo")
        void utc183() {
            when(profiles.findByUserId(20)).thenReturn(Optional.empty());
            assertEquals("Khách chưa lưu số đo. Hỏi khách chiều cao và cân nặng, hoặc mời khách lưu ở mục Số đo của tôi trong tài khoản.",
                    json(tools.getMyMeasurements()).get("note").asText());
        }

        @Test
        @DisplayName("UTC-CHAT-184: Gợi ý size theo số đo đã lưu và gắn thẻ sản phẩm")
        void utc184() {
            savedBody();
            when(guides.guide(55, null, new BodyProfileRequest("MALE", n("170.0"), n("60.0"), null, null, null, null, "REGULAR")))
                    .thenReturn(guideM());
            JsonNode r = json(tools.suggestSize(55, null, null, null, null, null, null));
            assertEquals("M", r.get("recommended_size").asText());
            assertTrue(r.get("in_stock").asBoolean());
            assertEquals("số đo khách đã lưu", r.get("based_on").asText());
            assertEquals("165 - 172 cm", r.get("size_chart").get(0).get("height").asText());
            assertEquals("vừa", r.get("details").get("Chiều cao").asText());
            assertEquals(55, tools.productCard());
        }

        @Test
        @DisplayName("UTC-CHAT-185: Khách nói chiều cao, cân nặng thì không trộn với số đo đã lưu")
        void utc185() {
            savedBody();
            when(guides.guide(55, null, new BodyProfileRequest(null, n("160.0"), n("50.0"), null, null, null, null, null)))
                    .thenReturn(guideM());
            JsonNode r = json(tools.suggestSize(55, 160.0, 50.0, null, null, null, null));
            assertEquals("số đo khách nói trong chat", r.get("based_on").asText());
            verifyNoInteractions(profiles);
        }

        @Test
        @DisplayName("UTC-CHAT-186: Khách chỉ nói chiều cao thì yêu cầu thêm cân nặng")
        void utc186() {
            assertEquals("Cần cả chiều cao và cân nặng để gợi ý size. Hỏi khách phần còn thiếu.",
                    json(tools.suggestSize(55, 160.0, null, null, null, null, null)).get("error").asText());
            verifyNoInteractions(guides);
        }

        @Test
        @DisplayName("UTC-CHAT-187: Giá báo khách đã trừ khuyến mãi đang chạy, kèm giá gốc")
        void utc187() {
            when(promotionRows.findRunningProductPromotions(any())).thenReturn(List.of(new Promotion(9, "PRODUCT_DISCOUNT", "Sale", null,
                    "PERCENT", n("10"), BigDecimal.ZERO, null, null, 0, List.of(55), AT, AT.plusYears(1), "ACTIVE")));
            product(55, 200000);
            JsonNode v = json(tools.getProduct(55)).get("variants").get(0);
            assertEquals("180.000 ₫", v.get("price").asText());
            assertEquals("200.000 ₫", v.get("original_price").asText());
        }

        SizeGuide guide(List<SizeChartRow> chart, SizeRecommendation rec, boolean standard, String kind) {
            return new SizeGuide(chart, rec, false, standard, kind);
        }

        @Test
        @DisplayName("UTC-CHAT-188: Khách chỉ nói vòng ngực thì ghép với số đo đã lưu")
        void utc188() {
            savedBody();
            when(guides.guide(55, null, new BodyProfileRequest("MALE", n("170.0"), n("60.0"), n("95.0"), null, null, null, "REGULAR")))
                    .thenReturn(guideM());
            JsonNode r = json(tools.suggestSize(55, null, null, 95.0, null, null, null));
            assertEquals("M", r.get("recommended_size").asText());
            assertEquals("số đo khách đã lưu", r.get("based_on").asText());
        }

        @Test
        @DisplayName("UTC-CHAT-189: Size gợi ý hết hàng, bảng size chuẩn: báo size gần nhất còn hàng và nói là ước lượng")
        void utc189() {
            savedBody();
            SizeGuide m = guideM();
            var rec = new SizeRecommendation("M", "MEDIUM", false, "L", false, m.recommendation().sizes());
            when(guides.guide(eq(55), isNull(), any())).thenReturn(guide(m.chart(), rec, true, "TOP"));
            JsonNode r = json(tools.suggestSize(55, null, null, null, null, null, null));
            assertFalse(r.get("in_stock").asBoolean());
            assertEquals("L", r.get("nearest_size_in_stock").asText());
            assertEquals("lệch ít", r.get("match").asText());
            assertEquals("Sản phẩm chưa có bảng size riêng, đang dùng bảng size chuẩn nên chỉ là ước lượng.", r.get("estimate").asText());
        }

        @Test
        @DisplayName("UTC-CHAT-190: Không gợi ý được size: sản phẩm không có bảng size, giày thiếu chiều dài bàn chân, khách chưa lưu số đo")
        void utc190() {
            savedBody();
            when(guides.guide(eq(1), isNull(), any())).thenReturn(guide(List.of(), null, false, "NONE"));
            when(guides.guide(eq(2), isNull(), any())).thenReturn(guide(guideM().chart(), null, false, "SHOES"));
            JsonNode none = json(tools.suggestSize(1, null, null, null, null, null, null));
            assertEquals("Sản phẩm này chưa có bảng size nên không gợi ý được.", none.get("note").asText());
            assertFalse(none.has("size_chart"));
            JsonNode shoes = json(tools.suggestSize(2, null, null, null, null, null, null));
            assertEquals("Cần chiều dài bàn chân (cm) để gợi ý size giày dép. Hỏi khách số đo này.", shoes.get("note").asText());
            assertFalse(shoes.has("recommended_size"));

            when(profiles.findByUserId(20)).thenReturn(Optional.empty());
            when(guides.guide(3, null, null)).thenReturn(guide(guideM().chart(), null, false, "TOP"));
            JsonNode noProfile = json(tools.suggestSize(3, null, null, null, null, null, null));
            assertEquals(1, noProfile.get("size_chart").size(), "Vẫn cho xem bảng size");
            assertEquals(ChatSizeAdvice.NO_PROFILE, noProfile.get("note").asText());
        }

        @Test
        @DisplayName("UTC-CHAT-191: Gợi ý size cho sản phẩm không tồn tại thì trả đúng thông báo lỗi")
        void utc191() {
            when(guides.guide(eq(999), isNull(), any())).thenThrow(new ApiException(404, "PRODUCT_NOT_FOUND", "Không tìm thấy sản phẩm."));
            JsonNode r = json(tools.suggestSize(999, 170.0, 60.0, null, null, null, null));
            assertEquals("Không tìm thấy sản phẩm.", r.get("error").asText());
            assertFalse(r.has("recommended_size"));
        }

        ImageSearchResult.Product found(int id) {
            return new ImageSearchResult.Product(id, "Sản phẩm " + id, "Áo", null, new BigDecimal("180000"), new BigDecimal("200000"),
                    0.9, List.of(new ImageSearchResult.ColorStock("Trắng", 3, true)));
        }

        @Test
        @DisplayName("UTC-CHAT-172: Tìm bằng ảnh: shop chưa có mẫu này thì chỉ gợi ý, tối đa 3 sản phẩm")
        void utc172() {
            when(images.search("https://res.cloudinary.com/x.jpg")).thenReturn(new ImageSearchResult("NOT_FOUND",
                    "Shop chưa có mẫu này. Bạn có thể xem các sản phẩm khác bên dưới.", null, null,
                    List.of(found(56), found(57), found(58), found(59)), "Áo"));
            JsonNode r = json(tools.searchByImage()).get("images").get(0);
            assertEquals("NOT_FOUND", r.get("status").asText());
            assertEquals("Shop chưa có mẫu này.", r.get("message").asText());
            assertEquals(3, r.get("similar_products").size());
            assertEquals(56, r.get("similar_products").get(0).get("product_id").asInt());
            assertEquals("180.000 ₫", r.get("similar_products").get(0).get("price_from").asText());
            assertNull(tools.productCard());
            assertEquals(List.of(56, 57, 58), tools.similarCards());
        }

        @Test
        @DisplayName("UTC-CHAT-173: Tìm bằng ảnh: có mẫu này thì gắn thẻ sản phẩm và tồn kho theo màu")
        void utc173() {
            when(images.search("https://res.cloudinary.com/x.jpg")).thenReturn(new ImageSearchResult("AVAILABLE",
                    "Shop có mẫu này, còn hàng màu Trắng.", found(55), null, List.of(found(56)), "Áo"));
            JsonNode r = json(tools.searchByImage()).get("images").get(0);
            assertEquals("Shop có mẫu này, còn hàng màu Trắng.", r.get("message").asText());
            assertEquals(55, r.get("product").get("product_id").asInt());
            assertEquals("Trắng", r.get("product").get("colors").get(0).get("color").asText());
            assertEquals(3, r.get("product").get("colors").get(0).get("available").asInt());
            assertEquals(55, tools.productCard());
            assertEquals(List.of(), tools.similarCards());
        }

        @Test
        @DisplayName("UTC-CHAT-174: Tìm bằng ảnh: một ảnh lỗi thì chỉ ảnh đó báo error, ảnh kia vẫn có kết quả")
        void utc174() {
            tools = tools("https://res.cloudinary.com/1.jpg", "https://res.cloudinary.com/2.jpg");
            when(images.search("https://res.cloudinary.com/1.jpg"))
                    .thenThrow(new ApiException(502, "IMAGE_DOWNLOAD", "Không tải được ảnh khách gửi."));
            when(images.search("https://res.cloudinary.com/2.jpg")).thenReturn(new ImageSearchResult("AVAILABLE",
                    "Shop có mẫu này, còn hàng màu Trắng.", found(55), null, List.of(), "Áo"));
            JsonNode r = json(tools.searchByImage()).get("images");
            assertEquals(2, r.size());
            assertEquals("Không tải được ảnh khách gửi.", r.get(0).get("error").asText());
            assertFalse(r.get(1).has("error"));
            assertEquals(55, tools.productCard());
        }

        @Test
        @DisplayName("UTC-CHAT-175: Tìm bằng ảnh khi khách chưa gửi ảnh")
        void utc175() {
            tools = tools();
            assertEquals("Khách chưa gửi ảnh nào gần đây.", json(tools.searchByImage()).get("error").asText());
            verifyNoInteractions(images);
        }

        void searched() {
            when(knowledge.search(any(), any(), anyInt())).thenReturn(List.of(hit("55"), hit("56"), hit("57"), hit("58")));
            for (int id = 55; id <= 58; id++) product(id, 180000);
            tools.searchProducts("áo khoác", null);
        }

        @Test
        @DisplayName("UTC-CHAT-176: Gửi thẻ các sản phẩm được nêu tên trong câu trả lời")
        void utc176() {
            searched();
            assertEquals(List.of(56), tools.foundCards("Bạn xem sản phẩm 56 nhé"));
            assertEquals(List.of(55, 58), tools.foundCards("Shop có Sản phẩm 58 và Sản phẩm 55 ạ"));
        }

        @Test
        @DisplayName("UTC-CHAT-177: Chỉ nói \"bên dưới\" mà không nêu tên thì gửi 3 sản phẩm đầu")
        void utc177() {
            searched();
            assertEquals(List.of(55, 56, 57), tools.foundCards("Bạn có thể tham khảo các sản phẩm ở bên dưới nha."));
        }

        @Test
        @DisplayName("UTC-CHAT-178: Câu trả lời không giới thiệu sản phẩm nào thì không gửi thẻ")
        void utc178() {
            searched();
            assertEquals(List.of(), tools.foundCards("Shop chưa có áo phao ạ."));
        }

        @Test
        @DisplayName("UTC-CHAT-179: Tên sản phẩm này nằm trong tên sản phẩm kia thì chỉ gửi đúng sản phẩm được nêu")
        void utc179() {
            when(shop.findProducts(eq("áo thun"), isNull(), isNull(), eq(0), eq(12))).thenReturn(List.of(
                    named(1, "Áo Thun"), named(2, "Áo Thun Basic")));
            tools.searchProducts("áo thun", null);
            assertEquals(List.of(2), tools.foundCards("Bạn xem Áo Thun Basic nhé"));
            assertEquals(List.of(1), tools.foundCards("Bạn xem Áo Thun nhé"));
            assertEquals(List.of(1, 2), tools.foundCards("Shop có Áo Thun Basic và Áo Thun ạ"));
        }

        Map<String, Object> named(long id, String name) {
            Map<String, Object> r = new HashMap<>(row(id, 100000));
            r.put("productName", name);
            return r;
        }

        @Test
        @DisplayName("UTC-CHAT-180: Xem thời tiết một thành phố")
        void utc180() {
            when(weather.weather("Hà Nội")).thenReturn(JSON.createObjectNode().put("city", "Hà Nội"));
            customerTexts.add("Thời tiết Hà Nội thế nào?");
            assertEquals("{\"city\":\"Hà Nội\"}", tools.getWeather("Hà Nội", "Hà Nội"));
        }

        @Test
        @DisplayName("UTC-CHAT-181: Dịch vụ thời tiết lỗi thì báo error, không hỏng lượt trả lời")
        void utc181() {
            when(weather.weather("Hà Nội")).thenThrow(new IllegalStateException("Open-Meteo trả lỗi HTTP 500"));
            customerTexts.add("Thời tiết Hà Nội thế nào?");
            assertEquals("{\"error\":\"Không lấy được dữ liệu\"}", tools.getWeather("Hà Nội", "Hà Nội"));
        }

        static final String ASK_PLACE = "Khách chưa nói ở đâu nên chưa xem được thời tiết. Không đoán thành phố; hãy hỏi lại: "
                + "\"Bạn đang ở tỉnh / thành phố nào để mình xem thời tiết giúp bạn?\"";

        String weatherError(String city, String customerPlace) {
            return json(tools.getWeather(city, customerPlace)).path("error").asText();
        }

        @Test
        @DisplayName("UTC-CHAT-203: Khách chưa nói ở đâu mà AI tự chọn thành phố thì không xem thời tiết, bảo hỏi lại")
        void utc203() {
            customerTexts.add("Thời tiết hôm nay thế nào?");
            assertEquals(ASK_PLACE, weatherError("Hà Nội", "Hà Nội"));
            verifyNoInteractions(weather);
        }

        @Test
        @DisplayName("UTC-CHAT-204: Địa danh rỗng, chỉ là từ hỏi thời tiết, hoặc chỉ khớp một phần của từ thì vẫn hỏi lại")
        void utc204() {
            customerTexts.add("Hôm nay chỗ mình trời thế nào, có hợp mặc áo vinhome không?");
            for (String place : new String[] {null, "", "  ", "hôm nay", "chỗ mình", "Vinh"})
                assertEquals(ASK_PLACE, weatherError("Vinh", place), "địa danh: " + place);
            verifyNoInteractions(weather);
        }

        @Test
        @DisplayName("UTC-CHAT-205: Khách viết không dấu, viết thường, hoặc nói tỉnh thì vẫn xem được ở thành phố trung tâm")
        void utc205() {
            when(weather.weather(anyString())).thenAnswer(i -> JSON.createObjectNode().put("city", i.<String>getArgument(0)));
            customerTexts.addAll(List.of("mình ở nghe an", "Còn TP. Đà Nẵng thì sao?"));
            assertEquals("Vinh", json(tools.getWeather("Vinh", "Nghệ An")).path("city").asText());
            assertEquals("Đà Nẵng", json(tools.getWeather("Đà Nẵng", "tp đà nẵng")).path("city").asText());
        }
    }

    @Nested
    @DisplayName("ChatShopping / ChatTools: khuyến mãi, giỏ hàng, trả hàng")
    class Shopping {
        final LocalDateTime now = ShopTime.now();
        final DateTimeFormatter minute = DateTimeFormatter.ofPattern("HH:mm dd/MM/yyyy");
        ChatRepository chats = mock(ChatRepository.class);
        ShopRepository shop = mock(ShopRepository.class);
        PromotionService promotions = mock(PromotionService.class);
        PromotionRepository promotionRows = mock(PromotionRepository.class);
        CartService carts = mock(CartService.class);
        ReturnRepository returns = mock(ReturnRepository.class);
        ChatTools tools = new ChatTools(chats, new ChatAutoReply(settingsRepo(Map.of())), shop, mock(ChatKnowledge.class),
                mock(GhnClient.class), 20, mock(ChatImageSearch.class), List.of(), List.of(), mock(ChatWeather.class), mock(ChatSizeAdvice.class),
                new ChatShopping(chats, shop, promotions, promotionRows, new PricingService(promotionRows), carts, returns));

        BigDecimal vnd(long v) {
            return BigDecimal.valueOf(v);
        }

        VoucherView voucher(String name, String type, long value, long min, Long max, LocalDateTime start, Integer remaining) {
            return new VoucherView(1, name, null, type, vnd(value), vnd(min), max == null ? null : vnd(max), start, now.plusDays(5), remaining);
        }

        void sale(Integer... productIds) {
            when(promotionRows.findRunningProductPromotions(any())).thenReturn(List.of(new Promotion(9, "PRODUCT_DISCOUNT", "Sale áo", null,
                    "PERCENT", vnd(10), BigDecimal.ZERO, null, null, 0, List.of(productIds), now.minusDays(1), now.plusDays(3), "ACTIVE")));
        }

        void product(int id, long price, int stock) {
            when(shop.findProduct(id)).thenReturn(Map.of("productName", "Áo " + id));
            when(shop.findVariants(id)).thenReturn(List.of(Map.of("price", vnd(price), "stock", stock)));
        }

        Map<String, Object> item(int id, int quantity, long price, long salePrice, int stock, Object available) {
            return Map.of("productId", id, "productName", "Áo " + id, "size", "M", "color", "Đen", "quantity", quantity,
                    "price", vnd(price), "salePrice", vnd(salePrice), "stock", stock, "available", available);
        }

        ReturnRequestResponse request(int id, String status) {
            var i = new ReturnRequestResponse.ItemDetail();
            i.setProductName("Áo 55");
            i.setSize("M");
            i.setColor("Đen");
            i.setQuantityReturned(2);
            var r = new ReturnRequestResponse();
            r.setOrderNumber("ORD-" + id);
            r.setRequestType("RETURN");
            r.setStatus(status);
            r.setRequestedAt(AT);
            r.setItems(List.of(i));
            r.setCustomerPhone("0900000001");
            r.setBankAccountNumber("123456789");
            when(returns.findReturnRequestById(id)).thenReturn(Optional.of(r));
            return r;
        }

        @Test
        @DisplayName("UTC-CHAT-192: Khuyến mãi: mã giảm giá đang chạy và sản phẩm đang giảm")
        void utc192() {
            when(promotions.getVouchers(20)).thenReturn(List.of(voucher("GIAM10", "PERCENT", 10, 300000, 50000L, now.minusDays(1), 5)));
            sale(55);
            product(55, 200000, 3);
            JsonNode r = json(tools.getPromotions());
            JsonNode v = r.get("vouchers").get(0);
            assertEquals("GIAM10", v.get("name").asText());
            assertEquals("Giảm 10%, tối đa 50.000 ₫", v.get("discount").asText());
            assertEquals("300.000 ₫", v.get("min_order").asText());
            assertEquals(now.plusDays(5).format(minute), v.get("ends").asText());
            assertEquals(5, v.get("remaining_uses").asInt());
            assertFalse(v.has("not_started_until"));
            JsonNode p = r.get("product_sales").get(0).get("products").get(0);
            assertEquals(55, p.get("product_id").asInt());
            assertEquals("180.000 ₫", p.get("price_from").asText());
            assertEquals("200.000 ₫", p.get("original_price_from").asText());
            assertTrue(p.get("in_stock").asBoolean());
        }

        @Test
        @DisplayName("UTC-CHAT-193: Mã giảm giá chưa bắt đầu, giảm số tiền cố định, không giới hạn lượt và đơn tối thiểu")
        void utc193() {
            when(promotions.getVouchers(20)).thenReturn(List.of(voucher("TET30", "FIXED", 30000, 0, null, now.plusDays(1), null)));
            JsonNode v = json(tools.getPromotions()).get("vouchers").get(0);
            assertEquals("Giảm 30.000 ₫", v.get("discount").asText());
            assertEquals(now.plusDays(1).format(minute), v.get("not_started_until").asText());
            assertFalse(v.has("min_order"));
            assertFalse(v.has("remaining_uses"));
        }

        @Test
        @DisplayName("UTC-CHAT-194: Đợt giảm giá có sản phẩm ngừng bán và hơn 6 sản phẩm: bỏ món ngừng bán, liệt kê tối đa 6")
        void utc194() {
            sale(1, 2, 3, 4, 5, 6, 7, 8);
            for (int id = 2; id <= 8; id++) product(id, 100000, 1);
            JsonNode s = json(tools.getPromotions()).get("product_sales").get(0);
            assertEquals(6, s.get("products").size());
            assertEquals(2, s.get("products").get(0).get("product_id").asInt(), "Sản phẩm 1 đã ngừng bán");
            assertEquals("Còn sản phẩm khác trong đợt giảm giá này, đây chỉ là một phần.", s.get("note").asText());
        }

        @Test
        @DisplayName("UTC-CHAT-195: Không có khuyến mãi, giỏ trống, chưa có yêu cầu trả hàng")
        void utc195() {
            assertEquals("Hiện không có khuyến mãi nào khách dùng được.", json(tools.getPromotions()).get("note").asText());
            JsonNode cart = json(tools.getMyCart());
            assertEquals("Giỏ hàng của khách đang trống.", cart.get("note").asText());
            assertFalse(cart.has("subtotal"));
            assertEquals("Khách chưa có yêu cầu trả hàng nào.", json(tools.getMyReturns()).get("note").asText());
        }

        @Test
        @DisplayName("UTC-CHAT-196: Giỏ hàng: giá sau khuyến mãi, tạm tính, mã dùng được và mã còn thiếu tiền")
        void utc196() {
            when(carts.getCart(20)).thenReturn(List.of(item(55, 2, 200000, 180000, 3, true), item(56, 1, 100000, 100000, 5, 1)));
            when(promotions.getVouchers(20)).thenReturn(List.of(
                    voucher("GIAM20", "PERCENT", 20, 300000, 50000L, now.minusDays(1), null),
                    voucher("DONLON", "FIXED", 100000, 500000, null, now.minusDays(1), null),
                    voucher("SAPCHAY", "FIXED", 10000, 0, null, now.plusDays(1), null)));
            JsonNode r = json(tools.getMyCart());
            assertEquals("180.000 ₫", r.get("items").get(0).get("price").asText());
            assertEquals("200.000 ₫", r.get("items").get(0).get("original_price").asText());
            assertFalse(r.get("items").get(1).has("original_price"));
            assertEquals("460.000 ₫", r.get("subtotal").asText());
            assertEquals(2, r.get("vouchers").size(), "Mã chưa bắt đầu không được tính");
            assertEquals("50.000 ₫", r.get("vouchers").get(0).get("saves").asText(), "20% là 92.000, tối đa 50.000");
            assertEquals("40.000 ₫", r.get("vouchers").get(1).get("need_more").asText());
            assertFalse(r.get("vouchers").get(1).has("saves"));
        }

        @Test
        @DisplayName("UTC-CHAT-197: Giỏ hàng có món không mua được: nêu lý do, không tính vào tạm tính")
        void utc197() {
            when(carts.getCart(20)).thenReturn(List.of(item(1, 1, 100000, 100000, 5, false), item(2, 1, 100000, 100000, 0, true),
                    item(3, 3, 100000, 100000, 2, true)));
            when(promotions.getVouchers(20)).thenReturn(List.of(voucher("GIAM10", "PERCENT", 10, 0, null, now.minusDays(1), null)));
            JsonNode r = json(tools.getMyCart());
            assertEquals("Sản phẩm đã ngừng bán online", r.get("items").get(0).get("problem").asText());
            assertFalse(r.get("items").get(0).get("in_stock").asBoolean());
            assertEquals("Đã hết hàng", r.get("items").get(1).get("problem").asText());
            assertEquals("Chỉ còn 2 sản phẩm", r.get("items").get(2).get("problem").asText());
            assertEquals("0 ₫", r.get("subtotal").asText());
            assertEquals(0, r.get("vouchers").size());
        }

        @Test
        @DisplayName("UTC-CHAT-198: Yêu cầu trả hàng: đã duyệt chờ gửi, đang gửi về, đã hoàn tiền kèm phí gửi trả; không lộ SĐT, tài khoản")
        void utc198() {
            when(chats.returnRequestIds(20, 5)).thenReturn(List.of(3, 2, 1));
            request(3, "APPROVED");
            request(2, "APPROVED").setReturnTrackingCode("GHN2");
            var done = request(1, "COMPLETED");
            done.setTotalRefundAmount(vnd(300000));
            done.setReturnShippingFee(vnd(20000));
            String text = tools.getMyReturns();
            JsonNode r = json(text).get("returns");
            assertEquals("ORD-3", r.get(0).get("order_number").asText());
            assertEquals("Trả hàng", r.get(0).get("type").asText());
            assertEquals("Cửa hàng đã duyệt", r.get(0).get("status").asText());
            assertEquals("Áo 55 (M Đen) x2", r.get(0).get("items").get(0).asText());
            assertEquals("Khách cần gửi hàng về cửa hàng rồi nhập mã vận đơn ở trang chi tiết đơn.", r.get(0).get("next_step").asText());
            assertFalse(r.get(0).has("refunded"));
            assertEquals("GHN2", r.get(1).get("return_tracking_number").asText());
            assertEquals("Hàng trả đang trên đường về cửa hàng.", r.get(1).get("next_step").asText());
            assertEquals("320.000 ₫", r.get(2).get("refunded").asText());
            assertFalse(text.contains("0900000001") || text.contains("123456789"), text);
        }

        @Test
        @DisplayName("UTC-CHAT-199: Yêu cầu trả hàng bị từ chối thì có lý do, không có số tiền hoàn; phiếu không đọc được thì bỏ qua")
        void utc199() {
            when(chats.returnRequestIds(20, 5)).thenReturn(List.of(4, 5));
            var r4 = request(4, "REJECTED");
            r4.setRejectReason("Hàng đã qua sử dụng");
            r4.setTotalRefundAmount(vnd(300000));
            when(returns.findReturnRequestById(5)).thenReturn(Optional.empty());
            JsonNode r = json(tools.getMyReturns()).get("returns");
            assertEquals(1, r.size());
            assertEquals("Cửa hàng đã từ chối", r.get(0).get("status").asText());
            assertEquals("Hàng đã qua sử dụng", r.get(0).get("reject_reason").asText());
            assertFalse(r.get(0).has("refunded"));
        }

        @Test
        @DisplayName("UTC-CHAT-200: Nêu tên sản phẩm trong giỏ / đang giảm giá thì gửi kèm thẻ")
        void utc200() {
            when(carts.getCart(20)).thenReturn(List.of(item(55, 1, 200000, 200000, 3, true)));
            sale(56);
            product(56, 100000, 1);
            tools.getMyCart();
            tools.getPromotions();
            assertEquals(List.of(55), tools.foundCards("Giỏ của bạn có Áo 55 ạ"));
            assertEquals(List.of(56), tools.foundCards("Áo 56 đang giảm 10% ạ"));
        }

        @Test
        @DisplayName("UTC-CHAT-201: Không đọc được khuyến mãi, giỏ hàng, trả hàng thì báo error, không hỏng lượt trả lời")
        void utc201() {
            when(promotions.getVouchers(20)).thenThrow(new RuntimeException("DB down"));
            when(carts.getCart(20)).thenThrow(new RuntimeException("DB down"));
            when(chats.returnRequestIds(20, 5)).thenThrow(new RuntimeException("DB down"));
            String error = "{\"error\":\"Không lấy được dữ liệu\"}";
            assertEquals(error, tools.getPromotions());
            assertEquals(error, tools.getMyCart());
            assertEquals(error, tools.getMyReturns());
        }
    }

    @Nested
    @DisplayName("ChatService.hideStaffName: thẻ đơn được nhắc")
    class MentionedOrders {
        @Test
        @DisplayName("UTC-CHAT-202: Ẩn tên nhân viên nhưng giữ các đơn được nhắc mã trong tin")
        void utc202() {
            var card = new OrderCard(7, "ORD-1", "SHIPPING", 300000, null, 2);
            Message shown = ChatService.hideStaffName(
                    new Message(9, "BOT", 2, "Chủ shop", "Đơn ORD-1 đang giao", null, null, null, AT, List.of(card)));
            assertEquals(0, shown.senderId());
            assertNull(shown.senderName());
            assertEquals(List.of(card), shown.mentionedOrders());
        }
    }
}
