-- 已有分库分表支付库升级：支付宝查单补偿需要的调度列与查询索引。
-- 适用：ticket_pay_0 / ticket_pay_1 各含 d_pay_bill_0、d_pay_bill_1 的部署。
-- 每条 ALTER 只执行一次；重复执行会因列/索引已存在而失败，这是预期行为。
ALTER TABLE `ticket_pay_0`.`d_pay_bill_0`
  ADD COLUMN `next_query_time` DATETIME NULL COMMENT '支付宝查单补偿下次查询时间' AFTER `pay_time`,
  ADD COLUMN `query_count` INT NOT NULL DEFAULT 0 COMMENT '支付宝查单补偿已查询次数' AFTER `next_query_time`,
  ADD INDEX `idx_alipay_query` (`channel`, `status`, `next_query_time`, `create_time`);
ALTER TABLE `ticket_pay_0`.`d_pay_bill_1`
  ADD COLUMN `next_query_time` DATETIME NULL COMMENT '支付宝查单补偿下次查询时间' AFTER `pay_time`,
  ADD COLUMN `query_count` INT NOT NULL DEFAULT 0 COMMENT '支付宝查单补偿已查询次数' AFTER `next_query_time`,
  ADD INDEX `idx_alipay_query` (`channel`, `status`, `next_query_time`, `create_time`);
ALTER TABLE `ticket_pay_1`.`d_pay_bill_0`
  ADD COLUMN `next_query_time` DATETIME NULL COMMENT '支付宝查单补偿下次查询时间' AFTER `pay_time`,
  ADD COLUMN `query_count` INT NOT NULL DEFAULT 0 COMMENT '支付宝查单补偿已查询次数' AFTER `next_query_time`,
  ADD INDEX `idx_alipay_query` (`channel`, `status`, `next_query_time`, `create_time`);
ALTER TABLE `ticket_pay_1`.`d_pay_bill_1`
  ADD COLUMN `next_query_time` DATETIME NULL COMMENT '支付宝查单补偿下次查询时间' AFTER `pay_time`,
  ADD COLUMN `query_count` INT NOT NULL DEFAULT 0 COMMENT '支付宝查单补偿已查询次数' AFTER `next_query_time`,
  ADD INDEX `idx_alipay_query` (`channel`, `status`, `next_query_time`, `create_time`);
