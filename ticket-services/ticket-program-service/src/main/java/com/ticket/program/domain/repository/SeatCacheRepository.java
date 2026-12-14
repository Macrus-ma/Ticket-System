package com.ticket.program.domain.repository;

import com.ticket.program.domain.model.Seat;

import java.time.Duration;
import java.util.List;
import java.util.Map;

/**
 * 历史座位缓存端口（兼容保留）：未售/锁定/已售三个 Hash + 选座 Lua。
 * <p>
 * 当前选座写路径在 MySQL 事务（{@code StockDbService}），座位读视图由 {@code SeatViewCache}
 * 与 {@code d_stock_cache_task} 刷新；本接口不再被当前写路径使用。
 * </p>
 */
public interface SeatCacheRepository {

    /** Lua 返回码：成功 */
    long CODE_OK = 0L;
    /** Lua 返回码：库存不足 */
    long CODE_NOT_ENOUGH = -1L;
    /** Lua 返回码：座位不可用（已被锁定/售出或不存在） */
    long CODE_SEAT_UNAVAILABLE = -2L;
    /** Lua 返回码：余票 hash 不存在（未初始化/已过期） */
    long CODE_STOCK_MISSING = -4L;

    boolean isInitialized(Long programId, Long categoryId);

    /** 从 DB 座位快照初始化三 Hash（HSETNX 语义，不覆盖已存在的实时状态） */
    void initialize(Long programId, Long categoryId, List<Seat> seats, Duration ttl);

    /** 读取某票档的座位实时状态：seatNo → status(0/1/2) */
    Map<String, Integer> readStatus(Long programId, Long categoryId);

    /** 读取某票档的实时余票；hash/field 不存在返回 -1 */
    int readRemain(Long programId, Long categoryId);

    /**
     * 选座扣减 Lua：校验余票与座位可用性 → 扣余票 → 未售 Hash 移到锁定 Hash。
     *
     * @param autoAssign true 时忽略 seatNos，由 Lua 从未售座位中优先选择同排连续座位
     * @return [code, remainAfter, 实际锁定的座位号 CSV]
     */
    SeatDeductOutcome deduct(Long programId, Long categoryId, String orderNumber, int quantity,
                             List<String> seatNos, boolean autoAssign);

    /** 锁定 → 已售；返回迁移数量 */
    int confirm(Long programId, Long categoryId, String orderNumber, List<String> seatNos);

    /**
     * 锁定/已售 → 未售，并回补余票；返回回补后的余票（-1 表示余票 hash 不存在）。
     */
    int release(Long programId, Long categoryId, String orderNumber, List<String> seatNos);

    /**
     * 选座扣减结果。
     *
     * @param code          {@link #CODE_OK} 表示成功
     * @param remainAfter   扣减后的余票
     * @param seatNosCsv    实际锁定的座位号（逗号分隔）
     */
    record SeatDeductOutcome(long code, int remainAfter, String seatNosCsv) {

        public boolean success() {
            return code == CODE_OK;
        }
    }
}
