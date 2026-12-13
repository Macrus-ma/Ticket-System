package com.ticket.gateway.filter;

import com.ticket.common.core.constant.CommonConstants;
import com.ticket.common.core.context.CurrentUser;
import com.ticket.common.security.identity.ServiceIdentity;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.cloud.gateway.filter.RouteToRequestUrlFilter;
import org.springframework.cloud.gateway.route.Route;
import org.springframework.cloud.gateway.support.ServerWebExchangeUtils;
import org.springframework.core.Ordered;
import org.springframework.http.HttpHeaders;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

@Component
public class GatewayServiceIdentityFilter implements GlobalFilter, Ordered {

    private final ServiceIdentity identity;

    public GatewayServiceIdentityFilter(ServiceIdentity identity) {
        identity.requireSigner();
        this.identity = identity;
    }

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        Route route = exchange.getRequiredAttribute(ServerWebExchangeUtils.GATEWAY_ROUTE_ATTR);
        String target = route.getUri().getHost();
        var request = exchange.getRequest();
        CurrentUser user = exchange.getAttribute(JwtAuthGlobalFilter.USER_ATTRIBUTE);
        String token = identity.gatewayToken(target, request.getMethod().name(), request.getURI().getRawPath(), user);
        var signed = request.mutate().
                headers(headers -> {
                    headers.set(CommonConstants.HEADER_GATEWAY_TOKEN, token);
                    headers.remove(HttpHeaders.AUTHORIZATION);
                    headers.remove(HttpHeaders.COOKIE);
                    headers.remove("token");
                }).
                build();
        return chain.filter(exchange.mutate().request(signed).build());
    }

    @Override
    public int getOrder() {
        // 路径重写完成后签名，仍以路由配置里的服务名作为目标。
        return RouteToRequestUrlFilter.ROUTE_TO_URL_FILTER_ORDER + 1;
    }
}
