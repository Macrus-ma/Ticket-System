package com.ticket.order.application.support;

import com.ticket.order.domain.model.OrderOutboxEvent;

import java.time.Duration;
import java.time.LocalDateTime;

/**
 * 发件箱重试策略（纯函数，不依赖 Spring，便于单元测试）。
 * <p>
 * 判死条件（满足其一）：
 * <ol>
 *     <li>投递失败次数达到上限 —— broker 长时间不可用，继续重试只会拖住库存；</li>
 *     <li>事件存活时间超过上限 —— 消费者长时间没有落库，宁可释放库存让用户重试。</li>
 * </ol>
 * 退避采用指数增长并封顶，避免 broker 故障恢复瞬间被大量重试打满。
 * </p>
 */
public final class OutboxRetryPolicy {

    /** 退避上限：单次重试间隔不超过 30 秒 */
    private static final long MAX_BACKOFF_MS = 30_000L;

    private final int maxRetries;

    private final long baseBackoffMs;

    private final long staleAfterSeconds;

    private final long deadAfterSeconds;

    public OutboxRetryPolicy(int maxRetries, long baseBackoffMs, long staleAfterSeconds, long deadAfterSeconds) {
        this.maxRetries = Math.max(1, maxRetries);
        this.baseBackoffMs = Math.max(1L, baseBackoffMs);
        this.staleAfterSeconds = Math.max(1L, staleAfterSeconds);
        this.deadAfterSeconds = Math.max(1L, deadAfterSeconds);
    }

    /** 是否应该放弃重投并判死 */
    public boolean shouldBury(OrderOutboxEvent event, LocalDateTime now) {
        if (event.isTerminal()) {
            return false;
        }
        if (event.retryCount() >= maxRetries) {
            return true;
        }
        LocalDateTime createTime = event.createTime();
        return createTime == null || !createTime.isAfter(now.minusSeconds(deadAfterSeconds));
    }

    /** 第 retryCount 次失败后的下一次重试时间（2s、4s、8s、16s，封顶 30s） */
    public LocalDateTime nextRetryAt(LocalDateTime now, int retryCount) {
        int exponent = Math.min(Math.max(retryCount - 1, 0), 4);
        long delayMs = Math.min(baseBackoffMs << exponent, MAX_BACKOFF_MS);
        return now.plus(Duration.ofMillis(delayMs));
    }

    /** 事件已投递但消费者迟迟未确认时的下一次巡检时间 */
    public LocalDateTime staleAt(LocalDateTime now) {
        return now.plusSeconds(staleAfterSeconds);
    }
}
