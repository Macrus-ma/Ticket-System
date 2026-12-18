package com.ticket.order.application.port;

import com.ticket.order.application.event.OrderCreateEvent;

/**
 * 下单事件发布端口。
 * <p>应用层只依赖这个接口：Kafka 不可用时由实现抛出异常，应用层据此降级为同步落库。</p>
 */
public interface OrderEventPublisher {

    /**
     * 发布下单事件，方法返回代表消息已被 broker 确认（ack=all），不等待消费者落库。
     *
     * @throws IllegalStateException 发送失败（broker 不可达、超时等）
     */
    void publish(OrderCreateEvent event);

    /**
     * 发布订单已在请求线程落单的事件；消费者无需再次落库确认，默认实现退化为普通发布。
     */
    default void publishLocallyCompleted(OrderCreateEvent event) {
        publish(event);
    }
}
