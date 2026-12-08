-- =====================================================================================
-- THORS - SQL_v4: lược đồ rút gọn còn 30 bảng (đã tính bảng trung gian promotion_product)
-- Tạo từ SQL_v3.sql + các migration tới 2026-12-05. CHỈ TẠO DB MỚI, KHÔNG chạy lên DB dùng chung.
--
-- Bỏ hẳn (code không dùng hoặc tính năng đã bỏ):
--   work_shift, shift_change_request, discount_code, image_search,
--   tryon_job, tryon_job_item, tryon_model, product_style
-- Gộp bảng:
--   role                          -> user.role (enum)
--   user_password_change_required -> user.must_change_password
--   notification_mute             -> user.muted_notification_types
--   body_profile                  -> user.body_profile (JSON, chỉ số đo cho gợi ý size; bỏ birth_year,
--                                    occupation, preferred_styles, avoid_colors vì chỉ try-on/outfit dùng)
--   cart + cart_item              -> cart_item(user_id, detail_id, quantity)
--   notification + user_notification -> notification (mỗi người nhận một dòng)
--   chat_conversation             -> chat_message.customer_id + chat_message.read_at
--   invoice                       -> orders.order_number (đơn tại quầy dùng mã đơn làm số hóa đơn)
--   product_size_chart            -> product.size_chart (JSON)
-- Gộp trường cùng mục đích nằm rải ở nhiều bảng:
--   ẢNH: product_image, product_location_image, ảnh xác nhận giao, return_request.evidence_urls,
--        return_request.shipping_receipt_url, ảnh lỗi product_unit  -> một bảng media(owner_type, owner_id)
--   VẬN CHUYỂN: order_delivery_proof, cột giao vận của orders, orders.shipping_payer,
--        return_request.return_tracking_code / return_shipping_fee / return_shipping_payer /
--        customer_shipping_fee  -> một bảng shipment (direction OUTBOUND / RETURN)
--   TÀI KHOẢN HOÀN TIỀN: orders.refund_* + return_request.bank_*  -> payment.refund_*
--   THÔNG TIN KHÁCH: return_request.user_id / customer_name / customer_phone -> lấy từ orders
--   NGƯỜI TẠO ĐƠN: orders.created_by gộp vào orders.user_id (code luôn ghi hai cột bằng nhau)
--   PHƯƠNG THỨC THANH TOÁN: payment.payment_method bỏ, dùng orders.payment_method
--   GIẢM GIÁ: orders.promotion_discount_amount + manual_discount_amount -> discount_amount
--   LÝ DO: stock_receipt.rejection_reason + close_reason -> status_reason; stock_count.rejection_reason -> status_reason
--   NHÀ CUNG CẤP: supplier_settlement.supplier_name bỏ, lấy từ stock_receipt.manufacturer_name qua return_id / target_receipt_id
--   KHÓA CHỐNG TRÙNG: stock_adjustment.idempotency_key đổi tên thành request_key
--   KIỂU CỜ 0/1: mọi cột tinyint(1) đổi thành int (vẫn CHECK in (0,1))
--   TRẠNG THÁI: shelf_level.is_active gộp vào shelf_level.status (INACTIVE)
--   THỜI ĐIỂM NHẬP: product_unit.in_at gộp vào created_at
--   ĐÃ ĐỌC: notification.is_read gộp vào read_at (NULL = chưa đọc)
--   TÁC NHÂN: audit_log.actor_type gộp vào user_id (NULL = SYSTEM)
--   KHÓA CHỐNG TRÙNG: orders.stock_hold_key đổi tên thành request_key như stock_count, supplier_settlement
--   NGÀY TẠO SẢN PHẨM: product_image.uploaded_at (trước dùng thay ngày tạo) -> product.created_at
-- Cột bỏ vì không dùng hoặc chỉ ghi mà không đọc:
--   orders: discount_code_id, delivery_distance_m, delivery_distance_approx, related_order_id,
--           stock_hold_payment_id, stock_hold_expires_at, stock_hold_paid_at, stock_hold_closed_at,
--           stock_hold_close_reason, delivery_district_id, delivery_ward_code, delivery_lat, delivery_lng,
--           coupon_discount_amount, coupon_code_snapshot (không còn mã giảm giá),
--           preparation_status (không chỗ nào đổi giá trị, luôn NOT_STARTED),
--           stock_hold_status (không chỗ nào đặt TEMPORARY/PAID nên luôn NONE),
--           stock_hold_created_at (không chỗ nào ghi, luôn NULL)
--   shipment: provider_shipment_id (= tracking_number), shipping_service_code, carrier_shipping_fee,
--             cod_amount (chỉ ghi, không đọc)
--   chat_knowledge.knowledge_id (khóa chính theo source_type + source_key)
--   product_unit.out_at (chỉ ghi, không đọc)
--   payment: refund_history, payer_bank_name, refund_bank_name (tra tên ngân hàng từ BIN)
--   user.address (trùng shipping_address); shipping_address.latitude, longitude
--   product_unit: in_receipt_item_id, out_order_item_id, out_receipt_item_id, scanned_at, printed_at;
--                 9 cột defect_* -> defect_info (JSON), giữ defect_status
--   stock_adjustment.original_out_adjustment_id
-- Thêm mới: product.created_at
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
  `avatar_url` varchar(500) DEFAULT NULL,
  `password_hash` varchar(255) NOT NULL COMMENT 'Lưu hash, không lưu mật khẩu thô',
  `must_change_password` int NOT NULL DEFAULT '0' COMMENT '1 = phải đổi mật khẩu ở lần đăng nhập tới (thay bảng user_password_change_required)',
  `account_status` varchar(20) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NOT NULL DEFAULT 'ACTIVE' COMMENT 'PENDING_VERIFICATION / ACTIVE / LOCKED / DISABLED',
  `email_verified_at` datetime DEFAULT NULL,
  `verification_code_hash` varchar(255) DEFAULT NULL COMMENT 'HMAC-SHA256 của OTP',
  `verification_expires_at` datetime DEFAULT NULL,
  `verification_attempt_count` int NOT NULL DEFAULT '0',
  `muted_notification_types` varchar(200) DEFAULT NULL COMMENT 'Các notification.type đã tắt, cách nhau dấu phẩy (thay bảng notification_mute)',
  `body_profile` json DEFAULT NULL COMMENT 'Số đo cơ thể (thay bảng body_profile); NULL = chưa khai. {"gender":"MALE|FEMALE","height_cm","weight_kg","chest_cm","waist_cm","hip_cm","foot_length_cm","fit_preference":"SLIM|REGULAR|LOOSE","updated_at"} - chỉ phục vụ gợi ý size',
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `updated_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`user_id`),
  UNIQUE KEY `uq_user_email` (`email`),
  KEY `ix_user_role` (`role`),
  CONSTRAINT `ck_user_role` CHECK (`role` in ('ADMIN','OWNER','FAMILY_MEMBER','STAFF','CUSTOMER')),
  CONSTRAINT `ck_user_status` CHECK (`account_status` in ('PENDING_VERIFICATION','ACTIVE','LOCKED','DISABLED')),
  CONSTRAINT `ck_user_must_change` CHECK (`must_change_password` in (0,1)),
  CONSTRAINT `ck_user_body` CHECK (`body_profile` is null or (json_type(`body_profile`) = 'OBJECT'
      and json_contains_path(`body_profile`, 'all', '$.gender', '$.height_cm', '$.weight_kg')))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- ------------------------------------------------------------------ 2. audit_log
CREATE TABLE `audit_log` (
  `log_id` bigint NOT NULL AUTO_INCREMENT,
  `user_id` int DEFAULT NULL COMMENT 'Người thao tác; NULL = hệ thống (gộp actor_type, code luôn ghi SYSTEM khi user_id NULL)',
  `action_type` varchar(50) NOT NULL,
  `entity_affected` varchar(100) NOT NULL,
  `entity_id` bigint DEFAULT NULL,
  `old_value` text,
  `new_value` text,
  `performed_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`log_id`),
  KEY `ix_audit_log_1` (`entity_affected`,`entity_id`,`performed_at`),
  KEY `ix_audit_log_2` (`user_id`,`performed_at`),
  CONSTRAINT `fk_audit_log_user_id` FOREIGN KEY (`user_id`) REFERENCES `user` (`user_id`)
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
  `is_default` int NOT NULL DEFAULT '0',
  `is_deleted` int NOT NULL DEFAULT '0',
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
  `read_at` datetime DEFAULT NULL COMMENT 'NULL = chưa đọc (gộp is_read)',
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`notification_id`),
  KEY `ix_notification_user_read` (`user_id`,`read_at`),
  KEY `ix_notification_user_created` (`user_id`,`created_at`),
  CONSTRAINT `fk_notification_user_id` FOREIGN KEY (`user_id`) REFERENCES `user` (`user_id`)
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
  `source_type` varchar(10) NOT NULL,
  `source_key` varchar(50) NOT NULL,
  `content` text NOT NULL,
  `content_hash` char(64) NOT NULL,
  `embedding` blob NOT NULL,
  `model` varchar(60) NOT NULL,
  `updated_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`source_type`,`source_key`)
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
  `online_sales_enabled` int NOT NULL DEFAULT '0',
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

-- ------------------------------------------------------------------ 11. media (mọi danh sách ảnh trong hệ thống)
-- Thay product_image, product_location.images, ảnh xác nhận giao hàng, ảnh bằng chứng trả hàng,
-- biên lai gửi hoàn và ảnh lỗi sản phẩm. Ảnh đơn lẻ (avatar, ảnh trong tin nhắn chat) vẫn là cột.
CREATE TABLE `media` (
  `media_id` int NOT NULL AUTO_INCREMENT,
  `owner_type` varchar(20) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NOT NULL COMMENT 'PRODUCT / LOCATION / DELIVERY_PROOF / RETURN_EVIDENCE / RETURN_RECEIPT / UNIT_DEFECT',
  `owner_id` int NOT NULL COMMENT 'product_id / product_location_id / shipment_id / return_request_id / unit_id theo owner_type',
  `url` varchar(500) NOT NULL,
  `cloud_public_id` varchar(255) DEFAULT NULL COMMENT 'Để thay/xóa ảnh trên Cloudinary',
  `is_primary` int NOT NULL DEFAULT '0' COMMENT 'Ảnh đại diện (dùng cho PRODUCT)',
  `uploaded_by` int DEFAULT NULL,
  `deleted_at` datetime DEFAULT NULL COMMENT 'Xóa mềm',
  PRIMARY KEY (`media_id`),
  KEY `ix_media_owner` (`owner_type`,`owner_id`,`deleted_at`),
  KEY `fk_media_uploaded_by` (`uploaded_by`),
  CONSTRAINT `fk_media_uploaded_by` FOREIGN KEY (`uploaded_by`) REFERENCES `user` (`user_id`),
  CONSTRAINT `ck_media_owner_type` CHECK (`owner_type` in ('PRODUCT','LOCATION','DELIVERY_PROOF','RETURN_EVIDENCE','RETURN_RECEIPT','UNIT_DEFECT')),
  CONSTRAINT `ck_media_primary` CHECK (`is_primary` in (0,1))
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

-- ------------------------------------------------------------------ 15. orders (62 cột -> 25 cột)
CREATE TABLE `orders` (
  `order_id` int NOT NULL AUTO_INCREMENT,
  `order_number` varchar(30) NOT NULL COMMENT 'Mã đơn; đơn tại quầy dùng luôn làm số hóa đơn (thay bảng invoice)',
  `order_type` varchar(20) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NOT NULL COMMENT 'Online / In-Store',
  `user_id` int NOT NULL COMMENT 'Người tạo đơn - Online: khách đặt; In-Store: người bán (gộp created_by, code luôn ghi hai cột bằng nhau)',
  `confirmed_by` int DEFAULT NULL COMMENT 'Chỉ OWNER',
  `promotion_id` int DEFAULT NULL COMMENT 'Khuyến mãi cấp đơn (chỉ đơn online)',
  -- Thông tin khách / người nhận (đơn tại quầy: khách vãng lai, dùng khi đổi trả)
  `delivery_name` varchar(100) DEFAULT NULL,
  `delivery_phone` varchar(15) DEFAULT NULL,
  `delivery_address` varchar(255) DEFAULT NULL,
  `facebook_psid` varchar(64) DEFAULT NULL COMMENT 'Đơn tạo từ Facebook Messenger',
  -- Trạng thái
  `order_date` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `order_status` varchar(30) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NOT NULL,
  `confirmed_at` datetime DEFAULT NULL,
  `cancelled_at` datetime DEFAULT NULL,
  `cancel_reason` varchar(255) DEFAULT NULL,
  `payment_expires_at` datetime DEFAULT NULL COMMENT 'Hạn trả tiền online',
  `stock_deducted_at` datetime DEFAULT NULL COMMENT 'Đã trừ tồn; chống trừ hai lần',
  -- Thanh toán & tiền
  `payment_method` varchar(30) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NOT NULL COMMENT 'CASH / COD / ONLINE',
  `payment_status` varchar(30) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NOT NULL,
  `items_amount` decimal(12,0) NOT NULL COMMENT 'Tổng quantity × unit_price',
  `discount_amount` decimal(12,0) NOT NULL DEFAULT '0' COMMENT 'Có promotion_id: giảm theo khuyến mãi; không có: giảm tay tại quầy (gộp promotion_discount_amount + manual_discount_amount)',
  `shipping_fee` decimal(12,0) NOT NULL DEFAULT '0' COMMENT 'Phí ship khách trả; bên chịu phí ở shipment.fee_payer',
  `total_amount` decimal(12,0) NOT NULL,
  `promotion_name_snapshot` varchar(100) DEFAULT NULL,
  `request_key` varchar(100) DEFAULT NULL COMMENT 'Chống tạo đơn trùng khi bấm lặp / hóa đơn chờ tại quầy (đổi tên từ stock_hold_key, cùng mục đích với request_key ở stock_count, supplier_settlement)',
  PRIMARY KEY (`order_id`),
  UNIQUE KEY `uq_orders_number` (`order_number`),
  UNIQUE KEY `uq_orders_request_key` (`request_key`),
  KEY `ix_orders_1` (`order_status`,`payment_expires_at`),
  KEY `ix_orders_2` (`user_id`,`order_type`,`order_date`),
  KEY `fk_orders_promotion_id` (`promotion_id`),
  KEY `fk_orders_confirmed_by` (`confirmed_by`),
  CONSTRAINT `fk_orders_user_id` FOREIGN KEY (`user_id`) REFERENCES `user` (`user_id`),
  CONSTRAINT `fk_orders_confirmed_by` FOREIGN KEY (`confirmed_by`) REFERENCES `user` (`user_id`),
  CONSTRAINT `fk_orders_promotion_id` FOREIGN KEY (`promotion_id`) REFERENCES `promotion` (`promotion_id`),
  CONSTRAINT `ck_orders_type` CHECK (`order_type` in ('Online','In-Store')),
  CONSTRAINT `ck_orders_status` CHECK (`order_status` in ('AWAITING_PAYMENT','PENDING_CONFIRMATION','AWAITING_PICKUP','SHIPPING','DELIVERED','COMPLETED','CANCELLED','REJECTED','EXPIRED')),
  CONSTRAINT `ck_orders_pay_method` CHECK (`payment_method` in ('CASH','COD','ONLINE')),
  CONSTRAINT `ck_orders_pay_status` CHECK (`payment_status` in ('UNPAID','PAID','REFUND_PENDING','PARTIALLY_REFUNDED','REFUNDED','NOT_REQUIRED')),
  CONSTRAINT `ck_orders_amounts` CHECK (`total_amount` >= 0 and `items_amount` >= 0 and `discount_amount` >= 0 and `shipping_fee` >= 0)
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

-- ------------------------------------------------------------------ 17. shipment (giao đi và gửi hoàn dùng chung)
-- OUTBOUND: giao đơn cho khách (thay order_delivery_proof + cột giao vận cũ của orders, orders.shipping_payer).
-- RETURN: khách gửi hàng hoàn về (thay return_request.return_tracking_code / return_shipping_fee /
--         return_shipping_payer / customer_shipping_fee). Ảnh xác nhận giao, biên lai gửi hoàn nằm ở media.
CREATE TABLE `shipment` (
  `shipment_id` int NOT NULL AUTO_INCREMENT,
  `order_id` int NOT NULL,
  `return_request_id` int DEFAULT NULL COMMENT 'Chỉ có khi direction = RETURN',
  `direction` varchar(10) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NOT NULL DEFAULT 'OUTBOUND' COMMENT 'OUTBOUND / RETURN',
  `carrier` varchar(50) DEFAULT NULL COMMENT 'Đơn vị vận chuyển (GHN...); SELF = cửa hàng tự giao',
  `tracking_number` varchar(100) DEFAULT NULL COMMENT 'Mã vận đơn',
  `status` varchar(30) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin DEFAULT NULL,
  `fee` decimal(12,0) DEFAULT NULL COMMENT 'Phí vận chuyển thực tế của chuyến này',
  `fee_payer` varchar(10) DEFAULT NULL COMMENT 'SHOP / CUSTOMER',
  `package_weight_g` int DEFAULT NULL,
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `picked_up_at` datetime DEFAULT NULL,
  `delivered_at` datetime DEFAULT NULL,
  `updated_at` datetime DEFAULT NULL,
  `last_event_id` varchar(100) DEFAULT NULL COMMENT 'Chống xử lý lặp webhook',
  `fail_reason` varchar(255) DEFAULT NULL COMMENT 'Lý do giao không thành công gần nhất',
  `note` varchar(255) DEFAULT NULL COMMENT 'Ghi chú của người giao',
  `delivered_by` int DEFAULT NULL COMMENT 'Người bấm xác nhận đã giao (cửa hàng tự giao)',
  PRIMARY KEY (`shipment_id`),
  KEY `ix_shipment_order` (`order_id`,`direction`),
  UNIQUE KEY `uq_shipment_tracking` (`carrier`,`tracking_number`),
  KEY `ix_shipment_status` (`status`),
  KEY `fk_shipment_return_request` (`return_request_id`),
  KEY `fk_shipment_delivered_by` (`delivered_by`),
  CONSTRAINT `fk_shipment_order` FOREIGN KEY (`order_id`) REFERENCES `orders` (`order_id`),
  CONSTRAINT `fk_shipment_return_request` FOREIGN KEY (`return_request_id`) REFERENCES `return_request` (`return_request_id`),
  CONSTRAINT `fk_shipment_delivered_by` FOREIGN KEY (`delivered_by`) REFERENCES `user` (`user_id`),
  CONSTRAINT `ck_shipment_direction` CHECK ((`direction` = 'OUTBOUND' and `return_request_id` is null)
      or (`direction` = 'RETURN' and `return_request_id` is not null)),
  CONSTRAINT `ck_shipment_status` CHECK (`status` in ('CREATED','AWAITING_PICKUP','IN_TRANSIT','DELIVERED','FAILED','RETURNING','RETURNED','CANCELLED')),
  CONSTRAINT `ck_shipment_fee_payer` CHECK (`fee_payer` is null or `fee_payer` in ('SHOP','CUSTOMER')),
  CONSTRAINT `ck_shipment_fee` CHECK (`fee` >= 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- ------------------------------------------------------------------ 18. payment
CREATE TABLE `payment` (
  `payment_id` int NOT NULL AUTO_INCREMENT,
  `order_id` int NOT NULL COMMENT 'Một đơn có thể thử thanh toán nhiều lần',
  `provider` varchar(50) DEFAULT NULL COMMENT 'Cổng thanh toán (PayOS...); NULL = tiền mặt. Phương thức lấy theo orders.payment_method',
  `transaction_ref` varchar(100) DEFAULT NULL,
  `payment_status` varchar(20) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NOT NULL COMMENT 'PENDING / SUCCESS / FAILED / EXPIRED',
  `amount` decimal(12,0) NOT NULL,
  `attempted_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `paid_at` datetime DEFAULT NULL,
  `failure_reason` varchar(255) DEFAULT NULL,
  `payer_bank_bin` varchar(20) DEFAULT NULL COMMENT 'Tên ngân hàng tra từ BIN, không lưu',
  `payer_account_number` varchar(50) DEFAULT NULL,
  `payer_account_name` varchar(100) DEFAULT NULL,
  `refunded_amount` decimal(12,0) NOT NULL DEFAULT '0',
  `refund_bank_bin` varchar(20) DEFAULT NULL COMMENT 'Tài khoản nhận tiền hoàn, dùng chung cho hủy đơn và trả hàng (thay orders.refund_* và return_request.bank_*)',
  `refund_account_number` varchar(50) DEFAULT NULL,
  `refund_account_name` varchar(100) DEFAULT NULL,
  PRIMARY KEY (`payment_id`),
  UNIQUE KEY `uq_payment_1` (`transaction_ref`),
  KEY `ix_payment_1` (`order_id`,`payment_status`,`attempted_at`),
  CONSTRAINT `fk_payment_order_id` FOREIGN KEY (`order_id`) REFERENCES `orders` (`order_id`),
  CONSTRAINT `ck_payment_2` CHECK (`payment_status` in ('PENDING','SUCCESS','FAILED','EXPIRED')),
  CONSTRAINT `ck_payment_3` CHECK (`amount` > 0),
  CONSTRAINT `ck_payment_4` CHECK (`refunded_amount` between 0 and `amount`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- ------------------------------------------------------------------ 19. return_request
CREATE TABLE `return_request` (
  `return_request_id` int NOT NULL AUTO_INCREMENT,
  `order_id` int NOT NULL COMMENT 'Khách hàng, tên, SĐT lấy theo đơn (orders.user_id / delivery_name / delivery_phone)',
  `request_type` varchar(20) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NOT NULL COMMENT 'RETURN / EXCHANGE',
  `reason` text NOT NULL COMMENT 'Ảnh bằng chứng ở media (RETURN_EVIDENCE); vận chuyển hoàn ở shipment (RETURN)',
  `status` varchar(20) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NOT NULL COMMENT 'PENDING / APPROVED / REJECTED / RECEIVED / COMPLETED',
  `created_by` int NOT NULL COMMENT 'Khách (online) hoặc người bán ghi nhận (tại quầy)',
  `requested_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `processed_by` int DEFAULT NULL,
  `processed_at` datetime DEFAULT NULL,
  PRIMARY KEY (`return_request_id`),
  KEY `ix_return_request_1` (`order_id`,`requested_at`),
  KEY `ix_return_request_2` (`status`,`requested_at`),
  KEY `fk_return_request_created_by` (`created_by`),
  KEY `fk_return_request_processed_by` (`processed_by`),
  CONSTRAINT `fk_return_request_order_id` FOREIGN KEY (`order_id`) REFERENCES `orders` (`order_id`),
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
  `is_active` int NOT NULL DEFAULT '1',
  PRIMARY KEY (`rack_id`),
  UNIQUE KEY `uq_rack_1` (`rack_code`),
  CONSTRAINT `ck_rack_1` CHECK (`is_active` in (0,1))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- ------------------------------------------------------------------ 22. shelf_level
CREATE TABLE `shelf_level` (
  `shelf_level_id` int NOT NULL AUTO_INCREMENT,
  `rack_id` int NOT NULL,
  `level_number` int NOT NULL,
  `status` varchar(20) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NOT NULL DEFAULT 'AVAILABLE' COMMENT 'AVAILABLE / FULL / MAINTENANCE / INACTIVE (gộp is_active: INACTIVE = ngừng dùng)',
  PRIMARY KEY (`shelf_level_id`),
  UNIQUE KEY `uq_shelf_level_1` (`rack_id`,`level_number`),
  CONSTRAINT `fk_shelf_level_rack_id` FOREIGN KEY (`rack_id`) REFERENCES `rack` (`rack_id`),
  CONSTRAINT `ck_shelf_level_1` CHECK (`level_number` > 0),
  CONSTRAINT `ck_shelf_level_2` CHECK (`status` in ('AVAILABLE','FULL','MAINTENANCE','INACTIVE'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- ------------------------------------------------------------------ 23. product_location
CREATE TABLE `product_location` (
  `product_location_id` int NOT NULL AUTO_INCREMENT,
  `detail_id` int NOT NULL,
  `shelf_level_id` int NOT NULL,
  `quantity` int NOT NULL DEFAULT '0',
  `description` text COMMENT 'Mô tả thực tế tại vị trí; ảnh ở media (owner_type = LOCATION)',
  `updated_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`product_location_id`),
  UNIQUE KEY `uq_product_location_1` (`detail_id`,`shelf_level_id`),
  KEY `fk_product_location_shelf_level_id` (`shelf_level_id`),
  CONSTRAINT `fk_product_location_detail_id` FOREIGN KEY (`detail_id`) REFERENCES `product_detail` (`detail_id`),
  CONSTRAINT `fk_product_location_shelf_level_id` FOREIGN KEY (`shelf_level_id`) REFERENCES `shelf_level` (`shelf_level_id`),
  CONSTRAINT `ck_product_location_1` CHECK (`quantity` >= 0)) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- ------------------------------------------------------------------ 24. product_unit
