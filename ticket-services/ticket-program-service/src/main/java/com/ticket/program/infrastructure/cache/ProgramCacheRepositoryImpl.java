package com.ticket.program.infrastructure.cache;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.benmanes.caffeine.cache.Cache;
import com.ticket.api.program.dto.ProgramDTO;
import com.ticket.api.program.dto.TicketCategoryDTO;
import com.ticket.program.domain.repository.ProgramCacheRepository;
import com.ticket.program.infrastructure.config.ProgramProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ThreadLocalRandom;

/**
 * 节目读缓存：Caffeine（L1）+ Redis（L2，详情 30 分钟随机抖动、票档 10 分钟）。
 * <p>
 * 三件套治理的落点：
 * <ul>
 *     <li><b>穿透</b>：空值缓存（{@link #isMissing}）+ 布隆过滤器（查询服务入口处判定）；</li>
 *     <li><b>击穿</b>：缓存未命中时由查询服务的本地锁做单飞回源，本类只负责读写；</li>
 *     <li><b>雪崩</b>：详情 TTL 加随机抖动；跨实例用 Redis Pub/Sub 广播失效，避免 L1 长期脏读。</li>
 * </ul>
 * 缓存故障只降级为未命中，不能影响接口可用性；写操作失败仅告警，由 TTL 自然过期兜底。
 */
@Component
public class ProgramCacheRepositoryImpl implements ProgramCacheRepository {

    private static final Logger log = LoggerFactory.getLogger(ProgramCacheRepositoryImpl.class);

    private static final String DETAIL_KEY_PREFIX = "ticket:program:detail:";
    private static final String DETAIL_MISSING_KEY_PREFIX = "ticket:program:detail:missing:";
    private static final String CATEGORIES_KEY_PREFIX = "ticket:program:categories:";
    private static final String EVICT_MESSAGE_PREFIX = "program:";
    private static final TypeReference<List<TicketCategoryDTO>> CATEGORY_LIST_TYPE = new TypeReference<>() {
    };

    private final StringRedisTemplate stringRedisTemplate;
    private final ObjectMapper objectMapper;
    private final Cache<Long, ProgramDTO> programDetailLocalCache;
    private final Cache<Long, List<TicketCategoryDTO>> programCategoriesLocalCache;
    private final ProgramProperties properties;

    public ProgramCacheRepositoryImpl(StringRedisTemplate stringRedisTemplate,
                                      ObjectMapper objectMapper,
                                      Cache<Long, ProgramDTO> programDetailLocalCache,
                                      Cache<Long, List<TicketCategoryDTO>> programCategoriesLocalCache,
                                      ProgramProperties properties) {
        this.stringRedisTemplate = stringRedisTemplate;
        this.objectMapper = objectMapper;
        this.programDetailLocalCache = programDetailLocalCache;
        this.programCategoriesLocalCache = programCategoriesLocalCache;
        this.properties = properties;
    }

    @Override
    public Optional<ProgramDTO> getDetail(Long programId) {
        ProgramDTO local = programDetailLocalCache.getIfPresent(programId);
        if (local != null) {
            return Optional.of(local);
        }
        try {
            String json = stringRedisTemplate.opsForValue().get(DETAIL_KEY_PREFIX + programId);
            if (!StringUtils.hasText(json)) {
                return Optional.empty();
            }
            ProgramDTO detail = objectMapper.readValue(json, ProgramDTO.class);
            programDetailLocalCache.put(programId, detail);
            return Optional.of(detail);
        } catch (DataAccessException | JsonProcessingException e) {
            // 缓存不可用或内容损坏时回源数据库，不能把异常抛给调用方
            log.warn("读取节目详情缓存失败，回源数据库 programId={}", programId, e);
            return Optional.empty();
        }
    }

    @Override
    public void putDetail(ProgramDTO detail) {
        programDetailLocalCache.put(detail.id(), detail);
        try {
            stringRedisTemplate.opsForValue().set(
                    DETAIL_KEY_PREFIX + detail.id(),
                    objectMapper.writeValueAsString(detail),
                    detailTtl());
            // 回填成功说明节目存在，顺手清掉可能残留的空值缓存
            deleteQuietly(DETAIL_MISSING_KEY_PREFIX + detail.id());
        } catch (DataAccessException | JsonProcessingException e) {
            log.warn("写入节目详情缓存失败 programId={}", detail.id(), e);
        }
    }

