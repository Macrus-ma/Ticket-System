-- ============================================================
-- Ticket-System 订单库（ShardingSphere 分库分表）：2 库 × 4 表 = 8 个物理分片
-- 逻辑表：d_order / d_order_item / d_order_ticket_user / d_order_event，共 32 张物理表
--
-- 路由算法（com.ticket.common.sharding.algorithm.CompositeModShardingAlgorithm）：
--   基因   = 分片值末 4 位（user_id 本身，或订单号末尾的 user_id % 10000）
--   表序号 = 基因 % 4
--   库序号 = (基因 / 4) % 2
--
--   例：user_id = 5  → 5 % 4 = 1，5 / 4 % 2 = 1 → ds_1.d_order_1
--       user_id = 8  → 8 % 4 = 0，8 / 4 % 2 = 0 → ds_0.d_order_0
--
-- 订单号 d_order.order_number 由 SnowflakeIdGenerator.nextOrderNumber(userId) 生成，
-- 形如「雪花ID + userId % 10000 左补零四位」，所以「按订单号查」与「按用户查」落在同一个分片；
-- 明细表 / 购票人快照表 / 发件箱表只带 order_number，基因相同 ⇒ 与主表物理同位（不依赖 ShardingSphere 绑定表，
-- 因为三张表的分片列不同，声明绑定会因规则不一致被拒绝）。
--
-- 物理表只在 ds_0 里写一份 DDL，其余用 CREATE TABLE ... LIKE 复制，
-- 保证 8 个分片的结构、索引、注释完全一致；重复执行安全（IF NOT EXISTS，不删数据）。
-- ============================================================

CREATE DATABASE IF NOT EXISTS `ticket_order_0` DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;
CREATE DATABASE IF NOT EXISTS `ticket_order_1` DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;

USE `ticket_order_0`;

