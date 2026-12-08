package com.ticket.gateway.filter;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ticket.gateway.config.ChannelSignatureProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.core.Ordered;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.core.io.buffer.DataBufferFactory;
import org.springframework.core.io.buffer.DataBufferLimitException;
import org.springframework.core.io.buffer.DataBufferUtils;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.http.server.reactive.ServerHttpRequestDecorator;
import org.springframework.http.server.reactive.ServerHttpResponse;
import org.springframework.stereotype.Component;
import org.springframework.util.AntPathMatcher;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * 渠道签名过滤器：对 {@code ticket.gateway.signature.required-paths} 命中的请求做防篡改 + 防重放校验。
 *
 * <h2>校验顺序</h2>
 * <ol>
 *     <li>请求头齐全性 / 格式（缺任一签名头 → 401）；</li>
 *     <li>时间戳偏差在容忍窗口内（否则 401，提示“请求已过期”）；</li>
 *     <li>nonce 写入 Redis（SETNX，TTL 见配置），写入失败说明重放 → 401；</li>
 *     <li>从 Redis Hash 读渠道配置（不存在/禁用 → 403，Redis 异常 → 503，绝不静默放行）；</li>
 *     <li>缓存请求体后按规范验签（失败 → 403），通过后把 body 原样交给下游。</li>
 * </ol>
 *
 * <p>
 * 为什么放在 JWT 过滤器之前（order = HIGHEST_PRECEDENCE + 5）：开放 API 调用方是渠道服务器，
 * 不携带用户 JWT，先做渠道身份校验可以避免无意义的 JWT 解析；同时保证未签名请求在进入路由前就被拒绝。
 * </p>
 * <p>
 * 为什么 Redis 异常返回 503 而不是放行：签名校验完全依赖渠道缓存，缓存不可用时无法判断请求真伪，
 * 放行等于给攻击者一个“打挂 Redis 即可绕过验签”的窗口。签名是开放 API 的唯一安全边界，必须失败关闭。
 * </p>
 */
@Component
public class ChannelSignatureGlobalFilter implements GlobalFilter, Ordered {

    private static final Logger log = LoggerFactory.getLogger(ChannelSignatureGlobalFilter.class);

    /** 请求体缓存上限 1MB：签名需要完整 body，超限直接拒绝，避免大包把网关内存打爆 */
    private static final int MAX_CACHED_BODY_BYTES = 1024 * 1024;

    /** nonce 长度上限：nonce 会拼进 Redis key，限制长度防止超长 key 攻击 */
    private static final int MAX_NONCE_LENGTH = 128;

    /** 只接受纯数字时间戳，避免把任意字符串丢给 Long.parseLong 触发异常分支 */
    private static final Pattern TIMESTAMP_PATTERN = Pattern.compile("^\\d{1,19}$");

    /** 渠道编码规则与 base-data 管理端保持一致：字母/数字/下划线/中划线，最长 20 */
    private static final Pattern CHANNEL_CODE_PATTERN = Pattern.compile("^[A-Za-z0-9_-]{1,20}$");

    private static final AntPathMatcher PATH_MATCHER = new AntPathMatcher();

    /**
     * 网关 classpath 上的 JSON 库是 Jackson2（由 eureka client / actuator 等传递依赖提供），
     * 这里显式使用 com.fasterxml.jackson，不要换成 Spring Boot 4 默认的 tools.jackson。
     */
    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();

    private static final int CODE_UNAUTHORIZED = 40100;
    private static final int CODE_FORBIDDEN = 40300;
    private static final int CODE_REQUEST_BODY_ERROR = 40002;
    private static final int CODE_SERVICE_UNAVAILABLE = 50300;

    private final ChannelSignatureProperties properties;

    private final ReactiveStringRedisTemplate redisTemplate;

