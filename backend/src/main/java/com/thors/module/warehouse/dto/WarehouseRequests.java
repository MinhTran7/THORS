package com.thors.module.warehouse.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.math.BigDecimal;
import java.util.List;

/**
 * Dữ liệu frontend gửi lên các API kho (/api/warehouse/...). Mỗi record là thân (body) của một loại yêu cầu;
 * các annotation (@NotNull, @Size, @Pattern...) được Spring kiểm tra trước khi vào controller,
 * sai thì trả 400 ngay.
 */
public final class WarehouseRequests {
    /** Lớp chỉ chứa record, không tạo đối tượng. */
    private WarehouseRequests() {}

    /**
     * Một dòng hàng của phiếu kho: màu/size, số lượng, đơn giá, dòng nguồn (bắt buộc với phiếu nhập / trả).
     */
    public record Line(
            @NotNull @Positive Integer detailId,
            @NotNull @Min(1) @Max(1000000) Integer quantity,
            @NotNull
            @DecimalMin("0")
            @DecimalMax("999999999999")
            @Digits(integer = 12, fraction = 0)
            BigDecimal unitPrice,
            @Positive Integer sourceItemId) {}

    /** Nội dung phiếu kho khi tạo / sửa: loại phiếu, phiếu nguồn, nhà cung cấp, ghi chú, các dòng hàng. */
    public record Document(
            @NotBlank
            @Pattern(regexp = "PURCHASE_ORDER|RECEIPT|SUPPLIER_RETURN")
            String type,
            @Positive Integer sourceId,
            @Size(max = 200) String manufacturer,
            @Size(max = 255) String note,
            @NotEmpty @Size(max = 200)
            List<@NotNull @Valid Line> items) {}

    /** Lý do bắt buộc (từ chối / hủy / đóng phiếu...). */
    public record Reason(
            @NotBlank @Size(max = 255) String reason) {}

    /** Lý do không bắt buộc (hủy phiếu trả NCC); service tự kiểm loại phiếu nào vẫn cần lý do. */
    public record OptionalReason(@Size(max = 255) String reason) {}

    /**
     * Optional body of a confirm call. For a RECEIPT the client sends the "remaining on the purchase
     * order line" it displayed (keyed by source line id). When another receipt was confirmed in
     * between, the backend rejects with the fresh numbers instead of silently re-using the decision.
     */
    public record Confirm(java.util.Map<Integer, Integer> expectedRemaining) {}

    /**
     * Goods check of a receipt waiting for it: a scanned variant code {@code code} adds 1 to its line; or
     * {@code itemId} + {@code quantity} sets the count of a line (typed in, "bớt 1"). {@code over} =
     * the Owner accepts more than the receipt line.
     */
    public record Scan(
            @Size(max = 64) String code,
            @Positive Integer itemId,
            @Min(0) @Max(1000000) Integer quantity,
            Boolean over) {}

    /**
     * "Chốt nhận hàng": reason is required when the scanned counts differ from the receipt.
     * surplus: với dòng quét nhiều hơn phiếu, receipt_item_id -> BUY (mua thêm), GIFT (NCC tặng), RETURN (trả lại NCC).
     */
    // lost=true: nhập kho số đã đếm, phần thiếu là hàng mất trong cửa hàng (phiếu nhập và công nợ giữ nguyên)
    // places: kệ/tầng cho hàng vào kho (đủ số đã quét của từng màu/size)
    public record Receive(
            @Size(max = 255) String reason,
            java.util.Map<Integer, String> surplus,
            Boolean lost,
            @Size(max = 2000) List<@NotNull @Valid Place> places) {}

    /**
     * Màu/size vào kho được cất ở một tầng (kho không đếm số lượng theo tầng). photoKeys: ảnh thực tế tại
     * vị trí, không bắt buộc (lưu vào bảng media như ảnh vị trí ở sơ đồ kho).
     */
    public record Place(
            @NotNull @Positive Integer detailId,
            @NotNull @Positive Integer shelfId,
            @Size(max = 8)
            List<@Pattern(regexp = "[a-f0-9]{32}\\.(jpg|png|webp)") String> photoKeys) {
        public Place(Integer detailId, Integer shelfId) {
            this(detailId, shelfId, null);
        }
    }

