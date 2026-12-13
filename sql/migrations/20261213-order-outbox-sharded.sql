-- 已有库执行一次。应用发布前完成，历史行按未认领处理。
ALTER TABLE ticket_order_0.d_order_event_0 ADD COLUMN claim_token CHAR(36) NULL COMMENT '当前投递认领凭证';
ALTER TABLE ticket_order_0.d_order_event_1 ADD COLUMN claim_token CHAR(36) NULL COMMENT '当前投递认领凭证';
ALTER TABLE ticket_order_0.d_order_event_2 ADD COLUMN claim_token CHAR(36) NULL COMMENT '当前投递认领凭证';
ALTER TABLE ticket_order_0.d_order_event_3 ADD COLUMN claim_token CHAR(36) NULL COMMENT '当前投递认领凭证';
ALTER TABLE ticket_order_1.d_order_event_0 ADD COLUMN claim_token CHAR(36) NULL COMMENT '当前投递认领凭证';
ALTER TABLE ticket_order_1.d_order_event_1 ADD COLUMN claim_token CHAR(36) NULL COMMENT '当前投递认领凭证';
ALTER TABLE ticket_order_1.d_order_event_2 ADD COLUMN claim_token CHAR(36) NULL COMMENT '当前投递认领凭证';
ALTER TABLE ticket_order_1.d_order_event_3 ADD COLUMN claim_token CHAR(36) NULL COMMENT '当前投递认领凭证';
