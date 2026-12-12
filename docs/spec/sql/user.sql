-- =====================================================================
-- user.sql —— 用户服务数据库（ticket_user_0 / ticket_user_1）
-- 用途：分片后的用户域建库建表与联调种子数据，可按分片配置直接执行。
--
-- 分库分表规则（ShardingSphere INLINE）：
--   d_user        : ds_{id % 2} . d_user_{(id.intdiv(2)) % 2}          → 2 库 × 2 表 = 4 节点
--   d_user_mobile : ds_{abs(mobile.hashCode()) % 2} . d_user_mobile_{(abs(mobile.hashCode()).intdiv(2)) % 2}
--   d_user_email  : ds_{abs(email.hashCode()) % 2}  . d_user_email_{(abs(email.hashCode()).intdiv(2)) % 2}
--   d_ticket_user : ds_{user_id % 2} . d_ticket_user_{(user_id.intdiv(2)) % 2}
--
-- 加密列（ShardingSphere ENCRYPT，SM4 / CBC / PKCS7Padding）：
--   d_user.mobile、d_user.password、d_user.id_number、d_user_mobile.mobile
--   注意：线上库中这些列存的是 SM4 密文；下面种子数据为明文占位，仅在关闭 ENCRYPT 时可直接读写，
--        开启 ENCRYPT 后需通过应用写入或预先用相同 SM4 key/iv 加密后再落库。
--
-- 种子数据落点已按上面的规则计算（id / mobile / email / user_id 均已对齐到对应物理表），
-- 便于直接用 ShardingSphere 逻辑表做联调验证。
-- =====================================================================

CREATE DATABASE IF NOT EXISTS `ticket_user_0` DEFAULT CHARACTER SET utf8mb4;
CREATE DATABASE IF NOT EXISTS `ticket_user_1` DEFAULT CHARACTER SET utf8mb4;

-- =====================================================================
-- ticket_user_0
-- =====================================================================
USE `ticket_user_0`;