    @Override
    public void evictDetail(Long programId) {
        evictLocal(programId);
        deleteQuietly(DETAIL_KEY_PREFIX + programId);
        deleteQuietly(DETAIL_MISSING_KEY_PREFIX + programId);
        publishEviction(programId);
    }

    @Override
    public Optional<List<TicketCategoryDTO>> getCategories(Long programId) {
        List<TicketCategoryDTO> local = programCategoriesLocalCache.getIfPresent(programId);
        if (local != null) {
            return Optional.of(local);
        }
        try {
            String json = stringRedisTemplate.opsForValue().get(CATEGORIES_KEY_PREFIX + programId);
            if (!StringUtils.hasText(json)) {
                return Optional.empty();
            }
            List<TicketCategoryDTO> categories = objectMapper.readValue(json, CATEGORY_LIST_TYPE);
            programCategoriesLocalCache.put(programId, categories);
            return Optional.of(categories);
        } catch (DataAccessException | JsonProcessingException e) {
            log.warn("读取票档缓存失败，回源数据库 programId={}", programId, e);
            return Optional.empty();
        }
    }

    @Override
    public void putCategories(Long programId, List<TicketCategoryDTO> categories) {
        if (programId == null || categories == null) {
            return;
        }
        programCategoriesLocalCache.put(programId, categories);
        try {
            stringRedisTemplate.opsForValue().set(
                    CATEGORIES_KEY_PREFIX + programId,
                    objectMapper.writeValueAsString(categories),
                    Duration.ofMinutes(Math.max(properties.getCategoriesCacheMinutes(), 1)));
        } catch (DataAccessException | JsonProcessingException e) {
            log.warn("写入票档缓存失败 programId={}", programId, e);
        }
    }

    @Override
    public void evictCategories(Long programId) {
        evictLocal(programId);
        deleteQuietly(CATEGORIES_KEY_PREFIX + programId);
        publishEviction(programId);
    }

    @Override
    public boolean isMissing(Long programId) {
        try {
            return Boolean.TRUE.equals(stringRedisTemplate.hasKey(DETAIL_MISSING_KEY_PREFIX + programId));
        } catch (DataAccessException e) {
            log.warn("查询空值缓存失败，按未命中处理 programId={}", programId, e);
            return false;
        }
    }

    @Override
    public void markMissing(Long programId) {
        try {
            stringRedisTemplate.opsForValue().set(
                    DETAIL_MISSING_KEY_PREFIX + programId,
                    "1",
                    Duration.ofSeconds(Math.max(properties.getNullCacheSeconds(), 1)));
        } catch (DataAccessException e) {
            log.warn("写入空值缓存失败 programId={}", programId, e);
        }
    }

    @Override
    public void evictLocal(Long programId) {
        if (programId == null) {
            return;
        }
        programDetailLocalCache.invalidate(programId);
        programCategoriesLocalCache.invalidate(programId);
    }

    /**
     * 详情 TTL 加随机抖动，避免大量节目在同一时刻集体过期击穿数据库。
     */
    private Duration detailTtl() {
        long baseMinutes = Math.max(properties.getDetailCacheMinutes(), 1);
        int jitterSeconds = Math.max(properties.getDetailCacheJitterSeconds(), 0);
        long extra = jitterSeconds == 0 ? 0L : ThreadLocalRandom.current().nextLong(jitterSeconds + 1L);
        return Duration.ofMinutes(baseMinutes).plusSeconds(extra);
    }

    /**
     * 广播失效：只发节目 ID，其他实例收到后清本机 L1。
     * 广播失败不影响写路径（L1 最多脏一个 TTL 周期，且 Redis L2 已被删除）。
     */
    private void publishEviction(Long programId) {
        if (programId == null) {
            return;
        }
        try {
            stringRedisTemplate.convertAndSend(properties.getCacheEvictChannel(), EVICT_MESSAGE_PREFIX + programId);
        } catch (DataAccessException e) {
            log.warn("广播缓存失效失败，其他实例本地缓存将由 TTL 兜底 programId={}", programId, e);
        }
    }

    private void deleteQuietly(String key) {
        try {
            stringRedisTemplate.delete(key);
        } catch (DataAccessException e) {
            log.warn("删除缓存失败 key={}，等待 TTL 自然过期", key, e);
        }
    }
}
