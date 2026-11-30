package com.thors.module.warehouse.service;

import static com.thors.module.warehouse.repository.WarehouseStore.*;

import com.thors.module.account.entity.Account;
import com.thors.module.warehouse.dto.WarehouseRequests.*;
import com.thors.module.warehouse.repository.WarehouseStore;
import java.util.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/**
 * "Xác nhận nhập kho" kèm xếp kệ bắt buộc: mỗi màu/size vào kho phải được chọn kệ/tầng cho đủ số đã quét.
 * Nhập kho và xếp kệ chạy trong cùng một transaction: xếp kệ lỗi thì nhập kho cũng không được ghi.
 * Chủ cửa hàng: hàng lên kệ ngay. Người nhà: mỗi vị trí thành một yêu cầu xếp kệ chờ Chủ xác nhận.
 */
@Service
@Transactional(isolation = Isolation.READ_COMMITTED)
public class WarehouseReceiving {
    private final WarehouseStore s;
    private final WarehouseDocuments docs;
    private final WarehouseMoveRequests moves;

    public WarehouseReceiving(WarehouseStore s, WarehouseDocuments docs, WarehouseMoveRequests moves) {
        this.s = s;
        this.docs = docs;
        this.moves = moves;
    }

    public Map<String, Object> receive(
            Account a, int id, String reason, Map<Integer, String> surplus, boolean lost, List<Place> places) {
        var doc = s.one("SELECT receipt_type,status FROM stock_receipt WHERE receipt_id=?", id);
        // Đã nhập kho rồi (bấm lại / gửi lại): trả kết quả hiện tại, không xếp kệ lần nữa
        if (is(doc, "receipt_type", "RECEIPT") && is(doc, "status", "CONFIRMED"))
            return docs.receive(a, id, reason, surplus, lost);

        // Số sẽ vào kho của từng màu/size = số đã quét
        var scanned = new LinkedHashMap<Integer, Long>();
        for (var row : s.jdbc().queryForList(
                "SELECT i.detail_id,SUM(i.scanned_quantity) AS qty,MAX(p.product_name) AS product_name,"
                        + "MAX(d.color) AS color,MAX(d.size) AS size FROM stock_receipt_item i"
                        + " JOIN product_detail d ON d.detail_id=i.detail_id JOIN product p ON p.product_id=d.product_id"
                        + " WHERE i.receipt_id=? GROUP BY i.detail_id", id)) {
            long q = ((Number) row.get("qty")).longValue();
            if (q > 0) scanned.put(num(row, "detail_id"), q);
        }
        // Gộp các dòng trùng (cùng màu/size, cùng tầng)
        var plan = new LinkedHashMap<Integer, LinkedHashMap<Integer, Integer>>();
        for (var p : places == null ? List.<Place>of() : places) {
            if (!scanned.containsKey(p.detailId()))
                throw invalid("Có vị trí cho màu/size không có trong lần nhập kho này.");
            plan.computeIfAbsent(p.detailId(), k -> new LinkedHashMap<>()).merge(p.shelfId(), p.quantity(), Integer::sum);
        }
        for (var e : scanned.entrySet()) {
            long placed = plan.getOrDefault(e.getKey(), new LinkedHashMap<>()).values().stream().mapToLong(Integer::longValue).sum();
            if (placed != e.getValue())
                throw invalid(label(e.getKey()) + ": nhập kho " + e.getValue() + " sản phẩm nhưng mới chọn kệ cho "
                        + placed + ". Chọn kệ/tầng cho đủ số nhập kho.");
        }

        var result = docs.receive(a, id, reason, surplus, lost);
        for (var e : plan.entrySet())
            for (var t : e.getValue().entrySet())
                moves.submit(a, new Move(e.getKey(), null, t.getKey(), t.getValue(), null, null, UUID.randomUUID().toString()));
        return result;
    }

    private String label(int detail) {
        var v = s.one(
                "SELECT p.product_name,d.color,d.size FROM product_detail d JOIN product p ON p.product_id=d.product_id"
                        + " WHERE d.detail_id=?", detail);
        return v.get("product_name") + " · " + v.get("color") + " · " + v.get("size");
    }
}
