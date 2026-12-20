package com.thors.module.warehouse.controller;

import com.thors.module.warehouse.service.WarehouseBarcodes;
import com.thors.module.warehouse.service.WarehouseCatalog;
import com.thors.module.warehouse.service.WarehouseCounts;
import com.thors.module.warehouse.service.WarehouseDocuments;
import com.thors.module.warehouse.service.WarehouseReceiving;
import com.thors.module.warehouse.service.WarehouseInventory;
import com.thors.module.warehouse.service.WarehouseLayout;
import com.thors.module.warehouse.service.WarehouseOrders;
import com.thors.module.warehouse.service.WarehousePhotos;
import com.thors.module.warehouse.service.WarehousePolicy;
import com.thors.module.warehouse.service.WarehouseSettlements;

import com.thors.module.warehouse.dto.WarehouseRequests.*;
import com.thors.security.SessionAccess;
import jakarta.validation.Valid;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

/**
 * CỬA VÀO CỦA KHO: mọi API /api/warehouse/** (frontend: features/warehouse/...).
 * Chỉ chủ cửa hàng (OWNER) và thành viên gia đình (FAMILY_MEMBER) gọi được (SecurityConfig);
 * việc nào chỉ chủ cửa hàng làm được thì WarehousePolicy trong từng service kiểm tra thêm.
 * Controller lấy người đang đăng nhập (SessionAccess.current) rồi chuyển việc cho service:
 *   - Tồn kho, thẻ kho, ngưỡng tối thiểu    → WarehouseInventory
 *   - Kiểm kê                                → WarehouseCounts
 *   - Đơn đặt hàng, nhà cung cấp             → WarehouseOrders
 *   - Phiếu đặt / nhập / trả nhà cung cấp    → WarehouseDocuments (+ WarehouseReceiving khi nhận hàng)
 *   - Thanh toán / công nợ nhà cung cấp      → WarehouseSettlements
 *   - Kệ, tầng, vị trí hàng, thông báo kho   → WarehouseLayout
 *   - Tạo nhanh sản phẩm, giá bán            → WarehouseCatalog
 *   - Mã vạch                                → WarehouseBarcodes
 *   - Ảnh                                    → WarehousePhotos
 */
@RestController
@RequestMapping("/api/warehouse")
public class WarehouseController {
    private final SessionAccess sessions;
    private final WarehouseDocuments docs;
    private final WarehouseLayout layout;
    private final WarehousePhotos photos;
    private final WarehousePolicy policy;
    private final WarehouseBarcodes barcodes;
    private final WarehouseOrders orders;
    private final WarehouseCatalog catalog;
    private final WarehouseSettlements settlements;
    private final WarehouseInventory inventory;
    private final WarehouseCounts counts;
    // Nhập kho kèm xếp kệ bắt buộc. null = cách cũ (chỉ dùng khi test tự dựng controller).
    private final WarehouseReceiving receiving;

    /** Tạo controller trong Spring với đủ các service kho. */
    @org.springframework.beans.factory.annotation.Autowired
    public WarehouseController(
            SessionAccess sessions,
            WarehouseDocuments docs,
            WarehouseLayout layout,
            WarehousePhotos photos,
            WarehousePolicy policy,
            WarehouseBarcodes barcodes,
            WarehouseOrders orders,
            WarehouseCatalog catalog,
            WarehouseSettlements settlements,
            WarehouseInventory inventory,
            WarehouseCounts counts,
            WarehouseReceiving receiving) {
        this.sessions = sessions;
        this.docs = docs;
        this.layout = layout;
        this.photos = photos;
        this.policy = policy;
        this.barcodes = barcodes;
        this.orders = orders;
        this.catalog = catalog;
        this.settlements = settlements;
        this.inventory = inventory;
        this.counts = counts;
        this.receiving = receiving;
    }

    /** Bản cũ không có WarehouseReceiving; chỉ dùng khi test tự dựng controller (receiving = null). */
    public WarehouseController(
            SessionAccess sessions,
            WarehouseDocuments docs,
            WarehouseLayout layout,
            WarehousePhotos photos,
            WarehousePolicy policy,
            WarehouseBarcodes barcodes,
            WarehouseOrders orders,
            WarehouseCatalog catalog,
            WarehouseSettlements settlements,
            WarehouseInventory inventory,
            WarehouseCounts counts) {
        this.sessions = sessions;
        this.docs = docs;
        this.layout = layout;
        this.photos = photos;
        this.policy = policy;
        this.barcodes = barcodes;
        this.orders = orders;
        this.catalog = catalog;
        this.settlements = settlements;
        this.inventory = inventory;
        this.counts = counts;
        this.receiving = null;
    }

