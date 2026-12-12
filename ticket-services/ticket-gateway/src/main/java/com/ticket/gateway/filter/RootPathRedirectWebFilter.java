package com.ticket.gateway.filter;

import java.net.URI;

import org.springframework.core.Ordered;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebFilter;
import org.springframework.web.server.WebFilterChain;
import reactor.core.publisher.Mono;

/**
 * 把网关根路径重定向到统一接口文档。
 * 网关只配了 /api/**、/api-docs/** 路由，没有 "/" 处理器：直接打开 http://localhost:8080
 * 会得到 404 空响应，浏览器显示成纯白页，容易被误判成服务没起来。
 * 这里统一跳到同源的 /swagger-ui.html，让网关地址始终有一个可用入口。
 */
@Component
public class RootPathRedirectWebFilter implements WebFilter, Ordered {

    private static final String ROOT_PATH = "/";
    private static final URI DOCUMENTATION_PAGE = URI.create("/swagger-ui.html");

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, WebFilterChain chain) {
        if (!ROOT_PATH.equals(exchange.getRequest().getPath().value())) {
            return chain.filter(exchange);
        }
        exchange.getResponse().setStatusCode(HttpStatus.FOUND);
        exchange.getResponse().getHeaders().setLocation(DOCUMENTATION_PAGE);
        return exchange.getResponse().setComplete();
    }

    @Override
    public int getOrder() {
        return Ordered.HIGHEST_PRECEDENCE;
    }
}
