package com.ticket.notification.infrastructure.messaging;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ticket.notification.application.port.NotificationUnreadPublisher;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

/**
 * 通过 Redis Pub/Sub 广播未读数。发布失败只记录日志，本实例 SSE 已经直接更新。
 */
@Component
public class RedisNotificationUnreadPublisher implements NotificationUnreadPublisher {

    private static final Logger log = LoggerFactory.getLogger(RedisNotificationUnreadPublisher.class);

    private final StringRedisTemplate redisTemplate;
    private final ObjectMapper objectMapper;
    private final NotificationInstanceIdentity identity;
    private final String channel;

    public RedisNotificationUnreadPublisher(StringRedisTemplate redisTemplate,
                                            ObjectMapper objectMapper,
                                            NotificationInstanceIdentity identity,
                                            @Value("${ticket.notification.sse.redis-channel:ticket:notification:unread}")
                                            String channel) {
        this.redisTemplate = redisTemplate;
        this.objectMapper = objectMapper;
        this.identity = identity;
        this.channel = channel;
    }

    @Override
    public void publish(Long userId, long unreadCount) {
        try {
            String payload = objectMapper.writeValueAsString(
                    new NotificationUnreadBroadcast(identity.id(), userId, unreadCount));
            redisTemplate.convertAndSend(channel, payload);
        } catch (JsonProcessingException | RuntimeException e) {
            log.warn("通知未读数 Redis 广播失败 userId={}", userId, e);
        }
    }
}
