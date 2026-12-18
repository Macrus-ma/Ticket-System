-- 已有单库支付库升级：退款单支持同一订单多笔部分退款；Mock 退款记录按退款号唯一。面单执行一次。
ALTER TABLE ticket_pay.d_refund_bill ADD COLUMN refund_scene TINYINT NOT NULL DEFAULT 1 COMMENT '1整单退款(旧流程) 2票级退款(票务编排)' AFTER order_number;
ALTER TABLE ticket_pay.d_refund_bill DROP INDEX uk_order_number, ADD KEY idx_order_number (order_number);
ALTER TABLE ticket_pay.d_mock_refund DROP PRIMARY KEY, ADD PRIMARY KEY (refund_number), ADD KEY idx_order_number (order_number);
