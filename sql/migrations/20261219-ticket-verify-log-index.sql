-- 已有部署升级脚本：核销记录按票码筛选并按创建时间排序的覆盖索引（2026-12-19）
USE `ticket_ticket`;
ALTER TABLE d_ticket_verify_log ADD KEY idx_ticket_code_time (ticket_code, create_time);
