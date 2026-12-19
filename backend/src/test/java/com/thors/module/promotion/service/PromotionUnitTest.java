package com.thors.module.promotion.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.thors.common.ApiException;
import com.thors.module.account.entity.Account;
import com.thors.module.notification.service.NotificationPublisher;
import com.thors.module.promotion.dto.ProductDiscountReport;
import com.thors.module.promotion.dto.PromotionAdjustRequest;
import com.thors.module.promotion.dto.PromotionRequest;
import com.thors.module.promotion.dto.PromotionView;
import com.thors.module.promotion.dto.SalePrice;
import com.thors.module.promotion.dto.VoucherReport;
import com.thors.module.promotion.dto.VoucherView;
import com.thors.module.promotion.entity.Promotion;
import com.thors.module.promotion.entity.Promotion.Schedule;
import com.thors.module.promotion.repository.PromotionReportRepository;
import com.thors.module.promotion.repository.PromotionRepository;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.BiFunction;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Unit test cho chức năng "Khuyến mãi" (PromotionService, Promotion, PricingService, PromotionNotifier,
 * PromotionReportService), viết theo sheet "Promotion" của Report-5.1_Unit Test (UTC-PRM-001..086).
 * Mỗi test mang đúng mã Test Case ID trong sheet. Thời gian tính tương đối theo ShopTime.now() (giờ Việt Nam).
 */
@DisplayName("Khuyến mãi - Unit Test")
class PromotionUnitTest {

    static final String NOT_FOUND = "Không tìm thấy khuyến mãi.";
    static final String NAME_RULE = "Tên khuyến mãi không được để trống và tối đa 100 ký tự.";
    static final String PERCENT_RULE = "Phần trăm giảm tối đa 100% và tối đa 2 chữ số thập phân.";
    static final String FIXED_RULE = "Số tiền giảm cố định phải là số nguyên VNĐ, tối đa 9.999.999.999.";
    static final String FORM_RULE = "Form đã mở quá lâu hoặc giờ trên máy không đúng. Vui lòng tải lại trang rồi thử lại.";
    static final String PRODUCTS_RULE = "Danh sách sản phẩm không hợp lệ hoặc có sản phẩm không còn hoạt động.";
    static final String OVERLAP = "Có sản phẩm đang thuộc khuyến mãi “Sale tết” trong cùng thời gian.";
    static final String NOT_DELETABLE = "Chỉ xóa được khuyến mãi sắp diễn ra và chưa có đơn nào sử dụng.";

    static final Account OWNER = account(1, "OWNER");

    // Tài khoản mẫu theo vai trò
    static Account account(int id, String role) {
        return new Account(id, role, "User " + id, "$2a$10$hash", "user" + id + "@shop.com", null, null,
                "ACTIVE", LocalDateTime.of(2026, 12, 1, 8, 0), null, null, 0, null);
    }

    // Giờ hiện tại của cửa hàng
    static LocalDateTime now() {
        return ShopTime.now();
    }

    // Số tiền
    static BigDecimal vnd(long value) {
        return BigDecimal.valueOf(value);
    }

    // So sánh số tiền theo giá trị (bỏ qua số 0 sau dấu phẩy)
    static void money(long expected, BigDecimal actual) {
        assertNotNull(actual);
        assertEquals(0, vnd(expected).compareTo(actual), "expected " + expected + " but was " + actual);
    }

    // Kiểm tra lỗi ApiException: HTTP status, mã lỗi và câu thông báo
    static void api(int status, String code, String message, Executable call) {
        ApiException e = assertThrows(ApiException.class, call);
        assertEquals(status, e.status);
        assertEquals(code, e.code);
        assertEquals(message, e.getMessage());
    }

    // Khuyến mãi giảm giá sản phẩm
    static Promotion product(int id, String discountType, long value, List<Integer> productIds,
                             LocalDateTime start, LocalDateTime end, String status) {
        return new Promotion(id, Promotion.PRODUCT_DISCOUNT, "KM " + id, null, discountType, vnd(value),
                BigDecimal.ZERO, null, null, 0, productIds, start, end, status);
    }

    // Mã giảm giá online
    static Promotion voucher(int id, Integer usageLimit, int used, LocalDateTime start, LocalDateTime end,
                             String status) {
        return new Promotion(id, Promotion.ORDER_VOUCHER, "Mã " + id, null, "FIXED", vnd(50000), vnd(300000),
                null, usageLimit, used, List.of(), start, end, status);
    }

    // Mã giảm giá đang diễn ra, còn hạn tới now+1 ngày
    static Promotion runningVoucher(int id, Integer usageLimit, int used) {
        return voucher(id, usageLimit, used, now().minusDays(1), now().plusDays(1), Promotion.ACTIVE);
    }

    // Khuyến mãi tên "Sale tết" (dùng khi báo trùng)
    static Promotion saleTet() {
        return new Promotion(50, Promotion.PRODUCT_DISCOUNT, "Sale tết", null, "PERCENT", vnd(10), BigDecimal.ZERO,
                null, null, 0, List.of(1, 2, 3), now(), now().plusDays(5), Promotion.ACTIVE);
    }

    // Dữ liệu form tạo / sửa khuyến mãi, mặc định là Mẫu P của UTC-PRM-001
    static final class Req {
        String type = Promotion.PRODUCT_DISCOUNT;
        String name = "Sale hè";
        String description = "Giảm giá hè";
        String discountType = "PERCENT";
        BigDecimal discountValue = vnd(20);
        BigDecimal minOrderValue;
        BigDecimal maxDiscountAmount;
        LocalDateTime startDate = now().plusHours(1);
        LocalDateTime endDate = now().plusDays(2);
        Integer usageLimit;
        List<Integer> productIds = new ArrayList<>(List.of(1, 2));
        LocalDateTime openedAt = now().minusMinutes(1);

        // Mẫu V của UTC-PRM-002: mã giảm 50.000đ cho đơn từ 300.000đ, 100 lượt
        static Req voucher() {
            Req r = new Req();
            r.type = Promotion.ORDER_VOUCHER;
            r.name = "Voucher 50K";
            r.discountType = "FIXED";
            r.discountValue = vnd(50000);
            r.minOrderValue = vnd(300000);
            r.usageLimit = 100;
            r.productIds = null;
            return r;
        }

        // Mẫu UTC-PRM-003: mã giảm 10% tối đa 50.000đ cho đơn từ 200.000đ, 20 lượt
        static Req percentVoucher() {
            Req r = voucher();
            r.discountType = "PERCENT";
            r.discountValue = vnd(10);
            r.minOrderValue = vnd(200000);
            r.maxDiscountAmount = vnd(50000);
            r.usageLimit = 20;
            return r;
        }

        PromotionRequest build() {
            return new PromotionRequest(type, name, description, discountType, discountValue, minOrderValue,
                    maxDiscountAmount, startDate, endDate, usageLimit, productIds, openedAt);
        }
    }

    // ================================================================== PromotionService

