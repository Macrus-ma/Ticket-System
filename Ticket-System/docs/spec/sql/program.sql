-- =====================================================================
-- 节目域 DDL + 代表性种子数据（ticket_program_0 / ticket_program_1）
-- 分片规则：见 docs/spec/02-ticket.md §1.3
--   d_program / d_program_group      : 分片键 id          → ds_${id % 2} . xx_${id.intdiv(2) % 2}
--   d_program_show_time / d_seat /
--   d_ticket_category                : 分片键 program_id  → ds_${pid % 2} . xx_${pid.intdiv(2) % 2}
--   d_program_category               : 广播表（每个物理库各一份）
-- 说明：种子数据按上述算法放在 ticket_program_0（分片 0），ticket_program_1 只建表。
--       分片 1 只保留结构以控制篇幅。
-- 兼容：MySQL 5.7+ / 8.0；字符集 utf8mb4
-- =====================================================================

CREATE DATABASE IF NOT EXISTS ticket_program_0 CHARACTER SET utf8mb4;
CREATE DATABASE IF NOT EXISTS ticket_program_1 CHARACTER SET utf8mb4;

-- =====================================================================
-- 库 0：ticket_program_0
-- =====================================================================
USE ticket_program_0;

-- ---------------------------------------------------------------------
-- 节目表 d_program_{0,1}
-- 物理表 d_program_0 的 id 满足 id%2=0 且 (id/2)%2=0；d_program_1 为另一分片
-- ---------------------------------------------------------------------
DROP TABLE IF EXISTS `d_program_0`;
CREATE TABLE `d_program_0` (
  `id` bigint NOT NULL COMMENT '主键id',
  `program_group_id` bigint NOT NULL COMMENT '节目分组id',
  `prime` tinyint(1) NOT NULL DEFAULT '1' COMMENT '当属于同一个节目分组时 是否为主要节目 0:否 1:是',
  `area_id` bigint NOT NULL COMMENT '所在区域id',
  `program_category_id` bigint NOT NULL COMMENT '节目类型表id',
  `parent_program_category_id` bigint NOT NULL COMMENT '父节目类型表id',
  `title` varchar(512) NOT NULL COMMENT '标题',
  `actor` varchar(256) DEFAULT NULL COMMENT '艺人',
  `place` varchar(100) DEFAULT NULL COMMENT '地点',
  `item_picture` text COMMENT '项目图片',
  `pre_sell` tinyint(1) NOT NULL DEFAULT '0' COMMENT '预售 1:是 0:否',
  `pre_sell_instruction` varchar(256) DEFAULT NULL COMMENT '预售说明',
  `important_notice` varchar(100) DEFAULT NULL COMMENT '重要通知',
  `detail` text NOT NULL COMMENT '项目详情',
  `per_order_limit_purchase_count` int DEFAULT '6' COMMENT '每笔订单最多购买数量',
  `per_account_limit_purchase_count` int DEFAULT '6' COMMENT '每个账号最多购买数量',
  `refund_ticket_rule` varchar(512) DEFAULT NULL COMMENT '退票/换票规则',
  `delivery_instruction` varchar(512) DEFAULT NULL COMMENT '配送信息说明',
  `entry_rule` varchar(512) DEFAULT NULL COMMENT '入场规则',
  `child_purchase` varchar(512) DEFAULT NULL COMMENT '儿童购票',
  `invoice_specification` varchar(512) DEFAULT NULL COMMENT '发票说明',
  `real_ticket_purchase_rule` text COMMENT '实名购票规则',
  `abnormal_order_description` text COMMENT '异常排单说明',
  `kind_reminder` text COMMENT '温馨提示',
  `performance_duration` varchar(100) DEFAULT NULL COMMENT '演出时长',
  `entry_time` varchar(512) DEFAULT NULL COMMENT '入场时间',
  `min_performance_count` int DEFAULT NULL COMMENT '最低演出曲目',
  `main_actor` varchar(100) DEFAULT NULL COMMENT '主要演员',
  `min_performance_duration` varchar(100) DEFAULT NULL COMMENT '最低演出时长',
  `prohibited_item` text COMMENT '禁止携带物品',
  `deposit_specification` varchar(512) DEFAULT NULL COMMENT '寄存说明',
  `total_count` bigint DEFAULT NULL COMMENT '票务平台初始开售时全场可售门票总张数',
  `permit_refund` tinyint(1) NOT NULL DEFAULT '0' COMMENT '是否允许退款 0:不支持退 1:条件退 2:全部退',
  `refund_explain` varchar(512) DEFAULT NULL COMMENT '退款说明',
  `rel_name_ticket_entrance` tinyint(1) NOT NULL DEFAULT '0' COMMENT '实名制购票和入场 1:是 0:否',
  `rel_name_ticket_entrance_explain` varchar(512) DEFAULT NULL COMMENT '实名制购票和入场说明',
  `permit_choose_seat` tinyint(1) NOT NULL DEFAULT '0' COMMENT '是否允许选座 1:允许选座 0:不允许选座',
  `choose_seat_explain` varchar(512) DEFAULT NULL COMMENT '选座说明',
  `electronic_delivery_ticket` tinyint(1) NOT NULL DEFAULT '1' COMMENT '电子票/快递票 0:都没有 1:电子票 2:快递票',
  `electronic_delivery_ticket_explain` varchar(512) DEFAULT NULL COMMENT '电子票说明',
  `electronic_invoice` tinyint(1) NOT NULL DEFAULT '1' COMMENT '电子发票 1:是 0:不是',
  `electronic_invoice_explain` varchar(512) DEFAULT NULL COMMENT '电子发票说明',
  `high_heat` tinyint(1) NOT NULL DEFAULT '0' COMMENT '高热度节目 0:否 1:是',
  `program_status` tinyint(1) NOT NULL DEFAULT '1' COMMENT '节目状态 1:上架 0:下架',
  `issue_time` datetime DEFAULT NULL COMMENT '上架发行时间',
  `create_time` datetime NOT NULL COMMENT '创建时间',
  `edit_time` datetime NOT NULL COMMENT '编辑时间',
  `status` tinyint(1) NOT NULL DEFAULT '1' COMMENT '1:正常 0:删除',
  PRIMARY KEY (`id`),
  KEY `program_group_id_idx` (`program_group_id`) USING BTREE,
  KEY `issue_time_idx` (`issue_time`) USING BTREE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='节目表';

CREATE TABLE `d_program_1` LIKE `d_program_0`;

-- ---------------------------------------------------------------------
-- 节目类型表 d_program_category（广播表：每个库各一份）
-- ---------------------------------------------------------------------
DROP TABLE IF EXISTS `d_program_category`;
CREATE TABLE `d_program_category` (
  `id` bigint NOT NULL AUTO_INCREMENT COMMENT '主键id',
  `parent_id` bigint NOT NULL DEFAULT '0' COMMENT '父id',
  `name` varchar(120) NOT NULL COMMENT '名字',
  `type` int NOT NULL DEFAULT '2' COMMENT '1:一级种类 2:二级种类',
  `create_time` datetime NOT NULL COMMENT '创建时间',
  `edit_time` datetime NOT NULL COMMENT '编辑时间',
  `status` tinyint(1) NOT NULL DEFAULT '1' COMMENT '1:正常 0:删除',
  PRIMARY KEY (`id`),
  UNIQUE KEY `parent_id_name_type_idx` (`parent_id`,`name`,`type`) USING BTREE,
  KEY `parent_id` (`parent_id`),
  KEY `ctype` (`type`)
) ENGINE=InnoDB AUTO_INCREMENT=22 DEFAULT CHARSET=utf8mb3 COMMENT='节目类型表';

-- ---------------------------------------------------------------------
-- 节目分组表 d_program_group_{0,1}（分片键 id）
-- ---------------------------------------------------------------------
DROP TABLE IF EXISTS `d_program_group_0`;
CREATE TABLE `d_program_group_0` (
  `id` bigint NOT NULL COMMENT '主键id',
  `program_json` text NOT NULL COMMENT '节目json',
  `recent_show_time` datetime NOT NULL COMMENT '最近的节目演出时间',
  `create_time` datetime NOT NULL COMMENT '创建时间',
  `edit_time` datetime NOT NULL COMMENT '编辑时间',
  `status` tinyint(1) NOT NULL DEFAULT '1' COMMENT '1:正常 0:删除',
  PRIMARY KEY (`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='节目分组表';

CREATE TABLE `d_program_group_1` LIKE `d_program_group_0`;

-- ---------------------------------------------------------------------
-- 节目演出时间表 d_program_show_time_{0,1}（分片键 program_id）
-- 业务上 1 节目 1 条（代码用 selectOne），但表未加唯一约束
-- ---------------------------------------------------------------------
DROP TABLE IF EXISTS `d_program_show_time_0`;
CREATE TABLE `d_program_show_time_0` (
  `id` bigint NOT NULL COMMENT '主键id',
  `program_id` bigint NOT NULL COMMENT '节目表id',
  `show_time` datetime NOT NULL COMMENT '演出时间',
  `show_day_time` datetime DEFAULT NULL COMMENT '演出时间(精确到天)',
  `show_week_time` varchar(64) NOT NULL COMMENT '演出时间所在的星期',
  `area_id` bigint DEFAULT NULL COMMENT '地区id',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `edit_time` datetime DEFAULT NULL COMMENT '编辑时间',
  `status` tinyint(1) NOT NULL DEFAULT '1' COMMENT '1:正常 0:删除',
  PRIMARY KEY (`id`),
  KEY `program_id_idx` (`program_id`) USING BTREE,
  KEY `show_time_idx` (`show_time`) USING BTREE,
  KEY `show_day_time_idx` (`show_day_time`) USING BTREE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='节目演出时间表';

CREATE TABLE `d_program_show_time_1` LIKE `d_program_show_time_0`;

-- ---------------------------------------------------------------------
-- 座位表 d_seat_{0,1}（分片键 program_id）
-- 注意：id 是 AUTO_INCREMENT（与其余表的雪花 id 不同）
-- ---------------------------------------------------------------------
DROP TABLE IF EXISTS `d_seat_0`;
CREATE TABLE `d_seat_0` (
  `id` bigint NOT NULL AUTO_INCREMENT COMMENT '主键id',
  `program_id` bigint NOT NULL COMMENT '节目表id',
  `ticket_category_id` bigint NOT NULL COMMENT '节目票档id',
  `row_code` int NOT NULL COMMENT '排号',
  `col_code` int NOT NULL COMMENT '列号',
  `seat_type` int NOT NULL COMMENT '座位类型 详见seatType枚举',
  `price` decimal(10,0) NOT NULL COMMENT '座位价格',
  `sell_status` int NOT NULL DEFAULT '1' COMMENT '1未售卖 2锁定 3已售卖',
  `create_time` datetime NOT NULL COMMENT '创建时间',
  `edit_time` datetime NOT NULL COMMENT '编辑时间',
  `status` tinyint(1) NOT NULL DEFAULT '1' COMMENT '1:正常 0:删除',
  PRIMARY KEY (`id`),
  KEY `program_id_idx` (`program_id`) USING BTREE,
  KEY `row_code_idx` (`row_code`) USING BTREE,
  KEY `col_code_idx` (`col_code`) USING BTREE
) ENGINE=InnoDB AUTO_INCREMENT=35531 DEFAULT CHARSET=utf8mb4 COMMENT='座位表';

CREATE TABLE `d_seat_1` LIKE `d_seat_0`;

-- ---------------------------------------------------------------------
-- 节目票档表 d_ticket_category_{0,1}（分片键 program_id）
-- ---------------------------------------------------------------------
DROP TABLE IF EXISTS `d_ticket_category_0`;
CREATE TABLE `d_ticket_category_0` (
  `id` bigint NOT NULL COMMENT '主键id',
  `program_id` bigint NOT NULL COMMENT '节目表id',
  `introduce` varchar(256) NOT NULL COMMENT '介绍',
  `price` decimal(10,0) NOT NULL COMMENT '价格',
  `total_number` bigint NOT NULL COMMENT '总数量',
  `remain_number` bigint NOT NULL COMMENT '剩余数量',
  `create_time` datetime NOT NULL COMMENT '创建时间',
  `edit_time` datetime NOT NULL COMMENT '编辑时间',
  `status` tinyint(1) NOT NULL DEFAULT '1' COMMENT '1:正常 0:删除',
  PRIMARY KEY (`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='节目票档表';

CREATE TABLE `d_ticket_category_1` LIKE `d_ticket_category_0`;

-- =====================================================================
-- 种子数据（库 0 / 分片 0）
-- 3 个节目 id=4,8,12：id%2=0 且 (id/2)%2=0 → ds_0.d_program_0
-- =====================================================================
INSERT INTO `d_program_0`
(`id`,`program_group_id`,`prime`,`area_id`,`program_category_id`,`parent_program_category_id`,`title`,`actor`,`place`,`item_picture`,
 `pre_sell`,`pre_sell_instruction`,`important_notice`,`detail`,`per_order_limit_purchase_count`,`per_account_limit_purchase_count`,
 `refund_ticket_rule`,`delivery_instruction`,`entry_rule`,`child_purchase`,`invoice_specification`,`real_ticket_purchase_rule`,
 `abnormal_order_description`,`kind_reminder`,`performance_duration`,`entry_time`,`min_performance_count`,`main_actor`,
 `min_performance_duration`,`prohibited_item`,`deposit_specification`,`total_count`,`permit_refund`,`refund_explain`,
 `rel_name_ticket_entrance`,`rel_name_ticket_entrance_explain`,`permit_choose_seat`,`choose_seat_explain`,
 `electronic_delivery_ticket`,`electronic_delivery_ticket_explain`,`electronic_invoice`,`electronic_invoice_explain`,
 `high_heat`,`program_status`,`issue_time`,`create_time`,`edit_time`,`status`)
VALUES
(4,4,1,2,11,1,'于文文「魔方视界」巡回演唱会','于文文','MAO Livehouse北京','https://s21.ax1x.com/2024/12/19/pAOK6R1.jpg',
 1,'本商品为预售商品，正式开票后将第一时间为您配票','预售期间下单无法立即配票','<p>演出介绍……</p>',6,6,
 '票品为有价票券，非普通商品，不支持退换','不支持修改配送电话、地址等信息','须打开票夹扫码入场，截图无效','儿童一律凭票入场','演出开始前在订单详情页提交发票申请','一个订单对应一个证件',
 '对于异常订购行为，票务平台有权取消相应订单','请提前规划行程','约90分钟','提前30-60分钟',NULL,'于文文','90分钟','食品、饮料、专业摄录设备、打火机','无寄存处',
 60,0,'票品为有价票券，不支持退换',0,NULL,1,'支持在线选座',1,'电子票',1,'电子发票',1,1,'2026-01-22 11:42:45','2026-01-22 11:42:45','2026-01-22 11:42:45',1),
(8,8,1,2,11,1,'韦礼安「一直都在」音乐会','韦礼安','JDG英特尔电子竞技中心','https://s21.ax1x.com/2024/06/06/pkYEY9K.png',
 1,'本商品为预售商品，正式开票后将第一时间为您配票','预售期间下单无法立即配票','<p>活动介绍……</p>',6,6,
 '票品为有价票券，非普通商品，不支持退换','不支持修改配送电话、地址等信息','须打开票夹扫码入场','儿童一律凭票入场','演出开始前在订单详情页提交发票申请','一张门票对应一个证件',
 '对于异常订购行为，票务平台有权取消相应订单','请提前规划行程','约120分钟','提前30分钟',NULL,'韦礼安','100分钟','食品、饮料、专业摄录设备','无寄存处',
 40,0,'票品为有价票券，不支持退换',1,'凭身份证验票入场',1,'支持在线选座',1,'电子票',1,'电子发票',1,1,'2026-01-22 11:42:45','2026-01-22 11:42:45','2026-01-22 11:42:45',1),
(12,12,1,2,11,1,'「漂洋过海来看你」经典老歌演唱会','众多歌手','本土王牌LIVE','https://s21.ax1x.com/2024/12/19/pAOQQhj.jpg',
 0,NULL,'暂无通知','<p>经典老歌专场……</p>',6,6,
 '票品为有价票券，非普通商品，不支持退换',NULL,'支持二维码电子票、纸质票','儿童一律凭票入场','演出开始前提交发票申请','无需实名购票',
 '对于异常订购行为，票务平台有权取消相应订单','请提前规划行程','约90分钟','提前60分钟',NULL,'群星','90分钟','食品、饮料','无寄存处',
 100,0,'票品为有价票券，不支持退换',0,NULL,1,'支持在线选座',1,'电子票',1,'电子发票',0,1,'2026-01-22 11:42:45','2026-01-22 11:42:45','2026-01-22 11:42:45',1);

-- 分类（1 级 1/2/3，2 级 11~15），广播表在库 0 与库 1 各插一份
INSERT INTO `d_program_category` (`id`,`parent_id`,`name`,`type`,`create_time`,`edit_time`,`status`) VALUES
(1,0,'演唱会',1,'2024-01-07 22:15:00','2024-01-07 22:15:00',1),
(2,0,'话剧歌剧',1,'2024-01-07 22:15:00','2024-01-07 22:15:00',1),
(3,0,'体育',1,'2024-01-07 22:15:00','2024-01-07 22:15:00',1),
(11,1,'livehouse',2,'2024-01-07 22:15:00','2024-01-07 22:15:00',1),
(12,1,'其他',2,'2024-01-07 22:15:00','2024-01-07 22:15:00',1),
(13,1,'音乐节',2,'2024-01-07 22:15:00','2024-01-07 22:15:00',1),
(14,2,'话剧',2,'2024-01-07 22:15:00','2024-01-07 22:15:00',1),
(15,2,'音乐剧',2,'2024-01-07 22:15:00','2024-01-07 22:15:00',1);

-- 分组（id=4,8,12 → ds_0.d_program_group_0）
INSERT INTO `d_program_group_0` (`id`,`program_json`,`recent_show_time`,`create_time`,`edit_time`,`status`) VALUES
(4,'[{"programId":4,"areaId":2,"areaIdName":"北京"}]','2026-02-20 19:00:00','2024-04-30 20:52:00','2026-01-22 11:42:45',1),
(8,'[{"programId":8,"areaId":2,"areaIdName":"北京"}]','2026-01-26 18:30:00','2024-04-30 20:52:00','2026-01-22 11:42:45',1),
(12,'[{"programId":12,"areaId":2,"areaIdName":"北京"}]','2026-02-16 20:30:00','2024-04-30 20:52:00','2026-01-22 11:42:45',1);

-- 演出时间（program_id=4,8,12 → ds_0.d_program_show_time_0）
INSERT INTO `d_program_show_time_0`
(`id`,`program_id`,`show_time`,`show_day_time`,`show_week_time`,`area_id`,`create_time`,`edit_time`,`status`) VALUES
(2,4,'2026-02-20 19:00:00','2026-02-20 00:00:00','周五',NULL,'2024-01-08 00:00:00','2026-01-22 11:42:45',1),
(4,8,'2026-01-26 18:30:00','2026-01-26 00:00:00','周一',NULL,'2024-01-08 00:00:00','2026-01-22 11:42:45',1),
(6,12,'2026-02-16 20:30:00','2026-02-16 00:00:00','周一',NULL,'2024-01-08 00:00:00','2026-01-22 11:42:45',1);

-- 票档（program_id=4,8,12 → ds_0.d_ticket_category_0）
INSERT INTO `d_ticket_category_0`
(`id`,`program_id`,`introduce`,`price`,`total_number`,`remain_number`,`create_time`,`edit_time`,`status`) VALUES
(6,4,'普通票',199,20,20,'2024-01-08 00:00:00','2024-01-08 00:00:00',1),
(7,4,'VIP票',299,20,20,'2024-01-08 00:00:00','2024-01-08 00:00:00',1),
(10,8,'普通票',150,30,30,'2024-01-08 00:00:00','2024-01-08 00:00:00',1),
(11,8,'VIP票',219,20,20,'2024-01-08 00:00:00','2024-01-08 00:00:00',1),
(14,12,'普通票',188,30,30,'2024-01-08 00:00:00','2024-01-08 00:00:00',1),
(15,12,'VIP票',299,20,20,'2024-01-08 00:00:00','2024-01-08 00:00:00',1);

-- 座位（program_id=4 → ds_0.d_seat_0；1 排 3 座 = 299 元票档 7，2 排 3 座 = 199 元票档 6）
INSERT INTO `d_seat_0`
(`id`,`program_id`,`ticket_category_id`,`row_code`,`col_code`,`seat_type`,`price`,`sell_status`,`create_time`,`edit_time`,`status`) VALUES
(1,4,7,1,1,1,299,1,'2024-01-11 19:00:00','2024-01-11 19:00:00',1),
(2,4,7,1,2,1,299,1,'2024-01-11 19:00:00','2024-01-11 19:00:00',1),
(3,4,7,1,3,1,299,1,'2024-01-11 19:00:00','2024-01-11 19:00:00',1),
(4,4,6,2,1,1,199,1,'2024-01-11 19:00:00','2024-01-11 19:00:00',1),
(5,4,6,2,2,1,199,1,'2024-01-11 19:00:00','2024-01-11 19:00:00',1),
(6,4,6,2,3,1,199,1,'2024-01-11 19:00:00','2024-01-11 19:00:00',1);

-- =====================================================================
-- 库 1：ticket_program_1（只建结构；跨库 CREATE ... LIKE 保证结构一致）
-- =====================================================================
USE ticket_program_1;

CREATE TABLE IF NOT EXISTS `d_program_0` LIKE `ticket_program_0`.`d_program_0`;
CREATE TABLE IF NOT EXISTS `d_program_1` LIKE `ticket_program_0`.`d_program_0`;
CREATE TABLE IF NOT EXISTS `d_program_category` LIKE `ticket_program_0`.`d_program_category`;
CREATE TABLE IF NOT EXISTS `d_program_group_0` LIKE `ticket_program_0`.`d_program_group_0`;
CREATE TABLE IF NOT EXISTS `d_program_group_1` LIKE `ticket_program_0`.`d_program_group_0`;
CREATE TABLE IF NOT EXISTS `d_program_show_time_0` LIKE `ticket_program_0`.`d_program_show_time_0`;
CREATE TABLE IF NOT EXISTS `d_program_show_time_1` LIKE `ticket_program_0`.`d_program_show_time_0`;
CREATE TABLE IF NOT EXISTS `d_seat_0` LIKE `ticket_program_0`.`d_seat_0`;
CREATE TABLE IF NOT EXISTS `d_seat_1` LIKE `ticket_program_0`.`d_seat_0`;
CREATE TABLE IF NOT EXISTS `d_ticket_category_0` LIKE `ticket_program_0`.`d_ticket_category_0`;
CREATE TABLE IF NOT EXISTS `d_ticket_category_1` LIKE `ticket_program_0`.`d_ticket_category_0`;

-- 广播表数据必须两库一致
INSERT INTO `d_program_category` (`id`,`parent_id`,`name`,`type`,`create_time`,`edit_time`,`status`) VALUES
(1,0,'演唱会',1,'2024-01-07 22:15:00','2024-01-07 22:15:00',1),
(2,0,'话剧歌剧',1,'2024-01-07 22:15:00','2024-01-07 22:15:00',1),
(3,0,'体育',1,'2024-01-07 22:15:00','2024-01-07 22:15:00',1),
(11,1,'livehouse',2,'2024-01-07 22:15:00','2024-01-07 22:15:00',1),
(12,1,'其他',2,'2024-01-07 22:15:00','2024-01-07 22:15:00',1),
(13,1,'音乐节',2,'2024-01-07 22:15:00','2024-01-07 22:15:00',1),
(14,2,'话剧',2,'2024-01-07 22:15:00','2024-01-07 22:15:00',1),
(15,2,'音乐剧',2,'2024-01-07 22:15:00','2024-01-07 22:15:00',1);
