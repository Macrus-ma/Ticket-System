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
