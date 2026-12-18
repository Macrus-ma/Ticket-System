-- 已有分片支付库升级：退款单支持同一订单多笔部分退款；Mock 退款记录按退款号唯一。面单执行一次。
ALTER TABLE ticket_pay_0.d_refund_bill_0 ADD COLUMN refund_scene TINYINT NOT NULL DEFAULT 1 COMMENT '1整单退款(旧流程) 2票级退款(票务编排)' AFTER order_number;
ALTER TABLE ticket_pay_0.d_refund_bill_1 ADD COLUMN refund_scene TINYINT NOT NULL DEFAULT 1 COMMENT '1整单退款(旧流程) 2票级退款(票务编排)' AFTER order_number;
ALTER TABLE ticket_pay_1.d_refund_bill_0 ADD COLUMN refund_scene TINYINT NOT NULL DEFAULT 1 COMMENT '1整单退款(旧流程) 2票级退款(票务编排)' AFTER order_number;
ALTER TABLE ticket_pay_1.d_refund_bill_1 ADD COLUMN refund_scene TINYINT NOT NULL DEFAULT 1 COMMENT '1整单退款(旧流程) 2票级退款(票务编排)' AFTER order_number;
ALTER TABLE ticket_pay_0.d_refund_bill_0 DROP INDEX uk_order_number, ADD KEY idx_order_number (order_number);
ALTER TABLE ticket_pay_0.d_refund_bill_1 DROP INDEX uk_order_number, ADD KEY idx_order_number (order_number);
ALTER TABLE ticket_pay_1.d_refund_bill_0 DROP INDEX uk_order_number, ADD KEY idx_order_number (order_number);
ALTER TABLE ticket_pay_1.d_refund_bill_1 DROP INDEX uk_order_number, ADD KEY idx_order_number (order_number);
ALTER TABLE ticket_pay_0.d_mock_refund_0 DROP PRIMARY KEY, ADD PRIMARY KEY (refund_number), ADD KEY idx_order_number (order_number);
ALTER TABLE ticket_pay_0.d_mock_refund_1 DROP PRIMARY KEY, ADD PRIMARY KEY (refund_number), ADD KEY idx_order_number (order_number);
ALTER TABLE ticket_pay_1.d_mock_refund_0 DROP PRIMARY KEY, ADD PRIMARY KEY (refund_number), ADD KEY idx_order_number (order_number);
ALTER TABLE ticket_pay_1.d_mock_refund_1 DROP PRIMARY KEY, ADD PRIMARY KEY (refund_number), ADD KEY idx_order_number (order_number);