    /**
     * GET /api/warehouse/inventory — danh sách tồn kho theo màu/size, có lọc, sắp xếp, phân trang (InventoryPage).
     *
     * @param q          từ khóa (tên, mã, mã vạch)
     * @param color      lọc màu
     * @param size       lọc size
     * @param categoryId lọc danh mục
     * @param shelfId    lọc kệ / tầng đang để hàng
     * @param state      lọc tình trạng tồn (vd sắp hết, hết hàng)
     * @param slowDays   lọc hàng bán chậm: không bán được trong số ngày này
     * @param sort       cách sắp xếp
     * @param page       trang (từ 0)
     * @param pageSize   số dòng mỗi trang
     * @param all        true = lấy hết, không phân trang (xuất Excel)
     * @param group      true = gom theo sản phẩm
     * @return danh sách tồn kho kèm số liệu tổng
     */
    @GetMapping("/inventory")
    public Object inventory(
            @RequestParam(required = false) String q,
            @RequestParam(required = false) String color,
            @RequestParam(required = false) String size,
            @RequestParam(required = false) Integer categoryId,
            @RequestParam(required = false) Integer shelfId,
            @RequestParam(required = false) String state,
            @RequestParam(required = false) Integer slowDays,
            @RequestParam(required = false) String sort,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int pageSize,
            @RequestParam(defaultValue = "false") boolean all,
            @RequestParam(defaultValue = "false") boolean group) {
        return inventory.list(
                sessions.current(), q, color, size, categoryId, shelfId, state, slowDays, sort, page, pageSize, all, group);
    }

    /**
     * GET /api/warehouse/inventory/report — báo cáo nhập - xuất - tồn trong khoảng ngày (ReportPage).
     *
     * @param from       từ ngày
     * @param to         đến ngày
     * @param q          từ khóa
     * @param categoryId lọc danh mục
     * @param onlyMoving true = chỉ lấy mặt hàng có phát sinh trong kỳ
     * @return số liệu báo cáo
     */
    @GetMapping("/inventory/report")
    public Object inventoryReport(
            @RequestParam @org.springframework.format.annotation.DateTimeFormat(iso = org.springframework.format.annotation.DateTimeFormat.ISO.DATE) java.time.LocalDate from,
            @RequestParam @org.springframework.format.annotation.DateTimeFormat(iso = org.springframework.format.annotation.DateTimeFormat.ISO.DATE) java.time.LocalDate to,
            @RequestParam(required = false) String q,
            @RequestParam(required = false) Integer categoryId,
            @RequestParam(defaultValue = "false") boolean onlyMoving) {
        return inventory.report(sessions.current(), from, to, q, categoryId, onlyMoving);
    }

    /**
     * GET /api/warehouse/inventory/{detail} — chi tiết tồn kho một màu/size (InventoryDetail).
     *
     * @param detail id màu/size (product_detail)
     * @return thông tin tồn, vị trí, ngưỡng tối thiểu...
     */
    @GetMapping("/inventory/{detail}")
    public Object inventoryDetail(@PathVariable int detail) {
        return inventory.detail(sessions.current(), detail);
    }

    /**
     * POST /api/warehouse/inventory/{detail}/delete — xóa mềm một màu/size (status = DELETED), không xóa khỏi DB.
     *
     * @param detail id màu/size
     * @return kết quả
     */
    @PostMapping("/inventory/{detail}/delete")
    public Object deleteVariant(@PathVariable int detail) {
        return inventory.deleteVariant(sessions.current(), detail);
    }

    /**
     * PUT /api/warehouse/inventory/{detail}/threshold — đặt ngưỡng tồn tối thiểu (dưới ngưỡng thì báo sắp hết).
     *
     * @param detail id màu/size
     * @param r      { min }
     * @return kết quả
     */
    @PutMapping("/inventory/{detail}/threshold")
    public Object threshold(@PathVariable int detail, @Valid @RequestBody Threshold r) {
        return inventory.threshold(sessions.current(), detail, r.min());
    }

