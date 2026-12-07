-- =====================================================================================
-- THORS - SQL_v4: lược đồ rút gọn còn 30 bảng (đã tính bảng trung gian promotion_product)
-- Tạo từ SQL_v3.sql + các migration tới 2026-12-05. CHỈ TẠO DB MỚI, KHÔNG chạy lên DB dùng chung.
--
-- Bỏ hẳn (code không dùng hoặc tính năng đã bỏ):
--   work_shift, shift_change_request, discount_code, image_search,
--   tryon_job, tryon_job_item, tryon_model, product_style
-- Gộp:
--   role                          -> user.role (enum)
--   user_password_change_required -> user.must_change_password
--   notification_mute             -> user.muted_notification_types
--   body_profile                  -> user (các cột số đo, NULL = chưa khai)
--   cart + cart_item              -> cart_item(user_id, detail_id, quantity)
--   notification + user_notification -> notification (mỗi người nhận một dòng)
--   chat_conversation             -> chat_message.customer_id + chat_message.read_at
--   invoice                       -> orders.invoice_number
--   order_delivery_proof + cột giao vận của orders -> order_shipment (1-1 với orders)
--   product_location_image        -> product_location.images (JSON)
--   product_size_chart            -> product.size_chart (JSON)
-- Cột thừa đã xóa (0 chỗ dùng trong backend/src/main):
--   orders: discount_code_id, delivery_distance_m, delivery_distance_approx, related_order_id,
--           stock_hold_payment_id, stock_hold_expires_at, stock_hold_paid_at,
--           delivery_district_id, delivery_ward_code
--   payment.refund_history; shipping_address.latitude, longitude;
--   product_unit: in_receipt_item_id, out_order_item_id, out_receipt_item_id, scanned_at, printed_at;
--   stock_adjustment.original_out_adjustment_id
-- Chuyển chỗ: orders.refund_* (4 cột) -> payment.refund_*
-- Thêm mới: product.created_at
-- Giữ lại cho Kho (07/12/2026, trước nằm trong 2 migration 2026-11-18 chưa gộp vào v3):
--   shelf_level.level_name (tên tầng);
--   stock_adjustment.request_status, request_shelf_id, request_note, request_photo_keys, decided_by, decided_at
--   (yêu cầu xếp/chuyển kệ của thành viên gia đình chờ chủ duyệt)
-- =====================================================================================

SET NAMES utf8mb4;
SET @OLD_FOREIGN_KEY_CHECKS = @@FOREIGN_KEY_CHECKS, FOREIGN_KEY_CHECKS = 0;

CREATE DATABASE IF NOT EXISTS `thors_v4` DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;
USE `thors_v4`;

