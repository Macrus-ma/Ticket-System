-- 停止写入和交易任务。全部分片通过检查后才能回退，使用遇错即停的客户端。
USE ticket_order;
CREATE TEMPORARY TABLE issue_rollback_check (clear_to_rollback BIGINT NOT NULL CHECK (clear_to_rollback = 0));
INSERT INTO issue_rollback_check SELECT COUNT(*) FROM ticket_order.d_order WHERE issue_next_attempt_at IS NOT NULL;
INSERT INTO issue_rollback_check SELECT COUNT(*) FROM ticket_order.d_order_request WHERE state IN ('ADMITTING','CHALLENGED');
DROP TEMPORARY TABLE issue_rollback_check;
ALTER TABLE ticket_order.d_order
    DROP INDEX idx_issue_due, DROP INDEX idx_paid_scan, DROP COLUMN issue_next_attempt_at;
