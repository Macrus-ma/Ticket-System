-- =====================================================================
-- 订单域 DDL + 代表性种子数据（ticket_order_0 / ticket_order_1）
-- 分片规则（见 docs/spec/02-ticket.md §1.3）：
--   逻辑表 d_order / d_order_ticket_user → ds_{0..1} . xx_{0..3}
--   分片键：complex(order_number, user_id)
--   库：基因法 = 取 order_number 二进制低 2 位（= user_id % 4）拼字符串，再 String.hashCode & 1
--       实测映射：uid%4=0→ds_0, 1→ds_1, 2→ds_1, 3→ds_0
--   表：order_number & 3
--   订单号生成：SnowflakeIdGenerator.getOrderNumber(userId, 4)
--               = ((ts-basis)<<22) | datacenter<<17 | worker<<12 | sequence<<2 | (userId % 4)
-- 种子按上述算法放置；空分片是正常的。
-- 兼容：MySQL 5.7+ / 8.0
-- =====================================================================

CREATE DATABASE IF NOT EXISTS ticket_order_0 CHARACTER SET utf8mb4;
CREATE DATABASE IF NOT EXISTS ticket_order_1 CHARACTER SET utf8mb4;

-- =====================================================================
-- 库 0
-- =====================================================================
USE ticket_order_0;

-- ---------------------------------------------------------------------
-- 订单表 d_order_{0..3}
-- ---------------------------------------------------------------------
DROP TABLE IF EXISTS `d_order_0`;
CREATE TABLE `d_order_0` (
  `id` bigint(20) NOT NULL COMMENT '主键id',
  `order_number` bigint(20) NOT NULL COMMENT '订单编号(雪花+基因位)',
  `program_id` bigint(20) NOT NULL COMMENT '节目表id',
  `program_item_picture` varchar(1024) DEFAULT NULL COMMENT '节目图片介绍(快照)',
  `user_id` bigint(20) NOT NULL COMMENT '用户id',
  `program_title` varchar(512) DEFAULT NULL COMMENT '节目标题(快照)',
  `program_place` varchar(100) DEFAULT NULL COMMENT '节目地点(快照)',
  `program_show_time` datetime DEFAULT NULL COMMENT '节目演出时间(快照)',
  `program_permit_choose_seat` tinyint(1) NOT NULL COMMENT '节目是否允许选座 1:允许选座 0:不允许选座',
  `distribution_mode` varchar(256) DEFAULT NULL COMMENT '配送方式',
  `take_ticket_mode` varchar(256) DEFAULT NULL COMMENT '取票方式',
  `order_price` decimal(10,0) DEFAULT NULL COMMENT '订单价格',
  `pay_order_type` int(3) DEFAULT NULL COMMENT '支付订单方式',
  `order_status` int(3) DEFAULT '1' COMMENT '订单状态 1:未支付 2:已取消 3:已支付 4:已退单',
  `create_order_time` datetime DEFAULT NULL COMMENT '生成订单时间',
  `cancel_order_time` datetime DEFAULT NULL COMMENT '取消订单时间',
  `pay_order_time` datetime DEFAULT NULL COMMENT '支付订单时间',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `edit_time` datetime DEFAULT NULL COMMENT '编辑时间',
  `status` tinyint(1) DEFAULT '1' COMMENT '1:正常 0:删除',
  PRIMARY KEY (`id`),
  UNIQUE KEY `d_order_order_number_IDX` (`order_number`) USING BTREE,
  KEY `user_id_IDX` (`user_id`) USING BTREE,
  KEY `program_id_IDX` (`program_id`) USING BTREE
) ENGINE=InnoDB DEFAULT CHARSET=utf8 COMMENT='订单表';

CREATE TABLE `d_order_1` LIKE `d_order_0`;
CREATE TABLE `d_order_2` LIKE `d_order_0`;
CREATE TABLE `d_order_3` LIKE `d_order_0`;

