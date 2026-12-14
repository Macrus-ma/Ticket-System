package com.ticket.program.domain.repository;

import java.time.Duration;
import java.util.Map;

/**
 * 历史余票缓存端口（兼容保留）。
 * <p>
 * 当前库存权威在 MySQL（{@code StockDbService}），扣减/释放的写路径不再使用这里的 Lua 方法；
 * {@code getRemainMap} 仍供 {@code StockReconcileJob} 对账读取。
 * </p>
 */
public interface StockCacheRepository {

    /** Lua 返回值：余票不足，因此未做任何修改 */
    long RESULT_NOT_ENOUGH = -1L;

    /** Lua 返回值：库存 hash 或 field 不存在（未初始化/已过期），因此未做任何修改 */
    long RESULT_FIELD_MISSING = -2L;

    boolean isInitialized(Long programId);

    /**
     * 从数据库余量初始化余票 hash。使用 HSETNX 语义，已有 field 不被覆盖，避免并发初始化把已扣减余票重置。
     */
    void initializeStock(Long programId, Map<Long, Integer> remainByCategory, Duration ttl);

    /**
     * Lua 原子扣减。
     *
     * @return 扣减后的余量；负数表示失败原因，见 {@link #RESULT_NOT_ENOUGH}/{@link #RESULT_FIELD_MISSING}
     */
    long deduct(Long programId, Long categoryId, int quantity);

    /**
     * Lua 原子回补。
     *
     * @return 回补后的余量；{@link #RESULT_FIELD_MISSING} 表示 key/field 已不存在，由对账兜底
     */
    long release(Long programId, Long categoryId, int quantity);

    /** 补偿扣减（DB 失败时把 Redis 本次多扣的余票加回去） */
    void restore(Long programId, Long categoryId, int quantity);

    /**
     * 预扣记录 SETNX，value 为 programId:categoryId:quantity，释放时可据此判断参数是否被复用。
     */
    boolean tryAcquireDeductKey(String orderNumber, String payload, Duration ttl);

    void releaseDeductKey(String orderNumber);

    /**
     * 读取某节目的实时余票快照，用于覆盖票档列表中的 remainStock；hash 不存在时返回空 Map。
     */
    Map<Long, Integer> getRemainMap(Long programId);
}
