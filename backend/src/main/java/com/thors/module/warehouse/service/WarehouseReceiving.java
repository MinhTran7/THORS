package com.thors.module.warehouse.service;

import static com.thors.module.warehouse.repository.WarehouseStore.*;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.thors.module.account.entity.Account;
import com.thors.module.warehouse.dto.WarehouseRequests.*;
import com.thors.module.warehouse.entity.StockReceiptEntity;
import com.thors.module.warehouse.repository.WarehouseStore;
import java.util.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/**
 * "Xác nhận nhập kho" kèm xếp kệ: mỗi màu/size vào kho phải được chọn ít nhất một kệ/tầng (kệ chính hoặc Khu tạm)
 * thì mới nhập kho được. Kho không đếm số lượng theo kệ: chỉ ghi màu/size nằm ở những tầng nào.
 *
 * <p>Chủ cửa hàng: nhập kho và xếp kệ chạy trong cùng một transaction (xếp kệ lỗi thì nhập kho cũng không được
 * ghi), hàng lên kệ và tồn tăng ngay.
 *
 * <p>Người nhà: xếp kệ xong bấm gửi thì chỉ ghi lại yêu cầu (các tầng đã chọn, lý do, cách xử lý hàng thừa) và báo
 * chủ cửa hàng; tồn kho và kệ chưa đổi. Chủ cửa hàng mở phiếu, thấy sẵn các kệ người nhà đã chọn, bấm xác nhận
 * thì hàng mới vào kệ và tồn mới tăng. Yêu cầu lưu trong audit_log (action RECEIVE_REQUEST, entity_id = mã
 * phiếu, new_value = JSON), không thêm bảng; gửi lại thì yêu cầu mới nhất được dùng.
 */
@Service
@Transactional(isolation = Isolation.READ_COMMITTED)
public class WarehouseReceiving {
    /** action_type trong audit_log của yêu cầu nhập kho người nhà gửi. */
    static final String REQUEST = WarehouseDocuments.RECEIVE_REQUEST;

    private static final ObjectMapper JSON = new ObjectMapper();

    private final WarehouseStore s;
    private final WarehouseDocuments docs;
    private final WarehouseLayout layout;

    /**
     * @param s      truy cập dữ liệu kho dùng chung
     * @param docs   phiếu kho (chốt nhập kho)
     * @param layout sơ đồ kho (xếp hàng lên kệ)
     */
    public WarehouseReceiving(WarehouseStore s, WarehouseDocuments docs, WarehouseLayout layout) {
        this.s = s;
        this.docs = docs;
        this.layout = layout;
    }

    /**
     * XÁC NHẬN NHẬP KHO KÈM XẾP KỆ.
     *   - Phiếu đã nhập kho rồi (bấm lại): trả kết quả hiện tại, không xếp kệ lần nữa.
     *   - Chủ cửa hàng: chốt nhập kho (cộng tồn) rồi xếp từng màu/size lên các tầng đã chọn, cùng một transaction.
     *   - Thành viên gia đình: chỉ gửi yêu cầu cho chủ cửa hàng, tồn kho và kệ chưa đổi.
     *
     * @param a       người đang đăng nhập
     * @param id      id phiếu nhập
     * @param reason  lý do (khi có chênh lệch)
     * @param surplus cách xử lý phần quét thừa theo dòng: BUY / GIFT / RETURN
     * @param lost    true = nhập kho số đã đếm, phần thiếu là hàng mất
     * @param places  kệ/tầng (và ảnh) cho từng màu/size
     * @return phiếu sau khi nhập kho, hoặc yêu cầu vừa gửi
     */
    public Map<String, Object> receive(
            Account a, int id, String reason, Map<Integer, String> surplus, boolean lost, List<Place> places) {
        var doc = s.jpa().receipts().findById(id)
                .orElseThrow(() -> new com.thors.common.ApiException(404, "NOT_FOUND", "Không tìm thấy dữ liệu kho."));
        // Đã nhập kho rồi (bấm lại / gửi lại): trả kết quả hiện tại, không xếp kệ lần nữa
        if ("RECEIPT".equals(doc.receiptType) && "CONFIRMED".equals(doc.status))
            return docs.receive(a, id, reason, surplus, lost);

        var plan = plan(id, places);

        if (!"OWNER".equals(a.role())) return submit(a, id, reason, surplus, lost, plan);

        var result = docs.receive(a, id, reason, surplus, lost);
        for (var e : plan.entrySet())
            for (var shelf : e.getValue().entrySet())
                layout.move(a, new Move(e.getKey(), null, shelf.getKey(), null,
                        shelf.getValue().isEmpty() ? null : List.copyOf(shelf.getValue()), UUID.randomUUID().toString()));
        return result;
    }