    /** Phần dùng chung cho các test của PromotionService: repository và notifier giả lập. */
    abstract static class ServiceTests {
        PromotionRepository repository;
        PromotionNotifier notifier;
        PromotionService service;

        @BeforeEach
        void setUp() {
            repository = mock(PromotionRepository.class);
            notifier = mock(PromotionNotifier.class);
            service = new PromotionService(repository, notifier);
            // Sản phẩm gửi lên đều đang bán; save trả khuyến mãi id=7
            when(repository.countActiveProducts(anyList())).thenAnswer(i -> ((List<?>) i.getArgument(0)).size());
            when(repository.findOverlappingProductPromotion(anyInt(), anyList(), any(), any())).thenReturn(Optional.empty());
            when(repository.save(any(Promotion.class))).thenAnswer(i -> withId(i.getArgument(0), 7));
        }

        // Bản sao khuyến mãi với id do DB cấp
        static Promotion withId(Promotion p, int id) {
            return new Promotion(id, p.type(), p.name(), p.description(), p.discountType(), p.discountValue(),
                    p.minOrderValue(), p.maxDiscountAmount(), p.usageLimit(), p.usedCount(), p.productIds(),
                    p.startDate(), p.endDate(), p.status());
        }

        // Khuyến mãi đã được truyền vào repository.save
        Promotion saved() {
            ArgumentCaptor<Promotion> captor = ArgumentCaptor.forClass(Promotion.class);
            verify(repository).save(captor.capture());
            return captor.getValue();
        }

        // Cho findById / lockById trả khuyến mãi p
        void given(Promotion p) {
            when(repository.findById(p.promotionId())).thenReturn(Optional.of(p));
            when(repository.lockById(p.promotionId())).thenReturn(Optional.of(p));
        }

        // Báo có khuyến mãi "Sale tết" trùng sản phẩm và thời gian
        void overlapExists() {
            when(repository.findOverlappingProductPromotion(anyInt(), anyList(), any(), any()))
                    .thenReturn(Optional.of(saleTet()));
        }

        // Lỗi 400 khi tạo khuyến mãi và không lưu / không gửi thông báo
        void rejected(String code, String message, Req r) {
            api(400, code, message, () -> service.create(OWNER, r.build()));
            verify(repository, never()).save(any());
            verify(notifier, never()).created(anyInt(), any());
        }
    }

    @Nested
    @DisplayName("PromotionService.create(Account actor, PromotionRequest request)")
    class CreateTests extends ServiceTests {

        @Test
        @DisplayName("UTC-PRM-001: Tạo giảm giá sản phẩm hợp lệ, kiểm tra trùng rồi lưu và báo khách")
        void prm001() {
            Req r = new Req();

            service.create(OWNER, r.build());

            InOrder order = inOrder(repository);
            order.verify(repository).lockForWrite();
            order.verify(repository).findOverlappingProductPromotion(0, List.of(1, 2), r.startDate, r.endDate);
            Promotion p = saved();
            assertEquals(Promotion.PRODUCT_DISCOUNT, p.type());
            assertEquals(Promotion.SCOPE_PRODUCT, p.applyScope());
            assertEquals(Promotion.ACTIVE, p.status());
            assertEquals(1, ReflectionTestUtils.getField(p, "createdBy"));
            assertEquals(List.of(1, 2), p.productIds());
            money(0, p.minOrderValue());
            assertNull(p.maxDiscountAmount());
            assertNull(p.usageLimit());
            verify(notifier).created(eq(7), any(Promotion.class));
        }

        @Test
        @DisplayName("UTC-PRM-002: Tạo mã giảm giá online hợp lệ, không kiểm tra trùng và sản phẩm")
        void prm002() {
            service.create(OWNER, Req.voucher().build());

            Promotion p = saved();
            assertEquals(Promotion.ORDER_VOUCHER, p.type());
            assertEquals(List.of(), p.productIds());
            assertEquals(100, p.usageLimit());
            money(300000, p.minOrderValue());
            verify(repository, never()).lockForWrite();
            verify(repository, never()).findOverlappingProductPromotion(anyInt(), anyList(), any(), any());
            verify(repository, never()).countActiveProducts(anyList());
            verify(notifier).created(eq(7), any(Promotion.class));
        }

        @Test
        @DisplayName("UTC-PRM-003: Mã giảm theo % giữ mức giảm tối đa")
        void prm003() {
            service.create(OWNER, Req.percentVoucher().build());

            Promotion p = saved();
            money(50000, p.maxDiscountAmount());
            money(200000, p.minOrderValue());
            assertEquals(20, p.usageLimit());
        }

        @Test
        @DisplayName("UTC-PRM-004: Chuẩn hóa dữ liệu và bỏ trường của mã giảm giá khi tạo giảm giá sản phẩm")
        void prm004() {
            Req r = new Req();
            r.type = " product_discount ";
            r.name = "  Sale hè  ";
            r.description = "   ";
            r.minOrderValue = vnd(500000);
            r.maxDiscountAmount = vnd(10000);
            r.usageLimit = 9;

            service.create(OWNER, r.build());

            Promotion p = saved();
            assertEquals(Promotion.PRODUCT_DISCOUNT, p.type());
            assertEquals("Sale hè", p.name());
            assertNull(p.description());
            money(0, p.minOrderValue());
            assertNull(p.maxDiscountAmount());
            assertNull(p.usageLimit());
        }

        @Test
        @DisplayName("UTC-PRM-005: Không gửi openedAt, bắt đầu ngay (now-10 phút) vẫn hợp lệ")
        void prm005() {
            Req r = new Req();
            r.openedAt = null;
            r.startDate = now().minusMinutes(10);

            service.create(OWNER, r.build());

            Promotion p = saved();
            assertEquals(r.startDate, p.startDate());
            assertEquals(r.endDate, p.endDate());
        }

        @Test
        @DisplayName("UTC-PRM-006: Loại khuyến mãi không hợp lệ")
        void prm006() {
            Req r = new Req();
            r.type = "GIFT";
            rejected("PROMOTION_KIND_INVALID", "Loại khuyến mãi không hợp lệ.", r);
        }

        @Test
        @DisplayName("UTC-PRM-007: Tên chỉ có khoảng trắng")
        void prm007() {
            Req r = new Req();
            r.name = "   ";
            rejected("PROMOTION_NAME_INVALID", NAME_RULE, r);
        }

        @Test
        @DisplayName("UTC-PRM-008: Tên đúng 100 ký tự được lưu")
        void prm008() {
            Req r = new Req();
            r.name = "A".repeat(100);

            service.create(OWNER, r.build());

            assertEquals(100, saved().name().length());
        }

        @Test
        @DisplayName("UTC-PRM-009: Tên 101 ký tự")
        void prm009() {
            Req r = new Req();
            r.name = "A".repeat(101);
            rejected("PROMOTION_NAME_INVALID", NAME_RULE, r);
        }

