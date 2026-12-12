package com.ticket.basedata.infrastructure.cache;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.ticket.basedata.domain.model.Area;
import com.ticket.basedata.domain.repository.AreaCacheRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Repository;
import tools.jackson.databind.JavaType;
import tools.jackson.databind.json.JsonMapper;

import java.time.Duration;
import java.util.List;
import java.util.Optional;

/**
 * 地区数据多级缓存实现（Caffeine L1 + Redis L2，Cache-Aside）。
 * <p>
 * 基础数据读多写极少：L1 挡单机高频访问，L2 跨实例共享；L1 TTL 1 分钟，
 * 即使后续增加管理端更新接口，最坏情况也只是各实例本地脏 1 分钟，且 evict 会同时清 L1/L2。
 * 缓存失败一律降级回源数据库，不能因为缓存问题导致接口不可用。
 * </p>
 */
@Repository
public class RedisAreaCacheRepository implements AreaCacheRepository {

    private static final Logger log = LoggerFactory.getLogger(RedisAreaCacheRepository.class);

    private static final Duration TTL = Duration.ofMinutes(30);
    private static final Duration LOCAL_TTL = Duration.ofMinutes(1);
    private static final String KEY_CITY_TREE = "ticket:basedata:area:tree";
    private static final String KEY_HOT_CITIES = "ticket:basedata:area:hot";
    private static final String KEY_DETAIL_PREFIX = "ticket:basedata:area:detail:";
    private static final String KEY_CHILDREN_PREFIX = "ticket:basedata:area:children:";

    private static final JsonMapper JSON_MAPPER = JsonMapper.builder().build();
    private static final JavaType AREA_LIST_TYPE =
            JSON_MAPPER.getTypeFactory().constructCollectionType(List.class, Area.class);

    private final StringRedisTemplate redisTemplate;

    private final Cache<String, List<Area>> listLocalCache;

    private final Cache<Long, Area> areaLocalCache;

    public RedisAreaCacheRepository(StringRedisTemplate redisTemplate) {
        this.redisTemplate = redisTemplate;
        this.listLocalCache = Caffeine.newBuilder()
                .maximumSize(2_000L)
                .expireAfterWrite(LOCAL_TTL)
                .build();
        this.areaLocalCache = Caffeine.newBuilder()
                .maximumSize(20_000L)
                .expireAfterWrite(LOCAL_TTL)
                .build();
    }

    @Override
    public Optional<List<Area>> getCityTree() {
        List<Area> local = listLocalCache.getIfPresent(KEY_CITY_TREE);
        if (local != null) {
            return Optional.of(local);
        }
        Optional<List<Area>> cached = readList(KEY_CITY_TREE);
        cached.ifPresent(areas -> listLocalCache.put(KEY_CITY_TREE, areas));
        return cached;
    }

    @Override
    public void putCityTree(List<Area> areas) {
        if (areas != null) {
            listLocalCache.put(KEY_CITY_TREE, areas);
        }
        write(KEY_CITY_TREE, areas);
    }

    @Override
    public Optional<List<Area>> getHotCities() {
        List<Area> local = listLocalCache.getIfPresent(KEY_HOT_CITIES);
        if (local != null) {
            return Optional.of(local);
        }
        Optional<List<Area>> cached = readList(KEY_HOT_CITIES);
        cached.ifPresent(areas -> listLocalCache.put(KEY_HOT_CITIES, areas));
        return cached;
    }

    @Override
    public void putHotCities(List<Area> areas) {
        if (areas != null) {
            listLocalCache.put(KEY_HOT_CITIES, areas);
        }
        write(KEY_HOT_CITIES, areas);
    }

    @Override
    public Optional<Area> getArea(Long id) {
        Area local = areaLocalCache.getIfPresent(id);
        if (local != null) {
            return Optional.of(local);
        }
        String key = KEY_DETAIL_PREFIX + id;
        String json = redisTemplate.opsForValue().get(key);
        if (json == null) {
            return Optional.empty();
        }
        try {
            Area area = JSON_MAPPER.readValue(json, Area.class);
            if (area != null) {
                areaLocalCache.put(id, area);
            }
            return Optional.ofNullable(area);
        } catch (RuntimeException e) {
            log.warn("地区详情缓存反序列化失败，删除缓存并回源数据库 key={}", key, e);
            redisTemplate.delete(key);
            return Optional.empty();
        }
    }

    @Override
    public void putArea(Area area) {
        if (area != null && area.id() != null) {
            areaLocalCache.put(area.id(), area);
        }
        write(KEY_DETAIL_PREFIX + area.id(), area);
    }

    @Override
    public Optional<List<Area>> getChildren(Long parentId) {
        String key = KEY_CHILDREN_PREFIX + parentId;
        List<Area> local = listLocalCache.getIfPresent(key);
        if (local != null) {
            return Optional.of(local);
        }
        Optional<List<Area>> cached = readList(key);
        cached.ifPresent(areas -> listLocalCache.put(key, areas));
        return cached;
    }

    @Override
    public void putChildren(Long parentId, List<Area> areas) {
        if (areas != null) {
            listLocalCache.put(KEY_CHILDREN_PREFIX + parentId, areas);
        }
        write(KEY_CHILDREN_PREFIX + parentId, areas);
    }

    /**
     * 删除某地区相关缓存（L1 + L2）。当前 spec 未要求 admin 更新接口；后续增加更新接口时，保存后必须调用本方法。
     */
    @Override
    public void evictAreaCaches(Long areaId, Long parentId) {
        redisTemplate.delete(List.of(
                KEY_CITY_TREE,
                KEY_HOT_CITIES,
                KEY_DETAIL_PREFIX + areaId,
                KEY_CHILDREN_PREFIX + parentId));
        listLocalCache.invalidateAll();
        if (areaId != null) {
            areaLocalCache.invalidate(areaId);
        }
    }

    private Optional<List<Area>> readList(String key) {
        String json = redisTemplate.opsForValue().get(key);
        if (json == null) {
            return Optional.empty();
        }
        try {
            return Optional.of(JSON_MAPPER.readValue(json, AREA_LIST_TYPE));
        } catch (RuntimeException e) {
            log.warn("地区列表缓存反序列化失败，删除缓存并回源数据库 key={}", key, e);
            redisTemplate.delete(key);
            return Optional.empty();
        }
    }

    private void write(String key, Object value) {
        try {
            redisTemplate.opsForValue().set(key, JSON_MAPPER.writeValueAsString(value), TTL);
        } catch (RuntimeException e) {
            // 缓存写失败只影响命中率，不影响接口正确性，记录告警即可
            log.warn("地区缓存写入失败 key={}", key, e);
        }
    }
}
