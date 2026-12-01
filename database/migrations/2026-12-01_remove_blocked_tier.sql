-- Bỏ trạng thái "Tạm khóa" (BLOCKED) của tầng kệ: các tầng đang tạm khóa chuyển về "Còn chỗ".
UPDATE shelf_level SET status = 'AVAILABLE' WHERE status = 'BLOCKED';
