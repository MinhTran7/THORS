package com.thors.it;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import com.thors.module.imagesearch.config.ImageSearchProperties;
import com.thors.module.imagesearch.model.ImageEncoder;
import com.thors.module.imagesearch.model.ModelFiles;
import com.thors.module.imagesearch.repository.ImageSearchRepository;
import com.thors.module.imagesearch.service.CatalogIndex;
import com.thors.module.imagesearch.service.ImageSearchEngine;
import com.thors.module.imagesearch.service.ImageSearchEngineAccess;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;

/**
 * Integration test tab "Image Search" (IT-IMG-01..12) của Report-5.2_Integration Test: ImageSearchController ↔
 * ImageSearchService ↔ ImageSearchEngine / ModelFiles / CatalogIndex / TypeClassifier / ColorClassifier ↔
 * ImageSearchRepository ↔ DB.
 *
 * <p>Đồ giả (theo cột Procedure / Pre-conditions của sheet):
 *
 * <ul>
 *   <li>Nguồn tải mô hình và "Cloudinary" (ảnh sản phẩm) là một HTTP server cục bộ 127.0.0.1, cổng ngẫu nhiên.
 *   <li>Mô hình SigLIP / U²-Net thay bằng {@link FakeEncoder}. Ảnh thử là ảnh một màu: R = mã mẫu, G = màu (chỉ số
 *       trong bảng 14 màu), B = lớp loại hàng trong type-text-embeddings.json (+128 = xử lý chậm). Vector giả = vector
 *       riêng của mẫu (vuông góc với mọi vector chữ) + vector chữ của loại hàng + vector chữ của màu, nên
 *       TypeClassifier / ColorClassifier thật vẫn chạy trên đó.
 * </ul>
 */