    /**
     * GET /api/warehouse/counts — danh sách phiếu kiểm kê (CountsPage).
     *
     * @param detail chỉ lấy phiếu có màu/size này; null = tất cả
     * @return danh sách phiếu
     */
    @GetMapping("/counts")
    public Object counts(@RequestParam(required = false) Integer detail) {
        return counts.list(sessions.current(), detail);
    }

    /**
     * GET /api/warehouse/counts/recoverable — màu/size còn hàng đã báo mất chưa tìm lại (id màu/size → số cái),
     * dùng cho lý do "Tìm lại hàng đã báo mất" khi kiểm kê đếm dư.
     *
     * @return bảng id màu/size → số cái
     */
    @GetMapping("/counts/recoverable")
    public Object countRecoverable() {
        return counts.recoverable(sessions.current());
    }

    /**
     * GET /api/warehouse/counts/{id} — chi tiết một phiếu kiểm kê.
     *
     * @param id id phiếu
     * @return phiếu và các dòng đếm
     */
    @GetMapping("/counts/{id}")
    public Object count(@PathVariable int id) {
        return counts.detail(sessions.current(), id);
    }

    /**
     * POST /api/warehouse/counts — tạo phiếu kiểm kê nháp.
     *
     * @param r các dòng đếm (màu/size, số đếm được, lý do lệch)
     * @return phiếu vừa tạo
     */
    @PostMapping("/counts")
    public Object createCount(@Valid @RequestBody Count r) {
        return counts.create(sessions.current(), r);
    }

    /**
     * PUT /api/warehouse/counts/{id} — sửa phiếu kiểm kê còn nháp.
     *
     * @param id id phiếu
     * @param r  các dòng đếm mới
     * @return phiếu sau khi sửa
     */
    @PutMapping("/counts/{id}")
    public Object editCount(@PathVariable int id, @Valid @RequestBody Count r) {
        return counts.edit(sessions.current(), id, r);
    }

    /**
     * POST /api/warehouse/counts/{id}/submit — gửi phiếu kiểm kê cho chủ cửa hàng xác nhận.
     *
     * @param id id phiếu
     * @return phiếu sau khi gửi
     */
    @PostMapping("/counts/{id}/submit")
    public Object submitCount(@PathVariable int id) {
        return counts.submit(sessions.current(), id);
    }

    /**
     * POST /api/warehouse/counts/{id}/confirm — chủ cửa hàng xác nhận kiểm kê: tồn kho = số đếm được
     * (mỗi dòng lệch ghi một dòng điều chỉnh trên thẻ kho).
     *
     * @param id id phiếu
     * @return phiếu sau khi xác nhận
     */
    @PostMapping("/counts/{id}/confirm")
    public Object confirmCount(@PathVariable int id) {
        return counts.confirm(sessions.current(), id);
    }

    /**
     * POST /api/warehouse/counts/{id}/reject — chủ cửa hàng từ chối phiếu kiểm kê (bắt buộc lý do).
     *
     * @param id id phiếu
     * @param r  { reason }
     * @return phiếu sau khi từ chối
     */
    @PostMapping("/counts/{id}/reject")
    public Object rejectCount(@PathVariable int id, @Valid @RequestBody Reason r) {
        return counts.end(sessions.current(), id, "reject", r.reason());
    }

    /**
     * POST /api/warehouse/counts/{id}/cancel — hủy phiếu kiểm kê (lý do không bắt buộc).
     *
     * @param id id phiếu
     * @param r  { reason } hoặc không gửi
     * @return phiếu sau khi hủy
     */
    @PostMapping("/counts/{id}/cancel")
    public Object cancelCount(@PathVariable int id, @Valid @RequestBody(required = false) OptionalReason r) {
        return counts.end(sessions.current(), id, "cancel", r == null ? null : r.reason());
    }

