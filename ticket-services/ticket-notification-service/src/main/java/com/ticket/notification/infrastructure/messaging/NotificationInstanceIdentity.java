package com.ticket.notification.infrastructure.messaging;

import org.springframework.stereotype.Component;

import java.util.UUID;

/**
 * 通知服务实例标识。Redis Pub/Sub 会回送本实例发布的消息，因此用它跳过自己，
 * 避免本地 SSE 连接收到重复事件。
 */
@Component
public class NotificationInstanceIdentity {

    private final String id = UUID.randomUUID().toString();

    public String id() {
        return id;
    }
}