@TestPropertySource(properties = {
    "thors.image-search.enabled=true",
    "thors.image-search.max-concurrent-searches=1",
    "thors.image-search.background-removal=true"
})
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class ImageSearchIntegrationTest extends IntegrationTestBase {

    // ------------------------------------------------------------------ HTTP server cục bộ (nguồn mô hình + ảnh sản phẩm)

    static final HttpServer SERVER;
    static final Path CACHE_DIR;
    static final String SIGLIP = "/models/vision_model_fp16.onnx";
    static final String U2NET = "/models/u2net.onnx";
    /** Request tải mô hình SigLIP của backend bị giữ lại tới khi test cho phép (để quan sát lúc đang tải). */
    static final CountDownLatch RELEASE_MODEL = new CountDownLatch(1);
    static final Map<String, AtomicInteger> HITS = new ConcurrentHashMap<>();
    static final byte[] FAKE_MODEL = "fake onnx bytes for THORS integration test".getBytes(StandardCharsets.UTF_8);

    static {
        try {
            CACHE_DIR = Files.createTempDirectory("thors-it-image-search");
            SERVER = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            SERVER.setExecutor(Executors.newCachedThreadPool(r -> {
                Thread t = new Thread(r, "it-fake-model-host");
                t.setDaemon(true);
                return t;
            }));
            SERVER.createContext("/", ex -> {
                String path = ex.getRequestURI().getPath();
                HITS.computeIfAbsent(path, k -> new AtomicInteger()).incrementAndGet();
                byte[] out = new byte[0];
                int status = 200;
                if (path.equals(SIGLIP) || path.equals(U2NET)) {
                    if (path.equals(SIGLIP)) {
                        try {
                            RELEASE_MODEL.await(120, TimeUnit.SECONDS);
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                        }
                    }
                    out = FAKE_MODEL;
                } else if (path.startsWith("/img/")) {
                    String[] p = path.substring(5).replace(".png", "").split("-");
                    out = png(Integer.parseInt(p[0]), Integer.parseInt(p[1]), Integer.parseInt(p[2]));
                } else {
                    status = 404;
                }
                ex.sendResponseHeaders(status, out.length == 0 ? -1 : out.length);
                if (out.length > 0) ex.getResponseBody().write(out);
                ex.close();
            });
            SERVER.start();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    static String host() {
        return "http://127.0.0.1:" + SERVER.getAddress().getPort();
    }

    @DynamicPropertySource
    static void imageSearchProps(DynamicPropertyRegistry r) {
        r.add("thors.image-search.cache-dir", CACHE_DIR::toString);
        r.add("thors.image-search.model-url", () -> host() + SIGLIP);
        r.add("thors.image-search.background-model-url", () -> host() + U2NET);
        r.add("thors.image-search.model-sha256", () -> sha256(FAKE_MODEL));
        r.add("thors.image-search.background-model-sha256", () -> sha256(FAKE_MODEL));
    }

    @AfterAll
    static void release() {
        RELEASE_MODEL.countDown();
    }

    // ------------------------------------------------------------------ Ảnh và vector giả

    /** Lớp loại hàng (chỉ số trong type-text-embeddings.json). */
    static final int AO = 0, GIAY = 11, MU = 25, NOT_PRODUCT = 41;
    /** Màu (chỉ số trong color-text-embeddings.json). */
    static final int DEN = 0, TRANG = 1, XANH = 4, DO = 8;
    static final int SLOW = 128;

    /** Ảnh 64x64 một màu: R = mã mẫu, G = màu, B = lớp loại hàng (+128 = chậm). */
    static byte[] png(int model, int color, int type) {
        BufferedImage img = new BufferedImage(64, 64, BufferedImage.TYPE_INT_RGB);
        int rgb = (model << 16) | (color << 8) | type;
        for (int y = 0; y < 64; y++) for (int x = 0; x < 64; x++) img.setRGB(x, y, rgb);
        var out = new ByteArrayOutputStream();
        try {
            ImageIO.write(img, "png", out);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return out.toByteArray();
    }

    static final float[][] TYPE; // 57 vector chữ loại hàng
    static final float[][] CLOTHES_COLOR; // 14 vector chữ màu nhóm quần áo
    static final float[][] FOOTWEAR_COLOR; // 14 vector chữ màu nhóm giày dép
    static final List<float[]> BASIS = new ArrayList<>();

    static {
        try {
            TYPE = readMatrix("/imagesearch/type-text-embeddings.json", null, 57);
            CLOTHES_COLOR = readMatrix("/imagesearch/color-text-embeddings.json", "CLOTHES", 14);
            FOOTWEAR_COLOR = readMatrix("/imagesearch/color-text-embeddings.json", "FOOTWEAR", 14);
            for (float[][] m : List.of(TYPE, CLOTHES_COLOR, FOOTWEAR_COLOR)) for (float[] v : m) addToBasis(v);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    static float[][] readMatrix(String resource, String group, int rows) throws IOException {
        try (InputStream in = ImageSearchIntegrationTest.class.getResourceAsStream(resource)) {
            JsonNode root = new ObjectMapper().readTree(in);
            int dim = root.path("dimension").asInt();
            String b64 = group == null ? root.path("vectors").asText()
                    : root.path("groups").path(group).path("vectors").asText();
            ByteBuffer buf = ByteBuffer.wrap(Base64.getDecoder().decode(b64)).order(ByteOrder.LITTLE_ENDIAN);
            float[][] m = new float[rows][dim];
            for (float[] row : m) for (int j = 0; j < dim; j++) row[j] = buf.getFloat();
            return m;
        }
    }

    static double[] removeBasis(double[] r) {
        for (float[] b : BASIS) {
            double d = 0;
            for (int i = 0; i < r.length; i++) d += r[i] * b[i];
            for (int i = 0; i < r.length; i++) r[i] -= d * b[i];
        }
        return r;
    }

    static void addToBasis(float[] v) {
        double[] r = new double[v.length];
        for (int i = 0; i < v.length; i++) r[i] = v[i];
        removeBasis(r);
        double n = 0;
        for (double x : r) n += x * x;
        n = Math.sqrt(n);
        if (n < 1e-6) return;
        float[] out = new float[r.length];
        for (int i = 0; i < r.length; i++) out[i] = (float) (r[i] / n);
        BASIS.add(out);
    }

    /** Vector đơn vị ngẫu nhiên (theo seed) vuông góc với mọi vector chữ loại hàng / màu. */
    static float[] orthogonal(long seed) {
        Random rnd = new Random(seed);
        double[] r = new double[768];
        for (int i = 0; i < r.length; i++) r[i] = rnd.nextGaussian();
        removeBasis(r);
        double n = 0;
        for (double x : r) n += x * x;
        n = Math.sqrt(n);
        float[] out = new float[r.length];
        for (int i = 0; i < r.length; i++) out[i] = (float) (r[i] / n);
        return out;
    }

    /** "Mô hình" giả: đọc mã mẫu / màu / loại hàng từ điểm ảnh rồi dựng vector. */
    static final class FakeEncoder implements ImageEncoder {
        static final double TYPE_WEIGHT = 0.6, COLOR_WEIGHT = 0.6;
        final AtomicInteger calls = new AtomicInteger();
        final AtomicInteger slowInside = new AtomicInteger();

        @Override
        public float[] encode(BufferedImage image) {
            calls.incrementAndGet();
            int rgb = image.getRGB(0, 0);
            int model = (rgb >> 16) & 0xff, color = (rgb >> 8) & 0xff, b = rgb & 0xff;
            if (b >= SLOW) {
                slowInside.incrementAndGet();
                try {
                    Thread.sleep(5_000); // xử lý ảnh lớn chậm
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
            int type = b % SLOW;
            float[][] colors = type >= GIAY && type < 19 ? FOOTWEAR_COLOR : CLOTHES_COLOR;
            float[] p = orthogonal(model);
            float[] v = new float[768];
            for (int i = 0; i < v.length; i++)
                v[i] = (float) (p[i] + TYPE_WEIGHT * TYPE[type][i] + COLOR_WEIGHT * colors[color][i]);
            return ImageEncoder.normalize(v);
        }
    }

    // ------------------------------------------------------------------ Dữ liệu

    @Autowired ImageSearchEngine engine;
    @Autowired ImageSearchProperties props;
    @Autowired ImageSearchRepository repository;
    final FakeEncoder encoder = new FakeEncoder();
    /** product_id → mã mẫu (kênh R của ảnh). */
    final Map<Integer, Integer> models = new HashMap<>();
    int nextModel = 1;
    int rootAo;
    int rootGiay;
    int aoThun;
    int productA; // "Áo thun A": Đen còn 3, Trắng còn 5; ảnh áo đen
    int sneaker;

    @BeforeEach
    void seed() {
        rootAo = category("Áo", null);
        aoThun = category("Áo thun", rootAo);
        rootGiay = category("Giày", null);
        productA = item(aoThun, "Áo thun A", AO, DEN, Map.of("Đen", 3, "Trắng", 5));
        int[] colors = {TRANG, XANH, DO, TRANG};
        for (int i = 0; i < colors.length; i++)
            item(i % 2 == 0 ? aoThun : rootAo, "Áo mẫu " + (i + 2), AO, colors[i], Map.of("Đen", 4));
        sneaker = item(rootGiay, "Giày sneaker", GIAY, TRANG, Map.of("Trắng", 2));
        item(rootGiay, "Giày chạy bộ", GIAY, DEN, Map.of("Đen", 2));
    }

    /** Sản phẩm đang hiện trên web, 1 ảnh (url trỏ tới máy chủ giả) và các màu với tồn kho. */
    int item(int categoryId, String name, int type, int color, Map<String, Integer> stockByColor) {
        int id = product(categoryId, name);
        stockByColor.forEach((c, stock) -> variant(id, "M", c, 150_000, stock));
        int model = nextModel++;
        models.put(id, model);
        productImage(id, imageUrl(model, color, type));
        return id;
    }

    static String imageUrl(int model, int color, int type) {
        return host() + "/img/" + model + "-" + color + "-" + type + ".png";
    }

    /** IT-IMG-02 đã READY: chờ lượt khởi tạo nền xong, gắn encoder giả rồi chạy bước refresh(). */
    void ready() throws Exception {
        RELEASE_MODEL.countDown();
        await("lượt khởi tạo nền kết thúc", () -> engine.state() != ImageSearchEngine.State.LOADING);
        ImageSearchEngineAccess.useEncoder(engine, encoder);
        ImageSearchEngineAccess.refresh(engine);
        assertEquals(ImageSearchEngine.State.READY, engine.state());
    }

    MockHttpServletResponse search(byte[] bytes, String filename) throws Exception {
        var file = new MockMultipartFile("image", filename, "image/png", bytes);
        var r = mvc.perform(multipart("/api/shop/image-search").file(file).with(csrf())).andReturn().getResponse();
        r.setCharacterEncoding("UTF-8");
        return r;
    }

    MockHttpServletResponse search(int model, int color, int type) throws Exception {
        return search(png(model, color, type), "photo.png");
    }

    static void await(String what, BooleanSupplier condition) throws InterruptedException {
        long end = System.nanoTime() + Duration.ofSeconds(60).toNanos();
        while (System.nanoTime() < end) {
            if (condition.getAsBoolean()) return;
            Thread.sleep(100);
        }
        fail("Hết 60 giây vẫn chưa thấy: " + what);
    }

    static String sha256(byte[] b) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(b));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    static List<Integer> ids(JsonNode result) {
        List<Integer> out = new ArrayList<>();
        if (!result.path("product").isNull() && !result.path("product").isMissingNode())
            out.add(result.path("product").path("productId").asInt());
        for (JsonNode s : result.path("suggestions")) out.add(s.path("productId").asInt());
        return out;
    }

    int rootOf(int productId) {
        int c = count("SELECT category_id FROM product WHERE product_id = ?", productId);
        Integer parent = db.queryForObject("SELECT parent_id FROM category WHERE category_id = ?", Integer.class, c);
        return parent == null ? c : parent;
    }

    int hits(String path) {
        AtomicInteger n = HITS.get(path);
        return n == null ? 0 : n.get();
    }

    // ------------------------------------------------------------------ Khởi động và chỉ mục ảnh

    @Nested
    @TestPropertySource(properties = "thors.image-search.enabled=false")
    @DisplayName("Tắt tính năng")
    class Disabled {
        // Lớp ngoài được tiêm từ context đang bật; lớp này dùng bean của context tắt
        @Autowired MockMvc mvcOff;
        @Autowired ImageSearchEngine engineOff;

        @Test
        @DisplayName("IT-IMG-01: Tính năng tắt thì ẩn nút và từ chối tìm")
        void itImg01() throws Exception {
            var status = mvcOff.perform(MockMvcRequestBuilders.get("/api/shop/image-search/status"))
                    .andReturn().getResponse();
            status.setCharacterEncoding("UTF-8");
            assertEquals(200, status.getStatus());
            JsonNode s = body(status);
            assertFalse(s.path("enabled").asBoolean(), "Trang cửa hàng không hiện nút chụp ảnh");
            assertFalse(s.path("ready").asBoolean());

            var file = new MockMultipartFile("image", "a.jpg", "image/jpeg", png(1, DEN, AO));
            var r = mvcOff.perform(multipart("/api/shop/image-search").file(file).with(csrf())).andReturn().getResponse();
            r.setCharacterEncoding("UTF-8");
            error(r, 404, "IMAGE_SEARCH_DISABLED", "Tính năng tìm bằng ảnh chưa được bật.");
            assertEquals(ImageSearchEngine.State.DISABLED, engineOff.state());
            assertNull(engineOff.encoder(), "Không tải mô hình");
        }
    }

    @Test
    @Order(1)
    @DisplayName("IT-IMG-02: Khởi động lần đầu tải mô hình và dựng chỉ mục")
    void itImg02() throws Exception {
        // Bước 2-3: context đã lên trong khi request tải mô hình còn bị giữ ở máy chủ giả
        await("backend bắt đầu tải mô hình", () -> hits(SIGLIP) > 0);
        JsonNode loading = body(get("/api/shop/image-search/status", null));
        assertFalse(loading.path("ready").asBoolean());
        assertEquals("Đang tải mô hình AI...", loading.path("message").asText());
        error(search(models.get(productA), DEN, AO), 503, "IMAGE_SEARCH_NOT_READY",
                "Tính năng tìm bằng ảnh đang khởi động, vui lòng thử lại sau ít phút.");

        // Bước 4
        RELEASE_MODEL.countDown();
        await("tải xong mô hình", () -> engine.state() != ImageSearchEngine.State.LOADING);
        Path siglip = CACHE_DIR.resolve("siglip-b16-vision-fp16.onnx");
        Path u2net = CACHE_DIR.resolve("u2net.onnx");
        assertEquals(sha256(FAKE_MODEL), sha256(Files.readAllBytes(siglip)));
        assertEquals(sha256(FAKE_MODEL), sha256(Files.readAllBytes(u2net)));
        assertEquals(1, hits(SIGLIP));
        assertEquals(1, hits(U2NET));
        ready();
        assertTrue(Files.exists(CACHE_DIR.resolve("catalog-index.bin")));

        // Bước 5
        JsonNode s = body(get("/api/shop/image-search/status", null));
        assertTrue(s.path("enabled").asBoolean());
        assertTrue(s.path("ready").asBoolean(), s.toString());
    }

    @Test
    @Order(2)
    @DisplayName("IT-IMG-03: Khởi động lại dùng ngay chỉ mục đã lưu")
    void itImg03() throws Exception {
        ready(); // chỉ mục khớp dữ liệu hiện tại đã lưu ra catalog-index.bin
        int imagesBefore = engine.index().size();
        int downloads = hits(SIGLIP) + hits(U2NET);

        // Bước 1: "khởi động lại" với cùng cacheDir
        ImageSearchEngine restarted = new ImageSearchEngine(props, repository);
        ModelFiles.ensureModel(CACHE_DIR, props.getModelUrl(), props.getModelSha256());
        ModelFiles.ensureModel(CACHE_DIR, "u2net.onnx", props.getBackgroundModelUrl(), props.getBackgroundModelSha256());
        assertTrue(restarted.index().load(ImageSearchEngineAccess.indexFile(restarted),
                ImageSearchEngineAccess.modelId(restarted)));
        FakeEncoder counting = new FakeEncoder();
        ImageSearchEngineAccess.useEncoder(restarted, counting);
        ImageSearchEngineAccess.refresh(restarted);

        // Bước 2
        assertEquals(downloads, hits(SIGLIP) + hits(U2NET), "Không tải lại mô hình");
        assertEquals(imagesBefore, restarted.index().size(), "Đọc đủ vector từ catalog-index.bin");
        assertEquals(0, counting.calls.get(), "Không tính lại vector ảnh nào");
        assertEquals(ImageSearchEngine.State.READY, restarted.state());
    }

    @Test
    @Order(3)
    @DisplayName("IT-IMG-04: Ảnh sản phẩm mới được đưa vào chỉ mục")
    void itImg04() throws Exception {
        ready();
        Path index = ImageSearchEngineAccess.indexFile(engine);
        Files.setLastModifiedTime(index, FileTime.fromMillis(0));
        int images = engine.index().size();
        int products = engine.index().productCount();

        // Bước 1: sản phẩm đang hiện (chưa có ảnh) được thêm ảnh
        int fresh = product(aoThun, "Áo thun mới về");
        variant(fresh, "M", "Đỏ", 180_000, 6);
        int model = nextModel++;
        productImage(fresh, imageUrl(model, DO, AO));
        // Bước 2
        ImageSearchEngineAccess.refresh(engine);
        assertEquals(images + 1, engine.index().size());
        assertEquals(products + 1, engine.index().productCount());
        assertTrue(Files.getLastModifiedTime(index).toMillis() > 0, "catalog-index.bin được ghi lại");
        assertTrue(new CatalogIndex().load(index, ImageSearchEngineAccess.modelId(engine)));

        // Bước 3
        JsonNode r = body(search(model, DO, AO));
        assertEquals(fresh, r.path("product").path("productId").asInt(), r.toString());
        assertTrue(r.path("product").path("score").asDouble() >= 0.85, r.toString());
    }

    @Test
    @Order(4)
    @DisplayName("IT-IMG-05: Sản phẩm bị ẩn không còn được trả về")
    void itImg05() throws Exception {
        ready();
        // Bước 1-2: ẩn rồi tìm ngay, chưa chạy refresh()
        db.update("UPDATE product SET status = 'INACTIVE' WHERE product_id = ?", productA);
        var r = search(models.get(productA), DEN, AO);
        assertEquals(200, r.getStatus());
        JsonNode b = body(r);
        assertFalse(ids(b).contains(productA), b.toString());
    }

    // ------------------------------------------------------------------ Tìm sản phẩm bằng ảnh

    @Test
    @Order(5)
    @DisplayName("IT-IMG-06: Chụp đúng sản phẩm shop bán: AVAILABLE kèm màu")
    void itImg06() throws Exception {
        ready();
        var r = search(models.get(productA), DEN, AO);
        assertEquals(200, r.getStatus());
        JsonNode b = body(r);
        assertEquals("AVAILABLE", b.path("status").asText(), b.toString());
        JsonNode product = b.path("product");
        assertEquals(productA, product.path("productId").asInt());
        Map<String, Integer> colors = new HashMap<>();
        for (JsonNode c : product.path("colors")) colors.put(c.path("color").asText(), c.path("stock").asInt());
        assertEquals(Map.of("Đen", 3, "Trắng", 5), colors, b.toString());
        assertTrue(b.path("suggestions").size() > 0);
        for (JsonNode s : b.path("suggestions"))
            assertEquals(rootAo, rootOf(s.path("productId").asInt()), "Gợi ý cùng danh mục gốc Áo: " + b);
    }

    @Test
    @Order(6)
    @DisplayName("IT-IMG-07: Ảnh loại hàng shop không bán: NOT_SOLD")
    void itImg07() throws Exception {
        ready();
        var r = search(200, DEN, MU);
        assertEquals(200, r.getStatus());
        JsonNode b = body(r);
        assertEquals("NOT_SOLD", b.path("status").asText(), b.toString());
        assertEquals("Hiện shop bán: Áo, Giày.", b.path("message").asText());
        assertEquals(0, b.path("suggestions").size());
    }

    @Test
    @Order(7)
    @DisplayName("IT-IMG-08: Ảnh không phải sản phẩm: NOT_PRODUCT")
    void itImg08() throws Exception {
        ready();
        var r = search(201, DEN, NOT_PRODUCT);
        assertEquals(200, r.getStatus());
        JsonNode b = body(r);
        assertEquals("NOT_PRODUCT", b.path("status").asText(), b.toString());
        assertEquals("Ảnh này không giống sản phẩm thời trang nào (giày, dép, túi, balo, quần áo...). "
                + "Bạn hãy chụp rõ món đồ cần tìm nhé.", b.path("message").asText());
    }

    @Test
    @Order(8)
    @DisplayName("IT-IMG-09: Cùng loại nhưng shop chưa có mẫu: NOT_FOUND kèm gợi ý cùng loại")
    void itImg09() throws Exception {
        ready();
        var r = search(202, XANH, GIAY);
        assertEquals(200, r.getStatus());
        JsonNode b = body(r);
        String status = b.path("status").asText();
        assertTrue(List.of("NOT_FOUND", "SIMILAR").contains(status), b.toString());
        if (status.equals("NOT_FOUND"))
            assertEquals("Shop chưa có mẫu này. Bạn có thể xem các sản phẩm khác bên dưới.", b.path("message").asText());
        assertTrue(b.path("suggestions").size() > 0, b.toString());
        for (Integer id : ids(b)) assertEquals(rootGiay, rootOf(id), "Mọi gợi ý thuộc danh mục Giày: " + b);
    }

    @Test
    @Order(9)
    @DisplayName("IT-IMG-10: Ảnh quá 8 MB bị từ chối")
    void itImg10() throws Exception {
        ready();
        error(search(new byte[9 * 1024 * 1024], "big.jpg"), 400, "IMAGE_TOO_LARGE",
                "Ảnh quá lớn, vui lòng chọn ảnh nhỏ hơn 8 MB.");
    }

    @Test
    @Order(10)
    @DisplayName("IT-IMG-11: File không phải ảnh")
    void itImg11() throws Exception {
        ready();
        byte[] pdf = "%PDF-1.4\n1 0 obj << /Type /Catalog >> endobj\n%%EOF".getBytes(StandardCharsets.US_ASCII);
        error(search(pdf, "scan.jpg"), 400, "IMAGE_INVALID",
                "Không đọc được ảnh. Vui lòng chụp lại hoặc chọn ảnh JPG / PNG.");
    }

    @Test
    @Order(11)
    @DisplayName("IT-IMG-12: Nhiều lượt tìm cùng lúc vượt giới hạn")
    void itImg12() throws Exception {
        ready();
        ExecutorService pool = Executors.newFixedThreadPool(5);
        try {
            List<Future<MockHttpServletResponse>> all = new ArrayList<>();
            for (int i = 0; i < 5; i++)
                all.add(pool.submit(() -> search(models.get(productA), DEN, AO + SLOW)));
            int ok = 0, busy = 0;
            for (Future<MockHttpServletResponse> f : all) {
                MockHttpServletResponse r = f.get(60, TimeUnit.SECONDS);
                if (r.getStatus() == 200) {
                    ok++;
                } else {
                    error(r, 429, "IMAGE_SEARCH_BUSY", "Hệ thống đang bận, vui lòng thử lại sau vài giây.");
                    busy++;
                }
            }
            assertTrue(ok >= 1, "Ít nhất 1 request HTTP 200");
            assertEquals(5, ok + busy);
            assertTrue(busy >= 1, "Request chờ quá 3 giây nhận HTTP 429");
        } finally {
            pool.shutdownNow();
        }
        // server vẫn chạy bình thường sau đó
        assertEquals(200, search(models.get(productA), DEN, AO).getStatus());
    }
}
