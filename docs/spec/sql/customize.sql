-- =====================================================================
-- customize.sql —— 定制化服务数据库（ticket_customize）
-- 职责：网关限流规则（普通规则 d_rule / 深度规则 d_depth_rule）的配置存储，
--      + 触发限流后的调用明细落库（d_api_data，由 Kafka topic 异步写入）。
-- 联动：customize-service 写库后刷新 Redis Hash `ticket-all_rule_hash`（字段 rule / depth_rule），
--      gateway 只读该 Hash 执行 Lua 限流（见技术规格文档「限流」章节）。
-- =====================================================================

CREATE DATABASE IF NOT EXISTS `ticket_customize` DEFAULT CHARACTER SET utf8mb4;
USE `ticket_customize`;

-- ---------------------------------------------------------------------
-- d_api_data 触发限流的请求明细（由 gateway 发 Kafka，customize 消费落库）
-- 索引：create_time / api_address / api_url / call_day_time / call_hour_time / call_minute_time / call_second_time
-- ---------------------------------------------------------------------
DROP TABLE IF EXISTS `d_api_data`;
CREATE TABLE `d_api_data` (
  `id` bigint(20) NOT NULL COMMENT '主键id',
  `head_version` varchar(32) DEFAULT NULL COMMENT '请求版本',
  `api_address` varchar(32) DEFAULT NULL COMMENT '客户端ip',
  `api_method` varchar(32) DEFAULT NULL COMMENT '请求方法',
  `api_body` varchar(200) DEFAULT NULL COMMENT '请求体',
  `api_params` varchar(100) DEFAULT NULL COMMENT '请求参数',
  `api_url` varchar(100) DEFAULT NULL COMMENT '请求路径',
  `call_day_time` varchar(64) DEFAULT NULL COMMENT '按天维度记录请求时间',
  `call_hour_time` varchar(64) DEFAULT NULL COMMENT '按小时维度记录请求时间',
  `call_minute_time` varchar(64) DEFAULT NULL COMMENT '按分钟维度记录请求时间',
  `call_second_time` varchar(64) DEFAULT NULL COMMENT '按秒维度记录请求时间',
  `type` int(11) DEFAULT NULL COMMENT 'api规则生效类型 1一般规则 2深度规则',
  `status` int(11) DEFAULT '1' COMMENT '状态 1:未删除 0:删除(默认1)',
  `edit_time` datetime DEFAULT NULL COMMENT '编辑时间',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  PRIMARY KEY (`id`),
  KEY `idx_create_time` (`create_time`) USING BTREE,
  KEY `idx_api_address` (`api_address`) USING BTREE,
  KEY `idx_api_url` (`api_url`) USING BTREE,
  KEY `idx_call_day_time` (`call_day_time`) USING BTREE,
  KEY `idx_call_hour_time` (`call_hour_time`) USING BTREE,
  KEY `idx_call_minute_time` (`call_minute_time`) USING BTREE,
  KEY `idx_call_second_time` (`call_second_time`) USING BTREE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='api执行表';

INSERT INTO `d_api_data` (`id`,`head_version`,`api_address`,`api_method`,`api_body`,`api_params`,`api_url`,`call_day_time`,`call_hour_time`,`call_minute_time`,`call_second_time`,`type`,`status`,`edit_time`,`create_time`) VALUES
(900000000000000001,'v1','203.0.113.10','POST','{\"businessBody\":\"{}\"}',NULL,'/ticket/user/user/login','2026-03-01','2026-03-01 10','2026-03-01 10:30','2026-03-01 10:30:15',1,1,'2026-03-01 10:30:15','2026-03-01 10:30:15'),
(900000000000000002,'v1','203.0.113.11','POST','{\"businessBody\":\"{}\"}',NULL,'/ticket/user/user/login','2026-03-01','2026-03-01 10','2026-03-01 10:30','2026-03-01 10:30:16',1,1,'2026-03-01 10:30:16','2026-03-01 10:30:16'),
(900000000000000003,'v1','203.0.113.12','POST','{\"businessBody\":\"{}\"}',NULL,'/ticket/program/program/order/create/v2','2026-03-01','2026-03-01 20','2026-03-01 20:00','2026-03-01 20:00:01',2,1,'2026-03-01 20:00:01','2026-03-01 20:00:01'),
(900000000000000004,'v1','203.0.113.13','POST','{\"businessBody\":\"{}\"}',NULL,'/ticket/program/program/order/create/v2','2026-03-01','2026-03-01 20','2026-03-01 20:00','2026-03-01 20:00:02',2,1,'2026-03-01 20:00:02','2026-03-01 20:00:02');

-- ---------------------------------------------------------------------
-- d_depth_rule 深度规则（可在指定时间窗口内使用独立阈值，窗口单位为“当日 HH:mm:ss”）
-- 唯一/普通索引：无（只有主键）；同一时间窗口不能重叠，由 AllRuleService.checkTime 在应用层校验
-- ---------------------------------------------------------------------
DROP TABLE IF EXISTS `d_depth_rule`;
CREATE TABLE `d_depth_rule` (
  `id` bigint(20) NOT NULL COMMENT 'id',
  `start_time_window` varchar(64) NOT NULL COMMENT '[限制开始时间]',
  `end_time_window` varchar(64) NOT NULL COMMENT '[限制结束时间]',
  `stat_time` int(11) NOT NULL COMMENT '统计时间',
  `stat_time_type` int(11) NOT NULL COMMENT '统计时间类型 1:秒 2:分钟',
  `threshold` int(11) NOT NULL COMMENT '调用限制阈值',
  `effective_time` int(11) NOT NULL COMMENT '限制时间',
  `effective_time_type` int(11) NOT NULL COMMENT '限制时间类型 1:秒 2:分钟',
  `limit_api` text COMMENT '限制路径 逗号分割',
  `message` varchar(64) DEFAULT NULL COMMENT '限制访问提示语',
  `status` tinyint(4) DEFAULT '1' COMMENT '状态标识1.正常 0. 禁用  (默认1)',
  `edit_time` datetime DEFAULT NULL COMMENT '编辑时间',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  PRIMARY KEY (`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='深度调用限制规则表';

INSERT INTO `d_depth_rule` (`id`,`start_time_window`,`end_time_window`,`stat_time`,`stat_time_type`,`threshold`,`effective_time`,`effective_time_type`,`limit_api`,`message`,`status`,`edit_time`,`create_time`) VALUES
(910000000000000001,'19:55:00','20:10:00',1,1,50,60,2,'/ticket/program/program/order/create/v1,/ticket/program/program/order/create/v2','抢票时段访问过于频繁，请稍后再试',1,'2026-03-01 09:00:00','2026-03-01 09:00:00'),
(910000000000000002,'20:10:00','20:30:00',1,1,30,60,2,'/ticket/program/program/order/create/v1,/ticket/program/program/order/create/v2','当前抢票人数过多，请稍后再试',1,'2026-03-01 09:00:00','2026-03-01 09:00:00'),
(910000000000000003,'00:00:00','23:59:59',60,2,600,5,2,'/ticket/user/user/login','登录请求过于频繁，请稍后再试',0,'2026-03-01 09:00:00','2026-03-01 09:00:00');

-- ---------------------------------------------------------------------
-- d_rule 普通规则（全局限流规则，应用层保证只有一条：add() 会先 delAll()）
-- 统计口径：stat_time 秒（stat_time_type=1）或分钟（=2）内，同一 (ip[_userId]_url) 超过 threshold 次，
--          则触发限流并写入 redis rule_limit_{commonKey}，持续 effective_time。
-- ---------------------------------------------------------------------
DROP TABLE IF EXISTS `d_rule`;
CREATE TABLE `d_rule` (
  `id` bigint(20) NOT NULL COMMENT 'id',
  `stat_time` int(11) NOT NULL COMMENT '统计时间',
  `stat_time_type` int(11) NOT NULL COMMENT '统计时间类型 1:秒 2:分钟',
  `threshold` int(11) NOT NULL COMMENT '调用限制阈值',
  `effective_time` int(11) NOT NULL COMMENT '限制时间',
  `effective_time_type` int(11) NOT NULL COMMENT '限制时间类型 1:秒 2:分钟',
  `limit_api` text COMMENT '限制路径 逗号分割',
  `message` varchar(64) DEFAULT NULL COMMENT '限制访问提示语',
  `status` tinyint(4) DEFAULT '1' COMMENT '状态标识1.正常 0. 禁用  (默认1)',
  `edit_time` datetime DEFAULT NULL COMMENT '编辑时间',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  PRIMARY KEY (`id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='调用限制规则表';

INSERT INTO `d_rule` (`id`,`stat_time`,`stat_time_type`,`threshold`,`effective_time`,`effective_time_type`,`limit_api`,`message`,`status`,`edit_time`,`create_time`) VALUES
(920000000000000001,1,1,20,60,2,'/ticket/user/user/login,/ticket/program/program/order/create/v1','用户调用太过频繁，稍后再试',1,'2026-03-01 09:00:00','2026-03-01 09:00:00'),
(920000000000000002,1,1,100,30,2,'/ticket/program/program/detail','访问过于频繁，请稍后再试',1,'2026-03-01 09:00:00','2026-03-01 09:00:00');
