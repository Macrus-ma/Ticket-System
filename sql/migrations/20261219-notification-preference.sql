-- 通知中心增量：用户站外通知偏好。
-- 新库由 sql/08_ticket_notification.sql 创建；已有通知库执行本文件即可，可重复执行。
USE `ticket_notification`;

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
