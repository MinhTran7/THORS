package com.thors.module.imagesearch.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import com.thors.common.ApiException;
import com.thors.module.imagesearch.color.ColorClassifier;
import com.thors.module.imagesearch.color.ColorNames;
import com.thors.module.imagesearch.color.ProductGroup;
import com.thors.module.imagesearch.color.TypeClassifier;
import com.thors.module.imagesearch.config.ImageSearchProperties;
import com.thors.module.imagesearch.controller.ImageSearchController;
import com.thors.module.imagesearch.model.BackgroundRemoverAccess;
import com.thors.module.imagesearch.model.ImageDecoder;
import com.thors.module.imagesearch.model.ImageEncoder;
import com.thors.module.imagesearch.model.ImageEncoder.Vectors;
import com.thors.module.imagesearch.model.SiglipPreprocessor;
import com.thors.module.imagesearch.model.SiglipPreprocessor.Filter;
import com.thors.module.imagesearch.model.SiglipPreprocessor.Pixels;
import com.thors.module.imagesearch.repository.ImageSearchRepository;
import com.thors.module.imagesearch.repository.ImageSearchRepository.CatalogImage;
import com.thors.module.imagesearch.repository.ImageSearchRepository.ProductRoot;
import com.thors.module.imagesearch.service.CatalogIndex.Entry;
import com.thors.module.imagesearch.service.CatalogIndex.ProductScore;
import com.thors.module.imagesearch.service.ImageSearchResult.ColorStock;
import com.thors.module.imagesearch.service.ImageSearchResult.DetectedColor;
import com.thors.module.imagesearch.service.ImageSearchService.ColorTotal;
import com.thors.module.imagesearch.service.ImageSearchService.Decision;
import com.thors.module.shop.repository.ShopRepository;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.math.BigDecimal;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Function;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import org.mockito.MockMakers;
import org.mockito.MockedStatic;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.web.multipart.MultipartFile;

/**
 * Unit test cho chức năng "Tìm sản phẩm bằng ảnh", viết theo sheet "Image Search" của Report-5.1_Unit Test
 * (UTC-IMG-001..086). Mỗi test mang đúng mã Test Case ID trong sheet. Không tải mô hình thật: encoder, chỉ mục và
 * repository là mock; ảnh sản phẩm tải qua HttpServer cục bộ.
 */
@DisplayName("Tìm sản phẩm bằng ảnh - Unit Test")
class ImageSearchUnitTest {
    private static final int MB = 1024 * 1024;

    // ------------------------------------------------------------------ helpers

    /** Ảnh JPEG hợp lệ đúng size byte (ảnh nhiễu 64x64, phần thừa sau EOI được bộ đọc JPEG bỏ qua). */
    static byte[] jpeg(int size) throws Exception {
        byte[] raw = encode(noise(64, 64), "jpg");
        assertTrue(raw.length <= size);
        return Arrays.copyOf(raw, size);
    }

    static BufferedImage noise(int w, int h) {
        BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        Random r = new Random(1);
        for (int y = 0; y < h; y++)
            for (int x = 0; x < w; x++) img.setRGB(x, y, r.nextInt(0xFFFFFF));
        return img;
    }

