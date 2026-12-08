package com.ticket.customize.infrastructure.cache;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ticket.customize.domain.model.RateLimitRule;
import com.ticket.customize.domain.repository.RateLimitRuleRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 把数据库里的启用规则全量重建到 Redis，供网关轮询热加载。
 * <p>
 * 为什么是「全量重建」而不是增量：规则条数很少（个位数到几十条），全量重建实现简单且不会出现
 * 「删了库里的规则但 Redis 还留着」的脏数据；网关侧只读版本号，重建代价对它没有影响。
 * </p>
 * <p>
 * 写入顺序很关键：先把完整规则写进临时 Hash，再用 RENAME 原子替换正式 Hash，最后 INCR 版本号。
 * 网关的读取逻辑是「先读版本号，版本变了才读 Hash」，所以只要版本号自增发生在 Hash 完整替换之后，
 * 网关就不会读到半成品规则；RENAME 保证替换过程中读到的要么是旧快照、要么是新快照。
 * </p>
 */
@Component
public class RateLimitRuleRedisPublisher {

    private static final Logger log = LoggerFactory.getLogger(RateLimitRuleRedisPublisher.class);

    /** 临时 Hash 后缀：重建期间新规则先写这里，避免网关读到「删了一半」的正式 Hash */
    private static final String REBUILD_KEY_SUFFIX = ":rebuilding";

    private final RateLimitRuleRepository rateLimitRuleRepository;
    private final StringRedisTemplate stringRedisTemplate;
    private final ObjectMapper objectMapper;
    private final String ruleHashKey;
    private final String versionKey;

    public RateLimitRuleRedisPublisher(RateLimitRuleRepository rateLimitRuleRepository,
                                       StringRedisTemplate stringRedisTemplate,
                                       ObjectMapper objectMapper,
                                       @Value("${ticket.rate-limit.rule-hash-key:ticket:gateway:rate-limit:rules}")
                                       String ruleHashKey,
                                       @Value("${ticket.rate-limit.version-key:ticket:gateway:rate-limit:version}")
                                       String versionKey) {
        this.rateLimitRuleRepository = rateLimitRuleRepository;
        this.stringRedisTemplate = stringRedisTemplate;
        this.objectMapper = objectMapper;
        this.ruleHashKey = ruleHashKey;
        this.versionKey = versionKey;
    }

    /**
     * 启动后全量重建一次：新部署、Redis 被清空、或上次同步失败时，让 Redis 回到与数据库一致的状态。
     * 失败只告警，不阻塞服务启动（网关在 Redis 没有数据时会回退 yml 静态规则）。
     */
    @EventListener(ApplicationReadyEvent.class)
    public void rebuildOnStartup() {
        rebuildAll();
    }

    /**
     * 按数据库当前启用规则全量重建 Redis。
     * <p>
     * Redis 异常只记录日志不抛给调用方：规则已经写进数据库（唯一事实来源），
     * 下一次规则变更或服务重启会重新同步；把异常抛给管理端反而会让用户误以为没保存成功。
     * 这里用 synchronized 串行化本实例内的并发重建，避免两个管理操作互相覆盖临时 Hash。
     * </p>
     */
    public synchronized void rebuildAll() {
        try {
            Map<String, String> entries = buildCacheEntries();
            String rebuildKey = ruleHashKey + REBUILD_KEY_SUFFIX;
            // 上次重建若在 RENAME 前失败会残留临时 key，先清掉再写
            stringRedisTemplate.delete(rebuildKey);
            if (entries.isEmpty()) {
                // 没有启用规则：清空正式 Hash，网关读到空列表会回退 yml 静态规则
                stringRedisTemplate.delete(ruleHashKey);
            } else {
                stringRedisTemplate.opsForHash().putAll(rebuildKey, entries);
                stringRedisTemplate.rename(rebuildKey, ruleHashKey);
            }
            // 最后自增版本号：版本号变化是网关重载的唯一触发条件，必须等 Hash 就绪后再写
            Long version = stringRedisTemplate.opsForValue().increment(versionKey);
            log.info("限流规则已同步 Redis version={} count={} hashKey={}", version, entries.size(), ruleHashKey);
        } catch (RuntimeException e) {
            log.error("限流规则同步 Redis 失败，数据库规则已保存，网关将继续使用旧规则或回退 yml 静态规则", e);
        }
    }

    private Map<String, String> buildCacheEntries() {
        List<RateLimitRule> enabledRules = rateLimitRuleRepository.findEnabled();
        Map<String, String> entries = new LinkedHashMap<>(enabledRules.size());
        for (RateLimitRule rule : enabledRules) {
            try {
                RateLimitRuleCacheEntry entry = new RateLimitRuleCacheEntry(
                        rule.name(), rule.paths(), rule.dimension(), rule.limit(), rule.windowSeconds(), rule.priority());
                entries.put(rule.name(), objectMapper.writeValueAsString(entry));
            } catch (JsonProcessingException e) {
                // 单条序列化失败不应该让整批规则失效：跳过并告警，其余规则照常生效
                log.warn("限流规则序列化失败，跳过该条 name={}", rule.name(), e);
            }
        }
        return entries;
    }
}
