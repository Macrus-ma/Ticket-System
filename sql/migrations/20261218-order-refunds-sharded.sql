-- 已有分片订单库升级：订单累计退款字段与新退款台账表。面单执行一次。
ALTER TABLE ticket_order_0.d_order_0 ADD COLUMN refunded_amount DECIMAL(10,2) NOT NULL DEFAULT 0 COMMENT '累计已退款金额（净退款，不含手续费）' AFTER cancel_time;
ALTER TABLE ticket_order_0.d_order_0 ADD COLUMN refunded_ticket_count INT NOT NULL DEFAULT 0 COMMENT '累计已退款票数' AFTER refunded_amount;
ALTER TABLE ticket_order_0.d_order_1 ADD COLUMN refunded_amount DECIMAL(10,2) NOT NULL DEFAULT 0 AFTER cancel_time;
ALTER TABLE ticket_order_0.d_order_1 ADD COLUMN refunded_ticket_count INT NOT NULL DEFAULT 0 AFTER refunded_amount;
ALTER TABLE ticket_order_0.d_order_2 ADD COLUMN refunded_amount DECIMAL(10,2) NOT NULL DEFAULT 0 AFTER cancel_time;
ALTER TABLE ticket_order_0.d_order_2 ADD COLUMN refunded_ticket_count INT NOT NULL DEFAULT 0 AFTER refunded_amount;
ALTER TABLE ticket_order_0.d_order_3 ADD COLUMN refunded_amount DECIMAL(10,2) NOT NULL DEFAULT 0 AFTER cancel_time;
ALTER TABLE ticket_order_0.d_order_3 ADD COLUMN refunded_ticket_count INT NOT NULL DEFAULT 0 AFTER refunded_amount;
ALTER TABLE ticket_order_1.d_order_0 ADD COLUMN refunded_amount DECIMAL(10,2) NOT NULL DEFAULT 0 AFTER cancel_time;
ALTER TABLE ticket_order_1.d_order_0 ADD COLUMN refunded_ticket_count INT NOT NULL DEFAULT 0 AFTER refunded_amount;
ALTER TABLE ticket_order_1.d_order_1 ADD COLUMN refunded_amount DECIMAL(10,2) NOT NULL DEFAULT 0 AFTER cancel_time;
ALTER TABLE ticket_order_1.d_order_1 ADD COLUMN refunded_ticket_count INT NOT NULL DEFAULT 0 AFTER refunded_amount;
ALTER TABLE ticket_order_1.d_order_2 ADD COLUMN refunded_amount DECIMAL(10,2) NOT NULL DEFAULT 0 AFTER cancel_time;
ALTER TABLE ticket_order_1.d_order_2 ADD COLUMN refunded_ticket_count INT NOT NULL DEFAULT 0 AFTER refunded_amount;
ALTER TABLE ticket_order_1.d_order_3 ADD COLUMN refunded_amount DECIMAL(10,2) NOT NULL DEFAULT 0 AFTER cancel_time;
ALTER TABLE ticket_order_1.d_order_3 ADD COLUMN refunded_ticket_count INT NOT NULL DEFAULT 0 AFTER refunded_amount;

CREATE TABLE IF NOT EXISTS ticket_order_0.d_order_refund_ledger_0 (
  id BIGINT NOT NULL, order_number VARCHAR(64) NOT NULL, ticket_refund_no VARCHAR(64) NOT NULL,
  ticket_id BIGINT NOT NULL, ticket_code VARCHAR(32) NOT NULL, refund_amount DECIMAL(10,2) NOT NULL,
  fee_amount DECIMAL(10,2) NOT NULL DEFAULT 0, refunded_at DATETIME NOT NULL,
  create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  deleted TINYINT NOT NULL DEFAULT 0,
  PRIMARY KEY (id), UNIQUE KEY uk_ticket_refund_no (ticket_refund_no), KEY idx_order_number (order_number)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='订单退款台账';
CREATE TABLE IF NOT EXISTS ticket_order_0.d_order_refund_ledger_1 LIKE ticket_order_0.d_order_refund_ledger_0;
CREATE TABLE IF NOT EXISTS ticket_order_0.d_order_refund_ledger_2 LIKE ticket_order_0.d_order_refund_ledger_0;
CREATE TABLE IF NOT EXISTS ticket_order_0.d_order_refund_ledger_3 LIKE ticket_order_0.d_order_refund_ledger_0;
CREATE TABLE IF NOT EXISTS ticket_order_1.d_order_refund_ledger_0 LIKE ticket_order_0.d_order_refund_ledger_0;
CREATE TABLE IF NOT EXISTS ticket_order_1.d_order_refund_ledger_1 LIKE ticket_order_0.d_order_refund_ledger_0;
CREATE TABLE IF NOT EXISTS ticket_order_1.d_order_refund_ledger_2 LIKE ticket_order_0.d_order_refund_ledger_0;
CREATE TABLE IF NOT EXISTS ticket_order_1.d_order_refund_ledger_3 LIKE ticket_order_0.d_order_refund_ledger_0;