-- ---------------------------------------------------------------------
-- 逻辑表 d_user，物理表 d_user_0（id % 4 == 0 落在这里）
-- ---------------------------------------------------------------------
DROP TABLE IF EXISTS `d_user_0`;
CREATE TABLE `d_user_0` (
  `id` bigint NOT NULL COMMENT '主键id',
  `name` varchar(256) DEFAULT NULL COMMENT '用户名字',
  `rel_name` varchar(256) DEFAULT NULL COMMENT '用户真实名字',
  `mobile` varchar(512) NOT NULL COMMENT '手机号',
  `gender` int NOT NULL DEFAULT '1' COMMENT '1:男 2:女',
  `password` varchar(512) DEFAULT NULL COMMENT '密码',
  `email_status` tinyint(1) NOT NULL DEFAULT '0' COMMENT '是否邮箱认证 1:已验证 0:未验证',
  `email` varchar(256) DEFAULT NULL COMMENT '邮箱地址',
  `rel_authentication_status` tinyint(1) NOT NULL DEFAULT '0' COMMENT '是否实名认证 1:已验证 0:未验证',
  `id_number` varchar(512) DEFAULT NULL COMMENT '身份证号码',
  `address` varchar(256) DEFAULT NULL COMMENT '收货地址',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `edit_time` datetime DEFAULT NULL COMMENT '编辑时间',
  `status` tinyint(1) NOT NULL DEFAULT '1' COMMENT '1:正常 0:删除',
  PRIMARY KEY (`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='用户表';

INSERT INTO `d_user_0` (`id`,`name`,`rel_name`,`mobile`,`gender`,`password`,`email_status`,`email`,`rel_authentication_status`,`id_number`,`address`,`create_time`,`edit_time`,`status`) VALUES
(1000,'zhangsan','张三','13800000002',1,'123456',0,NULL,0,NULL,NULL,'2026-01-01 10:00:00','2026-01-01 10:00:00',1),
(1004,'lisi','李四','13900000005',2,'123456',1,'wangwu-recv@ticket.com',0,NULL,'上海市浦东新区','2026-01-02 11:00:00','2026-01-02 11:00:00',1),
(1008,'wangwu','王五','13700000007',1,'123456',0,NULL,1,'310101199001011234','北京市朝阳区','2026-01-03 12:00:00','2026-01-03 12:00:00',1);

-- ---------------------------------------------------------------------
-- 逻辑表 d_user，物理表 d_user_1（id % 4 == 2 落在这里）
-- ---------------------------------------------------------------------
DROP TABLE IF EXISTS `d_user_1`;
CREATE TABLE `d_user_1` (
  `id` bigint NOT NULL COMMENT '主键id',
  `name` varchar(256) DEFAULT NULL COMMENT '用户名字',
  `rel_name` varchar(256) DEFAULT NULL COMMENT '用户真实名字',
  `mobile` varchar(512) NOT NULL COMMENT '手机号',
  `gender` int NOT NULL DEFAULT '1' COMMENT '1:男 2:女',
  `password` varchar(512) DEFAULT NULL COMMENT '密码',
  `email_status` tinyint(1) NOT NULL DEFAULT '0' COMMENT '是否邮箱认证 1:已验证 0:未验证',
  `email` varchar(256) DEFAULT NULL COMMENT '邮箱地址',
  `rel_authentication_status` tinyint(1) NOT NULL DEFAULT '0' COMMENT '是否实名认证 1:已验证 0:未验证',
  `id_number` varchar(512) DEFAULT NULL COMMENT '身份证号码',
  `address` varchar(256) DEFAULT NULL COMMENT '收货地址',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `edit_time` datetime DEFAULT NULL COMMENT '编辑时间',
  `status` tinyint(1) NOT NULL DEFAULT '1' COMMENT '1:正常 0:删除',
  PRIMARY KEY (`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='用户表';

INSERT INTO `d_user_1` (`id`,`name`,`rel_name`,`mobile`,`gender`,`password`,`email_status`,`email`,`rel_authentication_status`,`id_number`,`address`,`create_time`,`edit_time`,`status`) VALUES
(1002,'zhaoliu','赵六','13600000008',2,'123456',1,'lisi@ticket.com',0,NULL,'广州市天河区','2026-01-04 13:00:00','2026-01-04 13:00:00',1),
(1006,'sunqi','孙七','13800000003',1,'123456',0,NULL,0,NULL,NULL,'2026-01-05 14:00:00','2026-01-05 14:00:00',1);

-- ---------------------------------------------------------------------
-- 逻辑表 d_user_mobile（手机号 → 用户 的登录索引表）
-- 种子手机号均落在 ds_0.d_user_mobile_0：13800000002 / 13900000005 / 13700000007
-- ---------------------------------------------------------------------
DROP TABLE IF EXISTS `d_user_mobile_0`;
CREATE TABLE `d_user_mobile_0` (
  `id` bigint NOT NULL COMMENT '主键id',
  `user_id` bigint NOT NULL COMMENT '用户id',
  `mobile` varchar(512) NOT NULL COMMENT '手机号',
  `create_time` datetime NOT NULL COMMENT '创建时间',
  `edit_time` datetime NOT NULL COMMENT '编辑时间',
  `status` tinyint(1) NOT NULL DEFAULT '1' COMMENT '1:正常 0:删除',
  PRIMARY KEY (`id`),
  KEY `mobile_idx` (`mobile`) USING BTREE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='用户手机表';

INSERT INTO `d_user_mobile_0` (`id`,`user_id`,`mobile`,`create_time`,`edit_time`,`status`) VALUES
(2000,1000,'13800000002','2026-01-01 10:00:00','2026-01-01 10:00:00',1),
(2004,1004,'13900000005','2026-01-02 11:00:00','2026-01-02 11:00:00',1),
(2008,1008,'13700000007','2026-01-03 12:00:00','2026-01-03 12:00:00',1);

DROP TABLE IF EXISTS `d_user_mobile_1`;
CREATE TABLE `d_user_mobile_1` (
  `id` bigint NOT NULL COMMENT '主键id',
  `user_id` bigint NOT NULL COMMENT '用户id',
  `mobile` varchar(512) NOT NULL COMMENT '手机号',
  `create_time` datetime NOT NULL COMMENT '创建时间',
  `edit_time` datetime NOT NULL COMMENT '编辑时间',
  `status` tinyint(1) NOT NULL DEFAULT '1' COMMENT '1:正常 0:删除',
  PRIMARY KEY (`id`),
  KEY `mobile_idx` (`mobile`) USING BTREE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='用户手机表';

INSERT INTO `d_user_mobile_1` (`id`,`user_id`,`mobile`,`create_time`,`edit_time`,`status`) VALUES
(2002,1002,'13600000008','2026-01-04 13:00:00','2026-01-04 13:00:00',1);

-- ---------------------------------------------------------------------
-- 逻辑表 d_user_email（邮箱 → 用户 的登录索引表）
-- wangwu@ticket.com → ds_0.d_user_email_0；lisi@ticket.com → ds_0.d_user_email_1
-- ---------------------------------------------------------------------
DROP TABLE IF EXISTS `d_user_email_0`;
CREATE TABLE `d_user_email_0` (
  `id` bigint NOT NULL COMMENT '主键id',
  `user_id` bigint NOT NULL COMMENT '用户id',
  `email` varchar(512) NOT NULL COMMENT '邮箱',
  `create_time` datetime NOT NULL COMMENT '创建时间',
  `edit_time` datetime NOT NULL COMMENT '编辑时间',
  `status` tinyint(1) NOT NULL DEFAULT '1' COMMENT '1:正常 0:删除',
  PRIMARY KEY (`id`),
  KEY `email_idx` (`email`) USING BTREE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='用户邮箱表';

INSERT INTO `d_user_email_0` (`id`,`user_id`,`email`,`create_time`,`edit_time`,`status`) VALUES
(3000,1004,'wangwu@ticket.com','2026-01-02 11:00:00','2026-01-02 11:00:00',1);

DROP TABLE IF EXISTS `d_user_email_1`;
CREATE TABLE `d_user_email_1` (
  `id` bigint NOT NULL COMMENT '主键id',
  `user_id` bigint NOT NULL COMMENT '用户id',
  `email` varchar(512) NOT NULL COMMENT '邮箱',
  `create_time` datetime NOT NULL COMMENT '创建时间',
  `edit_time` datetime NOT NULL COMMENT '编辑时间',
  `status` tinyint(1) NOT NULL DEFAULT '1' COMMENT '1:正常 0:删除',
  PRIMARY KEY (`id`),
  KEY `email_idx` (`email`) USING BTREE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='用户邮箱表';

INSERT INTO `d_user_email_1` (`id`,`user_id`,`email`,`create_time`,`edit_time`,`status`) VALUES
(3002,1002,'lisi@ticket.com','2026-01-04 13:00:00','2026-01-04 13:00:00',1);

-- ---------------------------------------------------------------------
-- 逻辑表 d_ticket_user（购票人/观演人，分片键 user_id）
-- ---------------------------------------------------------------------
DROP TABLE IF EXISTS `d_ticket_user_0`;
CREATE TABLE `d_ticket_user_0` (
  `id` bigint NOT NULL COMMENT '主键id',
  `user_id` bigint NOT NULL COMMENT '用户id',
  `rel_name` varchar(256) NOT NULL COMMENT '用户真实名字',
  `id_type` int NOT NULL DEFAULT '1' COMMENT '证件类型 1:身份证 2:港澳台居民居住证 3:港澳居民来往内地通行证 4:台湾居民来往内地通行证 5:护照 6:外国人永久居住证',
  `id_number` varchar(512) NOT NULL COMMENT '证件号码',
  `create_time` datetime NOT NULL COMMENT '创建时间',
  `edit_time` datetime NOT NULL COMMENT '编辑时间',
  `status` tinyint(1) NOT NULL DEFAULT '1' COMMENT '1:正常 0:删除',
  PRIMARY KEY (`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='购票人表';

INSERT INTO `d_ticket_user_0` (`id`,`user_id`,`rel_name`,`id_type`,`id_number`,`create_time`,`edit_time`,`status`) VALUES
(4000,1000,'张三',1,'310101199001011234','2026-01-01 10:10:00','2026-01-01 10:10:00',1),
(4002,1002,'赵六',1,'440101199202022345','2026-01-04 13:10:00','2026-01-04 13:10:00',1),
(4004,1004,'李四',5,'E12345678','2026-01-02 11:10:00','2026-01-02 11:10:00',1);

DROP TABLE IF EXISTS `d_ticket_user_1`;
CREATE TABLE `d_ticket_user_1` (
  `id` bigint NOT NULL COMMENT '主键id',
  `user_id` bigint NOT NULL COMMENT '用户id',
  `rel_name` varchar(256) NOT NULL COMMENT '用户真实名字',
  `id_type` int NOT NULL DEFAULT '1' COMMENT '证件类型 1:身份证 2:港澳台居民居住证 3:港澳居民来往内地通行证 4:台湾居民来往内地通行证 5:护照 6:外国人永久居住证',
  `id_number` varchar(512) NOT NULL COMMENT '证件号码',
  `create_time` datetime NOT NULL COMMENT '创建时间',
  `edit_time` datetime NOT NULL COMMENT '编辑时间',
  `status` tinyint(1) NOT NULL DEFAULT '1' COMMENT '1:正常 0:删除',
  PRIMARY KEY (`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='购票人表';

INSERT INTO `d_ticket_user_1` (`id`,`user_id`,`rel_name`,`id_type`,`id_number`,`create_time`,`edit_time`,`status`) VALUES
(4006,1008,'王五',1,'110101199303033456','2026-01-03 12:10:00','2026-01-03 12:10:00',1);

-- =====================================================================
-- ticket_user_1
-- =====================================================================
USE `ticket_user_1`;

-- 逻辑表 d_user，物理表 d_user_0（id % 4 == 1 落在这里）
DROP TABLE IF EXISTS `d_user_0`;
CREATE TABLE `d_user_0` (
  `id` bigint NOT NULL COMMENT '主键id',
  `name` varchar(256) DEFAULT NULL COMMENT '用户名字',
  `rel_name` varchar(256) DEFAULT NULL COMMENT '用户真实名字',
  `mobile` varchar(512) NOT NULL COMMENT '手机号',
  `gender` int NOT NULL DEFAULT '1' COMMENT '1:男 2:女',
  `password` varchar(512) DEFAULT NULL COMMENT '密码',
  `email_status` tinyint(1) NOT NULL DEFAULT '0' COMMENT '是否邮箱认证 1:已验证 0:未验证',
  `email` varchar(256) DEFAULT NULL COMMENT '邮箱地址',
  `rel_authentication_status` tinyint(1) NOT NULL DEFAULT '0' COMMENT '是否实名认证 1:已验证 0:未验证',
  `id_number` varchar(512) DEFAULT NULL COMMENT '身份证号码',
  `address` varchar(256) DEFAULT NULL COMMENT '收货地址',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `edit_time` datetime DEFAULT NULL COMMENT '编辑时间',
  `status` tinyint(1) NOT NULL DEFAULT '1' COMMENT '1:正常 0:删除',
  PRIMARY KEY (`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='用户表';

INSERT INTO `d_user_0` (`id`,`name`,`rel_name`,`mobile`,`gender`,`password`,`email_status`,`email`,`rel_authentication_status`,`id_number`,`address`,`create_time`,`edit_time`,`status`) VALUES
(1001,'qianyi','钱一','13800000001',1,'123456',0,NULL,0,NULL,NULL,'2026-02-01 10:00:00','2026-02-01 10:00:00',1),
(1005,'qianer','钱二','13900000004',2,'123456',1,'zhangsan@ticket.com',0,NULL,'杭州市西湖区','2026-02-02 11:00:00','2026-02-02 11:00:00',1);

-- 逻辑表 d_user，物理表 d_user_1（id % 4 == 3 落在这里）
DROP TABLE IF EXISTS `d_user_1`;
CREATE TABLE `d_user_1` (
  `id` bigint NOT NULL COMMENT '主键id',
  `name` varchar(256) DEFAULT NULL COMMENT '用户名字',
  `rel_name` varchar(256) DEFAULT NULL COMMENT '用户真实名字',
  `mobile` varchar(512) NOT NULL COMMENT '手机号',
  `gender` int NOT NULL DEFAULT '1' COMMENT '1:男 2:女',
  `password` varchar(512) DEFAULT NULL COMMENT '密码',
  `email_status` tinyint(1) NOT NULL DEFAULT '0' COMMENT '是否邮箱认证 1:已验证 0:未验证',
  `email` varchar(256) DEFAULT NULL COMMENT '邮箱地址',
  `rel_authentication_status` tinyint(1) NOT NULL DEFAULT '0' COMMENT '是否实名认证 1:已验证 0:未验证',
  `id_number` varchar(512) DEFAULT NULL COMMENT '身份证号码',
  `address` varchar(256) DEFAULT NULL COMMENT '收货地址',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `edit_time` datetime DEFAULT NULL COMMENT '编辑时间',
  `status` tinyint(1) NOT NULL DEFAULT '1' COMMENT '1:正常 0:删除',
  PRIMARY KEY (`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='用户表';

INSERT INTO `d_user_1` (`id`,`name`,`rel_name`,`mobile`,`gender`,`password`,`email_status`,`email`,`rel_authentication_status`,`id_number`,`address`,`create_time`,`edit_time`,`status`) VALUES
(1003,'zhouran','周燃','13800000001',1,'123456',1,'zhaoliu@ticket.com',0,NULL,'成都市武侯区','2026-02-03 12:00:00','2026-02-03 12:00:00',1);

-- 逻辑表 d_user_mobile（种子手机号均落在 ds_1.d_user_mobile_0：13800000001 / 13900000004）
DROP TABLE IF EXISTS `d_user_mobile_0`;
CREATE TABLE `d_user_mobile_0` (
  `id` bigint NOT NULL COMMENT '主键id',
  `user_id` bigint NOT NULL COMMENT '用户id',
  `mobile` varchar(512) NOT NULL COMMENT '手机号',
  `create_time` datetime NOT NULL COMMENT '创建时间',
  `edit_time` datetime NOT NULL COMMENT '编辑时间',
  `status` tinyint(1) NOT NULL DEFAULT '1' COMMENT '1:正常 0:删除',
  PRIMARY KEY (`id`),
  KEY `mobile_idx` (`mobile`) USING BTREE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='用户手机表';

INSERT INTO `d_user_mobile_0` (`id`,`user_id`,`mobile`,`create_time`,`edit_time`,`status`) VALUES
(2001,1001,'13800000001','2026-02-01 10:00:00','2026-02-01 10:00:00',1),
(2005,1005,'13900000004','2026-02-02 11:00:00','2026-02-02 11:00:00',1);

DROP TABLE IF EXISTS `d_user_mobile_1`;
CREATE TABLE `d_user_mobile_1` (
  `id` bigint NOT NULL COMMENT '主键id',
  `user_id` bigint NOT NULL COMMENT '用户id',
  `mobile` varchar(512) NOT NULL COMMENT '手机号',
  `create_time` datetime NOT NULL COMMENT '创建时间',
  `edit_time` datetime NOT NULL COMMENT '编辑时间',
  `status` tinyint(1) NOT NULL DEFAULT '1' COMMENT '1:正常 0:删除',
  PRIMARY KEY (`id`),
  KEY `mobile_idx` (`mobile`) USING BTREE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='用户手机表';

INSERT INTO `d_user_mobile_1` (`id`,`user_id`,`mobile`,`create_time`,`edit_time`,`status`) VALUES
(2003,1003,'13700000006','2026-02-03 12:00:00','2026-02-03 12:00:00',1);

-- 逻辑表 d_user_email（zhangsan@ticket.com / zhaoliu@ticket.com 均落 ds_1）
DROP TABLE IF EXISTS `d_user_email_0`;
CREATE TABLE `d_user_email_0` (
  `id` bigint NOT NULL COMMENT '主键id',
  `user_id` bigint NOT NULL COMMENT '用户id',
  `email` varchar(512) NOT NULL COMMENT '邮箱',
  `create_time` datetime NOT NULL COMMENT '创建时间',
  `edit_time` datetime NOT NULL COMMENT '编辑时间',
  `status` tinyint(1) NOT NULL DEFAULT '1' COMMENT '1:正常 0:删除',
  PRIMARY KEY (`id`),
  KEY `email_idx` (`email`) USING BTREE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='用户邮箱表';

INSERT INTO `d_user_email_0` (`id`,`user_id`,`email`,`create_time`,`edit_time`,`status`) VALUES
(3001,1005,'zhangsan@ticket.com','2026-02-02 11:00:00','2026-02-02 11:00:00',1);

DROP TABLE IF EXISTS `d_user_email_1`;
CREATE TABLE `d_user_email_1` (
  `id` bigint NOT NULL COMMENT '主键id',
  `user_id` bigint NOT NULL COMMENT '用户id',
  `email` varchar(512) NOT NULL COMMENT '邮箱',
  `create_time` datetime NOT NULL COMMENT '创建时间',
  `edit_time` datetime NOT NULL COMMENT '编辑时间',
  `status` tinyint(1) NOT NULL DEFAULT '1' COMMENT '1:正常 0:删除',
  PRIMARY KEY (`id`),
  KEY `email_idx` (`email`) USING BTREE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='用户邮箱表';

INSERT INTO `d_user_email_1` (`id`,`user_id`,`email`,`create_time`,`edit_time`,`status`) VALUES
(3003,1003,'zhaoliu@ticket.com','2026-02-03 12:00:00','2026-02-03 12:00:00',1);

-- 逻辑表 d_ticket_user（分片键 user_id）
DROP TABLE IF EXISTS `d_ticket_user_0`;
CREATE TABLE `d_ticket_user_0` (
  `id` bigint NOT NULL COMMENT '主键id',
  `user_id` bigint NOT NULL COMMENT '用户id',
  `rel_name` varchar(256) NOT NULL COMMENT '用户真实名字',
  `id_type` int NOT NULL DEFAULT '1' COMMENT '证件类型 1:身份证 2:港澳台居民居住证 3:港澳居民来往内地通行证 4:台湾居民来往内地通行证 5:护照 6:外国人永久居住证',
  `id_number` varchar(512) NOT NULL COMMENT '证件号码',
  `create_time` datetime NOT NULL COMMENT '创建时间',
  `edit_time` datetime NOT NULL COMMENT '编辑时间',
  `status` tinyint(1) NOT NULL DEFAULT '1' COMMENT '1:正常 0:删除',
  PRIMARY KEY (`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='购票人表';

INSERT INTO `d_ticket_user_0` (`id`,`user_id`,`rel_name`,`id_type`,`id_number`,`create_time`,`edit_time`,`status`) VALUES
(4001,1001,'钱一',1,'330101199101011111','2026-02-01 10:10:00','2026-02-01 10:10:00',1),
(4005,1005,'钱二',1,'330101199502022222','2026-02-02 11:10:00','2026-02-02 11:10:00',1);

DROP TABLE IF EXISTS `d_ticket_user_1`;
CREATE TABLE `d_ticket_user_1` (
  `id` bigint NOT NULL COMMENT '主键id',
  `user_id` bigint NOT NULL COMMENT '用户id',
  `rel_name` varchar(256) NOT NULL COMMENT '用户真实名字',
  `id_type` int NOT NULL DEFAULT '1' COMMENT '证件类型 1:身份证 2:港澳台居民居住证 3:港澳居民来往内地通行证 4:台湾居民来往内地通行证 5:护照 6:外国人永久居住证',
  `id_number` varchar(512) NOT NULL COMMENT '证件号码',
  `create_time` datetime NOT NULL COMMENT '创建时间',
  `edit_time` datetime NOT NULL COMMENT '编辑时间',
  `status` tinyint(1) NOT NULL DEFAULT '1' COMMENT '1:正常 0:删除',
  PRIMARY KEY (`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='购票人表';

INSERT INTO `d_ticket_user_1` (`id`,`user_id`,`rel_name`,`id_type`,`id_number`,`create_time`,`edit_time`,`status`) VALUES
(4003,1003,'周燃',1,'510101199603033333','2026-02-03 12:10:00','2026-02-03 12:10:00',1);

-- =====================================================================
-- 种子数据落点速查（重写时可直接按此校验分片算法）
--   d_user        : id % 2 → 库； id.intdiv(2) % 2 → 表
--     1000 %4=0 → ds_0.t0 | 1004 %4=0 → ds_0.t0 | 1008 %4=0 → ds_0.t0
--     1002 %4=2 → ds_0.t1 | 1006 %4=2 → ds_0.t1
--     1001 %4=1 → ds_1.t0 | 1005 %4=1 → ds_1.t0 | 1003 %4=3 → ds_1.t1
--   d_user_mobile : abs(mobile.hashCode())
--     13800000002 → ds_0.t0 | 13900000005 → ds_0.t0 | 13700000007 → ds_0.t0
--     13600000008 → ds_0.t0 | 13800000001 → ds_1.t0 | 13900000004 → ds_1.t0 | 13700000006 → ds_1.t0
--   d_user_email  : abs(email.hashCode())
--     wangwu@ticket.com → ds_0.t0 | lisi@ticket.com → ds_0.t1
--     zhangsan@ticket.com → ds_1.t0 | zhaoliu@ticket.com → ds_1.t0
--   d_ticket_user : user_id % 2 → 库； user_id.intdiv(2) % 2 → 表
-- =====================================================================
