package com.ticket.basedata.infrastructure.cache;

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
 * 地区数据 Redis 缓存实现（Cache-Aside）。
 * <p>
 * 基础数据变更极少，缓存 30 分钟；读缓存失败或反序列化异常时降级回源数据库，不能因为缓存问题导致接口不可用。
 * JSON 序列化直接用 Jackson3 的不可变 JsonMapper，避免与 Web 层 ObjectMapper 配置相互影响。
 */
@Repository
public class RedisAreaCacheRepository implements AreaCacheRepository {

    private static final Logger log = LoggerFactory.getLogger(RedisAreaCacheRepository.class);

    private static final Duration TTL = Duration.ofMinutes(30);
    private static final String KEY_CITY_TREE = "ticket:basedata:area:tree";
    private static final String KEY_HOT_CITIES = "ticket:basedata:area:hot";
    private static final String KEY_DETAIL_PREFIX = "ticket:basedata:area:detail:";
    private static final String KEY_CHILDREN_PREFIX = "ticket:basedata:area:children:";

    private static final JsonMapper JSON_MAPPER = JsonMapper.builder().build();
    private static final JavaType AREA_LIST_TYPE =
            JSON_MAPPER.getTypeFactory().constructCollectionType(List.class, Area.class);

    private final StringRedisTemplate redisTemplate;

    public RedisAreaCacheRepository(StringRedisTemplate redisTemplate) {
        this.redisTemplate = redisTemplate;
    }

    @Override
    public Optional<List<Area>> getCityTree() {
        return readList(KEY_CITY_TREE);
    }

    @Override
    public void putCityTree(List<Area> areas) {
        write(KEY_CITY_TREE, areas);
    }

    @Override
    public Optional<List<Area>> getHotCities() {
        return readList(KEY_HOT_CITIES);
    }

    @Override
    public void putHotCities(List<Area> areas) {
        write(KEY_HOT_CITIES, areas);
    }

    @Override
    public Optional<Area> getArea(Long id) {
        String key = KEY_DETAIL_PREFIX + id;
        String json = redisTemplate.opsForValue().get(key);
        if (json == null) {
            return Optional.empty();
        }
        try {
            return Optional.ofNullable(JSON_MAPPER.readValue(json, Area.class));
        } catch (RuntimeException e) {
            log.warn("地区详情缓存反序列化失败，删除缓存并回源数据库 key={}", key, e);
            redisTemplate.delete(key);
            return Optional.empty();
        }
    }

    @Override
    public void putArea(Area area) {
        write(KEY_DETAIL_PREFIX + area.id(), area);
    }

    @Override
    public Optional<List<Area>> getChildren(Long parentId) {
        return readList(KEY_CHILDREN_PREFIX + parentId);
    }

    @Override
    public void putChildren(Long parentId, List<Area> areas) {
        write(KEY_CHILDREN_PREFIX + parentId, areas);
    }

    /**
     * 删除某地区相关缓存。当前 spec 未要求 admin 更新接口；后续增加更新接口时，保存后必须调用本方法。
     */
    @Override
    public void evictAreaCaches(Long areaId, Long parentId) {
        redisTemplate.delete(List.of(
                KEY_CITY_TREE,
                KEY_HOT_CITIES,
                KEY_DETAIL_PREFIX + areaId,
                KEY_CHILDREN_PREFIX + parentId));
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
