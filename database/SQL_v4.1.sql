-- --------------------------------------------------------
-- Host:                         thors-thors.g.aivencloud.com
-- Server version:               8.4.11 - Source distribution
-- Server OS:                    Linux
-- HeidiSQL Version:             12.17.0.7270
-- --------------------------------------------------------

/*!40101 SET @OLD_CHARACTER_SET_CLIENT=@@CHARACTER_SET_CLIENT */;
/*!40101 SET NAMES utf8 */;
/*!50503 SET NAMES utf8mb4 */;
/*!40103 SET @OLD_TIME_ZONE=@@TIME_ZONE */;
/*!40103 SET TIME_ZONE='+00:00' */;
/*!40014 SET @OLD_FOREIGN_KEY_CHECKS=@@FOREIGN_KEY_CHECKS, FOREIGN_KEY_CHECKS=0 */;
/*!40101 SET @OLD_SQL_MODE=@@SQL_MODE, SQL_MODE='NO_AUTO_VALUE_ON_ZERO' */;
/*!40111 SET @OLD_SQL_NOTES=@@SQL_NOTES, SQL_NOTES=0 */;


-- Dumping database structure for thors_v4
CREATE DATABASE IF NOT EXISTS `thors_v4` /*!40100 DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci */ /*!80016 DEFAULT ENCRYPTION='N' */;
USE `thors_v4`;

