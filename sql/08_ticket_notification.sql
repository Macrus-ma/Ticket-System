SET NAMES utf8mb4;

-- ============================================================
-- Ticket-System 通知库（ticket-notification-service）
-- 站内信消费、通道投递、死信重放都落在这个库；本文件不负责 RabbitMQ 拓扑。
-- ============================================================
CREATE DATABASE IF NOT EXISTS `ticket_notification` DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;
USE `ticket_notification`;

-- 站内通知：event_id 唯一，消费重复投递或人工重放时保证只落一条。
CREATE TABLE IF NOT EXISTS `d_notification` (
  `id`            BIGINT       NOT NULL COMMENT '雪花ID',
  `event_id`      VARCHAR(128) NOT NULL COMMENT '事件幂等键',
  `user_id`       BIGINT       NOT NULL COMMENT '接收用户',
  `type`          VARCHAR(64)  NOT NULL COMMENT '事件类型',
  `title`         VARCHAR(100) NOT NULL COMMENT '站内信标题',
  `content`       VARCHAR(1000) NOT NULL COMMENT '站内信正文',
  `order_number`  VARCHAR(64)  NOT NULL DEFAULT '' COMMENT '关联订单号',
  `biz_no`        VARCHAR(64)  NOT NULL DEFAULT '' COMMENT '关联业务号（退款单/改签单等）',
  `occurred_at`   DATETIME     NOT NULL COMMENT '业务发生时间',
  `read_at`       DATETIME     NULL DEFAULT NULL COMMENT '已读时间，空为未读',
  `create_time`   DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `update_time`   DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_event_id` (`event_id`),
  KEY `idx_user_create` (`user_id`, `create_time`),
  KEY `idx_user_read` (`user_id`, `read_at`)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '站内通知';

-- 站外通知投递：event_id + channel 唯一，重复消费不会重复发邮件/短信；
-- status 0待投递 1已投递 2最终失败 3已取消（用户关闭渠道），失败按退避重试并受 max-attempts 限制。
CREATE TABLE IF NOT EXISTS `d_notification_delivery` (
  `id`              BIGINT        NOT NULL COMMENT '雪花ID',
  `notification_id` BIGINT        NOT NULL COMMENT '站内信ID',
  `event_id`        VARCHAR(128)  NOT NULL COMMENT '事件幂等键',
  `user_id`         BIGINT        NOT NULL COMMENT '接收用户',
  `channel`         VARCHAR(16)   NOT NULL COMMENT 'EMAIL/SMS',
  `recipient`       VARCHAR(128)  NOT NULL DEFAULT '' COMMENT '收件人快照（Mock 为假地址）',
  `title`           VARCHAR(100)  NOT NULL COMMENT '标题快照',
  `content`         VARCHAR(1000) NOT NULL COMMENT '正文快照',
  `status`          TINYINT       NOT NULL DEFAULT 0 COMMENT '0待投递 1已投递 2最终失败 3已取消',
  `attempts`        INT           NOT NULL DEFAULT 0 COMMENT '已尝试次数',
  `next_retry_at`   DATETIME(3)   NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '下次可投递时间',
  `claim_token`     VARCHAR(64)   NULL DEFAULT NULL COMMENT '多实例抢占令牌',
  `last_error`      VARCHAR(512)  NULL DEFAULT NULL COMMENT '最近一次失败原因',
  `sent_at`         DATETIME(3)   NULL DEFAULT NULL,
  `create_time`     DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `update_time`     DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_event_channel` (`event_id`, `channel`),
  KEY `idx_status_next` (`status`, `next_retry_at`),
  KEY `idx_notification` (`notification_id`)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '站外通知投递任务';

-- 消费死信：按 event_id 幂等（可空，解析失败的原始消息每次保留一条）；
-- status 0待处理 1已重放，管理端重放只重新投递到主队列，重放期间再次失败会把状态恢复为待处理。
CREATE TABLE IF NOT EXISTS `d_notification_dead_letter` (
  `id`                BIGINT       NOT NULL COMMENT '雪花ID',
  `event_id`          VARCHAR(128) NULL DEFAULT NULL COMMENT '事件幂等键；解析失败为空',
  `event_type`        VARCHAR(64)  NULL DEFAULT NULL,
  `order_number`      VARCHAR(64)  NULL DEFAULT NULL,
  `user_id`           BIGINT       NULL DEFAULT NULL,
  `message_json`      MEDIUMTEXT   NOT NULL COMMENT '原始消息体，重放时重新发布',
  `error_message`     VARCHAR(512) NOT NULL COMMENT '最后一次消费错误',
  `attempts`          INT          NOT NULL DEFAULT 0 COMMENT '本次失败前累计消费尝试次数',
  `status`            TINYINT      NOT NULL DEFAULT 0 COMMENT '0待处理 1已重放',
  `replay_count`      INT          NOT NULL DEFAULT 0 COMMENT '重放次数',
  `last_replayed_at`  DATETIME(3)  NULL DEFAULT NULL,
  `create_time`       DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `update_time`       DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_event_id` (`event_id`),
  KEY `idx_status_create` (`status`, `create_time`)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '通知消费死信';

-- 用户站外通知偏好：站内信始终接收，只控制之后的邮件/短信投递任务是否创建。
-- 没有记录时按两项都开启处理；唯一键保证同一用户只保留一行。
CREATE TABLE IF NOT EXISTS `d_notification_preference` (
  `id`            BIGINT       NOT NULL COMMENT '雪花ID',
  `user_id`       BIGINT       NOT NULL COMMENT '用户ID',
  `email_enabled` TINYINT(1)   NOT NULL DEFAULT 1 COMMENT '邮件开关',
  `sms_enabled`   TINYINT(1)   NOT NULL DEFAULT 1 COMMENT '短信开关',
  `create_time`   DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `update_time`   DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_user_id` (`user_id`)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '用户站外通知偏好';

-- 管理操作审计：死信重放、失败投递重试、通知偏好变更；
-- 成功与冲突/拒绝都记录，before_state/after_state 与 detail 保存结果和原因。
CREATE TABLE IF NOT EXISTS `d_notification_audit` (
  `id`            BIGINT       NOT NULL COMMENT '雪花ID',
  `operator_id`   BIGINT       NOT NULL COMMENT '操作人用户ID',
  `action`        VARCHAR(64)  NOT NULL COMMENT 'DEAD_LETTER_REPLAY/FAILED_DELIVERY_RETRY/PREFERENCE_UPDATE',
  `target_type`   VARCHAR(32)  NOT NULL COMMENT 'DEAD_LETTER/DELIVERY/PREFERENCE',
  `target_id`     VARCHAR(128) NOT NULL COMMENT '目标记录ID或用户ID',
  `result`        VARCHAR(16)  NOT NULL COMMENT 'SUCCESS/REJECTED/FAILED',
  `before_state`  VARCHAR(128) NULL DEFAULT NULL COMMENT '操作前状态',
  `after_state`   VARCHAR(128) NULL DEFAULT NULL COMMENT '操作后状态',
  `detail`        VARCHAR(512) NULL DEFAULT NULL COMMENT '操作说明或拒绝/失败原因',
  `create_time`   DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  KEY `idx_create_time` (`create_time`),
  KEY `idx_action_create` (`action`, `create_time`),
  KEY `idx_operator_create` (`operator_id`, `create_time`)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '通知管理操作审计';
