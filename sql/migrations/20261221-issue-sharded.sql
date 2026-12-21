-- 停写并停止交易任务后执行，逐表检查上次执行结果，跳过已完成的表。
ALTER TABLE ticket_order_0.d_order_0
    ADD COLUMN issue_next_attempt_at DATETIME(3) NULL COMMENT '待出票或认领租约到期时间',
    ADD INDEX idx_issue_due (status, issue_next_attempt_at, order_number),
    ADD INDEX idx_paid_scan (status, pay_time, order_number);
ALTER TABLE ticket_order_0.d_order_1
    ADD COLUMN issue_next_attempt_at DATETIME(3) NULL COMMENT '待出票或认领租约到期时间',
    ADD INDEX idx_issue_due (status, issue_next_attempt_at, order_number),
    ADD INDEX idx_paid_scan (status, pay_time, order_number);
ALTER TABLE ticket_order_0.d_order_2
    ADD COLUMN issue_next_attempt_at DATETIME(3) NULL COMMENT '待出票或认领租约到期时间',
    ADD INDEX idx_issue_due (status, issue_next_attempt_at, order_number),
    ADD INDEX idx_paid_scan (status, pay_time, order_number);
ALTER TABLE ticket_order_0.d_order_3
    ADD COLUMN issue_next_attempt_at DATETIME(3) NULL COMMENT '待出票或认领租约到期时间',
    ADD INDEX idx_issue_due (status, issue_next_attempt_at, order_number),
    ADD INDEX idx_paid_scan (status, pay_time, order_number);
ALTER TABLE ticket_order_1.d_order_0
    ADD COLUMN issue_next_attempt_at DATETIME(3) NULL COMMENT '待出票或认领租约到期时间',
    ADD INDEX idx_issue_due (status, issue_next_attempt_at, order_number),
    ADD INDEX idx_paid_scan (status, pay_time, order_number);
ALTER TABLE ticket_order_1.d_order_1
    ADD COLUMN issue_next_attempt_at DATETIME(3) NULL COMMENT '待出票或认领租约到期时间',
    ADD INDEX idx_issue_due (status, issue_next_attempt_at, order_number),
    ADD INDEX idx_paid_scan (status, pay_time, order_number);
ALTER TABLE ticket_order_1.d_order_2
    ADD COLUMN issue_next_attempt_at DATETIME(3) NULL COMMENT '待出票或认领租约到期时间',
    ADD INDEX idx_issue_due (status, issue_next_attempt_at, order_number),
    ADD INDEX idx_paid_scan (status, pay_time, order_number);
ALTER TABLE ticket_order_1.d_order_3
    ADD COLUMN issue_next_attempt_at DATETIME(3) NULL COMMENT '待出票或认领租约到期时间',
    ADD INDEX idx_issue_due (status, issue_next_attempt_at, order_number),
    ADD INDEX idx_paid_scan (status, pay_time, order_number);