        @Test
        @DisplayName("UTC-PRM-010: Mô tả 256 ký tự")
        void prm010() {
            Req r = new Req();
            r.description = "M".repeat(256);
            rejected("PROMOTION_DESCRIPTION_INVALID", "Mô tả tối đa 255 ký tự.", r);
        }

        @Test
        @DisplayName("UTC-PRM-011: Kiểu giảm giá không phải PERCENT / FIXED")
        void prm011() {
            Req r = new Req();
            r.discountType = "AMOUNT";
            rejected("PROMOTION_TYPE_INVALID", "Loại giảm giá không hợp lệ.", r);
        }

        @Test
        @DisplayName("UTC-PRM-012: Mức giảm bằng 0")
        void prm012() {
            Req r = new Req();
            r.discountValue = BigDecimal.ZERO;
            rejected("PROMOTION_VALUE_INVALID", "Giá trị giảm giá phải lớn hơn 0.", r);
        }

        @Test
        @DisplayName("UTC-PRM-013: Giảm đúng 100% được lưu")
        void prm013() {
            Req r = new Req();
            r.discountValue = vnd(100);

            service.create(OWNER, r.build());

            money(100, saved().discountValue());
        }

        @Test
        @DisplayName("UTC-PRM-014: Giảm 100.01%")
        void prm014() {
            Req r = new Req();
            r.discountValue = new BigDecimal("100.01");
            rejected("PROMOTION_PERCENT_INVALID", PERCENT_RULE, r);
        }

        @Test
        @DisplayName("UTC-PRM-015: Phần trăm có 3 chữ số thập phân (12.345)")
        void prm015() {
            Req r = new Req();
            r.discountValue = new BigDecimal("12.345");
            rejected("PROMOTION_PERCENT_INVALID", PERCENT_RULE, r);
        }

        @Test
        @DisplayName("UTC-PRM-016: Số tiền giảm cố định có phần lẻ (1000.5)")
        void prm016() {
            Req r = new Req();
            r.discountType = "FIXED";
            r.discountValue = new BigDecimal("1000.5");
            rejected("PROMOTION_FIXED_INVALID", FIXED_RULE, r);
        }

        @Test
        @DisplayName("UTC-PRM-017: Số tiền giảm cố định 10.000.000.000")
        void prm017() {
            Req r = new Req();
            r.discountType = "FIXED";
            r.discountValue = vnd(10_000_000_000L);
            rejected("PROMOTION_FIXED_INVALID", FIXED_RULE, r);
        }

        @Test
        @DisplayName("UTC-PRM-018: Mã giảm giá thiếu giá trị đơn tối thiểu")
        void prm018() {
            Req r = Req.voucher();
            r.minOrderValue = null;
            rejected("PROMOTION_MINIMUM_INVALID", "Giá trị đơn tối thiểu phải là số nguyên VNĐ từ 1 đến 9.999.999.999.", r);
        }

        @Test
        @DisplayName("UTC-PRM-019: Giảm 300.000đ cho đơn từ 300.000đ (bằng đơn tối thiểu)")
        void prm019() {
            Req r = Req.voucher();
            r.discountValue = vnd(300000);
            r.minOrderValue = vnd(300000);
            rejected("PROMOTION_VALUE_INVALID", "Số tiền giảm phải nhỏ hơn giá trị đơn tối thiểu.", r);
        }

        @Test
        @DisplayName("UTC-PRM-020: Giảm 299.999đ cho đơn từ 300.000đ được lưu")
        void prm020() {
            Req r = Req.voucher();
            r.discountValue = vnd(299999);
            r.minOrderValue = vnd(300000);

            service.create(OWNER, r.build());

            money(299999, saved().discountValue());
        }

        @Test
        @DisplayName("UTC-PRM-021: Mức giảm tối đa bằng 0")
        void prm021() {
            Req r = Req.percentVoucher();
            r.maxDiscountAmount = BigDecimal.ZERO;
            rejected("PROMOTION_MAX_DISCOUNT_INVALID", "Mức giảm tối đa phải là số nguyên VNĐ từ 1 đến 9.999.999.999.", r);
        }

        @Test
        @DisplayName("UTC-PRM-022: Giới hạn 0 lượt dùng")
        void prm022() {
            Req r = Req.voucher();
            r.usageLimit = 0;
            rejected("PROMOTION_USAGE_LIMIT_INVALID", "Vui lòng nhập giới hạn lượt dùng từ 1 trở lên.", r);
        }

        @Test
        @DisplayName("UTC-PRM-023: Giới hạn 1 lượt dùng được lưu")
        void prm023() {
            Req r = Req.voucher();
            r.usageLimit = 1;

            service.create(OWNER, r.build());

            assertEquals(1, saved().usageLimit());
        }

        @Test
        @DisplayName("UTC-PRM-024: Giờ mở form nhanh hơn giờ cửa hàng 6 phút")
        void prm024() {
            Req r = new Req();
            r.openedAt = now().plusMinutes(6);
            rejected("PROMOTION_FORM_EXPIRED", FORM_RULE, r);
        }

        @Test
        @DisplayName("UTC-PRM-025: Form mở quá 1 ngày")
        void prm025() {
            Req r = new Req();
            r.openedAt = now().minusDays(1).minusMinutes(1);
            rejected("PROMOTION_FORM_EXPIRED", FORM_RULE, r);
        }

        @Test
        @DisplayName("UTC-PRM-026: Thiếu thời gian bắt đầu")
        void prm026() {
            Req r = new Req();
            r.startDate = null;
            rejected("PROMOTION_DATES_INVALID", "Vui lòng chọn thời gian bắt đầu và kết thúc.", r);
        }

        @Test
        @DisplayName("UTC-PRM-027: Bắt đầu trước lúc mở form 1 phút")
        void prm027() {
            Req r = new Req();
            r.startDate = r.openedAt.minusMinutes(1);
            rejected("PROMOTION_START_BEFORE_OPEN", "Bạn không thể đặt thời gian bắt đầu trước thời gian tạo mã.", r);
        }

        @Test
        @DisplayName("UTC-PRM-028: Kết thúc bằng thời gian bắt đầu")
        void prm028() {
            Req r = new Req();
            r.endDate = r.startDate;
            rejected("PROMOTION_DATES_INVALID", "Thời gian kết thúc phải sau thời gian bắt đầu.", r);
        }

        @Test
        @DisplayName("UTC-PRM-029: Thời gian kết thúc đã qua")
        void prm029() {
            Req r = new Req();
            r.openedAt = now().minusHours(20);
            r.startDate = now().minusHours(19);
            r.endDate = now().minusMinutes(1);
            rejected("PROMOTION_DATES_INVALID", "Thời gian kết thúc đã qua, vui lòng chọn lại.", r);
        }

        @Test
        @DisplayName("UTC-PRM-030: Không chọn sản phẩm")
        void prm030() {
            Req r = new Req();
            r.productIds = List.of();
            rejected("PROMOTION_PRODUCTS_REQUIRED", "Vui lòng chọn ít nhất một sản phẩm áp dụng.", r);
        }

