package com.ticket.order.infrastructure.metrics;

import com.ticket.order.domain.reconcile.ReconcileFindingType;
import com.ticket.order.domain.reconcile.ReconcileSeverity;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.stereotype.Component;

import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 订单业务指标。
 * <p>
 * 为什么需要这些指标：下单失败原因（余票不足 / 重复提交 / 状态非法）是业务健康度的核心信号，
 * 只写日志无法做趋势和告警；对账发现项按 type + severity 打标签后，
 * 可以直接配「任一 ERROR 类型 5 分钟内 &gt; 0 告警」，不需要再写扫描脚本。
 * </p>
 * <p>
 * 计数器按标签组合缓存，避免每次调用都重复查找/注册 Meter，指标代码对主链路的侵入保持在一次 Map 查找。
 * </p>
 */
@Component
public class OrderMetrics {

    /** 下单成功（含幂等重放直接返回已有订单） */
    public static final String RESULT_SUCCESS = "success";
    /** 订单状态不支持（如已取消订单再次支付） */
    public static final String RESULT_STATUS_INVALID = "status_invalid";
    /** 余票不足 */
    public static final String RESULT_STOCK_SHORT = "stock_short";
    /** 重复提交/幂等冲突 */
    public static final String RESULT_DUPLICATE = "duplicate";
    /** 其他失败（依赖服务异常、未知异常） */
    public static final String RESULT_ERROR = "error";

    private final MeterRegistry meterRegistry;
    private final Map<String, Counter> createCounters = new ConcurrentHashMap<>();
    private final Map<String, Counter> findingCounters = new ConcurrentHashMap<>();

    public OrderMetrics(MeterRegistry meterRegistry) {
        this.meterRegistry = meterRegistry;
    }

    /** 下单结果计数：ticket.order.create{result=success|status_invalid|stock_short|duplicate|error} */
    public void countCreate(String result) {
        String normalised = result == null ? RESULT_ERROR : result.toLowerCase(Locale.ROOT);
        createCounters.computeIfAbsent(normalised, key -> Counter.builder("ticket.order.create")
                        .tag("result", normalised)
                        .register(meterRegistry))
                .increment();
    }

    /** 对账发现项计数：ticket.order.reconcile.findings{type,severity}，标签值统一小写 */
    public void countReconcileFinding(ReconcileFindingType type, ReconcileSeverity severity) {
        String key = type.name() + ':' + severity.name();
        findingCounters.computeIfAbsent(key, ignored -> Counter.builder("ticket.order.reconcile.findings")
                        .tag("type", type.name().toLowerCase(Locale.ROOT))
                        .tag("severity", severity.name().toLowerCase(Locale.ROOT))
                        .register(meterRegistry))
                .increment();
    }
}
