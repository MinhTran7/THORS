-- In-memory fixture for InStoreSalesIntegrationTest (module Bán tại quầy).
-- Columns follow database/SQL_v3.sql + migrations for the tables touched by POS sale, warehouse ledger and promotion pricing.
CREATE TABLE `role` (role_id INT PRIMARY KEY, role_name VARCHAR(50) NOT NULL);
CREATE TABLE `user` (
  user_id INT PRIMARY KEY, role_id INT NOT NULL, full_name VARCHAR(100) NOT NULL,
  account_status VARCHAR(20) NOT NULL DEFAULT 'ACTIVE');
CREATE TABLE product (
  product_id INT AUTO_INCREMENT PRIMARY KEY, category_id INT, product_name VARCHAR(200) NOT NULL,
  description CLOB, status VARCHAR(20) NOT NULL);
CREATE TABLE product_detail (
  detail_id INT AUTO_INCREMENT PRIMARY KEY, product_id INT NOT NULL, size VARCHAR(10) NOT NULL,
  color VARCHAR(30) NOT NULL, price DECIMAL(12,0), stock_quantity INT NOT NULL DEFAULT 0, min_stock_quantity INT,
  barcode VARCHAR(32), status VARCHAR(20) NOT NULL,
  CONSTRAINT ck_product_detail_2 CHECK (stock_quantity >= 0));
CREATE TABLE product_image (
  image_id INT AUTO_INCREMENT PRIMARY KEY, product_id INT NOT NULL, image_url VARCHAR(500) NOT NULL,
  is_primary TINYINT NOT NULL DEFAULT 0, cloud_public_id VARCHAR(255), deleted_at TIMESTAMP);
CREATE TABLE product_location (
  product_location_id INT AUTO_INCREMENT PRIMARY KEY, detail_id INT NOT NULL, shelf_level_id INT NOT NULL,
  quantity INT NOT NULL DEFAULT 0, updated_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP);
CREATE TABLE stock_adjustment (
  adjustment_id INT AUTO_INCREMENT PRIMARY KEY, detail_id INT NOT NULL, quantity_change INT NOT NULL,
  reason VARCHAR(255) NOT NULL, adjusted_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP, adjusted_by INT NOT NULL,
  movement_type VARCHAR(30) NOT NULL DEFAULT 'ADJUSTMENT', movement_quantity INT, source_location_id INT,
  destination_location_id INT, order_item_id INT, receipt_item_id INT, idempotency_key VARCHAR(100),
  CONSTRAINT uq_stock_adjustment_1 UNIQUE (idempotency_key));
CREATE TABLE notification (
  notification_id INT AUTO_INCREMENT PRIMARY KEY, title VARCHAR(200) NOT NULL, message CLOB NOT NULL,
  type VARCHAR(30) NOT NULL, related_entity_type VARCHAR(50), related_entity_id INT,
  created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP);
CREATE TABLE user_notification (
  user_notification_id INT AUTO_INCREMENT PRIMARY KEY, user_id INT NOT NULL, notification_id INT NOT NULL,
  is_read TINYINT NOT NULL DEFAULT 0);
CREATE TABLE product_unit (
  unit_id INT AUTO_INCREMENT PRIMARY KEY, detail_id INT NOT NULL, seq INT NOT NULL, serial_code VARCHAR(40) NOT NULL,
  status VARCHAR(20) NOT NULL, product_location_id INT, out_order_item_id INT, note VARCHAR(255),
  in_at TIMESTAMP, out_at TIMESTAMP, updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
  defect_status VARCHAR(20), defect_at TIMESTAMP, defect_resolved_by INT, defect_resolved_at TIMESTAMP,
  defect_resolve_note VARCHAR(255),
  CONSTRAINT uq_product_unit_serial UNIQUE (serial_code));
-- orders.order_date has no DEFAULT here: H2 would return it as an extra generated key (MySQL returns only order_id).
CREATE TABLE orders (
  order_id INT AUTO_INCREMENT PRIMARY KEY, order_number VARCHAR(30) NOT NULL, order_type VARCHAR(20) NOT NULL,
  user_id INT NOT NULL, promotion_id INT, order_date TIMESTAMP NOT NULL,
  order_status VARCHAR(30) NOT NULL, total_amount DECIMAL(12,0) NOT NULL, created_by INT NOT NULL,
  stock_deducted_at TIMESTAMP, payment_method VARCHAR(30) NOT NULL, payment_status VARCHAR(30) NOT NULL,
  items_amount DECIMAL(12,0) NOT NULL, promotion_discount_amount DECIMAL(12,0) NOT NULL DEFAULT 0,
  coupon_discount_amount DECIMAL(12,0) NOT NULL DEFAULT 0, manual_discount_amount DECIMAL(12,0) NOT NULL DEFAULT 0,
  shipping_fee DECIMAL(12,0) NOT NULL DEFAULT 0, cancel_reason VARCHAR(255), cancelled_at TIMESTAMP,
  stock_hold_status VARCHAR(20) NOT NULL DEFAULT 'NONE', stock_hold_closed_at TIMESTAMP,
  stock_hold_close_reason VARCHAR(255), stock_hold_key VARCHAR(100),
  CONSTRAINT uq_orders_number UNIQUE (order_number),
  CONSTRAINT ck_orders_1 CHECK (order_type IN ('Online','In-Store')));