    public ChannelSignatureGlobalFilter(ChannelSignatureProperties properties,
                                        ReactiveStringRedisTemplate redisTemplate) {
        this.properties = properties;
        this.redisTemplate = redisTemplate;
    }

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        if (!properties.isEnabled()) {
            return chain.filter(exchange);
        }
        ServerHttpRequest request = exchange.getRequest();
        // CORS 预检不带业务 body 与签名，直接放行；真正的业务请求仍会走完整校验
        if (HttpMethod.OPTIONS.equals(request.getMethod())) {
            return chain.filter(exchange);
        }
        String path = request.getURI().getPath();
        if (!requiresSignature(path)) {
            return chain.filter(exchange);
        }

        ChannelSignatureProperties.Headers headers = properties.getHeaders();
        String channelCode = header(request, headers.getChannel());
        if (isBlank(channelCode)) {
            return unauthorized(exchange, "缺少渠道编码请求头 " + headers.getChannel());
        }
        if (!CHANNEL_CODE_PATTERN.matcher(channelCode).matches()) {
            return unauthorized(exchange, "渠道编码格式不正确");
        }
        String timestampValue = header(request, headers.getTimestamp());
        if (isBlank(timestampValue)) {
            return unauthorized(exchange, "缺少签名时间戳请求头 " + headers.getTimestamp());
        }
        String nonce = header(request, headers.getNonce());
        if (isBlank(nonce)) {
            return unauthorized(exchange, "缺少签名随机串请求头 " + headers.getNonce());
        }
        String sign = header(request, headers.getSign());
        if (isBlank(sign)) {
            return unauthorized(exchange, "缺少签名请求头 " + headers.getSign());
        }
        if (nonce.length() > MAX_NONCE_LENGTH) {
            return unauthorized(exchange, "签名随机串过长，最多 " + MAX_NONCE_LENGTH + " 个字符");
        }
        // 签名必须是合法 Base64：格式错误属于请求问题（401），不要混同为验签失败（403）
        try {
            Base64.getDecoder().decode(sign);
        } catch (IllegalArgumentException e) {
            return unauthorized(exchange, "签名格式不正确，应为 Base64 编码的 SHA256withRSA 结果");
        }
        if (!TIMESTAMP_PATTERN.matcher(timestampValue).matches()) {
            return unauthorized(exchange, "签名时间戳格式不正确，应为毫秒时间戳");
        }
        long timestamp;
        try {
            timestamp = Long.parseLong(timestampValue);
        } catch (NumberFormatException e) {
            return unauthorized(exchange, "签名时间戳格式不正确，应为毫秒时间戳");
        }
        long toleranceMillis = Math.max(0L, properties.getTimestampToleranceSeconds()) * 1000L;
        if (Math.abs(System.currentTimeMillis() - timestamp) > toleranceMillis) {
            return unauthorized(exchange, "请求已过期，请校准系统时间后重试");
        }

