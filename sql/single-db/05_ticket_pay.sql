-- ============================================================
-- Ticket-System 支付库：支付单 + 退款单
-- ============================================================
CREATE DATABASE IF NOT EXISTS `ticket_pay` DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;
USE `ticket_pay`;

DROP TABLE IF EXISTS `d_pay_bill`;
CREATE TABLE `d_pay_bill` (
  `id`            BIGINT        NOT NULL,
  `out_order_no`  VARCHAR(64)   NOT NULL COMMENT '支付单业务号（唯一，幂等键）',
  `order_number`  VARCHAR(64)   NOT NULL COMMENT '订单号',
  `user_id`       BIGINT        NOT NULL,
  `amount`        DECIMAL(10,2) NOT NULL,
  `channel`       VARCHAR(20)   NOT NULL DEFAULT 'MOCK' COMMENT 'MOCK/ALIPAY',
  `status`        TINYINT       NOT NULL DEFAULT 1 COMMENT '1待支付 2已关闭 3已支付 4已退款',
  `trade_number`  VARCHAR(128)  NULL COMMENT '渠道交易号',
  `pay_time`      DATETIME      NULL,
  `version`       INT           NOT NULL DEFAULT 0,
  `next_query_time` DATETIME    NULL COMMENT '支付宝查单补偿下次查询时间',
  `query_count`   INT           NOT NULL DEFAULT 0 COMMENT '支付宝查单补偿已查询次数',
  `create_time`   DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `update_time`   DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  `deleted`       TINYINT       NOT NULL DEFAULT 0,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_out_order_no` (`out_order_no`),
  KEY `idx_order_number` (`order_number`),
  KEY `idx_status_create` (`status`, `create_time`),
  KEY `idx_alipay_query` (`channel`, `status`, `next_query_time`, `create_time`)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '支付单';

DROP TABLE IF EXISTS `d_refund_bill`;
CREATE TABLE `d_refund_bill` (
  `id`           BIGINT        NOT NULL,
  `out_order_no` VARCHAR(64)   NOT NULL COMMENT '退款单业务号（唯一）',
  `pay_bill_id`  BIGINT        NOT NULL,
  `order_number` VARCHAR(64)   NOT NULL,
  `refund_scene` TINYINT       NOT NULL DEFAULT 1 COMMENT '1整单退款(旧流程) 2票级退款(票务编排)',
  `amount`       DECIMAL(10,2) NOT NULL,
  `status`       TINYINT       NOT NULL DEFAULT 1 COMMENT '1处理中 2成功 3失败',
  `reason`       VARCHAR(255)  NOT NULL DEFAULT '',
  `next_attempt_at` DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  `order_synchronized` BOOLEAN NOT NULL DEFAULT FALSE,
  `refund_time`  DATETIME      NULL,
  `create_time`  DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `update_time`  DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  `deleted`      TINYINT       NOT NULL DEFAULT 0,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_out_order_no` (`out_order_no`),
  KEY `idx_order_number` (`order_number`),
  KEY `idx_refund_retry` (`status`, `next_attempt_at`, `order_number`),
  KEY `idx_pay_bill` (`pay_bill_id`)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '退款单';

CREATE TABLE IF NOT EXISTS d_pay_order_notification (
  order_number VARCHAR(64) NOT NULL,
  operation VARCHAR(12) NOT NULL,
  next_attempt_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
  traceparent VARCHAR(55) NULL,
  PRIMARY KEY (order_number, operation),
  KEY idx_order_notification_retry (next_attempt_at, order_number)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS d_mock_refund (
  order_number VARCHAR(64) NOT NULL,
  refund_number VARCHAR(64) NOT NULL,
  amount DECIMAL(10,2) NOT NULL,
  PRIMARY KEY (refund_number),
  KEY idx_order_number (order_number)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
