package com.ticket.api.notification.event;

/**
 * 通知消息在 RabbitMQ 上的拓扑名。生产方与消费方必须使用同一组常量，
 * 否则交换机和队列的声明参数会不一致。
 */
public final class NotificationMessaging {

    public static final String EXCHANGE = "ticket.notification.exchange";

    public static final String QUEUE = "ticket.notification.queue";

    public static final String ROUTING_KEY = "ticket.notification";

    public static final String DEAD_LETTER_EXCHANGE = "ticket.notification.dlx";

    public static final String DEAD_LETTER_QUEUE = "ticket.notification.dlq";

    public static final String DEAD_LETTER_ROUTING_KEY = "ticket.notification.dead";

    private NotificationMessaging() {
    }
}
