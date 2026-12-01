package com.thors.module.promotion;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.thors.common.ApiException;
import com.thors.module.account.entity.Account;
import com.thors.module.notification.service.NotificationPublisher;
import com.thors.module.notification.service.NotificationTypes;
import com.thors.module.promotion.dto.PromotionAdjustRequest;
import com.thors.module.promotion.dto.PromotionRequest;
import com.thors.module.promotion.dto.PromotionView;
import com.thors.module.promotion.dto.SalePrice;
import com.thors.module.promotion.dto.VoucherView;
import com.thors.module.promotion.entity.Promotion;
import com.thors.module.promotion.repository.PromotionRepository;
import com.thors.module.promotion.service.PricingService;
import com.thors.module.promotion.service.PromotionNotifier;
import com.thors.module.promotion.service.PromotionService;
import com.thors.module.promotion.service.PromotionValidator;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.BiFunction;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.mockito.ArgumentCaptor;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Unit test cho sheet "Promotion" (Report-5.1 Unit Test). Dùng PromotionService, PromotionValidator, PricingService,
 * PromotionNotifier và record Promotion thật; chỉ PromotionRepository (JDBC), PromotionNotifier (trong test service)
 * và NotificationPublisher được giả lập bằng Mockito. Mỗi test mang mã UTCxxx trùng với dòng trên sheet.
 */
@DisplayName("Promotion Unit Test")
class PromotionUnitTest {

    private PromotionRepository repository;
    private PromotionNotifier notifier;
    private PromotionService service;
    private final Account owner = account(1, "OWNER");
    private final Account customer = account(5, "CUSTOMER");
    private LocalDateTime now;

    @BeforeEach
    void setUp() {
        repository = mock(PromotionRepository.class);
        notifier = mock(PromotionNotifier.class);
        service = new PromotionService(repository, new PromotionValidator(repository), notifier);
        now = LocalDateTime.now();
        when(repository.insert(any(), anyInt())).thenReturn(7);
        when(repository.countActiveProducts(anyList())).thenAnswer(i -> ((List<?>) i.getArgument(0)).size());
        when(repository.findOverlappingProductPromotion(anyInt(), anyString(), anyList(), any(), any())).thenReturn(Optional.empty());
    }

    @AfterEach
    void tearDown() {
        if (TransactionSynchronizationManager.isSynchronizationActive()) TransactionSynchronizationManager.clearSynchronization();
    }

    // ---------------------------------------------------------------- helpers

    static Account account(int id, String role) {
        return new Account(id, role, "U" + id, "hash", "u" + id + "@thors.vn", null, null, null, "ACTIVE",
                LocalDateTime.now(), null, null, 1L, null);
    }

    /** Khuyến mãi sản phẩm hợp lệ: giảm 20%, 2 sản phẩm, bắt đầu sau 1 giờ, kéo dài 2 ngày. */
    PromotionRequest product(String name, String discountType, String value, String scope, List<Integer> ids,
                             LocalDateTime start, LocalDateTime end, LocalDateTime openedAt) {
        return new PromotionRequest("PRODUCT_DISCOUNT", name, null, discountType, value == null ? null : new BigDecimal(value),
                BigDecimal.ZERO, null, start, end, null, scope, ids, openedAt);
    }

    PromotionRequest product() {
        return product("Sale hè", "PERCENT", "20", "SELECTED", List.of(1, 2), now.plusHours(1), now.plusDays(2), null);
    }

    PromotionRequest productWith(String discountType, String value) {
        return product("Sale hè", discountType, value, "SELECTED", List.of(1, 2), now.plusHours(1), now.plusDays(2), null);
    }

    PromotionRequest productDates(LocalDateTime start, LocalDateTime end, LocalDateTime openedAt) {
        return product("Sale hè", "PERCENT", "20", "SELECTED", List.of(1, 2), start, end, openedAt);
    }

    PromotionRequest voucher(String discountType, String value, String min, String max, Integer usage) {
        return new PromotionRequest("ORDER_VOUCHER", "Voucher 50K", "Cho đơn online", discountType, new BigDecimal(value),
                min == null ? null : new BigDecimal(min), max == null ? null : new BigDecimal(max),
                now.plusHours(1), now.plusDays(7), usage, null, null, null);
    }

    static Promotion promo(int id, String type, String discountType, String value, String max, Integer limit, int used,
                           String scope, LocalDateTime start, LocalDateTime end, String status) {
        return new Promotion(id, type, "KM " + id, null, discountType, new BigDecimal(value),
                "ORDER_VOUCHER".equals(type) ? new BigDecimal("300000") : BigDecimal.ZERO, max == null ? null : new BigDecimal(max),
                limit, used, scope, List.of(), start, end, status);
    }

    Promotion upcomingProduct(int id, String status) {
        return promo(id, "PRODUCT_DISCOUNT", "PERCENT", "20", null, null, 0, "SELECTED", now.plusDays(1), now.plusDays(3), status);
    }

    Promotion runningProduct(int id, String status) {
        return promo(id, "PRODUCT_DISCOUNT", "PERCENT", "20", null, null, 0, "ALL", now.minusDays(1), now.plusDays(1), status);
    }

    Promotion endedProduct(int id) {
        return promo(id, "PRODUCT_DISCOUNT", "PERCENT", "20", null, null, 0, "ALL", now.minusDays(3), now.minusDays(1), "ACTIVE");
    }