    /**
     * Các tầng đã chọn cho mỗi màu/size đã quét (gộp tầng trùng, gộp cả ảnh) kèm ảnh thực tế tại vị trí (không
     * bắt buộc); màu/size nào cũng phải có ít nhất một tầng.
     */
    private LinkedHashMap<Integer, LinkedHashMap<Integer, LinkedHashSet<String>>> plan(int id, List<Place> places) {
        // Màu/size sẽ vào kho = có số đã quét (kể cả phần NCC tặng)
        var scanned = new LinkedHashSet<Integer>();
        for (var row : s.jdbc().queryForList(
                "SELECT i.detail_id,SUM(i.scanned_quantity) AS qty FROM stock_receipt_item i"
                        + " WHERE i.receipt_id=? GROUP BY i.detail_id", id))
            if (((Number) row.get("qty")).longValue() > 0) scanned.add(num(row, "detail_id"));
        var plan = new LinkedHashMap<Integer, LinkedHashMap<Integer, LinkedHashSet<String>>>();
        for (var p : places == null ? List.<Place>of() : places) {
            if (!scanned.contains(p.detailId()))
                throw invalid("Có vị trí cho màu/size không có trong lần nhập kho này.");
            var photos = plan.computeIfAbsent(p.detailId(), k -> new LinkedHashMap<>())
                    .computeIfAbsent(p.shelfId(), k -> new LinkedHashSet<>());
            if (p.photoKeys() != null) photos.addAll(p.photoKeys());
            if (photos.size() > 8) throw invalid(label(p.detailId()) + ": mỗi chỗ để tối đa 8 ảnh.");
        }
        for (int detail : scanned)
            if (!plan.containsKey(detail))
                throw invalid(label(detail) + ": chưa chọn chỗ để. Hãy chọn ít nhất một tầng ở kệ chính hoặc Khu tạm;"
                        + " kho hết chỗ thì tạo Khu tạm.");
        return plan;
    }

    /** Người nhà gửi: kiểm như lúc nhập kho rồi lưu yêu cầu, báo chủ cửa hàng. Tồn kho và kệ chưa đổi. */
    private Map<String, Object> submit(
            Account a,
            int id,
            String reason,
            Map<Integer, String> surplus,
            boolean lost,
            LinkedHashMap<Integer, LinkedHashMap<Integer, LinkedHashSet<String>>> plan) {
        s.lock();
        docs.checkReceivable(a, id, lost);
        var shelves = new LinkedHashSet<Integer>();
        plan.values().forEach(m -> shelves.addAll(m.keySet()));
        for (int shelf : shelves) layout.requireOpenShelf(shelf);

        var request = new LinkedHashMap<String, Object>();
        var list = new ArrayList<Map<String, Object>>();
        for (var e : plan.entrySet())
            for (var shelf : e.getValue().entrySet())
                list.add(Map.of("detailId", e.getKey(), "shelfId", shelf.getKey(), "photoKeys", List.copyOf(shelf.getValue())));
        request.put("places", list);
        request.put("reason", reason == null || reason.isBlank() ? null : reason.trim());
        request.put("surplus", surplus);
        request.put("by", a.id());
        request.put("by_name", a.fullName());
        s.jpa().logs().save(com.thors.module.account.entity.AuditLogEntity.of(a.id(), REQUEST, "warehouse", id, text(request)));

        String code = String.format(Locale.ROOT, "PN%05d", id);
        s.audit(a.id(), "DOCUMENT_RECEIVE_SUBMIT", id, "Gửi chủ cửa hàng xác nhận nhập kho " + code);
        s.notifyOwners(
                "stock_receipt",
                id,
                "Chờ xác nhận nhập kho " + code,
                a.fullName() + " đã kiểm hàng và xếp kệ cho phiếu nhập " + code
                        + ". Tồn kho và kệ chỉ thay đổi khi bạn xác nhận nhập kho.",
                "WAREHOUSE_RECEIVE_PENDING");

        var result = copy(s.jpa().receipts().findById(id).map(StockReceiptEntity::row).orElseThrow());
        result.put("receive_request", docs.receiveRequests(List.of(id)).get(id));
        result.put("message", "Đã gửi chủ cửa hàng xác nhận. Tồn kho và kệ chỉ thay đổi khi chủ cửa hàng xác nhận.");
        return result;
    }

    /** Ghi dữ liệu yêu cầu thành chuỗi JSON (lưu vào audit_log). */
    private static String text(Map<String, Object> value) {
        try {
            return JSON.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Tên hiển thị của một màu/size: "Tên sản phẩm · Màu · Size". */
    private String label(int detail) {
        var v = s.one(
                "SELECT p.product_name,d.color,d.size FROM product_detail d JOIN product p ON p.product_id=d.product_id"
                        + " WHERE d.detail_id=?", detail);
        return v.get("product_name") + " · " + v.get("color") + " · " + v.get("size");
    }
}
