-- Biên lai cước gửi hàng trả về: sau khi cửa hàng duyệt yêu cầu trả hàng, khách báo tiền cước đã trả + ảnh biên lai
-- (mã vận đơn dùng cột return_tracking_code đã có). Cửa hàng dựa vào đó để bồi hoàn cước khi lỗi do shop.
-- Để riêng customer_shipping_fee vì return_shipping_fee là số tiền shop thực bồi hoàn lúc hoàn tất (bị ghi đè).
ALTER TABLE return_request
    ADD COLUMN customer_shipping_fee DECIMAL(12,0) NULL AFTER return_tracking_code,
    ADD COLUMN shipping_receipt_url VARCHAR(500) NULL AFTER customer_shipping_fee;