    Promotion runningVoucher(int id, int limit, int used) {
        return promo(id, "ORDER_VOUCHER", "FIXED", "50000", null, limit, used, "ALL", now.minusDays(1), now.plusDays(1), "ACTIVE");
    }

    void given(Promotion p) {
        when(repository.findById(p.promotionId())).thenReturn(Optional.of(p));
        when(repository.lockById(p.promotionId())).thenReturn(Optional.of(p));
    }

    static void fails(int status, String code, String message, Executable call) {
        ApiException e = assertThrows(ApiException.class, call);
        assertEquals(status, e.status);
        assertEquals(code, e.code);
        assertEquals(message, e.getMessage());
    }

    Promotion inserted() {
        ArgumentCaptor<Promotion> draft = ArgumentCaptor.forClass(Promotion.class);
        verify(repository).insert(draft.capture(), eq(1));
        return draft.getValue();
    }

    void nothingSaved() {
        verify(repository, never()).insert(any(), anyInt());
        verify(repository, never()).update(anyInt(), any());
        verifyNoInteractions(notifier);
    }

    // ================================================================ create(actor, request) / PromotionValidator.validate

    @Test
    @DisplayName("UTC001 create: khuyến mãi sản phẩm hợp lệ (20%, 2 sản phẩm) được lưu và báo cho khách")
    void utc001_createProductDiscount() {
        service.create(owner, product());
        Promotion p = inserted();
        assertEquals("PRODUCT_DISCOUNT", p.type());
        assertEquals("SELECTED", p.applyScope());
        assertEquals(List.of(1, 2), p.productIds());
        assertEquals("ACTIVE", p.status());
        assertEquals(0, BigDecimal.ZERO.compareTo(p.minOrderValue()));
        assertNull(p.usageLimit());
        verify(repository).findOverlappingProductPromotion(eq(0), eq("SELECTED"), eq(List.of(1, 2)), any(), any());
        verify(repository).replaceProducts(7, List.of(1, 2));
        verify(notifier).created(eq(7), any());
    }

    @Test
    @DisplayName("UTC002 create: mã giảm giá online giảm 50.000đ cho đơn từ 300.000đ, 100 lượt")
    void utc002_createFixedVoucher() {
        service.create(owner, voucher("FIXED", "50000", "300000", null, 100));
        Promotion p = inserted();
        assertEquals("ORDER_VOUCHER", p.type());
        assertEquals("ALL", p.applyScope());
        assertEquals(List.of(), p.productIds());
        assertEquals(100, p.usageLimit());
        assertNull(p.maxDiscountAmount());
        verify(repository, never()).findOverlappingProductPromotion(anyInt(), any(), any(), any(), any());
        verify(notifier).created(eq(7), any());
    }

    @Test
    @DisplayName("UTC003 create: mã giảm 10% có mức giảm tối đa 50.000đ giữ lại mức tối đa")
    void utc003_createPercentVoucherWithCap() {
        service.create(owner, voucher("PERCENT", "10", "200000", "50000", 20));
        Promotion p = inserted();
        assertEquals(0, new BigDecimal("50000").compareTo(p.maxDiscountAmount()));
        assertEquals("PERCENT", p.discountType());
    }

    @Test
    @DisplayName("UTC004 create: chuẩn hóa chữ thường / khoảng trắng; phạm vi trống thành ALL; sản phẩm bỏ qua trường của voucher")
    void utc004_createNormalizesInput() {
        service.create(owner, new PromotionRequest(" product_discount ", "  Sale  ", "  ", "percent", new BigDecimal("15"),
                new BigDecimal("500000"), new BigDecimal("10000"), now.plusHours(1), now.plusDays(1), 9, null, null, null));
        Promotion p = inserted();
        assertEquals("PRODUCT_DISCOUNT", p.type());
        assertEquals("Sale", p.name());
        assertNull(p.description());
        assertEquals("PERCENT", p.discountType());
        assertEquals("ALL", p.applyScope());
        assertEquals(0, BigDecimal.ZERO.compareTo(p.minOrderValue()));
        assertNull(p.maxDiscountAmount());
        assertNull(p.usageLimit());
    }

    @Test
    @DisplayName("UTC005 create: loại khuyến mãi không hợp lệ")
    void utc005_invalidKind() {
        fails(400, "PROMOTION_KIND_INVALID", "Loại khuyến mãi không hợp lệ.", () -> service.create(owner,
                new PromotionRequest("GIFT", "Quà tặng", null, "PERCENT", BigDecimal.TEN, null, null, now.plusHours(1),
                        now.plusDays(1), null, "ALL", List.of())));
        nothingSaved();
    }

    @Test
    @DisplayName("UTC006 create: tên chỉ có khoảng trắng")
    void utc006_blankName() {
        fails(400, "PROMOTION_NAME_INVALID", "Tên khuyến mãi không được để trống và tối đa 100 ký tự.",
                () -> service.create(owner, product("   ", "PERCENT", "20", "ALL", List.of(), now.plusHours(1), now.plusDays(1), null)));
        nothingSaved();
    }

    @Test
    @DisplayName("UTC007 create: tên đúng 100 ký tự được chấp nhận")
    void utc007_name100() {
        service.create(owner, product("A".repeat(100), "PERCENT", "20", "ALL", List.of(), now.plusHours(1), now.plusDays(1), null));
        assertEquals(100, inserted().name().length());
    }

