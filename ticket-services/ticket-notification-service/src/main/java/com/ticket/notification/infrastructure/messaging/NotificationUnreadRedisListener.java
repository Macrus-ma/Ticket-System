package com.ticket.notification.infrastructure.messaging;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ticket.notification.application.NotificationSseRegistry;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.connection.Message;
import org.springframework.data.redis.connection.MessageListener;
import org.springframework.stereotype.Component;

import java.io.IOException;

/**
 * 订阅其它实例发布的未读数变化并推给本实例中该用户的 SSE 连接。
 * 自己发布的消息按实例标识过滤，避免重复推送。
 */
@Component
@RequiredArgsConstructor
public class NotificationUnreadRedisListener implements MessageListener {

    private static final Logger log = LoggerFactory.getLogger(NotificationUnreadRedisListener.class);

    private final ObjectMapper objectMapper;
    private final NotificationInstanceIdentity identity;
    private final NotificationSseRegistry sseRegistry;

    @Override
    public void onMessage(Message message, byte[] pattern) {
        try {
            NotificationUnreadBroadcast broadcast = objectMapper.readValue(
                    message.getBody(), NotificationUnreadBroadcast.class);
            if (identity.id().equals(broadcast.instanceId()) || broadcast.userId() == null) {
                return;
            }
            sseRegistry.sendToUser(broadcast.userId(), broadcast.unreadCount());
        } catch (IOException | RuntimeException e) {
            log.warn("处理通知未读数 Redis 广播失败", e);
        }
    }
}
