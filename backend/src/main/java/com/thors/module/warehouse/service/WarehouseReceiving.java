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
        // Kho không đếm số lượng theo vị trí: mỗi màu/size chỉ cần chọn ít nhất một kệ/tầng (gộp tầng trùng)
        var plan = new LinkedHashMap<Integer, LinkedHashSet<Integer>>();
        for (var p : places == null ? List.<Place>of() : places) {
            if (!scanned.containsKey(p.detailId()))
                throw invalid("Có vị trí cho màu/size không có trong lần nhập kho này.");
            plan.computeIfAbsent(p.detailId(), k -> new LinkedHashSet<>()).add(p.shelfId());
        }
        for (var e : scanned.entrySet())
            if (plan.getOrDefault(e.getKey(), new LinkedHashSet<>()).isEmpty())
                throw invalid(label(e.getKey()) + ": chưa chọn kệ. Chọn ít nhất một kệ/tầng để cất hàng.");

        var result = docs.receive(a, id, reason, surplus, lost);
        for (var e : plan.entrySet())
            for (var shelf : e.getValue())
                moves.submit(a, new Move(e.getKey(), null, shelf, 1, null, null, UUID.randomUUID().toString()));
        return result;
    }

    private String label(int detail) {
        var v = s.one(
                "SELECT p.product_name,d.color,d.size FROM product_detail d JOIN product p ON p.product_id=d.product_id"
                        + " WHERE d.detail_id=?", detail);
        return v.get("product_name") + " · " + v.get("color") + " · " + v.get("size");
    }
}