    @Test
    @DisplayName("UTC008 create: tên 101 ký tự bị từ chối")
    void utc008_name101() {
        fails(400, "PROMOTION_NAME_INVALID", "Tên khuyến mãi không được để trống và tối đa 100 ký tự.", () -> service.create(owner,
                product("A".repeat(101), "PERCENT", "20", "ALL", List.of(), now.plusHours(1), now.plusDays(1), null)));
        nothingSaved();
    }

    @Test
    @DisplayName("UTC009 create: mô tả 256 ký tự bị từ chối")
    void utc009_description256() {
        fails(400, "PROMOTION_DESCRIPTION_INVALID", "Mô tả tối đa 255 ký tự.", () -> service.create(owner,
                new PromotionRequest("PRODUCT_DISCOUNT", "Sale", "x".repeat(256), "PERCENT", BigDecimal.TEN, null, null,
                        now.plusHours(1), now.plusDays(1), null, "ALL", List.of())));
        nothingSaved();
    }

    @Test
    @DisplayName("UTC010 create: loại giảm giá không phải PERCENT/FIXED")
    void utc010_invalidDiscountType() {
        fails(400, "PROMOTION_TYPE_INVALID", "Loại giảm giá không hợp lệ.", () -> service.create(owner, productWith("AMOUNT", "20")));
        nothingSaved();
    }

    @Test
    @DisplayName("UTC011 create: mức giảm bằng 0")
    void utc011_zeroValue() {
        fails(400, "PROMOTION_VALUE_INVALID", "Giá trị giảm giá phải lớn hơn 0.", () -> service.create(owner, productWith("PERCENT", "0")));
        nothingSaved();
    }

    @Test
    @DisplayName("UTC012 create: giảm đúng 100% được chấp nhận")
    void utc012_percent100() {
        service.create(owner, productWith("PERCENT", "100"));
        assertEquals(0, new BigDecimal("100").compareTo(inserted().discountValue()));
    }

    @Test
    @DisplayName("UTC013 create: giảm 100.01% bị từ chối")
    void utc013_percentOver100() {
        fails(400, "PROMOTION_PERCENT_INVALID", "Phần trăm giảm tối đa 100% và tối đa 2 chữ số thập phân.",
                () -> service.create(owner, productWith("PERCENT", "100.01")));
        nothingSaved();
    }

    @Test
    @DisplayName("UTC014 create: phần trăm có 3 chữ số thập phân (12.345) bị từ chối")
    void utc014_percentThreeDecimals() {
        fails(400, "PROMOTION_PERCENT_INVALID", "Phần trăm giảm tối đa 100% và tối đa 2 chữ số thập phân.",
                () -> service.create(owner, productWith("PERCENT", "12.345")));
        nothingSaved();
    }

    @Test
    @DisplayName("UTC015 create: số tiền giảm cố định có phần lẻ (1000.5)")
    void utc015_fixedDecimal() {
        fails(400, "PROMOTION_FIXED_INVALID", "Số tiền giảm cố định phải là số nguyên VNĐ, tối đa 9.999.999.999.",
                () -> service.create(owner, productWith("FIXED", "1000.5")));
        nothingSaved();
    }

    @Test
    @DisplayName("UTC016 create: số tiền giảm cố định 10.000.000.000 (vượt 9.999.999.999)")
    void utc016_fixedTooLarge() {
        fails(400, "PROMOTION_FIXED_INVALID", "Số tiền giảm cố định phải là số nguyên VNĐ, tối đa 9.999.999.999.",
                () -> service.create(owner, productWith("FIXED", "10000000000")));
        nothingSaved();
    }

    @Test
    @DisplayName("UTC017 create: mã giảm giá online thiếu giá trị đơn tối thiểu")
    void utc017_voucherMinimumMissing() {
        fails(400, "PROMOTION_MINIMUM_INVALID", "Giá trị đơn tối thiểu phải là số nguyên VNĐ từ 1 đến 9.999.999.999.",
                () -> service.create(owner, voucher("FIXED", "50000", null, null, 10)));
        nothingSaved();
    }

    @Test
    @DisplayName("UTC018 create: mã giảm 300.000đ cho đơn từ 300.000đ (số tiền giảm = đơn tối thiểu)")
    void utc018_voucherFixedEqualsMinimum() {
        fails(400, "PROMOTION_VALUE_INVALID", "Số tiền giảm phải nhỏ hơn giá trị đơn tối thiểu.",
                () -> service.create(owner, voucher("FIXED", "300000", "300000", null, 10)));
        nothingSaved();
    }

    @Test
    @DisplayName("UTC019 create: mã giảm % có mức giảm tối đa = 0")
    void utc019_voucherMaxDiscountZero() {
        fails(400, "PROMOTION_MAX_DISCOUNT_INVALID", "Mức giảm tối đa phải là số nguyên VNĐ từ 1 đến 9.999.999.999.",
                () -> service.create(owner, voucher("PERCENT", "10", "200000", "0", 10)));
        nothingSaved();
    }

    @Test
    @DisplayName("UTC020 create: mã giảm giá online giới hạn 0 lượt")
    void utc020_voucherUsageZero() {
        fails(400, "PROMOTION_USAGE_LIMIT_INVALID", "Vui lòng nhập giới hạn lượt dùng từ 1 trở lên.",
                () -> service.create(owner, voucher("FIXED", "50000", "300000", null, 0)));
        nothingSaved();
    }

