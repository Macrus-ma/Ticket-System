package com.ticket.trade.notification.infrastructure.messaging;

import com.ticket.api.notification.event.NotificationMessaging;
import org.springframework.amqp.core.Binding;
import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.DirectExchange;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.QueueBuilder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 交易核心在启动时也声明通知拓扑：通知服务尚未启动时，事件也能留在队列里等它恢复。
 * 拓扑名与通知服务的声明必须完全一致，避免 RabbitMQ 因参数不一致拒绝重新声明。
 */
@Configuration
public class NotificationOutboxMessagingConfig {

    @Bean
    public DirectExchange notificationExchange() {
        return new DirectExchange(NotificationMessaging.EXCHANGE, true, false);
    }

    @Bean
    public Queue notificationQueue() {
        return QueueBuilder.durable(NotificationMessaging.QUEUE).
                deadLetterExchange(NotificationMessaging.DEAD_LETTER_EXCHANGE).
                deadLetterRoutingKey(NotificationMessaging.DEAD_LETTER_ROUTING_KEY).
                build();
    }

    @Bean
    public Binding notificationBinding(Queue notificationQueue, DirectExchange notificationExchange) {
        return BindingBuilder.bind(notificationQueue).to(notificationExchange).with(NotificationMessaging.ROUTING_KEY);
    }

    @Bean
    public DirectExchange notificationDeadLetterExchange() {
        return new DirectExchange(NotificationMessaging.DEAD_LETTER_EXCHANGE, true, false);
    }

    @Bean
    public Queue notificationDeadLetterQueue() {
        return QueueBuilder.durable(NotificationMessaging.DEAD_LETTER_QUEUE).build();
    }

    @Bean
    public Binding notificationDeadLetterBinding(Queue notificationDeadLetterQueue,
                                                 DirectExchange notificationDeadLetterExchange) {
        return BindingBuilder.bind(notificationDeadLetterQueue).to(notificationDeadLetterExchange)
                .with(NotificationMessaging.DEAD_LETTER_ROUTING_KEY);
    }
}
