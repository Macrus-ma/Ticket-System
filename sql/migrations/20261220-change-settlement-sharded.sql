-- 已有分片库升级：改签补差价/退差价（支付单业务类型、退款聚合拆分、订单净实付与改签申请结算字段）。脚本仅执行一次，ALTER TABLE 非幂等。
-- 支付分片库：d_pay_bill 业务类型/业务单号
ALTER TABLE ticket_pay_0.d_pay_bill_0 ADD COLUMN biz_type VARCHAR(20) NOT NULL DEFAULT 'ORDER' COMMENT '业务类型：ORDER订单支付 CHANGE_DIFF改签差价' AFTER order_number;
ALTER TABLE ticket_pay_0.d_pay_bill_0 ADD COLUMN biz_no VARCHAR(64) NOT NULL DEFAULT '' COMMENT '业务单号：订单号/改签单号' AFTER biz_type;
ALTER TABLE ticket_pay_0.d_pay_bill_0 ADD KEY idx_order_biz (order_number, biz_type);
ALTER TABLE ticket_pay_0.d_pay_bill_1 ADD COLUMN biz_type VARCHAR(20) NOT NULL DEFAULT 'ORDER' COMMENT '业务类型：ORDER订单支付 CHANGE_DIFF改签差价' AFTER order_number;
ALTER TABLE ticket_pay_0.d_pay_bill_1 ADD COLUMN biz_no VARCHAR(64) NOT NULL DEFAULT '' COMMENT '业务单号：订单号/改签单号' AFTER biz_type;
ALTER TABLE ticket_pay_0.d_pay_bill_1 ADD KEY idx_order_biz (order_number, biz_type);
ALTER TABLE ticket_pay_1.d_pay_bill_0 ADD COLUMN biz_type VARCHAR(20) NOT NULL DEFAULT 'ORDER' COMMENT '业务类型：ORDER订单支付 CHANGE_DIFF改签差价' AFTER order_number;
ALTER TABLE ticket_pay_1.d_pay_bill_0 ADD COLUMN biz_no VARCHAR(64) NOT NULL DEFAULT '' COMMENT '业务单号：订单号/改签单号' AFTER biz_type;
ALTER TABLE ticket_pay_1.d_pay_bill_0 ADD KEY idx_order_biz (order_number, biz_type);
ALTER TABLE ticket_pay_1.d_pay_bill_1 ADD COLUMN biz_type VARCHAR(20) NOT NULL DEFAULT 'ORDER' COMMENT '业务类型：ORDER订单支付 CHANGE_DIFF改签差价' AFTER order_number;
ALTER TABLE ticket_pay_1.d_pay_bill_1 ADD COLUMN biz_no VARCHAR(64) NOT NULL DEFAULT '' COMMENT '业务单号：订单号/改签单号' AFTER biz_type;
ALTER TABLE ticket_pay_1.d_pay_bill_1 ADD KEY idx_order_biz (order_number, biz_type);

