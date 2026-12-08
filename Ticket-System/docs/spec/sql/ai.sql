-- =====================================================================
-- AI 助手数据库初始化脚本
-- 用途：Ticket-System —— Spring AI 2.1.0 实现可直接执行
--
-- 与参考实现的差异（均为可执行性/规范性改进，不改变业务语义）：
--   1. 全部 DDL 加 IF NOT EXISTS，可重复执行；
--   2. 建库后显式 USE，避免依赖客户端当前库；
--   3. 两张表统一 utf8mb4（原 d_chat_type_history 为 utf8mb3），
--      便于存放中文标题/emoji；表结构、索引保持一致；
--   4. 参考实现脚本无任何 INSERT，本文件补充「演示种子数据」（见文件末尾），
--      用于前端列表/可观测页联调；不想要可整段删除；
--   5. 附 Spring AI 1.x JDBC ChatMemory 的框架表 DDL（参考实现由
--      spring.ai.chat.memory.repository.jdbc.initialize-schema=always 自动建表）。
--      迁移到 Spring AI 2.1 后该表属于 legacy ChatMemory，Session 记忆使用
--      另一套表（spring-ai-starter-model-session-jdbc 自动建表），届时本节可删。
-- =====================================================================

CREATE DATABASE IF NOT EXISTS `ticket_ai`
    DEFAULT CHARACTER SET utf8mb4
    DEFAULT COLLATE utf8mb4_general_ci;

USE `ticket_ai`;

-- ---------------------------------------------------------------------
-- 1. 会话历史表（会话索引 + 标题），对应实体 ChatTypeHistory
--    type: 1 普通会话 / 2 贴心助手 / 3 规则助手 / 4 运维助手
-- ---------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `d_chat_type_history` (
    `id`          bigint       NOT NULL AUTO_INCREMENT COMMENT '主键id',
    `type`        int          NOT NULL COMMENT '会话类型，详见ChatType枚举(1:CHAT,2:ASSISTANT,3:MARKDOWN,4:ANALYSIS)',
    `chat_id`     varchar(225) NOT NULL COMMENT '会话id（前端生成的聊天气泡id）',
    `title`       varchar(512) DEFAULT NULL COMMENT '会话标题（模型生成，空表示未生成）',
    `create_time` datetime     DEFAULT NULL COMMENT '创建时间',
    `edit_time`   datetime     DEFAULT NULL COMMENT '编辑时间',
    `status`      tinyint(1)   DEFAULT '1' COMMENT '1:正常 0:删除（MyBatis-Plus 逻辑删除字段）',
    PRIMARY KEY (`id`)
) ENGINE = InnoDB
  AUTO_INCREMENT = 1
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_general_ci COMMENT ='会话历史表';

-- 原脚本仅主键索引。代码为「先查后插」，理论上建议加唯一索引：
-- CREATE UNIQUE INDEX uk_type_chat_id ON d_chat_type_history(type, chat_id);
-- 但原表未加，若直接加唯一约束需先清理历史重复数据，故默认保持原样。

-- ---------------------------------------------------------------------
-- 2. AI 调用追踪表，对应实体 AiTrace
-- ---------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `d_ai_trace` (
    `id`                bigint        NOT NULL AUTO_INCREMENT COMMENT '主键id',
    `trace_id`          varchar(64)   NOT NULL COMMENT '追踪ID（16位随机串）',
    `conversation_id`   varchar(225)  DEFAULT NULL COMMENT '会话ID',
    `model_name`        varchar(64)   DEFAULT NULL COMMENT '模型名称',
    `request_type`      varchar(32)   DEFAULT NULL COMMENT '请求类型：实际写入中文助手名(助理智能客户/Markdown助手/运维分析助手)',
    `prompt_tokens`     int           DEFAULT NULL COMMENT '输入Token数',
    `completion_tokens` int           DEFAULT NULL COMMENT '输出Token数',
    `total_tokens`      int           DEFAULT NULL COMMENT '总Token数',
    `latency_ms`        bigint        DEFAULT NULL COMMENT '响应延迟（毫秒）',
    `estimated_cost`    decimal(10, 6) DEFAULT NULL COMMENT '预估费用（元）',
    `user_input`        text          DEFAULT NULL COMMENT '用户输入（截断≤500字符）',
    `ai_output`         text          DEFAULT NULL COMMENT 'AI输出（截断≤1000字符）',
    `success`           tinyint(1)    DEFAULT 1 COMMENT '是否成功',
    `error_message`     text          DEFAULT NULL COMMENT '错误信息（当前实现恒为NULL）',
    `metadata`          json          DEFAULT NULL COMMENT '附加元数据（当前实现恒为NULL）',
    `create_time`       datetime      DEFAULT NULL COMMENT '创建时间',
    `edit_time`         datetime      DEFAULT NULL COMMENT '编辑时间',
    `status`            tinyint(1)    DEFAULT '1' COMMENT '1:正常 0:删除（MyBatis-Plus 逻辑删除字段）',
    PRIMARY KEY (`id`),
    KEY `idx_trace_id` (`trace_id`),
    KEY `idx_conversation_id` (`conversation_id`),
    KEY `idx_create_time` (`create_time`)
) ENGINE = InnoDB
  AUTO_INCREMENT = 1
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_general_ci COMMENT ='AI调用追踪表';

