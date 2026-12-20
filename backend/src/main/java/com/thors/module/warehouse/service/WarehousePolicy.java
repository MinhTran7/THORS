package com.thors.module.warehouse.service;

import com.thors.common.ApiException;
import com.thors.module.warehouse.repository.WarehouseStore;
import com.thors.module.account.entity.Account;
import org.springframework.stereotype.Component;

/**
 * QUYỀN TRONG KHO:
 *   - Chủ cửa hàng (OWNER): làm được mọi việc.
 *   - Thành viên gia đình (FAMILY_MEMBER): xem kho; lập / sửa / gửi phiếu đặt, nhập, trả của chính mình.
 *     Xác nhận, duyệt, xuất trả vẫn là của chủ cửa hàng.
 *   - Vai trò khác: không vào được kho.
 * Không có quyền thì báo 403 WAREHOUSE_FORBIDDEN.
 */
@Component
public class WarehousePolicy {
    /** Bắt buộc là chủ cửa hàng hoặc thành viên gia đình (được xem kho). */
    public void view(Account a) {
        if (!"OWNER".equals(a.role()) && !"FAMILY_MEMBER".equals(a.role())) deny();
    }

    /** Bắt buộc là chủ cửa hàng. */
    public void owner(Account a) {
        view(a);
        if (!"OWNER".equals(a.role())) deny();
    }

    /**
     * Bắt buộc được lập loại phiếu này: phiếu đặt / nhập / trả thì cả hai vai trò; loại khác chỉ chủ cửa hàng.
     *
     * @param a    người đang đăng nhập
     * @param type loại phiếu
     */
    public void create(Account a, String type) {
        view(a);
        // Family members draft/submit purchase orders, receipts and supplier returns; confirming,
        // approving and dispatching stay with the owner (checked again in each service method).
        if (!"PURCHASE_ORDER".equals(type) && !"RECEIPT".equals(type) && !"SUPPLIER_RETURN".equals(type))
            owner(a);
    }

    /**
     * Bắt buộc được sửa phiếu: như create, và thành viên gia đình chỉ sửa phiếu mình lập.
     *
     * @param a   người đang đăng nhập
     * @param doc phần đầu phiếu
     */
    public void edit(Account a, java.util.Map<String, Object> doc) {
        create(a, (String) doc.get("receipt_type"));
        if (!"OWNER".equals(a.role()) && WarehouseStore.num(doc, "created_by") != a.id()) deny();
    }

    /** Báo lỗi 403 WAREHOUSE_FORBIDDEN. */
    private void deny() {
        throw new ApiException(
                403, "WAREHOUSE_FORBIDDEN", "Bạn không có quyền thực hiện thao tác kho này.");
    }
}
