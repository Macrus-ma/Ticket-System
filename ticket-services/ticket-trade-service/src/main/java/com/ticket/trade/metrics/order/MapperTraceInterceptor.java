package com.ticket.trade.metrics.order;

import io.micrometer.tracing.Tracer;
import lombok.RequiredArgsConstructor;
import org.apache.ibatis.cache.CacheKey;
import org.apache.ibatis.executor.Executor;
import org.apache.ibatis.mapping.BoundSql;
import org.apache.ibatis.mapping.MappedStatement;
import org.apache.ibatis.plugin.Interceptor;
import org.apache.ibatis.plugin.Intercepts;
import org.apache.ibatis.plugin.Invocation;
import org.apache.ibatis.plugin.Signature;
import org.apache.ibatis.session.ResultHandler;
import org.apache.ibatis.session.RowBounds;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
@Intercepts({
        @Signature(type = Executor.class, method = "query",
                args = {MappedStatement.class, Object.class, RowBounds.class, ResultHandler.class}),
        // MyBatis-Plus 可能在外层解析 BoundSql 后直接调用六参数重载。
        @Signature(type = Executor.class, method = "query",
                args = {MappedStatement.class, Object.class, RowBounds.class, ResultHandler.class,
                        CacheKey.class, BoundSql.class}),
        @Signature(type = Executor.class, method = "update", args = {MappedStatement.class, Object.class})
})
public class MapperTraceInterceptor implements Interceptor {

    private final Tracer tracer;

    @Override
    public Object intercept(Invocation invocation) throws Throwable {
        var parent = tracer.currentSpan();
        if (parent == null || parent.isNoop()) {
            return invocation.proceed();
        }
        // Mapper 总耗时包括分片路由、取连接和结果映射。禁止记录 SQL 参数及购票人信息。
        var statement = (MappedStatement) invocation.getArgs()[0];
        var span = tracer.nextSpan(parent).name("mybatis." + statement.getSqlCommandType().name()).
                tag("mapper", statement.getId()).start();
        try (var scope = tracer.withSpan(span)) {
            return invocation.proceed();
        } catch (Throwable failure) {
            span.tag("error.type", failure.getClass().getSimpleName());
            throw failure;
        } finally {
            span.end();
        }
    }
}
