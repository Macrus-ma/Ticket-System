package com.ticket.trade.metrics.order;

import com.zaxxer.hikari.metrics.IMetricsTracker;
import io.micrometer.tracing.Tracer;
import lombok.RequiredArgsConstructor;

import java.util.concurrent.TimeUnit;

@RequiredArgsConstructor
final class TracedPoolMetrics implements IMetricsTracker {

    private final IMetricsTracker metrics;
    private final Tracer tracer;
    private final String pool;

    @Override
    public void recordConnectionAcquiredNanos(long nanos) {
        metrics.recordConnectionAcquiredNanos(nanos);
        record("hikari.acquire", nanos);
    }

    @Override
    public void recordConnectionUsageMillis(long millis) {
        metrics.recordConnectionUsageMillis(millis);
        record("hikari.usage", TimeUnit.MILLISECONDS.toNanos(millis));
    }

    // Hikari 在获取或归还时回调，按实际耗时回推开始时间。持有期可能跨多个 Mapper。
    private void record(String operation, long nanos) {
        var parent = tracer.currentSpan();
        if (parent == null || parent.isNoop()) {
            return;
        }
        long end = TimeUnit.MILLISECONDS.toNanos(System.currentTimeMillis());
        tracer.spanBuilder().setParent(parent.context()).name(operation).tag("pool", pool).
                startTimestamp(end - nanos, TimeUnit.NANOSECONDS).start().end(end, TimeUnit.NANOSECONDS);
    }

    @Override
    public void recordConnectionCreatedMillis(long millis) {
        metrics.recordConnectionCreatedMillis(millis);
    }

    @Override
    public void recordConnectionTimeout() {
        metrics.recordConnectionTimeout();
    }

    @Override
    public void close() {
        metrics.close();
    }
}
