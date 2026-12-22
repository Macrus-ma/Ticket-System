SET NAMES utf8mb4;

-- ============================================================
-- Ticket-System 运维库（ticket-admin-service）：网关限流规则
-- 1. 规则真相在 MySQL，管理端 CRUD 写库后由 admin-service 全量重建 Redis；
-- 2. 网关只读 Redis（Hash + 版本号）做热加载，不依赖本服务可用性；
-- 3. 种子数据与网关 application.yml 的静态规则保持一致，切换到动态规则后限流行为不变。
-- ============================================================
CREATE DATABASE IF NOT EXISTS `ticket_admin` DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;
USE `ticket_admin`;

DROP TABLE IF EXISTS `d_rate_limit_rule`;
CREATE TABLE `d_rate_limit_rule` (
  `id`             BIGINT        NOT NULL COMMENT '雪花ID',
  `name`           VARCHAR(64)   NOT NULL COMMENT '规则名，Redis Hash 的 field，全局唯一',
  `paths`          VARCHAR(1000) NOT NULL COMMENT 'Ant 路径，多个用换行（或逗号）分隔，如 /api/user/auth/**',
  `dimension`      VARCHAR(10)   NOT NULL COMMENT '限流维度：USER（登录用户）/ IP / AUTO（登录按用户、匿名按 IP）',
  `limit_count`    INT           NOT NULL COMMENT '窗口内允许的请求数（LIMIT 是 SQL 关键字，列名加 _count）',
  `window_seconds` INT           NOT NULL COMMENT '窗口长度（秒）',
  `priority`       INT           NOT NULL DEFAULT 100 COMMENT '匹配优先级，数字越小越先匹配',
  `enabled`        TINYINT       NOT NULL DEFAULT 1 COMMENT '1启用 0停用，仅启用规则写入 Redis',
  `create_time`    DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `update_time`    DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  `deleted`        TINYINT       NOT NULL DEFAULT 0,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_name` (`name`),
  KEY `idx_enabled_priority` (`enabled`, `priority`)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '网关限流规则';

-- 种子数据对应网关 application.yml 中未覆盖环境变量时的静态默认规则。
-- priority 保持网关声明顺序，订单状态查询必须先于通用订单规则匹配。
-- 注意 paths 里的 \n 会被 MySQL 解析成换行，与自定义服务仓储层的换行分隔约定一致。
INSERT INTO `d_rate_limit_rule`
(`id`, `name`, `paths`, `dimension`, `limit_count`, `window_seconds`, `priority`, `enabled`) VALUES
(1, 'auth',
 '/api/user/auth/login\n/api/user/auth/browser-login\n/api/user/auth/register\n/api/user/auth/captcha',
 'IP', 10, 60, 10, 1),
(2, 'admin',
 '/api/admin/monitor/**\n/api/*/admin/**',
 'USER', 30, 60, 20, 1),
(5, 'order-status',
 '/api/order/orders/*/status',
 'USER', 120, 60, 25, 1),
(3, 'order',
 '/api/order/**',
 'USER', 60, 60, 30, 1),
(6, 'pay',
 '/api/pay/**',
 'AUTO', 120, 60, 35, 1),
(4, 'program-read',
 '/api/program/**',
 'AUTO', 1200, 60, 40, 1);

-- 业务账号授权（账号由 MySQL 官方镜像按 MYSQL_USER/MYSQL_PASSWORD 创建，默认 ticket）。
-- 授权放在本文件里而不是 07_grants.sql：07_grants.sql 先于本文件执行，新增库的授权跟建库脚本放一起更不容易漏。
GRANT ALL PRIVILEGES ON `ticket_admin`.* TO 'ticket'@'%';
FLUSH PRIVILEGES;
