package com.ticket.notification.application.port;

/**
 * 未读数跨实例广播端口。实现负责把用户未读数发布到所有通知服务实例，
 * 应用层不依赖具体 Redis 客户端或序列化方式。
 */
public interface NotificationUnreadPublisher {

    void publish(Long userId, long unreadCount);
}