-- ---------------------------------------------------------------------
-- 3. Spring AI 1.x JDBC ChatMemory 框架表（legacy）
--    参考实现由配置自动创建，此处给出等价 DDL 以便手工初始化。
--    ⚠ Spring AI 2.1：ChatMemory 已弃用，Session memory 不复用此表。
-- ---------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS `SPRING_AI_CHAT_MEMORY` (
    `conversation_id` varchar(36) NOT NULL,
    `content`         text        NOT NULL,
    `type`            varchar(10) NOT NULL,
    `timestamp`       timestamp   NOT NULL,
    CONSTRAINT `TYPE_CHECK` CHECK (`type` IN ('USER', 'ASSISTANT', 'SYSTEM', 'TOOL')),
    -- 索引内联建表：MySQL 不支持 CREATE INDEX IF NOT EXISTS，内联才能重复执行
    KEY `SPRING_AI_CHAT_MEMORY_CONVERSATION_ID_TIMESTAMP_IDX` (`conversation_id`, `timestamp`)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4
  COLLATE = utf8mb4_general_ci;

-- =====================================================================
-- 4. 演示种子数据（参考实现 sql 文件无 INSERT，以下为联调用补充数据）
--    幂等写法：INSERT ... SELECT ... FROM DUAL WHERE NOT EXISTS(...)
-- =====================================================================

-- 4.1 每个助手一条演示会话（type 2/3/4）
INSERT INTO `d_chat_type_history` (`type`, `chat_id`, `title`, `create_time`, `edit_time`, `status`)
SELECT 2, 'seed-assistant-001', '演示会话-贴心助手（北京演唱会）', NOW(), NOW(), 1
FROM DUAL
WHERE NOT EXISTS (SELECT 1 FROM `d_chat_type_history` WHERE `chat_id` = 'seed-assistant-001');

INSERT INTO `d_chat_type_history` (`type`, `chat_id`, `title`, `create_time`, `edit_time`, `status`)
SELECT 3, 'seed-markdown-001', '演示会话-规则助手（退票政策）', NOW(), NOW(), 1
FROM DUAL
WHERE NOT EXISTS (SELECT 1 FROM `d_chat_type_history` WHERE `chat_id` = 'seed-markdown-001');

INSERT INTO `d_chat_type_history` (`type`, `chat_id`, `title`, `create_time`, `edit_time`, `status`)
SELECT 4, 'seed-analysis-001', '演示会话-运维助手（order-service 错误日志）', NOW(), NOW(), 1
FROM DUAL
WHERE NOT EXISTS (SELECT 1 FROM `d_chat_type_history` WHERE `chat_id` = 'seed-analysis-001');

-- 4.2 三条演示 trace（便于 /ai/enhance/observability/* 页面不为空）
--     estimated_cost 按 application.yaml 价格公式计算（元 = tokens × 单价 / 1000）
INSERT INTO `d_ai_trace` (`trace_id`, `conversation_id`, `model_name`, `request_type`,
                          `prompt_tokens`, `completion_tokens`, `total_tokens`,
                          `latency_ms`, `estimated_cost`, `user_input`, `ai_output`,
                          `success`, `create_time`, `edit_time`, `status`)
SELECT 'seedtrace0000001', 'seed-assistant-001', 'deepseek-chat', '助理智能客户',
       820, 260, 1080, 2310, 0.001340,
       '我在北京，推荐有哪些演唱会', '为您推荐以下北京近期演出：……（演示数据）',
       1, NOW(), NOW(), 1
FROM DUAL
WHERE NOT EXISTS (SELECT 1 FROM `d_ai_trace` WHERE `trace_id` = 'seedtrace0000001');

INSERT INTO `d_ai_trace` (`trace_id`, `conversation_id`, `model_name`, `request_type`,
                          `prompt_tokens`, `completion_tokens`, `total_tokens`,
                          `latency_ms`, `estimated_cost`, `user_input`, `ai_output`,
                          `success`, `create_time`, `edit_time`, `status`)
SELECT 'seedtrace0000002', 'seed-markdown-001', 'qwen-max-latest', 'Markdown助手',
       1640, 380, 2020, 4120, 0.055600,
       '具体的退票政策是什么', '根据检索到的规则：演出详情页展示【条件退】则支持有条件退款……',
       1, NOW(), NOW(), 1
FROM DUAL
WHERE NOT EXISTS (SELECT 1 FROM `d_ai_trace` WHERE `trace_id` = 'seedtrace0000002');

INSERT INTO `d_ai_trace` (`trace_id`, `conversation_id`, `model_name`, `request_type`,
                          `prompt_tokens`, `completion_tokens`, `total_tokens`,
                          `latency_ms`, `estimated_cost`, `user_input`, `ai_output`,
                          `success`, `create_time`, `edit_time`, `status`)
SELECT 'seedtrace0000003', 'seed-analysis-001', 'deepseek-chat', '运维分析助手',
       2380, 640, 3020, 8760, 0.003660,
       '帮我看看 order-service 的运行状态', 'order-service 堆内存使用率 42%，CPU 18%，健康状态正常……',
       1, NOW(), NOW(), 1
FROM DUAL
WHERE NOT EXISTS (SELECT 1 FROM `d_ai_trace` WHERE `trace_id` = 'seedtrace0000003');

-- =====================================================================
-- 校验（可选，直接执行即可查看）
-- =====================================================================
-- SELECT 'd_chat_type_history' AS tbl, COUNT(*) AS cnt FROM d_chat_type_history
-- UNION ALL
-- SELECT 'd_ai_trace', COUNT(*) FROM d_ai_trace;
