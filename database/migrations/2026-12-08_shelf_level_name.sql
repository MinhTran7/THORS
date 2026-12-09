-- THORS - chạy trên DB thors_v4 (SQL_v4.1).
-- SQL_v4.1 đã bỏ cột shelf_level.level_name, nhưng Kho vẫn dùng để chủ cửa hàng đặt tên tầng
-- (để trống = hiển thị mã kệ + số tầng, vd A2). Thêm lại đúng như SQL_v4.

ALTER TABLE `shelf_level`
  ADD COLUMN `level_name` varchar(50) DEFAULT NULL
    COMMENT 'Tên tầng hiển thị; NULL = mã kệ + số tầng (vd A2)'
    AFTER `level_number`;