        @Test
        @DisplayName("UTC-PRM-031: Danh sách sản phẩm bị trùng")
        void prm031() {
            Req r = new Req();
            r.productIds = List.of(1, 1);
            rejected("PROMOTION_PRODUCTS_INVALID", PRODUCTS_RULE, r);
        }

        @Test
        @DisplayName("UTC-PRM-032: Có sản phẩm đã ngừng bán")
        void prm032() {
            when(repository.countActiveProducts(List.of(1, 2))).thenReturn(1);
            rejected("PROMOTION_PRODUCTS_INVALID", PRODUCTS_RULE, new Req());
        }

        @Test
        @DisplayName("UTC-PRM-033: Sản phẩm đang thuộc khuyến mãi khác cùng thời gian")
        void prm033() {
            overlapExists();
            rejected("PROMOTION_PRODUCT_OVERLAP", OVERLAP, new Req());
        }
    }

    @Nested
    @DisplayName("PromotionService.update(int id, PromotionRequest request)")
    class UpdateTests extends ServiceTests {
        Promotion existing;

        @BeforeEach
        void upcoming() {
            existing = product(5, "PERCENT", 20, List.of(1, 2), now().plusDays(1), now().plusDays(3), Promotion.ACTIVE);
            given(existing);
        }

        // Request P2: đổi tên, giảm 30%, sản phẩm [3], thời gian mới
        Req p2() {
            Req r = new Req();
            r.name = "Sale hè mới";
            r.discountValue = vnd(30);
            r.productIds = List.of(3);
            r.startDate = now().plusDays(2);
            r.endDate = now().plusDays(4);
            return r;
        }

        @Test
        @DisplayName("UTC-PRM-034: Khuyến mãi không tồn tại")
        void prm034() {
            api(404, "PROMOTION_NOT_FOUND", NOT_FOUND, () -> service.update(99, p2().build()));
            verify(repository, never()).findOverlappingProductPromotion(anyInt(), any(), any(), any());
        }

        @Test
        @DisplayName("UTC-PRM-035: Sửa khuyến mãi sản phẩm sắp diễn ra")
        void prm035() {
            Req r = p2();

            service.update(5, r.build());

            verify(repository).findOverlappingProductPromotion(5, List.of(3), r.startDate, r.endDate);
            assertEquals("Sale hè mới", existing.name());
            money(30, existing.discountValue());
            assertEquals(List.of(3), existing.productIds());
            assertEquals(r.startDate, existing.startDate());
            assertEquals(r.endDate, existing.endDate());
            assertEquals(Promotion.ACTIVE, existing.status());
        }

        @Test
        @DisplayName("UTC-PRM-036: Sửa mã giảm giá sắp diễn ra, không kiểm tra trùng")
        void prm036() {
            Promotion code = voucher(6, 100, 0, now().plusDays(1), now().plusDays(3), Promotion.ACTIVE);
            given(code);
            Req r = Req.voucher();
            r.discountValue = vnd(70000);
            r.minOrderValue = vnd(400000);
            r.usageLimit = 200;

            service.update(6, r.build());

            money(70000, code.discountValue());
            money(400000, code.minOrderValue());
            assertEquals(200, code.usageLimit());
            verify(repository, never()).findOverlappingProductPromotion(anyInt(), anyList(), any(), any());
        }

        @Test
        @DisplayName("UTC-PRM-037: Khuyến mãi đã bắt đầu thì không sửa được")
        void prm037() {
            existing = product(5, "PERCENT", 20, List.of(1, 2), now().minusHours(1), now().plusDays(1), Promotion.ACTIVE);
            given(existing);

            api(400, "PROMOTION_STARTED", "Khuyến mãi đã bắt đầu nên không thể chỉnh sửa.",
                    () -> service.update(5, p2().build()));
            assertEquals("KM 5", existing.name());
            verify(repository, never()).countActiveProducts(anyList());
        }

        @Test
        @DisplayName("UTC-PRM-038: Không đổi được loại khuyến mãi")
        void prm038() {
            api(400, "PROMOTION_TYPE_LOCKED", "Không thể đổi loại khuyến mãi.",
                    () -> service.update(5, Req.voucher().build()));
            assertEquals("KM 5", existing.name());
        }

        @Test
        @DisplayName("UTC-PRM-039: Sản phẩm mới trùng khuyến mãi khác")
        void prm039() {
            overlapExists();

            api(400, "PROMOTION_PRODUCT_OVERLAP", OVERLAP, () -> service.update(5, p2().build()));
            assertEquals("KM 5", existing.name());
            assertEquals(List.of(1, 2), existing.productIds());
        }
    }

    @Nested
    @DisplayName("PromotionService.adjust(int id, PromotionAdjustRequest request)")
    class AdjustTests extends ServiceTests {
        Promotion code;

        @BeforeEach
        void running() {
            code = runningVoucher(8, 10, 5);
            given(code);
            when(repository.countUsage(8)).thenReturn(5);
        }

        // Khuyến mãi sản phẩm id=9 đang diễn ra
        Promotion runningProduct(String status) {
            Promotion p = product(9, "PERCENT", 10, List.of(1, 2), now().minusDays(1), now().plusDays(1), status);
            given(p);
            return p;
        }

        @Test
        @DisplayName("UTC-PRM-040: Khuyến mãi không tồn tại")
        void prm040() {
            api(404, "PROMOTION_NOT_FOUND", NOT_FOUND,
                    () -> service.adjust(99, new PromotionAdjustRequest(now().plusDays(3), 20)));
            verify(repository, never()).lockById(anyInt());
        }

        @Test
        @DisplayName("UTC-PRM-041: Gia hạn và tăng lượt dùng mã đang chạy")
        void prm041() {
            LocalDateTime end = now().plusDays(3);

            service.adjust(8, new PromotionAdjustRequest(end, 20));

            assertEquals(end, code.endDate());
            assertEquals(20, code.usageLimit());
            verify(repository, never()).lockForWrite();
        }

        @Test
        @DisplayName("UTC-PRM-042: Thời gian kết thúc mới sớm hơn cũ 1 phút")
        void prm042() {
            LocalDateTime oldEnd = code.endDate();

            api(400, "PROMOTION_END_INVALID", "Chỉ được gia hạn, thời gian kết thúc mới phải sau thời gian cũ.",
                    () -> service.adjust(8, new PromotionAdjustRequest(oldEnd.minusMinutes(1), null)));
            assertEquals(oldEnd, code.endDate());
        }

        @Test
        @DisplayName("UTC-PRM-043: Lượt dùng mới bằng số lượt đã dùng")
        void prm043() {
            LocalDateTime end = code.endDate();

            service.adjust(8, new PromotionAdjustRequest(null, 5));

            assertEquals(5, code.usageLimit());
            assertEquals(end, code.endDate());
        }