-- 支付分片库：d_refund_bill 业务类型/父请求/聚合标记/失败原因
ALTER TABLE ticket_pay_0.d_refund_bill_0 MODIFY COLUMN pay_bill_id BIGINT NULL DEFAULT NULL COMMENT '绑定的支付单ID（聚合父请求为空）';
ALTER TABLE ticket_pay_0.d_refund_bill_0 ADD COLUMN biz_type VARCHAR(20) NOT NULL DEFAULT '' COMMENT '业务类型：TICKET_REFUND/CHANGE_REFUND/LATE_PAYMENT/ORDER_REFUND' AFTER order_number;
ALTER TABLE ticket_pay_0.d_refund_bill_0 ADD COLUMN biz_no VARCHAR(64) NOT NULL DEFAULT '' COMMENT '业务单号' AFTER biz_type;
ALTER TABLE ticket_pay_0.d_refund_bill_0 ADD COLUMN parent_refund_request_no VARCHAR(64) NULL DEFAULT NULL COMMENT '聚合父退款请求号（子单指向父单）' AFTER biz_no;
ALTER TABLE ticket_pay_0.d_refund_bill_0 ADD COLUMN aggregate_flag TINYINT NOT NULL DEFAULT 0 COMMENT '1聚合父请求汇总行，不参与渠道处理' AFTER parent_refund_request_no;
ALTER TABLE ticket_pay_0.d_refund_bill_0 ADD COLUMN channel VARCHAR(20) NOT NULL DEFAULT '' COMMENT '退款支付单渠道' AFTER aggregate_flag;
ALTER TABLE ticket_pay_0.d_refund_bill_0 ADD COLUMN fail_reason VARCHAR(255) NOT NULL DEFAULT '' AFTER reason;
ALTER TABLE ticket_pay_0.d_refund_bill_0 ADD KEY idx_parent_refund (parent_refund_request_no);
ALTER TABLE ticket_pay_0.d_refund_bill_0 ADD KEY idx_order_active (order_number, status, aggregate_flag);
ALTER TABLE ticket_pay_0.d_refund_bill_1 MODIFY COLUMN pay_bill_id BIGINT NULL DEFAULT NULL COMMENT '绑定的支付单ID（聚合父请求为空）';
ALTER TABLE ticket_pay_0.d_refund_bill_1 ADD COLUMN biz_type VARCHAR(20) NOT NULL DEFAULT '' COMMENT '业务类型：TICKET_REFUND/CHANGE_REFUND/LATE_PAYMENT/ORDER_REFUND' AFTER order_number;
ALTER TABLE ticket_pay_0.d_refund_bill_1 ADD COLUMN biz_no VARCHAR(64) NOT NULL DEFAULT '' COMMENT '业务单号' AFTER biz_type;
ALTER TABLE ticket_pay_0.d_refund_bill_1 ADD COLUMN parent_refund_request_no VARCHAR(64) NULL DEFAULT NULL COMMENT '聚合父退款请求号（子单指向父单）' AFTER biz_no;
ALTER TABLE ticket_pay_0.d_refund_bill_1 ADD COLUMN aggregate_flag TINYINT NOT NULL DEFAULT 0 COMMENT '1聚合父请求汇总行，不参与渠道处理' AFTER parent_refund_request_no;
ALTER TABLE ticket_pay_0.d_refund_bill_1 ADD COLUMN channel VARCHAR(20) NOT NULL DEFAULT '' COMMENT '退款支付单渠道' AFTER aggregate_flag;
ALTER TABLE ticket_pay_0.d_refund_bill_1 ADD COLUMN fail_reason VARCHAR(255) NOT NULL DEFAULT '' AFTER reason;
ALTER TABLE ticket_pay_0.d_refund_bill_1 ADD KEY idx_parent_refund (parent_refund_request_no);
ALTER TABLE ticket_pay_0.d_refund_bill_1 ADD KEY idx_order_active (order_number, status, aggregate_flag);
ALTER TABLE ticket_pay_1.d_refund_bill_0 MODIFY COLUMN pay_bill_id BIGINT NULL DEFAULT NULL COMMENT '绑定的支付单ID（聚合父请求为空）';
ALTER TABLE ticket_pay_1.d_refund_bill_0 ADD COLUMN biz_type VARCHAR(20) NOT NULL DEFAULT '' COMMENT '业务类型：TICKET_REFUND/CHANGE_REFUND/LATE_PAYMENT/ORDER_REFUND' AFTER order_number;
ALTER TABLE ticket_pay_1.d_refund_bill_0 ADD COLUMN biz_no VARCHAR(64) NOT NULL DEFAULT '' COMMENT '业务单号' AFTER biz_type;
ALTER TABLE ticket_pay_1.d_refund_bill_0 ADD COLUMN parent_refund_request_no VARCHAR(64) NULL DEFAULT NULL COMMENT '聚合父退款请求号（子单指向父单）' AFTER biz_no;
ALTER TABLE ticket_pay_1.d_refund_bill_0 ADD COLUMN aggregate_flag TINYINT NOT NULL DEFAULT 0 COMMENT '1聚合父请求汇总行，不参与渠道处理' AFTER parent_refund_request_no;
ALTER TABLE ticket_pay_1.d_refund_bill_0 ADD COLUMN channel VARCHAR(20) NOT NULL DEFAULT '' COMMENT '退款支付单渠道' AFTER aggregate_flag;
ALTER TABLE ticket_pay_1.d_refund_bill_0 ADD COLUMN fail_reason VARCHAR(255) NOT NULL DEFAULT '' AFTER reason;
ALTER TABLE ticket_pay_1.d_refund_bill_0 ADD KEY idx_parent_refund (parent_refund_request_no);
ALTER TABLE ticket_pay_1.d_refund_bill_0 ADD KEY idx_order_active (order_number, status, aggregate_flag);
ALTER TABLE ticket_pay_1.d_refund_bill_1 MODIFY COLUMN pay_bill_id BIGINT NULL DEFAULT NULL COMMENT '绑定的支付单ID（聚合父请求为空）';
ALTER TABLE ticket_pay_1.d_refund_bill_1 ADD COLUMN biz_type VARCHAR(20) NOT NULL DEFAULT '' COMMENT '业务类型：TICKET_REFUND/CHANGE_REFUND/LATE_PAYMENT/ORDER_REFUND' AFTER order_number;
ALTER TABLE ticket_pay_1.d_refund_bill_1 ADD COLUMN biz_no VARCHAR(64) NOT NULL DEFAULT '' COMMENT '业务单号' AFTER biz_type;
ALTER TABLE ticket_pay_1.d_refund_bill_1 ADD COLUMN parent_refund_request_no VARCHAR(64) NULL DEFAULT NULL COMMENT '聚合父退款请求号（子单指向父单）' AFTER biz_no;
ALTER TABLE ticket_pay_1.d_refund_bill_1 ADD COLUMN aggregate_flag TINYINT NOT NULL DEFAULT 0 COMMENT '1聚合父请求汇总行，不参与渠道处理' AFTER parent_refund_request_no;
ALTER TABLE ticket_pay_1.d_refund_bill_1 ADD COLUMN channel VARCHAR(20) NOT NULL DEFAULT '' COMMENT '退款支付单渠道' AFTER aggregate_flag;
ALTER TABLE ticket_pay_1.d_refund_bill_1 ADD COLUMN fail_reason VARCHAR(255) NOT NULL DEFAULT '' AFTER reason;
ALTER TABLE ticket_pay_1.d_refund_bill_1 ADD KEY idx_parent_refund (parent_refund_request_no);
ALTER TABLE ticket_pay_1.d_refund_bill_1 ADD KEY idx_order_active (order_number, status, aggregate_flag);

