-- Lưu link và mã QR PayOS của mỗi lần tạo mã, để khi khách bấm "Thanh toán" lại trong lúc đơn còn hạn
-- thì mở lại đúng mã cũ thay vì tạo mã mới (tránh một đơn có 2 mã QR cùng còn hiệu lực).
-- Cột tùy chọn: backend vẫn chạy khi chưa có các cột này, chỉ là mỗi lần bấm sẽ tạo mã mới như trước.
ALTER TABLE payment
    ADD COLUMN link_checkout_url VARCHAR(255) NULL COMMENT 'Link trang thanh toán PayOS' AFTER failure_reason,
    ADD COLUMN link_qr_code VARCHAR(512) NULL COMMENT 'Chuỗi VietQR PayOS trả về' AFTER link_checkout_url,
    ADD COLUMN link_account_number VARCHAR(50) NULL COMMENT 'Số tài khoản nhận tiền hiện trên mã QR' AFTER link_qr_code,
    ADD COLUMN link_account_name VARCHAR(100) NULL AFTER link_account_number,
    ADD COLUMN link_bank_bin VARCHAR(20) NULL AFTER link_account_name;
