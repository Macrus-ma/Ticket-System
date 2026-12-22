-- ============================================================
-- 工具结果跨轮历史：MySQL 长期归档（未脱敏原文为 AES-GCM 密文）
-- 幂等：可重复执行；对应 sql/05_ticket_agent.sql 的建表定义
-- ============================================================
USE `ticket_agent`;

CREATE TABLE IF NOT EXISTS `d_agent_tool_archive` (
  `id`                     BIGINT       NOT NULL,
  `handle`                 VARCHAR(64)  NOT NULL,
  `user_id`                BIGINT       NOT NULL,
  `chat_id`                VARCHAR(64)  NOT NULL,
  `trace_id`               VARCHAR(64)  NOT NULL DEFAULT '',
  `assistant_type`         VARCHAR(20)  NOT NULL DEFAULT '',
  `tool_name`              VARCHAR(64)  NOT NULL DEFAULT '',
  `status`                 VARCHAR(20)  NOT NULL DEFAULT '',
  `summary`                TEXT         NOT NULL,
  `masked_payload`         MEDIUMTEXT   NOT NULL,
  `encrypted_raw_payload`  MEDIUMTEXT   NULL,
  `create_time`            DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `update_time`            DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  `expires_at`             DATETIME     NOT NULL,
  `deleted`                TINYINT      NOT NULL DEFAULT 0,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_tool_archive_handle` (`handle`),
  KEY `idx_tool_archive_chat` (`user_id`, `chat_id`, `create_time`),
  KEY `idx_tool_archive_expires` (`expires_at`)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = 'AI工具结果长期归档（原文加密）';
