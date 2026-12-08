package com.ticket.gateway.filter;

import com.ticket.common.core.constant.CommonConstants;
import com.ticket.gateway.config.RateLimitDimension;
import com.ticket.gateway.config.RateLimitProperties;
import com.ticket.gateway.config.RateLimitRuleProvider;
import com.ticket.gateway.config.RateLimitRuleResolver;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.core.Ordered;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.server.reactive.ServerHttpResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * 网关限流（滑动窗口 + 规则化）。
 * <p>
 * 规则由 {@link RateLimitProperties} 描述、按声明顺序匹配路径，第一条命中的规则决定维度/限额/窗口；
 * 未命中时用默认规则。限流键 = 规则名 + 维度值（用户或 IP），因此不同路径互不影响。
 * Redis 异常时按 {@code fail-open} 配置决定放行还是拒绝：默认放行，优先保证可用性。
 * </p>
 */
@Component
public class RateLimitGlobalFilter implements GlobalFilter, Ordered {

    private static final Logger log = LoggerFactory.getLogger(RateLimitGlobalFilter.class);

    private static final String LIMIT_KEY_PREFIX = CommonConstants.REDIS_KEY_PREFIX + "gateway:limit:";

    private static final String METRIC_BLOCKED = "ticket.gateway.rate_limit.blocked";

    private final RateLimitProperties properties;

    private final GatewayRateLimiter rateLimiter;

    private final MeterRegistry meterRegistry;

    /** 动态规则来源（定制化规则服务），没有该实现时使用 yml 静态规则 */
    private final ObjectProvider<RateLimitRuleProvider> ruleProvider;

    public RateLimitGlobalFilter(RateLimitProperties properties,
                                 GatewayRateLimiter rateLimiter,
                                 MeterRegistry meterRegistry,
                                 ObjectProvider<RateLimitRuleProvider> ruleProvider) {
        this.properties = properties;
        this.rateLimiter = rateLimiter;
        this.meterRegistry = meterRegistry;
        this.ruleProvider = ruleProvider;
    }

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        if (!properties.isEnabled()) {
            return chain.filter(exchange);
        }
        String path = exchange.getRequest().getURI().getPath();
        String userId = exchange.getRequest().getHeaders().getFirst(CommonConstants.HEADER_USER_ID);
        RateLimitProperties effective = effectiveProperties();
        RateLimitRuleResolver.Decision decision = RateLimitRuleResolver.resolve(effective, path, userId != null);
        String identity = decision.dimension() == RateLimitDimension.USER
                ? "user:" + userId
                : "ip:" + resolveIp(exchange);
        String key = LIMIT_KEY_PREFIX + decision.ruleName() + ":" + identity;

        return rateLimiter.acquire(key, decision.limit(), decision.windowSeconds())
                .flatMap(result -> {
                    ServerHttpResponse response = exchange.getResponse();
                    response.getHeaders().set("X-RateLimit-Limit", String.valueOf(decision.limit()));
                    response.getHeaders().set("X-RateLimit-Remaining", String.valueOf(
                            Math.max(0, decision.limit() - result.remaining())));
                    if (result.allowed()) {
                        return chain.filter(exchange);
                    }
                    meterRegistry.counter(METRIC_BLOCKED, "rule", decision.ruleName()).increment();
                    log.warn("网关限流命中 rule={} path={} identity={} retryAfter={}s",
                            decision.ruleName(), path, identity, result.retryAfterSeconds());
                    return tooManyRequests(exchange, result.retryAfterSeconds(), decision.ruleName());
                })
                .onErrorResume(error -> {
                    if (properties.isFailOpen()) {
                        log.warn("限流 Redis 异常，按 fail-open 放行 path={} error={}", path, error.getMessage());
                        return chain.filter(exchange);
                    }
                    log.error("限流 Redis 异常，按 fail-closed 拒绝 path={}", path, error);
                    return tooManyRequests(exchange, decision.windowSeconds(), "redis-error");
                });
    }

    /**
     * 合并动态规则与静态规则：动态规则为空时回退 yml；默认限额/窗口沿用 yml，便于兜底。
     * 这里每次请求构造一个轻量副本，避免把动态列表直接塞进 Spring 绑定的配置对象。
     */
    private RateLimitProperties effectiveProperties() {
        RateLimitRuleProvider provider = ruleProvider.getIfAvailable();
        if (provider == null) {
            return properties;
        }
        List<RateLimitProperties.Rule> dynamicRules = provider.currentRules();
        if (dynamicRules == null || dynamicRules.isEmpty()) {
            return properties;
        }
        RateLimitProperties effective = new RateLimitProperties();
        effective.setEnabled(properties.isEnabled());
        effective.setFailOpen(properties.isFailOpen());
        effective.setDefaultLimit(properties.getDefaultLimit());
        effective.setDefaultWindowSeconds(properties.getDefaultWindowSeconds());
        effective.setRules(dynamicRules);
        return effective;
    }

    private String resolveIp(ServerWebExchange exchange) {
        String forwarded = exchange.getRequest().getHeaders().getFirst("X-Forwarded-For");
        if (forwarded != null && !forwarded.isBlank()) {
            return forwarded.split(",")[0].trim();
        }
        InetSocketAddress remote = exchange.getRequest().getRemoteAddress();
        return remote == null ? "unknown" : remote.getAddress().getHostAddress();
    }

    private Mono<Void> tooManyRequests(ServerWebExchange exchange, long retryAfterSeconds, String ruleName) {
        ServerHttpResponse response = exchange.getResponse();
        response.setStatusCode(HttpStatus.TOO_MANY_REQUESTS);
        response.getHeaders().setContentType(MediaType.APPLICATION_JSON);
        response.getHeaders().set("Retry-After", String.valueOf(Math.max(1L, retryAfterSeconds)));
        String traceId = exchange.getRequest().getHeaders().getFirst(CommonConstants.HEADER_TRACE_ID);
        String body = "{\"code\":42900,\"message\":\"请求过于频繁，请稍后再试\",\"data\":{\"rule\":\""
                + ruleName + "\",\"retryAfterSeconds\":" + Math.max(1L, retryAfterSeconds) + "},"
                + "\"traceId\":\"" + (traceId == null ? "" : traceId) + "\"}";
        DataBuffer buffer = response.bufferFactory().wrap(body.getBytes(StandardCharsets.UTF_8));
        return response.writeWith(Mono.just(buffer));
    }

    @Override
    public int getOrder() {
        // 排在 JWT 过滤器（HIGHEST_PRECEDENCE + 10）之后，确保已登录请求能按用户维度限流
        return Ordered.HIGHEST_PRECEDENCE + 20;
    }
}