CREATE TABLE order_item (
  order_item_id INT AUTO_INCREMENT PRIMARY KEY, order_id INT NOT NULL, detail_id INT NOT NULL, quantity INT NOT NULL,
  unit_price DECIMAL(12,0) NOT NULL, original_price DECIMAL(12,0), promotion_id INT,
  product_name_snapshot VARCHAR(200) NOT NULL, size_snapshot VARCHAR(10) NOT NULL, color_snapshot VARCHAR(30) NOT NULL,
  reserved_quantity INT NOT NULL DEFAULT 0,
  CONSTRAINT ck_order_item_1 CHECK (quantity > 0),
  CONSTRAINT ck_order_item_3 CHECK (reserved_quantity BETWEEN 0 AND quantity));
CREATE TABLE payment (
  payment_id INT AUTO_INCREMENT PRIMARY KEY, order_id INT NOT NULL, transaction_ref VARCHAR(100),
  payment_method VARCHAR(30) NOT NULL, payment_status VARCHAR(20) NOT NULL, amount DECIMAL(12,0) NOT NULL,
  attempted_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP, paid_at TIMESTAMP, failure_reason VARCHAR(255),
  refunded_amount DECIMAL(12,0) NOT NULL DEFAULT 0,
  CONSTRAINT ck_payment_1 CHECK (payment_method IN ('CASH','COD','ONLINE')),
  CONSTRAINT ck_payment_3 CHECK (amount > 0));
CREATE TABLE invoice (
  invoice_id INT AUTO_INCREMENT PRIMARY KEY, order_id INT NOT NULL, invoice_number VARCHAR(30) NOT NULL,
  issued_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP, issued_by INT, issuer_type VARCHAR(20) NOT NULL,
  CONSTRAINT uq_invoice_order UNIQUE (order_id), CONSTRAINT uq_invoice_number UNIQUE (invoice_number));
CREATE TABLE promotion (
  promotion_id INT AUTO_INCREMENT PRIMARY KEY, promotion_type VARCHAR(30) NOT NULL DEFAULT 'PRODUCT_DISCOUNT',
  name VARCHAR(100) NOT NULL, description VARCHAR(255), discount_value DECIMAL(12,2) NOT NULL,
  start_date TIMESTAMP NOT NULL, end_date TIMESTAMP NOT NULL, status VARCHAR(20) NOT NULL, created_by INT NOT NULL,
  discount_type VARCHAR(20) NOT NULL, min_order_value DECIMAL(12,0) NOT NULL DEFAULT 0,
  max_discount_amount DECIMAL(12,0), usage_limit INT, apply_scope VARCHAR(20) NOT NULL DEFAULT 'ALL');
CREATE TABLE promotion_product (promotion_id INT NOT NULL, product_id INT NOT NULL, PRIMARY KEY (promotion_id, product_id));

INSERT INTO `role` VALUES (1, 'OWNER'), (2, 'FAMILY_MEMBER');
INSERT INTO `user` VALUES (1, 1, 'Chủ cửa hàng', 'ACTIVE'), (2, 2, 'Người nhà', 'ACTIVE');
INSERT INTO product (product_id, product_name, description, status) VALUES
  (10, 'Áo thun', '', 'ACTIVE'), (11, 'Quần jean', '', 'ACTIVE'), (12, 'Áo ngừng bán', '', 'INACTIVE');
INSERT INTO product_detail (detail_id, product_id, size, color, price, stock_quantity, status) VALUES
  (1, 10, 'M', 'Đen', 150000, 10, 'ACTIVE'), (2, 10, 'L', 'Đen', 150000, 3, 'ACTIVE'),
  (3, 11, '30', 'Xanh', 300000, 5, 'ACTIVE'), (4, 12, 'M', 'Trắng', 100000, 5, 'ACTIVE');
INSERT INTO product_image (product_id, image_url, is_primary) VALUES (10, 'https://img/ao-thun.jpg', 1);