-- Dumping structure for table thors_v4.audit_log
CREATE TABLE IF NOT EXISTS `audit_log` (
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

-- Dumping data for table thors_v4.audit_log: ~0 rows (approximately)

-- Dumping structure for table thors_v4.cart_item
CREATE TABLE IF NOT EXISTS `cart_item` (
  `cart_item_id` int NOT NULL AUTO_INCREMENT,
  `user_id` int NOT NULL COMMENT 'Chủ giỏ hàng (thay bảng cart)',
  `detail_id` int NOT NULL,
  `quantity` int NOT NULL COMMENT 'Giá lấy trực tiếp từ product_detail.price',
  PRIMARY KEY (`cart_item_id`),
  UNIQUE KEY `uq_cart_item_1` (`user_id`,`detail_id`),
  KEY `fk_cart_item_detail_id` (`detail_id`),
  CONSTRAINT `fk_cart_item_detail_id` FOREIGN KEY (`detail_id`) REFERENCES `product_detail` (`detail_id`),
  CONSTRAINT `fk_cart_item_user_id` FOREIGN KEY (`user_id`) REFERENCES `user` (`user_id`),
  CONSTRAINT `ck_cart_item_1` CHECK ((`quantity` > 0))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- Dumping data for table thors_v4.cart_item: ~0 rows (approximately)

-- Dumping structure for table thors_v4.category
CREATE TABLE IF NOT EXISTS `category` (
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

-- Dumping data for table thors_v4.category: ~0 rows (approximately)

-- Dumping structure for table thors_v4.chat_knowledge
CREATE TABLE IF NOT EXISTS `chat_knowledge` (
  `source_type` varchar(10) NOT NULL,
  `source_key` varchar(50) NOT NULL,
  `content` text NOT NULL,
  `content_hash` char(64) NOT NULL,
  `embedding` blob NOT NULL,
  `model` varchar(60) NOT NULL,
  `updated_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`source_type`,`source_key`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- Dumping data for table thors_v4.chat_knowledge: ~0 rows (approximately)

-- Dumping structure for table thors_v4.chat_message
CREATE TABLE IF NOT EXISTS `chat_message` (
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
  KEY `fk_chat_message_sender` (`sender_id`),
  KEY `fk_chat_message_order` (`order_id`),
  KEY `fk_chat_message_product` (`product_id`),
  CONSTRAINT `fk_chat_message_customer` FOREIGN KEY (`customer_id`) REFERENCES `user` (`user_id`),
  CONSTRAINT `fk_chat_message_order` FOREIGN KEY (`order_id`) REFERENCES `orders` (`order_id`) ON DELETE SET NULL,
  CONSTRAINT `fk_chat_message_product` FOREIGN KEY (`product_id`) REFERENCES `product` (`product_id`) ON DELETE SET NULL,
  CONSTRAINT `fk_chat_message_sender` FOREIGN KEY (`sender_id`) REFERENCES `user` (`user_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- Dumping data for table thors_v4.chat_message: ~0 rows (approximately)

-- Dumping structure for table thors_v4.media
CREATE TABLE IF NOT EXISTS `media` (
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
  CONSTRAINT `ck_media_owner_type` CHECK ((`owner_type` in (_utf8mb4'PRODUCT',_utf8mb4'LOCATION',_utf8mb4'DELIVERY_PROOF',_utf8mb4'RETURN_EVIDENCE',_utf8mb4'RETURN_RECEIPT',_utf8mb4'UNIT_DEFECT'))),
  CONSTRAINT `ck_media_primary` CHECK ((`is_primary` in (0,1)))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- Dumping data for table thors_v4.media: ~0 rows (approximately)

-- Dumping structure for table thors_v4.notification
CREATE TABLE IF NOT EXISTS `notification` (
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

-- Dumping data for table thors_v4.notification: ~0 rows (approximately)

-- Dumping structure for table thors_v4.order_item
CREATE TABLE IF NOT EXISTS `order_item` (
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
  CONSTRAINT `fk_order_item_detail_id` FOREIGN KEY (`detail_id`) REFERENCES `product_detail` (`detail_id`),
  CONSTRAINT `fk_order_item_order_id` FOREIGN KEY (`order_id`) REFERENCES `orders` (`order_id`),
  CONSTRAINT `fk_order_item_promotion` FOREIGN KEY (`promotion_id`) REFERENCES `promotion` (`promotion_id`),
  CONSTRAINT `ck_order_item_1` CHECK ((`quantity` > 0)),
  CONSTRAINT `ck_order_item_2` CHECK ((`unit_price` >= 0)),
  CONSTRAINT `ck_order_item_3` CHECK ((`reserved_quantity` between 0 and `quantity`)),
  CONSTRAINT `ck_order_item_original_price` CHECK (((`original_price` is null) or (`original_price` >= `unit_price`)))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- Dumping data for table thors_v4.order_item: ~0 rows (approximately)

-- Dumping structure for table thors_v4.orders
CREATE TABLE IF NOT EXISTS `orders` (
  `order_id` int NOT NULL AUTO_INCREMENT,
  `order_number` varchar(30) NOT NULL COMMENT 'Mã đơn; đơn tại quầy dùng luôn làm số hóa đơn (thay bảng invoice)',
  `order_type` varchar(20) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NOT NULL COMMENT 'Online / In-Store',
  `user_id` int NOT NULL COMMENT 'Người tạo đơn - Online: khách đặt; In-Store: người bán (gộp created_by, code luôn ghi hai cột bằng nhau)',
  `confirmed_by` int DEFAULT NULL COMMENT 'Chỉ OWNER',
  `promotion_id` int DEFAULT NULL COMMENT 'Khuyến mãi cấp đơn (chỉ đơn online)',
  `delivery_name` varchar(100) DEFAULT NULL,
  `delivery_phone` varchar(15) DEFAULT NULL,
  `delivery_address` varchar(255) DEFAULT NULL,
  `facebook_psid` varchar(64) DEFAULT NULL COMMENT 'Đơn tạo từ Facebook Messenger',
  `order_date` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `order_status` varchar(30) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NOT NULL,
  `confirmed_at` datetime DEFAULT NULL,
  `cancelled_at` datetime DEFAULT NULL,
  `cancel_reason` varchar(255) DEFAULT NULL,
  `payment_expires_at` datetime DEFAULT NULL COMMENT 'Hạn trả tiền online',
  `stock_deducted_at` datetime DEFAULT NULL COMMENT 'Đã trừ tồn; chống trừ hai lần',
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
  CONSTRAINT `fk_orders_confirmed_by` FOREIGN KEY (`confirmed_by`) REFERENCES `user` (`user_id`),
  CONSTRAINT `fk_orders_promotion_id` FOREIGN KEY (`promotion_id`) REFERENCES `promotion` (`promotion_id`),
  CONSTRAINT `fk_orders_user_id` FOREIGN KEY (`user_id`) REFERENCES `user` (`user_id`),
  CONSTRAINT `ck_orders_amounts` CHECK (((`total_amount` >= 0) and (`items_amount` >= 0) and (`discount_amount` >= 0) and (`shipping_fee` >= 0))),
  CONSTRAINT `ck_orders_pay_method` CHECK ((`payment_method` in (_utf8mb4'CASH',_utf8mb4'COD',_utf8mb4'ONLINE'))),
  CONSTRAINT `ck_orders_pay_status` CHECK ((`payment_status` in (_utf8mb4'UNPAID',_utf8mb4'PAID',_utf8mb4'REFUND_PENDING',_utf8mb4'PARTIALLY_REFUNDED',_utf8mb4'REFUNDED',_utf8mb4'NOT_REQUIRED'))),
  CONSTRAINT `ck_orders_status` CHECK ((`order_status` in (_utf8mb4'AWAITING_PAYMENT',_utf8mb4'PENDING_CONFIRMATION',_utf8mb4'AWAITING_PICKUP',_utf8mb4'SHIPPING',_utf8mb4'DELIVERED',_utf8mb4'COMPLETED',_utf8mb4'CANCELLED',_utf8mb4'REJECTED',_utf8mb4'EXPIRED'))),
  CONSTRAINT `ck_orders_type` CHECK ((`order_type` in (_utf8mb4'Online',_utf8mb4'In-Store')))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- Dumping data for table thors_v4.orders: ~0 rows (approximately)

-- Dumping structure for table thors_v4.payment
CREATE TABLE IF NOT EXISTS `payment` (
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
  CONSTRAINT `ck_payment_2` CHECK ((`payment_status` in (_utf8mb4'PENDING',_utf8mb4'SUCCESS',_utf8mb4'FAILED',_utf8mb4'EXPIRED'))),
  CONSTRAINT `ck_payment_3` CHECK ((`amount` > 0)),
  CONSTRAINT `ck_payment_4` CHECK ((`refunded_amount` between 0 and `amount`))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- Dumping data for table thors_v4.payment: ~0 rows (approximately)

-- Dumping structure for table thors_v4.product
CREATE TABLE IF NOT EXISTS `product` (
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
  CONSTRAINT `ck_product_size_chart` CHECK (((`size_chart` is null) or (json_type(`size_chart`) = _utf8mb4'ARRAY')))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- Dumping data for table thors_v4.product: ~0 rows (approximately)

-- Dumping structure for table thors_v4.product_detail
CREATE TABLE IF NOT EXISTS `product_detail` (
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
  CONSTRAINT `ck_product_detail_1` CHECK ((`price` >= 0)),
  CONSTRAINT `ck_product_detail_2` CHECK ((`stock_quantity` >= 0)),
  CONSTRAINT `ck_product_detail_3` CHECK ((`online_sales_enabled` in (0,1))),
  CONSTRAINT `ck_product_detail_min_stock` CHECK (((`min_stock_quantity` is null) or (`min_stock_quantity` >= 0)))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- Dumping data for table thors_v4.product_detail: ~0 rows (approximately)

-- Dumping structure for table thors_v4.product_location
CREATE TABLE IF NOT EXISTS `product_location` (
  `product_location_id` int NOT NULL AUTO_INCREMENT,
  `detail_id` int NOT NULL,
  `shelf_level_id` int NOT NULL,
  `quantity` int NOT NULL DEFAULT '0',
  `description` text COMMENT 'Mô tả thực tế tại vị trí; ảnh ở media (owner_type = LOCATION)',
  `updated_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  `pending_action` varchar(10) DEFAULT NULL COMMENT 'Yêu cầu của Family chờ chủ cửa hàng xác nhận: PLACE / MOVE / EDIT; NULL = không có',
  `pending_shelf_level_id` int DEFAULT NULL COMMENT 'MOVE: tầng muốn chuyển tới',
  `pending_description` text COMMENT 'Mô tả mới đề xuất',
  `pending_images` varchar(1000) DEFAULT NULL COMMENT 'JSON {"keep":[media_id],"add":[ảnh mới]} đề xuất',
  `requested_by` int DEFAULT NULL COMMENT 'Người gửi yêu cầu',
  `requested_at` datetime DEFAULT NULL,
  PRIMARY KEY (`product_location_id`),
  UNIQUE KEY `uq_product_location_1` (`detail_id`,`shelf_level_id`),
  KEY `fk_product_location_shelf_level_id` (`shelf_level_id`),
  CONSTRAINT `fk_product_location_detail_id` FOREIGN KEY (`detail_id`) REFERENCES `product_detail` (`detail_id`),
  CONSTRAINT `fk_product_location_shelf_level_id` FOREIGN KEY (`shelf_level_id`) REFERENCES `shelf_level` (`shelf_level_id`),
  CONSTRAINT `ck_product_location_1` CHECK ((`quantity` >= 0)),
  CONSTRAINT `fk_product_location_pending_shelf` FOREIGN KEY (`pending_shelf_level_id`) REFERENCES `shelf_level` (`shelf_level_id`),
  CONSTRAINT `fk_product_location_requested_by` FOREIGN KEY (`requested_by`) REFERENCES `user` (`user_id`),
  CONSTRAINT `ck_product_location_2` CHECK (`pending_action` IS NULL OR `pending_action` IN ('PLACE','MOVE','EDIT'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- Dumping data for table thors_v4.product_location: ~0 rows (approximately)

-- Dumping structure for table thors_v4.product_unit
CREATE TABLE IF NOT EXISTS `product_unit` (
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
  CONSTRAINT `ck_product_unit_defect_info` CHECK (((`defect_info` is null) or (json_type(`defect_info`) = _utf8mb4'OBJECT'))),
  CONSTRAINT `ck_product_unit_defect_status` CHECK (((`defect_status` is null) or (`defect_status` in (_utf8mb4'OPEN',_utf8mb4'FIXED',_utf8mb4'DISCARDED',_utf8mb4'RETURNED',_utf8mb4'SOLD')))),
  CONSTRAINT `ck_product_unit_status` CHECK ((`status` in (_utf8mb4'PENDING',_utf8mb4'IN_STOCK',_utf8mb4'SOLD',_utf8mb4'RETURNED_SUPPLIER',_utf8mb4'LOST',_utf8mb4'VOID')))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- Dumping data for table thors_v4.product_unit: ~0 rows (approximately)

-- Dumping structure for table thors_v4.promotion
CREATE TABLE IF NOT EXISTS `promotion` (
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
  CONSTRAINT `ck_promotion_1` CHECK ((`discount_value` >= 0)),
  CONSTRAINT `ck_promotion_2` CHECK ((`end_date` > `start_date`)),
  CONSTRAINT `ck_promotion_3` CHECK ((`discount_type` in (_utf8mb4'PERCENT',_utf8mb4'FIXED'))),
  CONSTRAINT `ck_promotion_4` CHECK ((`min_order_value` >= 0)),
  CONSTRAINT `ck_promotion_5` CHECK ((`max_discount_amount` >= 0)),
  CONSTRAINT `ck_promotion_6` CHECK (((`discount_type` <> _utf8mb4'PERCENT') or (`discount_value` <= 100))),
  CONSTRAINT `ck_promotion_7` CHECK (((`discount_type` <> _utf8mb4'FIXED') or (`discount_value` = floor(`discount_value`)))),
  CONSTRAINT `ck_promotion_usage_limit` CHECK (((`usage_limit` is null) or (`usage_limit` >= 1)))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- Dumping data for table thors_v4.promotion: ~0 rows (approximately)

-- Dumping structure for table thors_v4.promotion_product
CREATE TABLE IF NOT EXISTS `promotion_product` (
  `promotion_id` int NOT NULL,
  `product_id` int NOT NULL,
  PRIMARY KEY (`promotion_id`,`product_id`),
  KEY `fk_pp_product` (`product_id`),
  CONSTRAINT `fk_pp_product` FOREIGN KEY (`product_id`) REFERENCES `product` (`product_id`) ON DELETE CASCADE,
  CONSTRAINT `fk_pp_promotion` FOREIGN KEY (`promotion_id`) REFERENCES `promotion` (`promotion_id`) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- Dumping data for table thors_v4.promotion_product: ~0 rows (approximately)

-- Dumping structure for table thors_v4.rack
CREATE TABLE IF NOT EXISTS `rack` (
  `rack_id` int NOT NULL AUTO_INCREMENT,
  `rack_code` varchar(100) NOT NULL COMMENT 'Mã kệ, vd A, Quần1, Kệ Để Quần Jin',
  `zone` varchar(50) DEFAULT NULL,
  `coordinate_x` decimal(8,2) NOT NULL COMMENT 'Tọa độ trên bản đồ 2D',
  `coordinate_y` decimal(8,2) NOT NULL,
  `is_active` int NOT NULL DEFAULT '1',
  PRIMARY KEY (`rack_id`),
  UNIQUE KEY `uq_rack_1` (`rack_code`),
  CONSTRAINT `ck_rack_1` CHECK ((`is_active` in (0,1)))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- Dumping data for table thors_v4.rack: ~0 rows (approximately)

-- Dumping structure for table thors_v4.return_request
CREATE TABLE IF NOT EXISTS `return_request` (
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
  CONSTRAINT `fk_return_request_created_by` FOREIGN KEY (`created_by`) REFERENCES `user` (`user_id`),
  CONSTRAINT `fk_return_request_order_id` FOREIGN KEY (`order_id`) REFERENCES `orders` (`order_id`),
  CONSTRAINT `fk_return_request_processed_by` FOREIGN KEY (`processed_by`) REFERENCES `user` (`user_id`),
  CONSTRAINT `ck_return_request_1` CHECK ((`status` in (_utf8mb4'PENDING',_utf8mb4'APPROVED',_utf8mb4'REJECTED',_utf8mb4'RECEIVED',_utf8mb4'COMPLETED'))),
  CONSTRAINT `ck_return_request_2` CHECK ((`request_type` in (_utf8mb4'RETURN',_utf8mb4'EXCHANGE')))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- Dumping data for table thors_v4.return_request: ~0 rows (approximately)

-- Dumping structure for table thors_v4.return_request_item
CREATE TABLE IF NOT EXISTS `return_request_item` (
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
  CONSTRAINT `fk_return_request_item_order_item_id` FOREIGN KEY (`order_item_id`) REFERENCES `order_item` (`order_item_id`),
  CONSTRAINT `fk_return_request_item_return_request_id` FOREIGN KEY (`return_request_id`) REFERENCES `return_request` (`return_request_id`),
  CONSTRAINT `ck_return_request_item_1` CHECK ((`quantity_returned` > 0)),
  CONSTRAINT `ck_return_request_item_2` CHECK ((`quantity_received` between 0 and `quantity_returned`)),
  CONSTRAINT `ck_return_request_item_3` CHECK ((`quantity_restocked` between 0 and `quantity_received`)),
  CONSTRAINT `ck_return_request_item_4` CHECK ((`refund_amount` >= 0))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- Dumping data for table thors_v4.return_request_item: ~0 rows (approximately)

-- Dumping structure for table thors_v4.shelf_level
CREATE TABLE IF NOT EXISTS `shelf_level` (
  `shelf_level_id` int NOT NULL AUTO_INCREMENT,
  `rack_id` int NOT NULL,
  `level_number` int NOT NULL,
  `status` varchar(20) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NOT NULL DEFAULT 'AVAILABLE' COMMENT 'AVAILABLE / FULL / MAINTENANCE / INACTIVE (gộp is_active: INACTIVE = ngừng dùng)',
  PRIMARY KEY (`shelf_level_id`),
  UNIQUE KEY `uq_shelf_level_1` (`rack_id`,`level_number`),
  CONSTRAINT `fk_shelf_level_rack_id` FOREIGN KEY (`rack_id`) REFERENCES `rack` (`rack_id`),
  CONSTRAINT `ck_shelf_level_1` CHECK ((`level_number` > 0)),
  CONSTRAINT `ck_shelf_level_2` CHECK ((`status` in (_utf8mb4'AVAILABLE',_utf8mb4'FULL',_utf8mb4'MAINTENANCE',_utf8mb4'INACTIVE')))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- Dumping data for table thors_v4.shelf_level: ~0 rows (approximately)

-- Dumping structure for table thors_v4.shipment
CREATE TABLE IF NOT EXISTS `shipment` (
  `shipment_id` int NOT NULL AUTO_INCREMENT,
  `order_id` int NOT NULL,
  `return_request_id` int DEFAULT NULL COMMENT 'Chỉ có khi direction = RETURN',
  `direction` varchar(10) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NOT NULL DEFAULT 'OUTBOUND' COMMENT 'OUTBOUND / RETURN',
  `carrier` varchar(50) DEFAULT NULL COMMENT 'Đơn vị vận chuyển; NULL = cửa hàng tự giao',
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
  UNIQUE KEY `uq_shipment_tracking` (`carrier`,`tracking_number`),
  KEY `ix_shipment_order` (`order_id`,`direction`),
  KEY `ix_shipment_status` (`status`),
  KEY `fk_shipment_return_request` (`return_request_id`),
  KEY `fk_shipment_delivered_by` (`delivered_by`),
  CONSTRAINT `fk_shipment_delivered_by` FOREIGN KEY (`delivered_by`) REFERENCES `user` (`user_id`),
  CONSTRAINT `fk_shipment_order` FOREIGN KEY (`order_id`) REFERENCES `orders` (`order_id`),
  CONSTRAINT `fk_shipment_return_request` FOREIGN KEY (`return_request_id`) REFERENCES `return_request` (`return_request_id`),
  CONSTRAINT `ck_shipment_direction` CHECK ((((`direction` = _utf8mb4'OUTBOUND') and (`return_request_id` is null)) or ((`direction` = _utf8mb4'RETURN') and (`return_request_id` is not null)))),
  CONSTRAINT `ck_shipment_fee` CHECK ((`fee` >= 0)),
  CONSTRAINT `ck_shipment_fee_payer` CHECK (((`fee_payer` is null) or (`fee_payer` in (_utf8mb4'SHOP',_utf8mb4'CUSTOMER')))),
  CONSTRAINT `ck_shipment_status` CHECK ((`status` in (_utf8mb4'CREATED',_utf8mb4'AWAITING_PICKUP',_utf8mb4'IN_TRANSIT',_utf8mb4'DELIVERED',_utf8mb4'FAILED',_utf8mb4'RETURNING',_utf8mb4'RETURNED',_utf8mb4'CANCELLED')))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- Dumping data for table thors_v4.shipment: ~0 rows (approximately)

-- Dumping structure for table thors_v4.shipping_address
CREATE TABLE IF NOT EXISTS `shipping_address` (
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
  CONSTRAINT `chk_shipping_address_default` CHECK ((`is_default` in (0,1))),
  CONSTRAINT `chk_shipping_address_default_active` CHECK (((`is_default` <> 1) or (`is_deleted` <> 1))),
  CONSTRAINT `chk_shipping_address_deleted` CHECK ((`is_deleted` in (0,1))),
  CONSTRAINT `chk_shipping_address_required` CHECK (((char_length(trim(`recipient_name`)) >= 2) and (char_length(trim(`phone`)) >= 10) and (trim(`province_code`) <> _utf8mb4'') and (trim(`province_name`) <> _utf8mb4'') and (trim(`ward_code`) <> _utf8mb4'') and (trim(`ward_name`) <> _utf8mb4'') and (char_length(trim(`address_detail`)) >= 2)))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- Dumping data for table thors_v4.shipping_address: ~0 rows (approximately)

-- Dumping structure for table thors_v4.stock_adjustment
CREATE TABLE IF NOT EXISTS `stock_adjustment` (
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
  CONSTRAINT `fk_stock_adjustment_adjusted_by` FOREIGN KEY (`adjusted_by`) REFERENCES `user` (`user_id`),
  CONSTRAINT `fk_stock_adjustment_destination_location_id` FOREIGN KEY (`destination_location_id`) REFERENCES `product_location` (`product_location_id`),
  CONSTRAINT `fk_stock_adjustment_detail_id` FOREIGN KEY (`detail_id`) REFERENCES `product_detail` (`detail_id`),
  CONSTRAINT `fk_stock_adjustment_order_item_id` FOREIGN KEY (`order_item_id`) REFERENCES `order_item` (`order_item_id`),
  CONSTRAINT `fk_stock_adjustment_receipt_item_id` FOREIGN KEY (`receipt_item_id`) REFERENCES `stock_receipt_item` (`receipt_item_id`),
  CONSTRAINT `fk_stock_adjustment_return_request_item_id` FOREIGN KEY (`return_request_item_id`) REFERENCES `return_request_item` (`return_request_item_id`),
  CONSTRAINT `fk_stock_adjustment_source_location_id` FOREIGN KEY (`source_location_id`) REFERENCES `product_location` (`product_location_id`),
  CONSTRAINT `ck_stock_adjustment_1` CHECK ((`movement_type` in (_utf8mb4'ADJUSTMENT',_utf8mb4'RECEIPT',_utf8mb4'ORDER_OUT',_utf8mb4'MOVE',_utf8mb4'RESTOCK',_utf8mb4'SUPPLIER_RETURN'))),
  CONSTRAINT `ck_stock_adjustment_2` CHECK ((`movement_quantity` > 0)),
  CONSTRAINT `ck_stock_adjustment_3` CHECK ((((`movement_type` = _utf8mb4'MOVE') and (`quantity_change` = 0) and (`movement_quantity` is not null)) or ((`movement_type` <> _utf8mb4'MOVE') and (`quantity_change` <> 0)))),
  CONSTRAINT `ck_stock_adjustment_4` CHECK (((`movement_type` not in (_utf8mb4'RECEIPT',_utf8mb4'RESTOCK')) or (`quantity_change` > 0))),
  CONSTRAINT `ck_stock_adjustment_5` CHECK (((`movement_type` <> _utf8mb4'ORDER_OUT') or (`quantity_change` < 0))),
  CONSTRAINT `ck_stock_adjustment_6` CHECK (((`movement_type` = _utf8mb4'MOVE') or (`movement_quantity` is null) or (`movement_quantity` = abs(`quantity_change`))))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- Dumping data for table thors_v4.stock_adjustment: ~0 rows (approximately)

-- Dumping structure for table thors_v4.stock_count
CREATE TABLE IF NOT EXISTS `stock_count` (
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
  CONSTRAINT `fk_stock_count_confirmed_by` FOREIGN KEY (`confirmed_by`) REFERENCES `user` (`user_id`),
  CONSTRAINT `fk_stock_count_created_by` FOREIGN KEY (`created_by`) REFERENCES `user` (`user_id`),
  CONSTRAINT `ck_stock_count_status` CHECK ((`status` in (_utf8mb4'DRAFT',_utf8mb4'PENDING_CONFIRMATION',_utf8mb4'CONFIRMED',_utf8mb4'REJECTED',_utf8mb4'CANCELLED')))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- Dumping data for table thors_v4.stock_count: ~0 rows (approximately)

-- Dumping structure for table thors_v4.stock_count_item
CREATE TABLE IF NOT EXISTS `stock_count_item` (
  `count_item_id` int NOT NULL AUTO_INCREMENT,
  `count_id` int NOT NULL,
  `detail_id` int NOT NULL,
  `product_location_id` int DEFAULT NULL COMMENT 'NULL = phần chưa xếp vị trí',
  `system_quantity` int NOT NULL,
  `counted_quantity` int NOT NULL,
  `reason_code` varchar(20) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin DEFAULT NULL COMMENT 'Bắt buộc khi lệch: COUNT_ERROR / DAMAGED / LOST / FOUND / UNKNOWN_SURPLUS (MISSING_DOCUMENT: phiếu cũ)',
  `note` varchar(255) DEFAULT NULL,
  PRIMARY KEY (`count_item_id`),
  KEY `ix_stock_count_item_count` (`count_id`),
  KEY `ix_stock_count_item_detail` (`detail_id`),
  KEY `fk_stock_count_item_location` (`product_location_id`),
  CONSTRAINT `fk_stock_count_item_count` FOREIGN KEY (`count_id`) REFERENCES `stock_count` (`count_id`),
  CONSTRAINT `fk_stock_count_item_detail` FOREIGN KEY (`detail_id`) REFERENCES `product_detail` (`detail_id`),
  CONSTRAINT `fk_stock_count_item_location` FOREIGN KEY (`product_location_id`) REFERENCES `product_location` (`product_location_id`),
  CONSTRAINT `ck_stock_count_item_1` CHECK (((`system_quantity` >= 0) and (`counted_quantity` >= 0))),
  CONSTRAINT `ck_stock_count_item_2` CHECK (((`reason_code` is null) or (`reason_code` in (_utf8mb4'COUNT_ERROR',_utf8mb4'DAMAGED',_utf8mb4'LOST',_utf8mb4'FOUND',_utf8mb4'MISSING_DOCUMENT',_utf8mb4'UNKNOWN_SURPLUS'))))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- Dumping data for table thors_v4.stock_count_item: ~0 rows (approximately)

-- Dumping structure for table thors_v4.stock_receipt
CREATE TABLE IF NOT EXISTS `stock_receipt` (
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
  CONSTRAINT `fk_stock_receipt_confirmed_by` FOREIGN KEY (`confirmed_by`) REFERENCES `user` (`user_id`),
  CONSTRAINT `fk_stock_receipt_created_by` FOREIGN KEY (`created_by`) REFERENCES `user` (`user_id`),
  CONSTRAINT `ck_receipt_type` CHECK ((`receipt_type` in (_utf8mb4'PURCHASE_ORDER',_utf8mb4'RECEIPT',_utf8mb4'SUPPLIER_RETURN'))),
  CONSTRAINT `ck_stock_receipt_1` CHECK ((`status` in (_utf8mb4'DRAFT',_utf8mb4'PENDING_CONFIRMATION',_utf8mb4'CONFIRMED',_utf8mb4'REJECTED',_utf8mb4'CANCELLED',_utf8mb4'CLOSED',_utf8mb4'APPROVED'))),
  CONSTRAINT `ck_stock_receipt_paid_before` CHECK (((`paid_before_tracking` is null) or (`paid_before_tracking` >= 0)))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- Dumping data for table thors_v4.stock_receipt: ~0 rows (approximately)

-- Dumping structure for table thors_v4.stock_receipt_item
CREATE TABLE IF NOT EXISTS `stock_receipt_item` (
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
  CONSTRAINT `fk_receipt_item_source` FOREIGN KEY (`source_receipt_item_id`) REFERENCES `stock_receipt_item` (`receipt_item_id`),
  CONSTRAINT `fk_stock_receipt_item_detail_id` FOREIGN KEY (`detail_id`) REFERENCES `product_detail` (`detail_id`),
  CONSTRAINT `fk_stock_receipt_item_receipt_id` FOREIGN KEY (`receipt_id`) REFERENCES `stock_receipt` (`receipt_id`),
  CONSTRAINT `ck_receipt_item_price` CHECK ((`unit_price` >= 0)),
  CONSTRAINT `ck_stock_receipt_item_1` CHECK ((`quantity` > 0))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- Dumping data for table thors_v4.stock_receipt_item: ~0 rows (approximately)

-- Dumping structure for table thors_v4.supplier_settlement
CREATE TABLE IF NOT EXISTS `supplier_settlement` (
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
  CONSTRAINT `fk_supplier_settlement_created_by` FOREIGN KEY (`created_by`) REFERENCES `user` (`user_id`),
  CONSTRAINT `fk_supplier_settlement_item` FOREIGN KEY (`return_item_id`) REFERENCES `stock_receipt_item` (`receipt_item_id`),
  CONSTRAINT `fk_supplier_settlement_return` FOREIGN KEY (`return_id`) REFERENCES `stock_receipt` (`receipt_id`),
  CONSTRAINT `fk_supplier_settlement_target` FOREIGN KEY (`target_receipt_id`) REFERENCES `stock_receipt` (`receipt_id`),
  CONSTRAINT `fk_supplier_settlement_voided_by` FOREIGN KEY (`voided_by`) REFERENCES `user` (`user_id`),
  CONSTRAINT `ck_supplier_settlement_1` CHECK ((`settlement_type` in (_utf8mb4'PAYMENT',_utf8mb4'REFUND',_utf8mb4'DEBT_OFFSET',_utf8mb4'CREDIT_HOLD',_utf8mb4'CREDIT_USE',_utf8mb4'EXCHANGE'))),
  CONSTRAINT `ck_supplier_settlement_2` CHECK ((`amount` > 0)),
  CONSTRAINT `ck_supplier_settlement_3` CHECK (((`payment_method` is null) or (`payment_method` in (_utf8mb4'CASH',_utf8mb4'BANK_TRANSFER')))),
  CONSTRAINT `ck_supplier_settlement_4` CHECK ((((`settlement_type` = _utf8mb4'PAYMENT') and (`return_id` is null) and (`target_receipt_id` is not null) and (`payment_method` is not null)) or ((`settlement_type` = _utf8mb4'REFUND') and (`return_id` is not null) and (`target_receipt_id` is null) and (`payment_method` is not null)) or ((`settlement_type` = _utf8mb4'DEBT_OFFSET') and (`return_id` is not null) and (`target_receipt_id` is not null)) or ((`settlement_type` = _utf8mb4'CREDIT_HOLD') and (`return_id` is not null) and (`target_receipt_id` is null)) or ((`settlement_type` = _utf8mb4'CREDIT_USE') and (`return_id` is null) and (`target_receipt_id` is not null)) or ((`settlement_type` = _utf8mb4'EXCHANGE') and (`return_id` is not null) and (`return_item_id` is not null) and (`quantity` is not null) and (`quantity` > 0) and (`target_receipt_id` is null)))),
  CONSTRAINT `ck_supplier_settlement_5` CHECK (((`voided_at` is null) = (`voided_by` is null)))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- Dumping data for table thors_v4.supplier_settlement: ~0 rows (approximately)

-- Dumping structure for table thors_v4.user
CREATE TABLE IF NOT EXISTS `user` (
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
  CONSTRAINT `ck_user_body` CHECK (((`body_profile` is null) or ((json_type(`body_profile`) = _utf8mb4'OBJECT') and json_contains_path(`body_profile`,_utf8mb4'all',_utf8mb4'$.gender',_utf8mb4'$.height_cm',_utf8mb4'$.weight_kg')))),
  CONSTRAINT `ck_user_must_change` CHECK ((`must_change_password` in (0,1))),
  CONSTRAINT `ck_user_role` CHECK ((`role` in (_utf8mb4'ADMIN',_utf8mb4'OWNER',_utf8mb4'FAMILY_MEMBER',_utf8mb4'STAFF',_utf8mb4'CUSTOMER'))),
  CONSTRAINT `ck_user_status` CHECK ((`account_status` in (_utf8mb4'PENDING_VERIFICATION',_utf8mb4'ACTIVE',_utf8mb4'LOCKED',_utf8mb4'DISABLED')))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

-- Dumping data for table thors_v4.user: ~0 rows (approximately)

-- Dumping structure for table thors_v4.website_setting
CREATE TABLE IF NOT EXISTS `website_setting` (
  `setting_key` varchar(64) COLLATE utf8mb4_unicode_ci NOT NULL,
  `setting_value` text COLLATE utf8mb4_unicode_ci NOT NULL,
  `updated_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`setting_key`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- Dumping data for table thors_v4.website_setting: ~7 rows (approximately)
INSERT INTO `website_setting` (`setting_key`, `setting_value`, `updated_at`) VALUES
	('about', 'Thời trang tối giản, dễ phối cho mọi ngày\nGiao hàng toàn quốc\nThanh toán khi nhận hàng hoặc chuyển khoản', '2026-12-07 12:24:20'),
	('address', '12, Xã Bình, Xã Bình Minh, Thành phố Hà Nội', '2026-12-07 12:24:20'),
	('announcement', 'Giao hàng toàn quốc — Thanh toán khi nhận hàng hoặc chuyển khoản', '2026-12-07 12:24:20'),
	('closingNote', 'THORS luôn đồng hành cùng bạn!', '2026-12-07 12:24:20'),
	('email', '', '2026-12-07 12:24:20'),
	('hotline', '0123.498.765', '2026-12-07 12:24:20'),
	('tagline', 'Thời trang tối giản, chất liệu bền đẹp — giao tận nhà.', '2026-12-07 12:24:20');

/*!40103 SET TIME_ZONE=IFNULL(@OLD_TIME_ZONE, 'system') */;
/*!40101 SET SQL_MODE=IFNULL(@OLD_SQL_MODE, '') */;
/*!40014 SET FOREIGN_KEY_CHECKS=IFNULL(@OLD_FOREIGN_KEY_CHECKS, 1) */;
/*!40101 SET CHARACTER_SET_CLIENT=@OLD_CHARACTER_SET_CLIENT */;
/*!40111 SET SQL_NOTES=IFNULL(@OLD_SQL_NOTES, 1) */;
