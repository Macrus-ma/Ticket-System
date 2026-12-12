package com.ticket.order.application.job;

import com.ticket.order.application.OrderOutboxService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** 重投未确认事件，并在关闭 Kafka 或投递失败时走同一个建单事务。 */
@Component
public class OrderOutboxRelayJob {

    private static final Logger log = LoggerFactory.getLogger(OrderOutboxRelayJob.class);

    private final OrderOutboxService outboxService;

    public OrderOutboxRelayJob(OrderOutboxService outboxService) {
        this.outboxService = outboxService;
    }

    @Scheduled(fixedDelayString = "${ticket.order.outbox.relay-interval-ms:1000}")
    public void relay() {
        try {
            outboxService.relay();
        } catch (RuntimeException e) {
            // 调度线程抛异常会取消后续任务，这里必须兜住，让下一轮继续巡检
            log.error("发件箱巡检任务异常，等待下一轮重试", e);
        }
    }
}