    @Test
    @DisplayName("UTC021 create: form mở từ 2 ngày trước (openedAt quá cũ)")
    void utc021_formExpired() {
        fails(400, "PROMOTION_FORM_EXPIRED",
                "Form đã mở quá lâu hoặc giờ trên máy không đúng. Vui lòng tải lại trang rồi thử lại.",
                () -> service.create(owner, productDates(now.plusHours(1), now.plusDays(1), now.minusDays(2))));
        nothingSaved();
    }

    @Test
    @DisplayName("UTC022 create: giờ bắt đầu trước lúc mở form (PROMOTION_START_BEFORE_OPEN)")
    void utc022_startBeforeOpened() {
        LocalDateTime opened = now.minusMinutes(5);
        fails(400, "PROMOTION_START_BEFORE_OPEN", "Bạn không thể đặt thời gian bắt đầu trước thời gian tạo mã.",
                () -> service.create(owner, productDates(opened.minusMinutes(1), now.plusDays(1), opened)));
        nothingSaved();
    }

    @Test
    @DisplayName("UTC023 create: giờ bắt đầu đúng bằng lúc mở form được chấp nhận")
    void utc023_startEqualsOpened() {
        LocalDateTime opened = now.minusMinutes(5);
        service.create(owner, productDates(opened, now.plusDays(1), opened));
        assertEquals(opened, inserted().startDate());
    }

    @Test
    @DisplayName("UTC024 create: thiếu thời gian bắt đầu")
    void utc024_missingStart() {
        fails(400, "PROMOTION_DATES_INVALID", "Vui lòng chọn thời gian bắt đầu và kết thúc.",
                () -> service.create(owner, productDates(null, now.plusDays(1), null)));
        nothingSaved();
    }

    @Test
    @DisplayName("UTC025 create: thời gian kết thúc bằng thời gian bắt đầu")
    void utc025_endEqualsStart() {
        LocalDateTime start = now.plusHours(1);
        fails(400, "PROMOTION_DATES_INVALID", "Thời gian kết thúc phải sau thời gian bắt đầu.",
                () -> service.create(owner, productDates(start, start, null)));
        nothingSaved();
    }

    @Test
    @DisplayName("UTC026 create: thời gian kết thúc đã qua")
    void utc026_endInPast() {
        LocalDateTime opened = now.minusMinutes(10);
        fails(400, "PROMOTION_DATES_INVALID", "Thời gian kết thúc đã qua, vui lòng chọn lại.",
                () -> service.create(owner, productDates(opened, now.minusMinutes(1), opened)));
        nothingSaved();
    }

    @Test
    @DisplayName("UTC027 create: phạm vi áp dụng CATEGORY không hợp lệ")
    void utc027_invalidScope() {
        fails(400, "PROMOTION_SCOPE_INVALID", "Phạm vi áp dụng không hợp lệ.", () -> service.create(owner,
                product("Sale", "PERCENT", "20", "CATEGORY", List.of(1), now.plusHours(1), now.plusDays(1), null)));
        nothingSaved();
    }

    @Test
    @DisplayName("UTC028 create: phạm vi SELECTED nhưng không chọn sản phẩm")
    void utc028_selectedWithoutProducts() {
        fails(400, "PROMOTION_PRODUCTS_REQUIRED", "Vui lòng chọn ít nhất một sản phẩm áp dụng.", () -> service.create(owner,
                product("Sale", "PERCENT", "20", "SELECTED", List.of(), now.plusHours(1), now.plusDays(1), null)));
        nothingSaved();
    }

    @Test
    @DisplayName("UTC029 create: có sản phẩm đã ngừng bán (2 id nhưng chỉ 1 đang ACTIVE)")
    void utc029_inactiveProduct() {
        when(repository.countActiveProducts(List.of(1, 9))).thenReturn(1);
        fails(400, "PROMOTION_PRODUCTS_INVALID", "Danh sách sản phẩm không hợp lệ hoặc có sản phẩm không còn hoạt động.",
                () -> service.create(owner, product("Sale", "PERCENT", "20", "SELECTED", List.of(1, 9), now.plusHours(1),
                        now.plusDays(1), null)));
        nothingSaved();
    }

    @Test
    @DisplayName("UTC030 create: danh sách sản phẩm bị trùng id [1, 1]")
    void utc030_duplicateProducts() {
        fails(400, "PROMOTION_PRODUCTS_INVALID", "Danh sách sản phẩm không hợp lệ hoặc có sản phẩm không còn hoạt động.",
                () -> service.create(owner, product("Sale", "PERCENT", "20", "SELECTED", List.of(1, 1), now.plusHours(1),
                        now.plusDays(1), null)));
        nothingSaved();
    }

    @Test
    @DisplayName("UTC031 create: sản phẩm đã thuộc khuyến mãi khác trùng thời gian")
    void utc031_overlap() {
        when(repository.findOverlappingProductPromotion(eq(0), eq("SELECTED"), eq(List.of(1, 2)), any(), any()))
                .thenReturn(Optional.of(new Promotion(3, "PRODUCT_DISCOUNT", "Flash sale", null, "PERCENT", BigDecimal.TEN,
                        BigDecimal.ZERO, null, null, 0, "SELECTED", List.of(1), now, now.plusDays(3), "ACTIVE")));
        fails(400, "PROMOTION_PRODUCT_OVERLAP", "Có sản phẩm đang thuộc khuyến mãi “Flash sale” trong cùng thời gian.",
                () -> service.create(owner, product()));
        verify(repository).lockForWrite();
        nothingSaved();
    }

