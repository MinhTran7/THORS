package com.thors.module.warehouse.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.math.BigDecimal;
import java.util.List;

public final class WarehouseRequests {
    private WarehouseRequests() {}

    public record Line(
            @NotNull @Positive Integer detailId,
            @NotNull @Min(1) @Max(1000000) Integer quantity,
            @NotNull
            @DecimalMin("0")
            @DecimalMax("999999999999")
            @Digits(integer = 12, fraction = 0)
            BigDecimal unitPrice,
            @Positive Integer sourceItemId) {}

    public record Document(
            @NotBlank
            @Pattern(regexp = "PURCHASE_ORDER|RECEIPT|SUPPLIER_RETURN")
            String type,
            @Positive Integer sourceId,
            @Size(max = 200) String manufacturer,
            @Size(max = 255) String note,
            @NotEmpty @Size(max = 200)
            List<@NotNull @Valid Line> items) {}

    public record Reason(
            @NotBlank @Size(max = 255) String reason) {}

    /**
     * Optional body of a confirm call. For a RECEIPT the client sends the "remaining on the purchase
     * order line" it displayed (keyed by source line id). When another receipt was confirmed in
     * between, the backend rejects with the fresh numbers instead of silently re-using the decision.
     */
    public record Confirm(
            java.util.Map<Integer, Integer> expectedRemaining,
            @Size(max = 2000) List<@NotNull @Valid Pick> picks) {}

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

    /** Một phần hàng vào kho được đặt lên một tầng: màu/size, tầng, số lượng. */
    public record Place(
            @NotNull @Positive Integer detailId,
            @NotNull @Positive Integer shelfId,
            @NotNull @Min(1) @Max(1000000) Integer quantity) {}

    /**
     * SUPPLIER_RETURN dispatch: how many units of one return line are physically taken from one
     * product_location (locationId) or from the not-yet-placed stock (locationId = null).
     */
    public record Pick(
            @NotNull @Positive Integer itemId,
            @Positive Integer locationId,
            @NotNull @Min(1) @Max(1000000) Integer quantity) {}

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

    public record QuickVariant(
            @NotBlank @Size(max = 30) String color,
            @NotBlank @Size(max = 10) String size,
            // Optional: when given it is written to product_detail.price; empty leaves the price NULL.
            @DecimalMin("0")
            @DecimalMax("999999999999")
            @Digits(integer = 12, fraction = 0)
            BigDecimal salePrice) {}

    public record QuickProduct(
            @NotNull @Positive Integer categoryId,
            @NotBlank @Size(max = 200) String productName,
            @Size(max = 2000) String description,
            @NotEmpty @Size(max = 50) List<@NotNull @Valid QuickVariant> variants,
            Boolean allowSimilar) {}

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

    public record SalePrices(@NotEmpty @Size(max = 500) List<@NotNull @Valid SalePrice> prices) {}

    /** Mã kệ: chữ (có dấu), số, dấu cách, - hoặc _; tối đa 100 ký tự (không tính dấu cách đầu/cuối). */
    public static final String RACK_CODE = "\\s*[\\p{L}\\p{M}\\p{N}_-][\\p{L}\\p{M}\\p{N} _-]{0,99}\\s*";
    public static final String RACK_CODE_MESSAGE ="Mã kệ tối đa 100 ký tự, chỉ gồm chữ, số, dấu cách, dấu - hoặc _.";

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

    public record Tier(
            @NotNull @Min(1) @Max(10) Integer number,
            @NotBlank
            @Pattern(regexp = "AVAILABLE|FULL|MAINTENANCE")
            String status,
            @NotNull Boolean active,
            // Tên tầng hiển thị (không bắt buộc); để trống = mã kệ + số tầng (vd A2).
            @Size(max = 50) String name) {}

    public record Metadata(
            @Size(max = 2000) String description,
            @Size(max = 8) List<@Positive Integer> keepImageIds,
            @Size(max = 8)
            List<@Pattern(regexp = "[a-f0-9]{32}\\.(jpg|png|webp)") String> photoKeys) {}

    public record Move(
            @NotNull @Positive Integer detailId,
            @Positive Integer fromLocationId,
            @Positive Integer toShelfId,
            @NotNull @Min(1) @Max(1000000) Integer quantity,
            @Size(max = 2000) String description,
            @Size(max = 8)
            List<@Pattern(regexp = "[a-f0-9]{32}\\.(jpg|png|webp)") String> photoKeys,
            @NotBlank
            @Pattern(regexp = "[a-f0-9-]{36}")
            String requestKey) {}

    /** Stock count line: one variant at one location (locationId null = unplaced part). */
    public record CountLine(
            @NotNull @Positive Integer detailId,
            @Positive Integer locationId,
            @NotNull @Min(0) @Max(1000000) Integer counted,
            @Pattern(regexp = "COUNT_ERROR|DAMAGED|LOST|FOUND|MISSING_DOCUMENT") String reason,
            @Size(max = 255) String note) {}

    public record Count(
            @Size(max = 255) String note,
            @NotNull @Size(min = 1, max = 500) List<@Valid @NotNull CountLine> lines,
            @Pattern(regexp = "[a-f0-9-]{36}") String requestKey) {}

    public record Threshold(@Min(0) @Max(1000000) Integer min) {}

    public record BarcodeGenerate(@Size(max = 500) List<@Positive Integer> detailIds) {}

    /** Báo {@code quantity} chiếc lỗi của biến thể có mã chung {@code code}. source: SUPPLIER / WAREHOUSE / CUSTOMER. */
    public record DefectReport(
            @NotBlank @Size(max = 40) String code,
            @NotNull @Min(1) @Max(1000) Integer quantity,
            @NotNull @Size(min = 1, max = 20) List<@NotBlank @Size(max = 60) String> types,
            @Size(max = 500) String description,
            @NotBlank @Pattern(regexp = "SUPPLIER|WAREHOUSE|CUSTOMER") String source,
            @Size(max = 8) List<@NotBlank @Size(max = 40) String> photoKeys) {}

    public record DefectResolve(@Size(max = 255) String note) {}
}