    /**
     * GET /api/warehouse/orders — danh sách đơn đặt hàng nhà cung cấp, có lọc và phân trang (OrdersPage).
     *
     * @param q        từ khóa
     * @param status   lọc trạng thái phiếu
     * @param progress lọc tiến độ nhận hàng
     * @param state    lọc tình trạng tổng hợp
     * @param supplier lọc nhà cung cấp
     * @param page     trang (từ 0)
     * @param size     số dòng mỗi trang
     * @return một trang đơn đặt hàng
     */
    @GetMapping("/orders")
    public Object orders(
            @RequestParam(required = false) String q,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String progress,
            @RequestParam(required = false) String state,
            @RequestParam(required = false) String supplier,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {
        return orders.list(sessions.current(), q, status, progress, state, supplier, page, size);
    }

    /**
     * GET /api/warehouse/orders/{id} — chi tiết đơn đặt hàng: từng dòng đã đặt / đã nhận / còn thiếu (OrderDetail).
     *
     * @param id id đơn
     * @return đơn và các dòng
     */
    @GetMapping("/orders/{id}")
    public Object order(@PathVariable int id) {
        return orders.detail(sessions.current(), id);
    }

    /**
     * GET /api/warehouse/suppliers — danh sách nhà cung cấp kèm số liệu (SuppliersPage).
     *
     * @return danh sách nhà cung cấp
     */
    @GetMapping("/suppliers")
    public Object suppliers() {
        return orders.suppliers(sessions.current());
    }

    /**
     * GET /api/warehouse/order-variants — chọn màu/size khi lập đơn đặt hàng (VariantPicker).
     *
     * @param supplier       nhà cung cấp đang đặt
     * @param scope          history = mẫu đã từng đặt của nhà cung cấp này; khác = mọi mẫu
     * @param q              từ khóa
     * @param categoryId     lọc danh mục
     * @param excludeOrderId bỏ các mẫu đã có trong đơn này
     * @param page           trang (từ 0)
     * @param size           số dòng mỗi trang
     * @return một trang màu/size
     */
    @GetMapping("/order-variants")
    public Object orderVariants(
            @RequestParam(required = false) String supplier,
            @RequestParam(defaultValue = "history") String scope,
            @RequestParam(required = false) String q,
            @RequestParam(required = false) Integer categoryId,
            @RequestParam(required = false) Integer excludeOrderId,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "10") int size) {
        return orders.variants(sessions.current(), supplier, scope, q, categoryId, excludeOrderId, page, size);
    }

    /**
     * GET /api/warehouse/catalog/similar — tìm sản phẩm tên gần giống, để cảnh báo trước khi tạo nhanh sản phẩm trùng.
     *
     * @param name tên sản phẩm định tạo
     * @return các sản phẩm gần giống
     */
    @GetMapping("/catalog/similar")
    public Object similarProducts(@RequestParam String name) {
        return catalog.similar(sessions.current(), name);
    }

    /**
     * POST /api/warehouse/catalog/products — tạo nhanh sản phẩm ngay khi lập phiếu kho (QuickCreateDialog).
     *
     * @param r thông tin sản phẩm và các màu/size
     * @return sản phẩm vừa tạo
     */
    @PostMapping("/catalog/products")
    public Object quickProduct(@Valid @RequestBody QuickProduct r) {
        return catalog.createProduct(sessions.current(), r);
    }

    /**
     * POST /api/warehouse/catalog/products/{id}/variants — thêm nhanh màu/size cho sản phẩm có sẵn.
     *
     * @param id id sản phẩm
     * @param r  các màu/size mới
     * @return các màu/size vừa thêm
     */
    @PostMapping("/catalog/products/{id}/variants")
    public Object quickVariants(@PathVariable int id, @Valid @RequestBody QuickVariants r) {
        return catalog.addVariants(sessions.current(), id, r);
    }

    /** Owner nhập giá bán cho các mẫu chưa có giá, ngay trong hộp thoại in tem. */
    @PatchMapping("/catalog/prices")
    public Object salePrices(@Valid @RequestBody SalePrices r) {
        return catalog.setSalePrices(sessions.current(), r);
    }

    /**
     * POST /api/warehouse/documents/{id}/copy — sao chép đơn đặt hàng thành phiếu nháp mới của người bấm.
     *
     * @param id id đơn gốc
     * @return phiếu nháp mới
     */
    @PostMapping("/documents/{id}/copy")
    public Object copy(@PathVariable int id) {
        return docs.copy(sessions.current(), id);
    }

    /**
     * GET /api/warehouse/snapshot — toàn bộ dữ liệu kho cho các trang kho: kệ, tầng, vị trí hàng, phiếu...
     * (WarehouseContext ở frontend tải một lần rồi dùng chung).
     *
     * @return dữ liệu kho
     */
    @GetMapping("/snapshot")
    public Object snapshot() {
        return layout.snapshot(sessions.current());
    }