-- ---------- 订单主表模板（ds_0.d_order_0）----------
CREATE TABLE IF NOT EXISTS `d_order_0` (
  `id`            BIGINT        NOT NULL COMMENT '雪花ID',
  `order_number`  VARCHAR(64)   NOT NULL COMMENT '业务订单号（末 4 位 = user_id % 10000，分片基因）',
  `client_token`  VARCHAR(64)   NULL DEFAULT NULL COMMENT '客户端幂等键（唯一，可空）',
  `user_id`       BIGINT        NOT NULL COMMENT '下单用户（分片键）',
  `program_id`    BIGINT        NOT NULL COMMENT '节目ID',
  `program_title` VARCHAR(200)  NOT NULL DEFAULT '' COMMENT '节目名称快照',
  `venue_name`    VARCHAR(100)  NOT NULL DEFAULT '' COMMENT '场馆快照',
  `show_time`     DATETIME      NULL COMMENT '开演时间快照',
  `total_amount`  DECIMAL(10,2) NOT NULL COMMENT '订单总额',
  `status`        TINYINT       NOT NULL DEFAULT 1 COMMENT '1待支付 2已取消 3已支付 4已退款',
  `pay_time`      DATETIME      NULL COMMENT '支付时间',
  `cancel_time`   DATETIME      NULL COMMENT '取消时间',
  `version`       INT           NOT NULL DEFAULT 0 COMMENT '乐观锁版本',
  `create_time`   DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `update_time`   DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  `deleted`       TINYINT       NOT NULL DEFAULT 0,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_order_number` (`order_number`),
  UNIQUE KEY `uk_client_token` (`client_token`),
  KEY `idx_user_create` (`user_id`, `create_time`),
  KEY `idx_status_create` (`status`, `create_time`),
  KEY `idx_program` (`program_id`)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '订单主表（分片 0-0）';

-- ---------- 订单票档明细模板（ds_0.d_order_item_0）----------
CREATE TABLE IF NOT EXISTS `d_order_item_0` (
  `id`            BIGINT        NOT NULL,
  `order_id`      BIGINT        NOT NULL,
  `order_number`  VARCHAR(64)   NOT NULL,
  `category_id`   BIGINT        NOT NULL,
  `category_name` VARCHAR(50)   NOT NULL DEFAULT '',
  `price`         DECIMAL(10,2) NOT NULL,
  `quantity`      INT           NOT NULL,
  `create_time`   DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `update_time`   DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  `deleted`       TINYINT       NOT NULL DEFAULT 0,
  PRIMARY KEY (`id`),
  KEY `idx_order_number` (`order_number`)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '订单票档明细（分片 0-0）';

-- ---------- 订单购票人快照模板（ds_0.d_order_ticket_user_0）----------
CREATE TABLE IF NOT EXISTS `d_order_ticket_user_0` (
  `id`             BIGINT       NOT NULL,
  `order_id`       BIGINT       NOT NULL,
  `order_number`   VARCHAR(64)  NOT NULL,
  `ticket_user_id` BIGINT       NOT NULL,
  `name`           VARCHAR(50)  NOT NULL DEFAULT '',
  `id_number`      VARCHAR(64)  NOT NULL DEFAULT '' COMMENT '脱敏证件号快照',
  `seat_info`      VARCHAR(100) NOT NULL DEFAULT '' COMMENT '座位信息快照',
  `create_time`    DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `update_time`    DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  `deleted`        TINYINT      NOT NULL DEFAULT 0,
  PRIMARY KEY (`id`),
  KEY `idx_order_number` (`order_number`)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '订单购票人快照（分片 0-0）';

-- ---------- 下单事件发件箱模板（ds_0.d_order_event_0）----------
-- 与订单主表同分片：order_number 末 4 位基因决定库/表，事件行与订单行物理同位。
-- 状态：0 待投递 / 1 已投递待消费 / 2 已消费 / 3 已判死；next_retry_time 驱动巡检重投。
CREATE TABLE IF NOT EXISTS `d_order_event_0` (
  `id`              BIGINT       NOT NULL,
  `order_number`    VARCHAR(64)  NOT NULL COMMENT '业务订单号（分片基因，同一订单只允许一行）',
  `event_id`        VARCHAR(64)  NOT NULL COMMENT '事件ID（日志追踪用）',
  `payload`         MEDIUMTEXT   NOT NULL COMMENT '下单事件 JSON（含落库与判死补偿所需字段）',
  `status`          TINYINT      NOT NULL DEFAULT 0 COMMENT '0待投递 1已投递 2已消费 3已判死',
  `retry_count`     INT          NOT NULL DEFAULT 0 COMMENT '投递失败次数',
  `next_retry_time` DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '下一次巡检/重投时间',
  `last_error`      VARCHAR(500) NULL DEFAULT NULL COMMENT '最近一次失败原因',
  `create_time`     DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `update_time`     DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  `deleted`         TINYINT      NOT NULL DEFAULT 0,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_order_number` (`order_number`),
  KEY `idx_status_retry` (`status`, `next_retry_time`)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '下单事件发件箱（分片 0-0）';

-- ---------- ds_0 的分片 1..3：结构与 d_*_0 完全一致 ----------
CREATE TABLE IF NOT EXISTS `d_order_1` LIKE `d_order_0`;
CREATE TABLE IF NOT EXISTS `d_order_2` LIKE `d_order_0`;
CREATE TABLE IF NOT EXISTS `d_order_3` LIKE `d_order_0`;

CREATE TABLE IF NOT EXISTS `d_order_item_1` LIKE `d_order_item_0`;
CREATE TABLE IF NOT EXISTS `d_order_item_2` LIKE `d_order_item_0`;
CREATE TABLE IF NOT EXISTS `d_order_item_3` LIKE `d_order_item_0`;

CREATE TABLE IF NOT EXISTS `d_order_ticket_user_1` LIKE `d_order_ticket_user_0`;
CREATE TABLE IF NOT EXISTS `d_order_ticket_user_2` LIKE `d_order_ticket_user_0`;
CREATE TABLE IF NOT EXISTS `d_order_ticket_user_3` LIKE `d_order_ticket_user_0`;

CREATE TABLE IF NOT EXISTS `d_order_event_1` LIKE `d_order_event_0`;
CREATE TABLE IF NOT EXISTS `d_order_event_2` LIKE `d_order_event_0`;
CREATE TABLE IF NOT EXISTS `d_order_event_3` LIKE `d_order_event_0`;

-- ---------- ds_1：从 ds_0 复制全部 16 张分表 ----------
CREATE TABLE IF NOT EXISTS `ticket_order_1`.`d_order_0` LIKE `ticket_order_0`.`d_order_0`;
CREATE TABLE IF NOT EXISTS `ticket_order_1`.`d_order_1` LIKE `ticket_order_0`.`d_order_0`;
CREATE TABLE IF NOT EXISTS `ticket_order_1`.`d_order_2` LIKE `ticket_order_0`.`d_order_0`;
CREATE TABLE IF NOT EXISTS `ticket_order_1`.`d_order_3` LIKE `ticket_order_0`.`d_order_0`;

CREATE TABLE IF NOT EXISTS `ticket_order_1`.`d_order_item_0` LIKE `ticket_order_0`.`d_order_item_0`;
CREATE TABLE IF NOT EXISTS `ticket_order_1`.`d_order_item_1` LIKE `ticket_order_0`.`d_order_item_0`;
CREATE TABLE IF NOT EXISTS `ticket_order_1`.`d_order_item_2` LIKE `ticket_order_0`.`d_order_item_0`;
CREATE TABLE IF NOT EXISTS `ticket_order_1`.`d_order_item_3` LIKE `ticket_order_0`.`d_order_item_0`;

CREATE TABLE IF NOT EXISTS `ticket_order_1`.`d_order_ticket_user_0` LIKE `ticket_order_0`.`d_order_ticket_user_0`;
CREATE TABLE IF NOT EXISTS `ticket_order_1`.`d_order_ticket_user_1` LIKE `ticket_order_0`.`d_order_ticket_user_0`;
CREATE TABLE IF NOT EXISTS `ticket_order_1`.`d_order_ticket_user_2` LIKE `ticket_order_0`.`d_order_ticket_user_0`;
CREATE TABLE IF NOT EXISTS `ticket_order_1`.`d_order_ticket_user_3` LIKE `ticket_order_0`.`d_order_ticket_user_0`;

CREATE TABLE IF NOT EXISTS `ticket_order_1`.`d_order_event_0` LIKE `ticket_order_0`.`d_order_event_0`;
CREATE TABLE IF NOT EXISTS `ticket_order_1`.`d_order_event_1` LIKE `ticket_order_0`.`d_order_event_0`;
CREATE TABLE IF NOT EXISTS `ticket_order_1`.`d_order_event_2` LIKE `ticket_order_0`.`d_order_event_0`;
CREATE TABLE IF NOT EXISTS `ticket_order_1`.`d_order_event_3` LIKE `ticket_order_0`.`d_order_event_0`;

-- ---------- 自检：8 个分片的行数分布（按需手工执行）----------
-- SELECT 'ds_0.d_order_0' AS shard, COUNT(*) FROM ticket_order_0.d_order_0
-- UNION ALL SELECT 'ds_0.d_order_1', COUNT(*) FROM ticket_order_0.d_order_1
-- UNION ALL SELECT 'ds_0.d_order_2', COUNT(*) FROM ticket_order_0.d_order_2
-- UNION ALL SELECT 'ds_0.d_order_3', COUNT(*) FROM ticket_order_0.d_order_3
-- UNION ALL SELECT 'ds_1.d_order_0', COUNT(*) FROM ticket_order_1.d_order_0
-- UNION ALL SELECT 'ds_1.d_order_1', COUNT(*) FROM ticket_order_1.d_order_1
-- UNION ALL SELECT 'ds_1.d_order_2', COUNT(*) FROM ticket_order_1.d_order_2
-- UNION ALL SELECT 'ds_1.d_order_3', COUNT(*) FROM ticket_order_1.d_order_3;
