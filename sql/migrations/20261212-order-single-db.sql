-- 停写后执行一次，已有订单保留原开演时间快照。
USE ticket_order;
CREATE TABLE IF NOT EXISTS d_order_request (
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
CREATE TABLE IF NOT EXISTS d_order_stock_task (
  order_number VARCHAR(64) NOT NULL,
  operation VARCHAR(12) NOT NULL,
  program_id BIGINT NOT NULL,
  category_id BIGINT NOT NULL,
  quantity INT NOT NULL,
  next_attempt_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (order_number, operation),
  KEY idx_next_attempt (next_attempt_at, order_number)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

ALTER TABLE `ticket_order`.`d_order`
    ADD COLUMN show_time_id BIGINT NULL,
    ADD COLUMN expire_at DATETIME NULL,
    DROP INDEX uk_client_token,
    ADD UNIQUE KEY uk_user_client_token (user_id, client_token),
    ADD KEY idx_status_expire (status, expire_at, order_number);
UPDATE `ticket_order`.`d_order` SET expire_at = DATE_ADD(create_time, INTERVAL 10 MINUTE)
WHERE status = 1 AND expire_at IS NULL;
INSERT IGNORE INTO `ticket_order`.`d_order_stock_task` (order_number, operation, program_id, category_id, quantity)
SELECT o.order_number, IF(o.status = 3, 'CONFIRM', 'RELEASE'), o.program_id, i.category_id, i.quantity
FROM `ticket_order`.`d_order` o JOIN `ticket_order`.`d_order_item` i ON i.order_number = o.order_number
WHERE o.deleted = 0 AND i.deleted = 0 AND o.status IN (2, 3, 4);