        @Test
        @DisplayName("UTC-PRM-044: Lượt dùng mới ít hơn số lượt đã dùng")
        void prm044() {
            api(400, "PROMOTION_USAGE_LIMIT_INVALID",
                    "Giới hạn lượt dùng phải từ 1 trở lên và không nhỏ hơn số lượt đã dùng (5).",
                    () -> service.adjust(8, new PromotionAdjustRequest(null, 4)));
            assertEquals(10, code.usageLimit());
        }

        @Test
        @DisplayName("UTC-PRM-045: Gia hạn khuyến mãi sản phẩm: khóa bảng rồi kiểm tra trùng")
        void prm045() {
            Promotion p = runningProduct(Promotion.ACTIVE);
            LocalDateTime end = now().plusDays(5);

            service.adjust(9, new PromotionAdjustRequest(end, null));

            InOrder order = inOrder(repository);
            order.verify(repository, calls(1)).lockForWrite();
            order.verify(repository).lockById(9);
            verify(repository).findOverlappingProductPromotion(9, List.of(1, 2), p.startDate(), end);
            assertEquals(end, p.endDate());
        }

        @Test
        @DisplayName("UTC-PRM-046: Khuyến mãi sản phẩm bỏ qua giới hạn lượt dùng")
        void prm046() {
            Promotion p = runningProduct(Promotion.ACTIVE);
            LocalDateTime end = p.endDate();

            service.adjust(9, new PromotionAdjustRequest(null, 50));

            assertNull(p.usageLimit());
            assertEquals(end, p.endDate());
            verify(repository, never()).countUsage(anyInt());
            verify(repository, never()).findOverlappingProductPromotion(anyInt(), anyList(), any(), any());
        }

        @Test
        @DisplayName("UTC-PRM-047: Gia hạn bị trùng khuyến mãi khác")
        void prm047() {
            Promotion p = runningProduct(Promotion.ACTIVE);
            LocalDateTime oldEnd = p.endDate();
            overlapExists();

            api(400, "PROMOTION_PRODUCT_OVERLAP", OVERLAP,
                    () -> service.adjust(9, new PromotionAdjustRequest(now().plusDays(5), null)));
            assertEquals(oldEnd, p.endDate());
        }

        @Test
        @DisplayName("UTC-PRM-048: Mã giảm giá chưa diễn ra")
        void prm048() {
            Promotion upcoming = voucher(8, 10, 0, now().plusHours(1), now().plusDays(1), Promotion.ACTIVE);
            LocalDateTime end = upcoming.endDate();
            given(upcoming);

            api(400, "PROMOTION_NOT_RUNNING", "Chỉ sửa được thời gian và lượt dùng khi khuyến mãi đang diễn ra.",
                    () -> service.adjust(8, new PromotionAdjustRequest(now().plusDays(3), null)));
            assertEquals(end, upcoming.endDate());
        }
    }

    @Nested
    @DisplayName("PromotionService.changeStatus(int id, String status)")
    class ChangeStatusTests extends ServiceTests {

        // Khuyến mãi sản phẩm id=5 sắp diễn ra
        Promotion upcoming(String status) {
            Promotion p = product(5, "PERCENT", 10, List.of(1, 2), now().plusDays(1), now().plusDays(3), status);
            given(p);
            return p;
        }

        @Test
        @DisplayName("UTC-PRM-049: Trạng thái không phải ACTIVE / INACTIVE")
        void prm049() {
            api(400, "PROMOTION_STATUS_INVALID", "Trạng thái chỉ được là ACTIVE hoặc INACTIVE.",
                    () -> service.changeStatus(5, "PAUSED"));
            verify(repository, never()).findById(anyInt());
        }

        @Test
        @DisplayName("UTC-PRM-050: Tắt khuyến mãi sắp diễn ra (chuẩn hóa ' inactive ')")
        void prm050() {
            Promotion p = upcoming(Promotion.ACTIVE);

            service.changeStatus(5, " inactive ");

            assertEquals(Promotion.INACTIVE, p.status());
        }

        @Test
        @DisplayName("UTC-PRM-051: Bật lại khuyến mãi sản phẩm, có kiểm tra trùng")
        void prm051() {
            Promotion p = upcoming(Promotion.INACTIVE);

            service.changeStatus(5, "ACTIVE");

            verify(repository).findOverlappingProductPromotion(5, List.of(1, 2), p.startDate(), p.endDate());
            assertEquals(Promotion.ACTIVE, p.status());
        }

        @Test
        @DisplayName("UTC-PRM-052: Bật lại bị trùng khuyến mãi khác")
        void prm052() {
            Promotion p = upcoming(Promotion.INACTIVE);
            overlapExists();

            api(400, "PROMOTION_PRODUCT_OVERLAP", OVERLAP, () -> service.changeStatus(5, "ACTIVE"));
            assertEquals(Promotion.INACTIVE, p.status());
        }

        @Test
        @DisplayName("UTC-PRM-053: Không tắt được khuyến mãi đang diễn ra")
        void prm053() {
            Promotion code = runningVoucher(8, 10, 0);
            given(code);

            api(400, "PROMOTION_RUNNING", "Khuyến mãi đang diễn ra nên không thể tắt. Hãy dùng Kết thúc sớm.",
                    () -> service.changeStatus(8, "INACTIVE"));
            assertEquals(Promotion.ACTIVE, code.status());
        }

        @Test
        @DisplayName("UTC-PRM-054: Khuyến mãi đã kết thúc")
        void prm054() {
            Promotion ended = product(4, "PERCENT", 10, List.of(1), now().minusDays(3), now().minusDays(1), Promotion.INACTIVE);
            given(ended);

            api(400, "PROMOTION_ENDED", "Khuyến mãi đã kết thúc nên không thể bật hoặc tắt.",
                    () -> service.changeStatus(4, "ACTIVE"));
            assertEquals(Promotion.INACTIVE, ended.status());
        }
    }

    @Nested
    @DisplayName("PromotionService.endEarly(int id)")
    class EndEarlyTests extends ServiceTests {

        @Test
        @DisplayName("UTC-PRM-055: Khuyến mãi không tồn tại")
        void prm055() {
            api(404, "PROMOTION_NOT_FOUND", NOT_FOUND, () -> service.endEarly(99));
        }

        @Test
        @DisplayName("UTC-PRM-056: Kết thúc sớm khuyến mãi đang diễn ra")
        void prm056() {
            Promotion code = runningVoucher(8, 10, 0);
            given(code);
            LocalDateTime before = now().truncatedTo(ChronoUnit.SECONDS);

            service.endEarly(8);

            LocalDateTime after = now();
            assertFalse(code.endDate().isBefore(before));
            assertFalse(code.endDate().isAfter(after));
            assertEquals(0, code.endDate().getNano());
            assertEquals(Schedule.ENDED, code.schedule(now()));
        }

