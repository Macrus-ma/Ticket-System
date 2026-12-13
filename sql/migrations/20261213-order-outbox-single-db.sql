-- 已有库执行一次。应用发布前完成，历史行按未认领处理。
ALTER TABLE ticket_order.d_order_event ADD COLUMN claim_token CHAR(36) NULL COMMENT '当前投递认领凭证';
