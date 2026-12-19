package com.ticket.notification.application.port;

/**
 * 死信重放发布端口，隔离管理端重放逻辑与 RabbitMQ 客户端，便于单测。
 */
public interface NotificationReplayPublisher {

    void publish(String messageId, String messageJson);
}
