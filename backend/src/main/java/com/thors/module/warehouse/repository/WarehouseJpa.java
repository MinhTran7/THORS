package com.thors.module.warehouse.repository;

import com.thors.module.account.repository.AuditLogJpaRepository;
import jakarta.persistence.EntityManager;
import org.springframework.stereotype.Component;

/** Các repository JPA của Kho, gom lại để WarehouseStore nhận một tham số. */
@Component
public record WarehouseJpa(
        RackRepository racks,
        ShelfLevelRepository tiers,
        ProductLocationRepository locations,
        ProductUnitRepository units,
        StockReceiptRepository receipts,
        StockReceiptItemRepository receiptItems,
        StockAdjustmentRepository movements,
        StockCountRepository counts,
        StockCountItemRepository countItems,
        SupplierSettlementRepository settlements,
        WarehouseVariantRepository variants,
        WarehouseNoticeRepository notices,
        WarehouseMediaRepository media,
        AuditLogJpaRepository logs,
        EntityManager em) {}
