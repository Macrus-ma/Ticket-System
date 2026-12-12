package com.ticket.common.web.tracing;

import io.micrometer.tracing.Span;
import io.micrometer.tracing.Tracer;
import io.micrometer.tracing.propagation.Propagator;
import org.springframework.stereotype.Component;

import java.util.HashMap;
import java.util.Map;

/** 在持久任务中保存 W3C 父上下文，任务重试可以继续关联到原请求。 */
@Component
public class TaskTracing {

    private static final String TRACE_PARENT = "traceparent";
    private final Tracer tracer;
    private final Propagator propagator;

    public TaskTracing(Tracer tracer, Propagator propagator) {
        this.tracer = tracer;
        this.propagator = propagator;
    }

    /** 导出当前线程的 W3C traceparent；当前没有活动 Span（非请求线程）时返回 null，调用方按“不关联原请求”处理 */
    public String capture() {
        Span span = tracer.currentSpan();
        if (span == null) {
            return null;
        }
        Map<String, String> headers = new HashMap<>();
        propagator.inject(span.context(), headers, Map::put);
        return headers.get(TRACE_PARENT);
    }

    public void run(String traceparent, String name, Runnable task) {
        Span span = traceparent == null ? tracer.nextSpan().name(name).start()
                : propagator.extract(Map.of(TRACE_PARENT, traceparent), Map::get).name(name).start();
        try (Tracer.SpanInScope ignored = tracer.withSpan(span)) {
            task.run();
        } catch (RuntimeException e) {
            span.error(e);
            throw e;
        } finally {
            span.end();
        }
    }
}