        String nonceKey = properties.getNonceKeyPrefix() + nonce;
        Duration nonceTtl = Duration.ofSeconds(Math.max(1L, properties.getNonceTtlSeconds()));
        return redisTemplate.opsForValue()
                .setIfAbsent(nonceKey, "1", nonceTtl)
                // 只把 nonce 写入失败映射成“依赖不可用”，避免把下游路由异常也误判成 Redis 故障
                .onErrorMap(SignatureDependencyException::new)
                .flatMap(acquired -> {
                    if (!Boolean.TRUE.equals(acquired)) {
                        log.warn("渠道请求 nonce 已被使用（疑似重放）channelCode={} nonce={} path={}",
                                channelCode, nonce, path);
                        return unauthorized(exchange, "请求 nonce 已被使用，请勿重复提交");
                    }
                    return loadChannelJson(channelCode)
                            .map(Optional::of)
                            .defaultIfEmpty(Optional.<String>empty())
                            .flatMap(channelJson -> {
                                if (channelJson.isEmpty()) {
                                    log.warn("渠道不存在或未启用 channelCode={} path={}", channelCode, path);
                                    return forbidden(exchange, "渠道不存在或已禁用");
                                }
                                return verifyAndContinue(exchange, chain, channelJson.get(), channelCode,
                                        timestampValue, nonce, sign);
                            });
                })
                .onErrorResume(SignatureDependencyException.class, error -> {
                    log.error("渠道签名依赖的 Redis 不可用，拒绝放行 path={}", path, error);
                    return serviceUnavailable(exchange, "渠道签名校验暂不可用，请稍后重试");
                })
                .onErrorResume(BodyTooLargeException.class, error -> {
                    log.warn("请求体超过签名缓存上限 path={} limit={}bytes", path, MAX_CACHED_BODY_BYTES);
                    return writeJson(exchange, HttpStatus.CONTENT_TOO_LARGE, CODE_REQUEST_BODY_ERROR,
                            "请求体过大，签名校验最多支持 1MB");
                });
    }

    /**
     * 读渠道缓存并验签。渠道 JSON 结构由 base-data 写入：
     * {@code {"code":"0001","name":"官方渠道","signPublicKey":"PEM...","status":1}}。
     */
    private Mono<Void> verifyAndContinue(ServerWebExchange exchange, GatewayFilterChain chain, String channelJson,
                                         String channelCode, String timestampValue, String nonce, String sign) {
        JsonNode channelNode;
        try {
            channelNode = OBJECT_MAPPER.readTree(channelJson);
        } catch (JsonProcessingException e) {
            log.error("渠道缓存 JSON 解析失败 channelCode={}", channelCode, e);
            return forbidden(exchange, "渠道配置异常，请联系管理员");
        }
        if (channelNode.path("status").asInt(0) != 1) {
            return forbidden(exchange, "渠道不存在或已禁用");
        }
        String publicKey = channelNode.path("signPublicKey").asText("");
        if (publicKey.isBlank()) {
            log.warn("渠道未配置验签公钥 channelCode={}，开放 API 请求无法验签", channelCode);
            return forbidden(exchange, "渠道未配置验签公钥，请联系管理员");
        }

        ServerHttpRequest request = exchange.getRequest();
        String method = request.getMethod().name();
        String path = request.getURI().getPath();
        return readBody(exchange)
                .onErrorMap(DataBufferLimitException.class, BodyTooLargeException::new)
                .flatMap(body -> {
                    String signContent = SignatureVerifier.buildSignContent(method, path, timestampValue, nonce, body);
                    if (!SignatureVerifier.verify(publicKey, signContent, sign)) {
                        log.warn("渠道签名校验失败 channelCode={} method={} path={}", channelCode, method, path);
                        return forbidden(exchange, "渠道签名校验失败");
                    }
                    ServerHttpRequest decorated = decorateRequest(exchange, body);
                    return chain.filter(exchange.mutate().request(decorated).build());
                });
    }

    /**
     * 缓存请求体：签名需要完整 body，而 body 是流只能读一次，因此用 ServerHttpRequestDecorator
     * 把读到的字节重新包装给下游，既不丢 body 也不允许超限请求占用过多内存。
     */
    private Mono<byte[]> readBody(ServerWebExchange exchange) {
        return DataBufferUtils.join(exchange.getRequest().getBody(), MAX_CACHED_BODY_BYTES)
                .map(this::toBytes)
                .defaultIfEmpty(new byte[0]);
    }

    private byte[] toBytes(DataBuffer buffer) {
        try {
            byte[] bytes = new byte[buffer.readableByteCount()];
            buffer.read(bytes);
            return bytes;
        } finally {
            // 必须释放池化 buffer，否则高并发下会堆满直接内存
            DataBufferUtils.release(buffer);
        }
    }

    private ServerHttpRequest decorateRequest(ServerWebExchange exchange, byte[] body) {
        DataBufferFactory bufferFactory = exchange.getResponse().bufferFactory();
        ServerHttpRequest request = exchange.getRequest();
        return new ServerHttpRequestDecorator(request) {
            @Override
            public Flux<DataBuffer> getBody() {
                if (body.length == 0) {
                    return Flux.empty();
                }
                // 每次订阅生成新 buffer：下游可能多次读取 body（重试/转发）时不会读到已释放的内存
                return Flux.defer(() -> Mono.just(bufferFactory.wrap(body)));
            }
        };
    }

    /** 只从 Redis Hash 读渠道配置；查询本身出错映射成依赖不可用，而不是当作“渠道不存在” */
    private Mono<String> loadChannelJson(String channelCode) {
        // 显式指定 Hash 的 key/value 泛型，否则 onErrorMap 的链式推断会把 value 推成 Object
        return redisTemplate.<String, String>opsForHash()
                .get(properties.getChannelCacheKey(), channelCode)
                .onErrorMap(SignatureDependencyException::new);
    }

    private boolean requiresSignature(String path) {
        List<String> requiredPaths = properties.getRequiredPaths();
        if (requiredPaths == null || requiredPaths.isEmpty()) {
            return false;
        }
        for (String pattern : requiredPaths) {
            if (pattern != null && PATH_MATCHER.match(pattern, path)) {
                return true;
            }
        }
        return false;
    }

    private String header(ServerHttpRequest request, String name) {
        if (name == null || name.isBlank()) {
            return null;
        }
        String value = request.getHeaders().getFirst(name);
        return value == null ? null : value.trim();
    }

    private boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    private Mono<Void> unauthorized(ServerWebExchange exchange, String message) {
        return writeJson(exchange, HttpStatus.UNAUTHORIZED, CODE_UNAUTHORIZED, message);
    }

    private Mono<Void> forbidden(ServerWebExchange exchange, String message) {
        return writeJson(exchange, HttpStatus.FORBIDDEN, CODE_FORBIDDEN, message);
    }

    private Mono<Void> serviceUnavailable(ServerWebExchange exchange, String message) {
        return writeJson(exchange, HttpStatus.SERVICE_UNAVAILABLE, CODE_SERVICE_UNAVAILABLE, message);
    }

    /** 网关错误响应固定结构：{"code":..,"message":"..","data":null}，与 common-web 的 Result 风格一致 */
    private Mono<Void> writeJson(ServerWebExchange exchange, HttpStatus status, int code, String message) {
        ServerHttpResponse response = exchange.getResponse();
        if (response.isCommitted()) {
            // 响应已开始写出（例如下游已返回），无法再改状态码，交给调用链自然结束
            log.warn("渠道签名校验失败，但响应已提交，无法返回错误码 code={} message={}", code, message);
            return Mono.empty();
        }
        response.setStatusCode(status);
        response.getHeaders().setContentType(MediaType.APPLICATION_JSON);
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("code", code);
        payload.put("message", message);
        payload.put("data", null);
        byte[] bytes;
        try {
            bytes = OBJECT_MAPPER.writeValueAsBytes(payload);
        } catch (JsonProcessingException e) {
            // 兜底：保证错误响应本身不会再抛出 500
            bytes = ("{\"code\":" + code + ",\"message\":\"渠道签名校验失败\",\"data\":null}")
                    .getBytes(StandardCharsets.UTF_8);
        }
        return response.writeWith(Mono.just(response.bufferFactory().wrap(bytes)));
    }

    @Override
    public int getOrder() {
        // JWT 过滤器是 HIGHEST_PRECEDENCE + 10；签名校验必须先于 JWT（开放 API 没有用户 JWT）
        return Ordered.HIGHEST_PRECEDENCE + 5;
    }

    /** Redis（nonce / 渠道缓存）不可用：签名链路依赖它，必须转成 503，不能静默放行 */
    private static final class SignatureDependencyException extends RuntimeException {

        private SignatureDependencyException(Throwable cause) {
            super(cause);
        }
    }

    /** 请求体超过 1MB 缓存上限 */
    private static final class BodyTooLargeException extends RuntimeException {

        private BodyTooLargeException(Throwable cause) {
            super(cause);
        }
    }
}