    // ================================================================ update(id, request)

    @Test
    @DisplayName("UTC032 update: khuyến mãi sắp diễn ra được sửa toàn bộ, kiểm tra trùng bỏ qua chính nó")
    void utc032_updateUpcoming() {
        given(upcomingProduct(4, "ACTIVE"));
        service.update(4, product());
        verify(repository).findOverlappingProductPromotion(eq(4), eq("SELECTED"), eq(List.of(1, 2)), any(), any());
        verify(repository).update(eq(4), argThat(p -> p.name().equals("Sale hè")));
        verify(repository).replaceProducts(4, List.of(1, 2));
    }

    @Test
    @DisplayName("UTC033 update: khuyến mãi đang diễn ra không được sửa toàn bộ")
    void utc033_updateRunning() {
        given(runningProduct(4, "ACTIVE"));
        fails(400, "PROMOTION_STARTED", "Khuyến mãi đã bắt đầu nên không thể chỉnh sửa.", () -> service.update(4, product()));
        verify(repository, never()).update(anyInt(), any());
    }

    @Test
    @DisplayName("UTC034 update: không được đổi khuyến mãi sản phẩm thành mã giảm giá online")
    void utc034_updateTypeLocked() {
        given(upcomingProduct(4, "ACTIVE"));
        fails(400, "PROMOTION_TYPE_LOCKED", "Không thể đổi loại khuyến mãi.",
                () -> service.update(4, voucher("FIXED", "50000", "300000", null, 10)));
        verify(repository, never()).update(anyInt(), any());
    }

    @Test
    @DisplayName("UTC035 update: id không tồn tại")
    void utc035_updateNotFound() {
        when(repository.findById(99)).thenReturn(Optional.empty());
        fails(404, "PROMOTION_NOT_FOUND", "Không tìm thấy khuyến mãi.", () -> service.update(99, product()));
    }

    // ================================================================ adjust(id, request)

    @Test
    @DisplayName("UTC036 adjust: mã đang chạy được gia hạn và tăng lượt dùng lên 50 (đã dùng 10)")
    void utc036_adjustVoucher() {
        Promotion p = runningVoucher(6, 20, 10);
        given(p);
        LocalDateTime end = p.endDate().plusDays(3);
        service.adjust(6, new PromotionAdjustRequest(end, 50));
        verify(repository).adjust(6, end, 50);
        verify(repository, never()).lockForWrite();
    }

    @Test
    @DisplayName("UTC037 adjust: khuyến mãi sản phẩm đang chạy gia hạn, bỏ qua lượt dùng, kiểm tra trùng theo ngày mới")
    void utc037_adjustProduct() {
        Promotion p = runningProduct(4, "ACTIVE");
        given(p);
        when(repository.findProductIds(4)).thenReturn(List.of());
        LocalDateTime end = p.endDate().plusDays(2);
        service.adjust(4, new PromotionAdjustRequest(end, 99));
        verify(repository).findOverlappingProductPromotion(4, "ALL", List.of(), p.startDate(), end);
        verify(repository).adjust(4, end, null);
    }

    @Test
    @DisplayName("UTC038 adjust: khuyến mãi chưa bắt đầu không dùng được chức năng gia hạn")
    void utc038_adjustUpcoming() {
        given(upcomingProduct(4, "ACTIVE"));
        fails(400, "PROMOTION_NOT_RUNNING", "Chỉ sửa được thời gian và lượt dùng khi khuyến mãi đang diễn ra.",
                () -> service.adjust(4, new PromotionAdjustRequest(now.plusDays(5), null)));
        verify(repository, never()).adjust(anyInt(), any(), any());
    }

    @Test
    @DisplayName("UTC039 adjust: rút ngắn thời gian kết thúc bị từ chối")
    void utc039_adjustShorten() {
        Promotion p = runningVoucher(6, 20, 10);
        given(p);
        fails(400, "PROMOTION_END_INVALID", "Chỉ được gia hạn, thời gian kết thúc mới phải sau thời gian cũ.",
                () -> service.adjust(6, new PromotionAdjustRequest(p.endDate().minusMinutes(1), null)));
        verify(repository, never()).adjust(anyInt(), any(), any());
    }

    @Test
    @DisplayName("UTC040 adjust: giới hạn lượt 9 nhỏ hơn số lượt đã dùng 10")
    void utc040_adjustUsageBelowUsed() {
        given(runningVoucher(6, 20, 10));
        fails(400, "PROMOTION_USAGE_LIMIT_INVALID",
                "Giới hạn lượt dùng phải từ 1 trở lên và không nhỏ hơn số lượt đã dùng (10).",
                () -> service.adjust(6, new PromotionAdjustRequest(null, 9)));
        verify(repository, never()).adjust(anyInt(), any(), any());
    }

    // ================================================================ changeStatus(id, status)

    @Test
    @DisplayName("UTC041 changeStatus: tắt khuyến mãi sắp diễn ra")
    void utc041_disableUpcoming() {
        given(upcomingProduct(4, "ACTIVE"));
        service.changeStatus(4, "inactive");
        verify(repository).updateStatus(4, "INACTIVE");
    }