    /**
     * One money/goods movement with a supplier. REFUND, DEBT_OFFSET, CREDIT_HOLD, EXCHANGE settle a
     * dispatched return (returnId); PAYMENT, DEBT_OFFSET and CREDIT_USE reduce the debt of a confirmed
     * purchase receipt (targetReceiptId). EXCHANGE takes itemId + quantity, its amount is computed.
     * date = day the money/decision happened (default today, never in the future).
     */
    public record Settlement(
            @NotBlank
            @Pattern(regexp = "PAYMENT|REFUND|DEBT_OFFSET|CREDIT_HOLD|CREDIT_USE|EXCHANGE")
            String type,
            @Positive Integer returnId,
            @Positive Integer targetReceiptId,
            @Positive Integer itemId,
            @Min(1) @Max(1000000) Integer quantity,
            @DecimalMin("1")
            @DecimalMax("999999999999")
            @Digits(integer = 12, fraction = 0)
            BigDecimal amount,
            @Pattern(regexp = "CASH|BANK_TRANSFER") String method,
            @Size(max = 255) String note,
            @PastOrPresent java.time.LocalDate date,
            @NotBlank
            @Pattern(regexp = "[a-f0-9-]{36}")
            String requestKey) {}

    /** Amount already paid on a receipt confirmed before payment tracking existed (declared by Owner). */
    public record PaymentBasis(
            @NotNull
            @DecimalMin("0")
            @DecimalMax("999999999999")
            @Digits(integer = 12, fraction = 0)
            BigDecimal paidBefore) {}

    /** Một màu/size tạo nhanh khi lập phiếu, giá bán không bắt buộc. */
    public record QuickVariant(
            @NotBlank @Size(max = 30) String color,
            @NotBlank @Size(max = 10) String size,
            // Optional: when given it is written to product_detail.price; empty leaves the price NULL.
            @DecimalMin("0")
            @DecimalMax("999999999999")
            @Digits(integer = 12, fraction = 0)
            BigDecimal salePrice) {}

    /**
     * Tạo nhanh sản phẩm mới ngay trong kho: danh mục, tên, mô tả, các màu/size.
     * allowSimilar = true: vẫn tạo dù có sản phẩm tên gần giống.
     */
    public record QuickProduct(
            @NotNull @Positive Integer categoryId,
            @NotBlank @Size(max = 200) String productName,
            @Size(max = 2000) String description,
            @NotEmpty @Size(max = 50) List<@NotNull @Valid QuickVariant> variants,
            Boolean allowSimilar) {}

    /** Thêm nhanh màu/size cho sản phẩm đã có. */
    public record QuickVariants(
            @NotEmpty @Size(max = 50) List<@NotNull @Valid QuickVariant> variants) {}

    /** Giá bán của một biến thể, nhập khi in tem. Bắt buộc, lớn hơn 0, số tiền VNĐ nguyên. */
    public record SalePrice(
            @NotNull @Positive Integer detailId,
            @NotNull
            @DecimalMin(value = "0", inclusive = false)
            @DecimalMax("999999999999")
            @Digits(integer = 12, fraction = 0)
            BigDecimal price) {}

    /** Nhiều giá bán cùng lúc (khi in tem). */
    public record SalePrices(@NotEmpty @Size(max = 500) List<@NotNull @Valid SalePrice> prices) {}

    /** Mã kệ: chữ (có dấu), số, dấu cách, - hoặc _; tối đa 100 ký tự (không tính dấu cách đầu/cuối). */
    public static final String RACK_CODE = "\\s*[\\p{L}\\p{M}\\p{N}_-][\\p{L}\\p{M}\\p{N} _-]{0,99}\\s*";
    public static final String RACK_CODE_MESSAGE ="Mã kệ tối đa 100 ký tự, chỉ gồm chữ, số, dấu cách, dấu - hoặc _.";

    /** Thêm / sửa kệ theo tọa độ: mã kệ, khu, tọa độ x, y trên sơ đồ, đang dùng hay ẩn. */
    public record Rack(
            @NotBlank
            @Pattern(regexp = RACK_CODE, message = RACK_CODE_MESSAGE)
            String code,
            @Size(max = 50) String zone,
            @NotNull @DecimalMin("0") @DecimalMax("1800")
            BigDecimal x,
            @NotNull @DecimalMin("0") @DecimalMax("1800")
            BigDecimal y,
            @NotNull Boolean active) {}

