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
-- status 0待投递 1已投递 2最终失败，失败按退避重试并受 max-attempts 限制。
CREATE TABLE IF NOT EXISTS `d_notification_delivery` (
  `id`              BIGINT        NOT NULL COMMENT '雪花ID',
  `notification_id` BIGINT        NOT NULL COMMENT '站内信ID',
  `event_id`        VARCHAR(128)  NOT NULL COMMENT '事件幂等键',
  `user_id`         BIGINT        NOT NULL COMMENT '接收用户',
  `channel`         VARCHAR(16)   NOT NULL COMMENT 'EMAIL/SMS',
  `recipient`       VARCHAR(128)  NOT NULL DEFAULT '' COMMENT '收件人快照（Mock 为假地址）',
  `title`           VARCHAR(100)  NOT NULL COMMENT '标题快照',
  `content`         VARCHAR(1000) NOT NULL COMMENT '正文快照',
  `status`          TINYINT       NOT NULL DEFAULT 0 COMMENT '0待投递 1已投递 2最终失败',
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
