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
  `show_time_id` BIGINT NULL,
  `expire_at` DATETIME NULL,
  `show_time`     DATETIME      NULL COMMENT '开演时间快照',
  `total_amount`  DECIMAL(10,2) NOT NULL COMMENT '订单总额',
  `status`        TINYINT       NOT NULL DEFAULT 1 COMMENT '1待支付 2已取消 3已支付 4已退款 5部分退款',
  `pay_time`      DATETIME      NULL COMMENT '支付时间',
  `cancel_time`   DATETIME      NULL COMMENT '取消时间',
  `refunded_amount` DECIMAL(10,2) NOT NULL DEFAULT 0 COMMENT '累计已退款金额（净退款，不含手续费）',
  `refunded_ticket_count` INT NOT NULL DEFAULT 0 COMMENT '累计已退款票数',
  `version`       INT           NOT NULL DEFAULT 0 COMMENT '乐观锁版本',
  `create_time`   DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `update_time`   DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  `deleted`       TINYINT       NOT NULL DEFAULT 0,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_order_number` (`order_number`),
  UNIQUE KEY `uk_user_client_token` (`user_id`, `client_token`),
  KEY `idx_user_create` (`user_id`, `create_time`),
  KEY `idx_status_expire` (`status`, `expire_at`, `order_number`),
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
  `seat_no`        VARCHAR(32)  NULL DEFAULT NULL COMMENT '座位号（改签/退票库存操作用，无座票为空）',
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
  `status`          TINYINT      NOT NULL DEFAULT 0 COMMENT '0待投递 1已投递 2已消费 3已判死 4本地已落单待投递',
  `retry_count`     INT          NOT NULL DEFAULT 0 COMMENT '投递失败次数',
  `next_retry_time` DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '下一次巡检/重投时间',
  `last_error`      VARCHAR(500) NULL DEFAULT NULL COMMENT '最近一次失败原因',
  `claim_token`     CHAR(36) NULL COMMENT '当前投递认领凭证',
  `create_time`     DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `update_time`     DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  `deleted`         TINYINT      NOT NULL DEFAULT 0,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_order_number` (`order_number`),
  KEY `idx_status_retry` (`status`, `next_retry_time`)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '下单事件发件箱（分片 0-0）';

