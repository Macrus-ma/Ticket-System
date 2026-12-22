SET NAMES utf8mb4;

-- ============================================================
-- Ticket-System 节目库：节目、节目分类、票档、库存流水
-- 余票扣减以 Redis 为权威，DB remain_stock 与流水用于对账
-- ============================================================
CREATE DATABASE IF NOT EXISTS `ticket_program` DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;
USE `ticket_program`;

DROP TABLE IF EXISTS `d_program_category`;
CREATE TABLE `d_program_category` (
  `id`          BIGINT      NOT NULL,
  `name`        VARCHAR(50) NOT NULL COMMENT '分类名称：演唱会/话剧/儿童亲子/体育',
  `sort`        INT         NOT NULL DEFAULT 0,
  `status`      TINYINT     NOT NULL DEFAULT 1,
  `create_time` DATETIME    NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `update_time` DATETIME    NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  `deleted`     TINYINT     NOT NULL DEFAULT 0,
  PRIMARY KEY (`id`)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '节目分类';

DROP TABLE IF EXISTS `d_program`;
CREATE TABLE `d_program` (
  `id`          BIGINT        NOT NULL COMMENT '雪花ID',
  `title`       VARCHAR(200)  NOT NULL COMMENT '节目名称',
  `subtitle`    VARCHAR(200)  NOT NULL DEFAULT '' COMMENT '副标题',
  `category_id` BIGINT        NOT NULL COMMENT '节目分类',
  `area_id`     BIGINT        NOT NULL COMMENT '城市ID',
  `city_name`   VARCHAR(50)   NOT NULL DEFAULT '' COMMENT '城市名称（冗余，避免跨服务查询）',
  `venue_name`  VARCHAR(100)  NOT NULL DEFAULT '' COMMENT '场馆名称',
  `show_time`   DATETIME      NOT NULL COMMENT '开演时间',
  `poster_url`  VARCHAR(500)  NOT NULL DEFAULT '' COMMENT '海报地址',
  `description` TEXT          NULL COMMENT '节目介绍',
  `min_price`   DECIMAL(10,2) NOT NULL DEFAULT 0 COMMENT '最低票价（冗余，列表展示）',
  `max_price`   DECIMAL(10,2) NOT NULL DEFAULT 0 COMMENT '最高票价（冗余，列表展示）',
  `status`      TINYINT       NOT NULL DEFAULT 1 COMMENT '1在售 2停售',
  `create_time` DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `update_time` DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  `deleted`     TINYINT       NOT NULL DEFAULT 0,
  PRIMARY KEY (`id`),
  KEY `idx_show_time` (`show_time`),
  KEY `idx_area_status` (`area_id`, `status`),
  KEY `idx_category` (`category_id`)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '节目表';

-- 节目分组：运营按“系列”归集节目，前台按 sort 升序展示启用分组
CREATE TABLE IF NOT EXISTS `d_program_group` (
  `id`          BIGINT      NOT NULL COMMENT '雪花ID',
  `name`        VARCHAR(50) NOT NULL COMMENT '分组名称：演唱会/话剧/亲子',
  `sort`        INT         NOT NULL DEFAULT 0 COMMENT '展示顺序，升序',
  `status`      TINYINT     NOT NULL DEFAULT 1 COMMENT '1启用 0停用',
  `create_time` DATETIME    NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `update_time` DATETIME    NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  `deleted`     TINYINT     NOT NULL DEFAULT 0,
  PRIMARY KEY (`id`)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '节目分组';

-- 演出场次：一个节目可有多场。主表 d_program.show_time 仍是列表展示与下单快照使用的那一场，
-- 场次表只做增量展示与后续扩展（每场独立库存/座位），不改动现有下单链路
CREATE TABLE IF NOT EXISTS `d_program_show_time` (
  `id`          BIGINT   NOT NULL COMMENT '雪花ID',
  `program_id`  BIGINT   NOT NULL COMMENT '节目ID',
  `show_time`   DATETIME NOT NULL COMMENT '开演时间',
  `status`      TINYINT  NOT NULL DEFAULT 1 COMMENT '1启用 0停用',
  `create_time` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `update_time` DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  `deleted`     TINYINT  NOT NULL DEFAULT 0,
  PRIMARY KEY (`id`),
  KEY `idx_program` (`program_id`, `show_time`),
  UNIQUE KEY `uk_program_show` (`program_id`, `show_time`)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '演出场次';

DROP TABLE IF EXISTS `d_ticket_category`;
CREATE TABLE `d_ticket_category` (
  `id`           BIGINT        NOT NULL COMMENT '雪花ID',
  `program_id`   BIGINT        NOT NULL COMMENT '节目ID',
  `show_time_id` BIGINT        NOT NULL,
  `name`         VARCHAR(50)   NOT NULL COMMENT '票档名称',
  `price`        DECIMAL(10,2) NOT NULL COMMENT '单价',
  `total_stock`  INT           NOT NULL COMMENT '总库存',
  `remain_stock` INT           NOT NULL COMMENT '数据库余量（对账基准）',
  `version`      INT           NOT NULL DEFAULT 0 COMMENT '乐观锁版本',
  `status`       TINYINT       NOT NULL DEFAULT 1 COMMENT '1在售 0停售',
  `create_time`  DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `update_time`  DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  `deleted`      TINYINT       NOT NULL DEFAULT 0,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_show_category_name` (`show_time_id`, `name`),
  KEY `idx_program` (`program_id`)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '票档表';

DROP TABLE IF EXISTS `d_stock_log`;
CREATE TABLE `d_stock_log` (
  `id`           BIGINT       NOT NULL,
  `order_number` VARCHAR(64)  NOT NULL COMMENT '订单号',
  `operation_id` VARCHAR(96)  NOT NULL COMMENT '库存操作幂等号：旧接口为 订单号:1/2，按票与改签操作由售后单生成',
  `program_id`   BIGINT       NOT NULL,
  `category_id`  BIGINT       NOT NULL,
  `show_time_id` BIGINT      NULL,
  `show_time`    DATETIME    NULL,
  `category_name` VARCHAR(50) NULL,
  `unit_price`   DECIMAL(10,2) NULL,
  `quantity`     INT          NOT NULL,
  `type`         TINYINT      NOT NULL COMMENT '1扣减 2释放',
  `remain_after` INT          NOT NULL COMMENT '操作后数据库余量',
  `seat_mode`    VARCHAR(20)  NOT NULL DEFAULT 'NONE' COMMENT 'NONE/SPECIFIC/AUTO',
  `seat_info`    VARCHAR(2000) NOT NULL DEFAULT '' COMMENT '本次操作涉及的座位号，逗号分隔',
  `create_time`  DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `update_time`  DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  `deleted`      TINYINT      NOT NULL DEFAULT 0,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_operation_id` (`operation_id`),
  KEY `idx_order_number` (`order_number`),
  KEY `idx_type_created` (`type`, `create_time`, `id`),
  KEY `idx_program_category` (`program_id`, `category_id`)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '库存扣减/释放流水（幂等与对账）';

DROP TABLE IF EXISTS `d_seat`;
CREATE TABLE `d_seat` (
  `id`           BIGINT        NOT NULL COMMENT '雪花ID',
  `program_id`   BIGINT        NOT NULL COMMENT '节目ID',
  `category_id`  BIGINT        NOT NULL COMMENT '票档ID',
  `show_time_id` BIGINT        NOT NULL,
  `seat_no`      VARCHAR(32)   NOT NULL COMMENT '座位号（Redis Hash field）',
  `row_no`       INT           NOT NULL COMMENT '排号',
  `col_no`       INT           NOT NULL COMMENT '座号',
  `area`         VARCHAR(50)   NOT NULL DEFAULT '' COMMENT '区域（取票档名称）',
  `price`        DECIMAL(10,2) NOT NULL COMMENT '座位单价（与票档价格冗余，便于快照）',
  `sell_status`  TINYINT       NOT NULL DEFAULT 0 COMMENT '0未售 1锁定 2已售',
  `order_number` VARCHAR(64)   NULL DEFAULT NULL COMMENT '当前锁定/售出的订单号',
  `version`      INT           NOT NULL DEFAULT 0 COMMENT '乐观锁版本',
  `create_time`  DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP,
  `update_time`  DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
  `deleted`      TINYINT       NOT NULL DEFAULT 0,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_show_seat` (`show_time_id`, `seat_no`),
  KEY `idx_program_category` (`program_id`, `category_id`),
  KEY `idx_order_number` (`order_number`)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '座位表（座位状态权威基准；Redis 座位视图由缓存任务刷新）';

INSERT INTO `d_program_category` (`id`, `name`, `sort`) VALUES
(1, '演唱会', 1), (2, '话剧歌剧', 2), (3, '儿童亲子', 3), (4, '体育比赛', 4);

INSERT INTO `d_program`
(`id`, `title`, `subtitle`, `category_id`, `area_id`, `city_name`, `venue_name`, `show_time`, `poster_url`, `description`, `min_price`, `max_price`, `status`) VALUES
(1001, '周杰伦嘉年华世界巡回演唱会', '北京站', 1, 1, '北京市', '国家体育场（鸟巢）', '2026-12-31 19:30:00', '', '华语乐坛天王周杰伦嘉年华世界巡回演唱会北京站，经典曲目全新舞美。', 680.00, 2000.00, 1),
(1002, '老舍经典话剧《茶馆》', '北京人艺演出季', 2, 1, '北京市', '首都剧场', '2026-12-20 19:30:00', '', '北京人民艺术剧院经典保留剧目，老舍先生同名话剧。', 280.00, 480.00, 1),
(1003, '亲子音乐剧《小王子》', '周末亲子专场', 3, 2, '上海市', '上海文化广场', '2026-12-25 14:00:00', '', '改编自圣埃克苏佩里同名童话，适合 3-12 岁儿童观看。', 180.00, 380.00, 1);

INSERT INTO `d_ticket_category`
(`id`, `program_id`, `show_time_id`, `name`, `price`, `total_stock`, `remain_stock`, `version`, `status`) VALUES
(2001, 1001, 3001, '看台票 680', 680.00, 1000, 1000, 0, 1),
(2002, 1001, 3001, '内场票 1280', 1280.00, 500, 500, 0, 1),
(2003, 1001, 3001, 'VIP 票 2000', 2000.00, 200, 200, 0, 1),
(2004, 1002, 3003, '普通票 280', 280.00, 600, 600, 0, 1),
(2005, 1002, 3003, '前排票 480', 480.00, 200, 200, 0, 1),
(2006, 1003, 3005, '亲子票 180', 180.00, 400, 400, 0, 1),
(2007, 1003, 3005, '贵宾亲子票 380', 380.00, 100, 100, 0, 1),
(2011, 1001, 3002, '看台票 680', 680.00, 1000, 1000, 0, 1),
(2012, 1002, 3004, '普通票 280', 280.00, 600, 600, 0, 1),
(2013, 1003, 3006, '亲子票 180', 180.00, 400, 400, 0, 1);

-- 节目分组种子数据。新增表用 CREATE TABLE IF NOT EXISTS、种子数据用 INSERT IGNORE，
-- 保证脚本可重复执行时不会因为主键冲突失败，也不会清掉已有运营配置
INSERT IGNORE INTO `d_program_group` (`id`, `name`, `sort`, `status`) VALUES
(1, '演唱会', 1, 1),
(2, '话剧', 2, 1),
(3, '亲子', 3, 1);

-- 给现有种子节目各补 1~2 场演出，其中第一条与 d_program.show_time 保持一致，
-- 便于对照“主表那一场”与“场次列表”的展示关系
INSERT IGNORE INTO `d_program_show_time` (`id`, `program_id`, `show_time`, `status`) VALUES
(3001, 1001, '2026-12-31 19:30:00', 1),
(3002, 1001, '2027-01-01 19:30:00', 1),
(3003, 1002, '2026-12-20 19:30:00', 1),
(3004, 1002, '2027-01-10 19:30:00', 1),
(3005, 1003, '2026-12-25 14:00:00', 1),
(3006, 1003, '2027-01-02 10:30:00', 1);

CREATE TABLE IF NOT EXISTS d_stock_reservation (
  order_number VARCHAR(64) NOT NULL,
  released BOOLEAN NOT NULL,
  PRIMARY KEY (order_number)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
CREATE TABLE IF NOT EXISTS d_stock_cache_task (
  category_id BIGINT NOT NULL,
  show_time_id BIGINT NOT NULL,
  revision BIGINT NOT NULL,
  applied_revision BIGINT NOT NULL,
  update_time DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
  PRIMARY KEY (category_id),
  KEY idx_cache_task_updated (update_time, category_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
