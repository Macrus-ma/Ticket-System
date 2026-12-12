package com.ticket.gateway.filter;

import com.ticket.common.core.constant.CommonConstants;
import com.ticket.common.core.context.CurrentUser;
import com.ticket.common.core.exception.UnauthorizedException;
import com.ticket.common.core.util.SnowflakeIdGenerator;
import com.ticket.common.security.jwt.JwtTokenProvider;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.core.Ordered;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.http.server.reactive.ServerHttpResponse;
import org.springframework.stereotype.Component;
import org.springframework.util.AntPathMatcher;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Optional;

/**
 * 网关鉴权：JWT 校验通过后向下游注入用户 Header。
 * <p>
 * 与参考实现不同，这里采用“默认拒绝 + 显式白名单”，避免白名单配置漏项导致接口裸奔。
 */
@Component
public class JwtAuthGlobalFilter implements GlobalFilter, Ordered {

    private static final Logger log = LoggerFactory.getLogger(JwtAuthGlobalFilter.class);
    private static final String BEARER_PREFIX = "Bearer ";

    /** 无需登录即可访问的路径（只读资源与登录注册） */
    private static final List<String> PERMIT_ALL_PATTERNS = List.of(
            "/api/user/auth/**",
            "/api/base-data/areas/**",
            "/api/program/programs",
            "/api/program/programs/**",
            "/api/program/categories",
            "/api/program/groups",
            "/api/program/programs/*/show-times",
            "/api/pay/callback/**",
            // 开放 API 走渠道签名（ChannelSignatureGlobalFilter）鉴权，不再要求 JWT
            "/api/open/**",
            "/actuator/**",
            // 统一接口文档：页面 + Swagger UI 静态资源 + 反代各服务 spec 的路由
            "/swagger-ui/**",
            "/swagger-ui.html",
            "/v3/api-docs/**",
            "/api-docs/**",
            "/webjars/**",
            "/favicon.ico"
    );

    private final AntPathMatcher pathMatcher = new AntPathMatcher();
    private final JwtTokenProvider jwtTokenProvider;

    public JwtAuthGlobalFilter(JwtTokenProvider jwtTokenProvider) {
        this.jwtTokenProvider = jwtTokenProvider;
    }

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        String path = exchange.getRequest().getURI().getPath();
        if (isPermitAll(path, exchange)) {
            return chain.filter(exchange);
        }
        Optional<String> token = resolveToken(exchange.getRequest());
        if (token.isEmpty()) {
            return unauthorized(exchange, "未登录或登录已过期");
        }
        try {
            CurrentUser user = jwtTokenProvider.parse(token.get());
            ServerHttpRequest request = exchange.getRequest().mutate()
                    .header(CommonConstants.HEADER_USER_ID, String.valueOf(user.userId()))
                    .header(CommonConstants.HEADER_USER_ROLE, user.role())
                    .build();
            return chain.filter(exchange.mutate().request(request).build());
        } catch (UnauthorizedException e) {
            // parse 对校验失败统一抛 401 语义异常；其他异常不属于本过滤器职责，交给全局错误链处理
            log.debug("JWT 校验失败 path={} error={}", path, e.getMessage());
            return unauthorized(exchange, e.getMessage());
        }
    }

    private boolean isPermitAll(String path, ServerWebExchange exchange) {
        if ("OPTIONS".equalsIgnoreCase(exchange.getRequest().getMethod().name())) {
            return true;
        }
        for (String pattern : PERMIT_ALL_PATTERNS) {
            if (pathMatcher.match(pattern, path)) {
                return true;
            }
        }
        return false;
    }

    /** 从 Authorization / token 头解析令牌；缺失返回空 Optional，调用方统一转 401 */
    private Optional<String> resolveToken(ServerHttpRequest request) {
        String authorization = request.getHeaders().getFirst(HttpHeaders.AUTHORIZATION);
        if (authorization != null && authorization.startsWith(BEARER_PREFIX)) {
            return Optional.of(authorization.substring(BEARER_PREFIX.length()).trim());
        }
        return Optional.ofNullable(request.getHeaders().getFirst("token"))
                .filter(token -> !token.isBlank())
                .map(String::trim);
    }

    private Mono<Void> unauthorized(ServerWebExchange exchange, String message) {
        ServerHttpResponse response = exchange.getResponse();
        response.setStatusCode(HttpStatus.UNAUTHORIZED);
        response.getHeaders().setContentType(MediaType.APPLICATION_JSON);
        String traceId = exchange.getRequest().getHeaders().getFirst(CommonConstants.HEADER_TRACE_ID);
        if (traceId == null || traceId.isBlank()) {
            traceId = SnowflakeIdGenerator.getInstance().nextIdString();
        }
        // 网关层不依赖 Jackson，直接拼接最小 JSON，避免序列化器版本差异
        String body = "{\"code\":40100,\"message\":\"" + escape(message) + "\",\"data\":null,\"traceId\":\"" + traceId + "\"}";
        DataBuffer buffer = response.bufferFactory().wrap(body.getBytes(StandardCharsets.UTF_8));
        return response.writeWith(Mono.just(buffer));
    }

    private String escape(String text) {
        return text == null ? "" : text.replace("\"", "'");
    }

    @Override
    public int getOrder() {
        return Ordered.HIGHEST_PRECEDENCE + 10;
    }
}
