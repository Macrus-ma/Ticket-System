-- 已有节目库升级：库存流水支持同一订单多次按票释放/改签占座（幂等键改为 operation_id），面单执行一次。
ALTER TABLE d_stock_log ADD COLUMN operation_id VARCHAR(96) NULL COMMENT '库存操作幂等号：旧接口为 订单号:1/2，按票与改签操作由售后单生成' AFTER order_number;
UPDATE d_stock_log SET operation_id = CONCAT(order_number, ':', type) WHERE operation_id IS NULL;
ALTER TABLE d_stock_log MODIFY COLUMN operation_id VARCHAR(96) NOT NULL COMMENT '库存操作幂等号：旧接口为 订单号:1/2，按票与改签操作由售后单生成';
ALTER TABLE d_stock_log DROP INDEX uk_order_type, ADD UNIQUE KEY uk_operation_id (operation_id), ADD KEY idx_order_number (order_number);
