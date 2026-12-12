-- 停写后执行一次，重放旧支付及退款通知。
USE ticket_pay;
CREATE TABLE IF NOT EXISTS d_pay_order_notification (
  order_number VARCHAR(64) NOT NULL,
  operation VARCHAR(12) NOT NULL,
  next_attempt_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  PRIMARY KEY (order_number, operation),
  KEY idx_order_notification_retry (next_attempt_at, order_number)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS d_mock_refund (
  order_number VARCHAR(64) NOT NULL,
  refund_number VARCHAR(64) NOT NULL,
  amount DECIMAL(10,2) NOT NULL,
  PRIMARY KEY (order_number),
  UNIQUE KEY uk_refund_number (refund_number)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

ALTER TABLE `ticket_pay`.`d_refund_bill`
    ADD COLUMN next_attempt_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    ADD COLUMN order_synchronized BOOLEAN NOT NULL DEFAULT FALSE,
    ADD KEY idx_refund_retry (status, next_attempt_at, order_number);
UPDATE `ticket_pay`.`d_refund_bill` r JOIN `ticket_pay`.`d_pay_bill` p ON r.order_number = p.order_number
SET r.status = 2, r.refund_time = COALESCE(r.refund_time, r.update_time)
WHERE r.status = 1 AND p.status = 4 AND r.deleted = 0;
INSERT IGNORE INTO `ticket_pay`.`d_pay_order_notification` (order_number, operation)
SELECT order_number, 'REFUNDED' FROM `ticket_pay`.`d_refund_bill` WHERE status = 2 AND deleted = 0;
INSERT IGNORE INTO `ticket_pay`.`d_pay_order_notification` (order_number, operation)
SELECT order_number, 'PAID' FROM `ticket_pay`.`d_pay_bill` WHERE status = 3 AND deleted = 0;
