-- 停写后执行一次，已有订单保留原开演时间快照。
CREATE TABLE IF NOT EXISTS `ticket_order_0`.`d_order_request_0` (
  order_number VARCHAR(64) NOT NULL,
  user_id BIGINT NOT NULL,
  client_token VARCHAR(64) NOT NULL,
  fingerprint CHAR(64) NOT NULL,
  command_json TEXT NOT NULL,
  state VARCHAR(16) NOT NULL,
  failure_code INT NULL,
  next_attempt_at DATETIME(3) NOT NULL,
  deadline_at DATETIME(3) NOT NULL,
  PRIMARY KEY (order_number),
  UNIQUE KEY uk_user_token (user_id, client_token),
  KEY idx_state_attempt (state, next_attempt_at, order_number)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS `ticket_order_0`.`d_order_request_1` LIKE `ticket_order_0`.`d_order_request_0`;
CREATE TABLE IF NOT EXISTS `ticket_order_0`.`d_order_request_2` LIKE `ticket_order_0`.`d_order_request_0`;
CREATE TABLE IF NOT EXISTS `ticket_order_0`.`d_order_request_3` LIKE `ticket_order_0`.`d_order_request_0`;
CREATE TABLE IF NOT EXISTS `ticket_order_1`.`d_order_request_0` LIKE `ticket_order_0`.`d_order_request_0`;
CREATE TABLE IF NOT EXISTS `ticket_order_1`.`d_order_request_1` LIKE `ticket_order_0`.`d_order_request_0`;
CREATE TABLE IF NOT EXISTS `ticket_order_1`.`d_order_request_2` LIKE `ticket_order_0`.`d_order_request_0`;
CREATE TABLE IF NOT EXISTS `ticket_order_1`.`d_order_request_3` LIKE `ticket_order_0`.`d_order_request_0`;
CREATE TABLE IF NOT EXISTS `ticket_order_0`.`d_order_stock_task_0` (
  order_number VARCHAR(64) NOT NULL,
  operation VARCHAR(12) NOT NULL,
  program_id BIGINT NOT NULL,
  category_id BIGINT NOT NULL,
  quantity INT NOT NULL,
  next_attempt_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (order_number, operation),
  KEY idx_next_attempt (next_attempt_at, order_number)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS `ticket_order_0`.`d_order_stock_task_1` LIKE `ticket_order_0`.`d_order_stock_task_0`;
CREATE TABLE IF NOT EXISTS `ticket_order_0`.`d_order_stock_task_2` LIKE `ticket_order_0`.`d_order_stock_task_0`;
CREATE TABLE IF NOT EXISTS `ticket_order_0`.`d_order_stock_task_3` LIKE `ticket_order_0`.`d_order_stock_task_0`;
CREATE TABLE IF NOT EXISTS `ticket_order_1`.`d_order_stock_task_0` LIKE `ticket_order_0`.`d_order_stock_task_0`;
CREATE TABLE IF NOT EXISTS `ticket_order_1`.`d_order_stock_task_1` LIKE `ticket_order_0`.`d_order_stock_task_0`;
CREATE TABLE IF NOT EXISTS `ticket_order_1`.`d_order_stock_task_2` LIKE `ticket_order_0`.`d_order_stock_task_0`;
CREATE TABLE IF NOT EXISTS `ticket_order_1`.`d_order_stock_task_3` LIKE `ticket_order_0`.`d_order_stock_task_0`;

ALTER TABLE `ticket_order_0`.`d_order_0`
    ADD COLUMN show_time_id BIGINT NULL,
    ADD COLUMN expire_at DATETIME NULL,
    DROP INDEX uk_client_token,
    ADD UNIQUE KEY uk_user_client_token (user_id, client_token),
    ADD KEY idx_status_expire (status, expire_at, order_number);
UPDATE `ticket_order_0`.`d_order_0` SET expire_at = DATE_ADD(create_time, INTERVAL 10 MINUTE)
WHERE status = 1 AND expire_at IS NULL;
INSERT IGNORE INTO `ticket_order_0`.`d_order_stock_task_0` (order_number, operation, program_id, category_id, quantity)
SELECT o.order_number, IF(o.status = 3, 'CONFIRM', 'RELEASE'), o.program_id, i.category_id, i.quantity
FROM `ticket_order_0`.`d_order_0` o JOIN `ticket_order_0`.`d_order_item_0` i ON i.order_number = o.order_number
WHERE o.deleted = 0 AND i.deleted = 0 AND o.status IN (2, 3, 4);

ALTER TABLE `ticket_order_0`.`d_order_1`
    ADD COLUMN show_time_id BIGINT NULL,
    ADD COLUMN expire_at DATETIME NULL,
    DROP INDEX uk_client_token,
    ADD UNIQUE KEY uk_user_client_token (user_id, client_token),
    ADD KEY idx_status_expire (status, expire_at, order_number);
UPDATE `ticket_order_0`.`d_order_1` SET expire_at = DATE_ADD(create_time, INTERVAL 10 MINUTE)
WHERE status = 1 AND expire_at IS NULL;
INSERT IGNORE INTO `ticket_order_0`.`d_order_stock_task_1` (order_number, operation, program_id, category_id, quantity)
SELECT o.order_number, IF(o.status = 3, 'CONFIRM', 'RELEASE'), o.program_id, i.category_id, i.quantity
FROM `ticket_order_0`.`d_order_1` o JOIN `ticket_order_0`.`d_order_item_1` i ON i.order_number = o.order_number
WHERE o.deleted = 0 AND i.deleted = 0 AND o.status IN (2, 3, 4);

ALTER TABLE `ticket_order_0`.`d_order_2`
    ADD COLUMN show_time_id BIGINT NULL,
    ADD COLUMN expire_at DATETIME NULL,
    DROP INDEX uk_client_token,
    ADD UNIQUE KEY uk_user_client_token (user_id, client_token),
    ADD KEY idx_status_expire (status, expire_at, order_number);
UPDATE `ticket_order_0`.`d_order_2` SET expire_at = DATE_ADD(create_time, INTERVAL 10 MINUTE)
WHERE status = 1 AND expire_at IS NULL;
INSERT IGNORE INTO `ticket_order_0`.`d_order_stock_task_2` (order_number, operation, program_id, category_id, quantity)
SELECT o.order_number, IF(o.status = 3, 'CONFIRM', 'RELEASE'), o.program_id, i.category_id, i.quantity
FROM `ticket_order_0`.`d_order_2` o JOIN `ticket_order_0`.`d_order_item_2` i ON i.order_number = o.order_number
WHERE o.deleted = 0 AND i.deleted = 0 AND o.status IN (2, 3, 4);

ALTER TABLE `ticket_order_0`.`d_order_3`
    ADD COLUMN show_time_id BIGINT NULL,
    ADD COLUMN expire_at DATETIME NULL,
    DROP INDEX uk_client_token,
    ADD UNIQUE KEY uk_user_client_token (user_id, client_token),
    ADD KEY idx_status_expire (status, expire_at, order_number);
UPDATE `ticket_order_0`.`d_order_3` SET expire_at = DATE_ADD(create_time, INTERVAL 10 MINUTE)
WHERE status = 1 AND expire_at IS NULL;
INSERT IGNORE INTO `ticket_order_0`.`d_order_stock_task_3` (order_number, operation, program_id, category_id, quantity)
SELECT o.order_number, IF(o.status = 3, 'CONFIRM', 'RELEASE'), o.program_id, i.category_id, i.quantity
FROM `ticket_order_0`.`d_order_3` o JOIN `ticket_order_0`.`d_order_item_3` i ON i.order_number = o.order_number
WHERE o.deleted = 0 AND i.deleted = 0 AND o.status IN (2, 3, 4);

ALTER TABLE `ticket_order_1`.`d_order_0`
    ADD COLUMN show_time_id BIGINT NULL,
    ADD COLUMN expire_at DATETIME NULL,
    DROP INDEX uk_client_token,
    ADD UNIQUE KEY uk_user_client_token (user_id, client_token),
    ADD KEY idx_status_expire (status, expire_at, order_number);
UPDATE `ticket_order_1`.`d_order_0` SET expire_at = DATE_ADD(create_time, INTERVAL 10 MINUTE)
WHERE status = 1 AND expire_at IS NULL;
INSERT IGNORE INTO `ticket_order_1`.`d_order_stock_task_0` (order_number, operation, program_id, category_id, quantity)
SELECT o.order_number, IF(o.status = 3, 'CONFIRM', 'RELEASE'), o.program_id, i.category_id, i.quantity
FROM `ticket_order_1`.`d_order_0` o JOIN `ticket_order_1`.`d_order_item_0` i ON i.order_number = o.order_number
WHERE o.deleted = 0 AND i.deleted = 0 AND o.status IN (2, 3, 4);

ALTER TABLE `ticket_order_1`.`d_order_1`
    ADD COLUMN show_time_id BIGINT NULL,
    ADD COLUMN expire_at DATETIME NULL,
    DROP INDEX uk_client_token,
    ADD UNIQUE KEY uk_user_client_token (user_id, client_token),
    ADD KEY idx_status_expire (status, expire_at, order_number);
UPDATE `ticket_order_1`.`d_order_1` SET expire_at = DATE_ADD(create_time, INTERVAL 10 MINUTE)
WHERE status = 1 AND expire_at IS NULL;
INSERT IGNORE INTO `ticket_order_1`.`d_order_stock_task_1` (order_number, operation, program_id, category_id, quantity)
SELECT o.order_number, IF(o.status = 3, 'CONFIRM', 'RELEASE'), o.program_id, i.category_id, i.quantity
FROM `ticket_order_1`.`d_order_1` o JOIN `ticket_order_1`.`d_order_item_1` i ON i.order_number = o.order_number
WHERE o.deleted = 0 AND i.deleted = 0 AND o.status IN (2, 3, 4);

ALTER TABLE `ticket_order_1`.`d_order_2`
    ADD COLUMN show_time_id BIGINT NULL,
    ADD COLUMN expire_at DATETIME NULL,
    DROP INDEX uk_client_token,
    ADD UNIQUE KEY uk_user_client_token (user_id, client_token),
    ADD KEY idx_status_expire (status, expire_at, order_number);
UPDATE `ticket_order_1`.`d_order_2` SET expire_at = DATE_ADD(create_time, INTERVAL 10 MINUTE)
WHERE status = 1 AND expire_at IS NULL;
INSERT IGNORE INTO `ticket_order_1`.`d_order_stock_task_2` (order_number, operation, program_id, category_id, quantity)
SELECT o.order_number, IF(o.status = 3, 'CONFIRM', 'RELEASE'), o.program_id, i.category_id, i.quantity
FROM `ticket_order_1`.`d_order_2` o JOIN `ticket_order_1`.`d_order_item_2` i ON i.order_number = o.order_number
WHERE o.deleted = 0 AND i.deleted = 0 AND o.status IN (2, 3, 4);

ALTER TABLE `ticket_order_1`.`d_order_3`
    ADD COLUMN show_time_id BIGINT NULL,
    ADD COLUMN expire_at DATETIME NULL,
    DROP INDEX uk_client_token,
    ADD UNIQUE KEY uk_user_client_token (user_id, client_token),
    ADD KEY idx_status_expire (status, expire_at, order_number);
UPDATE `ticket_order_1`.`d_order_3` SET expire_at = DATE_ADD(create_time, INTERVAL 10 MINUTE)
WHERE status = 1 AND expire_at IS NULL;
INSERT IGNORE INTO `ticket_order_1`.`d_order_stock_task_3` (order_number, operation, program_id, category_id, quantity)
SELECT o.order_number, IF(o.status = 3, 'CONFIRM', 'RELEASE'), o.program_id, i.category_id, i.quantity
FROM `ticket_order_1`.`d_order_3` o JOIN `ticket_order_1`.`d_order_item_3` i ON i.order_number = o.order_number
WHERE o.deleted = 0 AND i.deleted = 0 AND o.status IN (2, 3, 4);
