package com.ticket.agent.infrastructure.ai;

import com.ticket.agent.infrastructure.config.AgentAiProperties;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 熔断器状态机单测：用假时钟精确控制冷却期，不 sleep、不依赖真实时间。
 */
class ModelCircuitBreakerTest {

    private final AtomicLong now = new AtomicLong(1_000L);

    @Test
    @DisplayName("连续失败未达阈值：仍然放行")
    void shouldStayClosedBelowThreshold() {
        ModelCircuitBreaker breaker = newBreaker(3, 30_000L);

        breaker.recordFailure();
        breaker.recordFailure();

        assertThat(breaker.state()).isEqualTo(ModelCircuitBreaker.State.CLOSED);
        assertThat(breaker.allowRequest()).isTrue();
        assertThat(breaker.consecutiveFailures()).isEqualTo(2);
    }

    @Test
    @DisplayName("达到阈值：打开熔断，冷却期内全部拒绝")
    void shouldOpenAtThreshold() {
        ModelCircuitBreaker breaker = newBreaker(3, 30_000L);

        breaker.recordFailure();
        breaker.recordFailure();
        breaker.recordFailure();

        assertThat(breaker.state()).isEqualTo(ModelCircuitBreaker.State.OPEN);
        assertThat(breaker.allowRequest()).isFalse();

        now.addAndGet(29_999L);
        assertThat(breaker.allowRequest()).isFalse();
    }

    @Test
    @DisplayName("冷却结束：进入半开，只放一个探测请求")
    void shouldAllowSingleProbeAfterCooldown() {
        ModelCircuitBreaker breaker = newBreaker(1, 30_000L);
        breaker.recordFailure();

        now.addAndGet(30_000L);
        assertThat(breaker.state()).isEqualTo(ModelCircuitBreaker.State.HALF_OPEN);
        assertThat(breaker.allowRequest()).isTrue();
        // 探测请求还没返回，第二个请求必须继续被拒绝，避免熔断打开期间被并发打穿
        assertThat(breaker.allowRequest()).isFalse();
    }

    @Test
    @DisplayName("半开探测成功：关闭熔断并允许后续请求")
    void shouldCloseAfterProbeSuccess() {
        ModelCircuitBreaker breaker = newBreaker(1, 30_000L);
        breaker.recordFailure();
        now.addAndGet(30_000L);
        assertThat(breaker.allowRequest()).isTrue();

        breaker.recordSuccess();

        assertThat(breaker.state()).isEqualTo(ModelCircuitBreaker.State.CLOSED);
        assertThat(breaker.consecutiveFailures()).isZero();
        assertThat(breaker.allowRequest()).isTrue();
    }

    @Test
    @DisplayName("半开探测失败：重新打开并重新计时")
    void shouldReopenWhenProbeFails() {
        ModelCircuitBreaker breaker = newBreaker(1, 30_000L);
        breaker.recordFailure();
        now.addAndGet(30_000L);
        assertThat(breaker.allowRequest()).isTrue();

        breaker.recordFailure();

        assertThat(breaker.state()).isEqualTo(ModelCircuitBreaker.State.OPEN);
        assertThat(breaker.allowRequest()).isFalse();

        now.addAndGet(29_999L);
        assertThat(breaker.allowRequest()).isFalse();
        now.addAndGet(1L);
        assertThat(breaker.allowRequest()).isTrue();
    }

    @Test
    @DisplayName("半开探测遇到非重试类错误：释放探测标记并恢复关闭，不会永久卡住")
    void shouldReleaseProbeOnNonRetryableOutcome() {
        ModelCircuitBreaker breaker = newBreaker(1, 30_000L);
        breaker.recordFailure();
        now.addAndGet(30_000L);
        assertThat(breaker.allowRequest()).isTrue();

        breaker.recordReachable();

        assertThat(breaker.state()).isEqualTo(ModelCircuitBreaker.State.CLOSED);
        assertThat(breaker.consecutiveFailures()).isZero();
        // 探针标记已释放：连续两次放行都应为 true
        assertThat(breaker.allowRequest()).isTrue();
        assertThat(breaker.allowRequest()).isTrue();
    }

    @Test
    @DisplayName("成功一次会清零失败计数：中断连续失败不会误触发熔断")
    void shouldResetFailuresOnSuccess() {
        ModelCircuitBreaker breaker = newBreaker(3, 30_000L);

        breaker.recordFailure();
        breaker.recordFailure();
        breaker.recordSuccess();
        breaker.recordFailure();
        breaker.recordFailure();

        assertThat(breaker.state()).isEqualTo(ModelCircuitBreaker.State.CLOSED);
        assertThat(breaker.allowRequest()).isTrue();
    }

    @Test
    @DisplayName("配置来源：阈值可通过 ticket.ai.circuit-breaker 覆盖")
    void shouldReadThresholdFromProperties() {
        AgentAiProperties properties = new AgentAiProperties();
        properties.getCircuitBreaker().setFailureThreshold(2);
        properties.getCircuitBreaker().setCooldownMs(1_000L);
        ModelCircuitBreaker breaker = new ModelCircuitBreaker(properties);

        breaker.recordFailure();
        breaker.recordFailure();

        assertThat(breaker.state()).isEqualTo(ModelCircuitBreaker.State.OPEN);
        assertThat(breaker.allowRequest()).isFalse();
    }

    private ModelCircuitBreaker newBreaker(int threshold, long cooldown) {
        return new ModelCircuitBreaker(threshold, cooldown, now::get);
    }
}
