package com.ticket.agent.infrastructure.ai;

import com.ticket.agent.infrastructure.config.AgentAiProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.function.LongSupplier;

/**
 * 模型调用熔断器（三态，纯逻辑）。
 * <p>
 * 为什么需要：模型端故障时每个请求都要等一次连接/读取超时（10s 级），会拖满聊天线程池并放大故障；
 * 熔断在连续失败后直接返回降级回答，把“越等越慢”变成“快速失败”，同时用半开探测自动恢复。
 * </p>
 * <p>
 * 状态机：
 * <ul>
 *     <li>CLOSED：正常放行，失败计数累加；</li>
 *     <li>OPEN：冷却期内全部拒绝；冷却结束后允许<b>一个</b>探测请求；</li>
 *     <li>HALF_OPEN：探测进行中其余请求仍被拒绝；探测成功回 CLOSED，失败重新 OPEN 并重新计时。</li>
 * </ul>
 * 本类不依赖 Spring，由 {@code AgentAiConfig} 按配置装配为 Bean；
 * 时钟通过 {@link LongSupplier} 注入，单测可以用假时钟精确控制冷却期，不 sleep、不依赖真实时间。
 * </p>
 */
public class ModelCircuitBreaker {

    private static final Logger log = LoggerFactory.getLogger(ModelCircuitBreaker.class);

    /** 熔断器状态。ordinal 同时用于指标 gauge（0=关闭 1=半开 2=打开），调整顺序需同步改指标含义 */
    public enum State {
        CLOSED, HALF_OPEN, OPEN
    }

    private final int failureThreshold;

    private final long cooldownMillis;

    private final LongSupplier clock;

    private State state = State.CLOSED;

    private int consecutiveFailures;

    private long openUntilMillis;

    /** 半开状态是否已有探测请求在飞，保证只放一个 */
    private boolean probeInFlight;

    /** 配置装配入口：阈值与冷却期来自 ticket.ai.circuit-breaker，时钟取系统时间 */
    public ModelCircuitBreaker(AgentAiProperties properties) {
        this(properties.getCircuitBreaker().getFailureThreshold(),
                properties.getCircuitBreaker().getCooldownMs(),
                System::currentTimeMillis);
    }

    /** 显式参数构造：单测注入假时钟精确控制冷却期，不依赖真实时间 */
    public ModelCircuitBreaker(int failureThreshold, long cooldownMillis, LongSupplier clock) {
        this.failureThreshold = Math.max(1, failureThreshold);
        this.cooldownMillis = Math.max(1L, cooldownMillis);
        this.clock = clock;
    }

    /**
     * 是否允许本次请求调用模型。返回 true 时调用方必须保证后续调用 {@code recordSuccess/recordFailure}，
     * 否则半开状态的探测标记会一直占着，后续请求会被永久拒绝。
     */
    public synchronized boolean allowRequest() {
        long now = clock.getAsLong();
        if (state == State.CLOSED) {
            return true;
        }
        if (state == State.OPEN) {
            if (now < openUntilMillis) {
                return false;
            }
            // 冷却期结束：进入半开，但本次还不算探测，统一走下面的半开分支
            state = State.HALF_OPEN;
            probeInFlight = false;
            log.info("模型熔断冷却结束，进入半开探测");
        }
        if (probeInFlight) {
            return false;
        }
        probeInFlight = true;
        return true;
    }

    /** 调用成功：清空失败计数并关闭熔断 */
    public synchronized void recordSuccess() {
        if (state != State.CLOSED) {
            log.info("模型调用恢复，关闭熔断");
        }
        state = State.CLOSED;
        consecutiveFailures = 0;
        probeInFlight = false;
    }

    /**
     * 非重试类错误（请求参数/鉴权/内容策略）说明模型服务本身可达：不累计失败计数，
     * 但必须释放半开探测标记，否则该模型会永久卡在“探测中”而无法再被尝试。
     */
    public synchronized void recordReachable() {
        probeInFlight = false;
        if (state != State.CLOSED) {
            state = State.CLOSED;
            consecutiveFailures = 0;
        }
    }

    /** 调用失败：未达阈值只计数；半开探测失败或已达阈值则打开并重新计时 */
    public synchronized void recordFailure() {
        probeInFlight = false;
        if (state == State.HALF_OPEN || state == State.OPEN) {
            state = State.OPEN;
            openUntilMillis = clock.getAsLong() + cooldownMillis;
            log.warn("模型半开探测失败，重新打开熔断，冷却 {}ms", cooldownMillis);
            return;
        }
        consecutiveFailures++;
        if (consecutiveFailures >= failureThreshold) {
            state = State.OPEN;
            openUntilMillis = clock.getAsLong() + cooldownMillis;
            log.warn("模型连续失败 {} 次，打开熔断，冷却 {}ms", consecutiveFailures, cooldownMillis);
        }
    }

    /**
     * 当前状态。冷却期已过的 OPEN 对外报告为 HALF_OPEN：指标要反映“现在允许探测”，
     * 而不是等第一个请求进来才变化。
     */
    public synchronized State state() {
        if (state == State.OPEN && clock.getAsLong() >= openUntilMillis) {
            return State.HALF_OPEN;
        }
        return state;
    }

    public synchronized int consecutiveFailures() {
        return consecutiveFailures;
    }
}
