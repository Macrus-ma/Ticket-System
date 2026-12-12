-- =====================================================================
-- 支付域 DDL + 代表性种子数据（ticket_pay_0 / ticket_pay_1）
-- 分片规则（见 docs/spec/02-ticket.md §1.3）：
--   逻辑表 d_pay_bill / d_refund_bill → ds_{0..1} . xx_{0..1}
--   分片键：out_order_no（字符串，订单号转字符串）
--   库：ds_${Math.abs(out_order_no.hashCode()) % 2}
--   表：xx_${(Math.abs(hashCode).intdiv(2)) % 2}
-- 种子按上述算法（Java String.hashCode）实算放置：
--   "700000000000000001" → hash abs=1118266586 → ticket_pay_0.d_pay_bill_1
--   "700000000000000002" → hash abs=1118266587 → ticket_pay_1.d_pay_bill_1
--   "700000000000000003" → hash abs=1118266588 → ticket_pay_0.d_pay_bill_0
--   "700000000000000004" → hash abs=1118266589 → ticket_pay_1.d_pay_bill_0
--   "700000000000000005" → hash abs=1118266590 → ticket_pay_0.d_pay_bill_1
-- 兼容：MySQL 5.7+ / 8.0
-- =====================================================================

CREATE DATABASE IF NOT EXISTS ticket_pay_0 CHARACTER SET utf8mb4;
CREATE DATABASE IF NOT EXISTS ticket_pay_1 CHARACTER SET utf8mb4;

-- =====================================================================
-- 库 0
-- =====================================================================
USE ticket_pay_0;

