package com.ticket.gateway.config;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.stereotype.Component;
import reactor.core.Disposable;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.time.Duration;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * 动态限流规则来源：轮询 Redis 版本号，版本变化时重载规则。
 * <p>
 * 为什么不做成「每次请求读 Redis」：限流过滤器在请求主链路上，每请求多一次 Redis 往返会直接抬高网关 RT；
 * 规则变更频率极低（运营手工操作），所以用「本地缓存 + 版本号轮询」：请求线程只读 volatile 列表，
 * 轮询线程发现版本号变化才去读 Hash 全量重载。
 * </p>
 * <p>
 * 网关是 WebFlux 环境，这里只依赖 ReactiveStringRedisTemplate，不引入阻塞式 RedisTemplate；
 * 轮询用 Reactor 的 {@code Flux.interval} 而不是 {@code @Scheduled}，因为网关启动类没有开启定时任务支持，
 * 用 Reactor 可以在不改启动类、不额外占用线程池的前提下完成定时刷新。
 * </p>
 * <p>
 * 回退策略：Redis 读失败时保留上一次成功加载的规则；从未加载成功时返回空列表，
 * 由 {@code RateLimitGlobalFilter} 自动回退到 application.yml 的静态规则，保证限流不因规则服务故障而失效。
 * </p>
 */
@Component
@ConditionalOnProperty(prefix = "ticket.gateway.rate-limit.dynamic", name = "enabled",
        havingValue = "true", matchIfMissing = true)
public class DynamicRateLimitRuleSource implements RateLimitRuleProvider, InitializingBean, DisposableBean {

    private static final Logger log = LoggerFactory.getLogger(DynamicRateLimitRuleSource.class);

    /** JSON 里没有 priority 时的默认值，与定制化服务/DDL 的默认值一致（越小越先匹配） */
    private static final int DEFAULT_PRIORITY = 100;

    /** 轮询间隔下限：防止配置成 0 或负数导致忙轮询 */
    private static final long MIN_REFRESH_INTERVAL_MS = 1_000L;

    /** 版本号 key 不存在时的等价版本，网关首次加载会把它当作「与本地不同」处理 */
    private static final String DEFAULT_VERSION = "0";

    private final ReactiveStringRedisTemplate redisTemplate;

    private final ObjectMapper objectMapper;

    private final String ruleHashKey;

    private final String versionKey;

    private final long refreshIntervalMs;

    /**
     * 规则本地缓存。用 volatile + 整体替换不可变列表：
     * 请求线程要么读到旧快照要么读到新快照，不会读到「重载到一半」的列表。
     */
    private volatile List<RateLimitProperties.Rule> cache = List.of();

    /** 上次成功加载的版本号；仅轮询线程读写 */
    private volatile long lastVersion = Long.MIN_VALUE;

    private Disposable polling;

    public DynamicRateLimitRuleSource(ReactiveStringRedisTemplate redisTemplate, ObjectMapper objectMapper,
                                      @Value("${ticket.gateway.rate-limit.dynamic.rule-hash-key:ticket:gateway:rate-limit:rules}")
                                      String ruleHashKey,
                                      @Value("${ticket.gateway.rate-limit.dynamic.version-key:ticket:gateway:rate-limit:version}")
                                      String versionKey,
                                      @Value("${ticket.gateway.rate-limit.dynamic.refresh-interval-ms:5000}")
                                      long refreshIntervalMs) {
        this.redisTemplate = redisTemplate;
        this.objectMapper = objectMapper;
        this.ruleHashKey = ruleHashKey;
        this.versionKey = versionKey;
        this.refreshIntervalMs = refreshIntervalMs;
    }

    @Override
    public List<RateLimitProperties.Rule> currentRules() {
        return cache;
    }

    @Override
    public void afterPropertiesSet() {
        // 首次加载异步执行：Redis 慢或暂时不可用时不能拖慢网关启动，失败等下一轮轮询重试
        reload().subscribe(unused -> {
        }, error -> log.warn("动态限流规则首次加载失败，等待下次轮询重试：{}", error.getMessage()));

        long interval = Math.max(MIN_REFRESH_INTERVAL_MS, refreshIntervalMs);
        // onBackpressureDrop + concatMap：上一轮还没加载完就跳过本轮 tick，避免慢 Redis 时任务堆积
        this.polling = Flux.interval(Duration.ofMillis(interval))
                .onBackpressureDrop(tick -> log.warn("动态限流规则重载慢于轮询间隔，跳过本轮 tick"))
                .concatMap(tick -> reload())
                .subscribe();
        log.info("动态限流规则轮询已启动 interval={}ms hashKey={} versionKey={}", interval, ruleHashKey, versionKey);
    }

    @Override
    public void destroy() {
        // 应用关闭时停掉轮询，避免容器销毁后仍持有 Redis 连接
        if (polling != null) {
            polling.dispose();
        }
    }

    /**
     * 一轮加载。错误全部在此收敛：保留旧 cache，交给下一轮轮询重试。
     */
    private Mono<Void> reload() {
        return redisTemplate.opsForValue().get(versionKey)
                .defaultIfEmpty(DEFAULT_VERSION)
                .flatMap(this::reloadIfVersionChanged)
                .onErrorResume(error -> {
                    // Redis 异常时不清空 cache：宁可短暂用旧规则，也不要让网关失去限流规则
                    log.warn("动态限流规则加载失败，继续使用旧规则（当前 {} 条）：{}", cache.size(), error.getMessage());
                    return Mono.empty();
                });
    }