        @Test
        @DisplayName("UTC-PRM-057: Khuyến mãi chưa diễn ra")
        void prm057() {
            given(product(5, "PERCENT", 10, List.of(1), now().plusDays(1), now().plusDays(3), Promotion.ACTIVE));

            api(400, "PROMOTION_NOT_RUNNING", "Chỉ kết thúc sớm được khuyến mãi đang diễn ra.",
                    () -> service.endEarly(5));
        }
    }

    @Nested
    @DisplayName("PromotionService.delete(int id)")
    class DeleteTests extends ServiceTests {

        // Khuyến mãi id=5 sắp diễn ra
        Promotion upcoming() {
            Promotion p = product(5, "PERCENT", 10, List.of(1), now().plusDays(1), now().plusDays(3), Promotion.ACTIVE);
            given(p);
            return p;
        }

        @Test
        @DisplayName("UTC-PRM-058: Khuyến mãi không tồn tại")
        void prm058() {
            api(404, "PROMOTION_NOT_FOUND", NOT_FOUND, () -> service.delete(99));
            verify(repository, never()).delete(any());
        }

        @Test
        @DisplayName("UTC-PRM-059: Xóa khuyến mãi sắp diễn ra, chưa có đơn")
        void prm059() {
            Promotion p = upcoming();
            when(repository.hasOrders(5)).thenReturn(false);

            service.delete(5);

            verify(repository).delete(p);
        }

        @Test
        @DisplayName("UTC-PRM-060: Khuyến mãi đã có đơn dùng")
        void prm060() {
            upcoming();
            when(repository.hasOrders(5)).thenReturn(true);

            api(400, "PROMOTION_NOT_DELETABLE", NOT_DELETABLE, () -> service.delete(5));
            verify(repository, never()).delete(any());
        }

        @Test
        @DisplayName("UTC-PRM-061: Khuyến mãi đang diễn ra")
        void prm061() {
            given(runningVoucher(8, 10, 0));

            api(400, "PROMOTION_NOT_DELETABLE", NOT_DELETABLE, () -> service.delete(8));
            verify(repository, never()).hasOrders(anyInt());
            verify(repository, never()).delete(any());
        }
    }

    @Nested
    @DisplayName("PromotionService.list(Account actor)")
    class ListTests extends ServiceTests {

        @Test
        @DisplayName("UTC-PRM-062: Owner thấy tất cả, kèm trạng thái và thao tác được phép")
        void prm062() {
            when(repository.findAllByOrderByPromotionIdDesc()).thenReturn(List.of(
                    runningVoucher(3, 10, 0),
                    product(2, "PERCENT", 10, List.of(1), now().plusDays(1), now().plusDays(3), Promotion.ACTIVE),
                    product(1, "PERCENT", 10, List.of(1), now().minusDays(3), now().minusDays(1), Promotion.ACTIVE)));

            List<PromotionView> views = service.list(OWNER);

            assertEquals(List.of(3, 2, 1), views.stream().map(PromotionView::promotionId).toList());
            PromotionView ongoing = views.get(0);
            assertEquals("ONGOING", ongoing.schedule());
            assertTrue(ongoing.canAdjust() && ongoing.canEndEarly());
            assertFalse(ongoing.canEdit() || ongoing.canDisable() || ongoing.canDelete() || ongoing.canEnable());
            PromotionView upcoming = views.get(1);
            assertEquals("UPCOMING", upcoming.schedule());
            assertTrue(upcoming.canEdit() && upcoming.canDisable() && upcoming.canDelete());
            assertFalse(upcoming.canAdjust() || upcoming.canEndEarly() || upcoming.canEnable());
            PromotionView ended = views.get(2);
            assertEquals("ENDED", ended.schedule());
            assertFalse(ended.canEdit() || ended.canAdjust() || ended.canEnable() || ended.canDisable()
                    || ended.canEndEarly() || ended.canDelete());
            verify(repository, never()).findAvailableVouchers(any());
        }

        @Test
        @DisplayName("UTC-PRM-063: Khách chỉ thấy mã còn lượt và chưa dùng")
        void prm063() {
            when(repository.findAvailableVouchers(any())).thenReturn(List.of(
                    runningVoucher(3, 10, 2), runningVoucher(4, 5, 5), runningVoucher(5, null, 0)));
            when(repository.findUsedPromotionIds(20)).thenReturn(List.of(5));

            List<PromotionView> views = service.list(account(20, "CUSTOMER"));

            assertEquals(List.of(3), views.stream().map(PromotionView::promotionId).toList());
            verify(repository, never()).findAllByOrderByPromotionIdDesc();
        }
    }

    @Nested
    @DisplayName("PromotionService.getVouchers(Integer customerId)")
    class GetVouchersTests extends ServiceTests {

        @Test
        @DisplayName("UTC-PRM-064: Mã còn lượt, bỏ mã khách đã dùng")
        void prm064() {
            when(repository.findAvailableVouchers(any())).thenReturn(List.of(runningVoucher(3, 10, 3), runningVoucher(4, 10, 1)));
            when(repository.findUsedPromotionIds(20)).thenReturn(List.of(4));

            List<VoucherView> vouchers = service.getVouchers(20);

            assertEquals(1, vouchers.size());
            assertEquals(3, vouchers.get(0).promotionId());
            assertEquals(7, vouchers.get(0).remaining());
        }

        @Test
        @DisplayName("UTC-PRM-065: Khách chưa đăng nhập thấy mọi mã còn lượt")
        void prm065() {
            when(repository.findAvailableVouchers(any())).thenReturn(List.of(runningVoucher(3, 10, 0), runningVoucher(4, 10, 0)));

            List<VoucherView> vouchers = service.getVouchers(null);

            assertEquals(List.of(3, 4), vouchers.stream().map(VoucherView::promotionId).toList());
            verify(repository, never()).findUsedPromotionIds(anyInt());
        }
    }

    @Nested
    @DisplayName("PromotionService.detail(int id)")
    class DetailTests extends ServiceTests {

        @Test
        @DisplayName("UTC-PRM-066: Chi tiết khuyến mãi")
        void prm066() {
            given(new Promotion(2, Promotion.PRODUCT_DISCOUNT, "Sale hè", null, "PERCENT", vnd(20), BigDecimal.ZERO,
                    null, null, 0, List.of(1, 2), now().plusDays(1), now().plusDays(3), Promotion.ACTIVE));

            PromotionView view = service.detail(2);

            assertEquals(2, view.promotionId());
            assertEquals(Promotion.PRODUCT_DISCOUNT, view.type());
            assertEquals("Sale hè", view.name());
            assertEquals(List.of(1, 2), view.productIds());
            assertEquals("UPCOMING", view.schedule());
        }

        @Test
        @DisplayName("UTC-PRM-067: Khuyến mãi không tồn tại")
        void prm067() {
            api(404, "PROMOTION_NOT_FOUND", NOT_FOUND, () -> service.detail(99));
        }
    }

    // ================================================================== Promotion (entity)