    @Test
    @DisplayName("UTC042 changeStatus: bật lại khuyến mãi sản phẩm đang tắt (có kiểm tra trùng sản phẩm)")
    void utc042_enableInactive() {
        given(upcomingProduct(4, "INACTIVE"));
        when(repository.findProductIds(4)).thenReturn(List.of(1));
        service.changeStatus(4, "ACTIVE");
        verify(repository).findOverlappingProductPromotion(eq(4), eq("SELECTED"), eq(List.of(1)), any(), any());
        verify(repository).updateStatus(4, "ACTIVE");
    }

    @Test
    @DisplayName("UTC043 changeStatus: bật lại nhưng sản phẩm đã thuộc khuyến mãi khác trùng thời gian")
    void utc043_enableOverlap() {
        given(upcomingProduct(4, "INACTIVE"));
        when(repository.findProductIds(4)).thenReturn(List.of(1));
        when(repository.findOverlappingProductPromotion(eq(4), anyString(), anyList(), any(), any()))
                .thenReturn(Optional.of(runningProduct(8, "ACTIVE")));
        fails(400, "PROMOTION_PRODUCT_OVERLAP", "Có sản phẩm đang thuộc khuyến mãi “KM 8” trong cùng thời gian.",
                () -> service.changeStatus(4, "ACTIVE"));
        verify(repository, never()).updateStatus(anyInt(), any());
    }

    @Test
    @DisplayName("UTC044 changeStatus: khuyến mãi đã kết thúc không bật/tắt được")
    void utc044_changeEnded() {
        given(endedProduct(4));
        fails(400, "PROMOTION_ENDED", "Khuyến mãi đã kết thúc nên không thể bật hoặc tắt.", () -> service.changeStatus(4, "INACTIVE"));
    }

    @Test
    @DisplayName("UTC045 changeStatus: tắt khuyến mãi đang diễn ra bị chặn (phải dùng Kết thúc sớm)")
    void utc045_disableRunning() {
        given(runningProduct(4, "ACTIVE"));
        fails(400, "PROMOTION_RUNNING", "Khuyến mãi đang diễn ra nên không thể tắt. Hãy dùng Kết thúc sớm.",
                () -> service.changeStatus(4, "INACTIVE"));
        verify(repository, never()).updateStatus(anyInt(), any());
    }

    @Test
    @DisplayName("UTC046 changeStatus: trạng thái PAUSED không hợp lệ")
    void utc046_invalidStatus() {
        fails(400, "PROMOTION_STATUS_INVALID", "Trạng thái chỉ được là ACTIVE hoặc INACTIVE.", () -> service.changeStatus(4, "PAUSED"));
        verify(repository, never()).findById(anyInt());
    }

    @Test
    @DisplayName("UTC047 changeStatus: yêu cầu trùng trạng thái hiện tại (ACTIVE -> ACTIVE) thì bỏ qua")
    void utc047_sameStatusNoop() {
        given(upcomingProduct(4, "ACTIVE"));
        assertDoesNotThrow(() -> service.changeStatus(4, "ACTIVE"));
        verify(repository, never()).updateStatus(anyInt(), any());
    }

    // ================================================================ endEarly(id)

    @Test
    @DisplayName("UTC048 endEarly: khuyến mãi đang diễn ra kết thúc ngay tại thời điểm hiện tại")
    void utc048_endEarly() {
        given(runningVoucher(6, 20, 3));
        LocalDateTime before = LocalDateTime.now().withNano(0);
        service.endEarly(6);
        ArgumentCaptor<LocalDateTime> at = ArgumentCaptor.forClass(LocalDateTime.class);
        verify(repository).endAt(eq(6), at.capture());
        assertFalse(at.getValue().isBefore(before));
        assertFalse(at.getValue().isAfter(LocalDateTime.now()));
        assertEquals(0, at.getValue().getNano());
    }

    @Test
    @DisplayName("UTC049 endEarly: khuyến mãi chưa bắt đầu không kết thúc sớm được")
    void utc049_endEarlyUpcoming() {
        given(upcomingProduct(4, "ACTIVE"));
        fails(400, "PROMOTION_NOT_RUNNING", "Chỉ kết thúc sớm được khuyến mãi đang diễn ra.", () -> service.endEarly(4));
        verify(repository, never()).endAt(anyInt(), any());
    }

    @Test
    @DisplayName("UTC050 endEarly: khuyến mãi đang trong thời gian nhưng đang tắt")
    void utc050_endEarlyInactive() {
        given(runningProduct(4, "INACTIVE"));
        fails(400, "PROMOTION_NOT_RUNNING", "Chỉ kết thúc sớm được khuyến mãi đang diễn ra.", () -> service.endEarly(4));
    }

    // ================================================================ delete(id)

    @Test
    @DisplayName("UTC051 delete: khuyến mãi sắp diễn ra, chưa có đơn được xóa")
    void utc051_delete() {
        given(upcomingProduct(4, "ACTIVE"));
        service.delete(4);
        verify(repository).delete(4);
    }

    @Test
    @DisplayName("UTC052 delete: khuyến mãi đã có đơn sử dụng không xóa được")
    void utc052_deleteWithOrders() {
        given(upcomingProduct(4, "ACTIVE"));
        when(repository.hasOrders(4)).thenReturn(true);
        fails(400, "PROMOTION_NOT_DELETABLE", "Chỉ xóa được khuyến mãi sắp diễn ra và chưa có đơn nào sử dụng.",
                () -> service.delete(4));
        verify(repository, never()).delete(anyInt());
    }

