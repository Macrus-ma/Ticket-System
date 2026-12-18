-- 已有部署升级脚本：票夹列表按用户和时间排序的索引（2026-12-19）
USE `ticket_ticket`;
ALTER TABLE d_ticket ADD KEY idx_user_show_time (user_id, show_time);
