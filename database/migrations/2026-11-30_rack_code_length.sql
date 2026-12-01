-- Mã kệ cho phép tối đa 100 ký tự (chữ có dấu, số, dấu cách, - hoặc _), ví dụ "Kệ Để Quần Jin".
-- Trước đây tối đa 20 ký tự. Chỉ nới độ dài cột, dữ liệu cũ giữ nguyên.
ALTER TABLE rack
    MODIFY COLUMN rack_code VARCHAR(100) NOT NULL COMMENT 'Mã kệ, vd A, B, Quần1, Kệ Để Quần Jin. Tọa độ có thể sửa.';