    /** Codes only for variants without one; optionally limited to the selected variant ids. */
    @PostMapping("/barcodes/generate")
    public Object generateBarcodes(@Valid @RequestBody(required = false) BarcodeGenerate r) {
        return barcodes.generate(sessions.current(), r == null ? null : r.detailIds());
    }

    /**
     * GET /api/warehouse/barcodes/lookup — tra mã vạch quét được ra màu/size.
     *
     * @param code mã vạch
     * @return màu/size khớp mã
     */
    @GetMapping("/barcodes/lookup")
    public Object lookupBarcode(@RequestParam String code) {
        return barcodes.lookup(sessions.current(), code);
    }

    /**
     * GET /api/warehouse/documents — danh sách phiếu kho (đặt hàng, nhập hàng, trả nhà cung cấp) (DocumentsPage).
     *
     * @return danh sách phiếu
     */
    @GetMapping("/documents")
    public Object documents() {
        return docs.list(sessions.current());
    }

    /**
     * POST /api/warehouse/documents — tạo phiếu kho nháp (đặt hàng, nhập hàng hoặc trả nhà cung cấp).
     *
     * @param r loại phiếu, nhà cung cấp, các dòng hàng
     * @return phiếu vừa tạo
     */
    @PostMapping("/documents")
    public Object create(@Valid @RequestBody Document r) {
        return docs.create(sessions.current(), r);
    }

    /**
     * PUT /api/warehouse/documents/{id} — sửa phiếu còn nháp.
     *
     * @param id id phiếu
     * @param r  nội dung mới
     * @return phiếu sau khi sửa
     */
    @PutMapping("/documents/{id}")
    public Object edit(
            @PathVariable int id,
            @Valid @RequestBody Document r) {
        return docs.edit(sessions.current(), id, r);
    }

    /**
     * POST /api/warehouse/documents/{id}/submit — gửi phiếu cho chủ cửa hàng xác nhận.
     *
     * @param id id phiếu
     * @return phiếu sau khi gửi
     */
    @PostMapping("/documents/{id}/submit")
    public Object submit(@PathVariable int id) {
        return docs.submit(sessions.current(), id);
    }

    /**
     * POST /api/warehouse/documents/{id}/confirm — chủ cửa hàng xác nhận phiếu:
     * đơn đặt hàng → CONFIRMED; phiếu nhập → "Chờ kiểm hàng" (chưa cộng tồn); trả nhà cung cấp → xuất trả (trừ tồn).
     *
     * @param id id phiếu
     * @param r  { expectedRemaining } số còn thiếu của đơn mà màn hình đang thấy; đơn đã đổi thì chặn để tải lại
     * @return phiếu sau khi xác nhận
     */
    @PostMapping("/documents/{id}/confirm")
    public Object confirm(
            @PathVariable int id,
            @Valid @RequestBody(required = false) Confirm r) {
        return docs.confirm(sessions.current(), id, r == null ? null : r.expectedRemaining());
    }

    /** Goods check of a receipt waiting for it ("Chờ kiểm hàng"): one scanned label or a typed count. */
    @PostMapping("/documents/{id}/scan")
    public Object scan(@PathVariable int id, @Valid @RequestBody Scan r) {
        return docs.scan(sessions.current(), id, r);
    }

    /** "Chốt nhận hàng": stock increases by the scanned quantities only. */
    @PostMapping("/documents/{id}/receive")
    public Object receive(@PathVariable int id, @Valid @RequestBody(required = false) Receive r) {
        // Bắt buộc chọn kệ/tầng cho đủ số nhập kho; nhập kho và xếp kệ ghi cùng lúc
        if (receiving != null)
            return receiving.receive(
                    sessions.current(),
                    id,
                    r == null ? null : r.reason(),
                    r == null ? null : r.surplus(),
                    r != null && Boolean.TRUE.equals(r.lost()),
                    r == null ? null : r.places());
        return docs.receive(
                sessions.current(),
                id,
                r == null ? null : r.reason(),
                r == null ? null : r.surplus(),
                r != null && Boolean.TRUE.equals(r.lost()));
    }

    /** Owner approves a supplier return (waits for dispatch; stock unchanged). */
    @PostMapping("/documents/{id}/approve")
    public Object approve(@PathVariable int id) {
        return docs.approve(sessions.current(), id);
    }

