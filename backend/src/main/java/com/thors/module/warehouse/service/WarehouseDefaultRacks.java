package com.thors.module.warehouse.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Component;

/**
 * Khi khởi động: kho mới chưa từng có kệ thì tạo sẵn 4 kệ (A, B, C, D), mỗi kệ 5 tầng, để chủ cửa hàng dùng ngay
 * rồi sửa, thêm, xóa theo ý. Chỉ làm một lần ({@link WarehouseLayout#createDefaultRacks()}).
 * Tắt bằng {@code thors.warehouse.default-racks=false} (bộ test tắt sẵn).
 */
@Component
@ConditionalOnProperty(name = "thors.warehouse.default-racks", havingValue = "true", matchIfMissing = true)
public class WarehouseDefaultRacks implements ApplicationRunner {
    private static final Logger log = LoggerFactory.getLogger(WarehouseDefaultRacks.class);

    private final WarehouseLayout layout;

    /** @param layout sơ đồ kho (tạo kệ mặc định) */
    public WarehouseDefaultRacks(WarehouseLayout layout) {
        this.layout = layout;
    }

    /**
     * Chạy một lần khi ứng dụng khởi động: kho chưa có kệ nào thì tạo sẵn các kệ mặc định.
     * Lỗi DB chỉ ghi log, không chặn khởi động.
     *
     * @param args tham số dòng lệnh (không dùng)
     */
    @Override
    public void run(ApplicationArguments args) {
        try {
            if (layout.createDefaultRacks())
                log.info("Kho mới: đã tạo sẵn {} kệ, mỗi kệ {} tầng.", WarehouseLayout.DEFAULT_RACKS, WarehouseLayout.DEFAULT_TIERS);
        } catch (DataAccessException e) {
            // Không chặn khởi động chỉ vì chưa tạo được kệ mặc định; chủ cửa hàng vẫn tự thêm kệ được.
            log.warn("Không tạo được kệ mặc định cho kho: {}", e.getMessage());
        }
    }
}
