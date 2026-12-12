-- =====================================================================
-- admin.sql —— 监控中心（ticket_admin_service）
--
-- ⚠️ 重要说明：
--   参考实现 ticket-admin-service **没有任何数据库**，也不存在 ticket_admin 库。
--   说明：ticket-services/ticket-admin-service 下只有 12 个文件，
--        无 mapper/entity/service，无 MySQL 依赖，pom.xml 无 mysql-connector-j；
--        application.yml 只有 server.port=10082、spring.security、spring.boot.admin。
--   该服务的真实职责是 Spring Boot Admin Server：
--     - @EnableAdminServer + @EnableDiscoveryClient 从 Nacos 拉取所有服务实例
--     - SecurityConfig：表单登录（默认账号 admin/admin），放行 /assets/**、/login、/v3/api-docs/**
--     - MonitorServer extends AbstractStatusChangeNotifier：状态变更 → 钉钉机器人
--     - DingTalkMessage：POST token（配置项 dingtalk.token）发送 text 消息
--
--   因此本文件是为重写版预留的最小运维库建议。
--   如重写版不打算做监控持久化，本文件可整体跳过（脚本仍可直接执行）。
-- =====================================================================

CREATE DATABASE IF NOT EXISTS `ticket_admin` DEFAULT CHARACTER SET utf8mb4;
USE `ticket_admin`;

-- ---------------------------------------------------------------------
-- d_monitor_notify_config（新增建议，参考实现无此表）
-- 用途：把参考实现写死在 application.yml / @Value 里的告警配置（钉钉 token、忽略的状态迁移）
--      落库，支持多环境、多机器人、按服务维度配置，避免改配置要重启。
-- ---------------------------------------------------------------------
DROP TABLE IF EXISTS `d_monitor_notify_config`;
CREATE TABLE `d_monitor_notify_config` (
  `id` bigint NOT NULL COMMENT '主键id',
  `config_name` varchar(128) NOT NULL COMMENT '配置名称',
  `channel` varchar(32) NOT NULL COMMENT '通知渠道 dingtalk/wechat/email',
  `webhook_token` varchar(512) NOT NULL COMMENT 'webhook 或机器人 token（建议由配置中心/环境变量注入，不落库明文）',
  `service_scope` varchar(512) DEFAULT NULL COMMENT '生效服务列表，逗号分隔；NULL 表示全部',
  `ignore_status_changes` varchar(512) DEFAULT NULL COMMENT '忽略的状态迁移，逗号分隔，如 UNKNOWN:UP,DOWN:UP,OFFLINE:UP',
  `status` tinyint(1) NOT NULL DEFAULT '1' COMMENT '1:启用 0:禁用',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  `edit_time` datetime DEFAULT NULL COMMENT '编辑时间',
  PRIMARY KEY (`id`),
  KEY `idx_channel` (`channel`) USING BTREE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='监控告警通知配置表（重建建议）';

INSERT INTO `d_monitor_notify_config`
(`id`,`config_name`,`channel`,`webhook_token`,`service_scope`,`ignore_status_changes`,`status`,`create_time`,`edit_time`) VALUES
(1,'默认钉钉告警','dingtalk','REPLACE_WITH_DINGTALK_WEBHOOK_URL',NULL,'UNKNOWN:UP,DOWN:UP,OFFLINE:UP',1,'2026-01-01 00:00:00','2026-01-01 00:00:00'),
(2,'用户/交易服务专用告警','dingtalk','REPLACE_WITH_DINGTALK_WEBHOOK_URL','ticket-user-service,ticket-order-service,ticket-pay-service','DOWN:UP',1,'2026-01-01 00:00:00','2026-01-01 00:00:00'),
(3,'本地开发（不发送）','dingtalk','',NULL,'UNKNOWN:UP,DOWN:UP,OFFLINE:UP',0,'2026-01-01 00:00:00','2026-01-01 00:00:00');

-- ---------------------------------------------------------------------
-- d_service_instance_snapshot（新增建议，参考实现无此表）
-- 用途：记录服务实例上下线历史，弥补 Spring Boot Admin 只在内存中保存实例状态的短板。
-- ---------------------------------------------------------------------
DROP TABLE IF EXISTS `d_service_instance_snapshot`;
CREATE TABLE `d_service_instance_snapshot` (
  `id` bigint NOT NULL COMMENT '主键id',
  `service_name` varchar(128) NOT NULL COMMENT '服务名（spring.application.name）',
  `instance_id` varchar(256) NOT NULL COMMENT '实例id',
  `health_url` varchar(512) DEFAULT NULL COMMENT '健康检查地址',
  `from_status` varchar(32) DEFAULT NULL COMMENT '变更前状态',
  `to_status` varchar(32) NOT NULL COMMENT '变更后状态',
  `gray` tinyint(1) NOT NULL DEFAULT '0' COMMENT '是否灰度实例（对应 Nacos metadata.gray）',
  `event_time` datetime NOT NULL COMMENT '事件时间',
  `create_time` datetime DEFAULT NULL COMMENT '创建时间',
  PRIMARY KEY (`id`),
  KEY `idx_service_time` (`service_name`,`event_time`) USING BTREE,
  KEY `idx_to_status` (`to_status`) USING BTREE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='服务实例状态变更快照表（重建建议）';

INSERT INTO `d_service_instance_snapshot`
(`id`,`service_name`,`instance_id`,`health_url`,`from_status`,`to_status`,`gray`,`event_time`,`create_time`) VALUES
(10001,'ticket-user-service','ticket-user-service-1','http://10.0.0.11:6082/actuator/health','OFFLINE','UP',0,'2026-03-01 09:00:00','2026-03-01 09:00:00'),
(10002,'ticket-gateway-service','ticket-gateway-service-1','http://10.0.0.10:6085/actuator/health','OFFLINE','UP',0,'2026-03-01 09:00:05','2026-03-01 09:00:05'),
(10003,'ticket-user-service','ticket-user-service-2','http://10.0.0.12:6082/actuator/health','OFFLINE','UP',1,'2026-03-01 09:00:10','2026-03-01 09:00:10'),
(10004,'ticket-base-data-service','ticket-base-data-service-1','http://10.0.0.13:6083/actuator/health','UP','DOWN',0,'2026-03-01 12:30:00','2026-03-01 12:30:00');
