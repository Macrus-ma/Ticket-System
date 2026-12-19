-- 已有 ticket_notification 库增量补建管理操作审计表；可重复执行。
USE `ticket_notification`;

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
