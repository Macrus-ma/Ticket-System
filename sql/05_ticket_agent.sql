SET NAMES utf8mb4;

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

DROP TABLE IF EXISTS `d_ai_feedback`;
CREATE TABLE `d_ai_feedback` (
  `id`                BIGINT       NOT NULL,
  `trace_id`          VARCHAR(64)  NOT NULL DEFAULT '' COMMENT '链路ID',
  `chat_id`           VARCHAR(64)  NOT NULL DEFAULT '' COMMENT '会话ID',
  `user_id`           BIGINT       NOT NULL,
  `rating`            TINYINT      NOT NULL COMMENT '1=有用，-1=没用',
  `knowledge_version` VARCHAR(64)  NOT NULL DEFAULT '' COMMENT '反馈时生效的知识库版本 id:no',
  `tool_trace`        MEDIUMTEXT   NULL COMMENT '反馈时按 traceId 过滤出的工具/确认日志文本快照',
  `comment`           VARCHAR(500) NOT NULL DEFAULT '',
  `create_time`       DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `update_time`       DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  `deleted`           TINYINT      NOT NULL DEFAULT 0,
  PRIMARY KEY (`id`),
  KEY `idx_chat_id` (`chat_id`),
  KEY `idx_trace_id` (`trace_id`),
  KEY `idx_user_id` (`user_id`),
  KEY `idx_create_time` (`create_time`)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = 'AI 回答用户反馈';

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

DROP TABLE IF EXISTS `d_knowledge_version`;
CREATE TABLE `d_knowledge_version` (
  `id`                   BIGINT       NOT NULL,
  `version_no`           INT          NOT NULL COMMENT '递增版本号，用于 ES 索引名',
  `status`               VARCHAR(20)  NOT NULL DEFAULT 'DRAFT' COMMENT 'DRAFT/ACTIVE/RETIRED',
  `description`          VARCHAR(500) NOT NULL DEFAULT '',
  `chunk_count`          INT          NOT NULL DEFAULT 0,
  `embedding_provider`   VARCHAR(32)  NOT NULL DEFAULT '',
  `embedding_model`      VARCHAR(128) NOT NULL DEFAULT '',
  `embedding_dimensions` INT          NOT NULL DEFAULT 0,
  `created_by`           BIGINT       NULL,
  `published_at`         DATETIME     NULL,
  `create_time`          DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `update_time`          DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  `deleted`              TINYINT      NOT NULL DEFAULT 0,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_knowledge_version_no` (`version_no`),
  KEY `idx_knowledge_version_status` (`status`)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '知识库不可变版本（ACTIVE 全局唯一）';

DROP TABLE IF EXISTS `d_knowledge_document`;
CREATE TABLE `d_knowledge_document` (
  `id`          BIGINT       NOT NULL,
  `version_id`  BIGINT       NOT NULL,
  `doc_key`     VARCHAR(128) NOT NULL COMMENT '文档业务标识（文件名/上传标识）',
  `title`       VARCHAR(200) NOT NULL DEFAULT '',
  `content`     MEDIUMTEXT   NOT NULL,
  `create_time` DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `update_time` DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  `deleted`     TINYINT      NOT NULL DEFAULT 0,
  PRIMARY KEY (`id`),
  KEY `idx_knowledge_document_version` (`version_id`)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '知识库版本文档原文';

DROP TABLE IF EXISTS `d_knowledge_chunk`;
CREATE TABLE `d_knowledge_chunk` (
  `id`          BIGINT        NOT NULL,
  `version_id`  BIGINT        NOT NULL,
  `document_id` BIGINT        NOT NULL,
  `chunk_index` INT           NOT NULL DEFAULT 0,
  `title`       VARCHAR(200)  NOT NULL DEFAULT '',
  `content`     MEDIUMTEXT    NOT NULL,
  `keywords`    VARCHAR(1000) NOT NULL DEFAULT '',
  `source`      VARCHAR(128)  NOT NULL DEFAULT '',
  `content_hash` CHAR(64)     NULL,
  `embedding`   LONGTEXT      NULL COMMENT '逗号分隔向量，回滚/重建索引复用',
  `create_time` DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `update_time` DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  `deleted`     TINYINT       NOT NULL DEFAULT 0,
  PRIMARY KEY (`id`),
  KEY `idx_knowledge_chunk_version` (`version_id`, `chunk_index`),
  KEY `idx_knowledge_chunk_document` (`document_id`)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '知识库版本片段与向量';

DROP TABLE IF EXISTS `d_agent_tool_archive`;
CREATE TABLE `d_agent_tool_archive` (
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