    @Nested
    @DisplayName("Promotion.schedule(LocalDateTime now) / discountOf(BigDecimal amount)")
    class PromotionEntityTests {
        final LocalDateTime start = LocalDateTime.of(2026, 12, 14, 8, 0);
        final LocalDateTime end = LocalDateTime.of(2026, 12, 15, 8, 0);

        // Khuyến mãi có kiểu giảm, mức giảm và mức giảm tối đa
        Promotion discount(String type, String value, Long max) {
            return new Promotion(1, Promotion.ORDER_VOUCHER, "KM", null, type, new BigDecimal(value), vnd(1),
                    max == null ? null : vnd(max), 10, 0, List.of(), start, end, Promotion.ACTIVE);
        }

        @Test
        @DisplayName("UTC-PRM-068: Đúng lúc bắt đầu là đang diễn ra")
        void prm068() {
            assertEquals(Schedule.ONGOING, discount("PERCENT", "10", null).schedule(start));
        }

        @Test
        @DisplayName("UTC-PRM-069: Đúng lúc kết thúc là đã kết thúc")
        void prm069() {
            assertEquals(Schedule.ENDED, discount("PERCENT", "10", null).schedule(end));
        }

        @Test
        @DisplayName("UTC-PRM-070: Giảm 10% bị chặn ở mức tối đa 50.000đ")
        void prm070() {
            money(50000, discount("PERCENT", "10", 50000L).discountOf(vnd(1_000_000)));
        }

        @Test
        @DisplayName("UTC-PRM-071: Giảm 15% của 99.999đ làm tròn thành 15.000đ")
        void prm071() {
            money(15000, discount("PERCENT", "15", null).discountOf(vnd(99999)));
        }

        @Test
        @DisplayName("UTC-PRM-072: Giảm cố định không vượt giá gốc")
        void prm072() {
            money(30000, discount("FIXED", "50000", null).discountOf(vnd(30000)));
        }
    }

    // ================================================================== PricingService

    @Nested
    @DisplayName("PricingService.quote(int productId, BigDecimal price) / quoter()")
    class PricingTests {
        PromotionRepository repository;
        PricingService pricing;

        @BeforeEach
        void setUp() {
            repository = mock(PromotionRepository.class);
            pricing = new PricingService(repository);
        }

        // So sánh kết quả giá
        void price(long original, long price, Integer promotionId, SalePrice actual) {
            money(original, actual.originalPrice());
            money(price, actual.price());
            assertEquals(promotionId, actual.promotionId());
        }

        @Test
        @DisplayName("UTC-PRM-073: Sản phẩm có khuyến mãi 20% đang chạy")
        void prm073() {
            when(repository.findRunningProductPromotion(eq(1), any()))
                    .thenReturn(Optional.of(product(7, "PERCENT", 20, List.of(1), now().minusDays(1), now().plusDays(1), Promotion.ACTIVE)));

            price(200000, 160000, 7, pricing.quote(1, vnd(200000)));
        }

        @Test
        @DisplayName("UTC-PRM-074: Sản phẩm không có khuyến mãi")
        void prm074() {
            when(repository.findRunningProductPromotion(eq(1), any())).thenReturn(Optional.empty());

            price(200000, 200000, null, pricing.quote(1, vnd(200000)));
        }

        @Test
        @DisplayName("UTC-PRM-075: Tính giá nhiều sản phẩm, chỉ đọc khuyến mãi đang chạy 1 lần")
        void prm075() {
            when(repository.findRunningProductPromotions(any())).thenReturn(List.of(
                    product(9, "PERCENT", 10, List.of(1, 2), now().minusDays(1), now().plusDays(1), Promotion.ACTIVE),
                    product(8, "FIXED", 20000, List.of(2, 3), now().minusDays(1), now().plusDays(1), Promotion.ACTIVE)));

            BiFunction<Integer, BigDecimal, SalePrice> quoter = pricing.quoter();

            price(100000, 90000, 9, quoter.apply(1, vnd(100000)));
            price(100000, 90000, 9, quoter.apply(2, vnd(100000)));
            price(100000, 80000, 8, quoter.apply(3, vnd(100000)));
            price(100000, 100000, null, quoter.apply(4, vnd(100000)));
            verify(repository, times(1)).findRunningProductPromotions(any());
        }
    }

    // ================================================================== PromotionNotifier

    @Nested
    @DisplayName("PromotionNotifier.created(int id, Promotion p)")
    class NotifierTests {
        final LocalDateTime longAgo = LocalDateTime.of(2020, 1, 1, 0, 0);
        final LocalDateTime farEnd = LocalDateTime.of(2099, 12, 31, 23, 59);
        final LocalDateTime laterStart = LocalDateTime.of(2099, 1, 1, 8, 0);
        final LocalDateTime laterEnd = LocalDateTime.of(2099, 1, 2, 8, 0);
        NotificationPublisher notifications;
        PromotionNotifier notifier;

        @BeforeEach
        void setUp() {
            notifications = mock(NotificationPublisher.class);
            notifier = new PromotionNotifier(notifications);
            TransactionSynchronizationManager.initSynchronization();
        }

        @AfterEach
        void tearDown() {
            if (TransactionSynchronizationManager.isSynchronizationActive()) {
                TransactionSynchronizationManager.clearSynchronization();
            }
        }

        // Giả lập transaction commit thành công
        void commit() {
            TransactionSynchronizationManager.getSynchronizations().forEach(TransactionSynchronization::afterCommit);
        }

        // Mã giảm giá cho đơn hàng
        Promotion code(String name, String type, long value, Long max, long minimum, LocalDateTime start, LocalDateTime end) {
            return new Promotion(7, Promotion.ORDER_VOUCHER, name, null, type, vnd(value), vnd(minimum),
                    max == null ? null : vnd(max), 10, 0, List.of(), start, end, Promotion.ACTIVE);
        }

        @Test
        @DisplayName("UTC-PRM-076: Mã giảm giá đang diễn ra, chỉ gửi sau khi commit")
        void prm076() {
            notifier.created(7, code("Sale cuối năm", "PERCENT", 10, 50000L, 200000, longAgo, farEnd));
            verify(notifications, never()).toRole(any(), any(), any(), any(), any(), any());

            commit();

            verify(notifications).toRole("CUSTOMER", "PROMOTION", "Mã giảm giá mới",
                    "\"Sale cuối năm\": giảm 10% (tối đa 50.000đ) cho đơn từ 200.000đ, áp dụng đến 23:59 31/12/2099.",
                    "PROMOTION", 7);
        }

        @Test
        @DisplayName("UTC-PRM-077: Mã giảm giá sắp diễn ra")
        void prm077() {
            notifier.created(7, code("Mã Tết", "FIXED", 20000, null, 150000, laterStart, laterEnd));
            commit();

            verify(notifications).toRole("CUSTOMER", "PROMOTION", "Sắp có mã giảm giá mới",
                    "\"Mã Tết\": giảm 20.000đ cho đơn từ 150.000đ, từ 08:00 01/01/2099 đến 08:00 02/01/2099.",
                    null, null);
        }

