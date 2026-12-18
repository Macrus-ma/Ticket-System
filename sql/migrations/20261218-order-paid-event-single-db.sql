-- 已有单库订单库升级：购票人快照新增座位号；新增支付成功发件箱。面单执行一次。
ALTER TABLE ticket_order.d_order_ticket_user ADD COLUMN seat_no VARCHAR(32) NULL DEFAULT NULL COMMENT '座位号（改签/退票库存操作用，无座票为空）';

CREATE TABLE IF NOT EXISTS ticket_order.d_order_paid_event (
  id BIGINT NOT NULL,
  order_number VARCHAR(64) NOT NULL,
  event_id VARCHAR(64) NOT NULL,
  payload MEDIUMTEXT NOT NULL,
  status TINYINT NOT NULL DEFAULT 0,
  retry_count INT NOT NULL DEFAULT 0,
  next_retry_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  last_error VARCHAR(500) NULL DEFAULT NULL,
  claim_token CHAR(36) NULL,
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  deleted TINYINT NOT NULL DEFAULT 0,
  PRIMARY KEY (id),
  UNIQUE KEY uk_order_number (order_number),
  KEY idx_status_retry (status, next_retry_time)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='支付成功发件箱';