-- ---------------------------------------------------------------------
-- 购票人订单表 d_order_ticket_user_{0..3}（与 d_order 绑定表，分片键相同）
-- ---------------------------------------------------------------------
DROP TABLE IF EXISTS `d_order_ticket_user_0`;
CREATE TABLE `d_order_ticket_user_0` (
  `id` bigint(20) NOT NULL COMMENT '主键id',
  `order_number` bigint(20) NOT NULL COMMENT '订单编号',
  `program_id` bigint(20) NOT NULL COMMENT '节目表id',
  `user_id` bigint(20) NOT NULL COMMENT '用户id',
  `ticket_user_id` bigint(20) NOT NULL COMMENT '购票人id',
  `seat_id` bigint(20) NOT NULL COMMENT '座位id',
  `seat_info` varchar(100) DEFAULT NULL COMMENT '座位信息(如 1排2列)',
  `ticket_category_id` bigint(20) DEFAULT NULL COMMENT '节目票档id',
  `order_price` decimal(10,0) DEFAULT NULL COMMENT '订单价格',
  `pay_order_price` decimal(10,0) DEFAULT NULL COMMENT '支付订单价格',
  `pay_order_type` int(3) DEFAULT NULL COMMENT '支付订单方式',
  `order_status` int(3) DEFAULT '1' COMMENT '订单状态 1:未支付 2:已取消 3:已支付 4:已退单',
  `create_order_time` datetime DEFAULT NULL COMMENT '生成订单时间',
  `cancel_order_time` datetime DEFAULT NULL COMMENT '取消订单时间',
  `pay_order_time` datetime DEFAULT NULL COMMENT '支付订单时间',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `edit_time` datetime DEFAULT NULL COMMENT '编辑时间',
  `status` tinyint(1) DEFAULT '1' COMMENT '1:正常 0:删除',
  PRIMARY KEY (`id`),
  KEY `d_order_ticket_user_order_id_IDX` (`order_number`) USING BTREE,
  KEY `d_order_ticket_user_user_id_IDX` (`user_id`) USING BTREE,
  KEY `d_order_ticket_user_ticket_user_id_IDX` (`ticket_user_id`) USING BTREE,
  KEY `d_order_ticket_user_create_order_time_IDX` (`create_order_time`) USING BTREE
) ENGINE=InnoDB DEFAULT CHARSET=utf8 COMMENT='购票人订单表';

CREATE TABLE `d_order_ticket_user_1` LIKE `d_order_ticket_user_0`;
CREATE TABLE `d_order_ticket_user_2` LIKE `d_order_ticket_user_0`;
CREATE TABLE `d_order_ticket_user_3` LIKE `d_order_ticket_user_0`;

-- ---------------------------------------------------------------------
-- 种子数据（库 0：仅 order_number 低 2 位为 3、0 的订单落在这里）
--   ...003 / user 1003 → ds_0.d_order_3
--   ...004 / user 1004 → ds_0.d_order_0
-- 订单快照对应 ticket_program 种子里的节目 4（2026-02-20 19:00 于文文）
-- ---------------------------------------------------------------------
INSERT INTO `d_order_3`
(`id`,`order_number`,`program_id`,`program_item_picture`,`user_id`,`program_title`,`program_place`,`program_show_time`,
 `program_permit_choose_seat`,`distribution_mode`,`take_ticket_mode`,`order_price`,`pay_order_type`,`order_status`,
 `create_order_time`,`cancel_order_time`,`pay_order_time`,`create_time`,`edit_time`,`status`) VALUES
(3,700000000000000003,4,'https://s21.ax1x.com/2024/12/19/pAOK6R1.jpg',1003,'于文文「魔方视界」巡回演唱会','MAO Livehouse北京','2026-02-20 19:00:00',
 1,'电子票','请使用购票人身份证直接入场',199,NULL,3,
 '2026-02-10 10:00:00',NULL,'2026-02-10 10:02:30','2026-02-10 10:00:00','2026-02-10 10:02:30',1);

