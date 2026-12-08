package com.ticket.order.application.support;

import com.ticket.order.domain.model.OrderOutboxEvent;
import com.ticket.order.domain.model.OutboxStatus;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.LocalDateTime;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 发件箱重试策略单元测试。
 * <p>策略是纯函数，不依赖数据库与 Kafka，覆盖判死边界与退避序列即可。</p>
 */
class OutboxRetryPolicyTest {

    private static final LocalDateTime NOW = LocalDateTime.of(2026, 12, 9, 10, 0, 0);

    private final OutboxRetryPolicy policy = new OutboxRetryPolicy(8, 2000L, 10L, 180L);

    @Test
    @DisplayName("失败次数达到上限时判死")
    void shouldBuryWhenRetryExhausted() {
        OrderOutboxEvent event = event(OutboxStatus.PENDING, 8, NOW.minusSeconds(30));

        assertThat(policy.shouldBury(event, NOW)).isTrue();
    }

    @Test
    @DisplayName("事件超过最大存活时间时判死")
    void shouldBuryWhenTooOld() {
        OrderOutboxEvent event = event(OutboxStatus.SENT, 0, NOW.minusSeconds(181));

        assertThat(policy.shouldBury(event, NOW)).isTrue();
    }

    @Test
    @DisplayName("刚写入、重试未耗尽的事件继续重投")
    void shouldNotBuryActiveEvent() {
        OrderOutboxEvent event = event(OutboxStatus.PENDING, 3, NOW.minusSeconds(20));

        assertThat(policy.shouldBury(event, NOW)).isFalse();
    }

    @Test
    @DisplayName("已终态的事件不再判死，避免覆盖消费结果")
    void shouldNotBuryTerminalEvent() {
        assertThat(policy.shouldBury(event(OutboxStatus.CONSUMED, 99, NOW.minusSeconds(9999)), NOW)).isFalse();
        assertThat(policy.shouldBury(event(OutboxStatus.DEAD, 99, NOW.minusSeconds(9999)), NOW)).isFalse();
    }

    @Test
    @DisplayName("退避按 2s、4s、8s… 指数增长，并封顶 30s")
    void shouldBackoffExponentiallyWithCap() {
        assertThat(Duration.between(NOW, policy.nextRetryAt(NOW, 1))).isEqualTo(Duration.ofSeconds(2));
        assertThat(Duration.between(NOW, policy.nextRetryAt(NOW, 2))).isEqualTo(Duration.ofSeconds(4));
        assertThat(Duration.between(NOW, policy.nextRetryAt(NOW, 3))).isEqualTo(Duration.ofSeconds(8));
        assertThat(Duration.between(NOW, policy.nextRetryAt(NOW, 10))).isEqualTo(Duration.ofSeconds(30));
    }

    @Test
    @DisplayName("已投递未消费的事件在 stale 窗口后重新进入巡检")
    void shouldScheduleStaleCheck() {
        assertThat(policy.staleAt(NOW)).isEqualTo(NOW.plusSeconds(10));
    }

    private OrderOutboxEvent event(OutboxStatus status, int retryCount, LocalDateTime createTime) {
        return new OrderOutboxEvent("ORDER-1", "EVENT-1", "{}", status, retryCount,
                NOW, createTime, null);
    }
}
