package com.ticket.gateway.filter;

import com.ticket.common.core.constant.CommonConstants;
import com.ticket.common.core.util.SnowflakeIdGenerator;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.core.Ordered;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

/**
 * 入口生成 traceId 并透传给下游；下游服务日志统一使用该 traceId 关联。
 */
@Component
public class TraceIdGlobalFilter implements GlobalFilter, Ordered {

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        String traceId = exchange.getRequest().getHeaders().getFirst(CommonConstants.HEADER_TRACE_ID);
        if (traceId == null || traceId.isBlank()) {
            traceId = SnowflakeIdGenerator.getInstance().nextIdString();
        }
        String finalTraceId = traceId;
        ServerHttpRequest request = exchange.getRequest().mutate()
                .headers(headers -> headers.remove(CommonConstants.HEADER_SERVICE_TOKEN))
                .header(CommonConstants.HEADER_TRACE_ID, finalTraceId)
                .build();
        exchange.getResponse().getHeaders().add(CommonConstants.HEADER_TRACE_ID, finalTraceId);
        return chain.filter(exchange.mutate().request(request).build());
    }

    @Override
    public int getOrder() {
        return Ordered.HIGHEST_PRECEDENCE;
    }
}