-- ---------- 支付成功发件箱模板（ds_0.d_order_paid_event_0）----------
-- 与订单主表同分片，支付成功与事件在同一事务写入；票务服务消费后出票，失败由定时补票兜底。
CREATE TABLE IF NOT EXISTS `d_order_paid_event_0` (
  `id`              BIGINT       NOT NULL,
  `order_number`    VARCHAR(64)  NOT NULL COMMENT '业务订单号（分片基因，同一订单只允许一行）',
  `event_id`        VARCHAR(64)  NOT NULL COMMENT '事件ID（日志追踪用）',
  `payload`         MEDIUMTEXT   NOT NULL COMMENT '支付成功事件 JSON（订单与购票人快照）',
  `status`          TINYINT      NOT NULL DEFAULT 0 COMMENT '0待投递 1已投递',
  `retry_count`     INT          NOT NULL DEFAULT 0 COMMENT '投递失败次数',
  `next_retry_time` DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '下一次巡检/重投时间',
  `last_error`      VARCHAR(500) NULL DEFAULT NULL COMMENT '最近一次失败原因',
  `claim_token`     CHAR(36) NULL COMMENT '当前投递认领凭证',
  `create_time`     DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `update_time`     DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  `deleted`         TINYINT      NOT NULL DEFAULT 0,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_order_number` (`order_number`),
  KEY `idx_status_retry` (`status`, `next_retry_time`)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '支付成功发件箱（分片 0-0）';

-- ---------- 订单退款台账模板（ds_0.d_order_refund_ledger_0）----------
-- 与订单主表同分片；每成功一张票的退款记一行，ticket_refund_no 唯一保证票务补单重试幂等。
CREATE TABLE IF NOT EXISTS `d_order_refund_ledger_0` (
  `id`              BIGINT        NOT NULL,
  `order_number`    VARCHAR(64)   NOT NULL COMMENT '业务订单号（分片基因）',
  `ticket_refund_no` VARCHAR(64)  NOT NULL COMMENT '票务退款请求号（幂等键）',
  `ticket_id`       BIGINT        NOT NULL,
  `ticket_code`     VARCHAR(32)   NOT NULL,
  `refund_amount`   DECIMAL(10,2) NOT NULL COMMENT '实际退款金额',
  `fee_amount`      DECIMAL(10,2) NOT NULL DEFAULT 0 COMMENT '手续费',
  `refunded_at`     DATETIME      NOT NULL,
  `create_time`     DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `update_time`     DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  `deleted`         TINYINT       NOT NULL DEFAULT 0,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_ticket_refund_no` (`ticket_refund_no`),
  KEY `idx_order_number` (`order_number`)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '订单退款台账（分片 0-0）';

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

CREATE TABLE IF NOT EXISTS `d_order_paid_event_1` LIKE `d_order_paid_event_0`;
CREATE TABLE IF NOT EXISTS `d_order_paid_event_2` LIKE `d_order_paid_event_0`;
CREATE TABLE IF NOT EXISTS `d_order_paid_event_3` LIKE `d_order_paid_event_0`;

CREATE TABLE IF NOT EXISTS `d_order_refund_ledger_1` LIKE `d_order_refund_ledger_0`;
CREATE TABLE IF NOT EXISTS `d_order_refund_ledger_2` LIKE `d_order_refund_ledger_0`;
CREATE TABLE IF NOT EXISTS `d_order_refund_ledger_3` LIKE `d_order_refund_ledger_0`;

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

CREATE TABLE IF NOT EXISTS `ticket_order_1`.`d_order_paid_event_0` LIKE `ticket_order_0`.`d_order_paid_event_0`;
CREATE TABLE IF NOT EXISTS `ticket_order_1`.`d_order_paid_event_1` LIKE `ticket_order_0`.`d_order_paid_event_0`;
CREATE TABLE IF NOT EXISTS `ticket_order_1`.`d_order_paid_event_2` LIKE `ticket_order_0`.`d_order_paid_event_0`;
CREATE TABLE IF NOT EXISTS `ticket_order_1`.`d_order_paid_event_3` LIKE `ticket_order_0`.`d_order_paid_event_0`;

CREATE TABLE IF NOT EXISTS `ticket_order_1`.`d_order_refund_ledger_0` LIKE `ticket_order_0`.`d_order_refund_ledger_0`;
CREATE TABLE IF NOT EXISTS `ticket_order_1`.`d_order_refund_ledger_1` LIKE `ticket_order_0`.`d_order_refund_ledger_0`;
CREATE TABLE IF NOT EXISTS `ticket_order_1`.`d_order_refund_ledger_2` LIKE `ticket_order_0`.`d_order_refund_ledger_0`;
CREATE TABLE IF NOT EXISTS `ticket_order_1`.`d_order_refund_ledger_3` LIKE `ticket_order_0`.`d_order_refund_ledger_0`;

-- ---------- 自检：8 个分片的行数分布（按需手工执行）----------
-- SELECT 'ds_0.d_order_0' AS shard, COUNT(*) FROM ticket_order_0.d_order_0
-- UNION ALL SELECT 'ds_0.d_order_1', COUNT(*) FROM ticket_order_0.d_order_1
-- UNION ALL SELECT 'ds_0.d_order_2', COUNT(*) FROM ticket_order_0.d_order_2
-- UNION ALL SELECT 'ds_0.d_order_3', COUNT(*) FROM ticket_order_0.d_order_3
-- UNION ALL SELECT 'ds_1.d_order_0', COUNT(*) FROM ticket_order_1.d_order_0
-- UNION ALL SELECT 'ds_1.d_order_1', COUNT(*) FROM ticket_order_1.d_order_1
-- UNION ALL SELECT 'ds_1.d_order_2', COUNT(*) FROM ticket_order_1.d_order_2
-- UNION ALL SELECT 'ds_1.d_order_3', COUNT(*) FROM ticket_order_1.d_order_3;

-- ============================================================
-- 三方对账结果表 d_reconcile_record（库存-订单-支付）
-- 与 d_order 同分片规则：按 order_number 末 4 位基因路由到同一个物理库/表，
-- 因此“某个订单的对账记录”和“订单行”物理同位，按订单号点查不会跨分片。
--
-- 一单一次扫描可以产生多条记录（每类问题一条）；checked_at 是扫描批次时间，
-- 唯一键 (order_number, type, checked_at) 保证同一批次重复扫描幂等，
-- 不同批次保留历史，便于判断问题是新出现还是一直没修。
-- 只追加不更新：对账结论是对历史事实的快照，事后改写会让问题无法追溯。
-- ============================================================
USE `ticket_order_0`;

CREATE TABLE IF NOT EXISTS `d_reconcile_record_0` (
  `id`           BIGINT       NOT NULL COMMENT '雪花ID',
  `order_number` VARCHAR(64)  NOT NULL COMMENT '业务订单号（分片基因，末 4 位 = user_id % 10000）',
  `type`         VARCHAR(32)  NOT NULL COMMENT '发现项类型：MISSING_DEDUCT/MISSING_RELEASE/PAY_BILL_MISSING/PAY_STATUS_MISMATCH/AMOUNT_MISMATCH/UNKNOWN',
  `severity`     VARCHAR(16)  NOT NULL COMMENT '级别：ERROR/WARN/INFO',
  `detail`       VARCHAR(500) NOT NULL DEFAULT '' COMMENT '中文说明，供人工核对',
  `checked_at`   DATETIME     NOT NULL COMMENT '对账批次时间',
  `create_time`  DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `update_time`  DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  `deleted`      TINYINT      NOT NULL DEFAULT 0,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_order_type_checked` (`order_number`, `type`, `checked_at`),
  KEY `idx_checked_at` (`checked_at`)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '三方对账结果（分片 0-0）';

-- ds_0 的分片 1..3
CREATE TABLE IF NOT EXISTS `d_reconcile_record_1` LIKE `d_reconcile_record_0`;
CREATE TABLE IF NOT EXISTS `d_reconcile_record_2` LIKE `d_reconcile_record_0`;
CREATE TABLE IF NOT EXISTS `d_reconcile_record_3` LIKE `d_reconcile_record_0`;

-- ds_1：复制全部 4 张对账分表
CREATE TABLE IF NOT EXISTS `ticket_order_1`.`d_reconcile_record_0` LIKE `ticket_order_0`.`d_reconcile_record_0`;
CREATE TABLE IF NOT EXISTS `ticket_order_1`.`d_reconcile_record_1` LIKE `ticket_order_0`.`d_reconcile_record_0`;
CREATE TABLE IF NOT EXISTS `ticket_order_1`.`d_reconcile_record_2` LIKE `ticket_order_0`.`d_reconcile_record_0`;
CREATE TABLE IF NOT EXISTS `ticket_order_1`.`d_reconcile_record_3` LIKE `ticket_order_0`.`d_reconcile_record_0`;

CREATE TABLE IF NOT EXISTS `ticket_order_0`.`d_order_request_0` (
  order_number VARCHAR(64) NOT NULL,
  user_id BIGINT NOT NULL,
  client_token VARCHAR(64) NOT NULL,
  fingerprint CHAR(64) NOT NULL,
  command_json TEXT NOT NULL,
  state VARCHAR(16) NOT NULL,
  failure_code INT NULL,
  next_attempt_at DATETIME(3) NOT NULL,
  deadline_at DATETIME(3) NOT NULL,
  PRIMARY KEY (order_number),
  UNIQUE KEY uk_user_token (user_id, client_token),
  KEY idx_state_attempt (state, next_attempt_at, order_number)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS `ticket_order_0`.`d_order_request_1` LIKE `ticket_order_0`.`d_order_request_0`;
CREATE TABLE IF NOT EXISTS `ticket_order_0`.`d_order_request_2` LIKE `ticket_order_0`.`d_order_request_0`;
CREATE TABLE IF NOT EXISTS `ticket_order_0`.`d_order_request_3` LIKE `ticket_order_0`.`d_order_request_0`;
CREATE TABLE IF NOT EXISTS `ticket_order_1`.`d_order_request_0` LIKE `ticket_order_0`.`d_order_request_0`;
CREATE TABLE IF NOT EXISTS `ticket_order_1`.`d_order_request_1` LIKE `ticket_order_0`.`d_order_request_0`;
CREATE TABLE IF NOT EXISTS `ticket_order_1`.`d_order_request_2` LIKE `ticket_order_0`.`d_order_request_0`;
CREATE TABLE IF NOT EXISTS `ticket_order_1`.`d_order_request_3` LIKE `ticket_order_0`.`d_order_request_0`;
CREATE TABLE IF NOT EXISTS `ticket_order_0`.`d_order_stock_task_0` (
  order_number VARCHAR(64) NOT NULL,
  operation VARCHAR(12) NOT NULL,
  program_id BIGINT NOT NULL,
  category_id BIGINT NOT NULL,
  quantity INT NOT NULL,
  next_attempt_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  traceparent VARCHAR(55) NULL,
  PRIMARY KEY (order_number, operation),
  KEY idx_next_attempt (next_attempt_at, order_number)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS `ticket_order_0`.`d_order_stock_task_1` LIKE `ticket_order_0`.`d_order_stock_task_0`;
CREATE TABLE IF NOT EXISTS `ticket_order_0`.`d_order_stock_task_2` LIKE `ticket_order_0`.`d_order_stock_task_0`;
CREATE TABLE IF NOT EXISTS `ticket_order_0`.`d_order_stock_task_3` LIKE `ticket_order_0`.`d_order_stock_task_0`;
CREATE TABLE IF NOT EXISTS `ticket_order_1`.`d_order_stock_task_0` LIKE `ticket_order_0`.`d_order_stock_task_0`;
CREATE TABLE IF NOT EXISTS `ticket_order_1`.`d_order_stock_task_1` LIKE `ticket_order_0`.`d_order_stock_task_0`;
CREATE TABLE IF NOT EXISTS `ticket_order_1`.`d_order_stock_task_2` LIKE `ticket_order_0`.`d_order_stock_task_0`;
CREATE TABLE IF NOT EXISTS `ticket_order_1`.`d_order_stock_task_3` LIKE `ticket_order_0`.`d_order_stock_task_0`;