-- 订单分片库：d_order 改签补款/退差累计字段
ALTER TABLE ticket_order_0.d_order_0 ADD COLUMN change_supplement_amount DECIMAL(10,2) NOT NULL DEFAULT 0 COMMENT '改签补款累计成功金额' AFTER refunded_ticket_count;
ALTER TABLE ticket_order_0.d_order_0 ADD COLUMN change_refund_amount DECIMAL(10,2) NOT NULL DEFAULT 0 COMMENT '改签退差累计成功金额' AFTER change_supplement_amount;
ALTER TABLE ticket_order_0.d_order_1 ADD COLUMN change_supplement_amount DECIMAL(10,2) NOT NULL DEFAULT 0 AFTER refunded_ticket_count;
ALTER TABLE ticket_order_0.d_order_1 ADD COLUMN change_refund_amount DECIMAL(10,2) NOT NULL DEFAULT 0 AFTER change_supplement_amount;
ALTER TABLE ticket_order_0.d_order_2 ADD COLUMN change_supplement_amount DECIMAL(10,2) NOT NULL DEFAULT 0 AFTER refunded_ticket_count;
ALTER TABLE ticket_order_0.d_order_2 ADD COLUMN change_refund_amount DECIMAL(10,2) NOT NULL DEFAULT 0 AFTER change_supplement_amount;
ALTER TABLE ticket_order_0.d_order_3 ADD COLUMN change_supplement_amount DECIMAL(10,2) NOT NULL DEFAULT 0 AFTER refunded_ticket_count;
ALTER TABLE ticket_order_0.d_order_3 ADD COLUMN change_refund_amount DECIMAL(10,2) NOT NULL DEFAULT 0 AFTER change_supplement_amount;
ALTER TABLE ticket_order_1.d_order_0 ADD COLUMN change_supplement_amount DECIMAL(10,2) NOT NULL DEFAULT 0 AFTER refunded_ticket_count;
ALTER TABLE ticket_order_1.d_order_0 ADD COLUMN change_refund_amount DECIMAL(10,2) NOT NULL DEFAULT 0 AFTER change_supplement_amount;
ALTER TABLE ticket_order_1.d_order_1 ADD COLUMN change_supplement_amount DECIMAL(10,2) NOT NULL DEFAULT 0 AFTER refunded_ticket_count;
ALTER TABLE ticket_order_1.d_order_1 ADD COLUMN change_refund_amount DECIMAL(10,2) NOT NULL DEFAULT 0 AFTER change_supplement_amount;
ALTER TABLE ticket_order_1.d_order_2 ADD COLUMN change_supplement_amount DECIMAL(10,2) NOT NULL DEFAULT 0 AFTER refunded_ticket_count;
ALTER TABLE ticket_order_1.d_order_2 ADD COLUMN change_refund_amount DECIMAL(10,2) NOT NULL DEFAULT 0 AFTER change_supplement_amount;
ALTER TABLE ticket_order_1.d_order_3 ADD COLUMN change_supplement_amount DECIMAL(10,2) NOT NULL DEFAULT 0 AFTER refunded_ticket_count;
ALTER TABLE ticket_order_1.d_order_3 ADD COLUMN change_refund_amount DECIMAL(10,2) NOT NULL DEFAULT 0 AFTER change_supplement_amount;

