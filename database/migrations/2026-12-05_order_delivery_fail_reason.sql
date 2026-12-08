-- Lý do giao không thành công khi cửa hàng tự giao (chủ shop bấm "Giao không thành công" ở tab Đang giao).
-- Cột tùy chọn: backend vẫn chạy khi chưa có cột này, chỉ không lưu / không hiện lý do.
ALTER TABLE orders
    ADD COLUMN delivery_fail_reason VARCHAR(255) NULL COMMENT 'Lý do giao không thành công gần nhất (cửa hàng tự giao)' AFTER cancel_reason;