    private Mono<Void> reloadIfVersionChanged(String versionText) {
        long version = parseVersion(versionText);
        // 版本没变且已有缓存：跳过 Hash 读取，绝大多数轮询只花一次 Redis GET
        if (version == lastVersion && !cache.isEmpty()) {
            return Mono.empty();
        }
        return redisTemplate.<String, String>opsForHash().entries(ruleHashKey)
                .collectList()
                .doOnNext(entries -> applyEntries(entries, version))
                .then();
    }

    /**
     * 解析并替换 cache。单条脏数据（JSON 坏掉、字段非法）只跳过该条并告警，
     * 不能因为一条规则配置错误让整批规则失效。
     */
    private void applyEntries(List<Map.Entry<String, String>> entries, long version) {
        List<ParsedRule> parsedRules = entries.stream()
                .map(this::parseRule)
                .flatMap(Optional::stream)
                // priority 升序：网关按列表顺序匹配，第一条命中的规则生效；priority 相同按规则名保证顺序稳定
                .sorted(Comparator.comparingInt(ParsedRule::priority)
                        .thenComparing(parsedRule -> parsedRule.rule().getName()))
                .toList();
        List<RateLimitProperties.Rule> loaded = parsedRules.stream()
                .map(ParsedRule::rule)
                .toList();
        this.cache = loaded;
        this.lastVersion = version;
        if (loaded.isEmpty()) {
            // 空规则是合法状态（运营停用了全部规则）：网关会回退 yml 静态规则，这里只记 debug 避免刷日志
            log.debug("动态限流规则为空 version={}，网关回退 yml 静态规则", version);
        } else {
            log.info("动态限流规则已重载 version={} count={} rules={}", version, loaded.size(),
                    loaded.stream().map(RateLimitProperties.Rule::getName).toList());
        }
    }

    /**
     * 解析单条规则；坏数据返回空并告警，只影响本条。
     * 字段合法性由 {@link RuleCacheEntry} 在构造期保证（Jackson 反序列化时即触发），
     * 这里只处理两种真正的失败：JSON 损坏/字段类型不匹配、JSON 字面量 null。
     */
    private Optional<ParsedRule> parseRule(Map.Entry<String, String> entry) {
        String field = entry.getKey();
        try {
            RuleCacheEntry cached = objectMapper.readValue(entry.getValue(), RuleCacheEntry.class);
            if (cached == null) {
                log.warn("限流规则 JSON 为 null，跳过该条 field={}", field);
                return Optional.empty();
            }
            RateLimitProperties.Rule rule = new RateLimitProperties.Rule();
            rule.setName(cached.name());
            rule.setPaths(List.copyOf(cached.paths()));
            rule.setDimension(RuleCacheEntry.parseDimension(cached.dimension()));
            rule.setLimit(cached.limit());
            rule.setWindowSeconds(cached.windowSeconds());
            int priority = cached.priority() == null ? DEFAULT_PRIORITY : cached.priority();
            return Optional.of(new ParsedRule(priority, rule));
        } catch (JsonProcessingException e) {
            // Redis 里的规则是运营手工写入的数据：坏数据只跳过本条，其他规则照常生效
            log.warn("限流规则解析失败，跳过该条 field={} error={}", field, e.getMessage());
            return Optional.empty();
        }
    }

    private long parseVersion(String versionText) {
        try {
            return Long.parseLong(versionText.trim());
        } catch (NumberFormatException e) {
            // 版本号不是数字（人工误写）时按 0 处理：至少能感知到后续正常自增
            log.warn("限流规则版本号不是数字，按 0 处理 value={}", versionText);
            return 0L;
        }
    }

    /** 解析中间结果：Rule 本身没有 priority 字段（属于定制化服务的配置项），排序后再丢弃 */
    private record ParsedRule(int priority, RateLimitProperties.Rule rule) {
    }

    /**
     * Redis Hash value 的 JSON 契约，字段与定制化服务 RateLimitRuleCacheEntry 一致。
     * ignoreUnknown 让契约后续加字段时旧网关仍能解析，不会因为多一个字段整条规则失效。
     * <p>
     * 构造期校验是这套契约的唯一边界：坏数据在 Jackson 反序列化时立即抛
     * {@link IllegalArgumentException}（会被包装成 {@link JsonProcessingException}），
     * 由 {@link #parseRule} 统一跳过该条，业务代码不需要再逐字段判空。
     * </p>
     */
    @JsonIgnoreProperties(ignoreUnknown = true)
    private record RuleCacheEntry(
            String name,
            List<String> paths,
            String dimension,
            Integer limit,
            Long windowSeconds,
            Integer priority
    ) {

        RuleCacheEntry {
            if (name == null || name.isBlank()) {
                throw new IllegalArgumentException("缺少规则名");
            }
            if (paths == null || paths.isEmpty()) {
                throw new IllegalArgumentException("没有配置路径");
            }
            if (limit == null || limit <= 0) {
                throw new IllegalArgumentException("限额必须为正数");
            }
            if (windowSeconds == null || windowSeconds <= 0) {
                throw new IllegalArgumentException("窗口必须为正数");
            }
            if (dimension == null || dimension.isBlank()) {
                throw new IllegalArgumentException("缺少限流维度");
            }
            // 维度合法性同样在构造期确认，避免业务代码拿到解析不了的字符串
            parseDimension(dimension);
        }

        private static RateLimitDimension parseDimension(String dimension) {
            // 用 Locale.ROOT 而不是默认 Locale：土耳其语环境下 "ip".toUpperCase() 会变成 "İP" 导致匹配失败
            return RateLimitDimension.valueOf(dimension.trim().toUpperCase(Locale.ROOT));
        }
    }
}