    static byte[] encode(BufferedImage img, String format) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        assertTrue(ImageIO.write(img, format, out), "ghi được " + format);
        return out.toByteArray();
    }

    static byte[] png(int w, int h) throws IOException {
        return encode(noise(w, h), "png");
    }

    /** PNG 1 bit trắng đen (rất nhẹ), dùng cho ảnh kích thước lớn. */
    static byte[] binaryPng(int w, int h) throws IOException {
        return encode(new BufferedImage(w, h, BufferedImage.TYPE_BYTE_BINARY), "png");
    }

    /**
     * WEBP lossless (VP8L) một màu, ghi tay: không biến đổi, không bảng màu, 5 mã tiền tố "simple" một ký hiệu
     * nên mỗi điểm ảnh tốn 0 bit.
     */
    static byte[] webp(int w, int h) {
        BitWriter b = new BitWriter();
        b.bits(0x2f, 8);
        b.bits(w - 1, 14);
        b.bits(h - 1, 14);
        b.bits(0, 1); // alpha_is_used
        b.bits(0, 3); // version
        b.bits(0, 1); // không có transform
        b.bits(0, 1); // không color cache
        b.bits(0, 1); // không meta prefix code
        int[] symbols = {0x80, 0x40, 0x20, 0xff, 0}; // xanh lá, đỏ, xanh dương, alpha, khoảng cách
        for (int s : symbols) {
            b.bits(1, 1); // simple code
            b.bits(0, 1); // 1 ký hiệu
            b.bits(1, 1); // ký hiệu 8 bit
            b.bits(s, 8);
        }
        byte[] vp8l = b.bytes();
        int chunk = vp8l.length + (vp8l.length % 2);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.writeBytes("RIFF".getBytes(StandardCharsets.US_ASCII));
        le32(out, 4 + 8 + chunk);
        out.writeBytes("WEBPVP8L".getBytes(StandardCharsets.US_ASCII));
        le32(out, vp8l.length);
        out.writeBytes(vp8l);
        if (vp8l.length % 2 == 1) out.write(0);
        return out.toByteArray();
    }

    private static void le32(ByteArrayOutputStream out, int v) {
        for (int i = 0; i < 4; i++) out.write((v >>> (8 * i)) & 0xff);
    }

    private static final class BitWriter {
        private final ByteArrayOutputStream out = new ByteArrayOutputStream();
        private int cur, used;

        void bits(int value, int n) {
            for (int i = 0; i < n; i++) {
                cur |= ((value >>> i) & 1) << used;
                if (++used == 8) {
                    out.write(cur);
                    cur = 0;
                    used = 0;
                }
            }
        }

        byte[] bytes() {
            if (used > 0) out.write(cur);
            return out.toByteArray();
        }
    }

    /** Dự án dùng mock-maker-subclass; class final / static cần mock-maker-inline cho riêng mock đó. */
    static <T> T inline(Class<T> type) {
        return mock(type, withSettings().mockMaker(MockMakers.INLINE));
    }

    static ImageSearchProperties props() {
        ImageSearchProperties p = new ImageSearchProperties();
        p.setEnabled(true);
        return p;
    }

    static Object get(Class<?> type, Object target, String name) throws Exception {
        Field f = type.getDeclaredField(name);
        f.setAccessible(true);
        return f.get(target);
    }

    static void set(Class<?> type, Object target, String name, Object value) throws Exception {
        Field f = type.getDeclaredField(name);
        f.setAccessible(true);
        f.set(target, value);
    }

    static void api(int status, String code, String message, Executable call) {
        ApiException e = assertThrows(ApiException.class, call);
        assertEquals(status, e.status);
        assertEquals(code, e.code);
        assertEquals(message, e.getMessage());
    }

    /** Vector 2 chiều có tích vô hướng với (1, 0) đúng bằng d. */
    static float[] at(double d) {
        return new float[] {(float) d, (float) Math.sqrt(Math.max(0, 1 - d * d))};
    }

    static final float[] Q = {1, 0};

    static ColorClassifier.Guess color(String name, double p) {
        return new ColorClassifier.Guess(ProductGroup.fold(name), name, ColorNames.familyOf(name), p);
    }

    static ColorTotal total(String name, int stock) {
        return new ColorTotal(name, ColorNames.familyOf(name), stock);
    }

    // ================================================================== ImageSearchService.status

    @Nested
    @DisplayName("ImageSearchService.status()")
    class StatusTests {
        ImageSearchEngine engine;
        ImageSearchService service;

        @BeforeEach
        void setUp() {
            engine = mock(ImageSearchEngine.class);
            service = new ImageSearchService(engine, props(), mock(ImageSearchRepository.class),
                    mock(ShopRepository.class), inline(ColorClassifier.class));
        }

        void state(ImageSearchEngine.State s, String message) {
            when(engine.state()).thenReturn(s);
            when(engine.message()).thenReturn(message);
        }

        @Test
        @DisplayName("UTC-IMG-001: Đã sẵn sàng")
        void img001() {
            state(ImageSearchEngine.State.READY, "");
            assertEquals(Map.of("enabled", true, "ready", true, "message", ""), service.status());
        }

        @Test
        @DisplayName("UTC-IMG-002: Đang tải mô hình")
        void img002() {
            state(ImageSearchEngine.State.LOADING, "Đang tải mô hình AI...");
            assertEquals(Map.of("enabled", true, "ready", false, "message", "Đang tải mô hình AI..."), service.status());
        }

        @Test
        @DisplayName("UTC-IMG-003: Tính năng tắt")
        void img003() {
            state(ImageSearchEngine.State.DISABLED, "");
            assertEquals(Map.of("enabled", false, "ready", false, "message", ""), service.status());
        }

        @Test
        @DisplayName("UTC-IMG-004: Khởi tạo lỗi")
        void img004() {
            state(ImageSearchEngine.State.ERROR, "Chưa dùng được tìm bằng ảnh: Connection refused");
            assertEquals(Map.of("enabled", true, "ready", false,
                    "message", "Chưa dùng được tìm bằng ảnh: Connection refused"), service.status());
        }
    }

    // ================================================================== ImageSearchController.search

    @Nested
    @DisplayName("ImageSearchController.search(MultipartFile image)")
    class ControllerTests {
        ImageSearchService service;
        ImageSearchController controller;

        @BeforeEach
        void setUp() {
            service = mock(ImageSearchService.class);
            controller = new ImageSearchController(service);
        }

        @Test
        @DisplayName("UTC-IMG-005: Chuyển byte ảnh cho service, trả kết quả")
        void img005() throws Exception {
            byte[] bytes = jpeg(200 * 1024);
            ImageSearchResult result = new ImageSearchResult("AVAILABLE", "m", null, null, List.of(), null);
            when(service.search(bytes)).thenReturn(result);

            ImageSearchResult r = controller.search(new MockMultipartFile("image", "ao.jpg", "image/jpeg", bytes));

            verify(service).search(bytes);
            assertEquals("AVAILABLE", r.status());
        }

        @Test
        @DisplayName("UTC-IMG-006: Không đọc được file gửi lên")
        void img006() throws Exception {
            MultipartFile broken = mock(MultipartFile.class);
            when(broken.getBytes()).thenThrow(new IOException("broken"));

            api(400, "IMAGE_INVALID", "Không đọc được ảnh gửi lên.", () -> controller.search(broken));
            verifyNoInteractions(service);
        }
    }

    // ================================================================== ImageSearchService.search

    @Nested
    @DisplayName("ImageSearchService.search(byte[] upload)")
    class SearchTests {
        ImageSearchProperties props;
        ImageSearchEngine engine;
        ImageEncoder encoder;
        CatalogIndex index;
        ImageSearchRepository repo;
        ShopRepository shop;
        ColorClassifier colors;
        ImageSearchService service;

        @BeforeEach
        void setUp() {
            props = props();
            engine = mock(ImageSearchEngine.class);
            encoder = mock(ImageEncoder.class);
            index = inline(CatalogIndex.class);
            repo = mock(ImageSearchRepository.class);
            shop = mock(ShopRepository.class);
            colors = inline(ColorClassifier.class);
            when(engine.state()).thenReturn(ImageSearchEngine.State.READY);
            when(engine.encoder()).thenReturn(encoder);
            when(engine.index()).thenReturn(index);
            when(index.rank(any(Vectors.class))).thenReturn(List.of());
            when(repo.findVisibleProductRoots()).thenReturn(List.of());
            service = new ImageSearchService(engine, props, repo, shop, colors);
        }

        ImageSearchService withSlots(int n) {
            props.setMaxConcurrentSearches(n);
            return new ImageSearchService(engine, props, repo, shop, colors);
        }

        static final String NOT_READY = "Tính năng tìm bằng ảnh đang khởi động, vui lòng thử lại sau ít phút.";

        @Test
        @DisplayName("UTC-IMG-007: Tính năng đang tắt")
        void img007() throws Exception {
            when(engine.state()).thenReturn(ImageSearchEngine.State.DISABLED);

            byte[] image = jpeg(200 * 1024);
            api(404, "IMAGE_SEARCH_DISABLED", "Tính năng tìm bằng ảnh chưa được bật.", () -> service.search(image));
            verifyNoInteractions(encoder);
        }

        @Test
        @DisplayName("UTC-IMG-008: Mô hình đang tải")
        void img008() throws Exception {
            when(engine.state()).thenReturn(ImageSearchEngine.State.LOADING);

            byte[] image = jpeg(200 * 1024);
            api(503, "IMAGE_SEARCH_NOT_READY", NOT_READY, () -> service.search(image));
        }

        @Test
        @DisplayName("UTC-IMG-009: READY nhưng chưa có encoder")
        void img009() throws Exception {
            when(engine.encoder()).thenReturn(null);

            byte[] image = jpeg(200 * 1024);
            api(503, "IMAGE_SEARCH_NOT_READY", NOT_READY, () -> service.search(image));
        }

        @Test
        @DisplayName("UTC-IMG-010: Không gửi ảnh (null)")
        void img010() {
            api(400, "IMAGE_REQUIRED", "Vui lòng chọn hoặc chụp một ảnh.", () -> service.search(null));
        }

        @Test
        @DisplayName("UTC-IMG-011: Ảnh rỗng (0 byte)")
        void img011() {
            api(400, "IMAGE_REQUIRED", "Vui lòng chọn hoặc chụp một ảnh.", () -> service.search(new byte[0]));
        }

        @Test
        @DisplayName("UTC-IMG-012: Ảnh đúng 8 MB qua bước kiểm tra dung lượng, được giải mã")
        void img012() throws Exception {
            when(encoder.encodeBoth(any())).thenReturn(new Vectors(Q, Q));
            byte[] image = jpeg(8 * MB);
            try (MockedStatic<ImageDecoder> decoder = mockStatic(ImageDecoder.class,
                    withSettings().mockMaker(MockMakers.INLINE).defaultAnswer(CALLS_REAL_METHODS))) {
                assertDoesNotThrow(() -> service.search(image));
                decoder.verify(() -> ImageDecoder.decode(image));
            }
        }

        @Test
        @DisplayName("UTC-IMG-013: Ảnh 8 MB + 1 byte")
        void img013() throws Exception {
            byte[] image = jpeg(8 * MB + 1);
            api(400, "IMAGE_TOO_LARGE", "Ảnh quá lớn, vui lòng chọn ảnh nhỏ hơn 8 MB.", () -> service.search(image));
            verifyNoInteractions(encoder);
        }

        @Test
        @DisplayName("UTC-IMG-014: File văn bản không phải ảnh")
        void img014() {
            byte[] text = "hello ".repeat(200).substring(0, 1000).getBytes(StandardCharsets.UTF_8);

            api(400, "IMAGE_INVALID", "Không đọc được ảnh. Vui lòng chụp lại hoặc chọn ảnh JPG / PNG.",
                    () -> service.search(text));
            verifyNoInteractions(encoder);
        }

        @Test
        @DisplayName("UTC-IMG-015: Ảnh hợp lệ: encodeBoth 1 lần, trả slot, trả kết quả của answer")
        void img015() throws Exception {
            Vectors v = new Vectors(Q, Q);
            when(encoder.encodeBoth(any())).thenReturn(v);
            Semaphore slots = (Semaphore) get(ImageSearchService.class, service, "slots");
            int permits = slots.availablePermits();

            ImageSearchResult r = service.search(png(64, 64));

            ArgumentCaptor<BufferedImage> image = ArgumentCaptor.forClass(BufferedImage.class);
            verify(encoder, times(1)).encodeBoth(image.capture());
            assertEquals(64, image.getValue().getWidth());
            assertEquals(64, image.getValue().getHeight());
            assertEquals(4, permits);
            assertEquals(permits, slots.availablePermits(), "slot được trả lại");
            assertEquals(service.answer(v), r);
        }

        @Test
        @DisplayName("UTC-IMG-016: Lượt khác giữ slot quá 3 giây")
        void img016() throws Exception {
            ImageSearchService one = withSlots(1);
            Semaphore slots = (Semaphore) get(ImageSearchService.class, one, "slots");
            slots.acquire(); // lượt tìm khác đang giữ
            byte[] image = png(64, 64);

            api(429, "IMAGE_SEARCH_BUSY", "Hệ thống đang bận, vui lòng thử lại sau vài giây.", () -> one.search(image));
            verifyNoInteractions(encoder);
        }

        @Test
        @DisplayName("UTC-IMG-017: Bị interrupt khi đang chờ slot")
        void img017() throws Exception {
            ImageSearchService one = withSlots(1);
            Semaphore slots = (Semaphore) get(ImageSearchService.class, one, "slots");
            slots.acquire(); // giữ slot để luồng tìm phải chờ
            byte[] image = png(64, 64);
            var error = new java.util.concurrent.atomic.AtomicReference<Throwable>();
            var flag = new java.util.concurrent.atomic.AtomicBoolean();
            Thread searcher = new Thread(() -> {
                try {
                    one.search(image);
                } catch (Throwable t) {
                    error.set(t);
                }
                flag.set(Thread.currentThread().isInterrupted());
            });
            searcher.start();
            while (!slots.hasQueuedThreads()) Thread.sleep(5); // đang chờ slot
            searcher.interrupt();
            searcher.join(5000);

            ApiException e = assertInstanceOf(ApiException.class, error.get());
            assertEquals(503, e.status);
            assertEquals("IMAGE_SEARCH_BUSY", e.code);
            assertEquals("Hệ thống đang bận, vui lòng thử lại.", e.getMessage());
            assertTrue(flag.get(), "cờ interrupt được đặt lại");
        }

        @Test
        @DisplayName("UTC-IMG-018: Encoder lỗi vẫn trả slot, lần sau không bị 429")
        void img018() throws Exception {
            ImageSearchService one = withSlots(1);
            when(encoder.encodeBoth(any())).thenThrow(new RuntimeException("onnx")).thenReturn(new Vectors(Q, Q));
            byte[] image = png(64, 64);

            assertThrows(RuntimeException.class, () -> one.search(image));
            ImageSearchResult second = assertDoesNotThrow(() -> one.search(image));
            assertNotNull(second);
        }
    }

    // ================================================================== ImageDecoder.decode

    @Nested
    @DisplayName("ImageDecoder.decode(byte[] bytes)")
    class DecoderTests {

        @Test
        @DisplayName("UTC-IMG-019: JPEG 800x600")
        void img019() throws Exception {
            BufferedImage img = ImageDecoder.decode(encode(noise(800, 600), "jpg"));
            assertEquals(800, img.getWidth());
            assertEquals(600, img.getHeight());
        }

        @Test
        @DisplayName("UTC-IMG-020: WEBP 400x400 (TwelveMonkeys)")
        void img020() throws Exception {
            BufferedImage img = ImageDecoder.decode(webp(400, 400));
            assertEquals(400, img.getWidth());
            assertEquals(400, img.getHeight());
        }

        @Test
        @DisplayName("UTC-IMG-021: Không phải ảnh")
        void img021() {
            IOException e = assertThrows(IOException.class, () -> ImageDecoder.decode("not an image".getBytes()));
            assertEquals("Định dạng ảnh không được hỗ trợ.", e.getMessage());
        }

        @Test
        @DisplayName("UTC-IMG-022: Đúng 40.000.000 điểm ảnh vẫn giải mã")
        void img022() throws Exception {
            BufferedImage img = ImageDecoder.decode(binaryPng(8000, 5000));
            assertEquals(8000, img.getWidth());
            assertEquals(5000, img.getHeight());
        }

        @Test
        @DisplayName("UTC-IMG-023: 40.005.000 điểm ảnh bị từ chối trước khi giải mã")
        void img023() throws Exception {
            byte[] big = binaryPng(8001, 5000);
            IOException e = assertThrows(IOException.class, () -> ImageDecoder.decode(big));
            assertEquals("Ảnh quá lớn.", e.getMessage());
        }
    }

    // ================================================================== ImageSearchService.answer

    @Nested
    @DisplayName("ImageSearchService.answer(Vectors vectors)")
    class AnswerTests {
        ImageSearchProperties props;
        ImageSearchEngine engine;
        CatalogIndex index;
        ImageSearchRepository repo;
        ShopRepository shop;
        ColorClassifier colors;
        final Vectors v = new Vectors(Q, Q);
        final Map<Integer, String> names = new HashMap<>();
        final List<Integer> noCard = new ArrayList<>();
        final List<ProductRoot> roots = new ArrayList<>();
        final List<ProductScore> scores = new ArrayList<>();

        @BeforeEach
        void setUp() {
            props = props();
            engine = mock(ImageSearchEngine.class);
            index = inline(CatalogIndex.class);
            repo = mock(ImageSearchRepository.class);
            shop = mock(ShopRepository.class);
            colors = inline(ColorClassifier.class);
            when(engine.index()).thenReturn(index);
            when(index.rank(v)).thenReturn(scores);
            when(repo.findVisibleProductRoots()).thenReturn(roots);
            when(repo.findProductCards(anyCollection())).thenAnswer(inv -> {
                List<Map<String, Object>> rows = new ArrayList<>();
                for (Integer id : inv.<Collection<Integer>>getArgument(0)) {
                    if (noCard.contains(id)) continue;
                    rows.add(Map.of("productId", id, "productName", names.getOrDefault(id, "Sản phẩm " + id),
                            "categoryName", "Danh mục " + id, "imageUrl", "https://img/" + id + ".jpg",
                            "minPrice", new BigDecimal("150000"), "maxPrice", new BigDecimal("150000")));
                }
                return rows;
            });
        }

        ImageSearchService service(TypeClassifier.Guess type) {
            Function<float[], TypeClassifier.Guess> types = type == null ? null : vector -> type;
            return new ImageSearchService(engine, props, repo, shop, colors, types);
        }

        /** Sản phẩm có trong xếp hạng (theo thứ tự truyền vào) và còn hiện trên web. */
        void rank(int id, double score, String root) {
            scores.add(new ProductScore(id, score));
            visible(id, root);
        }

        /** Sản phẩm còn hiện trên web (danh mục gốc). */
        void visible(int id, String root) {
            roots.add(new ProductRoot(id, root.hashCode(), root));
        }

        void variants(int id, Object... colorStock) {
            List<Map<String, Object>> rows = new ArrayList<>();
            for (int i = 0; i < colorStock.length; i += 2)
                rows.add(Map.of("color", colorStock[i], "stock", colorStock[i + 1]));
            when(shop.findVariants(id)).thenReturn(rows);
        }

        static TypeClassifier.Guess type(String name, double notProduct) {
            return new TypeClassifier.Guess(name, 0.9, notProduct);
        }

        static List<Integer> ids(ImageSearchResult r) {
            return r.suggestions().stream().map(ImageSearchResult.Product::productId).toList();
        }

        static final String NOT_PRODUCT = "Ảnh này không giống sản phẩm thời trang nào (giày, dép, túi, balo, quần áo...). "
                + "Bạn hãy chụp rõ món đồ cần tìm nhé.";

        @Test
        @DisplayName("UTC-IMG-024: Ảnh hoạt hình: NOT_PRODUCT, không xếp hạng")
        void img024() {
            ImageSearchResult r = service(type("Áo", 0.998)).answer(v);

            assertEquals("NOT_PRODUCT", r.status());
            assertEquals(NOT_PRODUCT, r.message());
            assertNull(r.product());
            assertEquals(List.of(), r.suggestions());
            verify(index, never()).rank(any(Vectors.class));
        }

        @Test
        @DisplayName("UTC-IMG-025: notProduct đúng ngưỡng 0,5")
        void img025() {
            assertEquals("NOT_PRODUCT", service(type("Áo", 0.5)).answer(v).status());
        }

        @Test
        @DisplayName("UTC-IMG-026: Ảnh hàng thật (notProduct 0,14) được xếp hạng")
        void img026() {
            rank(55, 0.90, "Áo");
            variants(55, "Đen", 5);
            when(colors.guess(any(), any())).thenReturn(color("Đen", 0.9));

            ImageSearchResult r = service(type("Áo", 0.14)).answer(v);

            assertNotEquals("NOT_PRODUCT", r.status());
            verify(index).rank(v);
        }

        @Test
        @DisplayName("UTC-IMG-027: Không có bộ đoán loại hàng")
        void img027() {
            rank(55, 0.90, "Áo");
            variants(55, "Đen", 5);
            when(colors.guess(any(), any())).thenReturn(color("Đen", 0.9));

            ImageSearchResult r = service(null).answer(v);

            assertNotEquals("NOT_PRODUCT", r.status());
            assertNotEquals("NOT_SOLD", r.status());
            assertEquals(55, r.product().productId());
        }

        @Test
        @DisplayName("UTC-IMG-028: Khớp chắc chắn, còn hàng đúng màu: AVAILABLE kèm màu và gợi ý cùng danh mục")
        void img028() {
            rank(55, 0.90, "Áo");
            rank(56, 0.80, "Áo");
            variants(55, "Đen", 5);
            when(colors.guess(any(), any())).thenReturn(color("Đen", 0.9));

            ImageSearchResult r = service(null).answer(v);

            assertEquals("AVAILABLE", r.status());
            assertEquals("Shop có mẫu này, còn hàng màu Đen.", r.message());
            assertEquals(55, r.product().productId());
            assertEquals(0.9, r.product().score());
            assertEquals(List.of(new ColorStock("Đen", 5, true)), r.product().colors());
            assertEquals(new DetectedColor("Đen", 0.9, true), r.detectedColor());
            assertEquals(List.of(56), ids(r));
            assertEquals("Áo", r.suggestionCategory());
        }

        @Test
        @DisplayName("UTC-IMG-029: Điểm đúng 0,85 đi nhánh khẳng định")
        void img029() {
            rank(55, 0.85, "Áo");
            variants(55, "Đen", 5);
            when(colors.guess(any(), any())).thenReturn(color("Đen", 0.9));

            ImageSearchResult r = service(null).answer(v);

            verify(colors).guess(any(), any());
            assertNotEquals("SIMILAR", r.status());
        }

        @Test
        @DisplayName("UTC-IMG-030: Điểm 0,834: SIMILAR, không kết luận màu")
        void img030() {
            rank(12, 0.834, "Dép");
            names.put(12, "Dép Bánh Mì");
            variants(12, "Xám", 3, "Đen", 2);

            ImageSearchResult r = service(null).answer(v);

            assertEquals("SIMILAR", r.status());
            assertEquals("Sản phẩm giống nhất trong shop là \"Dép Bánh Mì\", nhưng có thể không phải cùng mẫu. "
                    + "Bạn so lại ảnh giúp nhé.", r.message());
            assertTrue(r.product().colors().stream().noneMatch(ColorStock::matches));
            assertNull(r.detectedColor());
            verify(colors, never()).guess(any(), any());
        }

        @Test
        @DisplayName("UTC-IMG-031: Điểm đúng 0,808 vẫn tính là khớp")
        void img031() {
            rank(12, 0.808, "Dép");
            variants(12, "Xám", 3);

            assertEquals("SIMILAR", service(null).answer(v).status());
        }

        @Test
        @DisplayName("UTC-IMG-032: Điểm 0,807: NOT_FOUND kèm gợi ý cùng danh mục")
        void img032() {
            rank(12, 0.807, "Dép");
            rank(13, 0.70, "Dép");

            ImageSearchResult r = service(type("Dép", 0.01)).answer(v);

            assertEquals("NOT_FOUND", r.status());
            assertEquals("Shop chưa có mẫu này. Bạn có thể xem các sản phẩm khác bên dưới.", r.message());
            assertNull(r.product());
            assertEquals(List.of(12, 13), ids(r));
            assertEquals("Dép", r.suggestionCategory());
        }

        @Test
        @DisplayName("UTC-IMG-033: Chỉ mục rỗng")
        void img033() {
            ImageSearchResult r = service(null).answer(v);

            assertEquals("NOT_FOUND", r.status());
            assertEquals("Shop chưa có mẫu này.", r.message());
            assertEquals(List.of(), r.suggestions());
            assertNull(r.suggestionCategory());
        }

        @Test
        @DisplayName("UTC-IMG-034: Ảnh mũ, shop chỉ bán Áo, Quần: NOT_SOLD")
        void img034() {
            rank(55, 0.70, "Áo");
            visible(60, "Quần");

            ImageSearchResult r = service(type("Mũ", 0.01)).answer(v);

            assertEquals("NOT_SOLD", r.status());
            assertEquals("Hiện shop bán: Áo, Quần.", r.message());
            assertNull(r.product());
            assertEquals(List.of(), r.suggestions());
            verify(repo, never()).findProductCards(anyCollection());
        }

        @Test
        @DisplayName("UTC-IMG-035: Tên danh mục gốc đều rỗng")
        void img035() {
            rank(55, 0.70, "");
            visible(60, " ");

            ImageSearchResult r = service(type("Mũ", 0.01)).answer(v);

            assertEquals("NOT_SOLD", r.status());
            assertEquals("Shop chưa bán loại sản phẩm này.", r.message());
        }

        @Test
        @DisplayName("UTC-IMG-036: Đã khớp thì không trả NOT_SOLD dù đoán loại khác")
        void img036() {
            rank(55, 0.90, "Áo");
            variants(55, "Đen", 5);
            when(colors.guess(any(), any())).thenReturn(color("Đen", 0.9));

            ImageSearchResult r = service(type("Mũ", 0.01)).answer(v);

            assertNotEquals("NOT_SOLD", r.status());
            assertEquals(55, r.product().productId());
        }

        @Test
        @DisplayName("UTC-IMG-037: Bỏ sản phẩm vừa bị ẩn khỏi web")
        void img037() {
            scores.add(new ProductScore(99, 0.95)); // không có trong findVisibleProductRoots
            rank(55, 0.90, "Áo");
            variants(55, "Đen", 5);
            when(colors.guess(any(), any())).thenReturn(color("Đen", 0.9));

            ImageSearchResult r = service(null).answer(v);

            assertEquals(55, r.product().productId());
            assertEquals(0.9, r.product().score());
        }

        @Test
        @DisplayName("UTC-IMG-038: Tối đa 5 gợi ý cùng danh mục, không lặp sản phẩm khớp")
        void img038() {
            rank(55, 0.90, "Áo");
            rank(70, 0.85, "Quần");
            rank(71, 0.85, "Quần");
            double[] ao = {0.80, 0.78, 0.76, 0.74, 0.72, 0.70, 0.65, 0.60};
            for (int i = 0; i < ao.length; i++) rank(56 + i, ao[i], "Áo");
            variants(55, "Đen", 5);
            when(colors.guess(any(), any())).thenReturn(color("Đen", 0.9));

            ImageSearchResult r = service(null).answer(v);

            assertEquals(List.of(56, 57, 58, 59, 60), ids(r));
        }

        @Test
        @DisplayName("UTC-IMG-039: Không khớp thì lấy thêm 1 gợi ý (6 sản phẩm)")
        void img039() {
            rank(12, 0.70, "Dép");
            for (int i = 0; i < 7; i++) rank(13 + i, 0.69 - i * 0.01, "Dép");

            ImageSearchResult r = service(type("Dép", 0.01)).answer(v);

            assertEquals("NOT_FOUND", r.status());
            assertEquals(6, r.suggestions().size());
        }

        @Test
        @DisplayName("UTC-IMG-040: Không lấy được thẻ của sản phẩm khớp")
        void img040() {
            rank(55, 0.90, "Áo");
            noCard.add(55);

            assertEquals("NOT_FOUND", service(null).answer(v).status());
        }

        @Test
        @DisplayName("UTC-IMG-041: Gợi ý theo loại hàng đoán được, không theo sản phẩm hạng 1")
        void img041() {
            rank(70, 0.75, "Balo");
            rank(31, 0.72, "Giày");
            rank(32, 0.70, "Giày");

            ImageSearchResult r = service(type("Giày", 0.01)).answer(v);

            assertEquals("NOT_FOUND", r.status());
            assertEquals("Giày", r.suggestionCategory());
            assertEquals(List.of(31, 32), ids(r));
        }

        /** Shop bán Áo và, trong danh mục gốc "Phụ Kiện", có Ví Nam (70) và Thắt Lưng Nam (36). */
        void accessories() {
            rank(55, 0.75, "Áo");
            scores.add(new ProductScore(70, 0.72));
            roots.add(new ProductRoot(70, 9, "Phụ Kiện", List.of("Ví Nam", "Phụ Kiện")));
            scores.add(new ProductScore(36, 0.70));
            roots.add(new ProductRoot(36, 9, "Phụ Kiện", List.of("Thắt Lưng Nam", "Phụ Kiện")));
        }

        @Test
        @DisplayName("UTC-IMG-085: Ảnh thắt lưng, shop bán Thắt Lưng Nam trong Phụ Kiện: chỉ gợi ý thắt lưng, không báo NOT_SOLD")
        void img085() {
            accessories();
            ImageSearchResult r = service(type("Thắt Lưng", 0.01)).answer(v);
            assertEquals("NOT_FOUND", r.status());
            assertEquals(List.of(36), ids(r));
            assertEquals("Thắt Lưng", r.suggestionCategory());
        }

        @Test
        @DisplayName("UTC-IMG-086: Ảnh mũ, không danh mục gốc hay danh mục con nào là mũ: NOT_SOLD")
        void img086() {
            accessories();
            ImageSearchResult r = service(type("Mũ", 0.01)).answer(v);
            assertEquals("NOT_SOLD", r.status());
            assertEquals("Hiện shop bán: Áo, Phụ Kiện.", r.message());
            assertEquals(List.of(), r.suggestions());
        }
    }

    // ================================================================== ImageSearchService.decide

    @Nested
    @DisplayName("ImageSearchService.decide(Guess guess, List<ColorTotal> totals, double colorConfidence)")
    class DecideTests {

        @Test
        @DisplayName("UTC-IMG-042: Không đoán được màu, còn hàng")
        void img042() {
            assertEquals(new Decision("AVAILABLE", "Shop có mẫu này và đang còn hàng (màu Đen, Trắng).", false),
                    ImageSearchService.decide(null, List.of(total("Đen", 3), total("Trắng", 2)), 0.6));
        }

        @Test
        @DisplayName("UTC-IMG-043: Màu chưa đủ chắc (0,59), hết hàng")
        void img043() {
            assertEquals(new Decision("OUT_OF_STOCK", "Shop có mẫu này nhưng hiện đang hết hàng.", false),
                    ImageSearchService.decide(color("Đen", 0.59), List.of(total("Đen", 0), total("Trắng", 0)), 0.6));
        }

        @Test
        @DisplayName("UTC-IMG-044: Màu đúng ngưỡng 0,6, còn hàng đúng màu")
        void img044() {
            assertEquals(new Decision("AVAILABLE", "Shop có mẫu này, còn hàng màu Đen.", true),
                    ImageSearchService.decide(color("Đen", 0.6), List.of(total("Đen", 5), total("Trắng", 0)), 0.6));
        }

        @Test
        @DisplayName("UTC-IMG-045: Không có màu khách chụp, còn màu khác")
        void img045() {
            assertEquals(new Decision("COLOR_UNAVAILABLE",
                            "Shop có mẫu này nhưng không có màu đỏ. Màu còn hàng: Đen.", true),
                    ImageSearchService.decide(color("Đỏ", 0.9), List.of(total("Đen", 3), total("Trắng", 0)), 0.6));
        }

        @Test
        @DisplayName("UTC-IMG-046: Không có màu khách chụp, mọi màu hết hàng")
        void img046() {
            assertEquals(new Decision("COLOR_UNAVAILABLE",
                            "Shop có mẫu này nhưng không có màu đỏ. Shop chỉ bán màu Đen, Trắng và hiện đang hết hàng.", true),
                    ImageSearchService.decide(color("Đỏ", 0.9), List.of(total("Đen", 0), total("Trắng", 0)), 0.6));
        }

        @Test
        @DisplayName("UTC-IMG-047: Đúng màu nhưng hết, còn màu khác")
        void img047() {
            assertEquals(new Decision("OUT_OF_STOCK",
                            "Shop có mẫu này nhưng màu Đen đang hết hàng. Màu còn hàng: Trắng.", true),
                    ImageSearchService.decide(color("Đen", 0.9), List.of(total("Đen", 0), total("Trắng", 4)), 0.6));
        }

        @Test
        @DisplayName("UTC-IMG-048: Có màu không quy đổi được thì không kết luận màu")
        void img048() {
            assertNull(ColorNames.familyOf("Họa tiết"));
            assertEquals(new Decision("AVAILABLE", "Shop có mẫu này và đang còn hàng (màu Đen, Họa tiết).", false),
                    ImageSearchService.decide(color("Đỏ", 0.9), List.of(total("Đen", 3), total("Họa tiết", 1)), 0.6));
        }

        @Test
        @DisplayName("UTC-IMG-049: Sản phẩm không có biến thể nào")
        void img049() {
            assertEquals(new Decision("OUT_OF_STOCK", "Shop có mẫu này nhưng hiện đang hết hàng.", false),
                    ImageSearchService.decide(color("Đen", 0.9), List.of(), 0.6));
        }
    }

    // ================================================================== ImageSearchService.colorTotals

    @Nested
    @DisplayName("ImageSearchService.colorTotals(List<Map<String, Object>> variants)")
    class ColorTotalsTests {

        @Test
        @DisplayName("UTC-IMG-050: Gộp màu không phân biệt hoa thường, giữ tên gặp đầu tiên")
        void img050() {
            List<ColorTotal> r = ImageSearchService.colorTotals(List.of(
                    Map.of("color", "Đen", "stock", 3), Map.of("color", "đen", "stock", 2),
                    Map.of("color", "Trắng", "stock", 0)));

            assertEquals(List.of(total("Đen", 5), total("Trắng", 0)), r);
        }

        @Test
        @DisplayName("UTC-IMG-051: Bỏ màu rỗng, stock null tính 0")
        void img051() {
            Map<String, Object> blank = new HashMap<>(Map.of("color", "  ", "stock", 4));
            Map<String, Object> noColor = new HashMap<>();
            noColor.put("color", null);
            noColor.put("stock", 1);
            Map<String, Object> noStock = new HashMap<>();
            noStock.put("color", "Xanh");
            noStock.put("stock", null);

            assertEquals(List.of(total("Xanh", 0)), ImageSearchService.colorTotals(List.of(blank, noColor, noStock)));
        }
    }

    // ================================================================== CatalogIndex

    @Nested
    @DisplayName("CatalogIndex.rank(Vectors query)")
    class RankTests {

        static Vectors both(double original, Double cutout) {
            return new Vectors(at(original), cutout == null ? null : at(cutout));
        }

        static CatalogIndex index(Map<CatalogImage, Vectors> images) {
            CatalogIndex index = new CatalogIndex();
            index.sync(new ArrayList<>(images.keySet()), images::get);
            return index;
        }

        @Test
        @DisplayName("UTC-IMG-052: Trung bình điểm cao nhất của ảnh gốc và ảnh xóa nền")
        void img052() {
            Map<CatalogImage, Vectors> images = new java.util.LinkedHashMap<>();
            images.put(new CatalogImage(1, 55, "a"), both(0.8, 0.7));
            images.put(new CatalogImage(2, 55, "b"), both(0.9, 0.6));

            List<ProductScore> r = index(images).rank(new Vectors(Q, Q));

            assertEquals(1, r.size());
            assertEquals(55, r.get(0).productId());
            assertEquals(0.8, r.get(0).score(), 1e-6);
        }

        @Test
        @DisplayName("UTC-IMG-053: Ảnh không có vector xóa nền thì chỉ dùng ảnh gốc")
        void img053() {
            List<ProductScore> r = index(Map.of(new CatalogImage(1, 55, "a"), both(0.9, null))).rank(new Vectors(Q, Q));

            assertEquals(55, r.get(0).productId());
            assertEquals(0.9, r.get(0).score(), 1e-6);
        }

        @Test
        @DisplayName("UTC-IMG-054: Xếp giảm dần theo điểm")
        void img054() {
            Map<CatalogImage, Vectors> images = new java.util.LinkedHashMap<>();
            images.put(new CatalogImage(1, 55, "a"), both(0.7, null));
            images.put(new CatalogImage(2, 56, "b"), both(0.9, null));
            images.put(new CatalogImage(3, 57, "c"), both(0.8, null));

            List<ProductScore> r = index(images).rank(new Vectors(Q, null));

            assertEquals(List.of(56, 57, 55), r.stream().map(ProductScore::productId).toList());
        }

        @Test
        @DisplayName("UTC-IMG-055: Chỉ mục rỗng")
        void img055() {
            assertEquals(List.of(), new CatalogIndex().rank(new Vectors(Q, Q)));
        }
    }

    @Nested
    @DisplayName("CatalogIndex.sync(List<CatalogImage> images, Function<CatalogImage, Vectors> embed)")
    class SyncTests {
        final AtomicInteger embeds = new AtomicInteger();
        final List<Long> embedded = new ArrayList<>();

        Function<CatalogImage, Vectors> embed() {
            return img -> {
                embeds.incrementAndGet();
                embedded.add(img.imageId());
                return new Vectors(at(0.5), at(0.5));
            };
        }

        CatalogIndex seeded(CatalogImage... images) {
            CatalogIndex index = new CatalogIndex();
            index.sync(List.of(images), img -> new Vectors(at(0.9), at(0.9)));
            return index;
        }

        @Test
        @DisplayName("UTC-IMG-056: Chỉ mục rỗng, thêm 2 ảnh")
        void img056() {
            CatalogIndex index = new CatalogIndex();

            boolean changed = index.sync(List.of(new CatalogImage(1, 55, "url1"), new CatalogImage(2, 56, "url2")), embed());

            assertTrue(changed);
            assertEquals(2, embeds.get());
            assertEquals(2, index.size());
            assertEquals(2, index.productCount());
        }

        @Test
        @DisplayName("UTC-IMG-057: Không có gì đổi thì không tính lại")
        void img057() {
            CatalogIndex index = seeded(new CatalogImage(1, 55, "url1"), new CatalogImage(2, 56, "url2"));

            boolean changed = index.sync(List.of(new CatalogImage(1, 55, "url1"), new CatalogImage(2, 56, "url2")), embed());

            assertFalse(changed);
            assertEquals(0, embeds.get());
        }

        @Test
        @DisplayName("UTC-IMG-058: Ảnh bị thay (URL đổi) thì tính lại")
        void img058() {
            CatalogIndex index = seeded(new CatalogImage(1, 55, "url1"));

            boolean changed = index.sync(List.of(new CatalogImage(1, 55, "url1-moi")), embed());

            assertTrue(changed);
            assertEquals(List.of(1L), embedded);
        }

        @Test
        @DisplayName("UTC-IMG-059: Tải ảnh lỗi thì không vào chỉ mục")
        void img059() {
            CatalogIndex index = new CatalogIndex();

            boolean changed = index.sync(List.of(new CatalogImage(1, 55, "url1")), img -> null);

            assertTrue(changed);
            assertEquals(0, index.size());
        }

        @Test
        @DisplayName("UTC-IMG-060: Ảnh bị ẩn khỏi web thì bỏ khỏi chỉ mục")
        void img060() {
            CatalogIndex index = seeded(new CatalogImage(1, 55, "url1"), new CatalogImage(2, 56, "url2"));

            boolean changed = index.sync(List.of(new CatalogImage(1, 55, "url1")), embed());

            assertTrue(changed);
            assertEquals(1, index.size());
            assertEquals(0, embeds.get());
        }

        @Test
        @DisplayName("UTC-IMG-061: Ảnh chuyển sang sản phẩm khác giữ vector cũ")
        void img061() {
            CatalogIndex index = seeded(new CatalogImage(1, 55, "url1"));
            float[] before = index.entries().iterator().next().vector();

            boolean changed = index.sync(List.of(new CatalogImage(1, 60, "url1")), embed());

            assertTrue(changed);
            assertEquals(0, embeds.get());
            Entry e = index.entries().iterator().next();
            assertEquals(60, e.productId());
            assertSame(before, e.vector());
        }
    }

    @Nested
    @DisplayName("CatalogIndex.save(Path file, String modelId) / load(Path file, String modelId)")
    class SaveLoadTests {
        @TempDir
        Path dir;

        CatalogIndex twoImages() {
            CatalogIndex index = new CatalogIndex();
            index.sync(List.of(new CatalogImage(1, 55, "url1"), new CatalogImage(2, 56, "url2")),
                    img -> img.imageId() == 1 ? new Vectors(at(0.3), at(0.4)) : new Vectors(at(0.6), null));
            return index;
        }

        @Test
        @DisplayName("UTC-IMG-062: Lưu rồi đọc lại giống bản gốc")
        void img062() throws Exception {
            Path file = dir.resolve("catalog-index.bin");
            CatalogIndex original = twoImages();
            original.save(file, "m1");

            CatalogIndex loaded = new CatalogIndex();
            assertTrue(loaded.load(file, "m1"));

            assertEquals(2, loaded.size());
            Map<Long, Entry> a = new HashMap<>(), b = new HashMap<>();
            original.entries().forEach(e -> a.put(e.imageId(), e));
            loaded.entries().forEach(e -> b.put(e.imageId(), e));
            for (long id : List.of(1L, 2L)) {
                assertArrayEquals(a.get(id).vector(), b.get(id).vector());
                assertArrayEquals(a.get(id).cutout(), b.get(id).cutout());
            }
            assertNull(b.get(2L).cutout());
        }

        @Test
        @DisplayName("UTC-IMG-063: Khác mô hình thì không đọc")
        void img063() throws Exception {
            Path file = dir.resolve("catalog-index.bin");
            twoImages().save(file, "m1");
            CatalogIndex index = new CatalogIndex();

            assertFalse(index.load(file, "m2"));
            assertEquals(0, index.size());
        }

        @Test
        @DisplayName("UTC-IMG-064: File không tồn tại")
        void img064() {
            assertFalse(new CatalogIndex().load(dir.resolve("khong-co.bin"), "m1"));
        }

        @Test
        @DisplayName("UTC-IMG-065: File hỏng không ném exception")
        void img065() throws Exception {
            Path file = dir.resolve("catalog-index.bin");
            Files.write(file, new byte[] {1, 2, 3, 4, 5, 6, 7, 8, 9, 10});

            assertFalse(assertDoesNotThrow(() -> new CatalogIndex().load(file, "m1")));
        }
    }

    // ================================================================== ImageSearchEngine

    @Nested
    @DisplayName("ImageSearchEngine.start() / scheduledRefresh() / refresh()")
    class EngineTests {
        @TempDir
        Path dir;
        ImageSearchProperties props;
        ImageSearchRepository repo;

        @BeforeEach
        void setUp() {
            props = props();
            props.setCacheDir(dir.toString());
            repo = mock(ImageSearchRepository.class);
        }

        ImageSearchEngine withEncoder() {
            ImageEncoder encoder = mock(ImageEncoder.class);
            when(encoder.encodeBoth(any())).thenReturn(new Vectors(Q, Q));
            return new ImageSearchEngine(props, repo, encoder);
        }

        @Test
        @DisplayName("UTC-IMG-066: Tính năng tắt thì không làm gì")
        void img066() {
            props.setEnabled(false);
            ImageSearchEngine engine = new ImageSearchEngine(props, repo);

            engine.start();

            assertEquals(ImageSearchEngine.State.DISABLED, engine.state());
            assertNull(engine.encoder());
            verifyNoInteractions(repo);
        }

        @Test
        @DisplayName("UTC-IMG-067: Chưa có encoder thì không cập nhật")
        void img067() {
            ImageSearchEngine engine = new ImageSearchEngine(props, repo);

            engine.scheduledRefresh();

            verify(repo, never()).findCatalogImages();
        }

        @Test
        @DisplayName("UTC-IMG-068: Chưa tới hạn refresh-minutes thì không cập nhật")
        void img068() throws Exception {
            props.setRefreshMinutes(2);
            ImageSearchEngine engine = withEncoder();
            set(ImageSearchEngine.class, engine, "lastRefreshMillis", System.currentTimeMillis());

            engine.scheduledRefresh();

            verify(repo, never()).findCatalogImages();
        }

        @Test
        @DisplayName("UTC-IMG-069: refresh xong thì READY")
        void img069() {
            ImageSearchEngine engine = withEncoder();
            assertEquals(ImageSearchEngine.State.LOADING, engine.state());
            when(repo.findCatalogImages()).thenReturn(List.of());

            engine.refresh();

            assertEquals(ImageSearchEngine.State.READY, engine.state());
            assertEquals("", engine.message());
        }

        @Test
        @DisplayName("UTC-IMG-070: Mất kết nối DB khi cập nhật định kỳ chỉ ghi log")
        void img070() {
            ImageSearchEngine engine = withEncoder();
            when(repo.findCatalogImages()).thenThrow(new RuntimeException("Communications link failure"));

            assertDoesNotThrow(engine::scheduledRefresh);
            assertEquals(ImageSearchEngine.State.LOADING, engine.state());
        }

        @Test
        @DisplayName("UTC-IMG-071: Đang có lần refresh khác thì trả về ngay")
        void img071() throws Exception {
            ImageSearchEngine engine = withEncoder();
            ReentrantLock lock = (ReentrantLock) get(ImageSearchEngine.class, engine, "refreshLock");
            CountDownLatch held = new CountDownLatch(1), done = new CountDownLatch(1);
            Thread other = new Thread(() -> {
                lock.lock();
                held.countDown();
                try {
                    done.await();
                } catch (InterruptedException ignored) {
                    Thread.currentThread().interrupt();
                } finally {
                    lock.unlock();
                }
            });
            other.start();
            held.await();
            try {
                engine.refresh();
                verify(repo, never()).findCatalogImages();
            } finally {
                done.countDown();
                other.join();
            }
        }

        @Test
        @DisplayName("UTC-IMG-072: Ảnh sản phẩm không tải được (HTTP 404) thì bỏ qua")
        void img072() throws Exception {
            HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/missing.jpg", ex -> {
                ex.sendResponseHeaders(404, -1);
                ex.close();
            });
            server.start();
            try {
                String url = "http://127.0.0.1:" + server.getAddress().getPort() + "/missing.jpg";
                ImageSearchEngine engine = withEncoder();
                when(repo.findCatalogImages()).thenReturn(List.of(new CatalogImage(1, 55, url)));

                engine.refresh();

                assertEquals(0, engine.index().size());
                assertEquals(ImageSearchEngine.State.READY, engine.state());
                verify(engine.encoder(), never()).encodeBoth(any());
            } finally {
                server.stop(0);
            }
        }
    }

    // ===================================================================================
    // Tiền xử lý ảnh, xóa nền, màu và nhóm hàng (UTC-IMG-073..084).
    // Các bước tính toán phải ra cùng số với PIL / rembg (Python) đã dùng khi đánh giá mô hình;
    // giá trị chuẩn sinh bằng D:\image-search-eval\gen_backend_resources.py và gen_cutout_fixture.py.
    // ===================================================================================

    static byte[] resource(String path) throws IOException {
        try (InputStream in = ImageSearchUnitTest.class.getResourceAsStream(path)) {
            return in.readAllBytes();
        }
    }

    static JsonNode json(String path) throws IOException {
        return new ObjectMapper().readTree(resource(path));
    }

    static Pixels fixtureImage() throws IOException {
        return Pixels.of(ImageDecoder.decode(resource("/imagesearch/preprocess-fixture.png")));
    }

    /** Mặt nạ 320x320 của mô hình xóa nền, phóng về cỡ ảnh fixture bằng Lanczos. */
    static int[] fixtureMask(Pixels image) throws IOException {
        // Đọc thẳng giá trị điểm ảnh xám (getRGB của Java sẽ chỉnh gamma ảnh xám, làm lệch số)
        BufferedImage m = ImageIO.read(new java.io.ByteArrayInputStream(resource("/imagesearch/cutout-mask-320.png")));
        int[] values = m.getRaster().getSamples(0, 0, m.getWidth(), m.getHeight(), 0, (int[]) null);
        Pixels mask320 = new Pixels(m.getWidth(), m.getHeight(), new int[][] {values});
        return mask320.resize(image.width(), image.height(), Filter.LANCZOS).channels()[0];
    }

    static double mean(int[] a) {
        double s = 0;
        for (int v : a) s += v;
        return s / a.length;
    }

    // ===================================================================================
    // SiglipPreprocessor.toTensor(BufferedImage image)
    // ===================================================================================
    @Nested
    @DisplayName("SiglipPreprocessor.toTensor")
    class ToTensorTests {

        @Test
        @DisplayName("UTC-IMG-073: Resize 224 bicubic + chuẩn hóa khớp PIL (sai số dưới 1 mức màu)")
        void img073() throws Exception {
            BufferedImage image = ImageDecoder.decode(resource("/imagesearch/preprocess-fixture.png"));
            JsonNode expected = json("/imagesearch/preprocess-expected.json");
            float[] t = SiglipPreprocessor.toTensor(image);
            int n = SiglipPreprocessor.SIZE * SiglipPreprocessor.SIZE;
            assertEquals(3 * n, t.length);

            // 1 mức màu (1/255) sau chuẩn hóa = 2/255 ≈ 0,0078
            double oneLevel = 2.0 / 255;
            for (JsonNode s : expected.path("samples")) {
                int idx = s.path("c").asInt() * n + s.path("y").asInt() * SiglipPreprocessor.SIZE + s.path("x").asInt();
                assertEquals(s.path("value").asDouble(), t[idx], oneLevel + 1e-6, "điểm " + s);
            }
            for (int c = 0; c < 3; c++) {
                double sum = 0;
                for (int i = 0; i < n; i++) sum += t[c * n + i];
                assertEquals(expected.path("channelMeans").get(c).asDouble(), sum / n, 0.002, "trung bình kênh " + c);
            }
        }

        @Test
        @DisplayName("UTC-IMG-074: Ảnh một màu giữ nguyên giá trị sau resize (hệ số lọc cộng lại bằng 1)")
        void img074() {
            BufferedImage img = new BufferedImage(640, 480, BufferedImage.TYPE_INT_RGB);
            for (int y = 0; y < 480; y++) for (int x = 0; x < 640; x++) img.setRGB(x, y, 0xFF8040);
            float[] t = SiglipPreprocessor.toTensor(img);
            int n = SiglipPreprocessor.SIZE * SiglipPreprocessor.SIZE;
            assertEquals((255 / 255.0 - 0.5) / 0.5, t[0], 1e-6);
            assertEquals((128 / 255.0 - 0.5) / 0.5, t[n + 123], 1e-6);
            assertEquals((64 / 255.0 - 0.5) / 0.5, t[2 * n + n - 1], 1e-6);
        }
    }

    // ===================================================================================
    // SiglipPreprocessor.thumbnailSize(int width, int height, int max)
    // ===================================================================================
    @Nested
    @DisplayName("SiglipPreprocessor.thumbnailSize")
    class ThumbnailSizeTests {

        @Test
        @DisplayName("UTC-IMG-075: Thu nhỏ về 768 giữ tỉ lệ, làm tròn giống PIL Image.thumbnail")
        void img075() throws Exception {
            Method m = SiglipPreprocessor.class.getDeclaredMethod("thumbnailSize", int.class, int.class, int.class);
            m.setAccessible(true);
            int[][] cases = { // {w, h, w PIL, h PIL}
                {800, 1038, 592, 768}, {2048, 2048, 768, 768}, {1536, 2048, 576, 768}, {1280, 996, 768, 598},
                {4000, 3000, 768, 576}, {300, 1000, 230, 768}, {769, 100, 768, 100}, {1000, 333, 768, 256}};
            for (int[] c : cases) {
                int[] got = (int[]) m.invoke(null, c[0], c[1], 768);
                assertArrayEquals(new int[] {c[2], c[3]}, got, c[0] + "x" + c[1]);
            }
            assertNull(m.invoke(null, 768, 500, 768), "ảnh đã vừa thì không thu nhỏ");
        }
    }

    // ===================================================================================
    // Pixels.resize(int outW, int outH, Filter filter)
    // ===================================================================================
    @Nested
    @DisplayName("Pixels.resize")
    class ResizeTests {

        @Test
        @DisplayName("UTC-IMG-076: Resize Lanczos về 320x320 (đầu vào U²-Net) khớp PIL, sai số tối đa 1 mức màu")
        void img076() throws Exception {
            Pixels small = fixtureImage().resize(320, 320, Filter.LANCZOS);
            JsonNode e = json("/imagesearch/cutout-expected.json").path("lanczos320");
            for (JsonNode s : e.path("samples")) {
                int v = small.channels()[s.path("c").asInt()][s.path("y").asInt() * 320 + s.path("x").asInt()];
                assertEquals(s.path("v").asInt(), v, 1, "điểm " + s);
            }
            for (int c = 0; c < 3; c++) {
                assertEquals(e.path("means").get(c).asDouble(), mean(small.channels()[c]), 0.05);
            }
        }

        @Test
        @DisplayName("UTC-IMG-077: Phóng mặt nạ 320x320 về cỡ ảnh bằng Lanczos khớp PIL")
        void img077() throws Exception {
            Pixels image = fixtureImage();
            int[] m = fixtureMask(image);
            JsonNode e = json("/imagesearch/cutout-expected.json").path("mask");
            assertEquals(e.path("width").asInt() * e.path("height").asInt(), m.length);
            for (JsonNode s : e.path("samples")) {
                assertEquals(s.path("v").asInt(), m[s.path("y").asInt() * image.width() + s.path("x").asInt()], 1, "điểm " + s);
            }
            assertEquals(e.path("mean").asDouble(), mean(m), 0.05);
        }
    }

    // ===================================================================================
    // BackgroundRemover.cutout(Pixels image, int[] mask)
    // ===================================================================================
    @Nested
    @DisplayName("BackgroundRemover.cutout")
    class CutoutTests {

        @Test
        @DisplayName("UTC-IMG-078: Cắt sát sản phẩm, dán nền trắng, chừa lề 8%, đệm vuông: khớp PIL")
        void img078() throws Exception {
            Pixels image = fixtureImage();
            Pixels cut = BackgroundRemoverAccess.cutout(image, fixtureMask(image));
            JsonNode e = json("/imagesearch/cutout-expected.json").path("cutout");
            assertEquals(e.path("side").asInt(), cut.width());
            assertEquals(cut.width(), cut.height());
            for (JsonNode s : e.path("samples")) {
                int v = cut.channels()[s.path("c").asInt()][s.path("y").asInt() * cut.width() + s.path("x").asInt()];
                assertEquals(s.path("v").asInt(), v, 1, "điểm " + s);
            }
            for (int c = 0; c < 3; c++) {
                assertEquals(e.path("means").get(c).asDouble(), mean(cut.channels()[c]), 0.05);
            }
        }

        @Test
        @DisplayName("UTC-IMG-079: Không tìm thấy sản phẩm (vùng < 1% ảnh) thì không cắt, dùng ảnh gốc")
        void img079() throws Exception {
            Pixels image = fixtureImage();
            int[] m = new int[image.width() * image.height()];
            m[5] = 255;
            assertNull(BackgroundRemoverAccess.cutout(image, m));
        }
    }

    // ===================================================================================
    // BackgroundRemover.toMask(float[] pred)
    // ===================================================================================
    @Nested
    @DisplayName("BackgroundRemover.toMask")
    class ToMaskTests {

        @Test
        @DisplayName("UTC-IMG-080: Đầu ra mô hình -> mặt nạ: chuẩn hóa min-max, nhân 255 bỏ phần lẻ như numpy astype(uint8)")
        void img080() {
            assertArrayEquals(new int[] {0, 127, 255, 63}, BackgroundRemoverAccess.toMask(new float[] {-2f, 0f, 2f, -1f}));
            assertArrayEquals(new int[] {0, 0}, BackgroundRemoverAccess.toMask(new float[] {3f, 3f}));
        }
    }

    // ===================================================================================
    // BackgroundRemover.blend(int background, int value, int alpha)
    // ===================================================================================
    @Nested
    @DisplayName("BackgroundRemover.blend")
    class BlendTests {

        @Test
        @DisplayName("UTC-IMG-081: Trộn với nền trắng theo công thức của Pillow")
        void img081() {
            assertEquals(255, BackgroundRemoverAccess.blend(255, 0, 0));
            assertEquals(0, BackgroundRemoverAccess.blend(255, 0, 255));
            assertEquals(128, BackgroundRemoverAccess.blend(255, 0, 127)); // (255*128 + 128) / 255 làm tròn
            assertEquals(100, BackgroundRemoverAccess.blend(255, 100, 255));
        }
    }

    // ===================================================================================
    // ColorNames.familyOf(String dbColor)
    // ===================================================================================
    @Nested
    @DisplayName("ColorNames.familyOf")
    class FamilyOfTests {

        @Test
        @DisplayName("UTC-IMG-082: Tên màu người bán nhập được quy về đúng nhóm màu")
        void img082() {
            assertEquals("den", ColorNames.familyOf("đen"));
            assertEquals("den", ColorNames.familyOf("Đen"));
            assertEquals("xanh", ColorNames.familyOf("Xanh Đậm"));
            assertEquals("xanh", ColorNames.familyOf("Xanh Da Trời"));
            assertEquals("xanh", ColorNames.familyOf("Xanh navy"));
            assertEquals("xanh-la", ColorNames.familyOf("Xanh Lá Cây"));
            assertEquals("do", ColorNames.familyOf("Đỏ Mận"));
            assertEquals("trang", ColorNames.familyOf("Trắng"));
            assertEquals("trang", ColorNames.familyOf("trắng kem"));
            assertEquals("be", ColorNames.familyOf("Be"));
            assertEquals("be", ColorNames.familyOf("Kem"));
            assertEquals("nau", ColorNames.familyOf("Nâu"));
            assertEquals("hong", ColorNames.familyOf("Hồng"));
            assertEquals("tim", ColorNames.familyOf("Tím"));
            assertEquals("vang", ColorNames.familyOf("Vàng"));
            assertEquals("xam", ColorNames.familyOf("Xám"));
            assertNull(ColorNames.familyOf("Họa tiết"));
            assertNull(ColorNames.familyOf(""));
            assertNull(ColorNames.familyOf(null));
        }
    }

    // ===================================================================================
    // ProductGroup.of(String categoryName, String productName)
    // ===================================================================================
    @Nested
    @DisplayName("ProductGroup.of")
    class ProductGroupTests {

        @Test
        @DisplayName("UTC-IMG-083: Nhóm hàng đoán theo danh mục / tên sản phẩm của shop")
        void img083() {
            assertEquals(ProductGroup.FOOTWEAR, ProductGroup.of("Giày Da Nam", "Giày Da Nam Dáng Mũi Nhọn"));
            assertEquals(ProductGroup.FOOTWEAR, ProductGroup.of("Dép Quai Hậu Trẻ Em", "Dép Sục Trẻ Em"));
            assertEquals(ProductGroup.HANDBAG, ProductGroup.of("Túi Xách Nữ", "Túi Xách Nữ (Charm Hoa)"));
            assertEquals(ProductGroup.BACKPACK, ProductGroup.of("Balo Trẻ Em", "Balo Học Sinh Nữ (Charm Gấu Trắng)"));
            assertEquals(ProductGroup.BELT, ProductGroup.of("Thắt Lưng Nam", "Mặt Thắt Lưng Nam (Hình A)"));
            assertEquals(ProductGroup.CLOTHES, ProductGroup.of("Áo", "Áo Thun Cổ Tròn Basic"));
        }
    }

    // ===================================================================================
    // ColorClassifier.loadDefault() / guess(float[] imageVector, ProductGroup group)
    // ===================================================================================
    @Nested
    @DisplayName("ColorClassifier.loadDefault / guess")
    class ColorClassifierTests {

        @Test
        @DisplayName("UTC-IMG-084: Bảng vector màu đọc được; ảnh trùng vector câu 'màu đỏ' thì đoán ra đỏ")
        void img084() throws Exception {
            ColorClassifier c = ColorClassifier.loadDefault();
            assertEquals(14, c.colors().size());
            Method textVector = ColorClassifier.class.getDeclaredMethod("textVector", ProductGroup.class, String.class);
            textVector.setAccessible(true);
            for (ProductGroup g : new ProductGroup[] {ProductGroup.BACKPACK, ProductGroup.FOOTWEAR, ProductGroup.HANDBAG, ProductGroup.CLOTHES}) {
                float[] red = (float[]) textVector.invoke(c, g, "do");
                double norm = 0;
                for (float f : red) norm += f * f;
                assertEquals(1.0, norm, 1e-3, "vector đã chuẩn hóa");
                ColorClassifier.Guess guess = c.guess(red, g);
                assertEquals("do", guess.key(), g.name());
                assertEquals("Đỏ", guess.name());
            }
            assertNull(c.guess(new float[768], ProductGroup.BELT), "mặt thắt lưng không kiểm màu");
        }
    }
}
