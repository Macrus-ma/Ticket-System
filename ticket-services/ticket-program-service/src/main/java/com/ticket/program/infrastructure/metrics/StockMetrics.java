package com.ticket.program.infrastructure.metrics;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.stereotype.Component;

import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 库存业务指标。
 * <p>
 * 为什么要专门加这些计数器：库存扣减失败（余票不足、DB/Redis 漂移）和释放失败是票务系统最贵的故障，
 * 只靠日志无法做趋势与告警。指标按「结果」打标签，可以直接在 Prometheus 上配
 * “5 分钟内 not_enough 占比突增”或“error 计数 > 0 立即告警”，不用改业务代码。
 * </p>
 * <p>
 * Counter 预先按标签缓存，避免每次调用都走一遍 MeterRegistry 查找，也不影响主链路耗时。
 * </p>
 */
@Component
public class StockMetrics {

    /** 扣减成功（含幂等重放复用已有流水的成功返回） */
    public static final String RESULT_SUCCESS = "success";
    /** 余票不足（业务上可预期的失败，占比突增说明库存策略或黄牛流量异常） */
    public static final String RESULT_NOT_ENOUGH = "not_enough";
    /** 其他失败（Redis/DB/依赖异常，必须告警） */
    public static final String RESULT_ERROR = "error";

    private final MeterRegistry meterRegistry;
    private final Map<String, Counter> counters = new ConcurrentHashMap<>();

    public StockMetrics(MeterRegistry meterRegistry) {
        this.meterRegistry = meterRegistry;
    }

    /** 库存扣减结果计数：ticket.stock.deduct{result=success|not_enough|error} */
    public void countDeduct(String result) {
        counter("ticket.stock.deduct", result).increment();
    }

    /** 库存释放结果计数：ticket.stock.release{result=success|error} */
    public void countRelease(String result) {
        counter("ticket.stock.release", result).increment();
    }

    private Counter counter(String name, String result) {
        String normalised = result == null ? RESULT_ERROR : result.toLowerCase(Locale.ROOT);
        String key = name + ':' + normalised;
        return counters.computeIfAbsent(key, ignored -> Counter.builder(name).
                tag("result", normalised).
                register(meterRegistry));
    }
}
