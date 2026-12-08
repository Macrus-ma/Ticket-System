-- ============================================================
-- Ticket-System AI 库：会话、消息、调用链路、操作日志
-- ============================================================
CREATE DATABASE IF NOT EXISTS `ticket_agent` DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;
USE `ticket_agent`;

DROP TABLE IF EXISTS `d_chat_session`;
CREATE TABLE `d_chat_session` (
  `id`          BIGINT       NOT NULL,
  `chat_id`     VARCHAR(64)  NOT NULL COMMENT '会话业务ID（唯一）',
  `user_id`     BIGINT       NOT NULL,
  `type`        VARCHAR(20)  NOT NULL COMMENT 'assistant/rule/ops',
  `title`       VARCHAR(100) NOT NULL DEFAULT '',
  `create_time` DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `update_time` DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  `deleted`     TINYINT      NOT NULL DEFAULT 0,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_chat_id` (`chat_id`),
  KEY `idx_user` (`user_id`, `create_time`)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = 'AI 会话';

DROP TABLE IF EXISTS `d_chat_history`;
CREATE TABLE `d_chat_history` (
  `id`          BIGINT      NOT NULL,
  `chat_id`     VARCHAR(64) NOT NULL,
  `role`        VARCHAR(20) NOT NULL COMMENT 'user/assistant/system',
  `content`     MEDIUMTEXT  NOT NULL,
  `token_count` INT         NOT NULL DEFAULT 0,
  `create_time` DATETIME    NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `update_time` DATETIME    NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  `deleted`     TINYINT     NOT NULL DEFAULT 0,
  PRIMARY KEY (`id`),
  KEY `idx_chat_time` (`chat_id`, `create_time`)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = 'AI 会话消息';

DROP TABLE IF EXISTS `d_ai_trace`;
CREATE TABLE `d_ai_trace` (
  `id`                BIGINT        NOT NULL,
  `trace_id`          VARCHAR(64)   NOT NULL COMMENT '链路ID',
  `conversation_id`   VARCHAR(64)   NOT NULL DEFAULT '' COMMENT '会话ID',
  `user_id`           BIGINT        NULL,
  `model`             VARCHAR(64)   NOT NULL DEFAULT '',
  `request_type`      VARCHAR(20)   NOT NULL DEFAULT 'assistant' COMMENT 'assistant/rule/ops',
  `prompt_tokens`     INT           NOT NULL DEFAULT 0,
  `completion_tokens` INT           NOT NULL DEFAULT 0,
  `total_tokens`      INT           NOT NULL DEFAULT 0,
  `latency_ms`        INT           NOT NULL DEFAULT 0,
  `estimated_cost`    DECIMAL(12,6) NOT NULL DEFAULT 0,
  `success`           TINYINT       NOT NULL DEFAULT 1,
  `error_message`     VARCHAR(500)  NOT NULL DEFAULT '',
  `create_time`       DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `update_time`       DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  `deleted`           TINYINT       NOT NULL DEFAULT 0,
  PRIMARY KEY (`id`),
  KEY `idx_trace_id` (`trace_id`),
  KEY `idx_conversation` (`conversation_id`),
  KEY `idx_create_time` (`create_time`)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = 'AI 调用链路';

DROP TABLE IF EXISTS `d_operation_log`;
CREATE TABLE `d_operation_log` (
  `id`           BIGINT       NOT NULL,
  `service_name` VARCHAR(64)  NOT NULL COMMENT '来源服务',
  `level`        VARCHAR(10)  NOT NULL DEFAULT 'INFO',
  `logger`       VARCHAR(128) NOT NULL DEFAULT '',
  `trace_id`     VARCHAR(64)  NOT NULL DEFAULT '',
  `user_id`      BIGINT       NULL,
  `message`      TEXT         NULL,
  `create_time`  DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `update_time`  DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  `deleted`      TINYINT      NOT NULL DEFAULT 0,
  PRIMARY KEY (`id`),
  KEY `idx_service_time` (`service_name`, `create_time`),
  KEY `idx_trace_id` (`trace_id`),
  KEY `idx_level_time` (`level`, `create_time`)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '运维操作/错误日志（供 MCP 运维助手检索）';