INSERT INTO `d_order_0`
(`id`,`order_number`,`program_id`,`program_item_picture`,`user_id`,`program_title`,`program_place`,`program_show_time`,
 `program_permit_choose_seat`,`distribution_mode`,`take_ticket_mode`,`order_price`,`pay_order_type`,`order_status`,
 `create_order_time`,`cancel_order_time`,`pay_order_time`,`create_time`,`edit_time`,`status`) VALUES
(4,700000000000000004,4,'https://s21.ax1x.com/2024/12/19/pAOK6R1.jpg',1004,'于文文「魔方视界」巡回演唱会','MAO Livehouse北京','2026-02-20 19:00:00',
 1,'电子票','请使用购票人身份证直接入场',299,NULL,2,
 '2026-02-10 10:05:00','2026-02-10 10:15:00',NULL,'2026-02-10 10:05:00','2026-02-10 10:15:00',1);

INSERT INTO `d_order_ticket_user_3`
(`id`,`order_number`,`program_id`,`user_id`,`ticket_user_id`,`seat_id`,`seat_info`,`ticket_category_id`,
 `order_price`,`pay_order_price`,`pay_order_type`,`order_status`,`create_order_time`,`cancel_order_time`,`pay_order_time`,
 `create_time`,`edit_time`,`status`) VALUES
(103,700000000000000003,4,1003,9001,4,'2排1列',6,199,199,NULL,3,
 '2026-02-10 10:00:00',NULL,'2026-02-10 10:02:30','2026-02-10 10:00:00','2026-02-10 10:02:30',1);

INSERT INTO `d_order_ticket_user_0`
(`id`,`order_number`,`program_id`,`user_id`,`ticket_user_id`,`seat_id`,`seat_info`,`ticket_category_id`,
 `order_price`,`pay_order_price`,`pay_order_type`,`order_status`,`create_order_time`,`cancel_order_time`,`pay_order_time`,
 `create_time`,`edit_time`,`status`) VALUES
(104,700000000000000004,4,1004,9002,1,'1排1列',7,299,NULL,NULL,2,
 '2026-02-10 10:05:00','2026-02-10 10:15:00',NULL,'2026-02-10 10:05:00','2026-02-10 10:15:00',1);

-- =====================================================================
-- 库 1（订单号低 2 位 1、2 的订单）
--   ...001 / user 1001 → ds_1.d_order_1
--   ...002 / user 1002 → ds_1.d_order_2
--   ...005 / user 1005 → ds_1.d_order_1
-- =====================================================================
USE ticket_order_1;

CREATE TABLE IF NOT EXISTS `d_order_0` LIKE `ticket_order_0`.`d_order_0`;
CREATE TABLE IF NOT EXISTS `d_order_1` LIKE `ticket_order_0`.`d_order_0`;
CREATE TABLE IF NOT EXISTS `d_order_2` LIKE `ticket_order_0`.`d_order_0`;
CREATE TABLE IF NOT EXISTS `d_order_3` LIKE `ticket_order_0`.`d_order_0`;
CREATE TABLE IF NOT EXISTS `d_order_ticket_user_0` LIKE `ticket_order_0`.`d_order_ticket_user_0`;
CREATE TABLE IF NOT EXISTS `d_order_ticket_user_1` LIKE `ticket_order_0`.`d_order_ticket_user_0`;
CREATE TABLE IF NOT EXISTS `d_order_ticket_user_2` LIKE `ticket_order_0`.`d_order_ticket_user_0`;
CREATE TABLE IF NOT EXISTS `d_order_ticket_user_3` LIKE `ticket_order_0`.`d_order_ticket_user_0`;