    /** Tạo Khu tạm: tên khu (không bắt buộc; để trống = "Khu tạm", "Khu tạm 2"...). */
    public record TempArea(
            @Size(max = 40, message = "Tên khu tạm tối đa 40 ký tự.")
            @Pattern(regexp = "|" + RACK_CODE, message = RACK_CODE_MESSAGE)
            String name) {}

    /**
     * Thêm / sửa kệ theo kệ mốc + hướng: KEEP (giữ chỗ), FIRST (kệ đầu tiên), RIGHT / LEFT / ABOVE / BELOW.
     */
    public record RelativeRack(
            @NotBlank
            @Pattern(regexp = RACK_CODE, message = RACK_CODE_MESSAGE)
            String code,
            @Size(max = 50) String zone,
            @NotNull Boolean active,
            @Positive Integer referenceRackId,
            @NotBlank
            @Pattern(regexp = "KEEP|FIRST|RIGHT|LEFT|ABOVE|BELOW")
            String direction) {}

    /** Thêm / sửa tầng: số tầng (1–10), trạng thái AVAILABLE / FULL / MAINTENANCE, đang dùng hay ẩn, tên. */
    public record Tier(
            @NotNull @Min(1) @Max(10) Integer number,
            @NotBlank
            @Pattern(regexp = "AVAILABLE|FULL|MAINTENANCE")
            String status,
            @NotNull Boolean active,
            // Tên tầng hiển thị (không bắt buộc); để trống = mã kệ + số tầng (vd A2).
            @Size(max = 50) String name) {}

    /** Sửa mô tả và ảnh của một vị trí hàng: mô tả, id ảnh giữ lại, khóa ảnh mới. */
    public record Metadata(
            @Size(max = 2000) String description,
            @Size(max = 8) List<@Positive Integer> keepImageIds,
            @Size(max = 8)
            List<@Pattern(regexp = "[a-f0-9]{32}\\.(jpg|png|webp)") String> photoKeys) {}

    /**
     * Xếp / chuyển hàng: màu/size, tầng nguồn (null = xếp mới), tầng đích (null = bỏ khỏi tầng nguồn),
     * mô tả, ảnh, requestKey chống bấm trùng.
     */
    public record Move(
            @NotNull @Positive Integer detailId,
            @Positive Integer fromLocationId,
            @Positive Integer toShelfId,
            @Size(max = 2000) String description,
            @Size(max = 8)
            List<@Pattern(regexp = "[a-f0-9]{32}\\.(jpg|png|webp)") String> photoKeys,
            @NotBlank
            @Pattern(regexp = "[a-f0-9-]{36}")
            String requestKey) {}

    /** Stock count line: one variant (kho đếm theo tổng của màu/size, không theo kệ). */
    public record CountLine(
            @NotNull @Positive Integer detailId,
            @NotNull @Min(0) @Max(1000000) Integer counted,
            @Pattern(regexp = "COUNT_ERROR|DAMAGED|LOST|FOUND|MISSING_DOCUMENT|UNKNOWN_SURPLUS") String reason,
            @Size(max = 255) String note) {}

    /** Phiếu kiểm kê: ghi chú, các dòng đếm, requestKey chống gửi trùng. */
    public record Count(
            @Size(max = 255) String note,
            @NotNull @Size(min = 1, max = 500) List<@Valid @NotNull CountLine> lines,
            @Pattern(regexp = "[a-f0-9-]{36}") String requestKey) {}

    /** Ngưỡng tối thiểu của một biến thể: 0 .. MAX_THRESHOLD (null = bỏ ngưỡng). */
    public static final int MAX_THRESHOLD = 1_000_000;
    public static final String THRESHOLD_RANGE_MESSAGE = "Ngưỡng tối thiểu phải từ 0 đến 1.000.000.";

    /** Ngưỡng tồn tối thiểu của một màu/size (null = bỏ ngưỡng). */
    public record Threshold(
            @Min(value = 0, message = THRESHOLD_RANGE_MESSAGE)
            @Max(value = MAX_THRESHOLD, message = THRESHOLD_RANGE_MESSAGE)
            Integer min) {}

    /** Tạo mã vạch cho các màu/size được chọn. */
    public record BarcodeGenerate(@Size(max = 500) List<@Positive Integer> detailIds) {}
}
