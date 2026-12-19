package com.ticket.notification.domain.channel;

/**
 * 通知渠道 SPI。渠道差异（模板、签名、供应商重试）收敛在实现类里，
 * 应用层只负责按路由创建投递任务并调用 send；第三方失败以异常抛出，由投递重试处理。
 */
public interface NotificationChannel {

    DeliveryChannel channel();

    void send(NotificationChannelMessage message);
}
