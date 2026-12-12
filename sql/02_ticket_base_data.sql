-- ============================================================
-- Ticket-System 基础数据库：地区树、渠道配置
-- ============================================================
CREATE DATABASE IF NOT EXISTS `ticket_base_data` DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;
USE `ticket_base_data`;

DROP TABLE IF EXISTS `d_area`;
CREATE TABLE `d_area` (
  `id`          BIGINT      NOT NULL COMMENT '雪花ID',
  `parent_id`   BIGINT      NOT NULL DEFAULT 0 COMMENT '父级ID，0 为根',
  `name`        VARCHAR(50) NOT NULL COMMENT '地区名称',
  `type`        TINYINT     NOT NULL COMMENT '1省 2市 3区县',
  `code`        VARCHAR(20) NOT NULL COMMENT '行政区划编码',
  `hot`         TINYINT     NOT NULL DEFAULT 0 COMMENT '1热门城市',
  `sort`        INT         NOT NULL DEFAULT 0 COMMENT '排序',
  `create_time` DATETIME    NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `update_time` DATETIME    NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  `deleted`     TINYINT     NOT NULL DEFAULT 0,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_code` (`code`),
  KEY `idx_parent` (`parent_id`)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '地区表';

DROP TABLE IF EXISTS `d_channel`;
CREATE TABLE `d_channel` (
  `id`             BIGINT       NOT NULL COMMENT '雪花ID',
  `code`           VARCHAR(20)  NOT NULL COMMENT '渠道编码',
  `name`           VARCHAR(50)  NOT NULL COMMENT '渠道名称',
  `sign_public_key` TEXT        NULL COMMENT '验签公钥（历史渠道协议，仅保留兼容）',
  `token_secret`   VARCHAR(255) NOT NULL DEFAULT '' COMMENT '渠道 token 密钥（AES-GCM 加密）',
  `status`         TINYINT      NOT NULL DEFAULT 1 COMMENT '1启用 0禁用',
  `create_time`    DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `update_time`    DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  `deleted`        TINYINT      NOT NULL DEFAULT 0,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_code` (`code`)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '渠道配置表';

INSERT INTO `d_area` (`id`, `parent_id`, `name`, `type`, `code`, `hot`, `sort`) VALUES
(1, 0, '北京市', 2, '110100', 1, 1),
(2, 0, '上海市', 2, '310100', 1, 2),
(3, 0, '广州市', 2, '440100', 1, 3),
(4, 0, '深圳市', 2, '440300', 1, 4),
(5, 0, '杭州市', 2, '330100', 1, 5),
(6, 0, '成都市', 2, '510100', 1, 6),
(7, 0, '武汉市', 2, '420100', 1, 7),
(8, 0, '南京市', 2, '320100', 1, 8),
(9, 0, '西安市', 2, '610100', 1, 9),
(10, 0, '重庆市', 2, '500100', 1, 10);

INSERT INTO `d_channel` (`id`, `code`, `name`, `sign_public_key`, `token_secret`, `status`) VALUES
(100, '0001', '官方渠道', NULL, 'placeholder-encrypted-secret', 1);
