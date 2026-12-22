package com.ticket.trade.metrics.order;

import com.zaxxer.hikari.metrics.IMetricsTracker;
import io.micrometer.tracing.Span;
import io.micrometer.tracing.Tracer;
import org.apache.ibatis.mapping.MappedStatement;
import org.apache.ibatis.mapping.SqlCommandType;
import org.apache.ibatis.plugin.Invocation;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class DatabaseTracingTest {

    private final Tracer tracer = mock();
    private final Span parent = mock();
    private final Span span = mock(Span.class, RETURNS_SELF);
    private final IMetricsTracker metrics = mock();
    private final TracedPoolMetrics pool = new TracedPoolMetrics(metrics, tracer, "ds_0");
    private final MapperTraceInterceptor interceptor = new MapperTraceInterceptor(tracer);

    @Test
    void forwardsMetricsEvenWithoutSampledRequest() throws Throwable {
        var call = mock(Invocation.class);
        when(call.proceed()).thenReturn(1);
        pool.recordConnectionAcquiredNanos(100);
        assertEquals(1, interceptor.intercept(call));
        when(tracer.currentSpan()).thenReturn(Span.NOOP);
        pool.recordConnectionUsageMillis(5);
        assertEquals(1, interceptor.intercept(call));
        pool.recordConnectionCreatedMillis(7);
        pool.recordConnectionTimeout();
        pool.close();
        verify(metrics).recordConnectionAcquiredNanos(100);
        verify(metrics).recordConnectionUsageMillis(5);
        verify(metrics).recordConnectionCreatedMillis(7);
        verify(metrics).recordConnectionTimeout();
        verify(metrics).close();
        verify(tracer, never()).spanBuilder();
    }

    @Test
    void recordsAcquisitionAndUsageInTheirOriginalUnits() {
        when(tracer.currentSpan()).thenReturn(parent);
        var builder = mock(Span.Builder.class, RETURNS_SELF);
        when(tracer.spanBuilder()).thenReturn(builder);
        when(builder.start()).thenReturn(span);
        pool.recordConnectionAcquiredNanos(123456);
        pool.recordConnectionUsageMillis(7);
        verify(builder).name("hikari.acquire");
        verify(builder).name("hikari.usage");
        verify(builder, times(2)).tag("pool", "ds_0");
        var starts = ArgumentCaptor.forClass(Long.class);
        var ends = ArgumentCaptor.forClass(Long.class);
        verify(builder, times(2)).startTimestamp(starts.capture(), eq(TimeUnit.NANOSECONDS));
        verify(span, times(2)).end(ends.capture(), eq(TimeUnit.NANOSECONDS));
        assertEquals(123456L, ends.getAllValues().getFirst() - starts.getAllValues().getFirst());
        assertEquals(7000000L, ends.getValue() - starts.getValue());
    }

    @Test
    void mapperPreservesResultAndFailureWithoutLoggingArguments() throws Throwable {
        var call = mock(Invocation.class);
        var statement = mock(MappedStatement.class);
        when(statement.getId()).thenReturn("OrderMapper.insert");
        when(statement.getSqlCommandType()).thenReturn(SqlCommandType.INSERT);
        when(call.getArgs()).thenReturn(new Object[]{statement, "private"});
        when(tracer.currentSpan()).thenReturn(parent);
        when(tracer.nextSpan(parent)).thenReturn(span);
        var failure = new IllegalStateException("private");
        when(call.proceed()).thenReturn(1).thenThrow(failure);
        assertEquals(1, interceptor.intercept(call));
        assertSame(failure, assertThrows(IllegalStateException.class, () -> interceptor.intercept(call)));
        verify(span, times(2)).tag("mapper", "OrderMapper.insert");
        verify(span).tag("error.type", "IllegalStateException");
        verify(span, times(2)).end();
    }
}