-- 订单分片库：d_order_refund_ledger 台账类型
ALTER TABLE ticket_order_0.d_order_refund_ledger_0 ADD COLUMN ledger_type VARCHAR(32) NOT NULL DEFAULT 'TICKET_REFUND' COMMENT '台账类型：TICKET_REFUND/CHANGE_SUPPLEMENT/CHANGE_REFUND' AFTER ticket_refund_no;
ALTER TABLE ticket_order_0.d_order_refund_ledger_1 ADD COLUMN ledger_type VARCHAR(32) NOT NULL DEFAULT 'TICKET_REFUND' AFTER ticket_refund_no;
ALTER TABLE ticket_order_0.d_order_refund_ledger_2 ADD COLUMN ledger_type VARCHAR(32) NOT NULL DEFAULT 'TICKET_REFUND' AFTER ticket_refund_no;
ALTER TABLE ticket_order_0.d_order_refund_ledger_3 ADD COLUMN ledger_type VARCHAR(32) NOT NULL DEFAULT 'TICKET_REFUND' AFTER ticket_refund_no;
ALTER TABLE ticket_order_1.d_order_refund_ledger_0 ADD COLUMN ledger_type VARCHAR(32) NOT NULL DEFAULT 'TICKET_REFUND' AFTER ticket_refund_no;
ALTER TABLE ticket_order_1.d_order_refund_ledger_1 ADD COLUMN ledger_type VARCHAR(32) NOT NULL DEFAULT 'TICKET_REFUND' AFTER ticket_refund_no;
ALTER TABLE ticket_order_1.d_order_refund_ledger_2 ADD COLUMN ledger_type VARCHAR(32) NOT NULL DEFAULT 'TICKET_REFUND' AFTER ticket_refund_no;
ALTER TABLE ticket_order_1.d_order_refund_ledger_3 ADD COLUMN ledger_type VARCHAR(32) NOT NULL DEFAULT 'TICKET_REFUND' AFTER ticket_refund_no;

-- 票务单表（ds_0）：d_ticket_change 结算字段
ALTER TABLE ticket_order_0.d_ticket_change ADD COLUMN from_price DECIMAL(10,2) NOT NULL DEFAULT 0 COMMENT '改签前票面价' AFTER to_seat_info;
ALTER TABLE ticket_order_0.d_ticket_change ADD COLUMN to_price DECIMAL(10,2) NOT NULL DEFAULT 0 COMMENT '目标票面价' AFTER from_price;
ALTER TABLE ticket_order_0.d_ticket_change ADD COLUMN price_diff DECIMAL(10,2) NOT NULL DEFAULT 0 COMMENT '票价差=目标价-当前价' AFTER to_price;
ALTER TABLE ticket_order_0.d_ticket_change ADD COLUMN pay_channel VARCHAR(20) NOT NULL DEFAULT '' COMMENT '改签补款支付渠道' AFTER price_diff;
ALTER TABLE ticket_order_0.d_ticket_change ADD COLUMN pay_bill_no VARCHAR(64) NULL DEFAULT NULL COMMENT '改签差价支付单业务号' AFTER pay_channel;
ALTER TABLE ticket_order_0.d_ticket_change ADD COLUMN pay_expire_at DATETIME NULL DEFAULT NULL COMMENT '补款截止时间' AFTER pay_bill_no;
ALTER TABLE ticket_order_0.d_ticket_change ADD COLUMN paid_time DATETIME NULL DEFAULT NULL COMMENT '补款确认时间' AFTER pay_expire_at;
ALTER TABLE ticket_order_0.d_ticket_change ADD COLUMN refund_request_no VARCHAR(64) NULL DEFAULT NULL COMMENT '改签退差或迟到支付退款请求号' AFTER paid_time;
ALTER TABLE ticket_order_0.d_ticket_change ADD COLUMN refund_purpose VARCHAR(20) NOT NULL DEFAULT '' COMMENT '退款用途' AFTER refund_request_no;
ALTER TABLE ticket_order_0.d_ticket_change ADD COLUMN refund_status TINYINT NOT NULL DEFAULT 0 COMMENT '0未发起 1处理中 2成功 3失败' AFTER refund_purpose;
ALTER TABLE ticket_order_0.d_ticket_change ADD COLUMN refund_fail_reason VARCHAR(255) NOT NULL DEFAULT '' AFTER refund_status;
ALTER TABLE ticket_order_0.d_ticket_change MODIFY COLUMN status TINYINT NOT NULL DEFAULT 1 COMMENT '1处理中 2成功 3失败/已取消 4待补款';
ALTER TABLE ticket_order_0.d_ticket_change ADD KEY idx_refund_due (refund_status, next_attempt_at);
