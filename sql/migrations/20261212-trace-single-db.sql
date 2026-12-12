-- 持久任务跨服务 W3C traceparent，单库部署。
ALTER TABLE ticket_order.d_order_stock_task ADD COLUMN traceparent VARCHAR(55) NULL;
ALTER TABLE ticket_pay.d_pay_order_notification ADD COLUMN traceparent VARCHAR(55) NULL;
