-- =====================================================================
-- base_data.sql —— 基础数据服务数据库（ticket_base_data）
-- 说明：库内只有 2 张表。d_area 是全量省市县数据（约 3408 行），此处只保留 10 行代表性种子；
--      d_channel_data 原来只有 0001(pc网站) 一条，此处补齐 0001/0002/0003 三个渠道，
--      其中 RSA 公/私钥用占位串代替（原库为真实 2048 位密钥，属于敏感材料，不在此复制）。
-- =====================================================================

CREATE DATABASE IF NOT EXISTS `ticket_base_data` DEFAULT CHARACTER SET utf8mb4;
USE `ticket_base_data`;

-- ---------------------------------------------------------------------
-- d_area 地区表（省/市/区县 树，parent_id 自关联；municipality=1 表示直辖市/特别行政区）
-- 索引：PRIMARY(id)、parent_id、ctype(type)
-- 注意：type 的注释是 "1:省 2:区 3:县"，但种子数据里 "全国" 的 type=0，
--      业务枚举 AreaType 定义 PROVINCE=1、MUNICIPALITIES=2、PREFECTURE=3，二者语义有偏差（见技术规格文档）。
-- ---------------------------------------------------------------------
DROP TABLE IF EXISTS `d_area`;
CREATE TABLE `d_area` (
  `id` bigint(20) NOT NULL AUTO_INCREMENT COMMENT '区域id',
  `parent_id` bigint(20) NOT NULL DEFAULT '0' COMMENT '父区域id',
  `name` varchar(120) NOT NULL COMMENT '区域名字',
  `type` int(11) NOT NULL DEFAULT '2' COMMENT '1:省 2:区 3:县',
  `municipality` tinyint(1) NOT NULL DEFAULT '0' COMMENT '1:是 0:否',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `edit_time` datetime DEFAULT NULL COMMENT '编辑时间',
  `status` tinyint(1) DEFAULT '1' COMMENT '1:正常 0:删除',
  PRIMARY KEY (`id`),
  KEY `parent_id` (`parent_id`),
  KEY `ctype` (`type`)
) ENGINE=InnoDB AUTO_INCREMENT=3409 DEFAULT CHARSET=utf8 COMMENT='地区表';

INSERT INTO `d_area` (`id`,`parent_id`,`name`,`type`,`municipality`,`create_time`,`edit_time`,`status`) VALUES
(1,0,'全国',0,0,'2024-01-07 22:15:00','2024-01-07 22:15:00',1),
(2,1,'北京',1,1,'2024-01-07 22:15:00','2024-01-07 22:15:00',1),
(3,1,'安徽',1,0,'2024-01-07 22:15:00','2024-01-07 22:15:00',1),
(6,1,'广东',1,0,'2024-01-07 22:15:00','2024-01-07 22:15:00',1),
(7,1,'广西',1,1,'2024-01-07 22:15:00','2024-01-07 22:15:00',1),
(16,1,'江苏',1,0,'2024-01-07 22:15:00','2024-01-07 22:15:00',1),
(25,1,'上海',1,1,'2024-01-07 22:15:00','2024-01-07 22:15:00',1),
(26,1,'四川',1,0,'2024-01-07 22:15:00','2024-01-07 22:15:00',1),
(27,1,'天津',1,1,'2024-01-07 22:15:00','2024-01-07 22:15:00',1),
(30,1,'云南',1,0,'2024-01-07 22:15:00','2024-01-07 22:15:00',1),
(31,1,'浙江',1,0,'2024-01-07 22:15:00','2024-01-07 22:15:00',1),
(32,1,'重庆',1,1,'2024-01-07 22:15:00','2024-01-07 22:15:00',1),
(33,2,'北京',2,0,'2024-01-07 22:15:00','2024-01-07 22:15:00',1);

-- ---------------------------------------------------------------------
-- d_channel_data 渠道基础数据（网关验签 / token 密钥 / 响应加密的密钥来源）
-- 唯一索引：code
-- 关键字段语义：
--   sign_public_key / sign_secret_key : 前端请求体签名（SHA256withRSA）验签用的公钥 / 前端用的私钥
--   data_public_key / data_secret_key : encrypt=v2 时 businessBody 与响应 data 的 RSA 加解密密钥对
--   token_secret                      : 签发 JWT 的 HS256 密钥（每渠道独立）
--   aes_key                           : 历史遗留字段（当前链路未使用）
-- ---------------------------------------------------------------------
DROP TABLE IF EXISTS `d_channel_data`;
CREATE TABLE `d_channel_data` (
  `id` bigint(64) NOT NULL COMMENT 'id',
  `name` varchar(50) DEFAULT NULL COMMENT '名称',
  `code` varchar(50) NOT NULL COMMENT '编码',
  `introduce` varchar(500) DEFAULT NULL COMMENT '介绍描述',
  `sign_public_key` text NOT NULL COMMENT 'rsa签名公钥',
  `sign_secret_key` text NOT NULL COMMENT 'rsa签名秘钥',
  `aes_key` text COMMENT 'aes秘钥',
  `data_public_key` text COMMENT 'rsa参数公钥',
  `data_secret_key` text COMMENT 'rsa参数私钥',
  `token_secret` text NOT NULL COMMENT 'token秘钥',
  `status` int(1) DEFAULT '1' COMMENT '状态 1:启用 0:禁用',
  `edit_time` datetime DEFAULT NULL COMMENT '编辑时间',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  PRIMARY KEY (`id`),
  UNIQUE KEY `code_IDX` (`code`) USING BTREE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='渠道基础数据信息';

INSERT INTO `d_channel_data`
(`id`,`name`,`code`,`introduce`,`sign_public_key`,`sign_secret_key`,`aes_key`,`data_public_key`,`data_secret_key`,`token_secret`,`status`,`edit_time`,`create_time`) VALUES
(7762202481762402304,'pc网站','0001','pc网站平台','REPLACE_WITH_PC_SIGN_PUBLIC_KEY','REPLACE_WITH_PC_SIGN_PRIVATE_KEY',NULL,'REPLACE_WITH_PC_DATA_PUBLIC_KEY','REPLACE_WITH_PC_DATA_PRIVATE_KEY','CSYZWECHAT',1,'2024-01-07 22:15:00','2024-01-07 22:15:00'),
(7762202481762402305,'微信小程序','0002','微信小程序渠道','REPLACE_WITH_WX_MINI_SIGN_PUBLIC_KEY','REPLACE_WITH_WX_MINI_SIGN_PRIVATE_KEY',NULL,'REPLACE_WITH_WX_MINI_DATA_PUBLIC_KEY','REPLACE_WITH_WX_MINI_DATA_PRIVATE_KEY','Ticket_WX_MINI_TOKEN_SECRET',1,'2024-01-07 22:15:00','2024-01-07 22:15:00'),
(7762202481762402306,'支付宝小程序','0003','支付宝小程序渠道','REPLACE_WITH_ALIPAY_MINI_SIGN_PUBLIC_KEY','REPLACE_WITH_ALIPAY_MINI_SIGN_PRIVATE_KEY',NULL,'REPLACE_WITH_ALIPAY_MINI_DATA_PUBLIC_KEY','REPLACE_WITH_ALIPAY_MINI_DATA_PRIVATE_KEY','Ticket_ALIPAY_MINI_TOKEN_SECRET',1,'2024-01-07 22:15:00','2024-01-07 22:15:00');
