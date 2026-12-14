package com.ticket.program.infrastructure.cache;

import com.ticket.program.domain.repository.StockCacheRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 历史余票缓存实现（兼容保留）：所有原子操作都交给 Lua，Java 侧不出现 HGET 后 HINCRBY 的非原子组合。
 * <p>
 * 当前库存写路径是 MySQL 事务（{@code StockDbService}），这里仅 {@code getRemainMap} 用于对账读取。
 * </p>
 */
@Component
public class StockCacheRepositoryImpl implements StockCacheRepository {

    private static final Logger log = LoggerFactory.getLogger(StockCacheRepositoryImpl.class);

    private static final String STOCK_KEY_PREFIX = "ticket:stock:";
    private static final String DEDUCT_KEY_PREFIX = "ticket:stock:deduct:";

    private final StringRedisTemplate stringRedisTemplate;
    private final RedisScript<Long> stockDeductScript;
    private final RedisScript<Long> stockReleaseScript;

    public StockCacheRepositoryImpl(StringRedisTemplate stringRedisTemplate,
                                    @Qualifier("stockDeductScript") RedisScript<Long> stockDeductScript,
                                    @Qualifier("stockReleaseScript") RedisScript<Long> stockReleaseScript) {
        this.stringRedisTemplate = stringRedisTemplate;
        this.stockDeductScript = stockDeductScript;
        this.stockReleaseScript = stockReleaseScript;
    }

    @Override
    public boolean isInitialized(Long programId) {
        return Boolean.TRUE.equals(stringRedisTemplate.hasKey(stockKey(programId)));
    }

    @Override
    public void initializeStock(Long programId, Map<Long, Integer> remainByCategory, Duration ttl) {
        if (remainByCategory == null || remainByCategory.isEmpty()) {
            return;
        }
        String key = stockKey(programId);
        // HSETNX 语义：并发初始化时先写者生效，绝不覆盖已扣减过的余票
        remainByCategory.forEach((categoryId, remain) ->
                stringRedisTemplate.opsForHash().putIfAbsent(key, String.valueOf(categoryId), String.valueOf(remain)));
        stringRedisTemplate.expire(key, ttl);
    }

    @Override
    public long deduct(Long programId, Long categoryId, int quantity) {
        Long result = stringRedisTemplate.execute(stockDeductScript, stockKeys(programId),
                String.valueOf(categoryId), String.valueOf(quantity));
        return result == null ? RESULT_FIELD_MISSING : result;
    }

    @Override
    public long release(Long programId, Long categoryId, int quantity) {
        Long result = stringRedisTemplate.execute(stockReleaseScript, stockKeys(programId),
                String.valueOf(categoryId), String.valueOf(quantity));
        return result == null ? RESULT_FIELD_MISSING : result;
    }

    @Override
    public void restore(Long programId, Long categoryId, int quantity) {
        long remain = release(programId, categoryId, quantity);
        if (remain == RESULT_FIELD_MISSING) {
            // 余票 hash 已过期（例如已过开演时间），只能靠对账任务暴露差异
            log.warn("补偿回滚时余票 hash 不存在 programId={} categoryId={} quantity={}",
                    programId, categoryId, quantity);
        }
    }

    @Override
    public boolean tryAcquireDeductKey(String orderNumber, String payload, Duration ttl) {
        Boolean acquired = stringRedisTemplate.opsForValue().
                setIfAbsent(DEDUCT_KEY_PREFIX + orderNumber, payload, ttl);
        return Boolean.TRUE.equals(acquired);
    }

    @Override
    public void releaseDeductKey(String orderNumber) {
        stringRedisTemplate.delete(DEDUCT_KEY_PREFIX + orderNumber);
    }

    @Override
    public Map<Long, Integer> getRemainMap(Long programId) {
        try {
            Map<Object, Object> entries = stringRedisTemplate.opsForHash().entries(stockKey(programId));
            Map<Long, Integer> remainMap = new HashMap<>(entries.size());
            entries.forEach((field, value) -> {
                try {
                    remainMap.put(Long.valueOf(String.valueOf(field)), Integer.valueOf(String.valueOf(value)));
                } catch (NumberFormatException e) {
                    log.warn("余票 hash 存在非法字段 programId={} field={}", programId, field);
                }
            });
            return remainMap;
        } catch (DataAccessException e) {
            // 列表展示允许降级为 DB 余量
            log.warn("读取 Redis 余票失败，展示回退到数据库余量 programId={}", programId, e);
            return Collections.emptyMap();
        }
    }

    private String stockKey(Long programId) {
        return STOCK_KEY_PREFIX + programId;
    }

    private List<String> stockKeys(Long programId) {
        return List.of(stockKey(programId));
    }
}
