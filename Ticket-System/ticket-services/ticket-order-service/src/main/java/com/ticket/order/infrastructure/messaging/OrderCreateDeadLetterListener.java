package com.ticket.order.infrastructure.messaging;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ticket.order.application.OrderOutboxService;
import com.ticket.order.application.event.OrderCreateEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

/**
 * 死信监听器：异步落单在重试耗尽后仍失败时，把发件箱事件判死并释放库存与幂等键。
 * <p>
 * 判死与补偿都收敛到 {@link OrderOutboxService#markDeadAndCompensate}：
 * 与定时巡检共用同一套 CAS 状态流转，不会出现「死信释放一次、巡检又释放一次」。
 * 这里不抛异常：死信消息本身已经是最后一道兜底，再抛只会无限重投。
 * </p>
 */
@Component
@ConditionalOnProperty(prefix = "ticket.order.async", name = "enabled", havingValue = "true", matchIfMissing = true)
public class OrderCreateDeadLetterListener {

    private static final Logger log = LoggerFactory.getLogger(OrderCreateDeadLetterListener.class);

    private final ObjectMapper objectMapper;
    private final OrderOutboxService outboxService;

    public OrderCreateDeadLetterListener(ObjectMapper objectMapper, OrderOutboxService outboxService) {
        this.objectMapper = objectMapper;
        this.outboxService = outboxService;
    }

    @KafkaListener(
            topics = "${ticket.order.async.topic:order-create}.DLT",
            groupId = "${ticket.order.async.consumer-group:ticket-order-create}-dlt")
    public void onDeadLetter(String payload) {
        try {
            OrderCreateEvent event = objectMapper.readValue(payload, OrderCreateEvent.class);
            outboxService.markDeadAndCompensate(event, "异步落单死信补偿");
            log.error("异步落单进入死信，已判死并释放库存 orderNumber={} userId={}",
                    event.orderNumber(), event.userId());
        } catch (Exception e) {
            // 兜底：发件箱的超时判死任务还会再尝试一次，释放失败由库存对账任务兜底
            log.error("死信处理失败，等待发件箱超时补偿或库存对账兜底 payload={}", payload, e);
        }
    }
}
