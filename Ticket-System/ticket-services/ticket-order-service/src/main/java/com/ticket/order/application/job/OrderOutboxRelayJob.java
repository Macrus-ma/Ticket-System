package com.ticket.order.application.job;

import com.ticket.order.application.OrderOutboxService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 发件箱巡检任务。
 * <p>
 * 独立成 Bean 而不是把 {@code @Scheduled} 写在应用服务上，原因有两个：
 * 一是应用服务要保持可单测（不依赖调度容器）；二是异步落单关闭时不应该启动重投线程。
 * </p>
 */
@Component
@ConditionalOnProperty(prefix = "ticket.order.async", name = "enabled", havingValue = "true", matchIfMissing = true)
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
