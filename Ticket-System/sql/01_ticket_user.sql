-- ============================================================
-- Ticket-System 用户库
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