        @Test
        @DisplayName("UTC-PRM-078: Giảm giá sản phẩm đang diễn ra")
        void prm078() {
            Promotion p = new Promotion(7, Promotion.PRODUCT_DISCOUNT, "Sale áo", null, "PERCENT", new BigDecimal("12.50"),
                    BigDecimal.ZERO, null, null, 0, List.of(1, 2, 3), longAgo, farEnd, Promotion.ACTIVE);

            notifier.created(7, p);
            commit();

            verify(notifications).toRole("CUSTOMER", "PROMOTION", "Sản phẩm đang giảm giá",
                    "\"Sale áo\": giảm 12.5% cho 3 sản phẩm, áp dụng đến 23:59 31/12/2099.", "PRODUCT_SALE", 7);
        }

        @Test
        @DisplayName("UTC-PRM-079: Giảm giá sản phẩm sắp diễn ra")
        void prm079() {
            Promotion p = new Promotion(7, Promotion.PRODUCT_DISCOUNT, "Sale quần", null, "PERCENT", new BigDecimal("15"),
                    BigDecimal.ZERO, null, null, 0, List.of(4, 5), laterStart, laterEnd, Promotion.ACTIVE);

            notifier.created(7, p);
            commit();

            verify(notifications).toRole("CUSTOMER", "PROMOTION", "Sắp có giảm giá sản phẩm",
                    "\"Sale quần\": giảm 15% cho 2 sản phẩm, từ 08:00 01/01/2099 đến 08:00 02/01/2099.", null, null);
        }

        @Test
        @DisplayName("UTC-PRM-080: Transaction rollback thì không gửi")
        void prm080() {
            notifier.created(7, code("Sale cuối năm", "PERCENT", 10, 50000L, 200000, longAgo, farEnd));

            TransactionSynchronizationManager.getSynchronizations()
                    .forEach(s -> s.afterCompletion(TransactionSynchronization.STATUS_ROLLED_BACK));

            verifyNoInteractions(notifications);
        }
    }

    // ================================================================== PromotionReportService

    /** Phần dùng chung cho các test báo cáo: PromotionService thật trên repository giả lập. */
    abstract static class ReportTests {
        PromotionRepository promotions;
        PromotionReportRepository reports;
        PromotionReportService service;

        @BeforeEach
        void setUp() {
            promotions = mock(PromotionRepository.class);
            reports = mock(PromotionReportRepository.class);
            service = new PromotionReportService(new PromotionService(promotions, mock(PromotionNotifier.class)), reports);
        }

        // Cho findById trả khuyến mãi p
        void given(Promotion p) {
            when(promotions.findById(p.promotionId())).thenReturn(Optional.of(p));
        }

        // Khuyến mãi sản phẩm id=2
        void productPromotion() {
            given(product(2, "PERCENT", 20, List.of(1), now().minusDays(1), now().plusDays(1), Promotion.ACTIVE));
        }

        // Một đơn dùng mã giảm giá
        static VoucherReport.Order order(int id, String status, long discount, long total) {
            return new VoucherReport.Order(id, "ORD-" + id, LocalDateTime.of(2026, 12, 10, 9, 0), "Khách " + id,
                    vnd(total + discount), vnd(discount), vnd(total), status);
        }

        // Một đơn có sản phẩm được giảm giá
        static ProductDiscountReport.Order sale(int id, String channel, int quantity, long discount, long revenue) {
            return new ProductDiscountReport.Order(id, "ORD-" + id, channel, LocalDateTime.of(2026, 12, 10, 9, 0),
                    quantity, vnd(revenue + discount), vnd(discount), vnd(revenue));
        }
    }

    @Nested
    @DisplayName("PromotionReportService.getOrders(int id)")
    class GetOrdersTests extends ReportTests {

        @Test
        @DisplayName("UTC-PRM-081: Báo cáo mã giảm giá, đơn hủy không tính vào tổng")
        void prm081() {
            given(runningVoucher(3, 10, 2));
            when(reports.findOrders(3)).thenReturn(List.of(
                    order(1, "COMPLETED", 50000, 450000),
                    order(2, "PENDING_CONFIRMATION", 30000, 270000),
                    order(3, "CANCELLED", 50000, 350000)));

            VoucherReport report = service.getOrders(3);

            assertEquals(2, report.orderCount());
            money(80000, report.discountTotal());
            money(720000, report.revenue());
            assertEquals(8, report.remaining());
            assertEquals(3, report.orders().size());
        }

        @Test
        @DisplayName("UTC-PRM-082: Khuyến mãi sản phẩm không xem ở báo cáo mã giảm giá")
        void prm082() {
            productPromotion();

            api(400, "PROMOTION_KIND_INVALID", "Khuyến mãi sản phẩm xem ở báo cáo hiệu quả khuyến mãi.",
                    () -> service.getOrders(2));
            verify(reports, never()).findOrders(anyInt());
        }
    }

    @Nested
    @DisplayName("PromotionReportService.getSales(int id, String channel)")
    class GetSalesTests extends ReportTests {

        @Test
        @DisplayName("UTC-PRM-083: Báo cáo giảm giá sản phẩm mọi kênh")
        void prm083() {
            productPromotion();
            when(reports.findSaleOrders(2, null)).thenReturn(List.of(
                    sale(1, "Online", 2, 40000, 160000), sale(2, "In-Store", 1, 20000, 80000)));

            ProductDiscountReport report = service.getSales(2, null);

            assertEquals(2, report.orderCount());
            assertEquals(3, report.quantity());
            money(60000, report.discountTotal());
            money(240000, report.revenue());
        }

        @Test
        @DisplayName("UTC-PRM-084: Kênh bán viết thường 'online'")
        void prm084() {
            productPromotion();

            api(400, "PROMOTION_CHANNEL_INVALID", "Kênh bán chỉ được là Online, In-Store hoặc Facebook.",
                    () -> service.getSales(2, "online"));
            verify(reports, never()).findSaleOrders(anyInt(), any());
        }

        @Test
        @DisplayName("UTC-PRM-085: Mã giảm giá không xem ở báo cáo giảm giá sản phẩm")
        void prm085() {
            given(runningVoucher(3, 10, 0));

            api(400, "PROMOTION_KIND_INVALID", "Mã giảm giá online xem ở danh sách đơn đã dùng mã.",
                    () -> service.getSales(3, null));
        }
    }

    @Nested
    @DisplayName("PromotionReportService.getOrderDetail(int id, int orderId)")
    class GetOrderDetailTests extends ReportTests {

        @Test
        @DisplayName("UTC-PRM-086: Đơn không dùng khuyến mãi này")
        void prm086() {
            given(runningVoucher(3, 10, 0));
            when(reports.findOrderDetail(3, 99)).thenReturn(Optional.empty());

            api(404, "PROMOTION_ORDER_NOT_FOUND", "Không tìm thấy đơn dùng khuyến mãi này.",
                    () -> service.getOrderDetail(3, 99));
        }
    }
}