-- ---------------------------------------------------------------------
-- 支付表 d_pay_bill_{0,1}
-- 唯一键 out_order_no = 一个订单只能有一条支付单（支付幂等的最终兜底）
-- pay_number / trade_number 字段存在但参考实现代码从不写入
-- ---------------------------------------------------------------------
DROP TABLE IF EXISTS `d_pay_bill_0`;
CREATE TABLE `d_pay_bill_0` (
  `id` bigint(20) NOT NULL COMMENT '主键id',
  `pay_number` varchar(64) DEFAULT NULL COMMENT '支付流水号(代码未写入)',
  `out_order_no` varchar(64) NOT NULL COMMENT '商户订单号(订单号字符串)',
  `pay_channel` varchar(64) DEFAULT NULL COMMENT '支付渠道 alipay/wx',
  `pay_scene` varchar(64) DEFAULT NULL COMMENT '支付环境(代码写死"生产")',
  `subject` varchar(512) DEFAULT NULL COMMENT '订单标题',
  `trade_number` varchar(256) DEFAULT NULL COMMENT '三方交易凭证号(代码未写入)',
  `pay_amount` decimal(10,0) NOT NULL COMMENT '支付金额',
  `pay_bill_type` int(11) NOT NULL COMMENT '支付种类 详细见枚举PayBillType',
  `pay_bill_status` int(11) NOT NULL DEFAULT '1' COMMENT '账单支付状态 1未支付 2已取消 3已支付 4已退单',
  `pay_time` datetime DEFAULT NULL COMMENT '支付时间',
  `create_time` datetime NOT NULL COMMENT '创建时间',
  `edit_time` datetime NOT NULL COMMENT '修改时间',
  `status` tinyint(1) NOT NULL DEFAULT '1' COMMENT '状态 1：未删除 0：删除',
  PRIMARY KEY (`id`),
  UNIQUE KEY `d_pay_bill_out_order_no_IDX` (`out_order_no`) USING BTREE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='支付表';

CREATE TABLE `d_pay_bill_1` LIKE `d_pay_bill_0`;

-- ---------------------------------------------------------------------
-- 退款表 d_refund_bill_{0,1}
-- 唯一键 out_order_no = 一个订单只能退一次（不支持部分多次退款）
-- ---------------------------------------------------------------------
DROP TABLE IF EXISTS `d_refund_bill_0`;
CREATE TABLE `d_refund_bill_0` (
  `id` bigint(20) NOT NULL COMMENT '主键id',
  `out_order_no` varchar(64) NOT NULL COMMENT '商户订单号',
  `pay_bill_id` bigint(20) NOT NULL COMMENT '账单id',
  `refund_amount` decimal(10,0) NOT NULL COMMENT '退款金额',
  `refund_status` int(11) NOT NULL DEFAULT '1' COMMENT '账单退款状态 1：未退款 2：已退款',
  `refund_time` datetime DEFAULT NULL COMMENT '退款时间',
  `reason` varchar(50) DEFAULT NULL COMMENT '退款原因',
  `create_time` datetime NOT NULL COMMENT '创建时间',
  `edit_time` datetime NOT NULL COMMENT '修改时间',
  `status` tinyint(1) NOT NULL DEFAULT '1' COMMENT '状态 1：未删除 0：删除',
  PRIMARY KEY (`id`),
  UNIQUE KEY `d_refund_bill_out_order_no_IDX` (`out_order_no`) USING BTREE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='退款表';

CREATE TABLE `d_refund_bill_1` LIKE `d_refund_bill_0`;

-- ---------------------------------------------------------------------
-- 种子数据（库 0）
-- ---------------------------------------------------------------------
INSERT INTO `d_pay_bill_1`
(`id`,`pay_number`,`out_order_no`,`pay_channel`,`pay_scene`,`subject`,`trade_number`,`pay_amount`,
 `pay_bill_type`,`pay_bill_status`,`pay_time`,`create_time`,`edit_time`,`status`) VALUES
(1,NULL,'700000000000000001','alipay','生产','于文文「魔方视界」巡回演唱会',NULL,299,
 1,4,'2026-02-10 09:51:00','2026-02-10 09:50:10','2026-02-10 10:20:00',1),
(5,NULL,'700000000000000005','alipay','生产','于文文「魔方视界」巡回演唱会',NULL,598,
 1,1,'2026-02-10 10:20:10','2026-02-10 10:20:10','2026-02-10 10:20:10',1);

INSERT INTO `d_pay_bill_0`
(`id`,`pay_number`,`out_order_no`,`pay_channel`,`pay_scene`,`subject`,`trade_number`,`pay_amount`,
 `pay_bill_type`,`pay_bill_status`,`pay_time`,`create_time`,`edit_time`,`status`) VALUES
(3,NULL,'700000000000000003','alipay','生产','于文文「魔方视界」巡回演唱会',NULL,199,
 1,4,'2026-02-10 10:01:00','2026-02-10 10:00:10','2026-02-10 11:00:00',1);

-- 退款：...001 为"订单已取消后钱到账 → 全额退款"补偿路径；...003 为支付后退款
INSERT INTO `d_refund_bill_1`
(`id`,`out_order_no`,`pay_bill_id`,`refund_amount`,`refund_status`,`refund_time`,`reason`,`create_time`,`edit_time`,`status`) VALUES
(1,'700000000000000001',1,299,2,'2026-02-10 10:20:00','延迟订单关闭','2026-02-10 10:20:00','2026-02-10 10:20:00',1);

INSERT INTO `d_refund_bill_0`
(`id`,`out_order_no`,`pay_bill_id`,`refund_amount`,`refund_status`,`refund_time`,`reason`,`create_time`,`edit_time`,`status`) VALUES
(3,'700000000000000003',3,199,2,'2026-02-10 11:00:00','用户申请退票','2026-02-10 11:00:00','2026-02-10 11:00:00',1);

-- =====================================================================
-- 库 1
-- =====================================================================
USE ticket_pay_1;

CREATE TABLE IF NOT EXISTS `d_pay_bill_0` LIKE `ticket_pay_0`.`d_pay_bill_0`;
CREATE TABLE IF NOT EXISTS `d_pay_bill_1` LIKE `ticket_pay_0`.`d_pay_bill_0`;
CREATE TABLE IF NOT EXISTS `d_refund_bill_0` LIKE `ticket_pay_0`.`d_refund_bill_0`;
CREATE TABLE IF NOT EXISTS `d_refund_bill_1` LIKE `ticket_pay_0`.`d_refund_bill_0`;

INSERT INTO `d_pay_bill_1`
(`id`,`pay_number`,`out_order_no`,`pay_channel`,`pay_scene`,`subject`,`trade_number`,`pay_amount`,
 `pay_bill_type`,`pay_bill_status`,`pay_time`,`create_time`,`edit_time`,`status`) VALUES
(2,NULL,'700000000000000002','alipay','生产','于文文「魔方视界」巡回演唱会',NULL,199,
 1,3,'2026-02-10 09:56:00','2026-02-10 09:55:10','2026-02-10 09:56:00',1);

INSERT INTO `d_pay_bill_0`
(`id`,`pay_number`,`out_order_no`,`pay_channel`,`pay_scene`,`subject`,`trade_number`,`pay_amount`,
 `pay_bill_type`,`pay_bill_status`,`pay_time`,`create_time`,`edit_time`,`status`) VALUES
(4,NULL,'700000000000000004','alipay','生产','于文文「魔方视界」巡回演唱会',NULL,299,
 1,2,'2026-02-10 10:05:10','2026-02-10 10:05:10','2026-02-10 10:15:00',1);