    /** Refunds, debt offsets, held/used credit and exchanges touching a return or a receipt. */
    @GetMapping("/documents/{id}/settlements")
    public Object documentSettlements(@PathVariable int id) {
        return settlements.forDocument(sessions.current(), id);
    }

    /**
     * POST /api/warehouse/settlements — ghi một lần thanh toán / hoàn tiền / cấn trừ công nợ với nhà cung cấp.
     *
     * @param r số tiền, loại, phiếu liên quan
     * @return dòng thanh toán vừa ghi
     */
    @PostMapping("/settlements")
    public Object settle(@Valid @RequestBody Settlement r) {
        return settlements.record(sessions.current(), r);
    }

    /**
     * POST /api/warehouse/settlements/{id}/void — hủy một dòng thanh toán đã ghi (bắt buộc lý do).
     *
     * @param id id dòng thanh toán
     * @param r  { reason }
     * @return kết quả
     */
    @PostMapping("/settlements/{id}/void")
    public Object voidSettlement(@PathVariable int id, @Valid @RequestBody Reason r) {
        return settlements.voidEntry(sessions.current(), id, r.reason());
    }

    /**
     * POST /api/warehouse/documents/{id}/payment-basis — khai báo phiếu nhập đã trả tiền trước hay chưa.
     *
     * @param id id phiếu nhập
     * @param r  { paidBefore }
     * @return phiếu sau khi khai báo
     */
    @PostMapping("/documents/{id}/payment-basis")
    public Object paymentBasis(@PathVariable int id, @Valid @RequestBody PaymentBasis r) {
        return settlements.declareBasis(sessions.current(), id, r.paidBefore());
    }

    /**
     * GET /api/warehouse/supplier-credits — tiền nhà cung cấp đang nợ lại cửa hàng (có thể cấn trừ lần sau).
     *
     * @return số dư theo nhà cung cấp
     */
    @GetMapping("/supplier-credits")
    public Object supplierCredits() {
        return settlements.credits(sessions.current());
    }

    /**
     * GET /api/warehouse/documents/{id}/history — lịch sử thao tác trên phiếu (DocumentHistory).
     *
     * @param id id phiếu
     * @return các thao tác theo thời gian
     */
    @GetMapping("/documents/{id}/history")
    public Object documentHistory(@PathVariable int id) {
        return docs.history(sessions.current(), id);
    }

    /**
     * POST /api/warehouse/documents/{id}/reject — chủ cửa hàng từ chối phiếu (bắt buộc lý do).
     *
     * @param id id phiếu
     * @param r  { reason }
     * @return phiếu sau khi từ chối
     */
    @PostMapping("/documents/{id}/reject")
    public Object reject(
            @PathVariable int id,
            @Valid @RequestBody Reason r) {
        return docs.end(sessions.current(), id, "reject", r.reason());
    }

    /**
     * POST /api/warehouse/documents/{id}/cancel — hủy phiếu (trả nhà cung cấp không cần lý do).
     *
     * @param id id phiếu
     * @param r  { reason } hoặc không gửi
     * @return phiếu sau khi hủy
     */
    @PostMapping("/documents/{id}/cancel")
    public Object cancel(
            @PathVariable int id,
            @Valid @RequestBody(required = false) OptionalReason r) {
        return docs.end(sessions.current(), id, "cancel", r == null ? null : r.reason());
    }

    /**
     * POST /api/warehouse/documents/{id}/close — đóng đơn đặt hàng đã xác nhận, không chờ nhận phần còn thiếu nữa
     * (bắt buộc lý do).
     *
     * @param id id đơn
     * @param r  { reason }
     * @return đơn sau khi đóng
     */
    @PostMapping("/documents/{id}/close")
    public Object close(
            @PathVariable int id,
            @Valid @RequestBody Reason r) {
        return docs.end(sessions.current(), id, "close", r.reason());
    }

    /**
     * POST /api/warehouse/racks — tạo kệ mới (vị trí, kích thước, số tầng).
     *
     * @param r thông tin kệ
     * @return kệ vừa tạo
     */
    @PostMapping("/racks")
    public Object rack(@Valid @RequestBody Rack r) {
        return layout.saveRack(sessions.current(), null, r);
    }

    /**
     * PUT /api/warehouse/racks/{id} — sửa kệ.
     *
     * @param id id kệ
     * @param r  thông tin kệ mới
     * @return kệ sau khi sửa
     */
    @PutMapping("/racks/{id}")
    public Object rack(
            @PathVariable int id,
            @Valid @RequestBody Rack r) {
        return layout.saveRack(sessions.current(), id, r);
    }

