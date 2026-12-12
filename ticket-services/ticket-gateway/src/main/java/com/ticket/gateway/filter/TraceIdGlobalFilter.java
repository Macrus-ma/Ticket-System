package com.ticket.gateway.filter;

import com.ticket.common.core.constant.CommonConstants;
import io.micrometer.tracing.Tracer;
import io.micrometer.tracing.propagation.Propagator;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.core.Ordered;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

@Component
public class TraceIdGlobalFilter implements GlobalFilter, Ordered {

    private final Tracer tracer;
    private final Propagator propagator;

    public TraceIdGlobalFilter(Tracer tracer, Propagator propagator) {
        this.tracer = tracer;
        this.propagator = propagator;
    }

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        return Mono.defer(() -> {
            var span = tracer.currentSpan();
            ServerHttpRequest request = exchange.getRequest().mutate().headers(headers -> {
                headers.remove(CommonConstants.HEADER_TRACE_ID);
                headers.remove(CommonConstants.HEADER_SERVICE_TOKEN);
                if (span != null) {
                    propagator.inject(span.context(), headers, (carrier, key, value) -> carrier.set(key, value));
                }
            }).build();
            if (span != null) {
                exchange.getResponse().beforeCommit(() -> {
                    exchange.getResponse().getHeaders().set(CommonConstants.HEADER_TRACE_ID, span.context().traceId());
                    return Mono.empty();
                });
            }
            return chain.filter(exchange.mutate().request(request).build());
        });
    }

    @Override
    public int getOrder() {
        return Ordered.HIGHEST_PRECEDENCE;
    }
}
