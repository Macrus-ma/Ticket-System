package com.ticket.notification.infrastructure.config;

import com.ticket.notification.infrastructure.messaging.NotificationUnreadRedisListener;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.listener.ChannelTopic;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;

/**
 * 订阅未读数广播频道。容器负责断线重连，多个通知服务实例监听同一频道。
 */
@Configuration
public class NotificationSseRedisConfig {

    @Bean
    public RedisMessageListenerContainer notificationUnreadListenerContainer(
            RedisConnectionFactory connectionFactory,
            NotificationUnreadRedisListener listener,
            @Value("${ticket.notification.sse.redis-channel:ticket:notification:unread}") String channel) {
        RedisMessageListenerContainer container = new RedisMessageListenerContainer();
        container.setConnectionFactory(connectionFactory);
        container.addMessageListener(listener, new ChannelTopic(channel));
        return container;
    }
}
