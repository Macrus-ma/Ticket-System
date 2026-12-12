-- 持久任务跨服务 W3C traceparent，兼容旧任务空值。
ALTER TABLE ticket_order_0.d_order_stock_task_0 ADD COLUMN traceparent VARCHAR(55) NULL;
ALTER TABLE ticket_order_0.d_order_stock_task_1 ADD COLUMN traceparent VARCHAR(55) NULL;
ALTER TABLE ticket_order_0.d_order_stock_task_2 ADD COLUMN traceparent VARCHAR(55) NULL;
ALTER TABLE ticket_order_0.d_order_stock_task_3 ADD COLUMN traceparent VARCHAR(55) NULL;
ALTER TABLE ticket_order_1.d_order_stock_task_0 ADD COLUMN traceparent VARCHAR(55) NULL;
ALTER TABLE ticket_order_1.d_order_stock_task_1 ADD COLUMN traceparent VARCHAR(55) NULL;
ALTER TABLE ticket_order_1.d_order_stock_task_2 ADD COLUMN traceparent VARCHAR(55) NULL;
ALTER TABLE ticket_order_1.d_order_stock_task_3 ADD COLUMN traceparent VARCHAR(55) NULL;
ALTER TABLE ticket_pay_0.d_pay_order_notification_0 ADD COLUMN traceparent VARCHAR(55) NULL;
ALTER TABLE ticket_pay_0.d_pay_order_notification_1 ADD COLUMN traceparent VARCHAR(55) NULL;
ALTER TABLE ticket_pay_1.d_pay_order_notification_0 ADD COLUMN traceparent VARCHAR(55) NULL;
ALTER TABLE ticket_pay_1.d_pay_order_notification_1 ADD COLUMN traceparent VARCHAR(55) NULL;
