SET NAMES utf8mb4;

-- ============================================================
-- Ticket-System 交易库（ticket_order_0/1）：订单分片（2 库 × 4 表）+ 票务单表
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
-- 明细表 / 购票人快照表 / 退款台账等只带 order_number，基因相同 ⇒ 与主表物理同位（不依赖 ShardingSphere 绑定表，
-- 因为各表的分片列不同，声明绑定会因规则不一致被拒绝）。
--
-- 分片表只在 ds_0 里写一份 DDL，其余用 CREATE TABLE ... LIKE 复制；
-- 票务/限购/风控/核销等单表只在 ticket_order_0 创建，由 !SINGLE 规则路由到 ds_0，通过订单任务和票务申请衔接两个本地事务；
-- 重复执行安全（IF NOT EXISTS / INSERT IGNORE，不删数据）。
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
  `issue_next_attempt_at` DATETIME(3) NULL COMMENT '待出票或认领租约到期时间',
  `pay_time`      DATETIME      NULL COMMENT '支付时间',
  `cancel_time`   DATETIME      NULL COMMENT '取消时间',
  `refunded_amount` DECIMAL(10,2) NOT NULL DEFAULT 0 COMMENT '累计已退款金额（净退款，不含手续费）',
  `refunded_ticket_count` INT NOT NULL DEFAULT 0 COMMENT '累计已退款票数',
  `change_supplement_amount` DECIMAL(10,2) NOT NULL DEFAULT 0 COMMENT '改签补款累计成功金额',
  `change_refund_amount` DECIMAL(10,2) NOT NULL DEFAULT 0 COMMENT '改签退差累计成功金额',
  `version`       INT           NOT NULL DEFAULT 0 COMMENT '乐观锁版本',
  `create_time`   DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `update_time`   DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  `deleted`       TINYINT       NOT NULL DEFAULT 0,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_order_number` (`order_number`),
  UNIQUE KEY `uk_user_client_token` (`user_id`, `client_token`),
  KEY `idx_user_create` (`user_id`, `create_time`),
  KEY idx_issue_due (status, issue_next_attempt_at, order_number),
  KEY idx_paid_scan (status, pay_time, order_number),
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

-- ---------- 订单退款台账模板（ds_0.d_order_refund_ledger_0）----------
-- 与订单主表同分片；每成功一张票的退款记一行，ticket_refund_no 唯一保证票务补单重试幂等。
CREATE TABLE IF NOT EXISTS `d_order_refund_ledger_0` (
  `id`              BIGINT        NOT NULL,
  `order_number`    VARCHAR(64)   NOT NULL COMMENT '业务订单号（分片基因）',
  `ticket_refund_no` VARCHAR(64)  NOT NULL COMMENT '票务退款请求号（幂等键）',
  `ledger_type`     VARCHAR(32)   NOT NULL DEFAULT 'TICKET_REFUND' COMMENT '台账类型：TICKET_REFUND/CHANGE_SUPPLEMENT/CHANGE_REFUND',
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

-- ============================================================
-- 票务单表（原 ticket_ticket 库并入 ticket_order_0，与订单分片表同库，本地事务可同时写两类表）
-- 电子票、实名限购额度、风控、核销、退改签；表结构与种子数据保持原样
-- ============================================================
USE `ticket_order_0`;

-- ---------- 电子票 ----------
CREATE TABLE IF NOT EXISTS `d_ticket` (
  `id`             BIGINT        NOT NULL COMMENT '雪花ID',
  `ticket_code`    VARCHAR(32)   NOT NULL COMMENT '随机票码（16位 Crockford Base32，不含个人信息）',
  `order_number`   VARCHAR(64)   NOT NULL COMMENT '所属订单号',
  `ticket_user_id` BIGINT        NOT NULL COMMENT '订单内购票人ID（出票幂等键的一部分）',
  `user_id`        BIGINT        NOT NULL COMMENT '下单账号ID',
  `program_id`     BIGINT        NOT NULL COMMENT '节目ID',
  `show_time_id`   BIGINT        NOT NULL COMMENT '当前有效场次ID（改签后更新）',
  `category_id`    BIGINT        NOT NULL COMMENT '当前有效票档ID',
  `category_name`  VARCHAR(50)   NOT NULL DEFAULT '' COMMENT '票档名称快照',
  `program_title`  VARCHAR(200)  NOT NULL DEFAULT '' COMMENT '节目名称快照',
  `venue_name`     VARCHAR(100)  NOT NULL DEFAULT '' COMMENT '场馆快照',
  `show_time`      DATETIME      NOT NULL COMMENT '当前场次开演时间（改签后更新）',
  `seat_no`        VARCHAR(32)   NULL DEFAULT NULL COMMENT '当前座位号（无座票为 NULL）',
  `seat_info`      VARCHAR(100)  NOT NULL DEFAULT '' COMMENT '当前座位展示信息',
  `price`          DECIMAL(10,2) NOT NULL COMMENT '单张票价（退款与改签同价校验基准）',
  `holder_name`    VARCHAR(50)   NOT NULL DEFAULT '' COMMENT '观演人姓名',
  `id_type`        TINYINT       NOT NULL DEFAULT 1 COMMENT '证件类型：1身份证 2护照 3港澳通行证',
  `id_last4`       VARCHAR(4)    NOT NULL DEFAULT '' COMMENT '证件号后4位（核销实名比对）',
  `id_hash`        VARCHAR(64)   NULL DEFAULT NULL COMMENT '证件号 HMAC-SHA256，历史回填票可为空',
  `status`         TINYINT       NOT NULL DEFAULT 1 COMMENT '1可入场 2已核销 3退款中 4已退款',
  `change_count`   TINYINT       NOT NULL DEFAULT 0 COMMENT '已改签次数（每张票最多1次）',
  `issued_at`      DATETIME      NOT NULL COMMENT '出票时间',
  `used_at`        DATETIME      NULL DEFAULT NULL COMMENT '最近一次核销时间（撤销后清空）',
  `refunded_at`    DATETIME      NULL DEFAULT NULL COMMENT '退款成功时间',
  `version`        INT           NOT NULL DEFAULT 0 COMMENT '乐观锁版本',
  `create_time`    DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `update_time`    DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  `deleted`        TINYINT       NOT NULL DEFAULT 0,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_ticket_code` (`ticket_code`),
  UNIQUE KEY `uk_order_ticket_user` (`order_number`, `ticket_user_id`),
  KEY `idx_user_show_time` (`user_id`, `show_time`),
  KEY `idx_user_status_show` (`user_id`, `status`, `show_time`),
  KEY `idx_order_number` (`order_number`),
  KEY `idx_show_status` (`show_time_id`, `status`)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '电子票';

