SET NAMES utf8mb4;

-- ============================================================
-- 统一给业务账号授权（账号由 MySQL 官方镜像根据 MYSQL_USER/MYSQL_PASSWORD 创建）
-- 默认业务账号：ticket
-- 若修改了 docker/.env 中的 MYSQL_USER，请同步修改本文件
-- ============================================================
GRANT ALL PRIVILEGES ON `ticket_user`.* TO 'ticket'@'%';
GRANT ALL PRIVILEGES ON `ticket_program`.* TO 'ticket'@'%';
-- 单库模式（--spring.profiles.active=single-db）使用
GRANT ALL PRIVILEGES ON `ticket_order`.* TO 'ticket'@'%';
GRANT ALL PRIVILEGES ON `ticket_pay`.* TO 'ticket'@'%';
-- 分片模式使用：订单 2 库、支付 2 库
GRANT ALL PRIVILEGES ON `ticket_order_0`.* TO 'ticket'@'%';
GRANT ALL PRIVILEGES ON `ticket_order_1`.* TO 'ticket'@'%';
GRANT ALL PRIVILEGES ON `ticket_pay_0`.* TO 'ticket'@'%';
GRANT ALL PRIVILEGES ON `ticket_pay_1`.* TO 'ticket'@'%';
GRANT ALL PRIVILEGES ON `ticket_agent`.* TO 'ticket'@'%';
GRANT ALL PRIVILEGES ON `ticket_admin`.* TO 'ticket'@'%';
GRANT ALL PRIVILEGES ON `ticket_notification`.* TO 'ticket'@'%';
FLUSH PRIVILEGES;
