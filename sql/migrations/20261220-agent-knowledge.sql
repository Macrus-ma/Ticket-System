-- ============================================================
-- RAG 知识库版本化：不可变版本/文档/片段（含持久化向量）
-- 幂等：可重复执行；对应 sql/05_ticket_agent.sql 的建表定义
-- ============================================================
USE `ticket_agent`;

CREATE TABLE IF NOT EXISTS `d_knowledge_version` (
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

CREATE TABLE IF NOT EXISTS `d_knowledge_document` (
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

CREATE TABLE IF NOT EXISTS `d_knowledge_chunk` (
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
