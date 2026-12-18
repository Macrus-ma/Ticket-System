package com.ticket.gateway.filter;

import com.auth0.jwt.JWT;
import com.auth0.jwt.exceptions.JWTDecodeException;
import com.ticket.common.core.constant.CommonConstants;
import com.ticket.common.core.context.CurrentUser;
import com.ticket.common.core.exception.UnauthorizedException;
import com.ticket.common.security.jwt.JwtTokenProvider;
import com.ticket.common.security.jwt.LoginSessions;
import com.ticket.gateway.config.BrowserOrigins;
import com.ticket.gateway.config.ClientIpResolver;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.core.Ordered;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.http.HttpCookie;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.stereotype.Component;
import org.springframework.util.AntPathMatcher;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

@Component
public class JwtAuthGlobalFilter implements GlobalFilter, Ordered {

    public static final String USER_ATTRIBUTE = JwtAuthGlobalFilter.class.getName() + ".user";
    static final String PROGRAM_RATE_LIMIT_USER = JwtAuthGlobalFilter.class.getName() + ".programRateLimitUser";
    public static final String BROWSER_LOGIN = "/api/user/auth/browser-login";

    private static final Logger log = LoggerFactory.getLogger(JwtAuthGlobalFilter.class);
    private static final String BEARER_PREFIX = "Bearer ";
    private static final String MONITOR = "/api/admin/monitor/";
    private static final int MAX_CACHED_TOKENS = 10_000;
    private static final Map<HttpMethod, List<String>> PUBLIC_PATHS = Map.of(
            HttpMethod.GET, List.of("/api/user/auth/captcha",
                    "/api/base-data/areas/tree", "/api/base-data/areas/hot", "/api/base-data/areas/*",
                    "/api/program/programs", "/api/program/programs/*", "/api/program/programs/*/categories",
                    "/api/program/programs/*/seat-map", "/api/program/programs/*/show-times",
                    "/api/program/categories", "/api/program/groups",
                    "/api-docs/*/v3/api-docs"),
            HttpMethod.POST, List.of("/api/user/auth/login", BROWSER_LOGIN, "/api/user/auth/register",
                    "/api/pay/callback/mock"));
    private static final RedisScript<Long> CHECK_SESSION = RedisScript.of("""
            local values = redis.call('MGET', KEYS[1], KEYS[2])
            if values[1] and values[1] == values[2] then
                return 1
            end
            return 0
            """, Long.class);

    private final AntPathMatcher pathMatcher = new AntPathMatcher();
    private final JwtTokenProvider jwtTokenProvider;
    private final ReactiveStringRedisTemplate redis;
    private final BrowserOrigins browserOrigins;
    private final ClientIpResolver clientIpResolver;
    // JWT 签名和声明不可变；缓存解析结果仍需每次校验 Redis 会话，登出/改密立即失效。
    private final ConcurrentHashMap<String, CachedUser> tokenCache = new ConcurrentHashMap<>();

    public JwtAuthGlobalFilter(JwtTokenProvider jwtTokenProvider, ReactiveStringRedisTemplate redis,
                               BrowserOrigins browserOrigins, ClientIpResolver clientIpResolver) {
        this.jwtTokenProvider = jwtTokenProvider;
        this.redis = redis;
        this.browserOrigins = browserOrigins;
        this.clientIpResolver = clientIpResolver;
    }

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        String clientIp = clientIpResolver.resolve(exchange.getRequest());
        ServerHttpRequest request = exchange.getRequest().
                mutate().
                headers(headers -> {
                    headers.remove(CommonConstants.HEADER_USER_ID);
                    headers.remove(CommonConstants.HEADER_USER_ROLE);
                    headers.remove(CommonConstants.HEADER_SERVICE_TOKEN);
                    headers.remove(CommonConstants.HEADER_GATEWAY_TOKEN);
                    // 客户端自带的 IP 头一律丢弃，换成网关按可信代理链解析的结果
                    headers.remove(CommonConstants.HEADER_CLIENT_IP);
                    headers.set(CommonConstants.HEADER_CLIENT_IP, clientIp);
                }).
                build();
        ServerWebExchange sanitized = exchange.mutate().request(request).build();
        HttpMethod method = request.getMethod();
        String path = request.getURI().getPath();
        if (method.equals(HttpMethod.OPTIONS)) {
            exchange.getResponse().setStatusCode(HttpStatus.METHOD_NOT_ALLOWED);
            return exchange.getResponse().setComplete();
        }
        if (method.equals(HttpMethod.POST) && path.equals(BROWSER_LOGIN) && !browserOrigins.allows(request)) {
            return reject(exchange, HttpStatus.FORBIDDEN, 40300, "请求来源不受信任");
        }
        if (isPublic(method, path) || path.startsWith("/api/open/")) {
            if (path.startsWith("/api/program/")) {
                String token = bearer(request);
                HttpCookie cookie = request.getCookies().getFirst(LoginSessions.COOKIE);
                if (token != null || cookie != null) {
                    String credential = token == null ? cookie.getValue() : token;
                    sanitized.getAttributes().put(PROGRAM_RATE_LIMIT_USER,
                            Mono.defer(() -> programRateLimitUser(credential, path)));
                }
            }
            return chain.filter(sanitized);
        }
        String bearer = bearer(request);
        HttpCookie cookie = request.getCookies().getFirst(LoginSessions.COOKIE);
        if (bearer == null && cookie == null) {
            return reject(exchange, HttpStatus.UNAUTHORIZED, 40100, "未登录或登录已过期");
        }
        if (bearer == null && !method.equals(HttpMethod.GET) && !method.equals(HttpMethod.HEAD)
                && !browserOrigins.allows(request)) {
            return reject(exchange, HttpStatus.FORBIDDEN, 40300, "请求来源不受信任");
        }
        CurrentUser user;
        try {
            user = parseCached(bearer == null ? cookie.getValue() : bearer);
        } catch (UnauthorizedException e) {
            return reject(exchange, HttpStatus.UNAUTHORIZED, 40100, e.getMessage());
        }
        if (!hasSession(user)) {
            return reject(exchange, HttpStatus.UNAUTHORIZED, 40100, "未登录或登录已过期");
        }