CREATE TABLE `product_unit` (
  `unit_id` int NOT NULL AUTO_INCREMENT,
  `detail_id` int NOT NULL,
  `seq` int NOT NULL COMMENT 'Số thứ tự trong biến thể, không dùng lại',
  `serial_code` varchar(40) NOT NULL,
  `status` varchar(20) NOT NULL,
  `product_location_id` int DEFAULT NULL COMMENT 'NULL = chưa xếp vị trí',
  `note` varchar(255) DEFAULT NULL,
  `defect_status` varchar(20) DEFAULT NULL COMMENT 'NULL / OPEN / FIXED / DISCARDED / RETURNED / SOLD',
  `defect_info` json DEFAULT NULL COMMENT 'Chi tiết lỗi: {"types","note","source":"SUPPLIER|WAREHOUSE|CUSTOMER","by","at","resolved_by","resolved_at","resolve_note"}; ảnh lỗi ở media (owner_type = UNIT_DEFECT)',
  `created_at` timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT 'Lúc tạo = lúc nhập (thay in_at)',
  `updated_at` timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`unit_id`),
  UNIQUE KEY `uq_product_unit_serial` (`serial_code`),
  UNIQUE KEY `uq_product_unit_seq` (`detail_id`,`seq`),
  KEY `ix_product_unit_stock` (`detail_id`,`status`,`product_location_id`),
  KEY `ix_product_unit_defect` (`defect_status`,`detail_id`),
  CONSTRAINT `fk_product_unit_detail` FOREIGN KEY (`detail_id`) REFERENCES `product_detail` (`detail_id`),
  CONSTRAINT `ck_product_unit_status` CHECK (`status` in ('PENDING','IN_STOCK','SOLD','RETURNED_SUPPLIER','LOST','VOID')),
  CONSTRAINT `ck_product_unit_defect_status` CHECK (`defect_status` is null or `defect_status` in ('OPEN','FIXED','DISCARDED','RETURNED','SOLD')),
  CONSTRAINT `ck_product_unit_defect_info` CHECK (`defect_info` is null or json_type(`defect_info`) = 'OBJECT')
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
  `closed_at` datetime DEFAULT NULL,
  `status_reason` varchar(255) DEFAULT NULL COMMENT 'Lý do từ chối (REJECTED) hoặc lý do đóng phiếu (CLOSED)',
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
  `request_key` varchar(100) DEFAULT NULL COMMENT 'Chống ghi trùng (đổi tên từ idempotency_key cho thống nhất)',
  `adjusted_by` int NOT NULL,
  `adjusted_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`adjustment_id`),
  UNIQUE KEY `uq_stock_adjustment_request` (`request_key`),
  KEY `ix_stock_adjustment_1` (`detail_id`,`adjusted_at`),
  KEY `ix_stock_adjustment_2` (`order_item_id`,`adjusted_at`),
  KEY `fk_stock_adjustment_adjusted_by` (`adjusted_by`),
  KEY `fk_stock_adjustment_source_location_id` (`source_location_id`),
  KEY `fk_stock_adjustment_destination_location_id` (`destination_location_id`),
  KEY `fk_stock_adjustment_receipt_item_id` (`receipt_item_id`),
  KEY `fk_stock_adjustment_return_request_item_id` (`return_request_item_id`),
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
  `status_reason` varchar(255) DEFAULT NULL COMMENT 'Lý do từ chối hoặc hủy (đổi tên từ rejection_reason, giống stock_receipt)',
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
  `return_id` int DEFAULT NULL COMMENT 'Nhà cung cấp lấy theo phiếu (return_id hoặc target_receipt_id) -> stock_receipt.manufacturer_name; bỏ supplier_name',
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
  ('tagline', 'Thời trang tối giản, chất liệu bền đẹp — giao tận nhà.');

SET FOREIGN_KEY_CHECKS = @OLD_FOREIGN_KEY_CHECKS;
