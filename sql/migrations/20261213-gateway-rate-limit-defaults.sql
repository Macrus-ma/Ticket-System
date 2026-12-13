-- 已有定制化库按需执行。仅更新仍与旧种子完全一致的启用规则。
-- 补齐缺失的订单状态与支付规则前，请核对已有自定义规则的优先级。
-- 执行成功后重启定制化服务，将新默认规则发布到 Redis。
USE `ticket_customize`;

START TRANSACTION;

UPDATE `d_rate_limit_rule`
SET paths = '/api/user/auth/login\n/api/user/auth/browser-login\n/api/user/auth/register\n/api/user/auth/captcha'
WHERE id = 1 AND name = 'auth' AND paths = '/api/user/auth/login\n/api/user/auth/register\n/api/user/auth/captcha'
  AND dimension = 'IP' AND limit_count = 10 AND window_seconds = 60 AND priority = 10 AND enabled = 1 AND deleted = 0;

UPDATE `d_rate_limit_rule`
SET paths = '/api/admin/monitor/**\n/api/*/admin/**'
WHERE id = 2 AND name = 'admin' AND paths = '/api/*/admin/**'
  AND dimension = 'USER' AND limit_count = 30 AND window_seconds = 60 AND priority = 20 AND enabled = 1 AND deleted = 0;

UPDATE `d_rate_limit_rule`
SET dimension = 'AUTO', limit_count = 1200
WHERE id = 4 AND name = 'program-read' AND paths = '/api/program/**'
  AND dimension = 'IP' AND limit_count = 300 AND window_seconds = 60 AND priority = 40 AND enabled = 1 AND deleted = 0;

INSERT INTO `d_rate_limit_rule` (id, name, paths, dimension, limit_count, window_seconds, priority, enabled)
SELECT 5, 'order-status', '/api/order/orders/*/status', 'USER', 120, 60, 25, 1
FROM DUAL WHERE NOT EXISTS (SELECT 1 FROM `d_rate_limit_rule` WHERE id = 5 OR name = 'order-status');

INSERT INTO `d_rate_limit_rule` (id, name, paths, dimension, limit_count, window_seconds, priority, enabled)
SELECT 6, 'pay', '/api/pay/**', 'AUTO', 120, 60, 35, 1
FROM DUAL WHERE NOT EXISTS (SELECT 1 FROM `d_rate_limit_rule` WHERE id = 6 OR name = 'pay');

COMMIT;