INSERT INTO `d_order_1`
(`id`,`order_number`,`program_id`,`program_item_picture`,`user_id`,`program_title`,`program_place`,`program_show_time`,
 `program_permit_choose_seat`,`distribution_mode`,`take_ticket_mode`,`order_price`,`pay_order_type`,`order_status`,
 `create_order_time`,`cancel_order_time`,`pay_order_time`,`create_time`,`edit_time`,`status`) VALUES
(1,700000000000000001,4,'https://s21.ax1x.com/2024/12/19/pAOK6R1.jpg',1001,'于文文「魔方视界」巡回演唱会','MAO Livehouse北京','2026-02-20 19:00:00',
 1,'电子票','请使用购票人身份证直接入场',299,NULL,1,
 '2026-02-10 09:50:00',NULL,NULL,'2026-02-10 09:50:00','2026-02-10 09:50:00',1),
(5,700000000000000005,4,'https://s21.ax1x.com/2024/12/19/pAOK6R1.jpg',1005,'于文文「魔方视界」巡回演唱会','MAO Livehouse北京','2026-02-20 19:00:00',
 1,'电子票','请使用购票人身份证直接入场',598,NULL,1,
 '2026-02-10 10:20:00',NULL,NULL,'2026-02-10 10:20:00','2026-02-10 10:20:00',1);

INSERT INTO `d_order_2`
(`id`,`order_number`,`program_id`,`program_item_picture`,`user_id`,`program_title`,`program_place`,`program_show_time`,
 `program_permit_choose_seat`,`distribution_mode`,`take_ticket_mode`,`order_price`,`pay_order_type`,`order_status`,
 `create_order_time`,`cancel_order_time`,`pay_order_time`,`create_time`,`edit_time`,`status`) VALUES
(2,700000000000000002,4,'https://s21.ax1x.com/2024/12/19/pAOK6R1.jpg',1002,'于文文「魔方视界」巡回演唱会','MAO Livehouse北京','2026-02-20 19:00:00',
 1,'电子票','请使用购票人身份证直接入场',199,NULL,1,
 '2026-02-10 09:55:00',NULL,NULL,'2026-02-10 09:55:00','2026-02-10 09:55:00',1);

INSERT INTO `d_order_ticket_user_1`
(`id`,`order_number`,`program_id`,`user_id`,`ticket_user_id`,`seat_id`,`seat_info`,`ticket_category_id`,
 `order_price`,`pay_order_price`,`pay_order_type`,`order_status`,`create_order_time`,`cancel_order_time`,`pay_order_time`,
 `create_time`,`edit_time`,`status`) VALUES
(101,700000000000000001,4,1001,9001,1,'1排1列',7,299,NULL,NULL,1,
 '2026-02-10 09:50:00',NULL,NULL,'2026-02-10 09:50:00','2026-02-10 09:50:00',1),
(105,700000000000000005,4,1005,9003,2,'1排2列',7,299,NULL,NULL,1,
 '2026-02-10 10:20:00',NULL,NULL,'2026-02-10 10:20:00','2026-02-10 10:20:00',1),
(106,700000000000000005,4,1005,9004,3,'1排3列',7,299,NULL,NULL,1,
 '2026-02-10 10:20:00',NULL,NULL,'2026-02-10 10:20:00','2026-02-10 10:20:00',1);

INSERT INTO `d_order_ticket_user_2`
(`id`,`order_number`,`program_id`,`user_id`,`ticket_user_id`,`seat_id`,`seat_info`,`ticket_category_id`,
 `order_price`,`pay_order_price`,`pay_order_type`,`order_status`,`create_order_time`,`cancel_order_time`,`pay_order_time`,
 `create_time`,`edit_time`,`status`) VALUES
(102,700000000000000002,4,1002,9002,5,'2排2列',6,199,NULL,NULL,1,
 '2026-02-10 09:55:00',NULL,NULL,'2026-02-10 09:55:00','2026-02-10 09:55:00',1);