    /** Xóa kệ (chỉ chủ cửa hàng, kệ không còn hàng). */
    @DeleteMapping("/racks/{id}")
    public Object deleteRack(@PathVariable int id) {
        return layout.deleteRack(sessions.current(), id);
    }

    /** Xóa tầng (chỉ chủ cửa hàng, tầng không còn hàng). */
    @DeleteMapping("/racks/{rack}/tiers/{id}")
    public Object deleteTier(
            @PathVariable int rack,
            @PathVariable int id) {
        return layout.deleteTier(sessions.current(), rack, id);
    }

    /**
     * POST /api/warehouse/racks/{rack}/tiers — thêm tầng cho kệ.
     *
     * @param rack id kệ
     * @param r    thông tin tầng
     * @return tầng vừa tạo
     */
    @PostMapping("/racks/{rack}/tiers")
    public Object tier(
            @PathVariable int rack,
            @Valid @RequestBody Tier r) {
        return layout.saveTier(sessions.current(), rack, null, r);
    }

    /**
     * POST /api/warehouse/racks/relative — tạo kệ đặt cạnh một kệ có sẵn (vị trí tính theo kệ kia).
     *
     * @param r kệ mốc, hướng, kích thước
     * @return kệ vừa tạo
     */
    @PostMapping("/racks/relative")
    public Object relativeRack(
            @Valid @RequestBody RelativeRack r) {
        return layout.saveRelativeRack(sessions.current(), null, r);
    }

    /**
     * PUT /api/warehouse/racks/{id}/relative — đặt lại vị trí kệ theo một kệ mốc.
     *
     * @param id id kệ
     * @param r  kệ mốc, hướng, kích thước
     * @return kệ sau khi sửa
     */
    @PutMapping("/racks/{id}/relative")
    public Object relativeRack(
            @PathVariable int id,
            @Valid @RequestBody RelativeRack r) {
        return layout.saveRelativeRack(sessions.current(), id, r);
    }

    /** Tạo Khu tạm (chỗ để hàng ngoài kệ khi kho đầy). */
    @PostMapping("/racks/temporary")
    public Object temporaryArea(@Valid @RequestBody(required = false) TempArea r) {
        return layout.createTemporaryArea(sessions.current(), r == null ? null : r.name());
    }

    /**
     * POST /api/warehouse/racks/tidy — tự xếp lại các kệ cho gọn trên sơ đồ kho.
     *
     * @return bố cục kho sau khi xếp
     */
    @PostMapping("/racks/tidy")
    public Object tidyRacks() {
        return layout.tidyRacks(sessions.current());
    }

    /**
     * PUT /api/warehouse/racks/{rack}/tiers/{id} — sửa tầng của kệ.
     *
     * @param rack id kệ
     * @param id   id tầng
     * @param r    thông tin tầng mới
     * @return tầng sau khi sửa
     */
    @PutMapping("/racks/{rack}/tiers/{id}")
    public Object tier(
            @PathVariable int rack,
            @PathVariable int id,
            @Valid @RequestBody Tier r) {
        return layout.saveTier(sessions.current(), rack, id, r);
    }

    /**
     * POST /api/warehouse/moves — xếp hàng lên kệ / chuyển hàng sang kệ khác
     * (thành viên gia đình gửi yêu cầu, chủ cửa hàng làm trực tiếp).
     *
     * @param r màu/size, nơi đi, nơi đến
     * @return kết quả
     */
    @PostMapping("/moves")
    public Object move(@Valid @RequestBody Move r) {
        return layout.move(sessions.current(), r);
    }

    /** Chủ cửa hàng xác nhận yêu cầu xếp / chuyển / sửa mô tả - ảnh của Family. */
    @PostMapping("/locations/{id}/request/approve")
    public Object approveLocationRequest(@PathVariable int id) {
        return layout.approveRequest(sessions.current(), id);
    }

    /** Hủy yêu cầu (chủ cửa hàng hoặc người gửi), không cần lý do. */
    @PostMapping("/locations/{id}/request/cancel")
    public Object cancelLocationRequest(@PathVariable int id) {
        return layout.cancelRequest(sessions.current(), id);
    }

