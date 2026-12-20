package com.thors.module.warehouse.service;

import com.thors.module.warehouse.repository.WarehouseStore;

import com.thors.common.ApiException;
import com.thors.module.account.entity.Account;
import java.util.Locale;
import java.util.Map;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/**
 * MÃ VẠCH CỦA MÀU/SIZE (product_detail.barcode, vd TH000006): mỗi màu/size một mã chung, in lên tem.
 *   - Tạo mã cho các màu/size chưa có mã (mã đã có thì không bao giờ đổi, để tem đã in vẫn dùng được).
 *   - Tra một mã quét được ra màu/size, kèm số chiếc đang báo lỗi.
 */
@Service
public class WarehouseBarcodes {
    private final WarehouseStore s;
    private final WarehousePolicy policy;

    /**
     * @param s      truy cập dữ liệu kho dùng chung
     * @param policy kiểm tra quyền
     */
    public WarehouseBarcodes(WarehouseStore s, WarehousePolicy policy) {
        this.s = s;
        this.policy = policy;
    }

    /**
     * Assign codes only to variants that do not have one (all of them, or the selected ids). An
     * existing code is never replaced, so printed labels stay valid. A new code is TH + 6-digit
     * variant id; if that text is already used by another variant a suffix is added until unique.
     */
    @Transactional
    public Map<String, Object> generate(Account actor, java.util.List<Integer> only) {
        policy.owner(actor);
        s.lock();
        var ids = s.jdbc().queryForList(
                "SELECT detail_id FROM product_detail WHERE barcode IS NULL OR barcode='' ORDER BY detail_id FOR UPDATE",
                Integer.class);
        if (only != null && !only.isEmpty()) ids = ids.stream().filter(only::contains).toList();
        int generated = 0;
        var codes = new java.util.ArrayList<String>();
        try {
            for (int id : ids) {
                String base = String.format(Locale.ROOT, "TH%06d", id), code = base;
                for (int n = 1; s.count("SELECT COUNT(*) FROM product_detail WHERE barcode=?", code) > 0; n++)
                    code = base + "-" + n;
                int done = s.jpa().variants().setMissingBarcode(id, code);
                generated += done;
                if (done == 1) codes.add(code);
            }
        } catch (DataIntegrityViolationException ex) {
            throw new ApiException(409, "BARCODE_CONFLICT", "Có mã vạch bị trùng. Vui lòng kiểm tra dữ liệu mã vạch hiện có.");
        }
        if (generated > 0) s.audit(actor.id(), "BARCODE_GENERATE", 0, trim("Tạo " + generated + " mã vạch còn thiếu: " + String.join(", ", codes)));
        return Map.of("generated", generated, "codes", codes);
    }

    /** Cắt chuỗi còn tối đa 480 ký tự (thêm "..." khi bị cắt). */
    private static String trim(String v) {
        return v.length() > 480 ? v.substring(0, 477) + "..." : v;
    }

    /** Tạo mã cho TẤT CẢ màu/size chưa có mã (xem bản có danh sách id bên dưới). */
    public Map<String, Object> generate(Account actor) {
        return generate(actor, null);
    }

    /**
     * Tra mã chung của biến thể (product_detail.barcode, ví dụ TH000006). Kết quả có thêm
     * {@code defective_quantity}: số chiếc của biến thể đang báo lỗi (chưa xử lý).
     */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Map<String, Object> lookup(Account actor, String rawCode) {
        policy.view(actor);
        String code = rawCode == null ? "" : rawCode.trim().toUpperCase(Locale.ROOT);
        if (!code.matches("[A-Z0-9._-]{1,40}")) {
            throw new ApiException(400, "INVALID_BARCODE", "Mã vạch không hợp lệ.");
        }
        var rows = s.jdbc().queryForList("""
                SELECT d.detail_id,d.product_id,d.barcode,d.color,d.size,d.price,d.stock_quantity,d.status,p.product_name,
                  p.status AS product_status,
                  CASE WHEN COALESCE(l.shelves,0)>0 THEN GREATEST(0,d.stock_quantity) ELSE 0 END AS assigned_quantity,
                  CASE WHEN COALESCE(l.shelves,0)=0 THEN GREATEST(0,d.stock_quantity) ELSE 0 END AS unassigned_quantity,
                  (SELECT pi.url FROM media pi
                   WHERE pi.owner_type='PRODUCT' AND pi.owner_id=d.product_id AND pi.deleted_at IS NULL
                   ORDER BY pi.is_primary DESC,pi.media_id ASC LIMIT 1) AS image_url
                FROM product_detail d JOIN product p ON p.product_id=d.product_id
                LEFT JOIN (SELECT pl.detail_id,COUNT(*) AS shelves FROM product_location pl JOIN shelf_level sl ON sl.shelf_level_id=pl.shelf_level_id JOIN rack rk ON rk.rack_id=sl.rack_id WHERE pl.quantity>0 AND COALESCE(rk.zone,'')<>'Kho tạm' GROUP BY pl.detail_id) l
                  ON l.detail_id=d.detail_id
                WHERE d.barcode IN (?,?) AND d.status<>'DELETED' ORDER BY d.barcode=? DESC
                """, code, rawCode.trim(), rawCode.trim()); // barcode is case-sensitive: as typed or upper case
        if (rows.isEmpty()) {
            throw new ApiException(404, "BARCODE_NOT_FOUND", "Không tìm thấy hàng hóa có mã vạch này.");
        }
        var variant = rows.get(0); // map của Spring: không phân biệt hoa thường tên cột
        variant.put("defective_quantity", s.units().openDefects(((Number) variant.get("detail_id")).intValue()));
        var locations = s.jdbc().queryForList(s.withTierLabel("""
                SELECT l.product_location_id,l.shelf_level_id,l.description,
                  r.rack_code,t.level_number,TIER_LABEL AS tier_label
                FROM product_location l
                JOIN shelf_level t ON t.shelf_level_id=l.shelf_level_id
                JOIN rack r ON r.rack_id=t.rack_id
                WHERE l.detail_id=? AND l.quantity>0
                ORDER BY r.rack_code,t.level_number
                """), variant.get("detail_id"));
        return Map.of("variant", variant, "locations", locations);
    }
}