        return checkSession(user, path).
                flatMap(status -> {
                    if (status == -1L) {
                        return reject(exchange, HttpStatus.SERVICE_UNAVAILABLE, 50300, "会话服务暂不可用，请稍后重试");
                    }
                    if (status == 0L) {
                        return reject(exchange, HttpStatus.UNAUTHORIZED, 40100, "未登录或登录已过期");
                    }
                    if (path.startsWith(MONITOR) && !user.isAdmin()) {
                        return reject(exchange, HttpStatus.FORBIDDEN, 40300, "无权访问该资源");
                    }
                    sanitized.getAttributes().put(USER_ATTRIBUTE, user);
                    sanitized.getResponse().getHeaders().setCacheControl("no-store");
                    return chain.filter(sanitized);
                });
    }

    private Mono<Long> programRateLimitUser(String credential, String path) {
        CurrentUser user;
        try {
            user = parseCached(credential);
        } catch (UnauthorizedException e) {
            return Mono.empty();
        }
        if (!hasSession(user)) {
            return Mono.empty();
        }
        return checkSession(user, path).filter(status -> status == 1).map(status -> user.userId());
    }

    private boolean hasSession(CurrentUser user) {
        return user.sessionId() != null && !user.sessionId().isBlank();
    }

    private CurrentUser parseCached(String credential) {
        long now = System.currentTimeMillis();
        CachedUser cached = tokenCache.get(credential);
        if (cached != null && cached.expiresAtMillis() > now) {
            return cached.user();
        }
        CurrentUser user = jwtTokenProvider.parse(credential);
        try {
            var expiresAt = JWT.decode(credential).getExpiresAt();
            if (expiresAt != null) {
                if (tokenCache.size() >= MAX_CACHED_TOKENS) {
                    tokenCache.entrySet().removeIf(entry -> entry.getValue().expiresAtMillis() <= now);
                }
                if (tokenCache.size() < MAX_CACHED_TOKENS) {
                    tokenCache.put(credential, new CachedUser(user, expiresAt.getTime()));
                }
            }
        } catch (JWTDecodeException e) {
            // 签名已通过时解码过期时间理论上不会失败；失败时退化为每次校验，不影响鉴权结果。
        }
        return user;
    }

    private Mono<Long> checkSession(CurrentUser user, String path) {
        return redis.execute(CHECK_SESSION, LoginSessions.keys(user)).
                next().
                defaultIfEmpty(0L).
                onErrorResume(error -> {
                    log.warn("无法校验登录会话 path={}", path, error);
                    return Mono.just(-1L);
                });
    }

    private record CachedUser(CurrentUser user, long expiresAtMillis) {
    }

    private boolean isPublic(HttpMethod method, String path) {
        return PUBLIC_PATHS.getOrDefault(method, List.of()).
                stream().
                anyMatch(pattern -> pathMatcher.match(pattern, path));
    }

    private String bearer(ServerHttpRequest request) {
        String authorization = request.getHeaders().getFirst(HttpHeaders.AUTHORIZATION);
        if (authorization != null && authorization.startsWith(BEARER_PREFIX)) {
            return authorization.substring(BEARER_PREFIX.length()).trim();
        }
        String token = request.getHeaders().getFirst("token");
        return token == null ? null : token.trim();
    }

    private Mono<Void> reject(ServerWebExchange exchange, HttpStatus status, int code, String message) {
        var response = exchange.getResponse();
        response.setStatusCode(status);
        response.getHeaders().setContentType(MediaType.APPLICATION_JSON);
        String body = "{\"code\":" + code + ",\"message\":\"" + message + "\",\"data\":null}";
        var buffer = response.bufferFactory().wrap(body.getBytes(StandardCharsets.UTF_8));
        return response.writeWith(Mono.just(buffer));
    }

    @Override
    public int getOrder() {
        return Ordered.HIGHEST_PRECEDENCE + 10;
    }
}
