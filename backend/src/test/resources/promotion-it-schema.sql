-- Bảng tối thiểu cho PromotionIntegrationTest (H2, MODE=MySQL, DATABASE_TO_LOWER=TRUE).
-- Cột lấy theo database/SQL_v3.sql và migration 2026-11-25_order_item_promotion; chỉ giữ cột mà
-- PromotionRepository / NotificationRepository đọc hoặc ghi. promotion và notification không có cột
-- DEFAULT CURRENT_TIMESTAMP vì code chèn bằng RETURN_GENERATED_KEYS (H2 sẽ trả thêm "generated key").
CREATE TABLE role (
  role_id INT NOT NULL AUTO_INCREMENT,
  role_name VARCHAR(50) NOT NULL,
  PRIMARY KEY (role_id),
  UNIQUE (role_name)
);
CREATE TABLE `user` (
  user_id INT NOT NULL AUTO_INCREMENT,
  role_id INT NOT NULL,
  full_name VARCHAR(100) NOT NULL,
  email VARCHAR(100) NOT NULL,
  account_status VARCHAR(20) NOT NULL DEFAULT 'ACTIVE',
  PRIMARY KEY (user_id),
  CONSTRAINT fk_it_user_role FOREIGN KEY (role_id) REFERENCES role (role_id)
);
CREATE TABLE product (
  product_id INT NOT NULL AUTO_INCREMENT,
  product_name VARCHAR(200) NOT NULL,
  description TEXT,
  status VARCHAR(20) NOT NULL,
  PRIMARY KEY (product_id)
);
CREATE TABLE promotion (
  promotion_id INT NOT NULL AUTO_INCREMENT,
  promotion_type VARCHAR(20) NOT NULL DEFAULT 'PRODUCT_DISCOUNT',
  name VARCHAR(100) NOT NULL,
  description VARCHAR(255) DEFAULT NULL,
  discount_value DECIMAL(12,2) NOT NULL,
  start_date DATETIME NOT NULL,
  end_date DATETIME NOT NULL,
  status VARCHAR(20) NOT NULL,
  created_by INT NOT NULL,
  discount_type VARCHAR(20) NOT NULL,
  min_order_value DECIMAL(12,0) NOT NULL DEFAULT 0,
  max_discount_amount DECIMAL(12,0) DEFAULT NULL,
  usage_limit INT DEFAULT NULL,
  apply_scope VARCHAR(20) NOT NULL DEFAULT 'ALL',
  PRIMARY KEY (promotion_id),
  CONSTRAINT fk_it_promotion_created_by FOREIGN KEY (created_by) REFERENCES `user` (user_id),
  CONSTRAINT ck_it_promotion_1 CHECK (discount_value >= 0),
  CONSTRAINT ck_it_promotion_2 CHECK (end_date > start_date),
  CONSTRAINT ck_it_promotion_3 CHECK (discount_type IN ('PERCENT', 'FIXED')),
  CONSTRAINT ck_it_promotion_6 CHECK (discount_type <> 'PERCENT' OR discount_value <= 100),
  CONSTRAINT ck_it_promotion_usage_limit CHECK (usage_limit IS NULL OR usage_limit >= 1)
);
CREATE TABLE promotion_product (
  promotion_id INT NOT NULL,
  product_id INT NOT NULL,
  PRIMARY KEY (promotion_id, product_id),
  CONSTRAINT fk_it_pp_product FOREIGN KEY (product_id) REFERENCES product (product_id) ON DELETE CASCADE,
  CONSTRAINT fk_it_pp_promotion FOREIGN KEY (promotion_id) REFERENCES promotion (promotion_id) ON DELETE CASCADE
);
CREATE TABLE orders (
  order_id INT NOT NULL AUTO_INCREMENT,
  order_number VARCHAR(30) NOT NULL,
  order_type VARCHAR(20) NOT NULL,
  user_id INT NOT NULL,
  promotion_id INT DEFAULT NULL,
  delivery_name VARCHAR(100) DEFAULT NULL,
  order_date DATETIME DEFAULT NULL,
  order_status VARCHAR(30) NOT NULL,
  items_amount DECIMAL(12,0) NOT NULL DEFAULT 0,
  promotion_discount_amount DECIMAL(12,0) NOT NULL DEFAULT 0,
  coupon_discount_amount DECIMAL(12,0) NOT NULL DEFAULT 0,
  manual_discount_amount DECIMAL(12,0) NOT NULL DEFAULT 0,
  shipping_fee DECIMAL(12,0) NOT NULL DEFAULT 0,
  total_amount DECIMAL(12,0) NOT NULL DEFAULT 0,
  PRIMARY KEY (order_id),
  UNIQUE (order_number),
  CONSTRAINT fk_it_orders_promotion FOREIGN KEY (promotion_id) REFERENCES promotion (promotion_id)
);
CREATE TABLE order_item (
  order_item_id INT NOT NULL AUTO_INCREMENT,
  order_id INT NOT NULL,
  detail_id INT NOT NULL,
  quantity INT NOT NULL,
  unit_price DECIMAL(12,0) NOT NULL,
  original_price DECIMAL(12,0) DEFAULT NULL,
  promotion_id INT DEFAULT NULL,
  product_name_snapshot VARCHAR(200) NOT NULL,
  size_snapshot VARCHAR(10) NOT NULL,
  color_snapshot VARCHAR(30) NOT NULL,
  PRIMARY KEY (order_item_id),
  CONSTRAINT fk_it_order_item_promotion FOREIGN KEY (promotion_id) REFERENCES promotion (promotion_id)
);
CREATE TABLE notification (
  notification_id INT NOT NULL AUTO_INCREMENT,
  title VARCHAR(200) NOT NULL,
  message TEXT NOT NULL,
  type VARCHAR(30) NOT NULL,
  related_entity_type VARCHAR(50) DEFAULT NULL,
  related_entity_id INT DEFAULT NULL,
  created_at DATETIME NOT NULL,
  PRIMARY KEY (notification_id)
);
CREATE TABLE user_notification (
  user_notification_id INT NOT NULL AUTO_INCREMENT,
  user_id INT NOT NULL,
  notification_id INT NOT NULL,
  is_read TINYINT NOT NULL DEFAULT 0,
  read_at DATETIME DEFAULT NULL,
  PRIMARY KEY (user_notification_id),
  UNIQUE (user_id, notification_id)
);

INSERT INTO role (role_id, role_name) VALUES (1, 'ADMIN'), (2, 'OWNER'), (3, 'FAMILY_MEMBER'), (4, 'STAFF'), (5, 'CUSTOMER');
INSERT INTO `user` (user_id, role_id, full_name, email, account_status) VALUES
  (1, 2, 'Chủ cửa hàng', 'owner@thors.vn', 'ACTIVE'),
  (5, 5, 'Khách A', 'a@thors.vn', 'ACTIVE'),
  (6, 5, 'Khách B (khóa)', 'b@thors.vn', 'LOCKED'),
  (7, 3, 'Người nhà', 'family@thors.vn', 'ACTIVE'),
  (8, 5, 'Khách C', 'c@thors.vn', 'ACTIVE');
INSERT INTO product (product_id, product_name, status) VALUES
  (1, 'Áo thun', 'ACTIVE'), (2, 'Quần jean', 'ACTIVE'), (3, 'Áo khoác', 'ACTIVE'), (4, 'Váy cũ', 'INACTIVE');