-- ------------------------------------------------------------------ 1. user
CREATE TABLE `user` (
  `user_id` int NOT NULL AUTO_INCREMENT,
  `role` varchar(20) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NOT NULL COMMENT 'ADMIN / OWNER / FAMILY_MEMBER / STAFF / CUSTOMER (thay bảng role)',
  `full_name` varchar(100) NOT NULL,
  `email` varchar(100) NOT NULL COMMENT 'Đăng nhập',
  `phone` varchar(15) DEFAULT NULL,
  `address` varchar(255) DEFAULT NULL,
  `avatar_url` varchar(500) DEFAULT NULL,
  `password_hash` varchar(255) NOT NULL COMMENT 'Lưu hash, không lưu mật khẩu thô',
  `must_change_password` tinyint(1) NOT NULL DEFAULT '0' COMMENT '1 = phải đổi mật khẩu ở lần đăng nhập tới (thay bảng user_password_change_required)',
  `account_status` varchar(20) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NOT NULL DEFAULT 'ACTIVE' COMMENT 'PENDING_VERIFICATION / ACTIVE / LOCKED / DISABLED',
  `email_verified_at` datetime DEFAULT NULL,
  `verification_code_hash` varchar(255) DEFAULT NULL COMMENT 'HMAC-SHA256 của OTP',
  `verification_expires_at` datetime DEFAULT NULL,
  `verification_attempt_count` int NOT NULL DEFAULT '0',
  `muted_notification_types` varchar(200) DEFAULT NULL COMMENT 'Các notification.type đã tắt, cách nhau dấu phẩy (thay bảng notification_mute)',
  -- Số đo cơ thể (thay bảng body_profile); NULL = khách chưa khai
  `gender` varchar(10) DEFAULT NULL COMMENT 'MALE / FEMALE',
  `height_cm` decimal(4,1) DEFAULT NULL,
  `weight_kg` decimal(4,1) DEFAULT NULL,
  `chest_cm` decimal(4,1) DEFAULT NULL,
  `waist_cm` decimal(4,1) DEFAULT NULL,
  `hip_cm` decimal(4,1) DEFAULT NULL,
  `foot_length_cm` decimal(4,1) DEFAULT NULL,
  `birth_year` smallint DEFAULT NULL,
  `occupation` varchar(60) DEFAULT NULL,
  `preferred_styles` varchar(200) DEFAULT NULL,
  `avoid_colors` varchar(200) DEFAULT NULL,
  `fit_preference` varchar(10) DEFAULT NULL COMMENT 'SLIM / REGULAR / LOOSE',
  `body_updated_at` datetime DEFAULT NULL,
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `updated_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`user_id`),
  UNIQUE KEY `uq_user_email` (`email`),
  KEY `ix_user_role` (`role`),
  CONSTRAINT `ck_user_role` CHECK (`role` in ('ADMIN','OWNER','FAMILY_MEMBER','STAFF','CUSTOMER')),
  CONSTRAINT `ck_user_status` CHECK (`account_status` in ('PENDING_VERIFICATION','ACTIVE','LOCKED','DISABLED')),
  CONSTRAINT `ck_user_must_change` CHECK (`must_change_password` in (0,1)),
  CONSTRAINT `ck_user_gender` CHECK (`gender` is null or `gender` in ('MALE','FEMALE')),
  CONSTRAINT `ck_user_fit` CHECK (`fit_preference` is null or `fit_preference` in ('SLIM','REGULAR','LOOSE')),
  CONSTRAINT `ck_user_body` CHECK (`gender` is null or (`height_cm` is not null and `weight_kg` is not null))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- ------------------------------------------------------------------ 2. audit_log
CREATE TABLE `audit_log` (
  `log_id` bigint NOT NULL AUTO_INCREMENT,
  `user_id` int DEFAULT NULL COMMENT 'NULL khi tác nhân là job hoặc callback hệ thống',
  `actor_type` varchar(20) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NOT NULL COMMENT 'USER / SYSTEM',
  `action_type` varchar(50) NOT NULL,
  `entity_affected` varchar(100) NOT NULL,
  `entity_id` bigint DEFAULT NULL,
  `old_value` text,
  `new_value` text,
  `performed_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`log_id`),
  KEY `ix_audit_log_1` (`entity_affected`,`entity_id`,`performed_at`),
  KEY `ix_audit_log_2` (`user_id`,`performed_at`),
  CONSTRAINT `fk_audit_log_user_id` FOREIGN KEY (`user_id`) REFERENCES `user` (`user_id`),
  CONSTRAINT `ck_audit_log_1` CHECK (`actor_type` in ('USER','SYSTEM'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- ------------------------------------------------------------------ 3. shipping_address
CREATE TABLE `shipping_address` (
  `address_id` int NOT NULL AUTO_INCREMENT,
  `user_id` int NOT NULL,
  `recipient_name` varchar(100) NOT NULL,
  `phone` varchar(15) NOT NULL,
  `province_code` varchar(20) NOT NULL,
  `province_name` varchar(100) NOT NULL,
  `ward_code` varchar(20) NOT NULL,
  `ward_name` varchar(100) NOT NULL,
  `address_detail` varchar(255) NOT NULL,
  `is_default` tinyint(1) NOT NULL DEFAULT '0',
  `is_deleted` tinyint(1) NOT NULL DEFAULT '0',
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `updated_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  `default_user_id` int GENERATED ALWAYS AS (if(((`is_default` = 1) and (`is_deleted` = 0)),`user_id`,NULL)) VIRTUAL COMMENT 'Chỉ để ép mỗi user tối đa 1 địa chỉ mặc định',
  PRIMARY KEY (`address_id`),
  UNIQUE KEY `uq_shipping_address_default` (`default_user_id`),
  KEY `idx_shipping_address_user` (`user_id`,`is_deleted`),
  CONSTRAINT `fk_shipping_address_user` FOREIGN KEY (`user_id`) REFERENCES `user` (`user_id`),
  CONSTRAINT `chk_shipping_address_default` CHECK (`is_default` in (0,1)),
  CONSTRAINT `chk_shipping_address_deleted` CHECK (`is_deleted` in (0,1)),
  CONSTRAINT `chk_shipping_address_default_active` CHECK ((`is_default` <> 1) or (`is_deleted` <> 1)),
  CONSTRAINT `chk_shipping_address_required` CHECK ((char_length(trim(`recipient_name`)) >= 2) and (char_length(trim(`phone`)) >= 10)
      and (trim(`province_code`) <> '') and (trim(`province_name`) <> '') and (trim(`ward_code`) <> '')
      and (trim(`ward_name`) <> '') and (char_length(trim(`address_detail`)) >= 2))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- ------------------------------------------------------------------ 4. notification
CREATE TABLE `notification` (
  `notification_id` int NOT NULL AUTO_INCREMENT,
  `user_id` int NOT NULL COMMENT 'Người nhận; thông báo gửi nhiều người thì mỗi người một dòng (thay bảng user_notification)',
  `title` varchar(200) NOT NULL,
  `message` text NOT NULL,
  `type` varchar(30) NOT NULL,
  `related_entity_type` varchar(50) DEFAULT NULL,
  `related_entity_id` int DEFAULT NULL,
  `is_read` tinyint(1) NOT NULL DEFAULT '0',
  `read_at` datetime DEFAULT NULL,
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`notification_id`),
  KEY `ix_notification_user_read` (`user_id`,`is_read`),
  KEY `ix_notification_user_created` (`user_id`,`created_at`),
  CONSTRAINT `fk_notification_user_id` FOREIGN KEY (`user_id`) REFERENCES `user` (`user_id`),
  CONSTRAINT `ck_notification_read` CHECK (`is_read` in (0,1))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- ------------------------------------------------------------------ 5. chat_message
CREATE TABLE `chat_message` (
  `message_id` bigint NOT NULL AUTO_INCREMENT,
  `customer_id` int NOT NULL COMMENT 'Mỗi khách một cuộc trò chuyện với cửa hàng (thay bảng chat_conversation)',
  `sender_id` int NOT NULL,
  `sender_side` varchar(10) NOT NULL COMMENT 'CUSTOMER hoặc phía cửa hàng',
  `body` text,
  `image_url` varchar(500) DEFAULT NULL,
  `order_id` int DEFAULT NULL COMMENT 'Đơn được đính kèm',
  `product_id` int DEFAULT NULL COMMENT 'Sản phẩm được đính kèm',
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `read_at` datetime DEFAULT NULL COMMENT 'Bên kia đã đọc; thay customer_last_read_id / store_last_read_id',
  PRIMARY KEY (`message_id`),
  KEY `ix_chat_message_customer` (`customer_id`,`message_id`),
  KEY `ix_chat_message_side` (`sender_side`,`created_at`),
  CONSTRAINT `fk_chat_message_customer` FOREIGN KEY (`customer_id`) REFERENCES `user` (`user_id`),
  CONSTRAINT `fk_chat_message_sender` FOREIGN KEY (`sender_id`) REFERENCES `user` (`user_id`),
  CONSTRAINT `fk_chat_message_order` FOREIGN KEY (`order_id`) REFERENCES `orders` (`order_id`) ON DELETE SET NULL,
  CONSTRAINT `fk_chat_message_product` FOREIGN KEY (`product_id`) REFERENCES `product` (`product_id`) ON DELETE SET NULL
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- ------------------------------------------------------------------ 6. chat_knowledge
CREATE TABLE `chat_knowledge` (
  `knowledge_id` int NOT NULL AUTO_INCREMENT,
  `source_type` varchar(10) NOT NULL,
  `source_key` varchar(50) NOT NULL,
  `content` text NOT NULL,
  `content_hash` char(64) NOT NULL,
  `embedding` blob NOT NULL,
  `model` varchar(60) NOT NULL,
  `updated_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`knowledge_id`),
  UNIQUE KEY `uq_chat_knowledge_source` (`source_type`,`source_key`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- ------------------------------------------------------------------ 7. website_setting
CREATE TABLE `website_setting` (
  `setting_key` varchar(64) NOT NULL,
  `setting_value` text NOT NULL,
  `updated_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`setting_key`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- ------------------------------------------------------------------ 8. category
CREATE TABLE `category` (
  `category_id` int NOT NULL AUTO_INCREMENT,
  `category_name` varchar(100) NOT NULL,
  `description` varchar(255) DEFAULT NULL,
  `parent_id` int DEFAULT NULL COMMENT 'NULL = danh mục gốc; chỉ 2 cấp',
  `target_group` varchar(30) DEFAULT NULL COMMENT 'MEN / WOMEN / KIDS / UNISEX hoặc chữ tự nhập',
  `icon` varchar(40) CHARACTER SET ascii COLLATE ascii_general_ci DEFAULT NULL,
  `status` varchar(20) NOT NULL,
  PRIMARY KEY (`category_id`),
  UNIQUE KEY `uq_category_1` (`category_name`),
  KEY `fk_category_parent_id` (`parent_id`),
  CONSTRAINT `fk_category_parent_id` FOREIGN KEY (`parent_id`) REFERENCES `category` (`category_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- ------------------------------------------------------------------ 9. product
CREATE TABLE `product` (
  `product_id` int NOT NULL AUTO_INCREMENT,
  `sku` varchar(30) CHARACTER SET ascii COLLATE ascii_bin DEFAULT NULL COMMENT 'Để trống khi tạo => tự sinh theo danh mục, vd GN-0001',
  `category_id` int NOT NULL,
  `product_name` varchar(200) NOT NULL,
  `description` text,
  `size_chart` json DEFAULT NULL COMMENT 'Bảng size (thay bảng product_size_chart): [{"size_label","height_min","height_max","weight_min","weight_max","chest_min","chest_max","waist_min","waist_max","hip_min","hip_max","foot_min","foot_max"}], theo thứ tự hiển thị',
  `status` varchar(20) NOT NULL,
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT 'Ngày tạo sản phẩm',
  PRIMARY KEY (`product_id`),
  UNIQUE KEY `uq_product_sku` (`sku`),
  KEY `ix_product_name` (`product_name`),
  KEY `ix_product_created` (`created_at`),
  KEY `fk_product_category_id` (`category_id`),
  CONSTRAINT `fk_product_category_id` FOREIGN KEY (`category_id`) REFERENCES `category` (`category_id`),
  CONSTRAINT `ck_product_size_chart` CHECK (`size_chart` is null or json_type(`size_chart`) = 'ARRAY')
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- ------------------------------------------------------------------ 10. product_detail
CREATE TABLE `product_detail` (
  `detail_id` int NOT NULL AUTO_INCREMENT,
  `product_id` int NOT NULL,
  `barcode` varchar(32) CHARACTER SET ascii COLLATE ascii_bin DEFAULT NULL COMMENT 'Mã vạch nội bộ cố định theo biến thể',
  `size` varchar(10) NOT NULL,
  `color` varchar(30) NOT NULL,
  `price` decimal(12,0) DEFAULT NULL,
  `stock_quantity` int NOT NULL DEFAULT '0' COMMENT 'Tồn vật lý; giữ hàng không trừ cột này',
  `min_stock_quantity` int DEFAULT NULL COMMENT 'Ngưỡng tồn tối thiểu; NULL = chưa thiết lập',
  `online_sales_enabled` tinyint(1) NOT NULL DEFAULT '0',
  `status` varchar(20) NOT NULL,
  PRIMARY KEY (`detail_id`),
  UNIQUE KEY `uq_product_detail_1` (`product_id`,`size`,`color`),
  UNIQUE KEY `uq_product_detail_barcode` (`barcode`),
  KEY `ix_product_detail_1` (`online_sales_enabled`,`status`),
  CONSTRAINT `fk_product_detail_product_id` FOREIGN KEY (`product_id`) REFERENCES `product` (`product_id`),
  CONSTRAINT `ck_product_detail_1` CHECK (`price` >= 0),
  CONSTRAINT `ck_product_detail_2` CHECK (`stock_quantity` >= 0),
  CONSTRAINT `ck_product_detail_3` CHECK (`online_sales_enabled` in (0,1)),
  CONSTRAINT `ck_product_detail_min_stock` CHECK (`min_stock_quantity` is null or `min_stock_quantity` >= 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- ------------------------------------------------------------------ 11. product_image
CREATE TABLE `product_image` (
  `image_id` int NOT NULL AUTO_INCREMENT,
  `product_id` int NOT NULL,
  `image_url` varchar(500) NOT NULL,
  `cloud_public_id` varchar(255) DEFAULT NULL,
  `is_primary` tinyint(1) NOT NULL DEFAULT '0',
  `uploaded_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `deleted_at` datetime DEFAULT NULL COMMENT 'Xóa mềm',
  PRIMARY KEY (`image_id`),
  KEY `ix_product_image_1` (`product_id`,`deleted_at`),
  CONSTRAINT `fk_product_image_product_id` FOREIGN KEY (`product_id`) REFERENCES `product` (`product_id`),
  CONSTRAINT `ck_product_image_1` CHECK (`is_primary` in (0,1))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- ------------------------------------------------------------------ 12. cart_item
CREATE TABLE `cart_item` (
  `cart_item_id` int NOT NULL AUTO_INCREMENT,
  `user_id` int NOT NULL COMMENT 'Chủ giỏ hàng (thay bảng cart)',
  `detail_id` int NOT NULL,
  `quantity` int NOT NULL COMMENT 'Giá lấy trực tiếp từ product_detail.price',
  PRIMARY KEY (`cart_item_id`),
  UNIQUE KEY `uq_cart_item_1` (`user_id`,`detail_id`),
  KEY `fk_cart_item_detail_id` (`detail_id`),
  CONSTRAINT `fk_cart_item_user_id` FOREIGN KEY (`user_id`) REFERENCES `user` (`user_id`),
  CONSTRAINT `fk_cart_item_detail_id` FOREIGN KEY (`detail_id`) REFERENCES `product_detail` (`detail_id`),
  CONSTRAINT `ck_cart_item_1` CHECK (`quantity` > 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- ------------------------------------------------------------------ 13. promotion
CREATE TABLE `promotion` (
  `promotion_id` int NOT NULL AUTO_INCREMENT,
  `name` varchar(100) NOT NULL,
  `description` varchar(255) DEFAULT NULL,
  `discount_type` varchar(20) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NOT NULL COMMENT 'PERCENT: 0-100; FIXED: số tiền VNĐ',
  `discount_value` decimal(12,2) NOT NULL,
  `min_order_value` decimal(12,0) NOT NULL DEFAULT '0',
  `max_discount_amount` decimal(12,0) DEFAULT NULL,
  `usage_limit` int DEFAULT NULL COMMENT 'NULL = không giới hạn',
  `apply_scope` varchar(20) NOT NULL DEFAULT 'ALL',
  `start_date` datetime NOT NULL,
  `end_date` datetime NOT NULL,
  `status` varchar(20) NOT NULL,
  `created_by` int NOT NULL,
  PRIMARY KEY (`promotion_id`),
  KEY `fk_promotion_created_by` (`created_by`),
  CONSTRAINT `fk_promotion_created_by` FOREIGN KEY (`created_by`) REFERENCES `user` (`user_id`),
  CONSTRAINT `ck_promotion_1` CHECK (`discount_value` >= 0),
  CONSTRAINT `ck_promotion_2` CHECK (`end_date` > `start_date`),
  CONSTRAINT `ck_promotion_3` CHECK (`discount_type` in ('PERCENT','FIXED')),
  CONSTRAINT `ck_promotion_4` CHECK (`min_order_value` >= 0),
  CONSTRAINT `ck_promotion_5` CHECK (`max_discount_amount` >= 0),
  CONSTRAINT `ck_promotion_6` CHECK ((`discount_type` <> 'PERCENT') or (`discount_value` <= 100)),
  CONSTRAINT `ck_promotion_7` CHECK ((`discount_type` <> 'FIXED') or (`discount_value` = floor(`discount_value`))),
  CONSTRAINT `ck_promotion_usage_limit` CHECK (`usage_limit` is null or `usage_limit` >= 1)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- ------------------------------------------------------------------ 14. promotion_product (bảng trung gian)
CREATE TABLE `promotion_product` (
  `promotion_id` int NOT NULL,
  `product_id` int NOT NULL,
  PRIMARY KEY (`promotion_id`,`product_id`),
  KEY `fk_pp_product` (`product_id`),
  CONSTRAINT `fk_pp_product` FOREIGN KEY (`product_id`) REFERENCES `product` (`product_id`) ON DELETE CASCADE,
  CONSTRAINT `fk_pp_promotion` FOREIGN KEY (`promotion_id`) REFERENCES `promotion` (`promotion_id`) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- ------------------------------------------------------------------ 15. orders (62 cột -> 38 cột)
CREATE TABLE `orders` (
  `order_id` int NOT NULL AUTO_INCREMENT,
  `order_number` varchar(30) NOT NULL,
  `invoice_number` varchar(30) DEFAULT NULL COMMENT 'Số hóa đơn đơn tại quầy (thay bảng invoice); người lập = created_by, lúc lập = confirmed_at',
  `order_type` varchar(20) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NOT NULL COMMENT 'Online / In-Store',
  `user_id` int NOT NULL COMMENT 'Online: khách đặt. In-Store: người bán tạo đơn',
  `created_by` int NOT NULL,
  `confirmed_by` int DEFAULT NULL COMMENT 'Chỉ OWNER',
  `promotion_id` int DEFAULT NULL COMMENT 'Khuyến mãi cấp đơn (chỉ đơn online)',
  -- Người nhận
  `delivery_name` varchar(100) DEFAULT NULL,
  `delivery_phone` varchar(15) DEFAULT NULL,
  `delivery_address` varchar(255) DEFAULT NULL,
  `delivery_lat` double DEFAULT NULL,
  `delivery_lng` double DEFAULT NULL,
  `facebook_psid` varchar(64) DEFAULT NULL COMMENT 'Đơn tạo từ Facebook Messenger',
  -- Trạng thái
  `order_date` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `order_status` varchar(30) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NOT NULL,
  `preparation_status` varchar(20) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NOT NULL DEFAULT 'NOT_STARTED',
  `confirmed_at` datetime DEFAULT NULL,
  `cancelled_at` datetime DEFAULT NULL,
  `cancel_reason` varchar(255) DEFAULT NULL,
  `payment_expires_at` datetime DEFAULT NULL COMMENT 'Hạn trả tiền online',
  `stock_deducted_at` datetime DEFAULT NULL COMMENT 'Đã trừ tồn; chống trừ hai lần',
  -- Thanh toán & tiền
  `payment_method` varchar(30) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NOT NULL COMMENT 'CASH / COD / ONLINE',
  `payment_status` varchar(30) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NOT NULL,
  `items_amount` decimal(12,0) NOT NULL COMMENT 'Tổng quantity × unit_price',
  `promotion_discount_amount` decimal(12,0) NOT NULL DEFAULT '0',
  `coupon_discount_amount` decimal(12,0) NOT NULL DEFAULT '0',
  `manual_discount_amount` decimal(12,0) NOT NULL DEFAULT '0' COMMENT 'Giảm trực tiếp tại quầy',
  `shipping_fee` decimal(12,0) NOT NULL DEFAULT '0' COMMENT 'Phí ship khách trả',
  `shipping_payer` varchar(10) DEFAULT NULL COMMENT 'Bên chịu phí ship',
  `total_amount` decimal(12,0) NOT NULL,
  `coupon_code_snapshot` varchar(30) DEFAULT NULL,
  `promotion_name_snapshot` varchar(100) DEFAULT NULL,
  -- Giữ hàng khi chờ thanh toán
  `stock_hold_status` varchar(20) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NOT NULL DEFAULT 'NONE',
  `stock_hold_key` varchar(100) DEFAULT NULL COMMENT 'Khóa idempotency của lần giữ hiện hành',
  `stock_hold_created_at` datetime DEFAULT NULL,
  `stock_hold_closed_at` datetime DEFAULT NULL,
  `stock_hold_close_reason` varchar(255) DEFAULT NULL,
  PRIMARY KEY (`order_id`),
  UNIQUE KEY `uq_orders_number` (`order_number`),
  UNIQUE KEY `uq_orders_invoice` (`invoice_number`),
  UNIQUE KEY `uq_orders_hold_key` (`stock_hold_key`),
  KEY `ix_orders_1` (`order_status`,`payment_expires_at`),
  KEY `ix_orders_2` (`user_id`,`order_type`,`order_date`),
  KEY `ix_orders_3` (`created_by`,`order_type`,`order_date`),
  KEY `ix_orders_4` (`stock_hold_status`),
  KEY `fk_orders_promotion_id` (`promotion_id`),
  KEY `fk_orders_confirmed_by` (`confirmed_by`),
  CONSTRAINT `fk_orders_user_id` FOREIGN KEY (`user_id`) REFERENCES `user` (`user_id`),
  CONSTRAINT `fk_orders_created_by` FOREIGN KEY (`created_by`) REFERENCES `user` (`user_id`),
  CONSTRAINT `fk_orders_confirmed_by` FOREIGN KEY (`confirmed_by`) REFERENCES `user` (`user_id`),
  CONSTRAINT `fk_orders_promotion_id` FOREIGN KEY (`promotion_id`) REFERENCES `promotion` (`promotion_id`),
  CONSTRAINT `ck_orders_type` CHECK (`order_type` in ('Online','In-Store')),
  CONSTRAINT `ck_orders_status` CHECK (`order_status` in ('AWAITING_PAYMENT','PENDING_CONFIRMATION','AWAITING_PICKUP','SHIPPING','DELIVERED','COMPLETED','CANCELLED','REJECTED','EXPIRED')),
  CONSTRAINT `ck_orders_prep` CHECK (`preparation_status` in ('NOT_STARTED','PREPARING','PREPARED')),
  CONSTRAINT `ck_orders_pay_method` CHECK (`payment_method` in ('CASH','COD','ONLINE')),
  CONSTRAINT `ck_orders_pay_status` CHECK (`payment_status` in ('UNPAID','PAID','REFUND_PENDING','PARTIALLY_REFUNDED','REFUNDED','NOT_REQUIRED')),
  CONSTRAINT `ck_orders_hold` CHECK (`stock_hold_status` in ('NONE','TEMPORARY','PAID','CONSUMED','RELEASED','EXPIRED')),
  CONSTRAINT `ck_orders_amounts` CHECK (`total_amount` >= 0 and `items_amount` >= 0 and `promotion_discount_amount` >= 0
      and `coupon_discount_amount` >= 0 and `manual_discount_amount` >= 0 and `shipping_fee` >= 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- ------------------------------------------------------------------ 16. order_item
CREATE TABLE `order_item` (
  `order_item_id` int NOT NULL AUTO_INCREMENT,
  `order_id` int NOT NULL,
  `detail_id` int NOT NULL,
  `quantity` int NOT NULL,
  `unit_price` decimal(12,0) NOT NULL COMMENT 'Giá chốt lúc mua',
  `original_price` decimal(12,0) DEFAULT NULL COMMENT 'Giá gốc lúc mua; NULL với đơn cũ',
  `promotion_id` int DEFAULT NULL COMMENT 'Khuyến mãi sản phẩm áp cho dòng này',
  `product_name_snapshot` varchar(200) NOT NULL,
  `size_snapshot` varchar(10) NOT NULL,
  `color_snapshot` varchar(30) NOT NULL,
  `reserved_quantity` int NOT NULL DEFAULT '0' COMMENT 'Lượng đang giữ cho dòng đơn',
  PRIMARY KEY (`order_item_id`),
  KEY `fk_order_item_order_id` (`order_id`),
  KEY `fk_order_item_detail_id` (`detail_id`),
  KEY `idx_order_item_promotion` (`promotion_id`),
  CONSTRAINT `fk_order_item_order_id` FOREIGN KEY (`order_id`) REFERENCES `orders` (`order_id`),
  CONSTRAINT `fk_order_item_detail_id` FOREIGN KEY (`detail_id`) REFERENCES `product_detail` (`detail_id`),
  CONSTRAINT `fk_order_item_promotion` FOREIGN KEY (`promotion_id`) REFERENCES `promotion` (`promotion_id`),
  CONSTRAINT `ck_order_item_1` CHECK (`quantity` > 0),
  CONSTRAINT `ck_order_item_2` CHECK (`unit_price` >= 0),
  CONSTRAINT `ck_order_item_3` CHECK (`reserved_quantity` between 0 and `quantity`),
  CONSTRAINT `ck_order_item_original_price` CHECK (`original_price` is null or `original_price` >= `unit_price`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- ------------------------------------------------------------------ 17. order_shipment (1-1 với orders)
CREATE TABLE `order_shipment` (
  `order_id` int NOT NULL,
  `shipping_carrier` varchar(50) DEFAULT NULL COMMENT 'Đơn vị vận chuyển; NULL = cửa hàng tự giao',
  `shipping_service_code` varchar(50) DEFAULT NULL,
  `provider_shipment_id` varchar(100) DEFAULT NULL,
  `tracking_number` varchar(100) DEFAULT NULL,
  `shipment_status` varchar(30) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin DEFAULT NULL,
  `carrier_shipping_fee` decimal(12,0) DEFAULT NULL COMMENT 'Phí thực trả cho hãng; orders.shipping_fee là phí khách trả',
  `cod_amount` decimal(12,0) DEFAULT NULL,
  `package_weight_g` int DEFAULT NULL,
  `created_at` datetime DEFAULT NULL COMMENT 'Tạo vận đơn',
  `picked_up_at` datetime DEFAULT NULL,
  `delivered_at` datetime DEFAULT NULL,
  `updated_at` datetime DEFAULT NULL,
  `last_event_id` varchar(100) DEFAULT NULL COMMENT 'Chống xử lý lặp webhook',
  `delivery_fail_reason` varchar(255) DEFAULT NULL COMMENT 'Lý do giao không thành công gần nhất',
  `proof_image_urls` text COMMENT 'Ảnh xác nhận đã giao, mỗi dòng một URL (thay bảng order_delivery_proof)',
  `proof_note` varchar(255) DEFAULT NULL,
  `delivered_by` int DEFAULT NULL COMMENT 'Người bấm xác nhận đã giao',
  PRIMARY KEY (`order_id`),
  UNIQUE KEY `uq_order_shipment_tracking` (`shipping_carrier`,`tracking_number`),
  KEY `ix_order_shipment_status` (`shipment_status`),
  KEY `fk_order_shipment_delivered_by` (`delivered_by`),
  CONSTRAINT `fk_order_shipment_order` FOREIGN KEY (`order_id`) REFERENCES `orders` (`order_id`),
  CONSTRAINT `fk_order_shipment_delivered_by` FOREIGN KEY (`delivered_by`) REFERENCES `user` (`user_id`),
  CONSTRAINT `ck_order_shipment_status` CHECK (`shipment_status` in ('CREATED','AWAITING_PICKUP','IN_TRANSIT','DELIVERED','FAILED','RETURNING','RETURNED','CANCELLED')),
  CONSTRAINT `ck_order_shipment_fee` CHECK (`carrier_shipping_fee` >= 0 and `cod_amount` >= 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- ------------------------------------------------------------------ 18. payment
CREATE TABLE `payment` (
  `payment_id` int NOT NULL AUTO_INCREMENT,
  `order_id` int NOT NULL COMMENT 'Một đơn có thể thử thanh toán nhiều lần',
  `provider` varchar(50) DEFAULT NULL,
  `transaction_ref` varchar(100) DEFAULT NULL,
  `payment_method` varchar(30) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NOT NULL,
  `payment_status` varchar(20) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NOT NULL COMMENT 'PENDING / SUCCESS / FAILED / EXPIRED',
  `amount` decimal(12,0) NOT NULL,
  `attempted_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `paid_at` datetime DEFAULT NULL,
  `failure_reason` varchar(255) DEFAULT NULL,
  `payer_bank_bin` varchar(20) DEFAULT NULL,
  `payer_bank_name` varchar(100) DEFAULT NULL,
  `payer_account_number` varchar(50) DEFAULT NULL,
  `payer_account_name` varchar(100) DEFAULT NULL,
  `refunded_amount` decimal(12,0) NOT NULL DEFAULT '0',
  `refund_bank_bin` varchar(20) DEFAULT NULL COMMENT 'Tài khoản nhận tiền hoàn (chuyển từ orders)',
  `refund_bank_name` varchar(100) DEFAULT NULL,
  `refund_account_number` varchar(50) DEFAULT NULL,
  `refund_account_name` varchar(100) DEFAULT NULL,
  PRIMARY KEY (`payment_id`),
  UNIQUE KEY `uq_payment_1` (`transaction_ref`),
  KEY `ix_payment_1` (`order_id`,`payment_status`,`attempted_at`),
  CONSTRAINT `fk_payment_order_id` FOREIGN KEY (`order_id`) REFERENCES `orders` (`order_id`),
  CONSTRAINT `ck_payment_1` CHECK (`payment_method` in ('CASH','COD','ONLINE')),
  CONSTRAINT `ck_payment_2` CHECK (`payment_status` in ('PENDING','SUCCESS','FAILED','EXPIRED')),
  CONSTRAINT `ck_payment_3` CHECK (`amount` > 0),
  CONSTRAINT `ck_payment_4` CHECK (`refunded_amount` between 0 and `amount`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- ------------------------------------------------------------------ 19. return_request
CREATE TABLE `return_request` (
  `return_request_id` int NOT NULL AUTO_INCREMENT,
  `order_id` int NOT NULL,
  `user_id` int DEFAULT NULL COMMENT 'NULL khi khách tại quầy không có tài khoản',
  `request_type` varchar(20) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NOT NULL COMMENT 'RETURN / EXCHANGE',
  `reason` text NOT NULL,
  `evidence_urls` text COMMENT 'Ảnh chứng minh lỗi',
  `status` varchar(20) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NOT NULL COMMENT 'PENDING / APPROVED / REJECTED / RECEIVED / COMPLETED',
  `customer_name` varchar(100) DEFAULT NULL,
  `customer_phone` varchar(15) DEFAULT NULL,
  `bank_code` varchar(20) DEFAULT NULL,
  `bank_account_number` varchar(50) DEFAULT NULL,
  `bank_account_name` varchar(100) DEFAULT NULL,
  `return_shipping_fee` decimal(12,0) DEFAULT '0',
  `return_shipping_payer` varchar(20) DEFAULT 'CUSTOMER' COMMENT 'CUSTOMER / SHOP',
  `return_tracking_code` varchar(100) DEFAULT NULL,
  `customer_shipping_fee` decimal(12,0) DEFAULT NULL,
  `shipping_receipt_url` varchar(500) DEFAULT NULL,
  `created_by` int NOT NULL,
  `requested_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `processed_by` int DEFAULT NULL,
  `processed_at` datetime DEFAULT NULL,
  PRIMARY KEY (`return_request_id`),
  KEY `ix_return_request_1` (`order_id`,`requested_at`),
  KEY `ix_return_request_2` (`status`,`requested_at`),
  KEY `fk_return_request_user_id` (`user_id`),
  KEY `fk_return_request_created_by` (`created_by`),
  KEY `fk_return_request_processed_by` (`processed_by`),
  CONSTRAINT `fk_return_request_order_id` FOREIGN KEY (`order_id`) REFERENCES `orders` (`order_id`),
  CONSTRAINT `fk_return_request_user_id` FOREIGN KEY (`user_id`) REFERENCES `user` (`user_id`),
  CONSTRAINT `fk_return_request_created_by` FOREIGN KEY (`created_by`) REFERENCES `user` (`user_id`),
  CONSTRAINT `fk_return_request_processed_by` FOREIGN KEY (`processed_by`) REFERENCES `user` (`user_id`),
  CONSTRAINT `ck_return_request_1` CHECK (`status` in ('PENDING','APPROVED','REJECTED','RECEIVED','COMPLETED')),
  CONSTRAINT `ck_return_request_2` CHECK (`request_type` in ('RETURN','EXCHANGE'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- ------------------------------------------------------------------ 20. return_request_item
CREATE TABLE `return_request_item` (
  `return_request_item_id` int NOT NULL AUTO_INCREMENT,
  `return_request_id` int NOT NULL,
  `order_item_id` int NOT NULL,
  `quantity_returned` int NOT NULL,
  `quantity_received` int NOT NULL DEFAULT '0',
  `quantity_restocked` int NOT NULL DEFAULT '0',
  `refund_amount` decimal(12,0) NOT NULL DEFAULT '0',
  `item_reason` varchar(255) DEFAULT NULL,
  PRIMARY KEY (`return_request_item_id`),
  KEY `fk_return_request_item_return_request_id` (`return_request_id`),
  KEY `fk_return_request_item_order_item_id` (`order_item_id`),
  CONSTRAINT `fk_return_request_item_return_request_id` FOREIGN KEY (`return_request_id`) REFERENCES `return_request` (`return_request_id`),
  CONSTRAINT `fk_return_request_item_order_item_id` FOREIGN KEY (`order_item_id`) REFERENCES `order_item` (`order_item_id`),
  CONSTRAINT `ck_return_request_item_1` CHECK (`quantity_returned` > 0),
  CONSTRAINT `ck_return_request_item_2` CHECK (`quantity_received` between 0 and `quantity_returned`),
  CONSTRAINT `ck_return_request_item_3` CHECK (`quantity_restocked` between 0 and `quantity_received`),
  CONSTRAINT `ck_return_request_item_4` CHECK (`refund_amount` >= 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- ------------------------------------------------------------------ 21. rack
CREATE TABLE `rack` (
  `rack_id` int NOT NULL AUTO_INCREMENT,
  `rack_code` varchar(100) NOT NULL COMMENT 'Mã kệ, vd A, Quần1, Kệ Để Quần Jin',
  `zone` varchar(50) DEFAULT NULL,
  `coordinate_x` decimal(8,2) NOT NULL COMMENT 'Tọa độ trên bản đồ 2D',
  `coordinate_y` decimal(8,2) NOT NULL,
  `is_active` tinyint(1) NOT NULL DEFAULT '1',
  PRIMARY KEY (`rack_id`),
  UNIQUE KEY `uq_rack_1` (`rack_code`),
  CONSTRAINT `ck_rack_1` CHECK (`is_active` in (0,1))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- ------------------------------------------------------------------ 22. shelf_level
CREATE TABLE `shelf_level` (
  `shelf_level_id` int NOT NULL AUTO_INCREMENT,
  `rack_id` int NOT NULL,
  `level_number` int NOT NULL,
  `level_name` varchar(50) DEFAULT NULL COMMENT 'Tên tầng hiển thị; NULL = mã kệ + số tầng (vd A2)',
  `status` varchar(20) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NOT NULL DEFAULT 'AVAILABLE' COMMENT 'AVAILABLE / FULL / MAINTENANCE',
  `is_active` tinyint(1) NOT NULL DEFAULT '1',
  PRIMARY KEY (`shelf_level_id`),
  UNIQUE KEY `uq_shelf_level_1` (`rack_id`,`level_number`),
  CONSTRAINT `fk_shelf_level_rack_id` FOREIGN KEY (`rack_id`) REFERENCES `rack` (`rack_id`),
  CONSTRAINT `ck_shelf_level_1` CHECK (`level_number` > 0),
  CONSTRAINT `ck_shelf_level_2` CHECK (`status` in ('AVAILABLE','FULL','MAINTENANCE')),
  CONSTRAINT `ck_shelf_level_3` CHECK (`is_active` in (0,1))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- ------------------------------------------------------------------ 23. product_location
CREATE TABLE `product_location` (
  `product_location_id` int NOT NULL AUTO_INCREMENT,
  `detail_id` int NOT NULL,
  `shelf_level_id` int NOT NULL,
  `quantity` int NOT NULL DEFAULT '0',
  `description` text COMMENT 'Mô tả thực tế tại vị trí',
  `images` json DEFAULT NULL COMMENT 'Ảnh vị trí (thay bảng product_location_image): [{"url","public_id"}]',
  `updated_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`product_location_id`),
  UNIQUE KEY `uq_product_location_1` (`detail_id`,`shelf_level_id`),
  KEY `fk_product_location_shelf_level_id` (`shelf_level_id`),
  CONSTRAINT `fk_product_location_detail_id` FOREIGN KEY (`detail_id`) REFERENCES `product_detail` (`detail_id`),
  CONSTRAINT `fk_product_location_shelf_level_id` FOREIGN KEY (`shelf_level_id`) REFERENCES `shelf_level` (`shelf_level_id`),
  CONSTRAINT `ck_product_location_1` CHECK (`quantity` >= 0),
  CONSTRAINT `ck_product_location_images` CHECK (`images` is null or json_type(`images`) = 'ARRAY')
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- ------------------------------------------------------------------ 24. product_unit
CREATE TABLE `product_unit` (
  `unit_id` int NOT NULL AUTO_INCREMENT,
  `detail_id` int NOT NULL,
  `seq` int NOT NULL COMMENT 'Số thứ tự trong biến thể, không dùng lại',
  `serial_code` varchar(40) NOT NULL,
  `status` varchar(20) NOT NULL,
  `product_location_id` int DEFAULT NULL COMMENT 'NULL = chưa xếp vị trí',
  `note` varchar(255) DEFAULT NULL,
  `in_at` timestamp NULL DEFAULT NULL,
  `out_at` timestamp NULL DEFAULT NULL,
  `defect_status` varchar(20) DEFAULT NULL COMMENT 'NULL / OPEN / FIXED / DISCARDED / RETURNED / SOLD',
  `defect_types` varchar(500) DEFAULT NULL,
  `defect_note` varchar(500) DEFAULT NULL,
  `defect_source` varchar(20) DEFAULT NULL COMMENT 'SUPPLIER / WAREHOUSE / CUSTOMER',
  `defect_photos` varchar(1000) DEFAULT NULL,
  `defect_by` int DEFAULT NULL,
  `defect_at` timestamp NULL DEFAULT NULL,
  `defect_resolved_by` int DEFAULT NULL,
  `defect_resolved_at` timestamp NULL DEFAULT NULL,
  `defect_resolve_note` varchar(255) DEFAULT NULL,
  `created_at` timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `updated_at` timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`unit_id`),
  UNIQUE KEY `uq_product_unit_serial` (`serial_code`),
  UNIQUE KEY `uq_product_unit_seq` (`detail_id`,`seq`),
  KEY `ix_product_unit_stock` (`detail_id`,`status`,`product_location_id`),
  KEY `ix_product_unit_defect` (`defect_status`,`detail_id`),
  CONSTRAINT `fk_product_unit_detail` FOREIGN KEY (`detail_id`) REFERENCES `product_detail` (`detail_id`),
  CONSTRAINT `ck_product_unit_status` CHECK (`status` in ('PENDING','IN_STOCK','SOLD','RETURNED_SUPPLIER','LOST','VOID')),
  CONSTRAINT `ck_product_unit_defect_status` CHECK (`defect_status` is null or `defect_status` in ('OPEN','FIXED','DISCARDED','RETURNED','SOLD')),
  CONSTRAINT `ck_product_unit_defect_source` CHECK (`defect_source` is null or `defect_source` in ('SUPPLIER','WAREHOUSE','CUSTOMER'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- ------------------------------------------------------------------ 25. stock_receipt
CREATE TABLE `stock_receipt` (
  `receipt_id` int NOT NULL AUTO_INCREMENT,
  `receipt_type` varchar(20) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NOT NULL COMMENT 'PURCHASE_ORDER / RECEIPT / SUPPLIER_RETURN',
  `source_receipt_id` int DEFAULT NULL COMMENT 'Phiếu nhập trỏ về phiếu đặt gốc',
  `manufacturer_name` varchar(200) DEFAULT NULL,
  `receipt_date` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `status` varchar(30) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NOT NULL DEFAULT 'DRAFT',
  `note` varchar(255) DEFAULT NULL,
  `receive_note` varchar(255) DEFAULT NULL,
  `created_by` int NOT NULL,
  `confirmed_by` int DEFAULT NULL,
  `confirmed_at` datetime DEFAULT NULL,
  `rejection_reason` varchar(255) DEFAULT NULL,
  `closed_at` datetime DEFAULT NULL,
  `close_reason` varchar(255) DEFAULT NULL,
  `paid_before_tracking` decimal(12,0) DEFAULT NULL,
  PRIMARY KEY (`receipt_id`),
  KEY `ix_stock_receipt_1` (`status`,`receipt_date`),
  KEY `fk_stock_receipt_created_by` (`created_by`),
  KEY `fk_stock_receipt_confirmed_by` (`confirmed_by`),
  KEY `ix_receipt_source` (`source_receipt_id`),
  CONSTRAINT `fk_receipt_source` FOREIGN KEY (`source_receipt_id`) REFERENCES `stock_receipt` (`receipt_id`),
  CONSTRAINT `fk_stock_receipt_created_by` FOREIGN KEY (`created_by`) REFERENCES `user` (`user_id`),
  CONSTRAINT `fk_stock_receipt_confirmed_by` FOREIGN KEY (`confirmed_by`) REFERENCES `user` (`user_id`),
  CONSTRAINT `ck_receipt_type` CHECK (`receipt_type` in ('PURCHASE_ORDER','RECEIPT','SUPPLIER_RETURN')),
  CONSTRAINT `ck_stock_receipt_1` CHECK (`status` in ('DRAFT','PENDING_CONFIRMATION','CONFIRMED','REJECTED','CANCELLED','CLOSED','APPROVED')),
  CONSTRAINT `ck_stock_receipt_paid_before` CHECK (`paid_before_tracking` is null or `paid_before_tracking` >= 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- ------------------------------------------------------------------ 26. stock_receipt_item
CREATE TABLE `stock_receipt_item` (
  `receipt_item_id` int NOT NULL AUTO_INCREMENT,
  `receipt_id` int NOT NULL,
  `detail_id` int NOT NULL,
  `source_receipt_item_id` int DEFAULT NULL,
  `quantity` int NOT NULL,
  `expected_quantity` int DEFAULT NULL,
  `scanned_quantity` int NOT NULL DEFAULT '0',
  `unit_price` decimal(12,0) NOT NULL,
  PRIMARY KEY (`receipt_item_id`),
  KEY `fk_stock_receipt_item_receipt_id` (`receipt_id`),
  KEY `fk_stock_receipt_item_detail_id` (`detail_id`),
  KEY `ix_receipt_item_source` (`source_receipt_item_id`),
  CONSTRAINT `fk_stock_receipt_item_receipt_id` FOREIGN KEY (`receipt_id`) REFERENCES `stock_receipt` (`receipt_id`),
  CONSTRAINT `fk_stock_receipt_item_detail_id` FOREIGN KEY (`detail_id`) REFERENCES `product_detail` (`detail_id`),
  CONSTRAINT `fk_receipt_item_source` FOREIGN KEY (`source_receipt_item_id`) REFERENCES `stock_receipt_item` (`receipt_item_id`),
  CONSTRAINT `ck_stock_receipt_item_1` CHECK (`quantity` > 0),
  CONSTRAINT `ck_receipt_item_price` CHECK (`unit_price` >= 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- ------------------------------------------------------------------ 27. stock_adjustment
CREATE TABLE `stock_adjustment` (
  `adjustment_id` int NOT NULL AUTO_INCREMENT,
  `detail_id` int NOT NULL,
  `movement_type` varchar(30) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NOT NULL DEFAULT 'ADJUSTMENT',
  `quantity_change` int NOT NULL COMMENT 'MOVE = 0, nhập/hoàn dương, xuất âm',
  `movement_quantity` int DEFAULT NULL,
  `source_location_id` int DEFAULT NULL,
  `destination_location_id` int DEFAULT NULL,
  `order_item_id` int DEFAULT NULL,
  `receipt_item_id` int DEFAULT NULL,
  `return_request_item_id` int DEFAULT NULL,
  `reason` varchar(255) NOT NULL,
  `idempotency_key` varchar(100) DEFAULT NULL,
  `adjusted_by` int NOT NULL,
  `adjusted_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  -- Yêu cầu xếp/chuyển kệ: một dòng MOVE (quantity_change = 0) có request_status; NULL = biến động kho thật
  `request_status` varchar(20) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin DEFAULT NULL COMMENT 'NULL / PENDING / APPROVED / REJECTED / CANCELLED',
  `request_shelf_id` int DEFAULT NULL COMMENT 'Yêu cầu: tầng đích; NULL = đưa về phần chưa xếp',
  `request_note` varchar(2000) DEFAULT NULL COMMENT 'Yêu cầu: mô tả vị trí',
  `request_photo_keys` varchar(400) DEFAULT NULL COMMENT 'Yêu cầu: mã ảnh tại vị trí, cách nhau dấu phẩy',
  `decided_by` int DEFAULT NULL COMMENT 'Yêu cầu: người xác nhận / từ chối / tự hủy',
  `decided_at` datetime DEFAULT NULL,
  PRIMARY KEY (`adjustment_id`),
  UNIQUE KEY `uq_stock_adjustment_1` (`idempotency_key`),
  KEY `ix_stock_adjustment_1` (`detail_id`,`adjusted_at`),
  KEY `ix_stock_adjustment_2` (`order_item_id`,`adjusted_at`),
  KEY `fk_stock_adjustment_adjusted_by` (`adjusted_by`),
  KEY `fk_stock_adjustment_source_location_id` (`source_location_id`),
  KEY `fk_stock_adjustment_destination_location_id` (`destination_location_id`),
  KEY `fk_stock_adjustment_receipt_item_id` (`receipt_item_id`),
  KEY `fk_stock_adjustment_return_request_item_id` (`return_request_item_id`),
  KEY `ix_stock_adjustment_request` (`request_status`),
  KEY `fk_stock_adjustment_request_shelf` (`request_shelf_id`),
  KEY `fk_stock_adjustment_decided_by` (`decided_by`),
  CONSTRAINT `fk_stock_adjustment_request_shelf` FOREIGN KEY (`request_shelf_id`) REFERENCES `shelf_level` (`shelf_level_id`),
  CONSTRAINT `fk_stock_adjustment_decided_by` FOREIGN KEY (`decided_by`) REFERENCES `user` (`user_id`),
  CONSTRAINT `ck_stock_adjustment_request` CHECK (`request_status` is null
      or (`request_status` in ('PENDING','APPROVED','REJECTED','CANCELLED') and `movement_type` = 'MOVE')),
  CONSTRAINT `fk_stock_adjustment_detail_id` FOREIGN KEY (`detail_id`) REFERENCES `product_detail` (`detail_id`),
  CONSTRAINT `fk_stock_adjustment_adjusted_by` FOREIGN KEY (`adjusted_by`) REFERENCES `user` (`user_id`),
  CONSTRAINT `fk_stock_adjustment_source_location_id` FOREIGN KEY (`source_location_id`) REFERENCES `product_location` (`product_location_id`),
  CONSTRAINT `fk_stock_adjustment_destination_location_id` FOREIGN KEY (`destination_location_id`) REFERENCES `product_location` (`product_location_id`),
  CONSTRAINT `fk_stock_adjustment_order_item_id` FOREIGN KEY (`order_item_id`) REFERENCES `order_item` (`order_item_id`),
  CONSTRAINT `fk_stock_adjustment_receipt_item_id` FOREIGN KEY (`receipt_item_id`) REFERENCES `stock_receipt_item` (`receipt_item_id`),
  CONSTRAINT `fk_stock_adjustment_return_request_item_id` FOREIGN KEY (`return_request_item_id`) REFERENCES `return_request_item` (`return_request_item_id`),
  CONSTRAINT `ck_stock_adjustment_1` CHECK (`movement_type` in ('ADJUSTMENT','RECEIPT','ORDER_OUT','MOVE','RESTOCK','SUPPLIER_RETURN')),
  CONSTRAINT `ck_stock_adjustment_2` CHECK (`movement_quantity` > 0),
  CONSTRAINT `ck_stock_adjustment_3` CHECK (((`movement_type` = 'MOVE') and (`quantity_change` = 0) and (`movement_quantity` is not null))
      or ((`movement_type` <> 'MOVE') and (`quantity_change` <> 0))),
  CONSTRAINT `ck_stock_adjustment_4` CHECK ((`movement_type` not in ('RECEIPT','RESTOCK')) or (`quantity_change` > 0)),
  CONSTRAINT `ck_stock_adjustment_5` CHECK ((`movement_type` <> 'ORDER_OUT') or (`quantity_change` < 0)),
  CONSTRAINT `ck_stock_adjustment_6` CHECK ((`movement_type` = 'MOVE') or (`movement_quantity` is null) or (`movement_quantity` = abs(`quantity_change`)))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- ------------------------------------------------------------------ 28. stock_count
CREATE TABLE `stock_count` (
  `count_id` int NOT NULL AUTO_INCREMENT,
  `status` varchar(30) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NOT NULL DEFAULT 'DRAFT' COMMENT 'DRAFT / PENDING_CONFIRMATION / CONFIRMED / REJECTED / CANCELLED',
  `note` varchar(255) DEFAULT NULL,
  `request_key` varchar(36) DEFAULT NULL COMMENT 'Chống tạo trùng khi bấm lặp',
  `created_by` int NOT NULL,
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `counted_at` datetime NOT NULL COMMENT 'Thời điểm chụp số hệ thống',
  `confirmed_by` int DEFAULT NULL,
  `confirmed_at` datetime DEFAULT NULL,
  `rejection_reason` varchar(255) DEFAULT NULL,
  PRIMARY KEY (`count_id`),
  UNIQUE KEY `uq_stock_count_request` (`request_key`),
  KEY `ix_stock_count_status` (`status`,`created_at`),
  KEY `fk_stock_count_created_by` (`created_by`),
  KEY `fk_stock_count_confirmed_by` (`confirmed_by`),
  CONSTRAINT `fk_stock_count_created_by` FOREIGN KEY (`created_by`) REFERENCES `user` (`user_id`),
  CONSTRAINT `fk_stock_count_confirmed_by` FOREIGN KEY (`confirmed_by`) REFERENCES `user` (`user_id`),
  CONSTRAINT `ck_stock_count_status` CHECK (`status` in ('DRAFT','PENDING_CONFIRMATION','CONFIRMED','REJECTED','CANCELLED'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- ------------------------------------------------------------------ 29. stock_count_item
CREATE TABLE `stock_count_item` (
  `count_item_id` int NOT NULL AUTO_INCREMENT,
  `count_id` int NOT NULL,
  `detail_id` int NOT NULL,
  `product_location_id` int DEFAULT NULL COMMENT 'NULL = phần chưa xếp vị trí',
  `system_quantity` int NOT NULL,
  `counted_quantity` int NOT NULL,
  `reason_code` varchar(20) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin DEFAULT NULL COMMENT 'Bắt buộc khi lệch: COUNT_ERROR / DAMAGED / LOST / FOUND / MISSING_DOCUMENT',
  `note` varchar(255) DEFAULT NULL,
  PRIMARY KEY (`count_item_id`),
  KEY `ix_stock_count_item_count` (`count_id`),
  KEY `ix_stock_count_item_detail` (`detail_id`),
  KEY `fk_stock_count_item_location` (`product_location_id`),
  CONSTRAINT `fk_stock_count_item_count` FOREIGN KEY (`count_id`) REFERENCES `stock_count` (`count_id`),
  CONSTRAINT `fk_stock_count_item_detail` FOREIGN KEY (`detail_id`) REFERENCES `product_detail` (`detail_id`),
  CONSTRAINT `fk_stock_count_item_location` FOREIGN KEY (`product_location_id`) REFERENCES `product_location` (`product_location_id`),
  CONSTRAINT `ck_stock_count_item_1` CHECK (`system_quantity` >= 0 and `counted_quantity` >= 0),
  CONSTRAINT `ck_stock_count_item_2` CHECK (`reason_code` is null or `reason_code` in ('COUNT_ERROR','DAMAGED','LOST','FOUND','MISSING_DOCUMENT'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- ------------------------------------------------------------------ 30. supplier_settlement
CREATE TABLE `supplier_settlement` (
  `settlement_id` int NOT NULL AUTO_INCREMENT,
  `settlement_type` varchar(20) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NOT NULL COMMENT 'PAYMENT / REFUND / DEBT_OFFSET / CREDIT_HOLD / CREDIT_USE / EXCHANGE',
  `supplier_name` varchar(200) NOT NULL,
  `return_id` int DEFAULT NULL,
  `return_item_id` int DEFAULT NULL,
  `target_receipt_id` int DEFAULT NULL,
  `quantity` int DEFAULT NULL,
  `amount` decimal(12,0) NOT NULL,
  `payment_method` varchar(20) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin DEFAULT NULL COMMENT 'CASH / BANK_TRANSFER',
  `transaction_date` date NOT NULL,
  `note` varchar(255) DEFAULT NULL,
  `request_key` varchar(36) NOT NULL,
  `created_by` int NOT NULL,
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `voided_by` int DEFAULT NULL,
  `voided_at` datetime DEFAULT NULL,
  `void_reason` varchar(255) DEFAULT NULL,
  PRIMARY KEY (`settlement_id`),
  UNIQUE KEY `uq_supplier_settlement_1` (`request_key`),
  KEY `ix_supplier_settlement_return` (`return_id`),
  KEY `ix_supplier_settlement_target` (`target_receipt_id`),
  KEY `ix_supplier_settlement_item` (`return_item_id`),
  KEY `fk_supplier_settlement_created_by` (`created_by`),
  KEY `fk_supplier_settlement_voided_by` (`voided_by`),
  CONSTRAINT `fk_supplier_settlement_return` FOREIGN KEY (`return_id`) REFERENCES `stock_receipt` (`receipt_id`),
  CONSTRAINT `fk_supplier_settlement_item` FOREIGN KEY (`return_item_id`) REFERENCES `stock_receipt_item` (`receipt_item_id`),
  CONSTRAINT `fk_supplier_settlement_target` FOREIGN KEY (`target_receipt_id`) REFERENCES `stock_receipt` (`receipt_id`),
  CONSTRAINT `fk_supplier_settlement_created_by` FOREIGN KEY (`created_by`) REFERENCES `user` (`user_id`),
  CONSTRAINT `fk_supplier_settlement_voided_by` FOREIGN KEY (`voided_by`) REFERENCES `user` (`user_id`),
  CONSTRAINT `ck_supplier_settlement_1` CHECK (`settlement_type` in ('PAYMENT','REFUND','DEBT_OFFSET','CREDIT_HOLD','CREDIT_USE','EXCHANGE')),
  CONSTRAINT `ck_supplier_settlement_2` CHECK (`amount` > 0),
  CONSTRAINT `ck_supplier_settlement_3` CHECK (`payment_method` is null or `payment_method` in ('CASH','BANK_TRANSFER')),
  CONSTRAINT `ck_supplier_settlement_4` CHECK (
       ((`settlement_type` = 'PAYMENT') and (`return_id` is null) and (`target_receipt_id` is not null) and (`payment_method` is not null))
    or ((`settlement_type` = 'REFUND') and (`return_id` is not null) and (`target_receipt_id` is null) and (`payment_method` is not null))
    or ((`settlement_type` = 'DEBT_OFFSET') and (`return_id` is not null) and (`target_receipt_id` is not null))
    or ((`settlement_type` = 'CREDIT_HOLD') and (`return_id` is not null) and (`target_receipt_id` is null))
    or ((`settlement_type` = 'CREDIT_USE') and (`return_id` is null) and (`target_receipt_id` is not null))
    or ((`settlement_type` = 'EXCHANGE') and (`return_id` is not null) and (`return_item_id` is not null)
        and (`quantity` is not null) and (`quantity` > 0) and (`target_receipt_id` is null))),
  CONSTRAINT `ck_supplier_settlement_5` CHECK ((`voided_at` is null) = (`voided_by` is null))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- ------------------------------------------------------------------ Dữ liệu cấu hình website
INSERT INTO `website_setting` (`setting_key`, `setting_value`) VALUES
  ('about', 'Thời trang tối giản, dễ phối cho mọi ngày\nGiao hàng toàn quốc\nThanh toán khi nhận hàng hoặc chuyển khoản'),
  ('address', '12, Xã Bình, Xã Bình Minh, Thành phố Hà Nội'),
  ('announcement', 'Giao hàng toàn quốc — Thanh toán khi nhận hàng hoặc chuyển khoản'),
  ('closingNote', 'THORS luôn đồng hành cùng bạn!'),
  ('email', ''),
  ('hotline', '0123.498.765'),
  ('tagline', 'Thời trang tối giản, chất liệu bền đẹp — giao tận nhà.'),
  -- Dòng khóa (thay khóa trên bảng role cũ): thao tác kho và cấp tài khoản lần lượt từng cái; trang cài đặt không hiện
  ('lock.identity', ''),
  ('lock.warehouse', '');

SET FOREIGN_KEY_CHECKS = @OLD_FOREIGN_KEY_CHECKS;