    @Test
    @DisplayName("UTC053 delete: khuyến mãi đang diễn ra không xóa được")
    void utc053_deleteRunning() {
        given(runningProduct(4, "ACTIVE"));
        fails(400, "PROMOTION_NOT_DELETABLE", "Chỉ xóa được khuyến mãi sắp diễn ra và chưa có đơn nào sử dụng.",
                () -> service.delete(4));
        verify(repository, never()).delete(anyInt());
    }

    // ================================================================ list / getVouchers / detail

    @Test
    @DisplayName("UTC054 list: Owner thấy mọi khuyến mãi kèm lịch và thao tác được phép")
    void utc054_ownerList() {
        List<Promotion> all = List.of(upcomingProduct(1, "ACTIVE"), runningProduct(2, "ACTIVE"), endedProduct(3));
        when(repository.findAll()).thenReturn(all);
        when(repository.withProductIds(all)).thenReturn(all);
        List<PromotionView> views = service.list(owner);
        assertEquals(List.of("UPCOMING", "ONGOING", "ENDED"), views.stream().map(PromotionView::schedule).toList());
        assertTrue(views.get(0).canEdit() && views.get(0).canDelete() && views.get(0).canDisable());
        assertTrue(views.get(1).canAdjust() && views.get(1).canEndEarly() && !views.get(1).canDelete());
        assertFalse(views.get(2).canEdit() || views.get(2).canEnable() || views.get(2).canEndEarly());
        verify(repository, never()).findAvailableVouchers(any());
    }

    @Test
    @DisplayName("UTC055 list/getVouchers: khách chỉ thấy mã còn lượt và chưa dùng")
    void utc055_customerVouchers() {
        Promotion ok = runningVoucher(10, 20, 3);
        Promotion exhausted = runningVoucher(11, 5, 5);
        Promotion used = runningVoucher(12, 20, 1);
        when(repository.findAvailableVouchers(any())).thenReturn(List.of(ok, exhausted, used));
        when(repository.findUsedPromotionIds(5)).thenReturn(Set.of(12));
        assertEquals(List.of(10), service.list(customer).stream().map(PromotionView::promotionId).toList());
        List<VoucherView> vouchers = service.getVouchers(5);
        assertEquals(1, vouchers.size());
        assertEquals(17, vouchers.get(0).remaining());
        verify(repository, never()).findAll();
    }

    @Test
    @DisplayName("UTC056 getVouchers: khách vãng lai (customerId null) không tra lịch sử dùng mã")
    void utc056_guestVouchers() {
        when(repository.findAvailableVouchers(any())).thenReturn(List.of(runningVoucher(10, 20, 3), runningVoucher(11, 5, 5)));
        assertEquals(List.of(10), service.getVouchers(null).stream().map(VoucherView::promotionId).toList());
        verify(repository, never()).findUsedPromotionIds(anyInt());
    }

    @Test
    @DisplayName("UTC057 detail: id không tồn tại")
    void utc057_detailNotFound() {
        when(repository.findById(404)).thenReturn(Optional.empty());
        fails(404, "PROMOTION_NOT_FOUND", "Không tìm thấy khuyến mãi.", () -> service.detail(404));
    }

    // ================================================================ PricingService

    @Test
    @DisplayName("UTC058 PricingService.quote: sản phẩm 199.999đ giảm 20% còn 159.999đ (làm tròn HALF_UP)")
    void utc058_quotePercent() {
        PricingService pricing = new PricingService(repository);
        when(repository.findRunningProductPromotion(eq(1), any())).thenReturn(Optional.of(runningProduct(4, "ACTIVE")));
        SalePrice price = pricing.quote(1, new BigDecimal("199999"));
        assertEquals(0, new BigDecimal("199999").compareTo(price.originalPrice()));
        assertEquals(0, new BigDecimal("159999").compareTo(price.price()));
        assertEquals(4, price.promotionId());
        assertEquals(0, new BigDecimal("159999").compareTo(pricing.salePrice(1, new BigDecimal("199999"))));
    }

    @Test
    @DisplayName("UTC059 PricingService.quote: không có khuyến mãi đang chạy thì giữ giá gốc")
    void utc059_quoteNoPromotion() {
        PricingService pricing = new PricingService(repository);
        when(repository.findRunningProductPromotion(eq(1), any())).thenReturn(Optional.empty());
        SalePrice price = pricing.quote(1, new BigDecimal("250000"));
        assertEquals(price.originalPrice(), price.price());
        assertNull(price.promotionId());
    }

    @Test
    @DisplayName("UTC060 PricingService.quoter: chọn khuyến mãi mới nhất áp dụng cho từng sản phẩm, đọc DB một lần")
    void utc060_quoter() {
        PricingService pricing = new PricingService(repository);
        Promotion selected = promo(9, "PRODUCT_DISCOUNT", "FIXED", "30000", null, null, 0, "SELECTED", now.minusDays(1),
                now.plusDays(1), "ACTIVE").withProductIds(List.of(2));
        Promotion all = promo(5, "PRODUCT_DISCOUNT", "PERCENT", "10", null, null, 0, "ALL", now.minusDays(1), now.plusDays(1), "ACTIVE");
        List<Promotion> running = List.of(selected, all);
        when(repository.findRunningProductPromotions(any())).thenReturn(running);
        when(repository.withProductIds(running)).thenReturn(running);
        BiFunction<Integer, BigDecimal, SalePrice> quote = pricing.quoter();
        SalePrice p2 = quote.apply(2, new BigDecimal("200000"));
        SalePrice p3 = quote.apply(3, new BigDecimal("200000"));
        assertEquals(9, p2.promotionId());
        assertEquals(0, new BigDecimal("170000").compareTo(p2.price()));
        assertEquals(5, p3.promotionId());
        assertEquals(0, new BigDecimal("180000").compareTo(p3.price()));
        verify(repository, times(1)).findRunningProductPromotions(any());
    }

