package com.ticket.program.infrastructure.cache;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.benmanes.caffeine.cache.Cache;
import com.ticket.api.program.dto.ProgramDTO;
import com.ticket.api.program.dto.TicketCategoryDTO;
import com.ticket.program.domain.repository.ProgramCacheRepository;
import com.ticket.program.infrastructure.config.ProgramProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ThreadLocalRandom;

/**
 * 节目读缓存：Caffeine（L1，1 分钟）+ Redis（L2，详情 30 分钟随机抖动、票档 10 分钟）。
 * 缓存故障只降级为未命中，不能影响接口可用性；写操作失败仅告警，由 TTL 自然过期兜底。
 */
@Component
public class ProgramCacheRepositoryImpl implements ProgramCacheRepository {

    private static final Logger log = LoggerFactory.getLogger(ProgramCacheRepositoryImpl.class);

    private static final String DETAIL_KEY_PREFIX = "ticket:program:detail:";
    private static final String CATEGORIES_KEY_PREFIX = "ticket:program:categories:";
    private static final TypeReference<List<TicketCategoryDTO>> CATEGORY_LIST_TYPE = new TypeReference<>() {
    };

    private final StringRedisTemplate stringRedisTemplate;
    private final ObjectMapper objectMapper;
    private final Cache<Long, ProgramDTO> programDetailLocalCache;
    private final ProgramProperties properties;

    public ProgramCacheRepositoryImpl(StringRedisTemplate stringRedisTemplate,
                                      ObjectMapper objectMapper,
                                      Cache<Long, ProgramDTO> programDetailLocalCache,
                                      ProgramProperties properties) {
        this.stringRedisTemplate = stringRedisTemplate;
        this.objectMapper = objectMapper;
        this.programDetailLocalCache = programDetailLocalCache;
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
        } catch (Exception e) {
            // 缓存不可用或内容损坏时回源数据库，不能把异常抛给调用方
            log.warn("读取节目详情缓存失败，回源数据库 programId={}", programId, e);
            return Optional.empty();
        }
    }

    @Override
    public void putDetail(ProgramDTO detail) {
        if (detail == null || detail.id() == null) {
            return;
        }
        programDetailLocalCache.put(detail.id(), detail);
        try {
            stringRedisTemplate.opsForValue().set(
                    DETAIL_KEY_PREFIX + detail.id(),
                    objectMapper.writeValueAsString(detail),
                    detailTtl());
        } catch (Exception e) {
            log.warn("写入节目详情缓存失败 programId={}", detail.id(), e);
        }
    }

    @Override
    public void evictDetail(Long programId) {
        localDetailCacheInvalidate(programId);
        deleteQuietly(DETAIL_KEY_PREFIX + programId);
    }

    @Override
    public Optional<List<TicketCategoryDTO>> getCategories(Long programId) {
        try {
            String json = stringRedisTemplate.opsForValue().get(CATEGORIES_KEY_PREFIX + programId);
            if (!StringUtils.hasText(json)) {
                return Optional.empty();
            }
            return Optional.of(objectMapper.readValue(json, CATEGORY_LIST_TYPE));
        } catch (Exception e) {
            log.warn("读取票档缓存失败，回源数据库 programId={}", programId, e);
            return Optional.empty();
        }
    }

    @Override
    public void putCategories(Long programId, List<TicketCategoryDTO> categories) {
        if (programId == null || categories == null) {
            return;
        }
        try {
            stringRedisTemplate.opsForValue().set(
                    CATEGORIES_KEY_PREFIX + programId,
                    objectMapper.writeValueAsString(categories),
                    Duration.ofMinutes(Math.max(properties.getCategoriesCacheMinutes(), 1)));
        } catch (Exception e) {
            log.warn("写入票档缓存失败 programId={}", programId, e);
        }
    }

    @Override
    public void evictCategories(Long programId) {
        deleteQuietly(CATEGORIES_KEY_PREFIX + programId);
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

    private void localDetailCacheInvalidate(Long programId) {
        if (programId != null) {
            programDetailLocalCache.invalidate(programId);
        }
    }

    private void deleteQuietly(String key) {
        try {
            stringRedisTemplate.delete(key);
        } catch (Exception e) {
            log.warn("删除缓存失败 key={}，等待 TTL 自然过期", key, e);
        }
    }
}
