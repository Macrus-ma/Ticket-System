package com.ticket.agent.infrastructure.metrics;

import com.ticket.agent.infrastructure.ai.ModelCircuitBreaker;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * AI 链路指标。所有上报都包在 try/catch 里：指标后端异常绝不能反向影响聊天主链路。
 * <ul>
 *     <li>{@code ticket.ai.chat{result=success|fail|blocked}}：一次聊天请求的最终结果；
 *         失败与“被防护拦截”分开统计，否则注入攻击会把正常失败率抬高；</li>
 *     <li>{@code ticket.ai.tokens}：模型 token 消耗累计值，按实际 usage 累加；</li>
 *     <li>{@code ticket.ai.circuit}：熔断器状态（0=关闭 1=半开 2=打开），用于配置告警。</li>
 * </ul>
 */
@Component
public class AiMetrics {

    private static final Logger log = LoggerFactory.getLogger(AiMetrics.class);

    private static final String CHAT_METRIC = "ticket.ai.chat";

    private static final String TOKEN_METRIC = "ticket.ai.tokens";

    private static final String CIRCUIT_METRIC = "ticket.ai.circuit";

    private final MeterRegistry meterRegistry;

    public AiMetrics(MeterRegistry meterRegistry, ModelCircuitBreaker circuitBreaker) {
        this.meterRegistry = meterRegistry;
        try {
            // micrometer 的 Gauge 默认只持弱引用：这里 lambda 只被 gauge 引用，不加强引用会随时被 GC 回收导致指标变成 NaN
            Gauge.builder(CIRCUIT_METRIC, () -> stateValue(circuitBreaker.state())).
                    description("AI 熔断器状态：0=关闭 1=半开 2=打开").
                    strongReference(true).
                    register(meterRegistry);
        } catch (RuntimeException e) {
            log.warn("注册熔断状态指标失败", e);
        }
    }

    /** 记录一次聊天结果：success / fail / blocked */
    public void chatResult(String result) {
        try {
            meterRegistry.counter(CHAT_METRIC, "result", result).increment();
        } catch (RuntimeException e) {
            log.debug("上报聊天结果指标失败 result={}", result, e);
        }
    }

    /** 累加 token 消耗；0 不产生样本，避免空转请求污染计数 */
    public void recordTokens(int totalTokens) {
        if (totalTokens <= 0) {
            return;
        }
        try {
            meterRegistry.counter(TOKEN_METRIC).increment(totalTokens);
        } catch (RuntimeException e) {
            log.debug("上报 token 指标失败 tokens={}", totalTokens, e);
        }
    }

    private static double stateValue(ModelCircuitBreaker.State state) {
        return switch (state) {
            case CLOSED -> 0D;
            case HALF_OPEN -> 1D;
            case OPEN -> 2D;
        };
    }
}
