-- ============================================================
-- 已有部署升级脚本：新增票务库与票务闭环基础表（2026-12-18）
-- 与 sql/08_ticket_ticket.sql 保持一致，可重复执行；执行前请确认业务账号 ticket 已存在。
-- 执行方式示例：mysql -uroot -p < sql/migrations/20261218-ticket-service.sql
-- ============================================================
CREATE DATABASE IF NOT EXISTS `ticket_ticket` DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;
USE `ticket_ticket`;

CREATE TABLE IF NOT EXISTS `d_ticket` (
  `id`             BIGINT        NOT NULL COMMENT '雪花ID',
  `ticket_code`    VARCHAR(32)   NOT NULL COMMENT '随机票码（16位 Crockford Base32，不含个人信息）',
  `order_number`   VARCHAR(64)   NOT NULL COMMENT '所属订单号',
  `ticket_user_id` BIGINT        NOT NULL COMMENT '订单内购票人ID（出票幂等键的一部分）',
  `user_id`        BIGINT        NOT NULL COMMENT '下单账号ID',
  `program_id`     BIGINT        NOT NULL COMMENT '节目ID',
  `show_time_id`   BIGINT        NOT NULL COMMENT '当前有效场次ID（改签后更新）',
  `category_id`    BIGINT        NOT NULL COMMENT '当前有效票档ID',
  `category_name`  VARCHAR(50)   NOT NULL DEFAULT '' COMMENT '票档名称快照',
  `program_title`  VARCHAR(200)  NOT NULL DEFAULT '' COMMENT '节目名称快照',
  `venue_name`     VARCHAR(100)  NOT NULL DEFAULT '' COMMENT '场馆快照',
  `show_time`      DATETIME      NOT NULL COMMENT '当前场次开演时间（改签后更新）',
  `seat_no`        VARCHAR(32)   NULL DEFAULT NULL COMMENT '当前座位号（无座票为 NULL）',
  `seat_info`      VARCHAR(100)  NOT NULL DEFAULT '' COMMENT '当前座位展示信息',
  `price`          DECIMAL(10,2) NOT NULL COMMENT '单张票价（退款与改签同价校验基准）',
  `holder_name`    VARCHAR(50)   NOT NULL DEFAULT '' COMMENT '观演人姓名',
  `id_type`        TINYINT       NOT NULL DEFAULT 1 COMMENT '证件类型：1身份证 2护照 3港澳通行证',
  `id_last4`       VARCHAR(4)    NOT NULL DEFAULT '' COMMENT '证件号后4位（核销实名比对）',
  `id_hash`        VARCHAR(64)   NULL DEFAULT NULL COMMENT '证件号 HMAC-SHA256，历史回填票可为空',
  `status`         TINYINT       NOT NULL DEFAULT 1 COMMENT '1可入场 2已核销 3退款中 4已退款',
  `change_count`   TINYINT       NOT NULL DEFAULT 0 COMMENT '已改签次数（每张票最多1次）',
  `issued_at`      DATETIME      NOT NULL COMMENT '出票时间',
  `used_at`        DATETIME      NULL DEFAULT NULL COMMENT '最近一次核销时间（撤销后清空）',
  `refunded_at`    DATETIME      NULL DEFAULT NULL COMMENT '退款成功时间',
  `version`        INT           NOT NULL DEFAULT 0 COMMENT '乐观锁版本',
  `create_time`    DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `update_time`    DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  `deleted`        TINYINT       NOT NULL DEFAULT 0,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_ticket_code` (`ticket_code`),
  UNIQUE KEY `uk_order_ticket_user` (`order_number`, `ticket_user_id`),
  KEY `idx_user_status_show` (`user_id`, `status`, `show_time`),
  KEY `idx_order_number` (`order_number`),
  KEY `idx_show_status` (`show_time_id`, `status`)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '电子票';

CREATE TABLE IF NOT EXISTS `d_ticket_quota_holder` (
  `id`             BIGINT       NOT NULL,
  `order_number`   VARCHAR(64)  NOT NULL,
  `ticket_user_id` BIGINT       NOT NULL,
  `user_id`        BIGINT       NOT NULL,
  `program_id`     BIGINT       NOT NULL,
  `show_time_id`   BIGINT       NOT NULL,
  `holder_name`    VARCHAR(50)  NOT NULL DEFAULT '',
  `id_type`        TINYINT      NOT NULL DEFAULT 1,
  `id_last4`       VARCHAR(4)   NOT NULL DEFAULT '',
  `id_hash`        VARCHAR(64)  NOT NULL,
  `state`          TINYINT      NOT NULL DEFAULT 1 COMMENT '1预占 2已确认 3已释放',
  `expire_at`      DATETIME     NULL DEFAULT NULL,
  `version`        INT          NOT NULL DEFAULT 0,
  `create_time`    DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `update_time`    DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  `deleted`        TINYINT      NOT NULL DEFAULT 0,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_order_ticket_user` (`order_number`, `ticket_user_id`),
  KEY `idx_state_expire` (`state`, `expire_at`),
  KEY `idx_show_user` (`show_time_id`, `user_id`, `state`),
  KEY `idx_show_id_hash` (`show_time_id`, `id_hash`, `state`)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '实名限购额度占用';

CREATE TABLE IF NOT EXISTS `d_ticket_quota_account` (
  `show_time_id` BIGINT   NOT NULL,
  `user_id`      BIGINT   NOT NULL,
  `used_count`   INT      NOT NULL DEFAULT 0,
  `version`      INT      NOT NULL DEFAULT 0,
  `create_time`  DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `update_time`  DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`show_time_id`, `user_id`)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '场次+账号额度计数';

CREATE TABLE IF NOT EXISTS `d_ticket_quota_identity` (
  `show_time_id` BIGINT      NOT NULL,
  `id_hash`      VARCHAR(64) NOT NULL,
  `used_count`   INT         NOT NULL DEFAULT 0,
  `version`      INT         NOT NULL DEFAULT 0,
  `create_time`  DATETIME    NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `update_time`  DATETIME    NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`show_time_id`, `id_hash`)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '场次+证件额度计数';

CREATE TABLE IF NOT EXISTS `d_ticket_purchase_rule` (
  `program_id`           BIGINT   NOT NULL,
  `max_per_account`      INT      NULL DEFAULT NULL,
  `max_per_id`           INT      NULL DEFAULT NULL,
  `verify_early_minutes` INT      NULL DEFAULT NULL,
  `verify_late_minutes`  INT      NULL DEFAULT NULL,
  `create_time`          DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `update_time`          DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`program_id`)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '节目级购票与核销规则';

CREATE TABLE IF NOT EXISTS `d_risk_rule` (
  `id`          BIGINT       NOT NULL,
  `rule_code`   VARCHAR(64)  NOT NULL,
  `rule_name`   VARCHAR(100) NOT NULL,
  `rule_type`   VARCHAR(32)  NOT NULL,
  `params_json` TEXT         NOT NULL,
  `action`      VARCHAR(16)  NOT NULL,
  `priority`    INT          NOT NULL DEFAULT 100,
  `enabled`     TINYINT      NOT NULL DEFAULT 1,
  `description` VARCHAR(255) NOT NULL DEFAULT '',
  `create_time` DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `update_time` DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  `deleted`     TINYINT      NOT NULL DEFAULT 0,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_rule_code` (`rule_code`),
  KEY `idx_enabled_priority` (`enabled`, `priority`)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '风控规则';

CREATE TABLE IF NOT EXISTS `d_risk_blacklist` (
  `id`            BIGINT       NOT NULL,
  `subject_type`  VARCHAR(16)  NOT NULL,
  `subject_value` VARCHAR(128) NOT NULL,
  `reason`        VARCHAR(255) NOT NULL DEFAULT '',
  `expire_at`     DATETIME     NULL DEFAULT NULL,
  `enabled`       TINYINT      NOT NULL DEFAULT 1,
  `create_time`   DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `update_time`   DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  `deleted`       TINYINT      NOT NULL DEFAULT 0,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_subject` (`subject_type`, `subject_value`),
  KEY `idx_subject_enabled` (`subject_type`, `enabled`)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '风控黑名单';

CREATE TABLE IF NOT EXISTS `d_risk_decision` (
  `id`               BIGINT        NOT NULL,
  `order_number`     VARCHAR(64)   NOT NULL,
  `user_id`          BIGINT        NOT NULL,
  `decision`         VARCHAR(16)   NOT NULL,
  `rule_hits`        VARCHAR(1000) NOT NULL DEFAULT '',
  `client_ip`        VARCHAR(64)   NOT NULL DEFAULT '',
  `device_hash`      VARCHAR(64)   NULL DEFAULT NULL,
  `captcha_verified` TINYINT       NOT NULL DEFAULT 0,
  `create_time`      DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  KEY `idx_user_time` (`user_id`, `create_time`),
  KEY `idx_ip_time` (`client_ip`, `create_time`),
  KEY `idx_device_time` (`device_hash`, `create_time`),
  KEY `idx_order_number` (`order_number`)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '风控决策审计';

CREATE TABLE IF NOT EXISTS `d_ticket_verify_log` (
  `id`             BIGINT       NOT NULL,
  `ticket_id`      BIGINT       NULL DEFAULT NULL,
  `ticket_code`    VARCHAR(32)  NOT NULL DEFAULT '',
  `order_number`   VARCHAR(64)  NOT NULL DEFAULT '',
  `operator_id`    BIGINT       NOT NULL,
  `action`         TINYINT      NOT NULL,
  `result`         VARCHAR(32)  NOT NULL,
  `failure_code`   VARCHAR(32)  NOT NULL DEFAULT '',
  `reason`         VARCHAR(255) NOT NULL DEFAULT '',
  `related_log_id` BIGINT       NULL DEFAULT NULL,
  `client_ip`      VARCHAR(64)  NOT NULL DEFAULT '',
  `create_time`    DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  KEY `idx_ticket_time` (`ticket_id`, `create_time`),
  KEY `idx_operator_time` (`operator_id`, `create_time`),
  KEY `idx_create_time` (`create_time`)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '核销记录与审计';

CREATE TABLE IF NOT EXISTS `d_ticket_verifier_assignment` (
  `id`           BIGINT   NOT NULL,
  `user_id`      BIGINT   NOT NULL,
  `program_id`   BIGINT   NOT NULL DEFAULT 0,
  `show_time_id` BIGINT   NOT NULL DEFAULT 0,
  `enabled`      TINYINT  NOT NULL DEFAULT 1,
  `created_by`   BIGINT   NOT NULL,
  `create_time`  DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `update_time`  DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  `deleted`      TINYINT  NOT NULL DEFAULT 0,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_user_scope` (`user_id`, `program_id`, `show_time_id`),
  KEY `idx_user_enabled` (`user_id`, `enabled`)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '核销员授权';

CREATE TABLE IF NOT EXISTS `d_ticket_refund` (
  `id`             BIGINT        NOT NULL,
  `refund_no`      VARCHAR(64)   NOT NULL,
  `refund_type`    TINYINT       NOT NULL DEFAULT 1 COMMENT '1票级退票 2出票失败整单退款',
  `ticket_id`      BIGINT        NULL DEFAULT NULL,
  `ticket_code`    VARCHAR(32)   NOT NULL DEFAULT '',
  `order_number`   VARCHAR(64)   NOT NULL,
  `user_id`        BIGINT        NOT NULL,
  `paid_amount`    DECIMAL(10,2) NOT NULL,
  `fee_amount`     DECIMAL(10,2) NOT NULL DEFAULT 0,
  `refund_amount`  DECIMAL(10,2) NOT NULL,
  `fee_rate`       DECIMAL(6,4)  NOT NULL DEFAULT 0,
  `status`         TINYINT       NOT NULL DEFAULT 1 COMMENT '1处理中 2成功 3失败(已回滚)',
  `reason`         VARCHAR(255)  NOT NULL DEFAULT '',
  `fail_reason`    VARCHAR(255)  NOT NULL DEFAULT '',
  `retry_count`    INT           NOT NULL DEFAULT 0,
  `next_attempt_at` DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  `completed_at`   DATETIME      NULL DEFAULT NULL,
  `create_time`    DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `update_time`    DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_refund_no` (`refund_no`),
  KEY `idx_ticket` (`ticket_id`),
  KEY `idx_order_number` (`order_number`),
  KEY `idx_status_attempt` (`status`, `next_attempt_at`)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '电子票退款申请与重试任务';

CREATE TABLE IF NOT EXISTS `d_ticket_change` (
  `id`               BIGINT        NOT NULL,
  `change_no`        VARCHAR(64)   NOT NULL,
  `ticket_id`        BIGINT        NOT NULL,
  `ticket_code`      VARCHAR(32)   NOT NULL,
  `order_number`     VARCHAR(64)   NOT NULL,
  `user_id`          BIGINT        NOT NULL,
  `program_id`       BIGINT        NOT NULL,
  `from_show_time_id` BIGINT       NOT NULL,
  `to_show_time_id`  BIGINT        NOT NULL,
  `from_category_id` BIGINT        NOT NULL,
  `to_category_id`   BIGINT        NOT NULL,
  `from_category_name` VARCHAR(50) NOT NULL DEFAULT '',
  `to_category_name` VARCHAR(50)   NOT NULL DEFAULT '',
  `from_show_time`   DATETIME      NOT NULL,
  `to_show_time`     DATETIME      NOT NULL,
  `from_seat_no`     VARCHAR(32)   NULL DEFAULT NULL,
  `to_seat_no`       VARCHAR(32)   NULL DEFAULT NULL,
  `from_seat_info`   VARCHAR(100)  NOT NULL DEFAULT '',
  `to_seat_info`     VARCHAR(100)  NOT NULL DEFAULT '',
  `status`           TINYINT       NOT NULL DEFAULT 1 COMMENT '1处理中 2成功 3失败',
  `fail_reason`      VARCHAR(255)  NOT NULL DEFAULT '',
  `retry_count`      INT           NOT NULL DEFAULT 0,
  `next_attempt_at`  DATETIME(3)   NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  `completed_at`     DATETIME      NULL DEFAULT NULL,
  `create_time`      DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `update_time`      DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_change_no` (`change_no`),
  KEY `idx_ticket` (`ticket_id`),
  KEY `idx_status_attempt` (`status`, `next_attempt_at`)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '电子票改签申请与重试任务';

INSERT IGNORE INTO `d_risk_rule`
(`id`, `rule_code`, `rule_name`, `rule_type`, `params_json`, `action`, `priority`, `enabled`, `description`) VALUES
(900001, 'NEW_ACCOUNT_LARGE_QUANTITY', '新账号大额下单', 'NEW_ACCOUNT_LARGE_QUANTITY',
 '{"accountAgeDays":7,"minQuantity":4}', 'CHALLENGE', 100, 1, '注册不满 7 天的账号单笔购买 4 张及以上时要求验证码'),
(900002, 'IP_ORDER_VELOCITY', '同IP下单过频', 'IP_ORDER_VELOCITY',
 '{"windowMinutes":10,"maxAttempts":20}', 'CHALLENGE', 110, 1, '同一 IP 10 分钟内下单超过 20 次时要求验证码'),
(900003, 'DEVICE_ACCOUNT_COUNT', '设备关联账号过多', 'DEVICE_ACCOUNT_COUNT',
 '{"windowHours":24,"maxAccounts":5}', 'REJECT', 120, 1, '同一设备 24 小时内关联 5 个及以上账号下单时拒绝'),
(900004, 'ID_ACCOUNT_COUNT', '证件关联账号过多', 'ID_ACCOUNT_COUNT',
 '{"windowHours":24,"maxAccounts":3}', 'REJECT', 130, 1, '同一证件 24 小时内关联 3 个及以上账号下单时拒绝');

GRANT ALL PRIVILEGES ON `ticket_ticket`.* TO 'ticket'@'%';
FLUSH PRIVILEGES;