    /**
     * PATCH /api/warehouse/locations/{id} — sửa mô tả / ảnh của một vị trí hàng
     * (thành viên gia đình gửi yêu cầu, chủ cửa hàng sửa trực tiếp).
     *
     * @param id id vị trí
     * @param r  mô tả, ảnh
     * @return vị trí sau khi sửa
     */
    @PatchMapping("/locations/{id}")
    public Object metadata(
            @PathVariable int id,
            @Valid @RequestBody Metadata r) {
        return layout.metadata(sessions.current(), id, r);
    }

    /**
     * GET /api/warehouse/history/{detail} — thẻ kho của một màu/size:
     * kind=stock (thay đổi tổng tồn, số dư sau mỗi lần) hoặc kind=move (các lần đổi vị trí).
     *
     * @param detail id màu/size
     * @param kind   stock hoặc move
     * @param type   lọc loại thay đổi
     * @param from   từ ngày
     * @param to     đến ngày
     * @param page   trang (từ 0)
     * @param size   số dòng mỗi trang
     * @return một trang thẻ kho
     */
    @GetMapping("/history/{detail}")
    public Object history(
            @PathVariable int detail,
            @RequestParam(defaultValue = "stock") String kind,
            @RequestParam(required = false) String type,
            @RequestParam(required = false) @org.springframework.format.annotation.DateTimeFormat(iso = org.springframework.format.annotation.DateTimeFormat.ISO.DATE) java.time.LocalDate from,
            @RequestParam(required = false) @org.springframework.format.annotation.DateTimeFormat(iso = org.springframework.format.annotation.DateTimeFormat.ISO.DATE) java.time.LocalDate to,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {
        return inventory.history(sessions.current(), detail, kind, type, from, to, page, size);
    }

    /**
     * GET /api/warehouse/notifications — thông báo kho của người đang đăng nhập.
     *
     * @return danh sách thông báo
     */
    @GetMapping("/notifications")
    public Object notices() {
        return layout.notices(sessions.current());
    }

    /**
     * POST /api/warehouse/notifications/{id}/read — đánh dấu đã đọc một thông báo kho.
     *
     * @param id id thông báo
     * @return { message }
     */
    @PostMapping("/notifications/{id}/read")
    public Object read(@PathVariable int id) {
        layout.readNotice(sessions.current(), id);
        return java.util.Map.of("message", "Đã đọc.");
    }

    /**
     * POST /api/warehouse/photos — tải ảnh lên (ảnh vị trí hàng, ảnh kèm yêu cầu xếp kệ của thành viên gia đình).
     *
     * @param file file ảnh
     * @return khóa ảnh và đường dẫn
     */
    @PostMapping("/photos")
    public Object upload(
            @RequestPart("file") MultipartFile file) {
        // Family members attach photos to the shelving requests they send the owner.
        policy.view(sessions.current());
        return photos.upload(file);
    }

    /** Bỏ ảnh vừa tải mà chưa lưu: xóa luôn trên Cloudinary (ảnh đã dùng ở đâu đó thì giữ). */
    @DeleteMapping("/photos/{key}")
    public Object discardPhoto(@PathVariable String key) {
        return layout.discardPhoto(sessions.current(), key);
    }

    /**
     * GET /api/warehouse/photos/{key} — xem ảnh kho. Ảnh mới nằm trên Cloudinary thì chuyển tiếp (302) sang link
     * Cloudinary; ảnh cũ lưu trên máy chủ thì trả thẳng nội dung ảnh.
     *
     * @param key khóa ảnh
     * @return ảnh hoặc chuyển hướng
     */
    @GetMapping("/photos/{key}")
    public ResponseEntity<?> photo(@PathVariable String key) {
        policy.view(sessions.current());

        var resource = photos.resource(key);
        // Ảnh mới nằm trên Cloudinary: chuyển tiếp sang link Cloudinary (các trang đang dùng /api/warehouse/photos/{key}).
        if (resource == null) {
            photos.existing(key);
            return ResponseEntity.status(302).location(java.net.URI.create(photos.url(key))).build();
        }

        String mime = key.endsWith(".png")
                ? "image/png"
                : key.endsWith(".webp")
                ? "image/webp"
                : "image/jpeg";

        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType(mime))
                .header("X-Content-Type-Options", "nosniff")
                .cacheControl(CacheControl.noStore())
                .body(resource);
    }
}
