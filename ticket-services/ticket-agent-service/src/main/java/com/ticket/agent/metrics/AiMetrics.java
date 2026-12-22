package com.ticket.agent.metrics;

import com.ticket.agent.ai.ModelCircuitBreaker;
import com.ticket.agent.ai.ModelCircuitBreakerRegistry;
import com.ticket.agent.enums.AssistantType;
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
 *     <li>{@code ticket.ai.circuit{model}}：每个模型独立的熔断器状态（0=关闭 1=半开 2=打开）；</li>
 *     <li>{@code ticket.ai.model.fallback{from,to,result}}：主模型失败后切换到备用模型的尝试。</li>
 * </ul>
 */
@Component
public class AiMetrics {

    private static final Logger log = LoggerFactory.getLogger(AiMetrics.class);

    private static final String CHAT_METRIC = "ticket.ai.chat";

    private static final String TOKEN_METRIC = "ticket.ai.tokens";

    private static final String CIRCUIT_METRIC = "ticket.ai.circuit";

    private final MeterRegistry meterRegistry;

    public AiMetrics(MeterRegistry meterRegistry, ModelCircuitBreakerRegistry circuitBreakers) {
        this.meterRegistry = meterRegistry;
        try {
            // micrometer 的 Gauge 默认只持弱引用：这里 lambda 只被 gauge 引用，不加强引用会随时被 GC 回收导致指标变成 NaN
            for (String modelId : circuitBreakers.modelIds()) {
                Gauge.builder(CIRCUIT_METRIC, circuitBreakers,
                                registry -> stateValue(registry.breaker(modelId).state())).
                        tag("model", modelId).
                        description("AI 模型熔断器状态：0=关闭 1=半开 2=打开").
                        strongReference(true).
                        register(meterRegistry);
            }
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

    /** 记录一次模型 fallback 尝试：from 为失败模型、to 为切换目标、result 为尝试结果。 */
    public void modelFallback(String fromModel, String toModel, String result) {
        try {
            meterRegistry.counter("ticket.ai.model.fallback",
                    "from", fromModel == null ? "-" : fromModel,
                    "to", toModel == null ? "-" : toModel,
                    "result", result).increment();
        } catch (RuntimeException e) {
            log.debug("上报模型 fallback 指标失败", e);
        }
    }

    /**
     * 记录拒答门槛/回答裁判决策，用于统计拒答率、误拒率与裁判失败率。
     *
     * @param type   助手类型
     * @param stage  retrieval（检索门槛）/ judge（生成后裁判）
     * @param result pass/refused/partial/supported/failed/skipped
     */
    public void answerGuard(AssistantType type, String stage, String result) {
        try {
            meterRegistry.counter("ticket.ai.answer.guard",
                    "type", type == null ? "unknown" : type.getCode(),
                    "stage", stage,
                    "result", result).increment();
        } catch (RuntimeException e) {
            log.debug("上报回答防护指标失败 stage={} result={}", stage, result, e);
        }
    }

    /** 预算告警/耗尽与答案缓存事件，便于运营看板观察降级。 */
    public void budgetEvent(String dimension, String result) {
        try {
            meterRegistry.counter("ticket.ai.budget", "dimension", dimension, "result", result).increment();
        } catch (RuntimeException e) {
            log.debug("上报预算指标失败 dimension={} result={}", dimension, result, e);
        }
    }

    /** 累计估算成本（按模型配置价格计算，未配置价格为 0）。 */
    public void recordCost(java.math.BigDecimal cost) {
        if (cost == null || cost.signum() <= 0) {
            return;
        }
        try {
            meterRegistry.counter("ticket.ai.cost").increment(cost.doubleValue());
        } catch (RuntimeException e) {
            log.debug("上报 AI 成本指标失败 cost={}", cost, e);
        }
    }

    /** 工具结果归档/索引/加密操作结果；失败不影响主链路。 */
    public void toolArchive(String target, String result) {
        try {
            meterRegistry.counter("ticket.ai.tool.archive",
                    "target", target == null ? "unknown" : target,
                    "result", result == null ? "unknown" : result).increment();
        } catch (RuntimeException e) {
            log.debug("上报工具归档指标失败 target={} result={}", target, result, e);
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
