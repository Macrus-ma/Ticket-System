-- ============================================================
-- Ticket-System 订单库：订单主表 + 明细 + 购票人快照
-- ============================================================
CREATE DATABASE IF NOT EXISTS `ticket_order` DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;
USE `ticket_order`;

DROP TABLE IF EXISTS `d_order`;
CREATE TABLE `d_order` (
  `id`            BIGINT        NOT NULL COMMENT '雪花ID',
  `order_number`  VARCHAR(64)   NOT NULL COMMENT '业务订单号（唯一）',
  `client_token`  VARCHAR(64)   NULL DEFAULT NULL COMMENT '客户端幂等键（唯一，可空）',
  `user_id`       BIGINT        NOT NULL COMMENT '下单用户',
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
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '订单主表';

DROP TABLE IF EXISTS `d_order_item`;
CREATE TABLE `d_order_item` (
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
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '订单票档明细';

DROP TABLE IF EXISTS `d_order_ticket_user`;
CREATE TABLE `d_order_ticket_user` (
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
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '订单购票人快照';

DROP TABLE IF EXISTS `d_order_event`;
CREATE TABLE `d_order_event` (
  `id`              BIGINT       NOT NULL,
  `order_number`    VARCHAR(64)  NOT NULL COMMENT '业务订单号（同一订单只允许一行）',
  `event_id`        VARCHAR(64)  NOT NULL COMMENT '事件ID（日志追踪用）',
  `payload`         MEDIUMTEXT   NOT NULL COMMENT '下单事件 JSON（含落库与判死补偿所需字段）',
  `status`          TINYINT      NOT NULL DEFAULT 0 COMMENT '0待投递 1已投递 2已消费 3已判死',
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
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '下单事件发件箱';

DROP TABLE IF EXISTS `d_order_paid_event`;
CREATE TABLE `d_order_paid_event` (
  `id`              BIGINT       NOT NULL,
  `order_number`    VARCHAR(64)  NOT NULL COMMENT '业务订单号（同一订单只允许一行）',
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
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '支付成功发件箱';

DROP TABLE IF EXISTS `d_order_refund_ledger`;
CREATE TABLE `d_order_refund_ledger` (
  `id`              BIGINT        NOT NULL,
  `order_number`    VARCHAR(64)   NOT NULL,
  `ticket_refund_no` VARCHAR(64)  NOT NULL,
  `ticket_id`       BIGINT        NOT NULL,
  `ticket_code`     VARCHAR(32)   NOT NULL,
  `refund_amount`   DECIMAL(10,2) NOT NULL,
  `fee_amount`      DECIMAL(10,2) NOT NULL DEFAULT 0,
  `refunded_at`     DATETIME      NOT NULL,
  `create_time`     DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `update_time`     DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  `deleted`         TINYINT       NOT NULL DEFAULT 0,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_ticket_refund_no` (`ticket_refund_no`),
  KEY `idx_order_number` (`order_number`)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '订单退款台账';

-- 三方对账结果表（single-db 模式）：与分片版字段一致，只是不分表。
-- 单库 profile 下对账落库失败会被应用层捕获不影响扫描，但补表后即可正常留存报告。
DROP TABLE IF EXISTS `d_reconcile_record`;
CREATE TABLE `d_reconcile_record` (
  `id`           BIGINT       NOT NULL,
  `order_number` VARCHAR(64)  NOT NULL COMMENT '业务订单号',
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
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '三方对账结果';

CREATE TABLE IF NOT EXISTS d_order_request (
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
CREATE TABLE IF NOT EXISTS d_order_stock_task (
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
