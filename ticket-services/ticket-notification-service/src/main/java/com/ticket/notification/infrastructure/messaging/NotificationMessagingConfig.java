package com.ticket.notification.infrastructure.messaging;

import com.ticket.api.notification.event.NotificationMessaging;
import org.springframework.amqp.core.Binding;
import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.DirectExchange;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.QueueBuilder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 通知队列拓扑。主队列消费失败进入死信交换机和死信队列；
 * 生产方也声明同一组拓扑，避免通知服务尚未启动时消息被交换机丢弃。
 */
@Configuration
public class NotificationMessagingConfig {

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
