-- SINH TỰ ĐỘNG từ database/SQL_v4.1.sql bằng convert.py: đừng sửa tay, chạy lại script khi schema đổi.
-- H2 MODE=MySQL: bỏ COMMENT, COLLATE, chỉ mục thường, khóa ngoại, CHECK dùng hàm JSON, cột GENERATED.
DROP TABLE IF EXISTS `audit_log`;
DROP TABLE IF EXISTS `cart_item`;
DROP TABLE IF EXISTS `category`;
DROP TABLE IF EXISTS `chat_knowledge`;
DROP TABLE IF EXISTS `chat_message`;
DROP TABLE IF EXISTS `media`;
DROP TABLE IF EXISTS `notification`;
DROP TABLE IF EXISTS `order_item`;
DROP TABLE IF EXISTS `orders`;
DROP TABLE IF EXISTS `payment`;
DROP TABLE IF EXISTS `product`;
DROP TABLE IF EXISTS `product_detail`;
DROP TABLE IF EXISTS `product_location`;
DROP TABLE IF EXISTS `product_unit`;
DROP TABLE IF EXISTS `promotion`;
DROP TABLE IF EXISTS `promotion_product`;
DROP TABLE IF EXISTS `rack`;
DROP TABLE IF EXISTS `return_request`;
DROP TABLE IF EXISTS `return_request_item`;
DROP TABLE IF EXISTS `shelf_level`;
DROP TABLE IF EXISTS `shipment`;
DROP TABLE IF EXISTS `shipping_address`;
DROP TABLE IF EXISTS `stock_adjustment`;
DROP TABLE IF EXISTS `stock_count`;
DROP TABLE IF EXISTS `stock_count_item`;
DROP TABLE IF EXISTS `stock_receipt`;
DROP TABLE IF EXISTS `stock_receipt_item`;
DROP TABLE IF EXISTS `supplier_settlement`;
DROP TABLE IF EXISTS `user`;
DROP TABLE IF EXISTS `website_setting`;
CREATE TABLE `audit_log` (
  `log_id` bigint NOT NULL AUTO_INCREMENT,
  `user_id` int DEFAULT NULL,
  `action_type` varchar(50) NOT NULL,
  `entity_affected` varchar(100) NOT NULL,
  `entity_id` bigint DEFAULT NULL,
  `old_value` text,
  `new_value` text,
  `performed_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`log_id`)
);
CREATE TABLE `cart_item` (
  `cart_item_id` int NOT NULL AUTO_INCREMENT,
  `user_id` int NOT NULL,
  `detail_id` int NOT NULL,
  `quantity` int NOT NULL,
  PRIMARY KEY (`cart_item_id`),
  UNIQUE (`user_id`,`detail_id`),
  CONSTRAINT `ck_cart_item_1` CHECK ((`quantity` > 0))
);
CREATE TABLE `category` (
  `category_id` int NOT NULL AUTO_INCREMENT,
  `category_name` varchar(100) NOT NULL,
  `description` varchar(255) DEFAULT NULL,
  `parent_id` int DEFAULT NULL,
  `target_group` varchar(30) DEFAULT NULL,
  `icon` varchar(40) DEFAULT NULL,
  `status` varchar(20) NOT NULL,
  PRIMARY KEY (`category_id`),
  UNIQUE (`category_name`)
);
CREATE TABLE `chat_knowledge` (
  `source_type` varchar(10) NOT NULL,
  `source_key` varchar(50) NOT NULL,
  `content` text NOT NULL,
  `content_hash` char(64) NOT NULL,
  `embedding` blob NOT NULL,
  `model` varchar(60) NOT NULL,
  `updated_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`source_type`,`source_key`)
);
CREATE TABLE `chat_message` (
  `message_id` bigint NOT NULL AUTO_INCREMENT,
  `customer_id` int NOT NULL,
  `sender_id` int NOT NULL,
  `sender_side` varchar(10) NOT NULL,
  `body` text,
  `image_url` varchar(500) DEFAULT NULL,
  `order_id` int DEFAULT NULL,
  `product_id` int DEFAULT NULL,
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `read_at` datetime DEFAULT NULL,
  PRIMARY KEY (`message_id`)
);
CREATE TABLE `media` (
  `media_id` int NOT NULL AUTO_INCREMENT,
  `owner_type` varchar(20) NOT NULL,
  `owner_id` int NOT NULL,
  `url` varchar(500) NOT NULL,
  `cloud_public_id` varchar(255) DEFAULT NULL,
  `is_primary` int NOT NULL DEFAULT '0',
  `uploaded_by` int DEFAULT NULL,
  `deleted_at` datetime DEFAULT NULL,
  PRIMARY KEY (`media_id`),
  CONSTRAINT `ck_media_owner_type` CHECK ((`owner_type` in ('PRODUCT','LOCATION','DELIVERY_PROOF','RETURN_EVIDENCE','RETURN_RECEIPT','UNIT_DEFECT'))),
  CONSTRAINT `ck_media_primary` CHECK ((`is_primary` in (0,1)))
);
CREATE TABLE `notification` (
  `notification_id` int NOT NULL AUTO_INCREMENT,
  `user_id` int NOT NULL,
  `title` varchar(200) NOT NULL,
  `message` text NOT NULL,
  `type` varchar(30) NOT NULL,
  `related_entity_type` varchar(50) DEFAULT NULL,
  `related_entity_id` int DEFAULT NULL,
  `read_at` datetime DEFAULT NULL,
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`notification_id`)
);
CREATE TABLE `order_item` (
  `order_item_id` int NOT NULL AUTO_INCREMENT,
  `order_id` int NOT NULL,
  `detail_id` int NOT NULL,
  `quantity` int NOT NULL,
  `unit_price` decimal(12,0) NOT NULL,
  `original_price` decimal(12,0) DEFAULT NULL,
  `promotion_id` int DEFAULT NULL,
  `product_name_snapshot` varchar(200) NOT NULL,
  `size_snapshot` varchar(10) NOT NULL,
  `color_snapshot` varchar(30) NOT NULL,
  `reserved_quantity` int NOT NULL DEFAULT '0',
  PRIMARY KEY (`order_item_id`),
  CONSTRAINT `ck_order_item_1` CHECK ((`quantity` > 0)),
  CONSTRAINT `ck_order_item_2` CHECK ((`unit_price` >= 0)),
  CONSTRAINT `ck_order_item_3` CHECK ((`reserved_quantity` between 0 and `quantity`)),
  CONSTRAINT `ck_order_item_original_price` CHECK (((`original_price` is null) or (`original_price` >= `unit_price`)))
);
CREATE TABLE `orders` (
  `order_id` int NOT NULL AUTO_INCREMENT,
  `order_number` varchar(30) NOT NULL,
  `order_type` varchar(20) NOT NULL,
  `user_id` int NOT NULL,
  `confirmed_by` int DEFAULT NULL,
  `promotion_id` int DEFAULT NULL,
  `delivery_name` varchar(100) DEFAULT NULL,
  `delivery_phone` varchar(15) DEFAULT NULL,
  `delivery_address` varchar(255) DEFAULT NULL,
  `facebook_psid` varchar(64) DEFAULT NULL,
  `order_date` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `order_status` varchar(30) NOT NULL,
  `confirmed_at` datetime DEFAULT NULL,
  `cancelled_at` datetime DEFAULT NULL,
  `cancel_reason` varchar(255) DEFAULT NULL,
  `payment_expires_at` datetime DEFAULT NULL,
  `stock_deducted_at` datetime DEFAULT NULL,
  `payment_method` varchar(30) NOT NULL,
  `payment_status` varchar(30) NOT NULL,
  `items_amount` decimal(12,0) NOT NULL,
  `discount_amount` decimal(12,0) NOT NULL DEFAULT '0',
  `shipping_fee` decimal(12,0) NOT NULL DEFAULT '0',
  `total_amount` decimal(12,0) NOT NULL,
  `promotion_name_snapshot` varchar(100) DEFAULT NULL,
  `request_key` varchar(100) DEFAULT NULL,
  PRIMARY KEY (`order_id`),
  UNIQUE (`order_number`),
  UNIQUE (`request_key`),
  CONSTRAINT `ck_orders_amounts` CHECK (((`total_amount` >= 0) and (`items_amount` >= 0) and (`discount_amount` >= 0) and (`shipping_fee` >= 0))),
  CONSTRAINT `ck_orders_pay_method` CHECK ((`payment_method` in ('CASH','COD','ONLINE'))),
  CONSTRAINT `ck_orders_pay_status` CHECK ((`payment_status` in ('UNPAID','PAID','REFUND_PENDING','PARTIALLY_REFUNDED','REFUNDED','NOT_REQUIRED'))),
  CONSTRAINT `ck_orders_status` CHECK ((`order_status` in ('AWAITING_PAYMENT','PENDING_CONFIRMATION','AWAITING_PICKUP','SHIPPING','DELIVERED','COMPLETED','CANCELLED','REJECTED','EXPIRED'))),
  CONSTRAINT `ck_orders_type` CHECK ((`order_type` in ('Online','In-Store')))
);
CREATE TABLE `payment` (
  `payment_id` int NOT NULL AUTO_INCREMENT,
  `order_id` int NOT NULL,
  `provider` varchar(50) DEFAULT NULL,
  `transaction_ref` varchar(100) DEFAULT NULL,
  `payment_status` varchar(20) NOT NULL,
  `amount` decimal(12,0) NOT NULL,
  `attempted_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `paid_at` datetime DEFAULT NULL,
  `failure_reason` varchar(255) DEFAULT NULL,
  `payer_bank_bin` varchar(20) DEFAULT NULL,
  `payer_account_number` varchar(50) DEFAULT NULL,
  `payer_account_name` varchar(100) DEFAULT NULL,
  `refunded_amount` decimal(12,0) NOT NULL DEFAULT '0',
  `refund_bank_bin` varchar(20) DEFAULT NULL,
  `refund_account_number` varchar(50) DEFAULT NULL,
  `refund_account_name` varchar(100) DEFAULT NULL,
  PRIMARY KEY (`payment_id`),
  UNIQUE (`transaction_ref`),
  CONSTRAINT `ck_payment_2` CHECK ((`payment_status` in ('PENDING','SUCCESS','FAILED','EXPIRED'))),
  CONSTRAINT `ck_payment_3` CHECK ((`amount` > 0)),
  CONSTRAINT `ck_payment_4` CHECK ((`refunded_amount` between 0 and `amount`))
);
CREATE TABLE `product` (
  `product_id` int NOT NULL AUTO_INCREMENT,
  `sku` varchar(30) DEFAULT NULL,
  `category_id` int NOT NULL,
  `product_name` varchar(200) NOT NULL,
  `description` text,
  `size_chart` text DEFAULT NULL,
  `status` varchar(20) NOT NULL,
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`product_id`),
  UNIQUE (`sku`)
);
CREATE TABLE `product_detail` (
  `detail_id` int NOT NULL AUTO_INCREMENT,
  `product_id` int NOT NULL,
  `barcode` varchar(32) DEFAULT NULL,
  `size` varchar(10) NOT NULL,
  `color` varchar(30) NOT NULL,
  `price` decimal(12,0) DEFAULT NULL,
  `stock_quantity` int NOT NULL DEFAULT '0',
  `min_stock_quantity` int DEFAULT NULL,
  `online_sales_enabled` int NOT NULL DEFAULT '0',
  `status` varchar(20) NOT NULL,
  PRIMARY KEY (`detail_id`),
  UNIQUE (`product_id`,`size`,`color`),
  UNIQUE (`barcode`),
  CONSTRAINT `ck_product_detail_1` CHECK ((`price` >= 0)),
  CONSTRAINT `ck_product_detail_2` CHECK ((`stock_quantity` >= 0)),
  CONSTRAINT `ck_product_detail_3` CHECK ((`online_sales_enabled` in (0,1))),
  CONSTRAINT `ck_product_detail_min_stock` CHECK (((`min_stock_quantity` is null) or (`min_stock_quantity` >= 0)))
);
CREATE TABLE `product_location` (
  `product_location_id` int NOT NULL AUTO_INCREMENT,
  `detail_id` int NOT NULL,
  `shelf_level_id` int NOT NULL,
  `quantity` int NOT NULL DEFAULT '0',
  `description` text,
  `updated_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  `pending_action` varchar(10) DEFAULT NULL,
  `pending_shelf_level_id` int DEFAULT NULL,
  `pending_description` text,
  `pending_images` varchar(1000) DEFAULT NULL,
  `requested_by` int DEFAULT NULL,
  `requested_at` datetime DEFAULT NULL,
  PRIMARY KEY (`product_location_id`),
  UNIQUE (`detail_id`,`shelf_level_id`),
  CONSTRAINT `ck_product_location_1` CHECK ((`quantity` >= 0)),
  CONSTRAINT `ck_product_location_2` CHECK (`pending_action` IS NULL OR `pending_action` IN ('PLACE','MOVE','EDIT'))
);
CREATE TABLE `product_unit` (
  `unit_id` int NOT NULL AUTO_INCREMENT,
  `detail_id` int NOT NULL,
  `seq` int NOT NULL,
  `serial_code` varchar(40) NOT NULL,
  `status` varchar(20) NOT NULL,
  `product_location_id` int DEFAULT NULL,
  `note` varchar(255) DEFAULT NULL,
  `defect_status` varchar(20) DEFAULT NULL,
  `defect_info` text DEFAULT NULL,
  `created_at` timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `updated_at` timestamp NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`unit_id`),
  UNIQUE (`serial_code`),
  UNIQUE (`detail_id`,`seq`),
  CONSTRAINT `ck_product_unit_defect_status` CHECK (((`defect_status` is null) or (`defect_status` in ('OPEN','FIXED','DISCARDED','RETURNED','SOLD')))),
  CONSTRAINT `ck_product_unit_status` CHECK ((`status` in ('PENDING','IN_STOCK','SOLD','RETURNED_SUPPLIER','LOST','VOID')))
);
CREATE TABLE `promotion` (
  `promotion_id` int NOT NULL AUTO_INCREMENT,
  `name` varchar(100) NOT NULL,
  `description` varchar(255) DEFAULT NULL,
  `discount_type` varchar(20) NOT NULL,
  `discount_value` decimal(12,2) NOT NULL,
  `min_order_value` decimal(12,0) NOT NULL DEFAULT '0',
  `max_discount_amount` decimal(12,0) DEFAULT NULL,
  `usage_limit` int DEFAULT NULL,
  `apply_scope` varchar(20) NOT NULL DEFAULT 'ALL',
  `start_date` datetime NOT NULL,
  `end_date` datetime NOT NULL,
  `status` varchar(20) NOT NULL,
  `created_by` int NOT NULL,
  PRIMARY KEY (`promotion_id`),
  CONSTRAINT `ck_promotion_1` CHECK ((`discount_value` >= 0)),
  CONSTRAINT `ck_promotion_2` CHECK ((`end_date` > `start_date`)),
  CONSTRAINT `ck_promotion_3` CHECK ((`discount_type` in ('PERCENT','FIXED'))),
  CONSTRAINT `ck_promotion_4` CHECK ((`min_order_value` >= 0)),
  CONSTRAINT `ck_promotion_5` CHECK ((`max_discount_amount` >= 0)),
  CONSTRAINT `ck_promotion_6` CHECK (((`discount_type` <> 'PERCENT') or (`discount_value` <= 100))),
  CONSTRAINT `ck_promotion_7` CHECK (((`discount_type` <> 'FIXED') or (`discount_value` = floor(`discount_value`)))),
  CONSTRAINT `ck_promotion_usage_limit` CHECK (((`usage_limit` is null) or (`usage_limit` >= 1)))
);
CREATE TABLE `promotion_product` (
  `promotion_id` int NOT NULL,
  `product_id` int NOT NULL,
  PRIMARY KEY (`promotion_id`,`product_id`)
);
CREATE TABLE `rack` (
  `rack_id` int NOT NULL AUTO_INCREMENT,
  `rack_code` varchar(100) NOT NULL,
  `zone` varchar(50) DEFAULT NULL,
  `coordinate_x` decimal(8,2) NOT NULL,
  `coordinate_y` decimal(8,2) NOT NULL,
  `is_active` int NOT NULL DEFAULT '1',
  PRIMARY KEY (`rack_id`),
  UNIQUE (`rack_code`),
  CONSTRAINT `ck_rack_1` CHECK ((`is_active` in (0,1)))
);
CREATE TABLE `return_request` (
  `return_request_id` int NOT NULL AUTO_INCREMENT,
  `order_id` int NOT NULL,
  `request_type` varchar(20) NOT NULL,
  `reason` text NOT NULL,
  `status` varchar(20) NOT NULL,
  `created_by` int NOT NULL,
  `requested_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `processed_by` int DEFAULT NULL,
  `processed_at` datetime DEFAULT NULL,
  PRIMARY KEY (`return_request_id`),
  CONSTRAINT `ck_return_request_1` CHECK ((`status` in ('PENDING','APPROVED','REJECTED','RECEIVED','COMPLETED'))),
  CONSTRAINT `ck_return_request_2` CHECK ((`request_type` in ('RETURN','EXCHANGE')))
);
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
  CONSTRAINT `ck_return_request_item_1` CHECK ((`quantity_returned` > 0)),
  CONSTRAINT `ck_return_request_item_2` CHECK ((`quantity_received` between 0 and `quantity_returned`)),
  CONSTRAINT `ck_return_request_item_3` CHECK ((`quantity_restocked` between 0 and `quantity_received`)),
  CONSTRAINT `ck_return_request_item_4` CHECK ((`refund_amount` >= 0))
);
CREATE TABLE `shelf_level` (
  `shelf_level_id` int NOT NULL AUTO_INCREMENT,
  `rack_id` int NOT NULL,
  `level_number` int NOT NULL,
  `status` varchar(20) NOT NULL DEFAULT 'AVAILABLE',
  PRIMARY KEY (`shelf_level_id`),
  UNIQUE (`rack_id`,`level_number`),
  CONSTRAINT `ck_shelf_level_1` CHECK ((`level_number` > 0)),
  CONSTRAINT `ck_shelf_level_2` CHECK ((`status` in ('AVAILABLE','FULL','MAINTENANCE','INACTIVE')))
);
CREATE TABLE `shipment` (
  `shipment_id` int NOT NULL AUTO_INCREMENT,
  `order_id` int NOT NULL,
  `return_request_id` int DEFAULT NULL,
  `direction` varchar(10) NOT NULL DEFAULT 'OUTBOUND',
  `carrier` varchar(50) DEFAULT NULL,
  `tracking_number` varchar(100) DEFAULT NULL,
  `status` varchar(30) DEFAULT NULL,
  `fee` decimal(12,0) DEFAULT NULL,
  `fee_payer` varchar(10) DEFAULT NULL,
  `package_weight_g` int DEFAULT NULL,
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `picked_up_at` datetime DEFAULT NULL,
  `delivered_at` datetime DEFAULT NULL,
  `updated_at` datetime DEFAULT NULL,
  `last_event_id` varchar(100) DEFAULT NULL,
  `fail_reason` varchar(255) DEFAULT NULL,
  `note` varchar(255) DEFAULT NULL,
  `delivered_by` int DEFAULT NULL,
  PRIMARY KEY (`shipment_id`),
  UNIQUE (`carrier`,`tracking_number`),
  CONSTRAINT `ck_shipment_direction` CHECK ((((`direction` = 'OUTBOUND') and (`return_request_id` is null)) or ((`direction` = 'RETURN') and (`return_request_id` is not null)))),
  CONSTRAINT `ck_shipment_fee` CHECK ((`fee` >= 0)),
  CONSTRAINT `ck_shipment_fee_payer` CHECK (((`fee_payer` is null) or (`fee_payer` in ('SHOP','CUSTOMER')))),
  CONSTRAINT `ck_shipment_status` CHECK ((`status` in ('CREATED','AWAITING_PICKUP','IN_TRANSIT','DELIVERED','FAILED','RETURNING','RETURNED','CANCELLED')))
);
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
  PRIMARY KEY (`address_id`),
  CONSTRAINT `ck_shipping_address__chk_shipping_address_default` CHECK ((`is_default` in (0,1))),
  CONSTRAINT `ck_shipping_address__chk_shipping_address_default_active` CHECK (((`is_default` <> 1) or (`is_deleted` <> 1))),
  CONSTRAINT `ck_shipping_address__chk_shipping_address_deleted` CHECK ((`is_deleted` in (0,1))),
  CONSTRAINT `ck_shipping_address__chk_shipping_address_required` CHECK (((char_length(trim(`recipient_name`)) >= 2) and (char_length(trim(`phone`)) >= 10) and (trim(`province_code`) <> '') and (trim(`province_name`) <> '') and (trim(`ward_code`) <> '') and (trim(`ward_name`) <> '') and (char_length(trim(`address_detail`)) >= 2)))
);
CREATE TABLE `stock_adjustment` (
  `adjustment_id` int NOT NULL AUTO_INCREMENT,
  `detail_id` int NOT NULL,
  `movement_type` varchar(30) NOT NULL DEFAULT 'ADJUSTMENT',
  `quantity_change` int NOT NULL,
  `movement_quantity` int DEFAULT NULL,
  `source_location_id` int DEFAULT NULL,
  `destination_location_id` int DEFAULT NULL,
  `order_item_id` int DEFAULT NULL,
  `receipt_item_id` int DEFAULT NULL,
  `return_request_item_id` int DEFAULT NULL,
  `reason` varchar(255) NOT NULL,
  `request_key` varchar(100) DEFAULT NULL,
  `adjusted_by` int NOT NULL,
  `adjusted_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`adjustment_id`),
  UNIQUE (`request_key`),
  CONSTRAINT `ck_stock_adjustment_1` CHECK ((`movement_type` in ('ADJUSTMENT','RECEIPT','ORDER_OUT','MOVE','RESTOCK','SUPPLIER_RETURN'))),
  CONSTRAINT `ck_stock_adjustment_2` CHECK ((`movement_quantity` > 0)),
  CONSTRAINT `ck_stock_adjustment_3` CHECK ((((`movement_type` = 'MOVE') and (`quantity_change` = 0) and (`movement_quantity` is not null)) or ((`movement_type` <> 'MOVE') and (`quantity_change` <> 0)))),
  CONSTRAINT `ck_stock_adjustment_4` CHECK (((`movement_type` not in ('RECEIPT','RESTOCK')) or (`quantity_change` > 0))),
  CONSTRAINT `ck_stock_adjustment_5` CHECK (((`movement_type` <> 'ORDER_OUT') or (`quantity_change` < 0))),
  CONSTRAINT `ck_stock_adjustment_6` CHECK (((`movement_type` = 'MOVE') or (`movement_quantity` is null) or (`movement_quantity` = abs(`quantity_change`))))
);
CREATE TABLE `stock_count` (
  `count_id` int NOT NULL AUTO_INCREMENT,
  `status` varchar(30) NOT NULL DEFAULT 'DRAFT',
  `note` varchar(255) DEFAULT NULL,
  `request_key` varchar(36) DEFAULT NULL,
  `created_by` int NOT NULL,
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `counted_at` datetime NOT NULL,
  `confirmed_by` int DEFAULT NULL,
  `confirmed_at` datetime DEFAULT NULL,
  `status_reason` varchar(255) DEFAULT NULL,
  PRIMARY KEY (`count_id`),
  UNIQUE (`request_key`),
  CONSTRAINT `ck_stock_count_status` CHECK ((`status` in ('DRAFT','PENDING_CONFIRMATION','CONFIRMED','REJECTED','CANCELLED')))
);
CREATE TABLE `stock_count_item` (
  `count_item_id` int NOT NULL AUTO_INCREMENT,
  `count_id` int NOT NULL,
  `detail_id` int NOT NULL,
  `product_location_id` int DEFAULT NULL,
  `system_quantity` int NOT NULL,
  `counted_quantity` int NOT NULL,
  `reason_code` varchar(20) DEFAULT NULL,
  `note` varchar(255) DEFAULT NULL,
  PRIMARY KEY (`count_item_id`),
  CONSTRAINT `ck_stock_count_item_1` CHECK (((`system_quantity` >= 0) and (`counted_quantity` >= 0))),
  CONSTRAINT `ck_stock_count_item_2` CHECK (((`reason_code` is null) or (`reason_code` in ('COUNT_ERROR','DAMAGED','LOST','FOUND','MISSING_DOCUMENT','UNKNOWN_SURPLUS'))))
);
CREATE TABLE `stock_receipt` (
  `receipt_id` int NOT NULL AUTO_INCREMENT,
  `receipt_type` varchar(20) NOT NULL,
  `source_receipt_id` int DEFAULT NULL,
  `manufacturer_name` varchar(200) DEFAULT NULL,
  `receipt_date` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `status` varchar(30) NOT NULL DEFAULT 'DRAFT',
  `note` varchar(255) DEFAULT NULL,
  `receive_note` varchar(255) DEFAULT NULL,
  `created_by` int NOT NULL,
  `confirmed_by` int DEFAULT NULL,
  `confirmed_at` datetime DEFAULT NULL,
  `closed_at` datetime DEFAULT NULL,
  `status_reason` varchar(255) DEFAULT NULL,
  `paid_before_tracking` decimal(12,0) DEFAULT NULL,
  PRIMARY KEY (`receipt_id`),
  CONSTRAINT `ck_stock_receipt__ck_receipt_type` CHECK ((`receipt_type` in ('PURCHASE_ORDER','RECEIPT','SUPPLIER_RETURN'))),
  CONSTRAINT `ck_stock_receipt_1` CHECK ((`status` in ('DRAFT','PENDING_CONFIRMATION','CONFIRMED','REJECTED','CANCELLED','CLOSED','APPROVED'))),
  CONSTRAINT `ck_stock_receipt_paid_before` CHECK (((`paid_before_tracking` is null) or (`paid_before_tracking` >= 0)))
);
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
  CONSTRAINT `ck_stock_receipt_item__ck_receipt_item_price` CHECK ((`unit_price` >= 0)),
  CONSTRAINT `ck_stock_receipt_item_1` CHECK ((`quantity` > 0))
);
CREATE TABLE `supplier_settlement` (
  `settlement_id` int NOT NULL AUTO_INCREMENT,
  `settlement_type` varchar(20) NOT NULL,
  `return_id` int DEFAULT NULL,
  `return_item_id` int DEFAULT NULL,
  `target_receipt_id` int DEFAULT NULL,
  `quantity` int DEFAULT NULL,
  `amount` decimal(12,0) NOT NULL,
  `payment_method` varchar(20) DEFAULT NULL,
  `transaction_date` date NOT NULL,
  `note` varchar(255) DEFAULT NULL,
  `request_key` varchar(36) NOT NULL,
  `created_by` int NOT NULL,
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `voided_by` int DEFAULT NULL,
  `voided_at` datetime DEFAULT NULL,
  `void_reason` varchar(255) DEFAULT NULL,
  PRIMARY KEY (`settlement_id`),
  UNIQUE (`request_key`),
  CONSTRAINT `ck_supplier_settlement_1` CHECK ((`settlement_type` in ('PAYMENT','REFUND','DEBT_OFFSET','CREDIT_HOLD','CREDIT_USE','EXCHANGE'))),
  CONSTRAINT `ck_supplier_settlement_2` CHECK ((`amount` > 0)),
  CONSTRAINT `ck_supplier_settlement_3` CHECK (((`payment_method` is null) or (`payment_method` in ('CASH','BANK_TRANSFER')))),
  CONSTRAINT `ck_supplier_settlement_4` CHECK ((((`settlement_type` = 'PAYMENT') and (`return_id` is null) and (`target_receipt_id` is not null) and (`payment_method` is not null)) or ((`settlement_type` = 'REFUND') and (`return_id` is not null) and (`target_receipt_id` is null) and (`payment_method` is not null)) or ((`settlement_type` = 'DEBT_OFFSET') and (`return_id` is not null) and (`target_receipt_id` is not null)) or ((`settlement_type` = 'CREDIT_HOLD') and (`return_id` is not null) and (`target_receipt_id` is null)) or ((`settlement_type` = 'CREDIT_USE') and (`return_id` is null) and (`target_receipt_id` is not null)) or ((`settlement_type` = 'EXCHANGE') and (`return_id` is not null) and (`return_item_id` is not null) and (`quantity` is not null) and (`quantity` > 0) and (`target_receipt_id` is null)))),
  CONSTRAINT `ck_supplier_settlement_5` CHECK (((`voided_at` is null) = (`voided_by` is null)))
);
CREATE TABLE `user` (
  `user_id` int NOT NULL AUTO_INCREMENT,
  `role` varchar(20) NOT NULL,
  `full_name` varchar(100) NOT NULL,
  `email` varchar(100) NOT NULL,
  `phone` varchar(15) DEFAULT NULL,
  `avatar_url` varchar(500) DEFAULT NULL,
  `password_hash` varchar(255) NOT NULL,
  `must_change_password` int NOT NULL DEFAULT '0',
  `account_status` varchar(20) NOT NULL DEFAULT 'ACTIVE',
  `email_verified_at` datetime DEFAULT NULL,
  `verification_code_hash` varchar(255) DEFAULT NULL,
  `verification_expires_at` datetime DEFAULT NULL,
  `verification_attempt_count` int NOT NULL DEFAULT '0',
  `muted_notification_types` varchar(200) DEFAULT NULL,
  `body_profile` text DEFAULT NULL,
  `created_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `updated_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`user_id`),
  UNIQUE (`email`),
  CONSTRAINT `ck_user_must_change` CHECK ((`must_change_password` in (0,1))),
  CONSTRAINT `ck_user_role` CHECK ((`role` in ('ADMIN','OWNER','FAMILY_MEMBER','STAFF','CUSTOMER'))),
  CONSTRAINT `ck_user_status` CHECK ((`account_status` in ('PENDING_VERIFICATION','ACTIVE','LOCKED','DISABLED')))
);
CREATE TABLE `website_setting` (
  `setting_key` varchar(64) NOT NULL,
  `setting_value` text NOT NULL,
  `updated_at` datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`setting_key`)
);
CREATE ALIAS IF NOT EXISTS FIND_IN_SET FOR 'com.thors.it.H2Functions.findInSet';