-- ---------- 实名限购额度占用（每张票一行） ----------
CREATE TABLE IF NOT EXISTS `d_ticket_quota_holder` (
  `id`             BIGINT       NOT NULL COMMENT '雪花ID',
  `order_number`   VARCHAR(64)  NOT NULL COMMENT '占用额度的订单号',
  `ticket_user_id` BIGINT       NOT NULL COMMENT '购票人ID',
  `user_id`        BIGINT       NOT NULL COMMENT '下单账号ID',
  `program_id`     BIGINT       NOT NULL COMMENT '节目ID',
  `show_time_id`   BIGINT       NOT NULL COMMENT '当前占用额度的场次ID（改签时迁移）',
  `holder_name`    VARCHAR(50)  NOT NULL DEFAULT '' COMMENT '观演人姓名',
  `id_type`        TINYINT      NOT NULL DEFAULT 1 COMMENT '证件类型',
  `id_last4`       VARCHAR(4)   NOT NULL DEFAULT '' COMMENT '证件号后4位',
  `id_hash`        VARCHAR(64)  NOT NULL COMMENT '证件号 HMAC-SHA256（限购唯一依据）',
  `state`          TINYINT      NOT NULL DEFAULT 1 COMMENT '1预占(HELD) 2已确认(CONFIRMED) 3已释放(RELEASED)',
  `expire_at`      DATETIME     NULL DEFAULT NULL COMMENT '预占过期时间（释放后清空）',
  `version`        INT          NOT NULL DEFAULT 0,
  `create_time`    DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `update_time`    DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  `deleted`        TINYINT      NOT NULL DEFAULT 0,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_order_ticket_user` (`order_number`, `ticket_user_id`),
  KEY `idx_state_expire` (`state`, `expire_at`),
  KEY `idx_show_user` (`show_time_id`, `user_id`, `state`),
  KEY `idx_show_id_hash` (`show_time_id`, `id_hash`, `state`)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '实名限购额度占用';

-- ---------- 账号维度额度计数器（并发扣减必须原子） ----------
CREATE TABLE IF NOT EXISTS `d_ticket_quota_account` (
  `show_time_id` BIGINT   NOT NULL,
  `user_id`      BIGINT   NOT NULL,
  `used_count`   INT      NOT NULL DEFAULT 0 COMMENT 'HELD + CONFIRMED 的票数',
  `version`      INT      NOT NULL DEFAULT 0,
  `create_time`  DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `update_time`  DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`show_time_id`, `user_id`)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '场次+账号额度计数';

-- ---------- 证件维度额度计数器 ----------
CREATE TABLE IF NOT EXISTS `d_ticket_quota_identity` (
  `show_time_id` BIGINT      NOT NULL,
  `id_hash`      VARCHAR(64) NOT NULL,
  `used_count`   INT         NOT NULL DEFAULT 0 COMMENT 'HELD + CONFIRMED 的票数',
  `version`      INT         NOT NULL DEFAULT 0,
  `create_time`  DATETIME    NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `update_time`  DATETIME    NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`show_time_id`, `id_hash`)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '场次+证件额度计数';

-- ---------- 节目级限购/核销时间窗覆盖（无记录则用全局默认） ----------
CREATE TABLE IF NOT EXISTS `d_ticket_purchase_rule` (
  `program_id`           BIGINT   NOT NULL,
  `max_per_account`      INT      NULL DEFAULT NULL COMMENT '每账号每场限购，NULL 用全局默认',
  `max_per_id`           INT      NULL DEFAULT NULL COMMENT '每证件每场限购，NULL 用全局默认',
  `verify_early_minutes` INT      NULL DEFAULT NULL COMMENT '开演前多少分钟开始可核销',
  `verify_late_minutes`  INT      NULL DEFAULT NULL COMMENT '开演后多少分钟内仍可核销',
  `create_time`          DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `update_time`          DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`program_id`)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '节目级购票与核销规则';

-- ---------- 风控规则 ----------
CREATE TABLE IF NOT EXISTS `d_risk_rule` (
  `id`          BIGINT       NOT NULL,
  `rule_code`   VARCHAR(64)  NOT NULL COMMENT '规则编码',
  `rule_name`   VARCHAR(100) NOT NULL COMMENT '规则名称',
  `rule_type`   VARCHAR(32)  NOT NULL COMMENT '规则类型：NEW_ACCOUNT_LARGE_QUANTITY/IP_ORDER_VELOCITY/DEVICE_ACCOUNT_COUNT/ID_ACCOUNT_COUNT',
  `params_json` TEXT         NOT NULL COMMENT '规则参数 JSON',
  `action`      VARCHAR(16)  NOT NULL COMMENT '命中动作：ALLOW/CHALLENGE/REJECT',
  `priority`    INT          NOT NULL DEFAULT 100 COMMENT '优先级，数值越小越先评估',
  `enabled`     TINYINT      NOT NULL DEFAULT 1,
  `description` VARCHAR(255) NOT NULL DEFAULT '',
  `create_time` DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `update_time` DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  `deleted`     TINYINT      NOT NULL DEFAULT 0,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_rule_code` (`rule_code`),
  KEY `idx_enabled_priority` (`enabled`, `priority`)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '风控规则';

-- ---------- 风控黑名单 ----------
CREATE TABLE IF NOT EXISTS `d_risk_blacklist` (
  `id`            BIGINT       NOT NULL,
  `subject_type`  VARCHAR(16)  NOT NULL COMMENT 'USER/DEVICE/IP/ID',
  `subject_value` VARCHAR(128) NOT NULL COMMENT '用户ID/设备哈希/IP/证件哈希',
  `reason`        VARCHAR(255) NOT NULL DEFAULT '',
  `expire_at`     DATETIME     NULL DEFAULT NULL COMMENT '为空表示永久',
  `enabled`       TINYINT      NOT NULL DEFAULT 1,
  `create_time`   DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `update_time`   DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  `deleted`       TINYINT      NOT NULL DEFAULT 0,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_subject` (`subject_type`, `subject_value`),
  KEY `idx_subject_enabled` (`subject_type`, `enabled`)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '风控黑名单';

-- ---------- 风控决策记录 ----------
CREATE TABLE IF NOT EXISTS `d_risk_decision` (
  `id`               BIGINT        NOT NULL,
  `order_number`     VARCHAR(64)   NOT NULL COMMENT '本次下单生成的订单号（未落单也保留审计）',
  `user_id`          BIGINT        NOT NULL,
  `decision`         VARCHAR(16)   NOT NULL COMMENT 'ALLOW/CHALLENGE/REJECT',
  `rule_hits`        VARCHAR(1000) NOT NULL DEFAULT '' COMMENT '命中规则明细 JSON',
  `client_ip`        VARCHAR(64)   NOT NULL DEFAULT '',
  `device_hash`      VARCHAR(64)   NULL DEFAULT NULL COMMENT '匿名设备ID哈希',
  `captcha_verified` TINYINT       NOT NULL DEFAULT 0 COMMENT '本次是否通过图形验证码',
  `create_time`      DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  KEY `idx_user_time` (`user_id`, `create_time`),
  KEY `idx_ip_time` (`client_ip`, `create_time`),
  KEY `idx_device_time` (`device_hash`, `create_time`),
  KEY `idx_order_number` (`order_number`)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '风控决策审计';

-- ---------- 核销记录 ----------
CREATE TABLE IF NOT EXISTS `d_ticket_verify_log` (
  `id`             BIGINT       NOT NULL,
  `ticket_id`      BIGINT       NULL DEFAULT NULL COMMENT '票不存在时为 NULL',
  `ticket_code`    VARCHAR(32)  NOT NULL DEFAULT '',
  `order_number`   VARCHAR(64)  NOT NULL DEFAULT '',
  `operator_id`    BIGINT       NOT NULL COMMENT '核销/撤销操作员',
  `action`         TINYINT      NOT NULL COMMENT '1核销 2撤销',
  `result`         VARCHAR(32)  NOT NULL COMMENT 'SUCCESS/ALREADY_USED/ID_MISMATCH/OUT_OF_WINDOW/NO_PERMISSION/NOT_FOUND/REVERSED',
  `failure_code`   VARCHAR(32)  NOT NULL DEFAULT '',
  `reason`         VARCHAR(255) NOT NULL DEFAULT '' COMMENT '撤销原因等',
  `related_log_id` BIGINT       NULL DEFAULT NULL COMMENT '撤销关联的原核销记录',
  `client_ip`      VARCHAR(64)  NOT NULL DEFAULT '',
  `create_time`    DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  KEY `idx_ticket_time` (`ticket_id`, `create_time`),
  KEY `idx_ticket_code_time` (`ticket_code`, `create_time`),
  KEY `idx_operator_time` (`operator_id`, `create_time`),
  KEY `idx_create_time` (`create_time`)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '核销记录与审计';

-- ---------- 核销员场次/节目授权 ----------
CREATE TABLE IF NOT EXISTS `d_ticket_verifier_assignment` (
  `id`           BIGINT   NOT NULL,
  `user_id`      BIGINT   NOT NULL COMMENT '核销员/管理员用户ID',
  `program_id`   BIGINT   NOT NULL DEFAULT 0 COMMENT '按节目授权，0 表示不限定',
  `show_time_id` BIGINT   NOT NULL DEFAULT 0 COMMENT '按场次授权，0 表示不限定',
  `enabled`      TINYINT  NOT NULL DEFAULT 1,
  `created_by`   BIGINT   NOT NULL COMMENT '授权操作人',
  `create_time`  DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `update_time`  DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  `deleted`      TINYINT  NOT NULL DEFAULT 0,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_user_scope` (`user_id`, `program_id`, `show_time_id`),
  KEY `idx_user_enabled` (`user_id`, `enabled`)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '核销员授权';

-- ---------- 退款申请 ----------
CREATE TABLE IF NOT EXISTS `d_ticket_refund` (
  `id`             BIGINT        NOT NULL,
  `refund_no`      VARCHAR(64)   NOT NULL COMMENT '退款请求号（支付服务按它幂等）',
  `refund_type`    TINYINT       NOT NULL DEFAULT 1 COMMENT '1票级退票 2出票失败整单退款',
  `ticket_id`      BIGINT        NULL DEFAULT NULL COMMENT '票级退票对应票ID；出票失败退款为空',
  `ticket_code`    VARCHAR(32)   NOT NULL DEFAULT '',
  `order_number`   VARCHAR(64)   NOT NULL,
  `user_id`        BIGINT        NOT NULL,
  `paid_amount`    DECIMAL(10,2) NOT NULL COMMENT '该票/整单实付金额',
  `fee_amount`     DECIMAL(10,2) NOT NULL DEFAULT 0 COMMENT '手续费',
  `refund_amount`  DECIMAL(10,2) NOT NULL COMMENT '实际退款金额 = 实付 - 手续费',
  `fee_rate`       DECIMAL(6,4)  NOT NULL DEFAULT 0 COMMENT '手续费率快照',
  `status`         TINYINT       NOT NULL DEFAULT 1 COMMENT '1处理中 2成功 3失败(已回滚)',
  `reason`         VARCHAR(255)  NOT NULL DEFAULT '',
  `fail_reason`    VARCHAR(255)  NOT NULL DEFAULT '',
  `retry_count`    INT           NOT NULL DEFAULT 0,
  `next_attempt_at` DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  `completed_at`   DATETIME      NULL DEFAULT NULL,
  `create_time`    DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `update_time`    DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_refund_no` (`refund_no`),
  KEY `idx_ticket` (`ticket_id`),
  KEY `idx_order_number` (`order_number`),
  KEY `idx_status_attempt` (`status`, `next_attempt_at`)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '电子票退款申请与重试任务';

-- ---------- 改签申请 ----------
CREATE TABLE IF NOT EXISTS `d_ticket_change` (
  `id`               BIGINT        NOT NULL,
  `change_no`        VARCHAR(64)   NOT NULL COMMENT '改签请求号',
  `ticket_id`        BIGINT        NOT NULL,
  `ticket_code`      VARCHAR(32)   NOT NULL,
  `order_number`     VARCHAR(64)   NOT NULL,
  `user_id`          BIGINT        NOT NULL,
  `program_id`       BIGINT        NOT NULL,
  `from_show_time_id` BIGINT       NOT NULL,
  `to_show_time_id`  BIGINT        NOT NULL,
  `from_category_id` BIGINT        NOT NULL,
  `to_category_id`   BIGINT        NOT NULL,
  `from_category_name` VARCHAR(50) NOT NULL DEFAULT '',
  `to_category_name` VARCHAR(50)   NOT NULL DEFAULT '',
  `from_show_time`   DATETIME      NOT NULL,
  `to_show_time`     DATETIME      NOT NULL,
  `from_seat_no`     VARCHAR(32)   NULL DEFAULT NULL,
  `to_seat_no`       VARCHAR(32)   NULL DEFAULT NULL,
  `from_seat_info`   VARCHAR(100)  NOT NULL DEFAULT '',
  `to_seat_info`     VARCHAR(100)  NOT NULL DEFAULT '',
  `from_price`       DECIMAL(10,2) NOT NULL DEFAULT 0 COMMENT '改签前票面价',
  `to_price`         DECIMAL(10,2) NOT NULL DEFAULT 0 COMMENT '目标票面价',
  `price_diff`       DECIMAL(10,2) NOT NULL DEFAULT 0 COMMENT '票价差=目标价-当前价，正数需补款、负数应退差',
  `pay_channel`      VARCHAR(20)   NOT NULL DEFAULT '' COMMENT '改签补款支付渠道',
  `pay_bill_no`      VARCHAR(64)   NULL DEFAULT NULL COMMENT '改签差价支付单业务号',
  `pay_expire_at`    DATETIME      NULL DEFAULT NULL COMMENT '补款截止时间',
  `paid_time`        DATETIME      NULL DEFAULT NULL COMMENT '补款确认时间',
  `refund_request_no` VARCHAR(64)  NULL DEFAULT NULL COMMENT '改签退差或迟到支付退款请求号',
  `refund_purpose`   VARCHAR(20)   NOT NULL DEFAULT '' COMMENT '退款用途：CHANGE_REFUND/LATE_PAYMENT',
  `refund_status`    TINYINT       NOT NULL DEFAULT 0 COMMENT '0未发起 1处理中 2成功 3失败',
  `refund_fail_reason` VARCHAR(255) NOT NULL DEFAULT '',
  `status`           TINYINT       NOT NULL DEFAULT 1 COMMENT '1处理中 2成功 3失败/已取消 4待补款',
  `fail_reason`      VARCHAR(255)  NOT NULL DEFAULT '',
  `retry_count`      INT           NOT NULL DEFAULT 0,
  `next_attempt_at`  DATETIME(3)   NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  `completed_at`     DATETIME      NULL DEFAULT NULL,
  `create_time`      DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `update_time`      DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_change_no` (`change_no`),
  KEY `idx_ticket` (`ticket_id`),
  KEY `idx_status_attempt` (`status`, `next_attempt_at`),
  KEY `idx_refund_due` (`refund_status`, `next_attempt_at`)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '电子票改签申请与重试任务';

-- ---------- 默认风控规则 ----------
INSERT IGNORE INTO `d_risk_rule`
(`id`, `rule_code`, `rule_name`, `rule_type`, `params_json`, `action`, `priority`, `enabled`, `description`) VALUES
(900001, 'NEW_ACCOUNT_LARGE_QUANTITY', '新账号大额下单', 'NEW_ACCOUNT_LARGE_QUANTITY',
 '{"accountAgeDays":7,"minQuantity":4}', 'CHALLENGE', 100, 1, '注册不满 7 天的账号单笔购买 4 张及以上时要求验证码'),
(900002, 'IP_ORDER_VELOCITY', '同IP下单过频', 'IP_ORDER_VELOCITY',
 '{"windowMinutes":10,"maxAttempts":20}', 'CHALLENGE', 110, 1, '同一 IP 10 分钟内下单超过 20 次时要求验证码'),
(900003, 'DEVICE_ACCOUNT_COUNT', '设备关联账号过多', 'DEVICE_ACCOUNT_COUNT',
 '{"windowHours":24,"maxAccounts":5}', 'REJECT', 120, 1, '同一设备 24 小时内关联 5 个及以上账号下单时拒绝'),
(900004, 'ID_ACCOUNT_COUNT', '证件关联账号过多', 'ID_ACCOUNT_COUNT',
 '{"windowHours":24,"maxAccounts":3}', 'REJECT', 130, 1, '同一证件 24 小时内关联 3 个及以上账号下单时拒绝');

-- ---------- 通知事件发件箱 ----------
-- 业务状态与事件同事务写入，relay 按 claim_token 抢占后投递 RabbitMQ；
-- 发布确认成功置 SENT，失败按退避重试；重复投递由通知服务 event_id 唯一索引幂等。
CREATE TABLE IF NOT EXISTS `d_trade_notification_outbox` (
  `id`             BIGINT       NOT NULL COMMENT '雪花ID',
  `event_id`       VARCHAR(128) NOT NULL COMMENT '事件幂等键（业务号生成）',
  `event_type`     VARCHAR(64)  NOT NULL COMMENT '事件类型',
  `user_id`        BIGINT       NOT NULL COMMENT '接收用户',
  `order_number`   VARCHAR(64)  NOT NULL DEFAULT '' COMMENT '关联订单号',
  `message_json`   MEDIUMTEXT   NOT NULL COMMENT '完整通知消息 JSON',
  `status`         TINYINT      NOT NULL DEFAULT 0 COMMENT '0待投递 1已投递',
  `attempts`       INT          NOT NULL DEFAULT 0 COMMENT '已投递尝试次数',
  `next_retry_at`  DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3) COMMENT '下次可投递时间',
  `claim_token`    VARCHAR(64)  NULL DEFAULT NULL COMMENT '多实例抢占令牌',
  `last_error`     VARCHAR(512) NULL DEFAULT NULL COMMENT '最近一次投递失败原因',
  `create_time`    DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  `sent_at`        DATETIME(3)  NULL DEFAULT NULL,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_event_id` (`event_id`),
  KEY `idx_status_next` (`status`, `next_retry_at`),
  KEY `idx_order_number` (`order_number`)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '通知事件发件箱';
