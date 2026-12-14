package com.ticket.program.infrastructure.cache;

import com.ticket.program.domain.model.Seat;
import com.ticket.program.domain.repository.SeatCacheRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 历史座位缓存实现（兼容保留）：未售/锁定/已售三个 Hash，所有状态迁移交给 Lua 保证原子。
 * <p>
 * 当前写路径使用 MySQL（{@code StockDbService}）与 {@code SeatViewCache}，本类不再被调用。
 * 保留仅用于说明早期三 Hash 方案与相关脚本。
 * </p>
 * <p>
 * value 格式：
 * <ul>
 *     <li>未售：{@code id|row|col|area|price}</li>
 *     <li>锁定/已售：{@code orderNumber|id|row|col|area|price}</li>
 * </ul>
 */
@Component
public class SeatCacheRepositoryImpl implements SeatCacheRepository {

    private static final Logger log = LoggerFactory.getLogger(SeatCacheRepositoryImpl.class);

    private static final String KEY_PREFIX = "ticket:seat:";
    private static final String STOCK_KEY_PREFIX = "ticket:stock:";
    private static final String MODE_SPECIFIC = "SPECIFIC";

    private final StringRedisTemplate stringRedisTemplate;
    private final RedisScript<List> seatDeductScript;
    private final RedisScript<Long> seatConfirmScript;
    private final RedisScript<Long> seatReleaseScript;

    public SeatCacheRepositoryImpl(StringRedisTemplate stringRedisTemplate,
                                   @Qualifier("seatDeductScript") RedisScript<List> seatDeductScript,
                                   @Qualifier("seatConfirmScript") RedisScript<Long> seatConfirmScript,
                                   @Qualifier("seatReleaseScript") RedisScript<Long> seatReleaseScript) {
        this.stringRedisTemplate = stringRedisTemplate;
        this.seatDeductScript = seatDeductScript;
        this.seatConfirmScript = seatConfirmScript;
        this.seatReleaseScript = seatReleaseScript;
    }

    @Override
    public boolean isInitialized(Long programId, Long categoryId) {
        return Boolean.TRUE.equals(stringRedisTemplate.hasKey(unsoldKey(programId, categoryId)));
    }

    @Override
    public void initialize(Long programId, Long categoryId, List<Seat> seats, Duration ttl) {
        String unsold = unsoldKey(programId, categoryId);
        String locked = lockedKey(programId, categoryId);
        String sold = soldKey(programId, categoryId);
        for (Seat seat : seats) {
            String info = seat.toRedisInfo();
            switch (seat.status()) {
                case Seat.LOCKED -> stringRedisTemplate.opsForHash().
                        putIfAbsent(locked, seat.seatNo(), seat.orderNumber() + "|" + info);
                case Seat.SOLD -> stringRedisTemplate.opsForHash().
                        putIfAbsent(sold, seat.seatNo(), seat.orderNumber() + "|" + info);
                default -> stringRedisTemplate.opsForHash().putIfAbsent(unsold, seat.seatNo(), info);
            }
        }
        stringRedisTemplate.expire(unsold, ttl);
        stringRedisTemplate.expire(locked, ttl);
        stringRedisTemplate.expire(sold, ttl);
    }

    @Override
    public Map<String, Integer> readStatus(Long programId, Long categoryId) {
        Map<String, Integer> status = new HashMap<>();
        try {
            stringRedisTemplate.opsForHash().keys(soldKey(programId, categoryId)).
                    forEach(seatNo -> status.put(String.valueOf(seatNo), Seat.SOLD));
            stringRedisTemplate.opsForHash().keys(lockedKey(programId, categoryId)).
                    forEach(seatNo -> status.put(String.valueOf(seatNo), Seat.LOCKED));
            stringRedisTemplate.opsForHash().keys(unsoldKey(programId, categoryId)).
                    forEach(seatNo -> status.put(String.valueOf(seatNo), Seat.UNSOLD));
        } catch (RuntimeException e) {
            log.warn("读取座位缓存失败，降级使用数据库状态 programId={} categoryId={}", programId, categoryId, e);
        }
        return status;
    }

    @Override
    public int readRemain(Long programId, Long categoryId) {
        Object value = stringRedisTemplate.opsForHash().
                get(STOCK_KEY_PREFIX + programId, String.valueOf(categoryId));
        if (value == null) {
            return -1;
        }
        try {
            return Integer.parseInt(String.valueOf(value));
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    @Override
    public SeatDeductOutcome deduct(Long programId, Long categoryId, String orderNumber, int quantity,
                                    List<String> seatNos, boolean autoAssign) {
        List<String> keys = List.of(
                unsoldKey(programId, categoryId),
                lockedKey(programId, categoryId),
                soldKey(programId, categoryId),
                STOCK_KEY_PREFIX + programId);
        String mode = autoAssign ? "AUTO" : MODE_SPECIFIC;
        String seatCsv = seatNos == null ? "" : String.join(",", seatNos);
        List<?> result = stringRedisTemplate.execute(seatDeductScript, keys,
                orderNumber, String.valueOf(categoryId), String.valueOf(quantity), mode, seatCsv);
        if (result == null || result.size() < 3) {
            throw new IllegalStateException("选座 Lua 返回结构异常");
        }
        long code = toLong(result.get(0));
        int remain = (int) toLong(result.get(1));
        String csv = result.get(2) == null ? "" : String.valueOf(result.get(2));
        return new SeatDeductOutcome(code, remain, csv);
    }

    @Override
    public int confirm(Long programId, Long categoryId, String orderNumber, List<String> seatNos) {
        Long affected = stringRedisTemplate.execute(seatConfirmScript,
                List.of(lockedKey(programId, categoryId), soldKey(programId, categoryId)),
                orderNumber, String.join(",", seatNos));
        return affected == null ? 0 : affected.intValue();
    }

    @Override
    public int release(Long programId, Long categoryId, String orderNumber, List<String> seatNos) {
        Long remain = stringRedisTemplate.execute(seatReleaseScript,
                List.of(unsoldKey(programId, categoryId), lockedKey(programId, categoryId),
                        soldKey(programId, categoryId), STOCK_KEY_PREFIX + programId),
                orderNumber, String.valueOf(categoryId), String.join(",", seatNos));
        return remain == null ? -1 : remain.intValue();
    }

    private long toLong(Object value) {
        if (value instanceof Number number) {
            return number.longValue();
        }
        try {
            return Long.parseLong(String.valueOf(value));
        } catch (NumberFormatException e) {
            return -1L;
        }
    }

    private String keyPrefix(Long programId, Long categoryId) {
        return KEY_PREFIX + programId + ":" + categoryId;
    }

    private String unsoldKey(Long programId, Long categoryId) {
        return keyPrefix(programId, categoryId) + ":unsold";
    }

    private String lockedKey(Long programId, Long categoryId) {
        return keyPrefix(programId, categoryId) + ":locked";
    }

    private String soldKey(Long programId, Long categoryId) {
        return keyPrefix(programId, categoryId) + ":sold";
    }
}
