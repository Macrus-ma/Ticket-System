SET NAMES utf8mb4;

-- ============================================================
-- Ticket-System 用户库（用户、购票人、地区树、渠道配置）
-- 字符集统一 utf8mb4；id 由应用层雪花算法生成；deleted 为逻辑删除标记
-- ============================================================
CREATE DATABASE IF NOT EXISTS `ticket_user` DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;
USE `ticket_user`;

DROP TABLE IF EXISTS `d_user`;
CREATE TABLE `d_user` (
  `id`          BIGINT       NOT NULL COMMENT '雪花ID',
  `mobile`      VARCHAR(20)  NULL DEFAULT NULL COMMENT '手机号（登录账号）；邮箱注册的用户没有手机号，为 NULL；唯一索引允许多个 NULL',
  `password`    VARCHAR(100) NOT NULL COMMENT 'BCrypt 密码哈希',
  `nick_name`   VARCHAR(50)  NOT NULL DEFAULT '' COMMENT '昵称',
  `avatar`      VARCHAR(255) NOT NULL DEFAULT '' COMMENT '头像地址',
  `email`       VARCHAR(100) NULL DEFAULT NULL COMMENT '邮箱（可空，唯一）',
  `role`        VARCHAR(20)  NOT NULL DEFAULT 'USER' COMMENT 'USER/ADMIN',
  `status`      TINYINT      NOT NULL DEFAULT 1 COMMENT '1启用 0禁用',
  `create_time` DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `update_time` DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  `deleted`     TINYINT      NOT NULL DEFAULT 0,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_mobile` (`mobile`),
  UNIQUE KEY `uk_email` (`email`)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '用户表';

DROP TABLE IF EXISTS `d_ticket_user`;
CREATE TABLE `d_ticket_user` (
  `id`          BIGINT       NOT NULL COMMENT '雪花ID',
  `user_id`     BIGINT       NOT NULL COMMENT '所属用户',
  `name`        VARCHAR(50)  NOT NULL COMMENT '购票人姓名',
  `id_type`     TINYINT      NOT NULL DEFAULT 1 COMMENT '1身份证 2护照 3港澳通行证',
  `id_number`   VARCHAR(255) NOT NULL COMMENT '证件号（AES-GCM 加密存储）',
  `id_masked`   VARCHAR(32)  NOT NULL DEFAULT '' COMMENT '脱敏证件号，用于展示',
  `mobile`      VARCHAR(20)  NOT NULL DEFAULT '' COMMENT '联系手机号',
  `create_time` DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `update_time` DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  `deleted`     TINYINT      NOT NULL DEFAULT 0,
  PRIMARY KEY (`id`),
  KEY `idx_user_id` (`user_id`)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '购票人（实名信息）';

-- 种子账号：admin/Admin@123456（管理员），demo/123456（普通用户）
INSERT INTO `d_user` (`id`, `mobile`, `password`, `nick_name`, `avatar`, `email`, `role`, `status`)
VALUES (1, '13800000000', '$2a$10$ttYG3wIWWNaJ0DyrV0VS6uvHZZ6E5MxaKVWEc/8Rr66DFGUcNPI3K', '系统管理员', '', 'admin@ticket.local', 'ADMIN', 1),
       (2, '13900000000', '$2a$10$7gkhepck0B6LmV8xNhRxvuMdLL4pNIsGKAnpvUOUZblm.acNTvj6.', '演示用户', '', NULL, 'USER', 1);

-- 原基础数据服务的地区树与渠道配置，随 base-data 并入用户服务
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