    // ================================================================ Promotion.discountOf

    @Test
    @DisplayName("UTC061 Promotion.discountOf: 10% của 25đ = 2,5 làm tròn lên 3đ")
    void utc061_roundHalfUp() {
        assertEquals(0, new BigDecimal("3").compareTo(Promotion.discountOf(new BigDecimal("25"), "PERCENT", BigDecimal.TEN)));
        assertEquals(0, new BigDecimal("2").compareTo(Promotion.discountOf(new BigDecimal("24"), "PERCENT", BigDecimal.TEN)));
    }

    @Test
    @DisplayName("UTC062 Promotion.discountOf: giảm 10% đơn 1.000.000đ bị chặn ở mức tối đa 50.000đ")
    void utc062_maxCap() {
        Promotion p = promo(1, "ORDER_VOUCHER", "PERCENT", "10", "50000", 10, 0, "ALL", now.minusDays(1), now.plusDays(1), "ACTIVE");
        assertEquals(0, new BigDecimal("50000").compareTo(p.discountOf(new BigDecimal("1000000"))));
        assertEquals(0, new BigDecimal("30000").compareTo(p.discountOf(new BigDecimal("300000"))));
    }

    @Test
    @DisplayName("UTC063 Promotion.discountOf: giảm cố định 50.000đ cho món 30.000đ chỉ giảm 30.000đ (giá không âm)")
    void utc063_fixedNotAboveAmount() {
        Promotion p = promo(1, "PRODUCT_DISCOUNT", "FIXED", "50000", null, null, 0, "ALL", now.minusDays(1), now.plusDays(1), "ACTIVE");
        assertEquals(0, new BigDecimal("30000").compareTo(p.discountOf(new BigDecimal("30000"))));
        assertEquals(0, BigDecimal.ZERO.compareTo(p.priceAfter(new BigDecimal("30000"))));
    }

    // ================================================================ PromotionNotifier

    private String[] commitAndCapture(NotificationPublisher publisher, String entity, Integer id) {
        TransactionSynchronizationManager.getSynchronizations().forEach(TransactionSynchronization::afterCommit);
        ArgumentCaptor<String> title = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> message = ArgumentCaptor.forClass(String.class);
        verify(publisher).toRole(eq("CUSTOMER"), eq(NotificationTypes.PROMOTION), title.capture(), message.capture(),
                entity == null ? isNull() : eq(entity), id == null ? isNull() : eq(id));
        return new String[] {title.getValue(), message.getValue()};
    }

    @Test
    @DisplayName("UTC064 notifier: mã giảm giá bắt đầu ngay -> \"Mã giảm giá mới\", gắn liên kết PROMOTION")
    void utc064_voucherStartsNow() {
        NotificationPublisher publisher = mock(NotificationPublisher.class);
        TransactionSynchronizationManager.initSynchronization();
        Promotion p = promo(3, "ORDER_VOUCHER", "PERCENT", "10", "50000", 10, 0, "ALL", now.minusMinutes(1), now.plusDays(1), "ACTIVE");
        new PromotionNotifier(publisher).created(3, p);
        verifyNoInteractions(publisher);
        String[] n = commitAndCapture(publisher, NotificationTypes.ENTITY_PROMOTION, 3);
        assertEquals("Mã giảm giá mới", n[0]);
        assertTrue(n[1].startsWith("\"KM 3\": giảm 10% (tối đa 50.000đ) cho đơn từ 300.000đ, áp dụng đến "), n[1]);
    }

    @Test
    @DisplayName("UTC065 notifier: khuyến mãi sản phẩm sắp diễn ra -> \"Sắp có giảm giá sản phẩm\", không gắn liên kết")
    void utc065_productUpcoming() {
        NotificationPublisher publisher = mock(NotificationPublisher.class);
        TransactionSynchronizationManager.initSynchronization();
        LocalDateTime start = LocalDateTime.of(2099, 11, 11, 9, 0);
        Promotion p = promo(4, "PRODUCT_DISCOUNT", "FIXED", "50000", null, null, 0, "SELECTED", start, start.plusDays(1), "ACTIVE")
                .withProductIds(List.of(1, 2));
        new PromotionNotifier(publisher).created(4, p);
        String[] n = commitAndCapture(publisher, null, null);
        assertEquals("Sắp có giảm giá sản phẩm", n[0]);
        assertEquals("\"KM 4\": giảm 50.000đ cho 2 sản phẩm, từ 09:00 11/11/2099 đến 09:00 12/11/2099.", n[1]);
    }

    @Test
    @DisplayName("UTC066 notifier: transaction rollback thì không gửi thông báo")
    void utc066_rollbackSendsNothing() {
        NotificationPublisher publisher = mock(NotificationPublisher.class);
        TransactionSynchronizationManager.initSynchronization();
        new PromotionNotifier(publisher).created(5, runningVoucher(5, 10, 0));
        TransactionSynchronizationManager.getSynchronizations()
                .forEach(s -> s.afterCompletion(TransactionSynchronization.STATUS_ROLLED_BACK));
        verifyNoInteractions(publisher);
    }
}
