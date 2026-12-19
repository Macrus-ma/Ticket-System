-- 已有单库支付部署升级：支付宝查单补偿需要的调度列与查询索引。
-- 适用：--spring.profiles.active=single-db 且使用 ticket_pay.d_pay_bill 的部署。
ALTER TABLE `ticket_pay`.`d_pay_bill`
  ADD COLUMN `next_query_time` DATETIME NULL COMMENT '支付宝查单补偿下次查询时间' AFTER `pay_time`,
  ADD COLUMN `query_count` INT NOT NULL DEFAULT 0 COMMENT '支付宝查单补偿已查询次数' AFTER `next_query_time`,
  ADD INDEX `idx_alipay_query` (`channel`, `status`, `next_query_time`, `create_time`);
