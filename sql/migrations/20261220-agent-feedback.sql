-- ============================================================
-- AI 回答用户反馈闭环：有用/没用 + 知识版本 + 工具轨迹快照
-- 幂等：可重复执行；对应 sql/05_ticket_agent.sql 的建表定义
-- ============================================================
USE `ticket_agent`;

CREATE TABLE IF NOT EXISTS `d_ai_feedback` (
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
