package com.ticket.trade.notification.application.port;

/**
 * 通知消息发布端口，隔离发件箱重试逻辑与具体 MQ 客户端，便于单测。
 */
public interface NotificationEventPublisher {

    void publish(String eventId, String messageJson);
}
